package com.limelight.spatial

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.WindowManager
import android.widget.PopupWindow
import com.pico.spatial.core.platform.SpatialBuild
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Native floating chrome around the original XML/Compose content, scoped to its Activity. */
object SpatialPresentation {
    private class Entry(
        val dialog: WeakReference<Dialog>? = null,
        val popup: WeakReference<PopupWindow>? = null
    ) {
        val showing: Boolean get() = dialog?.get()?.isShowing == true || popup?.get()?.isShowing == true
        fun close() { dialog?.get()?.dismiss(); popup?.get()?.dismiss() }
        @Suppress("DEPRECATION")
        fun back() { dialog?.get()?.onBackPressed(); popup?.get()?.dismiss() }
    }

    private val windows = WeakHashMap<Activity, MutableList<Entry>>()
    private var choiceAnchor: View? = null

    fun isEnabled(context: Context): Boolean = SpatialBuild.isSpatialPlatform()

    private fun owner(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            val next = current.baseContext
            if (next === current) break
            current = next
        }
        return current as? Activity
    }

    private fun active(activity: Activity): MutableList<Entry> =
        windows.getOrPut(activity) { mutableListOf() }.also { it.removeAll { entry -> !entry.showing } }

    private fun nestedType(): Int =
        Class.forName("android.view.SpaceWindowManager").getMethod("getWindowTypeForNested").invoke(null) as Int

    fun prepare(dialog: Dialog, context: Context = dialog.context) {
        if (!isEnabled(context)) return
        val activity = owner(context) ?: return
        if (activity !is com.limelight.PcView &&
            activity !is com.limelight.Game &&
            activity.javaClass != com.limelight.preferences.StreamSettings::class.java) return
        val window = dialog.window ?: return
        if (windows[activity]?.any { it.dialog?.get() === dialog } == true) return
        val entries = active(activity)
        val depth = entries.size
        val anchor = choiceAnchor
        val params = window.attributes
        // Game dialogs keep their upstream animation; only the native layer changes.
        val animations = params.windowAnimations
        // Window type is immutable once WindowManager has attached the window.
        if (!dialog.isShowing) params.type = nestedType()
        NativeSpatialWindows.apply(params, anchor != null, depth)
        if (activity is com.limelight.Game) params.windowAnimations = animations
        window.attributes = params
        entries += Entry(dialog = WeakReference(dialog))
        dialog.setOwnerActivity(activity)
    }

    fun popup(popup: PopupWindow, anchor: View) {
        if (!isEnabled(anchor.context)) return
        val activity = owner(anchor.context) ?: return
        if (activity !is com.limelight.PcView && activity.javaClass != com.limelight.preferences.StreamSettings::class.java) return
        val entries = active(activity)
        val depth = entries.size
        popup.windowLayoutType = nestedType()
        entries += Entry(popup = WeakReference(popup))
        popup.contentView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                val root = view.rootView
                val params = root.layoutParams as? WindowManager.LayoutParams ?: return
                NativeSpatialWindows.apply(params, true, depth)
                activity.windowManager.updateViewLayout(root, params)
            }
            override fun onViewDetachedFromWindow(view: View) {}
        })
    }

    fun dismissTop(activity: Activity): Boolean {
        val top = active(activity).lastOrNull() ?: return false
        // Dialog's original cancelable flag handles non-dismissible tasks.
        top.back()
        return true
    }

    /** Keeps Compose tooltip content and its dismissal behavior on a native floating layer. */
    fun floating(view: View): AutoCloseable {
        if (!isEnabled(view.context)) return AutoCloseable {}
        val activity = owner(view.context) ?: return AutoCloseable {}
        if (activity !is com.limelight.PcView && activity.javaClass != com.limelight.preferences.StreamSettings::class.java) return AutoCloseable {}
        val root = view.rootView
        if (root === activity.window.decorView) return AutoCloseable {}
        val apply = Runnable {
            val params = root.layoutParams as? WindowManager.LayoutParams ?: return@Runnable
            NativeSpatialWindows.apply(params, true, active(activity).size)
            if (root.isAttachedToWindow) activity.windowManager.updateViewLayout(root, params)
        }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { view.post(apply) }
            override fun onViewDetachedFromWindow(view: View) { view.removeCallbacks(apply) }
        }
        root.addOnAttachStateChangeListener(listener)
        root.post(apply)
        return AutoCloseable {
            root.removeCallbacks(apply)
            root.removeOnAttachStateChangeListener(listener)
        }
    }

    @androidx.compose.runtime.Composable
    fun floatingContent() {
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(view) {
            val layer = floating(view)
            onDispose { layer.close() }
        }
    }

    fun dismissOwned(activity: Activity) {
        windows.remove(activity)?.toList()?.asReversed()?.forEach { it.close() }
    }

    fun <T> choice(anchor: View?, build: () -> T): T {
        val previous = choiceAnchor
        choiceAnchor = anchor
        return try { build() } finally { choiceAnchor = previous }
    }
}
