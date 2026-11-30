package com.hybris.app.data.connect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** PC visto in rete. [pairingName] c'è solo nei 60 secondi in cui il PC aspetta un PIN. */
/** [proto]: versione più alta di Connect che il PC annuncia (1 se non lo dice). */
data class FoundPc(val pc: String, val host: String, val port: Int, val pairingName: String?, val proto: Int = 1)

/**
 * Cerca i PC con Hybris sulla rete locale (mDNS, `_hybris._tcp`) con NsdManager, solo mentre
 * l'app è aperta: [start] in primo piano, [stop] quando va in background.
 */
class ConnectDiscovery(context: Context) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val _found = MutableStateFlow<Map<String, FoundPc>>(emptyMap())
    val found: StateFlow<Map<String, FoundPc>> = _found.asStateFlow()

    private var listener: NsdManager.DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val lock = Any()

    fun start(): Unit = synchronized(lock) {
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "ricerca non partita ($errorCode)")
                synchronized(lock) { listener = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!Hex.isHex(info.serviceName, 32)) return
                synchronized(lock) {
                    queue.addLast(info)
                    resolveNext()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                _found.value = _found.value - info.serviceName
            }
        }
        listener = l
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
    }

    fun stop(): Unit = synchronized(lock) {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        queue.clear()
        _found.value = emptyMap()
    }

    /** Una risoluzione alla volta: NsdManager rifiuta quelle in parallelo. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done()
            override fun onServiceResolved(s: NsdServiceInfo) {
                val host = s.host?.hostAddress
                val port = s.port
                val attrs = runCatching { s.attributes }.getOrNull().orEmpty()
                val v = attrs["v"]?.toString(Charsets.UTF_8)
                val pairing = attrs["p"]?.toString(Charsets.UTF_8) == "1"
                val proto = attrs["pv"]?.toString(Charsets.UTF_8)?.toIntOrNull()?.coerceIn(1, ConnectProtocol.VERSION_LOCAL) ?: 1
                val name = attrs["n"]?.toString(Charsets.UTF_8)?.let { ConnectProtocol.clean(it, 60) }
                if (host != null && port in 1..65535 && v == "1" && synchronized(lock) { listener != null }) {
                    _found.value = _found.value + (s.serviceName to FoundPc(s.serviceName, host, port, if (pairing) name ?: "PC" else null, proto))
                }
                done()
            }
        })
    }

    private fun done(): Unit = synchronized(lock) {
        resolving = false
        resolveNext()
    }

    companion object {
        const val SERVICE = "_hybris._tcp."
        private const val TAG = "HybrisConnect"
    }
}
