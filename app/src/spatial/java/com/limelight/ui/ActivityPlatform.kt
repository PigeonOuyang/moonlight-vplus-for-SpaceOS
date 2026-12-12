package com.limelight.ui

open class PlatformActivity : com.pico.spatial.ui.platform.stub.SpatialLaunchActivity() {
    open fun retainPlatformState(): Any? = null

    // ComponentActivity owns its final non-configuration callback and provides
    // this separate hook for the launcher's existing EasyTier session.
    override fun onRetainCustomNonConfigurationInstance(): Any? = retainPlatformState()

    val retainedPlatformState: Any?
        get() = lastCustomNonConfigurationInstance
}

// Only the launcher owns the default Spatial container. Secondary XML pages
// retain normal Android navigation in that window; SpatialStubActivity would
// require a separate DSL container and replace their content during onCreate.
typealias PlatformComponentActivity = androidx.activity.ComponentActivity
