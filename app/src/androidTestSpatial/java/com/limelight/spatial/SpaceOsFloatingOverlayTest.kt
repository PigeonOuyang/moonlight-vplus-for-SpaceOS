package com.limelight.spatial

import android.app.Dialog
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.KeyboardTestScenario
import com.limelight.R
import com.limelight.gamemenu.GameMenu
import com.limelight.perfhud.PerfHudSheet
import com.limelight.utils.FullscreenProgressOverlay
import com.pico.spatial.core.platform.SpatialBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/** Real Game windows: loading screen and stream menu float just above the base plane. */
@RunWith(AndroidJUnit4::class)
class SpaceOsFloatingOverlayTest {
    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun settle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(250)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun withGame(test: (androidx.test.core.app.ActivityScenario<Game>) -> Unit) {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val saved = prefs.all.toMap()
        try {
            prefs.edit()
                .putBoolean("checkbox_enable_perf_overlay", false)
                .putBoolean("checkbox_enable_jitter_monitor", false)
                .putBoolean("checkbox_lock_screen_after_disconnect", false)
                .commit()
            KeyboardTestScenario.launch().use { scenario ->
                settle()
                test(scenario)
            }
        } finally {
            prefs.edit().clear().apply {
                saved.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
            }.commit()
        }
    }

    private fun nativeAttributes(params: WindowManager.LayoutParams): Any =
        Class.forName("android.view.SpaceWindowManager")
            .getMethod("getSpaceWindowAttributes", WindowManager.LayoutParams::class.java)
            .invoke(null, params)

    private fun positionZ(params: WindowManager.LayoutParams): Float {
        val attributes = nativeAttributes(params)
        return attributes.javaClass.getMethod("getPositionZ").invoke(attributes) as Float
    }

    private fun layerDepth(params: WindowManager.LayoutParams): Int =
        Class.forName("android.view.ISpaceWindowAttributes")
            .getMethod("getSpaceLayerDepth").invoke(nativeAttributes(params)) as Int

    private fun nativeZFloatingDisabled(params: WindowManager.LayoutParams): Boolean {
        val api = Class.forName("android.view.ISpaceWindowAttributes")
        val noZFloating = api.getMethod("getFlagSpaceNoZFloating").invoke(null) as Int
        val flags = api.getMethod("getSpaceWindowFlags").invoke(nativeAttributes(params)) as Int
        return flags and noZFloating != 0
    }

    private fun nestedWindowType(): Int =
        Class.forName("android.view.SpaceWindowManager")
            .getMethod("getWindowTypeForNested").invoke(null) as Int

    private fun assertNativeFloating(dialog: Dialog, label: String) {
        val window = dialog.window!!
        val params = window.attributes
        assertEquals("$label must use the native nested window type", nestedWindowType(), params.type)
        assertTrue("$label must lift to a positive native layer depth", layerDepth(params) > 0)
        assertFalse("$label must keep native Z floating enabled", nativeZFloatingDisabled(params))
        assertTrue("$label must hold window focus for key input", window.decorView.hasWindowFocus())
    }

    private fun nativeWindowDump(): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("dumpsys window windows")
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader().use { it.readText() }
    }

    private fun floatingNativeWindow(ownerUid: Int, expectedZ: Float): String {
        val dump = nativeWindowDump()
        return Regex("(?ms)^  Window #\\d+ Window\\{[^\\n]*\\}:\\r?\\n.*?(?=^  Window #|\\z)")
            .findAll(dump).map { it.value }
            .firstOrNull { it.contains("mOwnerUid=$ownerUid") &&
                it.contains("isViewAttachment=true") &&
                it.contains("posZ=$expectedZ,") }
            ?: error("Floating native window is missing (uid=$ownerUid, posZ=$expectedZ)")
    }

    @Test fun streamMenuDialogFloatsAboveGamePlaneWithNativeLayer() = withGame { scenario ->
        scenario.onActivity { game ->
            game.toggleSpatialGameMenu()
        }
        settle()
        scenario.onActivity { game ->
            val menu = field(game, "activeGameMenu") as GameMenu
            assertTrue(menu.isShowing())
            val dialog = field(menu, "activeDialog") as ComponentDialog
            assertNativeFloating(dialog, "Stream menu")
            val params = dialog.window!!.attributes
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params.width)
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, params.height)
            assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            assertEquals(0, params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            menu.dismiss()
        }
        settle()
        scenario.onActivity { game ->
            assertNull(field(game, "activeGameMenu"))
        }
    }

    @Test fun streamMenuChildSheetStacksAboveFloatedMenuAndKeepsFocus() = withGame { scenario ->
        scenario.onActivity { game ->
            game.toggleSpatialGameMenu()
        }
        settle()
        scenario.onActivity { game ->
            val menu = field(game, "activeGameMenu") as GameMenu
            GameMenu::class.java.getDeclaredMethod("showResolutionSheet")
                .apply { isAccessible = true }.invoke(menu)
        }
        settle()
        scenario.onActivity { game ->
            val menu = field(game, "activeGameMenu") as GameMenu
            val parent = field(menu, "activeDialog") as ComponentDialog
            val child = field(menu, "activeChildDialog") as Dialog
            assertTrue("Resolution sheet must be showing", child.isShowing)
            val parentDepth = layerDepth(parent.window!!.attributes)
            val childDepth = layerDepth(child.window!!.attributes)
            assertTrue("Child sheet depth $childDepth must exceed menu depth $parentDepth",
                childDepth > parentDepth)
            assertNativeFloating(child, "Stream menu child sheet")
            child.cancel()
            menu.dismiss()
        }
        settle()
    }

    @Test fun hudLongPressInfoSheetFloatsAboveGameAndHud() = withGame { scenario ->
        var sheet: PerfHudSheet? = null
        scenario.onActivity { game ->
            sheet = PerfHudSheet(game).apply { show(PerfHudSheet.Spec(title = "test"), null) }
        }
        settle()
        scenario.onActivity {
            val current = sheet!!
            val dialog = field(current, "current") as Dialog
            assertTrue(dialog.isShowing)
            assertNativeFloating(dialog, "HUD info sheet")
            val params = dialog.window!!.attributes
            assertTrue("HUD info sheet must keep its dim-behind flag",
                params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0)
            assertEquals(0.32f, params.dimAmount, 0.001f)
            current.dismiss()
        }
        settle()
        scenario.onActivity { assertNull(field(sheet!!, "current")) }
    }

    @Test fun loadingOverlayFloatsAboveGamePlaneAndDetaches() = withGame { scenario ->
        var overlay: FullscreenProgressOverlay? = null
        var density = 0f
        scenario.onActivity { game ->
            density = game.resources.displayMetrics.density
            overlay = FullscreenProgressOverlay(game, null).apply {
                show(game.getString(R.string.conn_establishing_title),
                    game.getString(R.string.conn_establishing_msg))
            }
        }
        settle()
        scenario.onActivity { game ->
            val current = overlay!!
            val host = field(current, "overlayHost")
            assertNotNull("Spatial Game must host the loading screen in a floating window", host)
            val params = field(host!!, "params") as WindowManager.LayoutParams
            assertEquals(
                "Loading screen must lift 16dp above the coplanar Game plane",
                (16 * density).roundToInt().toFloat(), positionZ(params), 0.01f
            )
            assertEquals(game.window.decorView.width, params.width)
            assertEquals(game.window.decorView.height, params.height)
            val view = field(current, "overlayView") as View
            val rootView = field(current, "rootView") as View
            assertTrue("Loading screen must be attached to its floating window", view.isAttachedToWindow)
            assertNotSame("Loading screen must not stay in the Game content plane", rootView, view.parent)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            val dump = floatingNativeWindow(game.applicationInfo.uid, positionZ(params))
            assertTrue(dump, dump.contains("isViewAttachmentDecoupled=true"))
            assertTrue(dump, dump.contains("isExtWin=false"))
            assertTrue(dump, dump.contains("parentContainerId=0,"))
            current.dismiss()
        }
        SystemClock.sleep(450)
        settle()
        scenario.onActivity {
            val current = overlay!!
            val host = field(current, "overlayHost")!!
            assertNull("Dismissed loading screen must release its native window",
                field(host, "params"))
            assertFalse((field(current, "overlayView") as View).isAttachedToWindow)
        }
    }
}
