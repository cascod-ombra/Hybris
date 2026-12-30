package com.hybris.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.log10
import kotlin.math.sin
import com.hybris.app.i18n.tr

/**
 * Catena del suono, uguale a quella di Windows (windows/src/dsp.rs): normalizzazione del volume,
 * equalizzatore a 10 bande e limitatore. Tutto spento = campioni intatti.
 */
object AudioFx {
    /** Centri delle bande (Hz), un'ottava l'una dall'altra. */
    val BANDS = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    const val BAND_MAX_DB = 12f
    /** La normalizzazione alza al massimo di tanto i brani bassi (oltre il limitatore lavorerebbe troppo). */
    const val MAX_BOOST_DB = 4f
    const val MAX_CUT_DB = 20f
    /** Soglia del limitatore: -0,3 dBFS. */
    const val LIMIT = 0.966
    private const val Q = 1.41

    data class Preset(val key: String, private val nameIt: String, val gains: List<Float>) {
        // Tradotto quando si legge: la lingua può cambiare con l'app aperta.
        val name: String get() = tr(nameIt)
    }

    /** Uguali su Windows e Android. */
    val PRESETS = listOf(
        Preset("flat", "Piatto", List(10) { 0f }),
        Preset("bass", "Bassi", listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)),
        Preset("treble", "Alti", listOf(0f, 0f, 0f, 0f, 0f, 0f, 2f, 4f, 5f, 6f)),
        Preset("vocal", "Voce", listOf(-2f, -2f, -1f, 1f, 3f, 4f, 3f, 1f, 0f, -1f)),
        Preset("rock", "Rock", listOf(4f, 3f, 2f, 0f, -1f, -1f, 0f, 2f, 3f, 4f)),
        Preset("pop", "Pop", listOf(-1f, 0f, 2f, 3f, 3f, 2f, 0f, -1f, -1f, -1f)),
        Preset("electronic", "Elettronica", listOf(5f, 4f, 2f, 0f, -2f, 0f, 1f, 2f, 4f, 5f)),
        Preset("acoustic", "Acustica", listOf(3f, 2f, 1f, 1f, 2f, 2f, 3f, 3f, 2f, 1f))
    )

    /** Secondi di crossfade che si possono scegliere (0 = spento), come su Windows. */
    val CROSSFADE_STEPS = listOf(0, 2, 4, 6, 8, 12)

    fun presetOf(gains: List<Float>): Int? =
        PRESETS.indexOfFirst { p -> p.gains.zip(gains).all { (a, b) -> abs(a - b) < 0.01f } && gains.size == 10 }.takeIf { it >= 0 }

    /** Guadagni salvati ("1.0,2.5,…"); lunghezza sbagliata o valori assurdi: piatto. */
    fun gainsFrom(saved: String?): List<Float> {
        val v = saved?.split(',')?.map { it.trim().toFloatOrNull() } ?: return List(10) { 0f }
        if (v.size != 10) return List(10) { 0f }
        return v.map { x -> if (x == null || !x.isFinite()) 0f else x.coerceIn(-BAND_MAX_DB, BAND_MAX_DB) }
    }

    data class Settings(val normalize: Boolean = true, val eqOn: Boolean = false, val gains: List<Float> = List(10) { 0f })

    /** Guadagno per un brano: `loudnessDb` positivo = più forte del riferimento di YouTube, si abbassa. */
    fun normGainDb(loudnessDb: Float?): Float =
        if (loudnessDb == null || !loudnessDb.isFinite()) 0f else (-loudnessDb).coerceIn(-MAX_CUT_DB, MAX_BOOST_DB)

    /** Coefficienti di una campana RBJ (b0, b1, b2, a1, a2), già divisi per a0. */
    internal fun peakCoefs(f: Float, gainDb: Float, rate: Int): DoubleArray {
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2 * PI * f / rate
        val alpha = sin(w0) / (2 * Q)
        val c = cos(w0)
        val a0 = 1 + alpha / a
        return doubleArrayOf((1 + alpha * a) / a0, -2 * c / a0, (1 - alpha * a) / a0, -2 * c / a0, (1 - alpha / a) / a0)
    }

    /** Bande usate a questa frequenza di campionamento (sotto 0,45 × rate). */
    private fun live(i: Int, rate: Int) = BANDS[i] < 0.45 * rate

    /** Risposta (dB) alla frequenza [f] delle campane con guadagni [filt]. */
    fun responseDb(filt: List<Float>, f: Double, rate: Int): Double {
        val w = 2 * PI * f / rate
        val c1 = cos(w); val s1 = -sin(w); val c2 = cos(2 * w); val s2 = -sin(2 * w)
        var db = 0.0
        for (i in BANDS.indices) {
            if (abs(filt[i]) < 0.05f || !live(i, rate)) continue
            val k = peakCoefs(BANDS[i], filt[i], rate)
            val nr = k[0] + k[1] * c1 + k[2] * c2; val ni = k[1] * s1 + k[2] * s2
            val dr = 1 + k[3] * c1 + k[4] * c2; val di = k[3] * s1 + k[4] * s2
            db += 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
        }
        return db
    }

    /**
     * Guadagni delle campane per ottenere davvero i guadagni dei cursori al centro di ogni banda.
     * Le campane vicine si sommano (fino alla 1.30 tutte a +6 davano +8,8 dB): qui si corregge in
     * qualche passo, così cursori, preset e AutoEQ suonano come dicono. Uguale su Windows.
     */
    fun filterGains(gains: List<Float>, rate: Int): List<Float> {
        if (gains.size != 10 || gains.all { abs(it) < 0.05f }) return List(10) { 0f }
        var filt = gains
        repeat(12) {
            filt = List(10) { i ->
                if (!live(i, rate)) filt[i]
                else (filt[i] + 0.9 * (gains[i] - responseDb(filt, BANDS[i].toDouble(), rate))).coerceIn(-24.0, 24.0).toFloat()
            }
        }
        return filt
    }

    /**
     * Le bande alzate abbassano il volume generale di quanto sale davvero il punto più alto della
     * curva (campane sommate comprese): niente saturazione. Dalla 1.31 si misura la curva; prima
     * contava solo il cursore più alto.
     */
    fun eqPreampDb(filt: List<Float>, rate: Int): Float {
        val top = minOf(rate * 0.45, 20_000.0)
        var f = 20.0
        var max = 0.0
        while (f <= top) {
            max = maxOf(max, responseDb(filt, f, rate))
            f *= 2.0.pow(1.0 / 12)
        }
        return -max.toFloat()
    }

    fun fadeIn(t: Float): Float = sin(t.coerceIn(0f, 1f) * (PI / 2).toFloat())
    fun fadeOut(t: Float): Float = cos(t.coerceIn(0f, 1f) * (PI / 2).toFloat())

    /** Il crossfade parte solo se il brano è lungo almeno tre volte la dissolvenza. */
    fun crossfadeFits(durationMs: Long, fadeMs: Long): Boolean = fadeMs > 0 && durationMs >= fadeMs * 3

    /** Filtro a campana (RBJ), forma diretta trasposta II in double. */
    private class Peak(f: Float, gainDb: Float, rate: Int, channels: Int) {
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        val z1 = DoubleArray(channels)
        val z2 = DoubleArray(channels)

        init { tune(f, gainDb, rate) }

        fun tune(f: Float, gainDb: Float, rate: Int) {
            val k = peakCoefs(f, gainDb, rate)
            b0 = k[0]; b1 = k[1]; b2 = k[2]; a1 = k[3]; a2 = k[4]
        }

        fun run(ch: Int, x: Double): Double {
            val y = b0 * x + z1[ch]
            z1[ch] = b1 * x - a1 * y + z2[ch]
            z2[ch] = b2 * x - a2 * y
            return y
        }
    }

    /** La catena di un flusso: frequenza e canali fissi. Pura, provata nei test JVM. */
    class Chain(rate: Int, channels: Int) {
        private val rate = rate.coerceAtLeast(8000)
        private val channels = channels.coerceAtLeast(1)
        private val bands = arrayOfNulls<Peak>(BANDS.size)
        private var eqOn = false
        private var target = 1.0
        private var cur = 1.0
        private var env = 1.0
        private val smooth = 1 - exp(-1.0 / (0.03 * this.rate))
        private val release = 1 - exp(-1.0 / (0.15 * this.rate))
        private val frame = DoubleArray(this.channels)

        fun configure(s: Settings, loudnessDb: Float?) {
            var db = 0f
            if (s.normalize) db += normGainDb(loudnessDb)
            eqOn = s.eqOn && s.gains.size == 10 && s.gains.any { abs(it) >= 0.05f }
            val filt = if (eqOn) filterGains(s.gains, rate) else List(10) { 0f }
            if (eqOn) db += eqPreampDb(filt, rate)
            target = 10.0.pow(db / 20.0)
            for (i in bands.indices) {
                val g = filt[i]
                if (abs(g) < 0.05f || BANDS[i] >= 0.45 * rate) {
                    bands[i] = null
                    continue
                }
                bands[i]?.tune(BANDS[i], g, rate) ?: run { bands[i] = Peak(BANDS[i], g, rate, channels) }
            }
        }

        val idle: Boolean get() = !eqOn && abs(target - 1) < 1e-9 && abs(cur - 1) < 1e-9 && env >= 1.0

        /** [buf] interleaved, campioni validi da [from] a [n]. */
        fun process(buf: FloatArray, n: Int = buf.size, from: Int = 0) {
            if (idle) return
            var i = from
            while (i + channels <= n) {
                cur += (target - cur) * smooth
                if (abs(cur - target) < 1e-7) cur = target
                var peak = 0.0
                for (c in 0 until channels) {
                    var x = buf[i + c] * cur
                    for (b in bands) if (b != null) x = b.run(c, x)
                    frame[c] = x
                    peak = maxOf(peak, abs(x))
                }
                val want = if (peak > LIMIT) LIMIT / peak else 1.0
                env = if (want < env) want else env + (want - env) * release
                if (env > 0.999999) env = 1.0
                for (c in 0 until channels) buf[i + c] = (frame[c] * env).toFloat()
                i += channels
            }
        }
    }
}

/**
 * La catena come AudioProcessor di Media3, con il crossfade ([TailCrossfade]) in fondo. Impostazioni
 * e volume del brano arrivano dal thread principale; il thread di riproduzione li rilegge quando
 * cambia [version].
 */
class AudioFxProcessor : BaseAudioProcessor() {
    @Volatile private var settings = AudioFx.Settings()
    @Volatile private var loudness: Float? = null
    @Volatile private var version = 1L
    private var seen = 0L
    private var chain: AudioFx.Chain? = null
    private var cross: TailCrossfade? = null
    private var floats = FloatArray(0)
    private var active = AudioProcessor.AudioFormat.NOT_SET
    private var pending = AudioProcessor.AudioFormat.NOT_SET
    private var rebuild = false
    private var pendingRate = 0
    private var resampler: Resampler? = null
    /** Con il crossfade acceso tutti i brani escono alla stessa frequenza (dal brano successivo). */
    @Volatile var oneRate = false

    // Dal thread principale: dissolvenza voluta (0 = niente crossfade) e brano di cui accumulare il finale.
    @Volatile private var fadeMs = 0L
    @Volatile private var stashId: String? = null
    /** Eventi del crossfade per la diagnostica (dal thread di riproduzione). */
    @Volatile var onEvent: ((String) -> Unit)? = null

    // Solo thread di riproduzione.
    private var trackId: String? = null
    private var nextStream = false
    private var draining = false
    private var keep = 0
    private var trimLeft = 0
    private var lastInputMs = 0L
    private var starving = false

    /** Frame di silenzio iniziale saltati nel brano che suona (la posizione ne tiene conto). */
    var trimmedFrames = 0L
        private set

    fun setSettings(s: AudioFx.Settings) {
        settings = s
        version++
    }

    /** Volume del brano che sta per uscire (null = sconosciuto: niente normalizzazione). */
    fun setTrackLoudness(db: Float?) {
        if (db == loudness) return
        loudness = db
        version++
    }

    /** [fadeMs] 0 = la fine del brano si suona intera; [stashId]: da adesso si accumula il suo finale. */
    fun setCrossfade(fadeMs: Long, stashId: String?) {
        this.fadeMs = fadeMs
        this.stashId = stashId
    }

    /** Il prossimo audio che entra è del brano [id]; [follows] = attaccato al precedente. */
    fun onTrack(id: String?, follows: Boolean) {
        trackId = id
        nextStream = follows
    }

    /** La coda del player è finita: non c'è un brano dopo, il finale si suona intero. */
    fun onLastTrackEnded() {
        nextStream = false
    }

    /** Si ricomincia a suonare dopo una pausa: l'attesa del decoder si conta da adesso. */
    fun onResumed() {
        lastInputMs = nowMs()
    }

    /**
     * Il brano è tutto decodificato ma il successivo non arriva (coda cambiata all'ultimo, rete):
     * il finale messo da parte si suona lo stesso con [drain], invece di lasciare un silenzio.
     */
    fun rescueTail(drain: () -> Unit) {
        val x = cross ?: return
        if (x.size == 0 || nowMs() - lastInputMs < STARVE_MS) return
        if (!draining) {
            nextStream = false
            onEvent?.invoke("cf annullato: il brano dopo non è pronto")
        }
        starving = true
        try {
            drain()
        } finally {
            starving = false
        }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000

    /** Salto o seek: finale messo da parte e dissolvenza in corso non servono più. */
    fun discard() {
        cross?.clear()
        nextStream = false
        draining = false
        keep = 0
        trimLeft = 0
        trimmedFrames = 0
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        // Vale dal prossimo flush: fino ad allora può uscire ancora audio nel formato di prima.
        pendingRate = inputAudioFormat.sampleRate
        pending = if (oneRate) AudioProcessor.AudioFormat(OUT_RATE, inputAudioFormat.channelCount, inputAudioFormat.encoding) else inputAudioFormat
        rebuild = true
        return pending
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (chain == null) return
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        lastInputMs = nowMs()
        val pcm16 = active.encoding == C.ENCODING_PCM_16BIT
        val n = if (pcm16) bytes / 2 else bytes / 4
        if (floats.size < n) floats = FloatArray(n)
        val inb = inputBuffer.order(ByteOrder.nativeOrder())
        if (pcm16) for (i in 0 until n) floats[i] = inb.getShort() / 32768f
        else for (i in 0 until n) floats[i] = inb.getFloat()
        val r = resampler
        if (r == null) {
            digest(floats, n, false)
        } else {
            val m = r.process(floats, n) // prima di leggere out: può riallocarlo
            digest(r.out, m, false)
        }
    }

    /** Campioni alla frequenza d'uscita: effetti, dissolvenza in corso, finale da mettere da parte. */
    private fun digest(buf: FloatArray, n: Int, last: Boolean) {
        val c = chain ?: return
        val x = cross ?: return
        if (seen != version) {
            seen = version
            c.configure(settings, loudness)
        }
        val from = trimLead(buf, n)
        c.process(buf, n, from)
        if (fadeMs > 0) x.listen(buf, from, n)
        if (x.mixing && x.mix(buf, from, n)) onEvent?.invoke("cf finito: punto più basso ${x.lowest}")
        val stash = stashId != null && stashId == trackId
        if (last) {
            x.push(buf, from, n) // esce con getOutput
            return
        }
        if (x.size == 0 && !stash) {
            write(buf, from, n)
            return
        }
        val frames = (n - from) / active.channelCount
        x.push(buf, from, n)
        // Finché la coda si riempie esce un terzo di ciò che entra: il decoder lavora al triplo.
        val fill = stash && x.size < x.framesOf(fadeMs + TailCrossfade.EXTRA_MS)
        x.pop(if (fill) (frames / STASH_RATE).coerceAtLeast(1) else frames, ::write)
    }

    /** Silenzio iniziale del brano che entra col crossfade: si salta (al massimo 2 s). */
    private fun trimLead(buf: FloatArray, n: Int): Int {
        if (trimLeft <= 0) return 0
        val ch = active.channelCount
        val frames = n / ch
        var f = 0
        while (f < frames && f < trimLeft) {
            var loud = false
            for (c in 0 until ch) if (abs(buf[f * ch + c]) > LEAD_LEVEL) loud = true
            if (loud) break
            f++
        }
        trimmedFrames += f
        trimLeft = if (f < frames) 0 else trimLeft - f
        return f * ch
    }

    private fun write(buf: FloatArray, from: Int, to: Int) {
        val pcm16 = active.encoding == C.ENCODING_PCM_16BIT
        val out = replaceOutputBuffer((to - from) * (if (pcm16) 2 else 4))
        if (pcm16) for (i in from until to) out.putShort((buf[i] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
        else for (i in from until to) out.putFloat(buf[i])
        out.flip()
    }

    override fun onQueueEndOfStream() {
        val x = cross ?: return
        // La catena di Media3 può ripetere la segnalazione: il finale si decide una volta sola.
        if (draining) return
        draining = true
        keep = 0
        resampler?.let { r ->
            val m = r.finish()
            digest(r.out, m, true)
        }
        // Solo se dopo viene un altro brano nello stesso formato; se no si suona tutto.
        if (nextStream && x.size > 0 && !x.mixing && pending == active) {
            val had = x.size
            keep = x.planTail(fadeMs)
            onEvent?.invoke("cf finale: in coda ${ms(had)} ms, tolti ${ms(had - x.size)} ms spenti, dissolvenza ${ms(keep)} ms")
        }
    }

    private fun ms(frames: Int) = frames * 1000L / active.sampleRate.coerceAtLeast(1)

    override fun getOutput(): ByteBuffer {
        val out = super.getOutput()
        val x = cross
        if (out.hasRemaining() || !draining || x == null || x.size <= keep) return out
        x.pop(minOf(x.size - keep, active.sampleRate / 20), ::write)
        return super.getOutput()
    }

    override fun isEnded(): Boolean = !starving && super.isEnded() && (cross?.size ?: 0) <= keep

    override fun onFlush() {
        val x = cross
        // Dopo un flush Media3 riparte a contare la posizione da qui.
        trimmedFrames = 0
        if (nextStream && draining) {
            trimLeft = 0
            if (x != null && keep > 0 && x.size == keep) {
                x.startMix()
                trimLeft = 2 * active.sampleRate
                onEvent?.invoke("Crossfade di ${ms(keep)} ms → $trackId")
            }
            nextStream = false
        }
        draining = false
        keep = 0
        resampler?.reset()
        if (rebuild) {
            rebuild = false
            chain = AudioFx.Chain(pending.sampleRate, pending.channelCount)
            if (pending != active) cross = TailCrossfade(pending.sampleRate, pending.channelCount)
            active = pending
            resampler = if (pendingRate == active.sampleRate) null else Resampler(pendingRate, active.sampleRate, active.channelCount)
            seen = 0L
        }
    }

    override fun onReset() {
        discard()
        chain = null
        cross = null
        resampler = null
        active = AudioProcessor.AudioFormat.NOT_SET
        pending = AudioProcessor.AudioFormat.NOT_SET
        rebuild = false
    }

    companion object {
        /** Di quanto il decoder va più veloce del suono mentre si accumula il finale. */
        const val STASH_RATE = 3
        /** La frequenza a cui lavora il mixer di quasi tutti i telefoni (e l'Opus di YouTube). */
        const val OUT_RATE = 48_000
        /** Senza audio dal decoder per tanto: l'AudioTrack ha ancora qualche decimo di riserva. */
        private const val STARVE_MS = 120L
        /** Sotto -50 dBFS il brano che entra è ancora silenzio. */
        private const val LEAD_LEVEL = 0.00316f
    }
}
