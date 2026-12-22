package com.example.readly.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageTurnNavigationTest {
    @Test fun ltrEdgeTapsTurnBackwardOnLeftAndForwardOnRight() {
        val width = 1000.0
        assertEquals(PageTurnDirection.BACKWARD, edgeTapTurnDirection(100.0, width, rtl = false))
        assertEquals(PageTurnDirection.BACKWARD, edgeTapTurnDirection(300.0, width, rtl = false))
        assertNull(edgeTapTurnDirection(500.0, width, rtl = false))
        assertEquals(PageTurnDirection.FORWARD, edgeTapTurnDirection(700.0, width, rtl = false))
        assertEquals(PageTurnDirection.FORWARD, edgeTapTurnDirection(950.0, width, rtl = false))
    }

    @Test fun rtlEdgeTapsReverseDirections() {
        val width = 1000.0
        assertEquals(PageTurnDirection.FORWARD, edgeTapTurnDirection(100.0, width, rtl = true))
        assertNull(edgeTapTurnDirection(500.0, width, rtl = true))
        assertEquals(PageTurnDirection.BACKWARD, edgeTapTurnDirection(900.0, width, rtl = true))
    }

    @Test fun invalidOrNarrowViewportsAreHandledSafely() {
        assertNull(edgeTapTurnDirection(10.0, 0.0, rtl = false))
        assertNull(edgeTapTurnDirection(10.0, -100.0, rtl = false))
        // When width is smaller than 2 * minimumEdgeSize, edges meet in the middle without dead gaps.
        assertEquals(PageTurnDirection.BACKWARD, edgeTapTurnDirection(40.0, 100.0, rtl = false))
        assertEquals(PageTurnDirection.FORWARD, edgeTapTurnDirection(60.0, 100.0, rtl = false))
    }
}
