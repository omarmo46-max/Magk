package com.magk.app.sandbox.engine

import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * What the launcher must actually execute.
 *
 * @property env full replacement environment for the spawned process, or null
 *           to keep the one the caller built (PRoot path).
 */
class LaunchPlan(
    val argv: List<String>,
    val env: Map<String, String>?,
    val engine: SandboxEngine,
    private val cleanupAction: () -> Unit = {},
) {
    private val done = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Idempotent: removes the per-process bundle and the runsc container record. */
    fun cleanup() { if (done.compareAndSet(false, true)) runCatching(cleanupAction) }

    companion object {
        fun passthrough(argv: List<String>) = LaunchPlan(argv, null, SandboxEngine.PROOT)
    }
}

/**
 * Owns engine selection and turns the PRoot command line the launchers build
 * into a command for the selected engine.
 *
 * Android specifics (files dir, native lib dir, preference store, build
 * fingerprint) are injected, so everything here runs in JVM unit tests.
 */
class EngineManager(
    private val filesDir: File,
    private val nativeLibDir: File,
    private val rootfsDir: () -> File,
    val settings: EngineSettings,
    private val buildFingerprint: String,
    private val probe: GVisorProbe = GVisorProbe(),
    private val log: EngineLog = EngineLog.None,
) {
    val runsc: File get() = File(nativeLibDir, RUNSC_LIB)
    val passt: File get() = File(nativeLibDir, PASST_LIB)

    private val engineDir = File(filesDir, "engine/gvisor")
    private val stateDir = File(engineDir, "state")
    private val tmpDir = File(engineDir, "tmp")
    val bundleRoot = File(engineDir, "bundles")
    private val counter = AtomicLong()

    @Volatile private var memo: GVisorStatus? = null
    @Volatile private var probing = false

    private fun cacheKey(): String =
        "${runsc.length()}:${runsc.lastModified()}:$buildFingerprint:${settings.platform.id}"

    /** Last known gVisor status without running anything (cache only). */
    fun cachedGVisorStatus(): GVisorStatus? {
        memo?.let { return it }
        if (!runsc.exists()) return GVisorStatus(GVisorState.NOT_INSTALLED, "runsc is not bundled in this build").also { memo = it }
        return settings.cachedStatus(cacheKey())?.also { memo = it }
    }

    /** Runs the real smoke test now (blocking, up to ~1 min worst case). Updates the cache. */
    fun probeNow(): GVisorStatus {
        probing = true
        try {
            capsCache = null   // a fresh probe also re-reads what this runsc supports
            val s = probe.probe(runsc, stateDir, tmpDir, rootfsDir(), settings.platform, bundleRoot)
            memo = s
            settings.cacheStatus(cacheKey(), s)
            return s
        } finally { probing = false }
    }

    /** Probe on a background thread if nothing is cached yet. Never blocks a shell start. */
    fun probeInBackgroundIfNeeded() {
        if (cachedGVisorStatus() != null || probing) return
        Thread({ runCatching { probeNow() } }, "gvisor-probe").apply { isDaemon = true }.start()
    }

    fun invalidateProbe() { memo = null; capsCache = null; settings.clearProbeCache() }

    fun decision(): EngineDecision {
        val requested = settings.engine
        if (requested == SandboxEngine.GVISOR && cachedGVisorStatus() == null) probeInBackgroundIfNeeded()
        return EngineResolver.resolve(requested, settings.allowFallback, cachedGVisorStatus())
    }

    /**
     * Translate [argv] (a PRoot command line) and [env] for the selected
     * engine. Always safe: any problem yields the untouched PRoot command.
     */
    fun plan(argv: List<String>, env: Map<String, String>): LaunchPlan {
        val d = decision()
        if (d.effective != SandboxEngine.GVISOR) return LaunchPlan.passthrough(argv)
        val status = cachedGVisorStatus()
        if (status?.ready != true && settings.allowFallback) return LaunchPlan.passthrough(argv)
        return try {
            planGVisor(argv, env, status)
        } catch (t: Throwable) {
            log.w(TAG, "gVisor launch preparation failed, using PRoot: ${t.javaClass.simpleName}: ${t.message}")
            if (!settings.allowFallback) throw t
            LaunchPlan.passthrough(argv)
        }
    }

    private fun planGVisor(argv: List<String>, env: Map<String, String>, status: GVisorStatus?): LaunchPlan {
        val spec = ProotArgv.parse(argv) ?: return LaunchPlan.passthrough(argv)
        stateDir.mkdirs(); tmpDir.mkdirs(); bundleRoot.mkdirs()
        val id = "magk-${System.currentTimeMillis().toString(36)}-${counter.incrementAndGet()}"
        val bundle = File(bundleRoot, id).apply { mkdirs() }

        val guestEnv = guestEnvironment(env)
        // Filesystem socket for the magk-* offload tools (abstract sockets do not cross the sandbox).
        val hostSock = env[ENV_OFFLOAD_FS_SOCKET]
        val binds = ArrayList(spec.binds)
        var hostUds = false
        if (!hostSock.isNullOrEmpty()) {
            val dir = File(hostSock).parentFile
            if (dir != null) { binds.add(dir.absolutePath to OFFLOAD_GUEST_DIR); hostUds = true }
            guestEnv["MAGK_OFFLOAD_SOCKET"] = "$OFFLOAD_GUEST_DIR/${File(hostSock).name}"
        }
        // PASST needs the passt binary; without it a `--network=sandbox` rootless sandbox would have no network
        val net = if (settings.networkMode == NetworkMode.PASST && !passt.canExecute()) NetworkMode.HOST else settings.networkMode
        val ownNs = net == NetworkMode.PASST
        File(bundle, "config.json").writeText(OciSpec.build(spec.copy(binds = binds), guestEnv, ownNetNamespace = ownNs))

        val cfg = GVisorConfig(
            runsc = runsc, stateDir = stateDir,
            platform = status?.workingPlatform ?: settings.platform,
            network = net, passtBinary = if (net == NetworkMode.PASST) passt else null, nativeOverlay = settings.nativeOverlay,
        )
        // `runsc --help` is a process launch: run it once, not for every shell. A failed run (empty output)
        // is not cached, otherwise one hiccup would disable every optional flag until the app restarts.
        val caps = capsCache ?: probe.capabilities(runsc).also { c -> if (c.known) capsCache = c }
        val cmd = GVisorCommand.build(cfg, caps, bundle, id, hostUds)
        val hostEnv = GVisorCommand.hostEnv(stateDir, tmpDir).toMutableMap()
        env["PATH"]?.let { hostEnv["PATH"] = it }
        log.i(TAG, "gVisor launch id=$id platform=${cfg.platform.id} net=${net.id}")
        return LaunchPlan(cmd, hostEnv, SandboxEngine.GVISOR) {
            val del = GVisorCommand.deleteCommand(cfg, id)
            runCatching { probe.runnerForCleanup().run(del, hostEnv, 5_000) }
            bundle.deleteRecursively()
        }
    }

    @Volatile private var capsCache: GVisorCapabilities? = null

    /** Removes bundles left behind by a crash/kill. Call at app start. */
    fun sweepStaleBundles(maxAgeMs: Long = 60_000) {
        val now = System.currentTimeMillis()
        bundleRoot.listFiles()?.forEach { if (now - it.lastModified() > maxAgeMs) it.deleteRecursively() }
    }

    companion object {
        private const val TAG = "EngineManager"
        const val RUNSC_LIB = "libgvisor_runsc.so"
        const val PASST_LIB = "libpasst.so"
        const val ENV_OFFLOAD_FS_SOCKET = "MAGK_OFFLOAD_FS_SOCKET"
        const val OFFLOAD_GUEST_DIR = "/run/magk-offload"

        /** Variables that only make sense for the PRoot process itself. */
        private val PROOT_ONLY = setOf("PROOT_TMP_DIR", "PROOT_LOADER", "PROOT_LOADER_32", "PROOT_NO_SECCOMP", "LD_LIBRARY_PATH", "LD_PRELOAD", ENV_OFFLOAD_FS_SOCKET)

        fun guestEnvironment(env: Map<String, String>): MutableMap<String, String> {
            val out = LinkedHashMap<String, String>()
            for ((k, v) in env) if (k !in PROOT_ONLY) out[k] = v
            out.putIfAbsent("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            out.putIfAbsent("HOME", "/root")
            out.putIfAbsent("TERM", "xterm-256color")
            return out
        }
    }
}
