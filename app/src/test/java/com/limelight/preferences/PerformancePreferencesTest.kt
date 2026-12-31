package com.limelight.preferences

import com.limelight.spatial.PerformanceOverlayWindowIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PerformancePreferencesTest {
    @Test
    fun mainStreamKeepsOriginalPreferenceFileNames() {
        assertEquals("performance_overlay", PerformancePreferences.prefsName("performance_overlay", null))
        assertEquals("spatial_performance_overlay",
            PerformancePreferences.prefsName(PerformancePreferences.SPATIAL_PERFORMANCE_PREFS_BASE, null))
        assertEquals("performance_preferences", PerformancePreferences.defaultPrefsName(null))
    }

    @Test
    fun eachWindowSlotGetsDistinctPreferenceFiles() {
        val names = (1..8).flatMap { slot ->
            listOf(
                PerformancePreferences.prefsName(PerformancePreferences.OVERLAY_PREFS_BASE, slot),
                PerformancePreferences.prefsName(PerformancePreferences.SPATIAL_PERFORMANCE_PREFS_BASE, slot),
                PerformancePreferences.prefsName(PerformancePreferences.SPATIAL_JITTER_PREFS_BASE, slot),
                PerformancePreferences.prefsName(PerformancePreferences.JITTER_OVERLAY_PREFS_BASE, slot),
                PerformancePreferences.defaultPrefsName(slot),
            )
        }
        assertEquals(names.size, names.toSet().size)
        for (slot in 1..8) {
            assertEquals("window${slot}_performance_overlay",
                PerformancePreferences.prefsName(PerformancePreferences.OVERLAY_PREFS_BASE, slot))
            assertEquals("window${slot}_performance_preferences",
                PerformancePreferences.defaultPrefsName(slot))
            assertNotEquals(PerformancePreferences.prefsName("performance_overlay", null),
                PerformancePreferences.prefsName("performance_overlay", slot))
        }
    }

    @Test
    fun overlayContainerIdsAreDistinctPerWindowSlot() {
        assertEquals("MoonlightPerformance", PerformanceOverlayWindowIds.performance(null))
        assertEquals("MoonlightJitter", PerformanceOverlayWindowIds.jitter(null))
        val ids = (1..8).flatMap { slot ->
            listOf(PerformanceOverlayWindowIds.performance(slot),
                PerformanceOverlayWindowIds.jitter(slot))
        }
        assertEquals(16, ids.toSet().size)
        assertEquals("MoonlightPerformanceWindow1", PerformanceOverlayWindowIds.performance(1))
        assertEquals("MoonlightJitterWindow8", PerformanceOverlayWindowIds.jitter(8))
        assertEquals("MoonlightPerformance",
            PerformanceOverlayWindowIds.scoped(PerformanceOverlayWindowIds.PERFORMANCE, null))
    }
}
