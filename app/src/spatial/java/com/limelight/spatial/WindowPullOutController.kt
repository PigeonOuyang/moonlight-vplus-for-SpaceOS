package com.limelight.spatial

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.limelight.LimeLog
import com.limelight.nvstream.NvConnection
import com.limelight.utils.UiHelper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pulls a remote Windows window out of the primary-display stream: press and drag the
 * window's title bar to the edge/outside of the streamed picture; on release outside the
 * picture a new SpaceOS window stream is opened for that single Windows window.
 *
 * Primary stream only: the controller stays inactive when the Activity is itself a window
 * stream (`WindowStreamContract.isWindowStream(activity.intent)`).
 *
 * ### Wiring into Game
 * 1. Create once next to the StreamView (after `conn` exists or with a lambda reading it):
 *
 * ```kotlin
 * windowPullOutController = WindowPullOutController(
 *     activity = this,
 *     streamView = streamView,
 *     videoContentRectProvider = {
 *         // Visible video rectangle in streamView-local pixels (without letterbox).
 *         // Fall back to RectF(0f, 0f, streamView.width.toFloat(), streamView.height.toFloat()).
 *     },
 *     connProvider = { conn },
 *     desktopSizeProvider = { prefConfig.width to prefConfig.height },
 * ).also {
 *     it.onBeforePullOut = {
 *         // Main thread, right before SpaceOS owns the native drag. Release the host mouse
 *         // button / cancel the active touch gesture so Windows does not keep dragging.
 *     }
 *     it.attach()
 * }
 * ```
 *
 * 2. Feed touch events in streamView-local coordinates before forwarding them to the host.
 *    The cleanest hook is the StreamView touch path (`Game.onTouch(view, event)`):
 *
 * ```kotlin
 * if (view === streamView && windowPullOutController?.onTouchEvent(event) == true) {
 *     return true
 * }
 * ```
 *
 *    `onTouchEvent` only observes while the finger is inside the picture (returns false, so
 *    BOTH touch and mouse continue to the host as usual). It returns true only after the
 *    pull-out gesture has been triggered (native drag started) and for the remainder of that
 *    touch sequence; the caller must not forward those events to the host.
 *
 * 3. Call [detach] when the Activity is destroyed or the connection is torn down.
 */
class WindowPullOutController(
    private val activity: Activity,
    private val streamView: View,
    private val videoContentRectProvider: () -> RectF,
    private val connProvider: () -> NvConnection?,
    /** Current streamed desktop resolution (single primary monitor at 0,0). Optional. */
    private val desktopSizeProvider: () -> Pair<Int, Int>? = { null },
) : WindowPullOutHandle {
    /** Invoked on the main thread before the native drag replaces the host touch. Default no-op. */
    override var onBeforePullOut: (() -> Unit)? = null

    /** True after [attach] on a primary stream; false for window streams or after [detach]. */
    val isActive: Boolean get() = attached

    private val density = activity.resources.displayMetrics.density
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshInFlight = AtomicBoolean(false)

    @Volatile
    private var attached = false

    @Volatile
    private var hostWindows: List<HostWindowInfo> = emptyList()

    @Volatile
    private var hostDesktopWidth = 0

    @Volatile
    private var hostDesktopHeight = 0

    @Volatile
    private var lastFetchMillis = 0L

    /** Main-thread dedupe for fallback windows that followed to or were created on the stage. */
    private val autoAdoptAttempts = HashMap<Long, Long>()

    private var pollExecutor: ScheduledExecutorService? = null
    private var iconExecutor: ExecutorService? = null

    private var candidate: HostWindowInfo? = null
    private var trackingPointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downHostX = 0f
    private var downHostY = 0f
    private var grabFractionX = 0.5f
    private var grabFractionY = 0.5f
    private var candidatePreview: Bitmap? = null
    private var candidatePreviewWindowId = 0L
    private var previewGeneration = 0

    /** Current touch sequence started a pull-out and must not reach the host anymore. */
    private var triggered = false

    private var dragSession: DragSession? = null

    /** Starts host window polling. No-op without creating threads for window-stream Activities. */
    override fun attach() {
        if (attached) return
        if (!WindowPullOutLogic.allowsPullOut(WindowStreamContract.isWindowStream(activity.intent))) {
            LimeLog.info("Window pull-out disabled: Activity is a window stream")
            return
        }
        attached = true
        LimeLog.info("Window pull-out attached")
        val scheduler = Executors.newSingleThreadScheduledExecutor(daemonThreadFactory("window-pull-out-poll"))
        pollExecutor = scheduler
        iconExecutor = Executors.newCachedThreadPool(daemonThreadFactory("window-pull-out-icon"))
        try {
            scheduler.scheduleWithFixedDelay(
                { fetchHostWindows() },
                0L,
                POLL_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
        }
    }

    /** Stops polling, cancels an in-flight pull-out and removes every receiver window/callback. */
    override fun detach() {
        val wasAttached = attached
        attached = false
        val session = dragSession
        if (session != null) {
            runCatching { streamView.cancelDragAndDrop() }
            finishDrag(launch = false)
        }
        resetAll()
        pollExecutor?.shutdownNow()
        pollExecutor = null
        iconExecutor?.shutdownNow()
        iconExecutor = null
        mainHandler.removeCallbacksAndMessages(null)
        hostWindows = emptyList()
        hostDesktopWidth = 0
        hostDesktopHeight = 0
        lastFetchMillis = 0L
        autoAdoptAttempts.clear()
        refreshInFlight.set(false)
        clearCandidatePreview()
        if (wasAttached) {
            LimeLog.info("Window pull-out detached")
        }
    }

    /**
     * Observes touch events in streamView-local coordinates.
     *
     * @return false while the gesture is still a normal stream touch (forward it to the host),
     *         true once the pull-out native drag owns the gesture (stop forwarding to the host).
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!attached) return false
        if (dragSession != null) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetAll()
                handleDown(event)
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val consumed = triggered
                resetAll()
                return consumed
            }
            MotionEvent.ACTION_MOVE -> {
                if (triggered) return true
                return handleMove(event)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // Multi-touch is ignored: only the primary pointer tracks a title-bar drag.
                if (triggered) return true
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    val liftedId = event.getPointerId(event.actionIndex)
                    if (liftedId == trackingPointerId) {
                        resetDownState()
                    }
                }
                return false
            }
            else -> return triggered
        }
    }

    private fun handleDown(event: MotionEvent) {
        val content = contentBounds() ?: return
        val x = event.x
        val y = event.y
        if (!content.contains(x, y)) return
        val desktop = desktopSize()
        val host = WindowPullOutLogic.toHost(x, y, content, desktop.first, desktop.second) ?: return
        trackingPointerId = event.getPointerId(0)
        downX = x
        downY = y
        lastX = x
        lastY = y
        downHostX = host.x
        downHostY = host.y
        grabFractionX = 0.5f
        grabFractionY = 0.5f
        val windows = hostWindows
        val hit = WindowPullOutLogic.findTitleBarWindow(windows, host.x, host.y)
        if (hit != null) {
            armCandidate(hit, host.x, host.y)
        }
        val now = SystemClock.uptimeMillis()
        if (hit == null || now - lastFetchMillis > REFRESH_ON_DOWN_MS) {
            // The host list may be cold or stale (e.g. right after moving a window).
            requestRefresh()
        }
        if (hit == null) {
            LimeLog.info(
                "Window pull-out pending window=unknown host=(${host.x.roundToInt()},${host.y.roundToInt()}) " +
                    "content=${content.left.roundToInt()},${content.top.roundToInt()}," +
                    "${content.right.roundToInt()},${content.bottom.roundToInt()} desktop=${desktop.first}x${desktop.second}",
            )
            return
        }
        LimeLog.info(
            "Window pull-out armed window=${hit.id} host=(${host.x.roundToInt()},${host.y.roundToInt()}) " +
                "content=${content.left.roundToInt()},${content.top.roundToInt()}," +
                "${content.right.roundToInt()},${content.bottom.roundToInt()} desktop=${desktop.first}x${desktop.second}",
        )
    }

    private fun armCandidate(window: HostWindowInfo, hostX: Float, hostY: Float) {
        if (candidate?.id == window.id) return
        candidate = window
        grabFractionX = if (window.width > 0) {
            ((hostX - window.x) / window.width.toFloat()).coerceIn(0f, 1f)
        } else {
            0.5f
        }
        grabFractionY = if (window.height > 0) {
            ((hostY - window.y) / window.height.toFloat()).coerceIn(0f, 1f)
        } else {
            0.5f
        }
        requestWindowPreview(window)
    }

    private fun handleMove(event: MotionEvent): Boolean {
        if (trackingPointerId == MotionEvent.INVALID_POINTER_ID) return false
        // Only the primary pointer may drive the drag; ignore any additional fingers.
        val index = event.findPointerIndex(trackingPointerId)
        if (index < 0) return false
        val x = event.getX(index)
        val y = event.getY(index)
        lastX = x
        lastY = y

        var window = candidate
        if (window == null) {
            // A refresh may arrive just after ACTION_DOWN; resolve the original press point then.
            val resolved = WindowPullOutLogic.findTitleBarWindow(hostWindows, downHostX, downHostY)
            if (resolved != null) {
                armCandidate(resolved, downHostX, downHostY)
                window = resolved
            }
        }
        if (window == null) return false

        val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
        val content = contentBounds() ?: return false
        val side = WindowPullOutLogic.shouldBeginPullOut(
            downX, downY, x, y, content, slop,
        ) ?: return false
        LimeLog.info(
            "Window pull-out trigger side=$side window=${window.id} " +
                "point=(${x.roundToInt()},${y.roundToInt()})",
        )
        if (!beginPullOut(window, x, y, side)) {
            resetAll()
            return false
        }
        triggered = true
        return true
    }

    private fun requestWindowPreview(window: HostWindowInfo) {
        clearCandidatePreviewForRequest()
        candidatePreviewWindowId = window.id
        val generation = previewGeneration
        val executor = iconExecutor ?: return
        val connection = connProvider() ?: return
        try {
            executor.execute {
                val bitmap = try {
                    connection.getHostWindowFrame(window.id)?.let { bytes ->
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                } catch (error: Exception) {
                    LimeLog.warning("Window pull-out preview unavailable: ${error.message}")
                    null
                }
                mainHandler.post {
                    if (!attached || generation != previewGeneration) return@post
                    candidatePreview = bitmap
                    val session = dragSession
                    if (session != null && session.window.id == window.id) {
                        session.previewBitmap = bitmap
                        updateActiveDragShadow(session)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun clearCandidatePreviewForRequest() {
        previewGeneration++
        candidatePreview = null
    }

    private fun clearCandidatePreview() {
        previewGeneration++
        candidatePreview = null
        candidatePreviewWindowId = 0L
    }

    private fun beginPullOut(
        window: HostWindowInfo,
        pointerX: Float,
        pointerY: Float,
        side: WindowStreamSide,
    ): Boolean {
        if (dragSession != null) return false
        val decor = activity.window.decorView
        if (activity.isFinishing || activity.isDestroyed ||
            !decor.isAttachedToWindow || decor.windowToken == null
        ) return false
        val baseWidth = if (decor.width > 0) decor.width else streamView.width
        val baseHeight = if (decor.height > 0) decor.height else streamView.height
        if (baseWidth <= 0 || baseHeight <= 0 || streamView.width <= 0 || streamView.height <= 0) return false

        val area = receiverArea(baseWidth, baseHeight)
        val streamLocation = IntArray(2)
        streamView.getLocationInWindow(streamLocation)
        val accent = UiHelper.accentColor(activity)
        val label = displayLabel(window.title)
        val hint = PullOutHintView(activity).apply {
            accentColor = accent
            this.label = label
        }
        val receiver = FrameLayout(activity).apply {
            isClickable = false
            addView(hint, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ))
        }
        receiver.setOnDragListener { _, event -> handleDragEvent(event, fromReceiver = true) }
        streamView.setOnDragListener { _, event -> handleDragEvent(event, fromReceiver = false) }

        val params = WindowManager.LayoutParams(
            area.width.roundToInt().coerceAtLeast(1),
            area.height.roundToInt().coerceAtLeast(1),
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            token = decor.windowToken
            gravity = Gravity.TOP or Gravity.LEFT
            x = area.left.roundToInt()
            y = area.top.roundToInt()
            setTitle("Moonlight window pull-out")
        }
        try {
            NativeSpatialWindows.applyPerformanceCanvas(
                params, params.x, params.y, dp(16f).roundToInt().coerceAtLeast(1),
            )
            activity.windowManager.addView(receiver, params)
        } catch (error: RuntimeException) {
            LimeLog.warning("Window pull-out receiver unavailable: ${error.message}")
            streamView.setOnDragListener(null)
            receiver.setOnDragListener(null)
            return false
        }

        val session = DragSession(
            window = window,
            area = area,
            receiver = receiver,
            hint = hint,
            streamInWindowX = streamLocation[0],
            streamInWindowY = streamLocation[1],
            accentColor = accent,
            grabFractionX = grabFractionX,
            grabFractionY = grabFractionY,
            previewBitmap = candidatePreview?.takeIf { candidatePreviewWindowId == window.id },
        )
        val content = contentBounds()
        session.triggerPlacement = content?.let {
            WindowPullOutLogic.resolveDrop(pointerX, pointerY, it, density)
        } ?: WindowPullOutLogic.Placement(
            side,
            WindowPullOutLogic.MIN_PLACEMENT_GAP_DP.roundToInt(),
        )
        updateHint(session, pointerX, pointerY, content)
        dragSession = session
        if (session.previewBitmap == null) {
            requestWindowPreview(window)
        }
        LimeLog.info(
            "Window pull-out begin window=${window.id} pointer=(${pointerX.roundToInt()},${pointerY.roundToInt()}) " +
                "area=${area.left.roundToInt()},${area.top.roundToInt()}," +
                "${area.right.roundToInt()},${area.bottom.roundToInt()} " +
                "streamAt=${streamLocation[0]},${streamLocation[1]}",
        )

        try {
            onBeforePullOut?.invoke()
        } catch (error: RuntimeException) {
            LimeLog.warning("Window pull-out release callback failed: ${error.message}")
        }

        // Wait until the new receiver window is attached so it can accept drag events.
        receiver.post { startNativeDrag(session, label) }
        return true
    }

    private fun startNativeDrag(session: DragSession, label: String) {
        if (dragSession !== session) return
        if (activity.isFinishing || activity.isDestroyed) {
            finishDrag(launch = false)
            return
        }
        val clip = ClipData.newPlainText(CLIP_LABEL, session.window.id.toString())
        val shadow = buildDragShadow(session, label)
        session.shadow = shadow
        val started = try {
            // The receiver is a separate overlay window: cross-window drop requires GLOBAL.
            streamView.startDragAndDrop(
                clip,
                shadow,
                null,
                View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_SAME_APPLICATION,
            )
        } catch (error: RuntimeException) {
            LimeLog.warning("Window pull-out native drag unavailable: ${error.message}")
            false
        }
        session.dragStarted = started
        LimeLog.info(
            "Window pull-out native drag started=$started window=${session.window.id} " +
                "preview=${session.previewBitmap != null}",
        )
        if (!started) {
            LimeLog.warning("Window pull-out native drag refused for window=${session.window.id}")
            finishDrag(launch = false)
        }
    }

    private fun buildDragShadow(session: DragSession, label: String): View.DragShadowBuilder {
        val bitmap = session.previewBitmap
        return if (bitmap != null && !bitmap.isRecycled) {
            WindowFrameShadow(
                bitmap = bitmap,
                grabFractionX = session.grabFractionX,
                grabFractionY = session.grabFractionY,
                accentColor = session.accentColor,
                density = density,
                cornerRadiusHostPx = session.window.cornerRadius.toFloat().takeIf { it > 0f } ?: 8f,
                windowFrameWidthPx = session.window.width.toFloat().coerceAtLeast(1f),
            )
        } else {
            DragChipShadow(label, session.accentColor, density)
        }
    }

    private fun updateActiveDragShadow(session: DragSession) {
        if (!session.dragStarted || dragSession !== session) return
        val shadow = buildDragShadow(session, displayLabel(session.window.title))
        session.shadow = shadow
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { streamView.updateDragShadow(shadow) }
                .onFailure { LimeLog.warning("Window pull-out shadow update failed: ${it.message}") }
        }
    }

    private fun handleDragEvent(event: DragEvent, fromReceiver: Boolean): Boolean {
        val session = dragSession ?: return false
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                val accepted = accepts(event.clipDescription)
                LimeLog.info(
                    "Window pull-out drag started fromReceiver=$fromReceiver accepted=$accepted " +
                        "label=${event.clipDescription?.label}",
                )
                accepted
            }
            DragEvent.ACTION_DRAG_ENTERED, DragEvent.ACTION_DRAG_EXITED ->
                accepts(event.clipDescription)
            DragEvent.ACTION_DRAG_LOCATION -> {
                if (!accepts(event.clipDescription)) return false
                session.receivedDragLocation = true
                if (!session.locLogged) {
                    session.locLogged = true
                    LimeLog.info(
                        "Window pull-out first location fromReceiver=$fromReceiver " +
                            "x=${event.x.roundToInt()} y=${event.y.roundToInt()}",
                    )
                }
                val content = contentBounds()
                val point = streamPointFromEvent(session, event, fromReceiver)
                session.lastLocationPlacement = content?.let {
                    WindowPullOutLogic.resolveDrop(point.x, point.y, it, density)
                }
                updateHint(session, point.x, point.y, content)
                true
            }
            DragEvent.ACTION_DROP -> {
                if (!accepts(event.clipDescription)) return false
                session.receivedDragLocation = true
                updateHintFromEvent(session, event, fromReceiver)
                val point = streamPointFromEvent(session, event, fromReceiver)
                val content = contentBounds()
                session.placement = content?.let {
                    WindowPullOutLogic.resolveDrop(point.x, point.y, it, density)
                }
                session.dropped = true
                LimeLog.info(
                    "Window pull-out drop fromReceiver=$fromReceiver x=${event.x.roundToInt()} " +
                        "y=${event.y.roundToInt()} point=(${point.x.roundToInt()},${point.y.roundToInt()}) " +
                        "placement=${session.placement}",
                )
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                val fallbackPlacement = if (!session.dropped && !session.receivedDragLocation) {
                    session.triggerPlacement
                } else {
                    null
                }
                val placement = session.placement ?: session.lastLocationPlacement ?: fallbackPlacement
                val launch = placement != null && (
                    session.dropped || session.lastLocationPlacement != null || fallbackPlacement != null
                )
                LimeLog.info(
                    "Window pull-out drag ended dropped=${session.dropped} result=${event.result} " +
                        "placement=${session.placement} last=${session.lastLocationPlacement} launch=$launch",
                )
                finishDrag(launch, placement)
                true
            }
            else -> false
        }
    }

    private fun finishDrag(launch: Boolean, placementOverride: WindowPullOutLogic.Placement? = null) {
        val session = dragSession ?: return
        dragSession = null
        val placement = placementOverride ?: session.placement
        LimeLog.info(
            "Window pull-out finishDrag launch=$launch placement=$placement " +
                "dropped=${session.dropped} last=${session.lastLocationPlacement}",
        )
        session.receiver.setOnDragListener(null)
        streamView.setOnDragListener(null)
        try {
            activity.windowManager.removeViewImmediate(session.receiver)
        } catch (_: IllegalArgumentException) {
            // The host token may already have been removed by system window cleanup.
        }
        session.shadow = null
        session.previewBitmap = null
        session.dragStarted = false
        resetAll()
        clearCandidatePreview()
        if (launch && placement != null) {
            launchStreamWindow(session.window, placement)
        }
    }

    private fun launchStreamWindow(
        window: HostWindowInfo,
        placement: WindowPullOutLogic.Placement?,
        onStarted: ((Boolean) -> Unit)? = null,
    ) {
        LimeLog.info(
            "Window pull-out launching window=${window.id} " +
                (placement?.let { "side=${it.side} distanceDp=${it.distanceDp}" } ?: "auto-stage"),
        )
        val executor = iconExecutor ?: run {
            LimeLog.warning("Window pull-out icon executor unavailable")
            onStarted?.invoke(false)
            return
        }
        val ownerId = runCatching { NativeSpatialWindows.performanceOwnerId(activity) }
            .getOrDefault(-1)
            .takeIf { it > 0 } ?: 0
        val streamPlacement = placement?.let {
            WindowStreamPlacement(
                side = it.side,
                ownerContainerId = ownerId,
                distanceDp = it.distanceDp,
                createdMillis = System.nanoTime() / 1_000_000L,
            )
        }
        val task = Runnable {
            val icon = try {
                connProvider()?.getHostWindowIcon(window.id)
            } catch (error: Exception) {
                LimeLog.warning("Window pull-out icon unavailable: ${error.message}")
                null
            }
            mainHandler.post {
                if (!attached || activity.isFinishing || activity.isDestroyed) {
                    onStarted?.invoke(false)
                    return@post
                }
                try {
                    val started = WindowStreamSlots.start(
                        activity,
                        activity.intent,
                        window,
                        icon,
                        streamPlacement,
                    )
                    LimeLog.info(
                        "Window pull-out window=${window.id} placement=${placement?.side ?: "auto"} " +
                            "owner=$ownerId started=$started",
                    )
                    onStarted?.invoke(started)
                } catch (error: Throwable) {
                    LimeLog.warning("Window pull-out failed to open window stream: ${error.message}")
                    onStarted?.invoke(false)
                }
            }
        }
        try {
            executor.execute(task)
        } catch (_: RejectedExecutionException) {
            onStarted?.invoke(false)
        }
    }

    private fun handleStageWindows(windows: List<HostWindowInfo>) {
        if (!attached || activity.isFinishing || activity.isDestroyed) return
        val onStage = windows.filter {
            it.onStage && it.visible && !it.minimized && it.width > 0 && it.height > 0
        }
        val onStageIds = onStage.mapTo(HashSet()) { it.id }
        autoAdoptAttempts.keys.retainAll(onStageIds)
        val now = System.nanoTime() / 1_000_000L
        for (window in onStage) {
            val lastAttempt = autoAdoptAttempts[window.id]
            if (lastAttempt != null && now - lastAttempt < AUTO_ADOPT_RETRY_MS) continue
            autoAdoptAttempts[window.id] = now
            LimeLog.info("Window pull-out auto-adopting stage window=${window.id}")
            launchStreamWindow(window, placement = null) { started ->
                if (!started) {
                    autoAdoptAttempts.remove(window.id)
                }
            }
        }
    }

    private fun fetchHostWindows() {
        if (!attached) return
        val connection = connProvider() ?: return
        try {
            val snapshot = connection.getHostWindowSnapshot()
            if (attached) {
                hostWindows = snapshot.windows
                if (snapshot.desktopWidth > 0 && snapshot.desktopHeight > 0) {
                    hostDesktopWidth = snapshot.desktopWidth
                    hostDesktopHeight = snapshot.desktopHeight
                }
                lastFetchMillis = SystemClock.uptimeMillis()
                mainHandler.post {
                    if (attached) {
                        handleStageWindows(snapshot.windows)
                    }
                }
            }
        } catch (error: Exception) {
            // Keep the previous cache: a transient host/network failure must not break touch.
            LimeLog.warning("Window pull-out host window poll failed: ${error.message}")
        }
    }

    private fun requestRefresh() {
        val executor = pollExecutor ?: return
        if (!attached || !refreshInFlight.compareAndSet(false, true)) return
        try {
            executor.execute {
                try {
                    fetchHostWindows()
                } finally {
                    refreshInFlight.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            refreshInFlight.set(false)
        }
    }

    private fun accepts(description: ClipDescription?): Boolean =
        description?.label?.toString() == CLIP_LABEL

    private fun streamPointFromEvent(
        session: DragSession,
        event: DragEvent,
        fromReceiver: Boolean,
    ): WindowPullOutLogic.Point {
        // DragEvent coordinates are local to the receiving View. Convert the receiver
        // overlay window point back to streamView coordinates.
        return if (fromReceiver) {
            WindowPullOutLogic.Point(
                event.x + session.area.left - session.streamInWindowX,
                event.y + session.area.top - session.streamInWindowY,
            )
        } else {
            WindowPullOutLogic.Point(event.x, event.y)
        }
    }

    private fun updateHintFromEvent(session: DragSession, event: DragEvent, fromReceiver: Boolean) {
        val point = streamPointFromEvent(session, event, fromReceiver)
        updateHint(session, point.x, point.y, contentBounds())
    }

    private fun updateHint(
        session: DragSession,
        streamX: Float,
        streamY: Float,
        content: WindowPullOutLogic.Bounds?,
    ) {
        val hint = session.hint
        val offsetX = session.streamInWindowX - session.area.left
        val offsetY = session.streamInWindowY - session.area.top
        hint.pointerX = streamX + offsetX
        hint.pointerY = streamY + offsetY
        if (content != null) {
            hint.setContent(
                content.left + offsetX,
                content.top + offsetY,
                content.right + offsetX,
                content.bottom + offsetY,
            )
            hint.side = WindowPullOutLogic.resolveDrop(streamX, streamY, content, density)?.side
        }
        hint.invalidate()
    }

    private fun contentBounds(): WindowPullOutLogic.Bounds? {
        val rect = try {
            videoContentRectProvider()
        } catch (_: RuntimeException) {
            null
        }
        var left: Float
        var top: Float
        var right: Float
        var bottom: Float
        if (rect != null && rect.width() > 0f && rect.height() > 0f) {
            left = rect.left
            top = rect.top
            right = rect.right
            bottom = rect.bottom
        } else {
            // Fall back to the StreamView bounds when the caller cannot provide letterbox data.
            if (streamView.width <= 0 || streamView.height <= 0) return null
            left = 0f
            top = 0f
            right = streamView.width.toFloat()
            bottom = streamView.height.toFloat()
        }
        // The encoder may aspect-fit the host desktop inside the stream frame. Trim the
        // resulting pillarbox/letterbox so touch->host mapping and drop side use the real picture.
        val desktopW = hostDesktopWidth
        val desktopH = hostDesktopHeight
        val width = right - left
        val height = bottom - top
        if (desktopW > 0 && desktopH > 0 && width > 0f && height > 0f) {
            val desktopAspect = desktopW.toFloat() / desktopH.toFloat()
            val viewAspect = width / height
            if (viewAspect > desktopAspect) {
                val trimmedWidth = height * desktopAspect
                val inset = (width - trimmedWidth) / 2f
                left += inset
                right -= inset
            } else if (viewAspect < desktopAspect) {
                val trimmedHeight = width / desktopAspect
                val inset = (height - trimmedHeight) / 2f
                top += inset
                bottom -= inset
            }
        }
        return WindowPullOutLogic.Bounds(left, top, right, bottom)
    }

    private fun desktopSize(): Pair<Int, Int> {
        val hostW = hostDesktopWidth
        val hostH = hostDesktopHeight
        if (hostW > 0 && hostH > 0) return hostW to hostH
        val provided = runCatching { desktopSizeProvider() }.getOrNull()
        if (provided != null && provided.first > 0 && provided.second > 0) return provided
        val content = contentBounds()
        if (content != null) {
            val width = content.width.roundToInt()
            val height = content.height.roundToInt()
            if (width > 0 && height > 0) return width to height
        }
        return streamView.width to streamView.height
    }

    private fun receiverArea(width: Int, height: Int): WindowPullOutLogic.Bounds {
        val minMargin = dp(MIN_RECEIVER_MARGIN_DP).roundToInt()
        val marginX = maxOf(width / 4, minMargin)
        val marginY = maxOf(height / 4, minMargin)
        return WindowPullOutLogic.Bounds(
            -marginX.toFloat(),
            -marginY.toFloat(),
            (width + marginX).toFloat(),
            (height + marginY).toFloat(),
        )
    }

    private fun dp(value: Float): Float = value * density

    private fun displayLabel(title: String): String {
        val trimmed = title.trim().ifEmpty { "Windows 窗口" }
        return if (trimmed.length > 24) trimmed.take(23) + "…" else trimmed
    }

    private fun resetDownState() {
        candidate = null
        trackingPointerId = MotionEvent.INVALID_POINTER_ID
        downX = 0f
        downY = 0f
        lastX = 0f
        lastY = 0f
        downHostX = 0f
        downHostY = 0f
    }

    private fun resetAll() {
        resetDownState()
        triggered = false
        clearCandidatePreview()
    }

    private fun daemonThreadFactory(name: String): ThreadFactory = ThreadFactory { runnable ->
        Thread(runnable, name).apply { isDaemon = true }
    }

    private class DragSession(
        val window: HostWindowInfo,
        val area: WindowPullOutLogic.Bounds,
        val receiver: FrameLayout,
        val hint: PullOutHintView,
        val streamInWindowX: Int,
        val streamInWindowY: Int,
        val accentColor: Int,
        val grabFractionX: Float,
        val grabFractionY: Float,
        var previewBitmap: Bitmap?,
    ) {
        var dropped = false
        var placement: WindowPullOutLogic.Placement? = null
        var lastLocationPlacement: WindowPullOutLogic.Placement? = null
        var locLogged = false
        var dragStarted = false
        var receivedDragLocation = false
        var triggerPlacement: WindowPullOutLogic.Placement? = null
        var shadow: View.DragShadowBuilder? = null
    }

    /** Native drag shadow showing the window's last frame preview. */
    private class WindowFrameShadow(
        private val bitmap: Bitmap,
        private val grabFractionX: Float,
        private val grabFractionY: Float,
        private val accentColor: Int,
        private val density: Float,
        private val cornerRadiusHostPx: Float,
        private val windowFrameWidthPx: Float,
    ) : View.DragShadowBuilder() {
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        private fun shadowSize(): Point {
            val aspect = bitmap.width.toFloat() / bitmap.height.toFloat().coerceAtLeast(1f)
            val maxWidth = MAX_SHADOW_WIDTH_DP * density
            val maxHeight = MAX_SHADOW_HEIGHT_DP * density
            var width = maxWidth
            var height = width / aspect
            if (height > maxHeight) {
                height = maxHeight
                width = height * aspect
            }
            return Point(
                ceil(width).toInt().coerceAtLeast(1),
                ceil(height).toInt().coerceAtLeast(1),
            )
        }

        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            val size = shadowSize()
            outShadowSize.set(size.x, size.y)
            outShadowTouchPoint.set(
                (grabFractionX.coerceIn(0f, 1f) * size.x).roundToInt().coerceIn(0, size.x),
                (grabFractionY.coerceIn(0f, 1f) * size.y).roundToInt().coerceIn(0, size.y),
            )
        }

        override fun onDrawShadow(canvas: Canvas) {
            val width = canvas.width.toFloat()
            val height = canvas.height.toFloat()
            if (width <= 0f || height <= 0f) return
            // Match the DWM rounded-corner radius proportionally to the host window size.
            val maxRadius = minOf(width, height) / 2f
            val radius = (cornerRadiusHostPx * width / windowFrameWidthPx.coerceAtLeast(1f))
                .coerceIn(0f, maxRadius)
            val rect = RectF(0f, 0f, width, height)
            val clip = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(bitmap, null, rect, bitmapPaint)
            canvas.restore()
            borderPaint.color = accentColor
            borderPaint.alpha = 255
            borderPaint.strokeWidth = 1f * density
            val inset = borderPaint.strokeWidth / 2f
            val borderRect = RectF(inset, inset, width - inset, height - inset)
            val borderRadius = (radius - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(borderRect, borderRadius, borderRadius, borderPaint)
        }

        private companion object {
            const val MAX_SHADOW_WIDTH_DP = 260f
            const val MAX_SHADOW_HEIGHT_DP = 190f
        }
    }

    /** Fallback drag chip drawn when the host preview has not arrived yet. */
    private class DragChipShadow(
        private val label: String,
        private val accentColor: Int,
        private val density: Float,
    ) : View.DragShadowBuilder() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val horizontalPadding = 16f * density
        private val verticalPadding = 10f * density

        override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
            paint.textSize = 14f * density
            val width = paint.measureText(label) + horizontalPadding * 2
            val height = paint.textSize * 1.35f + verticalPadding * 2
            outShadowSize.set(
                ceil(width).toInt().coerceAtLeast(1),
                ceil(height).toInt().coerceAtLeast(1),
            )
            outShadowTouchPoint.set(outShadowSize.x / 2, outShadowSize.y / 2)
        }

        override fun onDrawShadow(canvas: Canvas) {
            paint.textSize = 14f * density
            val radius = canvas.height / 2f
            paint.style = Paint.Style.FILL
            paint.color = accentColor
            paint.alpha = 235
            canvas.drawRoundRect(
                0f, 0f, canvas.width.toFloat(), canvas.height.toFloat(),
                radius, radius, paint,
            )
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.CENTER
            val metrics = paint.fontMetrics
            val baseline = canvas.height / 2f - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(label, canvas.width / 2f, baseline, paint)
        }
    }

    /** Simple edge outline + hint chip inside the temporary receiver window. */
    private class PullOutHintView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val content = RectF()
        private var hasContent = false

        var accentColor: Int = Color.WHITE
        var label: String = ""
        var pointerX: Float = 0f
        var pointerY: Float = 0f
        var side: WindowStreamSide? = null

        fun setContent(left: Float, top: Float, right: Float, bottom: Float) {
            content.set(left, top, right, bottom)
            hasContent = right > left && bottom > top
        }

        override fun onDraw(canvas: Canvas) {
            val radius = 12f * density
            if (hasContent) {
                stroke.color = Color.argb(
                    160, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor),
                )
                stroke.strokeWidth = 2f * density
                canvas.drawRoundRect(content, radius, radius, stroke)
                val activeSide = side
                if (activeSide != null) {
                    stroke.color = accentColor
                    stroke.strokeWidth = 5f * density
                    val inset = 8f * density
                    when (activeSide) {
                        WindowStreamSide.TOP -> canvas.drawLine(
                            content.left + inset, content.top, content.right - inset, content.top, stroke,
                        )
                        WindowStreamSide.BOTTOM -> canvas.drawLine(
                            content.left + inset, content.bottom, content.right - inset, content.bottom, stroke,
                        )
                        WindowStreamSide.LEFT -> canvas.drawLine(
                            content.left, content.top + inset, content.left, content.bottom - inset, stroke,
                        )
                        WindowStreamSide.RIGHT -> canvas.drawLine(
                            content.right, content.top + inset, content.right, content.bottom - inset, stroke,
                        )
                    }
                }
            }
            val text = if (side != null) {
                "松手在新窗口打开：$label"
            } else {
                "拖到画面外松手拆出窗口：$label"
            }
            textPaint.textSize = 14f * density
            val padH = 14f * density
            val padV = 9f * density
            val chipWidth = textPaint.measureText(text) + padH * 2
            val chipHeight = textPaint.textSize + padV * 2
            val margin = 8f * density
            var left = pointerX + 18f * density
            if (left + chipWidth > width - margin) left = pointerX - 18f * density - chipWidth
            left = left.coerceIn(margin, (width - margin - chipWidth).coerceAtLeast(margin))
            var top = pointerY - chipHeight - 18f * density
            if (top < margin) top = pointerY + 18f * density
            top = top.coerceIn(margin, (height - margin - chipHeight).coerceAtLeast(margin))
            fill.color = accentColor
            fill.alpha = 235
            canvas.drawRoundRect(
                left, top, left + chipWidth, top + chipHeight,
                chipHeight / 2f, chipHeight / 2f, fill,
            )
            textPaint.color = Color.WHITE
            val metrics = textPaint.fontMetrics
            val baseline = top + chipHeight / 2f - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(text, left + chipWidth / 2f, baseline, textPaint)
        }
    }

    private companion object {
        const val CLIP_LABEL = "moonlight-window"
        const val POLL_INTERVAL_MS = 250L
        const val CACHE_STALE_MS = 800L
        const val REFRESH_ON_DOWN_MS = 150L
        const val AUTO_ADOPT_RETRY_MS = 8_000L
        const val MIN_RECEIVER_MARGIN_DP = 96f
    }
}
