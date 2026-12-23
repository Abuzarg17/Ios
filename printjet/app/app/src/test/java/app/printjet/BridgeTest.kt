package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTest {

    @Test
    fun getPrinterAttributesNamesTheQueue() {
        val packet = IppQuery.request("ipp://127.0.0.1:631/ipp/print")
        val op = ((packet[2].toInt() and 0xff) shl 8) or (packet[3].toInt() and 0xff)
        assertEquals(0x000B, op)
        assertTrue(String(packet, Charsets.ISO_8859_1).contains("ipp://127.0.0.1:631/ipp/print"))
    }

    @Test
    fun hintedPathIsTriedBeforeTheStandardOnes() {
        assertEquals(listOf("printers/testq", "ipp/print", "ipp/printer", "ipp", ""), IppQuery.paths("printers/testq"))
        assertEquals(IppQuery.STANDARD_PATHS, IppQuery.paths(null))
    }

    @Test
    fun attributeParserReadsExtraValuesAndPrinterState() {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { w ->
            w.writeShort(0x0101)
            w.writeShort(0x0000)
            w.writeInt(1)
            w.writeByte(0x04)
            writeAttr(w, 0x49, "document-format-supported", "application/pdf")
            writeAttr(w, 0x49, "", "image/jpeg")
            w.writeByte(0x23)
            val name = "printer-state".toByteArray()
            w.writeShort(name.size)
            w.write(name)
            w.writeShort(4)
            w.writeInt(3)
            w.writeByte(0x03)
        }
        val facts = IppQuery.facts("http://127.0.0.1:631/ipp/print", "ipp://127.0.0.1:631/ipp/print", out.toByteArray())
        assertEquals(listOf("application/pdf", "image/jpeg"), facts!!.formats)
        assertEquals("Idle", facts.state)
    }

    @Test
    fun bjnpDiscoverPacketMatchesCupsBjnp() {
        assertEquals(
            "424a4e50010100000001000000000000",
            Bjnp.discoverPacket().joinToString("") { "%02x".format(it) }
        )
    }

    @Test
    fun bjnpIdentityStringBecomesTheModel() {
        val packet = Bjnp.identityResponse("\u0000\u0000MFG:Canon;MDL:MG5500 series;DES:Canon MG5500 series;")
        assertEquals("Canon MG5500 series", Bjnp.fields(packet)["DES"])
        assertEquals("MG5500 series", Bjnp.fields(packet)["MDL"])
    }

    @Test
    fun bjnpProbeReadsALocalCanon() {
        val host = InetAddress.getByName("127.0.0.1")
        DatagramSocket(InetSocketAddress(host, 8611)).use { server ->
            Thread {
                val buf = ByteArray(64)
                val incoming = DatagramPacket(buf, buf.size)
                server.soTimeout = 3_000
                server.receive(incoming)
                val reply = Bjnp.discoverPacket().copyOf()
                reply[4] = 0x81.toByte()
                server.send(DatagramPacket(reply, reply.size, incoming.address, incoming.port))
                server.receive(incoming)
                val id = Bjnp.identityResponse("MFG:Canon;DES:Office Canon;")
                server.send(DatagramPacket(id, id.size, incoming.address, incoming.port))
            }.start()
            Thread.sleep(100)
            val hits = Bjnp.probe(listOf(host), 2_000)
            assertEquals(1, hits.size)
            assertEquals("Office Canon", hits[0].model)
        }
    }

    @Test
    fun printerAddressAcceptsAnOptionalPort() {
        assertEquals("192.168.1.20" to 631, parsePrinterAddress(" 192.168.1.20 "))
        assertEquals("192.168.1.20" to 9100, parsePrinterAddress("192.168.1.20:9100"))
        assertNull(parsePrinterAddress("not an address with spaces"))
        assertNull(parsePrinterAddress("192.168.1.20:99999"))
    }

    private fun writeAttr(w: DataOutputStream, tag: Int, name: String, value: String) {
        val n = name.toByteArray()
        val v = value.toByteArray()
        w.writeByte(tag)
        w.writeShort(n.size)
        w.write(n)
        w.writeShort(v.size)
        w.write(v)
    }
}