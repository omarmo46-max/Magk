package com.magk.app.sandbox

import android.content.Context
import com.magk.app.network.NetworkHub
import java.io.File

/**
 * Bridges the device's already-embedded Tailscale node (Settings > Network >
 * Tailscale, `network/TailscaleNode.kt`) into the sandbox, so `magk-sshd` and
 * `magk-desktop` can tell the user their connection address — including a
 * Tailscale IP/MagicDNS name reachable from anywhere on the internet, not
 * just the current WiFi — without the shell scripts needing any Android API
 * access of their own.
 *
 * PRoot does not create a network namespace: a socket a guest process binds
 * is the same host socket, on the same interfaces, Tailscale's tun interface
 * included. So a service already reachable over Tailscale at the OS level
 * needs nothing new to also be reachable there from inside the sandbox — the
 * only missing piece was the shell having no way to *know* the Tailscale
 * address. This file is that one missing piece: a plain key=value text file,
 * refreshed on every shell start, that any script can `. /var/magk/network-info`.
 */
object SandboxNetworkInfo {

    private const val RELATIVE_PATH = "network-info"

    /** Writes `/var/magk/network-info` inside [rootfsDir]. Best-effort: never throws. */
    fun refresh(context: Context, rootfsDir: File) {
        runCatching {
            val dir = File(rootfsDir, "var/magk").apply { mkdirs() }
            val file = File(dir, RELATIVE_PATH)
            val ts = runCatching { NetworkHub.tailscale.value }.getOrNull()
            val lines = buildList {
                add("# Written by Magk on each shell start. Source it: . /var/magk/network-info")
                add("TAILSCALE_RUNNING=${ts?.running == true}")
                add("TAILSCALE_IP=${ts?.ips?.firstOrNull { it.contains('.') }.orEmpty()}")
                add("TAILSCALE_DNS_NAME=${ts?.dnsName.orEmpty()}")
            }
            file.writeText(lines.joinToString("\n") + "\n")
            file.setReadable(true, false)
        }
    }
}
