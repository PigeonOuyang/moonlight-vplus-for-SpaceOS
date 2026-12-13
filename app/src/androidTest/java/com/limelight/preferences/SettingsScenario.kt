package com.limelight.preferences

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.spatial.SpatialPresentation

/** A physical key's down and up share one downTime, as the UI's press guard requires. */
internal fun sendSettingsKey(code: Int) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val downTime = SystemClock.uptimeMillis()
    instrumentation.sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, code, 0))
    instrumentation.sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
}

/** Tests use the same Android or SpaceOS settings entry as the application. */
internal fun launchSettingsScenario(): ActivityScenario<StreamSettings> {
    val scenario = ActivityScenario.launch<StreamSettings>(StreamSettings.createIntent(
        InstrumentationRegistry.getInstrumentation().targetContext))
    val deadline = SystemClock.uptimeMillis() + 12_000
    do {
        var ready = false
        scenario.onActivity {
            ready = it.supportFragmentManager.fragments
                .filterIsInstance<StreamSettings.SettingsFragment>().singleOrNull()
                ?.view?.isAttachedToWindow == true
        }
        if (ready) return scenario
        Thread.sleep(40)
    } while (SystemClock.uptimeMillis() < deadline)
    scenario.close()
    error("Settings content did not attach")
}

/** The same preference list may belong to the main page or its native detail window. */
internal fun settingsRecycler(activity: StreamSettings): RecyclerView =
    requireNotNull(activity.supportFragmentManager.fragments
        .filterIsInstance<StreamSettings.SettingsFragment>().single().view)
        .findViewById(androidx.preference.R.id.recycler_view)

/** SpaceOS resizes its window without replacing the host; Android keeps device rotation. */
internal fun resizeSettingsWindow(activity: StreamSettings): Boolean {
    if (!SpatialPresentation.isEnabled(activity)) return false
    val landscape = activity.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val width = if (landscape) 1080 else 720
    val height = if (landscape) 720 else 960
    val utility = Class.forName("com.pico.spatial.ui.platform.resize.SpatialContainerUtils")
    val method = utility.getMethod("resizeCurrentWindowContainer", Context::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    val receiver = if (java.lang.reflect.Modifier.isStatic(method.modifiers)) null
        else utility.getField("INSTANCE").get(null)
    val resized = method.invoke(receiver, activity, width, height) as Boolean
    check(resized) { "Spatial settings resize was rejected" }
    return true
}
