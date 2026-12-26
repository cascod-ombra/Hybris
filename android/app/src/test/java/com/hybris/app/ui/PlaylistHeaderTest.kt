package com.hybris.app.ui

import com.hybris.app.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistHeaderTest {
    private fun track(seconds: Long, path: String? = null) =
        Track("id", "Titolo", "Artista", seconds, "", "", localFilePath = path)

    @Test fun emptyPlaylistHasOnlyCount() {
        assertEquals(PlaylistHeaderInfo("0 brani", null, null, null), playlistHeaderInfo(emptyList(), "local"))
    }

    @Test fun unknownDurationsAndBlankPathsDoNotAddLines() {
        val tracks = listOf(track(0), track(-10, " "))
        assertEquals(PlaylistHeaderInfo("2 brani", null, null, "Da YouTube"), playlistHeaderInfo(tracks, "youtube"))
    }

    @Test fun sumsBeforeConvertingToMinutes() {
        val tracks = listOf(track(3599, "a"), track(121, "b"))
        assertEquals(PlaylistHeaderInfo("2 brani", "1 h 2 min", "2 scaricati", "Da Spotify"), playlistHeaderInfo(tracks, "spotify"))
    }

    @Test fun countsKnownSecondsOnceAndMarksPartialTotals() {
        val tracks = listOf(track(3600), track(0), track(30), track(30))
        assertEquals("circa 1 h 1 min", playlistHeaderInfo(tracks, "").duration)
        assertEquals("circa 0 h 1 min", playlistHeaderInfo(listOf(track(-5), track(60)), "").duration)
    }

    @Test fun shortTracksAndSingularLabels() {
        val info = playlistHeaderInfo(listOf(track(59, "a")), "other")
        assertEquals("1 brano", info.count)
        assertEquals("59 s", info.duration)
        assertEquals("circa 59 s", playlistHeaderInfo(listOf(track(0), track(59)), "").duration)
        assertEquals("1 scaricato", info.downloaded)
        assertNull(info.source)
    }
}
