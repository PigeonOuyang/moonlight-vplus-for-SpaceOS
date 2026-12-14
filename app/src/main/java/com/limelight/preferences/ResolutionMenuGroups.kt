package com.limelight.preferences

import kotlin.math.abs

internal data class ResolutionMenuGroup(
    val numerator: Int,
    val denominator: Int,
    val values: List<String>
) {
    val label: String get() = "$numerator:$denominator"
}

/** Display families use their customary ratios; each group orders sizes by pixel area. */
internal object ResolutionMenuGroups {
    private data class Ratio(val width: Int, val height: Int)

    private val landscapeRatios = listOf(
        Ratio(5, 4), Ratio(4, 3), Ratio(3, 2), Ratio(16, 10),
        Ratio(16, 9), Ratio(2, 1), Ratio(21, 9), Ratio(32, 9)
    )
    private val commonRatios = landscapeRatios +
        landscapeRatios.map { Ratio(it.height, it.width) } + Ratio(1, 1)

    fun from(values: List<String>): List<ResolutionMenuGroup> =
        values.distinct().mapNotNull { value ->
            val size = ResolutionValidator.parseResolution(value)
                ?.takeIf { it.width > 0 && it.height > 0 } ?: return@mapNotNull null
            Triple(value, size, ratio(size))
        }.groupBy { it.third }.map { (ratio, entries) ->
            ResolutionMenuGroup(ratio.width, ratio.height, entries.sortedWith(
                compareBy<Triple<String, Resolution, Ratio>> { it.second.width.toLong() * it.second.height }
                    .thenBy { it.second.width }.thenBy { it.second.height }
            ).map { it.first })
        }.sortedWith { left, right ->
            (left.numerator.toLong() * right.denominator)
                .compareTo(right.numerator.toLong() * left.denominator)
        }

    private fun ratio(size: Resolution): Ratio {
        val actual = size.width.toDouble() / size.height
        val closest = commonRatios.minBy { abs(actual / (it.width.toDouble() / it.height) - 1) }
        // 3440×1440, 3840×1600 and 5120×2160 are sold as 21:9 displays.
        if (abs(actual / (closest.width.toDouble() / closest.height) - 1) <= 0.03) return closest
        val divisor = gcd(size.width, size.height)
        return Ratio(size.width / divisor, size.height / divisor)
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}
