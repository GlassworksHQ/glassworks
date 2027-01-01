/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.isBidiControl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

internal const val POSITION_LIMIT = 8.0

enum class ParityStatus(val label: String) {
    REGRESSION("regression"), ERROR("error"), NO_REFERENCE("no reference"), OPEN("open bug"), DRIFT("known drift"), MATCH("match"), COLLECTED("collected"),
}

/** One HA text run and where Vitro has it. Positions are CSS px relative to each side's own card slot. */
data class TextCheck(
    val text: String, val sizeHa: Double, val sizeVitro: Double?, val dx: Double?, val dy: Double?,
    /**
     * Vitro has the text but cuts it with an ellipsis while HA shows it whole: found, and noted. Where a long text is cut
     * depends on how each engine sets type, which the host can't tell from Android's (Robolectric draws wider text than
     * a device), so the device run judges cuts (its `text-cut` check).
     */
    val elided: Boolean = false,
    /** Vitro draws the text on a canvas and describes it for screen readers: present, with nothing to measure. */
    val described: Boolean = false,
    /** Raw x offset where Chromium reserves space for a number spinner that GeckoView omits. */
    val nativeInputDx: Double? = null,
    /** HA and Vitro break this text into lines differently: where (#2589, [ParityCompare.wrapDiff]), or null. */
    val wrap: String? = null,
    val slot: Int = 0,
    val haMid: Double? = null,
    /** Offset of the aligned edge or inline gap when font advances explain part of [dx]. */
    val anchorDx: Double? = null,
    /** Position and gap error after laying out the reference's labels with the native advances. */
    val reflowDelta: Double? = null,
) {
    val found get() = sizeVitro != null || described || elided
}

/**
 * The numbers for one case on one frame. [pixel] is measured for the report's diff image only: the host harness judges
 * structure ([over]), and how a card looks is the device run's to judge.
 */
data class ParityMeasure(
    val pixel: PixelDiff,
    /** Largest edge difference of the card slot(s), CSS px. */
    val bounds: Double,
    val haSlots: List<CssRect>,
    val vitroSlots: List<CssRect>,
    val texts: List<TextCheck>,
    /**
     * Text Vitro shows in a card slot that no HA text accounts for: each piece of a Vitro run no HA run claimed, shown in
     * the slot as the capture reads HA's runs ([ParityCompare.extraTexts]) and not cut off by an ellipsis, when it holds
     * a word or a number (2 letters or digits; separators and lone symbols aside). The device run's `text-extra` (ParityGates.matchTexts), on the host (#1814): a unit Vitro
     * adds ("12 ms" where HA shows "12") is no missing text and too small for the device's ink gates to be sure of.
     */
    val extraTexts: List<String> = emptyList(),
    /** Whether [extraTexts] went unjudged: HA's reference holds as many runs as the capture keeps ([ParityReference.textsCapped]). */
    val extraUnjudged: Boolean = false,
    /** Set when a color one side lacks fails the case ([ColorCheck]): what it is, for a person to read. No baseline takes it in. */
    val strayColor: String? = null,
    /** Set when a text's drawn color fails ([HostTextColor], #3608): what it is, and its channel delta. No baseline takes it in. */
    val textColor: String? = null,
    val textColorDelta: Int? = null,
    /** Matched text boxes for [HostTextColor], discarded before report writing. */
    internal val textColorEntries: List<HostTextColor.Entry> = emptyList(),
) {
    val slotsHa: Int get() = haSlots.size
    val slotsVitro: Int get() = vitroSlots.size

    val fontDelta: Double get() = texts.mapNotNull { t -> t.sizeVitro?.let { abs(it - t.sizeHa) } }.maxOrNull() ?: 0.0
    val positionDelta: Double get() = texts.maxOfOrNull { max(abs(it.dx ?: 0.0), abs(it.dy ?: 0.0)) } ?: 0.0
    internal val reflow by lazy { reflowedRows().filter { it.reflowDelta == null }.toSet() }
    private fun displacement(run: TextCheck) = run.reflowDelta ?: max(abs(run.anchorDx ?: run.dx ?: 0.0), abs(run.dy ?: 0.0))
    private val worstPosition by lazy { texts.filterNot { it in reflow }.maxByOrNull(::displacement) }
    val placementDelta: Double get() = worstPosition?.let(::displacement) ?: 0.0

    fun positionFailure(): String? {
        val worst = worstPosition ?: return null
        val delta = displacement(worst)
        return if (delta > POSITION_LIMIT) "text position Δ${num2(delta)} px > ${num(POSITION_LIMIT)} for “${worst.text.take(40)}”" else null
    }

    val missingTexts: List<String> get() = texts.filter { !it.found }.map { it.text }

    /** Texts HA and Vitro break into lines differently ([TextCheck.wrap]): always a failure, never a known drift. */
    val wrapBreaks: List<String> get() = texts.mapNotNull { it.wrap }

    /** HA texts Vitro holds but cuts with an ellipsis here: noted, not judged ([TextCheck.elided]). */
    val cutTexts: List<String> get() = texts.filter { it.elided }.map { it.text }

    fun over(t: Threshold): List<String> = buildList {
        if (bounds > t.bounds) add("bounds Δ${num(bounds)} px > ${num(t.bounds)}")
        positionFailure()?.let { add(it) }
        if (fontDelta > t.font) add("font Δ${num(fontDelta)} px > ${num(t.font)}")
        if (missingTexts.size > t.missingText) add("${missingTexts.size} HA text(s) not found in Vitro's views")
        if (extraTexts.size > t.extraText) add("${extraTexts.size} Vitro text(s) HA doesn't show: ${extraTexts.take(3).joinToString { "“${it.take(40)}”" }}")
        // A card Vitro adds (or drops) can sit outside the reference crop, where neither the pixels nor the
        // common slots' bounds see it: a different number of cards is itself a failure.
        if (slotsHa != slotsVitro) add("HA shows $slotsHa card slot(s), Vitro $slotsVitro")
        CssRect.cornersOnOneSide(haSlots.map { it.corners }, vitroSlots.map { it.corners })?.let { add(it) }
        if (wrapBreaks.isNotEmpty()) add(wrapReason(wrapBreaks))
    }
}

/** The reason for [wraps] (#2589): no threshold or baseline entry takes a wrap in. */
fun wrapReason(wraps: List<String>) = "${wraps.size} text(s) break into lines differently: ${wraps.first()}"

data class ParityResult(
    val corpus: String,
    val frame: ParityFrame,
    val case: ParityCase,
    val status: ParityStatus,
    val measure: ParityMeasure?,
    val reasons: List<String>,
    val notes: List<String>,
    val image: String?,
) {
    val key get() = "${frame.id}/${case.id}"
}

/**
 * Errors and missing references always fail. [acceptDrift] lets collection and baseline updates
 * record drift. Wrap, placement and color regressions still fail because the baseline cannot store them.
 */
fun fatalResults(results: List<ParityResult>, acceptDrift: Boolean): List<ParityResult> = results.filter {
    it.status == ParityStatus.ERROR || it.status == ParityStatus.NO_REFERENCE ||
        (it.status == ParityStatus.REGRESSION && (!acceptDrift || it.measure?.wrapBreaks.orEmpty().isNotEmpty() ||
            it.measure?.positionFailure() != null || it.measure?.strayColor != null || it.measure?.textColor != null))
}

internal fun pct(v: Double) = String.format(Locale.ROOT, "%.1f%%", v * 100)
internal fun num2(v: Double) = String.format(Locale.ROOT, "%.2f", v)
internal fun num(v: Double) = if (v.isInfinite()) "∞" else String.format(Locale.ROOT, "%.1f", v)

object ParityCompare {
    private fun EditText.isNumberBox() = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
        (gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK) == Gravity.END &&
        layoutDirection == View.LAYOUT_DIRECTION_LTR

    /**
     * Whether HA cuts [t] too: as the capture recorded it, or (older references) when its full text box runs past
     * HA's card slot.
     */
    fun haCuts(t: RefText, slot: CssRect?): Boolean = t.clipped ?: (slot != null && t.box.x + t.box.w > slot.w + 0.5)

    /** [c] lowercased on its own: one char in, one char out (String.lowercase can turn "İ" into two). */
    private fun fold(c: Char): Char = Character.toLowerCase(c)

    /**
     * Where [needle] first occurs in [haystack] at or after [from], ignoring case, as an index into [haystack] itself:
     * chars are folded one by one, so the index stays valid for [VitroText.offsets]. -1 when absent.
     */
    fun indexOfFolded(haystack: String, needle: String, from: Int = 0, whole: Boolean = false): Int {
        if (needle.isEmpty()) return if (from <= haystack.length) from else -1
        outer@ for (i in from.coerceAtLeast(0)..haystack.length - needle.length) {
            for (j in needle.indices) if (fold(haystack[i + j]) != fold(needle[j])) continue@outer
            if (whole && (haystack.getOrNull(i - 1)?.isLetterOrDigit() == true || haystack.getOrNull(i + needle.length)?.isLetterOrDigit() == true)) continue
            return i
        }
        return -1
    }

    /**
     * A run of one or two letters or digits (an avatar's initial, a badge) is matched only as a word of its own: the
     * "A" of a user's avatar must not be found inside "9:48 AM" and use that text up.
     */
    fun standalone(needle: String): Boolean = needle.length <= 2 && needle.all { it.isLetterOrDigit() }

    /**
     * Where [needle] first occurs in [vt] at or after [from] where [slot] shows it, or -1.
     * capture.mjs keeps only the runs that show in their slot, so a text Vitro lays out past the slot's edge (the weather
     * forecast's fifth high, "15.3°", whose "°" the forecast's scroller cuts off at the card's edge) is no match for
     * the text HA shows next to it (that day's low, "7" and "°"). Any line of a wrapped occurrence can show it ([shows]):
     * one whose first lines are laid out above the slot shows by a later line, as the capture keeps a run any of whose
     * range shows (#3001).
     */
    fun shownOccurrence(render: VitroRender, vt: VitroText, needle: String, from: Int, slot: CssRect?, exact: Boolean = false, clipTo: View? = null): Int {
        var at = from
        while (true) {
            val idx = indexOfFolded(vt.normalized, needle, at, whole = standalone(needle))
            if (idx < 0) return idx
            // [exact]: only where the run has the text in HA's own case.
            val sameCase = !exact || vt.normalized.regionMatches(idx, needle, 0, needle.length, ignoreCase = false)
            if (sameCase && (slot == null || shows(render, vt, vt.offsets[idx], vt.offsets[idx + needle.length - 1] + 1, slot, clipTo))) return idx
            at = idx + 1
        }
    }

    private val emptyPixelDiff by lazy { PixelDiff(0.0, 0.0, 0.0, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }

    /** Structural comparison only (bounds, slots, texts): skips decoding ref.png and computing the pixel diff bitmap. */
    fun measureStructure(case: ParityCase, ref: ParityReference, render: VitroRender): ParityMeasure {
        val haSlots = ref.slots
        val n = minOf(haSlots.size, render.slots.size)
        // A card case needs its one card on both sides; a dashboard compares the slots both have (counts go in the notes).
        // A transition can hide the card (a conditional card whose condition core now says fails): HA's reference then
        // has no slot, and Vitro must show none either (its crop, where the card was, is compared as pixels).
        val hiddenOnBoth = ref.statesBefore != null && haSlots.isEmpty() && render.slots.isEmpty()
        var bounds = when {
            case.card != null && !hiddenOnBoth && (n == 0 || haSlots.size != render.slots.size) -> Double.POSITIVE_INFINITY
            case.card == null && n == 0 && haSlots.size + render.slots.size > 0 -> Double.POSITIVE_INFINITY
            else -> 0.0
        }
        for (i in 0 until n) {
            val a = haSlots[i]
            val b = render.slots[i]
            bounds = max(bounds, listOf(a.x - b.x, a.y - b.y, a.right - b.right, a.bottom - b.bottom).maxOf { abs(it) })
            // A badge's corners (#2225).
            bounds = max(bounds, a.cornersOff(b))
        }

        val texts = ArrayList<TextCheck>()
        val vitroTexts = (0 until render.slots.size).associateWith { render.texts(it) }
        val describedTexts = (0 until render.slots.size).associateWith { render.describedTexts(it) }
        // Which characters of each Vitro run an HA text claimed: what's left over is text HA doesn't show.
        val claimed = HashMap<VitroText, BooleanArray>()
        fun claim(vt: VitroText, idx: Int, len: Int) {
            val c = claimed.getOrPut(vt) { BooleanArray(vt.normalized.length) }
            for (k in idx until minOf(idx + len, c.size)) c[k] = true
        }
        val references = ref.texts
        // A bidi control in HA's text (a Hebrew number format's mark before a negative number) isn't what either engine
        // draws: left out of HA's text as the reader leaves it out of Vitro's ([VitroRender.texts]).
        val needles = references.map { r ->
            r.text.filterNot { it.isBidiControl() }.replace(Regex("[\\s\\u00A0]+"), " ").trim()
        }
        val matches = matchTexts(render, haSlots, references, needles, vitroTexts, describedTexts)
        val canvas = CanvasTexts(describedTexts)
        val overlays = HostTextColor.shownOverlays(render.root)
        val colorEntries = ArrayList<HostTextColor.Entry>()
        val legends = LegendPositions(ref.json.optJSONObject("viewport")?.optBoolean("touch", false) ?: (case.device != null))
        for ((i, t) in references.withIndex()) {
            val needle = needles[i]
            // A run of only whitespace matches anywhere and consumes nothing (and at 0 would read offsets[-1]).
            if (needle.isEmpty()) continue
            val candidates = vitroTexts[t.slot].orEmpty()
            val haCut = haCuts(t, ref.slots.getOrNull(t.slot))
            val hit = matches[i]
            if (hit == null) {
                val drawn = canvas.take(t.slot, needle)
                texts += TextCheck(t.text, t.size, null, null, null, described = drawn)
                continue
            }
            val (vt, idx, elided, matchLen) = hit
            claim(vt, idx, matchLen)
            if (elided) {
                texts += TextCheck(t.text, t.size, null, null, null, elided = true)
                continue
            }
            val start = vt.offsets[idx]
            val endOffset = vt.offsets[idx + matchLen - 1]
            val (x, center, size) = render.rangeMetrics(vt, start, endOffset)
            val slotAt = render.slots[t.slot]
            // HA records the full range even behind an overflow clip. Its visible left edge is unknown.
            val rawDx = if (haCut) null else (x - slotAt.x) - t.box.x
            val editor = vt.view as? EditText
            val fieldDx = if (rawDx != null && editor != null && editor.isNumberBox()) {
                val unit = references.getOrNull(i + 1)?.takeIf { next ->
                    next.slot == t.slot && next.box.x >= t.box.right &&
                        next.box.y < t.box.bottom && t.box.y < next.box.bottom &&
                        candidates.any { it.view.parent === editor.parent && it.normalized == needles[i + 1] }
                }
                // NumberBox places the unit at the editor's end. With no unit, recover that edge from
                // the value and Chromium's 15 CSS px spin button (lib/texts.mjs, textArea).
                val haEnd = unit?.box?.x ?: (t.box.right + 15.0)
                val end = ParityViews.offsetIn(render.root, editor).first + editor.width
                end / render.density.toDouble() - slotAt.x - haEnd
            } else null
            // #2589: on every text HA doesn't cut across (an elided match gets here only where HA clamps it as well).
            val clipTo = render.slotViews.getOrNull(t.slot)
            // #3013: a one-line text HA cuts across is compared where an ellipsis cuts it, on both sides, as a clamp's last
            // line is: HA cutting a name at "Living Room Tem…" and Vitro at "Living Ro…" passed while only noted.
            val wrap = if (!haCut) wrapCheck(ref, references, t, vt, idx, needle, render.density) { line -> lineShows(render, vt, line, slotAt, clipTo) }
                else if (t.breaks == null && t.shown == null && ref.textRev >= ParityReference.TEXT_REV_ONE_LINE_CUT) ellipsisDiff(vt, idx, needle, 1, t.cut, render.density)
                else null
            // HA's box is its whole text's. Where Vitro elides a clamp HA makes too, its range ends at the clamp: HA's
            // centre is then its first [RefText.shown] lines', a glyph height and a line height each after, as [haLines]
            // counts them (#2987).
            val haLh = t.lh
            val haMid = if (t.shown != null && haLh != null && (vt.endOf(idx, needle) < idx + needle.length || ParityViews.elided(vt, start, endOffset + 1))) {
                t.box.y + (contentHeight(references, t) + (t.shown - 1) * haLh) / 2
            } else t.box.y + t.box.h / 2
            val anchor = if (fieldDx == null && rawDx != null) {
                render.anchorOffset(i, references, matches, needles, rawDx)
            } else null
            texts += TextCheck(t.text, t.size, size, fieldDx ?: rawDx, (center - slotAt.y) - haMid,
                nativeInputDx = if (fieldDx != null) rawDx else null, wrap = wrap, slot = t.slot, haMid = haMid, anchorDx = anchor)
            if (rawDx != null && abs(slotAt.h - haSlots[t.slot].h) > POSITION_LIMIT) {
                legends.record(render, vt, start, endOffset, texts.last(), t.box)
            }
            HostTextColor.entry(ref, references, t, needle, vt, start, endOffset, render, overlays)?.let { colorEntries += it }
        }
        // A reference at the capture's cap may lack texts HA shows: Vitro's beyond it can't be told from those.
        val capped = ref.textsCapped
        val extra = if (capped) emptyList() else vitroTexts.flatMap { (i, runs) -> extraTexts(render, i, runs, claimed) }
        return legends.judge(ParityMeasure(emptyPixelDiff, bounds, haSlots, render.slots, texts, extra, extraUnjudged = capped, textColorEntries = colorEntries))
    }

    /**
     * #2589: whether HA and Vitro break the matched text into the same lines. At [ParityReference.TEXT_REV_BREAKS] the
     * reference records where each later line starts ([wrapDiff]) and HA's line height, and a text that wraps without
     * them fails. Before it, the line count HA's text height gives ([haLines]), with Vitro's line spacing for the range
     * for the step (the record has no other), against the lines Vitro's layout takes for the range.
     *
     * #2987: where HA's record says how many of its lines show ([RefText.shown]), and at
     * [ParityReference.TEXT_REV_SHOWN], where a text without the count shows its last line, only the lines up to the
     * last that shows are compared: HA's first [RefText.shown], and Vitro's from its first to the last that shows
     * ([showsLine], a line of Vitro's layout: a parent that clips it can hide one). A line cut from above is compared:
     * both sides laid it out.
     *
     * #2997: at [ParityReference.TEXT_REV_CUT], where those lines agree, where an ellipsis cuts the last of them too
     * ([ellipsisDiff]).
     */
    fun wrapCheck(ref: ParityReference, all: List<RefText>, t: RefText, vt: VitroText, idx: Int, needle: String, density: Float, showsLine: (Int) -> Boolean = { true }): String? {
        val layout = vt.layout ?: return null
        val first = layout.getLineForOffset(vt.offsets[idx])
        val last = layout.getLineForOffset(vt.offsets[vt.endOf(idx, needle) - 1])
        val vitroLines = last - first + 1
        val lines = haLines(t.box.h, contentHeight(all, t), t.lh ?: lineHeight(vt, first, last, density))
        if (ref.textRev >= ParityReference.TEXT_REV_BREAKS) {
            val missing = listOfNotNull("line starts".takeIf { t.breaks == null }, "line height".takeIf { t.lh == null })
            if (missing.isNotEmpty() && (lines > 1 || t.breaks != null)) {
                return "“${needle.take(40)}”: $lines line(s) by its height, and no ${missing.joinToString(" or ")} at text revision ${ref.textRev}"
            }
            val breaks = t.breaks.orEmpty()
            val visible = t.shown != null || ref.textRev >= ParityReference.TEXT_REV_SHOWN
            return wrapDiff(vt, idx, needle, t.shown?.let { breaks.take(it - 1) } ?: breaks, showsLine.takeIf { visible })
                ?: if (t.shown != null && ref.textRev >= ParityReference.TEXT_REV_CUT) ellipsisDiff(vt, idx, needle, t.shown, t.cut, density) else null
        }
        return if (lines == vitroLines) null
        else "“${needle.take(40)}”: $lines line(s) in HA (text height ${num(t.box.h)} px), $vitroLines in Vitro"
    }

    /** Where [needle], matched at [idx], ends in the run: at the run's own end when it holds the text cut, with a "…" for the rest (#3798). */
    private fun VitroText.endOf(idx: Int, needle: String): Int = minOf(idx + needle.length, normalized.length)

    /**
     * The lines HA's text takes, from its record's height (#2589): the range's box runs from its first line's glyph top
     * to its last line's glyph bottom, so its height is [content] (one line's) plus a [lineHeight] for each line after.
     * Rounded: two lines count right with a [lineHeight] from a third under the real one to twice it.
     */
    fun haLines(h: Double, content: Double, lineHeight: Double): Int =
        if (lineHeight <= 0.0) 1 else maxOf(1, 1 + ((h - content) / lineHeight).roundToInt())

    /**
     * One line's glyph height for [t] in HA's font (CSS px): the shortest of the record's one-line texts in its size and
     * weight (no line starts, not cut, and no taller than a quarter over [GLYPH_EM] of the size), else [GLYPH_EM] of the
     * size. Nothing of Vitro's: HA's own record.
     */
    fun contentHeight(all: List<RefText>, t: RefText): Double {
        val em = GLYPH_EM * t.size
        return all.filter { it.size == t.size && it.weight == t.weight && it.clipped != true && it.breaks == null && it.box.h <= em * 1.25 }
            .minOfOrNull { it.box.h } ?: em
    }

    /** Roboto's ascent plus descent per em (0.927 + 0.244): one line's glyph height where no sibling gives it. */
    const val GLYPH_EM = 1.17

    /**
     * The distance between two lines of [vt] (CSS px), HA's `line-height` as Vitro lays it out: the least between two
     * baselines of its lines [first] to [last] (a span's line height or size, as a markdown card sets them, which the
     * TextView's own line height doesn't hold; a taller line only moves its neighbours further), else, on one line, its
     * TextView's line height. Vitro's own spacing, at the size it draws: not scaled again by HA's.
     */
    fun lineHeight(vt: VitroText, first: Int, last: Int, density: Float): Double {
        val layout = vt.layout
        val px = layout?.let { l -> (first until last).minOfOrNull { (l.getLineBaseline(it + 1) - l.getLineBaseline(it)).toFloat() } }
            ?: (vt.view as? android.widget.TextView)?.lineHeight?.toFloat() ?: vt.paint.fontSpacing
        return px / density.toDouble()
    }

    /**
     * #2589: where HA breaks the matched text into lines ([ha], offsets into it, as the capture records them) against where
     * Vitro's layout does: Minikin's own line starts, read from the layout (no per-glyph work), mapped into the same
     * whitespace-collapsed text. Null when they agree; else the first line that starts differently, with the word each
     * side starts it with, and both line counts. With [showsLine], Vitro's lines end at the last that shows.
     */
    fun wrapDiff(vt: VitroText, idx: Int, needle: String, ha: List<Int>, showsLine: ((Int) -> Boolean)? = null): String? {
        val layout = vt.layout ?: return null
        val end = vt.endOf(idx, needle)
        val later = layout.getLineForOffset(vt.offsets[idx]) + 1..layout.getLineForOffset(vt.offsets[end - 1])
        val upTo = if (showsLine == null) later.last else later.lastOrNull(showsLine) ?: later.first - 1
        val vitro = (later.first..upTo).map { line ->
            val at = layout.getLineStart(line)
            var k = idx
            while (k < end && vt.offsets[k] < at) k++
            k - idx
        }
        if (vitro == ha) return null
        // A reference written wrong: a line start past its text fails the case with that, never the run.
        ha.firstOrNull { it < 0 || it > needle.length }?.let { return "“${needle.take(40)}”: a line start at $it is past its ${needle.length} characters" }
        val n = ha.indices.firstOrNull { it >= vitro.size || ha[it] != vitro[it] } ?: ha.size
        fun starts(at: Int?) = at?.let { "“" + needle.substring(it).substringBefore(' ').take(24) + "”" } ?: "no line"
        return "“${needle.take(40)}”: line ${n + 2} starts at ${starts(ha.getOrNull(n))} in HA, ${starts(vitro.getOrNull(n))} in Vitro " +
            "(${ha.size + 1} line(s) vs ${vitro.size + 1})"
    }

    /**
     * #2997: where an ellipsis cuts line [shown] of the matched text (its last that shows, where HA's lines and Vitro's
     * agree) on each side: HA's record ([ha], [RefText.cut]) against Vitro's layout (`getEllipsisStart` on that line),
     * mapped into the same whitespace-collapsed text in UTF-16 units, as the capture counts. Null when they agree to
     * [CUT_TOLERANCE] characters, or neither has one; else what each side's ellipsis follows. Where the panel's engine
     * draws none for want of room ([PanelEllipsis.tooNarrow]) and HA's keeps at most the first character, Vitro has to
     * draw none either.
     */
    fun ellipsisDiff(vt: VitroText, idx: Int, needle: String, shown: Int, ha: Int?, density: Float = 1f): String? {
        val layout = vt.layout ?: return null
        val end = vt.endOf(idx, needle)
        val line = layout.getLineForOffset(vt.offsets[idx]) + shown - 1
        val vitro = if (line < layout.lineCount && layout.getEllipsisCount(line) > 0) {
            val at = layout.getLineStart(line) + layout.getEllipsisStart(line)
            var k = idx
            while (k < end && vt.offsets[k] < at) k++
            k - idx
        } else if (ha != null && idx == 0 && vt.normalized.endsWith('…')) {
            vt.normalized.length - 1
        } else PanelEllipsis.ownCut(vt, layout)?.let { at ->
            // A GeckoCutText that places the "…" itself: its layout has it as text, and no ellipsis of Android's.
            var k = idx
            while (k < end && vt.offsets[k] < at) k++
            (k - idx).takeIf { it < needle.length || at == vt.text.length }
        }
        if (ha != null && ha in 0..1 && idx == 0 && layout.lineCount == 1 && PanelEllipsis.tooNarrow(vt, density)) {
            return if (vitro == null) null else "“${needle.take(40)}”: line $shown has an ellipsis in Vitro, and no room for one on a panel"
        }
        if (vitro == ha || (vitro != null && ha != null && abs(vitro - ha) <= CUT_TOLERANCE)) return null
        // A reference written wrong: a cut past its text fails the case with that, never the run.
        if (ha != null && (ha < 0 || ha > needle.length)) return "“${needle.take(40)}”: an ellipsis at $ha is past its ${needle.length} characters"
        // The record ends at the last character that shows: a space HA keeps before its "…" isn't in it ("10:20 …" is recorded after its "0").
        if (vitro != null && ha != null && ha > 0 && needle.getOrNull(ha) == ' ' && vitro - (ha + 1) in 0..CUT_TOLERANCE) return null
        fun follows(at: Int) = "“" + needle.substring(0, at).takeLast(12) + "”"
        val side = when {
            vitro == null -> "${follows(ha!!)} in HA, no ellipsis in Vitro"
            ha == null -> "${follows(vitro)} in Vitro, no ellipsis in HA"
            else -> "${follows(ha)} in HA, ${follows(vitro)} in Vitro"
        }
        return "“${needle.take(40)}”: line $shown's ellipsis follows $side"
    }

    /**
     * How many characters apart HA's ellipsis and Vitro's may cut and still agree (#2997): one. Chromium and Android
     * each fit the ellipsis's own advance in what's left of the line, and a glyph that fits by a fraction of a pixel on
     * one side can be the ellipsis's on the other; a space before it is kept by one and dropped by the other.
     */
    const val CUT_TOLERANCE = 1

    /**
     * The texts of slot [i]'s [runs] no HA text claimed ([claimed]: which chars of each run one did) that Vitro shows.
     * Each piece a run has left (its chars between claimed ones, not behind an ellipsis or past a line clamp) is judged
     * whole, as the capture judges an HA run: it shows when more than a pixel of it does, through the ancestors that clip
     * it, in the slot. A forecast column past its scroller's edge isn't shown, and one the edge cuts is the whole text.
     */
    fun extraTexts(render: VitroRender, i: Int, runs: List<VitroText>, claimed: Map<VitroText, BooleanArray>): List<String> {
        val extra = ArrayList<String>()
        val slot = render.slots[i]
        val slotView = render.slotViews.getOrNull(i)
        for (vt in runs) {
            val c = claimed[vt]
            // A clamped layout ends before its text does: what's past its last line isn't drawn (and has no position).
            val laidOut = vt.layout?.let { it.getLineEnd(it.lineCount - 1) } ?: Int.MAX_VALUE
            fun free(k: Int): Boolean {
                val o = vt.offsets[k]
                return (c == null || !c[k]) && o < laidOut && !ParityViews.elided(vt, o, o + 1)
            }
            var k = 0
            while (k < vt.normalized.length) {
                if (!free(k)) { k++; continue }
                var end = k
                while (end < vt.normalized.length && free(end)) end++
                var a = k
                var b = end
                while (a < b && vt.normalized[a] == ' ') a++
                while (b > a && vt.normalized[b - 1] == ' ') b--
                val piece = vt.normalized.substring(a, b)
                if (piece.count { it.isLetterOrDigit() } >= 2 && shows(render, vt, vt.offsets[a], vt.offsets[b - 1] + 1, slot, slotView)) extra += piece
                k = end
            }
        }
        return extra
    }

    /**
     * Whether line [line] of [vt]'s layout shows (#2987): a parent that clips it can hide it. It shows in the slot, and
     * more than half a CSS px of its glyphs does ([VitroRender.lineGlyphsShow]), the capture's rule for HA's lines.
     */
    private fun lineShows(render: VitroRender, vt: VitroText, line: Int, slot: CssRect, clipTo: android.view.View?): Boolean {
        val layout = vt.layout ?: return true
        return shows(render, vt, layout.getLineStart(line), layout.getLineEnd(line), slot, clipTo) && render.lineGlyphsShow(vt, line, clipTo)
    }

    /**
     * Whether any laid-out line of [vt]'s chars [start, end) shows ([VitroRender.showsIn] reads one line: a wrapped
     * text's first line can be clipped while a later one shows).
     */
    internal fun shows(render: VitroRender, vt: VitroText, start: Int, end: Int, slot: CssRect, clipTo: android.view.View?): Boolean {
        val layout = vt.layout ?: return render.showsIn(vt, start, end, slot, clipTo)
        val first = layout.getLineForOffset(start)
        val last = layout.getLineForOffset(end - 1)
        return (first..last).any { line ->
            val s = maxOf(start, layout.getLineStart(line))
            val e = minOf(end, layout.getLineEnd(line))
            e > s && render.showsIn(vt, s, e, slot, clipTo)
        }
    }

    /** The two crops a case is compared on, and what's left out of them, CSS px of the crop. */
    private class Crops(case: ParityCase, frame: ParityFrame, ref: ParityReference, private val render: VitroRender) {
        private val d = frame.density
        private val clip = ref.clip
        val ha: Bitmap = BitmapFactory.decodeFile(ref.png.path) ?: error("can't decode ${ref.png}")
        val vitro = ParityDiff.crop(render.bitmap, (clip.x * d).roundToInt(), (clip.y * d).roundToInt(), ha.width, ha.height)
        val w = max(1, (ha.width / d).roundToInt())
        val h = max(1, (ha.height / d).roundToInt())
        private val anchor = ref.slots.firstOrNull()
        val masks: List<Rect> = (if (anchor == null) emptyList() else case.masks.map { (m, _) ->
            // A negative x counts from the slot's right edge (ParityCase.masks).
            val x = anchor.x + (if (m.x < 0) anchor.w + m.x else m.x) - clip.x
            val y = anchor.y + m.y - clip.y
            Rect(x.toInt(), y.toInt(), (x + m.w).roundToInt(), (y + m.h).roundToInt())
        }) + embeddedPages(render, clip) + besideNumberFields(render, clip)

        /** Their pixels are native memory, which Robolectric frees only when the Java object is collected: rarely, with
         * the harness's small Java heap, so a corpus run's bitmaps added up (#1943's follow-up). Freed at once. */
        fun recycle() {
            ha.recycle()
            if (vitro !== render.bitmap) vitro.recycle()
        }
    }

    /** Visual diff and HA | Vitro | diff strip for the report. */
    fun measureVisual(case: ParityCase, frame: ParityFrame, ref: ParityReference, render: VitroRender): Pair<PixelDiff, Bitmap> {
        val c = Crops(case, frame, ref, render)
        val pixel = ParityDiff.compare(c.ha, c.vitro, c.w, c.h, c.masks)
        val side = ParityDiff.sideBySide(c.ha, c.vitro, pixel.image, "${pct(pixel.tolerant)} differ", frame.density,
            spot = pixel.stray.at?.takeIf { pixel.stray.delta > StrayColor.LIMIT })
        c.recycle()
        return pixel to side
    }

    /** Visual diff, HA | Vitro | diff strip, and per-text drawn color finding (#3608) in one bitmap decode. */
    internal fun measureVisualWithTextColor(
        case: ParityCase, frame: ParityFrame, ref: ParityReference, render: VitroRender, entries: List<HostTextColor.Entry>,
    ): Triple<PixelDiff, Bitmap, HostTextColor.Finding?> {
        val c = Crops(case, frame, ref, render)
        val pixel = ParityDiff.compare(c.ha, c.vitro, c.w, c.h, c.masks)
        val textColor = HostTextColor.check(entries, c.ha, c.vitro, c.masks, frame.density)
        val spot = pixel.stray.at?.takeIf { pixel.stray.delta > StrayColor.LIMIT } ?: textColor?.at
        val side = ParityDiff.sideBySide(c.ha, c.vitro, pixel.image, "${pct(pixel.tolerant)} differ", frame.density, spot = spot)
        c.recycle()
        return Triple(pixel, side, textColor)
    }

    /** [measureVisual]'s stray color alone: all CI needs of the pictures of a case whose structure matches. */
    fun measureColor(case: ParityCase, frame: ParityFrame, ref: ParityReference, render: VitroRender): StrayColor.Found {
        val c = Crops(case, frame, ref, render)
        return StrayColor.worst(ParityDiff.downsample(c.ha, c.w, c.h), ParityDiff.downsample(c.vitro, c.w, c.h), c.w, c.h, c.masks).also { c.recycle() }
    }

    /** Stray color and per-text drawn color (#3608) in one bitmap decode for the CI fast path. */
    internal fun measureColors(
        case: ParityCase, frame: ParityFrame, ref: ParityReference, render: VitroRender, entries: List<HostTextColor.Entry>,
    ): Pair<StrayColor.Found, HostTextColor.Finding?> {
        val c = Crops(case, frame, ref, render)
        val stray = StrayColor.worst(ParityDiff.downsample(c.ha, c.w, c.h), ParityDiff.downsample(c.vitro, c.w, c.h), c.w, c.h, c.masks)
        val textColor = HostTextColor.check(entries, c.ha, c.vitro, c.masks, frame.density)
        c.recycle()
        return stray to textColor
    }

    /** How far past a number field's box HA's may reach in the reference, CSS px. */
    private const val NUMBER_FIELD_ROOM = 24

    /**
     * The strips beside each number field, CSS px of the crop. The references are Chromium's, which keeps room in the
     * field for its arrows and measures a column of digits otherwise, so its box starts some 20 px earlier. GeckoView
     * draws no arrows, and Vitro's box is as wide as GeckoView's.
     */
    private fun besideNumberFields(render: VitroRender, clip: CssRect): List<Rect> =
        ParityViews.all(render.root).filterIsInstance<EditText>()
            // Signed and decimal, as only that field's is: a time's or a code's boxes are as wide in both.
            .filter { it.isShown && it.inputType == (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED) }
            .mapNotNull { it.parent as? View }.distinct().flatMap { field ->
                val (x, y) = ParityViews.offsetIn(render.root, field)
                val d = render.density.toDouble()
                val left = floor(x / d - clip.x).toInt(); val right = ceil((x + field.width) / d - clip.x).toInt()
                val top = floor(y / d - clip.y).toInt(); val bottom = ceil((y + field.height) / d - clip.y).toInt()
                listOf(Rect(left - NUMBER_FIELD_ROOM, top, left, bottom), Rect(right, top, right + NUMBER_FIELD_ROOM, bottom))
            }.toList()

    /** Where a web page card has its page, CSS px of the crop: only a browser draws that, which the PC's render has none of. */
    private fun embeddedPages(render: VitroRender, clip: CssRect): List<Rect> =
        ParityViews.all(render.root).filterIsInstance<IframeCardView>().filter { it.isShown }.flatMap { ParityViews.all(it) }
            // The stand-in for the page ([ParityIslands.page]).
            .filter { it.javaClass == FrameLayout::class.java && (it as FrameLayout).childCount == 0 && it.width > 0 && it.height > 0 }
            .map { v ->
                val (x, y) = ParityViews.offsetIn(render.root, v)
                val d = render.density.toDouble()
                Rect(floor(x / d - clip.x).toInt(), floor(y / d - clip.y).toInt(), ceil((x + v.width) / d - clip.x).toInt(), ceil((y + v.height) / d - clip.y).toInt())
            }.toList()

    fun measure(case: ParityCase, frame: ParityFrame, ref: ParityReference, render: VitroRender): Pair<ParityMeasure, Bitmap> {
        val structural = measureStructure(case, ref, render)
        val (pixel, side) = measureVisual(case, frame, ref, render)
        return structural.copy(pixel = pixel) to side
    }
}

/** baseline.json: the drift a corpus is known to have, per frame/case, with why. A case may not get worse than this. */
class ParityBaseline(private val file: File) {
    private val json: JSONObject = file.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }?.let(::JSONObject) ?: JSONObject()

    fun entry(key: String): JSONObject? = json.optJSONObject(key)

    /** Why [m] is worse than the known drift for [key], or empty when it isn't. */
    fun worse(key: String, m: ParityMeasure, t: Threshold = Threshold()): List<String> {
        val b = entry(key) ?: return listOf("not in baseline.json")
        return worseThan(b, m, t)
    }

    /** Rewrites the entries of the cases in [results]; entries for cases that didn't run stay as they are. */
    fun write(results: List<ParityResult>) {
        if (results.isEmpty()) return
        // Only measured cases replace (or drop) their entry: a render error or a missing reference keeps the old one.
        val ran = results.filter { it.measure != null }.map { it.key }.toSet()
        val out = JSONObject()
        out.put("_comment", "Known drift per frame/case: the harness fails when a case gets worse than this (plus slack: " +
            "$BOUNDS_SLACK px bounds, $FONT_SLACK px font). Structure only: how a card looks is the device run's (device-known.json). Regenerate with " +
            "-PvitroParityUpdateBaseline=true; keep or write each \"reason\". An update records regressions too: read the " +
            "diff before committing it, and keep the entries of cases with an open regression. #794 empties this file.")
        val entries = java.util.TreeMap<String, Any>()
        for (k in json.keys().asSequence().filter { it !in ran && !it.startsWith("_") }) entries[k] = json.get(k)
        for (r in results) {
            val m = r.measure ?: continue
            // An open bug is tracked in open.json, never as drift.
            if (r.status == ParityStatus.OPEN) continue
            if (m.over(r.case.threshold).isEmpty()) continue
            entries[r.key] = JSONObject()
                .put("bounds", if (m.bounds.isInfinite()) UNBOUNDED else round(m.bounds, 1))
                .put("font", round(m.fontDelta, 1)).put("missingText", m.missingTexts.size)
                .apply { if (m.extraTexts.isNotEmpty()) put("extraText", m.extraTexts.size) }
                .apply { if (m.slotsVitro != m.slotsHa) put("slotDelta", m.slotsVitro - m.slotsHa) }
                .put("reason", entry(r.key)?.optString("reason")?.takeIf { it.isNotBlank() } ?: "not triaged yet (#794)")
        }
        entries.forEach { (k, v) -> out.put(k, v) }
        // org.json escapes "/" as "\/" (valid either way): plain slashes keep the keys readable and diffs small.
        file.writeText(out.toString(1).replace("\\/", "/") + "\n")
    }

    companion object {
        /** A fatal result in any selected corpus prevents all baseline writes. */
        internal fun writeStaged(staged: List<Pair<ParityBaseline, List<ParityResult>>>) {
            if (staged.any { (_, results) -> fatalResults(results, acceptDrift = true).isNotEmpty() }) return
            staged.forEach { (baseline, results) -> baseline.write(results) }
        }

        /** Why [m] is worse than the measures recorded in [b] (a baseline.json or open.json entry), with the slack. */
        fun worseThan(b: JSONObject, m: ParityMeasure, t: Threshold = Threshold()): List<String> = buildList {
            val known = boundsOf(b)
            if (m.bounds > known + BOUNDS_SLACK) add("bounds Δ${num(m.bounds)} > baseline ${num(known)}")
            m.positionFailure()?.let { add(it) }
            if (m.fontDelta > b.optDouble("font", 0.0) + FONT_SLACK) add("font Δ${num(m.fontDelta)} > baseline ${num(b.optDouble("font"))}")
            if (m.missingTexts.size > b.optInt("missingText", 0)) add("${m.missingTexts.size} texts missing > baseline ${b.optInt("missingText")}")
            if (m.extraTexts.size > b.optInt("extraText", 0)) add("${m.extraTexts.size} extra Vitro texts > baseline ${b.optInt("extraText")}")
            if (m.wrapBreaks.isNotEmpty()) add(wrapReason(m.wrapBreaks))
            // Vitro's card count minus HA's: a known mismatch is accepted as it is, a new or changed one isn't.
            val slots = m.slotsVitro - m.slotsHa
            if (slots != 0 && slots != b.optInt("slotDelta", 0)) add("Vitro shows ${m.slotsVitro} card(s) for HA's ${m.slotsHa}; baseline: ${b.optInt("slotDelta", 0)} more")
        }

        /** baseline.json's bounds for a card Vitro doesn't draw at all (no slot to measure). */
        const val UNBOUNDED = "unbounded"

        /** An entry's bounds: [UNBOUNDED] (and the 1e9 older files wrote for it) reads as infinite. */
        fun boundsOf(entry: JSONObject): Double {
            if (entry.optString("bounds") == UNBOUNDED) return Double.POSITIVE_INFINITY
            val v = entry.optDouble("bounds", 0.0)
            return if (v >= 1e9) Double.POSITIVE_INFINITY else v
        }

        const val BOUNDS_SLACK = 1.0
        const val FONT_SLACK = 0.5
        private fun round(v: Double, places: Int): Double { val f = Math.pow(10.0, places.toDouble()); return Math.round(v * f) / f }
    }
}

/**
 * open.json: cases whose structure Vitro gets wrong today (bounds, a text it leaves out or sizes otherwise, a card
 * count), per frame/case, each with its `owner` (the PR that fixes it, `#928`), the `issue` that tracks the bug (never
 * only a note) and `reason`. These are real bugs: the run reports them as open (not failing, so the case can land
 * before its fix) and fails once one matches, so the fix drops its entry and the case guards it from then on. A case
 * is never in both files. How a card looks isn't the host harness's to judge, so no entry is here for pixels alone:
 * the device run's device-known.json holds those.
 */
class ParityOpen(private val file: File) {
    private val json: JSONObject = file.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }?.let(::JSONObject) ?: JSONObject()

    /** The entry for [key] (`frame/case`), or null. An entry without an owner PR is an error, not an open bug. */
    fun entry(key: String): JSONObject? = json.optJSONObject(key)?.also {
        require(Regex("^#\\d+$").matches(it.optString("owner"))) { "open.json $key: `owner` must be the PR that fixes it (#123)" }
        require(Regex("^#\\d+$").matches(it.optString("issue"))) { "open.json $key: `issue` must be the GitHub issue that tracks the bug (#123)" }
        require(it.has("bounds")) { "open.json $key: record the case's measures (bounds, font, missingText, slotDelta) so it can't get worse unseen" }
        require(it.optString("reason").isNotBlank()) { "open.json $key: `reason` says what Vitro draws wrong" }
    }

    /** What the run says about an open entry: the bug and who owns its fix. */
    fun describe(key: String): String? = entry(key)?.let { "open (${it.getString("owner")}): ${it.getString("reason")}" }

    /**
     * How an open entry judges a measured case: null when [key] isn't listed; otherwise OPEN with the bug while the case
     * is still [over] its threshold, and ERROR once it matches (drop the entry) or when baseline.json lists it too
     * ([inBaseline]).
     */
    fun judge(key: String, over: List<String>, inBaseline: Boolean, m: ParityMeasure? = null, t: Threshold = Threshold()): Pair<ParityStatus, List<String>>? {
        val bug = describe(key) ?: return null
        // The case's measures when the entry was written: an open case that gets worse than them is a regression,
        // so the known bug can't hide a new one in the same card (or the same dashboard).
        val worse = if (m != null) ParityBaseline.worseThan(entry(key)!!, m, t).map { it.replace("baseline", "open.json") } else emptyList()
        return when {
            inBaseline -> ParityStatus.ERROR to listOf("listed in both open.json and baseline.json: an open bug isn't drift")
            over.isEmpty() -> ParityStatus.ERROR to listOf("matches HA now: drop it from open.json ($bug)")
            worse.isNotEmpty() -> ParityStatus.REGRESSION to over + worse + "worse than open.json records for it ($bug)"
            else -> ParityStatus.OPEN to over + bug
        }
    }

    /**
     * An open entry on a case whose view HA's frontend draws (route `frontend`): Vitro draws nothing there, so the bug it
     * names can't be checked, and the run says so as an ERROR instead of an ordinary match. Null when [key] isn't listed.
     */
    fun judgeFrontend(key: String): Pair<ParityStatus, List<String>>? {
        val bug = describe(key) ?: return null
        return ParityStatus.ERROR to listOf("HA's frontend draws its view, so Vitro draws nothing to check: drop it from open.json ($bug)")
    }

    val keys: Set<String> get() = json.keys().asSequence().filter { !it.startsWith("_") }.toSet()
}

/** index.html, report.md and report.json under [dir], with one side-by-side image per case in img/. */
object ParityReportWriter {
    private const val REFLOWED = "not judged (row reflowed)"

    private val ParityResult.reportNotes: List<String> get() {
        val moved = measure?.reflow.orEmpty()
        if (moved.isEmpty()) return notes
        return notes + moved.joinToString(prefix = "Text position $REFLOWED for ") { "“${it.text.take(40)}”" }
    }

    fun write(dir: File, results: List<ParityResult>, haVersion: String) {
        dir.mkdirs()
        val sorted = results.sortedWith(compareBy<ParityResult> { it.status.ordinal }.thenByDescending { it.measure?.pixel?.tolerant ?: 2.0 }.thenBy { it.key })
        File(dir, "report.json").writeText(JSONObject().put("haVersion", haVersion).put("results", JSONArray(sorted.map(::json))).toString(1) + "\n")
        File(dir, "report.md").writeText(markdown(sorted, haVersion))
        File(dir, "index.html").writeText(html(sorted, haVersion))
    }

    private fun json(r: ParityResult) = JSONObject().apply {
        put("corpus", r.corpus); put("frame", r.frame.id); put("case", r.case.id); put("title", r.case.title); put("status", r.status.name.lowercase())
        r.measure?.let { m ->
            put("pixelTolerant", m.pixel.tolerant); put("pixelStrict", m.pixel.strict); put("region", m.pixel.region); put("stray", m.pixel.stray.delta); m.pixel.stray.at?.let { put("strayAt", it.flattenToString()) }; m.strayColor?.let { put("strayColor", it) }; m.textColor?.let { put("textColor", it) }; m.textColorDelta?.let { put("textColorDelta", it) }; put("meanLuma", m.pixel.meanLuma)
            put("bounds", if (m.bounds.isInfinite()) JSONObject.NULL else m.bounds); put("slotsHa", JSONArray(m.haSlots.map(::rectJson))); put("slotsVitro", JSONArray(m.vitroSlots.map(::rectJson)))
            put("fontDelta", m.fontDelta); put("positionDelta", m.positionDelta); put("missingTexts", JSONArray(m.missingTexts))
            put("placementDelta", m.placementDelta)
            put("extraTexts", JSONArray(m.extraTexts))
            put("texts", JSONArray(m.texts.map { t ->
                JSONObject().apply {
                    put("text", t.text); put("sizeHa", t.sizeHa); put("sizeVitro", t.sizeVitro ?: JSONObject.NULL)
                    put("dx", t.dx ?: JSONObject.NULL); put("dy", t.dy ?: JSONObject.NULL)
                    if (t in m.reflow) put("position", REFLOWED)
                    t.reflowDelta?.let { put("reflowDelta", it) }
                    t.anchorDx?.let { put("anchorDx", it) }
                    t.nativeInputDx?.let { put("nativeInputDx", it) }
                    if (t.described) put("described", true)
                    t.wrap?.let { put("wrap", it) }
                }
            }))
        }
        put("reasons", JSONArray(r.reasons)); put("notes", JSONArray(r.reportNotes)); r.image?.let { put("image", it) }
    }

    private fun rectJson(r: CssRect) = JSONArray(listOf(r.x, r.y, r.w, r.h).map { Math.round(it * 10) / 10.0 })

    private fun counts(results: List<ParityResult>) = ParityStatus.values().mapNotNull { s -> results.count { it.status == s }.takeIf { it > 0 }?.let { "$it ${s.label}" } }.joinToString(", ")

    private fun markdown(results: List<ParityResult>, haVersion: String) = buildString {
        appendLine("# Vitro parity report")
        appendLine()
        appendLine("Home Assistant $haVersion. ${counts(results)}. Judged on structure (bounds, text position, font size, texts and card slots) and, where that matches, on wrong colors; the rest of how a card looks is the device run's. The pixels and region columns are shown for the diff, not judged. Bounds: largest card edge offset. Font: largest text size difference. Texts: HA text runs found in Vitro's views.")
        appendLine()
        appendLine("| Status | Frame | Case | Pixels | Region Δ | Bounds Δ | Font Δ | Texts | Why |")
        appendLine("|---|---|---|---:|---:|---:|---:|---:|---|")
        for (r in results) {
            val m = r.measure
            val texts = m?.let { "${it.texts.count { t -> t.found }}/${it.texts.size}" } ?: ""
            val why = (r.reasons + r.reportNotes).joinToString("; ").replace("|", "\\|")
            appendLine("| ${r.status.label} | ${r.frame.id} | ${r.case.id} | ${m?.let { pct(it.pixel.tolerant) } ?: ""} | ${m?.let { num2(it.pixel.region) } ?: ""} | ${m?.let { num(it.bounds) } ?: ""} | ${m?.let { num(it.fontDelta) } ?: ""} | $texts | $why |")
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun html(results: List<ParityResult>, haVersion: String) = buildString {
        append("""<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Vitro parity</title><style>
:root{--bg:#fafafa;--fg:#18181b;--mu:#71717a;--card:#fff;--line:#e4e4e7}
@media (prefers-color-scheme:dark){:root{--bg:#0b0b0f;--fg:#f4f4f5;--mu:#a1a1aa;--card:#18181b;--line:#27272a}}
body{margin:0;padding:16px;background:var(--bg);color:var(--fg);font:14px/1.5 system-ui,sans-serif}
h1{font-size:20px;margin:0 0 4px}p{color:var(--mu);margin:0 0 16px;max-width:900px}
.r{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:12px;margin:0 0 12px}
.h{display:flex;flex-wrap:wrap;gap:8px 16px;align-items:baseline}.h b{font-size:15px}.m{color:var(--mu)}
.s{font-weight:600;padding:1px 8px;border-radius:99px;font-size:12px}
.regression,.error,.no-reference{background:#fee2e2;color:#991b1b}.known-drift{background:#fef3c7;color:#92400e}.open-bug{background:#fce7f3;color:#9d174d}.match{background:#dcfce7;color:#166534}.collected{background:#e0e7ff;color:#3730a3}
img{max-width:100%;height:auto;margin-top:8px;border-radius:6px;image-rendering:auto}
ul{margin:6px 0 0;padding-left:18px;color:var(--mu)}
</style></head><body>""")
        append("<h1>Vitro parity</h1><p>Home Assistant ${esc(haVersion)}. ${esc(counts(results))}. Each row shows Home Assistant's render, Vitro's, and the difference (red: differs even with a 1 px shift; orange: differs only by a shift; blue: masked).</p>")
        for (r in results) {
            val m = r.measure
            append("<div class=\"r\"><div class=\"h\"><span class=\"s ${r.status.label.replace(' ', '-')}\">${esc(r.status.label)}</span><b>${esc(r.frame.id)} / ${esc(r.case.id)}</b><span class=\"m\">${esc(r.case.title)}</span>")
            if (m != null) append("<span>pixels ${pct(m.pixel.tolerant)} (strict ${pct(m.pixel.strict)})</span><span>region Δ${num2(m.pixel.region)}</span><span>stray color Δ${num2(m.pixel.stray.delta)}</span><span>bounds Δ${num(m.bounds)} px</span><span>font Δ${num(m.fontDelta)} px</span><span>texts ${m.texts.count { it.found }}/${m.texts.size}</span>")
            append("</div>")
            val lines = r.reasons + r.reportNotes + (m?.missingTexts?.take(8)?.map { "not in Vitro's views: “$it”" } ?: emptyList()) +
                (m?.extraTexts?.take(8)?.map { "extra in Vitro: “$it”" } ?: emptyList()) +
                (m?.texts?.filter { it.sizeVitro != null && abs(it.sizeVitro - it.sizeHa) > 0.5 }?.take(8)?.map { "“${it.text.take(40)}”: HA ${num(it.sizeHa)} px, Vitro ${num(it.sizeVitro!!)} px" } ?: emptyList())
            if (lines.isNotEmpty()) append("<ul>").append(lines.joinToString("") { "<li>${esc(it)}</li>" }).append("</ul>")
            r.image?.let { append("<img loading=\"lazy\" src=\"${esc(it)}\" alt=\"${esc(r.key)}\">") }
            append("</div>")
        }
        append("</body></html>\n")
    }
}
