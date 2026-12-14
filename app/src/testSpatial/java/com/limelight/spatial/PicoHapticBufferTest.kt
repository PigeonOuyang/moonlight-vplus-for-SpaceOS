package com.limelight.spatial

import com.limelight.binding.audio.StereoAudioHaptics
import com.moonlight.haptics.HapticFrame
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.SpatialHandControllerHaptic
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class PicoHapticBufferTest {
    private fun frame(pan: Float = 0f, bed: Float = 0.2f, hit: Float = 1f,
        duration: Float = 30f) = HapticFrame(1,
        HapticFrame.FLAG_CONTINUOUS_CHANGED or HapticFrame.FLAG_TRANSIENT,
        bed, hit, duration, 0.5f, 0.5f, pan, 1f, 0)

    // Read the actual serialized protocol independently of the renderer's data classes.
    private fun gains(clip: PicoHapticBuffer.Clip, side: String): List<Double> {
        val text = clip.bytes.toString(Charsets.UTF_8)
        val array = text.substringAfter("\"patternData_$side\":[").substringBefore(']')
        return Regex("\"gain\":([0-9.]+)").findAll(array).map { it.groupValues[1].toDouble() }.toList()
    }

    @Test fun authoredHitExpiresIntoBedInsideOneFiniteBuffer() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        val clip = PicoHapticBuffer.encode(mixer, 100)
        assertEquals(listOf(1.0, 1.0, 1.0, 0.2), gains(clip, "L").take(4))
        assertEquals(gains(clip, "L"), gains(clip, "R"))
        assertEquals(0.0, gains(clip, "L").last(), 0.0)
        assertEquals(200, clip.durationMs)
        assertEquals(255, mixer.sample(100).left.level)
    }

    @Test fun leftOnlyOneShotEndsAtAuthoredDurationAndStopsBothSides() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f, bed = 0f), 100)
        val clip = PicoHapticBuffer.encode(mixer, 100)
        assertEquals(listOf(1.0, 1.0, 1.0, 0.0), gains(clip, "L"))
        assertTrue(gains(clip, "R").all { it == 0.0 })
        assertEquals(30, clip.durationMs)
        val text = clip.bytes.toString(Charsets.UTF_8)
        assertTrue(text.contains("\"frameseq\":1,\"play\":1,\"frequency\":270,\"loop\":1"))
        assertFalse(text.contains("\"frameseq\":0"))
        assertTrue(text.contains("\"frameseq\":4,\"play\":0,\"frequency\":50,\"loop\":0,\"gain\":0.0"))
    }

    @Test fun protocolNumbersAreLocaleIndependentNormalizedAndFinite() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val mixer = StereoAudioHaptics()
            mixer.submit(frame(pan = 1f, bed = 0.5f, hit = Float.NaN), 100)
            val clip = PicoHapticBuffer.encode(mixer, 100)
            assertTrue(gains(clip, "L").all { it == 0.0 })
            assertEquals(128 / 255.0, gains(clip, "R").first(), 0.0)
            assertFalse(clip.bytes.toString(Charsets.UTF_8).contains("NaN"))
        } finally { Locale.setDefault(before) }
    }

    @Test fun watchdogBoundaryIsEncodedAsSilenceWithoutMutatingTheBed() {
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(bed = 1f, hit = 0f), 100)
        val clip = PicoHapticBuffer.encode(mixer, 1550)
        assertEquals(50, clip.durationMs)
        assertEquals(List(5) { 1.0 } + 0.0, gains(clip, "L"))
        assertEquals(255, mixer.sample(1550).left.level)
    }

    private class Api : PicoPhfApi {
        val calls = mutableListOf<String>()
        val buffers = mutableListOf<ByteArray>()
        var status = 0
        var allocate = true
        var nextId = 0
        var closes = 0
        var stopStatus = 0
        override fun start(bytes: ByteArray, sourceId: IntArray): Int {
            if (allocate) sourceId[0] = nextId++
            calls += "start:${sourceId[0]}"
            buffers += bytes
            return status
        }
        override fun stop(sourceId: Int): Int { calls += "stop:$sourceId"; return stopStatus }
        override fun close() { closes++ }
    }

    @Test fun quietCapabilityProbeRunsOnceAndOwnsEverySourceIncludingIdZero() {
        val api = Api()
        val session = PicoPhfSession(api) {}
        assertTrue(session.probe())
        assertTrue(session.probe())
        assertEquals(listOf("start:0", "stop:0"), api.calls)
        val quiet = PicoHapticBuffer.Clip(api.buffers.single(), 30)
        assertTrue(gains(quiet, "L").all { it == 0.0 })
        assertTrue(gains(quiet, "R").all { it == 0.0 })
        assertTrue(session.play(quiet))
        assertTrue(session.play(quiet))
        assertTrue(session.stop())
        assertTrue(session.stop())
        assertEquals(listOf("start:0", "stop:0", "start:1", "start:2", "stop:1", "stop:2"), api.calls)
        assertEquals(2L, session.submittedClips)
        session.close()
        session.close()
        assertEquals(1, api.closes)
        assertFalse(session.play(quiet))
        assertFalse(session.probe())
    }

    @Test fun rejectedRequestCleansAllocatedSourceAndDisablesFurtherBufferedOutput() {
        val api = Api()
        val reports = mutableListOf<String>()
        val session = PicoPhfSession(api, report = reports::add)
        assertTrue(session.probe())
        api.status = -4
        val clip = PicoHapticBuffer.encode(StereoAudioHaptics(), 0)
        assertFalse(session.play(clip))
        assertFalse(session.play(clip))
        assertEquals(listOf("start:0", "stop:0", "start:1", "stop:1"), api.calls)
        session.close()
        assertEquals(1, api.closes)
        assertTrue(reports.any { it.contains("status=-4") })
    }

    @Test fun successWithoutSourceIsRejectedAndUnsupportedProbeNeverRetries() {
        val api = Api().apply { allocate = false }
        val session = PicoPhfSession(api) {}
        assertFalse(session.probe())
        assertFalse(session.probe())
        assertEquals(listOf("start:-1"), api.calls)
        assertFalse(session.play(PicoHapticBuffer.encode(StereoAudioHaptics(), 0)))
    }

    @Test fun expiredObservedResponseIsAcceptedOnlyPastGuardedLease() {
        val api = Api()
        var now = 100L
        val session = PicoPhfSession(api, { now }) {}
        assertTrue(session.probe())
        val clip = PicoHapticBuffer.Clip(byteArrayOf(), 100)
        assertTrue(session.play(clip))
        api.stopStatus = -10000
        now = 210
        assertTrue(session.stop())
        assertTrue(session.play(clip))
        now = 309
        assertFalse("Early -10000 must disable PHF", session.stop())
        assertFalse(session.play(clip))
        session.close()
        assertEquals(1, api.closes)
    }

    @Test fun automaticRemovalGuardDefersTheRequestAndNextStopRetiresTheId() {
        val api = Api()
        var now = 100L
        val session = PicoPhfSession(api, { now }) {}
        assertTrue(session.probe())
        assertTrue(session.play(PicoHapticBuffer.Clip(byteArrayOf(), 100)))
        api.stopStatus = -10000
        now = 205
        val calls = api.calls.size
        assertTrue(session.stop())
        assertEquals("No ambiguous stop request inside the expiry guard", calls, api.calls.size)
        now = 210
        assertTrue(session.stop())
        assertEquals("stop:1", api.calls.last())
        api.stopStatus = 0
        assertTrue(session.play(PicoHapticBuffer.Clip(byteArrayOf(), 100)))
        session.close()
        assertEquals(1, api.closes)
    }

    @Test fun unknownPostExpiryErrorAndFailedHandoverCleanBothOwnedSources() {
        val api = Api()
        var now = 100L
        val session = PicoPhfSession(api, { now }) {}
        assertTrue(session.probe())
        val clip = PicoHapticBuffer.Clip(byteArrayOf(), 100)
        assertTrue(session.play(clip))
        now = 1000
        api.stopStatus = -7
        assertFalse(session.play(clip))
        assertTrue(api.calls.contains("stop:1"))
        assertTrue(api.calls.contains("stop:2"))
        session.close()
        assertEquals(1, api.closes)
    }

    @Test fun reusedSourceIsNotStoppedDuringSuccessfulReplacement() {
        val api = Api()
        val session = PicoPhfSession(api) {}
        assertTrue(session.probe())
        val clip = PicoHapticBuffer.Clip(byteArrayOf(), 100)
        assertTrue(session.play(clip))
        api.nextId = 1
        assertTrue(session.play(clip))
        assertEquals(listOf("start:0", "stop:0", "start:1", "start:1"), api.calls)
        assertTrue(session.stop())
        assertEquals("stop:1", api.calls.last())
    }

    @Test fun rejectedReplacementStopsNewAllocationAndPreviousSource() {
        val api = Api()
        val session = PicoPhfSession(api) {}
        assertTrue(session.probe())
        val clip = PicoHapticBuffer.Clip(byteArrayOf(), 100)
        assertTrue(session.play(clip))
        api.status = -4
        assertFalse(session.play(clip))
        assertEquals(listOf("start:0", "stop:0", "start:1", "start:2", "stop:1", "stop:2"), api.calls)
        session.close()
        assertEquals(1, api.closes)
    }

    private class Driver : SpatialHandControllerHaptic {
        val events = mutableListOf<HandController>()
        override fun feedback(type: HandControllerHapticType, handController: HandController) {
            events += handController
        }
    }

    @Test fun supportedTransportUsesBuffersAndNeverLeaksSdkMotorCalls() {
        val api = Api()
        val driver = Driver()
        val transport = PicoAdaptiveHapticTransport(driver) { api }
        transport.prepare()
        assertEquals("pico-phf-buffer", transport.name)
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(pan = -1f, bed = 0f), 100)
        assertEquals(40L, transport.render(mixer, 100))
        assertEquals(listOf(1.0, 1.0, 1.0, 0.0),
            gains(PicoHapticBuffer.Clip(api.buffers.last(), 30), "L"))
        assertTrue(driver.events.isEmpty())
        mixer.stop()
        assertNull(transport.render(mixer, 140))
        assertEquals(listOf("start:0", "stop:0", "start:1", "stop:1"), api.calls)
        transport.close()
        assertEquals(1, api.closes)
    }

    @Test fun nativeFailureFallsBackOnceAndLifecycleStopsTheReplacement() {
        val api = Api()
        val driver = Driver()
        val transport = PicoAdaptiveHapticTransport(driver) { api }
        transport.prepare()
        api.status = -1
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(), 100)
        assertNotNull(transport.render(mixer, 100))
        assertEquals("spatial-sdk-events", transport.name)
        assertEquals(listOf(HandController.Left, HandController.Right), driver.events)
        transport.render(mixer, 110)
        assertEquals(2, api.buffers.size)
        transport.stop()
        assertEquals(6, driver.events.size)
        assertEquals(listOf("start:0", "stop:0", "start:1", "stop:1"), api.calls)
        assertEquals(1, api.closes)
    }

    @Test fun watchdogClearsTheOldBedBeforeAnIsolatedNewHit() {
        val api = Api()
        val transport = PicoAdaptiveHapticTransport(Driver()) { api }
        val mixer = StereoAudioHaptics()
        mixer.submit(frame(bed = 1f, hit = 0f), 100)
        transport.render(mixer, 100)
        assertNull(transport.render(mixer, 1700))
        mixer.submit(frame(pan = -1f, bed = 0f, hit = 0.6f)
            .copy(timestampUs = 2, flags = HapticFrame.FLAG_TRANSIENT), 1710)
        transport.render(mixer, 1710)
        val clip = PicoHapticBuffer.Clip(api.buffers.last(), 30)
        assertEquals(List(3) { 0.6f.toDouble() } + 0.0, gains(clip, "L"))
        assertTrue(gains(clip, "R").all { it == 0.0 })
        transport.close()
    }
}
