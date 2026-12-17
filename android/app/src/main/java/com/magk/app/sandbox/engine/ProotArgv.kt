package com.magk.app.sandbox.engine

/**
 * Engine-neutral description of one sandboxed process, recovered from the
 * argv the existing launchers already build for PRoot.
 *
 * Magk has four launchers (PRootKernel, PersistentShell, FreshProcessShell,
 * TerminalSession). Rather than teach each one a second command format, they
 * keep building the PRoot line and [EngineLauncher] translates it for the
 * selected engine at the single point where the process is started. That keeps
 * every existing behaviour (mounts, per-session binds, workdir, the guest
 * command) identical on both engines.
 */
data class SandboxSpec(
    val rootfs: String,
    val workdir: String,
    /** (hostPath, guestPath) bind mounts, pseudo-filesystems (/dev /proc /sys) removed. */
    val binds: List<Pair<String, String>>,
    val fakeRoot: Boolean,
    /** The guest command line, e.g. ["/bin/sh", "-c", "ls"]. */
    val guestArgv: List<String>,
)

object ProotArgv {
    /** Pseudo filesystems every engine provides itself. */
    private val PSEUDO = setOf("/dev", "/proc", "/sys")

    /** PRoot options that consume the next token as their value. */
    private val VALUE_FLAGS = setOf("-r", "-b", "-w", "-R", "-B", "-q", "-S", "-k", "-i", "-u", "-g", "--rootfs", "--bind", "--mount", "--cwd", "--pwd", "--qemu", "--kernel-release", "--change-id")

    /**
     * Parses `[proot, options..., guest-command...]`. Returns null when [argv]
     * has no root filesystem or no guest command (then the caller must leave
     * the command untouched).
     */
    fun parse(argv: List<String>): SandboxSpec? {
        if (argv.size < 2) return null
        var rootfs: String? = null
        var workdir = "/"
        var fakeRoot = false
        val binds = ArrayList<Pair<String, String>>()
        var i = 1
        while (i < argv.size) {
            val a = argv[i]
            when {
                a == "-0" -> { fakeRoot = true; i++ }
                a == "-r" || a == "-R" || a == "--rootfs" -> { rootfs = argv.getOrNull(i + 1) ?: return null; i += 2 }
                a == "-w" || a == "--cwd" || a == "--pwd" -> { workdir = argv.getOrNull(i + 1) ?: return null; i += 2 }
                a == "-b" || a == "-B" || a == "--bind" || a == "--mount" -> {
                    val spec = argv.getOrNull(i + 1) ?: return null
                    parseBind(spec)?.let { if (it.second !in PSEUDO) binds.add(it) }
                    i += 2
                }
                a in VALUE_FLAGS -> i += 2
                a.startsWith("-") && a.length > 1 -> i++        // --link2symlink, --fake-netlink, --xnet=..., ...
                else -> break                                   // first guest argument
            }
        }
        val root = rootfs ?: return null
        if (i >= argv.size) return null
        return SandboxSpec(root, workdir, binds, fakeRoot, argv.subList(i, argv.size).toList())
    }

    /** `host:guest` or a single `path` (same path on both sides). Escaped colons (`\:`) are honoured. */
    fun parseBind(spec: String): Pair<String, String>? {
        if (spec.isEmpty()) return null
        var idx = -1
        var k = 0
        while (k < spec.length) {
            if (spec[k] == '\\') { k += 2; continue }
            if (spec[k] == ':') { idx = k; break }
            k++
        }
        return if (idx < 0) {
            val p = spec.replace("\\:", ":")
            p to p
        } else {
            spec.substring(0, idx).replace("\\:", ":") to spec.substring(idx + 1).replace("\\:", ":")
        }
    }
}
