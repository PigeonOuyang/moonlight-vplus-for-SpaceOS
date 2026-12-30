package com.limelight

import com.limelight.preferences.TouchModePreset

/** Device defaults matching upstream Moonlight V+. */
internal object PlatformDefaults {
    fun defaultTouchModePreset(hasTouchscreen: Boolean): TouchModePreset =
        if (hasTouchscreen) TouchModePreset.TRACKPAD else TouchModePreset.NATIVE
}
