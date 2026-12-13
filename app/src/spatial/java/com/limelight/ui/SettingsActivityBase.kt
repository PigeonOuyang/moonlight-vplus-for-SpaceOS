package com.limelight.ui

import android.os.Bundle
import android.content.res.Configuration
import com.limelight.utils.AppTheme

/** XML hosts keep both Fragment APIs; the Application owns native container registration.
 * SpatialStubActivity would replace this content and rejects legacy settings entry points.
 */
open class SettingsActivityBase : androidx.fragment.app.FragmentActivity() {
    override fun setTheme(resid: Int) {
        super.setTheme(resid)
        if (baseContext != null) AppTheme.applyTo(this)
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
