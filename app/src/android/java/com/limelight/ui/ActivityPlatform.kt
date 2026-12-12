package com.limelight.ui

open class PlatformActivity : android.app.Activity() {
    open fun retainPlatformState(): Any? = null

    override fun onRetainNonConfigurationInstance(): Any? = retainPlatformState()

    val retainedPlatformState: Any?
        get() = lastNonConfigurationInstance
}

typealias PlatformComponentActivity = androidx.activity.ComponentActivity
