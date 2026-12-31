package com.limelight.spatial

import android.app.Activity
import android.graphics.Color
import android.graphics.PixelFormat
import android.util.Log
import android.view.Surface
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import com.limelight.Game
import com.limelight.R
import com.limelight.ui.StreamView
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.DepthAlignment
import com.pico.spatial.ui.foundation.layout.alignDepth
import com.pico.spatial.ui.foundation.layout.requiredDepth
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Displays video at precisely the original StreamView bounds. StreamView still
 * handles keyboard, touch, pointer capture and the existing aspect-ratio policy.
 * Window changes rebind the viewport and mesh, never the decoder's Surface.
 */
internal class SpaceOsVideoOutput(
    private val activity: Activity,
    private val streamView: StreamView,
    videoWidth: Int,
    videoHeight: Int,
    private val onReady: () -> Unit,
    private val onError: (Throwable) -> Unit,
    onOpenMenu: (() -> Unit)? = null,
) : SpatialVideoOutput {
    override var surface: Surface? = null
        private set
    private var closed = false
    private var texture: SurfaceRenderTexture? = null
    private var entity: Entity? = null
    private val windowScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowResize: SpaceOsWindowResize? = null
    private var windowConfigurationJob: Job? = null
    private var currentVideoWidth = videoWidth
    private var currentVideoHeight = videoHeight
    private val isWindowStream: Boolean =
        activity is Game && WindowStreamContract.isWindowStream(activity.intent)
    private var windowStreamInitialResizeDone = false
    private var windowStreamUserResized = false
    private var windowStreamLastDecorWidth = 0
    private var windowStreamLastDecorHeight = 0
    private var windowStreamProgrammaticResize = false
    private var windowStreamProgrammaticResizeToken: Any? = null
    private var windowStreamResizeReportingEnabled = false
    private var windowStreamPendingResizeJob: Job? = null
    private val windowLayoutReady = mutableStateOf(activity !is Game)
    private val parent = streamView.parent as FrameLayout
    private var videoView = ComposeView(activity)
    private val viewportLayout by lazy { SpaceOsViewportLayout() }
    private val menuButton = onOpenMenu?.takeIf { activity !is Game }?.let { openMenu ->
        ImageButton(activity).apply {
            id = R.id.spatial_stream_menu
            contentDescription = activity.getString(R.string.spatial_open_stream_menu)
            setImageResource(R.drawable.ic_menu_stylish)
            setBackgroundResource(R.drawable.menu_button_background_stylish)
            val density = resources.displayMetrics.density
            val inset = (12 * density).toInt()
            setPadding(inset, inset, inset, inset)
            isFocusable = true
            setOnClickListener { if (!closed) openMenu() }
        }
    }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        syncBounds()
        maybeScheduleWindowStreamResize()
    }
    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        syncBounds()
        // PanZoomHandler transforms the original input view without relayout.
        // Follow those transforms on Android UI updates, not on decoded frames.
        videoView.pivotX = streamView.pivotX
        videoView.pivotY = streamView.pivotY
        videoView.scaleX = streamView.scaleX
        videoView.scaleY = streamView.scaleY
        // SpaceView derives its native clipping from the layout frame. A
        // translation that compensates for an old left/top does not repair it.
        if (videoView.width == streamView.width && videoView.height == streamView.height &&
            (videoView.left != streamView.left || videoView.top != streamView.top)) {
            videoView.layout(streamView.left, streamView.top, streamView.right, streamView.bottom)
        }
        videoView.translationX = streamView.translationX
        videoView.translationY = streamView.translationY
        videoView.alpha = streamView.alpha
        videoView.visibility = streamView.visibility
        if (!closed && surface != null && windowLayoutReady.value) {
            viewportLayout.refresh(videoView)
        }
        true
    }

    init {
        // Keep the original input view, with a transparent Android surface over
        // the SpatialView instead of a second decoder/compositor path.
        streamView.setZOrderOnTop(true)
        streamView.holder.setFormat(PixelFormat.TRANSPARENT)
        attachVideoContent(videoView)
        parent.addView(videoView, parent.indexOfChild(streamView),
            FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        menuButton?.let { button ->
            val density = activity.resources.displayMetrics.density
            val size = (48 * density).toInt()
            val margin = (12 * density).toInt()
            parent.addView(button, FrameLayout.LayoutParams(
                size, size, Gravity.TOP or Gravity.END,
            ).apply { topMargin = margin; marginEnd = margin })
        }
        streamView.addOnLayoutChangeListener(layoutListener)
        streamView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        streamView.post {
            if (!closed) {
                syncBounds()
                // Window streams wait for the host's raw capture size before sizing
                // the SpaceOS window, avoiding a distorted 2560x1600 placeholder.
                if (activity is Game && !isWindowStream) {
                    configureStreamWindow(currentVideoWidth, currentVideoHeight)
                }
            }
        }
    }

    private fun attachVideoContent(view: ComposeView) {
        view.setBackgroundColor(Color.TRANSPARENT)
        view.isClickable = false
        view.isFocusable = false
        // Connection.stop() runs off the UI thread. Keep the texture alive until
        // it completes; Game then calls close() explicitly on the UI thread.
        view.setViewCompositionStrategy(object : ViewCompositionStrategy {
            override fun installFor(view: AbstractComposeView): () -> Unit = {}
        })
        view.setContent {
            val density = LocalDensity.current
            BoxWithConstraints(
                Modifier.fillMaxSize().alignDepth(DepthAlignment.DepthBack),
            ) {
                val widthPixels = with(density) { maxWidth.toPx() }
                val heightPixels = with(density) { maxHeight.toPx() }
                // SpaceOS windows use a fixed 32dp corner radius. Convert through
                // the same coordinate space as the video, including after resize.
                val cornerPixels = with(density) { 32.dp.toPx() }
                // Wait for StreamView's measured bounds before creating the mesh.
                // A placeholder-sized SpatialView has an empty native bounding box.
                if (widthPixels <= 0f || heightPixels <= 0f ||
                    !windowLayoutReady.value) return@BoxWithConstraints
                val meshSize = remember { floatArrayOf(0f, 0f) }
                SpatialView(
                    // SpatialView otherwise inherits the window's depth and
                    // puts the plane half that depth in front of the 2D UI.
                    // requiredDepth also overrides a nonzero minimum depth
                    // imposed by the ordinary Android ComposeView container.
                    modifier = Modifier.fillMaxSize()
                        .requiredDepth(0.dp)
                        .alignDepth(DepthAlignment.DepthBack),
                    initial = { content, _ ->
                        if (!closed) {
                            try {
                                val size = sizeInMeters(content, widthPixels, heightPixels)
                                val widthMeters = abs(size.x).coerceAtLeast(0.0001f)
                                val heightMeters = abs(size.y).coerceAtLeast(0.0001f)
                                // A new native viewport is needed after the
                                // window changes ratio. Keep the entity and its
                                // decoder texture alive across that rebinding.
                                val firstSurface = surface == null
                                val videoEntity = entity ?: Entity()
                                entity = videoEntity
                                // Place the video just behind coplanar Android UI.
                                // This changes draw order, not geometry or scale.
                                videoEntity.components[SortAsUIElementComponent::class.java] =
                                    SortAsUIElementComponent(-0.001f)
                                val mesh = MeshResource.createVideoPanel(
                                    widthMeters, heightMeters,
                                    cornerRadiusInMeters(content, cornerPixels, widthMeters, heightMeters),
                                )
                                val existingVideo = videoEntity.components[VideoComponent::class.java]
                                if (existingVideo != null) {
                                    existingVideo.setMesh(mesh)
                                    content.addEntity(videoEntity)
                                    meshSize[0] = widthMeters
                                    meshSize[1] = heightMeters
                                    Log.i("SpaceOsVideoOutput",
                                        "Video viewport rebound ${widthPixels}x${heightPixels}px; surface=$surface")
                                    return@SpatialView
                                }
                                val material = VideoMaterial(
                                    BlendingMode.OPAQUE,
                                    VideoDimensionMode.MONO,
                                    MaterialCullingMode.BACK,
                                )
                                videoEntity.components[VideoComponent::class.java] =
                                    VideoComponent(mesh, material)
                                val renderTexture = SurfaceRenderTexture(
                                    currentVideoWidth, currentVideoHeight, maxBufferCount = 3,
                                )
                                texture = renderTexture
                                renderTexture.toGlobal()
                                check(renderTexture.valid) { "Invalid SpaceOS video texture" }
                                material.bindSurfaceRenderTexture(renderTexture)
                                val output = checkNotNull(renderTexture.acquireSurface()) {
                                    "SpaceOS did not provide a video Surface"
                                }
                                check(output.isValid) { "Invalid SpaceOS video Surface" }
                                content.addEntity(videoEntity)
                                meshSize[0] = widthMeters
                                meshSize[1] = heightMeters
                                surface = output
                                Log.i("SpaceOsVideoOutput",
                                    "Video plane ${widthPixels}x${heightPixels}px = " +
                                        "${widthMeters}x${heightMeters}m; depth=0dp, " +
                                        "alignment=back, surface=$output")
                                streamView.post {
                                    if (!closed && firstSurface) onReady()
                                }
                            } catch (error: Exception) {
                                Log.e("SpaceOsVideoOutput",
                                    "Video initialization failed at ${widthPixels}x${heightPixels}px",
                                    error)
                                streamView.post { if (!closed) onError(error) }
                            }
                        }
                    },
                    update = { content, _ ->
                        if (!closed && entity != null) {
                            val size = sizeInMeters(content, widthPixels, heightPixels)
                            val widthMeters = abs(size.x)
                            val heightMeters = abs(size.y)
                            if (widthMeters > 0f && heightMeters > 0f &&
                                (abs(meshSize[0] - widthMeters) > 0.00001f ||
                                 abs(meshSize[1] - heightMeters) > 0.00001f)) {
                                entity?.components?.get(VideoComponent::class.java)?.let { video ->
                                    video.setMesh(MeshResource.createVideoPanel(
                                        widthMeters, heightMeters,
                                        cornerRadiusInMeters(content, cornerPixels, widthMeters, heightMeters),
                                    ))
                                    meshSize[0] = widthMeters
                                    meshSize[1] = heightMeters
                                    Log.d("SpaceOsVideoOutput",
                                        "Video resize ${widthPixels}x${heightPixels}px = " +
                                            "${widthMeters}x${heightMeters}m; surface=$surface")
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    private fun rebindVideoViewport() {
        val previousView = videoView
        previousView.disposeComposition()
        parent.removeView(previousView)
        // AndroidComposeView also owns a RenderNode clip. Recreating only the
        // nested SpatialView retains that clip after a wide window shrinks.
        // Bind a fresh owner after the final StreamView layout has arrived.
        videoView = ComposeView(activity).also { view ->
            attachVideoContent(view)
            parent.addView(view, parent.indexOfChild(streamView),
                FrameLayout.LayoutParams(streamView.width, streamView.height,
                    Gravity.TOP or Gravity.LEFT).apply {
                    leftMargin = streamView.left
                    topMargin = streamView.top
                })
        }
    }

    private fun sizeInMeters(
        content: SpatialViewContent,
        widthPixels: Float,
        heightPixels: Float,
    ): Vector3 =
        // Android ComposeView has no Spatial composition locals. Convert into
        // this SpatialView's own entity space with the public SDK API instead.
        content.convertSize(
            Vector3(widthPixels, heightPixels, 0f),
            ViewCoordinateSpace.Local,
            content.localSpatialCoordinateSpace,
        )

    private fun cornerRadiusInMeters(
        content: SpatialViewContent,
        radiusPixels: Float,
        widthMeters: Float,
        heightMeters: Float,
    ): Float {
        val radius = sizeInMeters(content, radiusPixels, radiusPixels)
        return minOf(abs(radius.x), abs(radius.y), widthMeters / 2f, heightMeters / 2f)
    }

    private fun syncBounds() {
        if (closed || streamView.width <= 0 || streamView.height <= 0) return
        val params = videoView.layoutParams as FrameLayout.LayoutParams
        if (params.width == streamView.width && params.height == streamView.height &&
            params.leftMargin == streamView.left && params.topMargin == streamView.top) return
        params.width = streamView.width
        params.height = streamView.height
        params.leftMargin = streamView.left
        params.topMargin = streamView.top
        videoView.layoutParams = params
    }

    override fun updateVideoSize(width: Int, height: Int): Boolean {
        if (closed || width <= 0 || height <= 0) return false
        if (currentVideoWidth == width && currentVideoHeight == height &&
            !(isWindowStream && !windowLayoutReady.value)) return false
        currentVideoWidth = width
        currentVideoHeight = height
        if (activity is Game) {
            configureStreamWindow(width, height)
        }
        return true
    }

    private fun configureStreamWindow(width: Int, height: Int) {
        windowConfigurationJob?.cancel()
        windowLayoutReady.value = false
        videoView.disposeComposition()
        windowConfigurationJob = windowScope.launch {
            try {
                // A previous stream may have locked a different ratio. Unlock
                // it before requesting the new dimensions, then lock the new
                // ratio only after the corresponding layout has arrived.
                val resize = windowResize ?: SpaceOsWindowResize(activity).also {
                    windowResize = it
                }
                if (!resize.enableNonUniform()) {
                    Log.w("SpaceOsVideoOutput", "Stream window ratio unlock failed")
                    if (!isWindowStream) return@launch
                }
                val decor = activity.window.decorView
                if (isWindowStream) {
                    configureWindowStreamSize(decor, width, height)
                } else {
                    val resized = SpatialContainerUtils.resizeCurrentWindowContainer(
                        activity, width, height,
                    )
                    Log.i("SpaceOsVideoOutput",
                        "Stream window size ${width}x${height}px accepted=$resized")
                    if (!resized) {
                        resize.enableUniform()
                        return@launch
                    }
                    if (!awaitDecorSize(decor, width, height)) {
                        Log.w("SpaceOsVideoOutput",
                            "Stream window layout timed out: ${decor.width}x${decor.height}px")
                        resize.enableUniform()
                        return@launch
                    }
                    val enabled = resize.enableUniform()
                    Log.i("SpaceOsVideoOutput",
                        "Stream window uniform resize enabled=$enabled: " +
                            "${decor.width}x${decor.height}px")
                }
                // Decor can arrive one pass before StreamView and ComposeView.
                // Do not create the native culling node in that intermediate
                // layout: it would inherit the previous window's offset.
                val viewportReady = awaitViewportLayout(decor)
                if (viewportReady) {
                    windowLayoutReady.value = true
                    rebindVideoViewport()
                } else {
                    Log.e("SpaceOsVideoOutput", "Video viewport layout timed out")
                    if (isWindowStream) {
                        // A freely resized window can letterbox StreamView inside
                        // a different container aspect; never leave video blank.
                        windowLayoutReady.value = true
                        rebindVideoViewport()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("SpaceOsVideoOutput", "Stream window configuration failed", error)
            }
        }
    }

    /**
     * Window streams stay freely resizable in both axes. Follow the host window
     * dimensions only while the user has not resized the SpaceOS window; user
     * resizes are forwarded to the host so the Windows window matches 1:1.
     */
    private suspend fun configureWindowStreamSize(decor: View, width: Int, height: Int) {
        // Always follow the host's raw window capture size. This keeps the SpaceOS
        // window exactly 1:1 with the Windows window and snaps it back to the host's
        // achievable size when Windows clamps an oversized request.
        val resizeToken = Any()
        windowStreamProgrammaticResizeToken = resizeToken
        windowStreamProgrammaticResize = true
        try {
            val resized = runCatching {
                SpatialContainerUtils.resizeCurrentWindowContainer(activity, width, height)
            }.getOrDefault(false)
            Log.i("SpaceOsVideoOutput",
                "Window stream size ${width}x${height}px accepted=$resized")
            if (resized) {
                withTimeoutOrNull(2_000) {
                    if (decor.width != width || decor.height != height) {
                        suspendCancellableCoroutine<Unit> { continuation ->
                            val listener = object : View.OnLayoutChangeListener {
                                override fun onLayoutChange(
                                    view: View, left: Int, top: Int, right: Int, bottom: Int,
                                    oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                                ) {
                                    if (decor.width == width && decor.height == height &&
                                        continuation.isActive
                                    ) {
                                        decor.removeOnLayoutChangeListener(this)
                                        continuation.resume(Unit)
                                    }
                                }
                            }
                            decor.addOnLayoutChangeListener(listener)
                            continuation.invokeOnCancellation {
                                decor.removeOnLayoutChangeListener(listener)
                            }
                        }
                    }
                    true
                }
            }
        } finally {
            if (windowStreamProgrammaticResizeToken === resizeToken) {
                windowStreamProgrammaticResize = false
                windowStreamProgrammaticResizeToken = null
            }
        }
        windowStreamInitialResizeDone = true
        windowStreamLastDecorWidth = decor.width
        windowStreamLastDecorHeight = decor.height
        if (!windowStreamResizeReportingEnabled) {
            // Let the initial programmatic layout settle before treating later
            // decor size changes as user resize gestures.
            windowScope.launch {
                delay(500)
                if (!closed) {
                    val d = activity.window.decorView
                    if (d.width > 0 && d.height > 0) {
                        windowStreamLastDecorWidth = d.width
                        windowStreamLastDecorHeight = d.height
                    }
                    windowStreamResizeReportingEnabled = true
                }
            }
        }
        // Never call resize.enableUniform() for a window stream: the SpaceOS
        // container remains non-uniform and the video plane follows its bounds.
    }

    private fun maybeScheduleWindowStreamResize() {
        if (!isWindowStream || closed || !windowStreamResizeReportingEnabled ||
            !windowStreamInitialResizeDone || windowStreamProgrammaticResize) return
        val decor = activity.window.decorView
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) return
        if (width == windowStreamLastDecorWidth && height == windowStreamLastDecorHeight) return
        windowStreamUserResized = true
        windowStreamLastDecorWidth = width
        windowStreamLastDecorHeight = height
        windowStreamPendingResizeJob?.cancel()
        windowStreamPendingResizeJob = windowScope.launch {
            delay(350)
            if (closed || windowStreamProgrammaticResize) return@launch
            val current = activity.window.decorView
            val targetWidth = current.width
            val targetHeight = current.height
            if (targetWidth > 0 && targetHeight > 0) {
                Log.i("SpaceOsVideoOutput",
                    "Window stream user resize -> request host ${targetWidth}x${targetHeight}")
                (activity as? Game)?.requestHostWindowResize(targetWidth, targetHeight)
            }
            // If the host clamps (Windows max track size) or does not send a new
            // resolution, snap the SpaceOS window back to the last host size so no
            // transparent letterbox band remains.
            delay(1_200)
            if (closed || windowStreamProgrammaticResize) return@launch
            val d = activity.window.decorView
            if (d.width > 0 && d.height > 0 &&
                (d.width != currentVideoWidth || d.height != currentVideoHeight)) {
                Log.i("SpaceOsVideoOutput",
                    "Window stream resize not accepted by host; snap to ${currentVideoWidth}x${currentVideoHeight}")
                configureStreamWindow(currentVideoWidth, currentVideoHeight)
            }
        }
    }

    private suspend fun awaitDecorSize(decor: View, width: Int, height: Int): Boolean =
        withTimeoutOrNull(5_000) {
            if (decor.width != width || decor.height != height) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val listener = object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            view: View, left: Int, top: Int, right: Int, bottom: Int,
                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                        ) {
                            if (decor.width == width && decor.height == height &&
                                continuation.isActive
                            ) {
                                decor.removeOnLayoutChangeListener(this)
                                continuation.resume(Unit)
                            }
                        }
                    }
                    decor.addOnLayoutChangeListener(listener)
                    continuation.invokeOnCancellation {
                        decor.removeOnLayoutChangeListener(listener)
                    }
                }
            }
            true
        } == true

    private suspend fun awaitViewportLayout(decor: View): Boolean =
        withTimeoutOrNull(5_000) {
            if (!isVideoViewportReady(decor)) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    val listener = object : ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            if (isVideoViewportReady(decor) && continuation.isActive) {
                                decor.viewTreeObserver.removeOnPreDrawListener(this)
                                continuation.resume(Unit)
                            }
                            return true
                        }
                    }
                    decor.viewTreeObserver.addOnPreDrawListener(listener)
                    decor.postInvalidateOnAnimation()
                    continuation.invokeOnCancellation {
                        if (decor.viewTreeObserver.isAlive) {
                            decor.viewTreeObserver.removeOnPreDrawListener(listener)
                        }
                    }
                }
            }
            true
        } == true

    private fun isVideoViewportReady(decor: View): Boolean {
        if (streamView.width <= 0 || streamView.height <= 0) return false
        if (videoView.width != streamView.width ||
            videoView.height != streamView.height ||
            videoView.left != streamView.left ||
            videoView.top != streamView.top ||
            videoView.isLayoutRequested
        ) return false
        if (isWindowStream) {
            // A freely resized container may letterbox StreamView to the video
            // aspect ratio, so StreamView is allowed to be smaller than decor.
            return streamView.width <= decor.width + 1 && streamView.height <= decor.height + 1
        }
        return streamView.width == decor.width && streamView.height == decor.height
    }

    override fun close() {
        if (closed) return
        closed = true
        windowScope.cancel()
        try {
            windowResize?.close()
        } catch (error: Exception) {
            Log.w("SpaceOsVideoOutput", "Stream window resize restoration failed", error)
        }
        windowResize = null
        streamView.removeOnLayoutChangeListener(layoutListener)
        if (streamView.viewTreeObserver.isAlive) {
            streamView.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        }
        surface = null
        entity?.destroy()
        entity = null
        texture?.close()
        texture = null
        videoView.disposeComposition()
        parent.removeView(videoView)
        menuButton?.let { parent.removeView(it) }
    }
}
