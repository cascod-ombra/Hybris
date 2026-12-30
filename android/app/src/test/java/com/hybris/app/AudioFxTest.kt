package com.hybris.app

import com.hybris.app.player.AudioFx
import com.hybris.app.player.Loudness
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** Stessi controlli di windows/src/dsp.rs: le due catene devono suonare uguali. */
class AudioFxTest {
    private fun sine(f: Float, rate: Int, secs: Float, amp: Float): FloatArray {
        val n = (rate * secs).toInt()
        return FloatArray(n * 2) { i -> amp * sin(2 * PI * f * (i / 2) / rate).toFloat() }
    }

    private fun rmsTail(b: FloatArray): Double {
        val t = b.copyOfRange(b.size / 2, b.size)
        return sqrt(t.sumOf { it.toDouble() * it } / t.size)
    }

    private fun db(x: Double) = 20 * log10(x)

    @Test
    fun everythingOffLeavesSamplesUntouched() {
        val c = AudioFx.Chain(48_000, 2)
        c.configure(AudioFx.Settings(normalize = false, eqOn = false, gains = List(10) { 6f }), 8f)
        val src = sine(440f, 48_000, 0.1f, 1.2f)
        val buf = src.copyOf()
        c.process(buf)
        assertArrayEquals(src, buf, 0f)
        c.configure(AudioFx.Settings(), null)
        c.process(buf)
        assertArrayEquals(src, buf, 0f)
    }

    @Test
    fun normalizationFollowsYoutubeLoudnessWithLimits() {
        assertEquals(-6.76f, AudioFx.normGainDb(6.76f), 1e-6f)
        assertEquals(2f, AudioFx.normGainDb(-2f), 1e-6f)
        assertEquals(AudioFx.MAX_BOOST_DB, AudioFx.normGainDb(-15f), 0f)
        assertEquals(-AudioFx.MAX_CUT_DB, AudioFx.normGainDb(40f), 0f)
        assertEquals(0f, AudioFx.normGainDb(null), 0f)
        assertEquals(0f, AudioFx.normGainDb(Float.NaN), 0f)
        val c = AudioFx.Chain(48_000, 2)
        c.configure(AudioFx.Settings(), 6f)
        val buf = sine(1000f, 48_000, 1f, 0.5f)
        c.process(buf)
        val got = db(rmsTail(buf) / (0.5 / sqrt(2.0)))
        assertEquals(-6.0, got, 0.05)
    }

    @Test
    fun eachBandHitsItsGainAtItsCentre() {
        for (rate in listOf(44_100, 48_000)) {
            AudioFx.BANDS.forEachIndexed { i, f ->
                val gains = MutableList(10) { 0f }.also { it[i] = 6f }
                val c = AudioFx.Chain(rate, 2)
                c.configure(AudioFx.Settings(normalize = false, eqOn = true, gains = gains), null)
                val buf = sine(f, rate, 2f, 0.1f)
                c.process(buf)
                val got = db(rmsTail(buf) / (0.1 / sqrt(2.0)))
                assertTrue("$rate Hz, banda $f: $got dB", abs(got) < 0.3)
            }
        }
    }

    @Test
    fun neighbouringBandsDoNotAddUp() {
        // Tutte a +6: fino alla 1.30 la curva arrivava a +8,8 dB e il preamp toglieva solo 6.
        for (gains in listOf(List(10) { 6f }, List(10) { 12f }, listOf(3f, 2f, 1f, 1f, 2f, 2f, 3f, 3f, 2f, 1f))) {
            for (rate in listOf(44_100, 48_000)) {
                val filt = AudioFx.filterGains(gains, rate)
                AudioFx.BANDS.forEachIndexed { i, f ->
                    val got = AudioFx.responseDb(filt, f.toDouble(), rate)
                    assertTrue("$rate Hz, $f Hz: $got invece di ${gains[i]}", abs(got - gains[i]) < 0.15)
                }
                val pre = AudioFx.eqPreampDb(filt, rate)
                assertTrue("preamp $pre per un massimo di ${gains.max()}", abs(pre + gains.max()) < 0.3)
            }
        }
        val c = AudioFx.Chain(48_000, 2)
        c.configure(AudioFx.Settings(normalize = false, eqOn = true, gains = List(10) { 6f }), null)
        val buf = sine(1000f, 48_000, 2f, 0.1f)
        c.process(buf)
        val got = db(rmsTail(buf) / (0.1 / sqrt(2.0)))
        assertTrue("tutte a +6, a 1 kHz: $got dB", abs(got) < 0.3)
        assertEquals(List(10) { 0f }, AudioFx.filterGains(List(10) { 0f }, 48_000))
        assertEquals(0f, AudioFx.eqPreampDb(List(10) { 0f }, 48_000), 0f)
    }

    @Test
    fun limiterNeverLetsASampleOverTheThreshold() {
        val c = AudioFx.Chain(48_000, 2)
        c.configure(AudioFx.Settings(normalize = true), -10f)
        val buf = sine(100f, 48_000, 1f, 0.95f)
        c.process(buf)
        val max = buf.maxOf { abs(it) }
        assertTrue("picco $max", max <= AudioFx.LIMIT + 1e-6)
        assertTrue("troppo schiacciato: $max", max > 0.9f)
    }

    @Test
    fun gainChangesGlideInsteadOfJumping() {
        val c = AudioFx.Chain(48_000, 1)
        c.configure(AudioFx.Settings(), null)
        c.process(FloatArray(4800) { 0.5f })
        c.configure(AudioFx.Settings(), 6f)
        val buf = FloatArray(48_000) { 0.5f }
        c.process(buf)
        val step = (1 until buf.size).maxOf { abs(buf[it] - buf[it - 1]) }
        assertTrue("$step", step < 0.001f)
        assertEquals(0.5f * Math.pow(10.0, -6.0 / 20).toFloat(), buf.last(), 1e-4f)
    }

    @Test
    fun presetsAndSavedGainsMatchWindows() {
        assertEquals(0, AudioFx.presetOf(List(10) { 0f }))
        assertEquals(4, AudioFx.presetOf(AudioFx.PRESETS[4].gains))
        assertNull(AudioFx.presetOf(AudioFx.PRESETS[4].gains.toMutableList().also { it[3] = 1.5f }))
        assertEquals(List(10) { 0f }, AudioFx.gainsFrom("1,2,3"))
        assertEquals(List(10) { 0f }, AudioFx.gainsFrom(null))
        assertEquals(List(10) { AudioFx.BAND_MAX_DB }, AudioFx.gainsFrom(List(10) { "99" }.joinToString(",")))
        assertEquals(0f, AudioFx.gainsFrom("0,0,NaN,0,0,0,0,0,0,0")[2], 0f)
        val g = listOf(1.5f, -2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 12f)
        assertEquals(g, AudioFx.gainsFrom(g.joinToString(",")))
        // Stessi nomi e valori di windows/src/dsp.rs (PRESETS).
        assertEquals(listOf("flat", "bass", "treble", "vocal", "rock", "pop", "electronic", "acoustic"), AudioFx.PRESETS.map { it.key })
        assertEquals(listOf(5f, 4f, 2f, 0f, -2f, 0f, 1f, 2f, 4f, 5f), AudioFx.PRESETS[6].gains)
    }

    @Test
    fun crossfadeCurvesKeepPowerAndSkipShortTracks() {
        for (i in 0..10) {
            val t = i / 10f
            val p = AudioFx.fadeIn(t) * AudioFx.fadeIn(t) + AudioFx.fadeOut(t) * AudioFx.fadeOut(t)
            assertEquals(1f, p, 1e-5f)
        }
        assertTrue(AudioFx.crossfadeFits(180_000, 6_000))
        assertFalse(AudioFx.crossfadeFits(15_000, 6_000))
        assertFalse(AudioFx.crossfadeFits(180_000, 0))
    }

    @Test
    fun loudnessIsRememberedWithoutAFileToo() {
        Loudness.remember("loudTest001", 6.5f)
        assertEquals(6.5f, Loudness.get("loudTest001"))
        Loudness.remember("loudTest001", null)
        assertEquals(6.5f, Loudness.get("loudTest001"))
        Loudness.remember("loudTest002", Float.NaN)
        assertNull(Loudness.get("loudTest002"))
    }
}
