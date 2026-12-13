package com.limelight.perfhud

import kotlin.math.abs
import kotlin.math.roundToInt

/** The upstream edge/centre rule, shared by Android touch and Spatial drag/drop. */
internal object PerfOverlaySnapPolicy {
    enum class Guide { START, CENTER, END }
    data class Result(val margin: Int, val guide: Guide?)

    fun resolve(position: Int, max: Int, startInset: Int, endInset: Int, distance: Int): Result {
        if (max <= 0) return Result(0, null)
        var margin = startInset.coerceIn(0, max)
        var guide = Guide.START
        val center = max / 2
        val end = (max - endInset).coerceIn(0, max)
        if (abs(position - center) < abs(position - margin)) {
            margin = center
            guide = Guide.CENTER
        }
        if (abs(position - end) < abs(position - margin)) {
            margin = end
            guide = Guide.END
        }
        return if (abs(position - margin) <= distance) Result(margin, guide) else Result(position, null)
    }

    fun restore(fraction: Float, guide: Guide?, max: Int, startInset: Int, endInset: Int): Int =
        when (guide) {
            Guide.START -> startInset.coerceIn(0, max)
            Guide.CENTER -> max / 2
            Guide.END -> (max - endInset).coerceIn(0, max)
            null -> (fraction.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
        }
}
