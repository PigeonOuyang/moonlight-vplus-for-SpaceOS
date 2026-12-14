package com.limelight.binding.audio

import com.moonlight.haptics.HapticFrame
import org.junit.Assert.*
import org.junit.Test

class ControllerHapticTimingTest {
    private fun frame(timestamp: Long = 1_050_000, producer: Long = 2_000_000,
        flags: Int = HapticFrame.FLAG_TRANSIENT) =
        HapticFrame(timestamp, flags, 0.2f, 0.8f, 80f, 0.5f, 0.5f, 0f, 1f, 0,
            producerTimeUs = producer)

    @Test fun audibleClockKeepsFutureBeatsDespiteOldProducerTime() {
        val decision = ControllerHapticTiming.decide(frame(), 48000, 2_000_000_000,
            48000, 2_020_000_000)
        assertEquals(30_000L, decision.delayUs)
        assertTrue(decision.hasAudioClock)
        assertFalse(decision.staleTransient)
    }

    @Test fun dispatchMustRecheckLatenessAfterWorkerDelay() {
        val queued = frame()
        assertFalse(ControllerHapticTiming.decide(queued, 48000, 2_000_000_000,
            48000, 2_020_000_000).staleTransient)
        val late = ControllerHapticTiming.decide(queued, 48000, 2_000_000_000,
            48000, 2_080_000_000)
        assertEquals(0L, late.delayUs)
        assertTrue(late.staleTransient)
    }

    @Test fun absentDiscontinuousOrExpiredClockUsesProducerAge() {
        for ((position, clock, rate) in listOf(Triple(-1L, 0L, 0),
            Triple(48000L, 1L, 48000), Triple(48000L, 2_000_000_000L, 48000))) {
            val decision = ControllerHapticTiming.decide(frame(timestamp = 9_000_000),
                position, clock, rate, 2_080_000_000)
            assertEquals(0L, decision.delayUs)
            assertFalse(decision.hasAudioClock)
            assertTrue(decision.staleTransient)
        }
    }

    @Test fun futureProducerAndMissingProducerNeverCauseNegativeAge() {
        for (producer in listOf(0L, 4_000_000L)) {
            assertFalse(ControllerHapticTiming.decide(frame(producer = producer),
                -1, 0, 0, 2_000_000_000).staleTransient)
        }
    }

    @Test fun onlyAdjacentDueContinuousStatesCanCoalesce() {
        val continuous = frame(flags = HapticFrame.FLAG_CONTINUOUS_CHANGED)
        val due = ControllerHapticTiming.Decision(0, false, false)
        val future = due.copy(delayUs = 1000)
        assertTrue(ControllerHapticTiming.canCoalesce(continuous, due, continuous, due))
        assertFalse(ControllerHapticTiming.canCoalesce(continuous, due, continuous, future))
        for (flag in listOf(HapticFrame.FLAG_TRANSIENT, HapticFrame.FLAG_STOP,
            HapticFrame.FLAG_SCENE_CHANGED, HapticFrame.FLAG_MUSIC_RESTART)) {
            val barrier = continuous.copy(flags = continuous.flags or flag)
            assertFalse(ControllerHapticTiming.canCoalesce(continuous, due, barrier, due))
            assertFalse(ControllerHapticTiming.canCoalesce(barrier, due, continuous, due))
        }
    }
}
