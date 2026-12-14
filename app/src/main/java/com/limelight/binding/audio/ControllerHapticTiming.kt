package com.limelight.binding.audio

import com.moonlight.haptics.HapticFrame
import kotlin.math.abs

/**
 * Mirrors the audio SDK's presentation/producer clock policy for controller output.
 * No actuator lead is assumed without a measured device profile.
 */
internal object ControllerHapticTiming {
    data class Decision(val delayUs: Long, val staleTransient: Boolean, val hasAudioClock: Boolean)
    const val STALE_US = 25_000L
    const val MAXIMUM_AHEAD_US = 500_000L

    fun decide(frame: HapticFrame, framePosition: Long, clockNanoTime: Long,
        sampleRate: Int, nowNanoTime: Long): Decision {
        val nowUs = nowNanoTime / 1000
        if (frame.timestampUs >= 0 && framePosition >= 0 && clockNanoTime > 0 && sampleRate > 0) {
            val ageUs = (nowNanoTime - clockNanoTime) / 1000
            val targetUs = clockNanoTime / 1000 + frame.timestampUs -
                framePosition * 1_000_000 / sampleRate
            if (ageUs in 0..StereoAudioHaptics.WATCHDOG_MS * 1000 &&
                abs(targetUs - nowUs) <= MAXIMUM_AHEAD_US) {
                return Decision((targetUs - nowUs).coerceAtLeast(0),
                    nowUs - targetUs > STALE_US, true)
            }
        }
        val ageUs = if (frame.producerTimeUs > 0) (nowUs - frame.producerTimeUs).coerceAtLeast(0) else 0
        return Decision(0, ageUs > STALE_US, false)
    }

    fun canCoalesce(head: HapticFrame, headTiming: Decision,
        next: HapticFrame, nextTiming: Decision): Boolean =
        isContinuousState(head.flags) && isContinuousState(next.flags) &&
            headTiming.delayUs == 0L && nextTiming.delayUs == 0L

    private fun isContinuousState(flags: Int): Boolean =
        flags and HapticFrame.FLAG_CONTINUOUS_CHANGED != 0 && flags and (
            HapticFrame.FLAG_TRANSIENT or HapticFrame.FLAG_STOP or
                HapticFrame.FLAG_SCENE_CHANGED or HapticFrame.FLAG_MUSIC_RESTART
            ) == 0
}
