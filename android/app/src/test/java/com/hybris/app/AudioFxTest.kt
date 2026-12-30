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

    /** Bassi davvero suonati da un lato: volume del crossfade per guadagno dello shelving. */
    private fun bassPower(vol: Float, db: Float): Double {
        val g = vol * Math.pow(10.0, db / 20.0)
        return g * g
    }

    @Test
    fun bassSwapNeverStacksTwoBasslinesAndKeepsTheBassSteady() {
        for (i in 0..100) {
            val t = i / 100f
            val pin = bassPower(AudioFx.fadeIn(t), AudioFx.bassIn(t))
            val pout = bassPower(AudioFx.fadeOut(t), AudioFx.bassOut(t))
            // Prima del 40 % il basso è solo di chi esce, dopo il 60 % solo di chi entra.
            if (t <= 0.4f) assertTrue("t=$t in=${db(sqrt(pin))}", pin <= 1e-2 * pout + 1e-4)
            if (t >= 0.6f) assertTrue("t=$t out=${db(sqrt(pout))}", pout <= 1e-2 * pin + 1e-4)
            // Nel mezzo si passa il testimone, ma la potenza dei bassi non cala né cresce.
            assertEquals("t=$t", 0.0, 10 * log10(pin + pout), 0.6)
        }
    }

    @Test
    fun bassGoesToTheIncomingTrackWhenTheOutgoingOneStops() {
        assertEquals(AudioFx.SWAP_CUT_DB, AudioFx.bassInAt(0.2f, 0.2f), 0f)
        var last = AudioFx.bassInAt(0.2f, AudioFx.forcedSwap(0.2f, 0f))
        for (i in 1..30) {
            val db = AudioFx.bassInAt(0.2f, AudioFx.forcedSwap(0.2f, i * 0.01f))
            // Come un DJ che gira la manopola dei bassi: passi piccoli in ampiezza.
            val step = Math.pow(10.0, db / 20.0) - Math.pow(10.0, last / 20.0)
            assertTrue("$i: $last -> $db", db >= last && step < 0.25)
            last = db
        }
        assertEquals(AudioFx.bassInAt(0.2f, 1f), last, 1e-4f)
        assertTrue(last > 0f)
        assertEquals(0.7f, AudioFx.forcedSwap(0.7f, 0f), 0f)
        // Il fader parte dalla storia del brano: si accorge subito se si spegne.
        val main = com.hybris.app.player.LevelMeter(48_000, 2)
        val all = sine(220f, 48_000, 12f, 0.5f)
        main.feed(all, all.size)
        assertEquals(0.0, main.dropDb, 1.0)
        val fader = com.hybris.app.player.LevelMeter(48_000, 2)
        fader.seed(main.meanPower, main.count)
        val low = sine(220f, 48_000, 1f, 0.05f)
        fader.feed(low, low.size)
        assertTrue("${fader.dropDb}", fader.dropDb > AudioFx.GONE_DB)
    }

    @Test
    fun shelfCutsTheBassAndLeavesTheVoice() {
        val c = AudioFx.Chain(48_000, 2)
        c.configure(AudioFx.Settings(normalize = false), null)
        c.setBass(-24f)
        val low = sine(50f, 48_000, 1f, 0.5f).also { c.process(it) }
        val c2 = AudioFx.Chain(48_000, 2)
        c2.configure(AudioFx.Settings(normalize = false), null)
        c2.setBass(-24f)
        val mid = sine(2_000f, 48_000, 1f, 0.5f).also { c2.process(it) }
        val ref = 0.5 / sqrt(2.0)
        assertTrue("50 Hz ${db(rmsTail(low) / ref)}", db(rmsTail(low) / ref) < -20)
        assertEquals(0.0, db(rmsTail(mid) / ref), 0.5)
        c.setBass(0f)
        assertTrue(c.idle)
    }

    @Test
    fun meterFindsAFadingOrSilentEnding() {
        val rate = 48_000
        val m = com.hybris.app.player.LevelMeter(rate, 2)
        fun feed(amp: Float, secs: Float) {
            val b = sine(220f, rate, secs, amp)
            var i = 0
            while (i < b.size) { // a pezzi da 10 ms, come i buffer veri
                val n = minOf(960, b.size - i)
                m.feed(b.copyOfRange(i, i + n), n)
                i += n
            }
        }
        feed(0.5f, 30f)
        assertEquals(0L, m.quietMs)
        feed(0.3f, 2f) // un passaggio più piano (-4 dB): non è il finale
        assertEquals(0L, m.quietMs)
        feed(0.04f, 2f) // la coda sfuma (-22 dB)
        assertTrue("quiet ${m.quietMs}", m.quietMs in 1_000L..2_000L)
        assertEquals(0L, m.silentMs)
        feed(0.0005f, 1.5f) // poi tace (-72 dBFS)
        assertTrue("silent ${m.silentMs}", m.silentMs in 500L..1_200L)
        feed(0.5f, 0.5f) // e torna il suono: si riparte da zero
        assertEquals(0L, m.silentMs)
        assertEquals(0L, m.quietMs)
    }

    @Test
    fun leadingSilenceOfTheIncomingTrackIsSkipped() {
        val p = com.hybris.app.player.AudioFxProcessor()
        p.setSettings(AudioFx.Settings(normalize = false))
        val fmt = androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 2, androidx.media3.common.C.ENCODING_PCM_FLOAT)
        p.configure(fmt)
        p.armLeadTrim()
        p.flush()
        // 0,5 s di silenzio e poi il suono: esce solo il suono.
        val silence = FloatArray(48_000) // 0,5 s stereo
        val tone = sine(440f, 48_000, 0.1f, 0.5f)
        val all = silence + tone
        val bb = java.nio.ByteBuffer.allocateDirect(all.size * 4).order(java.nio.ByteOrder.nativeOrder())
        all.forEach { bb.putFloat(it) }
        bb.flip()
        p.queueInput(bb)
        val out = p.output
        // Il tono parte da sin(0) = 0: quel primo frame è silenzio anche lui.
        assertTrue("${out.remaining()}", out.remaining() in (tone.size - 2) * 4..tone.size * 4)
        // Al flush successivo senza richiesta, il silenzio resta (un brano normale non si tocca).
        p.flush()
        val bb2 = java.nio.ByteBuffer.allocateDirect(silence.size * 4).order(java.nio.ByteOrder.nativeOrder())
        silence.forEach { bb2.putFloat(it) }
        bb2.flip()
        p.queueInput(bb2)
        assertEquals(silence.size * 4, p.output.remaining())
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

    @Test
    fun incomingTrackRisesQuicklyWhenTheOutgoingOneIsGone() {
        assertEquals(0.2f, AudioFx.forcedRise(0.2f, 0f), 0f)
        assertEquals(0.5f, AudioFx.forcedRise(0.2f, 0.25f), 1e-6f)
        assertEquals(1f, AudioFx.forcedRise(0.2f, AudioFx.FADE_RISE_S), 0f)
        assertEquals(0.9f, AudioFx.forcedRise(0.9f, 0.1f), 0f)
        assertEquals(1f, AudioFx.fadeIn(AudioFx.forcedRise(0.1f, 1f)), 1e-6f)
    }

    @Test
    fun resumeLeadLearnsFromTheMeasuredOffset() {
        // Fader risultato davanti di 100 ms: si era partiti troppo presto, l'anticipo cala.
        assertEquals(20L, AudioFx.learnResumeLead(120, 100))
        // Dietro di 70 ms: l'anticipo cresce.
        assertEquals(150L, AudioFx.learnResumeLead(80, -70))
        // Sempre tra 0 e 1,5 s.
        assertEquals(0L, AudioFx.learnResumeLead(50, 400))
        assertEquals(1_500L, AudioFx.learnResumeLead(1_400, -900))
    }
}
