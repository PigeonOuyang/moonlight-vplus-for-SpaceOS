package com.limelight.spatial

/** Fits the controls beside the video without moving existing draggable panels. */
internal object StreamControlPlacement {
    fun bounds(hostHeight: Int, width: Int, height: Int, gap: Int,
        obstacles: List<PerformanceLayerPlacement.Bounds>): PerformanceLayerPlacement.Bounds {
        val centered = ((hostHeight - height) / 2).coerceAtLeast(0)
        val x = -gap - width
        val candidates = (listOf(centered, 0, (hostHeight - height).coerceAtLeast(0)) +
            obstacles.flatMap { listOf(it.y - gap - height, it.y + it.height + gap) })
            .filter { it >= 0 && it + height <= hostHeight }
            .distinct().sortedBy { kotlin.math.abs(it - centered) }
        fun clear(b: PerformanceLayerPlacement.Bounds) = obstacles.none {
            b.x < it.x + it.width + gap && b.x + b.width + gap > it.x &&
                b.y < it.y + it.height + gap && b.y + b.height + gap > it.y
        }
        candidates.map { PerformanceLayerPlacement.Bounds(x, it, width, height) }
            .firstOrNull(::clear)?.let { return it }
        // A short ultrawide window may have no spare vertical band. Keep the HUD's
        // saved position and 24dp video gap; put controls in the next outer column.
        return PerformanceLayerPlacement.Bounds(
            minOf(x, (obstacles.minOfOrNull { it.x } ?: -gap) - gap - width),
            centered, width, height)
    }
}
