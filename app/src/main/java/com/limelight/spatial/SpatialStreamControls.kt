package com.limelight.spatial

/** Owned by Game; state always comes from the existing menu/overlay controllers. */
interface SpatialStreamControls : AutoCloseable {
    fun refresh()
    fun setVisible(visible: Boolean)
}
