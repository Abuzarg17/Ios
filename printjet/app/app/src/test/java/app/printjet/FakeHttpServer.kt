package app.printjet

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

/**
 * A small HTTP/1.1 server on 127.0.0.1 for tests (the JDK's com.sun HttpServer isn't on the
 * Android unit-test classpath). One request per connection; the handler answers each.
 */
class FakeHttpServer(private val handler: (Request) -> Response) : AutoCloseable {

    class Request(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

    class Response(val code: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap())

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    init {
        thread(isDaemon = true, name = "fake-http") {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: SocketException) { break }
                thread(isDaemon = true) {
                    client.use { s ->
                        runCatching {
                            val input = BufferedInputStream(s.getInputStream())
                            val requestLine = readLine(input) ?: return@runCatching
                            val headers = LinkedHashMap<String, String>()
                            while (true) {
                                val line = readLine(input) ?: break
                                if (line.isEmpty()) break
                                headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
                            }
                            val length = headers["content-length"]?.toIntOrNull() ?: 0
                            val body = ByteArray(length)
                            var read = 0
                            while (read < length) {
                                val n = input.read(body, read, length - read)
                                // Closed in the middle: half a request is none.
                                if (n < 0) return@runCatching
                                read += n
                            }
                            val parts = requestLine.split(' ')
                            val r = handler(Request(parts[0], parts.getOrElse(1) { "/" }.substringBefore('?'), headers, body))
                            val out = s.getOutputStream()
                            val head = StringBuilder("HTTP/1.1 ${r.code} X\r\n")
                            r.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
                            head.append("Content-Length: ${r.body.size}\r\nConnection: close\r\n\r\n")
                            out.write(head.toString().toByteArray())
                            out.write(r.body)
                            out.flush()
                        }
                    }
                }
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (buf.size() == 0) null else buf.toString(Charsets.ISO_8859_1.name())
            if (c == '\n'.code) return buf.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
            buf.write(c)
        }
    }

    override fun close() = socket.close()
}
