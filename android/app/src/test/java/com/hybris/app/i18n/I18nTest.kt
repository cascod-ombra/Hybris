package com.hybris.app.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class I18nTest {
    @After
    fun reset() = I18n.useForTest("it", emptyMap())

    @Test
    fun italianIsTheKeyWithArguments() {
        I18n.useForTest("it", emptyMap())
        assertEquals("Riproduci", tr("Riproduci"))
        assertEquals("3 brani di 10", tr("{0} brani di {1}", 3, 10))
        // Segnaposto senza argomento e parentesi qualsiasi restano come sono.
        assertEquals("{1} e {x} {", tr("{1} e {x} {", "a"))
    }

    @Test
    fun translationCanMoveArguments() {
        I18n.useForTest("en", mapOf("Brani di {0}: {1}" to "{1} tracks by {0}", "Vuoto" to "Empty"))
        assertEquals("7 tracks by Mina", tr("Brani di {0}: {1}", "Mina", 7))
        assertEquals("Empty", tr("Vuoto"))
        // Testo che manca nel catalogo: resta l'italiano.
        assertEquals("Non tradotto", tr("Non tradotto"))
    }

    @Test
    fun parseDropsEmptyTranslations() {
        val m = I18n.parse("""{"Ciao": "Hello", "Da fare": ""}""")
        assertEquals("Hello", m["Ciao"])
        assertFalse(m.containsKey("Da fare"))
    }

    @Test
    fun unsupportedSystemLanguageFallsBackToEnglish() {
        assertEquals("fr", I18n.resolve("fr"))
        assertEquals("it", I18n.resolve("it"))
        assertEquals("en", I18n.resolve("de"))
        assertEquals("en", I18n.resolve(""))
    }

    /** I cataloghi condivisi con il PC: JSON valido e gli stessi segnaposto dell'italiano. */
    @Test
    fun catalogsKeepPlaceholders() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "i18n") }.first { File(it, "en.json").isFile }
        val ph = Regex("""\{[^{}]*\}""")
        for (lang in listOf("en", "fr", "es")) {
            val cat = I18n.parse(File(dir, "$lang.json").readText())
            for ((k, v) in cat) {
                assertEquals("$lang: «$k» → «$v»", ph.findAll(k).map { it.value }.toSortedSet(), ph.findAll(v).map { it.value }.toSortedSet())
            }
        }
    }
}
