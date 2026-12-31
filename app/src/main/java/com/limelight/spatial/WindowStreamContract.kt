package com.limelight.spatial

import android.content.Intent
import java.util.concurrent.ConcurrentHashMap

object WindowStreamContract {
    const val EXTRA_WINDOW_STREAM = "moonlight.window.stream"
    const val EXTRA_WINDOW_ID = "moonlight.window.id" // Long
    const val EXTRA_WINDOW_TITLE = "moonlight.window.title" // String
    const val EXTRA_WINDOW_ICON = "moonlight.window.icon" // ByteArray PNG
    const val EXTRA_WINDOW_PLACEMENT_SIDE = "moonlight.window.placement.side" // String: top/bottom/left/right
    const val EXTRA_WINDOW_PLACEMENT_DISTANCE_DP = "moonlight.window.placement.distanceDp" // Int
    const val EXTRA_WINDOW_PLACEMENT_OWNER_ID = "moonlight.window.placement.ownerContainerId" // Int
    const val EXTRA_WINDOW_WIDTH = "moonlight.window.width" // Int, even-aligned host frame width
    const val EXTRA_WINDOW_HEIGHT = "moonlight.window.height" // Int, even-aligned host frame height
    const val EXTRA_WINDOW_SLOT = "moonlight.window.slot" // Int: 1..8
    const val WINDOW_SLOT_MIN = 1
    const val WINDOW_SLOT_MAX = 8
    const val DISPLAY_PREFIX = "winid:"

    private const val EXTRA_DISPLAY_NAME = "DisplayName"

    fun displayNameFor(windowId: Long): String {
        require(windowId > 0L) { "windowId must be positive" }
        return DISPLAY_PREFIX + windowId
    }

    fun parseWindowId(displayName: String?): Long? {
        if (displayName == null || !displayName.startsWith(DISPLAY_PREFIX)) return null
        val raw = displayName.substring(DISPLAY_PREFIX.length)
        if (raw.isEmpty() || raw.any { it !in '0'..'9' }) return null
        return raw.toLongOrNull()?.takeIf { it > 0L }
    }

    fun isWindowStream(intent: Intent?): Boolean {
        if (intent == null) return false
        if (intent.getBooleanExtra(EXTRA_WINDOW_STREAM, false)) return true
        if (intent.getLongExtra(EXTRA_WINDOW_ID, -1L) > 0L) return true
        return parseWindowId(intent.getStringExtra(EXTRA_DISPLAY_NAME)) != null
    }

    /** Converts a zero-based slot index into the 1-based value stored in the Intent. */
    fun windowSlotExtra(slotIndex: Int): Int {
        require(slotIndex in 0 until WINDOW_SLOT_MAX) { "Window slot index out of range: $slotIndex" }
        return slotIndex + 1
    }

    fun parseWindowSlot(raw: Int): Int? = raw.takeIf { it in WINDOW_SLOT_MIN..WINDOW_SLOT_MAX }

    fun windowSlot(intent: Intent?): Int? {
        if (!isWindowStream(intent)) return null
        return parseWindowSlot(intent?.getIntExtra(EXTRA_WINDOW_SLOT, 0) ?: 0)
    }

    /** Window-stream windows use their SpaceOS container controls instead of the left augment bar. */
    fun shouldAttachSpatialStreamControls(isWindowStream: Boolean, isSpatialPlatform: Boolean): Boolean =
        isSpatialPlatform && !isWindowStream
}

/** Pure decisions for host window actions, shared by Game's window-stream lifecycle. */
object WindowStreamHostPolicy {
    fun shouldReturnHostWindow(
        isWindowStream: Boolean,
        alreadyRequested: Boolean,
        changingConfigurations: Boolean,
        changingResolution: Boolean,
        activityDestroyed: Boolean,
        userRequest: Boolean,
        isFinishing: Boolean,
    ): Boolean = isWindowStream && !alreadyRequested && !changingConfigurations &&
        !changingResolution && (activityDestroyed || (userRequest && isFinishing))

    fun canSendVisibilityAction(
        isWindowStream: Boolean,
        closing: Boolean,
        finishing: Boolean,
        destroying: Boolean,
        destroyed: Boolean,
    ): Boolean = isWindowStream && !closing && !finishing && !destroying && !destroyed
}

data class HostWindowInfo(
    val id: Long,
    val title: String,
    val processName: String,
    val className: String,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val clientX: Int,
    val clientY: Int,
    val clientWidth: Int,
    val clientHeight: Int,
    val visible: Boolean,
    val minimized: Boolean,
    val cornerRadius: Int = 8,
    val onStage: Boolean = false,
)

data class HostWindowSnapshot(
    val windows: List<HostWindowInfo>,
    val desktopWidth: Int,
    val desktopHeight: Int,
)

enum class WindowStreamSide {
    TOP,
    BOTTOM,
    LEFT,
    RIGHT
}

data class WindowStreamPlacement(
    val side: WindowStreamSide,
    val ownerContainerId: Int,
    val distanceDp: Int,
    val createdMillis: Long = System.nanoTime() / 1_000_000L
)

object WindowStreamPlacementStore {
    private const val PLACEMENT_TTL_MS = 3000L
    private val placements = ConcurrentHashMap<Int, WindowStreamPlacement>()

    fun put(containerId: Int, placement: WindowStreamPlacement) {
        placements[containerId] = placement
    }

    fun take(containerId: Int): WindowStreamPlacement? {
        val placement = placements.remove(containerId) ?: return null
        val now = System.nanoTime() / 1_000_000L
        val age = now - placement.createdMillis
        return placement.takeIf { age in 0..PLACEMENT_TTL_MS }
    }
}
