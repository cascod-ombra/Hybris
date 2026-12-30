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
import kotlin.math.sqrt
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

    /**
     * Bass swap del crossfade, come fanno i DJ: mai due linee di basso insieme. Il brano che esce
     * porta i bassi fino al 40 % della dissolvenza, quello che entra li prende entro il 60 %. La
     * potenza dei bassi resta costante: ogni lato ha la sua quota divisa per il proprio volume
     * (al massimo +3 dB, al minimo il taglio). Uguale su Windows (dsp::bass_in / bass_out).
     */
    /**
     * Il bass swap è spento: senza battiti allineati toglie i bassi a chi esce prima che arrivino
     * quelli di chi entra, e al passaggio la canzone sembra interrompersi mentre la nuova sale tardi
     * (misurato e sentito sul telefono). Resta il codice, per un crossfade con i battiti allineati.
     */
    const val BASS_SWAP = false
    const val SWAP_CUT_DB = -24f
    const val SWAP_MAX_DB = 3f
    const val SHELF_HZ = 180f
    fun bassIn(t: Float): Float = bassInAt(t, t)

    /** Bassi di chi entra con il passaggio dei bassi al punto [s] (di solito [s] = [t]). */
    fun bassInAt(t: Float, s: Float): Float = shelfDb(swap(s), fadeIn(t))

    /**
     * Se il brano che esce si spegne ([GONE_DB] sotto la sua media) prima del passaggio dei bassi,
     * i bassi vanno subito a chi entra: in [SWAP_GLIDE_S] secondi, senza scatti.
     */
    const val GONE_DB = 12.0
    const val SWAP_GLIDE_S = 0.3f

    fun forcedSwap(t: Float, sinceS: Float): Float = maxOf(t, 0.4f + 0.2f * (sinceS / SWAP_GLIDE_S).coerceIn(0f, 1f))
    /**
     * Se il brano che esce si spegne prima del tempo (finale che sfuma da solo), chi entra arriva al
     * volume pieno in [FADE_RISE_S] secondi invece di salire piano: niente buco a metà crossfade.
     */
    const val FADE_RISE_S = 0.5f

    fun forcedRise(t: Float, sinceS: Float): Float = maxOf(t, (sinceS / FADE_RISE_S).coerceIn(0f, 1f))
    fun bassOut(t: Float): Float = shelfDb(1f - swap(t), fadeOut(t))
    private fun shelfDb(share: Float, vol: Float): Float {
        if (share <= 0f || vol <= 1e-3f) return SWAP_CUT_DB
        return (20 * log10(sqrt(share) / vol)).coerceIn(SWAP_CUT_DB, SWAP_MAX_DB)
    }
    private fun swap(t: Float): Float {
        val x = ((t - 0.4f) / 0.2f).coerceIn(0f, 1f)
        return x * x * (3 - 2 * x)
    }

    /** Il crossfade parte solo se il brano è lungo almeno tre volte la dissolvenza. */
    fun crossfadeFits(durationMs: Long, fadeMs: Long): Boolean = fadeMs > 0 && durationMs >= fadeMs * 3

    /**
     * Quanto prima del punto di ripartenza far partire il fader fermo: [leadMs] era l'anticipo usato,
     * [offsetMs] di quanto il fader è risultato davanti (+) o dietro (-) al principale. Davanti = si
     * era partiti troppo presto, l'anticipo cala; dietro = cresce. Resta tra 0 e 1,5 s.
     */
    fun learnResumeLead(leadMs: Long, offsetMs: Long): Long = (leadMs - offsetMs).coerceIn(0L, 1_500L)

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

    /** Filtro shelving sui bassi (RBJ, pendenza 1), per il bass swap. */
    private class Shelf(channels: Int) {
        var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
        val z1 = DoubleArray(channels)
        val z2 = DoubleArray(channels)

        fun tune(f: Float, gainDb: Float, rate: Int) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2 * PI * f / rate
            val c = cos(w0)
            val sq = 2 * sqrt(a) * (sin(w0) / 2 * sqrt(2.0))
            val a0 = (a + 1) + (a - 1) * c + sq
            b0 = a * ((a + 1) - (a - 1) * c + sq) / a0
            b1 = 2 * a * ((a - 1) - (a + 1) * c) / a0
            b2 = a * ((a + 1) - (a - 1) * c - sq) / a0
            a1 = -2 * ((a - 1) + (a + 1) * c) / a0
            a2 = ((a + 1) + (a - 1) * c - sq) / a0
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
        private var shelf: Shelf? = null

        /** Bassi del bass swap in dB (0 = intatti). */
        fun setBass(db: Float) {
            if (abs(db) < 0.05f) {
                shelf = null
                return
            }
            (shelf ?: Shelf(channels).also { shelf = it }).tune(SHELF_HZ, db, rate)
        }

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

        val idle: Boolean get() = !eqOn && shelf == null && abs(target - 1) < 1e-9 && abs(cur - 1) < 1e-9 && env >= 1.0

        /** [buf] interleaved, campioni validi da [from] a [n]. */
        fun process(buf: FloatArray, n: Int = buf.size, from: Int = 0) {
            if (idle) return
            val sh = shelf
            var i = from
            while (i + channels <= n) {
                cur += (target - cur) * smooth
                if (abs(cur - target) < 1e-7) cur = target
                var peak = 0.0
                for (c in 0 until channels) {
                    var x = buf[i + c] * cur
                    for (b in bands) if (b != null) x = b.run(c, x)
                    if (sh != null) x = sh.run(c, x)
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
 * Livello di un brano mentre esce, per capire quando il finale è davvero finito: una coda in
 * dissolvenza (molto sotto il livello medio del brano) o il silenzio. È così che le app da DJ
 * (Mixxx) e i vecchi plugin di crossfade scelgono il punto di attacco, invece di partire a un
 * tempo fisso dalla fine del file. Uguale su Windows (dsp::LevelMeter).
 */
class LevelMeter(rate: Int, channels: Int) {
    private val rate = rate.coerceAtLeast(8000)
    private val channels = channels.coerceAtLeast(1)
    private var short = 0.0
    private var sum = 0.0
    private var frames = 0L
    /** Da quanti ms il livello è molto sotto la media del brano / sotto la soglia del silenzio. */
    var quietMs = 0L
        private set
    var silentMs = 0L
        private set

    fun reset() {
        short = 0.0; sum = 0.0; frames = 0; quietMs = 0; silentMs = 0
    }

    fun feed(buf: FloatArray, n: Int) {
        val f = n / channels
        if (f <= 0) return
        var e = 0.0
        for (i in 0 until f * channels) e += buf[i].toDouble() * buf[i]
        val ms = e / (f * channels)
        val dur = f * 1000L / rate
        short += (ms - short) * (1 - exp(-(f.toDouble() / rate) / SHORT_S))
        sum += ms * f
        frames += f
        val shortDb = db(short)
        val trackDb = db(sum / frames)
        quietMs = if (frames > rate * 10L && shortDb < trackDb - QUIET_BELOW_DB) quietMs + dur else 0
        silentMs = if (frames > rate * 2L && shortDb < SILENT_DB) silentMs + dur else 0
    }

    /** Di quanti dB il livello di adesso è sotto la media del brano (0 nei primi 10 s). */
    val dropDb: Double
        get() = if (frames <= rate * 10L) 0.0 else db(sum / frames) - db(short)

    /** Livello medio del brano finora (potenza) e quanti frame lo formano. */
    val meanPower: Double
        get() = if (frames == 0L) 0.0 else sum / frames
    val count: Long
        get() = frames

    /** Aggiunge la storia di un altro misuratore (lo stesso brano, ascoltato fin lì da un altro player). */
    fun seed(meanPower: Double, frames: Long) {
        if (frames <= 0) return
        sum += meanPower * frames
        this.frames += frames
    }

    private fun db(ms: Double): Double = if (ms <= 1e-12) -120.0 else 10 * log10(ms)

    companion object {
        const val SHORT_S = 0.15
        /** Coda "finita": 18 dB sotto la media del brano (una dissolvenza ben avviata). */
        const val QUIET_BELOW_DB = 18.0
        const val SILENT_DB = -50.0
    }
}

/**
 * La catena come AudioProcessor di Media3. Impostazioni e volume del brano arrivano dal thread
 * principale; il thread di riproduzione li rilegge quando cambia [version].
 */
class AudioFxProcessor : BaseAudioProcessor() {
    @Volatile private var settings = AudioFx.Settings()
    @Volatile private var loudness: Float? = null
    @Volatile private var version = 1L
    private var seen = 0L
    private var chain: AudioFx.Chain? = null
    private var floats = FloatArray(0)
    private var encoding = C.ENCODING_INVALID
    @Volatile private var bassDb = 0f
    private var appliedBass = 0f
    private var meter: LevelMeter? = null
    @Volatile private var meterReset = false
    @Volatile private var trimArmed = false
    private var trimLeft = 0L
    private var channels = 1
    private var rate = 48_000

    /** Livello del brano che sta uscendo (vedi [LevelMeter]); 0 se non c'è. */
    @Volatile var quietMs = 0L
        private set
    @Volatile var silentMs = 0L
        private set
    /** Di quanti dB il brano è adesso sotto la sua media (vedi [LevelMeter.dropDb]). */
    @Volatile var dropDb = 0.0
        private set
    /** Storia del brano da passare al fader: media e frame. */
    @Volatile var meanPower = 0.0
        private set
    @Volatile var meterFrames = 0L
        private set
    @Volatile private var pendingSeed: Pair<Double, Long>? = null

    /** Potenza (RMS al quadrato, 0..1) dell'ultimo blocco arrivato al decoder, prima del volume del player. */
    @Volatile var lastPower = 0.0
        private set
    /** Ora (nanosecondi) dell'ultimo blocco: se è vecchio, quel player non sta producendo audio. */
    @Volatile var lastBlockNs = 0L
        private set

    /** Il fader suona lo stesso brano del player principale: parte dalla sua storia. */
    fun seedMeter(meanPower: Double, frames: Long) {
        pendingSeed = meanPower to frames
    }

    /** Bassi del bass swap (dB, 0 = intatti): dal thread principale, durante il crossfade. */
    fun setBassDb(db: Float) {
        bassDb = db
    }

    /** Nuovo brano in uscita: il livello si misura da capo. */
    fun resetMeter() {
        meterReset = true
    }

    /** Al prossimo flush (il salto al brano che entra) si toglie il silenzio iniziale, fino a 2 s. */
    fun armLeadTrim(on: Boolean = true) {
        trimArmed = on
    }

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

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        encoding = inputAudioFormat.encoding
        chain = AudioFx.Chain(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        meter = LevelMeter(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        rate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        seen = 0L
        appliedBass = 0f
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val c = chain ?: return
        if (seen != version) {
            seen = version
            c.configure(settings, loudness)
        }
        val b = bassDb
        if (b != appliedBass) {
            appliedBass = b
            c.setBass(b)
        }
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val pcm16 = encoding == C.ENCODING_PCM_16BIT
        val n = if (pcm16) bytes / 2 else bytes / 4
        if (floats.size < n) floats = FloatArray(n)
        val inb = inputBuffer.order(ByteOrder.nativeOrder())
        if (pcm16) for (i in 0 until n) floats[i] = inb.getShort() / 32768f
        else for (i in 0 until n) floats[i] = inb.getFloat()
        val m = meter
        if (m != null) {
            if (meterReset) {
                meterReset = false
                m.reset()
            }
            pendingSeed?.let {
                pendingSeed = null
                m.seed(it.first, it.second)
            }
            m.feed(floats, n)
            var e = 0.0
            for (i in 0 until n) e += floats[i].toDouble() * floats[i]
            lastPower = e / n
            lastBlockNs = System.nanoTime()
            quietMs = m.quietMs
            silentMs = m.silentMs
            dropDb = m.dropDb
            meanPower = m.meanPower
            meterFrames = m.count
        }
        // Silenzio iniziale del brano che entra col crossfade: si salta (al massimo 2 s).
        var from = 0
        if (trimLeft > 0) {
            val frames = n / channels
            var f = 0
            while (f < frames && f < trimLeft) {
                var loud = false
                for (ch in 0 until channels) if (abs(floats[f * channels + ch]) > LEAD_LEVEL) loud = true
                if (loud) break
                f++
            }
            trimLeft = if (f < frames && f < trimLeft) 0 else trimLeft - f
            from = f * channels
        }
        val out = replaceOutputBuffer((n - from) * (if (pcm16) 2 else 4))
        c.process(floats, n, from)
        if (pcm16) for (i in from until n) out.putShort((floats[i] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
        else for (i in from until n) out.putFloat(floats[i])
        out.flip()
    }

    override fun onFlush() {
        meter?.reset()
        quietMs = 0
        silentMs = 0
        dropDb = 0.0
        trimLeft = if (trimArmed) 2L * rate else 0
        trimArmed = false
    }

    override fun onReset() {
        chain = null
        encoding = C.ENCODING_INVALID
        meter = null
        trimLeft = 0
    }

    private companion object {
        /** Sotto -50 dBFS il brano che entra è ancora silenzio. */
        const val LEAD_LEVEL = 0.00316f
    }
}
