package com.magk.app.sandbox.engine

import java.io.File
import java.util.concurrent.TimeUnit

/** Result of running an external process (used so the probe can be tested with a fake). */
data class RunResult(val exitCode: Int, val output: String, val timedOut: Boolean = false)

fun interface ProcessRunner {
    fun run(argv: List<String>, env: Map<String, String>, timeoutMs: Long): RunResult

    object System : ProcessRunner {
        override fun run(argv: List<String>, env: Map<String, String>, timeoutMs: Long): RunResult = try {
            // Runtime.exec rather than ProcessBuilder: these are short-lived helper binaries (runsc probe),
            // not agent shells, so they stay outside the SpawnSignalMask/engine launch path on purpose.
            val merged = HashMap<String, String>(java.lang.System.getenv()).apply { putAll(env) }
            val p = Runtime.getRuntime().exec(argv.toTypedArray(), merged.map { "${it.key}=${it.value}" }.toTypedArray())
            val sb = StringBuffer()
            fun drain(s: java.io.InputStream) = Thread {
                runCatching { s.bufferedReader().forEachLine { if (sb.length < 16_000) sb.append(it).append('\n') } }
            }.apply { isDaemon = true; start() }
            val t1 = drain(p.inputStream); val t2 = drain(p.errorStream)
            runCatching { p.outputStream.close() }
            val done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!done) {
                p.destroyForcibly()
                t1.join(500); t2.join(500)
                RunResult(-1, sb.toString(), timedOut = true)
            } else {
                t1.join(1000); t2.join(1000)
                RunResult(p.exitValue(), sb.toString())
            }
        } catch (t: Throwable) {
            RunResult(-1, "${t.javaClass.simpleName}: ${t.message}")
        }
    }
}

/** Static configuration of a gVisor installation inside the app. */
data class GVisorConfig(
    val runsc: File,
    /** `runsc --root`: container state directory (must be app-writable). */
    val stateDir: File,
    val platform: GVisorPlatform = GVisorPlatform.DEFAULT,
    val network: NetworkMode = NetworkMode.HOST,
    /** passt executable for [NetworkMode.PASST] (`runsc --passt-binary`). */
    val passtBinary: File? = null,
    /** Use gVisor's own overlay (rootfs writes go to a backing file) instead of writing through. */
    val nativeOverlay: Boolean = false,
    /** Extra flags the user asked for (already validated). */
    val extraFlags: List<String> = emptyList(),
)

/** Flags `runsc --help` lists, so we never pass an option an older/newer runsc rejects. */
class GVisorCapabilities(private val helpText: String) {
    fun supports(flag: String): Boolean = helpText.contains(flag)

    /** False when `runsc --help` printed nothing (it failed or timed out); such a result must not be remembered. */
    val known: Boolean get() = helpText.isNotBlank()

    companion object {
        const val OVERLAY2 = "-overlay2"
        const val HOST_UDS = "-host-uds"
        const val IGNORE_CGROUPS = "-ignore-cgroups"
        const val ROOTLESS = "-rootless"
        const val FILE_ACCESS = "-file-access"
        const val PLATFORM = "-platform"
        const val NETWORK = "-network"
        const val PASST_BINARY = "-passt-binary"
    }
}

object GVisorCommand {
    /**
     * `runsc [global flags] run --bundle <dir> <id>`.
     *
     * Global flags are only added when [caps] lists them.
     */
    fun build(cfg: GVisorConfig, caps: GVisorCapabilities, bundleDir: File, containerId: String, hostUds: Boolean): List<String> {
        val a = ArrayList<String>()
        a += cfg.runsc.absolutePath
        a += "--root=${cfg.stateDir.absolutePath}"
        if (caps.supports(GVisorCapabilities.ROOTLESS)) a += "--rootless"
        if (caps.supports(GVisorCapabilities.IGNORE_CGROUPS)) a += "--ignore-cgroups"
        if (caps.supports(GVisorCapabilities.PLATFORM)) a += "--platform=${cfg.platform.id}"
        // `shared` lets the app change the rootfs under a running sandbox, but runsc rejects it together
        // with its own overlay ("overlay flag is incompatible with shared file access"), so the native
        // overlay mode uses the default (exclusive) file access.
        if (caps.supports(GVisorCapabilities.FILE_ACCESS) && !cfg.nativeOverlay) a += "--file-access=shared"
        a += "--network=" + when (cfg.network) {
            NetworkMode.HOST, NetworkMode.VIRTUAL -> "host"
            NetworkMode.PASST -> "sandbox"
        }
        if (cfg.network == NetworkMode.PASST && cfg.passtBinary != null && caps.supports(GVisorCapabilities.PASST_BINARY)) {
            a += "--passt-binary=${cfg.passtBinary.absolutePath}"
        }
        if (hostUds && caps.supports(GVisorCapabilities.HOST_UDS)) a += "--host-uds=open"
        if (caps.supports(GVisorCapabilities.OVERLAY2)) {
            a += if (cfg.nativeOverlay) "--overlay2=root:self" else "--overlay2=none"
        }
        a += cfg.extraFlags
        a += "run"
        a += "--bundle=${bundleDir.absolutePath}"
        a += containerId
        return a
    }

    fun deleteCommand(cfg: GVisorConfig, containerId: String): List<String> =
        listOf(cfg.runsc.absolutePath, "--root=${cfg.stateDir.absolutePath}", "delete", "--force", containerId)

    /** Environment of the runsc process itself (not the guest). */
    fun hostEnv(stateDir: File, tmpDir: File): Map<String, String> = mapOf(
        "TMPDIR" to tmpDir.absolutePath,
        "XDG_RUNTIME_DIR" to stateDir.absolutePath,
        "HOME" to stateDir.absolutePath,
    )
}

enum class GVisorState {
    /** No runsc binary shipped in this build. */
    NOT_INSTALLED,
    /** Binary present but cannot be executed (permissions / wrong ABI). */
    NOT_EXECUTABLE,
    /** Executes, but the sandbox itself refuses to boot on this device. */
    UNSUPPORTED_HOST,
    /** A real container ran `true` successfully. */
    READY,
}

data class GVisorStatus(
    val state: GVisorState,
    val detail: String,
    val version: String? = null,
    /** Platform that actually worked in the smoke test (may differ from the preferred one). */
    val workingPlatform: GVisorPlatform? = null,
) {
    val ready: Boolean get() = state == GVisorState.READY
}

/**
 * Decides, on the real device, whether gVisor can be used.
 *
 * It does not trust "the binary exists": it executes a throw-away container.
 * Platforms are tried in order (preferred first), so a device that refuses
 * systrap's seccomp filter but allows ptrace still gets a working gVisor.
 * Every failure keeps the runsc output so the UI can show why.
 */
class GVisorProbe(
    private val runner: ProcessRunner = ProcessRunner.System,
    private val log: EngineLog = EngineLog.None,
) {
    fun runnerForCleanup(): ProcessRunner = runner

    fun capabilities(runsc: File): GVisorCapabilities {
        // `runsc --help` lists global flags; `-flag` spelling is stable across versions.
        val r = runner.run(listOf(runsc.absolutePath, "--help"), emptyMap(), 5_000)
        return GVisorCapabilities(r.output)
    }

    fun probe(
        runsc: File,
        stateDir: File,
        tmpDir: File,
        smokeRootfs: File,
        preferred: GVisorPlatform,
        bundleRoot: File,
    ): GVisorStatus {
        if (!runsc.exists()) return GVisorStatus(GVisorState.NOT_INSTALLED, "runsc is not bundled in this build")
        if (!runsc.canExecute()) return GVisorStatus(GVisorState.NOT_EXECUTABLE, "runsc is not executable: ${runsc.absolutePath}")
        stateDir.mkdirs(); tmpDir.mkdirs(); bundleRoot.mkdirs()

        val v = runner.run(listOf(runsc.absolutePath, "--version"), emptyMap(), 5_000)
        if (v.exitCode != 0) {
            return GVisorStatus(GVisorState.NOT_EXECUTABLE, "runsc --version failed (${v.exitCode}): ${v.output.trim().take(300)}")
        }
        val version = v.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        val caps = capabilities(runsc)
        val env = GVisorCommand.hostEnv(stateDir, tmpDir)

        val order = listOf(preferred) + GVisorPlatform.entries.filter { it != preferred && it != GVisorPlatform.KVM }
        var lastDetail = "no platform tried"
        for (platform in order) {
            val id = "probe-${platform.id}-${System.nanoTime() and 0xffffff}"
            val bundle = File(bundleRoot, id).apply { mkdirs() }
            val spec = SandboxSpec(smokeRootfs.absolutePath, "/", emptyList(), true, listOf("/bin/true"))
            File(bundle, "config.json").writeText(OciSpec.build(spec, mapOf("PATH" to "/usr/bin:/bin")))
            val cfg = GVisorConfig(runsc, stateDir, platform, NetworkMode.HOST)
            val cmd = GVisorCommand.build(cfg, caps, bundle, id, hostUds = false)
            val res = runner.run(cmd, env, 20_000)
            runner.run(GVisorCommand.deleteCommand(cfg, id), env, 5_000)
            bundle.deleteRecursively()
            if (res.exitCode == 0 && !res.timedOut) {
                log.i(TAG, "gVisor ready on platform ${platform.id} ($version)")
                return GVisorStatus(GVisorState.READY, "gVisor booted a container using the ${platform.id} platform", version, platform)
            }
            lastDetail = "${platform.id}: " + if (res.timedOut) "timed out" else "exit ${res.exitCode}: ${res.output.trim().lines().takeLast(4).joinToString(" | ").take(400)}"
            log.w(TAG, "gVisor probe failed on $lastDetail")
        }
        return GVisorStatus(GVisorState.UNSUPPORTED_HOST, "This device refused to start a gVisor sandbox. Last error — $lastDetail", version)
    }

    private companion object { const val TAG = "GVisorProbe" }
}
