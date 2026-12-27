/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max

/**
 * GeckoView's width of this view's one line, where that's more than the [px] whole px Android asked for, or where Android cuts the line in
 * them ([cut]); else null. Android's width of a text can be a hair under a whole px and GeckoView's a hair over: "Living room" at 24 px and a weight
 * of 500 is 127.98 and 128.03. In the 128 px it had asked for it got "Living roo…", with all the room there was. A text that's a whole px
 * wide to a hair ("Guest room" at 111.0), Android cuts itself in the px it asks for, and the view lays it out a px wider.
 */
internal fun TextView.geckosWidthPast(px: Int, cut: Boolean, paint: Paint): Float? {
    val line = layout?.takeIf { it.lineCount == 1 } ?: return null
    // Check the same lines that GeckoCutText.keepFor will ask NativeCut to check when given this width again.
    if (!cut && abs(px - line.getLineWidth(0)) >= NativeCut.FIT_EDGE_PX) return null
    val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
    val shown = transformationMethod?.getTransformation(text, this) ?: text
    val width = GeckoTextCut.cachedAdvances(shown, paint, au).sum() / au.toFloat()
    // With whole-pixel font metrics Android can ask for 78 px for “Custom” where Gecko measures 79.3 (#4650).
    return if (cut) max(width, px + 1f / au) else width.takeIf { it > px }
}
