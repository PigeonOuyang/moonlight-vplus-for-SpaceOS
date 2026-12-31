package com.limelight.spatial

import android.graphics.PixelFormat
import android.os.Bundle
import androidx.activity.ComponentActivity

/** A separate SpaceOS task/container: its system caption moves it freely in 3D. */
open class PerformanceWindowActivity : ComponentActivity() {
    private var layer: SpatialPerformanceOverlay.Layer? = null
    protected open val panelWindowId: String get() = ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(null)
        window.setFormat(PixelFormat.TRANSLUCENT)
        val key = savedInstanceState?.getString(KEY)
            ?: intent.getBundleExtra(EXTRA_DATA)?.getString(KEY)
            ?: intent.getStringExtra(KEY)
        layer = SpatialPerformanceOverlay.find(key)
        val current = layer
        if (current == null || !current.isActive || current.windowId != panelWindowId) { finish(); return }
        current.mount(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY, intent.getBundleExtra(EXTRA_DATA)?.getString(KEY)
            ?: intent.getStringExtra(KEY))
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        layer?.unmount(this, isChangingConfigurations)
        layer = null
        super.onDestroy()
    }

    companion object {
        const val ID = PerformanceOverlayWindowIds.PERFORMANCE
        const val KEY = "moonlight.performance.session"
        private const val EXTRA_DATA = "pico_os_extra_data_bundle"
    }
}
