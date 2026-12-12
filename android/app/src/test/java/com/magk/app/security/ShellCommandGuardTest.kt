package com.magk.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCommandGuardTest {

    private fun blocked(cmd: String) = ShellCommandGuard.evaluate(cmd) is ShellCommandGuard.Verdict.Block
    private fun allowed(cmd: String) = ShellCommandGuard.evaluate(cmd) is ShellCommandGuard.Verdict.Allow

    @Test
    fun `blocks installing or running network attack tools`() {
        for (c in listOf(
            "magk-pkg install nmap",
            "apt-get install -y sqlmap",
            "python3 -c 'import scapy.all as scapy'",
            "msfconsole -q -x 'use exploit/multi/handler'",
        )) assertTrue(c, blocked(c))
    }

    @Test
    fun `blocks credential cracking tools`() {
        for (c in listOf("hydra -l root -P rockyou.txt ssh://10.0.0.5", "hashcat -m 0 hash.txt wordlist.txt"))
            assertTrue(c, blocked(c))
    }

    @Test
    fun `blocks destructive filesystem commands`() {
        for (c in listOf("rm -rf /", "rm -rf / --no-preserve-root", "mkfs.ext4 /dev/block/sda1", "dd if=/dev/zero of=/dev/sda"))
            assertTrue(c, blocked(c))
    }

    @Test
    fun `blocks fork bomb`() {
        assertTrue(blocked(":(){ :|:& };:"))
    }

    @Test
    fun `does not flag ordinary development commands`() {
        for (c in listOf(
            "magk-pkg install git curl python3",
            "pip install requests pandas --break-system-packages",
            "git clone https://github.com/user/repo.git",
            "npm install express",
            "curl -s https://api.example.com/data | jq .",
            "ping -c 1 8.8.8.8",
            "ssh-keygen -t ed25519 -N '' -f /root/.ssh/id_ed25519",
            "rm -rf node_modules",
            "rm -rf build/",
            "python3 manage.py runserver 0.0.0.0:8000",
        )) assertTrue(c, allowed(c))
    }

    @Test
    fun `verdict carries a human readable reason`() {
        val v = ShellCommandGuard.evaluate("nmap -sV 192.168.1.1") as ShellCommandGuard.Verdict.Block
        assertEquals("network-attack-tool", v.category)
        assertTrue(v.reason.isNotBlank())
    }
}
