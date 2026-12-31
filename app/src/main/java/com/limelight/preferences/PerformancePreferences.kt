package com.limelight.preferences

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.limelight.spatial.WindowStreamContract

/**
 * Resolves the SharedPreferences namespace for performance/jitter panels.
 *
 * The main stream keeps the original files and keys. Window-stream slots use
 * per-slot files so toggling, styling or positioning a panel in one window
 * never races the main stream or another window-stream process. Missing
 * per-slot values fall back to the global defaults once, then persist locally.
 */
object PerformancePreferences {
    const val DEFAULT_PERF_PREFS_BASE = "performance_preferences"
    const val OVERLAY_PREFS_BASE = "performance_overlay"
    const val SPATIAL_PERFORMANCE_PREFS_BASE = "spatial_performance_overlay"
    const val SPATIAL_JITTER_PREFS_BASE = "spatial_jitter_monitor"
    const val JITTER_OVERLAY_PREFS_BASE = "jitter_monitor_overlay"

    fun windowSlot(context: Context): Int? {
        val activity = context as? Activity ?: return null
        return WindowStreamContract.windowSlot(activity.intent)
    }

    fun prefsName(baseName: String, slot: Int?): String =
        if (slot == null) baseName else "window${slot}_$baseName"

    fun defaultPrefsName(slot: Int?): String = prefsName(DEFAULT_PERF_PREFS_BASE, slot)

    fun defaultPrefs(context: Context): SharedPreferences {
        val slot = windowSlot(context) ?: return PreferenceManager.getDefaultSharedPreferences(context)
        return context.getSharedPreferences(defaultPrefsName(slot), Context.MODE_PRIVATE)
    }

    fun overlayPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(prefsName(OVERLAY_PREFS_BASE, windowSlot(context)), Context.MODE_PRIVATE)

    fun spatialPrefs(context: Context, baseName: String): SharedPreferences =
        context.getSharedPreferences(prefsName(baseName, windowSlot(context)), Context.MODE_PRIVATE)

    fun jitterOverlayPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(prefsName(JITTER_OVERLAY_PREFS_BASE, windowSlot(context)), Context.MODE_PRIVATE)

    fun editDefault(context: Context): SharedPreferences.Editor = defaultPrefs(context).edit()

    fun contains(context: Context, key: String): Boolean {
        val slot = windowSlot(context)
        if (slot == null) return PreferenceManager.getDefaultSharedPreferences(context).contains(key)
        return defaultPrefs(context).contains(key) ||
            PreferenceManager.getDefaultSharedPreferences(context).contains(key)
    }

    fun getBoolean(context: Context, key: String, defaultValue: Boolean): Boolean {
        val slot = windowSlot(context)
        if (slot == null) return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, defaultValue)
        val scoped = defaultPrefs(context)
        if (scoped.contains(key)) return scoped.getBoolean(key, defaultValue)
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, defaultValue)
    }

    fun getInt(context: Context, key: String, defaultValue: Int): Int {
        val slot = windowSlot(context)
        if (slot == null) return PreferenceManager.getDefaultSharedPreferences(context).getInt(key, defaultValue)
        val scoped = defaultPrefs(context)
        if (scoped.contains(key)) return scoped.getInt(key, defaultValue)
        return PreferenceManager.getDefaultSharedPreferences(context).getInt(key, defaultValue)
    }

    fun getString(context: Context, key: String, defaultValue: String?): String? {
        val slot = windowSlot(context)
        if (slot == null) return PreferenceManager.getDefaultSharedPreferences(context).getString(key, defaultValue)
        val scoped = defaultPrefs(context)
        if (scoped.contains(key)) return scoped.getString(key, defaultValue)
        return PreferenceManager.getDefaultSharedPreferences(context).getString(key, defaultValue)
    }

    fun getStringSet(context: Context, key: String, defaultValue: Set<String>?): Set<String>? {
        val slot = windowSlot(context)
        if (slot == null) {
            return PreferenceManager.getDefaultSharedPreferences(context).getStringSet(key, defaultValue)
        }
        val scoped = defaultPrefs(context)
        if (scoped.contains(key)) return scoped.getStringSet(key, defaultValue)
        return PreferenceManager.getDefaultSharedPreferences(context).getStringSet(key, defaultValue)
    }
}
