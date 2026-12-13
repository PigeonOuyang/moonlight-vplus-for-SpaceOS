package com.limelight.ui

import android.content.Context
import android.os.Bundle
import android.content.res.Configuration
import com.limelight.utils.AppTheme

/** One SDK window with the original PCView and settings controllers. */
open class PcViewActivity : com.limelight.preferences.StreamSettings() {
    override val standaloneSettings: Boolean get() = false
    fun openSettingsPage(): Boolean = openEmbeddedSettings()
    fun isSettingsPageVisible(): Boolean = isEmbeddedSettingsVisible
    fun handleSettingsPageBack(): Boolean = dispatchEmbeddedSettingsBack()
    fun restoreSettingsPageIfNeeded() = restoreEmbeddedSettingsIfNeeded()
    fun refreshSettingsPageAccent() = refreshEmbeddedSettingsAccent()

    open fun retainPlatformState(): Any? = null
    override fun onRetainCustomNonConfigurationInstance(): Any? = retainPlatformState()
    val retainedPlatformState: Any? get() = lastCustomNonConfigurationInstance

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withNightOverrideSafely())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppTheme.applyTo(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppTheme.applyTo(this)
    }
}
