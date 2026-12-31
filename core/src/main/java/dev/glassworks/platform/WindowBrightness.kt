/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.content.Context
import android.os.Build

/** What the device takes as a window's brightness (`WindowManager.LayoutParams.screenBrightness`). */
internal object WindowBrightness {
    /**
     * The least a window may ask for while awake, as the device says it (0 where any value is taken). Android 11 and
     * later don't raise a value below their minimum: they ignore it and light the screen at the system's own setting,
     * so 3% on a Shelly Wall Display XL (its minimum is 3.5%) came out as 47% (#3912). Older versions raise it themselves.
     */
    fun least(context: Context): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0f
        val res = context.resources
        fun float(name: String) = runCatching { res.getFloat(res.getIdentifier(name, "dimen", "android")) }.getOrNull()
        return least(
            float("config_screenBrightnessSettingMinimumFloat"), float("config_screenBrightnessSettingMaximumFloat"),
            float("config_screenBrightnessSettingDefaultFloat"),
            runCatching { res.getInteger(res.getIdentifier("config_screenBrightnessSettingMinimum", "integer", "android")) }.getOrNull(),
        )
    }

    /**
     * Whether 0 turns the backlight off, as far as Android says: Android 10 and older pass a 0 on where the device's
     * minimum is 0 (the lululemon Mirror's), and raise it anywhere else. Newer ones keep 0 for the least light there is.
     */
    fun goesOff(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.R && runCatching {
        context.resources.run { getInteger(getIdentifier("config_screenBrightnessSettingMinimum", "integer", "android")) }
    }.getOrNull() == 0

    /**
     * As PowerManagerService reads it: a device's three floats count only when it sets them all, and with one left at
     * -2 (not set) or missing, its 1 to 255 values do ([integer]). 0 when it says neither.
     */
    fun least(min: Float?, max: Float?, default: Float?, integer: Int?): Float {
        val floats = listOf(min, max, default).all { it != null && it != -2f }
        val least = (if (floats) min else integer?.let { (it - 1) / 254f }) ?: return 0f
        // A hair above: Android compares floats, and one rounded below its own is ignored too.
        return (least + 0.0005f).coerceIn(0f, 1f)
    }
}
