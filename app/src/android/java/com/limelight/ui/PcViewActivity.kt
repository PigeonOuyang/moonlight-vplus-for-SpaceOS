package com.limelight.ui

/** Android navigation stays in the original separate settings Activity. */
open class PcViewActivity : ThemedActivity() {
    fun openSettingsPage(): Boolean = false
    fun isSettingsPageVisible(): Boolean = false
    fun handleSettingsPageBack(): Boolean = false
    fun restoreSettingsPageIfNeeded() {}
    protected open fun onEmbeddedSettingsClosed() {}
    protected open fun onEmbeddedSettingsOpened() {}
    fun refreshSettingsPageAccent() {}
}
