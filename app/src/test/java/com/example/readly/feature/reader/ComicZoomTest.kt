package com.example.readly.feature.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ComicZoomTest {
    private val geometry = ComicZoomGeometry(Size(100f, 200f), Size(50f, 100f))

    @Test fun doubleTapBringsTheSelectedPointToTheCenter() {
        assertEquals(Offset(-50f, 25f), geometry.focus(Offset(70f, 90f)))
    }

    @Test fun dragStopsAtTheActualImageEdges() {
        assertEquals(Offset(75f, -150f), geometry.clamp(Offset(400f, -400f), COMIC_ZOOM_SCALE))
        assertEquals(Offset.Zero, geometry.clamp(Offset(80f, -80f), 1f))
    }

    @Test fun landscapeSpreadDoesNotMoveVerticallyIfItStillFits() {
        val spread = ComicZoomGeometry(Size(100f, 200f), Size(200f, 100f))
        assertFalse(spread.contains(Offset(50f, 30f)))
        assertEquals(Offset(75f, 0f), spread.maxOffset(COMIC_ZOOM_SCALE))
        assertEquals(Offset(75f, 0f), spread.clamp(Offset(400f, 400f), COMIC_ZOOM_SCALE))
    }

    @Test fun fitWidthScaleFillsHorizontalViewportWithoutExceedingMaxZoom() {
        val narrowTall = ComicZoomGeometry(Size(200f, 200f), Size(50f, 200f))
        assertEquals(4f, narrowTall.fitWidthScale(), 0.001f)
        val phonePortrait = ComicZoomGeometry(Size(100f, 200f), Size(50f, 100f))
        assertEquals(1f, phonePortrait.fitWidthScale(), 0.001f)
    }

    @Test fun fillScreenScaleFillsViewportAndCapsAtMaxZoom() {
        val mangaOnTallPhone = ComicZoomGeometry(Size(100f, 200f), Size(100f, 150f))
        assertEquals(4f / 3f, mangaOnTallPhone.fillScreenScale(), 0.001f)
        val exactFit = ComicZoomGeometry(Size(100f, 200f), Size(50f, 100f))
        assertEquals(1f, exactFit.fillScreenScale(), 0.001f)
        val veryWide = ComicZoomGeometry(Size(100f, 200f), Size(600f, 100f))
        assertEquals(COMIC_MAX_ZOOM_SCALE, veryWide.fillScreenScale(), 0.001f)
    }

    @Test fun pinchOffsetKeepsCentroidAnchoredWhileScaling() {
        val next = geometry.pinchOffset(
            currentOffset = Offset.Zero,
            currentScale = 1f,
            targetScale = 2f,
            centroid = Offset(70f, 90f),
            panChange = Offset.Zero,
        )
        // center is (50, 100); centroid delta is (+20, -10) -> anchored offset is (-20, +10)
        assertEquals(-20f, next.x, 0.001f)
        assertEquals(10f, next.y, 0.001f)
    }
}
