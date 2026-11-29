package com.hybris.app.player

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class SleepTimerTest {
    private var now = 1_000_000L

    @Before fun setUp() { SleepTimer.nowMs = { now }; SleepTimer.cancel() }
    @After fun tearDown() { SleepTimer.cancel() }

    @Test
    fun countsDownAndNeverGoesNegative() {
        SleepTimer.startMinutes(15)
        assertEquals(15 * 60_000L, SleepTimer.remainingMs())
        now += 10 * 60_000L
        assertEquals(5 * 60_000L, SleepTimer.remainingMs())
        now += 60 * 60_000L
        assertEquals(0L, SleepTimer.remainingMs())
    }

    @Test
    fun restartReplacesTheOldTimer() {
        SleepTimer.startMinutes(90)
        SleepTimer.startMinutes(5)
        assertEquals(5 * 60_000L, SleepTimer.remainingMs())
        SleepTimer.endOfTrack()
        assertNull(SleepTimer.remainingMs())
        assertEquals(SleepTimer.State.EndOfTrack, SleepTimer.state.value)
        SleepTimer.cancel()
        assertEquals(SleepTimer.State.Off, SleepTimer.state.value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroMinutesIsRejected() = SleepTimer.startMinutes(0)

    @Test
    fun labels() {
        assertEquals("15:00", SleepTimer.label(15 * 60_000L))
        assertEquals("0:01", SleepTimer.label(1))       // per eccesso: mai 0:00 prima della pausa
        assertEquals("0:00", SleepTimer.label(0))
        assertEquals("1:30:00", SleepTimer.label(90 * 60_000L))
        assertEquals("5 minuti", SleepTimer.presetLabel(5))
        assertEquals("1 ora", SleepTimer.presetLabel(60))
        assertEquals("1 ora e 30 minuti", SleepTimer.presetLabel(90))
        assertEquals("2 ore", SleepTimer.presetLabel(120))
    }
}
