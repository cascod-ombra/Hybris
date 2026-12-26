package com.hybris.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudHowTest {
    @Test
    fun stepsAreNumberedAndNeedNoCodeOrAccount() {
        val steps = cloudHow().lines()
        assertEquals(3, steps.size)
        assertTrue(steps.withIndex().all { (i, l) -> l.startsWith("${i + 1}. ") })
        assertTrue(steps.none { "codice" in it || "licenza" in it })
        assertTrue(steps[0].startsWith("1. Scegli una cartella"))
    }

    /** Tre gruppi, come in Sumika, e nessuna voce persa: tutte stanno nell'elenco principale. */
    @Test
    fun settingsHaveThreeGroups() {
        assertEquals(
            listOf(
                listOf("QUALITY", "SOUND", "PLAYBACK", "CONNECT"),
                listOf("STORAGE", "STATS", "BACKUP"),
                listOf("APPEARANCE", "LANGUAGE", "COUNTRY", "ABOUT")
            ),
            SettingsPage.entries.groupBy { it.group }.values.map { g -> g.map { it.name } }
        )
    }
}
