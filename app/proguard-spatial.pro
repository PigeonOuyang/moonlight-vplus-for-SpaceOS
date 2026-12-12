# Keep the SDK resize entry point callable from the instrumentation APK.
-keep class com.pico.spatial.ui.platform.resize.SpatialContainerUtils { *; }
# Keep the small platform adapter accessible for Spatial runtime tests.
-keep class com.limelight.spatial.SpatialPlatform { public *; }
# These classes are supplied by the SpaceOS framework.
-dontwarn com.spatial.app.BaseAppContainer
-dontwarn com.spatial.app.SpatialContainerCallback
-dontwarn com.spatial.app.SpatialContainerManager
