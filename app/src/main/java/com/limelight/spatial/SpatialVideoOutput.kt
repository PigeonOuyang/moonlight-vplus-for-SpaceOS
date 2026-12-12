package com.limelight.spatial

import android.view.Surface

/** The decoder surface is independent of the dimensions of the Android window. */
interface SpatialVideoOutput : AutoCloseable {
    val surface: Surface?

    /** Updates presentation dimensions, returning true only when the stream size changed. */
    fun updateVideoSize(width: Int, height: Int): Boolean
}
