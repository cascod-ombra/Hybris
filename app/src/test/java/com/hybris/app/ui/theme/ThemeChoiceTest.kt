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
}
