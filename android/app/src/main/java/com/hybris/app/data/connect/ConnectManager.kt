package com.hybris.app.data.connect

import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import com.hybris.app.i18n.tr

/** Stato del player del PC con il momento in cui è arrivato (per far avanzare la barra). */
data class RemoteState(val st: State, val at: Long) {
    fun positionNow(now: Long = SystemClock.elapsedRealtime()): Long =
        if (st.playing && !st.loading) (st.pos + (now - at)).coerceAtMost(st.dur.coerceAtLeast(st.pos)) else st.pos
}

/** Richieste del PC da far eseguire al player del telefono. */
sealed class ConnectEvent {
    /** Il PC passa la sua musica al telefono. */
    data class Handoff(val msg: ServerMsg.Handoff) : ConnectEvent()
    /** Il PC vuole la musica del telefono. */
    data object Take : ConnectEvent()
}

sealed class ConnectLink {
    data object Idle : ConnectLink()
    data class Connecting(val name: String) : ConnectLink()
    data class Online(val pc: String, val name: String) : ConnectLink()
    data class Failed(val name: String, val reason: String) : ConnectLink()
}

/**
 * Connect & Sync lato telefono: trova i PC (solo con l'app aperta), si abbina con il PIN, si
 * collega con il certificato fissato e il token, comanda il player del PC e tiene allineate
 * playlist e preferiti nei due sensi (l'unione la fa il PC, con la base dell'ultima volta).
 */
@OptIn(FlowPreview::class)
class ConnectManager(
    private val scope: CoroutineScope,
    private val store: ConnectStore,
    private val library: ConnectLibrary,
    private val discovery: ConnectDiscovery?,
    /** Cambi della libreria locale (playlist, preferiti) che fanno partire una sincronizzazione. */
    private val localChanges: Flow<Any>,
    private val deviceName: String = defaultDeviceName()
) {
    private val _link = MutableStateFlow<ConnectLink>(ConnectLink.Idle)
    val link: StateFlow<ConnectLink> = _link.asStateFlow()
    private val _remote = MutableStateFlow<RemoteState?>(null)
    val remote: StateFlow<RemoteState?> = _remote.asStateFlow()
    private val _paired = MutableStateFlow(store.pcs())
    val paired: StateFlow<List<PairedPc>> = _paired.asStateFlow()
    private val _syncNote = MutableStateFlow<String?>(null)
    val syncNote: StateFlow<String?> = _syncNote.asStateFlow()

    /** PC scelto per l'audio (persistente), null = questo telefono. */
    private val _output = MutableStateFlow(store.output())
    val output: StateFlow<String?> = _output.asStateFlow()
    private val _events = MutableSharedFlow<ConnectEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ConnectEvent> = _events.asSharedFlow()
    /** Ultimo stato del telefono detto al PC (route), rimandato a ogni collegamento. */
    @Volatile private var route = Triple(false, false, "")

    val found: StateFlow<Map<String, FoundPc>> = discovery?.found ?: MutableStateFlow(emptyMap())

    @Volatile private var socket: ConnectSocket? = null
    @Volatile private var sessionPc: String? = null
    private var session: Job? = null
    @Volatile private var foreground = false
    @Volatile private var panelOpen = false
    /** Ultima libreria allineata con il PC: un cambio locale che non la tocca non si manda. */
    @Volatile private var lastSynced: Snapshot? = null
    private var backgroundJob: Job? = null
    private val syncLock = Mutex()
    @Volatile private var sent: Snapshot? = null
    @Volatile private var inFlight = false
    @Volatile private var again = false
    /** PC che l'utente ha scollegato a mano: niente ricollegamento automatico finché non lo sceglie. */
    @Volatile private var manualOff: String? = null

    init {
        scope.launch {
            localChanges.drop(1).debounce(1500).collect { requestSync(force = false) }
        }
        discovery?.let { d ->
            scope.launch {
                combine(d.found, _paired) { f, p -> f to p }.collect { (f, p) -> autoConnect(f, p) }
            }
        }
    }

    // ---------------------------------------------------------------- ciclo di vita

    /** L'app è in primo piano (cerca i PC) o no (smette, e dopo 30 s si scollega). */
    fun setForeground(on: Boolean) {
        foreground = on
        backgroundJob?.cancel()
        updateDiscovery()
        if (on) {
            // Senza mDNS (rete che lo blocca): si prova l'ultimo indirizzo noto.
            scope.launch {
                delay(3000)
                if (foreground && session == null) store.pcs().firstOrNull { it.host.isNotEmpty() && it.pc != manualOff }?.let { connect(it.pc, it.host, it.port) }
            }
        } else {
            backgroundJob = scope.launch {
                delay(30_000)
                if (!foreground) disconnect(manual = false)
            }
        }
    }

    /** Il pannello Connect è aperto: si cerca anche senza PC abbinati (per abbinarne uno). */
    fun setPanelOpen(open: Boolean) {
        panelOpen = open
        updateDiscovery()
    }

    /** La rete si ascolta solo con l'app in primo piano, e solo se c'è un motivo. */
    private fun updateDiscovery() {
        val d = discovery ?: return
        if (foreground && (panelOpen || store.pcs().isNotEmpty())) d.start() else d.stop()
    }

    private fun autoConnect(found: Map<String, FoundPc>, paired: List<PairedPc>) {
        if (session != null || !foreground) return
        val p = paired.firstOrNull { it.pc in found && it.pc != manualOff } ?: return
        val f = found.getValue(p.pc)
        connect(p.pc, f.host, f.port)
    }

    // ---------------------------------------------------------------- abbinamento

    class PairError(msg: String) : Exception(msg)

    /** Abbina il PC con il PIN mostrato sul PC. Restituisce il PC abbinato. */
    suspend fun pair(host: String, port: Int, pin: String): PairedPc = withContext(Dispatchers.IO) {
        if (!pin.matches(Regex("\\d{6}"))) throw PairError("Il PIN ha 6 cifre")
        val sock = try {
            ConnectSocket.open(host, port, pin = null)
        } catch (e: Exception) {
            throw PairError("PC non raggiungibile ($host:$port)")
        }
        sock.use { s ->
            val dev = store.deviceId
            val w = Spake2.passwordScalar(pin)
            val x = Spake2.randomScalar()
            val t = Spake2.blind(x, w, Spake2.m)
            s.sendText(ConnectProtocol.pair1(dev, deviceName, Hex.encode(Spake2.toFixed(t))))
            val m2 = s.readText()?.let(ConnectProtocol::parse)
            val p2 = when (m2) {
                is ServerMsg.Pair2 -> m2
                is ServerMsg.Err -> throw PairError(pairError(m2.e))
                else -> throw PairError("Risposta non valida dal PC")
            }
            val sElem = Spake2.parseElement(Hex.decode(p2.b)) ?: throw PairError("Risposta non valida dal PC")
            val k = Spake2.shared(sElem, Spake2.n, w, x)
            val key = Spake2.transcriptKey(dev, p2.pc, t, sElem, k, w, s.fingerprint)
            if (!Spake2.ctEq(Hex.decode(p2.c) ?: ByteArray(0), Spake2.confirmServer(key))) {
                // PIN sbagliato, oppure qualcuno in mezzo con un altro certificato: ci si ferma.
                throw PairError("PIN sbagliato (o collegamento non sicuro)")
            }
            s.sendText(ConnectProtocol.pair3(Hex.encode(Spake2.confirmClient(key))))
            val p4 = when (val m4 = s.readText()?.let(ConnectProtocol::parse)) {
                is ServerMsg.Pair4 -> m4
                is ServerMsg.Err -> throw PairError(pairError(m4.e))
                else -> throw PairError("Il PC non ha confermato")
            }
            val masked = Hex.decode(p4.tok) ?: throw PairError("Il PC non ha confermato")
            val pad = Spake2.tokenPad(key)
            val token = ByteArray(32) { (masked[it].toInt() xor pad[it].toInt()).toByte() }
            val pc = store.add(p2.pc, p4.name.ifBlank { p2.name }, s.fingerprint, token, host, port, System.currentTimeMillis())
            _paired.value = store.pcs()
            manualOff = null
            pc
        }.also { connect(it.pc, host, port) }
    }

    private fun pairError(e: String) = when (e) {
        "nopair" -> tr("Sul PC non c'è un PIN attivo: aprilo da Impostazioni › Connect")
        "pin" -> tr("PIN sbagliato")
        "full" -> tr("Il PC ha già 8 telefoni abbinati")
        else -> tr("Il PC ha rifiutato ({0})", e)
    }

    fun unpair(pc: String) {
        if (sessionPc == pc) disconnect(manual = true)
        store.remove(pc)
        _paired.value = store.pcs()
        _output.value = store.output()
        updateDiscovery()
    }

    // ---------------------------------------------------------------- collegamento

    fun connect(pc: String, host: String? = null, port: Int? = null) {
        val p = store.pc(pc) ?: return
        val h = host ?: p.host
        val pt = port ?: p.port
        if (h.isEmpty() || pt !in 1..65535) return
        if (session != null && sessionPc == pc) return
        disconnect(manual = false)
        manualOff = null
        sessionPc = pc
        _link.value = ConnectLink.Connecting(p.name)
        // Avvio pigro: [session] è già impostato quando la sessione parte, così chi finisce
        // pulisce solo se è ancora la sessione attuale (un ricollegamento veloce non si rompe).
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val me = coroutineContext[Job]
            var mine: ConnectSocket? = null
            try {
                runSession(p, h, pt) { mine = it }
                if (session === me) _link.value = ConnectLink.Idle
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.i(TAG, "Connect: ${e.message}")
                if (session === me) _link.value = ConnectLink.Failed(p.name, friendly(e))
            } finally {
                mine?.close()
                if (session === me) {
                    socket = null
                    session = null
                    sessionPc = null
                    _remote.value = null
                    inFlight = false
                    lastSynced = null
                }
            }
        }
        session = job
        job.start()
    }

    fun disconnect(manual: Boolean = true) {
        if (manual) manualOff = sessionPc
        session?.cancel()
        socket?.close()
        socket = null
        session = null
        sessionPc = null
        _remote.value = null
        _link.value = ConnectLink.Idle
    }

    private fun friendly(e: Exception): String = when {
        e is javax.net.ssl.SSLException && e.message.orEmpty().contains("certificato") -> tr("Il PC ha un certificato diverso: riabbinalo")
        e.cause is java.security.cert.CertificateException -> tr("Il PC ha un certificato diverso: riabbinalo")
        e is ConnectSocket.Rejected -> e.message ?: tr("Rifiutato")
        e is java.net.ConnectException || e is java.net.SocketTimeoutException -> tr("PC non raggiungibile")
        else -> e.message ?: tr("Collegamento perso")
    }

    /** Versione di Connect della sessione: 2 (anche i tuoi file) solo se il PC la annuncia. */
    @Volatile private var sessionV = ConnectProtocol.VERSION

    private suspend fun runSession(p: PairedPc, host: String, port: Int, opened: (ConnectSocket) -> Unit) {
        val token = store.token(p) ?: throw IOException("token illeggibile: riabbina il PC")
        val pin = Hex.decode(p.fp) ?: throw IOException("impronta non valida")
        val s = ConnectSocket.open(host, port, pin)
        opened(s)
        socket = s
        val v = if ((found.value[p.pc]?.proto ?: 1) >= ConnectProtocol.VERSION_LOCAL) ConnectProtocol.VERSION_LOCAL else ConnectProtocol.VERSION
        sessionV = v
        s.sendText(ConnectProtocol.auth(store.deviceId, Hex.encode(token), v))
        val hello = when (val m = s.readText()?.let { ConnectProtocol.parse(it, v) }) {
            is ServerMsg.Hello -> m
            is ServerMsg.Err -> throw IOException(if (m.e == "auth") "Il PC non riconosce più questo telefono: riabbinalo" else "Rifiutato (${m.e})")
            else -> throw IOException("Risposta non valida dal PC")
        }
        if (hello.pc != p.pc) throw IOException("Il PC risponde con un altro ID")
        s.maxMessage = ConnectProtocol.MAX_MESSAGE
        s.readTimeoutMs = 45_000
        store.update(p.pc) { it.copy(host = host, port = port, name = hello.name.ifBlank { it.name }) }
        _paired.value = store.pcs()
        _link.value = ConnectLink.Online(p.pc, hello.name.ifBlank { p.name })
        val pinger = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15_000)
                runCatching { s.sendText(ConnectProtocol.ping()) }
            }
        }
        try {
            runCatching { s.sendText(routeMsg(p.pc)) }
            requestSync()
            while (true) {
                val text = s.readText() ?: break
                when (val m = ConnectProtocol.parse(text, v) ?: throw ConnectSocket.Rejected(tr("messaggio non valido dal PC"))) {
                    is ServerMsg.StateMsg -> _remote.value = RemoteState(m.st, SystemClock.elapsedRealtime())
                    is ServerMsg.Synced -> onSynced(p.pc, m)
                    is ServerMsg.Changed -> if (m.gen != store.pc(p.pc)?.gen) requestSync()
                    is ServerMsg.Err -> {
                        Log.i(TAG, "Connect: il PC segnala ${m.e}")
                        if (m.e == "sync" || m.e == "limiti") {
                            inFlight = false
                            _syncNote.value = tr("Sincronizzazione non riuscita ({0})", m.e)
                        }
                    }
                    is ServerMsg.Handoff -> {
                        setOutput(null)
                        _events.tryEmit(ConnectEvent.Handoff(m))
                    }
                    is ServerMsg.Take -> _events.tryEmit(ConnectEvent.Take)
                    else -> {}
                }
            }
        } finally {
            pinger.cancel()
        }
    }

    // ---------------------------------------------------------------- sincronizzazione

    /** [force] = false per i cambi locali: se la libreria è quella già allineata non si manda nulla. */
    fun requestSync(force: Boolean = true) {
        val s = socket ?: return
        val pc = sessionPc ?: return
        scope.launch(Dispatchers.IO) {
            syncLock.withLock {
                if (inFlight) {
                    again = true
                    return@withLock
                }
                val snap = library.snapshot(sessionV)
                if (!force && snap == lastSynced) return@withLock
                sent = snap
                inFlight = true
                again = false
                val bid = store.pc(pc)?.bid.orEmpty()
                runCatching { s.sendText(ConnectProtocol.sync(snap, bid)) }.onFailure { inFlight = false }
            }
        }
    }

    private suspend fun onSynced(pc: String, m: ServerMsg.Synced) {
        var resend = false
        syncLock.withLock {
            inFlight = false
            val v = sessionV
            val now = library.snapshot(v)
            if (now == sent) {
                // Niente è cambiato sul telefono nel frattempo: si applica l'unione per intero.
                val changed = library.apply(m.snap, v)
                lastSynced = if (changed) library.snapshot(v) else now
                store.update(pc) { it.copy(bid = m.bid, gen = m.gen, lastSync = System.currentTimeMillis()) }
                _paired.value = store.pcs()
                _syncNote.value = if (changed) tr("Libreria aggiornata dal PC") else tr("Libreria allineata")
                resend = again
            } else {
                // Cambiata nel frattempo: si rimanda con la base vecchia (il PC la tiene).
                resend = true
            }
            again = false
        }
        if (resend) requestSync()
    }

    // ---------------------------------------------------------------- comandi

    private fun send(text: String) {
        val s = socket ?: return
        scope.launch(Dispatchers.IO) { runCatching { s.sendText(text) } }
    }

    fun toggle() = send(ConnectProtocol.toggle())
    fun next() = send(ConnectProtocol.next())
    fun previous() = send(ConnectProtocol.prev())
    fun seek(ms: Long) = send(ConnectProtocol.seek(ms))
    fun volume(v: Float) = send(ConnectProtocol.volume(v))
    fun shuffle(on: Boolean) = send(ConnectProtocol.shuffle(on))
    fun repeat(m: String) = send(ConnectProtocol.repeat(m))
    fun jump(absoluteIndex: Int, id: String) = send(ConnectProtocol.jump(absoluteIndex, id))

    /** Sceglie dove suona l'audio: un PC abbinato o questo telefono (null). Resta salvato. */
    fun setOutput(pc: String?) {
        val v = pc?.takeIf { store.pc(it) != null }
        store.setOutput(v)
        _output.value = v
        sendRoute()
    }

    /** PC collegato ora e scelto per l'audio: i comandi del player vanno lì. */
    fun routedPc(): String? {
        val o = _output.value ?: return null
        val l = _link.value
        return if (l is ConnectLink.Online && l.pc == o) o else null
    }

    /** Dice al PC se il telefono usa il PC per l'audio e se sta suonando da sé. */
    fun reportLocal(playing: Boolean, title: String) {
        val next = Triple(route.first, playing, title)
        if (next == route) return
        route = next
        sendRoute()
    }

    private fun routeMsg(pc: String): String {
        val on = _output.value == pc
        route = route.copy(first = on)
        return ConnectProtocol.route(on, !on && route.second, if (on) "" else route.third)
    }

    private fun sendRoute() {
        val pc = sessionPc ?: return
        send(routeMsg(pc))
    }

    /** Il telefono riprende la musica del PC: il PC risponde con Handoff. */
    fun pull() = send(ConnectProtocol.pull())

    fun add(tracks: List<WTrack>, next: Boolean) {
        val list = tracks.filter(ConnectProtocol::checkTrack)
        if (list.isNotEmpty()) send(ConnectProtocol.add(list, next))
    }

    /** Passa al PC quello che suona sul telefono, dallo stesso punto. */
    fun playOnPc(tracks: List<WTrack>, start: Int, posMs: Long, source: String) {
        val list = tracks.filter(ConnectProtocol::checkTrack).take(ConnectProtocol.MAX_PLAY)
        if (list.isEmpty()) return
        val id = tracks.getOrNull(start)?.id
        val idx = list.indexOfFirst { it.id == id }.coerceAtLeast(0)
        send(ConnectProtocol.play(list, idx, posMs, source))
    }

    companion object {
        private const val TAG = "HybrisConnect"
        fun defaultDeviceName(): String {
            val n = listOf(Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }, Build.MODEL.orEmpty()).filter { it.isNotBlank() }.distinct().joinToString(" ")
            return ConnectProtocol.clean(n, 60).ifBlank { tr("Telefono") }
        }
    }
}
