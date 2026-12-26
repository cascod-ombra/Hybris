package com.hybris.app.data.podcast

import com.hybris.app.data.ytmusic.PodcastItem
import com.hybris.app.ui.Detail
import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastLibraryTest {
    @Test
    fun keepsOnlyPositionsWorthResuming() {
        assertEquals(0L, PodcastLibrary.keepPosition(5_000, 3_600_000))          // appena iniziata
        assertEquals(600_000L, PodcastLibrary.keepPosition(600_000, 3_600_000))  // a metà
        assertEquals(0L, PodcastLibrary.keepPosition(3_590_000, 3_600_000))      // negli ultimi 30 s: finita
        assertEquals(600_000L, PodcastLibrary.keepPosition(600_000, 0))          // durata ignota: si tiene
    }

    @Test
    fun followedShowGetsItsRealName() {
        val shows = listOf(PodcastItem("PLa", "Playlist", "Autore", null), PodcastItem("PLb", "Altro", "Autore", null))
        assertEquals(listOf("Vero nome", "Altro"), PodcastLibrary.withTitle(shows, "PLa", "Vero nome").map { it.title })
        assertEquals(shows, PodcastLibrary.withTitle(shows, "PLa", " "))
        assertEquals(shows, PodcastLibrary.withTitle(shows, "PLx", "Vero nome"))
    }

    @Test
    fun historyDetailSurvivesEncoding() = assertEquals(Detail.History, Detail.decode(Detail.History.encode()))

    @Test
    fun podcastDetailSurvivesEncoding() {
        val d = Detail.Podcast("PLabc", "Titolo", "Autore", "https://x/y.jpg")
        assertEquals(d, Detail.decode(d.encode()))
    }
}
