package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.limits.ProcFs
import com.magk.app.sandbox.engine.limits.ResourceGovernor
import com.magk.app.sandbox.engine.limits.ResourceLimits
import com.magk.app.sandbox.engine.limits.Signaler
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Drives the governor against REAL processes: real /proc, real SIGSTOP/SIGCONT/SIGKILL. Linux only. */
class RealProcessGovernorTest {
    private val linux = File("/proc/self/stat").exists() && File("/bin/sh").exists()

    private fun pidOf(p: Process): Int = p.pid().toInt()
    private val signaler = Signaler { pid, sig -> Runtime.getRuntime().exec(arrayOf("kill", "-$sig", pid.toString())).waitFor() }
    private fun ticks(pid: Int): Long = ProcFs().stat(pid)?.cpuTicks ?: -1

    @Test fun `a real busy loop is held near its cpu cap and resumes afterwards`() {
        assumeTrue(linux)
        val hog = Runtime.getRuntime().exec(arrayOf("/bin/sh", "-c", "while :; do :; done"))
        val pid = pidOf(hog)
        val gov = ResourceGovernor(ProcFs(), signaler, { ResourceLimits(cpuPercent = 30) })
        try {
            gov.attach("hog", pid, "hog")
            Thread.sleep(3000)                                  // let the controller settle
            val t0 = ticks(pid); val w0 = System.nanoTime()
            Thread.sleep(6000)
            val cpuPct = (ticks(pid) - t0) * 10.0 / ((System.nanoTime() - w0) / 1e6) * 100   // 100 ticks/s
            assertTrue("busy loop used $cpuPct% with a 30% cap", cpuPct in 5.0..60.0)
        } finally {
            gov.detach("hog"); gov.shutdown()
            hog.destroyForcibly()
        }
        // after detach nothing may stay frozen
        val state = ProcFs().stat(pid)?.state
        assertTrue("process left in state $state", state == null || state != 'T')
    }

    @Test fun `a real process fan-out is cut back to the process cap`() {
        assumeTrue(linux)
        val root = Runtime.getRuntime().exec(arrayOf("/bin/sh", "-c", "sleep 60 & sleep 60 & sleep 60 & sleep 60 & sleep 60 & wait"))
        val rootPid = pidOf(root)
        val gov = ResourceGovernor(ProcFs(), signaler, { ResourceLimits(maxProcesses = 3) })
        try {
            Thread.sleep(500)
            gov.attach("fan", rootPid, "fan")
            Thread.sleep(2500)
            val alive = ProcFs().listPids().mapNotNull { ProcFs().stat(it) }.count { it.ppid == rootPid && it.state != 'Z' }
            assertTrue("$alive children still alive", alive <= 2)
        } finally {
            gov.shutdown(); root.destroyForcibly()
            Runtime.getRuntime().exec(arrayOf("pkill", "-P", rootPid.toString())).waitFor()
        }
    }
}
