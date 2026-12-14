package com.limelight.spatial

import com.limelight.binding.audio.StereoAudioHaptics
import com.moonlight.haptics.HapticFrame
import org.junit.Assert.*
import org.junit.Test

class PicoHapticEnvelopeTest {
    private fun submit(mixer: StereoAudioHaptics, now: Long, bed: Float,
        hit: Float = 0f, duration: Float = 30f, pan: Float = 0f,
        flags: Int = HapticFrame.FLAG_CONTINUOUS_CHANGED) {
        mixer.submit(HapticFrame(now * 1000, flags, bed, hit, duration,
            0.5f, 0.5f, pan, 1f, 0), now)
    }
    private fun left(plan: PicoHapticEnvelope.Plan) = plan.clip.points.map { it.left.gain }

    @Test fun continuousTransitionsLinearlyFromZeroInTwoNativeFrames() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 1f)
        val plan = envelope.plan(mixer, 100)!!
        assertEquals(listOf(0.0, 0.5, 1.0, 1.0), left(plan).take(4))
        assertEquals(1000, plan.clip.durationMs)
        assertEquals(0.0, left(plan).last(), 0.0)
    }

    @Test fun changedBedStartsFromPreviouslyEmittedFrameAndKeepsNormalizedPrecision() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 1f)
        envelope.commit(envelope.plan(mixer, 100)!!)
        submit(mixer, 115, 0.12345f)
        val plan = envelope.plan(mixer, 115)!!
        assertEquals(0.5, left(plan)[0], 0.0)
        assertEquals((0.5 + 0.12345f.toDouble()) / 2, left(plan)[1], 0.0000001)
        assertEquals(0.12345f.toDouble(), left(plan)[2], 0.0000001)
    }

    @Test fun hitIsImmediateAndDoesNotRestartBedRamp() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 1f)
        envelope.commit(envelope.plan(mixer, 100)!!)
        submit(mixer, 110, 0f, 0.8f, duration = 10f, flags = HapticFrame.FLAG_TRANSIENT)
        envelope.onFrame(HapticFrame.FLAG_TRANSIENT)
        val plan = envelope.plan(mixer, 110)!!
        assertEquals(0.8f.toDouble(), left(plan)[0], 0.0)
        assertEquals(1.0, left(plan)[1], 0.0)
        assertEquals(100L, plan.ramps[0].startMs)
    }

    @Test fun quietBedIsImmediateButPreservesAuthoredHitAndDoesNotExtendItsExpiry() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 0.2f, 1f, 35f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT)
        envelope.commit(envelope.plan(mixer, 100)!!)
        submit(mixer, 110, 0f)
        val plan = envelope.plan(mixer, 110)!!
        assertEquals(listOf(1.0, 1.0, 0.0), left(plan))
        assertEquals(20, plan.clip.durationMs)
        assertTrue(plan.ramps.all { it.to == 0.0 && it.from == 0.0 })
    }

    @Test fun stableFramesAndClockRefreshDoNotReplaceFiniteOutput() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 0.4f)
        envelope.commit(envelope.plan(mixer, 100)!!)
        for (now in 120L..600L step 20) {
            submit(mixer, now, 0.4f)
            mixer.refresh(now)
            assertNull(envelope.plan(mixer, now))
        }
        assertEquals(25L, envelope.skippedClips)
        assertEquals(450L, envelope.nextWake(mixer, 600))
        submit(mixer, 1050, 0.4f)
        val renewed = envelope.plan(mixer, 1050)!!
        assertEquals(0.4f.toDouble(), left(renewed)[0], 0.0)
        assertEquals(100L, renewed.ramps[0].startMs)
    }

    @Test fun knownHitExpiryIsAlreadyEncodedAndOneShotNeverRenews() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 0.2f, 1f, 30f,
            flags = HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT)
        envelope.commit(envelope.plan(mixer, 100)!!)
        assertNull(envelope.plan(mixer, 130))
        envelope.reset()
        mixer.stop()
        submit(mixer, 200, 0f, 1f, 1000f, flags = HapticFrame.FLAG_TRANSIENT)
        envelope.commit(envelope.plan(mixer, 200)!!)
        assertNull(envelope.plan(mixer, 1150))
        assertEquals(60L, envelope.nextWake(mixer, 1150))
        assertFalse(envelope.active(mixer, 1200))
    }

    @Test fun sceneBarrierIsImmediateAndRepeatedHitForcesFreshSource() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 1f)
        envelope.commit(envelope.plan(mixer, 100)!!)
        submit(mixer, 110, 0.2f)
        envelope.onFrame(HapticFrame.FLAG_SCENE_CHANGED)
        val scene = envelope.plan(mixer, 110)!!
        assertEquals(0.2f.toDouble(), left(scene)[0], 0.0)
        envelope.commit(scene)
        envelope.onFrame(HapticFrame.FLAG_TRANSIENT)
        assertNotNull(envelope.plan(mixer, 110))
    }

    @Test fun uncommittedPlanCannotChangeOutputAndStopWatchdogResetBothSides() {
        val mixer = StereoAudioHaptics()
        val envelope = PicoHapticEnvelope()
        submit(mixer, 100, 1f, pan = -1f)
        envelope.plan(mixer, 100)!!
        assertNull(envelope.lastClip)
        submit(mixer, 110, 0.5f, pan = 1f)
        val plan = envelope.plan(mixer, 110)!!
        assertEquals(0.0, plan.clip.points[0].right.gain, 0.0)
        assertTrue(plan.clip.points.all { it.left.gain == 0.0 })
        envelope.commit(plan)
        assertFalse(envelope.active(mixer, 1610))
        mixer.stop()
        envelope.reset()
        assertNull(envelope.lastClip)
        assertNull(envelope.nextWake(mixer, 2000))
    }
}
