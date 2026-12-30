package com.hybris.app.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer

/** La catena standard di Media3 con la nostra davanti; il silenzio iniziale saltato conta nella posizione. */
@OptIn(UnstableApi::class)
private class FxChain(private val fx: AudioFxProcessor) : DefaultAudioSink.DefaultAudioProcessorChain(fx) {
    override fun getSkippedOutputFrameCount(): Long = super.getSkippedOutputFrameCount() + fx.trimmedFrames
}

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
    private val fx: AudioFxProcessor,
    private val sink: AudioSink = DefaultAudioSink.Builder(context).setAudioProcessorChain(FxChain(fx)).build()
) : MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, listener, sink) {
    private val ids = LinkedHashMap<Long, String?>()
    /** Renderer appena acceso: il primo flusso non segue nessun brano. */
    private var fresh = true
    /** Inizio (tempo del renderer) del brano già annunciato alla catena. */
    private var appliedOffset = Long.MIN_VALUE

    /** Brano che esce adesso dalla catena (null = nessuno o sconosciuto). */
    @Volatile var currentId: String? = null
        private set

    override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
        val id = runCatching {
            val tl = timeline
            val w = tl.getPeriodByUid(mediaPeriodId.periodUid, Timeline.Period()).windowIndex
            tl.getWindow(w, Timeline.Window()).mediaItem.mediaId
        }.getOrNull()
        ids[offsetUs] = id
        while (ids.size > 8) ids.remove(ids.keys.first())
        // Primo flusso (o dopo un salto): esce subito, senza onProcessedStreamChange.
        if (outputStreamOffsetUs == offsetUs) switchTo(offsetUs, !fresh)
        fresh = false
    }

    override fun onProcessedStreamChange() {
        super.onProcessedStreamChange()
        if (ids.containsKey(outputStreamOffsetUs)) switchTo(outputStreamOffsetUs, true)
    }

    /**
     * Se il brano dopo ha un altro codec, Media3 segnala il cambio solo dopo il suo primo blocco:
     * troppo tardi per la dissolvenza. Qui lo si riconosce dal tempo del blocco che sta per uscire.
     */
    override fun processOutputBuffer(
        positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int,
        bufferFlags: Int, sampleCount: Int, bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean, format: Format
    ): Boolean {
        for (offset in ids.keys) if (offset in (appliedOffset + 1)..bufferPresentationTimeUs) {
            switchTo(offset, true)
            break
        }
        return super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount,
            bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format
        )
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean) {
        fx.discard()
        super.onPositionReset(positionUs, joining)
        appliedOffset = Long.MIN_VALUE
        if (ids.containsKey(outputStreamOffsetUs)) switchTo(outputStreamOffsetUs, false)
    }

    override fun onDisabled() {
        fresh = true
        ids.clear()
        appliedOffset = Long.MIN_VALUE
        fx.discard()
        super.onDisabled()
    }

    override fun renderToEndOfStream() {
        fx.onLastTrackEnded()
        super.renderToEndOfStream()
    }

    override fun onStarted() {
        fx.onResumed()
        super.onStarted()
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        super.render(positionUs, elapsedRealtimeUs)
        if (state == STATE_STARTED && hasReadStreamToEnd() && !isCurrentStreamFinal) fx.rescueTail { sink.playToEndOfStream() }
    }

    private fun switchTo(offset: Long, follows: Boolean) {
        if (offset == appliedOffset) return
        appliedOffset = offset
        val id = ids[offset]
        currentId = id
        fx.setTrackLoudness(Loudness.get(id))
        fx.onTrack(id, follows)
    }

    /** Il volume di [id] è arrivato adesso (risolto in sottofondo): vale se sta ancora suonando. */
    fun loudnessArrived(id: String) {
        if (currentId == id) fx.setTrackLoudness(Loudness.get(id))
    }
}

/**
 * Decide quando il crossfade ci vuole e lo dice alla catena, che lo fa da sola nel flusso audio del
 * player ([TailCrossfade]). Il passaggio al brano dopo resta quello normale di ExoPlayer: coda,
 * statistiche, notifica e Android Auto non si accorgono di niente. Se il brano dopo non è pronto in
 * tempo, o il finale non basta, la dissolvenza si accorcia o non c'è: mai un silenzio.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val scope: CoroutineScope,
    private val main: () -> ExoPlayer,
    private val fx: AudioFxProcessor,
    private val fadeMs: () -> Int
) {
    private var job: Job? = null

    fun onPlayingChanged(playing: Boolean) {
        if (!playing) {
            job?.cancel()
            job = null
        } else if (job?.isActive != true) {
            job = scope.launch {
                while (true) delay(update())
            }
        }
    }

    /** Aggiorna la catena; ritorna tra quanti ms ricontrollare. */
    private fun update(): Long {
        val p = main()
        val fade = fadeMs().toLong()
        val dur = p.duration
        // Con la velocità cambiata niente crossfade: la dissolvenza va a tempo reale.
        val ok = dur != C.TIME_UNSET && AudioFx.crossfadeFits(dur, fade) && p.hasNextMediaItem() &&
            p.repeatMode != Player.REPEAT_MODE_ONE && !p.pauseAtEndOfMediaItems && p.playbackParameters.speed == 1f
        if (!ok) {
            fx.setCrossfade(0, null)
            return 1_000
        }
        val left = dur - p.currentPosition
        // Il finale si accumula solo se il brano dopo è già in buffer: il decoder ci arriva presto.
        val ready = p.totalBufferedDuration >= left + NEXT_READY_MS
        fx.setCrossfade(fade, p.currentMediaItem?.mediaId?.takeIf { left <= stashBeforeMs(fade) && ready })
        return (left - stashBeforeMs(fade)).coerceIn(200, 1_000)
    }

    fun shutdown() {
        job?.cancel()
        fx.setCrossfade(0, null)
    }

    companion object {
        /** Il successivo deve avere almeno tanto audio in buffer. */
        private const val NEXT_READY_MS = 2_000L

        /** Quanto prima della fine si comincia ad accumulare: a 3x la coda cresce di 2 s ogni secondo. */
        private fun stashBeforeMs(fade: Long) = (fade + TailCrossfade.EXTRA_MS) * 3 / 2 + 3_000

        /** Quanto prima della fine deve aprirsi il brano dopo (0 = crossfade spento). */
        fun openBeforeMs(fade: Long): Long = if (fade <= 0) 0 else stashBeforeMs(fade) + 6_000
    }
}
