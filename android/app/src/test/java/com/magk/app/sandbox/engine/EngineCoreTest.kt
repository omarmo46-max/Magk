package com.magk.app.sandbox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EngineCoreTest {
    private val prootLine = listOf(
        "/lib/libproot.so", "-0", "--link2symlink", "-r", "/data/rootfs", "-b", "/dev", "-b", "/proc", "-b", "/sys", "-w", "/root",
        "-b", "/data/mem:/var/magk/memory", "--native-offload=sock:a,b", "--fake-netlink", "/bin/sh", "-c", "echo hi; ls -b",
    )

    @Test fun `proot argv is recovered without losing mounts or the guest command`() {
        val s = ProotArgv.parse(prootLine)!!
        assertEquals("/data/rootfs", s.rootfs)
        assertEquals("/root", s.workdir)
        assertTrue(s.fakeRoot)
        assertEquals(listOf("/data/mem" to "/var/magk/memory"), s.binds) // /dev /proc /sys are provided by the engine
        assertEquals(listOf("/bin/sh", "-c", "echo hi; ls -b"), s.guestArgv) // guest flags are not mistaken for proot flags
    }

    @Test fun `argv without a rootfs or command is rejected`() {
        assertNull(ProotArgv.parse(listOf("p", "/bin/sh")))
        assertNull(ProotArgv.parse(listOf("p", "-r", "/r")))
    }

    @Test fun `escaped colons in bind paths`() {
        assertEquals("/a:b" to "/c", ProotArgv.parseBind("/a\\:b:/c"))
        assertEquals("/x" to "/x", ProotArgv.parseBind("/x"))
    }

    @Test fun `oci spec carries args env mounts and escapes json`() {
        val json = OciSpec.build(ProotArgv.parse(prootLine)!!, mapOf("A" to "x\"y\n", "PATH" to "/bin"), maxProcesses = 64)
        assertTrue(json.contains("\"args\":[\"/bin/sh\",\"-c\",\"echo hi; ls -b\"]"))
        assertTrue(json.contains("A=x\\\"y\\n"))
        assertTrue(json.contains("RLIMIT_NPROC"))
        assertTrue(json.contains("\"destination\":\"/var/magk/memory\""))
        assertFalse(json.contains("\"network\""))
        assertTrue(OciSpec.build(ProotArgv.parse(prootLine)!!, emptyMap(), ownNetNamespace = true).contains("\"network\""))
    }

    private val ready = GVisorStatus(GVisorState.READY, "ok", "v", GVisorPlatform.PTRACE)
    private val bad = GVisorStatus(GVisorState.UNSUPPORTED_HOST, "denied")

    @Test fun `resolver honours gvisor only when it works`() {
        assertEquals(SandboxEngine.PROOT, EngineResolver.resolve(SandboxEngine.PROOT, true, ready).effective)
        assertEquals(SandboxEngine.GVISOR, EngineResolver.resolve(SandboxEngine.GVISOR, true, ready).effective)
        val fb = EngineResolver.resolve(SandboxEngine.GVISOR, true, bad)
        assertEquals(SandboxEngine.PROOT, fb.effective); assertTrue(fb.fellBack)
        assertEquals(SandboxEngine.PROOT, EngineResolver.resolve(SandboxEngine.GVISOR, true, null).effective)
        assertEquals(SandboxEngine.GVISOR, EngineResolver.resolve(SandboxEngine.GVISOR, false, bad).effective)
    }

    @Test fun `gvisor command only uses flags the binary lists`() {
        val tmp = Files.createTempDirectory("gv").toFile()
        val runsc = File(tmp, "runsc")
        val cfg = GVisorConfig(runsc, File(tmp, "st"), GVisorPlatform.PTRACE, NetworkMode.HOST, nativeOverlay = true)
        val all = GVisorCapabilities("-rootless -ignore-cgroups -platform -network -overlay2 -host-uds -file-access")
        val cmd = GVisorCommand.build(cfg, all, File(tmp, "b"), "id1", hostUds = true)
        assertTrue(cmd.containsAll(listOf("--rootless", "--platform=ptrace", "--network=host", "--host-uds=open", "--overlay2=root:self")))
        assertEquals(listOf("run", "--bundle=${File(tmp, "b").absolutePath}", "id1"), cmd.takeLast(3))
        val none = GVisorCommand.build(cfg, GVisorCapabilities(""), File(tmp, "b"), "id2", hostUds = true)
        assertTrue(none.none { it.startsWith("--rootless") || it.startsWith("--overlay2") || it.startsWith("--platform") })
    }

    private fun fakeRunner() = ProcessRunner { argv, _, _ ->
        when {
            argv.contains("--version") -> RunResult(0, "runsc version release-x\n")
            argv.contains("--help") -> RunResult(0, "-platform -rootless")
            argv.contains("delete") -> RunResult(0, "")
            argv.contains("--platform=systrap") -> RunResult(1, "operation not permitted: seccomp")
            argv.contains("--platform=ptrace") -> RunResult(0, "")
            else -> RunResult(1, "?")
        }
    }

    @Test fun `probe falls through platforms and cleans up after itself`() {
        val tmp = Files.createTempDirectory("gv").toFile()
        val runsc = File(tmp, "runsc").apply { writeText("x"); setExecutable(true) }
        val st = GVisorProbe(fakeRunner()).probe(runsc, File(tmp, "s"), File(tmp, "t"), File(tmp, "rootfs").apply { mkdirs() }, GVisorPlatform.SYSTRAP, File(tmp, "bundles"))
        assertTrue(st.ready); assertEquals(GVisorPlatform.PTRACE, st.workingPlatform)
        assertTrue(File(tmp, "bundles").list().isNullOrEmpty())
    }

    @Test fun `probe reports why the device refused`() {
        val tmp = Files.createTempDirectory("gv").toFile()
        val runsc = File(tmp, "runsc").apply { writeText("x"); setExecutable(true) }
        val runner = ProcessRunner { a, _, _ -> if (a.contains("--version")) RunResult(0, "v") else if (a.contains("--help")) RunResult(0, "") else RunResult(1, "EPERM unshare") }
        val st = GVisorProbe(runner).probe(runsc, File(tmp, "s"), File(tmp, "t"), File(tmp, "r").apply { mkdirs() }, GVisorPlatform.SYSTRAP, File(tmp, "b"))
        assertEquals(GVisorState.UNSUPPORTED_HOST, st.state); assertTrue(st.detail.contains("EPERM"))
        assertEquals(GVisorState.NOT_INSTALLED, GVisorProbe(runner).probe(File(tmp, "nope"), File(tmp, "s"), File(tmp, "t"), File(tmp, "r"), GVisorPlatform.SYSTRAP, File(tmp, "b")).state)
    }

    @Test fun `manager keeps proot unless gvisor is selected and proven`() {
        val tmp = Files.createTempDirectory("gv").toFile()
        val lib = File(tmp, "lib").apply { mkdirs() }
        File(lib, EngineManager.RUNSC_LIB).apply { writeText("x"); setExecutable(true) }
        val rootfs = File(tmp, "rootfs").apply { mkdirs() }
        val settings = EngineSettings(MemoryStore())
        val mgr = EngineManager(File(tmp, "files"), lib, { rootfs }, settings, "fp", GVisorProbe(fakeRunner()))
        val orig = listOf("/lib/libproot.so", "-0", "-r", rootfs.absolutePath, "-b", "/dev", "-w", "/root", "/bin/sh", "-c", "id")

        assertEquals(orig, mgr.plan(orig, mapOf("A" to "1")).argv)           // default: untouched
        settings.engine = SandboxEngine.GVISOR
        assertEquals(SandboxEngine.PROOT, mgr.plan(orig, emptyMap()).engine)  // not probed yet: fall back, never block
        assertTrue(mgr.probeNow().ready)
        val plan = mgr.plan(orig, mapOf("A" to "1", "PROOT_TMP_DIR" to "/x", "LD_LIBRARY_PATH" to "/y"))
        assertEquals(SandboxEngine.GVISOR, plan.engine)
        assertNotNull(plan.env)
        val cfg = File(File(mgr.bundleRoot, plan.argv.last()), "config.json").readText()
        assertTrue(cfg.contains("A=1")); assertFalse(cfg.contains("PROOT_TMP_DIR")); assertFalse(cfg.contains("LD_LIBRARY_PATH"))
        plan.cleanup(); plan.cleanup()
        assertFalse(File(mgr.bundleRoot, plan.argv.last()).exists())

        val fs = mgr.plan(orig, mapOf(EngineManager.ENV_OFFLOAD_FS_SOCKET to "/data/x/off/sock"))
        val c2 = File(File(mgr.bundleRoot, fs.argv.last()), "config.json").readText()
        assertTrue(c2.contains("MAGK_OFFLOAD_SOCKET=/run/magk-offload/sock")); assertTrue(c2.contains("/run/magk-offload"))
        fs.cleanup()

        // the probe result is cached across instances, and invalidated by a new build
        assertTrue(EngineManager(File(tmp, "files"), lib, { rootfs }, settings, "fp", GVisorProbe(fakeRunner())).cachedGVisorStatus()!!.ready)
        assertNull(EngineManager(File(tmp, "files"), lib, { rootfs }, settings, "other", GVisorProbe(fakeRunner())).cachedGVisorStatus())
    }

    @Test fun `flag combinations match what runsc accepts`() {
        // verified against runsc/config/config.go: --file-access=shared is rejected together with an enabled overlay2
        val tmp = Files.createTempDirectory("gv").toFile()
        val caps = GVisorCapabilities("-rootless -ignore-cgroups -platform -network -overlay2 -host-uds -file-access -passt-binary")
        val base = GVisorConfig(File(tmp, "runsc"), File(tmp, "st"))
        val plain = GVisorCommand.build(base, caps, File(tmp, "b"), "i", hostUds = false)
        assertTrue(plain.contains("--file-access=shared") && plain.contains("--overlay2=none"))
        val overlay = GVisorCommand.build(base.copy(nativeOverlay = true), caps, File(tmp, "b"), "i", hostUds = false)
        assertTrue(overlay.contains("--overlay2=root:self")); assertFalse(overlay.contains("--file-access=shared"))
        val passt = GVisorCommand.build(base.copy(network = NetworkMode.PASST, passtBinary = File("/lib/libpasst.so")), caps, File(tmp, "b"), "i", hostUds = false)
        assertTrue(passt.contains("--network=sandbox") && passt.contains("--passt-binary=/lib/libpasst.so"))
        assertTrue(GVisorCommand.build(base.copy(network = NetworkMode.VIRTUAL), caps, File(tmp, "b"), "i", false).contains("--network=host"))
        assertEquals(NetworkMode.PASST, NetworkMode.fromId("slirp"))
    }
}
