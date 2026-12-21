/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.text.Layout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.parity.ParityCompare.haCuts
import dev.glassworks.engine.vitro.parity.ParityCompare.indexOfFolded
import dev.glassworks.engine.vitro.parity.ParityCompare.shownOccurrence
import dev.glassworks.engine.vitro.parity.ParityCompare.standalone
import kotlin.math.abs

/** Physical edges in page CSS px. Both caret positions can coincide for an English label on an RTL page. */
internal fun VitroRender.horizontalBounds(vt: VitroText, start: Int, end: Int): Pair<Double, Double>? {
    val layout = vt.layout ?: return null
    val limit = minOf(end, layout.text.length, layout.getLineEnd(layout.lineCount - 1))
    if (limit <= start) return null
    val bounds = FloatArray(4 * (limit - start))
    layout.fillCharacterBounds(start, limit, bounds, 0)
    var left = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    for (at in bounds.indices step 4) {
        if (bounds[at + 2] <= bounds[at]) continue
        left = minOf(left, bounds[at])
        right = maxOf(right, bounds[at + 2])
    }
    if (!left.isFinite()) return null
    val origin = ParityViews.contentOrigin(root, vt.view).first + vt.originX
    return (origin + left) / density.toDouble() to (origin + right) / density.toDouble()
}

internal data class TextMatch(val run: VitroText, val start: Int, val elided: Boolean)

/** Compare the aligned edge of a whole label, or remove just the advance difference of an inline
 * prefix. Its translation still counts against the suffix. A clipped or wrapped range has no such anchor. */
internal fun VitroRender.anchorOffset(
    i: Int, refs: List<RefText>, matches: Map<Int, TextMatch>, needles: List<String>, dx: Double,
): Double? {
    val (vt, index) = matches.getValue(i)
    val layout = vt.layout ?: return null
    val ref = refs[i]
    val length = needles[i].length
    val start = vt.offsets[index]
    val line = layout.getLineForOffset(start)
    if (ref.breaks != null || layout.getLineForOffset(vt.offsets[index + length - 1]) != line) return null
    val rtl = layout.getParagraphDirection(line) < 0
    val slot = slots[ref.slot]
    if (index == 0) {
        // Some labels (calendar weekdays) are centered by translating a start-aligned line inside
        // its cell. Its center then coincides with the unrounded cell center to within a device px.
        val center = vt.view.translationX + vt.originX + (layout.getLineLeft(line) + layout.getLineRight(line)) / 2
        val whole = length == vt.normalized.length
        val centered = whole && (layout.alignment == Layout.Alignment.ALIGN_CENTER ||
            (vt.view.translationX != 0f && abs(center - vt.view.width / 2f) <= 1f))
        // In an RTL paragraph the first word also has a fixed right edge when a unit follows.
        val rightAligned = if (rtl) layout.alignment == Layout.Alignment.ALIGN_NORMAL
            else whole && layout.alignment == Layout.Alignment.ALIGN_OPPOSITE
        if (!centered && !rightAligned) return null
        val edge = horizontalBounds(vt, start, vt.offsets[length - 1] + 1)?.second ?: return null
        val endDx = edge - slot.x - ref.box.right
        val aligned = if (centered) (dx + endDx) / 2 else endDx
        return aligned.takeIf { abs(it) < abs(dx) }
    }
    val previous = matches[i - 1] ?: return null
    val before = refs[i - 1]
    if (previous.run !== vt || previous.elided || before.slot != ref.slot || before.breaks != null ||
        haCuts(before, slot) || before.box.y >= ref.box.bottom || ref.box.y >= before.box.bottom ||
        previous.start >= index) return null
    val from = vt.offsets[previous.start]
    if (layout.getLineForOffset(from) != line) return null
    val after = previous.start + needles[i - 1].length
    if (after > index || vt.normalized.substring(after, index).isNotBlank()) return null
    val (left, right) = horizontalBounds(vt, from, vt.offsets[after - 1] + 1) ?: return null
    val advance = (right - left) - before.box.w
    return when {
        before.box.right <= ref.box.x -> dx - advance
        rtl && ref.box.right <= before.box.x -> dx + advance
        else -> null
    }
}

/** A pair shares a row on only one side and its change of separation accounts for the slot resize.
 * A taller slot alone says nothing about whether an individual text moved. */
private fun TextCheck.changedRow(runs: List<TextCheck>, resize: Double): Boolean {
    val y = haMid ?: return false
    val offset = dy ?: return false
    return runs.any { other ->
        if (other.slot != slot || other.haMid == null || other.dy == null) return@any false
        val before = abs(y - other.haMid)
        val after = abs(y + offset - (other.haMid + other.dy))
        (before <= POSITION_LIMIT) != (after <= POSITION_LIMIT) && abs(after - before - resize) <= POSITION_LIMIT
    }
}

/** Use HA widths after correcting for font advances at the aligned edge. */
private class RowLabel(val run: TextCheck, val box: CssRect, val haY: Double, val dx: Double, val y: Double) {
    val left = box.x + dx
    val right = box.right + dx
}

private fun TextCheck.rowLabel(): RowLabel? {
    val x = anchorDx ?: dx ?: return null
    if (haBox == null || haMid == null || dy == null) return null
    return RowLabel(this, haBox, haMid, x, haMid + dy)
}

private class LabelRow(val items: List<RowLabel>, ha: Boolean) {
    val left = items.minOf { if (ha) it.box.x else it.left }
    val right = items.maxOf { if (ha) it.box.right else it.right }
    val center = (left + right) / 2
    val widestGap = if (ha) items.sortedBy { it.box.x }.zipWithNext { a, b -> b.box.x - a.box.right }.maxOrNull() else null

    fun besideRow(other: LabelRow, pitch: Double): Boolean {
        val a = items.first()
        val b = other.items.first()
        return a.run.sizeHa == b.run.sizeHa && abs(abs(a.haY - b.haY) - pitch) <= POSITION_LIMIT
    }

    /** For a join, use the edge that HA rows share, or their center. The last item
     * determines the trailing inset when it includes a chip such as More. */
    fun joinedShift(sources: List<LabelRow>): Double {
        val ref = sources.last()
        val starts = sources.maxOf { it.left } - sources.minOf { it.left }
        val ends = sources.maxOf { it.right } - sources.minOf { it.right }
        return when {
            starts <= POSITION_LIMIT && ends > POSITION_LIMIT -> abs(left - ref.left)
            ends <= POSITION_LIMIT && starts > POSITION_LIMIT -> abs(right - ref.right)
            else -> abs(center - ref.center)
        }
    }

    /** A single HA row alone cannot tell us its alignment. Require one common
     * anchor across all the rows it split into, including the row that stayed put. */
    fun splitShift(parts: List<LabelRow>): Double = minOf(
        parts.maxOf { abs(it.left - left) },
        parts.maxOf { abs(it.center - center) },
        parts.maxOf { abs(it.right - right) },
    )
}

/** Group once per resized slot. Keep reference order within a row for its trailing inset. */
private fun List<RowLabel>.rows(ha: Boolean): Map<RowLabel, LabelRow> {
    fun mid(label: RowLabel) = if (ha) label.haY else label.y
    val groups = mutableListOf<MutableList<RowLabel>>()
    for (label in this) {
        val row = groups.firstOrNull { abs(mid(it.first()) - mid(label)) <= POSITION_LIMIT }
        if (row == null) groups.add(mutableListOf(label)) else row.add(label)
    }
    return buildMap {
        for (items in groups) {
            val row = LabelRow(items, ha)
            for (item in items) put(item, row)
        }
    }
}

internal data class RowPacking(val dx: Double, val overlap: Double = 0.0)

/** Check the actual neighbors after a wrap. Labels that stayed together retain their own gap.
 * Where two HA rows meet, use the widest gap on the contributing rows (between legend items).
 * With no observed gap we can still check for collisions. */
private fun LabelRow.packing(
    ha: Map<RowLabel, LabelRow>, vitro: Map<RowLabel, LabelRow>, pitch: Double,
): RowPacking {
    val sources = items.map(ha::getValue).distinct()
    val source = sources.singleOrNull()
    // Two singletons show no item gap. Consult adjacent rows of the same font size and pitch.
    val reference = if (source == null && sources.all { it.items.size == 1 }) {
        ha.values.distinct().filter { row -> row !in sources && sources.any { row.besideRow(it, pitch) } } + sources
    } else sources
    var error = if (source == null) joinedShift(reference) else source.splitShift(source.items.map(vitro::getValue).distinct())
    val itemGap = reference.mapNotNull { it.widestGap }.maxOrNull()
    var overlap = 0.0
    val sorted = items.sortedBy { it.left }
    for (i in 1 until sorted.size) {
        val a = sorted[i - 1]
        val b = sorted[i]
        val gap = b.left - a.right
        overlap = maxOf(overlap, -gap)
        if (ha.getValue(a) === ha.getValue(b)) error = maxOf(error, abs(a.dx - b.dx))
        else if (itemGap != null) error = maxOf(error, abs(gap - itemGap))
    }
    return RowPacking(error, overlap)
}

internal fun ParityMeasure.reflowedRows(): Map<TextCheck, RowPacking> = buildMap {
    for (slot in 0 until minOf(slotsHa, slotsVitro)) {
        val resize = vitroSlots[slot].h - haSlots[slot].h
        if (abs(resize) <= POSITION_LIMIT) continue
        val runs = texts.filter { it.slot == slot }
        val changed = runs.filter { it.changedRow(runs, resize) }
        if (changed.isEmpty()) continue
        val labels = runs.mapNotNull { it.rowLabel() }
        val ha = labels.rows(ha = true)
        val vitro = labels.rows(ha = false)
        val packing = mutableMapOf<LabelRow, RowPacking>()
        val byRun = labels.associateBy { it.run }
        for (run in changed) {
            val row = byRun[run]?.let(vitro::getValue)
            val check = if (row == null) RowPacking(abs(run.anchorDx ?: run.dx ?: 0.0))
                else packing.getOrPut(row) { row.packing(ha, vitro, abs(resize)) }
            put(run, check)
        }
    }
}

/** Pair runs before judging their metrics. Each slot has its own search cursors. */
internal fun matchTexts(
    render: VitroRender, haSlots: List<CssRect>, texts: List<RefText>, needles: List<String>,
    runs: Map<Int, List<VitroText>>,
): Map<Int, TextMatch> = buildMap {
    val copies = wholeLabels(render, haSlots, texts, needles, runs)
    val nonblank = texts.indices.filter { needles[it].isNotEmpty() }
    for ((slot, indices) in nonblank.groupBy { texts[it].slot }) {
        val candidates = runs[slot] ?: continue
        fun assign(split: Set<Int> = emptySet()): Map<Int, TextMatch> = buildMap {
            val used = HashMap<VitroText, Int>()
            for (i in indices) {
                val copy = copies[i]?.takeUnless { it in used }
                val search = when {
                    i in split -> candidates.filter { it.normalized.length > needles[i].length }
                    copy != null -> listOf(copy)
                    else -> candidates
                }
                val clamp = haCuts(texts[i], haSlots.getOrNull(slot)) || texts[i].shown != null
                val match = firstMatch(render, texts[i], search, used, needles[i], clamp) ?: continue
                used[match.run] = match.start + needles[i].length
                put(i, match)
            }
        }

        val paired = assign()
        // HA can split a second "Kitchen lights" into "Kitchen" and "lights". If a whole
        // label took their run, try the longer sentence for that label in either view order.
        val missing = indices.filter { it !in paired }
        val competing = indices.filterTo(mutableSetOf()) { i ->
            i in copies && missing.any { j ->
                j > i && needles[j].length < needles[i].length &&
                    indexOfFolded(needles[i], needles[j], whole = standalone(needles[j])) >= 0
            }
        }
        // A canvas description (or a genuine miss) can still lack a run. Keep every previous
        // match visible and require the split to account for more text.
        val split = if (competing.isEmpty()) null else assign(competing).takeIf { trial ->
            missing.any { trial[it]?.elided == false } &&
                paired.all { (i, old) -> i in trial && (old.elided || !trial.getValue(i).elided) }
        }
        putAll(split ?: paired)
    }
}

/** Prefer HA's casing, then view order. Use an elided occurrence only if none is fully visible. */
private fun firstMatch(
    render: VitroRender, text: RefText, candidates: List<VitroText>, used: Map<VitroText, Int>,
    needle: String, haClamps: Boolean,
): TextMatch? {
    val slot = text.slot
    fun match(vt: VitroText, idx: Int): TextMatch {
        val cut = !haClamps && ParityViews.elided(vt, vt.offsets[idx], vt.offsets[idx + needle.length - 1] + 1)
        return TextMatch(vt, idx, cut)
    }
    var elided: TextMatch? = null
    for (exact in listOf(true, false)) {
        for (vt in candidates) {
            val idx = shownOccurrence(render, vt, needle, used[vt] ?: 0, render.slots[slot], exact, render.slotViews[slot])
            if (idx < 0) continue
            val hit = match(vt, idx)
            if (!hit.elided) return hit
            if (elided == null) elided = hit
        }
    }
    if (elided != null) return elided

    for (vt in candidates) {
        val idx = belowViewport(render, text, vt, needle, used[vt] ?: 0)
        if (idx >= 0) return match(vt, idx)
    }
    return null
}

/** HA scrolls behind its sticky footer. Vitro ends the same scrollport just above that footer. */
private fun VitroRender.scrollBottom(scroll: ScrollView, slot: CssRect, ha: CssRect): Double? {
    val d = density.toDouble()
    val (x, y) = ParityViews.offsetIn(root, scroll)
    val left = x / d - slot.x
    val top = y / d - slot.y
    if (abs(left - ha.x) > 1 || abs(left + scroll.width / d - ha.right) > 1 || abs(top - ha.y) > 1) return null
    val bottom = top + scroll.height / d
    if (abs(bottom - ha.bottom) <= 1) return bottom
    val sheet = scroll.parent?.parent as? MoreInfoSheet ?: return null
    val footer = sheet.footerChromeView ?: return null
    if (footer.parent !== scroll.parent || footer.top != scroll.bottom) return null
    return bottom.takeIf { abs(it + footer.height / d - ha.bottom) <= 1 }
}

/** Only a recorded scroll descendant can match a clipped line. A sibling can occupy the same slot and height. */
private fun belowViewport(render: VitroRender, text: RefText, vt: VitroText, needle: String, from: Int): Int {
    val ha = text.scroll ?: return -1
    val box = text.box
    if (box.right <= ha.x || box.x >= ha.right || box.bottom <= ha.y || box.y > ha.bottom) return -1
    if (indexOfFolded(vt.normalized, needle, from, standalone(needle)) < 0) return -1
    val slot = render.slots[text.slot]
    val scroll = ParityViews.ancestors(vt.view).takeWhile { it !== render.slotViews[text.slot] }
        .filterIsInstance<ScrollView>().firstOrNull() ?: return -1
    if (!scroll.canScrollVertically(1)) return -1
    val bottom = render.scrollBottom(scroll, slot, ha) ?: return -1
    val behindFooter = ha.bottom > bottom + 1 && box.y >= bottom
    fun atEdge(y: Double, edge: Double) = y in (edge - 1)..edge
    if (!behindFooter && !atEdge(box.y, ha.bottom)) return -1
    val idx = shownOccurrence(render, vt, needle, from, slot, clipTo = scroll.getChildAt(0))
    if (idx < 0) return -1
    val layout = vt.layout ?: return -1
    val offset = vt.offsets[idx]
    val origin = ParityViews.contentOrigin(render.root, vt.view).second + vt.originY
    val top = (origin + layout.getLineTop(layout.getLineForOffset(offset))) / render.density.toDouble() - slot.y
    // A verified sticky footer covers this part of HA's scroll content on both sides (update notes).
    if (behindFooter) return if (top in bottom..ha.bottom) idx else -1
    // As with #3079, a sliver of the line box can reach the clip without any glyph ink. Compare
    // each top to its own edge and the tops to one another, even if the two edges round apart.
    if (!atEdge(top, bottom) || abs(top - box.y) > 1) return -1
    return idx
}

/**
 * Pair whole labels within each slot, so a chip never takes a word from the sentence behind it (#3027).
 * Assign repeated copies by position. Unequal counts (a state split over runs and a dropdown) keep view order.
 */
private fun wholeLabels(
    render: VitroRender, haSlots: List<CssRect>, texts: List<RefText>, needles: List<String>,
    runs: Map<Int, List<VitroText>>,
): Map<Int, VitroText> = buildMap {
    val labels = runs.mapValues { (_, group) -> group.groupBy { it.normalized } }
    for ((key, indices) in texts.indices.groupBy { texts[it].slot to needles[it] }) {
        val (slot, needle) = key
        if (needle.isEmpty()) continue
        val rect = render.slots.getOrNull(slot) ?: continue
        val copies = labels[slot]?.get(needle)?.filter { shownOccurrence(render, it, needle, 0, rect, clipTo = render.slotViews[slot]) == 0 } ?: continue
        if (copies.size != indices.size) continue
        if (indices.size == 1) {
            val run = copies.single()
            if (!ParityViews.elided(run, run.offsets.first(), run.offsets[needle.lastIndex] + 1)) put(indices.single(), run)
            continue
        }
        val positions = copies.map { render.rangeMetrics(it, it.offsets.first(), it.offsets.last()) }
        val costs = indices.map { index ->
            val text = texts[index]
            val clipped = haCuts(text, haSlots.getOrNull(slot))
            DoubleArray(copies.size) { j ->
                val (x, center) = positions[j]
                val dx = if (clipped) 0.0 else abs(x - rect.x - text.box.x)
                dx + abs(center - rect.y - text.box.y - text.box.h / 2)
            }
        }
        minimumAssignment(costs).forEachIndexed { i, j -> put(indices[i], copies[j]) }
    }
}

/** Hungarian algorithm for a square cost matrix. Returns the column assigned to each row in O(n³) time. */
private fun minimumAssignment(cost: List<DoubleArray>): IntArray {
    val n = cost.size
    // Column zero starts each augmenting path at the new row. A zero row marks an unassigned column.
    val rowAt = IntArray(n + 1)
    val previous = IntArray(n + 1)
    val rowPrice = DoubleArray(n + 1)
    val colPrice = DoubleArray(n + 1)
    for (row in 1..n) {
        rowAt[0] = row
        var col = 0
        val reached = BooleanArray(n + 1)
        val slack = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
        do {
            reached[col] = true
            val i = rowAt[col]
            var next = 0
            for (j in 1..n) if (!reached[j]) {
                val reduced = cost[i - 1][j - 1] - rowPrice[i] - colPrice[j]
                if (reduced < slack[j]) {
                    slack[j] = reduced
                    previous[j] = col
                }
                if (slack[j] < slack[next]) next = j
            }
            check(next != 0) { "No finite text assignment for row $row" }
            val step = slack[next]
            for (j in 0..n) {
                if (reached[j]) {
                    rowPrice[rowAt[j]] += step
                    colPrice[j] -= step
                } else slack[j] -= step
            }
            col = next
        } while (rowAt[col] != 0)
        do {
            val prior = previous[col]
            rowAt[col] = rowAt[prior]
            col = prior
        } while (col != 0)
    }
    return IntArray(n).also { result ->
        for (j in 1..n) result[rowAt[j] - 1] = j - 1
    }
}
