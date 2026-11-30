package com.hybris.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudHowTest {
    @Test
    fun stepsAreNumberedAndOwnerHasNoCode() {
        val buyer = cloudHow(owner = false).lines()
        assertEquals(4, buyer.size)
        assertTrue(buyer.withIndex().all { (i, l) -> l.startsWith("${i + 1}. ") })
        assertTrue("codice" in buyer[0])
        val owner = cloudHow(owner = true).lines()
        assertEquals(3, owner.size)
        assertTrue(owner.none { "codice" in it })
        assertTrue(owner[0].startsWith("1. Collega"))
    }

    @Test
    fun onlyHubsHaveChildren() {
        assertEquals(listOf(SettingsPage.QUALITY, SettingsPage.SOUND), SettingsPage.AUDIO.children)
        assertEquals(listOf(SettingsPage.BACKUP_FILE, SettingsPage.CLOUD), SettingsPage.BACKUP.children)
        assertEquals(SettingsPage.BACKUP, SettingsPage.CLOUD.parent)
        assertEquals(null, SettingsPage.PRO.parent)
        assertTrue(SettingsPage.entries.filter { it.children.isNotEmpty() }.toSet() == setOf(SettingsPage.AUDIO, SettingsPage.BACKUP))
    }
}
