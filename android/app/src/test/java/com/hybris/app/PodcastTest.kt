package com.hybris.app

import com.hybris.app.data.backup.BPlay
import com.hybris.app.data.extractor.Podcasts
import com.hybris.app.data.extractor.VideoInfo
import com.hybris.app.data.local.StatsDao
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Puntate di podcast fuori da statistiche e Wrapped (come stats.rs / library.rs su Windows). */
class PodcastTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    @Test
    fun theTypeFromThePlayerSaysWhatIsAnEpisode() {
        assertTrue(VideoInfo("MUSIC_VIDEO_TYPE_PODCAST_EPISODE", "Ep.56", "Muschio Selvaggio", 4430).isPodcast)
        assertFalse(VideoInfo("MUSIC_VIDEO_TYPE_ATV", "Brano", "A", 200).isPodcast)
        assertFalse(VideoInfo("MUSIC_VIDEO_TYPE_OMV", "Video", "A", 200).isPodcast)
    }

    @Test
    fun recognisedEpisodesAreRememberedAndAnnouncedOnce() {
        assertFalse(Podcasts.contains("podTest0001"))
        Podcasts.add("podTest0001")
        Podcasts.add("podTest0001")
        assertTrue(Podcasts.contains("podTest0001"))
    }

    @Test
    fun backupsFromWindowsKeepTheFlagBothWays() {
        // Windows scrive "podcast" solo se vero: senza il campo è musica.
        val base = """{"trackId":"a","title":"T","artist":"A","primaryArtist":"A","startedAt":1,"listenedMs":60000,"durationMs":200000,"completed":true,"skipped":false"""
        assertFalse(json.decodeFromString(BPlay.serializer(), "$base}").podcast)
        val ep = json.decodeFromString(BPlay.serializer(), "$base,\"podcast\":true}")
        assertTrue(ep.podcast)
        assertTrue(json.encodeToString(BPlay.serializer(), ep).contains("\"podcast\":true"))
    }

    @Test
    fun longPlaysLimitMatchesWindows() {
        assertEquals(30 * 60_000L, StatsDao.LONG_PLAY_MS)
    }
}
