package com.limelight.spatial

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.preferences.BackgroundSource
import com.limelight.ui.PixelMapBackgroundDrawable
import com.limelight.ui.WindowBackgroundBlurController
import com.pico.spatial.core.platform.SpatialBuild

/** One rear image shared by PCView, settings and inline details. */
class SpatialBrowseBackdrop(private val activity: Activity) {
    private val decor get() = activity.window.decorView
    private val ring = (32 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private val backOffset = (16 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    private var image: ImageView? = null
    private var root: View? = null
    private var settingsVisible = false
    private var running = true
    private var source: Bitmap? = null
    private var noBackground = false
    private var defaultBackground: Drawable? = null
    private val windowBlur = WindowBackgroundBlurController(activity) {
        if (settingsVisible && running) getBackgroundBlurRadius() else 0
    }
    private val rear = BackdropView()
    private val pageTreatment = PageTreatmentDrawable()
    private var params: WindowManager.LayoutParams? = null
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncWindow() }

    fun bind(image: ImageView) {
        if (!SpatialBuild.isSpatialPlatform()) return
        NativeSpatialWindows.applyBrowseWindow(activity)
        this.image = image
        root = activity.findViewById(R.id.pcViewRootLayout)
        if (defaultBackground is PixelMapBackgroundDrawable) {
            setDefaultBackground(PixelMapBackgroundDrawable(activity))
        }
        // Only the explicit None source exposes the space behind the page.
        applyPage()
        decor.removeOnLayoutChangeListener(layoutListener)
        decor.addOnLayoutChangeListener(layoutListener)
    }

    fun prepare(source: BackgroundSource) {
        if (!SpatialBuild.isSpatialPlatform()) return
        noBackground = source === BackgroundSource.None
        if (noBackground) {
            clear()
        } else {
            setDefaultBackground(PixelMapBackgroundDrawable(activity))
            applyPage()
            syncWindow()
        }
    }

    fun show(drawable: Drawable): Boolean {
        if (!SpatialBuild.isSpatialPlatform()) return false
        noBackground = false
        source = null
        rear.resetShader()
        setDefaultBackground(drawable)
        applyPage()
        syncWindow()
        return true
    }

    private fun setDefaultBackground(drawable: Drawable?) {
        defaultBackground?.callback = null
        defaultBackground = drawable
        drawable?.callback = rear
    }

    fun show(bitmap: Bitmap): Boolean {
        if (!SpatialBuild.isSpatialPlatform()) return false
        if (bitmap.isRecycled) return false
        rear.resetShader()
        source = bitmap
        applyPage()
        decor.removeOnLayoutChangeListener(layoutListener)
        decor.addOnLayoutChangeListener(layoutListener)
        syncWindow()
        return true
    }

    fun settings(visible: Boolean) {
        settingsVisible = visible
        applyPage()
    }

    fun hasImage(): Boolean = source?.isRecycled == false

    fun getBackgroundBlurRadius(): Int {
        val bitmap = source?.takeUnless { it.isRecycled }
        return if (bitmap != null && decor.width > 0 && decor.height > 0) {
            val scale = maxOf((decor.width + ring * 2).toFloat() / bitmap.width,
                (decor.height + ring * 2).toFloat() / bitmap.height)
            Math.round(6 * scale).coerceAtLeast(1)
        } else Math.round(6 * activity.resources.displayMetrics.density).coerceAtLeast(1)
    }

    private fun applyPage() {
        if (!SpatialBuild.isSpatialPlatform()) return
        // The rear attachment always contains only the source image. Keep page
        // effects on the original UI plane and retain the upstream input target.
        image?.setImageDrawable(null)
        image?.background = pageTreatment
        pageTreatment.invalidateSelf()
        // Keep the original settings overlay at Z=0. Window background blur
        // requests Android to sample behind it; no foreground bitmap is drawn.
        root?.background = null
        // A null DecorView background leaves its default opacity OPAQUE on
        // this platform: removed controls then survive in the retained buffer.
        // An explicit zero-alpha drawable makes the renderer clear old pixels.
        activity.window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        activity.window.setFormat(PixelFormat.TRANSLUCENT)
        windowBlur.update()
        rear.invalidate()
    }

    private fun syncWindow() {
        if (!running || !decor.isAttachedToWindow ||
            activity.isFinishing || activity.isDestroyed || decor.width <= 0 || decor.height <= 0) return
        windowBlur.update()
        if (!hasImage() && defaultBackground == null) {
            removeRear()
            return
        }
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
                pageTreatment.invalidateSelf()
            } else if (current.width != width || current.height != height) {
                current.width = width
                current.height = height
                activity.windowManager.updateViewLayout(rear, current)
            }
        } catch (error: RuntimeException) {
            LimeLog.warning("Spatial background unavailable: ${error.message}")
            removeRear()
        }
    }

    fun start() { running = true; applyPage(); windowBlur.start(); syncWindow() }
    fun stop() {
        running = false
        windowBlur.stop()
        removeRear()
    }

    private fun removeRear() {
        if (params != null) {
            try {
                activity.windowManager.removeViewImmediate(rear)
            } catch (_: IllegalArgumentException) {
                // The host token may already have been removed by system window cleanup.
            }
        }
        params = null
        pageTreatment.invalidateSelf()
    }

    fun clear() {
        // Clearing/reloading a bitmap is not a page or window lifecycle event.
        // Release the image before its owner recycles it, retaining page effects
        // and the current running state even while no source is available.
        removeRear()
        rear.resetShader()
        source = null
        setDefaultBackground(if (noBackground) null else PixelMapBackgroundDrawable(activity))
        applyPage()
        syncWindow()
    }

    private inner class BackdropView : View(activity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val fadePaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        private var fadeWidth = 0
        private var fadeHeight = 0
        private var shaderBitmap: Bitmap? = null
        private var shaderWidth = 0
        private var shaderHeight = 0
        init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun resetShader() {
            paint.shader = null
            shaderBitmap = null
        }

        override fun verifyDrawable(who: Drawable): Boolean =
            who === defaultBackground || super.verifyDrawable(who)

        override fun onDraw(canvas: Canvas) {
            val bitmap = source?.takeUnless { it.isRecycled }
            if (bitmap == null) {
                val drawable = defaultBackground ?: return
                if (width != fadeWidth || height != fadeHeight) {
                    fadePaint.shader = fadeShader()
                    fadeWidth = width
                    fadeHeight = height
                }
                val saved = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
                drawable.setBounds(0, 0, width, height)
                drawable.draw(canvas)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fadePaint)
                canvas.restoreToCount(saved)
                return
            }
            if (bitmap !== shaderBitmap || width != shaderWidth || height != shaderHeight) {
                updateShader(bitmap)
            }
            // Page navigation and theme changes never alter this image plane.
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        private fun updateShader(bitmap: Bitmap) {
            // Apply ImageView.CENTER_CROP to the entire rear image bounds.
            // Fitting only the client rectangle leaves the fade ring outside
            // the bitmap, where CLAMP repeats an edge row/column into a streak.
            // An image with transparent pixels must not act like the None source.
            val imageShader = ComposeShader(
                LinearGradient(0f, 0f, 1f, 1f, Color.BLACK, Color.BLACK, Shader.TileMode.CLAMP),
                centerCropShader(bitmap, width, height), PorterDuff.Mode.SRC_OVER)
            paint.shader = ComposeShader(imageShader, fadeShader(), PorterDuff.Mode.DST_IN)
            shaderBitmap = bitmap
            shaderWidth = width
            shaderHeight = height
        }

        private fun fadeShader(): Shader {
            val colors = intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.WHITE, Color.TRANSPARENT)
            val horizontal = LinearGradient(0f, 0f, width.toFloat(), 0f, colors,
                floatArrayOf(0f, ring.toFloat() / width, 1f - ring.toFloat() / width, 1f),
                Shader.TileMode.CLAMP)
            val vertical = LinearGradient(0f, 0f, 0f, height.toFloat(), colors,
                floatArrayOf(0f, ring.toFloat() / height, 1f - ring.toFloat() / height, 1f),
                Shader.TileMode.CLAMP)
            return ComposeShader(horizontal, vertical, PorterDuff.Mode.DST_IN)
        }
    }

    /** PCView shade at Z=0; settings never paints an image on this plane. */
    private inner class PageTreatmentDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rectangle = RectF()
        private var drawableAlpha = 255

        override fun draw(canvas: Canvas) {
            // PCView's final ColorFilterTransformation replaced its bitmap
            // blur. Its shade exists independently of bitmap availability;
            // settings keeps its original translucent tint, including without a photo.
            paint.color = Color.BLACK
            // Retain an opaque backing until the rear window is attached (or
            // if attachment fails); only an explicit None may reveal the space.
            paint.alpha = if (!noBackground && params == null) drawableAlpha
                else if (settingsVisible) 0 else 120 * drawableAlpha / 255
            rectangle.set(bounds)
            val corner = 32 * activity.resources.displayMetrics.density
            canvas.drawRoundRect(rectangle, corner, corner, paint)
        }

        override fun setAlpha(alpha: Int) { drawableAlpha = alpha; invalidateSelf() }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter; invalidateSelf() }
        @Suppress("DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun centerCropShader(bitmap: Bitmap, width: Int, height: Int): BitmapShader {
        val scale = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(Math.round((width - bitmap.width * scale) * 0.5f).toFloat(),
                    Math.round((height - bitmap.height * scale) * 0.5f).toFloat())
            })
        }
    }
}
