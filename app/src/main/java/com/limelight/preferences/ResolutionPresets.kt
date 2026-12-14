package com.limelight.preferences

/** Fixed modes from shipping displays, plus the SpaceOS maximum window size. */
internal object ResolutionPresets {
    val values = listOf(
        Resolution(2560, 1440),
        Resolution(2560, 1600),
        Resolution(2560, 2880),
        Resolution(2732, 2048),
        Resolution(2752, 2064),
        Resolution(2880, 1800),
        Resolution(2880, 1920),
        Resolution(3120, 2080),
        Resolution(3200, 2000),
        Resolution(3440, 1440),
        Resolution(3840, 1600),
        Resolution(3840, 2160),
        Resolution(3840, 2400),
        Resolution(3840, 2560),
        Resolution(5120, 1440),
        Resolution(5120, 2160),
        Resolution(5120, 2880),
        // SpaceOS maximum window size at the verified system density.
        Resolution(5400, 3600)
    )
}
