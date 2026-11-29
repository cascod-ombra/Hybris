package com.hybris.app

import com.hybris.app.data.lyrics.LyricsMatch
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsStaleTest {
    private val lrc = "[00:01.00]ciao"

    @Test fun sameVersionIsKept() = assertFalse(LyricsMatch.isStale(lrc, 214.0, 215))

    @Test fun withinToleranceIsKept() = assertFalse(LyricsMatch.isStale(lrc, 212.0, 215))

    @Test fun otherVersionIsRechecked() = assertTrue(LyricsMatch.isStale(lrc, 205.0, 215))

    @Test fun unknownVersionIsRechecked() = assertTrue(LyricsMatch.isStale(lrc, 0.0, 215))

    @Test fun plainOrMissingNeverRechecked() {
        assertFalse(LyricsMatch.isStale(null, 0.0, 215))
        assertFalse(LyricsMatch.isStale("  ", 100.0, 215))
    }

    @Test fun unknownPlayingDurationNeverRechecks() = assertFalse(LyricsMatch.isStale(lrc, 0.0, 0))
}
