@file:Suppress("DEPRECATION")
package com.limelight.preferences

import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.limelight.ui.ThemedComponentActivity
import java.util.concurrent.atomic.AtomicLong

/** A real content/lifecycle host, never an Activity embedded as a View. */
class SettingsContentHost(
    val activity: ComponentActivity,
    val window: Window,
    val intent: Intent,
    private val close: () -> Unit,
    val setResult: (Int, Intent?) -> Unit = { result, data -> activity.setResult(result, data) },
    val activityResultRegistry: ActivityResultRegistry = activity.activityResultRegistry
) {
    fun finish() = close()
}

/** The original child page controller can run in either its Activity or a native dialog. */
open class SettingsContentController(val host: SettingsContentHost) :
    ContextWrapper(host.activity), SavedStateRegistryOwner, ViewModelStoreOwner,
    OnBackPressedDispatcherOwner, KeyEvent.Callback {
    val activity: ComponentActivity get() = host.activity
    val window: Window get() = host.window
    val windowManager: WindowManager get() = activity.windowManager
    val layoutInflater: LayoutInflater get() = LayoutInflater.from(this)
    val intent: Intent get() = host.intent
    val currentFocus: View? get() = window.currentFocus
    var title: CharSequence = ""
    var isFinishing = false
        private set
    var isDestroyed = false
        private set
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    override val onBackPressedDispatcher = OnBackPressedDispatcher { finish() }
    private val resultLaunchers = mutableMapOf<Int, ActivityResultLauncher<Intent>>()
    private var resultPrefix = "settings.content.${sequence.incrementAndGet()}."
    private val restoredRequests = mutableSetOf<Int>()

    open fun onCreate(savedInstanceState: Bundle?) {
        savedState.performAttach()
        savedState.performRestore(savedInstanceState)
        resultPrefix = savedInstanceState?.getString("results.prefix") ?: resultPrefix
        restoredRequests += savedInstanceState?.getIntArray("results.requests")?.toList().orEmpty()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }
    open fun onStart() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        // Reattach pending system-picker results after the original content has inflated.
        restoredRequests.toList().forEach(::resultLauncher)
        restoredRequests.clear()
    }
    open fun onResume() { registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
    open fun onPause() { registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
    open fun onStop() { registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
    open fun onDestroy() {
        isDestroyed = true
        resultLaunchers.values.forEach { it.unregister() }
        resultLaunchers.clear()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        viewModelStore.clear()
    }
    open fun onSaveInstanceState(outState: Bundle) {
        savedState.performSave(outState)
        outState.putString("results.prefix", resultPrefix)
        outState.putIntArray("results.requests", (resultLaunchers.keys + restoredRequests).toIntArray())
    }
    open fun onConfigurationChanged(configuration: Configuration) {}
    open fun onWindowFocusChanged(hasFocus: Boolean) {}
    open fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {}
    open fun onBackPressed() { onBackPressedDispatcher.onBackPressed() }
    open fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        window.superDispatchGenericMotionEvent(event)
    open fun dispatchKeyEvent(event: KeyEvent): Boolean =
        window.superDispatchKeyEvent(event) || event.dispatch(this, window.decorView.keyDispatcherState, this)
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = false
    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean = false
    override fun onKeyMultiple(keyCode: Int, count: Int, event: KeyEvent): Boolean = false
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_BACK) return false
        onBackPressed()
        return true
    }
    fun finish() {
        if (isFinishing) return
        isFinishing = true
        host.finish()
    }
    fun setResult(resultCode: Int, data: Intent? = null) = host.setResult(resultCode, data)
    fun runOnUiThread(action: Runnable) = activity.runOnUiThread(action)
    fun <T : View> findViewById(id: Int): T = window.findViewById(id)
    fun setContentView(layout: Int) { setContentView(layoutInflater.inflate(layout, null)) }
    fun setContentView(view: View) {
        window.decorView.setViewTreeLifecycleOwner(this)
        window.decorView.setViewTreeViewModelStoreOwner(this)
        window.decorView.setViewTreeSavedStateRegistryOwner(this)
        window.decorView.setViewTreeOnBackPressedDispatcherOwner(this)
        window.setContentView(view)
    }
    fun setContent(content: @Composable () -> Unit) {
        setContentView(ComposeView(this).apply { setContent(content) })
    }
    override fun startActivity(intent: Intent) {
        if (!SettingsContentLauncher.open(activity, intent)) activity.startActivity(intent)
    }
    private fun resultLauncher(requestCode: Int): ActivityResultLauncher<Intent> =
        resultLaunchers.getOrPut(requestCode) {
            host.activityResultRegistry.register(
                resultPrefix + requestCode, ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (!isDestroyed) onActivityResult(requestCode, result.resultCode, result.data)
            }
        }
    fun startActivityForResult(intent: Intent, requestCode: Int) =
        resultLauncher(requestCode).launch(intent)
    companion object {
        const val RESULT_OK = Activity.RESULT_OK
        private val sequence = AtomicLong()
    }
}

/** Android retains the original launchers and page UI; only the content is shared. */
abstract class SettingsContentActivity : ThemedComponentActivity() {
    protected abstract fun createContent(host: SettingsContentHost): SettingsContentController
    protected lateinit var content: SettingsContentController
        private set
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = createContent(SettingsContentHost(this, window, intent, ::finish))
        content.onCreate(savedInstanceState?.getBundle("settings.content"))
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { content.onBackPressed() }
        })
    }
    override fun onStart() { super.onStart(); content.onStart() }
    override fun onResume() { super.onResume(); content.onResume() }
    override fun onPause() { content.onPause(); super.onPause() }
    override fun onStop() { content.onStop(); super.onStop() }
    override fun onDestroy() { content.onDestroy(); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBundle("settings.content", Bundle().also(content::onSaveInstanceState))
        super.onSaveInstanceState(outState)
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        content.onConfigurationChanged(newConfig)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::content.isInitialized) content.onWindowFocusChanged(hasFocus)
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (::content.isInitialized) content.dispatchKeyEvent(event) else super.dispatchKeyEvent(event)
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        if (::content.isInitialized) content.dispatchGenericMotionEvent(event) else super.dispatchGenericMotionEvent(event)
    override fun onBackPressed() {
        if (::content.isInitialized) content.onBackPressed() else super.onBackPressed()
    }
}
