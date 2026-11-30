package com.hybris.app

import com.hybris.app.data.local.TopArtistRow
import com.hybris.app.data.local.TopTrackRow
import com.hybris.app.data.stats.StatsPeriod
import com.hybris.app.data.stats.StatsRange
import com.hybris.app.data.stats.StatsSummary
import com.hybris.app.ui.wrappedImageData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WrappedImageDataTest {
    private val range = StatsRange(StatsPeriod.YEAR, 0, 0L, 1L, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1), "2026")

    private fun summary(plays: Int, artists: List<TopArtistRow> = emptyList(), tracks: List<TopTrackRow> = emptyList()) =
        StatsSummary(range, minutes = if (plays == 0) 0 else 4321, plays = plays, distinctTracks = 3, distinctArtists = 2, newArtists = 0,
            topTracks = tracks, topArtists = artists, byHour = emptyList(), byDay = emptyList(), bestStreakDays = 0, previousMinutes = null)

    private fun artist(i: Int, name: String = "Artista $i", thumb: String = "https://x/$i") = TopArtistRow(name, thumb, 10, 3, 600_000L)
    private fun track(i: Int, title: String = "Brano $i", thumb: String = "") = TopTrackRow("id$i", title, "Autore $i", thumb, 5, 300_000L)

    @Test
    fun emptyWrappedBecomesInvitation() {
        val d = wrappedImageData(summary(0))
        assertTrue(d.empty)
        assertTrue(d.artistRows.isEmpty() && d.trackRows.isEmpty())
        assertEquals("2026", d.period)
    }

    @Test
    fun fullWrappedKeepsMainNumbersAndLimitsRowsToFive() {
        val d = wrappedImageData(summary(40, (1..8).map { artist(it) }, (1..8).map { track(it) }))
        assertFalse(d.empty)
        assertEquals("Wrapped 2026", d.title)
        assertEquals("72 h 1 min", d.minutes)
        assertEquals(5, d.artistRows.size)
        assertEquals(5, d.trackRows.size)
        assertEquals("Artista 1", d.artistRows[0].title)
        assertEquals("10 min", d.artistRows[0].subtitle)
        assertEquals("Autore 1", d.trackRows[0].subtitle)
    }

    @Test
    fun missingCoversAreNullNotEmptyStrings() {
        val d = wrappedImageData(summary(3, listOf(artist(1, thumb = "")), listOf(track(1, thumb = "  "))))
        assertEquals(listOf<String?>(null, null), d.coverUrls)
    }

    @Test
    fun fewDataHasNoEmptyLists() {
        val d = wrappedImageData(summary(1))
        assertFalse(d.empty)
        assertTrue(d.coverUrls.isEmpty())
        assertNull(d.artistRows.firstOrNull())
    }

    @Test
    fun longNamesAreKeptWholeForTheRendererToShorten() {
        val long = "Un nome lunghissimo ".repeat(20).trim()
        val d = wrappedImageData(summary(5, listOf(artist(1, long)), listOf(track(1, long))))
        assertEquals(long, d.artistRows[0].title)
        assertEquals(long, d.trackRows[0].title)
    }
}
