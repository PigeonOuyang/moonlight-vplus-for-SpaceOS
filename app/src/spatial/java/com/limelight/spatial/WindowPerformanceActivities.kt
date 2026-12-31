package com.limelight.spatial

/**
 * Per-slot overlay hosts. Each slot's Game lives in `:windowN`, so its
 * performance/jitter host Activity must run in the same process to mount the
 * reparented panel view and resolve its process-local session.
 */
internal val windowPerformanceActivityClasses: List<Class<out PerformanceWindowActivity>> = listOf(
    PerformanceWindowActivity1::class.java,
    PerformanceWindowActivity2::class.java,
    PerformanceWindowActivity3::class.java,
    PerformanceWindowActivity4::class.java,
    PerformanceWindowActivity5::class.java,
    PerformanceWindowActivity6::class.java,
    PerformanceWindowActivity7::class.java,
    PerformanceWindowActivity8::class.java
)

internal val windowJitterActivityClasses: List<Class<out JitterWindowActivity>> = listOf(
    JitterWindowActivity1::class.java,
    JitterWindowActivity2::class.java,
    JitterWindowActivity3::class.java,
    JitterWindowActivity4::class.java,
    JitterWindowActivity5::class.java,
    JitterWindowActivity6::class.java,
    JitterWindowActivity7::class.java,
    JitterWindowActivity8::class.java
)

class PerformanceWindowActivity1 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(1)
}

class PerformanceWindowActivity2 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(2)
}

class PerformanceWindowActivity3 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(3)
}

class PerformanceWindowActivity4 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(4)
}

class PerformanceWindowActivity5 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(5)
}

class PerformanceWindowActivity6 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(6)
}

class PerformanceWindowActivity7 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(7)
}

class PerformanceWindowActivity8 : PerformanceWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.performance(8)
}

class JitterWindowActivity1 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(1)
}

class JitterWindowActivity2 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(2)
}

class JitterWindowActivity3 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(3)
}

class JitterWindowActivity4 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(4)
}

class JitterWindowActivity5 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(5)
}

class JitterWindowActivity6 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(6)
}

class JitterWindowActivity7 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(7)
}

class JitterWindowActivity8 : JitterWindowActivity() {
    override val panelWindowId: String get() = PerformanceOverlayWindowIds.jitter(8)
}
