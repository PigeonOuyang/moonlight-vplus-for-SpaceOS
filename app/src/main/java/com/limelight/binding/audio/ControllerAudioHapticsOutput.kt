package com.limelight.binding.audio

import com.moonlight.haptics.HapticFrame

/** Spatial replacement for the built-in device motor; external gamepads keep their original route. */
interface ControllerAudioHapticsOutput : AutoCloseable {
    val available: Boolean
    fun setEnabled(enabled: Boolean)
    fun submit(frame: HapticFrame)
    fun updateAudioPresentationClock(framePosition: Long, systemNanoTime: Long, sampleRate: Int)
    fun stop()

    object None : ControllerAudioHapticsOutput {
        override val available = false
        override fun setEnabled(enabled: Boolean) = Unit
        override fun submit(frame: HapticFrame) = Unit
        override fun updateAudioPresentationClock(framePosition: Long, systemNanoTime: Long, sampleRate: Int) = Unit
        override fun stop() = Unit
        override fun close() = Unit
    }
}
