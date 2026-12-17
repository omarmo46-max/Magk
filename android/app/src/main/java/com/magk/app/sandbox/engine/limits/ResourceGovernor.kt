package com.magk.app.sandbox.engine.limits

import java.util.concurrent.ConcurrentHashMap

fun interface Signaler { fun send(pid: Int, signal: Int) }

enum class GovernorEventKind { MEMORY_KILL, SYSTEM_LOW_MEMORY_KILL, PROCESS_LIMIT_KILL, THERMAL_THROTTLE, THERMAL_RECOVERED }

data class GovernorEvent(val kind: GovernorEventKind, val sessionLabel: String, val detail: String, val atMs: Long)

/** Live numbers for the UI. */
data class RootUsage(
    val id: String, val label: String, val pid: Int,
    val rssMb: Long, val cpuPercent: Double, val processes: Int,
    val throttled: Boolean, val duty: Double,
)

/**
 * Userspace stand-in for cgroups: hard limits on CPU, memory and process count
 * of every governed process tree, without root.
 *
 *  - CPU: duty-cycled SIGSTOP/SIGCONT over the whole tree, steered by a
 *    feedback controller ([GovernorPolicy.nextDuty]) so the long-run average
 *    matches the cap. Also scaled down when the phone reports thermal stress.
 *  - Memory: tree RSS is sampled; over the cap, the biggest process is killed
 *    *by us* (with an explanatory event) rather than letting Android's
 *    low-memory killer take the whole app. The same is done when the device
 *    itself runs critically low on memory.
 *  - Processes: runaway forks are cut back to the cap.
 *
 * Time, /proc and signals are injected, so tests drive it deterministically
 * through [tick].
 */
class ResourceGovernor(
    private val proc: ProcSource,
    private val signaler: Signaler,
    private val limits: () -> ResourceLimits,
    private val protectDevice: () -> Boolean = { true },
    private val thermalStatus: () -> Int = { 0 },
    private val availableMemoryMb: () -> Long = { Long.MAX_VALUE },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onEvent: (GovernorEvent) -> Unit = {},
    private val pageSizeBytes: Long = 4096,
    private val clockTicksPerSec: Long = 100,
    /** Below this much free system memory the biggest governed tree is cut back. */
    private val lowMemoryFloorMb: Long = 200,
    /** false: no scheduling thread is ever started; the caller drives [tick] and [slice] (tests). */
    private val autoStart: Boolean = true,
) {
    private class Root(val id: String, val label: String, val pid: Int) {
        var lastTicks = -1L
        var lastAtMs = 0L
        var cpuPct = 0.0
        var rssMb = 0L
        var procs = 0
        var duty = 1.0
        /** True while this tree is held with SIGSTOP. Guarded by `synchronized(this)`. */
        var stopped = false
        /** Exactly the pids that were sent SIGSTOP, so exactly those get SIGCONT even if the tree changed or the root died. */
        var stoppedPids: List<Int> = emptyList()
        /** Set once the root is no longer governed; nothing may be stopped after that. */
        var released = false
        var tree: List<Int> = listOf(pid)
        var lastSystemKillMs = 0L
    }

    private val roots = ConcurrentHashMap<String, Root>()
    @Volatile private var thread: Thread? = null
    @Volatile private var lastThermalThrottled = false

    fun attach(id: String, pid: Int, label: String) {
        if (pid <= 0) return
        roots[id] = Root(id, label, pid)
        ensureThread()
    }

    /** Stops governing [id] and makes sure nothing it held stays frozen. */
    fun detach(id: String) {
        val r = roots.remove(id) ?: return
        release(r)
    }

    /**
     * Stops governing [r] for good and resumes everything this governor froze.
     * Atomic with the duty cycle: a slice running on the governor thread at the
     * same moment can no longer freeze the tree after it was released.
     */
    private fun release(r: Root) {
        synchronized(r) { r.released = true; thaw(r) }
    }

    /** Resumes whatever is frozen, but keeps governing (used when the scheduling thread ends). */
    private fun thaw(r: Root) {
        synchronized(r) {
            if (r.stopped) {
                r.stoppedPids.forEach { signaler.send(it, SIGCONT) }
                r.stopped = false
                r.stoppedPids = emptyList()
            }
        }
    }

    fun usage(): List<RootUsage> = roots.values.map {
        RootUsage(it.id, it.label, it.pid, it.rssMb, it.cpuPct, it.procs, it.duty < 0.999, it.duty)
    }

    fun shutdown() {
        thread?.interrupt(); thread = null
        roots.keys.toList().forEach { detach(it) }
    }

    // ---- scheduling thread -------------------------------------------------

    private fun ensureThread() {
        if (!autoStart || thread?.isAlive == true) return
        synchronized(this) {
            if (thread?.isAlive == true) return
            thread = Thread({
                var lastSample = 0L
                try {
                    while (!Thread.currentThread().isInterrupted) {
                        if (roots.isEmpty()) { Thread.sleep(500); continue }
                        val now = nowMs()
                        if (now - lastSample >= SAMPLE_MS) { lastSample = now; sample() }
                        applyDutyCycle(now)
                        Thread.sleep(SLICE_MS)
                    }
                } catch (_: InterruptedException) {
                } finally {
                    roots.values.forEach { thaw(it) }
                }
            }, "magk-governor").apply { isDaemon = true; start() }
        }
    }

    /** One sampling pass (public for tests): measure, enforce memory/process limits, adjust CPU duty. */
    fun tick() { sample(); applyDutyCycle(nowMs()) }

    /** Only the SIGSTOP/SIGCONT duty-cycle step (what the thread does every 20 ms). For tests. */
    fun slice() = applyDutyCycle(nowMs())

    private fun sample() {
        val lim = limits()
        val all = scanAll()
        val now = nowMs()
        val thermal = if (protectDevice()) GovernorPolicy.thermalScale(thermalStatus()) else 1.0
        if (thermal < 1.0 != lastThermalThrottled) {
            lastThermalThrottled = thermal < 1.0
            onEvent(GovernorEvent(
                if (lastThermalThrottled) GovernorEventKind.THERMAL_THROTTLE else GovernorEventKind.THERMAL_RECOVERED,
                "", "device thermal status ${thermalStatus()}, CPU cap x${"%.2f".format(thermal)}", now,
            ))
        }
        val cpuCap = if (lim.cpuPercent > 0) lim.cpuPercent * thermal
                     else if (thermal < 1.0) THERMAL_ONLY_CAP * thermal else 0.0

        var biggest: Root? = null
        for (r in roots.values) {
            val tree = ProcTree.subtree(r.pid, all)
            if (tree.isEmpty()) {
                // The root is gone. Children that were frozen at that moment are orphans now and
                // would never be looked at again, so they are resumed here, not left stopped forever.
                roots.remove(r.id); release(r); continue
            }
            r.tree = tree.map { it.pid }
            r.procs = tree.size
            r.rssMb = tree.sumOf { it.rssPages } * pageSizeBytes / (1024 * 1024)
            val ticks = tree.sumOf { it.cpuTicks + it.childTicks }
            if (r.lastTicks >= 0 && now > r.lastAtMs) {
                val dTicks = (ticks - r.lastTicks).coerceAtLeast(0)
                r.cpuPct = dTicks * 100.0 * 1000.0 / (clockTicksPerSec * (now - r.lastAtMs))
            }
            r.lastTicks = ticks; r.lastAtMs = now
            r.duty = GovernorPolicy.nextDuty(r.duty, r.cpuPct, cpuCap)
            if (biggest == null || r.rssMb > biggest.rssMb) biggest = r

            // memory cap
            if (GovernorPolicy.memoryLevel(r.rssMb, lim.memoryMb) == GovernorPolicy.MemoryLevel.OVER) {
                GovernorPolicy.pickMemoryVictim(tree)?.let { v ->
                    kill(r, v, GovernorEventKind.MEMORY_KILL, "tree used ${r.rssMb} MB, limit ${lim.memoryMb} MB")
                }
            }
            // process cap
            val excess = GovernorPolicy.excessProcesses(tree, lim.maxProcesses)
            if (excess.isNotEmpty()) {
                excess.forEach { signaler.send(it.pid, SIGKILL) }
                onEvent(GovernorEvent(GovernorEventKind.PROCESS_LIMIT_KILL, r.label, "${excess.size} process(es) over the limit of ${lim.maxProcesses}", now))
            }
        }

        // device-wide memory emergency: protect the app from Android's low-memory killer
        if (protectDevice() && availableMemoryMb() < lowMemoryFloorMb) {
            biggest?.let { r ->
                if (now - r.lastSystemKillMs > SYSTEM_KILL_COOLDOWN_MS) {
                    val tree = ProcTree.subtree(r.pid, all)
                    GovernorPolicy.pickMemoryVictim(tree)?.let { v ->
                        r.lastSystemKillMs = now
                        kill(r, v, GovernorEventKind.SYSTEM_LOW_MEMORY_KILL, "device is low on memory (${availableMemoryMb()} MB free)")
                    }
                }
            }
        }
    }

    private fun kill(r: Root, v: ProcStat, kind: GovernorEventKind, why: String) {
        signaler.send(v.pid, SIGKILL)
        onEvent(GovernorEvent(kind, r.label, "killed pid ${v.pid} (${v.rssPages * pageSizeBytes / (1024 * 1024)} MB): $why", nowMs()))
    }

    private fun applyDutyCycle(now: Long) {
        var all: List<ProcStat>? = null
        for (r in roots.values) {
            val shouldRun = r.duty >= 0.999 || (now % PERIOD_MS) < r.duty * PERIOD_MS
            synchronized(r) {
                if (r.released) return@synchronized
                if (shouldRun && r.stopped) {
                    r.stoppedPids.forEach { signaler.send(it, SIGCONT) }
                    r.stopped = false; r.stoppedPids = emptyList()
                } else if (!shouldRun && !r.stopped) {
                    // The tree measured at the last sample can be up to SAMPLE_MS old, and anything forked
                    // since then (a build spawning compilers) is not in it and would keep running through
                    // the stop phase. Re-read the tree once per period, only on the way into the stop phase.
                    val scanned = all ?: scanAll().also { all = it }
                    val fresh = ProcTree.subtree(r.pid, scanned).map { it.pid }
                    if (fresh.isNotEmpty()) r.tree = fresh
                    val pids = r.tree
                    pids.forEach { signaler.send(it, SIGSTOP) }
                    r.stoppedPids = pids; r.stopped = true
                }
            }
        }
    }

    private fun scanAll(): List<ProcStat> = proc.listPids().mapNotNull { proc.stat(it) }

    companion object {
        const val SIGKILL = 9
        const val SIGSTOP = 19
        const val SIGCONT = 18
        private const val SAMPLE_MS = 500L
        private const val SLICE_MS = 20L
        private const val PERIOD_MS = 100L
        private const val SYSTEM_KILL_COOLDOWN_MS = 3_000L
        /** When a device is hot but the user set no CPU cap, throttle relative to this (4 cores). */
        private const val THERMAL_ONLY_CAP = 400.0
    }
}
