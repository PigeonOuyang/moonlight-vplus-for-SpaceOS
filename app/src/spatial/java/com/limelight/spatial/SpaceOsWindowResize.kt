package com.limelight.spatial

import android.app.Activity
import android.content.Context
import com.pico.spatial.core.container.ContainerResizeRestriction
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The SpaceOS framework classes are supplied by the OS, not the Android SDK. */
internal class SpaceOsWindowResize(activity: Activity) : AutoCloseable {
    // Use the public framework methods called by Spatial SDK 6.3.4.
    // Its Compose updater is internal and not available to an XML Activity.
    private val managerClass = Class.forName("com.spatial.app.SpatialContainerManager")
    private val manager = managerClass.getMethod("getInstance").invoke(null)
    private val container = checkNotNull(managerClass
        .getMethod("getContainerByContext", Context::class.java)
        .invoke(manager, activity)) { "Stream window container is missing" }
    private val containerId = Class.forName("com.spatial.app.BaseAppContainer")
        .getMethod("getContainerId").invoke(container) as Int
    private val readRestriction = Class.forName("com.spatial.app.BaseWindowContainer")
        .getMethod("getResizeRestriction")
    private val originalRestriction = readRestriction.invoke(container) as Int
    private var changed = false

    suspend fun enableNonUniform(): Boolean =
        setRestriction(ContainerResizeRestriction.NON_UNIFORM_RESIZABLE.value)

    suspend fun enableUniform(): Boolean =
        setRestriction(ContainerResizeRestriction.UNIFORM_RESIZABLE.value)

    private suspend fun setRestriction(value: Int): Boolean {
        changed = changed || originalRestriction != value
        updateRestriction(value)
        return withTimeoutOrNull(2_000) {
            while (readRestriction.invoke(container) as Int != value) delay(20)
            true
        } == true
    }

    private fun updateRestriction(value: Int) {
        val builderClass =
            Class.forName("com.spatial.app.SpatialContainerParams\$WindowGroupParamsBuilder")
        val builder = builderClass.getConstructor(String::class.java).newInstance("updater")
        builderClass.getMethod("setResizeRestriction", Int::class.javaPrimitiveType)
            .invoke(builder, value)
        val params = builderClass.getMethod("build").invoke(builder)
        val paramsClass = Class.forName("com.spatial.app.SpatialContainerParams")
        // CHANGE_RESIZE_RESTRICTION = 1; update only this field on this window.
        managerClass.getMethod("updateSpatialContainer",
            Int::class.javaPrimitiveType, paramsClass, Int::class.javaPrimitiveType)
            .invoke(manager, containerId, params, 1)
    }

    override fun close() {
        if (!changed) return
        changed = false
        // Default containers can be shared by the app's Activities. Returning
        // to the launcher must restore its original freely resizable window.
        updateRestriction(originalRestriction)
    }
}
