package com.limelight.spatial

import kotlin.math.roundToInt

/**
 * Pure geometry, hit-testing and drop-placement rules for pulling a remote Windows window
 * out of the primary display stream. Kept free of Android framework types so every rule is
 * covered by plain JVM unit tests.
 *
 * Coordinates:
 * - "view" points are streamView-local pixels (same space as the video content rectangle).
 * - "host" points are Windows desktop physical pixels returned by the host /windows endpoint.
 */
internal object WindowPullOutLogic {
    /** Height of the title bar drag handle in host desktop pixels. */
    const val TITLE_BAR_HEIGHT_PX = 36f

    /** Width of the minimize/maximize/close caption zone at the right of a title bar. */
    const val CAPTION_BUTTONS_WIDTH_PX = 138f

    /** Caption buttons never occupy more than this fraction of a narrow window's width. */
    private const val CAPTION_BUTTONS_MAX_FRACTION = 0.45f

    /** Smallest gap between the source stream container and a newly placed window. */
    const val MIN_PLACEMENT_GAP_DP = 16f

    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val isValid: Boolean get() = width > 0f && height > 0f

        fun contains(x: Float, y: Float): Boolean =
            x >= left && x < right && y >= top && y < bottom
    }

    data class Point(val x: Float, val y: Float)

    data class Placement(val side: WindowStreamSide, val distanceDp: Int)

    /** Only the primary-display stream can pull windows out; window streams cannot nest. */
    fun allowsPullOut(windowStreamIntent: Boolean): Boolean = !windowStreamIntent

    /**
     * Normalizes a view point to 0..1 inside the visible video content.
     * Returns null when the rect is invalid or the point lies outside the picture.
     */
    fun videoFraction(x: Float, y: Float, content: Bounds): Point? {
        if (!content.isValid || !content.contains(x, y)) return null
        return Point(
            (x - content.left) / content.width,
            (y - content.top) / content.height,
        )
    }

    /** Maps a normalized video point onto host desktop pixels (single primary monitor at 0,0). */
    fun toHost(fraction: Point, desktopWidth: Int, desktopHeight: Int): Point? {
        if (desktopWidth <= 0 || desktopHeight <= 0) return null
        return Point(fraction.x * desktopWidth, fraction.y * desktopHeight)
    }

    /** Convenience: a view point -> host desktop pixels, or null when outside the picture. */
    fun toHost(x: Float, y: Float, content: Bounds, desktopWidth: Int, desktopHeight: Int): Point? =
        videoFraction(x, y, content)?.let { toHost(it, desktopWidth, desktopHeight) }

    /** True when the press lands on the draggable title strip, not on caption buttons/content. */
    fun isTitleBarHit(window: HostWindowInfo, hostX: Float, hostY: Float): Boolean {
        if (!window.visible || window.minimized) return false
        if (window.width <= 0 || window.height <= 0) return false
        if (hostX < window.x || hostX >= window.x + window.width) return false
        if (hostY < window.y || hostY >= window.y + window.height) return false
        // client_y - y tracks the real title bar height at the host's current DPI/custom frame.
        val reportedTitleHeight = (window.clientY - window.y).toFloat()
        val baseTitleHeight = if (reportedTitleHeight > 0f) {
            reportedTitleHeight
        } else {
            TITLE_BAR_HEIGHT_PX
        }
        val titleHeight = minOf(baseTitleHeight, window.height.toFloat())
        if (hostY >= window.y + titleHeight) return false
        val buttonsScale = (titleHeight / TITLE_BAR_HEIGHT_PX).coerceAtLeast(1f)
        val buttonsWidth = minOf(
            CAPTION_BUTTONS_WIDTH_PX * buttonsScale,
            window.width * CAPTION_BUTTONS_MAX_FRACTION,
        )
        return hostX < window.x + window.width - buttonsWidth
    }

    /**
     * The host lists windows from top to bottom in z-order. The first visible, non-minimized
     * window containing the point decides the gesture: when its content area (not title bar)
     * was pressed, an occluded window underneath must not become a candidate.
     */
    fun findTitleBarWindow(windows: List<HostWindowInfo>, hostX: Float, hostY: Float): HostWindowInfo? {
        for (window in windows) {
            if (!window.visible || window.minimized) continue
            if (window.width <= 0 || window.height <= 0) continue
            val inside = hostX >= window.x && hostX < window.x + window.width &&
                hostY >= window.y && hostY < window.y + window.height
            if (!inside) continue
            return if (isTitleBarHit(window, hostX, hostY)) window else null
        }
        return null
    }

    /** True once the pointer enters the pull-out band around the video edge or leaves the video. */
    fun isInPullBand(x: Float, y: Float, content: Bounds, thresholdPx: Float): Boolean {
        if (!content.isValid) return false
        val threshold = thresholdPx.coerceAtLeast(0f)
        return x <= content.left + threshold || x >= content.right - threshold ||
            y <= content.top + threshold || y >= content.bottom - threshold
    }

    /** Side of the picture the pointer is outside of, or null while still inside the picture. */
    fun outsideSide(x: Float, y: Float, content: Bounds): WindowStreamSide? {
        if (!content.isValid) return null
        val left = content.left - x
        val right = x - content.right
        val top = content.top - y
        val bottom = y - content.bottom
        val best = maxOf(left, right, top, bottom)
        if (best <= 0f) return null
        return when {
            left >= best -> WindowStreamSide.LEFT
            right >= best -> WindowStreamSide.RIGHT
            top >= best -> WindowStreamSide.TOP
            else -> WindowStreamSide.BOTTOM
        }
    }

    private fun outwardDistance(dx: Float, dy: Float, side: WindowStreamSide): Float = when (side) {
        WindowStreamSide.LEFT -> -dx
        WindowStreamSide.RIGHT -> dx
        WindowStreamSide.TOP -> -dy
        WindowStreamSide.BOTTOM -> dy
    }

    /** Pointer movement must pass the platform touch slop before a pull-out may begin. */
    fun movedBeyondSlop(downX: Float, downY: Float, x: Float, y: Float, slopPx: Float): Boolean {
        val dx = x - downX
        val dy = y - downY
        return dx * dx + dy * dy >= slopPx * slopPx
    }

    /**
     * Decides whether the current touch movement is an intentional outward pull-out.
     * The pointer must actually reach/leave the picture boundary in the direction of the
     * drag. Movements inside the displayed desktop (moving or snapping a window within
     * the same monitor, including grabbing a maximized title bar near the top edge) never
     * trigger the native drag.
     */
    fun shouldBeginPullOut(
        downX: Float,
        downY: Float,
        x: Float,
        y: Float,
        content: Bounds,
        slopPx: Float,
    ): WindowStreamSide? {
        if (!content.isValid) return null
        if (!movedBeyondSlop(downX, downY, x, y, slopPx)) return null

        val totalDx = x - downX
        val totalDy = y - downY
        val margins = listOf(
            WindowStreamSide.LEFT to (content.left - x),
            WindowStreamSide.RIGHT to (x - content.right),
            WindowStreamSide.TOP to (content.top - y),
            WindowStreamSide.BOTTOM to (y - content.bottom),
        )
        var bestSide: WindowStreamSide? = null
        var bestScore = 0f
        for ((side, margin) in margins) {
            if (margin < 0f) continue
            val outward = outwardDistance(totalDx, totalDy, side)
            if (outward <= 0f) continue
            val score = margin + outward
            if (score > bestScore) {
                bestScore = score
                bestSide = side
            }
        }
        return bestSide
    }

    /**
     * Maps a drop point (streamView-local pixels) to the spatial [WindowStreamSide] and gap.
     * The side is the content edge the pointer left furthest behind; the gap is the outward
     * distance in dp (clamped to [MIN_PLACEMENT_GAP_DP] so the new container never overlaps
     * the source stream). Drops inside the video content return null (cancel).
     */
    fun resolveDrop(x: Float, y: Float, content: Bounds, density: Float): Placement? {
        if (!content.isValid || density <= 0f) return null
        val left = content.left - x
        val right = x - content.right
        val top = content.top - y
        val bottom = y - content.bottom
        val best = maxOf(left, right, top, bottom)
        if (best <= 0f) return null
        val side = outsideSide(x, y, content) ?: return null
        val distanceDp = (best / density).coerceAtLeast(MIN_PLACEMENT_GAP_DP).roundToInt()
        return Placement(side, distanceDp)
    }
}
