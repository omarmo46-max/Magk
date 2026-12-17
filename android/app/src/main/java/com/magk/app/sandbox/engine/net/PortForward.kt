package com.magk.app.sandbox.engine.net

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class ForwardProtocol { TCP, UDP }

/**
 * One forwarding rule: connections to [bindHost]:[listenPort] are relayed to
 * [targetHost]:[targetPort]. Use `0.0.0.0` as [bindHost] to expose a sandbox
 * service on the LAN / Tailscale; `127.0.0.1` keeps it on the device.
 * A [listenPort] of 0 asks the OS for a free port.
 */
data class PortForwardRule(
    val id: String,
    val protocol: ForwardProtocol,
    val bindHost: String,
    val listenPort: Int,
    val targetHost: String,
    val targetPort: Int,
    val label: String = "",
    val enabled: Boolean = true,
) {
    fun validate(): String? = when {
        listenPort !in 0..65535 -> "listen port must be 0-65535"
        targetPort !in 1..65535 -> "target port must be 1-65535"
        bindHost.isBlank() || targetHost.isBlank() -> "host must not be empty"
        else -> null
    }

    fun encode(): String = listOf(id, protocol.name, bindHost, listenPort, targetHost, targetPort, if (enabled) 1 else 0, label)
        .joinToString("\t") { it.toString().replace("\t", " ").replace("\n", " ") }

    companion object {
        fun decode(line: String): PortForwardRule? {
            val p = line.split('\t')
            if (p.size < 7) return null
            return runCatching {
                PortForwardRule(p[0], ForwardProtocol.valueOf(p[1]), p[2], p[3].toInt(), p[4], p[5].toInt(), p.getOrElse(7) { "" }, p[6] == "1")
            }.getOrNull()
        }

        fun encodeAll(rules: List<PortForwardRule>) = rules.joinToString("\n") { it.encode() }
        fun decodeAll(text: String?): List<PortForwardRule> =
            text.orEmpty().lineSequence().filter { it.isNotBlank() }.mapNotNull { decode(it) }.toList()
    }
}

data class ForwardStatus(val rule: PortForwardRule, val running: Boolean, val boundPort: Int?, val error: String?, val activeConnections: Int)

/**
 * App-side userspace port forwarder (TCP + UDP). No root, no TUN device: the
 * relay is plain sockets in the app process, so it behaves the same under
 * PRoot and gVisor and is what makes a sandbox service reachable from outside.
 */
class PortForwardManager {
    private class Running(val rule: PortForwardRule, val stop: () -> Unit, val boundPort: Int, val active: AtomicInteger)

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "magk-portfwd").apply { isDaemon = true } }
    private val running = ConcurrentHashMap<String, Running>()
    private val errors = ConcurrentHashMap<String, String>()

    /** Starts [rule]; returns the bound port or throws with a readable message. */
    @Synchronized
    fun start(rule: PortForwardRule): Int {
        rule.validate()?.let { throw IllegalArgumentException(it) }
        stop(rule.id)
        errors.remove(rule.id)
        return try {
            val r = when (rule.protocol) { ForwardProtocol.TCP -> startTcp(rule); ForwardProtocol.UDP -> startUdp(rule) }
            running[rule.id] = r
            r.boundPort
        } catch (t: Throwable) {
            val msg = if (t is java.net.BindException) "port ${rule.listenPort} is already in use" else (t.message ?: t.javaClass.simpleName)
            errors[rule.id] = msg
            throw IOException(msg, t)
        }
    }

    @Synchronized
    fun stop(id: String) { running.remove(id)?.stop?.invoke() }

    @Synchronized
    fun stopAll() { running.keys.toList().forEach { stop(it) } }

    fun status(rule: PortForwardRule): ForwardStatus {
        val r = running[rule.id]
        return ForwardStatus(rule, r != null, r?.boundPort, errors[rule.id], r?.active?.get() ?: 0)
    }

    // ---- TCP ---------------------------------------------------------------

    private fun startTcp(rule: PortForwardRule): Running {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(InetAddress.getByName(rule.bindHost), rule.listenPort))
        val active = AtomicInteger()
        pool.execute {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (e: SocketException) { break } catch (e: IOException) { continue }
                if (active.get() >= MAX_CONNECTIONS) { runCatching { client.close() }; continue }
                active.incrementAndGet()
                pool.execute { relayTcp(client, rule, active) }
            }
        }
        return Running(rule, { runCatching { server.close() } }, server.localPort, active)
    }

    private fun relayTcp(client: Socket, rule: PortForwardRule, active: AtomicInteger) {
        var upstream: Socket? = null
        try {
            upstream = Socket()
            upstream.connect(InetSocketAddress(rule.targetHost, rule.targetPort), CONNECT_TIMEOUT_MS)
            client.tcpNoDelay = true; upstream.tcpNoDelay = true
            val up = upstream
            val t = pool.submit { pump(client, up) }
            pump(up, client)
            runCatching { t.get() }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
            runCatching { upstream?.close() }
            active.decrementAndGet()
        }
    }

    private fun pump(from: Socket, to: Socket) {
        val buf = ByteArray(16 * 1024)
        try {
            val i = from.getInputStream(); val o = to.getOutputStream()
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                o.write(buf, 0, n); o.flush()
            }
        } catch (_: IOException) {
        } finally {
            runCatching { to.shutdownOutput() }
        }
    }

    // ---- UDP ---------------------------------------------------------------

    private fun startUdp(rule: PortForwardRule): Running {
        val sock = DatagramSocket(null)
        sock.reuseAddress = true
        sock.bind(InetSocketAddress(InetAddress.getByName(rule.bindHost), rule.listenPort))
        val active = AtomicInteger()
        class Flow(val upstream: DatagramSocket, @Volatile var last: Long)
        val flows = ConcurrentHashMap<SocketAddressKey, Flow>()
        val target = InetSocketAddress(rule.targetHost, rule.targetPort)
        pool.execute {
            val buf = ByteArray(65535)
            while (!sock.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                try { sock.receive(pkt) } catch (e: SocketException) { break } catch (e: IOException) { continue }
                val key = SocketAddressKey(pkt.address, pkt.port)
                val flow = flows.computeIfAbsent(key) {
                    val up = DatagramSocket(); up.connect(target)
                    active.incrementAndGet()
                    val f = Flow(up, System.nanoTime())
                    val clientAddr = InetSocketAddress(pkt.address, pkt.port)
                    pool.execute {
                        val rb = ByteArray(65535)
                        try {
                            up.soTimeout = UDP_IDLE_MS
                            while (!sock.isClosed) {
                                val rp = DatagramPacket(rb, rb.size)
                                up.receive(rp)
                                f.last = System.nanoTime()
                                sock.send(DatagramPacket(rp.data, rp.length, clientAddr))
                            }
                        } catch (_: IOException) {
                        } finally {
                            runCatching { up.close() }
                            flows.remove(key); active.decrementAndGet()
                        }
                    }
                    f
                }
                flow.last = System.nanoTime()
                runCatching { flow.upstream.send(DatagramPacket(pkt.data.copyOf(pkt.length), pkt.length)) }
            }
        }
        return Running(rule, { runCatching { sock.close() }; flows.values.forEach { runCatching { it.upstream.close() } } }, sock.localPort, active)
    }

    private data class SocketAddressKey(val address: InetAddress, val port: Int)

    private companion object {
        const val MAX_CONNECTIONS = 256
        const val CONNECT_TIMEOUT_MS = 5_000
        const val UDP_IDLE_MS = 60_000
    }
}

/** Is something accepting TCP connections on host:port? (Android 10+ hides /proc/net, so we probe.) */
object PortProbe {
    fun isListening(host: String, port: Int, timeoutMs: Int = 200): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (_: Throwable) { false }

    fun scan(host: String, ports: Iterable<Int>, timeoutMs: Int = 150): List<Int> = ports.filter { isListening(host, it, timeoutMs) }
}
