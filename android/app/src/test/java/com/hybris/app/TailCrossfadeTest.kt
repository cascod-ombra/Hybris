package com.hybris.app

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessingPipeline
import com.google.common.collect.ImmutableList
import com.hybris.app.player.AudioFx
import com.hybris.app.player.AudioFxProcessor
import com.hybris.app.player.TailCrossfade
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Il crossfade nella pipeline vera di Media3, guidata come fa DefaultAudioSink. */
class TailCrossfadeTest {
    private val rate = 48_000
    private val fmt = AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT)
    private val fx = AudioFxProcessor().apply { setSettings(AudioFx.Settings(normalize = false)) }
    private val pipe = AudioProcessingPipeline(ImmutableList.of<AudioProcessor>(fx))
    private var out = FloatArray(1 shl 16)
    private var n = 0

    private fun collect(b: ByteBuffer) {
        val f = b.order(ByteOrder.nativeOrder())
        while (f.remaining() >= 4) {
            if (n == out.size) out = out.copyOf(n * 2)
            out[n++] = f.getFloat()
        }
    }

    private fun sine(f: Float, secs: Float, amp: Float) =
        FloatArray((rate * secs).toInt() * 2) { i -> amp * sin(2 * PI * f * (i / 2) / rate).toFloat() }

    private fun feed(x: FloatArray, from: Int = 0, to: Int = x.size) {
        var i = from
        while (i < to) {
            val k = minOf(2048, to - i)
            val b = ByteBuffer.allocateDirect(k * 4).order(ByteOrder.nativeOrder())
            for (j in 0 until k) b.putFloat(x[i + j])
            b.flip()
            while (b.hasRemaining()) {
                collect(pipe.output)
                pipe.queueInput(b)
            }
            collect(pipe.output)
            i += k
        }
    }

    private fun drain() {
        pipe.queueEndOfStream()
        var guard = 0
        while (!pipe.isEnded) {
            collect(pipe.output)
            check(guard++ < 100_000) { "la coda non si svuota" }
        }
    }

    private fun start(id: String, f: AudioProcessor.AudioFormat = fmt) {
        pipe.configure(f)
        fx.onTrack(id, false)
        pipe.flush()
    }

    private fun next(id: String, f: AudioProcessor.AudioFormat = fmt) {
        fx.onTrack(id, true)
        pipe.configure(f)
        drain()
        pipe.flush()
    }

    @Test
    fun aacAt44kAndOpusAt48kFadeInTheSameStream() {
        fun tone(f: Float, r: Int, secs: Int) = FloatArray(r * secs * 2) { i -> 0.4f * sin(2 * PI * f * (i / 2) / r).toFloat() }
        val aac = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT)
        fx.oneRate = true
        start("a", aac)
        assertEquals(rate, pipe.outputAudioFormat.sampleRate)
        fx.setCrossfade(2_000, "a")
        feed(tone(300f, 44_100, 12))
        next("b")
        assertEquals("il finale resta da parte", 10 * rate * 2.0, n.toDouble(), 4.0)
        // Prima della dissolvenza il suono è lo stesso, alla nuova frequenza.
        for (i in 200 until 10 * rate - 200) assertEquals("$i", 0.4 * sin(2 * PI * 300 * i / rate), out[i * 2].toDouble(), 2e-3)
        feed(tone(500f, rate, 6))
        fx.onTrack("c", true); pipe.configure(aac); fx.setCrossfade(0, null); drain(); pipe.flush()
        assertEquals(16 * rate * 2.0, n.toDouble(), 8.0)
    }

    @Test
    fun resamplerKeepsLengthAndToneHoweverTheBlocksAreCut() {
        val a = FloatArray(44_100 * 2) { i -> 0.5f * sin(2 * PI * 15_000 * (i / 2) / 44_100).toFloat() }
        fun run(step: Int): FloatArray {
            val r = com.hybris.app.player.Resampler(44_100, 48_000, 2)
            var o = FloatArray(0)
            for (i in a.indices step step) {
                val k = minOf(step, a.size - i)
                val m = r.process(a.copyOfRange(i, i + k), k)
                o += r.out.copyOf(m)
            }
            val m = r.finish()
            return o + r.out.copyOf(m)
        }
        val whole = run(a.size)
        assertEquals(48_000.0, whole.size / 2.0, 1.0)
        assertArrayEquals(whole, run(2_048), 0f)
        assertArrayEquals(whole, run(62), 0f)
        for (i in 100 until 47_900) assertEquals("$i", 0.5 * sin(2 * PI * 15_000 * i / 48_000), whole[i * 2].toDouble(), 2e-3)
    }

    private fun got() = out.copyOf(n)

    @Test
    fun offMeansEverySampleUntouched() {
        val a = sine(300f, 3f, 0.4f)
        val b = sine(500f, 2f, 0.4f)
        start("a"); feed(a); next("b"); feed(b)
        fx.onLastTrackEnded(); drain()
        assertArrayEquals(a + b, got(), 1e-6f)
    }

    @Test
    fun crossfadeIsSampleExact() {
        val a = sine(300f, 20f, 0.4f)
        val b = sine(500f, 6f, 0.4f)
        val fade = 2 * rate
        start("a")
        fx.setCrossfade(2_000, null)
        feed(a, 0, 4 * rate * 2)
        fx.setCrossfade(2_000, "a")
        feed(a, 4 * rate * 2)
        next("b")
        assertEquals("prima della dissolvenza", a.size - fade * 2, n)
        feed(b)
        fx.onLastTrackEnded(); drain()
        val o = got()
        val cut = a.size - fade * 2
        val lead = fx.trimmedFrames.toInt()
        assertTrue("lead $lead", lead <= 2) // il seno parte da zero
        assertEquals(cut + b.size - lead * 2, o.size)
        for (i in 0 until cut) assertEquals(a[i], o[i], 1e-6f)
        for (f in 0 until fade) {
            val t = (f + 0.5f) / fade
            val want = a[cut + f * 2] * AudioFx.fadeOut(t) + b[(f + lead) * 2] * AudioFx.fadeIn(t)
            assertEquals("frame $f", want, o[cut + f * 2], 1e-5f)
        }
        for (i in fade * 2 until b.size - lead * 2) assertEquals(b[i + lead * 2], o[cut + i], 1e-5f)
    }

    @Test
    fun quietEndingIsCutSoTheFadeFallsOnMusic() {
        val a = sine(300f, 20f, 0.4f) + FloatArray(3 * rate * 2)
        start("a")
        fx.setCrossfade(2_000, "a")
        feed(a)
        next("b")
        // 3 s di silenzio: ne resta uno di respiro.
        assertEquals((a.size / 2 - 2 * rate - 2 * rate).toDouble(), n / 2.0, rate / 20.0)
    }

    @Test
    fun otherFormatPlaysTheWholeEnding() {
        val a = sine(300f, 10f, 0.4f)
        start("a")
        fx.setCrossfade(2_000, "a")
        feed(a)
        next("b", AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))
        assertArrayEquals(a, got(), 1e-6f)
    }

    @Test
    fun lastTrackAndMissingNextPlayTheWholeEnding() {
        val a = sine(300f, 10f, 0.4f)
        start("a")
        fx.setCrossfade(2_000, "a")
        feed(a)
        fx.onLastTrackEnded(); drain()
        assertArrayEquals(a, got(), 1e-6f)
    }

    @Test
    fun tailIsPlayedWhenTheNextTrackIsLate() {
        val a = sine(300f, 10f, 0.4f)
        val b = sine(500f, 2f, 0.4f)
        start("a")
        fx.setCrossfade(2_000, "a")
        feed(a)
        Thread.sleep(150)
        repeat(1_000) {
            fx.rescueTail { pipe.queueEndOfStream(); collect(pipe.output); assertTrue(!pipe.isEnded) }
        }
        assertEquals(a.size, n)
        next("b"); feed(b)
        fx.onLastTrackEnded(); drain()
        assertArrayEquals(a + b, got(), 1e-6f)
    }

    @Test
    fun seekThrowsTheStashAndTheFadeAway() {
        val a = sine(300f, 10f, 0.4f)
        val b = sine(500f, 4f, 0.4f)
        start("a")
        fx.setCrossfade(2_000, "a")
        feed(a)
        fx.discard(); pipe.flush()
        n = 0
        fx.setCrossfade(2_000, null)
        feed(b)
        assertArrayEquals(b, got(), 1e-6f)
        // E a dissolvenza in corso.
        fx.setCrossfade(2_000, "a"); feed(a); next("b"); feed(b, 0, rate)
        fx.discard(); pipe.flush()
        n = 0
        feed(b)
        assertArrayEquals(b, got(), 1e-6f)
    }

    @Test
    fun loudTracksTogetherStayUnderTheCeilingAndNeverDip() {
        val a = sine(300f, 12f, 0.95f)
        val b = sine(437f, 6f, 0.95f)
        start("a")
        fx.setCrossfade(4_000, "a")
        feed(a); next("b"); feed(b)
        val o = got()
        assertTrue(o.maxOf { abs(it) } <= 0.967f)
        // Nessun buco: ogni 50 ms c'è suono.
        val block = rate / 20 * 2
        for (i in 0 until o.size / block) {
            val p = (0 until block).maxOf { abs(o[i * block + it]) }
            assertTrue("blocco $i: $p", p > 0.5f)
        }
    }

    @Test
    fun pcm16WorksToo() {
        start("a", AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        fx.setCrossfade(1_000, "a")
        val b = ByteBuffer.allocateDirect(4096).order(ByteOrder.nativeOrder())
        var bytes = 0
        repeat(200) {
            b.clear(); repeat(2048) { b.putShort(8000) }; b.flip()
            pipe.queueInput(b)
            bytes += pipe.output.let { o -> o.remaining().also { o.position(o.limit()) } }
        }
        fx.onLastTrackEnded(); pipe.queueEndOfStream()
        while (!pipe.isEnded) bytes += pipe.output.let { o -> o.remaining().also { o.position(o.limit()) } }
        assertEquals(200 * 4096, bytes)
    }

    @Test
    fun stashGrowsOnlyUpToWhatIsNeeded() {
        start("a")
        fx.setCrossfade(2_000, "a")
        val a = sine(300f, 60f, 0.4f)
        feed(a)
        val held = (a.size - n) / 2
        assertEquals((2_000 + TailCrossfade.EXTRA_MS) * rate / 1000.0, held.toDouble(), 2048.0)
    }
}
