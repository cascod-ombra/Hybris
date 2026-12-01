package com.hybris.app

import com.hybris.app.data.ytmusic.ArtistItem
import com.hybris.app.data.ytmusic.SongLinks
import org.junit.Assert.assertEquals
import org.junit.Test

class SongLinksTest {
    private fun a(id: String, name: String) = ArtistItem(id, name, "", null)

    @Test
    fun videoArtistsTakeTheSongChannels() {
        // Video di STRESSATA: YouTube collega "Mia" a un altro canale; il brano a quello giusto.
        val video = listOf(a("UCymZ", "Artthur Lima"), a("UCKwH", "Pucho"), a("UCuis", "Mia"))
        val song = listOf(a("UCKwH", "Pucho"), a("UCEZf", "Mia"), a("UCymZ", "Artthur Lima"))
        assertEquals(listOf("UCKwH", "UCEZf", "UCymZ"), SongLinks.preferSong(video, song).map { it.id })
    }

    @Test
    fun extraVideoArtistsStayAndNoSongKeepsTheVideo() {
        val video = listOf(a("V1", "Pucho"), a("V2", "Ospite"))
        assertEquals(listOf("S1", "V2"), SongLinks.preferSong(video, listOf(a("S1", "PUCHO"))).map { it.id })
        assertEquals(video, SongLinks.preferSong(video, emptyList()))
        assertEquals(emptyList<ArtistItem>(), SongLinks.preferSong(emptyList(), emptyList()))
    }
}
