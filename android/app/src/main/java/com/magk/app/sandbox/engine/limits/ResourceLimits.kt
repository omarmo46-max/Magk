package com.magk.app.sandbox.engine.limits

import com.magk.app.sandbox.engine.KeyValueStore

enum class LimitProfile(val id: String) {
    UNLIMITED("unlimited"), LIGHT("light"), BALANCED("balanced"), PERFORMANCE("performance"), CUSTOM("custom");

    companion object {
        val DEFAULT = BALANCED
        fun fromId(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/**
 * Hard limits applied to ONE governed process tree (a shell session or a tool).
 * 0 means "no limit" for every field.
 *
 * @property cpuPercent CPU cap in percent of ONE core (100 = one full core, 400 = four cores).
 * @property memoryMb   resident-memory cap for the whole tree, in MiB.
 * @property maxProcesses cap on the number of processes/threads-as-processes in the tree.
 */
data class ResourceLimits(val cpuPercent: Int = 0, val memoryMb: Int = 0, val maxProcesses: Int = 0) {
    val unlimited: Boolean get() = cpuPercent <= 0 && memoryMb <= 0 && maxProcesses <= 0

    companion object {
        val NONE = ResourceLimits()

        /** Sensible limits for a device with [totalRamMb] and [cores] CPU cores. */
        fun forProfile(profile: LimitProfile, totalRamMb: Long, cores: Int, custom: ResourceLimits = NONE): ResourceLimits {
            val c = cores.coerceAtLeast(1)
            fun mem(fraction: Double, lo: Int, hi: Int) = (totalRamMb * fraction).toInt().coerceIn(lo, hi)
            return when (profile) {
                LimitProfile.UNLIMITED -> NONE
                LimitProfile.LIGHT -> ResourceLimits(100, mem(0.25, 384, 1024), 128)
                LimitProfile.BALANCED -> ResourceLimits((c * 50).coerceAtLeast(100), mem(0.40, 768, 3072), 256)
                LimitProfile.PERFORMANCE -> ResourceLimits((c * 75).coerceAtLeast(100), mem(0.60, 1024, 6144), 512)
                LimitProfile.CUSTOM -> custom
            }
        }
    }
}

class LimitSettings(private val store: KeyValueStore) {
    var profile: LimitProfile
        get() = LimitProfile.fromId(store.getString("limit_profile")) ?: LimitProfile.DEFAULT
        set(v) = store.putString("limit_profile", v.id)

    var custom: ResourceLimits
        get() = ResourceLimits(
            store.getString("limit_cpu")?.toIntOrNull() ?: 0,
            store.getString("limit_mem")?.toIntOrNull() ?: 0,
            store.getString("limit_procs")?.toIntOrNull() ?: 0,
        )
        set(v) {
            store.putString("limit_cpu", v.cpuPercent.toString())
            store.putString("limit_mem", v.memoryMb.toString())
            store.putString("limit_procs", v.maxProcesses.toString())
        }

    /** Thermal throttling and low-memory protection (on by default, independent of the profile). */
    var protectDevice: Boolean
        get() = store.getString("limit_protect") != "0"
        set(v) = store.putString("limit_protect", if (v) "1" else "0")

    fun effective(totalRamMb: Long, cores: Int): ResourceLimits = ResourceLimits.forProfile(profile, totalRamMb, cores, custom)
}
