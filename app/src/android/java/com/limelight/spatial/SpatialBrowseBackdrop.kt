package com.limelight.spatial

import android.app.Activity
import android.graphics.Bitmap
import android.widget.ImageView

/** Ordinary Android keeps the original ImageView and Glide processing. */
class SpatialBrowseBackdrop(activity: Activity) {
    fun bind(image: ImageView) {}
    fun show(bitmap: Bitmap): Boolean = false
    fun settings(visible: Boolean) {}
    fun hasImage(): Boolean = false
    fun start() {}
    fun stop() {}
    fun clear() {}
}
