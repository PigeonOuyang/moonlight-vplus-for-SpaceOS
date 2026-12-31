package com.limelight.spatial

import android.app.Activity
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.edit
import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.perfhud.PerfOverlaySnapPolicy.Guide
import com.limelight.perfhud.PerfHudLayout
import com.limelight.perfhud.PerfHudView
import com.limelight.preferences.PerformancePreferences
import com.limelight.preferences.PreferenceConfiguration.PerfOverlayPosition
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.platform.containers.openWindowContainer
import java.lang.ref.WeakReference
import java.util.UUID
import kotlin.math.roundToInt

object SpatialPerformanceOverlay {
    private val sessions = mutableMapOf<String, WeakReference<Layer>>()
    internal enum class Panel(val prefsName: String, val windowId: String, val title: Int,
        val defaultSide: PerformanceLayerPlacement.Side) {
        PERFORMANCE("spatial_performance_overlay", PerformanceWindowActivity.ID,
            R.string.game_menu_toggle_performance_overlay, PerformanceLayerPlacement.Side.TOP),
        JITTER("spatial_jitter_monitor", JitterWindowActivity.ID,
            R.string.title_enable_jitter_monitor, PerformanceLayerPlacement.Side.LEFT);

        fun windowId(activity: Activity): String {
            val slot = WindowStreamSlots.slotOf(activity)?.plus(1)
                ?: PerformancePreferences.windowSlot(activity)
            return PerformanceOverlayWindowIds.scoped(windowId, slot)
        }
    }
    internal data class LaunchPlacement(val ownerId: Int, val side: PerformanceLayerPlacement.Side,
        val created: Long, val session: String)
    internal val launchPlacements = mutableMapOf<String, LaunchPlacement>()
    internal fun find(key: String?): Layer? = sessions[key]?.get()
    internal fun controlObstacles(activity: Activity): List<PerformanceLayerPlacement.Bounds> =
        sessions.values.mapNotNull { it.get()?.controlObstacle(activity) }
    fun attach(activity: Activity, overlay: LinearLayout): SpatialPerformanceLayer? =
        if (activity is Game && SpatialBuild.isSpatialPlatform()) Layer(activity, overlay) else null
    fun attachJitter(activity: Activity, overlay: View): SpatialPerformanceLayer? =
        if (activity is Game && SpatialBuild.isSpatialPlatform()) Layer(activity, overlay, Panel.JITTER) else null

    /** Reparents the original panel; metrics and drawing remain with its original manager. */
    internal class Layer(private val activity: Activity, private val overlay: View,
        private val panel: Panel = Panel.PERFORMANCE) : SpatialPerformanceLayer {
        internal val windowId: String = panel.windowId(activity)
        private val decor = activity.window.decorView
        private val originalParent = overlay.parent as ViewGroup
        private val originalIndex = originalParent.indexOfChild(overlay)
        private val originalParams = FrameLayout.LayoutParams(overlay.layoutParams as FrameLayout.LayoutParams)
        private val root = FrameLayout(activity)
        private val session = UUID.randomUUID().toString()
        private var floatingWindow: PerformanceWindowActivity? = null
        private var floatingSide: PerformanceLayerPlacement.Side? = null
        private var openingSide: PerformanceLayerPlacement.Side? = null
        private var opening = false
        private var programmaticClose = false
        private var floatingWidth = 0
        private var floatingHeight = 0
        private val openTimeout = Runnable {
            if (opening && floatingWindow == null && !closed) {
                opening = false
                openingSide = null
                clearLaunchPlacement()
                placement.state = placement.state.copy(detached = false, screen = false)
                persist()
                schedule()
                LimeLog.warning("Independent performance container did not open; restored augment")
            }
        }
        private val density = activity.resources.displayMetrics.density
        private val placement = PerformanceLayerPlacement(dp(24), dp(32))
        private val prefs = PerformancePreferences.spatialPrefs(activity, panel.prefsName)
        private var params: WindowManager.LayoutParams? = null
        private var visible = false
        private var locked = false
        private var closed = false
        private var custom = prefs.getBoolean("custom", false)
        private var position: PerfOverlayPosition? = prefs.getString("position", null)?.let {
            runCatching { PerfOverlayPosition.valueOf(it) }.getOrNull()
        }
        private var vertical: Boolean? = if (prefs.contains("vertical")) prefs.getBoolean("vertical", false) else null
        private var dragging = false
        private var nativeDrag: PerformanceNativeDrag? = null
        private var fallbackGuides: PerformanceNativeDrag? = null
        private var nativeAttempted = false
        override val isNativeDragActive: Boolean get() = nativeDrag != null
        private var width = 1
        private var height = 1
        private var measuredHostWidth = 0
        private var measurementDirty = true
        private var windowGeneration = 0
        override val isActive: Boolean get() = !closed
        override val isRightAligned: Boolean get() {
            val b = placement.bounds(decor.width, decor.height, width, height)
            return b.x + b.width > decor.width * 2 / 3
        }
        private val rootLayoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) schedule()
        }
        private val sync = Runnable { syncWindow() }
        private val layoutListener = View.OnLayoutChangeListener { view, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                // ViewRoot may consume isLayoutRequested before Game's coalesced update.
                // Remember size changes so a tight native window cannot become the
                // permanent wrapping constraint after metrics grow.
                if (view === overlay || view === decor) measurementDirty = true
                if (dragging && (view === decor || nativeDrag == null)) cancelDrag()
                schedule()
            }
        }

        init {
            sessions[session] = WeakReference(this)
            val side = runCatching {
                PerformanceLayerPlacement.Side.valueOf(prefs.getString("side", panel.defaultSide.name)!!)
            }.getOrDefault(panel.defaultSide)
            placement.state = PerformanceLayerPlacement.State(
                side, prefs.getFloat("fraction", 0.5f).coerceIn(0f, 1f),
                prefs.getBoolean("detached", false), prefs.getInt("x", 0), prefs.getInt("y", 0),
                prefs.getBoolean("screen", false), prefs.getFloat("fraction_y", 0.5f),
                savedGuide("guide_x"), savedGuide("guide_y")
            )
            originalParent.removeView(overlay)
            root.addView(overlay, FrameLayout.LayoutParams(originalParams.width, originalParams.height,
                Gravity.TOP or Gravity.LEFT))
            root.addOnLayoutChangeListener(rootLayoutListener)
            decor.addOnLayoutChangeListener(layoutListener)
            overlay.addOnLayoutChangeListener(layoutListener)
        }

        override fun refresh(position: PerfOverlayPosition, vertical: Boolean) {
            if (panel == Panel.JITTER) { schedule(); return }
            if (this.position != null && this.position != position) {
                cancelDrag()
                // A position setting explicitly chosen by the user also reattaches a free window.
                custom = false
                prefs.edit { clear() }
            }
            this.position = position
            this.vertical = vertical
            if (!custom) {
                val side = when {
                    position == PerfOverlayPosition.TOP -> PerformanceLayerPlacement.Side.TOP
                    position == PerfOverlayPosition.BOTTOM -> PerformanceLayerPlacement.Side.BOTTOM
                    vertical && (position == PerfOverlayPosition.TOP_LEFT || position == PerfOverlayPosition.BOTTOM_LEFT) ->
                        PerformanceLayerPlacement.Side.LEFT
                    vertical -> PerformanceLayerPlacement.Side.RIGHT
                    position == PerfOverlayPosition.BOTTOM_LEFT || position == PerfOverlayPosition.BOTTOM_RIGHT ->
                        PerformanceLayerPlacement.Side.BOTTOM
                    else -> PerformanceLayerPlacement.Side.TOP
                }
                val fraction = when (position) {
                    PerfOverlayPosition.TOP, PerfOverlayPosition.BOTTOM -> 0.5f
                    PerfOverlayPosition.TOP_LEFT -> 0f
                    PerfOverlayPosition.BOTTOM_RIGHT -> 1f
                    PerfOverlayPosition.TOP_RIGHT -> if (vertical) 0f else 1f
                    PerfOverlayPosition.BOTTOM_LEFT -> if (vertical) 1f else 0f
                }
                val fractionY = when {
                    side == PerformanceLayerPlacement.Side.TOP -> 1f
                    side == PerformanceLayerPlacement.Side.BOTTOM -> 0f
                    position == PerfOverlayPosition.TOP_LEFT || position == PerfOverlayPosition.TOP_RIGHT -> 0f
                    position == PerfOverlayPosition.BOTTOM_LEFT || position == PerfOverlayPosition.BOTTOM_RIGHT -> 1f
                    else -> 0.5f
                }
                placement.state = PerformanceLayerPlacement.State(side, fraction, fractionY = fractionY,
                    guideX = initialGuide(fraction), guideY = initialGuide(fractionY))
            }
            schedule()
        }

        override fun setVisible(visible: Boolean) {
            this.visible = visible
            if (!visible) {
                cancelDrag()
                removeWindow()
            } else schedule()
        }

        override fun setLocked(locked: Boolean) {
            if (locked && dragging) cancelDrag()
            if (this.locked == locked) return
            this.locked = locked
            floatingWindow?.let { applyFloatingInput(it) }
            schedule()
        }

        override fun beginDrag() {
            if (locked || closed) return
            configureSnapping()
            nativeAttempted = false
            dragging = true
            placement.begin(decor.width, decor.height, width, height)
        }

        override fun startNativeDrag(x: Float, y: Float): Boolean {
            if (!dragging || locked || closed || nativeAttempted) return false
            nativeAttempted = true
            val drag = PerformanceNativeDrag(activity, overlay, root, session, placement, width, height) { success ->
                val failedToStart = nativeDrag?.started != true
                nativeDrag = null
                if (success) endDrag() else {
                    // Rejected API startup leaves touch dispatch alive: subsequent moves use the
                    // original fallback. A started native drag owns its own cancel/rollback.
                    if (!failedToStart) {
                        dragging = false
                        placement.cancel()
                    }
                    schedule()
                }
            }
            nativeDrag = drag
            return drag.start(x, y)
        }

        override fun dragBy(dx: Float, dy: Float) {
            if (!dragging || locked || closed) return
            placement.move(dx, dy, decor.width, decor.height, width, height)
            val cue = fallbackGuides ?: PerformanceNativeDrag(activity, overlay, root, session,
                placement, width, height) {}.takeIf { it.prepare(0f, 0f) }?.also { fallbackGuides = it }
            placement.lastPreview?.let { cue?.showPreview(it) }
            schedule()
        }

        override fun endDrag() {
            if (!dragging) return
            dragging = false
            placement.end()
            clearFallbackGuides()
            custom = true
            persist()
            if (visible && !closed) {
                overlay.clearAnimation()
                overlay.alpha = 1f
                overlay.visibility = View.VISIBLE
                overlay.invalidate()
            }
            schedule()
        }

        private fun persist() {
            val s = placement.state
            prefs.edit {
                putBoolean("custom", custom)
                putString("side", s.side.name)
                putFloat("fraction", s.fraction)
                putFloat("fraction_y", s.fractionY)
                putString("guide_x", s.guideX?.name)
                putString("guide_y", s.guideY?.name)
                putBoolean("detached", s.detached)
                putBoolean("screen", s.screen)
                putInt("x", s.freeX)
                putInt("y", s.freeY)
                putString("position", position?.name)
                putBoolean("vertical", vertical == true)
            }
        }

        override fun cancelDrag() {
            clearFallbackGuides()
            nativeDrag?.let { it.cancel(); nativeDrag = null }
            // A closing free host or lock can cancel the original touch fallback too.
            // Restore the source even when native callbacks have already ended dragging.
            overlay.clearAnimation()
            overlay.alpha = 1f
            if (!dragging) return
            dragging = false
            placement.cancel()
            schedule()
        }

        override fun reset() {
            cancelDrag()
            custom = false
            prefs.edit { clear() }
            if (panel == Panel.JITTER) {
                placement.state = PerformanceLayerPlacement.State(side = panel.defaultSide)
                schedule()
                return
            }
            refresh(position ?: PerfOverlayPosition.TOP, vertical == true)
        }

        private fun dp(value: Int) = (value * density).roundToInt()
        private fun initialGuide(fraction: Float) = when (fraction) {
            0f -> Guide.START
            1f -> Guide.END
            else -> Guide.CENTER
        }
        private fun savedGuide(key: String): Guide? = prefs.getString(key, null)?.let {
            runCatching { Guide.valueOf(it) }.getOrNull()
        }
        private fun configureSnapping() {
            placement.edgeInset = if (panel == Panel.PERFORMANCE &&
                (activity as Game).prefConfig.perfOverlayStyle.isHud) dp(8) else 0
            placement.topInset = if (overlay.findViewById<PerfHudView>(R.id.perfHud)?.hudLayout == PerfHudLayout.BAR)
                0 else placement.edgeInset
        }
        private fun clearFallbackGuides() { fallbackGuides?.cancel(); fallbackGuides = null }
        private fun schedule() {
            if (closed) return
            // Coalesce metrics/style/layout/pointer changes into one update per display frame.
            decor.removeCallbacks(sync)
            decor.postOnAnimation(sync)
        }

        private fun syncWindow() {
            if (closed || !visible || !decor.isAttachedToWindow || activity.isFinishing ||
                activity.isDestroyed || decor.width <= 0 || decor.height <= 0) return
            if (nativeDrag != null) return
            configureSnapping()
            if (measurementDirty || overlay.isLayoutRequested || measuredHostWidth != decor.width) {
                overlay.measure(
                    if (originalParams.width > 0)
                        View.MeasureSpec.makeMeasureSpec(originalParams.width, View.MeasureSpec.EXACTLY)
                    else View.MeasureSpec.makeMeasureSpec(decor.width, View.MeasureSpec.AT_MOST),
                    if (originalParams.height > 0)
                        View.MeasureSpec.makeMeasureSpec(originalParams.height, View.MeasureSpec.EXACTLY)
                    else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                width = overlay.measuredWidth.coerceAtLeast(1)
                height = overlay.measuredHeight.coerceAtLeast(1)
                measuredHostWidth = decor.width
                measurementDirty = false
            }
            if (placement.state.detached && !dragging) {
                if (floatingWindow != null) {
                    if (floatingSide == placement.state.side) {
                        resizeFloating()
                        return
                    }
                    // Placement is evaluated when the SDK opens the container. A drop
                    // to another side must update the real host, not only saved coordinates.
                    closeFloating()
                }
                if (!opening) openFloating()
                // Keep the existing layer until the independent container is ready.
                // This also leaves a valid pointer target throughout handoff.
            } else if (!dragging && (floatingWindow != null || opening)) {
                closeFloating()
            }
            // Preview uses the same HUD; an independent Activity is created only on release.
            if (dragging && floatingWindow != null) return
            val b = placement.bounds(decor.width, decor.height, width, height)
            val inAugment = !placement.state.detached && !placement.state.screen
            // Drop slots belong to the temporary drag receiver, never to the persistent HUD's hit box.
            val windowBounds = b
            val child = overlay.layoutParams as FrameLayout.LayoutParams
            val childGravity = Gravity.LEFT or Gravity.TOP
            if (child.gravity != childGravity || child.leftMargin != 0 || child.topMargin != 0 ||
                child.rightMargin != 0 || child.bottomMargin != 0) {
                child.gravity = childGravity
                child.leftMargin = 0; child.topMargin = 0; child.rightMargin = 0; child.bottomMargin = 0
                overlay.layoutParams = child
            }
            val old = params
            if (old != null && root.parent != null && lastBounds == windowBounds && attached == inAugment &&
                (old.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) == locked) return
            // Fresh attributes are essential: applying null augment properties to reused
            // LayoutParams leaves the framework's old anchor/offset behind.
            val next = WindowManager.LayoutParams(windowBounds.width, windowBounds.height,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    (if (locked) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
                PixelFormat.TRANSLUCENT).apply {
                token = decor.windowToken
                gravity = Gravity.TOP or Gravity.LEFT
                x = windowBounds.x
                y = windowBounds.y
                setTitle("${activity.title} · ${activity.getString(panel.title)}")
            }
            if (inAugment) {
                NativeSpatialWindows.applyPerformance(next, true, windowBounds.x, windowBounds.y)
                next.x = 0; next.y = 0
            } else NativeSpatialWindows.applyPerformanceCanvas(next, windowBounds.x, windowBounds.y, dp(16))
            try {
                if (old == null || root.parent == null) {
                    activity.windowManager.addView(root, next)
                    windowGeneration++
                } else if (attached != inAugment) {
                    // Extension augments and decoupled screen attachments have different native
                    // registration. Re-register this HUD root instead of mutating that identity.
                    // Game and its video Surface are never removed.
                    activity.windowManager.removeViewImmediate(root)
                    params = null
                    activity.windowManager.addView(root, next)
                    windowGeneration++
                    LimeLog.info("Performance window mode ${if (attached) "augment" else "screen"} -> " +
                        "${if (inAugment) "augment" else "screen"}, generation=$windowGeneration, " +
                        "bounds=$windowBounds, alpha=${overlay.alpha}, visible=${overlay.visibility}")
                } else if (old.width != next.width || old.height != next.height ||
                    old.x != next.x || old.y != next.y || old.flags != next.flags ||
                    attached != inAugment ||
                    lastBounds != windowBounds) {
                    activity.windowManager.updateViewLayout(root, next)
                } else return
                params = next
                attached = inAugment
                lastBounds = windowBounds
                (activity as? Game)?.refreshSpatialStreamControls()
            } catch (error: RuntimeException) {
                LimeLog.warning("Spatial performance window unavailable: ${error.message}")
                close()
            }
        }

        private var attached = true
        private var lastBounds: PerformanceLayerPlacement.Bounds? = null
        internal fun controlObstacle(owner: Activity): PerformanceLayerPlacement.Bounds? =
            lastBounds?.takeIf { activity === owner && visible && !closed && root.parent != null &&
                floatingWindow == null && it.x < 0 }
        private fun removeWindow() {
            closeFloating()
            removeAugment()
        }

        private fun removeAugment() {
            if (params == null) return
            try { activity.windowManager.removeViewImmediate(root) } catch (_: IllegalArgumentException) {}
            params = null
            (activity as? Game)?.refreshSpatialStreamControls()
        }

        private fun openFloating() {
            opening = true
            openingSide = placement.state.side
            launchPlacements[windowId] = LaunchPlacement(NativeSpatialWindows.performanceOwnerId(activity),
                placement.state.side, android.os.SystemClock.uptimeMillis(), session)
            // Opening another Activity ends the current Android pointer dispatch.
            // Commit the boundary transition before Game.onPause cancels its gestures.
            dragging = false
            placement.end()
            custom = true
            persist()
            decor.postDelayed(openTimeout, 3000)
            try {
                // The named SDK path evaluates Placement and passes it to SpaceOS.
                // A plain startActivity only reads manifest metadata and loses that placement.
                activity.openWindowContainer(windowId,
                    null, Bundle().apply { putString(PerformanceWindowActivity.KEY, session) })
            } catch (error: RuntimeException) {
                opening = false
                openingSide = null
                clearLaunchPlacement()
                decor.removeCallbacks(openTimeout)
                placement.state = placement.state.copy(detached = false, screen = false)
                persist()
                schedule()
                LimeLog.warning("Independent performance window unavailable: ${error.message}")
            }
        }

        internal fun mount(window: PerformanceWindowActivity) {
            if (closed || !visible || !placement.state.detached) { window.finish(); return }
            val previous = floatingWindow
            if (previous != null && previous !== window && !previous.isChangingConfigurations) {
                // A duplicate/late host must not steal the panel and leave the live host blank.
                window.finish()
                return
            }
            decor.removeCallbacks(openTimeout)
            opening = false
            removeAugment()
            (root.parent as? ViewGroup)?.removeView(root)
            floatingWindow = window
            floatingSide = openingSide ?: placement.state.side
            openingSide = null
            window.title = "${activity.title} · ${activity.getString(panel.title)}"
            window.setContentView(root)
            applyFloatingInput(window)
            floatingWidth = 0
            floatingHeight = 0
            resizeFloating()
            schedule()
        }

        private fun resizeFloating() {
            val window = floatingWindow ?: return
            val floatingDecor = window.window.decorView
            // Framework initialization still applies its default boundary during onCreate.
            // Wait for attachment, then confirm the actual result before caching a resize.
            if (!floatingDecor.isAttachedToWindow) return
            if (floatingWidth == width && floatingHeight == height &&
                floatingDecor.width == width && floatingDecor.height == height) return
            // The native container may have a system minimum size. Its Android
            // content window still follows the original HUD, without a blank canvas.
            window.window.setLayout(width, height)
            // Resize the independent container, leaving Game's video window untouched.
            if (NativeSpatialWindows.resizePerformanceWindow(window, width, height)) {
                floatingWidth = width
                floatingHeight = height
            }
        }

        private fun applyFloatingInput(window: PerformanceWindowActivity) {
            if (locked) window.window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            else window.window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        }

        internal fun unmount(window: PerformanceWindowActivity, recreating: Boolean) {
            if (floatingWindow !== window) return
            val previousSide = floatingSide
            // Closing/recreating an independent Activity does not necessarily deliver
            // DRAG_ENDED. Remove its global receiver before detaching the source.
            cancelDrag()
            (root.parent as? ViewGroup)?.removeView(root)
            floatingWindow = null
            floatingSide = null
            if (!closed && recreating) {
                // Android is already creating the replacement. Do not open a second
                // SDK host if Game's next display frame arrives before onCreate.
                opening = true
                openingSide = previousSide
                decor.removeCallbacks(openTimeout)
                decor.postDelayed(openTimeout, 3000)
            } else if (!closed && !programmaticClose) {
                placement.state = placement.state.copy(detached = false)
                persist()
                schedule()
            }
        }

        private fun closeFloating() {
            decor.removeCallbacks(openTimeout)
            clearLaunchPlacement()
            opening = false
            openingSide = null
            floatingSide = null
            val window = floatingWindow ?: return
            floatingWindow = null
            (root.parent as? ViewGroup)?.removeView(root)
            programmaticClose = true
            window.finish()
            programmaticClose = false
        }

        private fun clearLaunchPlacement() {
            if (launchPlacements[windowId]?.session == session)
                launchPlacements.remove(windowId)
        }

        override fun close() {
            if (closed) return
            cancelDrag()
            closed = true
            sessions.remove(session)
            decor.removeCallbacks(sync)
            decor.removeOnLayoutChangeListener(layoutListener)
            overlay.removeOnLayoutChangeListener(layoutListener)
            root.removeOnLayoutChangeListener(rootLayoutListener)
            removeWindow()
            root.removeView(overlay)
            originalParent.addView(overlay, originalIndex.coerceAtMost(originalParent.childCount), originalParams)
        }
    }
}
