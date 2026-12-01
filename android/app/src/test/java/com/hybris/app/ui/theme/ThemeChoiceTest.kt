package com.hybris.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeChoiceTest {
    @Test
    fun savedKeysMapToTheirTheme() {
        assertEquals(HybrisThemeChoice.VERDE, HybrisThemeChoice.fromKey("verde"))
        assertEquals(HybrisThemeChoice.ORO, HybrisThemeChoice.fromKey("oro"))
        assertEquals(HybrisThemeChoice.INDIGO, HybrisThemeChoice.fromKey("indigo"))
        assertEquals(HybrisThemeChoice.EMERALD, HybrisThemeChoice.fromKey(null))
        assertEquals(HybrisThemeChoice.EMERALD, HybrisThemeChoice.fromKey("rosa"))
        assertEquals(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.fromKey("adattivo"))
    }

    @Test
    fun adattivoOnlyForNewInstalls() {
        assertEquals(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.defaultFor(newInstall = true))
        assertEquals(HybrisThemeChoice.EMERALD, HybrisThemeChoice.defaultFor(newInstall = false))
    }

    @Test
    fun historicPalettesAreBack() {
        assertEquals(Color(0xFF1DB954), paletteOf(HybrisThemeChoice.VERDE).accent)
        assertEquals(listOf(Color(0xFF7B2FF7), Color(0xFFF107A3)), paletteOf(HybrisThemeChoice.VERDE).cta)
        assertEquals(Color(0xFFD8B25A), paletteOf(HybrisThemeChoice.ORO).accent)
    }

    @Test
    fun backgroundIsNearBlackAndSurfacesStayAboveIt() {
        HybrisThemeChoice.entries.forEach { c ->
            val p = paletteOf(c)
            assertTrue("$c background", p.background.luminanceApprox() < 0.03f)
            assertTrue("$c surfaces", p.background.luminanceApprox() < p.darkSurface.luminanceApprox())
            assertTrue("$c surfaces", p.darkSurface.luminanceApprox() < p.cardSurface.luminanceApprox())
            assertTrue("$c surfaces", p.cardSurface.luminanceApprox() < p.elevatedSurface.luminanceApprox())
        }
    }

    private fun Color.luminanceApprox() = (red + green + blue) / 3f

    @Test
    fun oroAndVerdeIconsAreGoneFromThePickers() {
        assertTrue(HybrisThemeChoice.ORO !in HybrisThemeChoice.appChoices)
        assertTrue(HybrisThemeChoice.VERDE in HybrisThemeChoice.appChoices)
        assertTrue(HybrisThemeChoice.ADATTIVO in HybrisThemeChoice.appChoices)
        assertEquals(
            listOf(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.EMERALD, HybrisThemeChoice.INDIGO, HybrisThemeChoice.CYAN, HybrisThemeChoice.AMBER),
            HybrisThemeChoice.iconChoices
        )
        assertEquals("Cromatica", HybrisThemeChoice.ADATTIVO.iconLabel)
        assertEquals("Adattivo", HybrisThemeChoice.ADATTIVO.label)
    }

    @Test
    fun supporterColoursAreAppOnlyAndNeedTheLicence() {
        val premium = listOf(HybrisThemeChoice.CORALLO, HybrisThemeChoice.LAVANDA, HybrisThemeChoice.CREMISI)
        assertEquals(premium, HybrisThemeChoice.entries.filter { it.premium })
        assertEquals(listOf("corallo", "lavanda", "cremisi"), premium.map { it.key })
        assertEquals(listOf(Color(0xFFFF7A59), Color(0xFFA78BFA), Color(0xFFEE2A4A)), premium.map { it.base })
        assertTrue(premium.all { it.onBase == Color.Black })
        // Nella scelta dell'app, dopo i colori liberi; mai tra le icone.
        val app = HybrisThemeChoice.appChoices
        assertEquals(premium, app.takeLast(3))
        assertTrue(app.dropLast(3).none { it.premium })
        assertTrue(HybrisThemeChoice.iconChoices.none { it.premium })
        // Palette derivata come gli altri colori singoli.
        premium.forEach { assertEquals(it.base, paletteOf(it).accent) }
        // Senza licenza si vede Adattivo, la scelta salvata resta quella.
        assertEquals(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.effective(HybrisThemeChoice.CORALLO, premiumUnlocked = false))
        assertEquals(HybrisThemeChoice.CORALLO, HybrisThemeChoice.effective(HybrisThemeChoice.CORALLO, premiumUnlocked = true))
        assertEquals(HybrisThemeChoice.INDIGO, HybrisThemeChoice.effective(HybrisThemeChoice.INDIGO, premiumUnlocked = false))
        assertEquals(HybrisThemeChoice.LAVANDA, HybrisThemeChoice.fromKey("lavanda"))
        HybrisThemeState.choice = HybrisThemeChoice.CREMISI
        HybrisThemeState.premiumUnlocked = false
        assertEquals(HybrisThemeChoice.ADATTIVO, HybrisThemeState.effective)
        HybrisThemeState.premiumUnlocked = true
        assertEquals(HybrisThemeChoice.CREMISI, HybrisThemeState.effective)
        assertEquals(HybrisThemeChoice.CREMISI, HybrisThemeState.choice)
        HybrisThemeState.choice = HybrisThemeChoice.EMERALD
        HybrisThemeState.premiumUnlocked = false
    }

    @Test
    fun restoredThemeKeysAreTheSharedOnesOnly() {
        for (k in listOf("adattivo", "verde", "emerald", "indigo", "cyan", "amber", "corallo", "lavanda", "cremisi")) {
            assertEquals(k, HybrisThemeChoice.fromRestoreKey(k)?.key)
        }
        // Ghiaccio è diventato Cremisi (1.28): i backup vecchi tornano Cremisi.
        assertEquals(HybrisThemeChoice.CREMISI, HybrisThemeChoice.fromRestoreKey("ghiaccio"))
        assertEquals(HybrisThemeChoice.CREMISI, HybrisThemeChoice.fromKey("ghiaccio"))
        assertEquals(null, HybrisThemeChoice.fromRestoreKey("oro"))
        assertEquals(null, HybrisThemeChoice.fromRestoreKey("rosa"))
        assertEquals(null, HybrisThemeChoice.fromRestoreKey(null))
    }
}
