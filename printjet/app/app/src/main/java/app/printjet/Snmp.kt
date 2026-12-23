package app.printjet

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * SNMPv1 GET for printers that do not advertise over mDNS.
 * Community is the usual "public". No SET, no other versions.
 *
 * ponytail: one broadcast and a short listen window. A printer that answers slowly,
 * or only on a community other than "public", is missed until the next scan.
 */
object Snmp {
    val SYS_NAME = intArrayOf(1, 3, 6, 1, 2, 1, 1, 5, 0)

    data class Hit(val host: String, val name: String)
    data class Binding(val oid: IntArray, val text: String?, val number: Long?)

    fun getRequest(requestId: Int, oid: IntArray): ByteArray =
        message(0xA0, requestId, oid, null)

    internal fun response(requestId: Int, oid: IntArray, text: String): ByteArray =
        message(0xA2, requestId, oid, text.toByteArray(Charsets.UTF_8))

    fun probe(addresses: List<InetAddress>, port: Int, timeoutMs: Int): List<Hit> {
        if (addresses.isEmpty()) return emptyList()
        val request = getRequest(1, SYS_NAME)
        val hits = LinkedHashMap<String, Hit>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 250
            for (address in addresses) {
                socket.send(DatagramPacket(request, request.size, address, port))
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 0) break
                socket.soTimeout = remaining.coerceAtMost(400)
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val name = bindings(packet.data.copyOf(packet.length))
                        .firstOrNull()?.text?.trim().orEmpty()
                    val host = packet.address.hostAddress ?: continue
                    if (host !in hits) hits[host] = Hit(host, name.ifBlank { host })
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return hits.values.toList()
    }

    /** Android's WifiManager stores IPv4 addresses little-endian. A zero mask means /24. */
    fun broadcastAddress(ipLe: Int, netmaskLe: Int): String {
        val mask = if (netmaskLe != 0) netmaskLe else 0x00ffffff
        val broadcast = ipLe or mask.inv()
        return (0..3).joinToString(".") { ((broadcast ushr (it * 8)) and 0xff).toString() }
    }

    internal fun bindings(packet: ByteArray): List<Binding> {
        val r = try {
            Ber(packet)
        } catch (_: Exception) {
            return emptyList()
        }
        if (r.tag() != 0x30) return emptyList()
        r.len()
        if (!r.skipTlv() || !r.skipTlv()) return emptyList() // version, community
        r.tag()
        r.len()
        repeat(3) { if (!r.skipTlv()) return emptyList() } // request-id, error-status, error-index
        if (r.tag() != 0x30) return emptyList()
        val listLen = r.len()
        val listEnd = r.i + listLen
        val out = ArrayList<Binding>()
        while (r.i < listEnd && r.i < packet.size) {
            if (r.tag() != 0x30) break
            val varLen = r.len()
            val end = r.i + varLen
            val oid = if (r.tag() == 0x06) r.oid() else {
                r.skipValue()
                intArrayOf()
            }
            val valueTag = r.tag()
            val value = when (valueTag) {
                0x04 -> r.bytes(r.len())
                0x02 -> {
                    val n = r.readNumber()
                    out.add(Binding(oid, null, n))
                    r.i = end
                    continue
                }
                else -> {
                    r.skipValue()
                    null
                }
            }
            if (value != null) {
                val text = value.toString(Charsets.UTF_8).takeIf { it.indexOf('\uFFFD') < 0 }
                    ?: value.toString(Charsets.ISO_8859_1)
                out.add(Binding(oid, text, null))
            }
            r.i = end
        }
        return out
    }

    private fun message(pduTag: Int, requestId: Int, oid: IntArray, text: ByteArray?): ByteArray {
        val value = if (text == null) byteArrayOf(0x05, 0x00) else tlv(0x04, text)
        val varBind = tlv(0x30, encodeOid(oid) + value)
        val varBindList = tlv(0x30, varBind)
        val pdu = tlv(pduTag, integer(requestId) + integer(0) + integer(0) + varBindList)
        return tlv(0x30, integer(0) + tlv(0x04, "public".toByteArray()) + pdu)
    }

    private fun encodeOid(oid: IntArray): ByteArray {
        val body = ArrayList<Byte>()
        body.add((oid[0] * 40 + oid[1]).toByte())
        for (component in oid.drop(2)) {
            if (component < 128) {
                body.add(component.toByte())
            } else {
                val parts = ArrayList<Int>()
                var v = component
                parts.add(v and 0x7f)
                v = v ushr 7
                while (v > 0) {
                    parts.add((v and 0x7f) or 0x80)
                    v = v ushr 7
                }
                for (i in parts.size - 1 downTo 0) body.add(parts[i].toByte())
            }
        }
        return tlv(0x06, body.toByteArray())
    }

    private fun integer(v: Int): ByteArray {
        require(v in 0..127)
        return tlv(0x02, byteArrayOf(v.toByte()))
    }

    private fun tlv(tag: Int, body: ByteArray): ByteArray {
        require(body.size < 128)
        return byteArrayOf(tag.toByte(), body.size.toByte()) + body
    }

    private class Ber(val b: ByteArray) {
        var i = 0
        fun tag(): Int = b[i++].toInt() and 0xff
        fun len(): Int {
            var l = b[i++].toInt() and 0xff
            if (l < 0x80) return l
            val n = l and 0x7f
            l = 0
            repeat(n) { l = (l shl 8) or (b[i++].toInt() and 0xff) }
            return l
        }
        fun bytes(n: Int): ByteArray = b.copyOfRange(i, i + n).also { i += n }
        fun readNumber(): Long {
            val raw = bytes(len())
            var v = 0L
            for (byte in raw) v = (v shl 8) or (byte.toLong() and 0xff)
            return v
        }
        fun oid(): IntArray {
            val raw = bytes(len())
            if (raw.isEmpty()) return intArrayOf()
            val out = ArrayList<Int>()
            val first = raw[0].toInt() and 0xff
            out.add(first / 40)
            out.add(first % 40)
            var p = 1
            while (p < raw.size) {
                var v = 0
                while (p < raw.size) {
                    val byte = raw[p++].toInt() and 0xff
                    v = (v shl 7) or (byte and 0x7f)
                    if (byte and 0x80 == 0) break
                }
                out.add(v)
            }
            return out.toIntArray()
        }
        fun skipValue() {
            val n = len()
            i += n
        }
        fun skipTlv(): Boolean {
            if (i >= b.size) return false
            tag()
            skipValue()
            return true
        }
    }
}
