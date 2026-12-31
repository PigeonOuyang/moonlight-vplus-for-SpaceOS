package com.limelight.spatial

import android.view.MotionEvent

/**
 * Variant-neutral handle for pulling a remote Windows window out of the primary
 * display stream (spatial variants only; other variants return null from
 * SpatialPlatform.createWindowPullOut).
 */
interface WindowPullOutHandle {
    var onBeforePullOut: (() -> Unit)?

    fun attach()

    fun detach()

    fun onTouchEvent(event: MotionEvent): Boolean
}
