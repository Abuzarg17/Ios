package app.printjet

import app.printjet.scan.Escl
import app.printjet.scan.LocalPinTrust
import app.printjet.scan.MemoryPinStore
import app.printjet.scan.ScanException
import app.printjet.scan.ScannerClient
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.lang.reflect.Proxy
import java.util.Collections
import javax.net.ssl.SSLSession
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** ScannerClient against a fake eSCL scanner on localhost. */
class ScannerClientTest {

    private lateinit var server: FakeHttpServer
    private lateinit var base: String
    private val log = Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var postedXml = ""
    private val pages = ArrayDeque<ByteArray>()
    @Volatile private var busyAnswers = 0
    @Volatile private var postStatus = 201

    private fun sample(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("escl/$name")!!.use { it.readBytes() }

    private val xml = mapOf("Content-Type" to "text/xml")

    @Before
    fun startServer() {
        server = FakeHttpServer { r ->
            val path = r.path
            log += "${r.method} $path"
            synchronized(pages) {
                when {
                    path == "/eSCL/ScannerCapabilities" -> FakeHttpServer.Response(200, sample("hp-officejet-adf-capabilities.xml"), xml)
                    path == "/eSCL/ScannerStatus" -> FakeHttpServer.Response(200, sample("status-adf-empty.xml"), xml)
                    path == "/eSCL/ScanJobs" && r.method == "POST" -> {
                        postedXml = r.body.toString(Charsets.UTF_8)
                        // An absolute Location naming a host the phone can't reach, as some HPs send.
                        if (postStatus == 201) FakeHttpServer.Response(201, headers = mapOf("Location" to "http://localhost:9/eSCL/ScanJobs/job-1"))
                        else FakeHttpServer.Response(postStatus)
                    }
                    path == "/eSCL/ScanJobs/job-1/NextDocument" -> when {
                        busyAnswers > 0 -> { busyAnswers--; FakeHttpServer.Response(503) }
                        pages.isNotEmpty() -> FakeHttpServer.Response(200, pages.removeFirst(), mapOf("Content-Type" to "image/jpeg"))
                        else -> FakeHttpServer.Response(404)
                    }
                    path == "/eSCL/ScanJobs/job-1" && r.method == "DELETE" -> FakeHttpServer.Response(200)
                    else -> FakeHttpServer.Response(404)
                }
            }
        }
        base = "http://127.0.0.1:${server.port}/eSCL"
    }

    @After
    fun stopServer() = server.close()

    private fun client() = ScannerClient(base, MemoryPinStore()).apply { retryDelayMs = 10 }

    @Test
    fun scansTwoFeederPagesAfterABusyAnswer() {
        val dir = Files.createTempDirectory("scan").toFile()
        val c = client()
        val caps = c.capabilities()
        assertEquals("HP OfficeJet Pro 9010 series", caps.makeAndModel)
        assertEquals("ScannerAdfEmpty", c.status()!!.adfState)

        val job = c.start(Escl.scanSettingsXml(Escl.Settings(source = Escl.Source.FEEDER), caps))
        assertEquals("$base/ScanJobs/job-1", job)
        assertTrue(postedXml.contains("<pwg:InputSource>Feeder</pwg:InputSource>"))

        val one = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val two = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 4, 5, 6, 7)
        synchronized(pages) {
            pages += one
            pages += two
            busyAnswers = 2
        }
        val first = c.nextDocument(job, dir)!!
        val second = c.nextDocument(job, dir)!!
        assertNull(c.nextDocument(job, dir))
        assertArrayEquals(one, first.file.readBytes())
        assertArrayEquals(two, second.file.readBytes())
        assertEquals("image/jpeg", first.mime)
        // Two busy answers, two pages, then 404.
        assertEquals(5, log.count { it == "GET /eSCL/ScanJobs/job-1/NextDocument" })
        c.cancel(job)
        assertTrue("DELETE /eSCL/ScanJobs/job-1" in log)
        dir.deleteRecursively()
    }

    @Test
    fun refusalsBecomeMessages() {
        val c = client()
        postStatus = 409
        try { c.start("<x/>"); fail() } catch (e: ScanException.NotReady) { assertTrue(e.message!!.contains("feeder")) }
        postStatus = 503
        try { c.start("<x/>"); fail() } catch (_: ScanException.Busy) {}
        postStatus = 400
        try { c.start("<x/>"); fail() } catch (e: ScanException.Refused) { assertEquals(400, e.code) }
    }

    @Test
    fun nothingListeningIsUnreachable() {
        val dead = ScannerClient("http://127.0.0.1:1/eSCL", MemoryPinStore())
        try { dead.capabilities(1_000); fail() } catch (_: ScanException.Unreachable) {}
        assertNull(dead.status())
    }

    @Test
    fun abortStopsAWaitingPage() {
        val dir = Files.createTempDirectory("scan").toFile()
        val c = client().apply { retryDelayMs = 5_000 }
        busyAnswers = 100
        val t = Thread { Thread.sleep(300); c.abort() }.apply { start() }
        val started = System.currentTimeMillis()
        try { c.nextDocument("$base/ScanJobs/job-1", dir); fail() } catch (_: ScanException.Cancelled) {}
        assertTrue(System.currentTimeMillis() - started < 3_000)
        t.join()
        dir.deleteRecursively()
    }

    @Test
    fun localAddresses() {
        for (h in listOf("192.168.1.20", "10.0.0.5", "172.20.1.1", "169.254.3.4", "HP1234.local", "fe80::1", "[fd00::5]")) {
            assertTrue(h, LocalPinTrust.isLocal(h))
        }
        for (h in listOf("8.8.8.8", "172.32.0.1", "printjet-sable.vercel.app", "2001:db8::1", "192.168.1")) {
            assertFalse(h, LocalPinTrust.isLocal(h))
        }
    }

    /** A real self-signed certificate made with the JDK's keytool. */
    private fun selfSigned(alias: String): X509Certificate? {
        val dir = Files.createTempDirectory("ks").toFile()
        val ks = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        if (!keytool.exists()) return null
        val p = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
            "-dname", "CN=$alias", "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", "secret", "-keypass", "secret"
        ).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        if (p.waitFor() != 0) return null
        val store = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, "secret".toCharArray()) } }
        dir.deleteRecursively()
        return store.getCertificate(alias) as X509Certificate
    }

    @Test
    fun certificatesArePinnedPerLocalHost() {
        val a = selfSigned("printer-a")
        val b = selfSigned("printer-b")
        assumeTrue(a != null && b != null)
        val pins = MemoryPinStore()
        // First sight of a local printer: remembered.
        LocalPinTrust("192.168.1.20", pins).checkServerTrusted(arrayOf(a!!), "RSA")
        assertEquals(LocalPinTrust.fingerprint(a), pins.pin("192.168.1.20"))
        // Same certificate again: fine. A different one: refused.
        LocalPinTrust("192.168.1.20", pins).checkServerTrusted(arrayOf(a), "RSA")
        try { LocalPinTrust("192.168.1.20", pins).checkServerTrusted(arrayOf(b!!), "RSA"); fail() } catch (_: CertificateException) {}
        // Not on the local network: never trusted this way.
        try { LocalPinTrust("8.8.8.8", pins).checkServerTrusted(arrayOf(a), "RSA"); fail() } catch (_: CertificateException) {}
        assertNull(pins.pin("8.8.8.8"))

        // The name check: the pinned certificate on the same host passes; IPv6 in or out of
        // brackets is the same host (URL keeps them, Android's HTTP stack drops them).
        val v4 = LocalPinTrust("192.168.1.20", pins).hostnameVerifier
        assertTrue(v4.verify("192.168.1.20", session(a)))
        assertFalse(v4.verify("192.168.1.20", session(b!!)))
        assertFalse(v4.verify("192.168.1.21", session(a)))
        LocalPinTrust("[fd00::5]", pins).checkServerTrusted(arrayOf(a), "RSA")
        val v6 = LocalPinTrust("[fd00::5]", pins).hostnameVerifier
        assertTrue(v6.verify("fd00::5", session(a)))
        assertTrue(v6.verify("[fd00::5]", session(a)))
    }

    /** An SSLSession that only knows its peer's certificate. */
    private fun session(cert: X509Certificate): SSLSession =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SSLSession::class.java)) { _, method, _ ->
            if (method.name == "getPeerCertificates") arrayOf<java.security.cert.Certificate>(cert) else null
        } as SSLSession
}
