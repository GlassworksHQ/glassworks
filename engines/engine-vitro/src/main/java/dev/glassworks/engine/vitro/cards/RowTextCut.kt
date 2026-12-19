/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextPaint
import dev.glassworks.engine.vitro.ui.GeckoMarkerRun
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import kotlin.math.ceil

/**
 * The cut of an entities row's name that is a left-to-right line holding right-to-left text, as Gecko cuts it (#3045):
 * the clusters that fit from the visual left ([GeckoTextCut.ltrCut]), for a Hebrew name its last letters, then the "…".
 * When none with ink fits, Gecko clips the line bare, and so does the row (its name [squeezes]).
 */
internal object RowTextCut {
    /**
     * Whether a cut ([keep] chars of [text], not [GeckoTextCut.WHOLE]) of a [dir] paragraph is such a line. Not in a
     * right-to-left page ([pageRtl]), whose names keep their logical cut (#3027 tracks those pages).
     */
    fun applies(text: CharSequence, keep: Int, dir: TextDirectionHeuristic, pageRtl: Boolean): Boolean =
        !pageRtl && keep != GeckoTextCut.WHOLE && !dir.isRtl(text, 0, text.length) && GeckoTextCut.hasRtl(text)

    /** The clusters Gecko keeps before the "…" in [width] px, or null when it clips the line bare. */
    fun prefix(text: CharSequence, paint: TextPaint, width: Int, density: Float, keep: Int): String? =
        GeckoTextCut.ltrCut(text, paint, width.toFloat(), density, keep, GeckoTextCut.CLIP).second

    /**
     * [kept] chars (a [prefix], or the logical start Android's ellipsis keeps) and the "…", a run of its own as Gecko's
     * marker is (not kerned against the last kept char), on one line at least [width] px wide that isn't cut again.
     */
    fun layout(kept: CharSequence, paint: TextPaint, width: Int, alignment: Layout.Alignment, dir: TextDirectionHeuristic): Layout {
        val shown = SpannableStringBuilder(kept).append(GeckoTextCut.ELLIPSIS).apply {
            setSpan(GeckoMarkerRun(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val w = ceil(Layout.getDesiredWidth(shown, paint).toDouble()).toInt().coerceAtLeast(width.coerceAtLeast(1))
        return StaticLayout.Builder.obtain(shown, 0, shown.length, paint, w).setAlignment(alignment).setTextDirection(dir)
            .setLineSpacing(0f, 1f).setIncludePad(false).withFallbackSpacing().build()
    }
}
