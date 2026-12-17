package com.magk.app.sandbox.engine.limits

/** Decisions of the resource governor, kept free of I/O so they can be tested exactly. */
object GovernorPolicy {
    const val MIN_DUTY = 0.05

    /**
     * Duty-cycle controller for CPU throttling: the fraction of time the tree
     * is allowed to run (SIGCONT) versus held (SIGSTOP).
     * [measuredPct] is the CPU % actually consumed over the last window,
     * [limitPct] the cap, both in "percent of one core".
     */
    fun nextDuty(duty: Double, measuredPct: Double, limitPct: Double): Double {
        if (limitPct <= 0) return 1.0
        return when {
            measuredPct > limitPct * 1.05 -> (duty * (limitPct / measuredPct)).coerceIn(MIN_DUTY, 1.0)
            measuredPct < limitPct * 0.90 && duty < 1.0 -> (duty * 1.15 + 0.01).coerceAtMost(1.0)
            else -> duty
        }
    }

    /** Android PowerManager thermal status → factor applied to the CPU cap. */
    fun thermalScale(status: Int): Double = when {
        status <= 1 -> 1.0
        status == 2 -> 0.70   // MODERATE
        status == 3 -> 0.50   // SEVERE
        status == 4 -> 0.30   // CRITICAL
        else -> 0.15          // EMERGENCY / SHUTDOWN
    }

    enum class MemoryLevel { OK, WARN, OVER }

    fun memoryLevel(rssMb: Long, limitMb: Int): MemoryLevel = when {
        limitMb <= 0 -> MemoryLevel.OK
        rssMb >= limitMb -> MemoryLevel.OVER
        rssMb >= limitMb * 0.85 -> MemoryLevel.WARN
        else -> MemoryLevel.OK
    }

    /** The process to kill when a tree is over its memory cap: the one holding the most memory. */
    fun pickMemoryVictim(tree: List<ProcStat>): ProcStat? = tree.filter { it.state != 'Z' }.maxByOrNull { it.rssPages }

    /** Processes beyond [max] (newest pids first) to remove when a tree grows too many processes. */
    fun excessProcesses(tree: List<ProcStat>, max: Int): List<ProcStat> =
        if (max <= 0 || tree.size <= max) emptyList() else tree.sortedByDescending { it.pid }.take(tree.size - max)
}
