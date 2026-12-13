package com.magk.app.ui.chat

import com.magk.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The system prompt must tell the agent about the distribution-agnostic
 * tools added alongside Alpine/Debian/Ubuntu support, and must not claim the
 * sandbox is always Alpine/BusyBox-only.
 */
class SystemPromptLinuxEnvironmentTest {
    private val vm by lazy { ProductionSources.read("ui/chat/ChatViewModel.kt") }

    @Test
    fun `mentions the distro-agnostic tools and comes right after the Java line`() {
        val java = vm.indexOf("JDK 8's javac needs the `-d` output directory to exist.")
        val linux = vm.indexOf("Linux distribution & environment tools:")
        assertTrue(java in 0 until linux)
        assertTrue(vm.substring(java, linux).count { it == '\n' } <= 1)
        for (tool in listOf("magk-pkg", "magk-bootstrap", "magk-service", "magk-sshd", "magk-desktop", "/sdcard")) {
            assertTrue("missing $tool", vm.contains(tool))
        }
    }

    @Test
    fun `warns the agent that sshd exposure needs explicit user consent`() {
        val i = vm.indexOf("Linux distribution & environment tools:")
        val j = vm.indexOf("Background services: each shell_execute")
        val section = vm.substring(i, j)
        assertTrue(section.contains("only run them when the user explicitly asks"))
        assertTrue(section.contains("LOCKED"))
    }
}
