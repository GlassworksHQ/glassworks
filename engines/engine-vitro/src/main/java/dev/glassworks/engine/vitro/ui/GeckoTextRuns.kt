/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.floor

/**
 * A one-line text drawn with its glyphs where GeckoView places them, in as few draw calls as that takes. Bubble Card's
 * name marquee ([dev.glassworks.engine.vitro.cards.BubbleTextLine]) draws with it. Each holder caches the starts and
 * runs of the last text it was given, so a text drawn every frame is measured once.
 */
internal class GeckoTextRuns {
    private var startsOf: String? = null
    private var startsSize = 0f
    private var startsFace: Typeface? = null
    private var starts = FloatArray(1)

    /**
     * The draw calls for [startsOf]: run `r` is chars `runEnds[r - 1]` (0 for the first) to `runEnds[r]`, drawn at
     * `runDx[r]` from the line's start. Null when the text isn't one Gecko's per-glyph rounding was measured for
     * ([isSimpleText]): it is drawn whole, as Android lays it out.
     */
    private var runEnds: IntArray? = null
    private var runDx = FloatArray(0)
    private var runCount = 0

    /**
     * Where each char of [t] starts on GeckoView's line, device px from the line's start, and where the line ends (the
     * last of [t]'s length + 1): Gecko's advances ([GeckoTextCut.advances]: each glyph's, at FreeType's 26.6 size,
     * rounded to an app unit), which add up to more than Android's float ones. On the emulator, "Kitchen Pendant" at
     * 13 px / 600, 1.5x: the "d"'s middle is 111.024 device px from the start on HA's page, 111.025 by these advances
     * and 110.963 by Android's own layout, either side of a scroll port's edge at 111.0 (m-bubble-state-light-off at
     * w150, 2026-12-02). The marquee draws its glyphs there, so it shows what HA's page shows at that edge.
     */
    fun starts(t: String, p: Paint, density: Float): FloatArray {
        if (t == startsOf && p.textSize == startsSize && p.typeface === startsFace) return starts
        val au = GeckoTextCut.appUnitsPerDevPx(density)
        val adv = GeckoTextCut.advances(t, p, au)
        val out = FloatArray(t.length + 1)
        var acc = 0L
        for (i in t.indices) { out[i] = acc.toFloat() / au; acc += adv[i] }
        out[t.length] = acc.toFloat() / au
        startsOf = t; startsSize = p.textSize; startsFace = p.typeface; starts = out
        buildRuns(t, out, p)
        return out
    }

    /**
     * Groups [t] into the fewest draw calls that put every char where [at] (Gecko's starts) does, to [RUN_TOLERANCE]:
     * a run keeps Android's own advances inside it and ends where they would drift from Gecko's by more than that, and
     * only at a cluster's edge (a char and every char after it that advances 0: a surrogate's low half, a mark). Gecko's
     * advances sit within a few hundredths of a px of Android's on Latin text, so a name is a few calls, not one per
     * char, and the marquee, which draws every frame, doesn't pay twice a char for it.
     */
    private fun buildRuns(t: String, at: FloatArray, p: Paint) {
        val n = t.length
        if (n == 0 || !isSimpleText(t)) { runEnds = null; return }
        val w = FloatArray(n)
        p.getTextWidths(t, 0, n, w)
        val android = FloatArray(n + 1)
        for (i in 0 until n) android[i + 1] = android[i] + w[i]
        fun clusterEnd(i: Int): Int {
            var j = i + 1
            while (j < n && at[j + 1] == at[j] && !Character.isWhitespace(t[j])) j++
            return j
        }
        val ends = IntArray(n)
        val dx = FloatArray(n)
        var count = 0
        var i = 0
        while (i < n) {
            var end = clusterEnd(i)
            while (end < n && abs((at[end] - at[i]) - (android[end] - android[i])) <= RUN_TOLERANCE) end = clusterEnd(end)
            ends[count] = end; dx[count] = at[i]; count++
            i = end
        }
        runEnds = ends; runDx = dx; runCount = count
    }

    /**
     * [t] drawn from [x] with each run where [starts] puts it, on the whole text as the shaping context. Text with a
     * right-to-left or complex-script char, an emoji or a combining mark is drawn whole instead ([isSimpleText]): its
     * joins and clusters are Android's to shape, and one call can't split them.
     */
    fun draw(canvas: Canvas, t: String, x: Float, baseline: Float, p: Paint, density: Float) {
        starts(t, p, density)
        val ends = runEnds
        if (ends == null) {
            canvas.drawText(t, 0, t.length, x, baseline, p)
            return
        }
        var i = 0
        for (r in 0 until runCount) {
            canvas.drawTextRun(t, i, ends[r], 0, t.length, x + runDx[r], baseline, false, p)
            i = ends[r]
        }
    }
}

/** How far a run's own advances may drift from Gecko's before a new draw call starts: skia places glyphs on quarter px. */
private const val RUN_TOLERANCE = 0.125f

/**
 * Whether [GeckoTextRuns] can draw [t] in runs at Gecko's advances: left-to-right Latin, Greek or Cyrillic letters with
 * digits and punctuation, the scripts the per-glyph rounding was measured for (vitro-gecko-text-advances.md). Anything
 * that joins, reorders or builds a cluster (Arabic, Hebrew, the Indic scripts, an emoji's surrogates, a combining mark,
 * a joiner, a bidi control or a variation selector) is outside these ranges and is drawn whole. The ranges, not
 * `Character.UnicodeScript` or ICU's Bidi, because the engine runs down to API 23.
 */
internal fun isSimpleText(t: CharSequence): Boolean {
    for (i in 0 until t.length) {
        val c = t[i].code
        val ok = c < 0x80 ||
            c in 0xA0..0x2FF && c != 0xAD || // Latin-1, Latin Extended-A and B, IPA, the spacing modifiers
            c in 0x370..0x52F && c !in 0x483..0x489 || // Greek, Cyrillic and its supplement, less the combining marks
            c in 0x2010..0x2027 || c in 0x2030..0x205E || // general punctuation, less the format characters
            c in 0x20A0..0x20BF // currency
        if (!ok) return false
    }
    return true
}

/**
 * #2195's split rule for a text drawn at Gecko's positions: CSS text draws unhinted with subpixel positioning
 * ([VitroFonts]' `LINEAR_TEXT_FLAG | SUBPIXEL_TEXT_FLAG`), so Skia puts each glyph on a subpixel bin, and a glyph is
 * where GeckoView draws it when its bin is. A run keeps Android's own advances (one `drawTextRun`, shaping kept) and
 * ends where one of its glyphs would land in another bin than Gecko's, from the line's absolute x ([x0], the label's
 * fraction of a device px: ExactOrigin). The bin, ¼ px rounded to the nearest, waits for #2195's emulator probe.
 */
internal object GeckoBins {
    /** Skia's subpixel position: a quarter px, the nearest (to be confirmed by #2195's probe). */
    const val BIN = 0.25f

    /** The most runs a text is drawn in; past it, it draws whole as before (long `·`-joined lists: #2195's estimate). */
    const val MAX_RUNS = 4

    /** The bin [x] (device px) lands in at [bin] px. */
    fun of(x: Float, bin: Float = BIN): Long = floor(x / bin + 0.5f).toLong()

    /**
     * The ends of the fewest runs that put every cluster of an [n]-char text in Gecko's bin: [gecko] and [android] are
     * each char's start from the line's start, Gecko's and Android's ([n] + 1 entries), and [clusterEnd] the end of
     * the cluster a char starts. Null when that takes more than [maxRuns] runs: the text draws whole.
     */
    fun runs(
        gecko: FloatArray, android: FloatArray, n: Int, x0: Float, clusterEnd: (Int) -> Int,
        bin: Float = BIN, maxRuns: Int = MAX_RUNS,
    ): IntArray? {
        val ends = ArrayList<Int>()
        var i = 0
        while (i < n) {
            // Android's own advances from Gecko's start of the run, against Gecko's start of each later cluster.
            var end = clusterEnd(i)
            while (end < n && of(x0 + gecko[i] + android[end] - android[i], bin) == of(x0 + gecko[end], bin)) end = clusterEnd(end)
            ends += end
            if (ends.size > maxRuns) return null
            i = end
        }
        return ends.toIntArray()
    }
}
