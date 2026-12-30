package com.hybris.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    /** Tutto il cerchio dei colori, da spento ad acceso e da scuro a chiaro, più grigi, nero e bianco. */
    private val covers: List<Color> = buildList {
        for (h in 0 until 360 step 5) for (s in listOf(0.08f, 0.25f, 0.6f, 1f)) for (v in listOf(0.05f, 0.2f, 0.5f, 0.8f, 1f)) {
            add(Color.hsv(h.toFloat(), s, v))
        }
        for (g in 0..10) add(Color(g / 10f, g / 10f, g / 10f))
    }

    private val palettes: List<Pair<String, HybrisPalette>> by lazy {
        HybrisThemeChoice.entries.flatMap { c ->
            if (!c.adaptive) listOf(c.name to paletteOf(c)) else (covers + null).map { "${c.name} $it" to paletteOf(c, it) }
        }
    }

    private fun check(name: String, what: String, fg: Color, bg: Color, min: Float = 4.5f) {
        val c = contrast(fg.compositeOver(bg), bg)
        assertTrue("$name, $what: $c", c >= min)
    }

    @Test
    fun textIsReadableOnEverySurfaceOfEveryTheme() {
        for ((name, p) in palettes) {
            val grounds = listOfNotNull("fondo" to p.background, "superficie" to p.darkSurface, "card" to p.cardSurface, p.halo?.let { "alone" to it })
            for ((where, bg) in grounds) {
                check(name, "testo su $where", p.textPrimary, bg)
                check(name, "secondario su $where", p.textSecondary, bg)
                check(name, "accento su $where", p.accent, bg)
                check(name, "errore su $where", p.danger, bg)
            }
            check(name, "testo su rilievo", p.textPrimary, p.elevatedSurface)
            check(name, "secondario su rilievo", p.textSecondary, p.elevatedSurface)
            check(name, "testo su accento", p.onAccent, p.accent)
            check(name, "testo su errore", p.onDanger, p.danger)
            ctaOf(p).forEach { check(name, "testo della card Wrapped", p.onAccent, it) }
            storyOf(p).forEach { check(name, "bianco sulla storia Wrapped", Color.White, it) }
        }
    }

    @Test
    fun glassIsReadableWhateverPassesBehind() {
        for ((name, p) in palettes) for (behind in listOf(Color.White, Color.Black, p.background)) {
            val bar = p.cardSurface.copy(alpha = p.barVeil).compositeOver(behind)
            val open = p.accent.copy(alpha = p.barPill).compositeOver(bar)
            check(name, "scheda su $behind", p.textPrimary, bar)
            check(name, "scheda aperta su $behind", p.textPrimary, open)
            check(name, "icona aperta su $behind", p.barIcon, open, 3f)
            val panel = p.cardSurface.copy(alpha = p.panelVeil).compositeOver(Color.Black.copy(alpha = p.panelDim).compositeOver(behind))
            check(name, "testo del pannello su $behind", p.textPrimary, panel)
            check(name, "secondario del pannello su $behind", p.textSecondary, panel)
        }
    }

    @Test
    fun playerTextIsReadableOnEveryCover() {
        for (c in covers) check("$c", "secondario sul player", CoverPalettes.PLAYER_SECONDARY, CoverPalettes.playerTone(c))
    }

    @Test
    fun topResultIsReadableOnEveryCover() {
        val fixed = HybrisThemeChoice.entries.filter { !it.adaptive }.map { it.name to paletteOf(it) }
        for (c in covers) for ((name, p) in fixed + (HybrisThemeChoice.entries.filter { it.adaptive }.map { "${it.name} $c" to paletteOf(it, c) })) {
            val bg = CoverPalettes.cardTint(p, CoverPalettes.playerTone(c))
            check("$name, $c", "titolo del risultato", p.textPrimary, bg)
            check("$name, $c", "sottotitolo del risultato", p.textPrimary.copy(alpha = CoverPalettes.CARD_SECONDARY), bg)
        }
    }

    @Test
    fun miniPlayerTextIsReadableWhateverPassesBehind() {
        // 0,06: riflesso bianco del vetro all'altezza del titolo.
        for (c in covers) for (behind in listOf(Color.White, Color.Black, Color.Gray)) {
            val glass = CoverPalettes.miniTone(CoverPalettes.playerTone(c)).copy(alpha = CoverPalettes.MINI_VEIL).compositeOver(behind)
            val lit = Color.White.copy(alpha = 0.06f).compositeOver(glass)
            check("$c su $behind", "titolo del mini player", Color.White, lit)
            check("$c su $behind", "artista del mini player", CoverPalettes.MINI_SECONDARY, glass)
        }
    }

    @Test
    fun greyCoversStayGreyAndColouredOnesKeepTheirHue() {
        for (g in listOf(Color.Black, Color.Gray, Color.White)) for (choice in listOf(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.ADATTIVO_PIENO)) {
            val a = paletteOf(choice, g).accent
            assertTrue("$choice su $g: $a", maxOf(a.red, a.green, a.blue) - minOf(a.red, a.green, a.blue) < 0.03f)
        }
        val red = paletteOf(HybrisThemeChoice.ADATTIVO_PIENO, Color(0xFF96141E))
        assertTrue(red.accent.red > red.accent.green && red.accent.red > red.accent.blue)
        assertTrue(red.background.red > red.background.blue)
    }

    /** Fino alla 1.37 una copertina scura e poco satura colorava l'accento: non deve diventare grigia. */
    @Test
    fun faintAndDarkCoversStillTintTheTheme() {
        fun spread(c: Color) = maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue)
        for (cover in listOf(Color(0xFF695F64), Color(0xFF403636), Color(0xFF2A3038))) {
            for (choice in listOf(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.ADATTIVO_PIENO)) {
                val a = paletteOf(choice, cover).accent
                assertTrue("$choice su $cover: $a", spread(a) > 0.08f)
            }
        }
        val faint = spread(paletteOf(HybrisThemeChoice.ADATTIVO, Color(0xFF695F64)).accent)
        assertTrue(faint < spread(paletteOf(HybrisThemeChoice.ADATTIVO, Color(0xFFC02060)).accent))
    }

    @Test
    fun onlyAdaptiveThemesFollowTheCoverAndOnlyTheSoftOneHasAHalo() {
        val cover = Color(0xFFE05A47)
        for (c in HybrisThemeChoice.entries) {
            assertEquals(c.name, c.adaptive, paletteOf(c, cover) != paletteOf(c, Color(0xFF2050C0)))
            assertEquals(c.name, c == HybrisThemeChoice.ADATTIVO, paletteOf(c, cover).halo != null)
        }
        assertEquals(paletteOf(HybrisThemeChoice.SCURO).background, paletteOf(HybrisThemeChoice.ADATTIVO, cover).background)
    }

    @Test
    fun coloursOfOlderVersionsBecomeTheClosestTheme() {
        assertEquals(HybrisThemeChoice.ADATTIVO, HybrisThemeChoice.fromKey("adattivo"))
        assertEquals(HybrisThemeChoice.INDIGO, HybrisThemeChoice.fromKey("indigo"))
        assertEquals(HybrisThemeChoice.PRUGNA, HybrisThemeChoice.fromKey("lavanda"))
        for (k in listOf("verde", "oro", "emerald", "cyan", "amber", "corallo", "cremisi", "ghiaccio")) {
            assertEquals(k, HybrisThemeChoice.SCURO, HybrisThemeChoice.fromKey(k))
            assertEquals(k, HybrisThemeChoice.SCURO, HybrisThemeChoice.fromRestoreKey(k))
        }
        for (c in HybrisThemeChoice.entries) {
            assertEquals(c, HybrisThemeChoice.fromKey(c.key))
            assertEquals(c, HybrisThemeChoice.fromRestoreKey(c.key))
        }
        // Un vecchio colore del PC non toglie un tema nuovo già scelto; Lavanda e "scuro" valgono sempre.
        assertNull(HybrisThemeChoice.fromRestoreKey("cyan", HybrisThemeChoice.ROSA))
        assertNull(HybrisThemeChoice.fromRestoreKey("cyan", HybrisThemeChoice.PRUGNA))
        assertEquals(HybrisThemeChoice.SCURO, HybrisThemeChoice.fromRestoreKey("scuro", HybrisThemeChoice.ROSA))
        assertEquals(HybrisThemeChoice.PRUGNA, HybrisThemeChoice.fromRestoreKey("lavanda", HybrisThemeChoice.ROSA))
        // Chiave sconosciuta: all'avvio Vetro, da un backup si ignora.
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeChoice.fromKey("boh"))
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeChoice.fromKey(null))
        assertNull(HybrisThemeChoice.fromRestoreKey("boh"))
        assertNull(HybrisThemeChoice.fromRestoreKey(null))
    }

    @Test
    fun vetroIsTheDefaultAndOnlyGlassTheme() {
        val fresh = Appearance.SavedThemes(null, null, migrated = false).migrateToVetro()
        assertTrue(fresh.migrated)
        assertEquals("vetro", fresh.picked)
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeChoice.fromKey("vetro"))
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeChoice.fromRestoreKey("vetro"))
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeState.picked)
        assertEquals(HybrisThemeChoice.VETRO, HybrisThemeState.darkPick)
        assertTrue(!HybrisThemeChoice.VETRO.light && !HybrisThemeChoice.VETRO.adaptive)
        assertEquals(paletteOf(HybrisThemeChoice.SCURO), paletteOf(HybrisThemeChoice.VETRO))
        assertEquals(listOf(HybrisThemeChoice.VETRO), HybrisThemeChoice.entries.filter { it.glass })
    }

    @Test
    fun onlyFormerDefaultsMigrateOnceForBothPicks() {
        val keys = HybrisThemeChoice.entries.map { it.key } + listOf("cyan", "lavanda", "boh")
        for (picked in keys) for (dark in keys) {
            val saved = Appearance.SavedThemes(picked, dark, migrated = false)
            val first = saved.migrateToVetro()
            assertTrue(first.migrated)
            assertEquals(if (picked in listOf("scuro", "adattivo", "cyan", "boh")) "vetro" else picked, first.picked)
            assertEquals(if (dark in listOf("scuro", "adattivo", "cyan", "boh")) "vetro" else dark, first.dark)
            val chosenAgain = first.copy(picked = picked, dark = dark)
            assertEquals(chosenAgain, chosenAgain.migrateToVetro())
        }
    }

    @Test
    fun restoringAnOldDefaultAfterMigrationKeepsItOnRestart() {
        val first = Appearance.SavedThemes(null, null, migrated = false).migrateToVetro()
        for (key in listOf("scuro", "adattivo")) {
            val restored = HybrisThemeChoice.fromRestoreKey(key, HybrisThemeChoice.VETRO)!!
            val restart = first.copy(picked = restored.key, dark = restored.key).migrateToVetro()
            assertEquals(key, restart.picked)
            assertEquals(key, restart.dark)
        }
        assertNull(HybrisThemeChoice.fromRestoreKey("cyan", HybrisThemeChoice.VETRO))
    }

    @Test
    fun followingTheSystemUsesTheThemeOfThatHalfOfTheDay() {
        with(HybrisThemeState) {
            try {
                pick(HybrisThemeChoice.ROSA)
                followSystem = true
                systemDark = true
                assertEquals(HybrisThemeChoice.VETRO, choice)
                assertTrue(choice.glass)
                systemDark = false
                assertEquals(HybrisThemeChoice.ROSA, choice)
                assertTrue(!choice.glass)
                followSystem = false
                pick(HybrisThemeChoice.ADATTIVO_PIENO)
                assertEquals(HybrisThemeChoice.ADATTIVO_PIENO, choice)
                followSystem = true
                systemDark = false
                assertEquals(HybrisThemeChoice.ROSA, choice)
                assertTrue(lightBars)
                darkPages = 1
                assertTrue(!lightBars)
                systemDark = true
                assertEquals(HybrisThemeChoice.ADATTIVO_PIENO, choice)
            } finally {
                darkPages = 0
                followSystem = false
                systemDark = true
                darkPick = HybrisThemeChoice.VETRO
                lightPick = HybrisThemeChoice.BIANCO
                picked = HybrisThemeChoice.VETRO
            }
        }
    }

    @Test
    fun pagesThatStayDarkAreDarkInLightThemes() {
        for ((name, p) in palettes) assertTrue(name, !darkOf(p).light)
        assertEquals(paletteOf(HybrisThemeChoice.INDIGO), darkOf(paletteOf(HybrisThemeChoice.INDIGO)))
    }

    @Test
    fun halfwayBetweenTwoCoversTheColoursAreInBetween() {
        val a = paletteOf(HybrisThemeChoice.ADATTIVO, Color(0xFFE05A47))
        val b = paletteOf(HybrisThemeChoice.ADATTIVO, Color(0xFF2050C0))
        assertEquals(a.background, lerp(a, b, 0.5f).background)
        assertTrue(lerp(a, b, 0.5f).accent != a.accent && lerp(a, b, 0.5f).accent != b.accent)
    }
}
