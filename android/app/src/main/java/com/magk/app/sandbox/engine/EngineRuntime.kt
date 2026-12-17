package com.magk.app.sandbox.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.system.Os
import android.util.Log
import com.magk.app.sandbox.RootfsManager
import com.magk.app.sandbox.engine.limits.GovernorEvent
import com.magk.app.sandbox.engine.limits.LimitSettings
import com.magk.app.sandbox.engine.limits.ProcFs
import com.magk.app.sandbox.engine.limits.ResourceGovernor
import com.magk.app.sandbox.engine.limits.ResourceLimits
import com.magk.app.sandbox.engine.net.NetworkEnvironment
import com.magk.app.sandbox.engine.net.PortForwardManager
import com.magk.app.sandbox.engine.net.PortForwardRule
import com.magk.app.sandbox.engine.snapshot.RollbackOutcome
import com.magk.app.sandbox.engine.snapshot.RollbackRunner
import com.magk.app.sandbox.engine.snapshot.RollbackStateStore
import com.magk.app.sandbox.engine.snapshot.SnapshotStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

private class PrefsStore(context: Context, name: String) : KeyValueStore {
    private val p = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = p.getString(key, null)
    override fun putString(key: String, value: String?) { p.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
    override fun putStringDurable(key: String, value: String?) { p.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit() }
}

private object AndroidEngineLog : EngineLog {
    override fun i(tag: String, msg: String) { Log.i(tag, msg) }
    override fun w(tag: String, msg: String) { Log.w(tag, msg) }
}

/**
 * Single entry point of the advanced sandbox features: execution engine
 * (PRoot / gVisor), userspace networking, resource governor and snapshots.
 *
 * Every hook is best-effort and wrapped so a failure here can never stop a
 * shell from starting: the worst case is the pre-existing PRoot behaviour.
 */
object EngineRuntime {
    private const val TAG = "EngineRuntime"
    private const val PREFS = "magk_engine"

    @Volatile private var ctx: Context? = null
    private lateinit var store: KeyValueStore
    lateinit var manager: EngineManager; private set
    lateinit var limitSettings: LimitSettings; private set
    lateinit var governor: ResourceGovernor; private set
    val portForwards = PortForwardManager()
    /** Changes the assistant asked for, waiting for the user's decision. */
    val requests: SandboxRequestStore get() = SandboxRequestStore(store)
    private val events = CopyOnWriteArrayList<GovernorEvent>()

    val ready: Boolean get() = ctx != null

    @Synchronized
    fun init(context: Context) {
        if (ctx != null) return
        val app = context.applicationContext
        store = PrefsStore(app, PREFS)
        val settings = EngineSettings(store)
        limitSettings = LimitSettings(store)
        val fingerprint = Build.FINGERPRINT + ":" + runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        manager = EngineManager(
            filesDir = app.filesDir,
            nativeLibDir = File(app.applicationInfo.nativeLibraryDir),
            rootfsDir = { RootfsManager.getInstance(app).rootfsDir },
            settings = settings,
            buildFingerprint = fingerprint,
            log = AndroidEngineLog,
        )
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        governor = ResourceGovernor(
            proc = ProcFs(),
            signaler = { pid, sig -> runCatching { Os.kill(pid, sig) } },
            limits = { effectiveLimits(app) },
            protectDevice = { limitSettings.protectDevice },
            thermalStatus = { if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else 0 },
            availableMemoryMb = { ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1024 * 1024) },
            onEvent = { e -> events.add(e); while (events.size > 50) events.removeAt(0); Log.w(TAG, "governor: ${e.kind} ${e.sessionLabel} ${e.detail}") },
            pageSizeBytes = runCatching { Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }.getOrDefault(4096L),
            clockTicksPerSec = runCatching { Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L),
        )
        ctx = app
        Thread({ runCatching { manager.sweepStaleBundles() } }, "engine-sweep").apply { isDaemon = true }.start()
        startEnabledForwards()
    }

    val settings: EngineSettings get() = manager.settings

    fun totalRamMb(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem / (1024 * 1024)
    }

    fun effectiveLimits(context: Context): ResourceLimits =
        limitSettings.effective(totalRamMb(context), Runtime.getRuntime().availableProcessors())

    fun recentEvents(): List<GovernorEvent> = events.toList().asReversed()

    // ---- spawn hooks -------------------------------------------------------

    /** Used by every ProcessBuilder-based launcher (through SpawnSignalMask.start). */
    fun start(pb: ProcessBuilder, doStart: (ProcessBuilder) -> Process): Process {
        val c = ctx ?: return doStart(pb)
        var plan: LaunchPlan? = null
        try {
            val env = pb.environment()
            env.putAll(NetworkEnvironment.variables(manager.settings.networkMode, env["MAGK_CHAT_SESSION_ID"]))
            applyLimitHints(c, env)
            val p = manager.plan(pb.command(), env)
            plan = p
            val newEnv = p.env
            if (newEnv != null) {
                pb.command(p.argv)
                env.clear(); env.putAll(newEnv)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "engine planning failed, using the original command: ${t.message}")
            if (manager.settings.engine == SandboxEngine.GVISOR && !manager.settings.allowFallback) throw t
        }
        val process = try { doStart(pb) } catch (t: Throwable) { plan?.cleanup(); throw t }
        track(process, plan)
        return process
    }

    /** PTY launcher: returns the (possibly rewritten) argv/env; the caller attaches the pid via [trackPid]. */
    fun planPty(cmd: List<String>, env: MutableMap<String, String>): LaunchPlan {
        val c = ctx ?: return LaunchPlan.passthrough(cmd)
        return try {
            env.putAll(NetworkEnvironment.variables(manager.settings.networkMode, env["MAGK_CHAT_SESSION_ID"]))
            applyLimitHints(c, env)
            manager.plan(cmd, env)
        } catch (t: Throwable) {
            Log.w(TAG, "PTY engine planning failed: ${t.message}")
            LaunchPlan.passthrough(cmd)
        }
    }

    fun trackPid(pid: Int, label: String, plan: LaunchPlan?) {
        if (!ready || pid <= 0) { plan?.cleanup(); return }
        runCatching { governor.attach("pty-$pid", pid, label) }
    }

    fun untrackPid(pid: Int, plan: LaunchPlan?) {
        runCatching { governor.detach("pty-$pid") }
        plan?.cleanup()
    }

    private fun track(process: Process, plan: LaunchPlan?) {
        val pid = pidOf(process)
        val id = "proc-${pid}-${System.nanoTime()}"
        if (pid > 0) runCatching { governor.attach(id, pid, "shell $pid") }
        Thread({
            try { process.waitFor() } catch (_: InterruptedException) {}
            runCatching { governor.detach(id) }
            plan?.cleanup()
        }, "engine-reaper").apply { isDaemon = true }.start()
    }

    private fun applyLimitHints(c: Context, env: MutableMap<String, String>) {
        val l = effectiveLimits(c)
        if (l.memoryMb > 0) env["MAGK_LIMIT_MEM_MB"] = l.memoryMb.toString() else env.remove("MAGK_LIMIT_MEM_MB")
        if (l.cpuPercent > 0) env["MAGK_LIMIT_CPU_PERCENT"] = l.cpuPercent.toString() else env.remove("MAGK_LIMIT_CPU_PERCENT")
    }

    /** Process.pid() exists from API 33; before that the implementation class keeps the pid in a field. */
    fun pidOf(p: Process): Int = try {
        (p.javaClass.getMethod("pid").invoke(p) as Number).toInt()
    } catch (_: Throwable) {
        try { p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p) } catch (_: Throwable) { -1 }
    }

    // ---- port forwarding ---------------------------------------------------

    fun loadRules(): List<PortForwardRule> = PortForwardRule.decodeAll(store.getString("forward_rules"))
    fun saveRules(rules: List<PortForwardRule>) = store.putString("forward_rules", PortForwardRule.encodeAll(rules))

    private fun startEnabledForwards() {
        Thread({
            loadRules().filter { it.enabled }.forEach { runCatching { portForwards.start(it) } }
        }, "portfwd-restore").apply { isDaemon = true }.start()
    }

    // ---- snapshots ---------------------------------------------------------

    fun snapshotStore(context: Context): SnapshotStore {
        val rootfs = RootfsManager.getInstance(context.applicationContext)
        return SnapshotStore(File(context.filesDir, "snapshots/${rootfs.activeDistro.dirName}"), rootfs.rootfsDir)
    }

    private fun rollbackState(context: Context) = RollbackStateStore(PrefsStore(context.applicationContext, PREFS))

    /**
     * Called at the very start of boot, before any shell can touch the rootfs. The request stays stored until
     * the rollback has finished (see [RollbackRunner]); the result is kept for the UI and `android-sandbox status`.
     */
    fun applyPendingRollback(context: Context): String? {
        val rootfs = RootfsManager.getInstance(context.applicationContext)
        val o = try {
            RollbackRunner.run(rollbackState(context), rootfs.activeDistro.dirName) { id -> snapshotStore(context).rollback(id) }
        } catch (t: Throwable) {
            Log.e(TAG, "pending rollback failed", t); null
        } ?: return null
        val msg = "rollback ${o.snapshotId}: ${if (o.success) "ok" else "PROBLEMS"} restored=${o.restoredFiles} deleted=${o.deletedEntries} problems=${o.problems.size}"
        if (o.success) Log.i(TAG, msg) else Log.e(TAG, msg + " " + o.problems.take(3))
        return msg
    }

    fun requestRollback(context: Context, snapshotId: String) {
        val rootfs = RootfsManager.getInstance(context.applicationContext)
        rollbackState(context).request(rootfs.activeDistro.dirName, snapshotId)
    }

    /** Result of the last rollback (null if none, or the user dismissed it). */
    fun lastRollback(context: Context): RollbackOutcome? = rollbackState(context).outcome()

    fun dismissLastRollback(context: Context) = rollbackState(context).dismissOutcome()
}
