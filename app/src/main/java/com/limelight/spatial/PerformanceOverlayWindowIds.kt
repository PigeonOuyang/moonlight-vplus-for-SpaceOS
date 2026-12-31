package com.limelight.spatial

/**
 * SpaceOS container ids for the floating performance/jitter panels. The main
 * stream keeps the original ids; each window-stream slot owns a distinct pair
 * of containers hosted in its own process.
 */
object PerformanceOverlayWindowIds {
    const val PERFORMANCE = "MoonlightPerformance"
    const val JITTER = "MoonlightJitter"

    fun performance(slot: Int?): String = scoped(PERFORMANCE, slot)
    fun jitter(slot: Int?): String = scoped(JITTER, slot)

    fun scoped(base: String, slot: Int?): String =
        if (slot == null) base else "${base}Window$slot"
}
