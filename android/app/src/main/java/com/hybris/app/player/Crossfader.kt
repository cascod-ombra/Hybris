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
        fx.resetMeter()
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
 *
 * Come un passaggio fatto bene da un DJ:
 * - curve a potenza costante (seno/coseno): il volume non cala né cresce a metà;
 * - bass swap: il brano che entra ha i bassi tagliati e li riprende a metà, mentre quello che
 *   esce li perde (mai due linee di basso insieme, che impastano il suono);
 * - punto d'attacco sul finale vero: se la coda del brano sfuma (18 dB sotto la sua media) o
 *   tace, il passaggio parte lì e non a un tempo fisso dalla fine del file;
 * - il silenzio iniziale del brano che entra si salta, così non c'è un buco.
 */
@OptIn(UnstableApi::class)
class Crossfader(
    private val scope: CoroutineScope,
    private val main: () -> ExoPlayer,
    /** La catena del player principale: misura il finale, toglie il silenzio, fa il bass swap. */
    private val mainFx: AudioFxProcessor,
    /** Un player usa e getta con la stessa sorgente e una catena sua (senza focus audio). */
    private val newFader: (loudnessId: String?) -> Pair<ExoPlayer, AudioFxProcessor>,
    private val fadeMs: () -> Int,
    private val trace: Boolean,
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
                // Con la velocità cambiata niente crossfade: la dissolvenza va a tempo reale.
                if (fade <= 0 || !p.isPlaying || dur == C.TIME_UNSET || p.playbackParameters.speed != 1f) { delay(1_000); continue }
                val left = dur - p.currentPosition
                val ok = AudioFx.crossfadeFits(dur, fade) && p.hasNextMediaItem() &&
                    p.repeatMode != Player.REPEAT_MODE_ONE && !p.pauseAtEndOfMediaItems &&
                    p.currentMediaItem?.mediaId != skipId
                // Si prepara il fader 1,5 s prima del via: deve essere pronto a partire all'istante.
                val prepareAt = fade + PREROLL_MS
                // Negli ultimi secondi si ascolta il finale: se sfuma o tace, si parte prima.
                val window = left <= prepareAt + QUIET_WINDOW_MS && left > MIN_TAIL_MS + 500
                val silent = window && mainFx.silentMs >= SILENT_HOLD_MS
                val quiet = window && (silent || mainFx.quietMs >= QUIET_HOLD_MS)
                if (!ok || (left > prepareAt && !quiet)) {
                    val wait = if (left <= prepareAt + QUIET_WINDOW_MS) 200L else left - prepareAt - QUIET_WINDOW_MS
                    delay(wait.coerceIn(50, 2_000))
                    continue
                }
                if (left < fade / 2 && !quiet) { delay(500); continue } // troppo tardi per questo brano
                val id = p.currentMediaItem?.mediaId
                // Sul silenzio non serve una lunga dissolvenza: il brano nuovo entra in 1,5 s.
                val len = if (silent) minOf(fade, SILENT_FADE_MS) else fade
                if (quiet) log("Finale ${if (silent) "muto" else "in dissolvenza"} a ${left / 1000} s dalla fine: crossfade anticipato")
                if (!run(p, len, quiet)) skipId = id
            }
        }
    }

    private enum class Phase { WAIT_FLOW, HOLD, WAIT_RESUME, ALIGNED }

    /** Quanto prima di raggiungere il punto di ripartenza si fa play() al fader (si impara a ogni passaggio). */
    private var resumeLeadMs = 80L

    /**
     * Un crossfade; false se non è partito (il brano finisce normalmente, senza buchi).
     *
     * Un ExoPlayer nuovo non suona subito dopo play(): l'AudioTrack parte con qualche centinaio di ms
     * (sull'emulatore quasi 2 s) di ritardo, e in quel tempo il brano in uscita taceva mentre quello
     * entrante saliva da zero: un buco. Perciò il fader parte PRIMA, a volume 0, e si allinea al
     * principale (si misura di quanto è sfasato e lo si risposta con un seek). Solo quando suona
     * davvero, allineato e il brano successivo è già in buffer, si passa: i due volumi si scambiano
     * in 25 ms e il principale salta al successivo. Se una condizione non arriva in tempo, il
     * passaggio non parte e il brano corrente finisce normalmente.
     */
    private suspend fun run(p: ExoPlayer, fade: Long, early: Boolean): Boolean {
        val item = p.currentMediaItem ?: return false
        val id = item.mediaId
        val (f, ffx) = newFader(id)
        fader = f
        // Il fader parte DAVANTI al principale di più del suo ritardo di avvio (di solito da 0,5 a 3 s),
        // si ferma appena suona e aspetta che il principale lo raggiunga: allora riparte, e il ritardo di
        // ripartenza (piccolo, l'AudioTrack è già acceso) si impara a ogni passaggio. Niente seek per
        // correggerlo e niente cambi di velocità (il Sonic di Media3 va in errore se la velocità cambia
        // a metà brano). Così il fader suona già, a volume 0, quando serve.
        var target = p.currentPosition + AHEAD_FIRST_MS
        f.volume = 0f
        f.setMediaItem(item, target)
        f.prepare()
        f.play()
        var phase = Phase.WAIT_FLOW
        var holdAt = 0L
        var resumeFrom = 0L
        var attempts = 0
        var stable = 0
        var ticks = 0
        val t0 = System.nanoTime()
        while (true) {
            if (!p.isPlaying || p.currentMediaItem?.mediaId != id) return abort("brano cambiato")
            f.playerError?.let { return abort("errore nel brano in uscita: ${it.errorCodeName} ${it.message}") }
            val left = p.duration - p.currentPosition
            if (left < fade + MIN_TAIL_MS) return abort("troppo tardi (mancano $left ms, serve ${fade + MIN_TAIL_MS}, fase $phase, tentativi $attempts)")
            val mp = p.currentPosition
            when (phase) {
                Phase.WAIT_FLOW -> if (f.currentPosition > target + FLOW_EPS_MS) {
                    f.pause()
                    holdAt = f.currentPosition
                    log("cf fader suona dopo ${(System.nanoTime() - t0) / 1_000_000} ms, avanti di ${holdAt - mp} ms")
                    if (holdAt - mp < RESUME_MIN_AHEAD_MS) {
                        // Partito troppo tardi: è già dietro. Un seek (l'AudioTrack ora è acceso, costa meno).
                        if (++attempts > MAX_ATTEMPTS) return abort("fader sempre in ritardo")
                        target = mp + AHEAD_RETRY_MS
                        f.seekTo(target)
                        f.play()
                    } else phase = Phase.HOLD
                }
                Phase.HOLD -> if (mp >= holdAt - resumeLeadMs) {
                    resumeFrom = holdAt
                    f.play()
                    phase = Phase.WAIT_RESUME
                }
                Phase.WAIT_RESUME -> if (f.currentPosition > resumeFrom + RESUME_EPS_MS) {
                    val d = f.currentPosition - mp
                    resumeLeadMs = AudioFx.learnResumeLead(resumeLeadMs, d)
                    log("cf fader riparte: sfasato di $d ms (anticipo di ripartenza ora $resumeLeadMs ms)")
                    if (kotlin.math.abs(d) <= ALIGN_TOL_MS) phase = Phase.ALIGNED
                    else if (++attempts > MAX_ATTEMPTS) return abort("fader non si allinea")
                    else if (d > 0) {
                        f.pause()
                        holdAt = f.currentPosition
                        phase = Phase.HOLD
                    } else {
                        target = mp + AHEAD_RETRY_MS
                        f.pause()
                        f.seekTo(target)
                        f.play()
                        phase = Phase.WAIT_FLOW
                    }
                }
                Phase.ALIGNED -> {
                    val d = f.currentPosition - mp
                    if (kotlin.math.abs(d) > ALIGN_TOL_MS * 3) return abort("fader sfasato di $d ms")
                    stable++
                    if (trace && ++ticks % 25 == 0) log("cf allineato: sfasato $d ms")
                    // Il fader è pronto da subito (anche 12 s prima della fine), ma il passaggio va fatto
                    // solo quando serve: mancano la dissolvenza più l'attesa del brano nuovo. Su un finale
                    // quieto o muto invece subito (è il motivo per cui è partito presto).
                    // Lo scambio fra le due copie del brano che esce si sente se sono sfasate: si aspetta il
                    // momento in cui lo sfasamento è minimo (di norma entro 12 ms), scartando i picchi.
                    val ad = kotlin.math.abs(d)
                    val due = early ||
                        (left <= fade + SWITCH_EARLY_MS && ad <= SWITCH_TOL_MS) ||
                        (left <= fade + SWITCH_LEAD_MS && ad <= ALIGN_TOL_MS) ||
                        left <= fade + MIN_TAIL_MS + 100
                    if (stable >= STABLE_TICKS && due && p.totalBufferedDuration >= left + NEXT_READY_MS) break
                }
            }
            delay(10)
        }
        if (f.playbackState != Player.STATE_READY) return abort("brano in uscita non pronto")
        val dbOf = { w: Double -> 10 * kotlin.math.log10(w.coerceAtLeast(1e-12)) }
        log("cf via: livello principale ${"%.1f".format(dbOf(mainFx.lastPower))} dB, fader ${"%.1f".format(dbOf(ffx.lastPower))} dB; sfasamento ${f.currentPosition - p.currentPosition} ms, prossimo in buffer ${p.totalBufferedDuration - (p.duration - p.currentPosition)} ms oltre la fine, restano ${p.duration - p.currentPosition} ms")
        val fl = underrunLog("fader"); val ml = underrunLog("principale")
        f.addAnalyticsListener(fl)
        p.addAnalyticsListener(ml)
        // Scambio breve (25 ms, mezzo volume a testa) e il principale passa al successivo.
        ffx.seedMeter(mainFx.meanPower, mainFx.meterFrames)
        // Le due copie sono lo stesso brano, quasi allineate: si sommano in ampiezza (non in potenza) e
        // lo scambio dura 100 ms, senza scatti anche con qualche ms di sfasamento.
        val steps = (HANDOFF_MS / 10).toInt()
        for (i in 1..steps) {
            val x = i / steps.toFloat()
            f.volume = x
            p.volume = 1f - x
            delay(10)
        }
        f.volume = 1f
        p.volume = 0f
        ownTransition = true
        // Il brano che entra parte senza bassi e senza il suo silenzio iniziale.
        if (AudioFx.BASS_SWAP) mainFx.setBassDb(AudioFx.bassIn(0f))
        mainFx.armLeadTrim()
        p.seekToNextMediaItem()
        log("Crossfade di $fade ms: $id → ${p.currentMediaItem?.mediaId}")
        try {
            // Il brano che entra deve suonare davvero prima di spegnere quello che esce: finché
            // non è pronto il fader resta al pieno (e il tempo mancante accorcia la dissolvenza).
            val tw = System.nanoTime()
            while (!(p.isPlaying && p.currentPosition >= 60)) {
                if (f.duration - f.currentPosition < MIN_TAIL_MS) break
                delay(10)
            }
            log("cf principale suona dopo ${(System.nanoTime() - tw) / 1_000_000} ms")
            val len = minOf(fade, (f.duration - f.currentPosition - 150).coerceAtLeast(300))
            val tf = System.nanoTime()
            var gone = -1L
            var tick = 0
            while (true) {
                val t = ((System.nanoTime() - tf) / 1_000_000f) / len
                f.volume = AudioFx.fadeOut(t)
                // Chi esce si è già spento: i bassi passano subito a chi entra, e chi entra sale al
                // pieno in mezzo secondo (se no restano deboli tutti e due: un buco nell'audio).
                if (gone < 0 && ffx.dropDb >= AudioFx.GONE_DB) gone = System.nanoTime()
                p.volume = AudioFx.fadeIn(if (gone < 0) t else AudioFx.forcedRise(t, (System.nanoTime() - gone) / 1e9f))
                val s = if (gone < 0) t else AudioFx.forcedSwap(t, (System.nanoTime() - gone) / 1e9f)
                if (AudioFx.BASS_SWAP) {
                    mainFx.setBassDb(AudioFx.bassInAt(t, s))
                    ffx.setBassDb(AudioFx.bassOut(t))
                }
                if (trace && ++tick % 5 == 0) sample(t, p, f, ffx)
                if (t >= 1f) break
                delay(20)
            }
        } finally {
            // Anche se annullato a metà: il player principale non deve mai restare muto né senza bassi.
            p.volume = 1f
            mainFx.setBassDb(0f)
            mainFx.armLeadTrim(false)
            p.removeAnalyticsListener(ml)
            release()
        }
        return true
    }

    /**
     * Misura del passaggio: quanto si sente davvero (potenza dei due player × volume², in dB sotto
     * il fondo scala) e in che stato è il principale. Un "buco" è un campione sotto -60 dB.
     */
    private fun sample(t: Float, p: ExoPlayer, f: ExoPlayer, ffx: AudioFxProcessor) {
        val now = System.nanoTime()
        val mainLive = now - mainFx.lastBlockNs < 150_000_000L
        val fadeLive = now - ffx.lastBlockNs < 150_000_000L
        val pm = if (mainLive) mainFx.lastPower * p.volume * p.volume else 0.0
        val pf = if (fadeLive) ffx.lastPower * f.volume * f.volume else 0.0
        val db = 10 * kotlin.math.log10((pm + pf).coerceAtLeast(1e-12))
        log("cf t=${(t * 100).toInt()}% pos[m=${p.currentPosition} f=${f.currentPosition}] main[st=${p.playbackState} v=${"%.2f".format(p.volume)} live=$mainLive] fader[st=${f.playbackState} v=${"%.2f".format(f.volume)} live=$fadeLive] sum=${"%.1f".format(db)} dB${if (db < HOLE_DB) " BUCO" else ""}")
    }

    private fun underrunLog(who: String) = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onAudioUnderrun(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            log("cf UNDERRUN $who: ${elapsedSinceLastFeedMs} ms senza dati (buffer $bufferSizeMs ms)")
        }
    }

    private fun abort(why: String): Boolean {
        release()
        main().volume = 1f
        mainFx.setBassDb(0f)
        mainFx.armLeadTrim(false)
        log("Crossfade saltato: $why")
        return false
    }

    private fun cancel(why: String) {
        val active = fader != null
        job?.cancel()
        job = null
        release()
        main().volume = 1f
        mainFx.setBassDb(0f)
        mainFx.armLeadTrim(false)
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
        const val HOLE_DB = -60.0
        /** Anticipo con cui parte il fader (a volume 0) prima della dissolvenza: il tempo per allinearlo. */
        const val PREROLL_MS = 12_000L
        /** Il fader è allineato se sfasato di meno (due copie quasi uguali per 25 ms non si sentono). */
        const val ALIGN_TOL_MS = 40L
        const val FLOW_EPS_MS = 150L
        const val RESUME_EPS_MS = 40L
        /** Di quanto il fader parte davanti al principale la prima volta, e dopo un seek di recupero. */
        const val AHEAD_FIRST_MS = 3_000L
        const val AHEAD_RETRY_MS = 2_000L
        /** Almeno tanto avanti, appena suona, per poterlo fermare e aspettare il principale. */
        const val RESUME_MIN_AHEAD_MS = 250L
        const val MAX_ATTEMPTS = 4
        /** Quante letture di fila (10 ms l'una) devono dare il fader allineato. */
        const val STABLE_TICKS = 8
        /** Del brano in uscita deve restare almeno questo oltre alla dissolvenza. */
        const val MIN_TAIL_MS = 400L
        /** Il successivo deve avere almeno tanto audio in buffer oltre la fine di questo. */
        const val NEXT_READY_MS = 2_000L
        /** Il principale impiega circa mezzo secondo a suonare il brano nuovo: il passaggio parte con questo anticipo in più. */
        const val SWITCH_LEAD_MS = 900L
        /** Da qui in poi lo scambio parte appena lo sfasamento dei due lettori scende sotto SWITCH_TOL_MS. */
        const val SWITCH_EARLY_MS = 2_500L
        const val SWITCH_TOL_MS = 12L
        const val HANDOFF_MS = 100L
        /** Quanto prima del solito si ascolta il finale per anticipare il passaggio. */
        const val QUIET_WINDOW_MS = 15_000L
        /** La coda deve restare quieta (o muta) così a lungo: un attimo di pausa non basta. */
        const val QUIET_HOLD_MS = 1_500L
        const val SILENT_HOLD_MS = 700L
        const val SILENT_FADE_MS = 1_500L
    }
}
