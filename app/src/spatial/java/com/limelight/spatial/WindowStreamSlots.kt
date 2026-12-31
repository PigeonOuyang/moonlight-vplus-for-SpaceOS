package com.limelight.spatial

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.limelight.Game
import com.limelight.LimeLog
import com.pico.spatial.core.container.SpatialContainer
import com.pico.spatial.core.container.SpatialContainerStateEvent
import com.pico.spatial.core.container.SpatialContainerStateObservable
import com.pico.spatial.core.container.SpatialContainerStateObserver
import com.pico.spatial.core.container.SpatialContainerStateOwner
import com.pico.spatial.ui.platform.containers.openWindowContainer
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Fixed process/container slot pool that approximates an unbounded number of
 * window-stream windows. Every slot has its own SpaceOS window container and
 * Android process so native stream state is never shared between two windows.
 *
 * Allocation runs in the app's main process while the slot Activity lives in
 * `:windowN`. A slot Activity holds an exclusive file lock for its lifetime and
 * the allocator probes those locks, so finished windows free their slot even
 * across processes (and the OS releases the lock if a slot process dies).
 */
object WindowStreamSlots {
    private const val SLOT_COUNT = 8
    internal const val SDK_EXTRA_DATA_BUNDLE = "pico_os_extra_data_bundle"
    private const val SDK_EXTRA_PARAMS = "pico_os_params"
    private const val SLOT_LOCK_DIR = "window_stream_slots"
    private const val CLOSE_ALL_MARKER = "close_all.marker"
    private const val RESERVATION_TIMEOUT_MS = 5_000L
    const val ACTION_CLOSE_ALL_WINDOW_STREAMS = "com.limelight.action.CLOSE_ALL_WINDOW_STREAMS"
    private const val CLOSE_WAIT_TIMEOUT_MS = 800L

    val containerIds: List<String> = (1..SLOT_COUNT).map { "MoonlightWindow$it" }

    val activityClasses: List<Class<out Game>> = listOf(
        WindowStreamActivity1::class.java,
        WindowStreamActivity2::class.java,
        WindowStreamActivity3::class.java,
        WindowStreamActivity4::class.java,
        WindowStreamActivity5::class.java,
        WindowStreamActivity6::class.java,
        WindowStreamActivity7::class.java,
        WindowStreamActivity8::class.java
    )

    private class SlotLock(val stream: FileOutputStream, val lock: FileLock) {
        fun close() {
            runCatching { lock.release() }
            runCatching { stream.close() }
        }
    }

    private class ContainerBinding(
        val observable: SpatialContainerStateObservable,
        val observer: SpatialContainerStateObserver
    )

    // In-memory state belongs to this process. Cross-process occupancy is derived
    // from the per-slot lock files held by the live slot Activities.
    private val occupiedSlots = mutableSetOf<Int>()
    private val pendingReservations = mutableMapOf<Int, Long>()
    private val slotLocks = mutableMapOf<Int, SlotLock>()
    private val containerBindings = ConcurrentHashMap<Int, ContainerBinding>()
    @Volatile private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun slotOf(activity: Activity): Int? = when (activity) {
        is WindowStreamActivity1 -> 0
        is WindowStreamActivity2 -> 1
        is WindowStreamActivity3 -> 2
        is WindowStreamActivity4 -> 3
        is WindowStreamActivity5 -> 4
        is WindowStreamActivity6 -> 5
        is WindowStreamActivity7 -> 6
        is WindowStreamActivity8 -> 7
        else -> null
    }

    fun isWindowStreamActivity(activity: Activity): Boolean = slotOf(activity) != null

    /** Thread-safe allocation of the first free slot, or null when all slots are in use. */
    @Synchronized
    fun allocateSlot(): Int? {
        val now = SystemClock.uptimeMillis()
        val iterator = pendingReservations.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value > RESERVATION_TIMEOUT_MS) iterator.remove()
        }
        val context = appContext
        for (slot in 0 until SLOT_COUNT) {
            if (pendingReservations.containsKey(slot)) continue
            if (context == null) {
                if (slot in occupiedSlots) continue
                occupiedSlots.add(slot)
            } else if (!isSlotLockFree(context, slot)) {
                continue
            }
            pendingReservations[slot] = now
            return slot
        }
        return null
    }

    /** Releases local bookkeeping and any lock held by this process for [slot]. */
    @Synchronized
    fun releaseSlot(slot: Int) {
        slotLocks.remove(slot)?.close()
        occupiedSlots.remove(slot)
        pendingReservations.remove(slot)
    }

    private fun closeAllMarker(context: Context): File =
        File(File(context.filesDir, SLOT_LOCK_DIR).apply { mkdirs() }, CLOSE_ALL_MARKER)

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

    /**
     * Launches a new window-stream window in a free slot. [baseIntent] is the
     * existing stream/connection intent; all of its extras are preserved.
     */
    fun start(
        context: Context,
        baseIntent: Intent,
        window: HostWindowInfo,
        iconPng: ByteArray?,
        placement: WindowStreamPlacement?
    ): Boolean {
        val appContext = context.applicationContext ?: context
        initialize(appContext)
        clearCloseAllRequest(appContext)
        val slot = allocateSlot() ?: run {
            LimeLog.warning("Window stream slot pool exhausted")
            return false
        }
        val containerId = containerIds[slot]
        val extras = Bundle()
        baseIntent.extras?.let { extras.putAll(it) }
        // Do not carry SpaceOS/SDK launch internals into the nested bundle.
        extras.remove(SDK_EXTRA_DATA_BUNDLE)
        extras.remove(SDK_EXTRA_PARAMS)
        extras.putBoolean(WindowStreamContract.EXTRA_WINDOW_STREAM, true)
        extras.putInt(WindowStreamContract.EXTRA_WINDOW_SLOT, WindowStreamContract.windowSlotExtra(slot))
        extras.putLong(WindowStreamContract.EXTRA_WINDOW_ID, window.id)
        extras.putString(WindowStreamContract.EXTRA_WINDOW_TITLE, window.title)
        extras.putString(Game.EXTRA_APP_NAME, window.title)
        if (iconPng != null && iconPng.isNotEmpty()) {
            extras.putByteArray(WindowStreamContract.EXTRA_WINDOW_ICON, iconPng)
        } else {
            extras.remove(WindowStreamContract.EXTRA_WINDOW_ICON)
        }
        extras.putString(Game.EXTRA_DISPLAY_NAME, WindowStreamContract.displayNameFor(window.id))
        val targetWidth = ((window.width / 2) * 2).coerceAtLeast(2)
        val targetHeight = ((window.height / 2) * 2).coerceAtLeast(2)
        extras.putInt(WindowStreamContract.EXTRA_WINDOW_WIDTH, targetWidth)
        extras.putInt(WindowStreamContract.EXTRA_WINDOW_HEIGHT, targetHeight)
        if (placement != null) {
            // The placement lambda registered in SpatialPlatform reads the same
            // slot index while this launch is still fresh.
            WindowStreamPlacementStore.put(slot, placement)
            extras.putString(
                WindowStreamContract.EXTRA_WINDOW_PLACEMENT_SIDE,
                placement.side.name.lowercase(Locale.ROOT)
            )
            extras.putInt(
                WindowStreamContract.EXTRA_WINDOW_PLACEMENT_DISTANCE_DP,
                placement.distanceDp
            )
            extras.putInt(
                WindowStreamContract.EXTRA_WINDOW_PLACEMENT_OWNER_ID,
                placement.ownerContainerId
            )
        } else {
            extras.remove(WindowStreamContract.EXTRA_WINDOW_PLACEMENT_SIDE)
            extras.remove(WindowStreamContract.EXTRA_WINDOW_PLACEMENT_DISTANCE_DP)
            extras.remove(WindowStreamContract.EXTRA_WINDOW_PLACEMENT_OWNER_ID)
        }
        val launched = launchSlotActivity(context, slot, containerId, extras)
        if (!launched) {
            WindowStreamPlacementStore.take(slot)
            releaseSlot(slot)
        }
        return launched
    }

    private fun launchSlotActivity(
        context: Context,
        slot: Int,
        containerId: String,
        extras: Bundle
    ): Boolean {
        try {
            // The SDK path evaluates the WindowContainer DSL placement lambda and
            // forwards [extras] inside pico_os_extra_data_bundle to the slot Activity.
            context.openWindowContainer(containerId, null, extras)
            return true
        } catch (error: Throwable) {
            LimeLog.warning("Window stream openWindowContainer($containerId) failed: ${error.message}")
            // The SDK evaluates the placement lambda synchronously; drop any entry
            // that was not consumed before falling back to a plain startActivity.
            WindowStreamPlacementStore.take(slot)
        }
        return try {
            val intent = Intent(context, activityClasses[slot]).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtras(extras)
            }
            context.startActivity(intent)
            true
        } catch (error: Throwable) {
            LimeLog.warning("Window stream fallback launch failed: ${error.message}")
            false
        }
    }

    /**
     * Merges SpaceOS' nested launch bundle into the Activity intent before
     * [Game.onCreate] reads connection extras from it.
     */
    fun prepareIntent(activity: Activity) {
        val intent = activity.intent ?: return
        slotOf(activity)?.let { slot ->
            intent.putExtra(WindowStreamContract.EXTRA_WINDOW_SLOT, WindowStreamContract.windowSlotExtra(slot))
        }
        val nested = intent.getBundleExtra(SDK_EXTRA_DATA_BUNDLE) ?: return
        val merged = Bundle(nested)
        merged.remove(SDK_EXTRA_DATA_BUNDLE)
        merged.remove(SDK_EXTRA_PARAMS)
        intent.putExtras(merged)
    }

    /** Marks the slot occupied in this process and attaches SpaceOS container state. */
    fun attachActivity(activity: Activity) {
        val slot = slotOf(activity) ?: return
        val context = activity.applicationContext ?: activity
        initialize(context)
        if (!acquireSlotLock(context, slot)) {
            LimeLog.warning("Window stream slot $slot is already owned by a live window")
        }
        val game = activity as? Game ?: return
        attachContainerState(game, slot)
    }

    /** Removes observer state and releases the slot once the Activity is gone. */
    fun detachActivity(activity: Activity) {
        val slot = slotOf(activity) ?: return
        (activity as? Game)?.onWindowStreamDetaching(activity.isChangingConfigurations)
        containerBindings.remove(slot)?.let { binding ->
            runCatching { binding.observable.removeObserver(binding.observer) }
        }
        // Configuration changes recreate the Activity in the same process and
        // container; keep the lock until the window actually closes.
        if (!activity.isChangingConfigurations) releaseSlot(slot)
    }

    private fun attachContainerState(activity: Game, slot: Int) {
        try {
            // Sdk container manager is Kotlin-internal; invoke its public JVM entry
            // point so the slot process can observe minimize/restore state.
            val managerClass = Class.forName("com.pico.spatial.core.container.SpatialContainerManager")
            val container = managerClass.getMethod(
                "retrieveSpatialContainer", Activity::class.java, Integer::class.java
            ).invoke(null, activity, null) as? SpatialContainer ?: return
            val observable = container.stateObservable
            activity.onWindowStreamContainerInitialState(observable.currentState.isOnstage)
            containerBindings.remove(slot)?.let { previous ->
                runCatching { previous.observable.removeObserver(previous.observer) }
            }
            val observer = object : SpatialContainerStateObserver {
                override fun onStateChanged(source: SpatialContainerStateOwner, event: SpatialContainerStateEvent) {
                    when (event) {
                        SpatialContainerStateEvent.ON_STAGED ->
                            activity.onWindowStreamContainerState(true)
                        SpatialContainerStateEvent.ON_UNSTAGED ->
                            activity.onWindowStreamContainerState(false)
                        else ->
                            // Otherwise the observer is alive, so the lifecycle-based
                            // fallback must not interpret brief focus changes as minimize.
                            activity.onWindowStreamContainerState(null)
                    }
                }
            }
            observable.addObserver(observer)
            containerBindings[slot] = ContainerBinding(observable, observer)
            LimeLog.info("Window stream slot $slot container state observer attached")
        } catch (error: Throwable) {
            LimeLog.warning("Window stream container state unavailable: ${error.message}")
        }
    }

    private fun slotLockFile(context: Context, slot: Int): File {
        val dir = File(context.filesDir, SLOT_LOCK_DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "slot_${slot + 1}.lock")
    }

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

    @Synchronized
    private fun acquireSlotLock(context: Context, slot: Int): Boolean {
        if (slotLocks.containsKey(slot)) return true
        return try {
            val stream = FileOutputStream(slotLockFile(context, slot), true)
            val lock = stream.channel.tryLock()
            if (lock == null) {
                stream.close()
                false
            } else {
                slotLocks[slot] = SlotLock(stream, lock)
                true
            }
        } catch (error: Exception) {
            LimeLog.warning("Window stream slot $slot lock unavailable: ${error.message}")
            false
        }
    }
}
