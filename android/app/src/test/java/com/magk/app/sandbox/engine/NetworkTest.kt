package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.net.ForwardProtocol
import com.magk.app.sandbox.engine.net.PortForwardManager
import com.magk.app.sandbox.engine.net.PortForwardRule
import com.magk.app.sandbox.engine.net.PortProbe
import com.magk.app.sandbox.engine.net.VirtualNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class NetworkTest {
    @Test fun `session addresses are loopback aliases, stable and spread out`() {
        val ips = (1..2000).map { VirtualNetwork.addressFor("session-$it") }
        assertTrue(ips.all { VirtualNetwork.isValidLoopbackAlias(it) && it.startsWith("127.") && !it.startsWith("127.0.") })
        assertTrue(ips.toSet().size > 1990)
        assertEquals(VirtualNetwork.addressFor("a"), VirtualNetwork.addressFor("a"))
        assertNotEquals(VirtualNetwork.addressFor("a"), VirtualNetwork.addressFor("a", setOf(VirtualNetwork.addressFor("a"))))
    }

    @Test fun `tcp and udp forwards relay real traffic and report port conflicts`() {
        val echo = ServerSocket(0)
        Thread { while (true) { val c = echo.accept(); Thread { c.getInputStream().copyTo(c.getOutputStream()); c.close() }.start() } }.apply { isDaemon = true }.start()
        val mgr = PortForwardManager()
        try {
            val port = mgr.start(PortForwardRule("r1", ForwardProtocol.TCP, "127.0.0.1", 0, "127.0.0.1", echo.localPort))
            Socket("127.0.0.1", port).use { s ->
                s.getOutputStream().write("hello".toByteArray()); s.shutdownOutput()
                assertEquals("hello", String(s.getInputStream().readBytes()))
            }
            val udpEcho = DatagramSocket(0)
            Thread { val b = ByteArray(100); while (true) { val p = DatagramPacket(b, b.size); udpEcho.receive(p); udpEcho.send(DatagramPacket(p.data, p.length, p.socketAddress)) } }.apply { isDaemon = true }.start()
            val uport = mgr.start(PortForwardRule("r2", ForwardProtocol.UDP, "127.0.0.1", 0, "127.0.0.1", udpEcho.localPort))
            DatagramSocket().use { c ->
                c.soTimeout = 3000
                c.send(DatagramPacket("ping".toByteArray(), 4, InetAddress.getByName("127.0.0.1"), uport))
                val rp = DatagramPacket(ByteArray(10), 10); c.receive(rp)
                assertEquals("ping", String(rp.data, 0, rp.length))
            }
            assertTrue(PortProbe.isListening("127.0.0.1", port))
            val err = runCatching { mgr.start(PortForwardRule("r3", ForwardProtocol.TCP, "127.0.0.1", port, "127.0.0.1", 1)) }.exceptionOrNull()
            assertTrue(err?.message?.contains("already in use") == true)
        } finally { mgr.stopAll() }
    }

    @Test fun `rules survive encoding`() {
        val r = PortForwardRule("a", ForwardProtocol.UDP, "0.0.0.0", 53, "h", 5353, "l\tx", false)
        val back = PortForwardRule.decodeAll(PortForwardRule.encodeAll(listOf(r))).single()
        assertEquals(53, back.listenPort); assertEquals(false, back.enabled); assertEquals("l x", back.label)
    }
}
