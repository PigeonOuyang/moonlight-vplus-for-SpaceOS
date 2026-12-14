package com.limelight.spatial

import com.limelight.LimeLog
import com.limelight.binding.audio.StereoAudioHaptics
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.SpatialHandControllerHaptic

internal interface PicoHapticTransport {
    val name: String
    fun prepare() = Unit
    fun onFrame(flags: Int) = Unit
    /** Null means no live bed/hit needs renewing. */
    fun render(mixer: StereoAudioHaptics, nowMs: Long): Long?
    fun stop()
    fun close() = stop()
}

/** The pinned SDK is the supported compatibility path and the entire test substitute. */
internal class PicoSdkHapticTransport(private val driver: SpatialHandControllerHaptic) : PicoHapticTransport {
    override val name = "spatial-sdk-events"
    private var lastLeft = 0
    private var lastRight = 0
    private var reportedFailure = false

    override fun render(mixer: StereoAudioHaptics, nowMs: Long): Long? {
        val pair = mixer.sample(nowMs)
        feedback(pair.left, HandController.Left, lastLeft)
        feedback(pair.right, HandController.Right, lastRight)
        lastLeft = pair.left.level
        lastRight = pair.right.level
        val active = listOf(pair.left, pair.right).filter { it.level > 0 }
        return active.minOfOrNull { minOf(StereoAudioHaptics.TICK_MS, it.durationMs.toLong()) }
    }

    private fun feedback(pulse: StereoAudioHaptics.Pulse, hand: HandController, previous: Int) {
        if (pulse.level == 0 && previous == 0) return
        try {
            driver.feedback(HandControllerHapticType(pulse.level, pulse.frequency, pulse.durationMs), hand)
        } catch (error: RuntimeException) {
            if (!reportedFailure) {
                reportedFailure = true
                LimeLog.warning("PICO SDK audio haptics unavailable: ${error.message}")
            }
        }
    }

    override fun stop() {
        val zero = StereoAudioHaptics.Pulse(0, 40, 0)
        feedback(zero, HandController.Left, lastLeft)
        feedback(zero, HandController.Right, lastRight)
        lastLeft = 0
        lastRight = 0
    }
}

internal class PicoAdaptiveHapticTransport(driver: SpatialHandControllerHaptic,
    private val apiFactory: () -> PicoPhfApi = { PicoFrameworkPhfApi() }) : PicoHapticTransport {
    private val fallback = PicoSdkHapticTransport(driver)
    private var session: PicoPhfSession? = null
    private var initialized = false
    private var buffered = false
    private val envelope = PicoHapticEnvelope()
    override val name get() = if (buffered) "pico-phf-buffer" else fallback.name

    override fun prepare() {
        if (!initialized) {
            initialized = true
            session = try {
                PicoPhfSession(apiFactory()) { LimeLog.info("AudioHaptics: PICO $it") }
            } catch (error: ReflectiveOperationException) {
                LimeLog.warning("AudioHaptics: PICO PHF API unavailable: ${error.message}")
                null
            } catch (error: LinkageError) {
                LimeLog.warning("AudioHaptics: PICO PHF library unavailable: ${error.message}")
                null
            } catch (error: SecurityException) {
                LimeLog.warning("AudioHaptics: PICO PHF access unavailable: ${error.message}")
                null
            }
            buffered = session?.probe() == true
            if (!buffered) {
                session?.close()
                session = null
            }
        }
    }

    override fun render(mixer: StereoAudioHaptics, nowMs: Long): Long? {
        prepare()
        // Expire live lanes before normalized lookahead. Otherwise an old bed
        // could reappear when the next transient refreshes the watchdog clock.
        mixer.sample(nowMs)
        if (buffered && !envelope.active(mixer, nowMs)) {
            stop()
            return null
        }
        if (buffered) {
            val plan = envelope.plan(mixer, nowMs)
            if (plan == null) return envelope.nextWake(mixer, nowMs)
            if (session?.play(plan.clip) == true) {
                envelope.commit(plan)
                return envelope.nextWake(mixer, nowMs)
            }
            buffered = false
            session?.close()
            session = null
            envelope.reset()
            LimeLog.warning("AudioHaptics: PICO PHF request failed; switching to Spatial SDK events")
        }
        return fallback.render(mixer, nowMs)
    }

    override fun onFrame(flags: Int) = envelope.onFrame(flags)

    override fun stop() {
        if (session?.stop() == false) {
            buffered = false
            session?.close()
            session = null
        }
        envelope.reset()
        fallback.stop()
    }

    override fun close() {
        session?.close()
        session = null
        buffered = false
        envelope.reset()
        fallback.stop()
    }
}

/**
 * System framework entry used by the PICO buffered haptic API. Runtime discovery
 * keeps it out of Android builds and permits the SDK path on unsupported systems.
 * No OpenXR session, global hidden-API policy or Full Space transition is needed.
 */
internal class PicoFrameworkPhfApi : PicoPhfApi {
    private val type = Class.forName("com.pico.controller.PxrControllerInterface")
    private val infoType = Class.forName("com.pico.controller.PxrControllerInterface\$VibrateInfo")
    private val info = infoType.getConstructor().newInstance().apply {
        infoType.getField("amp").setFloat(this, 1f)
        infoType.getField("reversal").setInt(this, 0)
        infoType.getField("slot").setInt(this, 3)
    }
    private val start = type.getMethod("startVibrateByPHF", ByteArray::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, IntArray::class.java, infoType)
    private val stop = type.getMethod("stopVibrate", Int::class.javaPrimitiveType)
    private val destroy = type.getMethod("destroy")
    // Resolve every Java entry before allocating the native client.
    private val controller = type.getConstructor().newInstance()

    override fun start(bytes: ByteArray, sourceId: IntArray): Int =
        // isFull=0: finite, automatically removed source, not a cached/looping clip.
        start.invoke(controller, bytes, bytes.size, 0, sourceId, info) as Int

    override fun stop(sourceId: Int): Int = stop.invoke(controller, sourceId) as Int
    override fun close() { destroy.invoke(controller) }
}
