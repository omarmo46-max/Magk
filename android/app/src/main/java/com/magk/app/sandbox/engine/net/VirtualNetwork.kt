package com.magk.app.sandbox.engine.net

import java.net.InetAddress

/**
 * Session-private addressing for the VIRTUAL network mode.
 *
 * Every Linux/Android loopback interface answers for the whole 127.0.0.0/8
 * block, so a session can own a real, bindable address such as 127.41.7.19
 * without any configuration or privilege. Two sessions can then both run a web
 * server on port 8080 (each bound to its own address) instead of fighting over
 * 127.0.0.1:8080. The address is exported to the guest as `MAGK_SESSION_IP`.
 */
object VirtualNetwork {
    const val ENV_SESSION_IP = "MAGK_SESSION_IP"
    const val ENV_NET_MODE = "MAGK_NET_MODE"

    /** Deterministic address for [sessionId]; [taken] lets callers resolve the rare collision. */
    fun addressFor(sessionId: String, taken: Set<String> = emptySet()): String {
        var salt = 0
        while (true) {
            val h = fnv1a("$sessionId#$salt")
            val b = (h ushr 8) and 0xffffff
            val x = 1 + (b % 253)                 // 1..253  (never 127.0.x.x, never .255)
            val y = 1 + ((b / 253) % 254)
            val z = 1 + ((b / (253 * 254)) % 254)
            val ip = "127.$x.$y.$z"
            if (ip !in taken) return ip
            salt++
            if (salt > 10_000) return "127.1.1.1"
        }
    }

    fun isValidLoopbackAlias(ip: String): Boolean = runCatching {
        val a = InetAddress.getByName(ip)
        a.isLoopbackAddress && ip.count { it == '.' } == 3
    }.getOrDefault(false)

    private fun fnv1a(s: String): Int {
        var h = 0x811c9dc5.toInt()
        for (c in s) { h = h xor c.code; h *= 16777619 }
        return h and 0x7fffffff
    }
}

/** Per-session environment the launchers add for the selected network mode. */
object NetworkEnvironment {
    fun variables(mode: com.magk.app.sandbox.engine.NetworkMode, sessionId: String?): Map<String, String> {
        if (mode != com.magk.app.sandbox.engine.NetworkMode.VIRTUAL || sessionId.isNullOrEmpty()) {
            return mapOf(VirtualNetwork.ENV_NET_MODE to mode.id)
        }
        return mapOf(
            VirtualNetwork.ENV_NET_MODE to mode.id,
            VirtualNetwork.ENV_SESSION_IP to VirtualNetwork.addressFor(sessionId),
        )
    }
}
