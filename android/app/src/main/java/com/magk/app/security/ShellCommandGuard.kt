package com.magk.app.security

/**
 * A code-level check on every `shell_execute` command, independent of the
 * model and of SOUL.md.
 *
 * Why this exists: every other safeguard in the app (the system prompt,
 * SOUL.md's personality text, the model's own judgment) lives in text the
 * model reads and can be talked out of — by a jailbreak, by a user who edits
 * SOUL.md, or by switching to a different/uncensored model entirely. This
 * check runs in compiled Kotlin before a command ever reaches the sandbox.
 * It has no access to the model's reasoning and cannot be reasoned with: it
 * only ever sees the literal command string. Nothing in the prompt, in
 * SOUL.md, or in the conversation can change what it matches — changing that
 * requires changing and rebuilding this file.
 *
 * It is not a sandbox and not a full security product: it is a narrow
 * tripwire for a short list of unambiguous categories (packet-level network
 * attack tools, credential-cracking tools, and commands that destroy the
 * device's own storage). It will not catch a novel or obfuscated attack, and
 * it deliberately does NOT try to — a broad heuristic produces false
 * positives on legitimate sysadmin/security-research work and trains users to
 * route around it. Treat it as one layer, not the whole defense.
 */
object ShellCommandGuard {

    sealed class Verdict {
        object Allow : Verdict()
        data class Block(val category: String, val reason: String, val matched: String) : Verdict()
    }

    /** One line a blocked attempt is logged/shown as, without leaking the full command verbatim into UI chrome. */
    data class Rule(val category: String, val reason: String, val pattern: Regex)

    private val RULES: List<Rule> = listOf(
        Rule(
            "network-attack-tool",
            "installs or runs a network scanning/exploitation tool (port scanners, exploit frameworks, packet injection)",
            Regex("""\b(nmap|masscan|zmap|zgrab|metasploit|msfconsole|msfvenom|sqlmap|nikto|wpscan|ettercap|bettercap|responder\.py|arpspoof|dnsspoof|mitmproxy\b.*(-T|--anticache)|scapy)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            "credential-attack-tool",
            "installs or runs a password/credential cracking or brute-force tool",
            Regex("""\b(hydra|medusa|ncrack|john(\s+the\s+ripper)?|hashcat|mimikatz|crackmapexec|cme\s+smb|aircrack-ng|reaver|wifite)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            "mass-network-sweep",
            "a loop or utility sweeping a whole subnet (not a single host you control)",
            Regex("""\b(for\s+\w+\s+in\s+[^\n]*\d+\.\d+\.\d+\.\{?1\.\.254|fping\s+-[a-z]*g|hping3)\b""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            "storage-destruction",
            "destroys the device's own storage or partition table",
            Regex("""\brm\s+-[a-z]*r[a-z]*f[a-z]*\s+/(\s|$|\*)|\bmkfs(\.\w+)?\s+/dev/|\bdd\s+[^\n]*of=/dev/(sd|mmcblk|block)|\bshred\s+[^\n]*/dev/""", RegexOption.IGNORE_CASE),
        ),
        Rule(
            "fork-bomb",
            "a fork bomb (exhausts process/memory limits)",
            Regex(""":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:"""),
        ),
    )

    fun evaluate(command: String): Verdict {
        val normalized = command.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return Verdict.Allow
        for (rule in RULES) {
            val match = rule.pattern.find(normalized)
            if (match != null) return Verdict.Block(rule.category, rule.reason, match.value)
        }
        return Verdict.Allow
    }
}

/**
 * User-controlled on/off switch for [ShellCommandGuard], read only from
 * Settings — never from the agent's tools, from SOUL.md, or from the model's
 * output, so the model cannot disable its own guard by asking.
 */
class ShellGuardSettings private constructor(context: android.content.Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true) // on by default
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    companion object {
        private const val PREFS = "shell_command_guard"
        private const val KEY_ENABLED = "enabled"
        @Volatile private var instance: ShellGuardSettings? = null
        fun getInstance(context: android.content.Context): ShellGuardSettings =
            instance ?: synchronized(this) { instance ?: ShellGuardSettings(context).also { instance = it } }
    }
}
