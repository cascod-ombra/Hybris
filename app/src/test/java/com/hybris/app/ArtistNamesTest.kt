package com.hybris.app

import com.hybris.app.ui.components.ArtistNames
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistNamesTest {
    private fun names(text: String, known: List<Pair<String, String>> = emptyList()) =
        ArtistNames.parts(text, known).map { it.name to it.id }

    @Test fun singleArtistIsOneName() {
        val p = ArtistNames.parts("Sfera Ebbasta")
        assertEquals(1, p.size)
        assertEquals(0 to 13, p[0].start to p[0].end)
    }

    @Test fun usualSeparatorsSplitNames() {
        assertEquals(listOf("Pyrex" to null, "Sfera Ebbasta" to null), names("Pyrex e Sfera Ebbasta"))
        assertEquals(listOf("Geolier", "Sfera Ebbasta", "Shiva"), names("Geolier, Sfera Ebbasta & Shiva").map { it.first })
        assertEquals(listOf("Anna", "Niky Savage"), names("Anna feat. Niky Savage").map { it.first })
        assertEquals(listOf("Marracash", "Guè"), names("Marracash x Guè").map { it.first })
    }

    @Test fun knownNamesKeepTheirChannelAndStayWhole() {
        assertEquals(listOf("Simon & Garfunkel" to "UC1"), names("Simon & Garfunkel", listOf("UC1" to "Simon & Garfunkel")))
        assertEquals(
            listOf("Feid" to null, "Sfera Ebbasta" to "UCs"),
            names("Feid e Sfera Ebbasta", listOf("UCs" to "Sfera Ebbasta"))
        )
        // Lettere maiuscole/minuscole diverse: si riconosce lo stesso e si mostra com'è scritto.
        assertEquals(listOf("SFERA EBBASTA" to "UCs"), names("SFERA EBBASTA", listOf("UCs" to "Sfera Ebbasta")))
    }

    @Test fun knownNameMustBeAWholeWord() {
        assertEquals(listOf("Lazzaro" to null), names("Lazzaro", listOf("x" to "Lazza")))
    }

    @Test fun positionsPointAtTheNames() {
        val text = "Pyrex e Sfera Ebbasta"
        ArtistNames.parts(text).forEach { assertEquals(it.name, text.substring(it.start, it.end)) }
    }

    @Test fun emptyTextHasNoNames() {
        assertEquals(emptyList<Pair<String, String?>>(), names(""))
        assertEquals(emptyList<Pair<String, String?>>(), names(" , & "))
    }
}
