package com.limelight.nvstream.http

import com.limelight.spatial.HostWindowInfo
import com.limelight.spatial.HostWindowSnapshot
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Pure parsing and validation helpers for the paired Sunshine window endpoints. */
internal object SunshineWindowHost {
    const val MAX_WINDOW_LIST_BYTES = 4L * 1024L * 1024L
    const val MAX_WINDOW_ICON_BYTES = 4L * 1024L * 1024L
    const val MAX_WINDOW_FRAME_BYTES = 8L * 1024L * 1024L

    const val ACTION_MINIMIZE = "minimize"
    const val ACTION_RESTORE = "restore"
    const val ACTION_RETURN = "return"
    const val ACTION_RESIZE = "resize"

    val WINDOW_ACTIONS = setOf(ACTION_MINIMIZE, ACTION_RESTORE, ACTION_RETURN)

    fun parseHostWindows(jsonStr: String): List<HostWindowInfo> =
        parseHostWindowSnapshot(jsonStr).windows

    fun parseHostWindowSnapshot(jsonStr: String): HostWindowSnapshot {
        val root = try {
            JSONObject(jsonStr)
        } catch (e: JSONException) {
            throw IOException("Malformed window list response: ${e.message}", e)
        }
        if (!root.has("windows") || root.isNull("windows")) {
            throw IOException("Window list response missing windows array")
        }
        val array = root.opt("windows") as? JSONArray
            ?: throw IOException("Window list response field windows is not an array")
        val windows = ArrayList<HostWindowInfo>(array.length())
        for (index in 0 until array.length()) {
            val entry = array.opt(index) as? JSONObject
                ?: throw IOException("Window list entry $index is not an object")
            windows.add(parseWindow(entry, index))
        }
        return HostWindowSnapshot(
            windows = windows,
            desktopWidth = optionalPositiveInt(root, "desktop_width"),
            desktopHeight = optionalPositiveInt(root, "desktop_height"),
        )
    }

    private fun optionalPositiveInt(root: JSONObject, name: String): Int {
        val value = root.opt(name) as? Number ?: return 0
        val number = value.toInt()
        return if (number > 0) number else 0
    }

    fun buildWindowActionJson(windowId: Long, action: String): String {
        require(windowId > 0L) { "windowId must be positive" }
        requireValidAction(action)
        return JSONObject()
            .put("id", windowId.toString())
            .put("action", action)
            .toString()
    }

    fun buildWindowResizeJson(windowId: Long, width: Int, height: Int): String {
        require(windowId > 0L) { "windowId must be positive" }
        require(width > 0 && height > 0) { "width and height must be positive" }
        return JSONObject()
            .put("id", windowId.toString())
            .put("action", ACTION_RESIZE)
            .put("width", width)
            .put("height", height)
            .toString()
    }

    fun requireValidAction(action: String): String {
        require(action in WINDOW_ACTIONS) { "Unsupported window action: $action" }
        return action
    }

    fun parseWindowActionResponse(jsonStr: String): Boolean {
        val root = try {
            JSONObject(jsonStr)
        } catch (e: JSONException) {
            return false
        }
        return root.opt("ok") == true
    }

    private fun parseWindow(entry: JSONObject, index: Int): HostWindowInfo {
        return HostWindowInfo(
            id = parseWindowId(requireString(entry, "id", index), index),
            title = requireString(entry, "title", index),
            processName = requireString(entry, "process_name", index),
            className = requireString(entry, "class_name", index),
            x = requireInt(entry, "x", index),
            y = requireInt(entry, "y", index),
            width = requireInt(entry, "width", index),
            height = requireInt(entry, "height", index),
            clientX = requireInt(entry, "client_x", index),
            clientY = requireInt(entry, "client_y", index),
            clientWidth = requireInt(entry, "client_width", index),
            clientHeight = requireInt(entry, "client_height", index),
            visible = requireBoolean(entry, "visible", index),
            minimized = requireBoolean(entry, "minimized", index),
            cornerRadius = optionalPositiveInt(entry, "corner_radius").takeIf { it > 0 } ?: 8,
            onStage = entry.optBoolean("on_stage", false),
        )
    }

    private fun parseWindowId(raw: String, index: Int): Long {
        if (raw.isEmpty() || raw.any { it !in '0'..'9' }) {
            throw IOException("Window list entry $index has invalid id: $raw")
        }
        return raw.toLongOrNull()?.takeIf { it > 0L }
            ?: throw IOException("Window list entry $index has invalid id: $raw")
    }

    private fun requireString(obj: JSONObject, name: String, index: Int): String {
        if (!obj.has(name) || obj.isNull(name)) {
            throw IOException("Window list entry $index missing $name")
        }
        val value = obj.opt(name)
        if (value !is String) {
            throw IOException("Window list entry $index field $name is not a string")
        }
        return value
    }

    private fun requireInt(obj: JSONObject, name: String, index: Int): Int {
        if (!obj.has(name) || obj.isNull(name)) {
            throw IOException("Window list entry $index missing $name")
        }
        val value = obj.opt(name)
        if (value !is Number) {
            throw IOException("Window list entry $index field $name is not a number")
        }
        val number = value.toDouble()
        if (!number.isFinite() || number != Math.rint(number) ||
            number < Int.MIN_VALUE.toDouble() || number > Int.MAX_VALUE.toDouble()
        ) {
            throw IOException("Window list entry $index field $name is not a 32-bit integer")
        }
        return value.toInt()
    }

    private fun requireBoolean(obj: JSONObject, name: String, index: Int): Boolean {
        if (!obj.has(name) || obj.isNull(name)) {
            throw IOException("Window list entry $index missing $name")
        }
        val value = obj.opt(name)
        if (value !is Boolean) {
            throw IOException("Window list entry $index field $name is not a boolean")
        }
        return value
    }
}
