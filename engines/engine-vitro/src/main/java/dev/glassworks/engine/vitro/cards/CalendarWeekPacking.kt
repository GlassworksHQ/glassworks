/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pixel-limited week-row event packing with multi-day event slicing for HA's month calendar, wide (>= 870 px, #3475) and
 * narrow (#3866), whose events within a day are dots less tall than its bars.
 *
 * Ported from FullCalendar 7.1.5's day-grid auto-height placement (`buildPixelLimitedLayout` / `xe`, MIT licence,
 * `fullcalendar` 7.1.5 as bundled in Home Assistant frontend 20261125.5, recorded in `THIRD-PARTY-NOTICES.md`).
 * When a multi-day event is pushed below a crowded day's visible rows (or displaced by a "+N more" link), it is sliced
 * across the week and its remaining days move up into free levels instead of staying hidden behind "+1 more".
 */
internal object CalendarWeekPacking {
    private const val EPS = 1e-6
    private const val INITIAL_LEVEL_CAPACITY = 8 // ceil(150 / 20)
    private const val MAX_SLICES_PER_EVENT = 3
    private const val MAX_PASSES = 12
    private const val SLICE_PENALTY = 0.15

    /** One event segment overlapping a week row, in FullCalendar's sorted event order (`orderIndex`). */
    data class Seg(
        val orderIndex: Int,
        val start: Int, // inclusive day column (0 until cols)
        val end: Int, // exclusive day column (1..cols)
        val isStart: Boolean,
        val isEnd: Boolean,
        /** A dot of HA's narrow month ([Heights.dot]). */
        val isDot: Boolean = false,
    )

    /** How tall the events are for the packer, CSS px: a bar with its margin, a dot, and the last dot of a day. */
    data class Heights(val bar: Double, val dot: Double = bar, val lastDot: Double = dot)

    /** A visible slice of [sourceSeg] placed [top] CSS px under its day's top: at vertical [level] (`0`-based) in bars. */
    data class PlacedSlice(
        val sourceSeg: Seg,
        val start: Int,
        val end: Int,
        val isStart: Boolean,
        val isEnd: Boolean,
        val level: Int,
        val top: Double,
    )

    data class Result(
        val visible: List<PlacedSlice>,
        val hiddenCounts: IntArray,
        val shownLevels: IntArray,
        /** How far down each day's visible events go, CSS px: its "+N more" link starts there. */
        val contentHeights: DoubleArray,
    )

    /** One week item (a bar or an event within a day) with its week order, columns and end flags. */
    data class Item<T>(val ref: T, val order: Int, val from: Int, val to: Int, val isStart: Boolean, val isEnd: Boolean, val isDot: Boolean = false)

    /**
     * Packs one month week's bars and events within a day, invoking [onVisible] for each visible slice (its run and its
     * top, CSS px) and [onDay] for each day's `(col, shownLevels, hiddenCount, contentHeight)`. [strict]: HA's narrow
     * month, where an event never goes over one before it.
     */
    fun <T> packWeek(
        cols: Int,
        items: List<Item<T>>,
        heights: Heights,
        room: Float,
        moreLinkHeight: Float,
        strict: Boolean,
        onVisible: (ref: T, run: IntArray, top: Float) -> Unit,
        onDay: (col: Int, shownLevels: Int, hiddenCount: Int, contentHeight: Float) -> Unit,
    ) {
        val sorted = items.sortedBy { it.order }
        val segs = sorted.mapIndexed { idx, it -> Seg(idx, it.from, it.to + 1, it.isStart, it.isEnd, it.isDot) }
        val res = pack(cols, segs, heights, room.toDouble(), moreLinkHeight.toDouble(), strict)
        for (s in res.visible) {
            val ref = sorted[s.sourceSeg.orderIndex].ref
            onVisible(ref, intArrayOf(s.start, s.end - 1, if (s.isStart) 1 else 0, if (s.isEnd) 1 else 0, s.level), s.top.toFloat())
        }
        for (c in 0 until cols) onDay(c, res.shownLevels[c], res.hiddenCounts[c], res.contentHeights[c].toFloat())
    }

    /** Slices a single-level bar across days `[from]..[to]` wherever [level] < `shownLevels[rowBase + c]`. */
    fun sliceBarRuns(from: Int, to: Int, isStart: Boolean, isEnd: Boolean, level: Int, rowBase: Int, shownLevels: IntArray, out: MutableList<IntArray>) {
        out.clear()
        var c = from
        while (c <= to) {
            if (level >= shownLevels[rowBase + c]) { c++; continue }
            val start = c
            while (c + 1 <= to && level < shownLevels[rowBase + c + 1]) c++
            out += intArrayOf(start, c, if (start == from && isStart) 1 else 0, if (c == to && isEnd) 1 else 0, level)
            c++
        }
    }

    /**
     * Applies visibility, rounded start/end corners, tentative or solid background and past-day alpha to a bar's
     * pre-allocated piece views for its current [runs].
     */
    fun styleBarPieces(
        ctx: VitroCardContext,
        pieces: List<View>,
        runs: List<IntArray>,
        color: Int,
        tentative: Boolean,
        rtl: Boolean,
        isPastStartCol: (Int) -> Boolean,
    ) {
        val radius = ctx.dp * 4f
        pieces.forEachIndexed { k, p ->
            val run = runs.getOrNull(k)
            p.visibility = if (run != null) View.VISIBLE else View.GONE
            if (run == null) return@forEachIndexed
            val left = if (rtl) (if (run[3] == 1) radius else 0f) else (if (run[2] == 1) radius else 0f)
            val right = if (rtl) (if (run[2] == 1) radius else 0f) else (if (run[3] == 1) radius else 0f)
            p.background = if (tentative) {
                TentativeEvent.bar(ctx, color, left > 0f, right > 0f)
            } else {
                GradientDrawable().apply {
                    cornerRadii = floatArrayOf(left, left, right, right, right, right, left, left)
                    setColor(color)
                }
            }
            // `.ha-fc-day-past .ha-fc-event`: a piece that starts on a past day.
            p.alpha = if (isPastStartCol(run[0])) 0.5f else 1f
        }
    }

    /**
     * Distributes [avail] CSS px across week rows so each gets an equal share at least its minimum in [mins], filling
     * [rowTops] and [rowHs] (every row except the last includes its bottom [line]), and returning the total height.
     */
    fun distributeWeekRows(mins: FloatArray, avail: Float, line: Float, rowTops: FloatArray, rowHs: FloatArray): Float {
        val rows = mins.size
        val fixed = BooleanArray(rows)
        val ext = FloatArray(rows)
        while (true) {
            val free = (0 until rows).filter { !fixed[it] }
            if (free.isEmpty()) break
            val share = (avail - (0 until rows).filter { fixed[it] }.sumOf { mins[it].toDouble() }.toFloat()) / free.size
            val over = free.filter { mins[it] > share }
            if (over.isEmpty()) {
                free.forEach { ext[it] = share }
                break
            }
            over.forEach { fixed[it] = true }
        }
        for (r in 0 until rows) if (fixed[r]) ext[r] = mins[r]
        var y = 0f
        for (r in 0 until rows) {
            rowTops[r] = y
            rowHs[r] = if (r == rows - 1) ext[r] - line else ext[r]
            y += ext[r]
        }
        return y
    }

    /**
     * The level a day-row segment over days [from]..[to] takes, [taken] holding each day's levels in use (and
     * getting this one): FullCalendar's placement (fullcalendar 7.1.5, SegHierarchy). `eventOrderStrict` (HA's
     * narrow month, ha-full-calendar.ts:465-471) puts it under every segment before it on its days; otherwise it
     * takes the first level that's free on all of them, filling a gap an earlier, longer one left.
     */
    fun placeLevel(taken: List<MutableSet<Int>>, from: Int, to: Int, strict: Boolean): Int {
        val level = if (strict) {
            (from..to).maxOf { c -> (taken[c].maxOrNull() ?: -1) + 1 }
        } else {
            generateSequence(0) { it + 1 }.first { k -> (from..to).none { k in taken[it] } }
        }
        for (c in from..to) taken[c] += level
        return level
    }

    private interface HasSpan {
        val start: Int
        val end: Int
    }

    private data class Span(override val start: Int, override val end: Int) : HasSpan

    private data class SliceKey(val orderIndex: Int, val sliceStart: Int)

    private data class Slice(
        val sourceSeg: Seg,
        override val start: Int,
        override val end: Int,
        val isStart: Boolean,
        val isEnd: Boolean,
    ) : HasSpan {
        val isSliced: Boolean get() = start != sourceSeg.start || end != sourceSeg.end
        val key: SliceKey get() = SliceKey(sourceSeg.orderIndex, if (isSliced) start else -1)
    }

    private data class Reservation(override val start: Int, override val end: Int, val levelIndex: Int) : HasSpan

    private data class HiddenGroup(
        override val start: Int,
        override val end: Int,
        val hiddenSlices: MutableList<Slice>,
    ) : HasSpan

    private sealed class Work {
        class Fire(val slice: Slice) : Work()
        class MoreLink(val span: Span) : Work()
    }

    private data class SplitChoice(val levelIndex: Int, val slices: List<Slice>, val score: Double)

    private data class Placement(
        val levels: MutableList<MutableList<Slice>>,
        val coords: MutableMap<SliceKey, Double>,
        val excluded: MutableList<Slice>,
    )

    /**
     * Packs [segs] into a [cols]-column week row of pixel height [maxHeight] (CSS px), where each event takes its
     * [heights] and a "+N more" link takes [moreLinkHeight] CSS px.
     *
     * FullCalendar measures what it put on the page, hidden or not, and packs again until nothing changes. Which dot is
     * its day's last, and so the taller one, is known only then, and so is how many levels it looks at ([capacity]).
     */
    fun pack(
        cols: Int,
        segs: List<Seg>,
        heights: Heights,
        maxHeight: Double,
        moreLinkHeight: Double,
        eventOrderStrict: Boolean = false,
        eventSlicing: Boolean = true,
    ): Result {
        var capacity = INITIAL_LEVEL_CAPACITY
        var onPage: Collection<Slice> = initialLevels(segs, eventOrderStrict, capacity).first.flatten().map(::toSlice)
        var last = lastDots(onPage)
        for (pass in 1..MAX_PASSES) {
            val smallest = onPage.minOfOrNull { heightOf(it, heights, last) } ?: heights.bar
            val looksAt = max(capacity, ceil(maxHeight / smallest).toInt())
            val measured = last
            val (result, drawn) = packOnce(cols, segs, heights.bar, { heightOf(it, heights, measured) }, maxHeight, moreLinkHeight, eventOrderStrict, eventSlicing, looksAt)
            onPage = drawn
            last = lastDots(drawn)
            if (pass == MAX_PASSES || last == measured && looksAt == capacity) return result
            capacity = looksAt
        }
        error("unreachable")
    }

    /** Each day's last dot of those on the page. */
    private fun lastDots(onPage: Collection<Slice>): Map<Int, Int> =
        onPage.filter { it.sourceSeg.isDot }.groupBy { it.start }.mapValues { (_, dots) -> dots.maxOf { it.sourceSeg.orderIndex } }

    private fun heightOf(slice: Slice, heights: Heights, last: Map<Int, Int>): Double = when {
        !slice.sourceSeg.isDot -> heights.bar
        last[slice.start] == slice.sourceSeg.orderIndex -> heights.lastDot
        else -> heights.dot
    }

    /** One of FullCalendar's passes, and the slices it puts on the page for it, hidden ones too. */
    private fun packOnce(
        cols: Int,
        segs: List<Seg>,
        barHeight: Double,
        segHeight: (Slice) -> Double,
        maxHeight: Double,
        moreLinkHeight: Double,
        eventOrderStrict: Boolean,
        eventSlicing: Boolean,
        levelCapacity: Int,
    ): Pair<Result, Collection<Slice>> {
        val (segLevels, excludedSegs) = initialLevels(segs, eventOrderStrict, levelCapacity)
        val initialSlices = segLevels.mapTo(ArrayList(segLevels.size)) { lvl -> lvl.mapTo(ArrayList(lvl.size), ::toSlice) }
        val excludedSlices = excludedSegs.mapTo(ArrayList(excludedSegs.size), ::toSlice)

        val first = placeVertically(initialSlices, segHeight, maxHeight)
        val overflow = ArrayList<Slice>(first.excluded.size + excludedSlices.size).apply {
            addAll(first.excluded)
            addAll(excludedSlices)
            sortWith(SLICE_ORDER)
        }
        val limitBeforeLink = max(0.0, maxHeight - moreLinkHeight)
        fun fitsBeforeLink(slice: Slice): Boolean {
            val top = first.coords[slice.key] ?: return false
            return top + segHeight(slice) <= limitBeforeLink + EPS
        }

        val moreLinkLevelFn: ((Span, List<List<Slice>>) -> Int)? = if (!eventSlicing) null else { span, levels ->
            var res = 0
            for (lvl in levels.lastIndex downTo 0) {
                val hit = queryOverlapping(levels[lvl], span)
                if (hit.isNotEmpty()) {
                    res = if (hit.all(::fitsBeforeLink)) lvl + 1 else lvl
                    break
                }
            }
            res
        }

        val (repackedLevels, repackedHidden) = repack(first.levels, overflow, eventOrderStrict, eventSlicing, moreLinkLevelFn)
        val second = placeVertically(repackedLevels, segHeight, Double.POSITIVE_INFINITY)
        val evicted = evictOverflows(repackedLevels, repackedHidden, second.coords, segHeight, maxHeight, limitBeforeLink)

        val allHidden = ArrayList<Slice>(evicted.size + repackedHidden.size).apply {
            addAll(evicted)
            addAll(repackedHidden)
        }
        val visible = ArrayList<PlacedSlice>()
        val contentHeights = DoubleArray(cols)
        for (lvl in repackedLevels) {
            for (s in lvl) {
                val top = second.coords[s.key] ?: continue
                visible += PlacedSlice(s.sourceSeg, s.start, s.end, s.isStart, s.isEnd, (top / barHeight).roundToInt(), top)
                val bottom = top + segHeight(s)
                for (c in s.start until s.end) contentHeights[c] = max(contentHeights[c], bottom)
            }
        }
        val hiddenCounts = IntArray(cols)
        for (s in allHidden) {
            for (c in s.start until s.end) hiddenCounts[c]++
        }
        val shownLevels = IntArray(cols) { c -> (contentHeights[c] / barHeight).roundToInt() }
        val drawn = (segLevels.flatten().map(::toSlice) + repackedLevels.flatten()).distinctBy { it.key }
        return Result(visible, hiddenCounts, shownLevels, contentHeights) to drawn
    }

    private fun overlaps(a: HasSpan, b: HasSpan): Boolean = a.start < b.end && b.start < a.end

    private fun intersect(a: HasSpan, b: HasSpan): Span? {
        val s = max(a.start, b.start)
        val e = min(a.end, b.end)
        return if (s < e) Span(s, e) else null
    }

    private fun findInsert(list: List<HasSpan>, start: Int): Int {
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].start < start) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun <T : HasSpan> insertSorted(list: MutableList<T>, item: T) {
        list.add(findInsert(list, item.start), item)
    }

    private fun <T : HasSpan> queryOverlapping(sorted: List<T>, target: HasSpan): List<T> {
        var i = findInsert(sorted, target.start)
        if (i > 0) i--
        val out = ArrayList<T>()
        while (i < sorted.size) {
            val s = sorted[i]
            if (s.start >= target.end) break
            if (overlaps(s, target)) out += s
            i++
        }
        return out
    }

    private fun subtractSpans(base: HasSpan, obstacles: List<HasSpan>): List<Span> {
        val out = ArrayList<Span>()
        var cursor = base.start
        for (o in obstacles) {
            if (o.end <= cursor) continue
            if (o.start >= base.end) break
            if (o.start > cursor) out += Span(cursor, min(o.start, base.end))
            cursor = max(cursor, o.end)
            if (cursor >= base.end) break
        }
        if (cursor < base.end) out += Span(cursor, base.end)
        return out
    }

    private fun mergeSpanInto(spans: MutableList<Span>, add: HasSpan) {
        val out = ArrayList<Span>(spans.size + 1)
        var cur = Span(add.start, add.end)
        var inserted = false
        for (s in spans) {
            when {
                s.end <= cur.start -> out += s
                cur.end <= s.start -> {
                    if (!inserted) { out += cur; inserted = true }
                    out += s
                }
                else -> cur = Span(min(cur.start, s.start), max(cur.end, s.end))
            }
        }
        if (!inserted) out += cur
        spans.clear()
        spans.addAll(out)
    }

    private fun toSlice(seg: Seg) = Slice(seg, seg.start, seg.end, seg.isStart, seg.isEnd)

    private fun subSlice(slice: Slice, start: Int, end: Int) =
        Slice(slice.sourceSeg, start, end, slice.isStart && start == slice.start, slice.isEnd && end == slice.end)

    private fun subtractSlice(slice: Slice, obstacles: List<HasSpan>): List<Slice> =
        subtractSpans(slice, obstacles).map { subSlice(slice, it.start, it.end) }

    private fun intersectSlice(slice: Slice, span: HasSpan): Slice? =
        intersect(slice, span)?.let { subSlice(slice, it.start, it.end) }

    private fun initialLevels(segs: List<Seg>, strict: Boolean, cap: Int): Pair<List<List<Seg>>, List<Seg>> {
        val levels = ArrayList<MutableList<Seg>>()
        val excluded = ArrayList<Seg>()
        for (seg in segs) {
            val lvl = findInitialLevel(levels, seg, strict)
            if (lvl >= cap) {
                excluded += seg
            } else {
                while (levels.size <= lvl) levels.add(ArrayList())
                insertSorted(levels[lvl], seg.let { it })
            }
        }
        return levels to excluded
    }

    private fun findInitialLevel(levels: List<List<Seg>>, seg: Seg, strict: Boolean): Int {
        var r = 0
        if (strict) {
            for (i in levels.indices) if (queryOverlapping(levels[i].map { Span(it.start, it.end) }, Span(seg.start, seg.end)).isNotEmpty()) r = i + 1
        } else {
            while (r < levels.size && queryOverlapping(levels[r].map { Span(it.start, it.end) }, Span(seg.start, seg.end)).isNotEmpty()) r++
        }
        return r
    }

    private fun insertSorted(list: MutableList<Seg>, seg: Seg) {
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].start < seg.start) lo = mid + 1 else hi = mid
        }
        list.add(lo, seg)
    }

    private fun placeVertically(
        levels: List<List<Slice>>,
        segHeight: (Slice) -> Double,
        maxHeight: Double,
    ): Placement {
        val placed = ArrayList<MutableList<Slice>>()
        val coords = HashMap<SliceKey, Double>()
        val excluded = ArrayList<Slice>()
        for (lvl in levels) {
            for (slice in lvl) {
                var bottom = 0.0
                var targetLvl = 0
                for (o in placed.indices) {
                    for (hit in queryOverlapping(placed[o], slice)) {
                        val top = coords[hit.key] ?: continue
                        bottom = max(bottom, top + segHeight(hit))
                        targetLvl = o + 1
                    }
                }
                if (bottom + segHeight(slice) <= maxHeight + EPS) {
                    while (placed.size <= targetLvl) placed.add(ArrayList())
                    insertSorted(placed[targetLvl], slice)
                    coords[slice.key] = bottom
                } else {
                    excluded += slice
                }
            }
        }
        return Placement(placed, coords, excluded)
    }

    private fun recomputeCoords(levels: List<List<Slice>>, segHeight: (Slice) -> Double, coords: MutableMap<SliceKey, Double>) {
        val filtered = levels.map { lvl -> lvl.filter { it.key in coords } }
        val next = placeVertically(filtered, segHeight, Double.POSITIVE_INFINITY).coords
        for ((k, v) in next) coords[k] = v
    }

    private fun evictOverflows(
        levels: List<List<Slice>>,
        initialHidden: List<Slice>,
        coords: MutableMap<SliceKey, Double>,
        segHeight: (Slice) -> Double,
        maxHeight: Double,
        limitBeforeLink: Double,
    ): List<Slice> {
        val groups = ArrayList<HiddenGroup>()
        val evicted = ArrayList<Slice>()
        val queue = ArrayList<Slice>()
        var head = 0
        for (s in initialHidden) mergeHidden(groups, s)

        fun exceeds(slice: Slice, bottom: Double): Boolean =
            bottom > maxHeight + EPS || (bottom > limitBeforeLink + EPS && queryOverlapping(groups, slice).isNotEmpty())

        fun enqueue(span: HasSpan?) {
            for (lvl in levels) {
                val hits = if (span != null) queryOverlapping(lvl, span) else lvl
                for (s in hits) {
                    val top = coords[s.key] ?: continue
                    if (exceeds(s, top + segHeight(s))) queue += s
                }
            }
        }

        enqueue(null)
        while (head < queue.size) {
            val s = queue[head++]
            val top = coords[s.key] ?: continue
            if (!exceeds(s, top + segHeight(s))) continue
            coords.remove(s.key)
            evicted += s
            val uncovered = mergeHidden(groups, s)
            recomputeCoords(levels, segHeight, coords)
            for (u in uncovered) enqueue(u)
        }
        return evicted
    }

    private fun repack(
        levels: MutableList<MutableList<Slice>>,
        excluded: List<Slice>,
        strict: Boolean,
        slicing: Boolean,
        moreLinkLevelFn: ((Span, List<List<Slice>>) -> Int)?,
    ): Pair<MutableList<MutableList<Slice>>, MutableList<Slice>> {
        val hidden = ArrayList<Slice>()
        val groups = ArrayList<HiddenGroup>()
        val reservations = ArrayList<Reservation>()
        val stack = ArrayList<Work>()

        fun pushFire(slices: List<Slice>) {
            for (i in slices.lastIndex downTo 0) stack += Work.Fire(slices[i])
        }

        fun hide(slice: Slice) {
            hidden += slice
            val uncovered = mergeHidden(groups, slice)
            if (moreLinkLevelFn != null) {
                for (i in uncovered.lastIndex downTo 0) stack += Work.MoreLink(uncovered[i])
            }
        }

        fun bounds(slice: Slice): Pair<Int, Int> {
            var minLvl = 0
            var maxExcl = levels.size
            for (res in queryOverlapping(reservations, slice)) maxExcl = min(maxExcl, res.levelIndex)
            if (strict) {
                for (lvl in levels.indices) {
                    for (other in queryOverlapping(levels[lvl], slice)) {
                        if (other.sourceSeg.orderIndex < slice.sourceSeg.orderIndex) minLvl = max(minLvl, lvl + 1)
                        else if (other.sourceSeg.orderIndex > slice.sourceSeg.orderIndex) maxExcl = min(maxExcl, lvl)
                    }
                }
            }
            return minLvl to maxExcl
        }

        fun findWholeLevel(slice: Slice): Int? {
            val (minLvl, maxExcl) = bounds(slice)
            for (lvl in minLvl until maxExcl) {
                if (queryOverlapping(levels[lvl], slice).isEmpty()) return lvl
            }
            return null
        }

        fun allowedAt(slice: Slice, lvl: Int): Boolean {
            val (minLvl, maxExcl) = bounds(slice)
            return lvl in minLvl until maxExcl
        }

        fun bestSplit(slice: Slice): SplitChoice? {
            var best: SplitChoice? = null
            val fullLen = (slice.end - slice.start).toDouble()
            for (lvl in levels.indices) {
                val obstacles = queryOverlapping(levels[lvl], slice).mapTo(ArrayList()) { Span(it.start, it.end) }
                for (res in reservations) if (lvl >= res.levelIndex) mergeSpanInto(obstacles, res)
                val candidates = subtractSlice(slice, obstacles)
                    .filter { allowedAt(it, lvl) }
                    .sortedWith(compareByDescending<Slice> { it.end - it.start }.thenBy { it.start })
                var covered = 0
                val limit = min(MAX_SLICES_PER_EVENT, candidates.size)
                for (count in 1..limit) {
                    covered += candidates[count - 1].end - candidates[count - 1].start
                    if (covered >= fullLen - EPS) break
                    val choice = SplitChoice(lvl, candidates.subList(0, count), covered / fullLen - SLICE_PENALTY * (count - 1))
                    if (betterSplit(choice, best)) best = choice
                }
            }
            return best?.copy(slices = best.slices.sortedWith(SLICE_ORDER))
        }

        fun place(slice: Slice) {
            val whole = findWholeLevel(slice)
            if (whole != null) {
                insertSorted(levels[whole], slice)
                return
            }
            if (!slicing) {
                hide(slice)
                return
            }
            val split = bestSplit(slice)
            if (split != null) {
                for (part in split.slices) insertSorted(levels[split.levelIndex], part)
                for (rem in subtractSlice(slice, split.slices)) hide(rem)
            } else {
                hide(slice)
            }
        }

        fun reserveMoreLink(span: Span) {
            if (levels.isEmpty() || moreLinkLevelFn == null) return
            val resLvl = moreLinkLevelFn(span, levels)
            insertSorted(reservations, Reservation(span.start, span.end, resLvl))
            for (lvl in resLvl until levels.size) {
                val row = levels[lvl]
                for (hit in queryOverlapping(row, span)) {
                    row.remove(hit)
                    if (slicing) {
                        intersectSlice(hit, span)?.let(::hide)
                        pushFire(subtractSlice(hit, listOf(span)))
                    } else {
                        hide(hit)
                    }
                }
            }
        }

        pushFire(excluded)
        while (stack.isNotEmpty()) {
            when (val w = stack.removeAt(stack.lastIndex)) {
                is Work.Fire -> place(w.slice)
                is Work.MoreLink -> reserveMoreLink(w.span)
            }
        }
        return levels to hidden
    }

    private fun betterSplit(a: SplitChoice, b: SplitChoice?): Boolean {
        if (b == null) return true
        if (a.score > b.score) return true
        if (a.score < b.score) return false
        return if (a.slices.size != b.slices.size) a.slices.size < b.slices.size else a.levelIndex < b.levelIndex
    }

    private fun mergeHidden(groups: MutableList<HiddenGroup>, slice: Slice): List<Span> {
        val uncovered = subtractSpans(slice, groups)
        val next = ArrayList<HiddenGroup>(groups.size + 1)
        val slices = ArrayList<Slice>().apply { add(slice) }
        var start = slice.start
        var end = slice.end
        for (g in groups) {
            if (intersect(g, slice) != null) {
                slices.addAll(g.hiddenSlices)
                start = min(start, g.start)
                end = max(end, g.end)
            } else {
                next += g
            }
        }
        slices.sortWith(SLICE_ORDER)
        insertSorted(next, HiddenGroup(start, end, slices))
        groups.clear()
        groups.addAll(next)
        return uncovered
    }

    private val SLICE_ORDER = Comparator<Slice> { a, b ->
        val c1 = a.sourceSeg.orderIndex.compareTo(b.sourceSeg.orderIndex)
        if (c1 != 0) return@Comparator c1
        val c2 = a.start.compareTo(b.start)
        if (c2 != 0) return@Comparator c2
        b.end.compareTo(a.end)
    }
}
