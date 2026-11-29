package com.hybris.app

import com.hybris.app.model.SkippedImport
import com.hybris.app.model.skippedTitle
import org.junit.Assert.assertEquals
import org.junit.Test

class SkippedTitleTest {
    @Test fun one() = assertEquals("1 brano non importato", skippedTitle(listOf(SkippedImport("a", "x"))))
    @Test fun grouped() = assertEquals("7 brani non importati", skippedTitle(listOf(SkippedImport("7 video", "x", 7))))
    @Test fun mixed() = assertEquals(
        "9 brani non importati",
        skippedTitle(listOf(SkippedImport("a", "x"), SkippedImport("b", "y"), SkippedImport("7 video", "z", 7)))
    )
    @Test fun unknown() = assertEquals(
        "Brani non importati",
        skippedTitle(listOf(SkippedImport("a", "x"), SkippedImport("dopo il 100°", "y", 0)))
    )
}
