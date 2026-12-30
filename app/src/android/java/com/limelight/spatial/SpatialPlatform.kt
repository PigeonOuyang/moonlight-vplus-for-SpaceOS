package com.limelight.spatial

import android.app.Activity
import android.app.Application
import com.limelight.ui.StreamView

/** No Spatial SDK classes are loaded or packaged in the Android variants. */
object SpatialPlatform {
    fun isSpatialWindow(activity: Activity): Boolean = false

    fun initialize(application: Application) = Unit

    fun createOverlayHost(activity: Activity): FloatingOverlayHost? = null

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
