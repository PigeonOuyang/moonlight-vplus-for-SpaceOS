package com.limelight.spatial

import com.limelight.binding.audio.StereoAudioHaptics

/**
 * SpaceOS PHF V1.0 carries normalized gains and carrier frequencies, not PCM.
 * Encode the original stereo bed/hit mix; do not author a second scene envelope.
 */
internal object PicoHapticBuffer {
    const val FRAME_MS = 10
    const val HORIZON_MS = 200
    const val RENEW_MS = 100L

    data class Point(val gain: Double, val frequency: Int)
    data class StereoPoint(val left: Point, val right: Point)
    data class Clip(val bytes: ByteArray, val durationMs: Int,
        val points: List<StereoPoint> = emptyList())

    fun encode(mixer: StereoAudioHaptics, nowMs: Long, minimumFrames: Int = 0): Clip {
        val samples = (0 until HORIZON_MS / FRAME_MS).map {
            mixer.preview(nowMs + it * FRAME_MS)
        }
        // A final zero for BOTH channels makes every buffer self-terminating,
        // including a left-only hit and a lost/paused app process.
        val lastActive = samples.indexOfLast { it.left.level > 0 || it.right.level > 0 }
        val count = maxOf(lastActive + 1, minimumFrames.coerceIn(0, samples.size))
        return encodePoints((0 until count).map { index ->
            fun point(pulse: StereoAudioHaptics.Pulse) =
                Point(pulse.level.coerceIn(0, 255) / 255.0, pulse.frequency)
            StereoPoint(point(samples[index].left), point(samples[index].right))
        })
    }

    /** Each point occupies one native frame; the final zero terminates both hands. */
    fun encodePoints(active: List<StereoPoint>): Clip {
        val zero = Point(0.0, 50)
        val points = active + StereoPoint(zero, zero)
        val text = buildString {
            append("{\"phfVersion\":\"V1.0\",\"frameDuration\":").append(FRAME_MS)
            for (hand in 0..1) {
                append(if (hand == 0) ",\"patternData_L\":[" else ",\"patternData_R\":[")
                for (index in points.indices) {
                    if (index > 0) append(',')
                    val point = if (hand == 0) points[index].left else points[index].right
                    val gain = if (point.gain.isFinite()) point.gain.coerceIn(0.0, 1.0) else 0.0
                    // The real PHF converter quantizes 50..500 Hz in steps of 5.
                    val frequency = 50 + (point.frequency.coerceIn(50, 500) - 50) / 5 * 5
                    append("{\"frameseq\":").append(index + 1)
                    append(",\"play\":").append(if (gain == 0.0) 0 else 1)
                    append(",\"frequency\":").append(frequency)
                    append(",\"loop\":").append(if (gain == 0.0) 0 else 1)
                    append(",\"gain\":").append(gain).append('}')
                }
                append(']')
            }
            append('}')
        }
        return Clip(text.toByteArray(Charsets.UTF_8), active.size * FRAME_MS, points)
    }
}

internal interface PicoPhfApi : AutoCloseable {
    fun start(bytes: ByteArray, sourceId: IntArray): Int
    fun stop(sourceId: Int): Int
    override fun close() = Unit
}

/** Owns only this audio renderer's source; never stops another UI/game haptic source. */
internal class PicoPhfSession(private val api: PicoPhfApi,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val report: (String) -> Unit) {
    private val owned = linkedMapOf<Int, Long>()
    var sourceId = -1
        private set
    private var probed = false
    private var supported = false
    private var closed = false
    var submittedClips = 0L
        private set

    fun probe(): Boolean {
        if (closed) return false
        if (probed) return supported
        probed = true
        // All gains/play fields are zero; probe must not create a perceived pulse.
        val quiet = PicoHapticBuffer.encode(StereoAudioHaptics(), 0, minimumFrames = 3)
        supported = replace(quiet, probing = true)
        if (supported && !stop()) supported = false
        report(if (supported) "PHF ready (10 ms frames, finite sources)"
            else "PHF unavailable; using Spatial SDK event output")
        return supported
    }

    fun play(clip: PicoHapticBuffer.Clip): Boolean =
        !closed && supported && replace(clip, probing = false)

    private fun replace(clip: PicoHapticBuffer.Clip, probing: Boolean): Boolean {
        val out = intArrayOf(-1)
        val result = try { api.start(clip.bytes, out) }
        catch (error: Exception) {
            report("PHF start failed: ${error.message}"); -1
        } catch (error: LinkageError) {
            report("PHF linkage failed: ${error.message}"); -1
        }
        // Even a failed vendor request can have allocated a source ID.
        val next = out[0]
        if (next >= 0) owned[next] = if (result == 0 && clip.durationMs > 0)
            clockMs() + clip.durationMs + PicoHapticBuffer.FRAME_MS else Long.MAX_VALUE
        if (result != 0 || next < 0) {
            report("PHF start status=$result source=$next")
            stop()
            supported = false
            return false
        }
        sourceId = next
        // Verified SpaceOS mixer takes per-hand MAX gain. Start before retiring
        // the old owned source to avoid a zero seam; never stop a reused ID.
        for (previous in owned.keys.toList().filter { it != next }) {
            if (!stopOwned(previous)) {
                supported = false
                stop()
                return false
            }
        }
        if (!probing) submittedClips++
        return true
    }

    fun stop(): Boolean {
        sourceId = -1
        var success = true
        for (source in owned.keys.toList()) if (!stopOwned(source)) success = false
        if (!success) supported = false
        return success
    }

    private fun stopOwned(source: Int): Boolean {
        val expiry = owned[source] ?: return true
        val now = clockMs()
        // The native clip has reached its terminal zero, but automatic removal
        // can race an explicit stop during the one-frame guard. Defer this ID's
        // cleanup; do not make a request whose error would be ambiguous. A later
        // handover/stop retries it, and close always releases the whole client.
        if (now >= expiry - PicoHapticBuffer.FRAME_MS && now < expiry) return true
        val result = try { api.stop(source) }
        catch (error: Exception) { report("PHF stop failed: ${error.message}"); -1 }
        catch (error: LinkageError) { report("PHF stop linkage failed: ${error.message}"); -1 }
        // -10000 was observed after finite expiry on the tested system. Its JNI
        // meaning is unknown: accept it only beyond this source's guarded lease.
        val expiredResponse = result == -10000 && clockMs() >= expiry
        if (result != 0) report("PHF stop status=$result source=$source expired=$expiredResponse")
        if (result == 0 || expiredResponse) owned.remove(source)
        return result == 0 || expiredResponse
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        try { api.close() }
        catch (error: Exception) { report("PHF client release failed: ${error.message}") }
        catch (error: LinkageError) { report("PHF client release linkage failed: ${error.message}") }
        owned.clear()
        sourceId = -1
    }
}
