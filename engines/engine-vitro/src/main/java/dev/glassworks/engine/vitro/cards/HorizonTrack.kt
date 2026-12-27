/* SPDX-License-Identifier: MIT
 * Adapted from rejuvenate/lovelace-horizon-card v1.5.3 for Vitro's native Android views.
 * Copyright (c) 2021 AitorDB, (c) 2023 rejuvenate/lovelace-horizon-card.
 * See THIRD-PARTY-NOTICES.md and LICENSES/MIT-horizon-card.txt. */

package dev.glassworks.engine.vitro.cards

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sign

/** The release calls getPointAtLength on its SVG before and after scaling the two cubic curves.
 * Tabulate one symmetric half once per solar day. 128 chords keep the error below 0.02 viewBox units. */
internal class HorizonTrack(val day: SolarDay, flip: Boolean, zone: TimeZone) {
    private class Curve(val scale: Double) {
        private val lengths = DoubleArray(129)
        private fun x(t: Double) = 5 + t * (295.002 + t * (-75.006 + 50.004 * t))
        private fun y(t: Double) = scale * (146 - 126 * t * t * (3 - 2 * t))

        init {
            for (i in 1..lengths.lastIndex) {
                val t = i.toDouble() / lengths.lastIndex
                val prev = (i - 1).toDouble() / lengths.lastIndex
                lengths[i] = lengths[i - 1] + hypot(x(t) - x(prev), y(t) - y(prev))
            }
        }

        fun point(delta: Long): Point {
            val distance = lengths.last() * (1 - abs(delta) / 43_200_000.0).coerceIn(0.0, 1.0)
            val index = lengths.binarySearch(distance)
            val t = (if (index >= 0) index.toDouble() else {
                val left = -index - 2
                left + (distance - lengths[left]) / (lengths[left + 1] - lengths[left])
            }) / lengths.lastIndex
            return Point(if (delta > 0) 550 - x(t) else x(t), y(t))
        }
    }

    class Point(val x: Double, val y: Double)

    private val sunrise = day.rise?.let { it - day.noon } ?: run {
        val month = Calendar.getInstance(zone).apply { timeInMillis = day.noon }.get(Calendar.MONTH)
        if ((month in 2..8) == flip) 0L else -43_200_000L
    }
    val scale = 63 / (63 + abs(original.point(sunrise).y - 83))
    private val curve = Curve(scale)
    val horizon = curve.point(sunrise).y
    private val hasBoth = day.rise != null && day.set != null
    val riseX = if (hasBoth) curve.point(sunrise).x else -10.0
    val setX = if (hasBoth) curve.point(checkNotNull(day.set) - day.noon).x else -10.0
    fun sun(now: Long) = curve.point(now - day.noon)
    fun moon(pos: HorizonPosition, flip: Boolean): Point {
        val x = 19 + 512 * pos.moonAzimuth / 360
        val y = 84 - 70 * ln(1 + abs(pos.moonAltitude) / 2) / ln(46.0) * sign(pos.moonAltitude) * scale
        return Point(if (flip) 550 - x else x, y)
    }

    private companion object {
        val original = Curve(1.0)
    }
}
