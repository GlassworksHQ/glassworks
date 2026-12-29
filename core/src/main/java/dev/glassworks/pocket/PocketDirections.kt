/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Intent
import android.net.Uri
import java.math.BigDecimal
import java.util.Locale

/** HA's Android navigationUrl. A geo URI can appear in the launch exception, so never log it. */
internal fun openPocketDirections(latitude: Double, longitude: Double, launch: (Intent) -> Unit): Boolean {
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
    fun decimal(value: Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    val point = String.format(Locale.ROOT, "%s,%s", decimal(latitude), decimal(longitude))
    return try {
        launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: RuntimeException) {
        false
    }
}
