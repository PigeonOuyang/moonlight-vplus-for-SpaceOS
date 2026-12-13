package com.limelight.spatial

import org.junit.Assert.*
import org.junit.Test

class StreamControlPlacementTest {
    private fun place(height: Int, vararg obstacles: PerformanceLayerPlacement.Bounds) =
        StreamControlPlacement.bounds(height, 56, 160, 24, obstacles.toList())
    private fun overlaps(a: PerformanceLayerPlacement.Bounds, b: PerformanceLayerPlacement.Bounds) =
        a.x < b.x + b.width && a.x + a.width > b.x &&
            a.y < b.y + b.height && a.y + a.height > b.y

    @Test fun commonVideoRatiosKeepTheBarOutsideTheVideoAndCentered() {
        for (height in listOf(608, 304, 810, 1080)) {
            val b = place(height)
            assertEquals(-80, b.x)
            assertEquals((height - 160) / 2, b.y)
            assertEquals(24, -b.x - b.width)
            assertTrue(b.y >= 0 && b.y + b.height <= height)
        }
    }

    @Test fun leftJitterPanelMovesControlsToAnAvailableVerticalBand() {
        val jitter = PerformanceLayerPlacement.Bounds(-344, 210, 320, 188)
        val b = place(608, jitter)
        assertFalse(overlaps(b, jitter))
        assertEquals(-80, b.x)
        assertTrue(b.y + b.height + 24 <= jitter.y || b.y >= jitter.y + jitter.height + 24)
    }

    @Test fun shortUltrawideWindowUsesAnOuterColumnWithoutMovingTheJitterPanel() {
        val jitter = PerformanceLayerPlacement.Bounds(-344, 0, 320, 304)
        val before = jitter.copy()
        val b = place(304, jitter)
        assertFalse(overlaps(b, jitter))
        assertEquals(jitter.x - 24, b.x + b.width)
        assertEquals(before, jitter)
    }

    @Test fun multiplePanelsAndRemovingThemRestoreTheDefaultPosition() {
        val panels = listOf(PerformanceLayerPlacement.Bounds(-300, 0, 276, 160),
            PerformanceLayerPlacement.Bounds(-360, 184, 336, 180))
        val b = place(608, *panels.toTypedArray())
        panels.forEach { assertFalse(overlaps(b, it)) }
        assertEquals(224, place(608).y)
        assertEquals(-80, place(608).x)
    }
}
