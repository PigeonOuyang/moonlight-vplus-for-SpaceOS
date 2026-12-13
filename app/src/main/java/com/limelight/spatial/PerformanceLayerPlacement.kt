package com.limelight.spatial

import kotlin.math.roundToInt
import com.limelight.perfhud.PerfOverlaySnapPolicy
import com.limelight.perfhud.PerfOverlaySnapPolicy.Guide

/** Coordinates always belong to Game, including drops received by another native window. */
internal class PerformanceLayerPlacement(val gap: Int, val range: Int) {
    enum class Side { TOP, RIGHT, BOTTOM, LEFT }
    data class Bounds(val x: Int, val y: Int, val width: Int, val height: Int) {
        fun contains(px: Float, py: Float) = px >= x && py >= y && px < x + width && py < y + height
    }
    data class State(
        val side: Side = Side.TOP,
        val fraction: Float = 0.5f,
        val detached: Boolean = false,
        val freeX: Int = 0,
        val freeY: Int = 0,
        val screen: Boolean = false,
        val fractionY: Float = 0.5f,
        val guideX: Guide? = null,
        val guideY: Guide? = null
    )
    data class Preview(val state: State, val bounds: Bounds, val frame: Bounds?,
        val guideX: Int?, val guideY: Int?)
    var state = State()
    var edgeInset = 0
    var topInset = 0
    val snapDistance: Int get() = range / 2
    var lastPreview: Preview? = null
        private set
    private var origin: State? = null
    private var originBounds: Bounds? = null

    fun slot(side: Side, hostWidth: Int, hostHeight: Int, width: Int, height: Int): Bounds {
        val band = maxOf(height, range * 3)
        return when (side) {
            Side.TOP -> Bounds(0, -gap - band, hostWidth, band)
            Side.BOTTOM -> Bounds(0, hostHeight + gap, hostWidth, band)
            Side.LEFT -> Bounds(-gap - width, 0, width, hostHeight)
            Side.RIGHT -> Bounds(hostWidth + gap, 0, width, hostHeight)
        }
    }

    fun targetAt(x: Float, y: Float, hw: Int, hh: Int, w: Int, h: Int): Side? =
        Side.entries.firstOrNull { slot(it, hw, hh, w, h).contains(x, y) }

    fun bounds(hostWidth: Int, hostHeight: Int, width: Int, height: Int): Bounds {
        if (state.detached) return Bounds(state.freeX, state.freeY, width, height)
        if (state.screen) {
            val x = if (state.guideX == null) state.freeX else PerfOverlaySnapPolicy.restore(
                state.fraction, state.guideX, (hostWidth - width).coerceAtLeast(0), edgeInset, edgeInset)
            val y = if (state.guideY == null) state.freeY else PerfOverlaySnapPolicy.restore(
                state.fractionY, state.guideY, (hostHeight - height).coerceAtLeast(0), topInset, edgeInset)
            return Bounds(x, y, width, height)
        }
        val slot = slot(state.side, hostWidth, hostHeight, width, height)
        val x = PerfOverlaySnapPolicy.restore(state.fraction, state.guideX,
            (slot.width - width).coerceAtLeast(0), edgeInset, edgeInset)
        val y = PerfOverlaySnapPolicy.restore(state.fractionY, state.guideY,
            (slot.height - height).coerceAtLeast(0), topInset, edgeInset)
        return Bounds(slot.x + x, slot.y + y, width, height)
    }

    /** A larger, bounded floating area; it never changes the video viewport or container. */
    fun canvas(hw: Int, hh: Int, w: Int, h: Int): Bounds {
        val mx = maxOf(range * 8, hw / 4, w + gap + range)
        val my = maxOf(range * 8, hh / 4, h + gap + range * 3)
        return Bounds(-mx, -my, hw + mx * 2, hh + my * 2)
    }

    fun begin(hw: Int, hh: Int, w: Int, h: Int) {
        origin = state
        originBounds = bounds(hw, hh, w, h)
    }

    /** Deltas refer to pointer-down; do not accumulate coordinates from a moving source window. */
    fun move(dx: Float, dy: Float, hw: Int, hh: Int, w: Int, h: Int) {
        val b = originBounds ?: return
        place(b.x + dx, b.y + dy, b.x + dx + w / 2f, b.y + dy + h / 2f, hw, hh, w, h)
    }

    fun place(x: Float, y: Float, pointerX: Float, pointerY: Float, hw: Int, hh: Int, w: Int, h: Int) {
        lastPreview = preview(x, y, pointerX, pointerY, hw, hh, w, h)
        state = lastPreview!!.state
    }

    /** LOCATION can preview snapping without committing the drag's saved state. */
    fun preview(x: Float, y: Float, pointerX: Float, pointerY: Float,
        hw: Int, hh: Int, w: Int, h: Int): Preview {
        val side = targetAt(pointerX, pointerY, hw, hh, w, h)
        if (side != null) {
            val frame = slot(side, hw, hh, w, h)
            val maxX = (frame.width - w).coerceAtLeast(0)
            val maxY = (frame.height - h).coerceAtLeast(0)
            val sx = PerfOverlaySnapPolicy.resolve((x - frame.x).roundToInt().coerceIn(0, maxX),
                maxX, edgeInset, edgeInset, snapDistance)
            val sy = PerfOverlaySnapPolicy.resolve((y - frame.y).roundToInt().coerceIn(0, maxY),
                maxY, topInset, edgeInset, snapDistance)
            val next = State(side, if (maxX == 0) 0.5f else sx.margin.toFloat() / maxX,
                fractionY = if (maxY == 0) 0.5f else sy.margin.toFloat() / maxY,
                guideX = sx.guide, guideY = sy.guide)
            val bounds = Bounds(frame.x + sx.margin, frame.y + sy.margin, w, h)
            return Preview(next, bounds, frame, guide(sx.guide, bounds.x, w), guide(sy.guide, bounds.y, h))
        }
        val start = origin ?: state
        // The gap before an augment still belongs to the screen floating area.
        // Crossing through the video and out past its opposite augment is independent.
        val screen = pointerX >= -gap && pointerX < hw + gap && pointerY >= -gap && pointerY < hh + gap
        val area = canvas(hw, hh, w, h)
        val sx = if (screen) PerfOverlaySnapPolicy.resolve(x.roundToInt(), (hw - w).coerceAtLeast(0),
            edgeInset, edgeInset, snapDistance) else PerfOverlaySnapPolicy.Result(x.roundToInt(), null)
        val sy = if (screen) PerfOverlaySnapPolicy.resolve(y.roundToInt(), (hh - h).coerceAtLeast(0),
            topInset, edgeInset, snapDistance) else PerfOverlaySnapPolicy.Result(y.roundToInt(), null)
        val px = sx.margin.coerceIn(area.x, (area.x + area.width - w).coerceAtLeast(area.x))
        val py = sy.margin.coerceIn(area.y, (area.y + area.height - h).coerceAtLeast(area.y))
        val distances = mapOf(Side.TOP to -pointerY, Side.BOTTOM to pointerY - hh,
            Side.LEFT to -pointerX, Side.RIGHT to pointerX - hw)
        val maximum = distances.values.max()
        val direction = if (distances[start.side] == maximum) start.side else distances.maxBy { it.value }.key
        val next = if (screen) start.copy(detached = false, screen = true, freeX = px, freeY = py,
            fraction = if (hw <= w) 0.5f else (px.toFloat() / (hw - w)).coerceIn(0f, 1f),
            fractionY = if (hh <= h) 0.5f else (py.toFloat() / (hh - h)).coerceIn(0f, 1f),
            guideX = sx.guide, guideY = sy.guide)
        else start.copy(side = direction, detached = true, screen = false, freeX = px, freeY = py)
        val bounds = Bounds(px, py, w, h)
        return Preview(next, bounds, if (screen) Bounds(0, 0, hw, hh) else null,
            guide(sx.guide, px, w), guide(sy.guide, py, h))
    }

    private fun guide(value: Guide?, start: Int, size: Int): Int? = when (value) {
        Guide.START -> start
        Guide.CENTER -> start + size / 2
        Guide.END -> start + size
        null -> null
    }

    fun end() { origin = null; originBounds = null; lastPreview = null }
    fun cancel() { origin?.let { state = it }; end() }
}
