# Keep the SDK resize entry point callable from the instrumentation APK.
-keep class com.pico.spatial.ui.platform.resize.SpatialContainerUtils { *; }
# Keep the small platform adapter accessible for Spatial runtime tests.
-keep class com.limelight.spatial.SpatialPlatform { public *; }
-keep class com.limelight.spatial.SpatialStreamControlBar { *; }
-keep class com.limelight.spatial.SpatialStreamControlBar$* { *; }
# Audio-haptics regressions bind a recording SDK driver across the APK boundary.
-keep class com.limelight.spatial.PicoControllerAudioHaptics { *; }
-keep class com.limelight.spatial.PicoHapticBuffer** { *; }
-keep class com.limelight.spatial.PicoPhfSession { *; }
-keep class com.limelight.spatial.PicoHapticEnvelope** { *; }
-keep class com.limelight.spatial.PicoAdaptiveHapticTransport { *; }
-keep interface com.limelight.spatial.PicoPhfApi { *; }
-keep interface com.limelight.spatial.PicoHapticTransport { *; }
# Legacy XML/ComposeView hosting creates this SDK implementation reflectively.
-keep class com.pico.spatial.ui.platform.SpatialHandControllerHapticImpl { *; }
-keep class com.limelight.binding.audio.ControllerAudioHapticsOutput { *; }
-keep class com.limelight.binding.audio.AudioVibrationService { *; }
-keep class com.moonlight.haptics.HapticFrame { *; }
# Stream control regressions read the active menu's segments and submenu identity.
-keep class com.limelight.gamemenu.GameMenuComposeUiState { *; }
-keep class com.limelight.gamemenu.GameMenuPageLayout { *; }
# Browse instrumentation reads native window geometry and shared controller state.
-keep class com.limelight.spatial.SpatialPresentation { *; }
-keep class com.limelight.spatial.SpatialPresentation$Entry { *; }
-keep class com.limelight.spatial.NativeSpatialWindows { *; }
-keep class com.limelight.spatial.SpatialPerformanceOverlay { *; }
-keep class com.limelight.spatial.SpatialPerformanceOverlay$* { *; }
-keep class com.limelight.spatial.PerformanceWindowActivity { *; }
-keep class com.limelight.spatial.JitterWindowActivity { *; }
-keep class com.limelight.spatial.PerformanceLayerPlacement { *; }
-keep class com.limelight.spatial.WindowStreamBuildMarker { *; }
-keep class com.limelight.spatial.PerformanceLayerPlacement$* { *; }
-keep class com.limelight.spatial.PerformanceNativeDrag { *; }
-keep class com.limelight.PerformanceOverlayManager { *; }
-keep class com.limelight.preferences.PreferenceConfiguration$PerfOverlayPosition { *; }
-keep class com.limelight.preferences.PreferenceConfiguration$PerfOverlayOrientation { *; }
-keep class com.limelight.spatial.SpatialBrowseBackdrop { *; }
-keep class com.limelight.spatial.SpatialBrowseBackdrop$* { *; }
# Background-source regressions exercise the upstream model across APKs.
-keep class com.limelight.preferences.BackgroundSource { *; }
-keep class com.limelight.preferences.BackgroundSource$* { *; }
-keep class com.limelight.ui.PixelMapBackgroundDrawable { *; }
-keepclassmembers class com.limelight.PcView {
    private com.limelight.spatial.SpatialBrowseBackdrop getBrowseBackdrop();
    private kotlinx.coroutines.Job backgroundLoadJob;
}
# The SDK alignment value class requires the JVM constructor bridge.
-keep class com.pico.spatial.ui.foundation.window.AugmentProperties { *; }
-keep class com.limelight.ui.PcViewActivity { *; }
-keep class com.limelight.preferences.SettingsContentLauncher { *; }
-keep class com.limelight.preferences.SettingsContentHost { *; }
-keep class com.limelight.preferences.SettingsContentController { *; }
-keepclassmembers class com.limelight.preferences.AddComputerManually {
    void setAddingState*(boolean);
}
# These classes are supplied by the SpaceOS framework.
-dontwarn com.spatial.app.BaseAppContainer
-dontwarn com.spatial.app.SpatialContainerCallback
-dontwarn com.spatial.app.SpatialContainerManager
# SpaceOS framework callback interface (android.view.SpaceViewHolder$ViewDragCallback)
# is not in the standard android.jar, so R8 must not strip the SDK implementation.
-keep class com.pico.spatial.core.container.e1 { *; }
