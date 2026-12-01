package com.hybris.app.data.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** TV, casse o Chromecast in rete. [id]: quello annunciato in mDNS, o "ip:<indirizzo>" se aggiunto a mano. */
data class CastDevice(val id: String, val name: String, val host: String, val port: Int = CastProtocol.PORT, val manual: Boolean = false)

sealed interface CastStatus {
    data object Off : CastStatus
    data class Connecting(val name: String) : CastStatus
    /** [playing]: il dispositivo sta suonando adesso (non in pausa o a caricare). */
    data class On(val name: String, val playing: Boolean, val buffering: Boolean) : CastStatus
    data class Failed(val name: String, val reason: String) : CastStatus
}

/**
 * Chromecast, lato app: la finestra "Dove ascolti" sceglie il dispositivo qui, il servizio del
 * player lo legge e fa suonare lì la coda (vedi CastBridge). Uno solo per processo, come SleepTimer.
 */
object CastHub {
    private val _target = MutableStateFlow<CastDevice?>(null)
    /** Dispositivo scelto; null = si ascolta sul telefono. */
    val target: StateFlow<CastDevice?> = _target.asStateFlow()

    private val _status = MutableStateFlow<CastStatus>(CastStatus.Off)
    val status: StateFlow<CastStatus> = _status.asStateFlow()

    private val _found = MutableStateFlow<Map<String, CastDevice>>(emptyMap())
    private val _manual = MutableStateFlow<List<CastDevice>>(emptyList())
    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    /** Trovati in rete più quelli aggiunti a mano, in ordine di nome. */
    val devices: StateFlow<List<CastDevice>> = _devices.asStateFlow()

    fun select(d: CastDevice?) {
        if (d == null) _status.value = CastStatus.Off
        _target.value = d
    }

    internal fun report(s: CastStatus) {
        _status.value = s
    }

    /** Il servizio ha smesso di trasmettere da sé (TV spenta, app chiusa sulla TV, errore). */
    internal fun dropped(s: CastStatus) {
        _target.value = null
        _status.value = s
    }

    // ----------------------------------------------------------- Dispositivi aggiunti a mano

    private const val PREFS = "cast"
    private const val KEY_MANUAL = "manual"

    fun loadManual(context: Context) {
        if (_manual.value.isNotEmpty()) return
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MANUAL, "").orEmpty()
        _manual.value = raw.split('\n').mapNotNull { parseAddress(it) }
        refresh()
    }

    /** Indirizzo scritto dall'utente ("192.168.1.20" o "192.168.1.20:8009"); null se non va. */
    fun parseAddress(text: String): CastDevice? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 100 || t.any { it.isWhitespace() }) return null
        val host: String
        val port: Int
        val colon = t.lastIndexOf(':')
        if (colon > 0 && t.count { it == ':' } == 1) {
            host = t.substring(0, colon)
            port = t.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        } else {
            host = t.removePrefix("[").removeSuffix("]")
            port = CastProtocol.PORT
        }
        if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in ".-:" }) return null
        val label = if (port == CastProtocol.PORT) host else "$host:$port"
        return CastDevice("ip:$label", label, host, port, manual = true)
    }

    fun addManual(context: Context, d: CastDevice) {
        loadManual(context)
        if (_manual.value.any { it.id == d.id }) return
        _manual.value = _manual.value + d
        saveManual(context)
    }

    fun removeManual(context: Context, d: CastDevice) {
        _manual.value = _manual.value.filterNot { it.id == d.id }
        saveManual(context)
        if (_target.value?.id == d.id) select(null)
    }

    private fun saveManual(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MANUAL, _manual.value.joinToString("\n") { it.name }).apply()
        refresh()
    }

    private fun refresh() {
        _devices.value = (_found.value.values.sortedBy { it.name.lowercase() } + _manual.value).distinctBy { it.host to it.port }
    }

    // ----------------------------------------------------------- Ricerca in rete (mDNS)

    private var nsd: NsdManager? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val lock = Any()

    /** Cerca `_googlecast._tcp` mentre la finestra dei dispositivi è aperta. */
    fun startDiscovery(context: Context): Unit = synchronized(lock) {
        loadManual(context)
        if (listener != null) return
        val m = nsd ?: (context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager).also { nsd = it }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(lock) { listener = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                synchronized(lock) {
                    queue.addLast(info)
                    resolveNext()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _found.value = _found.value - info.serviceName
                refresh()
            }
        }
        listener = l
        runCatching { m.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
    }

    fun stopDiscovery(): Unit = synchronized(lock) {
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        queue.clear()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val info = queue.removeFirstOrNull() ?: return
        val m = nsd ?: return
        resolving = true
        m.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done()
            override fun onServiceResolved(s: NsdServiceInfo) {
                val host = s.host?.hostAddress
                val attrs = runCatching { s.attributes }.getOrNull().orEmpty()
                val name = attrs["fn"]?.toString(Charsets.UTF_8)?.trim()?.take(60)?.ifEmpty { null } ?: s.serviceName.substringBefore('-').take(60)
                if (host != null && s.port in 1..65535) {
                    _found.value = _found.value + (s.serviceName to CastDevice(s.serviceName, name, host, s.port))
                    refresh()
                }
                done()
            }
        })
    }

    private fun done(): Unit = synchronized(lock) {
        resolving = false
        resolveNext()
    }

    const val SERVICE = "_googlecast._tcp."
}
