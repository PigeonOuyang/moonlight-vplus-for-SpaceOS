package com.limelight

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.binding.PlatformBinding
import com.limelight.gamemenu.GameMenu
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.input.MouseButtonPacket
import com.pico.spatial.core.platform.SpatialBuild
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SpaceOsInputTest {
    @Test
    fun fingerHoverUpdatesHostPositionWithoutClickingInBothPointerSources() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                withRecorder(game) { recorder ->
                    game.prefConfig.touchscreenTrackpad = true
                    game.prefConfig.absoluteMouseMode = false
                    for (source in listOf(InputDevice.SOURCE_TOUCHSCREEN, InputDevice.SOURCE_MOUSE)) {
                        dispatch(game, MotionEvent.ACTION_HOVER_ENTER, source, 0.25f, 0.3f)
                        dispatch(game, MotionEvent.ACTION_HOVER_MOVE, source, 0.75f, 0.7f)
                        dispatch(game, MotionEvent.ACTION_HOVER_EXIT, source, 0.75f, 0.7f)
                    }
                    val width = game.streamView.width
                    val height = game.streamView.height
                    assertTrue("Stream has no measured input bounds", width > 0 && height > 0)
                    assertEquals(4, recorder.positions.size)
                    for (i in listOf(0, 2)) {
                        assertEquals(listOf(((width - 1) * 0.25f).toInt(),
                            ((height - 1) * 0.3f).toInt(), width, height), recorder.positions[i])
                        assertEquals(listOf(((width - 1) * 0.75f).toInt(),
                            ((height - 1) * 0.7f).toInt(), width, height), recorder.positions[i + 1])
                    }
                    assertTrue("Hover synthesized a mouse button", recorder.buttons.isEmpty())
                }
            }
        }
    }

    @Test
    fun originalStreamViewReceivesTouchAndSendsOneCompleteLeftClick() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            var recorder: RecordingConnection? = null
            var original: NvConnection? = null
            try {
                scenario.onActivity { game ->
                    original = game.conn
                    recorder = RecordingConnection(game)
                    replaceConnection(game, recorder)
                    game.prefConfig.touchscreenTrackpad = false
                    game.prefConfig.enableEnhancedTouch = false
                    game.touchInputHandler.initTouchContexts(checkNotNull(recorder),
                        game.streamView, game.prefConfig)
                    game.setInputGrabState(true)
                    game.streamView.translationX = 80f
                    game.streamView.translationY = 40f
                    game.streamView.scaleX = 1.5f
                    game.streamView.scaleY = 1.5f
                    dispatch(game, MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHSCREEN, 0.4f, 0.6f)
                    dispatch(game, MotionEvent.ACTION_UP, InputDevice.SOURCE_TOUCHSCREEN, 0.4f, 0.6f)
                }
                assertTrue("Touch did not send a complete host click",
                    checkNotNull(recorder).click.await(3, TimeUnit.SECONDS))
                scenario.onActivity { game ->
                    assertEquals(listOf(MouseButtonPacket.BUTTON_LEFT to true,
                        MouseButtonPacket.BUTTON_LEFT to false), recorder?.buttons)
                    assertTrue("Touch did not update host cursor", recorder?.positions?.isNotEmpty() == true)
                    assertEquals("Stream-local touch was translated/scaled a second time",
                        listOf((game.streamView.width * 0.4f).toInt(),
                            (game.streamView.height * 0.6f).toInt(),
                            game.streamView.width, game.streamView.height),
                        recorder?.positions?.first())
                }
            } finally {
                scenario.onActivity { game -> replaceConnection(game, original) }
            }
        }
    }

    @Test
    fun spatialHoverLeavesPenRelativeMouseAndUngrabbbedInputUntouched() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                withRecorder(game) { recorder ->
                    for ((source, tool) in listOf(
                        InputDevice.SOURCE_STYLUS to MotionEvent.TOOL_TYPE_STYLUS,
                        InputDevice.SOURCE_MOUSE_RELATIVE to MotionEvent.TOOL_TYPE_MOUSE,
                        InputDevice.SOURCE_JOYSTICK to MotionEvent.TOOL_TYPE_UNKNOWN,
                    )) {
                        val event = event(game, MotionEvent.ACTION_HOVER_MOVE, source, 0.5f, 0.5f, tool)
                        try {
                            assertFalse(game.touchInputHandler.handleSpatialHover(game.streamView, event))
                        } finally { event.recycle() }
                    }
                    game.setInputGrabState(false)
                    val event = event(game, MotionEvent.ACTION_HOVER_MOVE,
                        InputDevice.SOURCE_TOUCHSCREEN, 0.5f, 0.5f)
                    try {
                        assertFalse(game.touchInputHandler.handleSpatialHover(game.streamView, event))
                    } finally { event.recycle() }
                    assertTrue(recorder.positions.isEmpty())
                    assertTrue(recorder.buttons.isEmpty())
                }
            }
        }
    }

    @Test
    fun spatialButtonOpensOriginalMenuEvenWhenBackMenuIsDisabled() {
        assumeTrue(SpatialBuild.isSpatialPlatform())
        KeyboardTestScenario.launch().use { scenario ->
            scenario.onActivity { game ->
                val mode = game.getCurrentBackKeyMenuMode()
                try {
                    val controls = Game::class.java.getDeclaredField("spatialStreamControls").apply {
                        isAccessible = true
                    }.get(game)!!
                    val root = controls.javaClass.getDeclaredField("root").apply {
                        isAccessible = true
                    }.get(controls) as View
                    val button = checkNotNull(root.findViewById<View>(R.id.spatial_stream_menu))
                    assertTrue(button.isShown)
                    assertTrue(button.isClickable)
                    assertTrue(button.contentDescription.isNotBlank())
                    val menuField = Game::class.java.getDeclaredField("activeGameMenu").apply {
                        isAccessible = true
                    }
                    for (disabledMode in listOf(Game.BackKeyMenuMode.NO_MENU,
                        Game.BackKeyMenuMode.NO_MENU_LOCKED, Game.BackKeyMenuMode.CROWN_MODE)) {
                        game.setcurrentBackKeyMenu(disabledMode)
                        assertTrue(button.performClick())
                        val menu = menuField.get(game) as GameMenu
                        assertTrue("Spatial button did not open the menu in $disabledMode", menu.isShowing())
                        button.performClick()
                        assertFalse("Active menu button must close the original menu", menu.isShowing())
                    }
                } finally {
                    game.setcurrentBackKeyMenu(mode)
                }
            }
            // Dialog posts OnDismissListener after dismiss; verify cleanup after it runs.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { game ->
                val menuField = Game::class.java.getDeclaredField("activeGameMenu").apply {
                    isAccessible = true
                }
                assertNull(menuField.get(game))
                assertFalse(game.isSpatialGameMenuOpen)
            }
        }
    }

    private fun withRecorder(game: Game, test: (RecordingConnection) -> Unit) {
        val original = game.conn
        val recorder = RecordingConnection(game)
        replaceConnection(game, recorder)
        try {
            game.setInputGrabState(true)
            test(recorder)
        } finally { replaceConnection(game, original) }
    }

    private fun replaceConnection(game: Game, connection: NvConnection?) {
        Game::class.java.getDeclaredField("conn").apply { isAccessible = true }.set(game, connection)
    }

    private fun dispatch(game: Game, action: Int, source: Int, x: Float, y: Float) {
        val event = event(game, action, source, x, y)
        try {
            val handled = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP)
                game.streamView.dispatchTouchEvent(event)
            else game.streamView.dispatchGenericMotionEvent(event)
            assertTrue("Original StreamView did not consume action=$action source=$source", handled)
        } finally { event.recycle() }
    }

    private fun event(game: Game, action: Int, source: Int, x: Float, y: Float,
        tool: Int = MotionEvent.TOOL_TYPE_FINGER): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, 1,
            arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool }),
            arrayOf(MotionEvent.PointerCoords().apply {
                this.x = game.streamView.width * x
                this.y = game.streamView.height * y
                pressure = if (action == MotionEvent.ACTION_DOWN) 1f else 0f
            }), 0, 0, 1f, 1f, 0, 0, source, 0)
    }

    private class RecordingConnection(game: Game) : NvConnection(game,
        ComputerDetails.AddressTuple("127.0.0.1", 1), 1, "test", "test",
        StreamConfiguration.Builder().build(), PlatformBinding.getCryptoProvider(game),
        null, game.currentTargetDisplay, null, false, false, false, resumeIfRunning = false) {
        val positions = mutableListOf<List<Int>>()
        val buttons = mutableListOf<Pair<Byte, Boolean>>()
        val click = CountDownLatch(2)
        override fun sendMousePosition(x: Short, y: Short, referenceWidth: Short, referenceHeight: Short) {
            positions.add(listOf(x.toInt(), y.toInt(), referenceWidth.toInt(), referenceHeight.toInt()))
        }
        override fun sendMouseButtonDown(button: Byte) { buttons.add(button to true); click.countDown() }
        override fun sendMouseButtonUp(button: Byte) { buttons.add(button to false); click.countDown() }
    }
}
