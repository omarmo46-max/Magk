package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.limits.GovernorEvent
import com.magk.app.sandbox.engine.limits.GovernorEventKind
import com.magk.app.sandbox.engine.limits.GovernorPolicy
import com.magk.app.sandbox.engine.limits.LimitProfile
import com.magk.app.sandbox.engine.limits.ProcSource
import com.magk.app.sandbox.engine.limits.ProcStat
import com.magk.app.sandbox.engine.limits.ProcStatParser
import com.magk.app.sandbox.engine.limits.ProcTree
import com.magk.app.sandbox.engine.limits.ResourceGovernor
import com.magk.app.sandbox.engine.limits.ResourceLimits
import com.magk.app.sandbox.engine.limits.Signaler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceGovernorTest {
    private class FakeProc : ProcSource {
        val stats = HashMap<Int, ProcStat>()
        override fun listPids() = stats.keys.toList()
        override fun stat(pid: Int) = stats[pid]
    }

    @Test fun `stat parser copes with spaces and parentheses in the command name`() {
        val s = ProcStatParser.parse("1234 (my (weird) cmd) S 1 1234 1234 0 -1 4194560 100 0 0 0 150 50 0 0 20 0 1 0 100 1000000 5000 18446744073709551615 0 0 0")!!
        assertEquals(1234, s.pid); assertEquals(1, s.ppid); assertEquals(200L, s.cpuTicks); assertEquals(5000L, s.rssPages)
        assertNull(ProcStatParser.parse("garbage"))
    }

    @Test fun `subtree follows parents only`() {
        val all = listOf(ProcStat(1, 0, 'S', 0, 1), ProcStat(2, 1, 'S', 0, 1), ProcStat(3, 2, 'S', 0, 1), ProcStat(4, 99, 'S', 0, 1))
        assertEquals(setOf(1, 2, 3), ProcTree.subtree(1, all).map { it.pid }.toSet())
    }

    @Test fun `policy decisions`() {
        assertEquals(0.5, GovernorPolicy.nextDuty(1.0, 200.0, 100.0), 1e-9)
        assertEquals(GovernorPolicy.MIN_DUTY, GovernorPolicy.nextDuty(0.06, 5000.0, 100.0), 1e-9)
        assertTrue(GovernorPolicy.nextDuty(0.5, 10.0, 100.0) > 0.5)
        assertEquals(1.0, GovernorPolicy.nextDuty(0.3, 999.0, 0.0), 1e-9)
        assertEquals(GovernorPolicy.MemoryLevel.WARN, GovernorPolicy.memoryLevel(900, 1000))
        assertEquals(GovernorPolicy.MemoryLevel.OK, GovernorPolicy.memoryLevel(10_000, 0))
        assertEquals(2, GovernorPolicy.pickMemoryVictim(listOf(ProcStat(1, 0, 'S', 0, 10), ProcStat(2, 1, 'S', 0, 999), ProcStat(3, 1, 'Z', 0, 5000)))!!.pid)
        assertEquals(listOf(9), GovernorPolicy.excessProcesses(listOf(ProcStat(1, 0, 'S', 0, 1), ProcStat(7, 1, 'S', 0, 1), ProcStat(9, 1, 'S', 0, 1)), 2).map { it.pid })
        assertEquals(0.5, GovernorPolicy.thermalScale(3), 1e-9)
    }

    @Test fun `profiles scale with the device`() {
        val b = ResourceLimits.forProfile(LimitProfile.BALANCED, 8000, 8)
        assertEquals(400, b.cpuPercent); assertEquals(3072, b.memoryMb)
        assertEquals(800, ResourceLimits.forProfile(LimitProfile.BALANCED, 2000, 4).memoryMb)
        assertTrue(ResourceLimits.forProfile(LimitProfile.UNLIMITED, 8000, 8).unlimited)
    }

    @Test fun `a cpu hog is throttled to the cap on average`() {
        val proc = FakeProc(); var clock = 0L
        val stopped = HashSet<Int>()
        val sig = Signaler { pid, sg -> when (sg) { 19 -> stopped.add(pid); 18 -> stopped.remove(pid); 9 -> proc.stats.remove(pid) } }
        val gov = ResourceGovernor(proc, sig, { ResourceLimits(cpuPercent = 50) }, nowMs = { clock }, autoStart = false)
        proc.stats[10] = ProcStat(10, 1, 'S', 0, 100)
        gov.attach("s", 10, "sess"); gov.shutdown(); gov.attach("s", 10, "sess") // drive it by hand
        var ticks = 0L; var used = 0.0; val total = 60_000L
        while (clock < total) {
            clock += 20
            if (10 !in stopped) { ticks += 2; used += 20.0 }
            proc.stats[10] = ProcStat(10, 1, 'S', ticks, 100)
            if (clock % 500 == 0L) gov.tick() else gov.slice()
        }
        val avg = used / total * 100
        assertTrue("average CPU was $avg%", avg in 40.0..65.0)
        gov.detach("s")
        assertTrue(10 !in stopped)
        gov.shutdown()
    }

    @Test fun `memory process-count and device-memory protection act on the right process`() {
        val proc = FakeProc(); var clock = 1000L
        val killed = ArrayList<Int>(); val events = ArrayList<GovernorEvent>()
        var avail = 5000L; var thermal = 0
        val gov = ResourceGovernor(proc, { pid, sg -> if (sg == 9) { killed.add(pid); proc.stats.remove(pid) } }, { ResourceLimits(0, 100, 3) },
            { true }, { thermal }, { avail }, { clock }, { events.add(it) }, autoStart = false)
        gov.shutdown()
        proc.stats[1] = ProcStat(1, 0, 'S', 0, 100); proc.stats[2] = ProcStat(2, 1, 'S', 0, 40_000)
        gov.attach("a", 1, "A"); gov.shutdown(); gov.attach("a", 1, "A")
        gov.tick()
        assertEquals(listOf(2), killed)
        assertTrue(events.any { it.kind == GovernorEventKind.MEMORY_KILL && it.sessionLabel == "A" })

        for (p in 3..8) proc.stats[p] = ProcStat(p, 1, 'S', 0, 10)
        killed.clear(); clock += 1000; gov.tick()
        assertEquals(4, killed.size); assertTrue(events.any { it.kind == GovernorEventKind.PROCESS_LIMIT_KILL })

        proc.stats.clear(); proc.stats[1] = ProcStat(1, 0, 'S', 0, 100); proc.stats[2] = ProcStat(2, 1, 'S', 0, 5000)
        avail = 50; killed.clear(); clock += 5000; gov.tick()
        assertEquals(listOf(2), killed)
        assertTrue(events.any { it.kind == GovernorEventKind.SYSTEM_LOW_MEMORY_KILL })

        avail = 5000; thermal = 3; clock += 1000; gov.tick()
        assertTrue(events.any { it.kind == GovernorEventKind.THERMAL_THROTTLE })
        thermal = 0; clock += 1000; gov.tick()
        assertTrue(events.any { it.kind == GovernorEventKind.THERMAL_RECOVERED })
        assertNotNull(gov.usage()); gov.shutdown()
    }
}
