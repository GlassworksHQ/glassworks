/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import dev.glassworks.engine.vitro.ui.GeckoMarkerRun
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.unspaceBidiMarks
import kotlin.math.ceil

/** A row keeps the clusters at the paragraph's visual start, up to the ellipsis (#3045, #3111). */
internal object RowTextCut {
    fun fromRight(dir: TextDirectionHeuristic): Boolean =
        dir === TextDirectionHeuristics.RTL || dir === TextDirectionHeuristics.FIRSTSTRONG_RTL

    fun applies(text: CharSequence, keep: Int, dir: TextDirectionHeuristic): Boolean =
        keep != GeckoTextCut.WHOLE && (fromRight(dir) || (!dir.isRtl(text, 0, text.length) && GeckoTextCut.hasRtl(text)))

    /** Null when the marker leaves no visible cluster, so the row clips the line bare. */
    fun prefix(text: CharSequence, paint: TextPaint, width: Int, density: Float, rtl: Boolean): String? {
        val box = width.toFloat()
        val kept = if (rtl) GeckoTextCut.rtlPrefix(text, paint, box, density) else GeckoTextCut.ltrPrefix(text, paint, box, density)
        return kept.ifEmpty { null }
    }

    /**
     * [kept] chars (a [prefix], or the logical start Android's ellipsis keeps) and the "…", a run of its own as Gecko's
     * marker is (not kerned against the last kept char), on one line at least [width] px wide that isn't cut again.
     */
    fun layout(kept: CharSequence, paint: TextPaint, width: Int, alignment: Layout.Alignment, dir: TextDirectionHeuristic): Layout {
        val shown = SpannableStringBuilder(kept).also { unspaceBidiMarks(it) }.append(GeckoTextCut.ELLIPSIS).apply {
            setSpan(GeckoMarkerRun(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val w = ceil(Layout.getDesiredWidth(shown, paint).toDouble()).toInt().coerceAtLeast(width.coerceAtLeast(1))
        return StaticLayout.Builder.obtain(shown, 0, shown.length, paint, w).setAlignment(alignment).setTextDirection(dir)
            .setLineSpacing(0f, 1f).setIncludePad(false).withFallbackSpacing().build()
    }
}
