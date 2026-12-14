package com.limelight.spatial

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.Game
import com.limelight.KeyboardTestScenario
import com.limelight.binding.audio.AudioVibrationService
import com.moonlight.haptics.HapticFrame
import com.pico.spatial.core.container.SpaceState
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.SpatialHandControllerHaptic
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs real Game/service/augment lifecycle, without a host, decoder or physical motor. */
@RunWith(AndroidJUnit4::class)
class SpaceOsAudioHapticsTest {
    private data class Event(val hand: HandController, val level: Int)
    private class RecordingDriver : SpatialHandControllerHaptic {
        val events = CopyOnWriteArrayList<Event>()
        override fun feedback(type: HandControllerHapticType, handController: HandController) {
            val level = type.javaClass.getDeclaredField("level").apply { isAccessible = true }.getInt(type)
            events += Event(handController, level)
        }
        fun last(hand: HandController) = events.lastOrNull { it.hand == hand }?.level ?: 0
    }
    private fun service(game: Game) = game.javaClass.getDeclaredField("audioVibrationService")
        .apply { isAccessible = true }.get(game) as AudioVibrationService
    // The production getter is unused after audio no longer binds through UI,
    // so R8 removes it. Inspect the live owner rather than a test-only getter.
    private fun picoOutput(game: Game) = game.javaClass.getDeclaredField("spatialAudioHaptics")
        .apply { isAccessible = true }.get(game) as PicoControllerAudioHaptics
    private fun deliver(service: AudioVibrationService, frame: HapticFrame) {
        service.javaClass.getDeclaredMethod("handleHapticFrame", HapticFrame::class.java)
            .apply { isAccessible = true }.invoke(service, frame)
    }
    private fun frame(pan: Float, timestamp: Long = 1, amplitude: Float = 1f,
        flags: Int = HapticFrame.FLAG_CONTINUOUS_CHANGED) =
        HapticFrame(timestamp, flags, amplitude, amplitude, 100f, 0.5f, 0.5f, pan, 1f, 0)
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 1500
        while (!condition() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(10)
        assertTrue(message, condition())
    }
    private fun settle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        SystemClock.sleep(200)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
    private fun withGame(test: (ActivityScenario<Game>) -> Unit) {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            settle()
            test(scenario)
        }
    }
    private fun bind(game: Game, driver: RecordingDriver): AudioVibrationService {
        picoOutput(game).bind(driver)
        assertEquals("A recording driver must replace buffered native output too",
            "spatial-sdk-events", picoOutput(game).transportType)
        return service(game).apply {
            setForeground(true)
            setSettings(true, 100, AudioVibrationService.MODE_DEVICE_ONLY, AudioVibrationService.SCENE_GAME)
        }
    }

    @Test fun productionServiceUsesContinuousEnvelopeAndImmediateHitWithStableLease() = withGame { scenario ->
        val buffers = CopyOnWriteArrayList<ByteArray>()
        val retired = CopyOnWriteArrayList<Int>()
        val driver = RecordingDriver()
        var id = 0
        val api = object : PicoPhfApi {
            override fun start(bytes: ByteArray, sourceId: IntArray): Int {
                buffers += bytes
                sourceId[0] = id++
                return 0
            }
            override fun stop(sourceId: Int): Int { retired += sourceId; return 0 }
        }
        lateinit var service: AudioVibrationService
        scenario.onActivity { game ->
            service = bind(game, driver)
            val output = picoOutput(game)
            val transport = output.javaClass.getDeclaredField("transport").apply { isAccessible = true }
            (transport.get(output) as PicoHapticTransport).close()
            transport.set(output, PicoAdaptiveHapticTransport(driver) { api })
            deliver(service, frame(0f))
        }
        await("Production bed must reach the PHF API") { buffers.size == 2 }
        fun gains(side: String): List<Double> {
            val nodes = org.json.JSONObject(String(buffers.last(), Charsets.UTF_8))
                .getJSONArray("patternData_$side")
            return (0 until nodes.length()).map { nodes.getJSONObject(it).getDouble("gain") }
        }
        assertEquals(listOf(0.0, 0.5, 1.0), gains("L").take(3))
        assertEquals(gains("L"), gains("R"))
        scenario.onActivity { deliver(service, frame(0f, 2)) }
        SystemClock.sleep(80)
        assertEquals("Stable state must reuse the finite clip", 2, buffers.size)
        scenario.onActivity { deliver(service, frame(0f, 3, 0.5f)) }
        await("Changed bed must emit its falling ramp") { buffers.size == 3 }
        assertEquals(listOf(1.0, 0.75, 0.5), gains("L").take(3))
        // Submission is asynchronous; the clip can arrive before its 20 ms
        // falling transition has played. Test the next hit after that boundary.
        SystemClock.sleep((PicoHapticEnvelope.TRANSITION_MS + PicoHapticBuffer.FRAME_MS).toLong())
        scenario.onActivity {
            deliver(service, frame(-1f, 4, flags = HapticFrame.FLAG_TRANSIENT))
        }
        await("Authored hit must replace immediately") { buffers.size == 4 }
        assertEquals(1.0, gains("L").first(), 0.0)
        assertEquals(0.5, gains("R").first(), 0.0)
        assertEquals(0.0, gains("L").last(), 0.0)
        scenario.onActivity {
            deliver(service, frame(0f, 5, flags = HapticFrame.FLAG_STOP))
        }
        assertTrue("All allocated sources must be retired", (0 until id).all { retired.contains(it) })
        assertTrue("Recording API must never leak SDK motor output", driver.events.none { it.level > 0 })
    }

    @Test fun realUiBackendBindsAndManualHapticsKeepSharedSpace() = withGame { scenario ->
        scenario.onActivity { game ->
            val output = picoOutput(game)
            assertTrue("Audio output must own a real SDK motor driver", output.bound)
            assertEquals(SpatialSdkHandHaptics.DRIVER_CLASS, output.driverType)
            assertEquals(SpaceState.SHARED_SPACE, game.getSelfSpaceState())
            val service = service(game)
            service.setSettings(true, 100, AudioVibrationService.MODE_DEVICE_ONLY, 0)
            deliver(service, frame(-1f, flags = HapticFrame.FLAG_TRANSIENT))
        }
        settle()
        scenario.onActivity { game ->
            assertEquals("Audio haptics must not open a Stage", SpaceState.SHARED_SPACE, game.getSelfSpaceState())
            service(game).setSettings(false, 100, AudioVibrationService.MODE_DEVICE_ONLY, 0)
        }
    }

    @Test fun invalidUiLocalCannotReplaceTheRealAudioMotorDriver() = withGame { scenario ->
        scenario.onActivity { game ->
            val output = picoOutput(game)
            val invalid = Class.forName(SpatialSdkHandHaptics.INVALID_CLASS).getDeclaredConstructor()
                .newInstance() as SpatialHandControllerHaptic
            output.bind(invalid)
            assertTrue(output.bound)
            assertEquals(SpatialSdkHandHaptics.DRIVER_CLASS, output.driverType)
        }
    }

    @Test fun hidingTheControlBarDoesNotDetachTheAudioMotorDriver() = withGame { scenario ->
        scenario.onActivity { game ->
            val output = picoOutput(game)
            val controls = game.javaClass.getDeclaredField("spatialStreamControls")
                .apply { isAccessible = true }.get(game) as SpatialStreamControls
            val before = output.driverType
            controls.setVisible(false)
            assertTrue(output.bound)
            assertEquals(before, output.driverType)
            controls.setVisible(true)
        }
    }

    @Test fun existingServiceMapsLeftAndRightChannelsToSeparateControllers() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity { service = bind(it, driver); deliver(service, frame(-1f)) }
        await("Left channel should drive left motor") { driver.last(HandController.Left) == 255 }
        assertEquals(0, driver.last(HandController.Right))
        scenario.onActivity { deliver(service, frame(1f, 2)) }
        await("Right channel should drive right motor") { driver.last(HandController.Right) == 255 }
        assertEquals(0, driver.last(HandController.Left))
        scenario.onActivity { deliver(service, frame(0f, 3, 0.5f)) }
        await("Mono should drive both equally") {
            driver.last(HandController.Left) == 128 && driver.last(HandController.Right) == 128
        }
    }

    @Test fun originalStrengthAutoBothAndDeviceRoutesRemainEffective() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity {
            service = bind(it, driver)
            service.setSettings(true, 50, AudioVibrationService.MODE_AUTO, 0)
            deliver(service, frame(0f))
        }
        await("Auto uses Pico when no external gamepad is connected") {
            driver.last(HandController.Left) == 128 && driver.last(HandController.Right) == 128
        }
        scenario.onActivity {
            service.setSettings(true, 200, AudioVibrationService.MODE_BOTH, 0)
            deliver(service, frame(0f, 2, 0.5f))
        }
        await("Boost applies once") { driver.last(HandController.Left) == 255 }
        scenario.onActivity {
            service.setSettings(true, 100, AudioVibrationService.MODE_GAMEPAD_ONLY, 0)
            deliver(service, frame(0f, 3))
        }
        assertEquals(0, driver.last(HandController.Left))
        assertEquals(0, driver.last(HandController.Right))
    }

    @Test fun picoMusicUsesManualOutputAndKeepsLiveSceneSettings() = withGame { scenario ->
        val driver = RecordingDriver()
        scenario.onActivity { game ->
            val service = bind(game, driver)
            service.setSettings(true, 100, AudioVibrationService.MODE_DEVICE_ONLY, AudioVibrationService.SCENE_MUSIC)
            assertFalse("Android HapticGenerator must not own Pico motors",
                service.wantsSystemAudioCoupledDeviceHaptics())
            assertFalse(service.systemAudioCoupledDeviceActive)
            deliver(service, frame(1f).copy(activeScene = AudioVibrationService.SCENE_MUSIC))
        }
        await("Pico music output") { driver.last(HandController.Right) > 0 }
    }

    @Test fun autoStopsPicoWhenExternalControllerAppearsAndRecoversOnRemoval() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        lateinit var primary: java.lang.reflect.Field
        lateinit var coordinator: Any
        var original = -1
        var prepared = false
        try {
            scenario.onActivity { game ->
                service = bind(game, driver)
                service.setSettings(true, 100, AudioVibrationService.MODE_AUTO, 0)
                coordinator = game.controllerHandler.javaClass.getDeclaredField("hapticsCoordinator")
                    .apply { isAccessible = true }.get(game.controllerHandler)!!
                primary = coordinator.javaClass.getDeclaredField("primaryControllerNumber")
                    .apply { isAccessible = true }
                original = primary.getInt(coordinator)
                prepared = true
                assertFalse(game.controllerHandler.hasRumbleCapableController())
                deliver(service, frame(0f))
            }
            await("Auto initially uses Pico") { driver.last(HandController.Left) > 0 }
            scenario.onActivity { game ->
                // Simulate external capability; no physical motor is claimed by this fixture.
                primary.setInt(coordinator, 0)
                assertTrue(game.controllerHandler.hasRumbleCapableController())
                service.updateAudioPresentationClock(48_000, System.nanoTime(), 48_000)
            }
            assertEquals(0, driver.last(HandController.Left))
            assertEquals(0, driver.last(HandController.Right))
            scenario.onActivity {
                primary.setInt(coordinator, original)
                deliver(service, frame(1f, 2))
            }
            await("External removal restores Pico") { driver.last(HandController.Right) == 255 }
        } finally {
            if (prepared) {
                scenario.onActivity { primary.setInt(coordinator, original) }
            }
        }
    }

    @Test fun disablingRejectsLateFramesAndCanBeEnabledAgain() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity { service = bind(it, driver); deliver(service, frame(0f)) }
        await("Both motors active") { driver.last(HandController.Right) > 0 }
        scenario.onActivity {
            service.setSettings(false, 100, AudioVibrationService.MODE_DEVICE_ONLY, 0)
            deliver(service, frame(0f, 2))
        }
        val count = driver.events.size
        SystemClock.sleep(120)
        assertEquals(count, driver.events.size)
        assertEquals(0, driver.last(HandController.Left))
        scenario.onActivity {
            service.setSettings(true, 100, AudioVibrationService.MODE_DEVICE_ONLY, 0)
            deliver(service, frame(1f, 3))
        }
        await("Reenable works") { driver.last(HandController.Right) == 255 }
    }

    @Test fun pauseAndStreamStopFenceQueuedOutputAndResumeRecovers() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity { service = bind(it, driver); deliver(service, frame(0f)) }
        await("Both motors active") { driver.last(HandController.Right) > 0 }
        scenario.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnPause(it)
            deliver(service, frame(0f, 2))
        }
        val count = driver.events.size
        SystemClock.sleep(120)
        assertEquals(count, driver.events.size)
        assertEquals(0, driver.last(HandController.Right))
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnResume(it) }
        settle()
        scenario.onActivity { bind(it, driver); deliver(service, frame(-1f, 3)) }
        await("Resume works") { driver.last(HandController.Left) == 255 }
        scenario.onActivity { service.stop(); deliver(service, frame(0f, 4)) }
        assertEquals(0, driver.last(HandController.Left))
        SystemClock.sleep(120)
        assertEquals(0, driver.last(HandController.Right))
    }

    @Test fun quietContinuousFrameDoesNotCancelTransientAndStopClearsBoth() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity {
            service = bind(it, driver)
            deliver(service, frame(-1f, flags = HapticFrame.FLAG_TRANSIENT))
            deliver(service, frame(0f, 2, 0f))
        }
        await("Quiet bed must not cancel a pending hit") { driver.events.any { it.level == 255 } }
        await("One-shot expires") { driver.last(HandController.Left) == 0 }
        scenario.onActivity { deliver(service, frame(0f, 3)) }
        await("Continuous output recovers") { driver.last(HandController.Right) > 0 }
        scenario.onActivity { deliver(service, frame(0f, 4, flags = HapticFrame.FLAG_STOP)) }
        assertEquals(0, driver.last(HandController.Left))
        assertEquals(0, driver.last(HandController.Right))
    }

    @Test fun closingGameClearsBothMotorsAndRejectsDelayedCallbacks() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var output: PicoControllerAudioHaptics
        scenario.onActivity { output = picoOutput(it)
            val service = bind(it, driver); deliver(service, frame(0f)) }
        await("Both motors active") { driver.last(HandController.Right) > 0 }
        scenario.moveToState(Lifecycle.State.DESTROYED)
        assertTrue(output.isClosed)
        assertFalse(output.bound)
        assertEquals(0, driver.last(HandController.Left))
        assertEquals(0, driver.last(HandController.Right))
        val count = driver.events.size
        output.setEnabled(true)
        output.submit(frame(0f, 2))
        SystemClock.sleep(120)
        assertEquals(count, driver.events.size)
    }

    @Test fun stoppingCancelsFramesScheduledAgainstFutureAudioClock() = withGame { scenario ->
        val driver = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity {
            service = bind(it, driver)
            service.updateAudioPresentationClock(48_000, System.nanoTime(), 48_000)
            deliver(service, frame(0f, 1_140_000))
            service.stop()
        }
        SystemClock.sleep(200)
        assertTrue("Scheduled motor output must be cancelled", driver.events.none { it.level > 0 })
    }

    @Test fun detachedDriverIsSilencedAndOldQueuedFramesCannotReachReplacement() = withGame { scenario ->
        val old = RecordingDriver()
        val replacement = RecordingDriver()
        lateinit var service: AudioVibrationService
        scenario.onActivity { service = bind(it, old); deliver(service, frame(0f)) }
        await("Initial output") { old.last(HandController.Left) > 0 }
        scenario.onActivity { game ->
            service.updateAudioPresentationClock(48_000, System.nanoTime(), 48_000)
            deliver(service, frame(0f, 1_140_000))
            val output = picoOutput(game)
            output.unbind(old)
            assertFalse(output.bound)
            output.bind(replacement)
        }
        assertEquals(0, old.last(HandController.Left))
        assertEquals(0, old.last(HandController.Right))
        SystemClock.sleep(200)
        assertTrue(replacement.events.isEmpty())
        scenario.onActivity { deliver(service, frame(1f, 1_200_000)) }
        await("Replacement receives fresh output") { replacement.last(HandController.Right) > 0 }
    }

    @Test fun delayedWorkerDropsExpiredTransientAndCoalescesDueBeds() = withGame { scenario ->
        val driver = RecordingDriver()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var service: AudioVibrationService
        scenario.onActivity { game ->
            service = bind(game, driver)
            val handler = picoOutput(game).javaClass.getDeclaredField("handler")
                .apply { isAccessible = true }.get(picoOutput(game)) as android.os.Handler
            handler.post { entered.countDown(); release.await(2, TimeUnit.SECONDS) }
        }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        try {
            scenario.onActivity {
                deliver(service, frame(-1f, flags = HapticFrame.FLAG_TRANSIENT)
                    .copy(producerTimeUs = System.nanoTime() / 1000))
            }
            SystemClock.sleep(60)
        } finally { release.countDown() }
        SystemClock.sleep(80)
        assertTrue("A late one-shot cannot become a fresh pulse", driver.events.none { it.level > 0 })

        val enteredAgain = CountDownLatch(1)
        val releaseAgain = CountDownLatch(1)
        scenario.onActivity { game ->
            val handler = picoOutput(game).javaClass.getDeclaredField("handler")
                .apply { isAccessible = true }.get(picoOutput(game)) as android.os.Handler
            handler.post { enteredAgain.countDown(); releaseAgain.await(2, TimeUnit.SECONDS) }
        }
        assertTrue(enteredAgain.await(1, TimeUnit.SECONDS))
        try {
            scenario.onActivity {
                deliver(service, frame(-1f, 2, 0.2f))
                deliver(service, frame(1f, 3, 0.8f))
            }
        } finally { releaseAgain.countDown() }
        await("Newest due bed wins") { driver.last(HandController.Right) == 204 }
        assertTrue("Discarded bed must not pulse the left motor",
            driver.events.none { it.hand == HandController.Left && it.level > 0 })
    }
}
