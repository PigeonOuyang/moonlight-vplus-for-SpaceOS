package com.limelight.spatial

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.limelight.LimeLog
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.OverlappingFileLockException

/**
 * Platform-neutral close-all signaling shared by the main stream and window-stream
 * activities. Slot Activity/container classes stay in the spatial source set; this
 * coordinator only uses Android/Java APIs so the non-SpaceOS variants still compile.
 */
object WindowStreamCloseCoordinator {
    private const val SLOT_COUNT = 8
    private const val SLOT_LOCK_DIR = "window_stream_slots"
    private const val CLOSE_ALL_MARKER = "close_all.marker"
    private const val CLOSE_WAIT_TIMEOUT_MS = 800L
    const val ACTION_CLOSE_ALL_WINDOW_STREAMS = "com.limelight.action.CLOSE_ALL_WINDOW_STREAMS"

    private fun closeAllMarker(context: Context): File =
        File(File(context.filesDir, SLOT_LOCK_DIR).apply { mkdirs() }, CLOSE_ALL_MARKER)

    private fun slotLockFile(context: Context, slot: Int): File =
        File(File(context.filesDir, SLOT_LOCK_DIR).apply { mkdirs() }, "slot_${slot + 1}.lock")

    private fun isSlotLockFree(context: Context, slot: Int): Boolean {
        return try {
            FileOutputStream(slotLockFile(context, slot), true).use { stream ->
                val lock = try {
                    stream.channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                }
                if (lock == null) {
                    false
                } else {
                    lock.release()
                    true
                }
            }
        } catch (error: Exception) {
            LimeLog.warning("Window stream slot $slot probe failed: ${error.message}")
            false
        }
    }

    /** Returns true when the main stream requested all window streams to close. */
    fun isCloseAllRequested(context: Context): Boolean =
        closeAllMarker(context.applicationContext ?: context).exists()

    /** Clears a previous close-all request when the main process launches a fresh window stream. */
    fun clearCloseAllRequest(context: Context) {
        runCatching { closeAllMarker(context.applicationContext ?: context).delete() }
    }

    /**
     * Called when the main stream is paused/ended: tells every window-stream process to
     * close quietly (returning its host window like a normal SpaceOS window close) and
     * waits briefly for the slot locks to be released, so no connection-terminated dialog
     * is shown for child windows.
     */
    fun requestCloseAllWindowStreams(context: Context) {
        val appContext = context.applicationContext ?: context
        val anyOccupied = (0 until SLOT_COUNT).any { !isSlotLockFree(appContext, it) }
        runCatching {
            closeAllMarker(appContext).writeText(SystemClock.uptimeMillis().toString())
        }.onFailure {
            LimeLog.warning("Window stream close-all marker failed: ${it.message}")
        }
        runCatching {
            appContext.sendBroadcast(
                Intent(ACTION_CLOSE_ALL_WINDOW_STREAMS).setPackage(appContext.packageName)
            )
        }.onFailure {
            LimeLog.warning("Window stream close-all broadcast failed: ${it.message}")
        }
        if (!anyOccupied) return
        val deadline = SystemClock.uptimeMillis() + CLOSE_WAIT_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if ((0 until SLOT_COUNT).all { isSlotLockFree(appContext, it) }) break
            SystemClock.sleep(25)
        }
    }
}
