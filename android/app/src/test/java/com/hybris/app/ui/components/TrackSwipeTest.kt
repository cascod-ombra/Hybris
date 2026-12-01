package com.hybris.app.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackSwipeTest {
    private val w = 1000f
    private val fling = 2000f
    private fun d(x: Float, v: Float = 0f, next: Boolean = true) = swipeDecision(x, v, w, 0.25f, fling, next)

    @Test
    fun distanceOverAQuarterChangesTrack() {
        assertEquals(1, d(-260f))
        assertEquals(-1, d(260f))
        assertEquals(0, d(-200f))
        assertEquals(0, d(200f))
    }

    @Test
    fun aQuickFlickIsEnoughEvenIfShort() {
        assertEquals(1, d(-60f, v = -2500f))
        assertEquals(-1, d(60f, v = 2500f))
        // Colpo nella direzione opposta allo spostamento: non conta.
        assertEquals(0, d(-60f, v = 2500f))
    }

    @Test
    fun withoutNextTrackLeftSwipeDoesNothing() {
        assertEquals(0, d(-600f, next = false))
        assertEquals(0, d(-60f, v = -3000f, next = false))
    }
}
