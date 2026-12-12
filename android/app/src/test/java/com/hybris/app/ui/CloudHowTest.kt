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

    @Test
    fun onlyHubsHaveChildren() {
        assertEquals(listOf(SettingsPage.QUALITY, SettingsPage.SOUND), SettingsPage.AUDIO.children)
        assertEquals(listOf(SettingsPage.BACKUP_FILE, SettingsPage.CLOUD), SettingsPage.BACKUP.children)
        assertEquals(SettingsPage.BACKUP, SettingsPage.CLOUD.parent)
        assertTrue(SettingsPage.entries.filter { it.children.isNotEmpty() }.toSet() == setOf(SettingsPage.AUDIO, SettingsPage.BACKUP))
    }
}
