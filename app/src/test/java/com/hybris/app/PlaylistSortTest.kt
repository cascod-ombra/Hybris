package com.hybris.app

import com.hybris.app.data.playlist.PlaylistSort
import com.hybris.app.data.playlist.PlaylistSortKey
import com.hybris.app.data.playlist.PlaylistSortState
import com.hybris.app.data.playlist.TrackExtra
import com.hybris.app.data.ytmusic.SearchAll
import com.hybris.app.data.ytmusic.SearchDurations
import com.hybris.app.data.ytmusic.TopResult
import com.hybris.app.data.ytmusic.YouTubeMusicClient
import com.hybris.app.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistSortTest {
    private fun t(id: String, title: String, artist: String, dur: Long = 0) = Track(id, title, artist, dur, "", "")

    // Ordine di aggiunta: a, b, c, d, e.
    private val list = listOf(
        t("a", "Santeria", "Marracash"),
        t("b", "àncora", "Guè"),
        t("c", "Zitto", "Anna"),
        t("d", "Bello", "Marracash"),
        t("e", "video senza album", "Utente")
    )
    private val extras = mapOf(
        "a" to TrackExtra("Santeria", 2016),
        "b" to TrackExtra("Gelida", 2018),
        "c" to TrackExtra("Nuovo", 2024),
        "d" to TrackExtra("Persona", 2019),
        "e" to TrackExtra(null, null)
    )
    private val tags = mapOf("a" to setOf("rap", "corsa"), "c" to setOf("chill"))

    private fun ids(key: PlaylistSortKey, desc: Boolean = false) =
        PlaylistSort.sort(list, PlaylistSortState(key, desc), extras, tags).joinToString("") { it.id }

    @Test fun addedKeepsOrderAndReverses() {
        assertEquals("abcde", ids(PlaylistSortKey.ADDED))
        assertEquals("edcba", ids(PlaylistSortKey.ADDED, true))
    }

    @Test fun titleIgnoresCaseAndAccents() {
        // "àncora" prima di "Bello": niente maiuscole/accenti che spostano in fondo.
        assertEquals("bdaec", ids(PlaylistSortKey.TITLE))
    }

    @Test fun artistGroupsThenAlbum() {
        // Marracash: Persona (d) prima di Santeria (a), raggruppati.
        assertEquals("cbdae", ids(PlaylistSortKey.ARTIST))
    }

    @Test fun albumUnknownAlwaysLast() {
        assertEquals("bcdae", ids(PlaylistSortKey.ALBUM))
        assertEquals("adcbe", ids(PlaylistSortKey.ALBUM, true))
    }

    @Test fun releaseNewestFirstOnFirstTapAndUnknownLast() {
        val s = PlaylistSortState().tap(PlaylistSortKey.RELEASE)
        assertEquals(true, s.descending)
        assertEquals("cdbae", PlaylistSort.sort(list, s, extras, tags).joinToString("") { it.id })
        assertEquals("abdce", PlaylistSort.sort(list, s.tap(PlaylistSortKey.RELEASE), extras, tags).joinToString("") { it.id })
    }

    @Test fun tagByFirstTagUntaggedLastInAddedOrder() {
        // a ha "corsa" (prima di "rap"), c ha "chill": chill < corsa.
        assertEquals("cabde", ids(PlaylistSortKey.TAG))
    }

    @Test fun missingMetaStillSortsWithoutCrash() {
        assertEquals("cbade", PlaylistSort.sort(list, PlaylistSortState(PlaylistSortKey.ALBUM), emptyMap(), emptyMap()).joinToString("") { it.id })
        assertEquals(emptyList<Track>(), PlaylistSort.sort(emptyList(), PlaylistSortState(PlaylistSortKey.TITLE), extras, tags))
    }

    @Test fun sortStoreRoundTripAndBadValues() {
        val store = com.hybris.app.data.playlist.PlaylistSortStore
        PlaylistSortKey.entries.forEach { k ->
            listOf(true, false).forEach { d ->
                val s = PlaylistSortState(k, d)
                assertEquals(s, store.decode(store.encode(s)))
            }
        }
        assertEquals(PlaylistSortState(), store.decode(null))
        assertEquals(PlaylistSortState(), store.decode(""))
        assertEquals(PlaylistSortState(), store.decode("POPOLARITA:true"))
        assertEquals(PlaylistSortState(PlaylistSortKey.TITLE, false), store.decode("TITLE"))
    }

    @Test fun groupLabels() {
        assertEquals("A", PlaylistSort.groupLabel(list[1], PlaylistSortKey.TITLE, extras, tags))
        assertEquals("Senza album", PlaylistSort.groupLabel(list[4], PlaylistSortKey.ALBUM, extras, tags))
        assertEquals("#corsa", PlaylistSort.groupLabel(list[0], PlaylistSortKey.TAG, extras, tags))
        assertEquals("#", PlaylistSort.groupLabel(t("x", "99 Problems", "Jay-Z"), PlaylistSortKey.TITLE, extras, tags))
        assertNull(PlaylistSort.groupLabel(list[0], PlaylistSortKey.ADDED, extras, tags))
    }

    @Test fun filterMatchesTitleArtistAlbumWithoutAccents() {
        assertEquals(listOf("b"), PlaylistSort.filter(list, "gue", extras).map { it.id })
        assertEquals(listOf("b"), PlaylistSort.filter(list, "GELIDA", extras).map { it.id })
        assertEquals(listOf("a", "d"), PlaylistSort.filter(list, " marracash ", extras).map { it.id })
        assertEquals(listOf("d"), PlaylistSort.filter(list, "marra persona", extras).map { it.id })
        assertEquals(list, PlaylistSort.filter(list, "   ", extras))
        assertEquals(emptyList<Track>(), PlaylistSort.filter(list, "nessuno", extras))
    }

    @Test fun searchDurationsFilledFromSongsList() {
        val all = SearchAll(
            top = TopResult.Song(t("a", "Santeria", "Marracash")),
            songs = listOf(t("a", "Santeria", "Marracash"), t("b", "x", "y", 200), t("z", "solo qui", "y")),
            artists = emptyList(), albums = emptyList(), playlists = emptyList()
        )
        val songs = listOf(t("a", "Santeria", "Marracash", 94), t("b", "x", "y", 999))
        val out = SearchDurations.fill(all, songs)
        assertEquals(94L, (out.top as TopResult.Song).track.durationSec)
        assertEquals(listOf(94L, 200L, 0L), out.songs.map { it.durationSec })
        assertEquals(all, SearchDurations.fill(all, emptyList()))
    }

    @Test fun bylineMetaReadsAlbumAndYear() {
        val m = YouTubeMusicClient.bylineMeta(
            listOf("Marracash" to "MUSIC_PAGE_TYPE_ARTIST", " e " to null, "Guè" to "MUSIC_PAGE_TYPE_ARTIST",
                " • " to null, "Santeria" to "MUSIC_PAGE_TYPE_ALBUM", " • " to null, "2016" to null), 94
        )
        assertEquals("Santeria", m.album)
        assertEquals(2016, m.year)
        assertEquals(94L, m.durationSec)
        // Video: visualizzazioni e mi piace, niente album né anno.
        val v = YouTubeMusicClient.bylineMeta(
            listOf("Canale" to "MUSIC_PAGE_TYPE_USER_CHANNEL", " • " to null, "1,2 Mln di visualizzazioni" to null,
                " • " to null, "5000" to null), 0
        )
        assertNull(v.album)
        assertNull(v.year)
    }
}
