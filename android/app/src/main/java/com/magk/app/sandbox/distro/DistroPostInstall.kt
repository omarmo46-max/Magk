package com.magk.app.sandbox.distro

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * One-time adjustments that make a stock Debian / Ubuntu rootfs behave under
 * PRoot on Android. These are the same fixes proot-distro applies:
 *
 *  - `/etc/resolv.conf` is a symlink into /run/systemd on these images; it is
 *    replaced by a regular file so RootfsManager.refreshDns() can write it
 *    (writing through the symlink from the host would follow a host path).
 *  - apt drops privileges to the `_apt` user for downloads, which fails under
 *    PRoot's fake root; `APT::Sandbox::User "root"` keeps it as root.
 *  - `policy-rc.d` returns 101 so package installs never try to start daemons
 *    through an init system that does not exist (use magk-service instead).
 *  - Android supplementary group ids get names, silencing
 *    "groups: cannot find name for group ID 3003" on every login.
 *  - hostname / hosts so `hostname` and localhost resolution work offline.
 *
 * Pure JVM and idempotent: running it twice leaves the same result.
 */
object DistroPostInstall {

    const val MARKER_FILE = ".magk-distro"

    fun apply(root: File, distro: LinuxDistro, androidGids: List<Int>) {
        replaceResolvConf(root)
        writeIfMissingOrEmpty(File(root, "etc/hostname"), "magk\n")
        writeIfMissingOrEmpty(
            File(root, "etc/hosts"),
            "127.0.0.1 localhost magk\n::1 localhost ip6-localhost ip6-loopback\n",
        )
        if (distro.packageManager == "apt") {
            File(root, "etc/apt/apt.conf.d").mkdirs()
            File(root, "etc/apt/apt.conf.d/99-magk-proot").writeText(
                """
                // Written by Magk: apt under PRoot (fake root) on Android.
                APT::Sandbox::User "root";
                Acquire::Retries "3";
                Dpkg::Use-Pty "0";
                """.trimIndent() + "\n",
            )
            val policy = File(root, "usr/sbin/policy-rc.d")
            policy.parentFile?.mkdirs()
            policy.writeText("#!/bin/sh\n# Written by Magk: no init system under PRoot; use magk-service.\nexit 101\n")
            policy.setExecutable(true, false)
            // Keep apt's interactive prompts from blocking an agent shell.
            File(root, "etc/environment").let { env ->
                val text = if (env.exists()) env.readText() else ""
                if (!text.contains("DEBIAN_FRONTEND")) env.appendText("DEBIAN_FRONTEND=noninteractive\n")
            }
        }
        addAndroidGroups(File(root, "etc/group"), androidGids)
        for (d in listOf("root", "tmp", "opt/bin")) File(root, d).mkdirs()
        File(root, "tmp").apply { setWritable(true, false); setReadable(true, false); setExecutable(true, false) }
        File(root, MARKER_FILE).writeText(distro.id + "\n")
    }

    internal fun replaceResolvConf(root: File) {
        val p = File(root, "etc/resolv.conf").toPath()
        if (Files.isSymbolicLink(p) || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(p)) Files.delete(p) else p.toFile().deleteRecursively()
        }
        p.parent.toFile().mkdirs()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS) || p.toFile().length() == 0L) {
            p.toFile().writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        }
    }

    internal fun addAndroidGroups(groupFile: File, gids: List<Int>) {
        if (!groupFile.exists() || gids.isEmpty()) return
        val existing = groupFile.readLines().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
        val missing = gids.distinct().filter { it !in existing }
        if (missing.isEmpty()) return
        val text = groupFile.readText()
        val sb = StringBuilder(text)
        if (text.isNotEmpty() && !text.endsWith("\n")) sb.append('\n')
        for (gid in missing) sb.append("aid_$gid:x:$gid:root\n")
        groupFile.writeText(sb.toString())
    }

    /** Supplementary groups of this process, from /proc/self/status (works on Android and Linux). */
    fun currentGids(): List<Int> = runCatching {
        File("/proc/self/status").readLines().firstOrNull { it.startsWith("Groups:") }
            ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }.orEmpty()
    }.getOrDefault(emptyList())

    private fun writeIfMissingOrEmpty(f: File, content: String) {
        if (Files.isSymbolicLink(f.toPath())) Files.delete(f.toPath())
        if (!f.exists() || f.length() == 0L) { f.parentFile?.mkdirs(); f.writeText(content) }
    }
}
