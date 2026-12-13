package com.limelight.ui

import android.app.Activity
import android.os.Build
import com.limelight.LimeLog
import java.util.function.Consumer

/** Android window background blur; the caller supplies a translucent window and its tint. */
class WindowBackgroundBlurController(
    private val activity: Activity,
    private val radiusPixels: () -> Int,
) {
    private var active = false
    private var listening = false
    private var appliedRadius = -1
    private val enabledListener = Consumer<Boolean> { enabled ->
        if (active) {
            update()
            LimeLog.info("Android window blur: requested=$appliedRadius px, systemEnabled=$enabled")
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        active = true
        if (!listening) {
            try {
                activity.windowManager.addCrossWindowBlurEnabledListener(
                    activity.mainExecutor, enabledListener)
                listening = true
            } catch (error: RuntimeException) {
                LimeLog.warning("Window blur listener unavailable: ${error.javaClass.simpleName}")
            }
        }
        update()
    }

    fun update() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !active ||
            activity.isFinishing || activity.isDestroyed) return
        val radius = radiusPixels().coerceAtLeast(0)
        if (radius == appliedRadius) return
        // Keep the requested radius when system blur is disabled. Android owns
        // its effective radius and can enable it later without changing the tint.
        activity.window.setBackgroundBlurRadius(radius)
        appliedRadius = radius
        LimeLog.info("Android window blur: requested=$radius px, " +
            "systemEnabled=${activity.windowManager.isCrossWindowBlurEnabled}")
    }

    fun stop() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        active = false
        if (listening) {
            try {
                activity.windowManager.removeCrossWindowBlurEnabledListener(enabledListener)
            } catch (error: RuntimeException) {
                LimeLog.warning("Window blur listener cleanup: ${error.javaClass.simpleName}")
            }
            listening = false
        }
        if (!activity.isDestroyed) activity.window.setBackgroundBlurRadius(0)
        appliedRadius = 0
    }
}
