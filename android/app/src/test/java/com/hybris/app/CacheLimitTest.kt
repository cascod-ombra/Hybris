package com.hybris.app

import com.hybris.app.data.prefs.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheLimitTest {
    @Test fun rangeAndDefault() {
        assertEquals(0, UserSettings.CACHE_STOPS_MB.first())
        assertEquals(2048, UserSettings.CACHE_STOPS_MB.last())
        assertEquals(100, UserSettings.DEFAULT_CACHE_MB)
        assertTrue(UserSettings.DEFAULT_CACHE_MB in UserSettings.CACHE_STOPS_MB)
        assertEquals(UserSettings.CACHE_STOPS_MB.sorted(), UserSettings.CACHE_STOPS_MB)
    }

    @Test fun clampSnapsToTheNearestStop() {
        assertEquals(0, UserSettings.clampCache(0))
        assertEquals(0, UserSettings.clampCache(-10))
        assertEquals(0, UserSettings.clampCache(25)) // a parità il più piccolo
        assertEquals(50, UserSettings.clampCache(26))
        assertEquals(500, UserSettings.clampCache(500)) // valore salvato dalle versioni vecchie
        assertEquals(2048, UserSettings.clampCache(2000)) // vecchio massimo
        assertEquals(1000, UserSettings.clampCache(1100))
        assertEquals(2048, UserSettings.clampCache(Int.MAX_VALUE))
    }

    @Test fun stopIndexMatchesTheSlider() {
        assertEquals(0, UserSettings.cacheStopIndex(0))
        assertEquals(2, UserSettings.cacheStopIndex(100))
        assertEquals(UserSettings.CACHE_STOPS_MB.lastIndex, UserSettings.cacheStopIndex(5000))
    }
}
