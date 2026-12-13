package com.limelight.preferences

import android.content.Context
import android.content.Intent

object SettingsContentLauncher {
    fun open(context: Context, intent: Intent, onResult: ((Int, Intent?) -> Unit)? = null): Boolean = false
}
