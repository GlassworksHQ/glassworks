/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.text.Layout
import android.text.TextPaint
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.isBidiControl
import dev.glassworks.engine.vitro.ui.GeckoCutText
import java.text.Bidi
import kotlin.math.floor
import kotlin.math.roundToLong

/** What a one-line text's "…" is on a panel, for a host comparison whose reference is Chromium's (#5245). */
internal object PanelEllipsis {
    /**
     * Whether GeckoView draws no "…" on [vt]'s line because its box is too narrow for one. Chromium keeps the marker
     * there and cuts it at the box, so the reference has an ellipsis no panel shows.
     *
     * Gecko's rule (layout/generic/TextOverflow.cpp at FIREFOX_159_0_RELEASE, 9a2dc53c369c): `ExamineLineFrames` looks
     * for visible text between the content edges less the marker's width. With none found, its `retryEmptyLine` pass
     * (:602-640) sets `mIEnd.mActive = false` and examines the line again without the marker. A cluster is visible when
     * it fits whole (nsTextFrame.cpp:7634-7689, `MeasureCharClippedText`). So the "…" goes when the line's first cluster
     * and the "…" together are wider than the box.
     *
     * From measured widths alone, in Gecko's app units: [vt]'s font and its view's content box, never what Vitro chose to
     * draw. Only for a left-to-right text alone on its line: an icon before it is visible content of its own.
     */
    fun tooNarrow(vt: VitroText, density: Float): Boolean {
        val view = vt.view as? TextView ?: return false
        val text = vt.normalized
        if (view.maxLines != 1 || (view as? GeckoCutText)?.afterInline == true || text.isEmpty()) return false
        if (!Bidi(text, Bidi.DIRECTION_LEFT_TO_RIGHT).isLeftToRight) return false
        val box = (view as? GeckoCutText)?.exactBox ?: (view.width - view.compoundPaddingLeft - view.compoundPaddingRight).toFloat()
        val units = (60 / density).roundToLong().coerceAtLeast(1)
        val font = TextPaint(vt.paint).apply { letterSpacing = 0f; textSize = floor(vt.paint.textSize * 64 + 0.5f) }
        fun first(s: String): Long {
            val widths = FloatArray(s.length).also { font.getTextWidths(s, it) }
            return ((widths.firstOrNull { it > 0f } ?: 0f) / 64.0 * units).roundToLong()
        }
        val spacing = (vt.paint.letterSpacing * vt.paint.textSize * units).toDouble().roundToLong()
        return first(text) + spacing + first("…") > (box.toDouble() * units).roundToLong()
    }

    /**
     * Where Vitro's own "…" cuts [vt]'s text, for a one-line [layout] that holds it as text: the end of the last piece it
     * shows, as an offset into the text, which is what the capture records of HA's (texts.mjs, `oneLineCut`). Null with no
     * "…" at its end, or when it shows the whole text before one.
     *
     * In a text of mixed directions the cut takes what sits at the line's end, which can be the middle of the text: "עוצמה
     * Turbo 2 גבוהה" shows as "עוצמה rbo 2…". Vitro puts a direction mark where it leaves such a piece out
     * (GeckoTextCut.visualPrefix). The text after a mark has to be found at one place only, or it's no cut of this text.
     */
    fun ownCut(vt: VitroText, layout: Layout): Int? {
        val shown = layout.text.toString()
        if (layout.lineCount != 1 || !shown.endsWith('…')) return null
        val text = vt.text.toString()
        var at = 0
        var i = 0
        var skipped = false
        val end = shown.length - 1
        while (i < end) {
            val marked = shown[i].isBidiControl() && text.getOrNull(at) != shown[i]
            if (marked) i++
            var to = i
            while (to < end && (!shown[to].isBidiControl() || (!marked && to == i))) to++
            val piece = shown.substring(i, to)
            val from = when {
                text.startsWith(piece, at) -> at
                !marked || piece.isBlank() -> return null
                else -> text.indexOf(piece, at).takeIf { it >= 0 && text.indexOf(piece, it + 1) < 0 } ?: return null
            }
            if (from > at) skipped = true
            at = from + piece.length
            i = to
        }
        return at.takeIf { it < text.length || skipped }
    }
}
