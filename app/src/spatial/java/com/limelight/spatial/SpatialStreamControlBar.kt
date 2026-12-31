package com.limelight.spatial

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.limelight.Game
import com.limelight.LimeLog
import com.limelight.R
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.ToggleIconButton
import com.pico.spatial.ui.design.ToggleIconButtonDefaults
import com.pico.spatial.ui.foundation.tooltip
import kotlin.math.roundToInt

object SpatialStreamControlBar {
    fun attach(game: Game): SpatialStreamControls? =
        if (WindowStreamContract.shouldAttachSpatialStreamControls(
                game.isWindowStream, SpatialBuild.isSpatialPlatform())) Bar(game) else null

    internal class Bar(private val game: Game) : SpatialStreamControls {
        private val decor = game.window.decorView
        private val density = game.resources.displayMetrics.density
        private fun dp(value: Int) = (value * density).roundToInt()
        private val state = mutableStateOf(State())
        private data class State(val performance: Boolean = false, val menu: Boolean = false,
            val enabled: Boolean = false)
        private var closed = false
        private var visible = true
        private var params: WindowManager.LayoutParams? = null
        private var lastBounds: PerformanceLayerPlacement.Bounds? = null
        private val root = LinearLayout(game).apply {
            orientation = LinearLayout.VERTICAL
            setViewTreeLifecycleOwner(game)
            setViewTreeSavedStateRegistryOwner(game)
        }
        private val sync = Runnable { syncWindow() }
        private val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) refresh()
        }

        init {
            addButton(R.id.spatial_stream_performance, R.drawable.ic_candy_performance,
                R.string.game_menu_toggle_performance_overlay, true) { game.toggleSpatialPerformanceOverlay() }
            addButton(R.id.spatial_stream_menu, R.drawable.ic_menu_stylish,
                R.string.spatial_open_stream_menu, true) { game.toggleSpatialGameMenu() }
            addButton(R.id.spatial_stream_quit, R.drawable.ic_candy_quit,
                R.string.game_menu_disconnect_and_quit, false) { game.quitFromSpatialControls() }
            decor.addOnLayoutChangeListener(layoutListener)
            refresh()
        }

        private fun addButton(id: Int, icon: Int, label: Int, toggle: Boolean, action: () -> Unit) {
            val text = game.getString(label).trim()
            val click = { if (!closed && visible && !game.isFinishing && !game.isDestroyed) action() }
            val view = ComposeView(game).apply {
                this.id = id
                contentDescription = text
                setOnClickListener { click() }
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    PicoTheme {
                        val colors = PicoTheme.colorScheme
                        if (toggle) {
                            ToggleIconButton(
                                modifier = Modifier.tooltip(text = text),
                                checked = if (id == R.id.spatial_stream_performance)
                                    state.value.performance else state.value.menu,
                                onCheckedChange = { click() },
                                enabled = state.value.enabled,
                                size = ToggleIconButtonDefaults.Regular,
                                colors = ToggleIconButtonDefaults.toggleIconButtonColors(
                                    uncheckedContainerColor = colors.fillPrimary,
                                    uncheckedContentColor = colors.labelPrimaryLight,
                                    checkedContainerColor = colors.interaction,
                                    checkedContentColor = colors.labelPrimaryLight),
                            ) { Icon(painterResource(icon), text, Modifier.size(20.dp)) }
                        } else {
                            IconButton(onClick = click, enabled = state.value.enabled,
                                modifier = Modifier.tooltip(text = text),
                                size = IconButtonDefaults.Regular) {
                                Icon(painterResource(icon), text, Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
            root.addView(view, LinearLayout.LayoutParams(dp(56), dp(48)).apply {
                if (root.childCount > 0) topMargin = dp(8)
            })
        }

        override fun refresh() {
            if (closed) return
            state.value = State(game.performanceOverlayMode != Game.PerformanceOverlayMode.HIDDEN,
                game.isSpatialGameMenuOpen, game.canUseSpatialStreamControls)
            root.findViewById<View>(R.id.spatial_stream_performance).isSelected = state.value.performance
            root.findViewById<View>(R.id.spatial_stream_menu).isSelected = state.value.menu
            for (index in 0 until root.childCount) root.getChildAt(index).isEnabled = state.value.enabled
            decor.removeCallbacks(sync)
            decor.post(sync)
        }

        override fun setVisible(visible: Boolean) {
            if (closed) return
            this.visible = visible
            if (visible) refresh() else {
                decor.removeCallbacks(sync)
                removeWindow()
            }
        }

        private fun syncWindow() {
            if (closed || !visible || game.isFinishing || game.isDestroyed ||
                decor.windowToken == null || decor.height <= 0) return
            val bounds = StreamControlPlacement.bounds(decor.height, dp(56), dp(160), dp(24),
                SpatialPerformanceOverlay.controlObstacles(game))
            if (root.parent != null && bounds == lastBounds) return
            val next = WindowManager.LayoutParams(bounds.width, bounds.height,
                WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT).apply {
                token = decor.windowToken
                gravity = Gravity.TOP or Gravity.LEFT
                setTitle("${game.title} · ${game.getString(R.string.spatial_open_stream_menu)}")
            }
            NativeSpatialWindows.applyPerformance(next, true, bounds.x, bounds.y, dp(16))
            next.x = 0; next.y = 0
            try {
                if (root.parent == null) game.windowManager.addView(root, next)
                else game.windowManager.updateViewLayout(root, next)
                params = next
                lastBounds = bounds
            } catch (error: RuntimeException) {
                LimeLog.warning("Spatial stream controls unavailable: ${error.message}")
                removeWindow()
            }
        }

        private fun removeWindow() {
            if (root.parent != null) game.windowManager.removeViewImmediate(root)
            params = null
            lastBounds = null
        }

        override fun close() {
            if (closed) return
            closed = true
            decor.removeCallbacks(sync)
            decor.removeOnLayoutChangeListener(layoutListener)
            removeWindow()
            for (index in 0 until root.childCount) {
                (root.getChildAt(index) as ComposeView).apply {
                    disposeComposition()
                }
            }
        }
    }
}
