package com.limelight.binding.audio

import com.moonlight.haptics.HapticFrame
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Maps the core's stereo energy pan (-1 left, +1 right) to two single actuators.
 * Continuous updates do not erase an in-flight transient. All times are monotonic.
 */
internal class StereoAudioHaptics {
    data class Pulse(val level: Int, val frequency: Int, val durationMs: Int)
    data class Pair(val left: Pulse, val right: Pulse)
    /** Original normalized IR lanes, before integer SDK event quantization. */
    data class Signal(val amplitude: Float, val frequency: Int, val durationMs: Int)
    data class Layers(val bed: Signal, val hit: Signal)
    data class LayeredPair(val left: Layers, val right: Layers)
    private data class Lane(var amplitude: Float = 0f, var frequency: Int = 40,
        var expiresMs: Long = 0)
    private val continuous = arrayOf(Lane(), Lane())
    private val transient = arrayOf(Lane(), Lane())
    private var lastTimestampUs = -1L
    private var lastActivityMs = -1L

    fun submit(frame: HapticFrame, nowMs: Long): Boolean {
        if (frame.timestampUs < lastTimestampUs) return false
        lastTimestampUs = frame.timestampUs
        if (frame.hasFlag(HapticFrame.FLAG_STOP)) clearLanes()
        val pan = if (frame.stereoPan.isFinite()) frame.stereoPan.coerceIn(-1f, 1f) else 0f
        val dominant = 1f + kotlin.math.abs(pan)
        val gains = floatArrayOf(sqrt((1f - pan) / dominant), sqrt((1f + pan) / dominant))
        val frequency = (40 + finiteUnit(frame.sharpness) * 460).roundToInt()
        for (hand in 0..1) {
            if (frame.hasFlag(HapticFrame.FLAG_CONTINUOUS_CHANGED)) {
                continuous[hand].amplitude = finiteUnit(frame.continuousAmplitude) * gains[hand]
                continuous[hand].frequency = frequency
            }
            if (frame.hasFlag(HapticFrame.FLAG_TRANSIENT)) {
                val duration = if (frame.transientDurationMs.isFinite())
                    frame.transientDurationMs.roundToInt().coerceIn(0, 1000) else 0
                transient[hand].amplitude = finiteUnit(frame.transientAmplitude) * gains[hand]
                transient[hand].frequency = frequency
                transient[hand].expiresMs = nowMs + duration
            }
        }
        lastActivityMs = nowMs
        return true
    }

    fun refresh(nowMs: Long) {
        if (lastActivityMs >= 0 && nowMs - lastActivityMs < WATCHDOG_MS) lastActivityMs = nowMs
    }

    fun sample(nowMs: Long): Pair {
        if (lastActivityMs < 0 || nowMs - lastActivityMs >= WATCHDOG_MS) clearLanes()
        return preview(nowMs)
    }

    /** Look ahead for a finite hardware buffer without expiring the live transient. */
    fun preview(nowMs: Long): Pair {
        fun pulse(hand: Int): Pulse {
            val bed = continuous[hand]
            val hit = transient[hand]
            if (lastActivityMs < 0 || nowMs - lastActivityMs >= WATCHDOG_MS)
                return Pulse(0, bed.frequency, 0)
            val useHit = nowMs < hit.expiresMs && hit.amplitude > bed.amplitude
            val lane = if (useHit) hit else bed
            val level = (lane.amplitude * 255).roundToInt().coerceIn(0, 255)
            val duration = if (level == 0) 0 else if (useHit)
                (hit.expiresMs - nowMs).coerceIn(1, PULSE_MS.toLong()).toInt() else PULSE_MS
            return Pulse(level, lane.frequency, duration)
        }
        return Pair(pulse(0), pulse(1))
    }

    /** Pure lookahead; a future buffer must not erase an in-flight authored hit. */
    fun previewLayers(nowMs: Long): LayeredPair {
        val liveMs = if (lastActivityMs < 0) 0 else
            (lastActivityMs + WATCHDOG_MS - nowMs).coerceIn(0, WATCHDOG_MS).toInt()
        fun layers(hand: Int): Layers {
            val bed = continuous[hand]
            val hit = transient[hand]
            val hitMs = (hit.expiresMs - nowMs).coerceIn(0, liveMs.toLong()).toInt()
            return Layers(
                Signal(if (liveMs > 0) bed.amplitude else 0f, bed.frequency, liveMs),
                Signal(if (hitMs > 0) hit.amplitude else 0f, hit.frequency, hitMs))
        }
        return LayeredPair(layers(0), layers(1))
    }

    fun stop() {
        clearLanes()
        lastTimestampUs = -1L
        lastActivityMs = -1L
    }

    private fun clearLanes() {
        (continuous + transient).forEach { it.amplitude = 0f; it.expiresMs = 0 }
    }

    companion object {
        const val PULSE_MS = 80
        const val TICK_MS = 40L
        const val WATCHDOG_MS = 1500L
        private fun finiteUnit(value: Float) = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

        /** Stream timestamps and AudioTrack's sample position share the stream clock. */
        fun presentationDelayMs(timestampUs: Long, framePosition: Long, systemNanoTime: Long,
            sampleRate: Int, nowNanoTime: Long): Long? {
            if (framePosition < 0 || sampleRate <= 0 || systemNanoTime <= 0) return null
            val ageUs = (nowNanoTime - systemNanoTime) / 1000
            if (ageUs < 0 || ageUs > WATCHDOG_MS * 1000) return null
            val streamUs = framePosition * 1_000_000 / sampleRate
            val deltaUs = timestampUs - streamUs - ageUs
            // Reject a discontinuous clock rather than schedule a very old/future event.
            if (deltaUs !in -500_000..150_000) return null
            return deltaUs / 1000
        }
    }
}
