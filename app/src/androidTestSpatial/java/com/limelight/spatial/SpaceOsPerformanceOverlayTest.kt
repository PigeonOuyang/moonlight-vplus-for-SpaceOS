package com.limelight.spatial

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.KeyboardTestScenario
import com.limelight.PerformanceOverlayManager
import com.limelight.R
import com.limelight.binding.video.PerformanceInfo
import com.limelight.perfhud.PerfHudDensity
import com.limelight.perfhud.PerfHudLayout
import com.limelight.perfhud.PerfHudView
import com.limelight.perfhud.PerfHudSnapshot
import com.limelight.perfhud.PerfHudTarget
import com.limelight.perfhud.PerfHudVisibility
import com.limelight.preferences.PreferenceConfiguration
import com.pico.spatial.core.platform.SpatialBuild
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Game/WindowManager, no network connection and no decoder started. */
@RunWith(AndroidJUnit4::class)
class SpaceOsPerformanceOverlayTest {
    private fun manager(game: Game): PerformanceOverlayManager =
        field(game, "performanceOverlayManager") as PerformanceOverlayManager
    private fun layer(game: Game) = field(manager(game), "spatialLayer")!!
    private fun overlay(game: Game) = field(manager(game), "performanceOverlayView") as LinearLayout
    private fun floating(game: Game) = field(layer(game), "floatingWindow") as? PerformanceWindowActivity
    private fun nativeParams(game: Game) = (field(layer(game), "params") as? WindowManager.LayoutParams)
        ?: floating(game)?.window?.attributes
    private fun state(game: Game): PerformanceLayerPlacement.State =
        (field(layer(game), "placement") as PerformanceLayerPlacement).state
    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun withGame(test: (ActivityScenario<Game>) -> Unit) {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = listOf(PreferenceManager.getDefaultSharedPreferences(context),
            context.getSharedPreferences("performance_overlay", Context.MODE_PRIVATE),
            context.getSharedPreferences("spatial_performance_overlay", Context.MODE_PRIVATE))
        val saved = prefs.map { it.all.toMap() }
        try {
            prefs[1].edit().clear().commit()
            prefs[2].edit().clear().commit()
            prefs[0].edit().putBoolean("checkbox_enable_perf_overlay", true)
                .putBoolean("perf_overlay_locked", false)
                .putString("list_perf_overlay_style", "standard")
                .putString("list_perf_overlay_orientation", "horizontal")
                .putString("list_perf_overlay_position", "top").commit()
            KeyboardTestScenario.launch().use { scenario ->
                scenario.onActivity {
                    manager(it).applyOverlayState()
                    manager(it).updatePerformanceInfo(sample(it))
                }
                settle()
                test(scenario)
            }
        } finally {
            prefs.zip(saved).forEach { (p, values) -> restore(p, values) }
        }
    }

    private fun sample(game: Game) = PerformanceInfo().apply {
        context = game
        initialWidth = 1920; initialHeight = 1080
        decoder = "c2.goldfish.h264.decoder"
        renderedFps = 60f; receivedFps = 60f; totalFps = 60f
        onePercentLowFps = 58f; decodeTimeMs = 2f; rttInfo = 4
    }

    @Test fun allFourStylesBothOrientationsAndSixPositionsKeepNativeWindowAndOriginalContent() = withGame { scenario ->
        var original: LinearLayout? = null
        scenario.onActivity { original = overlay(it) }
        for (style in PerfHudDensity.entries) {
            for (orientation in PreferenceConfiguration.PerfOverlayOrientation.entries) {
                for (position in PreferenceConfiguration.PerfOverlayPosition.entries) {
                    scenario.onActivity {
                        val m = manager(it)
                        it.prefConfig.perfOverlayStyle = style
                        it.prefConfig.perfOverlayOrientation = orientation
                        it.prefConfig.perfOverlayPosition = position
                        m.refreshPerformanceOverlayConfig()
                        m.updatePerformanceInfo(sample(it))
                    }
                    settle()
                    scenario.onActivity {
                        val v = overlay(it)
                        assertSame(original, v)
                        assertTrue("$style/$orientation/$position", v.isAttachedToWindow)
                        val p = checkNotNull(nativeParams(it))
                        assertTrue(p.width > 0 && p.height > 0)
                        assertEquals(0f, p.dimAmount, 0f)
                        assertEquals(0, p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                        val s = state(it)
                        assertFalse(s.detached)
                        val placement = field(layer(it), "placement") as PerformanceLayerPlacement
                        val b = placement.slot(s.side, it.window.decorView.width, it.window.decorView.height, v.width, v.height)
                        val gap = (24 * it.resources.displayMetrics.density).toInt()
                        when (s.side) {
                            PerformanceLayerPlacement.Side.TOP -> assertEquals(gap, -b.y - b.height)
                            PerformanceLayerPlacement.Side.BOTTOM -> assertEquals(gap, b.y - it.window.decorView.height)
                            PerformanceLayerPlacement.Side.LEFT -> assertEquals(gap, -b.x - b.width)
                            PerformanceLayerPlacement.Side.RIGHT -> assertEquals(gap, b.x - it.window.decorView.width)
                        }
                        assertTightHud(it)
                        val hud = v.findViewById<PerfHudView>(R.id.perfHud)
                        assertTrue("Spatial must preserve the full rounded outline", hud.preserveRoundedCorners)
                        if (style.isHud) {
                            assertEquals(View.VISIBLE, hud.visibility)
                            assertNotEquals(PerfHudLayout.DOCK, hud.hudLayout)
                        } else assertEquals(View.GONE, hud.visibility)
                    }
                }
            }
        }
    }

    @Test fun touchFallbackMovesWithinAugmentAndDetachesOnlyAfterRelease() = withGame { scenario ->
        var original: PerformanceLayerPlacement.State? = null
        var down = 0L
        val capture = InstrumentationRegistry.getArguments().getString("capture") == "true"
        scenario.onActivity {
            manager(it).setPerfOverlayStyle(PerfHudDensity.MINI)
        }
        settle()
        if (capture) SystemClock.sleep(30000)
        scenario.onActivity {
            original = state(it)
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(50f, 0f)
        }
        settle()
        scenario.onActivity {
            assertFalse(state(it).detached)
            assertNotEquals("An initial anchor must not lock horizontal movement", original, state(it))
            (layer(it) as SpatialPerformanceLayer).dragBy(60f, -200f)
        }
        settle()
        scenario.onActivity {
            assertTrue(state(it).detached)
            assertNull(floating(it))
            (layer(it) as SpatialPerformanceLayer).endDrag()
        }
        settle()
        awaitFloating(scenario)
        scenario.onActivity {
            assertNotEquals("Free HUD must have a separate task/container", it.taskId, checkNotNull(floating(it)).taskId)
            assertTrue("Opening the performance window must keep Game visible",
                it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
            assertTrue(manager(it).hasCustomPerfOverlayPosition)
        }
        if (capture) {
            SystemClock.sleep(120000)
        }
        var freeX = 0
        scenario.onActivity {
            freeX = state(it).freeX
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(90f, -40f); l.endDrag()
        }
        settle()
        scenario.onActivity {
            assertEquals(freeX + 90, state(it).freeX)
            assertTrue(state(it).detached)
            manager(it).resetPerfOverlayPosition()
        }
        settle()
        scenario.onActivity {
            assertFalse(state(it).detached)
            assertFalse(manager(it).hasCustomPerfOverlayPosition)
        }
        if (capture) SystemClock.sleep(30000)
    }

    @Test fun cancelLockHideAndDestroyReleaseInteractionAndWindow() = withGame { scenario ->
        scenario.onActivity { manager(it).setPerfOverlayStyle(PerfHudDensity.MINI) }
        settle()
        scenario.onActivity {
            val before = state(it)
            val down = SystemClock.uptimeMillis()
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(90f, -200f); l.cancelDrag()
            assertEquals(before, state(it))
            it.prefConfig.perfOverlayLocked = true
            manager(it).applyOverlayState()
        }
        settle()
        scenario.onActivity {
            assertNotEquals(0, checkNotNull(nativeParams(it)).flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            manager(it).hideOverlayImmediate()
            assertNull(nativeParams(it))
            manager(it).applyRequestedVisibility()
        }
        settle()
        scenario.onActivity {
            assertNotNull(nativeParams(it))
            val nativeLayer = layer(it)
            manager(it).cancelPendingTasks()
            assertNull(field(nativeLayer, "params"))
            assertSame(it.findViewById<LinearLayout>(R.id.performanceOverlay), overlay(it))
        }
    }

    @Test fun detachedWindowRetainsStyleClockItemsOpacityAndPositionAcrossHideShow() = withGame { scenario ->
        scenario.onActivity {
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(70f, -400f); l.endDrag()
            manager(it).setPerfOverlayDisplayItems(setOf("clock", "render_fps", "health"))
            it.prefConfig.perfOverlayClockFormat = "24_seconds"
            it.prefConfig.perfOverlayBgOpacity = 70
            manager(it).refreshPerformanceOverlayConfig()
        }
        settle()
        awaitFloating(scenario)
        scenario.onActivity {
            manager(it).setPerfOverlayOrientation(PreferenceConfiguration.PerfOverlayOrientation.VERTICAL)
        }
        for (style in PerfHudDensity.entries) {
            scenario.onActivity {
                manager(it).setPerfOverlayStyle(style)
                manager(it).updatePerformanceInfo(sample(it))
            }
            settle()
            awaitFloatingSize(scenario)
            scenario.onActivity {
                assertTrue(state(it).detached)
                assertEquals(70, it.prefConfig.perfOverlayBgOpacity)
                assertEquals("24_seconds", it.prefConfig.perfOverlayClockFormat)
                val clock = overlay(it).findViewById<android.widget.TextView>(R.id.perfClock)
                if (style == PerfHudDensity.CLASSIC) {
                    assertEquals(View.VISIBLE, clock.visibility)
                    assertTrue(clock.text.toString().matches(Regex("\\d{2}:\\d{2}:\\d{2}")))
                    assertEquals(View.GONE, overlay(it).findViewById<View>(R.id.perfDecoder).visibility)
                }
            }
        }
        var saved: PerformanceLayerPlacement.State? = null
        scenario.onActivity {
            saved = state(it)
            manager(it).togglePerformanceOverlay()
        }
        settle()
        scenario.onActivity {
            assertNull(nativeParams(it))
            manager(it).togglePerformanceOverlay()
        }
        settle()
        awaitFloating(scenario)
        scenario.onActivity { assertEquals(saved, state(it)); assertNotNull(nativeParams(it)) }
    }

    @Test fun everyDisplayItemAllSixClocksAndHdrOpacityWorkAttachedAndDetached() = withGame { scenario ->
        val ids = linkedMapOf("resolution" to R.id.perfRes, "decoder" to R.id.perfDecoder,
            "render_fps" to R.id.perfRenderFps, "packet_loss" to R.id.perfPacketLoss,
            "network_latency" to R.id.perfNetworkLatency, "decode_latency" to R.id.perfDecodeLatency,
            "host_latency" to R.id.perfHostLatency, "battery" to R.id.perfBattery,
            "one_percent_low" to R.id.perfOnePercentLow, "clock" to R.id.perfClock)
        for (detached in listOf(false, true)) {
            if (detached) {
                scenario.onActivity {
                    val l = layer(it) as SpatialPerformanceLayer
                    l.beginDrag(); l.dragBy(0f, -400f); l.endDrag()
                }
                settle()
                awaitFloating(scenario)
            }
            for ((key, id) in ids) {
                scenario.onActivity {
                    val m = manager(it)
                    m.setPerfOverlayStyle(PerfHudDensity.CLASSIC)
                    m.setPerfOverlayDisplayItems(setOf(key))
                    m.updatePerformanceInfo(sample(it))
                    for ((other, otherId) in ids) {
                        val enabled = other == key && (other != "battery" || com.limelight.utils.UiHelper.hasDisplayableBattery(it))
                        // When no selected item can display, upstream keeps the moon as a touch anchor.
                        if (key == "battery" && !com.limelight.utils.UiHelper.hasDisplayableBattery(it) && other == "resolution") continue
                        assertEquals("$detached/$key/$other", if (enabled) View.VISIBLE else View.GONE,
                            overlay(it).findViewById<View>(otherId).visibility)
                    }
                    assertTrue(overlay(it).findViewById<View>(id).isAttachedToWindow)
                }
            }
            scenario.onActivity { manager(it).setPerfOverlayDisplayItems(setOf("clock", "health")) }
            for (format in listOf("system_minutes", "system_seconds", "24_minutes", "24_seconds", "12_minutes", "12_seconds")) {
                scenario.onActivity {
                    it.prefConfig.perfOverlayClockFormat = format
                    manager(it).refreshPerformanceOverlayConfig()
                    val text = overlay(it).findViewById<android.widget.TextView>(R.id.perfClock).text.toString()
                    assertEquals("$detached/$format: $text", if (format.endsWith("seconds")) 2 else 1, text.count { c -> c == ':' })
                }
            }
            scenario.onActivity {
                for (opacity in listOf(0, 40, 100)) {
                    it.prefConfig.perfOverlayBgOpacity = opacity
                    manager(it).refreshPerformanceOverlayConfig()
                    val color = (overlay(it).background as android.graphics.drawable.ColorDrawable).color
                    assertEquals((opacity / 100f * 255).toInt(), android.graphics.Color.alpha(color))
                }
                it.prefConfig.perfOverlayBgOpacity = 0
                manager(it).setHdrPresentationOutputEnabled(true)
                manager(it).updatePerformanceInfo(sample(it).apply {
                    hdrFormat = com.limelight.binding.video.StreamHdrFormat.HDR10
                })
                assertTrue(android.graphics.Color.alpha((overlay(it).background as android.graphics.drawable.ColorDrawable).color) > 0)
                assertEquals(0, it.prefConfig.perfOverlayBgOpacity)
                manager(it).setHdrPresentationOutputEnabled(false)
                assertEquals(0, android.graphics.Color.alpha((overlay(it).background as android.graphics.drawable.ColorDrawable).color))
                for (style in listOf(PerfHudDensity.MINI, PerfHudDensity.STANDARD, PerfHudDensity.DETAILED)) {
                    manager(it).setPerfOverlayStyle(style)
                    manager(it).setPerfOverlayDisplayItems(ids.keys + "health")
                    val visibility = manager(it).javaClass.getDeclaredMethod("readHudVisibility")
                        .apply { isAccessible = true }.invoke(manager(it)) as com.limelight.perfhud.PerfHudVisibility
                    assertTrue(visibility.resolution && visibility.decoder && visibility.fps && visibility.onePercentLow &&
                        visibility.loss && visibility.network && visibility.decode && visibility.host && visibility.clock && visibility.health)
                    manager(it).setPerfOverlayDisplayItems(emptySet())
                    val none = manager(it).javaClass.getDeclaredMethod("readHudVisibility")
                        .apply { isAccessible = true }.invoke(manager(it)) as com.limelight.perfhud.PerfHudVisibility
                    assertFalse(none.resolution || none.decoder || none.fps || none.onePercentLow ||
                        none.loss || none.network || none.decode || none.host || none.battery || none.clock || none.health)
                }
            }
            settle()
        }
    }

    @Test fun visibleAugmentDoesNotResizeVideoOrReplaceItsSurfaceAcrossResolutions() = withGame { scenario ->
        var surface: android.view.Surface? = null
        for ((w, h) in listOf(1920 to 1080, 5120 to 1440, 2560 to 1440, 1920 to 1080)) {
            scenario.onActivity {
                manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
                it.onResolutionChanged(w, h)
            }
            val deadline = SystemClock.uptimeMillis() + 8000
            var fits = false
            while (!fits && SystemClock.uptimeMillis() < deadline) {
                settle()
                scenario.onActivity { fits = it.window.decorView.width.toLong() * h == it.window.decorView.height.toLong() * w }
            }
            assertTrue("Performance augment changed video aspect ratio: $w/$h", fits)
            scenario.onActivity {
                val output = field(it, "spatialVideoOutput") as SpatialVideoOutput
                if (surface == null) surface = output.surface else assertSame(surface, output.surface)
                assertTrue(checkNotNull(surface).isValid)
                assertFalse(state(it).detached)
                assertEquals(1f, it.streamView.scaleX, 0f)
                assertEquals(1f, it.streamView.scaleY, 0f)
            }
        }
    }

    @Test fun tapDoubleTapLongPressAndTheirSwitchesWorkAttachedAndDetached() = withGame { scenario ->
        for (detached in listOf(false, true)) {
            if (detached) {
                scenario.onActivity {
                    manager(it).setPerfOverlayStyle(PerfHudDensity.MINI)
                    val l = layer(it) as SpatialPerformanceLayer
                    l.beginDrag(); l.dragBy(60f, -400f); l.endDrag()
                }
                settle()
                awaitFloating(scenario)
            }
            scenario.onActivity {
                manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
                manager(it).setPerfOverlayGestureMode(com.limelight.perfhud.PerfOverlayGestures.FULL)
                tap(overlay(it))
            }
            SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
            scenario.onActivity {
                assertNotEquals("$detached single tap", PerfHudDensity.STANDARD, it.prefConfig.perfOverlayStyle)
                manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
                manager(it).setPerfOverlayOrientation(PreferenceConfiguration.PerfOverlayOrientation.HORIZONTAL)
            }
            settle()
            scenario.onActivity { tap(overlay(it)); tap(overlay(it)) }
            settle()
            scenario.onActivity {
                assertEquals("$detached double tap", PreferenceConfiguration.PerfOverlayOrientation.VERTICAL,
                    it.prefConfig.perfOverlayOrientation)
                manager(it).setPerfOverlayGestureMode(com.limelight.perfhud.PerfOverlayGestures.LONG_ONLY)
                manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
                tap(overlay(it))
            }
            SystemClock.sleep(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 100)
            var down = 0L
            scenario.onActivity {
                assertEquals("$detached tap disabled", PerfHudDensity.STANDARD, it.prefConfig.perfOverlayStyle)
                down = SystemClock.uptimeMillis()
                touch(overlay(it), down, MotionEvent.ACTION_DOWN, 0f, 0f)
            }
            SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 100)
            scenario.onActivity {
                val sheets = (field(manager(it), "infoSheets\$delegate") as Lazy<*>).value!!
                val sheet = (field(sheets, "sheet\$delegate") as Lazy<*>).value!!
                val dialog = field(sheet, "current") as? android.app.Dialog
                assertTrue("$detached long press must open the original detail card", dialog?.isShowing == true)
                dialog?.dismiss()
                touch(overlay(it), down, MotionEvent.ACTION_UP, 0f, 0f)
            }
            settle()
        }
    }

    /** Real native receiver and Game lifecycle; DragEvents are explicit fixtures, not headset input. */
    @Test fun nativeDragDropReattachesEverySideAndPreservesSurface() = withGame { scenario ->
        var original: LinearLayout? = null
        var surface: android.view.Surface? = null
        scenario.onActivity {
            original = overlay(it)
            surface = (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface
        }
        for (side in PerformanceLayerPlacement.Side.entries) {
            val drag = startNative(scenario)
            scenario.onActivity {
                val p = field(layer(it), "placement") as PerformanceLayerPlacement
                val v = overlay(it)
                val slot = p.slot(side, it.window.decorView.width, it.window.decorView.height, v.width, v.height)
                val key = field(layer(it), "session") as String
                val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
                assertFalse(drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_STARTED, 0f, 0f,
                    android.content.ClipDescription("foreign", arrayOf("text/plain")))))
                val x = slot.x + slot.width / 2f - drag.area.x
                val y = slot.y + slot.height / 2f - drag.area.y
                assertTrue(drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_LOCATION, x, y, description)))
                assertEquals(side, drag.hovered)
            }
            settle()
            SystemClock.sleep(150)
            if (side == PerformanceLayerPlacement.Side.TOP &&
                InstrumentationRegistry.getArguments().getString("capture") == "true") SystemClock.sleep(20000)
            scenario.onActivity {
                val hint = field(drag, "hint") as View
                assertTrue("Valid placement hint must fade in", hint.alpha > 0.9f)
                val p = field(layer(it), "placement") as PerformanceLayerPlacement
                val v = overlay(it)
                val slot = p.slot(side, it.window.decorView.width, it.window.decorView.height, v.width, v.height)
                val key = field(layer(it), "session") as String
                val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
                val x = slot.x + slot.width / 2f - drag.area.x
                val y = slot.y + slot.height / 2f - drag.area.y
                assertTrue(drag.handle(dragEvent(android.view.DragEvent.ACTION_DROP, x, y, description)))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
                v.cancelDragAndDrop()
            }
            settle()
            scenario.onActivity {
                assertEquals(side, state(it).side)
                assertFalse(state(it).detached); assertFalse(state(it).screen)
                assertSame(original, overlay(it))
                assertSame(surface, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
                assertTrue(checkNotNull(surface).isValid)
                assertNull(field(layer(it), "nativeDrag"))
                assertEquals(1f, overlay(it).alpha, 0f)
                assertFalse((field(drag, "receiver") as View).isAttachedToWindow)
            }
        }
    }

    @Test fun upstreamSnapGuidesWorkInAugmentAndScreenWithoutEnlargingTheHud() = withGame { scenario ->
        var captureCue: PerformanceNativeDrag? = null
        scenario.onActivity {
            manager(it).setPerfOverlayStyle(PerfHudDensity.MINI)
        }
        settle()
        scenario.onActivity {
            val l = layer(it) as SpatialPerformanceLayer
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            val v = overlay(it)
            val b = p.bounds(it.window.decorView.width, it.window.decorView.height, v.width, v.height)
            val slot = p.slot(state(it).side, it.window.decorView.width, it.window.decorView.height, v.width, v.height)
            l.beginDrag()
            l.dragBy((slot.x + p.edgeInset + 5 - b.x).toFloat(), 0f)
        }
        settle()
        scenario.onActivity {
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            assertEquals(com.limelight.perfhud.PerfOverlaySnapPolicy.Guide.START, state(it).guideX)
            val cue = field(layer(it), "fallbackGuides") as PerformanceNativeDrag
            assertEquals(View.VISIBLE, (field(cue, "guides") as View).visibility)
            assertTightHud(it)
            (layer(it) as SpatialPerformanceLayer).endDrag()
            assertNull(field(layer(it), "fallbackGuides"))
            assertFalse((field(cue, "receiver") as View).isAttachedToWindow)
            assertEquals(p.edgeInset, p.bounds(it.window.decorView.width, it.window.decorView.height,
                overlay(it).width, overlay(it).height).x)
        }
        settle()
        val drag = startNative(scenario)
        scenario.onActivity {
            val key = field(layer(it), "session") as String
            val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            val before = state(it)
            val y = (it.window.decorView.height - overlay(it).height) / 2f + 20
            val x = p.edgeInset + 25f
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_LOCATION,
                x - drag.area.x, y - drag.area.y, description))
            assertEquals("Hover must not commit saved placement", before, state(it))
            assertEquals(View.VISIBLE, (field(drag, "guides") as View).visibility)
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DROP,
                x - drag.area.x, y - drag.area.y, description))
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
        }
        settle()
        scenario.onActivity {
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            assertTrue(state(it).screen)
            assertEquals(p.edgeInset, state(it).freeX)
            assertEquals((it.window.decorView.height - overlay(it).height) / 2, state(it).freeY)
            assertTightHud(it)
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(5f, 5f)
            captureCue = field(layer(it), "fallbackGuides") as PerformanceNativeDrag
        }
        settle()
        scenario.onActivity {
            assertEquals(View.VISIBLE, (field(checkNotNull(captureCue), "guides") as View).visibility)
            assertTightHud(it)
        }
        if (InstrumentationRegistry.getArguments().getString("capture") == "snap") SystemClock.sleep(20000)
        scenario.onActivity {
            (layer(it) as SpatialPerformanceLayer).cancelDrag()
            assertNull(field(layer(it), "fallbackGuides"))
            assertFalse((field(checkNotNull(captureCue), "receiver") as View).isAttachedToWindow)
        }
    }

    @Test fun independentSystemContainerBoundsAreMeasuredSeparatelyFromTheTightHud() = withGame { scenario ->
        scenario.onActivity {
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag(); l.dragBy(0f, -600f); l.endDrag()
        }
        settle()
        awaitFloating(scenario)
        for (style in PerfHudDensity.entries) {
            scenario.onActivity {
                manager(it).setPerfOverlayStyle(style)
                manager(it).updatePerformanceInfo(sample(it))
            }
            settle()
            awaitFloatingSize(scenario)
            scenario.onActivity {
                assertTightHud(it)
                val v = overlay(it)
                val info = nativeContainerInfo(checkNotNull(floating(it)))
                val size = checkNotNull(Regex("size\\((\\d+),\\s*(\\d+),").find(info))
                val nativeWidth = size.groupValues[1].toInt()
                val nativeHeight = size.groupValues[2].toInt()
                assertTrue(nativeWidth >= v.width)
                assertTrue(nativeHeight >= v.height)
                android.util.Log.i("PerformanceBoundsTest",
                    "$style HUD=${v.width}x${v.height}, native=${nativeWidth}x${nativeHeight}, $info")
            }
        }
    }

    private fun assertTightHud(game: Game) {
        val v = overlay(game)
        val root = field(layer(game), "root") as View
        val params = checkNotNull(nativeParams(game))
        assertEquals("HUD window width", v.width, params.width)
        assertEquals("HUD window height", v.height, params.height)
        assertEquals("HUD root width", v.width, root.width)
        assertEquals("HUD root height", v.height, root.height)
        assertEquals(0, v.left); assertEquals(0, v.top)
        assertEquals(1f, v.scaleX, 0f); assertEquals(1f, v.scaleY, 0f)
    }

    @Test fun originalMoveRetainsFallbackAndGesturesWhenNativeStartupIsRejected() = withGame { scenario ->
        var down = 0L
        scenario.onActivity {
            manager(it).setPerfOverlayGestureMode(com.limelight.perfhud.PerfOverlayGestures.FULL)
        }
        scenario.onActivity {
            down = SystemClock.uptimeMillis()
            touch(overlay(it), down, MotionEvent.ACTION_DOWN, 0f, 0f)
            touch(overlay(it), down, MotionEvent.ACTION_MOVE, 60f, -40f)
            assertTrue((layer(it) as SpatialPerformanceLayer).isNativeDragActive)
        }
        settle()
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout().toLong() + 100)
        scenario.onActivity {
            assertNull("No active system pointer in this explicit touch fixture",
                field(layer(it), "nativeDrag"))
            assertEquals(PerfHudDensity.STANDARD, it.prefConfig.perfOverlayStyle)
            assertTrue(field(manager(it), "isDraggingPerfOverlay") as Boolean)
            touch(overlay(it), down, MotionEvent.ACTION_MOVE, 60f, -400f)
            touch(overlay(it), down, MotionEvent.ACTION_UP, 60f, -400f)
            assertEquals(1f, overlay(it).alpha, 0f)
        }
        settle()
        awaitFloating(scenario)
        scenario.onActivity { assertTrue(state(it).detached) }
    }

    @Test fun nativeDropMovesInwardThenOutwardAndBackFromIndependent() = withGame { scenario ->
        var original: LinearLayout? = null
        var hostWidth = 0
        var hostHeight = 0
        var surface: android.view.Surface? = null
        scenario.onActivity {
            original = overlay(it)
            hostWidth = it.window.decorView.width; hostHeight = it.window.decorView.height
            surface = (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface
        }
        fun drop(x: Float, y: Float) {
            val drag = startNative(scenario)
            scenario.onActivity {
                val key = field(layer(it), "session") as String
                val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DROP, x - drag.area.x, y - drag.area.y, description))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
                overlay(it).cancelDragAndDrop()
            }
            settle()
        }
        drop(500f, 300f)
        scenario.onActivity {
            assertTrue(state(it).screen); assertFalse(state(it).detached)
            assertNull(floating(it))
            assertEquals(0f, checkNotNull(nativeParams(it)).dimAmount, 0f)
            assertEquals(hostWidth, it.window.decorView.width); assertEquals(hostHeight, it.window.decorView.height)
            assertSame(surface, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
            val attributes = Class.forName("android.view.SpaceWindowManager")
                .getMethod("getSpaceWindowAttributes", WindowManager.LayoutParams::class.java)
                .invoke(null, nativeParams(it))
            assertEquals(16 * it.resources.displayMetrics.density,
                (attributes.javaClass.getMethod("getPositionZ").invoke(attributes) as Number).toFloat(), 0f)
        }
        drop(500f, -500f)
        awaitFloating(scenario)
        scenario.onActivity {
            assertTrue(state(it).detached); assertEquals(PerformanceLayerPlacement.Side.TOP, state(it).side)
            assertNotEquals(it.taskId, checkNotNull(floating(it)).taskId)
            assertNativePlacement(it, PerformanceLayerPlacement.Side.TOP)
        }
        var targetY = 0f
        scenario.onActivity {
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            val slot = p.slot(PerformanceLayerPlacement.Side.TOP, it.window.decorView.width,
                it.window.decorView.height, overlay(it).width, overlay(it).height)
            targetY = slot.y + slot.height / 2f
        }
        drop(500f, targetY)
        scenario.onActivity {
            assertFalse(state(it).detached); assertFalse(state(it).screen)
            assertNull(floating(it)); assertSame(original, overlay(it))
            assertEquals(hostWidth, it.window.decorView.width); assertEquals(hostHeight, it.window.decorView.height)
            assertSame(surface, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
        }
        for (side in listOf(PerformanceLayerPlacement.Side.BOTTOM, PerformanceLayerPlacement.Side.LEFT,
            PerformanceLayerPlacement.Side.RIGHT)) {
            var outwardX = 0f
            var outwardY = 0f
            scenario.onActivity {
                val p = field(layer(it), "placement") as PerformanceLayerPlacement
                val slot = p.slot(side, hostWidth, hostHeight, overlay(it).width, overlay(it).height)
                outwardX = slot.x + slot.width / 2f
                outwardY = slot.y + slot.height / 2f
                // Detailed HUDs can be wider than 500px. Choose a real point beyond
                // this slot's outer edge, still within the native receiver canvas.
                when (side) {
                    PerformanceLayerPlacement.Side.BOTTOM -> outwardY = slot.y + slot.height + p.range / 2f
                    PerformanceLayerPlacement.Side.LEFT -> outwardX = slot.x - p.range / 2f
                    PerformanceLayerPlacement.Side.RIGHT -> outwardX = slot.x + slot.width + p.range / 2f
                    else -> error("Already checked top")
                }
                assertTrue(p.canvas(hostWidth, hostHeight, overlay(it).width, overlay(it).height)
                    .contains(outwardX, outwardY))
            }
            drop(outwardX, outwardY)
            awaitFloating(scenario)
            scenario.onActivity { assertNativePlacement(it, side) }
            var targetX = 0f
            scenario.onActivity {
                val p = field(layer(it), "placement") as PerformanceLayerPlacement
                val slot = p.slot(side, hostWidth, hostHeight, overlay(it).width, overlay(it).height)
                targetX = slot.x + slot.width / 2f
                targetY = slot.y + slot.height / 2f
            }
            drop(targetX, targetY)
            scenario.onActivity {
                assertEquals(side, state(it).side)
                assertFalse(state(it).detached); assertFalse(state(it).screen)
                assertNull(floating(it)); assertSame(original, overlay(it))
                assertSame(surface, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
                assertEquals(hostWidth, it.window.decorView.width)
                assertEquals(hostHeight, it.window.decorView.height)
            }
        }
    }

    private fun assertNativePlacement(game: Game, side: PerformanceLayerPlacement.Side) {
        val info = nativeContainerInfo(checkNotNull(floating(game)))
        val direction = when (side) {
            PerformanceLayerPlacement.Side.TOP -> 1
            PerformanceLayerPlacement.Side.BOTTOM -> 2
            PerformanceLayerPlacement.Side.LEFT -> 3
            PerformanceLayerPlacement.Side.RIGHT -> 4
        }
        assertTrue("System placement must match $side: $info", info.contains("placement=$direction,"))
        val anchor = NativeSpatialWindows.performanceOwnerId(game)
        assertTrue("System placement must anchor to Game: $info", info.contains("placementAnchorId=$anchor,"))
        android.util.Log.i("PerformancePlacementTest", "$side $info")
    }

    private fun nativeContainerInfo(window: android.app.Activity): String {
        val api = Class.forName("com.spatial.app.SpatialContainerManager")
        val manager = api.getMethod("getInstance").invoke(null)
        val container = api.getMethod("getContainerByContext", Context::class.java)
            .invoke(manager, window)
        val info = Class.forName("com.spatial.app.BaseAppContainer").getMethod("getInfo")
            .invoke(container).toString()
        return info
    }

    @Test fun spatialStickyBarKeepsAllCornersAndTheOriginalGradient() = withGame { scenario ->
        scenario.onActivity {
            manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
            manager(it).setPerfOverlayOrientation(PreferenceConfiguration.PerfOverlayOrientation.HORIZONTAL)
            it.prefConfig.perfOverlayPosition = PreferenceConfiguration.PerfOverlayPosition.TOP
            it.prefConfig.perfOverlayBgOpacity = 100
            manager(it).refreshPerformanceOverlayConfig()
            manager(it).updatePerformanceInfo(sample(it))
        }
        settle()
        scenario.onActivity {
            val hud = overlay(it).findViewById<PerfHudView>(R.id.perfHud)
            assertEquals(PerfHudLayout.BAR, hud.hudLayout)
            assertTrue(hud.stickTop)
            fun draw() = android.graphics.Bitmap.createBitmap(hud.width, hud.height,
                android.graphics.Bitmap.Config.ARGB_8888).also { bitmap ->
                hud.draw(android.graphics.Canvas(bitmap))
            }
            // Exercise the upstream rendering path, then restore the Spatial corner policy.
            hud.preserveRoundedCorners = false
            val original = draw()
            val originalCorner = android.graphics.Color.alpha(original.getPixel(2, 2))
            assertTrue("The upstream sticky bar squares its top corner", originalCorner > 200)
            manager(it).javaClass.getDeclaredMethod("refreshHudStick").apply { isAccessible = true }
                .invoke(manager(it))
            assertTrue(hud.stickTop)
            assertTrue(hud.preserveRoundedCorners)
            val rounded = draw()
            for ((x, y) in listOf(2 to 2, (hud.width - 3) to 2,
                2 to (hud.height - 3), (hud.width - 3) to (hud.height - 3))) {
                assertTrue("Corner ($x,$y) must be transparent",
                    android.graphics.Color.alpha(rounded.getPixel(x, y)) < 10)
            }
            assertEquals("Keep the original sticky gradient at the centre",
                original.getPixel(hud.width / 2, 5), rounded.getPixel(hud.width / 2, 5))
            android.util.Log.i("PerformanceStabilityTest", "Corner pixels: upstream=$originalCorner, spatial=" +
                android.graphics.Color.alpha(rounded.getPixel(2, 2)))
            original.recycle(); rounded.recycle()
        }
    }

    @Test fun nativeStartupReplyAfterSuccessfulDropCannotHideTheCommittedHud() = withGame { scenario ->
        val drag = startNative(scenario)
        scenario.onActivity {
            val key = field(layer(it), "session") as String
            val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
            drag.startSystemDrag {
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DROP,
                    500f - drag.area.x, 300f - drag.area.y, description))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
                true
            }
            assertEquals("A late accepted startup reply must not hide a finished source",
                1f, overlay(it).alpha, 0f)
            assertNull(field(layer(it), "nativeDrag"))
            assertTrue(state(it).screen)
        }
        settle()
        scenario.onActivity {
            assertTrue(overlay(it).isShown)
            assertTightHud(it)
            assertTrue(manager(it).hasCustomPerfOverlayPosition)
        }
    }

    @Test fun nativeStartupReplyAfterCancellationRestoresTheOriginalVisibleHud() = withGame { scenario ->
        var before: PerformanceLayerPlacement.State? = null
        scenario.onActivity { before = state(it) }
        val drag = startNative(scenario)
        scenario.onActivity {
            val key = field(layer(it), "session") as String
            val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
            drag.startSystemDrag {
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, false))
                true
            }
            assertEquals(1f, overlay(it).alpha, 0f)
            assertNull(field(layer(it), "nativeDrag"))
            assertEquals(before, state(it))
        }
        settle()
        scenario.onActivity { assertTrue(overlay(it).isShown); assertTightHud(it) }
    }

    @Test fun repeatedAugmentScreenDropsRecreateOnlyTheHudAndRemainVisibleWithoutToggle() = withGame { scenario ->
        var original: LinearLayout? = null
        var videoSurface: android.view.Surface? = null
        scenario.onActivity {
            original = overlay(it)
            videoSurface = (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface
        }
        fun drop(x: Float, y: Float, screen: Boolean) {
            var oldParent: android.view.ViewParent? = null
            var generation = 0
            scenario.onActivity {
                oldParent = (field(layer(it), "root") as View).parent
                generation = field(layer(it), "windowGeneration") as Int
            }
            val drag = startNative(scenario)
            scenario.onActivity {
                drag.startSystemDrag { true }
                assertEquals(0f, overlay(it).alpha, 0f)
                val key = field(layer(it), "session") as String
                val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DROP,
                    x - drag.area.x, y - drag.area.y, description))
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, true))
                // A duplicate/late finish cannot roll back the committed target.
                drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 0f, 0f, description, false))
            }
            settle()
            scenario.onActivity {
                val root = field(layer(it), "root") as View
                assertNotSame("The new native window mode needs a fresh ViewRoot", oldParent, root.parent)
                assertEquals(generation + 1, field(layer(it), "windowGeneration"))
                assertEquals(screen, state(it).screen)
                assertFalse(state(it).detached)
                assertTrue(root.isAttachedToWindow)
                assertTrue(overlay(it).isShown)
                assertEquals(View.VISIBLE, root.windowVisibility)
                assertEquals(1f, overlay(it).alpha, 0f)
                assertSame(original, overlay(it))
                assertTightHud(it)
                assertSame(videoSurface, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
                assertTrue(checkNotNull(videoSurface).isValid)
                assertNull(field(layer(it), "nativeDrag"))
                assertFalse((field(drag, "receiver") as View).isAttachedToWindow)
            }
        }
        for (index in 0 until 50) {
            var x = 0f
            var y = 0f
            scenario.onActivity {
                x = it.window.decorView.width / 4f
                y = it.window.decorView.height / 2f
            }
            drop(x, y, true)
            scenario.onActivity {
                val p = field(layer(it), "placement") as PerformanceLayerPlacement
                val side = PerformanceLayerPlacement.Side.entries[index % 4]
                val slot = p.slot(side, it.window.decorView.width, it.window.decorView.height,
                    overlay(it).width, overlay(it).height)
                x = slot.x + slot.width / 2f
                y = slot.y + slot.height / 2f
            }
            drop(x, y, false)
        }
        android.util.Log.i("PerformanceStabilityTest", "100 native window mode switches remained visible; " +
            "the original HUD and video Surface were reused")
    }

    @Test fun nativeNoDropExitAndLockRestoreOriginAndRemoveReceiver() = withGame { scenario ->
        var before: PerformanceLayerPlacement.State? = null
        scenario.onActivity { before = state(it) }
        val drag = startNative(scenario)
        scenario.onActivity {
            touch(overlay(it), SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f)
            assertTrue("Touch CANCEL must not abort an active native receiver",
                (layer(it) as SpatialPerformanceLayer).isNativeDragActive)
            val key = field(layer(it), "session") as String
            val description = android.content.ClipDescription(key, arrayOf(PerformanceNativeDrag.MIME))
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_LOCATION, 500f - drag.area.x,
                300f - drag.area.y, description))
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_EXITED, 0f, 0f, description))
            assertNull(drag.hovered)
            // ENDED coordinates deliberately resemble a valid drop: they must be ignored.
            drag.handle(dragEvent(android.view.DragEvent.ACTION_DRAG_ENDED, 500f, -500f, description, true))
            overlay(it).cancelDragAndDrop()
        }
        settle()
        scenario.onActivity { assertEquals(before, state(it)); assertNull(field(layer(it), "nativeDrag")) }
        startNative(scenario)
        scenario.onActivity { (layer(it) as SpatialPerformanceLayer).setLocked(true) }
        settle()
        scenario.onActivity {
            assertEquals(before, state(it))
            assertNull(field(layer(it), "nativeDrag"))
            assertEquals(1f, overlay(it).alpha, 0f)
        }
    }

    @Test fun standardBatteryGrowthRemeasuresAfterViewRootLayoutInAllThreeWindowModes() = withGame { scenario ->
        var seed: PerfHudSnapshot? = null
        var video: android.view.Surface? = null
        scenario.onActivity {
            manager(it).setPerfOverlayStyle(PerfHudDensity.STANDARD)
            seed = (field(manager(it), "lastHudSnapshot") as PerfHudSnapshot)
                .copy(batteryLevel = 9, charging = false, drainPercentPerHour = null, clock = "12:00")
            video = (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface
        }
        for (mode in 0..2) {
            scenario.onActivity {
                val l = layer(it) as SpatialPerformanceLayer
                if (mode == 0) l.reset() else {
                    val p = field(layer(it), "placement") as PerformanceLayerPlacement
                    val v = overlay(it)
                    val hw = it.window.decorView.width
                    val hh = it.window.decorView.height
                    val x = hw / 2f
                    val y = if (mode == 1) hh / 2f else -p.gap - maxOf(v.height, p.range * 3) - p.range / 2f
                    l.beginDrag()
                    p.place(x - 20, y - 20, x, y, hw, hh, v.width, v.height)
                    l.endDrag()
                }
            }
            settle()
            if (mode == 2) awaitFloating(scenario)
            scenario.onActivity {
                val hud = overlay(it).findViewById<PerfHudView>(R.id.perfHud)
                hud.setItemVisibility(PerfHudVisibility())
                hud.setSnapshot(checkNotNull(seed))
            }
            settle()
            var oldWidth = 0
            var rowHeight = 0
            scenario.onActivity {
                val v = overlay(it)
                val hud = v.findViewById<PerfHudView>(R.id.perfHud)
                oldWidth = checkNotNull(nativeParams(it)).width
                rowHeight = v.height
                assertEquals("initial battery must fit mode=$mode", 0f, batteryTop(hud), 0f)
                hud.setSnapshot(checkNotNull(seed).copy(batteryLevel = 100, drainPercentPerHour = 125f,
                    clock = "23:59:59"))
                // Reproduce a ViewRoot traversal consuming the request before the
                // owner's posted update. Its old native width cannot fit the new data.
                v.measure(View.MeasureSpec.makeMeasureSpec(oldWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                v.layout(0, 0, v.measuredWidth, v.measuredHeight)
                assertFalse(v.isLayoutRequested)
                assertTrue("the old tight window must reproduce wrapping", v.height > rowHeight)
                layer(it).javaClass.getDeclaredMethod("syncWindow").apply { isAccessible = true }.invoke(layer(it))
            }
            val deadline = SystemClock.uptimeMillis() + 5000
            var fits = false
            while (!fits && SystemClock.uptimeMillis() < deadline) {
                settle()
                scenario.onActivity {
                    fits = overlay(it).height == rowHeight && checkNotNull(nativeParams(it)).width > oldWidth
                }
            }
            assertTrue("battery growth must expand the native window, mode=$mode", fits)
            scenario.onActivity {
                val hud = overlay(it).findViewById<PerfHudView>(R.id.perfHud)
                assertEquals(0f, batteryTop(hud), 0f)
                assertTightHud(it)
                assertSame(video, (field(it, "spatialVideoOutput") as SpatialVideoOutput).surface)
                assertEquals(mode == 1, state(it).screen)
                assertEquals(mode == 2, state(it).detached)
            }
            for ((level, charging) in listOf(10 to true, 99 to false, 100 to true)) {
                scenario.onActivity {
                    overlay(it).findViewById<PerfHudView>(R.id.perfHud).setSnapshot(
                        checkNotNull(seed).copy(batteryLevel = level, charging = charging,
                            drainPercentPerHour = if (charging) null else 12f, clock = "00:00:00"))
                }
                settle()
                scenario.onActivity {
                    assertEquals(rowHeight, overlay(it).height)
                    assertEquals(0f, batteryTop(overlay(it).findViewById(R.id.perfHud)), 0f)
                    assertTightHud(it)
                }
            }
        }
    }

    private fun batteryTop(hud: PerfHudView): Float {
        val hit = (field(hud, "hits") as List<*>).first {
            field(checkNotNull(it), "target") == PerfHudTarget.BATTERY
        }!!
        return (field(hit, "rect") as android.graphics.RectF).top
    }

    private fun startNative(scenario: ActivityScenario<Game>): PerformanceNativeDrag {
        var drag: PerformanceNativeDrag? = null
        scenario.onActivity {
            val l = layer(it) as SpatialPerformanceLayer
            l.beginDrag()
            val v = overlay(it)
            val p = field(layer(it), "placement") as PerformanceLayerPlacement
            val root = field(layer(it), "root") as View
            val key = field(layer(it), "session") as String
            val receiver = PerformanceNativeDrag(it, v, root, key, p, v.width, v.height) { success ->
                layer(it).javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(layer(it), null)
                if (success) l.endDrag() else l.cancelDrag()
            }
            layer(it).javaClass.getDeclaredField("nativeDrag").apply { isAccessible = true }.set(layer(it), receiver)
            assertTrue("Native drop receiver must attach", receiver.prepare(20f, 20f))
            drag = receiver
        }
        settle()
        return checkNotNull(drag)
    }

    private fun dragEvent(action: Int, x: Float, y: Float, description: android.content.ClipDescription,
        result: Boolean = false): android.view.DragEvent {
        // Framework DragEvent has no public factory. Populate an explicit fixture via its runtime fields.
        val event = android.view.DragEvent::class.java.getDeclaredConstructor()
            .apply { isAccessible = true }.newInstance()
        for ((name, value) in mapOf("mAction" to action, "mX" to x, "mY" to y,
            "mClipDescription" to description, "mDragResult" to result)) {
            event.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(event, value)
        }
        return event
    }

    private fun tap(view: View) {
        val down = SystemClock.uptimeMillis()
        touch(view, down, MotionEvent.ACTION_DOWN, 0f, 0f)
        touch(view, down, MotionEvent.ACTION_UP, 0f, 0f)
    }

    private fun touch(view: View, down: Long, action: Int, dx: Float, dy: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 20f + dx, 20f + dy, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun settle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(80)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    private fun awaitFloating(scenario: ActivityScenario<Game>) {
        val deadline = SystemClock.uptimeMillis() + 5000
        var found = false
        while (!found && SystemClock.uptimeMillis() < deadline) {
            settle()
            scenario.onActivity { found = floating(it)?.window?.decorView?.isAttachedToWindow == true }
        }
        assertTrue("Independent HUD container did not open", found)
    }
    private fun awaitFloatingSize(scenario: ActivityScenario<Game>) {
        val deadline = SystemClock.uptimeMillis() + 5000
        var fits = false
        var actual = ""
        while (!fits && SystemClock.uptimeMillis() < deadline) {
            settle()
            scenario.onActivity {
                val v = overlay(it)
                val decor = floating(it)?.window?.decorView
                actual = "window=${decor?.width}x${decor?.height}, HUD=${v.width}x${v.height}, style=${it.prefConfig.perfOverlayStyle}"
                fits = decor != null && decor.width == v.width && decor.height == v.height
            }
        }
        assertTrue("Independent window must fit the HUD without blank space or clipping: $actual", fits)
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
