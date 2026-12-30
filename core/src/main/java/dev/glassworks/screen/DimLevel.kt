/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import dev.glassworks.KioskPrefs
import kotlin.math.roundToInt

/**
 * How dark Dim gets (#5399), in percent: the one scale of **Dim to** on the panel, in Manage and in Home Assistant. In steps
 * of 5%, the least the screen's brightness is ever limited to. 0 is its lowest step, a [ScreenPolicy.blackout], except where
 * the screen has a [floor] ([ScreenPolicy.visibleFloor], the Mirror), which is the lowest there.
 */
internal class DimLevel(private val prefs: KioskPrefs, floor: Float?) {
    val min = (floor ?: 0f) * 100f

    /** Nothing between black and the first step above it leaves the screen dark by accident. */
    var percent: Float
        get() = maxOf((prefs.dimBrightness * 100f).roundToInt().toFloat(), min)
        set(v) {
            val step = if (v > 0f) maxOf((v / STEP).roundToInt(), 1) * STEP else 0f
            prefs.dimBrightness = step.coerceIn(min, MAX) / 100f
        }

    companion object {
        const val MAX = 50f
        const val STEP = 5f
    }
}
