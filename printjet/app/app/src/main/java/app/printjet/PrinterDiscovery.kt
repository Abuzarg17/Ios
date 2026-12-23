package app.printjet

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

enum class Transport(val label: String, val rank: Int) {
    IPP("IPP", 0),
    IPPS("IPPS", 1),
    APPSOCKET("AppSocket", 2),
    LPD("LPD", 3);

    companion object {
        fun fromServiceType(type: String): Transport? = when (normalizeType(type)) {
            "_ipp._tcp" -> IPP
            "_ipps._tcp" -> IPPS
            "_pdl-datastream._tcp" -> APPSOCKET
            "_printer._tcp" -> LPD
            else -> null
        }
    }
}

// Discovery reports "_ipp._tcp." but resolved services often come back as "._ipp._tcp".
fun normalizeType(type: String): String = type.trim('.').removeSuffix(".local")

/** One advertised service of a printer (a printer usually advertises several). */
data class Endpoint(
    val transport: Transport,
    val serviceName: String,
    val host: String?,
    val port: Int,
    val attributes: Map<String, String>,
    /** Known only by its address (typed in, SNMP or BJNP), not advertised with Bonjour. */
    val byAddress: Boolean = false
)

/** A physical printer: every service advertised from the same address. */
data class DiscoveredPrinter(
    val key: String,
    val endpoints: List<Endpoint>,
    val isDemo: Boolean = false,
    /** The name its owner gave it ([PrinterNames]), if any. */
    val nickname: String? = null
) {
    val primary: Endpoint get() = endpoints.minBy { it.transport.rank }
    val ippEndpoint: Endpoint? get() = endpoints.firstOrNull { it.transport == Transport.IPP }
    val ippsEndpoint: Endpoint? get() = endpoints.firstOrNull { it.transport == Transport.IPPS }

    private val txt: Map<String, String>
        get() = (ippEndpoint ?: ippsEndpoint ?: primary).attributes

    /** The Bonjour TXT "URF" record (AirPrint raster abilities, such as DM3), if any. */
    val urfTxt: String?
        get() = endpoints.firstNotNullOfOrNull { e -> e.attributes.entries.firstOrNull { it.key.equals("URF", ignoreCase = true) }?.value }

    /** The name to show: the owner's, or the printer's own. */
    val displayName: String get() = nickname ?: title

    /** Address and place; the model first when a nickname stands in its place. */
    val subtitle: String
        get() = listOfNotNull(title.takeIf { nickname != null }, displayHost, location).distinct().joinToString(" · ")

    /** The printer's own name, usually its model. */
    val title: String
        get() = txt["ty"]?.takeIf { it.isNotBlank() }
            ?: txt["product"]?.trim('(', ')')?.takeIf { it.isNotBlank() }
            ?: primary.serviceName

    val host: String? get() = primary.host
    val displayHost: String? get() = host?.substringBefore('%')
    val location: String? get() = txt["note"]?.takeIf { it.isNotBlank() }
    val transports: List<Transport> get() = endpoints.map { it.transport }.distinct().sortedBy { it.rank }
    val formats: List<String>
        get() = (txt["pdl"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val color: Boolean? get() = txt["Color"]?.equals("T", ignoreCase = true)
    val duplex: Boolean? get() = txt["Duplex"]?.equals("T", ignoreCase = true)
    val adminUrl: String? get() = txt["adminurl"]?.takeIf { it.startsWith("http") }
}

/**
 * Finds network printers with NsdManager. A scan runs for [SCAN_WINDOW_MS], then
 * settles: printers that did not answer this scan are removed, the rest stay.
 */
class PrinterDiscovery(context: Context) {

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivity =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _printers = MutableStateFlow<List<DiscoveredPrinter>>(emptyList())
    val printers: StateFlow<List<DiscoveredPrinter>> = _printers

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    /** True when the phone isn't on Wi-Fi or Ethernet, so there's no LAN to scan. */
    private val _offline = MutableStateFlow(false)
    val offline: StateFlow<Boolean> = _offline

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val serviceTypes = listOf(
        "_ipp._tcp.",
        "_ipps._tcp.",
        "_pdl-datastream._tcp.",
        "_printer._tcp."
    )

    private val prefs = appContext.getSharedPreferences("printjet-printers", MODE_PRIVATE)
    private val names = PrinterNames(appContext)
    private val manual = LinkedHashMap<String, Endpoint>()

    private val lock = Any()
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val endpoints = LinkedHashMap<String, Endpoint>()
    private val seenThisScan = HashSet<String>()
    private val retries = HashMap<String, Int>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var generation = 0
    private var startFailures = 0
    private var multicastLock: WifiManager.MulticastLock? = null
    private var snmpThread: Thread? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { finishScan() }

    init {
        for (saved in prefs.getStringSet(PREF_MANUAL, emptySet()).orEmpty()) {
            val parsed = parsePrinterAddress(saved) ?: continue
            manual[manualKey(parsed.first, parsed.second)] = manualEndpoint(parsed.first, parsed.second)
        }
        publishLocked()
    }

    /** Remembers a printer the scan missed. Returns an error message, or null when it was added. */
    fun addByAddress(text: String): String? {
        val parsed = parsePrinterAddress(text) ?: return "Enter an IP address, like 192.168.1.20"
        synchronized(lock) {
            manual[manualKey(parsed.first, parsed.second)] = manualEndpoint(parsed.first, parsed.second)
            prefs.edit().putStringSet(PREF_MANUAL, manual.keys.map { it.removePrefix("manual@") }.toSet()).apply()
            publishLocked()
        }
        Log.i(TAG, "manual printer ${parsed.first}:${parsed.second}")
        return null
    }

    /** Gives [p] the name [name], or its own name back when blank. */
    fun rename(p: DiscoveredPrinter, name: String) {
        synchronized(lock) {
            names.set(p, name)
            publishLocked()
        }
    }

    fun start(force: Boolean = false) {
        mainHandler.removeCallbacks(autoStop)
        synchronized(lock) {
            teardownLocked()
            _error.value = null
            if (!force && !onLocalNetwork()) {
                Log.i(TAG, "scan skipped: not on Wi-Fi or Ethernet")
                _offline.value = true
                _scanning.value = false
                return
            }
            _offline.value = false
            generation++
            startFailures = 0
            seenThisScan.clear()

            multicastLock = wifiManager.createMulticastLock("printjet-nsd").apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }

            Log.i(TAG, "scan started (generation $generation, force=$force)")
            _scanning.value = true
            val gen = generation
            snmpThread = Thread {
                val targets = snmpTargets()
                val hits = runCatching { Snmp.probe(targets, SNMP_PORT, SNMP_WAIT_MS) }
                    .getOrElse {
                        Log.w(TAG, "snmp scan failed: ${it.message}")
                        emptyList()
                    }
                val canons = runCatching { Bjnp.probe(targets, BJNP_WAIT_MS) }
                    .getOrElse {
                        Log.w(TAG, "bjnp scan failed: ${it.message}")
                        emptyList()
                    }
                synchronized(lock) {
                    if (gen != generation) return@Thread
                    for (hit in hits) addSnmpLocked(hit)
                    for (hit in canons) addBjnpLocked(hit)
                    if (hits.isNotEmpty() || canons.isNotEmpty()) publishLocked()
                    Log.i(TAG, "snmp finished: ${hits.size} printers; canon: ${canons.size}")
                }
            }.also { it.name = "printjet-snmp"; it.start() }
            for (type in serviceTypes) {
                val listener = discoveryListener(generation)
                listeners.add(listener)
                runCatching {
                    nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                }
            }
        }
        mainHandler.postDelayed(autoStop, SCAN_WINDOW_MS)
    }

    fun stop() {
        mainHandler.removeCallbacks(autoStop)
        synchronized(lock) {
            teardownLocked()
            _scanning.value = false
        }
    }

    private fun finishScan() {
        snmpThread?.join(1_000)
        synchronized(lock) {
            teardownLocked()
            endpoints.keys.retainAll(seenThisScan)
            publishLocked()
            Log.i(TAG, "scan finished: ${_printers.value.size} printers, ${endpoints.size} services")
            _scanning.value = false
        }
    }

    private fun teardownLocked() {
        for (l in listeners) runCatching { nsdManager.stopServiceDiscovery(l) }
        listeners.clear()
        resolveQueue.clear()
        retries.clear()
        resolving = false
        multicastLock?.let { ml -> runCatching { if (ml.isHeld) ml.release() } }
        multicastLock = null
        snmpThread?.interrupt()
    }

    @Suppress("DEPRECATION")
    private fun snmpTargets(): List<InetAddress> {
        val targets = linkedSetOf(InetAddress.getByName("255.255.255.255"))
        val dhcp = wifiManager.dhcpInfo
        if (dhcp != null && dhcp.ipAddress != 0) {
            targets.add(InetAddress.getByName(Snmp.broadcastAddress(dhcp.ipAddress, dhcp.netmask)))
        }
        return targets.toList()
    }

    private fun addSnmpLocked(hit: Snmp.Hit) {
        val already = endpoints.values.any {
            it.host == hit.host && (it.transport == Transport.IPP || it.transport == Transport.IPPS)
        }
        if (already) {
            Log.i(TAG, "snmp ${hit.host} already found over mDNS")
            return
        }
        val key = "snmp@${hit.host}"
        seenThisScan.add(key)
        endpoints[key] = Endpoint(
            transport = Transport.IPP,
            serviceName = hit.name,
            host = hit.host,
            port = 631,
            attributes = mapOf("ty" to hit.name, "note" to "Found by SNMP", "rp" to "ipp/print"),
            byAddress = true
        )
        Log.i(TAG, "snmp ${hit.name} -> ${hit.host}:631")
    }

    private fun addBjnpLocked(hit: Bjnp.Hit) {
        val already = endpoints.values.any {
            it.host == hit.host && (it.transport == Transport.IPP || it.transport == Transport.IPPS)
        } || manual.values.any { it.host == hit.host }
        if (already) {
            Log.i(TAG, "canon ${hit.host} already listed")
            return
        }
        val key = "bjnp@${hit.host}"
        seenThisScan.add(key)
        endpoints[key] = Endpoint(
            transport = Transport.IPP,
            serviceName = hit.model,
            host = hit.host,
            port = 631,
            attributes = mapOf("ty" to hit.model, "note" to "Canon, found by BJNP", "rp" to "ipp/print"),
            byAddress = true
        )
        Log.i(TAG, "canon ${hit.model} -> ${hit.host}:631")
    }

    @Suppress("DEPRECATION")
    private fun onLocalNetwork(): Boolean = connectivity.allNetworks.any { network ->
        val caps = connectivity.getNetworkCapabilities(network) ?: return@any false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun keyOf(info: NsdServiceInfo) = "${info.serviceName}@${normalizeType(info.serviceType)}"

    private fun discoveryListener(gen: Int) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}

        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
            synchronized(lock) {
                if (gen != generation) return
                Log.w(TAG, "discovery failed to start for $serviceType: error $errorCode")
                startFailures++
                if (startFailures == serviceTypes.size) {
                    _error.value = "Network discovery didn't start (error $errorCode). " +
                        "Turn Wi-Fi off and on, then scan again."
                }
            }
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            synchronized(lock) {
                if (gen != generation || !_scanning.value) return
                Log.d(TAG, "found ${keyOf(serviceInfo)}")
                seenThisScan.add(keyOf(serviceInfo))
                resolveQueue.addLast(serviceInfo)
                pumpLocked()
            }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            synchronized(lock) {
                val key = keyOf(serviceInfo)
                Log.d(TAG, "lost $key")
                seenThisScan.remove(key)
                if (endpoints.remove(key) != null) publishLocked()
            }
        }
    }

    // NsdManager resolves one service at a time on older Android versions, so
    // resolves are queued and retried when the system reports it is busy.
    private fun pumpLocked() {
        if (resolving) return
        val next = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsdManager.resolveService(next, resolveListener(generation, next))
        } catch (e: Exception) {
            resolving = false
            pumpLocked()
        }
    }

    private fun resolveListener(gen: Int, original: NsdServiceInfo) =
        object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                synchronized(lock) {
                    if (gen != generation) return
                    resolving = false
                    Log.d(TAG, "resolve failed for ${keyOf(original)}: error $errorCode")
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                        val key = keyOf(original)
                        val attempt = (retries[key] ?: 0) + 1
                        retries[key] = attempt
                        if (attempt <= MAX_RESOLVE_RETRIES) {
                            mainHandler.postDelayed({
                                synchronized(lock) {
                                    if (gen == generation) {
                                        resolveQueue.addFirst(original)
                                        pumpLocked()
                                    }
                                }
                            }, 300L * attempt)
                            return
                        }
                    }
                    pumpLocked()
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    if (gen != generation) return
                    resolving = false
                    val transport = Transport.fromServiceType(original.serviceType)
                    Log.d(TAG, "resolved ${keyOf(original)} -> ${hostOf(serviceInfo)}:${serviceInfo.port} txt=${serviceInfo.attributes.keys}")
                    if (transport != null) {
                        endpoints[keyOf(original)] = Endpoint(
                            transport = transport,
                            serviceName = serviceInfo.serviceName,
                            host = hostOf(serviceInfo),
                            port = serviceInfo.port,
                            attributes = attributesOf(serviceInfo)
                        )
                        publishLocked()
                    }
                    pumpLocked()
                }
            }
        }

    private fun hostOf(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                info.hostAddresses
            } else {
                @Suppress("DEPRECATION")
                listOfNotNull(info.host)
            }
        val best = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        return best?.hostAddress
    }

    private fun attributesOf(info: NsdServiceInfo): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for ((k, v) in info.attributes) out[k] = v?.toString(Charsets.UTF_8) ?: ""
        return out
    }

    private fun publishLocked() {
        _printers.value = (endpoints.values + manual.values)
            .groupBy { it.host ?: it.serviceName }
            .map { (key, eps) -> DiscoveredPrinter(key = key, endpoints = eps).let { it.copy(nickname = names.of(it)) } }
            .sortedBy { it.displayName.lowercase() }
    }

    companion object {
        private const val TAG = "PrintJet"
        const val SCAN_WINDOW_MS = 10_000L
        private const val SNMP_PORT = 161
        private const val SNMP_WAIT_MS = 2_500
        private const val BJNP_WAIT_MS = 1_500
        private const val MAX_RESOLVE_RETRIES = 5
        private const val PREF_MANUAL = "manual"
    }
}

/** "192.168.1.20" or "192.168.1.20:631". */
fun parsePrinterAddress(text: String): Pair<String, Int>? {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
    val host: String
    val portText: String?
    if (trimmed.startsWith('[')) {
        val end = trimmed.indexOf(']')
        if (end < 0) return null
        host = trimmed.substring(1, end)
        portText = trimmed.substring(end + 1).removePrefix(":").ifEmpty { null }
    } else if (trimmed.count { it == ':' } == 1) {
        host = trimmed.substringBefore(':')
        portText = trimmed.substringAfter(':')
    } else {
        host = trimmed
        portText = null
    }
    if (host.isEmpty()) return null
    val port = portText?.toIntOrNull() ?: 631
    if (port !in 1..65535) return null
    return host to port
}

private fun manualKey(host: String, port: Int) = "manual@$host:$port"

private fun manualEndpoint(host: String, port: Int) = Endpoint(
    transport = Transport.IPP,
    serviceName = host,
    host = host,
    port = port,
    attributes = mapOf("rp" to "ipp/print", "note" to "Added by IP"),
    byAddress = true
)
