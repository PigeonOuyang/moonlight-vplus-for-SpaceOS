package com.limelight.perfhud

import com.limelight.perfhud.PerfOverlaySnapPolicy.Guide
import org.junit.Assert.*
import org.junit.Test

class PerfOverlaySnapPolicyTest {
    @Test fun edgesAndCentreUseTheOriginalSixteenDpThreshold() {
        assertEquals(PerfOverlaySnapPolicy.Result(8, Guide.START), snap(24))
        assertEquals(PerfOverlaySnapPolicy.Result(400, Guide.CENTER), snap(384))
        assertEquals(PerfOverlaySnapPolicy.Result(792, Guide.END), snap(776))
    }
    @Test fun positionsOutsideTheThresholdRemainFree() {
        assertEquals(PerfOverlaySnapPolicy.Result(25, null), snap(25))
        assertEquals(PerfOverlaySnapPolicy.Result(300, null), snap(300))
    }
    @Test fun equidistantGuidesKeepTheUpstreamStartBeforeCentreBeforeEndOrder() {
        assertEquals(PerfOverlaySnapPolicy.Result(0, Guide.START),
            PerfOverlaySnapPolicy.resolve(10, 40, 0, 0, 16))
        assertEquals(PerfOverlaySnapPolicy.Result(20, Guide.CENTER),
            PerfOverlaySnapPolicy.resolve(30, 40, 0, 0, 16))
    }
    @Test fun fullWidthAndHeightAxesHaveNoSnapGuide() {
        assertEquals(PerfOverlaySnapPolicy.Result(0, null),
            PerfOverlaySnapPolicy.resolve(80, 0, 8, 8, 16))
    }
    @Test fun asymmetricInsetsRetainTheUpstreamStickyBarTopEdge() {
        assertEquals(PerfOverlaySnapPolicy.Result(0, Guide.START),
            PerfOverlaySnapPolicy.resolve(12, 800, 0, 8, 16))
    }
    @Test fun restoringAnAnchorKeepsTheEdgeInsetAfterResize() {
        assertEquals(8, PerfOverlaySnapPolicy.restore(0.2f, Guide.START, 1000, 8, 8))
        assertEquals(500, PerfOverlaySnapPolicy.restore(0.2f, Guide.CENTER, 1000, 8, 8))
        assertEquals(992, PerfOverlaySnapPolicy.restore(0.2f, Guide.END, 1000, 8, 8))
    }
    @Test fun restoringAFreePositionKeepsItsRelativePosition() {
        assertEquals(250, PerfOverlaySnapPolicy.restore(0.25f, null, 1000, 8, 8))
    }
    private fun snap(position: Int) = PerfOverlaySnapPolicy.resolve(position, 800, 8, 8, 16)
}
