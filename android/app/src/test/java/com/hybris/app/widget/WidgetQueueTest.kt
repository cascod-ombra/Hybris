package com.hybris.app.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetQueueTest {
    private val queue = listOf("a", "b", "c", "b")

    @Test
    fun sameIndexWhenTheQueueDidNotChange() {
        assertEquals(3, WidgetControlReceiver.queueIndex(3, "b", queue.size) { queue[it] })
    }

    @Test
    fun findsTheTrackWhenTheQueueMoved() {
        assertEquals(1, WidgetControlReceiver.queueIndex(0, "b", queue.size) { queue[it] })
        assertEquals(2, WidgetControlReceiver.queueIndex(9, "c", queue.size) { queue[it] })
        assertEquals(0, WidgetControlReceiver.queueIndex(-1, "a", queue.size) { queue[it] })
    }

    @Test
    fun nothingWhenTheTrackLeftTheQueue() {
        assertNull(WidgetControlReceiver.queueIndex(1, "z", queue.size) { queue[it] })
        assertNull(WidgetControlReceiver.queueIndex(0, "a", 0) { queue[it] })
    }
}
