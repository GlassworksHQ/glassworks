/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.data.HaDisplay
import org.json.JSONArray
import org.json.JSONObject

/** A CSS color, or `[r, g, b]` as modern-circular-gauge and bar-card accept, or null. */
internal fun configColor(raw: Any?): Int? = when (raw) {
    is String -> raw.takeIf { it.isNotBlank() }?.let { MarkdownInline.parseCssColor(it) }
    is org.json.JSONArray -> if (raw.length() >= 3) {
        Color.rgb(raw.optInt(0).coerceIn(0, 255), raw.optInt(1).coerceIn(0, 255), raw.optInt(2).coerceIn(0, 255))
    } else {
        null
    }
    else -> null
}

/** A number from config, or [fallback] when it's missing or not numeric (a template / entity id). */
internal fun configNumber(raw: JSONObject, key: String, fallback: Double): Double {
    val v = raw.opt(key) ?: return fallback
    return when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull() ?: fallback
        else -> fallback
    }.takeIf { !it.isNaN() && !it.isInfinite() } ?: fallback
}

/** `12.0` → `12`, `12.345` → `12.3`; [decimals] pins the digits when set. */
internal fun formatNumber(v: Double, decimals: Int? = null): String = when {
    decimals != null -> HaDisplay.formatFixed(v, decimals.coerceIn(0, 6))
    v == Math.rint(v) && kotlin.math.abs(v) < 1e12 -> HaDisplay.formatFixed(v, 0)
    kotlin.math.abs(v) >= 100.0 -> HaDisplay.formatFixed(v, 0)
    else -> HaDisplay.formatFixed(v, 1)
}
