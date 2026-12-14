package com.limelight.binding.audio

import com.moonlight.haptics.HapticFrame
import org.junit.Assert.*
import org.junit.Test

class StereoAudioHapticsTest {
    private fun frame(pan: Float = 0f, continuous: Float = 1f, transient: Float = 0f,
        flags: Int = HapticFrame.FLAG_CONTINUOUS_CHANGED, timestamp: Long = 1,
        duration: Float = 120f, sharpness: Float = 0.5f) =
        HapticFrame(timestamp, flags, continuous, transient, duration, sharpness, 0.5f, pan, 1f, 0)

    @Test fun leftChannelOnlyDrivesLeftController() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f), 100)
        assertEquals(255, mixer.sample(100).left.level)
        assertEquals(0, mixer.sample(100).right.level)
    }

    @Test fun rightChannelOnlyDrivesRightController() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = 1f), 100)
        assertEquals(0, mixer.sample(100).left.level)
        assertEquals(255, mixer.sample(100).right.level)
    }

    @Test fun monoKeepsEqualOriginalStrengthOnBothControllers() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(continuous = 0.5f), 100)
        assertEquals(128, mixer.sample(100).left.level)
        assertEquals(mixer.sample(100).left, mixer.sample(100).right)
    }

    @Test fun stereoEnergyUsesAmplitudeRatioAndKeepsDominantStrength() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = 0.6f), 100)
        val pair = mixer.sample(100)
        // The ideal 127.5 level lies on an integer rounding boundary.
        assertEquals(pair.right.level * 0.5f, pair.left.level.toFloat(), 1f)
        assertEquals(255, pair.right.level)
    }

    @Test fun silentContinuousUpdatePreservesUnexpiredTransient() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f, continuous = 0.2f, transient = 1f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT), 100)
        mixer.submit(frame(continuous = 0f, timestamp = 2), 120)
        assertEquals(255, mixer.sample(150).left.level)
        assertEquals(70, mixer.sample(150).left.durationMs)
        assertEquals(0, mixer.sample(220).left.level)
    }

    @Test fun transientExpiryRestoresContinuousBed() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(continuous = 0.2f, transient = 1f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT), 100)
        assertEquals(255, mixer.sample(100).left.level)
        assertEquals(51, mixer.sample(220).left.level)
    }

    @Test fun stopThenTransientDoesNotRetainOldContinuous() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        mixer.submit(frame(pan = 1f, continuous = 0f, transient = 0.5f,
            flags = HapticFrame.FLAG_STOP or HapticFrame.FLAG_TRANSIENT, timestamp = 2), 120)
        assertEquals(0, mixer.sample(120).left.level)
        assertEquals(128, mixer.sample(120).right.level)
        assertEquals(0, mixer.sample(240).right.level)
    }

    @Test fun stopAndSilenceClearBothHands() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        mixer.submit(frame(continuous = 0f, flags = HapticFrame.FLAG_STOP, timestamp = 2), 120)
        assertEquals(0, mixer.sample(120).left.level)
        assertEquals(0, mixer.sample(120).right.level)
        mixer.submit(frame(timestamp = 3), 150)
        mixer.submit(frame(continuous = 0f, timestamp = 4), 160)
        assertEquals(0, mixer.sample(160).left.level)
    }

    @Test fun watchdogStopsWhenPresentationProgressDisappears() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        mixer.refresh(1000)
        assertEquals(255, mixer.sample(2000).left.level)
        assertEquals(0, mixer.sample(2500).left.level)
        mixer.refresh(3000)
        assertEquals(0, mixer.sample(3000).left.level)
    }

    @Test fun staleFramesAreRejectedAndNewSessionCanRestartAtZero() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f, timestamp = 100), 100)
        assertFalse(mixer.submit(frame(pan = 1f, timestamp = 50), 150))
        assertEquals(255, mixer.sample(150).left.level)
        mixer.stop()
        assertTrue(mixer.submit(frame(pan = 1f, timestamp = 0), 200))
        assertEquals(255, mixer.sample(200).right.level)
    }

    @Test fun invalidValuesAndDurationsStayWithinPicoLimits() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = Float.NaN, continuous = Float.NaN, transient = 4f,
            flags = HapticFrame.FLAG_TRANSIENT, duration = 2000f, sharpness = 2f), 100)
        assertEquals(StereoAudioHaptics.Pulse(255, 500, 80), mixer.sample(100).left)
        assertEquals(0, mixer.sample(1100).left.level)
        mixer.submit(frame(continuous = Float.POSITIVE_INFINITY, timestamp = 2), 1200)
        assertEquals(0, mixer.sample(1200).left.level)
    }

    @Test fun audioClockSchedulesAgainstAudibleSamplesAndRejectsDiscontinuity() {
        assertEquals(30L, StereoAudioHaptics.presentationDelayMs(1_050_000, 48_000,
            2_000_000_000, 48_000, 2_020_000_000))
        assertEquals(-20L, StereoAudioHaptics.presentationDelayMs(1_000_000, 48_000,
            2_000_000_000, 48_000, 2_020_000_000))
        assertNull(StereoAudioHaptics.presentationDelayMs(1, -1, 1, 48000, 2))
        assertNull(StereoAudioHaptics.presentationDelayMs(1, 48000, 1, 0, 2))
        assertNull(StereoAudioHaptics.presentationDelayMs(5_000_000, 48000,
            2_000_000_000, 48000, 2_020_000_000))
    }

    @Test fun bufferingFutureExpiryCannotEraseTheCurrentHit() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(continuous = 0.2f, transient = 1f, duration = 35f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT), 100)
        assertEquals(51, mixer.preview(140).left.level)
        assertEquals(255, mixer.sample(110).left.level)
        assertEquals(25, mixer.sample(110).left.durationMs)
        assertEquals(51, mixer.sample(135).left.level)
    }

    @Test fun futureWatchdogPreviewDoesNotClearTheLiveBed() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        assertEquals(0, mixer.preview(1700).left.level)
        assertEquals(255, mixer.sample(110).left.level)
    }

    @Test fun normalizedLayersKeepSeparatePreciseBedHitAndFullAuthoredLifetime() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f, continuous = 0.12345f, transient = 0.8f,
            duration = 350f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT), 100)
        val layers = mixer.previewLayers(110)
        assertEquals(0.12345f, layers.left.bed.amplitude, 0f)
        assertEquals(0.8f, layers.left.hit.amplitude, 0f)
        assertEquals(1490, layers.left.bed.durationMs)
        assertEquals(340, layers.left.hit.durationMs)
        assertEquals(0f, layers.right.hit.amplitude, 0f)
        assertEquals(0f, mixer.previewLayers(1700).left.bed.amplitude, 0f)
        assertEquals(0.8f, mixer.previewLayers(120).left.hit.amplitude, 0f)
    }
}
