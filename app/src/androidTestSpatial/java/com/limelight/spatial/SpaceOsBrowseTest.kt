package com.limelight.spatial

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.limelight.PcView
import com.limelight.R
import com.limelight.preferences.StreamSettings
import com.limelight.preferences.BackgroundSource
import com.limelight.ui.PixelMapBackgroundDrawable
import com.limelight.showAppThemeSheet
import com.limelight.utils.AboutDialogLauncher
import com.limelight.utils.AppTheme
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit
import java.lang.ref.WeakReference

/** Verifies real native window ownership, live XML navigation and shared image identity. */
@RunWith(AndroidJUnit4::class)
class SpaceOsBrowseTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var originalSource: String? = null
    private var sourceSaved = false
    private var originalBackgroundExtras: Map<String, Any?> = emptyMap()

    @Before fun avoidRandomImageDownloadsInWindowTests() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        originalSource = prefs.getString("background_source", null)
        originalBackgroundExtras = listOf(BackgroundSource.KEY_API_URL,
            BackgroundSource.KEY_LOCAL_PATH, BackgroundSource.KEY_DIALOG_SHOWN)
            .associateWith { prefs.all[it] }
        sourceSaved = true
        prefs.edit().putString("background_source", "none").commit()
        com.limelight.preferences.BackgroundSource.invalidateResolvedTarget()
    }

    @After fun restoreUserImageSource() {
        if (!sourceSaved) return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit().also {
            if (originalSource == null) it.remove("background_source") else it.putString("background_source", originalSource)
            originalBackgroundExtras.forEach { (key, value) ->
                when (value) {
                    null -> it.remove(key)
                    is String -> it.putString(key, value)
                    is Boolean -> it.putBoolean(key, value)
                }
            }
        }.commit()
        com.limelight.preferences.BackgroundSource.invalidateResolvedTarget()
    }

    private fun launch(): ActivityScenario<PcView> {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        return ActivityScenario.launch(PcView::class.java).also { scenario ->
            await(scenario) { it.findViewById<View>(R.id.settingsButton)?.isShown == true }
        }
    }

    private fun await(scenario: ActivityScenario<PcView>, ready: (PcView) -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
        do {
            var complete = false
            scenario.onActivity { complete = ready(it) }
            if (complete) return
            Thread.sleep(40)
        } while (System.nanoTime() < deadline)
        fail("Browse page did not settle")
    }

    private fun fragment(activity: PcView): StreamSettings.SettingsFragment =
        activity.supportFragmentManager.findFragmentById(R.id.preference_container) as StreamSettings.SettingsFragment

    private fun container(activity: PcView): Int {
        val managerClass = Class.forName("com.spatial.app.SpatialContainerManager")
        val manager = managerClass.getMethod("getInstance").invoke(null)
        val container = managerClass.getMethod("getContainerByContext", android.content.Context::class.java)
            .invoke(manager, activity)
        return Class.forName("com.spatial.app.BaseAppContainer").getMethod("getContainerId").invoke(container) as Int
    }

    private fun nativeAttributes(dialog: Dialog): Any =
        Class.forName("android.view.SpaceWindowManager")
            .getMethod("getSpaceWindowAttributes", WindowManager.LayoutParams::class.java)
            .invoke(null, dialog.window!!.attributes)

    private fun backdrop(activity: PcView): SpatialBrowseBackdrop =
        PcView::class.java.getDeclaredMethod("getBrowseBackdrop").apply { isAccessible = true }
            .invoke(activity) as SpatialBrowseBackdrop

    private fun rear(backdrop: SpatialBrowseBackdrop): View =
        SpatialBrowseBackdrop::class.java.getDeclaredField("rear").apply { isAccessible = true }
            .get(backdrop) as View

    private fun requestedBlur(backdrop: SpatialBrowseBackdrop): Int {
        val controller = SpatialBrowseBackdrop::class.java.getDeclaredField("windowBlur")
            .apply { isAccessible = true }.get(backdrop)
        return com.limelight.ui.WindowBackgroundBlurController::class.java.getDeclaredField("appliedRadius")
            .apply { isAccessible = true }.getInt(controller)
    }

    private fun nativeRearWindow(): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys window windows")
        val dump = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader().use { it.readText() }
        val ownerUid = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.uid
        return Regex("(?ms)^  Window #\\d+ Window\\{[^\\n]* Moonlight shared background\\}:\\r?\\n.*?(?=^  Window #|\\z)")
            .findAll(dump).map { it.value }.firstOrNull { it.contains("mOwnerUid=$ownerUid") }
            ?: error("Native shared background window is missing for uid=$ownerUid")
    }

    private fun assertDefaultBackground(activity: PcView) {
        val owner = backdrop(activity)
        val view = rear(owner)
        assertFalse("Default is a drawable, not a downloaded image", owner.hasImage())
        assertNull("Default must not create a foreground image",
            activity.findViewById<ImageView>(R.id.pcBackgroundImage).drawable)
        val actual = android.graphics.Bitmap.createBitmap(view.width, view.height,
            android.graphics.Bitmap.Config.ARGB_8888)
        val expected = android.graphics.Bitmap.createBitmap(view.width, view.height,
            android.graphics.Bitmap.Config.ARGB_8888)
        try {
            view.invalidate()
            view.draw(android.graphics.Canvas(actual))
            PixelMapBackgroundDrawable(activity).apply {
                setBounds(0, 0, view.width, view.height)
                draw(android.graphics.Canvas(expected))
            }
            for ((x, y) in listOf(view.width / 3 to view.height / 3,
                view.width / 2 to view.height / 2, view.width * 2 / 3 to view.height * 2 / 3)) {
                assertEquals("Default must remain opaque inside the window",
                    255, android.graphics.Color.alpha(actual.getPixel(x, y)))
                assertEquals("Rear must display the upstream default pattern",
                    expected.getPixel(x, y), actual.getPixel(x, y))
            }
            assertTrue("Default retains the outer fade",
                android.graphics.Color.alpha(actual.getPixel(0, view.height / 2)) <= 5)
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    @Test fun firstLaunchDefaultSurvivesClosingAndRelaunching() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
            .remove(BackgroundSource.KEY_SOURCE).remove(BackgroundSource.KEY_API_URL)
            .remove(BackgroundSource.KEY_LOCAL_PATH).remove(BackgroundSource.KEY_DIALOG_SHOWN).commit()
        BackgroundSource.invalidateResolvedTarget()
        repeat(2) {
            launch().use { scenario ->
                await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
                scenario.onActivity {
                    assertSame(BackgroundSource.Auto, BackgroundSource.current(it))
                    assertDefaultBackground(it)
                }
            }
        }
    }

    @Test fun onlyExplicitNoneExposesSpaceAcrossSettingsAndWindowLifecycle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BackgroundSource.setActive(context, BackgroundSource.Auto)
        launch().use { scenario ->
            await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
            scenario.onActivity {
                assertDefaultBackground(it)
                it.openSettingsPage()
                assertDefaultBackground(it)
                assertTrue(it.handleSettingsPageBack())
                backdrop(it).clear()
                backdrop(it).stop()
                assertFalse(rear(backdrop(it)).isAttachedToWindow)
                backdrop(it).start()
            }
            await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
            scenario.onActivity {
                assertDefaultBackground(it)
                BackgroundSource.setActive(it, BackgroundSource.None)
            }
            await(scenario) { !rear(backdrop(it)).isAttachedToWindow }
            scenario.onActivity {
                assertFalse(backdrop(it).hasImage())
                it.openSettingsPage()
                assertFalse(rear(backdrop(it)).isAttachedToWindow)
                assertNull(it.findViewById<ImageView>(R.id.pcBackgroundImage).drawable)
                assertTrue(it.handleSettingsPageBack())
                BackgroundSource.setActive(it, BackgroundSource.Auto)
            }
            await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
            scenario.onActivity { assertDefaultBackground(it) }
        }
    }

    @Test fun blankApiAndMissingLocalKeepUpstreamDefaultFallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        for (source in listOf(BackgroundSource.Api, BackgroundSource.Local)) {
            prefs.edit().putString(BackgroundSource.KEY_SOURCE, source.prefValue)
                .putBoolean(BackgroundSource.KEY_DIALOG_SHOWN, true)
                .putString(BackgroundSource.KEY_API_URL, "")
                .putString(BackgroundSource.KEY_LOCAL_PATH,
                    java.io.File(context.cacheDir, "missing-background-source.png").absolutePath).commit()
            BackgroundSource.invalidateResolvedTarget()
            launch().use { scenario ->
                await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
                scenario.onActivity { assertDefaultBackground(it) }
            }
        }
    }

    @Test fun failedImageDecodeKeepsDefaultUntilUserChoosesNone() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(context.cacheDir, "invalid-background-source.png")
        file.writeText("not an image")
        try {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(BackgroundSource.KEY_SOURCE, BackgroundSource.Local.prefValue)
                .putString(BackgroundSource.KEY_LOCAL_PATH, file.absolutePath)
                .putBoolean(BackgroundSource.KEY_DIALOG_SHOWN, true).commit()
            BackgroundSource.invalidateResolvedTarget()
            launch().use { scenario ->
                await(scenario) {
                    val job = PcView::class.java.getDeclaredField("backgroundLoadJob")
                        .apply { isAccessible = true }.get(it) as? kotlinx.coroutines.Job
                    job?.isCompleted == true && rear(backdrop(it)).isAttachedToWindow &&
                        rear(backdrop(it)).width > 0
                }
                scenario.onActivity {
                    assertSame(BackgroundSource.Local, BackgroundSource.current(it))
                    assertDefaultBackground(it)
                    it.openSettingsPage()
                    assertDefaultBackground(it)
                    assertTrue(it.handleSettingsPageBack())
                    BackgroundSource.setActive(it, BackgroundSource.None)
                }
                await(scenario) { !rear(backdrop(it)).isAttachedToWindow }
            }
        } finally { file.delete() }
    }

    @Test fun localImageLoadsIntoTheSameRearLayerAndNoneRemovesIt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File(context.cacheDir, "valid-background-source.png")
        val bitmap = android.graphics.Bitmap.createBitmap(64, 64,
            android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.CYAN) }
        try {
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(BackgroundSource.KEY_SOURCE, BackgroundSource.Local.prefValue)
                .putString(BackgroundSource.KEY_LOCAL_PATH, file.absolutePath)
                .putBoolean(BackgroundSource.KEY_DIALOG_SHOWN, true).commit()
            BackgroundSource.invalidateResolvedTarget()
            launch().use { scenario ->
                await(scenario) {
                    backdrop(it).hasImage() && rear(backdrop(it)).isAttachedToWindow &&
                        rear(backdrop(it)).width > 0
                }
                scenario.onActivity {
                    val view = rear(backdrop(it))
                    val actual = android.graphics.Bitmap.createBitmap(view.width, view.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        view.invalidate()
                        view.draw(android.graphics.Canvas(actual))
                        assertEquals("Local image must replace the default in the rear layer",
                            android.graphics.Color.CYAN, actual.getPixel(view.width / 2, view.height / 2))
                        assertNull(it.findViewById<ImageView>(R.id.pcBackgroundImage).drawable)
                    } finally { actual.recycle() }
                    BackgroundSource.setActive(it, BackgroundSource.None)
                }
                await(scenario) { !rear(backdrop(it)).isAttachedToWindow && !backdrop(it).hasImage() }
                scenario.onActivity { BackgroundSource.setActive(it, BackgroundSource.Auto) }
                await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
                scenario.onActivity { assertDefaultBackground(it) }
            }
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    @Test fun transparentImagePixelsDoNotActLikeTheNoneSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BackgroundSource.setActive(context, BackgroundSource.Auto)
        val bitmap = android.graphics.Bitmap.createBitmap(64, 64,
            android.graphics.Bitmap.Config.ARGB_8888)
        try {
            launch().use { scenario ->
                await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 }
                scenario.onActivity {
                    assertTrue(backdrop(it).show(bitmap))
                    val view = rear(backdrop(it))
                    val pixels = android.graphics.Bitmap.createBitmap(view.width, view.height,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        view.invalidate()
                        view.draw(android.graphics.Canvas(pixels))
                        assertEquals(255, android.graphics.Color.alpha(
                            pixels.getPixel(view.width / 2, view.height / 2)))
                        assertTrue(android.graphics.Color.alpha(
                            pixels.getPixel(0, view.height / 2)) <= 5)
                    } finally { pixels.recycle() }
                }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun sharedRearImagePreservesEachPageTreatmentAndInputOwnership() {
        launch().use { scenario ->
            val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(android.graphics.Color.WHITE) }
            var originalRootBackground: android.graphics.drawable.Drawable? = null
            var originalFormat = 0
            var expectedOffset = 0f
            scenario.onActivity {
                originalRootBackground = it.findViewById<View>(R.id.pcViewRootLayout).background
                originalFormat = it.window.attributes.format
                expectedOffset = -(16 * it.resources.displayMetrics.density).toInt().coerceAtLeast(1).toFloat()
                assertTrue(backdrop(it).show(bitmap))
            }
            await(scenario) { rear(backdrop(it)).isAttachedToWindow && rear(backdrop(it)).width > 0 &&
                it.findViewById<View>(R.id.pcViewRootLayout).alpha == 1f }
            val nativeWindow = nativeRearWindow()
            assertTrue("Decoration must attach to the original container", nativeWindow.contains("isViewAttachment=true"))
            assertTrue("Decoration must not redefine the container or Caption Bar bounds",
                nativeWindow.contains("isViewAttachmentDecoupled=true"))
            assertTrue("Background must not enlarge the extension envelope used by the Caption Bar",
                nativeWindow.contains("isExtWin=false"))
            assertTrue("Android media child must avoid PICO's zero-origin parent-container override",
                nativeWindow.contains("parentContainerId=0,"))
            val offset = Regex("offset=\\[[^,]+, [^,]+, ([^\\]]+)\\]")
                .find(nativeWindow)?.groupValues?.get(1)?.toFloat()
            assertNotNull("Native rear offset was not published", offset)
            assertEquals("Native background must actually move behind its owner", expectedOffset, offset!!, 0f)
            val position = Regex("posZ=([^,]+)").find(nativeWindow)?.groupValues?.get(1)?.toFloat()
            assertEquals("Non-extension decoration must explicitly stay behind the original UI",
                expectedOffset, position ?: Float.NaN, 0f)
            android.util.Log.i("BackdropEvidence", "native offsetZ=$offset; owner format=TRANSLUCENT")
            scenario.onActivity { activity ->
                val launchTheme = activity.resources.newTheme().apply {
                    applyStyle(activity.packageManager.getActivityInfo(activity.componentName, 0).theme, true)
                }
                val launchAlpha = launchTheme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
                try {
                    assertTrue("Manifest launch theme must preserve Activity alpha before the splash handoff",
                        launchAlpha.getBoolean(0, false))
                } finally { launchAlpha.recycle() }
                val backdrop = backdrop(activity)
                val rear = rear(backdrop)
                assertTrue("Rear image must satisfy the existing image-save readiness guard", backdrop.hasImage())
                assertEquals("PCView must not blur the background", 0, requestedBlur(backdrop))
                assertEquals(android.graphics.PixelFormat.TRANSLUCENT, activity.window.attributes.format)
                assertEquals("Foreground window must not paint a second background",
                    android.graphics.Color.TRANSPARENT,
                    (activity.window.decorView.background as android.graphics.drawable.ColorDrawable).color)
                assertFalse("Foreground renderer must clear removed controls",
                    activity.window.decorView.isOpaque)
                val fallback = activity.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackgroundFallback))
                try {
                    assertNull("Android must not substitute colorBackground over the shared image", fallback.getDrawable(0))
                } finally { fallback.recycle() }
                assertSame(bitmap, SpatialBrowseBackdrop::class.java.getDeclaredField("source")
                    .apply { isAccessible = true }.get(backdrop))
                val params = rear.layoutParams as WindowManager.LayoutParams
                val expectedRing = (32 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                assertEquals("Expanded texture must start left of the original client", -expectedRing, params.x)
                assertEquals("Expanded texture must start above the original client", -expectedRing, params.y)
                assertTrue("Native geometry must preserve the negative origin, not only LayoutParams",
                    nativeWindow.contains("frame=[${-expectedRing},${-expectedRing}]"))
                assertEquals("Rear background must stay below the main Android UI",
                    WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA, params.type)
                assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
                assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                assertFalse(rear.isClickable)
                assertFalse(rear.isFocusable)
                assertNull(activity.findViewById<ImageView>(R.id.pcBackgroundImage).drawable)
                val page = activity.findViewById<ImageView>(R.id.pcBackgroundImage)
                assertNotNull("Original UI plane must retain the page treatment", page.background)
                val drawn = android.graphics.Bitmap.createBitmap(rear.width, rear.height, android.graphics.Bitmap.Config.ARGB_8888)
                rear.invalidate()
                rear.draw(android.graphics.Canvas(drawn))
                assertEquals("Negative Z must contain only the unshaded source",
                    android.graphics.Color.WHITE,
                    drawn.getPixel(rear.width / 2, rear.height / 2))
                val ring = (rear.width - activity.window.decorView.width) / 2
                assertEquals("Page shade must preserve the system's rounded interaction corner",
                    android.graphics.Color.WHITE, drawn.getPixel(ring + 1, ring + 1))
                for (horizontal in listOf(true, false)) {
                    val length = if (horizontal) rear.width else rear.height
                    fun alpha(at: Int) = android.graphics.Color.alpha(drawn.getPixel(
                        if (horizontal) at else rear.width / 2,
                        if (horizontal) rear.height / 2 else at))
                    assertTrue("Outer edge must fade to transparent", alpha(0) <= 5)
                    assertTrue("Opposite outer edge must fade to transparent", alpha(length - 1) <= 5)
                    assertTrue("Outside ring must contain partial alpha", alpha(ring / 2) in 100..155)
                    assertTrue("Fade must progress continuously towards the client region",
                        alpha(ring / 4) < alpha(ring / 2) && alpha(ring / 2) < alpha(ring * 3 / 4))
                    assertEquals(255, alpha(ring + 1))
                }
                drawn.recycle()
                val decor = activity.window.decorView
                assertSame("Page treatment must belong to the original Activity plane", decor, page.rootView)
                val foreground = android.graphics.Bitmap.createBitmap(page.width, page.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                // Isolate the real ImageView; toolbar, guide and system chrome
                // pixels are unrelated to the page treatment being verified.
                page.invalidate()
                page.draw(android.graphics.Canvas(foreground))
                val pcAlpha = android.graphics.Color.alpha(foreground.getPixel(page.width / 2, page.height / 2))
                foreground.recycle()
                assertEquals("PCView shade must be on the original UI plane", 120, pcAlpha)
                android.util.Log.i("BackdropEvidence", "foreground alpha=$pcAlpha; outer edges transparent; ring alpha continuous")
                activity.findViewById<View>(R.id.settingsButton).performClick()
            }
            await(scenario) { it.isSettingsPageVisible() }
            scenario.onActivity { activity ->
                assertNull(activity.findViewById<View>(R.id.settingsBackgroundImage))
                val overlayColor = androidx.core.content.ContextCompat.getColor(
                    activity, R.color.settings_background_overlay)
                assertEquals("Settings overlay must remain in the original UI",
                    overlayColor,
                    (activity.findViewById<View>(R.id.settingsBackgroundOverlay).background as
                        android.graphics.drawable.ColorDrawable).color)
                val decor = activity.window.decorView
                val page = activity.findViewById<ImageView>(R.id.pcBackgroundImage)
                val overlay = activity.findViewById<View>(R.id.settingsBackgroundOverlay)
                assertSame(decor, page.rootView)
                assertSame(decor, overlay.rootView)
                val pixels = android.graphics.Bitmap.createBitmap(page.width, page.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(pixels)
                page.invalidate()
                page.draw(canvas)
                val settingsAlpha = android.graphics.Color.alpha(pixels.getPixel(page.width / 2, page.height / 2))
                overlay.invalidate()
                overlay.draw(canvas)
                val actualTreatment = pixels.getPixel(page.width / 2, page.height / 2)
                assertEquals("Settings must draw only its original overlay, with no second image",
                    overlayColor, actualTreatment)
                pixels.recycle()
                android.util.Log.i("BackdropEvidence", "settings foreground alpha=$settingsAlpha")
                assertEquals("Settings must not paint a bitmap or PCView shade in the foreground", 0, settingsAlpha)
                assertTrue("Settings must request native background blur", requestedBlur(backdrop(activity)) > 0)
                assertNull("Settings must not restore a foreground image drawable", page.drawable)
                android.util.Log.i("BackdropEvidence", "native blur requested=${requestedBlur(backdrop(activity))}; " +
                    "system enabled=${activity.windowManager.isCrossWindowBlurEnabled}")
                val rear = rear(backdrop(activity))
                assertTrue("Settings must keep the same valid source", backdrop(activity).hasImage())
                assertSame(bitmap, SpatialBrowseBackdrop::class.java.getDeclaredField("source")
                    .apply { isAccessible = true }.get(backdrop(activity)))
                val treated = android.graphics.Bitmap.createBitmap(rear.width, rear.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                // A new software target has no retained pixels. Request a full
                // redraw after the native traversal has consumed dirty flags.
                rear.invalidate()
                rear.draw(android.graphics.Canvas(treated))
                val actual = treated.getPixel(rear.width / 2, rear.height / 2)
                assertEquals("Settings must not shade or blur the negative Z plane",
                    android.graphics.Color.WHITE, actual)
                treated.recycle()
                assertTrue(activity.handleSettingsPageBack())
                assertEquals("Returning to PCView must clear native blur", 0, requestedBlur(backdrop(activity)))
                assertSame(page, activity.findViewById<ImageView>(R.id.pcBackgroundImage))
                val pcPixels = android.graphics.Bitmap.createBitmap(page.width, page.height,
                    android.graphics.Bitmap.Config.ARGB_8888)
                page.draw(android.graphics.Canvas(pcPixels))
                assertEquals(android.graphics.Color.argb(120, 0, 0, 0),
                    pcPixels.getPixel(page.width / 2, page.height / 2))
                assertEquals("Page shade must preserve the interaction corner",
                    0, android.graphics.Color.alpha(pcPixels.getPixel(1, 1)))
                pcPixels.recycle()
                backdrop(activity).clear()
                assertEquals(0, requestedBlur(backdrop(activity)))
                assertFalse(backdrop(activity).hasImage())
                assertFalse(rear(backdrop(activity)).isAttachedToWindow)
                assertSame(originalRootBackground, activity.findViewById<View>(R.id.pcViewRootLayout).background)
                assertEquals(originalFormat, activity.window.attributes.format)
            }
            bitmap.recycle()
        }
    }

    @Test fun rearImageMatchesUpstreamCenterCropAcrossItsFullBoundsAndResizes() {
        launch().use { scenario ->
            var originalWidth = 0
            var originalHeight = 0
            scenario.onActivity {
                originalWidth = it.window.decorView.width
                originalHeight = it.window.decorView.height
            }
            for ((imageWidth, imageHeight) in listOf(320 to 160, 160 to 320, 160 to 160)) {
                val source = android.graphics.Bitmap.createBitmap(imageWidth, imageHeight,
                    android.graphics.Bitmap.Config.ARGB_8888)
                val colors = IntArray(imageWidth * imageHeight) { index ->
                    val x = index % imageWidth
                    val y = index / imageWidth
                    android.graphics.Color.rgb(x * 255 / (imageWidth - 1),
                        y * 255 / (imageHeight - 1), 128)
                }
                source.setPixels(colors, 0, imageWidth, 0, 0, imageWidth, imageHeight)
                try {
                    scenario.onActivity { assertTrue(backdrop(it).show(source)) }
                    await(scenario) { backdrop(it).hasImage() && rear(backdrop(it)).isAttachedToWindow }
                    for ((windowWidth, windowHeight) in listOf(
                        originalWidth to originalHeight, 720 to 960, originalWidth to originalHeight)) {
                        scenario.onActivity {
                            assertTrue(SpatialContainerUtils.resizeCurrentWindowContainer(it, windowWidth, windowHeight))
                        }
                        await(scenario) {
                            val margin = (32 * it.resources.displayMetrics.density).toInt().coerceAtLeast(1) * 2
                            it.window.decorView.width == windowWidth &&
                                it.window.decorView.height == windowHeight &&
                                rear(backdrop(it)).width == windowWidth + margin &&
                                rear(backdrop(it)).height == windowHeight + margin
                        }
                        scenario.onActivity { activity ->
                            val rear = rear(backdrop(activity))
                            val ring = (rear.width - windowWidth) / 2
                            // Use the original Android ImageView as the independent
                            // reference, including its integer translation rounding.
                            val reference = ImageView(activity).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                setImageBitmap(source)
                                measure(View.MeasureSpec.makeMeasureSpec(rear.width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(rear.height, View.MeasureSpec.EXACTLY))
                                layout(0, 0, rear.width, rear.height)
                            }
                            val expected = android.graphics.Bitmap.createBitmap(rear.width, rear.height,
                                android.graphics.Bitmap.Config.ARGB_8888)
                            val actual = android.graphics.Bitmap.createBitmap(rear.width, rear.height,
                                android.graphics.Bitmap.Config.ARGB_8888)
                            try {
                                reference.draw(android.graphics.Canvas(expected))
                                rear.invalidate()
                                rear.draw(android.graphics.Canvas(actual))
                                for (distance in listOf(ring / 2, ring * 3 / 4)) {
                                    for ((x, y) in listOf(rear.width / 2 to distance,
                                        rear.width / 2 to rear.height - 1 - distance,
                                        distance to rear.height / 2,
                                        rear.width - 1 - distance to rear.height / 2)) {
                                        val pixel = actual.getPixel(x, y)
                                        val referencePixel = expected.getPixel(x, y)
                                        assertTrue("Image fade must retain partial alpha",
                                            android.graphics.Color.alpha(pixel) in 100..205)
                                        for (channel in listOf<(Int) -> Int>(
                                            android.graphics.Color::red, android.graphics.Color::green,
                                            android.graphics.Color::blue)) {
                                            assertTrue("Full backdrop CENTER_CROP mismatch: image=$imageWidth×$imageHeight, " +
                                                "window=$windowWidth×$windowHeight, sample=($x,$y), " +
                                                "expected=$referencePixel, actual=$pixel",
                                                kotlin.math.abs(channel(pixel) - channel(referencePixel)) <= 3)
                                        }
                                    }
                                }
                                activity.openSettingsPage()
                                val page = activity.findViewById<ImageView>(R.id.pcBackgroundImage)
                                val foreground = android.graphics.Bitmap.createBitmap(windowWidth, windowHeight,
                                    android.graphics.Bitmap.Config.ARGB_8888)
                                try {
                                    page.invalidate()
                                    page.draw(android.graphics.Canvas(foreground))
                                    for ((x, y) in listOf(windowWidth / 3 to windowHeight / 3,
                                        windowWidth / 2 to windowHeight / 2,
                                        windowWidth * 2 / 3 to windowHeight * 2 / 3)) {
                                        val pixel = foreground.getPixel(x, y)
                                        assertEquals("Resizing settings must not reintroduce an image or PC shade",
                                            android.graphics.Color.TRANSPARENT, pixel)
                                    }
                                    assertNull(page.drawable)
                                    assertTrue(requestedBlur(backdrop(activity)) > 0)
                                    val after = android.graphics.Bitmap.createBitmap(rear.width, rear.height,
                                        android.graphics.Bitmap.Config.ARGB_8888)
                                    try {
                                        rear.invalidate()
                                        rear.draw(android.graphics.Canvas(after))
                                        assertTrue("Settings must preserve the complete rear image", actual.sameAs(after))
                                    } finally { after.recycle() }
                                } finally { foreground.recycle() }
                                assertTrue(activity.handleSettingsPageBack())
                            } finally {
                                actual.recycle()
                                expected.recycle()
                            }
                        }
                    }
                } finally {
                    scenario.onActivity { backdrop(it).clear() }
                    source.recycle()
                }
            }
        }
    }

    @Test fun rearSourceStaysSharpThroughLightDarkSettingsAndDetails() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val savedMode = AppTheme.getAppThemeMode(context)
        val savedAccent = AppTheme.getAccentMode(context)
        val source = android.graphics.Bitmap.createBitmap(256, 256,
            android.graphics.Bitmap.Config.ARGB_8888).apply {
            setPixels(IntArray(256 * 256) { index ->
                if ((index % 256 / 4 + index / 256 / 4) % 2 == 0)
                    android.graphics.Color.WHITE else android.graphics.Color.BLACK
            }, 0, 256, 0, 0, 256, 256)
        }
        try {
            for (mode in listOf(AppTheme.THEME_MODE_LIGHT, AppTheme.THEME_MODE_DARK)) {
                // PcView attaches a preference-resolved configuration context.
                // Select each theme before creating that Activity context.
                instrumentation.runOnMainSync { AppTheme.save(context, mode, savedAccent) }
                launch().use { scenario ->
                    var owner: SpatialBrowseBackdrop? = null
                    var baseline: android.graphics.Bitmap? = null
                    val night = if (mode == AppTheme.THEME_MODE_DARK)
                        android.content.res.Configuration.UI_MODE_NIGHT_YES
                    else android.content.res.Configuration.UI_MODE_NIGHT_NO
                    scenario.onActivity {
                        assertEquals(night, it.resources.configuration.uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        owner = backdrop(it)
                        assertTrue(owner!!.show(source))
                    }
                    await(scenario) { backdrop(it).hasImage() && rear(backdrop(it)).isAttachedToWindow }
                    fun checkRear(activity: PcView) {
                        assertSame(owner, backdrop(activity))
                        val rear = rear(backdrop(activity))
                        val pixels = android.graphics.Bitmap.createBitmap(rear.width, rear.height,
                            android.graphics.Bitmap.Config.ARGB_8888)
                        rear.invalidate()
                        rear.draw(android.graphics.Canvas(pixels))
                        if (baseline == null) baseline = pixels
                        else {
                            assertTrue("Settings and details must leave the $mode source plane unchanged",
                                baseline!!.sameAs(pixels))
                            pixels.recycle()
                        }
                    }
                    try {
                    scenario.onActivity { checkRear(it); it.openSettingsPage() }
                    await(scenario) { it.isSettingsPageVisible() && fragment(it).view != null }
                    scenario.onActivity { activity ->
                        checkRear(activity)
                        val overlay = activity.findViewById<View>(R.id.settingsBackgroundOverlay)
                        assertEquals(androidx.core.content.ContextCompat.getColor(activity,
                            R.color.settings_background_overlay),
                            (overlay.background as android.graphics.drawable.ColorDrawable).color)
                        val page = activity.findViewById<ImageView>(R.id.pcBackgroundImage)
                        val foreground = android.graphics.Bitmap.createBitmap(page.width, page.height,
                            android.graphics.Bitmap.Config.ARGB_8888)
                        page.invalidate()
                        page.draw(android.graphics.Canvas(foreground))
                        for (y in page.height / 3 until page.height * 2 / 3 step 17) {
                            for (x in page.width / 3 until page.width * 2 / 3 step 17) {
                                assertEquals("Neither theme may paint a second image on the settings plane",
                                    android.graphics.Color.TRANSPARENT, foreground.getPixel(x, y))
                            }
                        }
                        foreground.recycle()
                        assertNull(page.drawable)
                        assertTrue(requestedBlur(backdrop(activity)) > 0)
                    }
                    for (key in listOf("settings_picture_layout", "settings_gamepad", "settings_input")) {
                        scenario.onActivity { fragment(it).openSettingsScreen(key, null) }
                        await(scenario) { fragment(it).activeSettingsScreenKey == key }
                        scenario.onActivity {
                            checkRear(it)
                            assertTrue(requestedBlur(backdrop(it)) > 0)
                            assertTrue(it.handleSettingsPageBack())
                        }
                    }
                    scenario.onActivity {
                        assertTrue(it.handleSettingsPageBack())
                        assertEquals(0, requestedBlur(backdrop(it)))
                        checkRear(it)
                    }
                    } finally {
                        scenario.onActivity { backdrop(it).clear() }
                        baseline?.recycle()
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { AppTheme.save(context, savedMode, savedAccent) }
            source.recycle()
        }
    }

    @Test fun rearDecorationTracksResizeAndStopsWithItsOwner() {
        launch().use { scenario ->
            val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
                .apply { eraseColor(android.graphics.Color.LTGRAY) }
            var owner: SpatialBrowseBackdrop? = null
            scenario.onActivity { owner = backdrop(it); assertTrue(owner!!.show(bitmap)) }
            await(scenario) { rear(owner!!).isAttachedToWindow && rear(owner!!).width > 0 }
            for ((width, height) in listOf(720 to 960, 1080 to 720)) {
                scenario.onActivity { assertTrue(SpatialContainerUtils.resizeCurrentWindowContainer(it, width, height)) }
                await(scenario) {
                    val margin = (32 * it.resources.displayMetrics.density).toInt().coerceAtLeast(1) * 2
                    it.window.decorView.width == width && rear(owner!!).width == width + margin &&
                        rear(owner!!).height == height + margin
                }
            }
            scenario.onActivity {
                owner!!.stop()
                assertFalse(rear(owner!!).isAttachedToWindow)
                owner!!.start()
            }
            await(scenario) { rear(owner!!).isAttachedToWindow }
            scenario.onActivity { owner!!.clear(); assertFalse(rear(owner!!).isAttachedToWindow) }
            bitmap.recycle()
        }
    }

    private fun depth(dialog: Dialog): Int {
        val attributes = nativeAttributes(dialog)
        return Class.forName("android.view.ISpaceWindowAttributes")
            .getMethod("getSpaceLayerDepth").invoke(attributes) as Int
    }

    private fun topDialog(activity: PcView): Dialog {
        val windows = SpatialPresentation::class.java.getDeclaredField("windows").apply { isAccessible = true }
            .get(SpatialPresentation) as Map<*, *>
        return (windows[activity] as List<*>).asReversed().firstNotNullOf { entry ->
            val reference = entry!!.javaClass.getDeclaredField("dialog").apply { isAccessible = true }
                .get(entry) as? WeakReference<*>
            (reference?.get() as? Dialog)?.takeIf { it.isShowing }
        }
    }

    @Test fun settingsEntryAndLegacyIntentReuseTheBrowseWindow() {
        launch().use { scenario ->
            var original: PcView? = null
            var originalIntent: Intent? = null
            var task = 0
            var originalContainer = 0
            scenario.onActivity {
                original = it
                originalIntent = Intent(it.intent)
                task = it.taskId
                originalContainer = container(it)
                it.startActivity(StreamSettings.createIntent(it))
            }
            await(scenario) { it.isSettingsPageVisible() }
            scenario.onActivity {
                assertSame(original, it)
                assertEquals(task, it.taskId)
                assertEquals(originalContainer, container(it))
                assertTrue(it.handleSettingsPageBack())
                it.startActivity(Intent(it, StreamSettings::class.java))
            }
            // onNewIntent opens the page before the forwarding Activity has finished.
            // Wait for that complete lifecycle rather than closing the host while paused.
            await(scenario) {
                it.isSettingsPageVisible() &&
                    it.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    Stage.values().filter { stage -> stage != Stage.DESTROYED }.all { stage ->
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage)
                            .none { activity -> activity.javaClass == StreamSettings::class.java }
                    }
            }
            scenario.onActivity {
                assertSame(original, it)
                assertEquals(task, it.taskId)
                assertEquals(originalContainer, container(it))
                assertFalse(it.isFinishing)
                // ActivityScenario matches lifecycle events using its launch Intent,
                // including the API 29+ identifier replaced by a real onNewIntent.
                // Restore only test bookkeeping before verifying the actual close path.
                it.intent = requireNotNull(originalIntent)
                it.finish()
            }
            compose.waitUntil(10_000) { original?.isDestroyed == true }
        }
    }

    @Test fun systemPickerResultReturnsOnceToTheRestoredContent() {
        launch().use { scenario ->
            scenario.onActivity { activity ->
                var request = 0
                val registry = object : androidx.activity.result.ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int,
                        contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                        input: I, options: androidx.core.app.ActivityOptionsCompat?) {
                        request = requestCode
                    }
                }
                val results = mutableListOf<String>()
                fun content() = object : com.limelight.preferences.SettingsContentController(
                    com.limelight.preferences.SettingsContentHost(activity, activity.window,
                        Intent(), {}, activityResultRegistry = registry)) {
                    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
                        assertEquals(31, requestCode)
                        assertEquals(android.app.Activity.RESULT_OK, resultCode)
                        results += data!!.getStringExtra("selected")!!
                    }
                }
                val original = content()
                original.onCreate(null)
                original.onStart()
                original.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT), 31)
                val state = Bundle().also(original::onSaveInstanceState)
                original.onStop()
                original.onDestroy()
                registry.dispatchResult(request, android.app.Activity.RESULT_OK,
                    Intent().putExtra("selected", "document.json"))
                assertTrue(results.isEmpty())
                val restored = content()
                restored.onCreate(state)
                restored.onStart()
                assertEquals(listOf("document.json"), results)
                restored.onStop()
                restored.onStart()
                assertEquals(1, results.size)
                restored.onStop()
                restored.onDestroy()
            }
        }
    }

    @Test fun settingsChildContentFloatsWithoutCreatingAnotherActivityOrTask() {
        launch().use { scenario ->
            var original: PcView? = null
            var task = 0
            var originalContainer = 0
            scenario.onActivity {
                original = it
                task = it.taskId
                originalContainer = container(it)
                it.openSettingsPage()
            }
            val children = listOf(
                com.limelight.preferences.AddComputerManually::class.java,
                com.limelight.preferences.ControllerMouseSettingsActivity::class.java,
                com.limelight.preferences.StickCalibrationActivity::class.java,
                com.limelight.preferences.OpenSourceNoticesActivity::class.java,
                com.limelight.preferences.CapabilityDiagnosticActivity::class.java,
                com.limelight.preferences.ControllerDiagnosticActivity::class.java,
                com.limelight.preferences.CrownStoreActivity::class.java,
                com.limelight.handbook.HandbookActivity::class.java
            )
            for (child in children) {
                scenario.onActivity {
                    assertTrue(com.limelight.preferences.SettingsContentLauncher.open(it, Intent(it, child)))
                    assertTrue(topDialog(it).isShowing)
                    assertTrue(depth(topDialog(it)) > 0)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertSame(original, it)
                    assertEquals(task, it.taskId)
                    assertEquals(originalContainer, container(it))
                    assertTrue(it.handleSettingsPageBack())
                    assertFalse(SpatialPresentation.dismissTop(it))
                    assertTrue(it.isSettingsPageVisible())
                    assertFalse(it.isFinishing)
                }
            }
        }
    }

    @Test fun easyTierPanelUsesNativeDepthAndReturnsToTheSameBrowsePage() {
        launch().use { scenario ->
            scenario.onActivity {
                val task = it.taskId
                it.findViewById<View>(R.id.easyTierControlButton).performClick()
                val dialog = topDialog(it)
                assertTrue(dialog.isShowing)
                assertTrue(depth(dialog) > 0)
                assertEquals(task, it.taskId)
                SpatialPresentation.dismissTop(it)
                assertFalse(dialog.isShowing)
                assertTrue(it.findViewById<View>(R.id.settingsButton).isShown)
            }
        }
    }

    @Test fun settingsAndDetailsKeepTheActivityTaskContainerAndOnlyBackground() {
        launch().use { scenario ->
            var original: PcView? = null
            var background: ImageView? = null
            var overlay: View? = null
            var overlayDrawable: android.graphics.drawable.Drawable? = null
            var task = 0
            var container = 0
            scenario.onActivity {
                original = it
                task = it.taskId
                container = container(it)
                background = it.findViewById(R.id.pcBackgroundImage)
                it.findViewById<View>(R.id.settingsButton).performClick()
            }
            await(scenario) { it.supportFragmentManager.findFragmentById(R.id.preference_container)?.view != null }
            scenario.onActivity {
                assertSame(original, it)
                assertEquals(task, it.taskId)
                assertEquals(container, container(it))
                assertSame(background, it.findViewById(R.id.pcBackgroundImage))
                assertNull(it.findViewById<View>(R.id.settingsBackgroundImage))
                assertTrue(it.findViewById<View>(R.id.settingsBackgroundOverlay).isShown)
                assertFalse(it.findViewById<View>(R.id.settingsButton).isShown)
                overlay = it.findViewById(R.id.settingsBackgroundOverlay)
                overlayDrawable = overlay!!.background
            }
            for (key in listOf("settings_hdr", "settings_picture_layout", "settings_audio_passthrough",
                "settings_audio_vibration", "settings_gamepad", "settings_input", "settings_performance_overlay")) {
                var entered = false
                scenario.onActivity {
                    fragment(it).openSettingsScreen(key, null)
                    entered = fragment(it).activeSettingsScreenKey == key
                    // The emulator can filter all HDR controls by display capability.
                    if (!entered) assertEquals("Only HDR may be capability-filtered", "settings_hdr", key)
                }
                if (!entered) continue
                await(scenario) { fragment(it).activeSettingsScreenKey == key }
                scenario.onActivity {
                    val detailId = it.resources.getIdentifier("settings_detail_root", "id", it.packageName)
                    assertTrue("The detail layout resource must remain available after minification", detailId != 0)
                    val detail = it.findViewById<View>(detailId)
                    assertNotNull("$key must be a host page", detail)
                    assertSame("$key must not create a floating window", it.window.decorView, detail.rootView)
                    assertSame(overlay, it.findViewById<View>(R.id.settingsBackgroundOverlay))
                    assertSame(overlayDrawable, overlay!!.background)
                    assertSame(background, it.findViewById(R.id.pcBackgroundImage))
                    assertNull(detail.findViewById<View>(R.id.settingsBackgroundImage))
                    assertNull(detail.findViewById<View>(R.id.settingsBackgroundOverlay))
                    assertEquals(task, it.taskId)
                    assertEquals(container, container(it))
                    assertTrue(it.handleSettingsPageBack())
                }
                await(scenario) { fragment(it).activeSettingsScreenKey == null }
            }
            scenario.onActivity {
                it.findViewById<EditText>(R.id.settings_search_input).setText("")
                it.findViewById<View>(R.id.settings_back).performClick()
            }
            await(scenario) { !it.isSettingsPageVisible() }
            scenario.onActivity {
                assertSame(background, it.findViewById(R.id.pcBackgroundImage))
                assertTrue(it.findViewById<View>(R.id.settingsButton).isShown)
                assertNull(it.findViewById<View>(R.id.settingsBackgroundOverlay))
                assertFalse(it.isFinishing)
            }
        }
    }

    @Test fun returningFromSearchClearsSearchBeforeClosingSettings() {
        launch().use { scenario ->
            scenario.onActivity { it.openSettingsPage() }
            await(scenario) { it.findViewById<EditText>(R.id.settings_search_input) != null }
            scenario.onActivity {
                it.findViewById<EditText>(R.id.settings_search_input).setText("分辨率")
                it.handleSettingsPageBack()
                assertTrue(it.isSettingsPageVisible())
                assertEquals("", it.findViewById<EditText>(R.id.settings_search_input).text.toString())
                it.handleSettingsPageBack()
                assertFalse(it.isSettingsPageVisible())
            }
        }
    }

    @Test fun resizingSettingsPreservesActivityContainerBackgroundAndSearch() {
        launch().use { scenario ->
            var original: PcView? = null
            var background: ImageView? = null
            var originalContainer = 0
            scenario.onActivity {
                original = it
                background = it.findViewById(R.id.pcBackgroundImage)
                originalContainer = container(it)
                it.openSettingsPage()
                it.findViewById<EditText>(R.id.settings_search_input).setText("码率")
            }
            for ((width, height) in listOf(720 to 960, 1080 to 720)) {
                scenario.onActivity {
                    assertTrue(SpatialContainerUtils.resizeCurrentWindowContainer(it, width, height))
                }
                await(scenario) {
                    it.window.decorView.width == width && it.window.decorView.height == height &&
                        it.findViewById<EditText>(R.id.settings_search_input)?.isAttachedToWindow == true
                }
                scenario.onActivity {
                    assertSame(original, it)
                    assertEquals(originalContainer, container(it))
                    assertSame(background, it.findViewById(R.id.pcBackgroundImage))
                    assertTrue(it.isSettingsPageVisible())
                    assertEquals("码率", it.findViewById<EditText>(R.id.settings_search_input).text.toString())
                }
            }
        }
    }

    @Test fun aboutAndItsChildUseNativeNestedDepthAndBackRestoresParent() {
        launch().use { scenario ->
            scenario.onActivity {
                val parent = AboutDialogLauncher.show(it)
                val child = AboutDialogLauncher.showEcosystemDialog(it)
                assertTrue(parent.isShowing)
                assertTrue(child.isShowing)
                val nested = Class.forName("android.view.SpaceWindowManager")
                    .getMethod("getWindowTypeForNested").invoke(null) as Int
                assertEquals(nested, parent.window!!.attributes.type)
                assertEquals(nested, child.window!!.attributes.type)
                assertTrue(depth(parent) > 0)
                assertTrue(depth(child) > depth(parent))
                assertTrue(parent.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0)
                assertTrue(SpatialPresentation.dismissTop(it))
                assertFalse(child.isShowing)
                assertTrue(parent.isShowing)
                assertTrue(SpatialPresentation.dismissTop(it))
                assertFalse(parent.isShowing)
                assertFalse(it.isFinishing)
            }
        }
    }

    @Test fun nonCancelableChildConsumesBackWithoutClosingSettings() {
        launch().use { scenario ->
            scenario.onActivity {
                it.openSettingsPage()
                val dialog = Dialog(it).apply {
                    setCancelable(false)
                    SpatialPresentation.prepare(this, it)
                    show()
                }
                assertTrue(it.handleSettingsPageBack())
                assertTrue(dialog.isShowing)
                assertTrue(it.isSettingsPageVisible())
                dialog.dismiss()
            }
        }
    }

    @Test fun nativeFloatingPropertiesPreserveUpstreamPopupGeometry() {
        launch().use { scenario ->
            scenario.onActivity { activity ->
                val anchor = activity.findViewById<View>(R.id.settingsButton)
                val dialog = Dialog(activity)
                val geometry = dialog.window!!.attributes.apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    x = 23
                    y = 47
                    width = 521
                    height = 319
                }
                dialog.window!!.attributes = geometry
                SpatialPresentation.choice(anchor) { SpatialPresentation.prepare(dialog, activity) }
                val floating = dialog.window!!.attributes
                assertEquals(geometry.gravity, floating.gravity)
                assertEquals(23, floating.x)
                assertEquals(47, floating.y)
                assertEquals(521, floating.width)
                assertEquals(319, floating.height)
                dialog.show()
                assertTrue(depth(dialog) > 0)
                val api = Class.forName("android.view.ISpaceWindowAttributes")
                val flags = api.getMethod("getSpaceWindowFlags").invoke(nativeAttributes(dialog)) as Int
                val centered = api.getMethod("getFlagSpaceCenterInContainer").invoke(null) as Int
                assertEquals(0, flags and centered)
                // Reapplying native chrome must not rewrite bottom/end or anchor offsets.
                NativeSpatialWindows.apply(floating, true, 1)
                assertEquals(geometry.gravity, floating.gravity)
                assertEquals(23, floating.x)
                assertEquals(47, floating.y)
                dialog.dismiss()
            }
        }
    }

    @Test fun themeSelectionClosesAndSavesBothGroupsWithoutReplacingActivity() {
        launch().use { scenario ->
            var original: PcView? = null
            var savedMode = ""
            var savedAccent = ""
            var target = ""
            scenario.onActivity {
                original = it
                savedMode = AppTheme.getAppThemeMode(it)
                savedAccent = AppTheme.getAccentMode(it)
                target = it.getString(if (savedAccent == AppTheme.ACCENT_MODE_PINK)
                    R.string.theme_accent_background else R.string.theme_accent_pink)
                showAppThemeSheet(it) {}
            }
            try {
                compose.onNodeWithText(target).performClick()
                scenario.onActivity {
                    assertSame(original, it)
                    assertEquals(savedMode, AppTheme.getAppThemeMode(it))
                    assertNotEquals(savedAccent, AppTheme.getAccentMode(it))
                    assertFalse(SpatialPresentation.dismissTop(it))
                }
            } finally {
                scenario.onActivity { AppTheme.save(it, savedMode, savedAccent) }
            }
        }
    }
}
