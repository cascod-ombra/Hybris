package com.hybris.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveAccentTest {
    @Test
    fun greyCoversGiveANeutralAccentNotVerde() {
        // Dalla 1.23 una copertina grigia, nera o bianca non porta più al Verde: l'accento è un
        // grigio chiaro (come il mini player), leggibile sul fondo e con testo leggibile sopra.
        val verde = HybrisThemeChoice.VERDE.base
        for ((r, g, b) in listOf(Triple(128, 128, 128), Triple(0, 0, 0), Triple(255, 255, 255), Triple(120, 115, 112), Triple(8, 4, 3))) {
            val a = AdaptiveAccent.fromAverage(r, g, b)
            assertNotEquals("($r,$g,$b)", verde, a)
            val hsv = AdaptiveAccent.rgbToHsv(Math.round(a.red * 255), Math.round(a.green * 255), Math.round(a.blue * 255))
            assertTrue("($r,$g,$b) deve restare quasi grigio: s=${hsv[1]}", hsv[1] <= AdaptiveAccent.MIN_SATURATION + 0.01f)
            assertTrue("($r,$g,$b) su fondo", AdaptiveAccent.contrast(a, BaseDark) >= 4.5f)
            assertTrue("($r,$g,$b) testo sopra", AdaptiveAccent.contrast(a, AdaptiveAccent.onAccent(a)) >= 4.5f)
        }
        // Quasi grigio caldo: resta appena caldo (rosso ≥ blu), come il mini player.
        val warm = AdaptiveAccent.fromAverage(120, 115, 112)
        assertTrue(warm.red >= warm.blue)
        // Copertina tenue ma colorata (malva, come "Come mai" degli 883): accento colorato.
        val mauve = AdaptiveAccent.fromAverage(120, 100, 104)
        assertTrue(AdaptiveAccent.rgbToHsv(Math.round(mauve.red * 255), Math.round(mauve.green * 255), Math.round(mauve.blue * 255))[1] >= 0.4f)
        // Senza brano (nessun accento) il tema Adattivo è Cremisi (fino alla 1.30 Verde).
        assertEquals(paletteOf(HybrisThemeChoice.CREMISI), paletteOf(HybrisThemeChoice.ADATTIVO, null))
    }

    @Test
    fun everyHueGivesAReadableAccent() {
        // Tutto il cerchio dei colori, chiari e scuri: l'accento deve leggersi sul fondo (≥ 4,5:1)
        // e il testo sopra l'accento pieno pure.
        for (h in 0 until 360 step 7) for (v in listOf(0.15f, 0.4f, 0.7f, 1f)) for (sat in listOf(0.25f, 0.6f, 1f)) {
            val c = AdaptiveAccent.hsvToColor(h.toFloat(), sat, v)
            val a = AdaptiveAccent.fromAverage((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
            assertTrue("h=$h v=$v s=$sat su fondo: ${AdaptiveAccent.contrast(a, BaseDark)}", AdaptiveAccent.contrast(a, BaseDark) >= 4.5f)
            val on = AdaptiveAccent.onAccent(a)
            assertTrue("h=$h testo sopra: ${AdaptiveAccent.contrast(a, on)}", AdaptiveAccent.contrast(a, on) >= 4.5f)
        }
    }

    @Test
    fun pureBlueIsLightenedEnough() {
        val a = AdaptiveAccent.fromAverage(0, 0, 255)
        assertTrue(AdaptiveAccent.contrast(a, BaseDark) >= 4.5f)
    }

    @Test
    fun redCoverKeepsARedHue() {
        val a = AdaptiveAccent.fromAverage(150, 20, 30)
        assertTrue(a.red > a.green && a.red > a.blue)
    }

    @Test
    fun adaptivePaletteFollowsTheCover() {
        val cover = Color(0xFFE05A47)
        val p = paletteOf(HybrisThemeChoice.ADATTIVO, cover)
        assertEquals(cover, p.accent)
        assertEquals(AdaptiveAccent.onAccent(cover), p.onAccent)
        // Gli altri temi ignorano la copertina.
        assertEquals(paletteOf(HybrisThemeChoice.INDIGO), paletteOf(HybrisThemeChoice.INDIGO, cover))
    }

    @Test
    fun hsvRoundTrip() {
        for ((r, g, b) in listOf(Triple(255, 0, 0), Triple(12, 200, 90), Triple(30, 60, 220), Triple(200, 200, 10))) {
            val hsv = AdaptiveAccent.rgbToHsv(r, g, b)
            val c = AdaptiveAccent.hsvToColor(hsv[0], hsv[1], hsv[2])
            assertEquals(r, Math.round(c.red * 255))
            assertEquals(g, Math.round(c.green * 255))
            assertEquals(b, Math.round(c.blue * 255))
        }
    }
}
