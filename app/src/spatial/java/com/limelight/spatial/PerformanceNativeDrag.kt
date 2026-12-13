package com.limelight.spatial

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.limelight.LimeLog
import com.limelight.PerfOverlaySnapGuides
import com.limelight.utils.UiHelper

/** Temporary Game-relative receiver. No raw coordinates from an unrelated spatial window. */
internal class PerformanceNativeDrag(
    private val owner: Activity,
    private val source: View,
    private val sourceRoot: View,
    private val key: String,
    private val placement: PerformanceLayerPlacement,
    private val width: Int,
    private val height: Int,
    private val onFinish: (Boolean) -> Unit
) {
    private val decor = owner.window.decorView
    private val hw = decor.width
    private val hh = decor.height
    internal val area = placement.canvas(hw, hh, width, height)
    private var ended = false
    private var dropped = false
    private var added = false
    private var offsetX = 0f
    private var offsetY = 0f
    internal var started = false
        private set
    internal var hovered: PerformanceLayerPlacement.Side? = null
        private set
    private val hint = object : View(owner) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiHelper.accentColor(owner) }
        override fun onDraw(canvas: Canvas) {
            val side = hovered ?: return
            val slot = placement.slot(side, hw, hh, width, height)
            paint.alpha = 45
            val radius = 12 * resources.displayMetrics.density
            canvas.drawRoundRect((slot.x - area.x).toFloat(), (slot.y - area.y).toFloat(),
                (slot.x + slot.width - area.x).toFloat(), (slot.y + slot.height - area.y).toFloat(),
                radius, radius, paint)
            paint.alpha = 140
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = resources.displayMetrics.density * 2
            canvas.drawRoundRect((slot.x - area.x + 2).toFloat(), (slot.y - area.y + 2).toFloat(),
                (slot.x + slot.width - area.x - 2).toFloat(), (slot.y + slot.height - area.y - 2).toFloat(),
                radius, radius, paint)
            paint.style = Paint.Style.FILL
        }
    }
    private val guides = PerfOverlaySnapGuides(owner, UiHelper.accentColor(owner)).apply {
        tag = "performance_overlay_snap_guides"
        visibility = View.INVISIBLE
    }
    private val receiver = FrameLayout(owner).apply {
        addView(hint, FrameLayout.LayoutParams(-1, -1))
        addView(guides, FrameLayout.LayoutParams(-1, -1))
    }
    private var shadowX = 0
    private var shadowY = 0
    private val shadow = object : View.DragShadowBuilder(source) {
        override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) {
            val pad = placement.snapDistance
            size.set(width + pad * 2, height + pad * 2)
            touch.set(offsetX.toInt() + pad, offsetY.toInt() + pad)
        }
        override fun onDrawShadow(canvas: Canvas) {
            canvas.save()
            canvas.translate((placement.snapDistance + shadowX).toFloat(),
                (placement.snapDistance + shadowY).toFloat())
            super.onDrawShadow(canvas)
            canvas.restore()
        }
    }
    private fun accepts(description: ClipDescription?) =
        description?.label?.toString() == key && description.hasMimeType(MIME)

    /** Native start is posted until the added receiver has a ViewRoot. Touch fallback remains available. */
    fun start(x: Float, y: Float): Boolean {
        if (!prepare(x, y)) return false
        receiver.post { startSystemDrag() }
        return true
    }

    /** Attach targets separately from pointer ownership; native startup must wait for their ViewRoot. */
    internal fun prepare(x: Float, y: Float): Boolean {
        offsetX = x.coerceIn(0f, width.toFloat())
        offsetY = y.coerceIn(0f, height.toFloat())
        val attributes = WindowManager.LayoutParams(area.width, area.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            token = decor.windowToken
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = area.x; this.y = area.y
            setTitle("Moonlight performance drop targets")
        }
        hint.alpha = 0f
        receiver.setOnDragListener { _, event -> handle(event) }
        sourceRoot.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> accepts(event.clipDescription)
                DragEvent.ACTION_DRAG_ENDED -> { finish(dropped && event.result); true }
                else -> false
            }
        }
        try {
            NativeSpatialWindows.applyPerformanceCanvas(attributes, area.x, area.y, depth())
            owner.windowManager.addView(receiver, attributes)
            added = true
        } catch (error: RuntimeException) {
            LimeLog.warning("Performance drop receiver unavailable: ${error.message}")
            finish(false)
            return false
        }
        return true
    }

    internal fun startSystemDrag(request: (() -> Boolean)? = null) {
        if (ended) return
        val data = ClipData(ClipDescription(key, arrayOf(MIME)), ClipData.Item(key))
        started = try {
            request?.invoke() ?: source.startDragAndDrop(data, shadow, this,
                View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_SAME_APPLICATION)
        } catch (error: RuntimeException) {
            LimeLog.warning("Native performance drag unavailable: ${error.message}")
            false
        }
        // Native callbacks may complete/cancel the session before startup returns.
        // finish() has already restored the source; a late accepted reply must not hide it again.
        if (ended) {
            // Cancellation can run before the synchronous startup reply is assigned.
            // A late accepted reply must also relinquish Android's global drag.
            if (started) runCatching { source.cancelDragAndDrop() }
            return
        }
        if (started) source.alpha = 0f else finish(false)
    }

    internal fun handle(event: DragEvent): Boolean {
        if (ended) return false
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> accepts(event.clipDescription)
            DragEvent.ACTION_DRAG_LOCATION, DragEvent.ACTION_DROP -> {
                if (!accepts(event.clipDescription)) return false
                // Only LOCATION and DROP contain meaningful coordinates.
                val x = event.x + area.x
                val y = event.y + area.y
                val preview = placement.preview(x - offsetX, y - offsetY, x, y, hw, hh, width, height)
                showPreview(preview)
                val dx = (preview.bounds.x - (x - offsetX)).toInt()
                    .coerceIn(-placement.snapDistance, placement.snapDistance)
                val dy = (preview.bounds.y - (y - offsetY)).toInt()
                    .coerceIn(-placement.snapDistance, placement.snapDistance)
                if (started && (shadowX != dx || shadowY != dy)) {
                    shadowX = dx; shadowY = dy
                    runCatching { source.updateDragShadow(shadow) }
                }
                if (event.action == DragEvent.ACTION_DROP) {
                    placement.place(x - offsetX, y - offsetY, x, y, hw, hh, width, height)
                    dropped = true
                }
                true
            }
            DragEvent.ACTION_DRAG_EXITED -> {
                hovered = null
                hint.animate().cancel()
                hint.alpha = 0f
                guides.visibility = View.INVISIBLE
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> { finish(dropped && event.result); true }
            DragEvent.ACTION_DRAG_ENTERED -> true
            else -> false
        }
    }

    /** Reuse upstream guides for both native drag and the original touch fallback. */
    internal fun showPreview(preview: PerformanceLayerPlacement.Preview) {
        val next = preview.state.side.takeIf { !preview.state.detached && !preview.state.screen }
        if (next != hovered) {
            hovered = next
            hint.animate().cancel()
            if (next != null) {
                hint.alpha = 0f
                hint.invalidate()
                hint.animate().alpha(1f).setDuration(120).start()
                hint.contentDescription = "可松手放置性能面板"
            } else hint.animate().alpha(0f).setDuration(100).start()
        }
        val frame = preview.frame
        if (frame == null || (preview.guideX == null && preview.guideY == null)) {
            guides.visibility = View.INVISIBLE
            return
        }
        val bounds = preview.bounds
        val params = guides.layoutParams as FrameLayout.LayoutParams
        if (params.width != frame.width || params.height != frame.height ||
            params.leftMargin != frame.x - area.x || params.topMargin != frame.y - area.y) {
            params.width = frame.width; params.height = frame.height
            params.leftMargin = frame.x - area.x; params.topMargin = frame.y - area.y
            guides.layoutParams = params
        }
        guides.visibility = View.VISIBLE
        guides.update(preview.guideX?.minus(frame.x), preview.guideY?.minus(frame.y),
            bounds.x - frame.x, bounds.y - frame.y, width, height)
    }

    fun cancel() {
        if (started && !ended) runCatching { source.cancelDragAndDrop() }
        finish(false)
    }
    private fun finish(success: Boolean) {
        if (ended) return
        ended = true
        sourceRoot.setOnDragListener(null)
        source.alpha = 1f
        LimeLog.info("Performance drag finish: drop=$dropped, success=$success, " +
            "started=$started, alpha=${source.alpha}, visible=${source.visibility}")
        hint.animate().cancel()
        if (added) {
            added = false
            try { owner.windowManager.removeViewImmediate(receiver) } catch (_: IllegalArgumentException) {}
        }
        onFinish(success)
    }
    private fun depth() = (16 * owner.resources.displayMetrics.density).toInt()
    companion object { const val MIME = "application/vnd.moonlight.performance-layer" }
}
