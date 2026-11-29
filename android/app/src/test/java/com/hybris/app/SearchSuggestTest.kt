package com.hybris.app

import com.hybris.app.data.search.LocalSuggestion
import com.hybris.app.data.search.RecentKind
import com.hybris.app.data.search.RecentSearch
import com.hybris.app.data.search.SearchSuggest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestTest {
    private fun r(kind: RecentKind, id: String, title: String) = RecentSearch(kind, id, title, "")
    private fun l(kind: RecentKind, title: String, artist: String, plays: Int) =
        LocalSuggestion(kind, title, title, "", null, artist, plays)

    @Test
    fun recentsAreNewestFirstWithoutDuplicates() {
        var list = emptyList<RecentSearch>()
        list = SearchSuggest.addRecent(list, r(RecentKind.QUERY, "taylor swift", "taylor swift"))
        list = SearchSuggest.addRecent(list, r(RecentKind.ALBUM, "MPREb_1", "Guts"))
        // L'artista aperto dopo aver cercato il suo nome prende il posto del testo.
        list = SearchSuggest.addRecent(list, r(RecentKind.ARTIST, "UC1", "Taylor Swift"))
        assertEquals(listOf("UC1", "MPREb_1"), list.map { it.id })
        // Riaprire una voce la riporta in cima, una volta sola.
        list = SearchSuggest.addRecent(list, r(RecentKind.ALBUM, "MPREb_1", "Guts"))
        assertEquals(listOf("MPREb_1", "UC1"), list.map { it.id })
        val many = (1..30).fold(emptyList<RecentSearch>()) { acc, i -> SearchSuggest.addRecent(acc, r(RecentKind.QUERY, "q$i", "q$i")) }
        assertEquals(SearchSuggest.MAX_RECENT, many.size)
        assertEquals("q30", many.first().id)
    }

    @Test
    fun matchesWordStarts() {
        assertTrue(SearchSuggest.matches("tay sw", "Taylor Swift"))
        assertTrue(SearchSuggest.matches("pingu", "Pinguini Tattici Nucleari"))
        assertTrue(SearchSuggest.matches("gue", "Guè"))
        assertFalse(SearchSuggest.matches("aylor", "Taylor Swift"))
        assertFalse(SearchSuggest.matches("", "Taylor Swift"))
    }

    @Test
    fun localSuggestionsFollowMyPlays() {
        val c = listOf(
            l(RecentKind.SONG, "Ringo Starr", "Pinguini Tattici Nucleari", 4),
            l(RecentKind.ARTIST, "Pinguini Tattici Nucleari", "", 30),
            l(RecentKind.SONG, "Pastello Bianco", "Pinguini Tattici Nucleari", 9),
            l(RecentKind.ARTIST, "Taylor Swift", "", 50)
        )
        // "pi": l'artista ascoltato di più che inizia così, poi i suoi brani per ascolti.
        assertEquals(listOf("Pinguini Tattici Nucleari", "Pastello Bianco", "Ringo Starr"), SearchSuggest.local("pi", c).map { it.title })
        assertEquals(listOf("Ringo Starr"), SearchSuggest.local("ringo", c).map { it.title })
        assertEquals(emptyList<String>(), SearchSuggest.local("  ", c).map { it.title })
    }

    @Test
    fun remoteTextsPutMyArtistsFirst() {
        val texts = listOf("tayc", "taylor swift", "tayna", "taylor swift patient zero")
        assertEquals(
            listOf("taylor swift", "taylor swift patient zero", "tayna", "tayc"),
            SearchSuggest.personalize(texts, listOf("Taylor Swift", "Tayna"))
        )
        // Con nessun artista in comune resta l'ordine di YouTube Music.
        assertEquals(texts, SearchSuggest.personalize(texts, listOf("Kid Yugi")))
        // Classifica personale: Tayna prima di Taylor Swift se la ascolto di più.
        assertEquals("tayna", SearchSuggest.personalize(texts, listOf("Tayna", "Taylor Swift")).first())
    }
}
