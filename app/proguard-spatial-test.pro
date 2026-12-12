# SpaceOS supplies these framework classes. The resize instrumentation test
# reaches SDK methods that the application does not otherwise call directly.
-dontwarn com.spatial.app.BaseAppContainer
-dontwarn com.spatial.app.SpatialContainerCallback
-dontwarn com.spatial.app.SpatialContainerManager
