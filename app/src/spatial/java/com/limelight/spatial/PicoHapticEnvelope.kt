package com.limelight.spatial

import com.limelight.binding.audio.StereoAudioHaptics
import com.moonlight.haptics.HapticFrame

/** Actuator adaptation only: the audio core still authors every bed and hit. */
internal class PicoHapticEnvelope {
    internal data class Intent(val bed: Float, val bedFrequency: Int,
        val hit: Float, val hitFrequency: Int, val hitEndMs: Long) {
        fun at(nowMs: Long) = if (nowMs >= hitEndMs)
            copy(hit = 0f, hitFrequency = 50, hitEndMs = 0) else this
    }
    internal data class Ramp(val from: Double, val to: Double,
        val startMs: Long, val frequency: Int) {
        fun at(nowMs: Long) = from + (to - from) *
            ((nowMs - startMs).toDouble() / TRANSITION_MS).coerceIn(0.0, 1.0)
    }
    internal data class Plan(val clip: PicoHapticBuffer.Clip,
        val intent: List<Intent>, val ramps: List<Ramp>, val startMs: Long) {
        val endMs get() = startMs + clip.durationMs
    }
    private var current: Plan? = null
    private var barrier = false
    private var newHit = false
    var lastClip: PicoHapticBuffer.Clip? = null
        private set
    var skippedClips = 0L
        private set

    fun onFrame(flags: Int) {
        barrier = barrier || flags and (HapticFrame.FLAG_SCENE_CHANGED or
            HapticFrame.FLAG_MUSIC_RESTART or HapticFrame.FLAG_STOP) != 0
        newHit = newHit || flags and HapticFrame.FLAG_TRANSIENT != 0
    }

    private fun lanes(mixer: StereoAudioHaptics, nowMs: Long) =
        mixer.previewLayers(nowMs).let { listOf(it.left, it.right) }

    private fun duration(lanes: List<StereoAudioHaptics.Layers>): Int =
        lanes.maxOf { maxOf(if (it.bed.amplitude > 0) it.bed.durationMs else 0,
            if (it.hit.amplitude > 0) it.hit.durationMs else 0) }
            .coerceAtMost(LEASE_MS) / PicoHapticBuffer.FRAME_MS * PicoHapticBuffer.FRAME_MS

    fun active(mixer: StereoAudioHaptics, nowMs: Long) = duration(lanes(mixer, nowMs)) > 0

    /** Null means the already emitted finite clip covers this unchanged intent. */
    fun plan(mixer: StereoAudioHaptics, nowMs: Long): Plan? {
        val lanes = lanes(mixer, nowMs)
        val duration = duration(lanes)
        if (duration == 0) return null
        val intent = lanes.map {
            Intent(it.bed.amplitude, if (it.bed.amplitude > 0) it.bed.frequency else 50,
                it.hit.amplitude, if (it.hit.amplitude > 0) it.hit.frequency else 50,
                if (it.hit.amplitude > 0) nowMs + it.hit.durationMs else 0)
        }
        val old = current
        val renew = old != null && old.endMs - nowMs <= RENEW_BEFORE_MS &&
            lanes.any { it.bed.amplitude > 0 } && nowMs + duration > old.endMs
        if (old != null && !barrier && !newHit && old.endMs > nowMs &&
            old.intent.map { it.at(nowMs) } == intent && !renew) {
            skippedClips++
            return null
        }
        // Sample the last actually emitted native frame, not an unplayed ideal
        // point between frames. Keep an unchanged ramp through hit/lease updates.
        val emittedMs = old?.let { it.startMs + ((nowMs - it.startMs).coerceAtLeast(0) /
            PicoHapticBuffer.FRAME_MS) * PicoHapticBuffer.FRAME_MS } ?: nowMs
        val ramps = intent.mapIndexed { hand, target ->
            val previous = old?.ramps?.get(hand)
            when {
                barrier || target.bed == 0f -> Ramp(target.bed.toDouble(),
                    target.bed.toDouble(), nowMs, target.bedFrequency)
                previous != null && old != null && old.endMs > nowMs && previous.to == target.bed.toDouble() ->
                    previous.copy(frequency = target.bedFrequency)
                else -> Ramp(if (previous != null && old != null && old.endMs > nowMs)
                    previous.at(emittedMs) else 0.0, target.bed.toDouble(), nowMs, target.bedFrequency)
            }
        }
        val points = (0 until duration / PicoHapticBuffer.FRAME_MS).map { index ->
            val at = nowMs + index * PicoHapticBuffer.FRAME_MS
            fun point(hand: Int): PicoHapticBuffer.Point {
                val lane = lanes[hand]
                val bed = if (at + PicoHapticBuffer.FRAME_MS <= nowMs + lane.bed.durationMs)
                    ramps[hand].at(at) else 0.0
                // Round expiry down to the native frame grid; never lengthen a
                // transient to fit the buffer or soften its immediate attack.
                val hit = if (at + PicoHapticBuffer.FRAME_MS <= intent[hand].hitEndMs)
                    intent[hand].hit.toDouble() else 0.0
                return if (hit > bed) PicoHapticBuffer.Point(hit, intent[hand].hitFrequency)
                    else PicoHapticBuffer.Point(bed, ramps[hand].frequency)
            }
            PicoHapticBuffer.StereoPoint(point(0), point(1))
        }
        return Plan(PicoHapticBuffer.encodePoints(points), intent, ramps, nowMs)
    }

    /** No hypothetical state is committed if the native request failed. */
    fun commit(plan: Plan) {
        current = plan
        lastClip = plan.clip
        barrier = false
        newHit = false
    }

    fun nextWake(mixer: StereoAudioHaptics, nowMs: Long): Long? {
        val lanes = lanes(mixer, nowMs)
        val duration = duration(lanes)
        if (duration == 0) return null
        val old = current ?: return 1L
        val extends = lanes.any { it.bed.amplitude > 0 } && nowMs + duration > old.endMs
        val deadline = if (extends) old.endMs - RENEW_BEFORE_MS
            else old.endMs + PicoHapticBuffer.FRAME_MS
        return minOf(MAX_WAKE_MS, (deadline - nowMs).coerceAtLeast(1))
    }

    fun reset() {
        current = null
        lastClip = null
        barrier = false
        newHit = false
    }

    companion object {
        const val TRANSITION_MS = 20
        const val LEASE_MS = 1000
        const val RENEW_BEFORE_MS = 50L
        const val MAX_WAKE_MS = 500L
    }
}
