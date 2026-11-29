package com.hybris.app.ui.components

import com.hybris.app.data.lyrics.LrcLine
import com.hybris.app.data.lyrics.LyricsResult
import com.hybris.app.ui.LyricsUi
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsPreviewTest {
    private val synced = LyricsUi.Ready(
        LyricsResult.Synced(listOf(LrcLine(0, "uno"), LrcLine(1000, ""), LrcLine(2000, "due"), LrcLine(3000, "tre"), LrcLine(4000, "quattro"), LrcLine(5000, "cinque")))
    )

    @Test
    fun startsFromTheCurrentLineAndSkipsBlanks() {
        assertEquals(listOf("uno", "due", "tre", "quattro"), lyricsPreview(synced, 500))
        assertEquals(listOf("due", "tre", "quattro", "cinque"), lyricsPreview(synced, 2500))
        assertEquals(listOf("cinque"), lyricsPreview(synced, 99_000))
    }

    @Test
    fun beforeTheFirstLineShowsTheStart() {
        assertEquals("uno", lyricsPreview(synced, -100).first())
    }

    @Test
    fun offsetMovesTheCurrentLine() {
        val shifted = LyricsUi.Ready((synced.result as LyricsResult.Synced).copy(offsetMs = 2000))
        assertEquals("due", lyricsPreview(shifted, 500).first())
    }

    @Test
    fun plainAndMissing() {
        assertEquals(listOf("a", "b"), lyricsPreview(LyricsUi.Ready(LyricsResult.Plain("\n a \n\n b\n")), 0))
        assertEquals(emptyList<String>(), lyricsPreview(LyricsUi.Ready(LyricsResult.NotFound), 0))
        assertEquals(emptyList<String>(), lyricsPreview(LyricsUi.Loading, 0))
        assertEquals(emptyList<String>(), lyricsPreview(LyricsUi.Ready(LyricsResult.Synced(emptyList())), 0))
    }
}
