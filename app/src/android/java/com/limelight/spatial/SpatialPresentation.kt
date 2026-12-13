package com.limelight.spatial

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.View
import android.widget.PopupWindow

/** The Android flavors retain their existing dialogs and sheets. */
object SpatialPresentation {
    fun isEnabled(context: Context): Boolean = false
    fun prepare(dialog: Dialog, context: Context = dialog.context) {}
    fun popup(popup: PopupWindow, anchor: View) {}
    fun floating(view: View): AutoCloseable = AutoCloseable {}
    @androidx.compose.runtime.Composable
    fun floatingContent() {}
    fun dismissTop(activity: Activity): Boolean = false
    fun dismissOwned(activity: Activity) {}
    fun <T> choice(anchor: View?, build: () -> T): T = build()
}
