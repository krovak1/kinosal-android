package cz.marek.kinosal

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Nalezený Samba server. */
data class FoundServer(
    val ip: String,
    val name: String,
    val workgroup: String = "",
    val sources: Set<String> = emptySet(),     // mDNS | NetBIOS | sken
    val port: Int = 445,
) {
    val title: String get() = name.ifBlank { ip }
}

/**
 * Automatické hledání Samba serverů v místní síti – mDNS (_smb._tcp), NetBIOS (UDP 137)
 * a sken podsítě (TCP 445). Vše paralelně, výsledky průběžně ve [servers], celkem max ~8 s.
 */
class NetDiscovery(context: Context) {
    private val app = context.applicationContext
    private val _servers = MutableStateFlow<List<FoundServer>>(emptyList())
    val servers: StateFlow<List<FoundServer>> = _servers
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private val found = LinkedHashMap<String, FoundServer>()
    private var job: Job? = null

    companion object {
        const val TOTAL_MS = 8_000L
        private const val SCAN_TIMEOUT = 400
        private const val PARALLEL = 64
    }

    // ------------------------------------------------------------ sloučení výsledků podle IP
    private fun add(ip: String, name: String?, source: String, workgroup: String? = null) {
        if (!NetUtil.isIpv4(ip)) return
        synchronized(found) {
            val old = found[ip]
            val cleanName = name?.trim()?.trimEnd('.')?.removeSuffix(".local").orEmpty()
            // mDNS/NetBIOS jméno má přednost před reverzním DNS
            val newName = when {
                old == null -> cleanName
                source != "sken" && cleanName.isNotBlank() && (old.name.isBlank() || "sken" in old.sources && old.sources.size == 1) -> cleanName
                old.name.isBlank() -> cleanName
                else -> old.name
            }
            found[ip] = FoundServer(
                ip = ip, name = newName,
                workgroup = workgroup?.takeIf { it.isNotBlank() } ?: old?.workgroup.orEmpty(),
                sources = (old?.sources ?: emptySet()) + source,
            )
            _servers.value = found.values.sortedWith(compareBy({ it.name.isBlank() }, { it.title.lowercase() }))
        }
    }

    /** Spustí hledání (předchozí se zruší). */
    fun start(scope: CoroutineScope) {
        job?.cancel()
        synchronized(found) { found.clear() }
        _servers.value = emptyList()
        _running.value = true
        _status.value = "Hledám servery v síti…"
        job = scope.launch(Dispatchers.IO) {
            val lock: WifiManager.MulticastLock? = try {
                (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("kinosal-discovery")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (_: Exception) {
                null
            }
            try {
                withTimeoutOrNull(TOTAL_MS + 1_500) {
                    val (ip, prefix) = localIpv4() ?: (null to 24)
                    val jobs = listOf(
                        launch { mdns() },
                        launch { netbiosBroadcast(ip, prefix) },
                        launch { if (ip != null) scanSubnet(ip, prefix) },
                    )
                    jobs.joinAll()
                }
            } finally {
                try { lock?.release() } catch (_: Exception) {}
                _running.value = false
                val n = _servers.value.size
                _status.value = if (n == 0) "V síti se nenašel žádný Samba server." else "Nalezeno serverů: $n"
            }
        }
    }

    fun stop() {
        job?.cancel()
        _running.value = false
    }

    /** Vlastní IPv4 adresa a prefix aktivní sítě. */
    private fun localIpv4(): Pair<String, Int>? {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val net = cm.activeNetwork ?: return null
        val lp = cm.getLinkProperties(net) ?: return null
        for (la in lp.linkAddresses) {
            val a = la.address
            if (a is Inet4Address && !a.isLoopbackAddress) return (a.hostAddress ?: continue) to la.prefixLength
        }
        return null
    }

    // ------------------------------------------------------------ 1) mDNS / DNS-SD
    @Suppress("DEPRECATION")
    private suspend fun mdns() {
        val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val toResolve = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                toResolve.trySend(serviceInfo)
            }
        }
        try {
            nsd.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            return
        }
        try {
            withTimeoutOrNull(TOTAL_MS) {
                // resolve postupně – NsdManager zvládne jen jeden najednou
                for (info in toResolve) {
                    val r = resolve(nsd, info) ?: continue
                    val host = r.host?.hostAddress ?: continue
                    add(host, r.serviceName, "mDNS")
                }
            }
        } finally {
            try { nsd.stopServiceDiscovery(listener) } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? =
        withTimeoutOrNull(2_000) {
            suspendCancellableCoroutine { cont ->
                try {
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }

                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            if (cont.isActive) cont.resume(serviceInfo)
                        }
                    })
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    // ------------------------------------------------------------ 2) NetBIOS (UDP 137)
    private suspend fun netbiosBroadcast(ip: String?, prefix: Int) = withContext(Dispatchers.IO) {
        val targets = listOfNotNull("255.255.255.255", ip?.let { NetUtil.broadcast(it, prefix) }).distinct()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 300
                val q = NetUtil.buildNodeStatusQuery(0x4B53)
                val end = System.currentTimeMillis() + TOTAL_MS - 500
                var resend = 0L
                val buf = ByteArray(1024)
                while (isActive && System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() > resend) {     // pošle dotaz 3× (UDP se může ztratit)
                        for (t in targets) {
                            try { s.send(DatagramPacket(q, q.size, InetAddress.getByName(t), 137)) } catch (_: Exception) {}
                        }
                        resend = System.currentTimeMillis() + 2_500
                    }
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val st = NetUtil.parseNodeStatus(buf, p.length) ?: continue
                    val from = p.address?.hostAddress ?: continue
                    if (st.isFileServer) add(from, st.computer, "NetBIOS", st.workgroup)
                }
            }
        } catch (_: Exception) {
        }
    }

    /** NBSTAT dotaz na jednu adresu (jméno počítače). */
    private fun netbiosName(ip: String): NetUtil.NbStatus? = try {
        DatagramSocket().use { s ->
            s.soTimeout = 400
            val q = NetUtil.buildNodeStatusQuery(0x4B54)
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(ip), 137))
            val buf = ByteArray(1024)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            NetUtil.parseNodeStatus(buf, p.length)
        }
    } catch (_: Exception) {
        null
    }

    // ------------------------------------------------------------ 3) sken podsítě (TCP 445)
    private suspend fun scanSubnet(ip: String, prefix: Int) = withContext(Dispatchers.IO) {
        val hosts = NetUtil.subnetHosts(ip, prefix)
        val sem = Semaphore(PARALLEL)
        val jobs = hosts.map { h ->
            launch {
                sem.withPermit {
                    if (!isActive) return@withPermit
                    val open = try {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress(h, 445), SCAN_TIMEOUT)
                            true
                        }
                    } catch (_: Exception) {
                        false
                    }
                    if (open) {
                        add(h, null, "sken")
                        val nb = netbiosName(h)
                        if (nb?.computer != null) {
                            add(h, nb.computer, "NetBIOS", nb.workgroup)
                        } else {
                            val rdns = try { InetAddress.getByName(h).canonicalHostName } catch (_: Exception) { h }
                            if (rdns != h) add(h, rdns.substringBefore('.'), "sken")
                        }
                    }
                }
            }
        }
        jobs.joinAll()
    }

    /** Pomocné: počká na konec hledání (pro kontrolu IP při startu). */
    suspend fun awaitDone() {
        delay(300)
        while (_running.value) delay(200)
    }
}
