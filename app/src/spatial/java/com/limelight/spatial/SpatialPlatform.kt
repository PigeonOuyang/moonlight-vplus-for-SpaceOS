package com.limelight.spatial

import android.app.Activity
import android.app.Application
import android.graphics.PixelFormat
import com.limelight.Game
import com.limelight.ui.StreamView
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.launch

object SpatialPlatform {
    fun isSpatialWindow(activity: Activity): Boolean = SpatialBuild.isSpatialPlatform()

    fun initialize(application: Application) {
        if (SpatialBuild.isSpatialPlatform()) application.launch(::moonlightWindows)
    }

    fun attachVideo(
        activity: Activity,
        streamView: StreamView,
        width: Int,
        height: Int,
        onReady: () -> Unit,
        onError: (Throwable) -> Unit,
        onOpenMenu: (() -> Unit)? = null,
    ): SpatialVideoOutput? =
        if (SpatialBuild.isSpatialPlatform()) {
            if (activity is Game) {
                // No background Drawable means Android cannot infer its opacity.
                // The original UI window still needs alpha over VideoComponent.
                activity.window.setFormat(PixelFormat.TRANSLUCENT)
            }
            SpaceOsVideoOutput(activity, streamView, width, height, onReady, onError, onOpenMenu)
        } else null
}

private fun moonlightWindows(scope: SpatialAppScope) = with(scope) {
    // Android View/XML content remains in the original activities.
    DefaultWindowContainer {}
}
