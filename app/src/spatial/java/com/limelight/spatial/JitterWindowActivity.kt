package com.limelight.spatial

/** Separate task and container so both monitoring panels can float at the same time. */
open class JitterWindowActivity : PerformanceWindowActivity() {
    override val panelWindowId: String get() = ID

    companion object { const val ID = PerformanceOverlayWindowIds.JITTER }
}
