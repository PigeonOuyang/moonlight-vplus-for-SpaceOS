package com.limelight.spatial

import android.app.Activity
import android.view.View
import android.widget.LinearLayout

object SpatialPerformanceOverlay {
    fun attach(activity: Activity, overlay: LinearLayout): SpatialPerformanceLayer? = null
    fun attachJitter(activity: Activity, overlay: View): SpatialPerformanceLayer? = null
}
