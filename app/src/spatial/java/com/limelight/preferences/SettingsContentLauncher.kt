package com.limelight.preferences

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.limelight.R
import com.limelight.handbook.HandbookActivity
import com.limelight.handbook.HandbookContent
import com.limelight.spatial.SpatialPresentation
import com.limelight.utils.AppDialogStyler

/** Isolated settings content belongs to the browse window, with no Activity/task/Dock entry. */
object SettingsContentLauncher {
    fun open(context: Context, intent: Intent, onResult: ((Int, Intent?) -> Unit)? = null): Boolean {
        if (!SpatialPresentation.isEnabled(context)) return false
        var owner = context
        while (owner is ContextWrapper && owner !is ComponentActivity) owner = owner.baseContext
        val activity = owner as? ComponentActivity ?: return false
        if (activity !is com.limelight.PcView && activity.javaClass != StreamSettings::class.java) return false
        val name = intent.component?.className ?: return false
        val factory: (SettingsContentHost) -> SettingsContentController = when (name) {
            AddComputerManually::class.java.name -> ::AddComputerContent
            CrownStoreActivity::class.java.name -> ::CrownStoreContent
            CrownEditorActivity::class.java.name -> ::CrownEditorContent
            CapabilityDiagnosticActivity::class.java.name -> ::CapabilityDiagnosticContent
            ControllerDiagnosticActivity::class.java.name -> ::ControllerDiagnosticContent
            ControllerMouseSettingsActivity::class.java.name -> ::ControllerMouseSettingsContent
            StickCalibrationActivity::class.java.name -> ::StickCalibrationContent
            OpenSourceNoticesActivity::class.java.name -> ::OpenSourceNoticesContent
            HandbookActivity::class.java.name -> ::HandbookContent
            else -> return false
        }
        var content: SettingsContentController? = null
        val dialog = object : ComponentDialog(activity, R.style.AppComposeDialogStyle) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                content?.dispatchKeyEvent(event) ?: super.dispatchKeyEvent(event)
            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                content?.dispatchGenericMotionEvent(event) ?: super.dispatchGenericMotionEvent(event)
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                content?.onWindowFocusChanged(hasFocus)
            }
            override fun onBackPressed() { content?.onBackPressed() }
        }
        var resultCode = android.app.Activity.RESULT_CANCELED
        var resultData: Intent? = null
        val controller = factory(SettingsContentHost(activity, dialog.window!!, intent, dialog::dismiss,
            { code, data -> resultCode = code; resultData = data }))
        content = controller
        controller.onCreate(null)
        if (controller.isFinishing) {
            controller.onDestroy()
            onResult?.invoke(resultCode, resultData)
            return true
        }
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { controller.onStart() }
            override fun onResume(owner: LifecycleOwner) { controller.onResume() }
            override fun onPause(owner: LifecycleOwner) { controller.onPause() }
            override fun onStop(owner: LifecycleOwner) { controller.onStop() }
            override fun onDestroy(owner: LifecycleOwner) { dialog.dismiss() }
        }
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(observer)
            if (controller.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) controller.onPause()
            if (controller.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) controller.onStop()
            controller.onDestroy()
            onResult?.invoke(resultCode, resultData)
        }
        SpatialPresentation.prepare(dialog, activity)
        AppDialogStyler.applyCustomContent(dialog, activity)
        dialog.show()
        // Upstream child Activities fill their content frame, rather than a smaller centered card.
        val frame = activity.findViewById<android.view.View>(android.R.id.content)
        dialog.window!!.attributes = dialog.window!!.attributes.apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            x = 0
            y = 0
        }
        val resize = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            dialog.window?.setLayout(frame.width, frame.height)
        }
        frame.addOnLayoutChangeListener(resize)
        dialog.window!!.setLayout(frame.width, frame.height)
        dialog.window!!.decorView.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: android.view.View) {}
            override fun onViewDetachedFromWindow(view: android.view.View) {
                frame.removeOnLayoutChangeListener(resize)
            }
        })
        activity.lifecycle.addObserver(observer)
        return true
    }
}
