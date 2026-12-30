package com.limelight.spatial

import android.app.Activity
import android.app.Application
import android.graphics.PixelFormat
import com.limelight.Game
import com.limelight.ui.StreamView
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.foundation.dsl.Placement
import androidx.compose.ui.unit.dp

object SpatialPlatform {
    fun isSpatialWindow(activity: Activity): Boolean = SpatialBuild.isSpatialPlatform()

    fun initialize(application: Application) {
        if (SpatialBuild.isSpatialPlatform()) application.launch(::moonlightWindows)
    }

    fun createOverlayHost(activity: Activity): FloatingOverlayHost? =
        if (SpatialBuild.isSpatialPlatform() && activity is Game) {
            SpatialFloatingOverlayHost(activity)
        } else null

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
    for ((id, target) in listOf(
        PerformanceWindowActivity.ID to PerformanceWindowActivity::class.java,
        JitterWindowActivity.ID to JitterWindowActivity::class.java
    )) WindowContainer(id, targetActivity = target,
        placement = {
            val request = SpatialPerformanceOverlay.launchPlacements[id]
                ?.takeIf { android.os.SystemClock.uptimeMillis() - it.created < 3000 }
            val anchor = request?.let { r -> containers.firstOrNull {
                NativeSpatialWindows.placementContainerId(it) == r.ownerId
            } }
            if (request == null || anchor == null) Placement.none() else {
                // WindowContainer can resolve after Activity.onCreate mounted the XML content.
                // Consume only here, once its actual owner proxy is available.
                SpatialPerformanceOverlay.launchPlacements.remove(id)
                com.limelight.LimeLog.info("$id placement ${request.side}, owner=${request.ownerId}")
                when (request.side) {
                    PerformanceLayerPlacement.Side.TOP -> Placement.top(anchor, 24.dp)
                    PerformanceLayerPlacement.Side.BOTTOM -> Placement.bottom(anchor, 24.dp)
                    PerformanceLayerPlacement.Side.LEFT -> Placement.left(anchor, 24.dp)
                    PerformanceLayerPlacement.Side.RIGHT -> Placement.right(anchor, 24.dp)
                }
            }
        }) {}
}
