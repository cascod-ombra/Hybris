package com.hybris.app.data.download

import com.hybris.app.player.PlaybackSpeed
import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineExportTest {
    @Test
    fun namesAreValidEverywhere() {
        val t = HashSet<String>()
        assertEquals("Måneskin - Beggin'.webm", OfflineExport.fileName("Måneskin", "Beggin'", "webm", t))
        assertEquals("AC DC - Who Made Who.m4a", OfflineExport.fileName("AC/DC", "Who Made Who?", ".m4a", t))
        assertEquals("Quoted title x.webm", OfflineExport.fileName("  ", "\"Quoted\" <title>|x", "webm", t))
        assertEquals("Brano.webm", OfflineExport.fileName("", "", "webm", t))
        assertEquals("con_.webm", OfflineExport.fileName("", "con", "webm", t))
        assertEquals("Artist - Title.webm", OfflineExport.fileName("Artist", "Title...", "webm", t))
        assertEquals(125, OfflineExport.fileName("x".repeat(300), "y", "webm", t).length)
    }

    @Test
    fun duplicatesGetANumber() {
        val t = HashSet<String>()
        assertEquals("A - B.webm", OfflineExport.fileName("A", "B", "webm", t))
        assertEquals("a - b (2).webm", OfflineExport.fileName("a", "b", "webm", t))
        assertEquals("A - B (3).webm", OfflineExport.fileName("A", "B", "webm", t))
        assertEquals("A - B.m4a", OfflineExport.fileName("A", "B", "m4a", t))
    }

    @Test
    fun speedStepsAreClamped() {
        assertEquals(1.5f, PlaybackSpeed.clamp(1.4f))
        assertEquals(2f, PlaybackSpeed.clamp(9f))
        assertEquals(1f, PlaybackSpeed.clamp(Float.NaN))
        assertEquals(0.5f, PlaybackSpeed.clamp(0f))
    }
}
