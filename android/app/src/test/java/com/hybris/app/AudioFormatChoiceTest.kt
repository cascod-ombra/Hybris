package com.hybris.app

import com.hybris.app.data.extractor.YouTubeAudioExtractor
import com.hybris.app.data.innertube.InnerTubeAudioFormat
import com.hybris.app.model.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFormatChoiceTest {
    private fun f(itag: Int, opus: Boolean, avgKbps: Int, original: Boolean = true, drc: Boolean = false) = InnerTubeAudioFormat(
        itag, "https://rr1.googlevideo.com/videoplayback?itag=$itag",
        if (opus) "audio/webm; codecs=\"opus\"" else "audio/mp4; codecs=\"mp4a.40.2\"",
        avgKbps * 1000 + 5000, avgKbps * 1000, 1000, original, drc
    )

    // Come li dà YouTube: Opus 249/250/251 e AAC 139/140.
    private val usual = listOf(f(249, true, 52), f(250, true, 68), f(251, true, 141), f(139, false, 48), f(140, false, 129))

    private fun pick(formats: List<InnerTubeAudioFormat>, q: AudioQuality) = YouTubeAudioExtractor.pickBest(formats, q)?.itag

    @Test fun highIsTheTopOpus() {
        assertEquals(251, pick(usual, AudioQuality.HIGH))
        // Anche quando l'Opus alto è più basso dell'AAC.
        assertEquals(251, pick(listOf(f(251, true, 120), f(140, false, 129)), AudioQuality.HIGH))
    }

    @Test fun dataSaverIsOpusNear70() {
        assertEquals(250, pick(usual, AudioQuality.DATA_SAVER))
        // Senza il 250: il 249 (52) è più vicino a 70 del 251.
        assertEquals(249, pick(usual.filterNot { it.itag == 250 }, AudioQuality.DATA_SAVER))
    }

    @Test fun aacOnlyWithoutOpus() {
        val aac = listOf(f(139, false, 48), f(140, false, 129), f(141, false, 255))
        assertEquals(141, pick(aac, AudioQuality.HIGH))
        assertEquals(139, pick(aac, AudioQuality.DATA_SAVER))
    }

    @Test fun originalTrackAndNoDrc() {
        val dubbed = listOf(f(251, true, 141, original = false), f(140, false, 129))
        assertEquals(140, pick(dubbed, AudioQuality.HIGH))
        val drc = listOf(f(251, true, 150, drc = true), f(251, true, 141), f(250, true, 68))
        assertEquals(141, YouTubeAudioExtractor.pickBest(drc, AudioQuality.HIGH)?.kbps)
    }

    @Test fun oldBalancedBecomesHigh() {
        assertEquals(AudioQuality.HIGH, AudioQuality.parse("BALANCED"))
        assertEquals(AudioQuality.DATA_SAVER, AudioQuality.parse("DATA_SAVER"))
        assertNull(AudioQuality.parse("XYZ"))
        assertNull(AudioQuality.parse(null))
    }

    @Test fun nothingToPick() {
        assertNull(pick(emptyList(), AudioQuality.HIGH))
    }
}
