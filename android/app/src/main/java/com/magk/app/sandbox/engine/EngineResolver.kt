package com.magk.app.sandbox.engine

/** Outcome of choosing which engine a new process uses. */
data class EngineDecision(
    val requested: SandboxEngine,
    val effective: SandboxEngine,
    /** Human-readable reason, shown in the Engine screen and logs. */
    val reason: String,
) {
    val fellBack: Boolean get() = requested != effective
}

/**
 * Pure decision table. The user's choice is honoured whenever it can work;
 * when it cannot, PRoot (which has no host requirements) is used so a shell
 * always starts, and the reason says why.
 */
object EngineResolver {
    fun resolve(requested: SandboxEngine, allowFallback: Boolean, gvisor: GVisorStatus?): EngineDecision = when (requested) {
        SandboxEngine.PROOT -> EngineDecision(requested, SandboxEngine.PROOT, "PRoot selected")
        SandboxEngine.GVISOR -> when {
            gvisor != null && gvisor.ready -> EngineDecision(requested, SandboxEngine.GVISOR, "gVisor ready: ${gvisor.detail}")
            allowFallback -> EngineDecision(
                requested, SandboxEngine.PROOT,
                "gVisor unavailable (${gvisor?.detail ?: "not checked yet"}); using PRoot",
            )
            else -> EngineDecision(requested, SandboxEngine.GVISOR, "gVisor forced (fallback disabled): ${gvisor?.detail ?: "not checked yet"}")
        }
    }
}
