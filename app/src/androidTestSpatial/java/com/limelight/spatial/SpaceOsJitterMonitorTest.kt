package com.limelight.spatial

import android.content.ClipDescription
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.DragEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.JitterMonitorManager
import com.limelight.KeyboardTestScenario
import com.limelight.PerformanceOverlayManager
import com.limelight.R
import com.limelight.binding.video.JitterMonitor
import com.limelight.binding.video.JitterMonitorView
import com.pico.spatial.core.platform.SpatialBuild
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Game and spatial windows; drag fixtures exercise dispatch without starting a decoder. */
@RunWith(AndroidJUnit4::class)
class SpaceOsJitterMonitorTest {
    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    private fun manager(game: Game) = field(game, "jitterMonitorManager") as JitterMonitorManager
    private fun hud(game: Game) = field(game, "performanceOverlayManager") as PerformanceOverlayManager
    private fun layer(game: Game) = field(manager(game), "spatialLayer") as SpatialPerformanceOverlay.Layer
    private fun view(game: Game) = field(manager(game), "monitorView") as JitterMonitorView
    private fun placement(game: Game) = field(layer(game), "placement") as PerformanceLayerPlacement
    private fun floating(game: Game) = field(layer(game), "floatingWindow") as? JitterWindowActivity
    private fun params(game: Game) = field(layer(game), "params") as? WindowManager.LayoutParams
    private fun surface(game: Game) = (field(game, "spatialVideoOutput") as SpatialVideoOutput).surface

    private fun withGame(test: (ActivityScenario<Game>) -> Unit) {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = listOf(PreferenceManager.getDefaultSharedPreferences(context),
            context.getSharedPreferences("spatial_jitter_monitor", Context.MODE_PRIVATE),
            context.getSharedPreferences("spatial_performance_overlay", Context.MODE_PRIVATE),
            context.getSharedPreferences("performance_overlay", Context.MODE_PRIVATE),
            context.getSharedPreferences("jitter_monitor_overlay", Context.MODE_PRIVATE))
        val saved = prefs.map { it.all.toMap() }
        try {
            prefs.drop(1).forEach { it.edit().clear().commit() }
            prefs[0].edit().putBoolean("checkbox_enable_perf_overlay", true)
                .putBoolean("perf_overlay_locked", false)
                .putString("list_perf_overlay_style", "standard")
                .putString("list_perf_overlay_orientation", "horizontal")
                .putString("list_perf_overlay_position", "top").commit()
            JitterMonitor.reset(60, "BALANCED")
            KeyboardTestScenario.launch().use { scenario ->
                scenario.onActivity {
                    manager(it).setEnabled(true)
                    hud(it).applyOverlayState()
                }
                settle()
                test(scenario)
            }
        } finally {
            JitterMonitor.enabled = false
            prefs.zip(saved).forEach { (p, values) -> restore(p, values) }
        }
    }

    private fun assertVisible(game: Game, original: View? = null) {
        val v = view(game)
        if (original != null) assertSame(original, v)
        assertTrue(v.isShown)
        assertEquals(1f, v.alpha, 0f)
        assertEquals((244 * game.resources.displayMetrics.density).toInt(), v.width)
        assertEquals((178 * game.resources.displayMetrics.density).toInt(), v.height)
        val root = field(layer(game), "root") as View
        assertEquals(v.width, root.width)
        assertEquals(v.height, root.height)
        params(game)?.let { assertEquals(v.width, it.width); assertEquals(v.height, it.height) }
    }

    @Test fun defaultLeftAugmentKeepsOriginalChartDimensionsAndLiveSnapshot() = withGame { scenario ->
        var original: View? = null
        scenario.onActivity {
            original = view(it)
            assertVisible(it)
            assertEquals(PerformanceLayerPlacement.Side.LEFT, placement(it).state.side)
            val p = checkNotNull(params(it))
            val b = placement(it).bounds(it.window.decorView.width, it.window.decorView.height,
                view(it).width, view(it).height)
            assertEquals(placement(it).gap, -b.x - b.width)
            assertTrue(p.title.toString().contains(it.getString(R.string.title_enable_jitter_monitor)))
            assertEquals(false, field(view(it), "hasData"))
            assertEquals(true, field(manager(it), "ticking"))
            JitterMonitor.recordPresent(1_000_000_000)
            JitterMonitor.recordPresent(1_016_666_667)
            JitterMonitor.recordPresent(1_050_000_000)
        }
        SystemClock.sleep(400)
        settle()
        scenario.onActivity {
            assertEquals(true, field(view(it), "hasData"))
            assertEquals(2, field(view(it), "count"))
            assertEquals("BALANCED", field(view(it), "modeLabel"))
            assertVisible(it, original)
            JitterMonitor.reset(120, "PRECISE_SYNC")
        }
        SystemClock.sleep(400)
        settle()
        scenario.onActivity { assertEquals(false, field(view(it), "hasData")); assertVisible(it, original) }
    }

    @Test fun originalSwitchCallbackHideRestoreAndDestroyCleanUpWindowsAndPolling() = withGame { scenario ->
        var original: View? = null
        var oldLayer: SpatialPerformanceOverlay.Layer? = null
        scenario.onActivity {
            original = view(it)
            oldLayer = layer(it)
            hud(it).javaClass.getDeclaredMethod("setJitterMonitorEnabled", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(hud(it), false)
            assertFalse(JitterMonitor.enabled)
            assertEquals(false, field(manager(it), "ticking"))
            assertNull(params(it))
            assertEquals(View.GONE, view(it).visibility)
            hud(it).javaClass.getDeclaredMethod("setJitterMonitorEnabled", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(hud(it), true)
        }
        settle()
        scenario.onActivity {
            assertVisible(it, original)
            manager(it).hideImmediate()
            assertNull(params(it))
            assertEquals(false, field(manager(it), "ticking"))
            manager(it).applyVisibility()
        }
        settle()
        scenario.onActivity {
            assertVisible(it, original)
            manager(it).destroy()
            assertFalse(checkNotNull(oldLayer).isActive)
            assertFalse(JitterMonitor.enabled)
            assertFalse(checkNotNull(original).isAttachedToWindow)
            assertNull(field(manager(it), "monitorView"))
            assertEquals(false, field(manager(it), "ticking"))
        }
    }

    @Test fun nativeDropsToAllFourAugmentsFadeHintsAndRejectOtherPanelSessions() = withGame { scenario ->
        var original: View? = null
        var video: android.view.Surface? = null
        scenario.onActivity { original = view(it); video = surface(it) }
        for (side in PerformanceLayerPlacement.Side.entries) {
            val drag = startNative(scenario)
            scenario.onActivity {
                val hudLayer = field(hud(it), "spatialLayer")!!
                val foreign = ClipDescription(field(hudLayer, "session") as String, arrayOf(PerformanceNativeDrag.MIME))
                assertFalse(drag.handle(event(DragEvent.ACTION_DRAG_STARTED, 0f, 0f, foreign)))
                val slot = placement(it).slot(side, it.window.decorView.width, it.window.decorView.height,
                    view(it).width, view(it).height)
                assertTrue(drag.handle(event(DragEvent.ACTION_DRAG_LOCATION,
                    slot.x + slot.width / 2f - drag.area.x, slot.y + slot.height / 2f - drag.area.y, description(it))))
                assertEquals(side, drag.hovered)
            }
            SystemClock.sleep(180)
            settle()
            scenario.onActivity {
                assertTrue((field(drag, "hint") as View).alpha > 0.9f)
                val slot = placement(it).slot(side, it.window.decorView.width, it.window.decorView.height,
                    view(it).width, view(it).height)
                finishDrop(it, drag, slot.x + slot.width / 2f, slot.y + slot.height / 2f)
            }
            settle()
            scenario.onActivity {
                assertEquals(side, placement(it).state.side)
                assertFalse(placement(it).state.screen)
                assertFalse(placement(it).state.detached)
                assertVisible(it, original)
                assertSame(video, surface(it))
                assertTrue(checkNotNull(video).isValid)
                assertFalse((field(drag, "receiver") as View).isAttachedToWindow)
            }
        }
    }

    @Test fun repeatedAugmentAndScreenDropsKeepChartVisibleAndVideoSurfaceUnchanged() = withGame { scenario ->
        var original: View? = null
        var video: android.view.Surface? = null
        scenario.onActivity { original = view(it); video = surface(it) }
        repeat(20) { index ->
            val inside = startNative(scenario)
            scenario.onActivity {
                finishDrop(it, inside, it.window.decorView.width / 2f, it.window.decorView.height / 2f)
            }
            settle()
            scenario.onActivity {
                assertTrue(placement(it).state.screen)
                assertFalse(placement(it).state.detached)
                assertVisible(it, original)
                assertNull(floating(it))
            }
            val outside = startNative(scenario)
            scenario.onActivity {
                val side = PerformanceLayerPlacement.Side.entries[index % 4]
                val slot = placement(it).slot(side, it.window.decorView.width, it.window.decorView.height,
                    view(it).width, view(it).height)
                finishDrop(it, outside, slot.x + slot.width / 2f, slot.y + slot.height / 2f)
            }
            settle()
            scenario.onActivity {
                assertFalse(placement(it).state.screen)
                assertVisible(it, original)
                assertSame(video, surface(it))
            }
        }
    }

    @Test fun bothPanelsOpenSeparateFreeWindowsAndJitterReturnsWithoutMovingHud() = withGame { scenario ->
        var original: View? = null
        var hudState: PerformanceLayerPlacement.State? = null
        scenario.onActivity {
            original = view(it)
            val l = field(hud(it), "spatialLayer") as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(0f, -900f); l.endDrag()
            layer(it).beginDrag(); layer(it).dragBy(-900f, 0f); layer(it).endDrag()
        }
        await(scenario) {
            floating(it)?.window?.decorView?.isAttachedToWindow == true &&
                (field(field(hud(it), "spatialLayer")!!, "floatingWindow") as? PerformanceWindowActivity)
                    ?.window?.decorView?.isAttachedToWindow == true
        }
        scenario.onActivity {
            val free = checkNotNull(floating(it))
            val hudLayer = field(hud(it), "spatialLayer")!!
            val hudWindow = field(hudLayer, "floatingWindow") as PerformanceWindowActivity
            assertNotEquals(it.taskId, free.taskId)
            assertNotEquals(hudWindow.taskId, free.taskId)
            assertEquals(PerformanceLayerPlacement.Side.LEFT, placement(it).state.side)
            assertTrue(free.title.toString().contains(it.getString(R.string.title_enable_jitter_monitor)))
            hudState = (field(hudLayer, "placement") as PerformanceLayerPlacement).state
            assertVisible(it, original)
        }
        val drag = startNative(scenario)
        scenario.onActivity {
            val slot = placement(it).slot(PerformanceLayerPlacement.Side.LEFT, it.window.decorView.width,
                it.window.decorView.height, view(it).width, view(it).height)
            finishDrop(it, drag, slot.x + slot.width / 2f, slot.y + slot.height / 2f)
        }
        settle()
        scenario.onActivity {
            assertNull(floating(it))
            assertVisible(it, original)
            val hudLayer = field(hud(it), "spatialLayer")!!
            assertEquals(hudState, (field(hudLayer, "placement") as PerformanceLayerPlacement).state)
            assertNotNull(field(hudLayer, "floatingWindow"))
            manager(it).setEnabled(false)
            assertNotNull(field(hudLayer, "floatingWindow"))
        }
    }

    @Test fun chartPlacementPersistsIndependentlyAcrossDisableAndManagerRecreation() = withGame { scenario ->
        val drag = startNative(scenario)
        scenario.onActivity { finishDrop(it, drag, it.window.decorView.width / 3f, it.window.decorView.height / 2f) }
        settle()
        var saved: PerformanceLayerPlacement.State? = null
        scenario.onActivity {
            saved = placement(it).state
            manager(it).destroy()
            val replacement = JitterMonitorManager(it, it.prefConfig)
            it.javaClass.getDeclaredField("jitterMonitorManager").apply { isAccessible = true }.set(it, replacement)
            replacement.initialize()
        }
        settle()
        scenario.onActivity {
            assertEquals(saved, placement(it).state)
            assertVisible(it)
            val hudLayer = field(hud(it), "spatialLayer")!!
            assertFalse((field(hudLayer, "placement") as PerformanceLayerPlacement).state.screen)
            manager(it).setEnabled(false); manager(it).setEnabled(true)
        }
        settle()
        scenario.onActivity { assertEquals(saved, placement(it).state); assertVisible(it) }
    }

    @Test fun nativeCancelAndLateStartupCannotHideChartOrLeakReceiver() = withGame { scenario ->
        var before: PerformanceLayerPlacement.State? = null
        scenario.onActivity { before = placement(it).state }
        val cancelled = startNative(scenario)
        scenario.onActivity {
            cancelled.startSystemDrag {
                manager(it).cancelInteraction()
                true
            }
            assertEquals(before, placement(it).state)
            assertNull(field(layer(it), "nativeDrag"))
            assertEquals(1f, view(it).alpha, 0f)
            assertFalse((field(cancelled, "receiver") as View).isAttachedToWindow)
        }
        settle()
        val late = startNative(scenario)
        scenario.onActivity {
            late.startSystemDrag {
                finishDrop(it, late, it.window.decorView.width / 2f, it.window.decorView.height / 2f)
                true
            }
            assertNull(field(layer(it), "nativeDrag"))
            assertEquals(1f, view(it).alpha, 0f)
        }
        settle()
        scenario.onActivity { assertTrue(placement(it).state.screen); assertVisible(it) }
        val hidden = startNative(scenario)
        scenario.onActivity {
            manager(it).hideImmediate()
            hidden.startSystemDrag { true }
            assertNull(params(it))
            assertFalse((field(hidden, "receiver") as View).isAttachedToWindow)
            assertEquals(View.GONE, view(it).visibility)
            manager(it).applyVisibility()
        }
        settle()
        scenario.onActivity { assertVisible(it) }
    }

    @Test fun originalTouchStartsNativeAfterSlopAndCancelLeavesDropReceiverInControl() = withGame { scenario ->
        var before: PerformanceLayerPlacement.State? = null
        val down = SystemClock.uptimeMillis()
        scenario.onActivity {
            before = placement(it).state
            touch(view(it), down, MotionEvent.ACTION_DOWN, 20f, 20f)
            touch(view(it), down, MotionEvent.ACTION_MOVE, 21f, 21f)
            assertNull(field(layer(it), "nativeDrag"))
            touch(view(it), down, MotionEvent.ACTION_MOVE, 80f, 80f)
            assertEquals(true, field(layer(it), "nativeAttempted"))
            assertTrue(layer(it).isNativeDragActive)
            touch(view(it), down, MotionEvent.ACTION_CANCEL, 80f, 80f)
            assertTrue(layer(it).isNativeDragActive)
            manager(it).cancelInteraction()
        }
        settle()
        scenario.onActivity {
            assertEquals(before, placement(it).state)
            assertNull(field(layer(it), "nativeDrag"))
            assertVisible(it)
        }
    }

    @Test fun closingEitherIndependentWindowDuringDragRestoresItsAugmentAndRemovesReceiver() = withGame { scenario ->
        for (jitter in listOf(false, true)) {
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                l.beginDrag()
                l.dragBy(if (jitter) -900f else 0f, if (jitter) 0f else -900f)
                l.endDrag()
            }
            await(scenario) { monitorWindow(it, jitter)?.window?.decorView?.isAttachedToWindow == true }
            var receiver: PerformanceNativeDrag? = null
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                receiver = prepareNative(it, l, monitorView(it, jitter))
                checkNotNull(receiver).startSystemDrag { true }
                assertEquals(0f, monitorView(it, jitter).alpha, 0f)
                checkNotNull(monitorWindow(it, jitter)).finish()
            }
            await(scenario) { monitorWindow(it, jitter) == null }
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                assertNull("Closing a free panel must cancel its drag receiver", field(l, "nativeDrag"))
                assertFalse((field(checkNotNull(receiver), "receiver") as View).isAttachedToWindow)
                assertFalse((field(l, "placement") as PerformanceLayerPlacement).state.detached)
                assertTrue(monitorView(it, jitter).isShown)
                assertEquals(1f, monitorView(it, jitter).alpha, 0f)
                assertTrue((field(l, "root") as View).isAttachedToWindow)
            }
        }
    }

    @Test fun droppingEitherFreePanelOnAnotherSideUpdatesItsActualSystemPlacement() = withGame { scenario ->
        for (jitter in listOf(false, true)) {
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                l.beginDrag()
                l.dragBy(if (jitter) -900f else 0f, if (jitter) 0f else -900f)
                l.endDrag()
            }
            await(scenario) { monitorWindow(it, jitter)?.window?.decorView?.isAttachedToWindow == true }
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                val v = monitorView(it, jitter)
                val p = field(l, "placement") as PerformanceLayerPlacement
                val d = prepareNative(it, l, v)
                val slot = p.slot(PerformanceLayerPlacement.Side.RIGHT, it.window.decorView.width,
                    it.window.decorView.height, v.width, v.height)
                val x = slot.x + slot.width + p.range / 2f
                val y = slot.y + slot.height / 2f
                val description = ClipDescription(field(l, "session") as String, arrayOf(PerformanceNativeDrag.MIME))
                d.handle(event(DragEvent.ACTION_DROP, x - d.area.x, y - d.area.y, description))
                d.handle(event(DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
            }
            await(scenario) { monitorWindow(it, jitter)?.window?.decorView?.isAttachedToWindow == true }
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                assertEquals(PerformanceLayerPlacement.Side.RIGHT,
                    (field(l, "placement") as PerformanceLayerPlacement).state.side)
                val window = checkNotNull(monitorWindow(it, jitter))
                val api = Class.forName("com.spatial.app.SpatialContainerManager")
                val container = api.getMethod("getContainerByContext", Context::class.java)
                    .invoke(api.getMethod("getInstance").invoke(null), window)
                val info = Class.forName("com.spatial.app.BaseAppContainer").getMethod("getInfo")
                    .invoke(container).toString()
                assertTrue("Actual free-window placement must follow the drop: $info", info.contains("placement=4,"))
                assertTrue(monitorView(it, jitter).isShown)
                assertEquals(1f, monitorView(it, jitter).alpha, 0f)
                l.reset()
            }
            settle()
        }
    }

    private fun monitorLayer(game: Game, jitter: Boolean) = if (jitter) layer(game)
        else field(hud(game), "spatialLayer") as SpatialPerformanceOverlay.Layer
    private fun monitorView(game: Game, jitter: Boolean): View = if (jitter) view(game)
        else field(hud(game), "performanceOverlayView") as View
    private fun monitorWindow(game: Game, jitter: Boolean) =
        field(monitorLayer(game, jitter), "floatingWindow") as? PerformanceWindowActivity
    private fun prepareNative(game: Game, l: SpatialPerformanceOverlay.Layer, v: View): PerformanceNativeDrag {
        l.beginDrag()
        val d = PerformanceNativeDrag(game, v, field(l, "root") as View,
            field(l, "session") as String, field(l, "placement") as PerformanceLayerPlacement,
            v.width, v.height) { success ->
            l.javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(l, null)
            if (success) l.endDrag() else l.cancelDrag()
        }
        l.javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(l, d)
        assertTrue(d.prepare(20f, 20f))
        return d
    }

    @Test fun eitherFreeHostRecreationCancelsDragAndKeepsTheOriginalPanelAndSurface() = withGame { scenario ->
        for (jitter in listOf(false, true)) {
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                l.beginDrag()
                l.dragBy(if (jitter) -900f else 0f, if (jitter) 0f else -900f)
                l.endDrag()
            }
            await(scenario) { monitorWindow(it, jitter)?.window?.decorView?.isAttachedToWindow == true }
            var oldHost: PerformanceWindowActivity? = null
            var original: View? = null
            var video: android.view.Surface? = null
            var receiver: PerformanceNativeDrag? = null
            scenario.onActivity {
                original = monitorView(it, jitter)
                video = surface(it)
                receiver = prepareNative(it, monitorLayer(it, jitter), checkNotNull(original))
                checkNotNull(receiver).startSystemDrag { true }
                oldHost = monitorWindow(it, jitter)
                checkNotNull(oldHost).recreate()
            }
            await(scenario) {
                val current = monitorWindow(it, jitter)
                current != null && current !== oldHost && current.window.decorView.isAttachedToWindow
            }
            scenario.onActivity {
                val l = monitorLayer(it, jitter)
                assertNull(field(l, "nativeDrag"))
                assertFalse((field(checkNotNull(receiver), "receiver") as View).isAttachedToWindow)
                assertTrue((field(l, "placement") as PerformanceLayerPlacement).state.detached)
                assertSame(original, monitorView(it, jitter))
                assertTrue(checkNotNull(original).isShown)
                assertEquals(1f, checkNotNull(original).alpha, 0f)
                assertSame(video, surface(it))
                assertTrue(checkNotNull(video).isValid)
                assertEquals(checkNotNull(original).width, checkNotNull(monitorWindow(it, jitter)).window.decorView.width)
                assertEquals(checkNotNull(original).height, checkNotNull(monitorWindow(it, jitter)).window.decorView.height)
                l.reset()
            }
            settle()
        }
    }

    private fun startNative(scenario: ActivityScenario<Game>): PerformanceNativeDrag {
        var drag: PerformanceNativeDrag? = null
        scenario.onActivity { game ->
            val l = layer(game)
            l.beginDrag()
            val v = view(game)
            val d = PerformanceNativeDrag(game, v, field(l, "root") as View,
                field(l, "session") as String, placement(game), v.width, v.height) { success ->
                l.javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(l, null)
                if (success) l.endDrag() else l.cancelDrag()
            }
            l.javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(l, d)
            assertTrue(d.prepare(20f, 20f))
            drag = d
        }
        settle()
        return checkNotNull(drag)
    }

    private fun description(game: Game) =
        ClipDescription(field(layer(game), "session") as String, arrayOf(PerformanceNativeDrag.MIME))
    private fun finishDrop(game: Game, drag: PerformanceNativeDrag, x: Float, y: Float) {
        val description = description(game)
        assertTrue(drag.handle(event(DragEvent.ACTION_DROP, x - drag.area.x, y - drag.area.y, description)))
        drag.handle(event(DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
    }
    private fun event(action: Int, x: Float, y: Float, description: ClipDescription, result: Boolean = false): DragEvent {
        val e = DragEvent::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        for ((name, value) in mapOf("mAction" to action, "mX" to x, "mY" to y,
            "mClipDescription" to description, "mDragResult" to result))
            e.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(e, value)
        return e
    }
    private fun touch(view: View, down: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun settle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(100)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    private fun await(scenario: ActivityScenario<Game>, condition: (Game) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        var found = false
        while (!found && SystemClock.uptimeMillis() < deadline) {
            settle()
            scenario.onActivity { found = condition(it) }
        }
        assertTrue("Independent monitoring windows did not attach", found)
        settle()
    }
    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        for ((key, value) in values) when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        }
        editor.commit()
    }
}
