package app.printjet

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A printer that refuses the job over attributes 0.8.0 never sent gets it again without them,
 * and one that refuses for another reason is not asked twice.
 */
class IppRetryTest {

    private lateinit var server: ServerSocket
    private val requests = java.util.Collections.synchronizedList(mutableListOf<ByteArray>())
    /** What the fake printer answers, from the request body. */
    @Volatile private var answer: (ByteArray) -> Int = { 0x0000 }

    /** A one-request-per-connection HTTP server that answers Print-Job with [answer]. */
    @Before
    fun start() {
        server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { s ->
                    val input = DataInputStream(s.getInputStream().buffered())
                    var length = 0
                    while (true) {
                        val line = generateSequence { input.read().takeIf { it >= 0 && it != '\n'.code } }
                            .map { it.toChar() }.joinToString("").trimEnd('\r')
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
                    }
                    val body = ByteArray(length).also { input.readFully(it) }
                    requests += body
                    val status = answer(body)
                    val reply = ByteArrayOutputStream().also { o ->
                        DataOutputStream(o).apply {
                            writeShort(0x0200); writeShort(status); writeInt(1); writeByte(0x01)
                            // A Create-Job the printer takes names its job: job-id 7.
                            if (body.size > 3 && body[3].toInt() == 0x05 && status < 0x0100) {
                                writeByte(0x02); writeByte(0x21); writeShort(6); writeBytes("job-id"); writeShort(4); writeInt(7)
                            }
                            writeByte(0x03)
                        }
                    }.toByteArray()
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/ipp\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(reply)
                    out.flush()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After
    fun stop() = server.close()

    private fun target() = "127.0.0.1:${server.localPort}/ipp/print".let { IppPrinter.Target("http://$it", "ipp://$it", listOf("application/pdf")) }

    private fun doc() = File.createTempFile("job", ".pdf").apply { writeBytes("%PDF-1.4 test".toByteArray()); deleteOnExit() }

    private val photo = JobOptions(copies = 2, color = true, media = "na_index-4x6_4x6in", mediaType = "photographic-glossy",
        mediaSize = 10160 to 15240, quality = 5, documentHandling = "separate-documents-collated-copies")

    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)

    @Test
    fun aPrinterThatRefusesMediaColGetsTheJobAgainWithout() {
        answer = { body -> if (body.has("media-col") || body.has("print-quality")) 0x040B else 0x0000 }
        val result = IppPrinter.sendFile(target(), "application/pdf", doc(), "Photo", photo)
        assertTrue(result.toString(), result is PrintResult.Success)
        assertEquals(2, requests.size)
        val second = requests[1]
        assertFalse(second.has("media-col") || second.has("print-quality") || second.has("multiple-document-handling"))
        assertTrue("the size still goes, by name", second.has("na_index-4x6_4x6in"))
        assertTrue("and so does the document", second.has("%PDF-1.4 test"))
    }

    @Test
    fun anActualSizeJobStillAsksForNoScalingWhenSentAgain() {
        answer = { body -> if (body.has("media-col")) 0x040B else 0x0000 }
        val result = IppPrinter.sendFile(target(), "image/jpeg", doc(), "Passport photos", photo.copy(scaling = "none"))
        assertTrue(result.toString(), result is PrintResult.Success)
        assertEquals(2, requests.size)
        val none = "print-scaling\u0000\u0004none"
        assertTrue(requests[0].has(none))
        assertFalse(requests[1].has("media-col"))
        assertTrue("the passport sheet must not be shrunk into the margins", requests[1].has(none))
    }

    /** The same for Create-Job, which a printer listing it gets first; the document follows by Send-Document. */
    @Test
    fun aPrinterThatRefusesMediaColOnCreateJobGetsTheJobAgainWithout() {
        answer = { body -> if (body.has("media-col") || body.has("print-quality")) 0x040B else 0x0000 }
        val target = target().copy(operations = listOf(0x0002, 0x0005, 0x0006, 0x0008))
        val control = JobControl()
        val result = IppPrinter.sendFile(target, "application/pdf", doc(), "Photo", photo, control)
        assertTrue(result.toString(), result is PrintResult.Success)
        assertEquals("Create-Job, again without, then Send-Document", listOf(5, 5, 6), requests.map { it[3].toInt() })
        val second = requests[1]
        assertFalse(second.has("media-col") || second.has("print-quality") || second.has("multiple-document-handling"))
        assertTrue("the size still goes, by name", second.has("na_index-4x6_4x6in"))
        assertFalse("Create-Job carries no document", second.has("%PDF-1.4 test"))
        val send = requests[2]
        assertTrue(send.has("job-id") && send.has("last-document") && send.has("%PDF-1.4 test"))
        assertEquals(listOf(7), control.printerJobs().map { it.id })
    }

    @Test
    fun otherRefusalsAreNotSentTwice() {
        answer = { 0x0405 } // client-error-not-possible
        val result = IppPrinter.sendFile(target(), "application/pdf", doc(), "Photo", photo)
        assertTrue(result is PrintResult.Failure)
        assertEquals(1, requests.size)
    }

    @Test
    fun aPlainJobIsNotSentTwice() {
        answer = { 0x040B }
        IppPrinter.sendFile(target(), "application/pdf", doc(), "Doc", photo.basic())
        assertEquals("nothing left to take out", 1, requests.size)
    }
}
