package com.hybris.app.player

import com.hybris.app.player.LibraryIds.TrackList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryIdsTest {

    @Test
    fun `id dei brani vanno e tornano`() {
        val lists = listOf(TrackList.Favorites, TrackList.Recent, TrackList.Playlist(42))
        for (list in lists) {
            val id = LibraryIds.item(list, "dQw4w9WgXcQ")
            assertEquals(LibraryIds.Item(list, "dQw4w9WgXcQ"), LibraryIds.parseItem(id))
        }
        // Gli id di YouTube possono contenere - e _
        assertEquals("a-b_c", LibraryIds.parseItem(LibraryIds.item(TrackList.Recent, "a-b_c"))?.trackId)
    }

    @Test
    fun `liste riconosciute`() {
        assertEquals(TrackList.Favorites, LibraryIds.parseList("favorites"))
        assertEquals(TrackList.Recent, LibraryIds.parseList("recent"))
        assertEquals(TrackList.Playlist(7), LibraryIds.parseList(LibraryIds.playlist(7)))
    }

    @Test
    fun `id sbagliati o di altro tipo non sono della libreria`() {
        for (bad in listOf("", "root", "playlists", "playlist/", "playlist/abc", "item/", "item/favorites",
            "item/favorites/", "item/nope/x", "item/playlist/x/y", "dQw4w9WgXcQ")) {
            assertNull(bad, LibraryIds.parseItem(bad))
        }
        assertNull(LibraryIds.parseList("playlist/abc"))
        assertNull(LibraryIds.parseList("dQw4w9WgXcQ")) // un id di brano dall'app resta com'è
    }

    @Test
    fun `paginazione`() {
        val all = (1..5).toList()
        assertEquals(listOf(1, 2), LibraryIds.page(all, 0, 2))
        assertEquals(listOf(5), LibraryIds.page(all, 2, 2))
        assertEquals(emptyList<Int>(), LibraryIds.page(all, 3, 2))
        assertEquals(all, LibraryIds.page(all, 0, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), LibraryIds.page(all, Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun `solo app e sistemi dell'auto possono sfogliare`() {
        assertTrue(CarLibrary.canBrowse("com.hybris.app", "com.hybris.app"))
        assertTrue(CarLibrary.canBrowse("com.google.android.projection.gearhead", "com.hybris.app"))
        assertFalse(CarLibrary.canBrowse("com.example.spia", "com.hybris.app"))
    }

    @Test
    fun `ricerca vocale, tutte le parole nel titolo o nell'artista`() {
        assertTrue(CarLibrary.matches("Victory Lap", "SHIVA e Sfera Ebbasta", listOf("victory", "sfera")))
        assertTrue(CarLibrary.matches("Purosangue", "Sfera Ebbasta", listOf("ebbasta")))
        assertFalse(CarLibrary.matches("Purosangue", "Sfera Ebbasta", listOf("geolier")))
        assertFalse(CarLibrary.matches("Victory Lap", "SHIVA", listOf("victory", "geolier")))
    }
}
