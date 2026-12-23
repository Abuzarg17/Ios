package app.printjet.scan

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** A failed scan, with a message for the user. */
sealed class ScanException(message: String) : IOException(message) {
    class Unreachable : ScanException("The scanner didn't answer. Check that the printer is on and on the same Wi-Fi.")
    class Busy : ScanException("The scanner is busy with another job. Try again in a moment.")
    class Refused(val code: Int) : ScanException("The scanner refused these settings (HTTP $code). Try another resolution or colour.")
    class NotReady(why: String) : ScanException(why)
    class Certificate : ScanException("The scanner's security certificate changed since PrintJet last used it, so PrintJet stopped. If the printer was reset or updated, forget its certificate in the scanner menu.")
    class Cancelled : ScanException("Scan cancelled.")
    class NothingScanned : ScanException("The scanner finished without sending a page.")
}

/** Where certificates seen on local scanners are remembered, one per host. */
interface PinStore {
    fun pin(host: String): String?
    fun save(host: String, pin: String)
    fun forget(host: String)
}

class MemoryPinStore : PinStore {
    private val map = HashMap<String, String>()
    @Synchronized override fun pin(host: String) = map[host]
    @Synchronized override fun save(host: String, pin: String) { map[host] = pin }
    @Synchronized override fun forget(host: String) { map.remove(host) }
}

/**
 * HTTPS for a scanner's own self-signed certificate, without trusting every certificate
 * (HANDBOOK §8): the first certificate a *local* host shows is remembered, and after that the
 * host must show the same one. Hosts that are not on the local network get no exception.
 */
class LocalPinTrust(private val host: String, private val pins: PinStore) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("not a server")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val seen = fingerprint(leaf)
        val known = pins.pin(host)
        when {
            known == seen -> return
            known != null -> throw CertificateException("certificate for $host changed")
            !isLocal(host) -> throw CertificateException("$host is not on the local network")
            else -> pins.save(host, seen)
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    /**
     * The name check is replaced by the pin: printer certificates name the printer, not its IP.
     * java.net.URL gives an IPv6 host in brackets and Android's HTTP stack passes it without,
     * so both are compared bare.
     */
    val hostnameVerifier = HostnameVerifier { name, session ->
        val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
        bare(name) == bare(host) && leaf != null && pins.pin(host) == fingerprint(leaf)
    }

    fun socketFactory(): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@LocalPinTrust), null) }.socketFactory

    companion object {
        private fun bare(host: String?) = host.orEmpty().trim('[', ']').lowercase()

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

        /**
         * A private IPv4 address (10/8, 172.16/12, 192.168/16, 169.254/16), an IPv6 link-local or
         * unique-local one, or a Bonjour .local name.
         */
        fun isLocal(host: String): Boolean {
            val h = host.lowercase().trim('[', ']', '.')
            if (h.endsWith(".local")) return true
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                return a == 10 || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 172 && b in 16..31)
            }
            return h.contains(':') && (h.startsWith("fe80:") || h.startsWith("fd") || h.startsWith("fc"))
        }
    }
}

/** A scanned file on disk and its type. */
data class ScannedFile(val file: File, val mime: String)

/**
 * Talks eSCL to one scanner. [base] is its eSCL root, e.g. http://192.168.1.20:80/eSCL. Every
 * call blocks: run it on Dispatchers.IO. [abort] stops a call in progress from another thread.
 */
class ScannerClient(val base: String, private val pins: PinStore) {

    @Volatile private var active: HttpURLConnection? = null
    @Volatile private var aborted = false

    /** For tests: how long to wait between NextDocument tries while the page is still scanning. */
    var retryDelayMs = 2_000L

    private val host: String = runCatching { URL(base).host }.getOrDefault("")

    private fun open(path: String, method: String, connectMs: Int, readMs: Int): HttpURLConnection {
        if (aborted) throw ScanException.Cancelled()
        val url = URL(if (path.startsWith("http")) path else base.trimEnd('/') + "/" + path)
        val c = url.openConnection() as HttpURLConnection
        if (c is HttpsURLConnection) {
            val trust = LocalPinTrust(url.host, pins)
            c.sslSocketFactory = trust.socketFactory()
            c.hostnameVerifier = trust.hostnameVerifier
        }
        c.requestMethod = method
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("Accept-Encoding", "identity")
        active = c
        // abort() may have run between the check above and now, before it could see [c].
        if (aborted) {
            c.disconnect()
            throw ScanException.Cancelled()
        }
        return c
    }

    private inline fun <T> call(path: String, method: String, connectMs: Int, readMs: Int, block: (HttpURLConnection) -> T): T {
        val c = open(path, method, connectMs, readMs)
        try {
            return block(c)
        } catch (e: ScanException) {
            throw e
        } catch (e: javax.net.ssl.SSLException) {
            if (aborted) throw ScanException.Cancelled()
            if (e.causeChain().any { it is CertificateException && it.message?.contains("changed") == true }) throw ScanException.Certificate()
            throw ScanException.Unreachable()
        } catch (e: IOException) {
            if (aborted) throw ScanException.Cancelled()
            throw ScanException.Unreachable()
        } finally {
            c.disconnect()
            if (active === c) active = null
        }
    }

    fun capabilities(timeoutMs: Int = 6_000): Escl.Capabilities =
        call("ScannerCapabilities", "GET", timeoutMs, timeoutMs) { c ->
            if (c.responseCode != 200) throw ScanException.Unreachable()
            Escl.parseCapabilities(c.inputStream.use { it.readLimited(MAX_XML) }) ?: throw ScanException.Unreachable()
        }

    fun status(): Escl.Status? = runCatching {
        call("ScannerStatus", "GET", 6_000, 6_000) { c ->
            if (c.responseCode != 200) null else Escl.parseStatus(c.inputStream.use { it.readLimited(MAX_XML) })
        }
    }.getOrNull()

    /** Starts a job and returns its address. */
    fun start(xml: String): String = call("ScanJobs", "POST", 8_000, 30_000) { c ->
        c.doOutput = true
        c.setRequestProperty("Content-Type", "text/xml; charset=utf-8")
        val body = xml.toByteArray(Charsets.UTF_8)
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        when (val code = c.responseCode) {
            200, 201 -> c.getHeaderField("Location")?.let { Escl.jobUrl(it, base) } ?: throw ScanException.Refused(code)
            503 -> throw ScanException.Busy()
            // HP answers 409 Conflict when the feeder is empty or the scanner is in use.
            409 -> throw ScanException.NotReady("The scanner couldn't start. If you're using the feeder, check that it has paper, then try again.")
            else -> throw ScanException.Refused(code)
        }
    }

    /**
     * The job's next page, saved in [dir]. Null when there are no more (404, or 410 on some
     * models). Some scanners answer 503 while the page is still being scanned: that is retried
     * for about a minute.
     */
    fun nextDocument(job: String, dir: File): ScannedFile? {
        repeat(NEXT_TRIES) { attempt ->
            val result: Any? = call("$job/NextDocument", "GET", 8_000, 300_000) { c ->
                when (val code = c.responseCode) {
                    200 -> {
                        val mime = (c.contentType ?: "").lowercase().substringBefore(';').trim()
                        val ext = if (mime.contains("pdf")) "pdf" else "jpg"
                        val out = File(dir, "scan-${System.nanoTime()}.$ext")
                        try {
                            c.inputStream.use { i -> FileOutputStream(out).use { o -> i.copyTo(o, 64 * 1024) } }
                        } catch (e: IOException) {
                            out.delete()
                            throw e
                        }
                        if (out.length() == 0L) {
                            out.delete()
                            throw ScanException.NothingScanned()
                        }
                        ScannedFile(out, mime.ifEmpty { "image/jpeg" })
                    }
                    404, 410 -> null
                    503 -> if (attempt < NEXT_TRIES - 1) RETRY else throw ScanException.Busy()
                    else -> throw ScanException.Refused(code)
                }
            }
            if (result !== RETRY) return result as ScannedFile?
            sleepUnlessAborted(retryDelayMs)
        }
        return null
    }

    /** Cancels the job on the scanner; best effort. */
    fun cancel(job: String) {
        runCatching { call(job, "DELETE", 4_000, 4_000) { it.responseCode } }
    }

    /** Stops the call in progress (from any thread); later calls throw Cancelled. */
    fun abort() {
        aborted = true
        runCatching { active?.disconnect() }
    }

    /** Lets calls run again after [abort], e.g. to send the DELETE for the job. */
    fun resume() {
        aborted = false
    }

    private fun sleepUnlessAborted(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (aborted) throw ScanException.Cancelled()
            Thread.sleep(minOf(100L, ms))
        }
    }

    override fun toString() = "ScannerClient($base, host=$host)"

    companion object {
        private const val MAX_XML = 1 shl 20
        private const val NEXT_TRIES = 30
        private val RETRY = Any()
    }
}

private fun Throwable.causeChain(): Sequence<Throwable> = generateSequence(this) { it.cause }

/** Reads at most [limit] bytes; a scanner's XML is a few KB. */
internal fun InputStream.readLimited(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > limit) throw IOException("response too large")
    }
    return out.toByteArray()
}
