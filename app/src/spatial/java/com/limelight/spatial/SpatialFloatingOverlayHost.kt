package com.limelight.spatial

import android.app.Activity
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.limelight.LimeLog
import com.limelight.R
import com.pico.spatial.core.platform.SpatialBuild
import kotlin.math.roundToInt

/** Screen-sized Game overlay attached slightly in front of the coplanar UI plane. */
internal class SpatialFloatingOverlayHost(private val activity: Activity) : FloatingOverlayHost {
    private val decor = activity.window.decorView
    private val density = activity.resources.displayMetrics.density
    private val depth = (FLOAT_DEPTH_DP * density).roundToInt().coerceAtLeast(1)
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) sync()
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { sync() }
        override fun onViewDetachedFromWindow(v: View) { removeWindow() }
    }
    private val syncTask = Runnable { sync() }

    override fun attach(view: View): Boolean {
        if (!SpatialBuild.isSpatialPlatform()) return false
        if (this.view != null) return true
        this.view = view
        decor.addOnLayoutChangeListener(layoutListener)
        decor.addOnAttachStateChangeListener(attachListener)
        decor.post(syncTask)
        sync()
        return true
    }

    private fun sync() {
        val view = view ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        if (!decor.isAttachedToWindow || decor.windowToken == null ||
            decor.width <= 0 || decor.height <= 0) return
        try {
            val current = params
            if (current == null) {
                val next = WindowManager.LayoutParams(decor.width, decor.height,
                    WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT).apply {
                    token = decor.windowToken
                    gravity = Gravity.TOP or Gravity.LEFT
                    x = 0
                    y = 0
                    setTitle("${activity.title} · ${activity.getString(R.string.conn_establishing_title)}")
                }
                NativeSpatialWindows.applyFloatingOverlay(next, 0, 0, depth)
                activity.windowManager.addView(view, next)
                params = next
            } else if (current.width != decor.width || current.height != decor.height) {
                current.width = decor.width
                current.height = decor.height
                activity.windowManager.updateViewLayout(view, current)
            }
        } catch (error: RuntimeException) {
            LimeLog.warning("Spatial loading overlay unavailable: ${error.message}")
            removeWindow()
        }
    }

    override fun detach() {
        decor.removeOnLayoutChangeListener(layoutListener)
        decor.removeOnAttachStateChangeListener(attachListener)
        decor.removeCallbacks(syncTask)
        removeWindow()
        view = null
    }

    private fun removeWindow() {
        val view = view ?: return
        if (params != null) {
            params = null
            try {
                activity.windowManager.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
                // The host token may already have been removed by system window cleanup.
            }
        }
    }

    private companion object {
        /** Same 16dp native Z lift used by the in-screen performance HUD and control bar. */
        const val FLOAT_DEPTH_DP = 16f
    }
}
