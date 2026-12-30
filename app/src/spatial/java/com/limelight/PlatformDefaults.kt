package com.limelight

import com.limelight.preferences.TouchModePreset

/** SpaceOS defaults: direct touch input. */
internal object PlatformDefaults {
    fun defaultTouchModePreset(hasTouchscreen: Boolean): TouchModePreset =
        TouchModePreset.ENHANCED
}
