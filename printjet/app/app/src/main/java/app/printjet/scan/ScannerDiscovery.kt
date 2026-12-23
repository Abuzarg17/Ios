package app.printjet.scan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A scanner's eSCL roots, tried in order (plain HTTP first: no certificate to check). */
data class Scanner(
    /** Bonjour name, or "printer:<host>" when found at a printer's address. */
    val id: String,
    val name: String,
    val bases: List<String>,
    /** From the TXT record: "platen", "adf" or "platen,adf"; empty when unknown. */
    val inputs: String = "",
    val isDemo: Boolean = false
) {
    val host: String get() = runCatching { java.net.URI(bases.first()).host }.getOrNull().orEmpty().trim('[', ']')
}

/**
 * Finds eSCL (AirScan) scanners with NsdManager: _uscan._tcp (HTTP) and _uscans._tcp (HTTPS).
 * The TXT record gives the eSCL root ("rs", usually eSCL), the model ("ty") and the inputs ("is").
 * Many HP printers don't advertise _uscan but still answer eSCL on their own address; [candidates]
 * lists the roots to try there (ScanModel probes them).
 */
class ScannerDiscovery(context: Context) {

    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val main = Handler(Looper.getMainLooper())

    private data class Service(val type: String, val host: String?, val port: Int, val txt: Map<String, String>)

    private val lock = Any()
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    /** Bonjour name -> type -> service. */
    private val services = LinkedHashMap<String, MutableMap<String, Service>>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val retries = HashMap<String, Int>()
    private var resolving = false
    private var generation = 0
    private var multicast: WifiManager.MulticastLock? = null

    private val _scanners = MutableStateFlow<List<Scanner>>(emptyList())
    val scanners: StateFlow<List<Scanner>> = _scanners

    fun start() {
        val manager = nsd ?: return
        synchronized(lock) {
            stopLocked()
            generation++
            multicast = wifi?.createMulticastLock("printjet-scan")?.apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
            for (type in TYPES) {
                val l = listener(generation)
                listeners += l
                runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l) }
                    .onFailure { Log.w(TAG, "scanner discovery $type didn't start: ${it.message}") }
            }
        }
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        for (l in listeners) runCatching { nsd?.stopServiceDiscovery(l) }
        listeners.clear()
        queue.clear()
        retries.clear()
        resolving = false
        multicast?.let { m -> runCatching { if (m.isHeld) m.release() } }
        multicast = null
    }

    private fun typeOf(info: NsdServiceInfo) = info.serviceType.trim('.').removeSuffix(".local").trim('.')

    private fun listener(gen: Int) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
            Log.w(TAG, "scanner discovery failed for $serviceType: error $errorCode")
        }

        override fun onServiceFound(info: NsdServiceInfo) {
            synchronized(lock) {
                if (gen != generation) return
                Log.d(TAG, "found scanner ${info.serviceName} (${info.serviceType})")
                queue.addLast(info)
                pumpLocked()
            }
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            synchronized(lock) {
                val byType = services[info.serviceName] ?: return
                byType.remove(typeOf(info))
                if (byType.isEmpty()) services.remove(info.serviceName)
                publishLocked()
            }
        }
    }

    // NsdManager resolves one service at a time on older Android versions (and PrinterDiscovery
    // may be resolving too), so resolves are queued and retried when it says it is busy.
    private fun pumpLocked() {
        if (resolving) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        try {
            @Suppress("DEPRECATION")
            nsd?.resolveService(next, resolver(generation, next))
        } catch (e: Exception) {
            resolving = false
            pumpLocked()
        }
    }

    private fun resolver(gen: Int, original: NsdServiceInfo) = object : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
            synchronized(lock) {
                if (gen != generation) return
                resolving = false
                val key = "${original.serviceName}|${original.serviceType}"
                val attempt = (retries[key] ?: 0) + 1
                retries[key] = attempt
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempt <= 6) {
                    main.postDelayed({
                        synchronized(lock) {
                            if (gen == generation) {
                                queue.addFirst(original)
                                pumpLocked()
                            }
                        }
                    }, 400L * attempt)
                    return
                }
                pumpLocked()
            }
        }

        override fun onServiceResolved(info: NsdServiceInfo) {
            synchronized(lock) {
                if (gen != generation) return
                resolving = false
                val type = typeOf(original)
                val txt = LinkedHashMap<String, String>()
                for ((k, v) in info.attributes) txt[k.lowercase()] = v?.toString(Charsets.UTF_8).orEmpty()
                services.getOrPut(original.serviceName) { LinkedHashMap() }[type] =
                    Service(type, hostOf(info), info.port, txt)
                Log.d(TAG, "scanner ${original.serviceName} $type -> ${hostOf(info)}:${info.port} rs=${txt["rs"]}")
                publishLocked()
                pumpLocked()
            }
        }
    }

    private fun hostOf(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
        else @Suppress("DEPRECATION") listOfNotNull(info.host)
        val best = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        return best?.hostAddress?.substringBefore('%')
    }

    private fun publishLocked() {
        _scanners.value = services.mapNotNull { (name, byType) ->
            // HTTP first, then HTTPS.
            val ordered = listOf("_uscan._tcp", "_uscans._tcp").mapNotNull { byType[it] }
            val bases = ordered.mapNotNull { s -> s.host?.let { base(if (s.type == "_uscans._tcp") "https" else "http", it, s.port, s.txt["rs"]) } }
            if (bases.isEmpty()) return@mapNotNull null
            val txt = ordered.flatMap { it.txt.entries }.associate { it.key to it.value }
            Scanner(
                id = name,
                name = txt["ty"]?.trim()?.takeIf { it.isNotEmpty() } ?: name,
                bases = bases.distinct(),
                inputs = txt["is"].orEmpty()
            )
        }.sortedBy { it.name.lowercase() }
    }

    companion object {
        private const val TAG = "PrintJet"
        private val TYPES = listOf("_uscan._tcp.", "_uscans._tcp.")

        fun base(scheme: String, host: String, port: Int, rs: String?): String {
            val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val root = (rs ?: "eSCL").trim('/').ifEmpty { "eSCL" }
            return "$scheme://$h:$port/$root"
        }

        /** Roots to try at a printer's address when it doesn't advertise a scanner. */
        fun candidates(host: String): List<String> =
            listOf(base("http", host, 80, null), base("https", host, 443, null), base("http", host, 8080, null))
    }
}
