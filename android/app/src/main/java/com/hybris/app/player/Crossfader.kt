package com.hybris.app.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Renderer audio con la catena del suono. Sa quale brano sta per uscire dal decoder
 * (onProcessedStreamChange), così il volume del brano cambia proprio al passaggio e non
 * mezzo secondo dopo, come succederebbe aspettando onMediaItemTransition.
 */
@OptIn(UnstableApi::class)
class FxAudioRenderer(
    context: Context,
    handler: Handler,
    listener: AudioRendererEventListener,
    private val fx: AudioFxProcessor
) : MediaCodecAudioRenderer(
    context, MediaCodecSelector.DEFAULT, handler, listener,
    DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(fx)).build()
) {
    private val ids = LinkedHashMap<Long, String?>()

    /** Brano che esce adesso dalla catena (null = nessuno o sconosciuto). */
    @Volatile var currentId: String? = null
        private set

    override fun onStreamChanged(formats: Array<out androidx.media3.common.Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
        val id = runCatching {
            val tl = timeline
            val w = tl.getPeriodByUid(mediaPeriodId.periodUid, Timeline.Period()).windowIndex
            tl.getWindow(w, Timeline.Window()).mediaItem.mediaId
        }.getOrNull()
        ids[offsetUs] = id
        while (ids.size > 8) ids.remove(ids.keys.first())
        // Primo flusso (o dopo un salto): esce subito, senza onProcessedStreamChange.
        if (outputStreamOffsetUs == offsetUs) apply(id)
    }

    override fun onProcessedStreamChange() {
        super.onProcessedStreamChange()
        if (ids.containsKey(outputStreamOffsetUs)) apply(ids[outputStreamOffsetUs])
    }

    private fun apply(id: String?) {
        currentId = id
        fx.setTrackLoudness(Loudness.get(id))
    }

    /** Il volume di [id] è arrivato adesso (risolto in sottofondo): vale se sta ancora suonando. */
    fun loudnessArrived(id: String) {
        if (currentId == id) fx.setTrackLoudness(Loudness.get(id))
    }
}

/**
 * Crossfade con un solo ExoPlayer per la coda: negli ultimi secondi un secondo player ("fader")
 * suona la coda del brano che finisce, mentre il player principale passa già al successivo e
 * sale di volume. Coda, statistiche, notifica e cancello restano tutti sul player principale.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val scope: CoroutineScope,
    private val main: () -> ExoPlayer,
    /** Un player usa e getta con la stessa sorgente e la stessa catena (senza focus audio). */
    private val newFader: (loudnessId: String?) -> ExoPlayer,
    private val fadeMs: () -> Int,
    private val log: (String) -> Unit
) {
    private var job: Job? = null
    private var fader: ExoPlayer? = null

    /** Vero mentre il passaggio al successivo l'ha fatto il crossfade (per le statistiche è automatico). */
    var ownTransition = false
        private set

    fun onPlayingChanged(playing: Boolean) {
        when {
            playing -> watch()
            // Buffering (anche quello del salto al successivo fatto qui): non è una pausa.
            main().playWhenReady -> Unit
            else -> cancel("pausa")
        }
    }

    /** Salto, seek o cambio di coda fatto da chi ascolta: il crossfade si annulla. */
    fun onUserAction() = cancel("azione di chi ascolta")

    private fun watch() {
        if (job?.isActive == true) return
        job = scope.launch {
            var skipId: String? = null
            while (true) {
                val p = main()
                val fade = fadeMs().toLong()
                val dur = p.duration
                if (fade <= 0 || !p.isPlaying || dur == C.TIME_UNSET) { delay(1_000); continue }
                val left = dur - p.currentPosition
                val ok = AudioFx.crossfadeFits(dur, fade) && p.hasNextMediaItem() &&
                    p.repeatMode != Player.REPEAT_MODE_ONE && !p.pauseAtEndOfMediaItems &&
                    p.currentMediaItem?.mediaId != skipId
                // Si prepara il fader 1,5 s prima del via: deve essere pronto a partire all'istante.
                val prepareAt = fade + PREPARE_MS
                if (!ok || left > prepareAt) { delay((left - prepareAt).coerceIn(50, 2_000)); continue }
                if (left < fade / 2) { delay(500); continue } // troppo tardi per questo brano
                val id = p.currentMediaItem?.mediaId
                if (!run(p, fade)) skipId = id
            }
        }
    }

    /** Un crossfade; false se non è partito (il brano finisce normalmente). */
    private suspend fun run(p: ExoPlayer, fade: Long): Boolean {
        val item = p.currentMediaItem ?: return false
        val startAt = p.currentPosition + PREPARE_MS
        val f = newFader(item.mediaId)
        fader = f
        f.setMediaItem(item, startAt)
        f.volume = 1f
        f.prepare()
        // Il fader parte quando il principale arriva al punto da cui il fader riprende.
        while (p.currentPosition < startAt - 15) {
            if (!p.isPlaying || p.currentMediaItem?.mediaId != item.mediaId) return abort("brano cambiato")
            delay(10)
        }
        if (f.playbackState != Player.STATE_READY) return abort("brano in uscita non pronto")
        f.play()
        ownTransition = true
        p.volume = 0f
        p.seekToNextMediaItem()
        log("Crossfade di $fade ms: ${item.mediaId} → ${p.currentMediaItem?.mediaId}")
        val t0 = System.nanoTime()
        try {
            while (true) {
                val t = ((System.nanoTime() - t0) / 1_000_000f) / fade
                p.volume = AudioFx.fadeIn(t)
                f.volume = AudioFx.fadeOut(t)
                if (t >= 1f) break
                delay(20)
            }
        } finally {
            // Anche se annullato a metà: il player principale non deve mai restare muto.
            p.volume = 1f
            release()
        }
        return true
    }

    private fun abort(why: String): Boolean {
        release()
        main().volume = 1f
        log("Crossfade saltato: $why")
        return false
    }

    private fun cancel(why: String) {
        val active = fader != null
        job?.cancel()
        job = null
        release()
        main().volume = 1f
        if (active) log("Crossfade annullato: $why")
        if (main().isPlaying) watch()
    }

    private fun release() {
        ownTransition = false
        fader?.release()
        fader = null
    }

    fun shutdown() {
        job?.cancel()
        release()
    }

    private companion object {
        const val PREPARE_MS = 1_500L
    }
}
