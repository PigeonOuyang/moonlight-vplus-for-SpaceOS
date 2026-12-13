package com.limelight.spatial

import com.limelight.preferences.PreferenceConfiguration

/** Owns presentation only; metrics, settings and HUD gestures remain in the original manager. */
interface SpatialPerformanceLayer : AutoCloseable {
    val isActive: Boolean
    val isRightAligned: Boolean
    fun refresh(position: PreferenceConfiguration.PerfOverlayPosition, vertical: Boolean)
    fun setVisible(visible: Boolean)
    fun setLocked(locked: Boolean)
    fun beginDrag()
    val isNativeDragActive: Boolean
    fun startNativeDrag(x: Float, y: Float): Boolean
    fun dragBy(dx: Float, dy: Float)
    fun endDrag()
    fun cancelDrag()
    fun reset()
}
