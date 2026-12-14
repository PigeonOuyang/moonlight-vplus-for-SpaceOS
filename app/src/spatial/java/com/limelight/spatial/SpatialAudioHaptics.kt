package com.limelight.spatial

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.limelight.LimeLog
import com.limelight.binding.audio.ControllerAudioHapticsOutput
import com.limelight.binding.audio.ControllerHapticTiming
import com.limelight.binding.audio.StereoAudioHaptics
import com.moonlight.haptics.HapticFrame
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.platform.SpatialHandControllerHaptic

object SpatialAudioHaptics {
    fun create(): ControllerAudioHapticsOutput =
        if (SpatialBuild.isSpatialPlatform()) PicoControllerAudioHaptics() else ControllerAudioHapticsOutput.None
}

/**
 * Legacy ComposeView/PicoTheme does not install Spatial composition locals.
 * Its LocalHandControllerHaptic default is an Invalid driver that only logs.
 * Create the pinned SDK's motor implementation independently of the menu UI.
 */
internal object SpatialSdkHandHaptics {
    const val DRIVER_CLASS = "com.pico.spatial.ui.platform.SpatialHandControllerHapticImpl"
    const val INVALID_CLASS = "com.pico.spatial.ui.platform.InvalidSpatialHandControllerHaptic"

    fun create(): SpatialHandControllerHaptic? = try {
        val instance = Class.forName(DRIVER_CLASS, true, SpatialHandControllerHaptic::class.java.classLoader)
            .getDeclaredConstructor().newInstance() as SpatialHandControllerHaptic
        LimeLog.info("AudioHaptics: PICO motor driver created: ${instance.javaClass.name}")
        instance
    } catch (error: ReflectiveOperationException) {
        LimeLog.warning("PICO SDK motor driver unavailable: ${error.message}")
        null
    }
}

/** Audio output owns its motor driver for the whole Game lifecycle. */
internal class PicoControllerAudioHaptics : ControllerAudioHapticsOutput {
    override val available = true
    private val lock = Any()
    private val thread = HandlerThread("PicoAudioHaptics").apply { start() }
    private val handler = Handler(thread.looper)
    private val mixer = StereoAudioHaptics()
    private var driver: SpatialHandControllerHaptic? = SpatialSdkHandHaptics.create()
    private var transport: PicoHapticTransport? = driver?.let { PicoAdaptiveHapticTransport(it) }
    private val pending = java.util.ArrayDeque<HapticFrame>()
    private var enabled = false
    private var closed = false
    private var framePosition = -1L
    private var clockNanoTime = 0L
    private var sampleRate = 0
    private var lastSubmittedTimestampUs = -1L
    private var staleDrops = 0L
    private var coalescedStates = 0L
    private var queueDrops = 0L
    private val drain = Runnable {
        synchronized(lock) {
            if (!closed && enabled && transport != null) drainLocked()
        }
    }
    private val tick = Runnable {
        synchronized(lock) {
            if (!closed && enabled && driver != null) tickLocked()
        }
    }

    internal val bound: Boolean get() = synchronized(lock) { driver != null && !closed }
    internal val driverType: String? get() = synchronized(lock) { driver?.javaClass?.name }
    internal val transportType: String? get() = synchronized(lock) { transport?.name }
    internal val diagnostics: String get() = synchronized(lock) {
        "transport=${transport?.name} stale=$staleDrops coalesced=$coalescedStates queueDrops=$queueDrops"
    }
    internal val isClosed: Boolean get() = synchronized(lock) { closed }

    fun bind(value: SpatialHandControllerHaptic) = synchronized(lock) {
        if (value.javaClass.name == SpatialSdkHandHaptics.INVALID_CLASS) {
            LimeLog.warning("AudioHaptics: rejected invalid UI-local haptic driver")
            return@synchronized
        }
        if (!closed && driver !== value) {
            clearLocked()
            transport?.close()
            driver = value
            // Replacing the driver replaces ALL hardware paths. A recording test
            // driver must never leave PHF output running behind the fixture.
            transport = PicoSdkHapticTransport(value)
            LimeLog.info("AudioHaptics: PICO output driver bound: ${value.javaClass.name}")
        }
    }

    fun unbind(value: SpatialHandControllerHaptic) = synchronized(lock) {
        if (driver === value) {
            clearLocked()
            transport?.close()
            driver = null
            transport = null
        }
    }

    override fun setEnabled(enabled: Boolean) = synchronized(lock) {
        if (!closed && this.enabled != enabled) {
            this.enabled = enabled
            if (!enabled) clearLocked()
        }
    }

    override fun submit(frame: HapticFrame) = synchronized(lock) {
        if (closed || !enabled || transport == null || frame.timestampUs < lastSubmittedTimestampUs)
            return@synchronized
        if (frame.hasFlag(HapticFrame.FLAG_STOP)) clearLocked()
        lastSubmittedTimestampUs = frame.timestampUs
        if (pending.size >= 64) {
            queueDrops++
            return@synchronized
        }
        pending.addLast(if (frame.producerTimeUs > 0) frame
            else frame.copy(producerTimeUs = System.nanoTime() / 1000))
        handler.removeCallbacks(drain)
        handler.post(drain)
        Unit
    }

    override fun updateAudioPresentationClock(framePosition: Long, systemNanoTime: Long,
        sampleRate: Int) = synchronized(lock) {
        if (closed || !enabled) return@synchronized
        if (framePosition > this.framePosition && sampleRate > 0 &&
            systemNanoTime > 0 && System.nanoTime() - systemNanoTime in 0..1_500_000_000L) {
            mixer.refresh(SystemClock.elapsedRealtime())
        }
        this.framePosition = framePosition
        clockNanoTime = systemNanoTime
        this.sampleRate = sampleRate
        if (pending.isNotEmpty()) {
            handler.removeCallbacks(drain)
            handler.post(drain)
        }
    }

    private fun timing(frame: HapticFrame) = ControllerHapticTiming.decide(
        frame, framePosition, clockNanoTime, sampleRate, System.nanoTime())

    private fun drainLocked() {
        // Framework initialization / the quiet probe can take time. Evaluate
        // presentation and producer deadlines AFTER it, not before native setup.
        transport?.prepare()
        while (pending.isNotEmpty()) {
            var frame = pending.peekFirst() ?: break
            var decision = timing(frame)
            while (pending.size > 1) {
                val next = pending.elementAt(1)
                if (!ControllerHapticTiming.canCoalesce(frame, decision, next, timing(next))) break
                pending.removeFirst()
                coalescedStates++
                frame = next
                decision = timing(frame)
            }
            if (!frame.hasFlag(HapticFrame.FLAG_STOP) && decision.delayUs > 0) {
                handler.postDelayed(drain, (decision.delayUs + 999) / 1000)
                return
            }
            pending.removeFirst()
            // Reevaluate after waiting, including producer age when AudioTrack's
            // clock disappears. Future music beats keep individual deadlines.
            val suppress = frame.hasFlag(HapticFrame.FLAG_TRANSIENT) &&
                !frame.hasFlag(HapticFrame.FLAG_STOP) && decision.staleTransient
            if (suppress) {
                staleDrops++
                frame = frame.copy(flags = frame.flags and HapticFrame.FLAG_TRANSIENT.inv())
            }
            if (frame.hasFlag(HapticFrame.FLAG_CONTINUOUS_CHANGED) ||
                frame.hasFlag(HapticFrame.FLAG_TRANSIENT) || frame.hasFlag(HapticFrame.FLAG_STOP)) {
                if (mixer.submit(frame, SystemClock.elapsedRealtime())) {
                    transport?.onFrame(frame.flags)
                    handler.removeCallbacks(tick)
                    tickLocked()
                }
            }
        }
    }

    private fun tickLocked() {
        val delay = transport?.render(mixer, SystemClock.elapsedRealtime()) ?: return
        handler.postDelayed(tick, delay)
    }

    private fun clearLocked() {
        handler.removeCallbacksAndMessages(null)
        pending.clear()
        mixer.stop()
        transport?.stop()
        lastSubmittedTimestampUs = -1
        framePosition = -1
        clockNanoTime = 0
        sampleRate = 0
    }

    override fun stop() = synchronized(lock) { clearLocked() }

    override fun close() = synchronized(lock) {
        if (!closed) {
            enabled = false
            clearLocked()
            transport?.close()
            driver = null
            transport = null
            closed = true
            thread.quitSafely()
        }
        Unit
    }
}
