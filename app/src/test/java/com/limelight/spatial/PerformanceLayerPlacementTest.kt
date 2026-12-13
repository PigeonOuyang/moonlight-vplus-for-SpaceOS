package com.limelight.spatial

import com.limelight.spatial.PerformanceLayerPlacement.Side
import com.limelight.spatial.PerformanceLayerPlacement.State
import com.limelight.perfhud.PerfOverlaySnapPolicy.Guide
import org.junit.Assert.*
import org.junit.Test

class PerformanceLayerPlacementTest {
    private val hw = 1920
    private val hh = 1080
    private val w = 300
    private val h = 40
    private fun placement(side: Side = Side.TOP) = PerformanceLayerPlacement(24, 32).also { it.state = State(side) }

    @Test fun savedFractionsPositionBothAxesWithoutStyleOverrides() {
        for (side in Side.entries) {
            val p = placement(side).also { it.state = State(side, 0.25f, fractionY = 0.75f) }
            val b = p.bounds(hw, hh, w, h)
            val slot = p.slot(side, hw, hh, w, h)
            assertEquals(slot.x + kotlin.math.round((slot.width - w).coerceAtLeast(0) * 0.25f).toInt(), b.x)
            assertEquals(slot.y + kotlin.math.round((slot.height - h).coerceAtLeast(0) * 0.75f).toInt(), b.y)
        }
    }
    @Test fun allPanelWidthsCanUseSavedStartCentreAndEndAnchors() {
        for (side in Side.entries) {
            val p = placement(side)
            val slot = p.slot(side, hw, hh, w, h)
            for (guide in Guide.entries) {
                p.state = State(side, guideX = guide, guideY = guide)
                val b = p.bounds(hw, hh, w, h)
                val maxX = (slot.width - w).coerceAtLeast(0)
                val maxY = (slot.height - h).coerceAtLeast(0)
                assertEquals(slot.x + when (guide) { Guide.START -> 0; Guide.CENTER -> maxX / 2; Guide.END -> maxX }, b.x)
                assertEquals(slot.y + when (guide) { Guide.START -> 0; Guide.CENTER -> maxY / 2; Guide.END -> maxY }, b.y)
            }
        }
    }
    @Test fun horizontalMotionInsideSlotMovesAndKeepsVerticalSnap() {
        for (side in listOf(Side.TOP, Side.BOTTOM)) {
            val p = placement(side)
            val before = p.bounds(hw, hh, w, h)
            p.begin(hw, hh, w, h)
            p.move(100f, 0f, hw, hh, w, h)
            assertEquals(before.copy(x = before.x + 100), p.bounds(hw, hh, w, h))
            assertEquals(Guide.CENTER, p.state.guideY)
            assertFalse(p.state.detached); assertFalse(p.state.screen)
        }
    }
    @Test fun inwardDropUsesScreenFloatingOnAllSides() {
        for (side in Side.entries) {
            val p = placement(side)
            p.begin(hw, hh, w, h)
            p.place(400f, 300f, 420f, 320f, hw, hh, w, h)
            assertTrue(p.state.screen); assertFalse(p.state.detached)
            assertEquals(400, p.state.freeX); assertEquals(300, p.state.freeY)
        }
    }
    @Test fun outwardDropCreatesIndependentOnMatchingSide() {
        val points = mapOf(Side.TOP to (400f to -300f), Side.BOTTOM to (400f to 1400f),
            Side.LEFT to (-500f to 500f), Side.RIGHT to (2500f to 500f))
        for ((side, point) in points) {
            val p = placement(side)
            p.begin(hw, hh, w, h)
            p.place(point.first, point.second, point.first, point.second, hw, hh, w, h)
            assertTrue(p.state.detached); assertFalse(p.state.screen); assertEquals(side, p.state.side)
        }
    }
    @Test fun freeAndScreenPanelsCanReturnToEverySlot() {
        for (screen in listOf(false, true)) for (side in Side.entries) {
            val p = placement().also { it.state = State(detached = !screen, screen = screen, freeX = 100, freeY = 200) }
            p.begin(hw, hh, w, h)
            val slot = p.slot(side, hw, hh, w, h)
            p.place(slot.x.toFloat(), slot.y.toFloat(), slot.x + slot.width / 2f,
                slot.y + slot.height / 2f, hw, hh, w, h)
            assertEquals(side, p.state.side)
            assertFalse(p.state.detached); assertFalse(p.state.screen)
            assertEquals(slot.x, p.bounds(hw, hh, w, h).x)
            assertEquals(slot.y, p.bounds(hw, hh, w, h).y)
        }
    }
    @Test fun screenPanelReleasedBeyondAugmentBecomesIndependent() {
        val p = placement().also { it.state = State(screen = true, freeX = 400, freeY = 300) }
        p.begin(hw, hh, w, h)
        p.place(400f, -400f, 420f, -380f, hw, hh, w, h)
        assertTrue(p.state.detached); assertEquals(Side.TOP, p.state.side)
    }
    @Test fun cancelRestoresExactOriginForEveryState() {
        for (saved in listOf(State(Side.RIGHT), State(screen = true, freeX = 70, freeY = 200),
            State(detached = true, freeX = -70, freeY = 200))) {
            val p = placement().also { it.state = saved }
            p.begin(hw, hh, w, h)
            p.place(500f, 500f, 520f, 520f, hw, hh, w, h)
            p.cancel()
            assertEquals(saved, p.state)
        }
    }
    @Test fun slotBoundariesAreExclusiveAndGapsAreNotDropTargets() {
        val p = placement()
        for (side in Side.entries) {
            val slot = p.slot(side, hw, hh, w, h)
            assertEquals(side, p.targetAt(slot.x.toFloat(), slot.y.toFloat(), hw, hh, w, h))
            assertNull(p.targetAt((slot.x + slot.width).toFloat(), (slot.y + slot.height).toFloat(), hw, hh, w, h))
        }
        assertNull(p.targetAt(500f, -1f, hw, hh, w, h))
        assertNull(p.targetAt(500f, 500f, hw, hh, w, h))
    }
    @Test fun expandedAreaAndClampingWorkAcrossAllResolutions() {
        val p = placement()
        for ((hw, hh) in listOf(1920 to 1080, 5120 to 1440, 2560 to 1440)) {
            val area = p.canvas(hw, hh, w, h)
            assertTrue(area.x < 0 && area.y < 0 && area.width > hw && area.height > hh)
            p.begin(hw, hh, w, h)
            p.place(100000f, 100000f, 100000f, 100000f, hw, hh, w, h)
            val b = p.bounds(hw, hh, w, h)
            assertTrue(b.x + b.width <= area.x + area.width)
            assertTrue(b.y + b.height <= area.y + area.height)
            p.cancel()
        }
    }
    @Test fun repeatedMovesUsePointerDownInsteadOfAccumulating() {
        val p = placement().also { it.state = State(screen = true, freeX = 400, freeY = 300) }
        p.begin(hw, hh, w, h)
        p.move(100f, 50f, hw, hh, w, h)
        p.move(20f, 10f, hw, hh, w, h)
        assertEquals(420, p.state.freeX); assertEquals(310, p.state.freeY)
    }
    @Test fun gapBeforeAugmentRemainsFloatingForScreenAndIndependentOrigins() {
        for (saved in listOf(State(Side.TOP), State(screen = true), State(detached = true))) {
            val p = placement().also { it.state = saved }
            p.begin(hw, hh, w, h)
            for ((x, y) in listOf(500f to -10f, 500f to 1090f, -10f to 500f, 1930f to 500f)) {
                p.place(x, y, x, y, hw, hh, w, h)
                assertTrue(p.state.screen); assertFalse(p.state.detached)
            }
            p.cancel()
        }
    }
    @Test fun draggingInwardThroughVideoThenBeyondOppositeAugmentIsIndependent() {
        val p = placement(Side.TOP)
        p.begin(hw, hh, w, h)
        p.place(500f, 1400f, 520f, 1420f, hw, hh, w, h)
        assertTrue(p.state.detached); assertEquals(Side.BOTTOM, p.state.side)
    }
    @Test fun diagonalExitChoosesLargestOutwardDistance() {
        val p = placement()
        p.begin(hw, hh, w, h)
        p.place(-500f, -20f, -500f, -20f, hw, hh, w, h)
        assertEquals(Side.LEFT, p.state.side)
        p.place(1930f, 1600f, 1930f, 1600f, hw, hh, w, h)
        assertEquals(Side.BOTTOM, p.state.side)
    }
    @Test fun explicitPositionSettingsDoNotLockSubsequentMovement() {
        for (fraction in listOf(0f, 0.5f, 1f)) {
            val p = placement().also { it.state = State(Side.TOP, fraction) }
            val before = p.bounds(hw, hh, w, h)
            p.begin(hw, hh, w, h)
            val dx = if (fraction == 1f) -100f else 100f
            p.move(dx, 0f, hw, hh, w, h)
            assertEquals(before.copy(x = before.x + dx.toInt()), p.bounds(hw, hh, w, h))
        }
    }

    @Test fun previewSnapsAndShowsGuidesWithoutCommittingUntilDrop() {
        val p = placement().also { it.edgeInset = 8; it.topInset = 8 }
        val saved = p.state
        val slot = p.slot(Side.TOP, hw, hh, w, h)
        p.begin(hw, hh, w, h)
        val preview = p.preview(12f, slot.y + 10f, 32f, slot.y + 30f, hw, hh, w, h)
        assertEquals(saved, p.state)
        assertEquals(8, preview.bounds.x)
        assertEquals(slot.y + 8, preview.bounds.y)
        assertEquals(8, preview.guideX)
        assertEquals(slot.y + 8, preview.guideY)
        p.place(12f, slot.y + 10f, 32f, slot.y + 30f, hw, hh, w, h)
        assertEquals(preview.bounds, p.bounds(hw, hh, w, h))
        p.cancel()
        assertEquals(saved, p.state)
    }

    @Test fun screenFloatingUsesTheSameSnapRuleAsTheOriginalScreenOverlay() {
        val p = placement().also { it.edgeInset = 8; it.topInset = 8 }
        val preview = p.preview(12f, 525f, 32f, 545f, hw, hh, w, h)
        assertTrue(preview.state.screen)
        assertEquals(8, preview.bounds.x)
        assertEquals(520, preview.bounds.y)
        assertEquals(Guide.START, com.limelight.perfhud.PerfOverlaySnapPolicy.resolve(12, hw - w, 8, 8, 16).guide)
        assertEquals(8, preview.guideX)
        assertEquals(540, preview.guideY)
    }

    @Test fun snappedAnchorsSurvivePanelAndHostResizeWithATightContentRectangle() {
        val p = placement().also {
            it.edgeInset = 8; it.topInset = 8
            it.state = State(Side.TOP, guideX = Guide.END, guideY = Guide.START)
        }
        for ((width, height) in listOf(100 to 30, 600 to 80, 1200 to 180)) {
            val slot = p.slot(Side.TOP, hw, hh, width, height)
            val b = p.bounds(hw, hh, width, height)
            assertEquals(width, b.width); assertEquals(height, b.height)
            assertEquals(hw - width - 8, b.x)
            assertEquals(slot.y + 8.coerceAtMost(slot.height - height), b.y)
        }
    }

    @Test fun screenSnapAnchorsFollowTheNewScreenAndPanelSize() {
        val p = placement().also { it.edgeInset = 8; it.topInset = 8 }
        p.place(1610f, 525f, 1630f, 545f, hw, hh, w, h)
        assertEquals(Guide.END, p.state.guideX)
        assertEquals(Guide.CENTER, p.state.guideY)
        assertEquals(2560 - 600 - 8, p.bounds(2560, 1440, 600, 80).x)
        assertEquals((1440 - 80) / 2, p.bounds(2560, 1440, 600, 80).y)
    }
}
