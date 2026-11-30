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
import kotlin.math.sin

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

    data class Preset(val key: String, val name: String, val gains: List<Float>)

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

    /** Le bande alzate abbassano il volume generale di altrettanto: niente saturazione. */
    fun eqPreampDb(gains: List<Float>): Float = -(gains.maxOrNull() ?: 0f).coerceAtLeast(0f)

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
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2 * PI * f / rate
            val alpha = sin(w0) / (2 * Q)
            val c = cos(w0)
            val a0 = 1 + alpha / a
            b0 = (1 + alpha * a) / a0
            b1 = -2 * c / a0
            b2 = (1 - alpha * a) / a0
            a1 = -2 * c / a0
            a2 = (1 - alpha / a) / a0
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
            if (eqOn) db += eqPreampDb(s.gains)
            target = 10.0.pow(db / 20.0)
            for (i in bands.indices) {
                val g = if (eqOn) s.gains[i] else 0f
                if (abs(g) < 0.05f || BANDS[i] >= 0.45 * rate) {
                    bands[i] = null
                    continue
                }
                bands[i]?.tune(BANDS[i], g, rate) ?: run { bands[i] = Peak(BANDS[i], g, rate, channels) }
            }
        }

        val idle: Boolean get() = !eqOn && abs(target - 1) < 1e-9 && abs(cur - 1) < 1e-9 && env >= 1.0

        /** [buf] interleaved, [n] campioni validi. */
        fun process(buf: FloatArray, n: Int = buf.size) {
            if (idle) return
            var i = 0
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
        seen = 0L
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val c = chain ?: return
        if (seen != version) {
            seen = version
            c.configure(settings, loudness)
        }
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val out = replaceOutputBuffer(bytes)
        if (c.idle) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val pcm16 = encoding == C.ENCODING_PCM_16BIT
        val n = if (pcm16) bytes / 2 else bytes / 4
        if (floats.size < n) floats = FloatArray(n)
        val inb = inputBuffer.order(ByteOrder.nativeOrder())
        if (pcm16) for (i in 0 until n) floats[i] = inb.getShort() / 32768f
        else for (i in 0 until n) floats[i] = inb.getFloat()
        c.process(floats, n)
        if (pcm16) for (i in 0 until n) out.putShort((floats[i] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
        else for (i in 0 until n) out.putFloat(floats[i])
        out.flip()
    }

    override fun onReset() {
        chain = null
        encoding = C.ENCODING_INVALID
    }
}
