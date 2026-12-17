package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.limits.ProcSource
import com.magk.app.sandbox.engine.limits.ProcStat
import com.magk.app.sandbox.engine.limits.ProcStatParser
import com.magk.app.sandbox.engine.limits.ResourceGovernor
import com.magk.app.sandbox.engine.limits.ResourceLimits
import com.magk.app.sandbox.engine.limits.Signaler
import com.magk.app.sandbox.engine.snapshot.PendingRollback
import com.magk.app.sandbox.engine.snapshot.RollbackReport
import com.magk.app.sandbox.engine.snapshot.RollbackRunner
import com.magk.app.sandbox.engine.snapshot.RollbackStateStore
import com.magk.app.sandbox.engine.snapshot.SnapshotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Regression tests for the defects found in the review of the advanced sandbox (governor, rollback, snapshots, gVisor caps). */
class EngineHardeningTest {
    // ---- resource governor ----------------------------------------------------------------------------

    private class FakeProc : ProcSource {
        val stats = HashMap<Int, ProcStat>()
        override fun listPids() = stats.keys.toList()
        override fun stat(pid: Int) = stats[pid]
    }

    /** A governor driven by hand: no scheduling thread is started, time and /proc are ours. */
    private class Rig(limits: ResourceLimits) {
        val proc = FakeProc()
        var clock = 0L
        val stopped = HashSet<Int>()
        val signals = ArrayList<Pair<Int, Int>>()
        val gov = ResourceGovernor(proc, Signaler { pid, sg ->
            signals.add(pid to sg)
            when (sg) { 19 -> stopped.add(pid); 18 -> stopped.remove(pid); 9 -> proc.stats.remove(pid) }
        }, { limits }, nowMs = { clock }, autoStart = false)
    }

    @Test fun `children of a root that died while frozen are resumed, not left stopped forever`() {
        val r = Rig(ResourceLimits(cpuPercent = 50))
        r.proc.stats[10] = ProcStat(10, 1, 'S', 0, 10)
        r.proc.stats[11] = ProcStat(11, 10, 'S', 0, 10)
        r.gov.attach("s", 10, "sess")
        r.gov.tick()
        // force a throttled state and enter the stop phase
        var ticks = 0L
        repeat(40) {
            r.clock += 20; ticks += 20
            r.proc.stats[10] = ProcStat(10, 1, 'S', ticks, 10); r.proc.stats[11] = ProcStat(11, 10, 'S', ticks, 10)
            if (r.clock % 500 == 0L) r.gov.tick() else r.gov.slice()
        }
        // freeze at a moment that is certainly in the stop phase of the period
        r.clock = (r.clock / 100) * 100 + 99
        r.gov.slice()
        assertTrue("setup: the tree must be frozen now", r.stopped.containsAll(listOf(10, 11)))

        // the shell (root) is gone, its child lives on as an orphan of init
        r.proc.stats.remove(10); r.proc.stats[11] = ProcStat(11, 1, 'S', ticks, 10)
        r.clock += 500; r.gov.tick()
        assertFalse("orphaned child must be resumed", 11 in r.stopped)
        assertTrue(r.stopped.isEmpty())
        r.gov.shutdown()
    }

    @Test fun `processes forked after the last sample are frozen with the tree`() {
        val r = Rig(ResourceLimits(cpuPercent = 50))
        r.proc.stats[10] = ProcStat(10, 1, 'S', 0, 10)
        r.gov.attach("s", 10, "sess")
        r.gov.tick()   // first sample: CPU is measured as a delta from here
        var ticks = 0L
        repeat(60) {
            r.clock += 20; ticks += 20
            r.proc.stats[10] = ProcStat(10, 1, 'S', ticks, 10)
            if (r.clock % 500 == 0L) r.gov.tick() else r.gov.slice()
        }
        r.gov.slice()
        // a build spawns a compiler between two samples
        r.clock = (r.clock / 100) * 100 + 100 + 1; r.gov.slice()   // run phase (duty is at its 5 % floor): everything is resumed
        r.proc.stats[12] = ProcStat(12, 10, 'S', 0, 10)
        r.clock = (r.clock / 100) * 100 + 99; r.gov.slice()           // stop phase begins
        assertTrue("the fresh child must be frozen too", 12 in r.stopped)
        r.gov.shutdown()
    }

    @Test fun `cpu time of children that already exited still counts`() {
        val r = Rig(ResourceLimits(cpuPercent = 100))
        // The shell never has a live child at sampling time: each short compile is reaped before the next
        // sample, so the only trace of its CPU time is the parent's cutime+cstime.
        r.proc.stats[10] = ProcStat(10, 1, 'S', 0, 10, childTicks = 0)
        r.gov.attach("s", 10, "sess")
        r.gov.tick()
        var child = 0L
        repeat(6) {
            r.clock += 500; child += 200            // 200 ticks in 500 ms = 400 % of a core, all of it in exited children
            r.proc.stats[10] = ProcStat(10, 1, 'S', 0, 10, childTicks = child)
            r.gov.tick()
        }
        val u = r.gov.usage().single()
        assertTrue("measured ${u.cpuPercent}%", u.cpuPercent > 300.0)
        assertTrue("the cap must engage (duty ${u.duty})", u.throttled)
        r.gov.shutdown()
    }

    @Test fun `stat parser reads the waited-for children time`() {
        val s = ProcStatParser.parse("1234 (sh) S 1 1234 1234 0 -1 4194560 100 0 0 0 150 50 7 3 20 0 1 0 100 1000000 5000 18446744073709551615 0 0 0")!!
        assertEquals(200L, s.cpuTicks); assertEquals(10L, s.childTicks)
    }

    // ---- requested rollback ----------------------------------------------------------------------------

    private fun report(errors: List<String> = emptyList()) = RollbackReport(5, 2, 0, 100, 3, errors)

    @Test fun `a rollback request survives until it has finished and is retried after a crash`() {
        val state = RollbackStateStore(MemoryStore())
        state.request("alpine", "s1")
        var calls = 0
        // first start: the app dies half-way (modelled by an exception that the runner treats as an interruption)
        val first = RollbackRunner.run(state, "alpine") { calls++; throw IllegalStateException("killed") }
        assertNull(first)
        assertEquals(PendingRollback("alpine", "s1", 1), state.pending())
        assertFalse(state.outcome()!!.success)
        // next start: it resumes and finishes
        val second = RollbackRunner.run(state, "alpine") { calls++; report() }!!
        assertTrue(second.success); assertEquals(5, second.restoredFiles)
        assertNull(state.pending()); assertTrue(state.outcome()!!.success)
        assertEquals(2, calls)
    }

    @Test fun `a rollback that keeps failing is abandoned and says so`() {
        val state = RollbackStateStore(MemoryStore())
        state.request("alpine", "s1")
        repeat(RollbackStateStore.MAX_ATTEMPTS) { RollbackRunner.run(state, "alpine") { throw IllegalStateException("boom") } }
        var ran = false
        val o = RollbackRunner.run(state, "alpine") { ran = true; report() }!!
        assertFalse(ran); assertFalse(o.success); assertNull(state.pending())
        assertTrue(o.problems.single().startsWith("gave up"))
    }

    @Test fun `a rollback is never applied to another distribution's rootfs`() {
        val state = RollbackStateStore(MemoryStore())
        state.request("alpine", "s1")
        var ran = false
        val o = RollbackRunner.run(state, "debian") { ran = true; report() }!!
        assertFalse(ran); assertFalse(o.success); assertNull(state.pending())
        assertTrue(o.problems.single().contains("alpine") && o.problems.single().contains("debian"))
    }

    @Test fun `problems found while rolling back reach the result`() {
        val state = RollbackStateStore(MemoryStore())
        state.request("alpine", "s1")
        val o = RollbackRunner.run(state, "alpine") { report(listOf("cannot delete etc/x", "not scanned: root/y (AccessDeniedException)")) }!!
        assertFalse(o.success); assertEquals(2, o.problems.size)
        assertEquals(o.problems, state.outcome()!!.problems)
        assertNull(state.pending())
        state.dismissOutcome(); assertNull(state.outcome())
    }

    @Test fun `an unknown snapshot is reported once, not retried`() {
        val state = RollbackStateStore(MemoryStore())
        state.request("alpine", "gone")
        val o = RollbackRunner.run(state, "alpine") { throw IOException("snapshot gone not found") }!!
        assertFalse(o.success); assertNull(state.pending())
    }

    @Test fun `a request stored by the older two-field format is still understood`() {
        val mem = MemoryStore(); mem.putString("pending_rollback", "alpine|s9")
        assertEquals(PendingRollback("alpine", "s9", 0), RollbackStateStore(mem).pending())
    }

    // ---- snapshots -------------------------------------------------------------------------------------

    private fun fixture(): Triple<SnapshotStore, File, File> {
        val root = Files.createTempDirectory("sn").toFile(); val live = Files.createTempDirectory("live").toFile()
        return Triple(SnapshotStore(root, live), root, live)
    }
    private fun File.w(p: String, c: String) = File(this, p).apply { parentFile.mkdirs(); writeText(c) }

    @Test fun `a directory made unreadable by the guest is still captured, with its original mode`() {
        val (store, _, live) = fixture()
        live.w("secret/data.txt", "important"); live.w("plain.txt", "p")
        val dir = File(live, "secret")
        Files.setPosixFilePermissions(dir.toPath(), SnapshotStore.modeToPerms(0b000_000_000))
        try {
            assumeTrue("running as a user that ignores permissions", !dir.canRead())
            val snap = store.create("base")
            assertEquals(0, snap.skipped); assertEquals(2, snap.files)
            assertEquals("scanning must leave the mode as it was", 0, SnapshotStore.permsToMode(Files.getPosixFilePermissions(dir.toPath())))
            // lose the content, then roll back
            Files.setPosixFilePermissions(dir.toPath(), SnapshotStore.modeToPerms(0b111_000_000))
            File(dir, "data.txt").delete(); dir.delete()
            val rep = store.rollback(snap.id)
            assertEquals(emptyList<String>(), rep.errors)
            Files.setPosixFilePermissions(dir.toPath(), SnapshotStore.modeToPerms(0b111_000_000))
            assertEquals("important", File(dir, "data.txt").readText())
        } finally { runCatching { Files.setPosixFilePermissions(dir.toPath(), SnapshotStore.modeToPerms(0b111_000_000)) } }
    }

    @Test fun `a file that cannot be read is reported as missing from the snapshot instead of failing silently`() {
        val (store, _, live) = fixture()
        live.w("ok.txt", "fine"); val bad = live.w("locked.txt", "nope")
        Files.setPosixFilePermissions(bad.toPath(), SnapshotStore.modeToPerms(0b000_000_000))
        assumeTrue("running as a user that ignores permissions", !bad.canRead())
        val snap = store.create("base")
        assertEquals(1, snap.files); assertEquals(1, snap.skipped)
        assertTrue(store.skippedEntries(snap.id).single().startsWith("locked.txt"))
        assertEquals(1, store.list().single().skipped)          // persisted with the snapshot
    }

    @Test fun `snapshots taken while another store instance cleans up stay complete`() {
        val root = Files.createTempDirectory("sn").toFile(); val live = Files.createTempDirectory("live").toFile()
        repeat(150) { live.w("d${it % 5}/f$it", "unique content $it " + "x".repeat(200)) }
        val keeper = SnapshotStore(root, live).create("keeper", auto = true)
        val failures = AtomicInteger()
        val ids = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val worker = Thread {
            repeat(6) { i ->
                live.w("extra/n$i", "new file $i " + "y".repeat(100))
                runCatching { ids.add(SnapshotStore(root, live).create("s$i").id) }.onFailure { failures.incrementAndGet() }
            }
        }
        val cleaner = Thread { repeat(60) { SnapshotStore(root, live).gc(); SnapshotStore(root, live).pruneAuto(0); Thread.sleep(1) } }
        worker.start(); cleaner.start(); worker.join(); cleaner.join()
        assertEquals(0, failures.get())
        val store = SnapshotStore(root, live)
        for (id in ids) assertEquals("snapshot $id lost objects to a concurrent gc", emptyList<String>(), store.rollback(id).errors)
        assertNotNull(keeper)
    }

    // ---- gVisor capability probing -----------------------------------------------------------------

    @Test fun `runsc --help runs once, not for every shell, and a failed run is not remembered`() {
        val tmp = Files.createTempDirectory("gv").toFile()
        val lib = File(tmp, "lib").apply { mkdirs() }
        File(lib, EngineManager.RUNSC_LIB).apply { writeText("x"); setExecutable(true) }
        val rootfs = File(tmp, "rootfs").apply { mkdirs() }
        val helps = AtomicInteger(); var helpWorks = false
        val runner = ProcessRunner { argv, _, _ ->
            when {
                argv.contains("--version") -> RunResult(0, "runsc version x\n")
                argv.contains("--help") -> { helps.incrementAndGet(); if (helpWorks) RunResult(0, "-platform -rootless") else RunResult(-1, "", timedOut = true) }
                argv.contains("delete") -> RunResult(0, "")
                argv.contains("run") -> RunResult(0, "")          // the smoke container and every later launch preparation
                else -> RunResult(1, "?")
            }
        }
        val settings = EngineSettings(MemoryStore()); settings.engine = SandboxEngine.GVISOR
        val mgr = EngineManager(File(tmp, "files"), lib, { rootfs }, settings, "fp", GVisorProbe(runner))
        val orig = listOf("/lib/libproot.so", "-0", "-r", rootfs.absolutePath, "-b", "/dev", "-w", "/root", "/bin/sh", "-c", "id")
        assertTrue(mgr.probeNow().ready)
        val afterProbe = helps.get()
        mgr.plan(orig, emptyMap()).cleanup()                     // help failed: nothing cached, asked again
        val failed = helps.get() - afterProbe
        assertEquals(1, failed)
        helpWorks = true
        mgr.plan(orig, emptyMap()).cleanup()
        val before = helps.get()
        repeat(5) { mgr.plan(orig, emptyMap()).cleanup() }
        assertEquals("a successful answer is reused", before, helps.get())
    }
}
