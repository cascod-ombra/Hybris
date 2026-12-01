package com.hybris.app.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.hybris.app.data.cast.CastChannel
import com.hybris.app.data.cast.CastDevice
import com.hybris.app.data.cast.CastHub
import com.hybris.app.data.cast.CastProtocol
import com.hybris.app.data.cast.CastServer
import com.hybris.app.data.cast.CastStatus
import com.hybris.app.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.Inet6Address

/**
 * Chromecast: il player del telefono resta il "capo" (coda, notifica, widget, statistiche, cuffie)
 * ma suona muto; il dispositivo scelto suona lo stesso brano, letto dal telefono tramite
 * [CastServer]. Play, pausa, salti e cambi di brano vanno al dispositivo; se il dispositivo resta
 * indietro (sta caricando) il telefono si rimette alla sua posizione, così la barra dice il vero.
 *
 * Tutto sul thread principale tranne la rete.
 */
@UnstableApi
class CastBridge(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val sources: DataSource.Factory,
    private val filesDir: File,
    private val debug: Boolean
) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private var device: CastDevice? = null
    private var channel: CastChannel? = null
    private var server: CastServer? = null
    private var transport: String? = null
    private var appSession: String? = null
    private var mediaSession: Int? = null
    private var loadedUrl: String? = null
    private var requestId = 1
    private var quietUntil = 0L
    private var loadJob: Job? = null
    private var pollJob: Job? = null
    private var syncing = false
    private var connectStarted = 0L

    /** Il telefono è muto e suona il dispositivo. */
    var active = false
        private set

    fun start() {
        player.addListener(this)
        scope.launch { CastHub.target.collect { d -> if (d?.id != device?.id) switchTo(d) } }
    }

    fun shutdown() {
        player.removeListener(this)
        end(stopReceiver = true, status = CastStatus.Off, pauseLocal = false)
    }

    private fun switchTo(d: CastDevice?) {
        if (device != null) end(stopReceiver = true, status = if (d == null) CastStatus.Off else CastHub.status.value, pauseLocal = false)
        if (d == null) return
        device = d
        connectStarted = SystemClock.elapsedRealtime()
        CastHub.report(CastStatus.Connecting(d.name))
        val ch = CastChannel(
            onMessage = { m, json -> main.post { onMessage(m, json) } },
            onClosed = { e -> main.post { if (channel != null && device?.id == d.id) lost(d, e) } }
        )
        channel = ch
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ch.open(d.host, d.port)
                    ch.send(CastProtocol.RECEIVER, CastProtocol.NS_CONNECTION, obj("type" to "CONNECT"))
                    ch.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, buildJsonObject {
                        put("type", "LAUNCH"); put("appId", CastProtocol.DEFAULT_RECEIVER); put("requestId", nextId())
                    })
                }
            }
            if (device?.id != d.id) return@launch
            ok.onFailure {
                fail(d, tr("non raggiungibile: è accesa e nella stessa Wi-Fi?"))
                return@launch
            }
            // Il dispositivo risponde col RECEIVER_STATUS; se tace, si lascia perdere.
            delay(LAUNCH_TIMEOUT_MS)
            if (device?.id == d.id && transport == null) fail(d, tr("il dispositivo non risponde"))
        }
        pollJob = scope.launch {
            while (isActive) {
                delay(POLL_MS)
                val c = channel ?: break
                withContext(Dispatchers.IO) {
                    c.send(CastProtocol.RECEIVER, CastProtocol.NS_HEARTBEAT, obj("type" to "PING"))
                    val t = transport
                    val s = mediaSession
                    if (t != null && s != null) c.send(t, CastProtocol.NS_MEDIA, buildJsonObject { put("type", "GET_STATUS"); put("requestId", nextId()); put("mediaSessionId", s) })
                }
            }
        }
    }

    // ----------------------------------------------------------------- Messaggi del dispositivo

    private fun onMessage(m: CastProtocol.Message, json: JsonObject) {
        val d = device ?: return
        val type = json["type"]?.jsonPrimitive?.content
        when (m.namespace) {
            CastProtocol.NS_RECEIVER -> if (type == "RECEIVER_STATUS") onReceiverStatus(d, json)
            CastProtocol.NS_CONNECTION -> if (type == "CLOSE" && m.source == transport) ended(d, tr("chiusa sulla TV"))
            CastProtocol.NS_MEDIA -> when (type) {
                "MEDIA_STATUS" -> json["status"]?.let { runCatching { it.jsonArray }.getOrNull() }?.firstOrNull()?.jsonObject?.let { onMediaStatus(d, it) }
                "LOAD_FAILED", "LOAD_CANCELLED" -> if (type == "LOAD_FAILED") fail(d, tr("il dispositivo non riesce a suonare questo brano"))
                "INVALID_REQUEST" -> {}
            }
        }
    }

    private fun onReceiverStatus(d: CastDevice, json: JsonObject) {
        val apps = json["status"]?.jsonObject?.get("applications")?.let { runCatching { it.jsonArray }.getOrNull() } ?: JsonArray(emptyList())
        val ours = apps.map { it.jsonObject }.firstOrNull { it["appId"]?.jsonPrimitive?.content == CastProtocol.DEFAULT_RECEIVER }
        val t = ours?.get("transportId")?.jsonPrimitive?.content
        if (t == null) {
            // Qualcuno ha aperto un'altra app sulla TV, o l'ha chiusa: si torna sul telefono.
            if (transport != null) ended(d, tr("sulla TV è partita un'altra app"))
            return
        }
        if (t == transport) return
        transport = t
        appSession = ours["sessionId"]?.jsonPrimitive?.content
        val c = channel ?: return
        scope.launch(Dispatchers.IO) { c.send(t, CastProtocol.NS_CONNECTION, obj("type" to "CONNECT")) }
        val srv = server ?: CastServer(sources).also { server = it }
        scope.launch(Dispatchers.IO) { srv.start() }
        active = true
        player.volume = 0f
        CastHub.report(CastStatus.On(d.name, playing = false, buffering = true))
        loadCurrent()
    }

    private fun onMediaStatus(d: CastDevice, st: JsonObject) {
        st["mediaSessionId"]?.jsonPrimitive?.intOrNull?.let { mediaSession = it }
        val state = st["playerState"]?.jsonPrimitive?.content
        val idle = st["idleReason"]?.jsonPrimitive?.content
        val url = st["media"]?.jsonObject?.get("contentId")?.jsonPrimitive?.content
        CastHub.report(CastStatus.On(d.name, playing = state == "PLAYING", buffering = state == "BUFFERING" || state == "LOADING"))
        when {
            state == "IDLE" && idle == "ERROR" -> fail(d, tr("il dispositivo non riesce a suonare questo brano"))
            state == "IDLE" && idle == "CANCELLED" -> ended(d, tr("fermata sulla TV"))
            // Pausa o play dal telecomando della TV: il telefono segue.
            state == "PAUSED" && player.playWhenReady && quiet() -> player.pause()
            state == "PLAYING" && !player.playWhenReady && quiet() -> player.play()
        }
        val tv = st["currentTime"]?.jsonPrimitive?.doubleOrNull ?: return
        if (state == "PLAYING" && url == loadedUrl && quiet() && player.isPlaying) {
            val tvMs = (tv * 1000).toLong()
            if (kotlin.math.abs(tvMs - player.currentPosition) > DRIFT_MS) {
                syncing = true
                player.seekTo(tvMs)
                syncing = false
            }
        }
    }

    // ----------------------------------------------------------------- Player del telefono

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (active) loadCurrent()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (active) media(if (playWhenReady) "PLAY" else "PAUSE")
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (!active || syncing || reason != Player.DISCONTINUITY_REASON_SEEK) return
        if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) return
        media("SEEK") { put("currentTime", newPosition.positionMs / 1000.0) }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        if (active) media("SET_PLAYBACK_RATE") { put("playbackRate", playbackParameters.speed.toDouble()) }
    }

    /** Il crossfade o altro rialzano il volume: mentre si trasmette il telefono resta muto. */
    override fun onVolumeChanged(volume: Float) {
        if (active && volume != 0f) player.volume = 0f
    }

    private fun loadCurrent() {
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        val c = channel ?: return
        val t = transport ?: return
        val srv = server ?: return
        val d = device ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            val mime = withContext(Dispatchers.IO) { srv.start(); srv.probe(uri) }
            if (channel !== c || transport != t) return@launch
            if (mime == null) {
                // Brano che non si apre (rete assente, file sparito): si passa al dopo come fa il player.
                CastHub.report(CastStatus.On(d.name, playing = false, buffering = true))
                if (player.hasNextMediaItem()) player.seekToNextMediaItem()
                return@launch
            }
            val host = urlHost(c) ?: return@launch fail(d, tr("indirizzo del telefono sconosciuto"))
            val url = "http://$host:${srv.port}${srv.publish(uri, mime)}"
            loadedUrl = url
            mediaSession = null
            val md = item.mediaMetadata
            val payload = buildJsonObject {
                put("type", "LOAD")
                put("requestId", nextId())
                put("autoplay", player.playWhenReady)
                put("currentTime", player.currentPosition.coerceAtLeast(0) / 1000.0)
                val speed = player.playbackParameters.speed
                if (speed != 1f) put("playbackRate", speed.toDouble())
                put("media", buildJsonObject {
                    put("contentId", url)
                    put("contentType", mime)
                    put("streamType", "BUFFERED")
                    put("metadata", buildJsonObject {
                        put("metadataType", 3)
                        put("title", md.title?.toString().orEmpty())
                        put("artist", md.artist?.toString().orEmpty())
                        md.albumTitle?.let { put("albumName", it.toString()) }
                        md.artworkUri?.toString()?.takeIf { it.startsWith("http") }?.let { art ->
                            put("images", buildJsonArray { add(buildJsonObject { put("url", art) }) })
                        }
                    })
                })
            }
            quietUntil = SystemClock.elapsedRealtime() + QUIET_MS
            withContext(Dispatchers.IO) { c.send(t, CastProtocol.NS_MEDIA, payload) }
        }
    }

    private fun media(type: String, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
        val c = channel ?: return
        val t = transport ?: return
        val s = mediaSession ?: return
        quietUntil = SystemClock.elapsedRealtime() + QUIET_MS
        val payload = buildJsonObject { put("type", type); put("requestId", nextId()); put("mediaSessionId", s); extra() }
        scope.launch(Dispatchers.IO) { c.send(t, CastProtocol.NS_MEDIA, payload) }
    }

    /** Dopo un nostro comando il dispositivo per qualche secondo dice cose vecchie: non si corregge. */
    private fun quiet() = SystemClock.elapsedRealtime() > quietUntil

    private fun urlHost(c: CastChannel): String? {
        // Prove sugli emulatori: la TV vede il PC, non il telefono (vedi docs di sviluppo).
        if (debug) File(filesDir, "cast_host").takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }?.let { return it }
        val a = c.localAddress ?: return null
        val h = a.hostAddress ?: return null
        return if (a is Inet6Address) "[${h.substringBefore('%')}]" else h
    }

    // ----------------------------------------------------------------- Fine

    private fun fail(d: CastDevice, reason: String) = finish(d, CastStatus.Failed(d.name, reason), pauseLocal = true)

    private fun ended(d: CastDevice, reason: String) = finish(d, CastStatus.Failed(d.name, reason), pauseLocal = true, stopReceiver = false)

    private fun lost(d: CastDevice, e: Throwable?) = finish(d, CastStatus.Failed(d.name, tr("collegamento perso")), pauseLocal = true, stopReceiver = false)

    private fun finish(d: CastDevice, status: CastStatus, pauseLocal: Boolean, stopReceiver: Boolean = true) {
        if (device?.id != d.id) return
        end(stopReceiver, status, pauseLocal)
        CastHub.dropped(status)
    }

    /** Chiude tutto e torna sul telefono; [pauseLocal]: la musica non riparte dalle casse da sola. */
    private fun end(stopReceiver: Boolean, status: CastStatus, pauseLocal: Boolean) {
        val c = channel
        val s = appSession
        channel = null
        device = null
        loadJob?.cancel()
        pollJob?.cancel()
        if (c != null) {
            scope.launch(Dispatchers.IO) {
                if (stopReceiver && s != null) c.send(CastProtocol.RECEIVER, CastProtocol.NS_RECEIVER, buildJsonObject { put("type", "STOP"); put("requestId", nextId()); put("sessionId", s) })
                c.close()
            }
        }
        server?.let { srv -> scope.launch(Dispatchers.IO) { srv.stop() } }
        server = null
        transport = null
        appSession = null
        mediaSession = null
        loadedUrl = null
        if (active) {
            active = false
            if (pauseLocal) player.pause()
            player.volume = 1f
        }
        CastHub.report(status)
    }

    private fun nextId(): Int = synchronized(this) { requestId++ }

    private fun obj(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    companion object {
        private const val LAUNCH_TIMEOUT_MS = 20_000L
        private const val POLL_MS = 5_000L
        private const val QUIET_MS = 4_000L
        private const val DRIFT_MS = 2_500L
    }
}
