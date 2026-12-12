package com.limelight.spatial

import android.graphics.Rect
import android.util.Log
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup

/**
 * SpaceContentView calculates clipping only in its own layout callbacks.
 * Compose may finish laying out its ancestors afterwards, so request another
 * native layout when the published attributes no longer match those bounds.
 */
internal class SpaceOsViewportLayout {
    private val attributesClass = Class.forName("android.view.SpaceViewAttributes")
    private val expected = attributesClass.getConstructor().newInstance()
    private val updateAttributes = attributesClass.getMethod(
        "updateAttributes", View::class.java, Int::class.javaPrimitiveType,
    )
    private val getClip = attributesClass.getMethod("getClipRect")
    private val getWidth = attributesClass.getMethod("getWidth")
    private val getHeight = attributesClass.getMethod("getHeight")
    private val getAttributes = Class.forName("android.view.SpaceViewUtils")
        .getMethod("getSpatialViewAttributes", View::class.java)
    private var owner: View? = null
    private var nativeView: View? = null
    private var lastIncompleteGeometry: String? = null

    fun refresh(root: View) {
        if (owner !== root || nativeView?.isAttachedToWindow != true) {
            owner = root
            nativeView = findNativeView(root)
        }
        val native = nativeView ?: return
        if (root.width <= 0 || root.height <= 0) return
        val actual = getAttributes.invoke(null, native)
        // Wait until SpaceOS has initialized this native view. In particular,
        // do not layout a new AndroidView while Compose is still attaching it.
        if ((getWidth.invoke(actual) as Int) <= 0 ||
            (getHeight.invoke(actual) as Int) <= 0) return
        // Only the AndroidView holder and the native video views represent
        // fillMaxSize. AndroidViewsHandler is a special Compose container with
        // intentionally empty bounds; laying it out breaks Compose traversal.
        val path = ArrayList<View>()
        var ancestor: View? = native
        while (ancestor != null && ancestor !== root) {
            path.add(ancestor)
            ancestor = ancestor.parent as? View
        }
        if (ancestor !== root) return
        for (view in path.asReversed()) {
            if (isVideoFrame(view) &&
                (view.left != 0 || view.top != 0 ||
                view.width != root.width || view.height != root.height)) {
                Log.d("SpaceOsVideoOutput",
                    "Align native viewport ${view.javaClass.simpleName} " +
                        "${view.width}x${view.height}@${view.left},${view.top} " +
                        "-> ${root.width}x${root.height}@0,0")
                view.layout(0, 0, root.width, root.height)
            }
        }
        // requiredDepth(0.dp) keeps the video at the back of the UI plane.
        // Use a separate attributes object: the returned object is the actual
        // cache used by SpaceOS and must only be updated by its native View.
        updateAttributes.invoke(expected, native, 0)
        val expectedClip = getClip.invoke(expected) as Rect
        val actualClip = getClip.invoke(actual) as Rect
        if (root.scaleX == 1f && root.scaleY == 1f &&
            root.translationX == 0f && root.translationY == 0f &&
            expectedClip != Rect(native.width / 2, native.height / 2,
                native.width / 2, native.height / 2)) {
            val geometry = buildString {
                append("expected=$expectedClip actual=$actualClip")
                var view: View? = native
                while (view != null) {
                    append(" | ${view.javaClass.simpleName} " +
                        "${view.width}x${view.height}@${view.left},${view.top} " +
                        "translation=${view.translationX},${view.translationY} " +
                        "scale=${view.scaleX},${view.scaleY} requested=${view.isLayoutRequested}")
                    view = view.parent as? View
                }
            }
            if (geometry != lastIncompleteGeometry) {
                Log.d("SpaceOsVideoOutput", "Incomplete native viewport: $geometry")
                lastIncompleteGeometry = geometry
            }
        } else {
            lastIncompleteGeometry = null
        }
        if (getWidth.invoke(actual) == native.width &&
            getHeight.invoke(actual) == native.height && actualClip == expectedClip) return
        Log.d("SpaceOsVideoOutput",
            "Refresh native viewport ${native.width}x${native.height}: $actualClip -> $expectedClip")
        // Compose may not lay out an Android child again when its dimensions
        // are unchanged. Re-run the native callback now, after ancestor layout,
        // using the same bounds rather than waiting for another Compose pass.
        native.forceLayout()
        // forceLayout sets FORCE_LAYOUT, whereas layout checks LAYOUT_REQUIRED.
        // A real measure pass sets the latter even when the frame is unchanged.
        native.measure(
            View.MeasureSpec.makeMeasureSpec(native.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(native.height, View.MeasureSpec.EXACTLY),
        )
        native.layout(native.left, native.top, native.right, native.bottom)
        native.invalidate()
    }

    private fun isVideoFrame(view: View): Boolean {
        if (view === nativeView ||
            view.javaClass.name == "com.pico.spatial.core.container.SpatialView") return true
        var type: Class<*>? = view.javaClass
        while (type != null) {
            if (type.name == "androidx.compose.ui.viewinterop.AndroidViewHolder") return true
            type = type.superclass
        }
        return false
    }

    private fun findNativeView(view: View): View? {
        if (view.javaClass.name == "android.view.SpaceContentView" ||
            view is SurfaceView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findNativeView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }
}
