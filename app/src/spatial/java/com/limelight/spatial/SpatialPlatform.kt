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
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.dp

object SpatialPlatform {
    fun isSpatialWindow(activity: Activity): Boolean = SpatialBuild.isSpatialPlatform()

    fun initialize(application: Application) {
        WindowStreamSlots.initialize(application)
        if (SpatialBuild.isSpatialPlatform()) application.launch(::moonlightWindows)
    }

    fun createOverlayHost(activity: Activity): FloatingOverlayHost? =
        if (SpatialBuild.isSpatialPlatform() && activity is Game) {
            SpatialFloatingOverlayHost(activity)
        } else null

    fun createWindowPullOut(
        activity: Activity,
        streamView: android.view.View,
        videoContentRectProvider: () -> android.graphics.RectF,
        connProvider: () -> com.limelight.nvstream.NvConnection?,
        desktopSizeProvider: () -> Pair<Int, Int>?,
    ): WindowPullOutHandle? =
        if (SpatialBuild.isSpatialPlatform() && activity is Game) {
            WindowPullOutController(
                activity = activity,
                streamView = streamView,
                videoContentRectProvider = videoContentRectProvider,
                connProvider = connProvider,
                desktopSizeProvider = desktopSizeProvider,
            )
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
    val overlayContainers = mutableListOf<Pair<String, Class<out ComponentActivity>>>().apply {
        add(PerformanceWindowActivity.ID to PerformanceWindowActivity::class.java)
        add(JitterWindowActivity.ID to JitterWindowActivity::class.java)
        WindowStreamSlots.activityClasses.indices.forEach { index ->
            val slot = index + 1
            add(PerformanceOverlayWindowIds.performance(slot) to windowPerformanceActivityClasses[index])
            add(PerformanceOverlayWindowIds.jitter(slot) to windowJitterActivityClasses[index])
        }
    }
    for ((id, target) in overlayContainers) WindowContainer(id, targetActivity = target,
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
    WindowStreamSlots.containerIds.forEachIndexed { slot, id ->
        WindowContainer(
            id,
            targetActivity = WindowStreamSlots.activityClasses[slot],
            placement = {
                // The launcher stores the requested host-relative placement for this
                // slot right before opening the container. Consume it only when the
                // owner container proxy is actually available.
                val request = WindowStreamPlacementStore.take(slot)
                val anchor = request?.let { r ->
                    containers.firstOrNull {
                        NativeSpatialWindows.placementContainerId(it) == r.ownerContainerId
                    }
                }
                if (request == null || anchor == null) Placement.none() else {
                    com.limelight.LimeLog.info("$id placement ${request.side}, owner=${request.ownerContainerId}")
                    when (request.side) {
                        WindowStreamSide.TOP -> Placement.top(anchor, request.distanceDp.dp)
                        WindowStreamSide.BOTTOM -> Placement.bottom(anchor, request.distanceDp.dp)
                        WindowStreamSide.LEFT -> Placement.left(anchor, request.distanceDp.dp)
                        WindowStreamSide.RIGHT -> Placement.right(anchor, request.distanceDp.dp)
                    }
                }
            }
        ) {}
    }
}
