package com.limelight.spatial

import com.limelight.spatial.WindowPullOutLogic.Bounds
import com.limelight.spatial.WindowPullOutLogic.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPullOutLogicTest {
    private fun window(
        id: Long,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        visible: Boolean = true,
        minimized: Boolean = false,
        title: String = "Window $id",
    ) = HostWindowInfo(
        id = id,
        title = title,
        processName = "app.exe",
        className = "AppWindow",
        x = x,
        y = y,
        width = width,
        height = height,
        clientX = x,
        clientY = y + 36,
        clientWidth = width,
        clientHeight = height - 36,
        visible = visible,
        minimized = minimized,
    )

    @Test
    fun onlyPrimaryDisplayStreamsAllowPullOut() {
        assertTrue(WindowPullOutLogic.allowsPullOut(windowStreamIntent = false))
        assertFalse(WindowPullOutLogic.allowsPullOut(windowStreamIntent = true))
    }

    @Test
    fun titleBarHitCoversTopStripButNotContentOrCaptionButtons() {
        val w = window(1, 100, 50, 800, 600)
        assertTrue(WindowPullOutLogic.isTitleBarHit(w, 400f, 50f))
        assertTrue(WindowPullOutLogic.isTitleBarHit(w, 400f, 85f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 400f, 86f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 400f, 300f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 99f, 60f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 900f, 60f))
        // Caption buttons start at 100 + 800 - 138 = 762 on the right of the title bar.
        assertTrue(WindowPullOutLogic.isTitleBarHit(w, 761f, 60f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 762f, 60f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w, 870f, 60f))
        // Hidden or minimized windows are never drag sources.
        assertFalse(WindowPullOutLogic.isTitleBarHit(w.copy(visible = false), 400f, 60f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(w.copy(minimized = true), 400f, 60f))
    }

    @Test
    fun narrowAndShortWindowsKeepTitleBarGeometryInsideTheirBounds() {
        val narrow = window(2, 100, 50, 200, 120)
        // Caption zone shrinks to 45% of a 200px window (90px): 100 + 200 - 90 = 210.
        assertTrue(WindowPullOutLogic.isTitleBarHit(narrow, 209f, 60f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(narrow, 210f, 60f))

        val shortWindow = window(3, 0, 0, 300, 20)
        // Title strip clamps to the 20px height and caption zone to 135px (45% of 300).
        assertTrue(WindowPullOutLogic.isTitleBarHit(shortWindow, 100f, 19f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(shortWindow, 100f, 20f))
    }

    @Test
    fun zOrderPicksTopMostTitleBarAndBlocksOccludedWindows() {
        val top = window(1, 100, 100, 400, 300)
        // Bottom window's title bar (y 180..216) is occluded by the top window's client area.
        val bottom = window(2, 50, 180, 700, 300)
        val windows = listOf(top, bottom)

        assertEquals(
            1L,
            WindowPullOutLogic.findTitleBarWindow(windows, 200f, 110f)?.id ?: -1L,
        )
        // Press on the top window's client area: the occluded window must not become a candidate.
        assertNull(WindowPullOutLogic.findTitleBarWindow(windows, 200f, 200f))
        // Press outside the top window but on the bottom window's title bar.
        assertEquals(
            2L,
            WindowPullOutLogic.findTitleBarWindow(windows, 60f, 190f)?.id ?: -1L,
        )
        // Minimized or invisible windows are skipped in favor of the next z-order entry.
        assertEquals(
            2L,
            WindowPullOutLogic.findTitleBarWindow(listOf(top.copy(minimized = true), bottom), 200f, 200f)?.id ?: -1L,
        )
        assertEquals(
            2L,
            WindowPullOutLogic.findTitleBarWindow(listOf(top.copy(visible = false), bottom), 200f, 200f)?.id ?: -1L,
        )
        assertNull(WindowPullOutLogic.findTitleBarWindow(emptyList(), 200f, 200f))
    }

    @Test
    fun pullBandTriggersNearAnyEdgeOrBeyondThePicture() {
        val content = Bounds(0f, 0f, 1920f, 1080f)
        assertFalse(WindowPullOutLogic.isInPullBand(960f, 540f, content, 40f))
        assertFalse(WindowPullOutLogic.isInPullBand(41f, 540f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(40f, 540f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(1920f - 40f, 540f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(960f, 40f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(960f, 1040f, content, 40f))
        // Already outside the picture.
        assertTrue(WindowPullOutLogic.isInPullBand(-5f, 540f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(1930f, 540f, content, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(960f, 1100f, content, 40f))
        // Letterboxed picture: the content origin shifts the band.
        val letterboxed = Bounds(100f, 50f, 2020f, 1130f)
        assertTrue(WindowPullOutLogic.isInPullBand(130f, 500f, letterboxed, 40f))
        assertFalse(WindowPullOutLogic.isInPullBand(200f, 500f, letterboxed, 40f))
        assertFalse(WindowPullOutLogic.isInPullBand(960f, 500f, letterboxed, 40f))
        assertTrue(WindowPullOutLogic.isInPullBand(960f, 20f, letterboxed, 40f))
        // Degenerate content never triggers.
        assertFalse(WindowPullOutLogic.isInPullBand(0f, 0f, Bounds(0f, 0f, 0f, 0f), 40f))
    }

    @Test
    fun slopMustBeExceededBeforePullingOut() {
        assertFalse(WindowPullOutLogic.movedBeyondSlop(100f, 100f, 103f, 104f, 10f))
        assertTrue(WindowPullOutLogic.movedBeyondSlop(100f, 100f, 106f, 108f, 10f))
        assertTrue(WindowPullOutLogic.movedBeyondSlop(100f, 100f, 100f, 110f, 10f))
    }

    @Test
    fun dropOutsideMapsSideAndDistanceInDp() {
        val content = Bounds(0f, 0f, 1000f, 500f)
        val right = WindowPullOutLogic.resolveDrop(1050f, 250f, content, 2f)!!
        assertEquals(WindowStreamSide.RIGHT, right.side)
        assertEquals(25, right.distanceDp)

        val left = WindowPullOutLogic.resolveDrop(-100f, 250f, content, 2f)!!
        assertEquals(WindowStreamSide.LEFT, left.side)
        assertEquals(50, left.distanceDp)

        // 20px above the top edge is 10dp at density 2: clamped to the minimum gap.
        val top = WindowPullOutLogic.resolveDrop(500f, -20f, content, 2f)!!
        assertEquals(WindowStreamSide.TOP, top.side)
        assertEquals(16, top.distanceDp)

        val bottom = WindowPullOutLogic.resolveDrop(500f, 560f, content, 2f)!!
        assertEquals(WindowStreamSide.BOTTOM, bottom.side)
        assertEquals(30, bottom.distanceDp)

        // Diagonal drops pick the edge the pointer left furthest behind: 60px bottom vs 50px right.
        val towardBottom = WindowPullOutLogic.resolveDrop(1050f, 560f, content, 2f)!!
        assertEquals(WindowStreamSide.BOTTOM, towardBottom.side)
        assertEquals(30, towardBottom.distanceDp)

        // 100px right vs 50px bottom.
        val towardRight = WindowPullOutLogic.resolveDrop(1100f, 550f, content, 2f)!!
        assertEquals(WindowStreamSide.RIGHT, towardRight.side)
        assertEquals(50, towardRight.distanceDp)

        // Drops inside the picture or exactly on its border cancel the pull-out.
        assertNull(WindowPullOutLogic.resolveDrop(500f, 250f, content, 2f))
        assertNull(WindowPullOutLogic.resolveDrop(1000f, 250f, content, 2f))
        assertNull(WindowPullOutLogic.resolveDrop(500f, 500f, content, 2f))

        // Density converts pixels to dp.
        assertEquals(100, WindowPullOutLogic.resolveDrop(1100f, 250f, content, 1f)!!.distanceDp)

        // Letterboxed content: distances are measured from the real picture edge.
        val letterboxed = Bounds(100f, 100f, 1100f, 600f)
        val letterboxedLeft = WindowPullOutLogic.resolveDrop(80f, 300f, letterboxed, 2f)!!
        assertEquals(WindowStreamSide.LEFT, letterboxedLeft.side)
        assertEquals(16, letterboxedLeft.distanceDp)

        assertNull(WindowPullOutLogic.resolveDrop(500f, 250f, Bounds(0f, 0f, 0f, 0f), 2f))
        assertNull(WindowPullOutLogic.resolveDrop(1050f, 250f, content, 0f))
    }

    @Test
    fun titleBarHeightAndCaptionZoneFollowHostClientOffset() {
        // At 150% DPI a standard title bar reports a taller client_y offset.
        val scaled = window(9, 100, 50, 800, 600).copy(clientY = 50 + 48)
        assertTrue(WindowPullOutLogic.isTitleBarHit(scaled, 200f, 50f + 47f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(scaled, 200f, 50f + 48f))
        // Caption zone scales with the title bar height: 138 * 48 / 36 = 184px.
        assertTrue(WindowPullOutLogic.isTitleBarHit(scaled, 100f + 800f - 184f - 1f, 70f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(scaled, 100f + 800f - 184f, 70f))
        // Missing client geometry falls back to the default strip height.
        val noClient = window(10, 100, 50, 800, 600).copy(clientY = 50)
        assertTrue(WindowPullOutLogic.isTitleBarHit(noClient, 200f, 50f + 35f))
        assertFalse(WindowPullOutLogic.isTitleBarHit(noClient, 200f, 50f + 36f))
    }

    @Test
    fun pullOutOnlyStartsWhenDraggingOutwardPastThePicture() {
        val content = Bounds(0f, 0f, 1000f, 600f)
        val slop = 16f

        // Dragging away from the top edge (moving a maximized window down) must not trigger.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(400f, 12f, 400f, 60f, content, slop))
        // Sliding horizontally along the top edge must not trigger the top pull-out.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(400f, 12f, 460f, 12f, content, slop))
        // Moving inward from the left/top edge band must not trigger.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(12f, 300f, 80f, 300f, content, slop))
        // Moving a window up to the inside edge (for example Windows snap) must not trigger.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(500f, 300f, 999f, 300f, content, slop))
        assertNull(WindowPullOutLogic.shouldBeginPullOut(500f, 300f, 500f, 1f, content, slop))
        // A normal move inside the picture never triggers.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(500f, 300f, 560f, 300f, content, slop))

        // Dragging out beyond any of the four edges triggers that side.
        assertEquals(
            WindowStreamSide.TOP,
            WindowPullOutLogic.shouldBeginPullOut(400f, 60f, 400f, -10f, content, slop),
        )
        assertEquals(
            WindowStreamSide.LEFT,
            WindowPullOutLogic.shouldBeginPullOut(100f, 300f, -10f, 300f, content, slop),
        )
        assertEquals(
            WindowStreamSide.BOTTOM,
            WindowPullOutLogic.shouldBeginPullOut(500f, 560f, 500f, 620f, content, slop),
        )
        assertEquals(
            WindowStreamSide.RIGHT,
            WindowPullOutLogic.shouldBeginPullOut(900f, 300f, 1050f, 300f, content, slop),
        )
        // Exact boundary coordinates (clipped touch events) also trigger when pushed outward.
        assertEquals(
            WindowStreamSide.RIGHT,
            WindowPullOutLogic.shouldBeginPullOut(500f, 300f, 1000f, 300f, content, slop),
        )
        // Movement inside touch slop never triggers.
        assertNull(WindowPullOutLogic.shouldBeginPullOut(990f, 300f, 998f, 300f, content, slop))
    }

    @Test
    fun videoFractionAndHostMappingRespectLetterbox() {
        val content = Bounds(0f, 108f, 1920f, 1188f)
        val center = WindowPullOutLogic.videoFraction(960f, 648f, content)!!
        assertEquals(0.5f, center.x, 0.0001f)
        assertEquals(0.5f, center.y, 0.0001f)

        val host = WindowPullOutLogic.toHost(960f, 648f, content, 1920, 1080)!!
        assertEquals(960f, host.x, 0.0001f)
        assertEquals(540f, host.y, 0.0001f)

        // The picture's top-left maps to desktop (0,0), not to the letterbox origin.
        val origin = WindowPullOutLogic.toHost(0f, 108f, content, 2560, 1440)!!
        assertEquals(0f, origin.x, 0.0001f)
        assertEquals(0f, origin.y, 0.0001f)

        val lowerRight = WindowPullOutLogic.toHost(1920f, 1188f, content, 2560, 1440)
        assertNull(lowerRight)

        // Points in the black bars or outside are rejected.
        assertNull(WindowPullOutLogic.videoFraction(960f, 50f, content))
        assertNull(WindowPullOutLogic.videoFraction(960f, 648f, Bounds(0f, 0f, 0f, 0f)))
        assertNull(WindowPullOutLogic.toHost(Point(0.5f, 0.5f), 0, 1080))
        assertNull(WindowPullOutLogic.toHost(Point(0.5f, 0.5f), 1920, 0))
    }

    @Test
    fun titleBarWindowHitRequiresSameDesktopMappingAsDownPoint() {
        // 2560x1440 desktop shown inside a 1280x720 stream picture.
        val content = Bounds(0f, 0f, 1280f, 720f)
        val windows = listOf(window(7, 1000, 100, 800, 600))
        // Press near the top-left of the window's title bar in view pixels.
        val host = WindowPullOutLogic.toHost(510f, 55f, content, 2560, 1440)!!
        assertEquals(1020f, host.x, 0.0001f)
        assertEquals(110f, host.y, 0.0001f)
        assertEquals(7L, WindowPullOutLogic.findTitleBarWindow(windows, host.x, host.y)?.id ?: -1L)
        // Press on the window's client area maps to the same window but no title bar hit.
        val client = WindowPullOutLogic.toHost(510f, 150f, content, 2560, 1440)!!
        assertNull(WindowPullOutLogic.findTitleBarWindow(windows, client.x, client.y))
    }
}
