package com.limelight.spatial

import android.app.Activity
import android.content.Intent
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.limelight.Game
import com.limelight.KeyboardTestScenario
import com.limelight.PcView
import com.limelight.R
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.preferences.ResolutionPresets
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.limelight.ui.StreamView
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercises the real SpaceOS window manager with the unchanged launcher UI. */
@RunWith(AndroidJUnit4::class)
class SpaceOsResizeTest {
    @Test
    fun everySpatialPresetKeepsFullWindowAndVideoSize() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            var game: Game? = null
            scenario.onActivity {
                game = it
                assertEquals(90, it.prefConfig.fps)
                assertEquals(listOf("30", "45", "60", "90"),
                    it.resources.getStringArray(R.array.fps_values).toList())
            }
            val activity = checkNotNull(game)
            awaitUniformStreamWindow(activity)
            val presets = ResolutionPresets.values
            // Start with a different size: a same-size host notice intentionally
            // leaves the user's zoom unchanged, and this host-free scenario has
            // no decoded first frame to publish the initial native clip.
            for (preset in presets.drop(1) + presets.first()) {
                scenario.onActivity {
                    it.streamView.scaleX = 2f
                    it.streamView.scaleY = 2f
                    it.onResolutionChanged(preset.width, preset.height)
                }
                // Reads decor, stream, native viewport and clipping from SpaceOS.
                awaitStreamBounds(activity, preset.width, preset.height)
            }
        }
    }

    @Test
    fun resolutionChangesResizeWindowAndResetZoomWithoutReplacingSurface() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            var game: Game? = null
            scenario.onActivity { game = it }
            awaitUniformStreamWindow(checkNotNull(game))
            var originalSurface: android.view.Surface? = null
            scenario.onActivity { activity ->
                originalSurface = checkNotNull(videoOutput(activity).surface)
                activity.onResolutionChanged(1920, 1080)
            }
            awaitStreamBounds(checkNotNull(game), 1920, 1080)
            for ((width, height) in listOf(5120 to 1440, 2560 to 1440,
                5120 to 1440, 2560 to 1440, 5120 to 1440, 2560 to 1440,
                1920 to 1080, 3440 to 1440)) {
                scenario.onActivity { activity ->
                    // Seed a user zoom so the regression catches both retained
                    // PanZoomHandler state and visual transforms after relayout.
                    activity.panZoomHandler.javaClass.getDeclaredField("scaleFactor").apply {
                        isAccessible = true
                    }.setFloat(activity.panZoomHandler, 2f)
                    activity.panZoomHandler.javaClass.getDeclaredField("userTransformActive").apply {
                        isAccessible = true
                    }.setBoolean(activity.panZoomHandler, true)
                    activity.streamView.scaleX = 2f
                    activity.streamView.scaleY = 2f
                    activity.streamView.translationX = -80f
                    activity.streamView.translationY = -40f
                    activity.onResolutionChanged(width, height)
                }
                awaitStreamBounds(checkNotNull(game), width, height)
                scenario.onActivity { activity ->
                    assertSame("Resolution change replaced the decoder Surface",
                        originalSurface, videoOutput(activity).surface)
                    assertTrue(checkNotNull(originalSurface).isValid)
                    // A later Surface/layout notification must not restore old zoom.
                    activity.panZoomHandler.handleSurfaceChange()
                    assertEquals(1f, activity.streamView.scaleX, 0f)
                    assertEquals(1f, activity.streamView.scaleY, 0f)
                    assertEquals(0f, activity.streamView.translationX, 0f)
                    assertEquals(0f, activity.streamView.translationY, 0f)
                    assertEquals("Transparent top/bottom gutter remains",
                        activity.window.decorView.height, activity.streamView.height)
                    assertEquals(activity.window.decorView.width, activity.streamView.width)
                    val video = videoView(activity)
                    assertEquals("Native video frame retained the old horizontal offset",
                        activity.streamView.left, video.left)
                    assertEquals("Native video frame retained the old vertical offset",
                        activity.streamView.top, video.top)
                    assertEquals("Video layer is shifted horizontally", activity.streamView.x, video.x, 0f)
                    assertEquals("Video layer is shifted vertically", activity.streamView.y, video.y, 0f)
                    assertEquals(activity.streamView.width, video.width)
                    assertEquals(activity.streamView.height, video.height)
                    val viewport = checkNotNull(nativeViewport(video))
                    val viewportLocation = IntArray(2)
                    val streamLocation = IntArray(2)
                    viewport.getLocationInWindow(viewportLocation)
                    activity.streamView.getLocationInWindow(streamLocation)
                    assertEquals("Native viewport is shifted horizontally",
                        streamLocation[0], viewportLocation[0])
                    assertEquals("Native viewport is shifted vertically",
                        streamLocation[1], viewportLocation[1])
                    assertEquals(activity.streamView.width, viewport.width)
                    assertEquals(activity.streamView.height, viewport.height)
                    assertEquals("Native clipping retained part of the previous window",
                        Rect(width / 2, height / 2, width / 2, height / 2),
                        nativeClip(viewport))
                    assertFalse(activity.isDestroyed)
                }
            }
        }
    }

    private fun videoOutput(activity: Game): SpatialVideoOutput =
        Game::class.java.getDeclaredField("spatialVideoOutput").apply {
            isAccessible = true
        }.get(activity) as SpatialVideoOutput

    private fun videoView(activity: Game): ComposeView {
        val output = videoOutput(activity)
        return output.javaClass.declaredFields.mapNotNull { field ->
            if (!View::class.java.isAssignableFrom(field.type)) return@mapNotNull null
            field.isAccessible = true
            field.get(output) as? ComposeView
        }.single()
    }

    private fun nativeViewport(view: View): View? {
        // The SDK marks this implementation class internal in Kotlin. Inspect
        // its Android View geometry without calling SDK-internal methods.
        if (view.javaClass.name == "com.pico.spatial.core.container.SpatialView") return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                nativeViewport(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun nativeClip(viewport: View): Rect {
        // Read the attributes actually published by SpaceOS, rather than
        // recalculating from a layout which may have settled only afterwards.
        // Clip values are center distances in each direction, not Rect edges.
        val nativeView = (viewport as ViewGroup).getChildAt(0)
        val attributes = Class.forName("android.view.SpaceViewUtils")
            .getMethod("getSpatialViewAttributes", View::class.java).invoke(null, nativeView)
        val attributesClass = attributes.javaClass
        return Rect(attributesClass.getMethod("getClipRect").invoke(attributes) as Rect)
    }

    private fun awaitStreamBounds(activity: Game, width: Int, height: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        var description = ""
        do {
            var ready = false
            instrumentation.runOnMainSync {
                val decor = activity.window.decorView
                val stream = activity.streamView
                val video = videoView(activity)
                val restriction = readWindowResizeRestriction(activity)
                val viewport = nativeViewport(video)
                val clip = viewport?.let { nativeClip(it) }
                ready = restriction == 1 && decor.width == width && decor.height == height &&
                    stream.width == width && stream.height == height &&
                    stream.scaleX == 1f && stream.scaleY == 1f &&
                    stream.translationX == 0f && stream.translationY == 0f &&
                    video.width == stream.width && video.height == stream.height &&
                    video.x == stream.x && video.y == stream.y &&
                    video.left == stream.left && video.top == stream.top &&
                    viewport != null && viewport.width == width && viewport.height == height &&
                    clip == Rect(width / 2, height / 2, width / 2, height / 2)
                description = "decor=${decor.width}x${decor.height}, " +
                    "stream=${stream.width}x${stream.height}, " +
                    "zoom=${stream.scaleX},${stream.scaleY}, " +
                    "translation=${stream.translationX},${stream.translationY}, " +
                    "video=${video.width}x${video.height}@${video.x},${video.y}, " +
                    "clip=$clip, restriction=$restriction"
            }
            if (ready) return
            Thread.sleep(50)
        } while (System.nanoTime() < deadline)
        assertTrue("Stream did not reset to ${width}x${height}: $description", false)
    }

    @Test
    fun gameEntryAndReturnPreserveOriginalLaunchMode() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val resumed = CountDownLatch(1)
        val destroyed = CountDownLatch(1)
        val game = AtomicReference<Game?>()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is Game) {
                when (stage) {
                    Stage.CREATED -> {
                        game.set(activity)
                        // Exercise real Game.onCreate(), but keep Surface callbacks
                        // from starting a host connection or a video decoder.
                        activity.findViewById<StreamView>(R.id.surfaceView)
                            .holder.removeCallback(activity)
                    }
                    Stage.RESUMED -> resumed.countDown()
                    Stage.DESTROYED -> destroyed.countDown()
                    else -> Unit
                }
            }
        }
        monitor.addLifecycleCallback(callback)
        try {
            ActivityScenario.launch(PcView::class.java).use { scenario ->
                var launcherTask = -1
                var launcher: PcView? = null
                var launcherRestriction = -1
                scenario.onActivity { activity ->
                    launcher = activity
                    launcherTask = activity.taskId
                    launcherRestriction = readWindowResizeRestriction(activity)
                    activity.startActivity(Intent(activity, Game::class.java)
                        .putExtra(Game.EXTRA_APP_ID, 1)
                        .putExtra(Game.EXTRA_APP_NAME, "app")
                        .putExtra(Game.EXTRA_HOST, "127.0.0.1")
                        .putExtra(Game.EXTRA_PORT, 1))
                }
                assertTrue("Game did not reach resumed state",
                    resumed.await(20, TimeUnit.SECONDS))
                awaitUniformStreamWindow(checkNotNull(game.get()))
                instrumentation.runOnMainSync {
                    val activity = checkNotNull(game.get())
                    // Preserve upstream singleTask, which may use a separate task.
                    val info = activity.packageManager.getActivityInfo(
                        ComponentName(activity, Game::class.java), PackageManager.GET_META_DATA,
                    )
                    assertEquals("Game launch mode differs from upstream",
                        ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
                    assertEquals("Streaming window must resize proportionally", 1,
                        info.metaData.getInt("pico.spatial.windowcontainer.resizerestriction"))
                    val theme = activity.obtainStyledAttributes(
                        intArrayOf(android.R.attr.windowBackground,
                            android.R.attr.windowBackgroundFallback),
                    )
                    try {
                        assertNull("Streaming theme still creates a background Drawable",
                            theme.getDrawable(0))
                        assertNull("Streaming theme still creates a fallback background",
                            theme.getDrawable(1))
                    } finally {
                        theme.recycle()
                    }
                    assertNull("Streaming window still draws a background",
                        activity.window.decorView.background)
                    assertEquals("UI window cannot composite over Spatial video",
                        PixelFormat.TRANSLUCENT, activity.window.attributes.format)
                    assertTrue("Original streaming XML view is missing",
                        activity.findViewById<View>(R.id.surfaceView).isAttachedToWindow)
                    assertFalse(activity.isDestroyed)
                    activity.finish()
                }
                assertTrue("Game did not close", destroyed.await(20, TimeUnit.SECONDS))
                awaitWindowResizeRestriction(checkNotNull(launcher), launcherRestriction)
                scenario.onActivity { activity ->
                    assertEquals(launcherTask, activity.taskId)
                    assertFalse(activity.isFinishing)
                    assertFalse(activity.isDestroyed)
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                game.get()?.takeUnless { it.isDestroyed }?.finish()
                monitor.removeLifecycleCallback(callback)
            }
        }
    }

    @Test
    fun videoComponentRetainsItsSurfaceAcrossWindowResizes() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        ActivityScenario.launch(PcView::class.java).use { scenario ->
            val ready = CountDownLatch(1)
            val error = AtomicReference<Throwable?>()
            var output: SpatialVideoOutput? = null
            var preview: FrameLayout? = null
            try {
                scenario.onActivity { activity ->
                    // Decor survives PcView's content refresh on configuration changes.
                    val frame = FrameLayout(activity)
                    preview = frame
                    (activity.window.decorView as ViewGroup).addView(
                        frame, FrameLayout.LayoutParams(-1, -1),
                    )
                    val stream = StreamView(activity).apply {
                        setDesiredAspectRatio(16.0 / 9.0)
                    }
                    frame.addView(stream, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
                    output = SpatialPlatform.attachVideo(
                        activity, stream, 1280, 720,
                        onReady = { ready.countDown() },
                        onError = { error.set(it); ready.countDown() },
                    )
                    assertTrue("Spatial video output was not attached", output != null)
                }
                assertTrue("VideoComponent did not initialize", ready.await(20, TimeUnit.SECONDS))
                assertTrue("VideoComponent failed: ${error.get()?.stackTraceToString()}",
                    error.get() == null)
                val originalSurface = checkNotNull(output?.surface)
                assertTrue("Invalid initial video Surface", originalSurface.isValid)
                for ((width, height) in listOf(960 to 540, 720 to 960, 1080 to 720)) {
                    resizeAndAwait(scenario, width, height)
                    scenario.onActivity { activity ->
                        assertSame("Resize replaced the decoder Surface", originalSurface, output?.surface)
                        assertTrue("Resize invalidated the video Surface", originalSurface.isValid)
                        assertTrue("Video view detached during resize", preview?.isAttachedToWindow == true)
                        assertFalse(activity.isDestroyed)
                    }
                }
            } finally {
                scenario.onActivity {
                    output?.close()
                    preview?.let { frame -> (frame.parent as? ViewGroup)?.removeView(frame) }
                }
            }
        }
    }

    @Test
    fun launcherRemainsAliveWhenWindowChangesAspectRatio() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        ActivityScenario.launch(PcView::class.java).use { scenario ->
            var originalActivity: PcView? = null
            scenario.onActivity { originalActivity = it }
            resizeAndAwait(scenario, 960, 540)
            resizeAndAwait(scenario, 720, 960)
            resizeAndAwait(scenario, 1080, 720)
            scenario.onActivity { activity ->
                assertSame("Resize recreated the launcher", originalActivity, activity)
                assertFalse(activity.isFinishing)
                assertFalse(activity.isDestroyed)
            }
        }
    }

    private fun awaitUniformStreamWindow(activity: Game) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val managerClass = Class.forName("com.spatial.app.SpatialContainerManager")
        val manager = managerClass.getMethod("getInstance").invoke(null)
        val readContainer = managerClass.getMethod("getContainerByContext",
            android.content.Context::class.java)
        val readRestriction = Class.forName("com.spatial.app.BaseWindowContainer")
            .getMethod("getResizeRestriction")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var restriction = -1
        var actualWidth = 0
        var actualHeight = 0
        var expectedWidth = 0
        var expectedHeight = 0
        var surfaceReady = false
        do {
            instrumentation.runOnMainSync {
                readContainer.invoke(manager, activity)?.let {
                    restriction = readRestriction.invoke(it) as Int
                }
                val decor = activity.window.decorView
                actualWidth = decor.width
                actualHeight = decor.height
                val preferences = PreferenceConfiguration.readPreferences(activity)
                expectedWidth = preferences.width
                expectedHeight = preferences.height
                surfaceReady = videoOutput(activity).surface?.isValid == true
            }
            if (restriction == 1 && actualWidth == expectedWidth &&
                actualHeight == expectedHeight && surfaceReady) return
            Thread.sleep(50)
        } while (System.nanoTime() < deadline)
        assertEquals("Runtime stream resize restriction", 1, restriction)
        assertEquals("Initial stream window width", expectedWidth, actualWidth)
        assertEquals("Initial stream window height", expectedHeight, actualHeight)
        assertTrue("Video Surface did not initialize after window layout", surfaceReady)
    }

    private fun readWindowResizeRestriction(activity: Activity): Int {
        val managerClass = Class.forName("com.spatial.app.SpatialContainerManager")
        val manager = managerClass.getMethod("getInstance").invoke(null)
        val container = checkNotNull(managerClass.getMethod("getContainerByContext",
            android.content.Context::class.java).invoke(manager, activity))
        return Class.forName("com.spatial.app.BaseWindowContainer")
            .getMethod("getResizeRestriction").invoke(container) as Int
    }

    private fun awaitWindowResizeRestriction(activity: Activity, expected: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var actual = -1
        do {
            instrumentation.runOnMainSync { actual = readWindowResizeRestriction(activity) }
            if (actual == expected) return
            Thread.sleep(50)
        } while (System.nanoTime() < deadline)
        assertEquals("Launcher resize policy changed after streaming", expected, actual)
    }

    private fun resizeAndAwait(
        scenario: ActivityScenario<PcView>,
        widthDp: Int,
        heightDp: Int,
    ) {
        val resized = CountDownLatch(1)
        var listener: View.OnLayoutChangeListener? = null
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val density = activity.resources.displayMetrics.density
            val widthPx = (widthDp * density).toInt()
            val heightPx = (heightDp * density).toInt()
            val beforeWidth = view.width
            val beforeHeight = view.height
            listener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                val width = right - left
                val height = bottom - top
                if (width > 0 && height > 0 &&
                    (width != beforeWidth || height != beforeHeight) &&
                    (width > height) == (widthDp > heightDp)) {
                    resized.countDown()
                }
            }
            view.addOnLayoutChangeListener(listener)
            assertTrue("SpaceOS rejected window resize",
                SpatialContainerUtils.resizeCurrentWindowContainer(activity, widthPx, heightPx))
        }
        try {
            assertTrue("Window did not receive resized bounds", resized.await(10, TimeUnit.SECONDS))
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                assertTrue("Window has the wrong aspect direction",
                    (view.width > view.height) == (widthDp > heightDp))
            }
        } finally {
            scenario.onActivity { it.window.decorView.removeOnLayoutChangeListener(listener) }
        }
    }
}
