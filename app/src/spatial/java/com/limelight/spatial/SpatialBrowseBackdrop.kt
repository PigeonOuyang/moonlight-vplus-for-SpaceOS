package com.limelight.spatial

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.limelight.LimeLog
import com.limelight.R
import com.pico.spatial.core.platform.SpatialBuild
import jp.wasabeef.glide.transformations.BlurTransformation

/** One source request and one rear renderer shared by PCView, settings and inline details. */
class SpatialBrowseBackdrop(private val activity: Activity) {
    private val decor get() = activity.window.decorView
    private val ring = (32 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private val backOffset = (16 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private var image: ImageView? = null
    private var root: View? = null
    private var rootBackground: Drawable? = null
    private var windowBackground: Drawable? = null
    private var windowFormat: Int? = null
    private var imageBackground: Drawable? = null
    private var settingsOverlay: View? = null
    private var settingsOverlayBackground: Drawable? = null
    private var settingsVisible = false
    private var running = true
    private var generation = 0
    private var source: Bitmap? = null
    private val targets = mutableListOf<CustomTarget<Bitmap>>()
    private val rear = BackdropView()
    private var params: WindowManager.LayoutParams? = null
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncWindow() }

    fun bind(image: ImageView) {
        if (!SpatialBuild.isSpatialPlatform()) return
        NativeSpatialWindows.applyBrowseWindow(activity)
        root?.background = rootBackground
        if (this.image !== image) imageBackground = image.background
        this.image = image
        root = activity.findViewById(R.id.pcViewRootLayout)
        rootBackground = root?.background
        if (source != null) applyPage()
    }

    fun show(bitmap: Bitmap): Boolean {
        if (!SpatialBuild.isSpatialPlatform()) return false
        releaseTargets()
        source = bitmap
        val token = ++generation
        val target = object : CustomTarget<Bitmap>() {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                if (token != generation) return
                rear.base = resource
                applyPage()
                decor.removeOnLayoutChangeListener(layoutListener)
                decor.addOnLayoutChangeListener(layoutListener)
                syncWindow()
            }
            override fun onLoadCleared(placeholder: Drawable?) {}
            override fun onLoadFailed(errorDrawable: Drawable?) {
                if (token == generation) clear()
            }
        }
        targets += target
        Glide.with(activity.applicationContext).asBitmap().load(bitmap)
            .transform(BlurTransformation(2, 3)).into(target)
        return true
    }

    fun settings(visible: Boolean) {
        settingsVisible = visible
        if (!visible) restoreSettingsOverlay()
        if (source != null && rear.base != null) applyPage() else applyFallback()
    }

    fun hasImage(): Boolean = source?.isRecycled == false && rear.base?.isRecycled == false

    private fun applyPage() {
        // Keep the original ImageView as the upstream long-press/input target,
        // but render the actual image only once, in the rear augment.
        image?.setImageDrawable(null)
        // SpaceOS composes the activity and rear augment as separate textures.
        // Blend the original page shade into the image once, so the foreground
        // needs only transparent gaps and the original controls.
        image?.setBackgroundColor(Color.TRANSPARENT)
        if (settingsVisible) {
            val overlay = activity.findViewById<View>(R.id.settingsBackgroundOverlay)
            if (settingsOverlay !== overlay) {
                restoreSettingsOverlay()
                settingsOverlay = overlay
                settingsOverlayBackground = overlay?.background
            }
            overlay?.setBackgroundColor(Color.TRANSPARENT)
        }
        root?.background = null
        if (windowBackground == null) windowBackground = decor.background
        if (windowFormat == null) windowFormat = activity.window.attributes.format
        // A null DecorView background leaves its default opacity OPAQUE on
        // this platform: removed controls then survive in the retained buffer.
        // An explicit zero-alpha drawable makes the renderer clear old pixels.
        activity.window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        activity.window.setFormat(PixelFormat.TRANSLUCENT)
        rear.invalidate()
    }

    private fun applyFallback() {
        settingsOverlay?.background = settingsOverlayBackground
        image?.background = imageBackground
        root?.background = if (settingsVisible)
            android.graphics.drawable.ColorDrawable(ContextCompat.getColor(activity, R.color.settings_page_background))
        else rootBackground
    }

    private fun restoreSettingsOverlay() {
        settingsOverlay?.background = settingsOverlayBackground
        settingsOverlay = null
        settingsOverlayBackground = null
    }

    private fun syncWindow() {
        if (!running || source == null || rear.base == null || !decor.isAttachedToWindow ||
            activity.isFinishing || activity.isDestroyed || decor.width <= 0 || decor.height <= 0) return
        val width = decor.width + ring * 2
        val height = decor.height + ring * 2
        try {
            val current = params
            if (current == null) {
                val next = WindowManager.LayoutParams(width, height,
                    WindowManager.LayoutParams.TYPE_APPLICATION_MEDIA,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT).apply {
                    token = decor.windowToken
                    gravity = Gravity.TOP or Gravity.START
                    // A non-extension media attachment follows Android child
                    // coordinates. Its expanded texture must surround the
                    // original client rectangle rather than shift it down/right.
                    x = -ring
                    y = -ring
                    setTitle("Moonlight shared background")
                }
                NativeSpatialWindows.applyBackdrop(next, backOffset, activity)
                activity.windowManager.addView(rear, next)
                params = next
            } else if (current.width != width || current.height != height) {
                current.width = width
                current.height = height
                activity.windowManager.updateViewLayout(rear, current)
            }
        } catch (error: RuntimeException) {
            LimeLog.warning("Spatial background unavailable: ${error.message}")
            clear()
        }
    }

    fun start() { running = true; syncWindow() }
    fun stop() {
        running = false
        if (params != null) {
            try {
                activity.windowManager.removeViewImmediate(rear)
            } catch (_: IllegalArgumentException) {
                // The host token may already have been removed by system window cleanup.
            }
        }
        params = null
    }

    fun clear() {
        ++generation
        stop()
        running = true
        decor.removeOnLayoutChangeListener(layoutListener)
        rear.base = null
        source = null
        releaseTargets()
        applyFallback()
        restoreSettingsOverlay()
        windowBackground?.let { activity.window.setBackgroundDrawable(it) }
        windowBackground = null
        windowFormat?.let { activity.window.setFormat(it) }
        windowFormat = null
    }

    private fun releaseTargets() {
        // Detach every bitmap reference before Glide may return it to the pool.
        rear.base = null
        rear.resetShader()
        targets.toList().forEach { Glide.with(activity.applicationContext).clear(it) }
        targets.clear()
    }

    private inner class BackdropView : View(activity) {
        var base: Bitmap? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
        private val center = RectF()
        private var shaderBitmap: Bitmap? = null
        private var shaderWidth = 0
        private var shaderHeight = 0
        init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun resetShader() {
            paint.shader = null
            shaderBitmap = null
        }

        override fun onDraw(canvas: Canvas) {
            // Glide's original PCView chain ends with ColorFilterTransformation,
            // which replaces its previous bitmap transformation. Preserve that
            // effective treatment: PC uses source + its black overlay, settings
            // uses the original blur-only derivative + settings' own overlay.
            val bitmap = (if (settingsVisible) base else source)?.takeUnless { it.isRecycled } ?: return
            if (bitmap !== shaderBitmap || width != shaderWidth || height != shaderHeight) {
                updateShader(bitmap)
            }
            // One continuous image draw: the original client region remains fully
            // opaque and its decoration fades outwards, without a second blur layer.
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            // Original page treatment, confined to the interactive rectangle.
            // The expanded ring keeps its source colors and alpha fade.
            shade.color = if (settingsVisible)
                ContextCompat.getColor(activity, R.color.settings_background_overlay)
            else Color.argb(120, 0, 0, 0)
            val corner = 32 * activity.resources.displayMetrics.density
            canvas.drawRoundRect(center, corner, corner, shade)
        }

        private fun updateShader(bitmap: Bitmap) {
            center.set(ring.toFloat(), ring.toFloat(), width - ring.toFloat(), height - ring.toFloat())
            // Apply ImageView.CENTER_CROP to the entire rear image bounds.
            // Fitting only the client rectangle leaves the fade ring outside
            // the bitmap, where CLAMP repeats an edge row/column into a streak.
            val scale = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val imageShader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(Math.round((width - bitmap.width * scale) * 0.5f).toFloat(),
                        Math.round((height - bitmap.height * scale) * 0.5f).toFloat())
                })
            }
            val colors = intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.WHITE, Color.TRANSPARENT)
            val horizontal = LinearGradient(0f, 0f, width.toFloat(), 0f, colors,
                floatArrayOf(0f, ring.toFloat() / width, 1f - ring.toFloat() / width, 1f),
                Shader.TileMode.CLAMP)
            val vertical = LinearGradient(0f, 0f, 0f, height.toFloat(), colors,
                floatArrayOf(0f, ring.toFloat() / height, 1f - ring.toFloat() / height, 1f),
                Shader.TileMode.CLAMP)
            val fade = ComposeShader(horizontal, vertical, PorterDuff.Mode.DST_IN)
            paint.shader = ComposeShader(imageShader, fade, PorterDuff.Mode.DST_IN)
            shaderBitmap = bitmap
            shaderWidth = width
            shaderHeight = height
        }
    }
}
