package com.limelight.binding.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioVibrationServiceTest {
    @Test
    fun deviceAndExternalGamepadRemainSeparateForAllModes() {
        // Spatial replaces only Device with the two Pico controllers.
        // The presence of Pico must never count as an external gamepad.
        for (hasExternal in listOf(false, true)) {
            val expected = mapOf(
                AudioVibrationService.MODE_DEVICE_ONLY to (true to false),
                AudioVibrationService.MODE_GAMEPAD_ONLY to (false to hasExternal),
                AudioVibrationService.MODE_BOTH to (true to hasExternal),
                AudioVibrationService.MODE_AUTO to (!hasExternal to hasExternal)
            )
            expected.forEach { (mode, routes) ->
                assertEquals("$mode device/Pico route with external=$hasExternal", routes.first,
                    AudioVibrationService.shouldRouteAudioToDevice(mode, hasExternal))
                assertEquals("$mode external route with external=$hasExternal", routes.second,
                    AudioVibrationService.shouldRouteAudioToGamepad(mode, hasExternal))
            }
        }
    }

    @Test
    fun gamepadOnlyNeverFallsBackToDevice() {
        assertEquals(
            false,
            AudioVibrationService.shouldRouteAudioToDevice(
                AudioVibrationService.MODE_GAMEPAD_ONLY,
                hasRumbleCapableGamepad = false
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRouteAudioToGamepad(
                AudioVibrationService.MODE_GAMEPAD_ONLY,
                hasRumbleCapableGamepad = false
            )
        )
    }

    @Test
    fun autoRoutesOnlyToCapableGamepad() {
        assertEquals(
            true,
            AudioVibrationService.shouldRouteAudioToDevice(
                AudioVibrationService.MODE_AUTO,
                hasRumbleCapableGamepad = false
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRouteAudioToGamepad(
                AudioVibrationService.MODE_AUTO,
                hasRumbleCapableGamepad = false
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRouteAudioToDevice(
                AudioVibrationService.MODE_AUTO,
                hasRumbleCapableGamepad = true
            )
        )
        assertEquals(
            true,
            AudioVibrationService.shouldRouteAudioToGamepad(
                AudioVibrationService.MODE_AUTO,
                hasRumbleCapableGamepad = true
            )
        )
    }

    @Test
    fun systemAudioCoupledHapticsIsMusicDeviceOnlyPolicy() {
        assertEquals(
            true,
            AudioVibrationService.shouldRequestSystemAudioCoupledHaptics(
                enabled = true,
                sceneMode = AudioVibrationService.SCENE_MUSIC,
                vibrationMode = AudioVibrationService.MODE_DEVICE_ONLY,
                hasGamepad = false
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRequestSystemAudioCoupledHaptics(
                enabled = true,
                sceneMode = AudioVibrationService.SCENE_GAME,
                vibrationMode = AudioVibrationService.MODE_DEVICE_ONLY,
                hasGamepad = false
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRequestSystemAudioCoupledHaptics(
                enabled = true,
                sceneMode = AudioVibrationService.SCENE_MUSIC,
                vibrationMode = AudioVibrationService.MODE_AUTO,
                hasGamepad = true
            )
        )
        assertEquals(
            false,
            AudioVibrationService.shouldRequestSystemAudioCoupledHaptics(
                enabled = true,
                sceneMode = AudioVibrationService.SCENE_MUSIC,
                vibrationMode = AudioVibrationService.MODE_AUTO,
                hasGamepad = false
            )
        )
    }
}
