/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Paint
import android.text.TextPaint
import kotlin.math.abs

/**
 * Where Android's own ellipsis cuts a one-line text (`TextUtils.TruncateAt.END`), as [GeckoTextCut.keep] answers for
 * GeckoView's: [GeckoTextCut.WHOLE], [GeckoTextCut.CLIP] or how many chars stay before the "…". At the paint's own size,
 * in float px, as StaticLayout ellipsizes a line (`calculateEllipsis`): the text fits when its width is at most the box;
 * else it keeps each cluster while the clusters so far and the "…" end at or before the box.
 *
 * GeckoView cuts at app units with its own rounding ([GeckoTextCut]), so the two can keep a character or two apart at
 * the same box. Copying Gecko's cut point exactly cost a measure at 32 times the font size for every cut label on the
 * main thread; since 2026-12-03 Vitro's one-line labels take Android's, and the device parity gate allows two
 * characters ([dev.glassworks.engine.vitro.parity.ParityGates.CUT_SLACK_CHARS], test code). How many lines a text
 * takes and where they break still follow Gecko exactly ([GeckoWrap]): that sets a card's height.
 *
 * Like GeckoView, a box with no room for one visible character before the "…" drops the marker: [GeckoTextCut.CLIP],
 * and the caller draws the text clipped at its box.
 *
 * Three edges change how a label looks, not just where it's cut, and there the answer is Gecko's own
 * ([GeckoTextCut.keep], at the [TextPaint]'s density; device parity runs, 150 px cards):
 * - whether it gets its "…" at all: where Android keeps one visible character before the "…" or none ("Last" cut off
 *   bare where HA showed "L…");
 * - whether it's cut at all: a text within [FIT_EDGE_PX] of its box (HA's "Back" whole, Android's "Ba…");
 * - whether a space stays before the "…": where Android's cut sits right beside whitespace ("Pause …" against "Pause…",
 *   #5688).
 * Only those labels pay Gecko's measure.
 */
internal object NativeCut {
    /** How near its box a text's width is (either side) for Gecko to say whether it fits: device px. */
    const val FIT_EDGE_PX = 1f

    /** Android 15 can trim a whole space from the measured line. Gecko includes it, even at the end. */
    fun nearFit(width: Float, box: Float, paint: Paint): Boolean {
        val delta = abs(width - box)
        return delta < FIT_EDGE_PX || paint.letterSpacing != 0f && LetterSpacing.trimsEdges &&
            delta < FIT_EDGE_PX + abs(paint.letterSpacing * paint.textSize * paint.textScaleX)
    }

    /** Px a pair's kerning has to move the "…" to count (the paints are linear, so a pair without one measures to the float). */
    private const val KERN_EPSILON = 0.05f

    /** Device px of letter-spacing on the "…" before Android's inline ellipsis measurably shifts or clips it. */
    internal const val MARKER_SPACING_PX = 0.5f

    /** Invocations of [keep] (tests verifying [GeckoCutText] reuses its first answer instead of measuring twice). */
    internal var keepCalls = 0

    private val unspaced = object : ThreadLocal<Paint>() {
        override fun initialValue() = Paint()
    }

    /** Width of `"…"` without [paint]'s letter-spacing, as Gecko's `MakeEllipsisTextRun` shapes it. */
    internal fun ellipsisWidth(paint: Paint): Float {
        if (paint.letterSpacing == 0f) return paint.measureText(GeckoTextCut.ELLIPSIS)
        val p = unspaced.get()!!.apply { set(paint); letterSpacing = 0f }
        return p.measureText(GeckoTextCut.ELLIPSIS)
    }

    /** Whether [paint]'s letter-spacing widens or shifts an inline `"…"` by at least [MARKER_SPACING_PX]. */
    internal fun ellipsisSpaced(paint: Paint): Boolean =
        paint.letterSpacing != 0f && abs(paint.letterSpacing * paint.textSize) >= MARKER_SPACING_PX

    /**
     * Whether Android's own inline `"…"` needs [GeckoMarkerRun] for [shown] cut at [keep]: either the last kept glyph
     * kerns against `"…"` ("P…"), or [paint]'s letter-spacing widens/shifts `"…"` visibly.
     */
    internal fun ellipsisNeedsOwnRun(shown: CharSequence, keep: Int, paint: Paint): Boolean {
        if (keep <= 0 || keep >= shown.length) return false
        return ellipsisSpaced(paint) || ellipsisKerns(shown, keep, paint)
    }

    /**
     * Whether a cut at [keep] sits right beside whitespace (before a space Android dropped, or after one Android kept):
     * keeping or dropping that space changes how the ellipsis sits ("Pause …" against "Pause…", #5688), so Gecko's
     * exact advances and marker decide it ([GeckoTextCut.keep]).
     */
    internal fun atSpaceEdge(text: CharSequence, keep: Int): Boolean =
        keep in 1 until text.length && (text[keep].isWhitespace() || text[keep - 1].isWhitespace())

    /**
     * Whether Android's own "…" would kern against the last of the [keep] chars it keeps ("P…": Roboto pulls the dots
     * under the P's arm). Android shapes the kept text and its ellipsis as one run, where Gecko lays the marker out as a
     * run of its own and sets it after the last kept glyph at its plain advance ([Cut] does the same).
     */
    internal fun ellipsisKerns(shown: CharSequence, keep: Int, paint: Paint): Boolean {
        if (keep <= 0 || keep >= shown.length) return false
        val from = if (keep >= 2 && Character.isLowSurrogate(shown[keep - 1]) && Character.isHighSurrogate(shown[keep - 2])) keep - 2 else keep - 1
        val last = shown.subSequence(from, keep).toString()
        val ellipsis = GeckoTextCut.ELLIPSIS
        return abs(paint.measureText(last + ellipsis) - paint.measureText(last) - paint.measureText(ellipsis)) > KERN_EPSILON
    }

    /**
     * How much of [text] Android keeps on one line [box] device px wide, drawn with [paint]. [width], when known, is
     * [text]'s width in [paint] (`paint.measureText`, or BoringLayout's, rounded up), so a caller that keeps it measures
     * nothing for a text that fits by more than a px or two. A [TextPaint]'s density is what Gecko's answer at the edges
     * uses; a bare `TextPaint()` has 1, a plain [Paint] none (Android's answer throughout).
     */
    fun keep(text: CharSequence, paint: Paint, box: Float, width: Float = Float.NaN): Int {
        keepCalls++
        val n = text.length
        if (n == 0) return GeckoTextCut.WHOLE
        var whole = if (width.isNaN()) paint.measureText(text, 0, n) else width
        // A given width may be rounded up to a whole px (BoringLayout's): near the box, the float width decides.
        if (!width.isNaN() && abs(whole - box) <= FIT_EDGE_PX + 1f) whole = paint.measureText(text, 0, n)
        val density = (paint as? TextPaint)?.density ?: 0f
        if (density > 0f && nearFit(whole, box, paint)) return GeckoTextCut.keep(text, paint, box, density)
        if (whole <= box) return GeckoTextCut.WHOLE
        if (density > 0f && ellipsisSpaced(paint)) return GeckoTextCut.keep(text, paint, box, density)
        val limit = box - ellipsisWidth(paint)
        if (limit <= 0f) return GeckoTextCut.CLIP
        val w = FloatArray(n)
        paint.getTextWidths(text, 0, n, w)
        var end = 0
        var x = 0f
        var visible = 0
        while (end < n) {
            // A cluster: the char and every char after it with no advance of its own (a surrogate's low half, a mark).
            var next = end + 1
            while (next < n && w[next] == 0f && !Character.isWhitespace(text[next])) next++
            var cw = 0f
            for (i in end until next) cw += w[i]
            if (x + cw > limit) break
            x += cw
            var ink = false
            for (i in end until next) if (!Character.isWhitespace(text[i])) ink = true
            if (ink) visible++
            end = next
        }
        if (density > 0f && (visible <= 1 || atSpaceEdge(text, end))) return GeckoTextCut.keep(text, paint, box, density)
        return if (visible > 0) end else GeckoTextCut.CLIP
    }
}
