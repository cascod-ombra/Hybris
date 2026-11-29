package com.hybris.app

import com.hybris.app.data.ytmusic.SearchRanking
import com.hybris.app.model.Track
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchRankingTest {
    private fun t(title: String, artist: String = "Salmo") = Track(title, title, artist, 0, "", "")
    private fun titles(q: String, list: List<Track>) = SearchRanking.rank(q, list).map { it.title }

    // Ordine reale restituito da YouTube Music per "s.a.l.m.o" (filtro Brani).
    private val ytm = listOf("EL NIÑO", "Salmo", "YHWH (con Guè)", "CONTA SU DI ME", "Morte in diretta",
        "FUORI CONTROLLO", "S.A.L.M.O.", "Stupido gioco del Rap").map { t(it) }

    @Test
    fun exactTitleGoesFirstAndTheRestKeepsYouTubeOrder() {
        assertEquals(
            listOf("S.A.L.M.O.", "Salmo", "EL NIÑO", "YHWH (con Guè)", "CONTA SU DI ME", "Morte in diretta",
                "FUORI CONTROLLO", "Stupido gioco del Rap"),
            titles("s.a.l.m.o", ytm)
        )
    }

    @Test
    fun plainQueryPrefersTheTitleWrittenThatWay() {
        assertEquals(listOf("Salmo", "S.A.L.M.O."), titles("salmo", ytm).take(2))
    }

    @Test
    fun accentsCaseAndTrailingPunctuationDoNotMatter() {
        val list = listOf(t("Perché no"), t("Altro"), t("PERCHE NO!"))
        assertEquals(listOf("Perché no", "PERCHE NO!", "Altro"), titles("perche no", list))
    }

    @Test
    fun titlePlusArtistCountsAsExact() {
        val list = listOf(t("Lunedì", "Salmo"), t("90MIN", "Salmo"))
        assertEquals("90MIN", titles("90min salmo", list).first())
        assertEquals("90MIN", titles("salmo 90min", list).first())
    }

    @Test
    fun allViewBorrowsTheExactSongWhenItsThreeSongsMissIt() {
        // "Tutto" per "s.a.l.m.o": YouTube dà solo questi 3 brani.
        val three = listOf(t("CABRIOLET"), t("Black Widow"), t("PERDONAMI"))
        val full = ytm
        assertEquals(listOf("S.A.L.M.O.", "Salmo", "CABRIOLET", "Black Widow", "PERDONAMI"),
            SearchRanking.withExactFrom("s.a.l.m.o", three, full).map { it.title })
        // Se uno dei 3 è già quello giusto non si aggiunge niente.
        val withIt = listOf(t("CABRIOLET"), t("S.A.L.M.O."))
        assertEquals(listOf("S.A.L.M.O.", "CABRIOLET"), SearchRanking.withExactFrom("s.a.l.m.o", withIt, full).map { it.title })
        // Già mostrato come risultato principale: non si ripete.
        assertEquals(listOf("Salmo", "CABRIOLET", "Black Widow", "PERDONAMI"),
            SearchRanking.withExactFrom("s.a.l.m.o", three, full, exclude = setOf("S.A.L.M.O.")).map { it.title })
        // Cercato l'artista: niente brani di altri che si intitolano come lui.
        val withStranger = listOf(t("Salmo", "Faruz Feet")) + full
        assertEquals(listOf("S.A.L.M.O.", "CABRIOLET", "Black Widow", "PERDONAMI"),
            SearchRanking.withExactFrom("s.a.l.m.o", three, withStranger.filter { it.artist != "Salmo" || it.title != "Salmo" }, topArtist = "Salmo").map { it.title })
        // Lista completa non disponibile (richiesta fallita): resta com'era.
        assertEquals(three.map { it.title }, SearchRanking.withExactFrom("s.a.l.m.o", three, emptyList()).map { it.title })
    }

    @Test
    fun nothingMatchesOrEmptyQueryLeavesOrderUntouched() {
        assertEquals(ytm.map { it.title }, titles("zzz", ytm))
        assertEquals(ytm.map { it.title }, titles("   ", ytm))
        assertEquals(ytm.map { it.title }, titles("...", ytm))
    }
}
