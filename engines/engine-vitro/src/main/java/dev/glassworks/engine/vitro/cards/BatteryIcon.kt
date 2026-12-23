/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** HA's `batteryLevelIcon` (src/common/entity/battery_icon.ts), for a battery that isn't said to be charging. */
internal fun batteryLevelIcon(level: Any?): String {
    val v = level?.toString()?.toDoubleOrNull()
    if (v == null) return when (level?.toString()) { "off" -> "mdi:battery"; "on" -> "mdi:battery-alert"; else -> "mdi:battery-unknown" }
    if (v <= 5) return "mdi:battery-alert-variant-outline"
    val round = (Math.round(v / 10) * 10).toInt()
    return if (round >= 100) "mdi:battery" else "mdi:battery-$round"
}
