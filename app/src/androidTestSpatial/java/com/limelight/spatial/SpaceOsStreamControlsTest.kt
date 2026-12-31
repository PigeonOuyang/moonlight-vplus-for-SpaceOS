package com.limelight.spatial

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.runtime.MutableState
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.limelight.Game
import com.limelight.JitterMonitorManager
import com.limelight.KeyboardTestScenario
import com.limelight.PerformanceOverlayManager
import com.limelight.R
import com.limelight.binding.video.PerformanceInfo
import com.limelight.binding.video.JitterMonitor
import com.limelight.gamemenu.GameMenu
import com.limelight.gamemenu.GameMenuComposeUiState
import com.limelight.gamemenu.GameMenuPageLayout
import com.pico.spatial.core.platform.SpatialBuild
import java.net.InetAddress
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith

/** Real Game, native augment and PicoTheme controls; no stream or decoder. */
@RunWith(AndroidJUnit4::class)
class SpaceOsStreamControlsTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    private fun controls(game: Game) = field(game, "spatialStreamControls")!!
    private fun root(game: Game) = field(controls(game), "root") as LinearLayout
    private fun button(game: Game, id: Int) = root(game).findViewById<View>(id)
    private fun manager(game: Game) = field(game, "performanceOverlayManager") as PerformanceOverlayManager
    private fun settle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(250)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    private fun withGame(test: (ActivityScenario<Game>) -> Unit) {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = listOf(PreferenceManager.getDefaultSharedPreferences(context),
            context.getSharedPreferences("performance_overlay", Context.MODE_PRIVATE),
            context.getSharedPreferences("spatial_performance_overlay", Context.MODE_PRIVATE),
            context.getSharedPreferences("spatial_jitter_monitor", Context.MODE_PRIVATE))
        val saved = prefs.map { it.all.toMap() }
        try {
            prefs.drop(1).forEach { it.edit().clear().commit() }
            prefs[0].edit().putBoolean("checkbox_enable_perf_overlay", false)
                .putBoolean("perf_overlay_locked", false)
                .putBoolean("checkbox_enable_jitter_monitor", false)
                .putBoolean("checkbox_lock_screen_after_disconnect", false).commit()
            KeyboardTestScenario.launch().use { scenario ->
                settle()
                test(scenario)
            }
        } finally {
            prefs.zip(saved).forEach { (p, values) ->
                val e = p.edit().clear()
                values.forEach { (key, value) -> when (value) {
                    is Boolean -> e.putBoolean(key, value)
                    is String -> e.putString(key, value)
                    is Int -> e.putInt(key, value)
                    is Long -> e.putLong(key, value)
                    is Float -> e.putFloat(key, value)
                    is Set<*> -> e.putStringSet(key, value.filterIsInstance<String>().toSet())
                } }
                e.commit()
            }
        }
    }

    @Test fun windowStreamSkipsLeftControlsAndIsolatesSlotScopedOverlayPrefs() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fileNames = listOf(
            null,
            "performance_overlay",
            "spatial_performance_overlay",
            "spatial_jitter_monitor",
            "jitter_monitor_overlay",
            "window1_performance_preferences",
            "window1_performance_overlay",
            "window1_spatial_performance_overlay",
            "window1_spatial_jitter_monitor",
            "window1_jitter_monitor_overlay",
        )
        val prefs = fileNames.map { name ->
            if (name == null) PreferenceManager.getDefaultSharedPreferences(context)
            else context.getSharedPreferences(name, Context.MODE_PRIVATE)
        }
        val saved = prefs.map { it.all.toMap() }
        try {
            prefs.forEach { it.edit().clear().commit() }
            val global = prefs[0]
            global.edit()
                .putBoolean("checkbox_enable_perf_overlay", false)
                .putBoolean("checkbox_enable_jitter_monitor", false)
                .putBoolean("perf_overlay_locked", false)
                .commit()
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val callback = ActivityLifecycleCallback { activity, stage ->
                if (activity is Game && stage == Stage.CREATED) {
                    activity.streamView.holder.removeCallback(activity)
                    activity.activeStreamView?.holder?.removeCallback(activity)
                    activity.progressOverlay?.dismiss()
                    activity.progressOverlay = null
                }
            }
            monitor.addLifecycleCallback(callback)
            val scenario: ActivityScenario<Game> = try {
                ActivityScenario.launch<Game>(Intent(context, Game::class.java)
                    .putExtra(Game.EXTRA_APP_ID, 1)
                    .putExtra(Game.EXTRA_APP_NAME, "window")
                    .putExtra(Game.EXTRA_HOST, InetAddress.getLoopbackAddress().hostAddress)
                    .putExtra(Game.EXTRA_PORT, 1)
                    .putExtra(WindowStreamContract.EXTRA_WINDOW_STREAM, true)
                    .putExtra(WindowStreamContract.EXTRA_WINDOW_ID, 4242L)
                    .putExtra(WindowStreamContract.EXTRA_WINDOW_SLOT, 1)
                    .putExtra(WindowStreamContract.EXTRA_WINDOW_TITLE, "Notepad"))
            } finally {
                monitor.removeLifecycleCallback(callback)
            }
            scenario.use {
                settle()
                scenario.onActivity { game ->
                    assertTrue(game.isWindowStream)
                    assertNull("Window stream must not attach the left control bar",
                        field(game, "spatialStreamControls"))
                    val manager = field(game, "performanceOverlayManager") as PerformanceOverlayManager
                    val layer = field(manager, "spatialLayer")
                    assertNotNull(layer)
                    assertEquals("MoonlightPerformanceWindow1", field(layer!!, "windowId"))
                    val jitterManager = field(game, "jitterMonitorManager") as JitterMonitorManager
                    jitterManager.setEnabled(true)
                    val jitterLayer = field(jitterManager, "spatialLayer")
                    assertNotNull(jitterLayer)
                    assertEquals("MoonlightJitterWindow1", field(jitterLayer!!, "windowId"))
                    jitterManager.setEnabled(false)
                    game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.FLOATING)
                    assertTrue(game.prefConfig.enablePerfOverlay)
                    assertTrue(context.getSharedPreferences("window1_performance_preferences",
                        Context.MODE_PRIVATE).getBoolean("checkbox_enable_perf_overlay", false))
                    assertFalse("Window toggle must not change the main stream pref",
                        global.getBoolean("checkbox_enable_perf_overlay", false))
                    game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.HIDDEN)
                }
            }
        } finally {
            prefs.zip(saved).forEach { (p, values) ->
                val e = p.edit().clear()
                values.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> e.putBoolean(key, value)
                        is String -> e.putString(key, value)
                        is Int -> e.putInt(key, value)
                        is Long -> e.putLong(key, value)
                        is Float -> e.putFloat(key, value)
                        is Set<*> -> e.putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
                e.commit()
            }
        }
    }

    @Test fun nativeAugmentHasThreeOrderedPicoButtonsAndOriginalLabels() = withGame { scenario ->
        scenario.onActivity { game ->
            val root = root(game)
            assertTrue(root.isAttachedToWindow)
            assertEquals(3, root.childCount)
            val density = game.resources.displayMetrics.density
            val ids = listOf(R.id.spatial_stream_performance, R.id.spatial_stream_menu, R.id.spatial_stream_quit)
            val strings = listOf(R.string.game_menu_toggle_performance_overlay,
                R.string.spatial_open_stream_menu, R.string.game_menu_disconnect_and_quit)
            ids.zip(strings).forEachIndexed { index, (id, text) ->
                val v = root.getChildAt(index)
                assertEquals(id, v.id)
                assertEquals(game.getString(text).trim(), v.contentDescription)
                assertTrue(v.isShown && v.isClickable)
                assertEquals((56 * density).toInt(), v.width)
                assertEquals((48 * density).toInt(), v.height)
                assertEquals(if (index == 0) 0 else (8 * density).toInt(),
                    (v.layoutParams as LinearLayout.LayoutParams).topMargin)
            }
            val p = root.layoutParams as WindowManager.LayoutParams
            assertEquals((160 * density).toInt(), p.height)
            assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
            assertEquals(0f, p.dimAmount, 0f)
            val b = field(controls(game), "lastBounds") as PerformanceLayerPlacement.Bounds
            assertTrue(b.x + b.width < 0)
        }
    }

    @Test fun performanceButtonMatchesDynamicAndHiddenMenuModesAndPreferences() = withGame { scenario ->
        scenario.onActivity { game ->
            game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.HIDDEN)
            val button = button(game, R.id.spatial_stream_performance)
            button.performClick()
            assertEquals(Game.PerformanceOverlayMode.FLOATING, game.performanceOverlayMode)
            assertTrue(game.prefConfig.enablePerfOverlay)
            assertFalse(game.prefConfig.perfOverlayLocked)
            assertTrue(button.isSelected)
            button.performClick()
            assertEquals(Game.PerformanceOverlayMode.HIDDEN, game.performanceOverlayMode)
            assertFalse(game.prefConfig.enablePerfOverlay)
            assertFalse(button.isSelected)
            game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.LOCKED)
            button.performClick()
            assertEquals(Game.PerformanceOverlayMode.HIDDEN, game.performanceOverlayMode)
            button.performClick()
            assertEquals(Game.PerformanceOverlayMode.FLOATING, game.performanceOverlayMode)
            assertFalse("Control bar must explicitly select Dynamic", game.prefConfig.perfOverlayLocked)
        }
    }

    @Test fun picoButtonSemanticsInvokeTheRealToggleCallback() = withGame { scenario ->
        var label = ""
        scenario.onActivity {
            it.setPerformanceOverlayMode(Game.PerformanceOverlayMode.HIDDEN)
            label = it.getString(R.string.game_menu_toggle_performance_overlay).trim()
        }
        compose.onNodeWithContentDescription(label).assertIsOff().performClick().assertIsOn()
        scenario.onActivity { assertEquals(Game.PerformanceOverlayMode.FLOATING, it.performanceOverlayMode) }
        compose.onNodeWithContentDescription(label).performClick().assertIsOff()
        scenario.onActivity { assertEquals(Game.PerformanceOverlayMode.HIDDEN, it.performanceOverlayMode) }
    }

    @Test fun menuAndKeyboardShortcutChangesSynchronizeButtonState() = withGame { scenario ->
        scenario.onActivity { game ->
            val b = button(game, R.id.spatial_stream_performance)
            game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.HIDDEN)
            for (mode in listOf(Game.PerformanceOverlayMode.FLOATING,
                Game.PerformanceOverlayMode.LOCKED, Game.PerformanceOverlayMode.HIDDEN)) {
                game.togglePerformanceOverlay()
                assertEquals(mode, game.performanceOverlayMode)
                assertEquals(mode != Game.PerformanceOverlayMode.HIDDEN, b.isSelected)
            }
            game.togglePerformanceOverlayVisibility()
            assertTrue(b.isSelected)
            game.togglePerformanceOverlayVisibility()
            assertFalse(b.isSelected)
            game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.LOCKED)
            assertTrue(b.isSelected)
        }
    }

    @Test fun menuOpensWithoutBackKeyAndDismissalClearsItsState() = withGame { scenario ->
        var previous = Game.BackKeyMenuMode.GAME_MENU
        scenario.onActivity { previous = it.getCurrentBackKeyMenuMode() }
        try {
            for (mode in listOf(Game.BackKeyMenuMode.NO_MENU, Game.BackKeyMenuMode.NO_MENU_LOCKED,
                Game.BackKeyMenuMode.CROWN_MODE)) {
                scenario.onActivity { game ->
                    game.setcurrentBackKeyMenu(mode)
                    val button = button(game, R.id.spatial_stream_menu)
                    button.performClick()
                    assertTrue(game.isSpatialGameMenuOpen)
                    assertTrue(button.isSelected)
                    button.performClick()
                    assertFalse(game.isSpatialGameMenuOpen)
                    assertFalse(button.isSelected)
                    button.performClick()
                    (field(game, "activeGameMenu") as GameMenu).dismiss()
                    assertFalse(game.isSpatialGameMenuOpen)
                }
                // Dialog posts its OnDismissListener; a frame must see its completed callback.
                settle()
                scenario.onActivity {
                    assertFalse(button(it, R.id.spatial_stream_menu).isSelected)
                    assertNull(field(it, "activeGameMenu"))
                }
            }
        } finally { scenario.onActivity { it.setcurrentBackKeyMenu(previous) } }
    }

    @Test fun openMenuSegmentsRefreshWithoutResettingOtherSubmenus() = withGame { scenario ->
        scenario.onActivity { game ->
            button(game, R.id.spatial_stream_menu).performClick()
            val menu = field(game, "activeGameMenu") as GameMenu
            @Suppress("UNCHECKED_CAST")
            val state = field(menu, "composeUiState") as MutableState<GameMenuComposeUiState>
            fun selectedMode() = (state.value.options.first {
                it.iconKey == "game_menu_toggle_performance_overlay"
            }.inlineControl as GameMenu.InlineControl.Segmented).segments.single { it.selected }.label
            button(game, R.id.spatial_stream_performance).performClick()
            assertEquals(game.getString(R.string.perf_overlay_floating), selectedMode())
            menu.showPerformancePage()
            button(game, R.id.spatial_stream_performance).performClick()
            assertEquals(GameMenuPageLayout.PERF_OVERLAY, state.value.pageLayout)
            assertEquals(game.getString(R.string.perf_overlay_hidden), selectedMode())
            menu.dismiss()
            game.prefConfig.enableCrownFeatures = true
            button(game, R.id.spatial_stream_menu).performClick()
            val crownMenu = field(game, "activeGameMenu") as GameMenu
            crownMenu.showCrownFunctionMenu()
            @Suppress("UNCHECKED_CAST")
            val crownState = field(crownMenu, "composeUiState") as MutableState<GameMenuComposeUiState>
            val before = crownState.value
            assertTrue(before.isSubmenu)
            game.toggleSpatialPerformanceOverlay()
            assertSame("Performance changes must preserve unrelated submenu state", before, crownState.value)
            crownMenu.dismiss()
        }
    }

    @Test fun repeatedTogglesKeepTheSamePanelAndVideoSurface() = withGame { scenario ->
        scenario.onActivity { game ->
            val surface = field(game, "spatialVideoOutput")?.let { (it as SpatialVideoOutput).surface }
            val overlay = field(manager(game), "performanceOverlayView")
            repeat(100) {
                button(game, R.id.spatial_stream_performance).performClick()
                assertEquals(it % 2 == 0, button(game, R.id.spatial_stream_performance).isSelected)
            }
            assertSame(overlay, field(manager(game), "performanceOverlayView"))
            assertSame(surface, field(game, "spatialVideoOutput")?.let { (it as SpatialVideoOutput).surface })
            assertEquals(Game.PerformanceOverlayMode.HIDDEN, game.performanceOverlayMode)
        }
    }

    @Test fun pauseAndResumeCallbacksReuseControlsAndDestroyCleansTheirWindow() = withGame { scenario ->
        lateinit var oldRoot: LinearLayout
        scenario.onActivity {
            oldRoot = root(it)
            // The emulator keeps Spatial activities resumed. Exercise the real callbacks
            // without assuming that ActivityScenario can force a paused platform state.
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.callActivityOnPause(it)
            assertFalse(oldRoot.isAttachedToWindow)
            instrumentation.callActivityOnResume(it)
        }
        settle()
        scenario.onActivity { assertSame(oldRoot, root(it)); assertTrue(oldRoot.isAttachedToWindow) }
        scenario.moveToState(Lifecycle.State.DESTROYED)
        settle()
        assertFalse(oldRoot.isAttachedToWindow)
    }

    @Test fun quitButtonUsesOriginalQuitActionAndFinishesGame() = withGame { scenario ->
        lateinit var oldRoot: LinearLayout
        scenario.onActivity { game ->
            oldRoot = root(game)
            game.prefConfig.lockScreenAfterDisconnect = false
            button(game, R.id.spatial_stream_quit).performClick()
            assertTrue(game.isFinishing)
        }
        settle()
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
        assertFalse(oldRoot.isAttachedToWindow)
    }

    @Test fun leftJitterAugmentAndPerformanceControlsRemainIndependent() = withGame { scenario ->
        scenario.onActivity {
            (field(it, "jitterMonitorManager") as JitterMonitorManager).setEnabled(true)
            it.toggleSpatialPerformanceOverlay()
        }
        settle()
        scenario.onActivity { game ->
            val bounds = field(controls(game), "lastBounds") as PerformanceLayerPlacement.Bounds
            val obstacles = SpatialPerformanceOverlay.controlObstacles(game)
            assertTrue("The left chart must be visible", obstacles.isNotEmpty())
            obstacles.forEach {
                assertFalse("Control bar overlaps the existing left chart",
                    bounds.x < it.x + it.width && bounds.x + bounds.width > it.x &&
                        bounds.y < it.y + it.height && bounds.y + bounds.height > it.y)
            }
            game.toggleSpatialPerformanceOverlay()
            assertEquals(Game.PerformanceOverlayMode.HIDDEN, game.performanceOverlayMode)
            assertTrue(game.prefConfig.enableJitterMonitor)
            (field(game, "jitterMonitorManager") as JitterMonitorManager).setEnabled(false)
        }
        settle()
        scenario.onActivity { game ->
            val bounds = field(controls(game), "lastBounds") as PerformanceLayerPlacement.Bounds
            val density = game.resources.displayMetrics.density
            assertEquals((-80 * density).toInt(), bounds.x)
            assertEquals((game.window.decorView.height - bounds.height) / 2, bounds.y)
        }
    }

    @Test fun captureOriginalHudBesideControlsForVisualVerification() = withGame { scenario ->
        val arguments = InstrumentationRegistry.getArguments()
        val captureState = arguments.getString("captureState", "on")
        scenario.onActivity { game ->
            button(game, R.id.spatial_stream_performance).performClick()
            manager(game).updatePerformanceInfo(PerformanceInfo().apply {
                context = game
                initialWidth = 1920; initialHeight = 1080
                decoder = "c2.goldfish.h264.decoder"
                renderedFps = 60f; receivedFps = 60f; totalFps = 60f
                onePercentLowFps = 58f; decodeTimeMs = 2f; rttInfo = 4
            })
            when (captureState) {
                "off" -> game.setPerformanceOverlayMode(Game.PerformanceOverlayMode.HIDDEN)
                "menu" -> game.toggleSpatialGameMenu()
                "jitter" -> {
                    JitterMonitor.reset(60, "BALANCED")
                    (field(game, "jitterMonitorManager") as JitterMonitorManager).setEnabled(true)
                    JitterMonitor.recordPresent(1_000_000_000)
                    JitterMonitor.recordPresent(1_016_666_667)
                    JitterMonitor.recordPresent(1_050_000_000)
                }
            }
        }
        settle()
        // The Compose test rule owns its frame clock; Android idle alone does not
        // advance pending toggle colors and native component updates for screenshots.
        compose.waitForIdle()
        scenario.onActivity {
            assertEquals(captureState != "off", button(it, R.id.spatial_stream_performance).isSelected)
            assertTrue(root(it).isAttachedToWindow)
        }
        // Keep the fixture alive through CLI capture and the agent's tool round trip.
        if (arguments.getString("capture") == "true") SystemClock.sleep(45000)
    }
}
