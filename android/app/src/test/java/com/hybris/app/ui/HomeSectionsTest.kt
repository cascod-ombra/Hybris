package com.hybris.app.ui

import android.content.SharedPreferences
import com.hybris.app.ui.HomeSection.*
import com.hybris.app.ui.theme.Appearance
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSectionsTest {
    private fun HomeContent.full() = rows(9, recent = true, wrapped = true, followed = true, upcoming = true)

    @Test fun defaultsAndFiltersKeepTheHomeOrder() {
        val all = HomeContent(HomeFilter.ALL, emptySet())
        assertEquals(listOf(SHORTCUTS, WRAPPED, RECENT, UPCOMING, RELEASES, LOCAL, GLOBAL, PLAYLISTS), all.full())
        assertEquals(listOf(RECENT, UPCOMING, RELEASES), HomeContent(HomeFilter.TRACKS, emptySet()).full())
        val playlists = HomeContent(HomeFilter.PLAYLISTS, setOf("trendsLocal"))
        assertEquals(listOf(SHORTCUTS, GLOBAL, PLAYLISTS), playlists.full())
        assertFalse(playlists.needsReleases)
        assertEquals(listOf(LOCAL, GLOBAL), all.rows(0, false, false, false, false))
    }

    @Test fun sharedPreferencesRoundTripAndInvalidValues() {
        // Solo i metodi usati da Appearance, senza un dispositivo Android.
        val saved = mutableMapOf<String, Any?>("app_theme" to "indigo")
        val pending = mutableMapOf<String, Any?>()
        val loader = javaClass.classLoader
        val editor = Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putStringSet" -> { pending[args[0] as String] = args[1]; proxy }
                "apply" -> { saved.putAll(pending); pending.clear(); null }
                else -> error(method.name)
            }
        }
        val prefs = Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            when (method.name) {
                "getAll" -> saved.toMap()
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
        assertTrue(Appearance.readHiddenHomeSections(prefs).isEmpty())
        saved["hidden_home_sections"] = 42
        assertTrue(Appearance.readHiddenHomeSections(prefs).isEmpty())
        for (hidden in listOf(setOf("recent", "mixes"), emptySet())) {
            Appearance.writeHiddenHomeSections(prefs, hidden)
            assertEquals(hidden, saved["hidden_home_sections"])
            assertEquals(hidden, Appearance.readHiddenHomeSections(prefs))
            assertEquals("indigo", saved["app_theme"])
        }
    }

    @Test fun switchesPersistOnlyHiddenIdsAndPreserveWindowsMixes() {
        var hidden = setOf("mixes")
        for (section in HomeSection.entries) {
            hidden = section.setVisible(hidden, false)
            assertEquals(hidden, section.setVisible(hidden, false))
            assertFalse(section in HomeContent(HomeFilter.ALL, hidden).full())
        }
        assertTrue(HomeContent(HomeFilter.ALL, hidden).full().isEmpty())
        hidden = LOCAL.setVisible(hidden, true)
        assertEquals(listOf(LOCAL), HomeContent(HomeFilter.ALL, hidden).full())
        for (section in HomeSection.entries) hidden = section.setVisible(hidden, true)
        assertEquals(setOf("mixes"), hidden)
    }

    @Test fun releasesShareOneRefreshAndRemainIndependent() {
        val hidden = setOf("upcoming", "releases")
        assertFalse(HomeContent(HomeFilter.ALL, hidden).needsReleases)
        for (id in hidden) {
            val home = HomeContent(HomeFilter.TRACKS, hidden - id)
            assertTrue(home.needsReleases)
            assertEquals(listOf("recent", id), home.full().map { it.id })
            assertTrue(home.rows(0, false, false, false, false).isEmpty())
        }
    }

    @Test fun hidingGridMakesAllPlaylistsAvailableInTheRow() {
        val home = HomeContent(HomeFilter.ALL, emptySet())
        assertEquals(8, home.shortcutCount)
        assertEquals(listOf(SHORTCUTS, LOCAL, GLOBAL), home.rows(8, false, false, false, false))
        val row = HomeContent(HomeFilter.ALL, setOf("shortcuts", "trendsLocal", "trendsGlobal"))
        assertEquals(0, row.shortcutCount)
        assertEquals(listOf(PLAYLISTS), row.rows(1, false, false, false, false))
    }
}
