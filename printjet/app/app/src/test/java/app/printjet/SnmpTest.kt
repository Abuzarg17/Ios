package app.printjet

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class SnmpTest {

    @Test
    fun getRequestMatchesTheSysNamePacket() {
        val packet = Snmp.getRequest(1, Snmp.SYS_NAME)
        assertEquals(
            "302602010004067075626c6963a019020101020100020100300e300c06082b060102010105000500",
            packet.joinToString("") { "%02x".format(it) }
        )
    }

    @Test
    fun responseDecodesTheSysName() {
        val packet = Snmp.response(1, Snmp.SYS_NAME, "HP LaserJet")
        val binding = Snmp.bindings(packet).single()
        assertEquals("HP LaserJet", binding.text)
        assertEquals(listOf(1, 3, 6, 1, 2, 1, 1, 5, 0), binding.oid.toList())
    }

    @Test
    fun androidBroadcastUsesA24BitMaskWhenDhcpOmitsOne() {
        // 192.168.1.20 stored little-endian, the way WifiManager.dhcpInfo does.
        val ip = (20 shl 24) or (1 shl 16) or (168 shl 8) or 192
        assertEquals("192.168.1.255", Snmp.broadcastAddress(ip, 0))
    }

    @Test
    fun probeReadsALocalResponder() {
        val host = InetAddress.getByName("127.0.0.1")
        DatagramSocket(InetSocketAddress(host, 0)).use { server ->
            val port = server.localPort
            Thread {
                val buf = ByteArray(512)
                val incoming = DatagramPacket(buf, buf.size)
                server.soTimeout = 3_000
                server.receive(incoming)
                val reply = Snmp.response(1, Snmp.SYS_NAME, "Office Laser")
                server.send(DatagramPacket(reply, reply.size, incoming.address, incoming.port))
            }.start()
            Thread.sleep(100)
            val hits = Snmp.probe(listOf(host), port, 2_000)
            assertEquals(1, hits.size)
            assertEquals("127.0.0.1", hits[0].host)
            assertEquals("Office Laser", hits[0].name)
        }
    }
}
