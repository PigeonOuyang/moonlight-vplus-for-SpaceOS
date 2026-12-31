package com.limelight.spatial

import android.app.Activity
import android.app.Application
import android.graphics.RectF
import android.view.View
import com.limelight.nvstream.NvConnection
import com.limelight.ui.StreamView

/** No Spatial SDK classes are loaded or packaged in the Android variants. */
object SpatialPlatform {
    fun isSpatialWindow(activity: Activity): Boolean = false

    fun initialize(application: Application) = Unit

    fun createOverlayHost(activity: Activity): FloatingOverlayHost? = null

    fun createWindowPullOut(
        activity: Activity,
        streamView: View,
        videoContentRectProvider: () -> RectF,
        connProvider: () -> NvConnection?,
        desktopSizeProvider: () -> Pair<Int, Int>?,
    ): WindowPullOutHandle? = null

    fun attachVideo(
        activity: Activity,
        streamView: StreamView,
        width: Int,
        height: Int,
        onReady: () -> Unit,
        onError: (Throwable) -> Unit,
        onOpenMenu: (() -> Unit)? = null,
    ): SpatialVideoOutput? = null
}
