package com.limelight

import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.binding.PlatformBinding
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.spatial.SpatialVideoOutput
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Explicit emulator input probe, run separately from the eight regressions.
 * Exercises production Game/VideoComponent with a painted Surface and recorder,
 * without connecting to a host or starting a decoder. Host rays must be supplied
 * during the bounded three-minute observation window.
 */
@RunWith(AndroidJUnit4::class)
class SpaceOsRayProbeTest {
    @Test
    fun controllerAndEyeHandDeliverHoverAndTouch() {
        KeyboardTestScenario.launch().use { scenario ->
            val hovers = AtomicInteger()
            val touches = AtomicInteger()
            val clicks = AtomicInteger()
            val completeClicks = CountDownLatch(2)
            var original: NvConnection? = null
            var game: Game? = null
            val surfaceReady = CountDownLatch(1)
            scenario.onActivity { activity ->
                game = activity
                original = activity.conn
                val recorder = object : NvConnection(activity,
                    ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "probe", "probe",
                    StreamConfiguration.Builder().build(), PlatformBinding.getCryptoProvider(activity),
                    null, activity.currentTargetDisplay, null, false, false, false,
                    resumeIfRunning = false) {
                    override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short,
                        referenceHeight: Short) {
                        Log.i("SpatialRayProbe", "host position=$x,$y ref=${referenceWidth}x$referenceHeight")
                    }
                    override fun sendMouseButtonDown(button: Byte) {
                        Log.i("SpatialRayProbe", "host button down=$button")
                    }
                    override fun sendMouseButtonUp(button: Byte) {
                        clicks.incrementAndGet()
                        completeClicks.countDown()
                        Log.i("SpatialRayProbe", "host button up=$button")
                    }
                }
                Game::class.java.getDeclaredField("conn").apply { isAccessible = true }
                    .set(activity, recorder)
                activity.prefConfig.touchscreenTrackpad = true
                activity.prefConfig.enableEnhancedTouch = false
                activity.prefConfig.enableLocalCursorRendering = true
                activity.touchInputHandler.initTouchContexts(recorder, activity.streamView, activity.prefConfig)
                activity.setInputGrabState(true)
                activity.cursorServiceManager.syncCursorWithStream()
                // A recorder has no remote cursor negotiation; supply the negotiated
                // state only for this probe to exercise the production local overlay.
                CursorServiceManager::class.java.getDeclaredField("localModeActive").apply {
                    isAccessible = true
                }.setBoolean(activity.cursorServiceManager, true)
                activity.streamView.setOnHoverListener { view, event ->
                    hovers.incrementAndGet()
                    Log.i("SpatialRayProbe", "hover action=${event.actionMasked} source=${event.source}" +
                        " tool=${event.getToolType(0)} xy=${event.x},${event.y}")
                    activity.onGenericMotion(view, event)
                }
                activity.streamView.setOnTouchListener { view, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) touches.incrementAndGet()
                    Log.i("SpatialRayProbe", "touch action=${event.actionMasked} source=${event.source}" +
                        " tool=${event.getToolType(0)} xy=${event.x},${event.y}")
                    activity.onTouch(view, event)
                }
                val output = Game::class.java.getDeclaredField("spatialVideoOutput").apply {
                    isAccessible = true
                }.get(activity) as SpatialVideoOutput
                val painter = object : Runnable {
                    override fun run() {
                        val surface = output.surface
                        if (surface?.isValid != true) {
                            if (!activity.isDestroyed) activity.streamView.postDelayed(this, 100)
                            return
                        }
                        val canvas = surface.lockCanvas(null)
                        try {
                            canvas.drawColor(Color.rgb(210, 230, 245))
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.rgb(35, 65, 105); textSize = 42f
                            }
                            canvas.drawText("Spatial input / rounded video surface", 80f, 120f, paint)
                            paint.strokeWidth = 3f
                            for (i in 1..3) {
                                val x = canvas.width * i / 4f
                                val y = canvas.height * i / 4f
                                canvas.drawLine(x, 0f, x, canvas.height.toFloat(), paint)
                                canvas.drawLine(0f, y, canvas.width.toFloat(), y, paint)
                            }
                        } finally { surface.unlockCanvasAndPost(canvas) }
                        surfaceReady.countDown()
                        Log.i("SpatialRayProbe", "READY bounds=${activity.streamView.width}x${activity.streamView.height}")
                    }
                }
                activity.streamView.post(painter)
            }
            try {
                assertTrue("Probe Surface never initialized", surfaceReady.await(20, TimeUnit.SECONDS))
                completeClicks.await(180, TimeUnit.SECONDS)
                assertTrue("No hover reached StreamView", hovers.get() >= 2)
                assertTrue("Two ray touches did not reach StreamView", touches.get() >= 2)
                assertTrue("Ray touches did not produce complete host clicks", clicks.get() >= 2)
                Log.i("SpatialRayProbe", "PASS hovers=${hovers.get()} touches=${touches.get()} clicks=${clicks.get()}")
            } finally {
                scenario.onActivity { activity ->
                    Game::class.java.getDeclaredField("conn").apply { isAccessible = true }
                        .set(activity, original)
                    Log.i("SpatialRayProbe", "END gameAlive=${game?.isDestroyed == false}")
                }
            }
        }
    }
}
