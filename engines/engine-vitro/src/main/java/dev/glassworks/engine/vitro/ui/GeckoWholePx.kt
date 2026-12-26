/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.max

/** The two widths of one text differ by less than this, px. */
private const val APART_PX = 0.5f

/**
 * The whole px this one-line text needs for GeckoView to show all of it, [now] where that's enough: Android asked for [now]. Android's width
 * of a text can be a hair under a whole px and GeckoView's a hair over: "Living room" at 24 px and a weight of 500 is 127.98 and 128.03.
 * What gave it the 128 px it had asked for got "Living roo…", with all the room there was. A text that's a whole px wide to a hair, Android
 * cuts itself in the width it asked for ("Guest room" at 111.0): it needs a px more, whatever GeckoView's width is. Only for a text no limit
 * made narrower.
 */
internal fun TextView.geckosWholePx(now: Int, paint: Paint): Int {
    val line = layout?.takeIf { it.lineCount == 1 } ?: return now
    val cut = line.getEllipsisCount(0) > 0
    if (!cut && now - line.getLineWidth(0) !in 0f..APART_PX) return now
    val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
    val shown = transformationMethod?.getTransformation(text, this) ?: text
    return max(if (cut) now + 1 else now, ceil(GeckoTextCut.cachedAdvances(shown, paint, au).sum() / au.toDouble()).toInt())
}
