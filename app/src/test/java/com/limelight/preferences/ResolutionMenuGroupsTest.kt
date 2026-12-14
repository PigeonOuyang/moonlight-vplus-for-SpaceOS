package com.limelight.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class ResolutionMenuGroupsTest {
    @Test
    fun screenFamiliesRunFromPortraitThroughUltrawide() {
        val groups = ResolutionMenuGroups.from(listOf(
            "5120x1440", "3440x1440", "2560x1440", "2560x1600",
            "2880x1920", "2752x2064", "2560x2880"
        ))
        assertEquals(listOf("8:9", "4:3", "3:2", "16:10", "16:9", "21:9", "32:9"),
            groups.map { it.label })
    }

    @Test
    fun marketedUltrawideAndTabletModesUseTheirCustomaryFamilies() {
        val groups = ResolutionMenuGroups.from(listOf(
            "5120x2160", "3840x1600", "3440x1440", "2752x2064", "2732x2048"
        ))
        assertEquals(listOf("4:3", "21:9"), groups.map { it.label })
        assertEquals(listOf("2732x2048", "2752x2064"), groups[0].values)
        assertEquals(listOf("3440x1440", "3840x1600", "5120x2160"), groups[1].values)
    }

    @Test
    fun submenuSizesSortByAreaAndDeduplicateWithoutLosingRestoredValues() {
        val groups = ResolutionMenuGroups.from(listOf(
            "5120x2880", "1920x1080", "2560x1440", "3840x2160", "2560x1440"
        ))
        assertEquals(listOf("1920x1080", "2560x1440", "3840x2160", "5120x2880"),
            groups.single().values)
    }

    @Test
    fun unfamiliarRatiosStayDistinctAndNativeDoesNotBecomeAFixedSize() {
        val groups = ResolutionMenuGroups.from(listOf("Native", "wide", "0x1080", "2600x2200", "3000x2000"))
        assertEquals(listOf("13:11", "3:2"), groups.map { it.label })
        assertEquals(listOf("2600x2200", "3000x2000"), groups.flatMap { it.values })
    }

    @Test
    fun everyShippingPresetAppearsExactlyOnce() {
        val values = ResolutionPresets.values.map { it.toString() }
        val groups = ResolutionMenuGroups.from(values.reversed())
        assertEquals(values.toSet(), groups.flatMap { it.values }.toSet())
        assertEquals(values.size, groups.sumOf { it.values.size })
        assertEquals(listOf("8:9", "4:3", "3:2", "16:10", "16:9", "21:9", "32:9"),
            groups.map { it.label })
    }
}
