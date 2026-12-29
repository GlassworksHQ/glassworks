/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import kotlin.math.roundToInt

/**
 * Where HA's brightness slider sits for a `brightness` (0..255): `max(round(b * 100 / 255), 1)` percent on a 1..100
 * slider, so 5 % is (5 - 1) / 99 of the way.
 */
internal fun brightnessPercent(brightness: Int): Int = (brightness * 100f / 255f).roundToInt().coerceIn(1, 100)

internal fun brightnessFraction(brightness: Int): Float = (brightnessPercent(brightness) - 1) / 99f

/** HA's `lightSupportsBrightness`: a supported color mode other than `onoff` (and `unknown`). */
internal fun lightSupportsBrightness(s: EntityState): Boolean =
    (s.attributes["supported_color_modes"] as? List<*>)?.any { it in BRIGHTNESS_MODES } == true

private val BRIGHTNESS_MODES = setOf("brightness", "color_temp", "hs", "xy", "rgb", "rgbw", "rgbww", "white")
