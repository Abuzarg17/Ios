package app.printjet

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Canon BJNP discovery, as used by cups-bjnp. Printing still goes over IPP when the
 * printer answers it. BJNP itself is only how we notice older PIXMA and MG models.
 *
 * ponytail: discover plus the identity string. No BJNP print job. A Canon that speaks
 * only BJNP raster still cannot be printed until a raster encoder exists.
 */
object Bjnp {
    data class Hit(val host: String, val model: String)

    fun discoverPacket(): ByteArray = packet(CMD_DISCOVER, ByteArray(0), response = false)

    fun probe(addresses: List<InetAddress>, timeoutMs: Int): List<Hit> {
        if (addresses.isEmpty()) return emptyList()
        val hits = LinkedHashMap<String, Hit>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            val request = discoverPacket()
            for (address in addresses) {
                for (port in PORTS) {
                    socket.send(DatagramPacket(request, request.size, address, port))
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(1500)
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 0) break
                socket.soTimeout = remaining.coerceAtMost(400)
                try {
                    val incoming = DatagramPacket(buf, buf.size)
                    socket.receive(incoming)
                    if (!isDiscoverResponse(incoming.data, incoming.length)) continue
                    val host = incoming.address.hostAddress ?: continue
                    if (host in hits) continue
                    val model = identity(socket, incoming.address, incoming.port)
                    hits[host] = Hit(host, model.ifBlank { "Canon printer" })
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return hits.values.toList()
    }

    fun fields(packet: ByteArray): Map<String, String> {
        if (packet.size < 16 || !packet.copyOfRange(0, 4).contentEquals(MAGIC)) return emptyMap()
        val text = packet.copyOfRange(16, packet.size).toString(Charsets.ISO_8859_1)
        val start = text.indexOf("MFG:")
        if (start < 0) return emptyMap()
        val out = linkedMapOf<String, String>()
        for (part in text.substring(start).split(';')) {
            val key = part.substringBefore(':', "").trim()
            val value = part.substringAfter(':', "").trim()
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
        return out
    }

    internal fun identityResponse(text: String): ByteArray =
        packet(CMD_IDENTITY, text.toByteArray(Charsets.ISO_8859_1), response = true)

    private fun identity(socket: DatagramSocket, address: InetAddress, port: Int): String {
        val request = packet(CMD_IDENTITY, ByteArray(0), response = false)
        socket.soTimeout = 600
        return try {
            socket.send(DatagramPacket(request, request.size, address, port))
            val buf = ByteArray(1500)
            val reply = DatagramPacket(buf, buf.size)
            socket.receive(reply)
            val bytes = reply.data.copyOf(reply.length)
            fields(bytes)["DES"] ?: fields(bytes)["MDL"].orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun isDiscoverResponse(data: ByteArray, length: Int): Boolean {
        if (length < 16) return false
        return data[0] == MAGIC[0] && data[1] == MAGIC[1] && data[2] == MAGIC[2] && data[3] == MAGIC[3] &&
            data[4] == RES_PRINTER && data[5] == CMD_DISCOVER
    }

    private fun packet(command: Byte, payload: ByteArray, response: Boolean): ByteArray {
        val out = ByteArray(16 + payload.size)
        MAGIC.copyInto(out)
        out[4] = if (response) RES_PRINTER else REQ_PRINTER
        out[5] = command
        out[8] = 0
        out[9] = 1 // sequence 1, with the two bytes before it left at 0
        out[12] = (payload.size ushr 24).toByte()
        out[13] = (payload.size ushr 16).toByte()
        out[14] = (payload.size ushr 8).toByte()
        out[15] = payload.size.toByte()
        payload.copyInto(out, 16)
        return out
    }

    private val MAGIC = byteArrayOf(0x42, 0x4a, 0x4e, 0x50)
    private const val REQ_PRINTER = 0x01.toByte()
    private const val RES_PRINTER = 0x81.toByte()
    private const val CMD_DISCOVER = 0x01.toByte()
    private const val CMD_IDENTITY = 0x30.toByte()
    private val PORTS = intArrayOf(8611, 8612)
}
