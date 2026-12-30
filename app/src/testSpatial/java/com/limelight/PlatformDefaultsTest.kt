package com.limelight

import com.limelight.preferences.TouchModePreferencePolicy
import com.limelight.preferences.TouchModePreset
import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformDefaultsTest {
    @Test
    fun `spaceos defaults to direct touch input without saved selection`() {
        assertEquals(TouchModePreset.ENHANCED, PlatformDefaults.defaultTouchModePreset(true))
        assertEquals(TouchModePreset.ENHANCED, PlatformDefaults.defaultTouchModePreset(false))
        assertEquals(
            TouchModePreset.ENHANCED.toState(),
            TouchModePreferencePolicy.resolve(
                hasTouchscreen = true,
                enhancedTouch = null,
                touchscreenTrackpad = null,
                nativeMousePointer = null,
                screenDs5Touchpad = null,
                defaultPreset = PlatformDefaults.defaultTouchModePreset(true)
            )
        )
    }
}
