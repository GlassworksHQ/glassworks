/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.widget.LinearLayout

/**
 * Gives the views of a horizontal [LinearLayout], [rowWidth] px wide, the edges they're drawn at. GeckoView adds
 * widths, gaps and paddings up uncut and rounds each edge once; cut one by one, as a LinearLayout's own margins are,
 * they add up from view to view (#3493). A right-to-left row is laid out in reading order and mirrored after, so it's
 * [put] from its right edge. Called as the row measures, before its views do.
 */
internal class RowPlacer(private val row: View, private val rowWidth: Int, private val rtl: Boolean) {
    private var at = 0

    /** [v], the next one in reading order, from [from] to [to], px from the row's left. */
    fun put(v: View, from: Int, to: Int) {
        val start = if (rtl) rowWidth - to else from
        (v.layoutParams as LinearLayout.LayoutParams).apply {
            width = to - from
            weight = 0f
            marginStart = start - at
            marginEnd = 0
            // Android reads them only as left and right margins, which it works out when the params are set.
            resolveLayoutDirection(row.layoutDirection)
        }
        at = start + to - from
    }
}
