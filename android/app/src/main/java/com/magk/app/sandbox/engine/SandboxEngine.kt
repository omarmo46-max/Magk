package com.magk.app.sandbox.engine

/**
 * The execution engines the sandbox can run on.
 *
 * - [PROOT]  ptrace-based user-space chroot. Works everywhere, no kernel
 *            features needed, but every system call is traced (slow).
 * - [GVISOR] `runsc` (gVisor): an application kernel running in user space
 *            with its own syscall implementation and network stack. Real
 *            isolation and much cheaper syscalls, but it needs host features
 *            that stock Android may refuse to an app (user namespaces,
 *            seccomp/ptrace policy). [EngineResolver] therefore always keeps
 *            PRoot as the fallback and [GVisorProbe] verifies, on the actual
 *            device, that the engine really boots before it is used.
 *
 * Pure Kotlin (no android.* imports) so it is unit-testable on the JVM.
 */
enum class SandboxEngine(val id: String) {
    PROOT("proot"),
    GVISOR("gvisor");

    companion object {
        val DEFAULT = PROOT
        fun fromId(id: String?): SandboxEngine? = entries.firstOrNull { it.id == id }
    }
}

/** gVisor interception platform (`runsc --platform`). */
enum class GVisorPlatform(val id: String) {
    /** Default upstream platform: seccomp SIGSYS traps, no ptrace/KVM needed. */
    SYSTRAP("systrap"),
    /** ptrace-based; slower, works where systrap's seccomp filter is refused. */
    PTRACE("ptrace"),
    /** Hardware virtualisation; needs /dev/kvm (virtually never on a phone app). */
    KVM("kvm");

    companion object {
        val DEFAULT = SYSTRAP
        fun fromId(id: String?): GVisorPlatform? = entries.firstOrNull { it.id == id }
    }
}

/** Where networking of a sandboxed session is provided from. */
enum class NetworkMode(val id: String) {
    /** Share the app's network (PRoot default). Proxy settings of the app apply. */
    HOST("host"),
    /** Session-private loopback address + app-managed port forwards. Works on every engine. */
    VIRTUAL("virtual"),
    /**
     * gVisor's own sandbox network (netstack) reached through passt: private
     * address 10.0.2.15, outbound IPv4 for a rootless sandbox. Experimental;
     * needs gVisor READY, a bundled passt binary and a device that allows it.
     */
    PASST("passt");

    companion object {
        val DEFAULT = HOST
        // "slirp" was the id of an earlier design; keep old saved settings meaningful
        fun fromId(id: String?): NetworkMode? = if (id == "slirp") PASST else entries.firstOrNull { it.id == id }
    }
}

/** Minimal logging seam so the core has no dependency on android.util.Log. */
interface EngineLog {
    fun i(tag: String, msg: String)
    fun w(tag: String, msg: String)

    object None : EngineLog {
        override fun i(tag: String, msg: String) {}
        override fun w(tag: String, msg: String) {}
    }
}
