/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import org.json.JSONObject

/**
 * Where a layout-card grid puts its cards: their `view_layout` as `_placeCards` sets it on each (layout-card 2.4.7
 * src/layouts/grid.ts: every `grid…` key and `place-self`, key by key, so a later one goes over an earlier one), and CSS Grid
 * Level 1's placement of them (§8.3 lines, §8.5 the sparse row by row one). The site's checker and the audit script have the
 * same in their own language, and Chromium's answers check all three (tools/vitro-parity/grid-oracle.mjs).
 */
internal object GridPlaces {
    /** Gecko and Chromium keep a grid's lines within this many of the first and the last (§5.4). */
    const val MAX_LINE = 10_000
    const val LAST_LINE_INDEX = MAX_LINE - 1

    /** A `<grid-line>` Vitro reads. */
    sealed interface Line {
        data object Auto : Line
        data class At(val n: Int) : Line
        data class Span(val n: Int) : Line
        data class Area(val name: String) : Line
    }

    /** Where a card sits in a place larger or smaller than itself. */
    enum class Self { STRETCH, START, CENTER, END }

    /** A card's lines and `place-self`. */
    data class Place(
        val rowStart: Line = Line.Auto,
        val rowEnd: Line = Line.Auto,
        val columnStart: Line = Line.Auto,
        val columnEnd: Line = Line.Auto,
        val align: Self = Self.STRETCH,
        val justify: Self = Self.STRETCH,
    )

    /** The cells from ([r0], [c0]) up to ([r1], [c1]). */
    data class Cells(val r0: Int, val c0: Int, val r1: Int, val c1: Int)

    /** Every card's [cells], from the grid's first track: [rowShift] rows and [columnShift] columns come before the template. */
    data class Placed(val rows: Int, val columns: Int, val cells: List<Cells>, val rowShift: Int = 0, val columnShift: Int = 0)

    private val INTEGER = Regex("""[+-]?0*[1-9][0-9]*""")
    private val SPAN = Regex("""span\s+0*([1-9][0-9]*)""", RegexOption.IGNORE_CASE)

    /** A signed integer of the grid grammar, possibly too large for an Int. */
    private fun number(text: String): Int =
        text.toIntOrNull()?.coerceIn(-MAX_LINE, MAX_LINE) ?: if (text.startsWith('-')) -MAX_LINE else MAX_LINE

    private fun line(text: String): Line {
        val t = text.trim()
        return when {
            t.isEmpty() || t.equals("auto", ignoreCase = true) -> Line.Auto
            INTEGER.matches(t) -> Line.At(number(t))
            else -> SPAN.matchEntire(t)?.let { Line.Span(number(it.groupValues[1])) } ?: Line.Area(t)
        }
    }

    private fun self(word: String): Self = when (word) {
        "center" -> Self.CENTER
        "start", "flex-start", "self-start" -> Self.START
        "end", "flex-end", "self-end" -> Self.END
        else -> Self.STRETCH
    }

    /** The place a card's `view_layout` asks for; every value is one native-options.json's `layoutCardCells` passes. */
    fun of(viewLayout: JSONObject?): Place {
        var p = Place()
        for (key in viewLayout?.keys() ?: return p) {
            // `setProperty(key, null)` takes the property away.
            val text = viewLayout.opt(key).takeUnless { it == null || it == JSONObject.NULL }?.toString()
            if (key == "place-self") {
                val words = text.orEmpty().trim().lowercase(Locale.ROOT).split(Regex("\\s+"))
                p = p.copy(align = self(words.first()), justify = self(words.last()))
                continue
            }
            if (!key.startsWith("grid-")) continue
            val parts = text.orEmpty().split('/').map(::line)
            val first = parts[0]
            // One that's left out is the area of the one it goes with, or auto.
            val same = first as? Line.Area ?: Line.Auto
            p = when (key) {
                "grid-area" -> {
                    val column = parts.getOrNull(1) ?: same
                    Place(first, parts.getOrNull(2) ?: same, column, parts.getOrNull(3) ?: column as? Line.Area ?: Line.Auto, p.align, p.justify)
                }
                "grid-row" -> p.copy(rowStart = first, rowEnd = parts.getOrNull(1) ?: same)
                "grid-column" -> p.copy(columnStart = first, columnEnd = parts.getOrNull(1) ?: same)
                "grid-row-start" -> p.copy(rowStart = first)
                "grid-row-end" -> p.copy(rowEnd = first)
                "grid-column-start" -> p.copy(columnStart = first)
                "grid-column-end" -> p.copy(columnEnd = first)
                else -> p
            }
        }
        return p
    }

    /** The first track (null: any) and the number of tracks of a place in one direction. */
    data class Extent(val first: Int?, val span: Int)

    private fun extent(start: Line, end: Line, tracks: Int, areas: Map<String, IntRange>): Extent {
        fun span(l: Line) = (l as? Line.Span)?.n ?: 1
        // A name no area has is taken to be that of every line past the template, so it's the first of those.
        fun index(l: Line, atEnd: Boolean): Int? = when (l) {
            is Line.At -> if (l.n > 0) l.n - 1 else tracks + 1 + l.n
            is Line.Area -> areas[l.name]?.let { if (atEnd) it.last + 1 else it.first } ?: (tracks + 1)
            else -> null
        }
        val from = index(start, atEnd = false)
        val to = index(end, atEnd = true)
        if (from == null) {
            if (to != null) return Extent(to.coerceAtMost(LAST_LINE_INDEX) - span(start), span(start))
            // Two spans: the end's doesn't count.
            return Extent(null, span(if (start is Line.Span) start else end))
        }
        val a = from.coerceAtMost(LAST_LINE_INDEX)
        val b = (to ?: (a + span(end))).coerceAtMost(LAST_LINE_INDEX)
        if (a == b) return Extent(if (a == LAST_LINE_INDEX) a - 1 else a, 1)
        return Extent(minOf(a, b), abs(b - a))
    }

    /** The columns [place] asks for in a grid of [columns], without the areas. */
    fun columnsOf(place: Place, columns: Int): Extent = extent(place.columnStart, place.columnEnd, columns, emptyMap())

    /** Places [items] in a grid whose template has [columns] and [rows] tracks and [areas], or more of either for the areas. */
    fun place(areas: List<List<String>>?, columns: Int, rows: Int, items: List<Place>): Placed {
        val tracks = max(columns, areas?.firstOrNull()?.size ?: 0)
        val lines = max(rows, areas?.size ?: 0)
        val areaRows = HashMap<String, IntRange>()
        val areaColumns = HashMap<String, IntRange>()
        areas?.forEachIndexed { r, row ->
            row.forEachIndexed { c, name ->
                if (name == ".") return@forEachIndexed
                areaRows[name] = areaRows[name]?.let { minOf(it.first, r)..maxOf(it.last, r) } ?: r..r
                areaColumns[name] = areaColumns[name]?.let { minOf(it.first, c)..maxOf(it.last, c) } ?: c..c
            }
        }
        val asked = items.map { extent(it.rowStart, it.rowEnd, lines, areaRows) to extent(it.columnStart, it.columnEnd, tracks, areaColumns) }
        val rowShift = -minOf(0, asked.minOfOrNull { it.first.first ?: 0 } ?: 0)
        val columnShift = -minOf(0, asked.minOfOrNull { it.second.first ?: 0 } ?: 0)
        val cells = arrayOfNulls<Cells>(items.size)
        // Even a clamped grid can have millions of empty cells: only the cards placed so far can be in the way.
        val placed = ArrayList<Cells>(items.size)
        fun over(row: Int, rowSpan: Int, column: Int, columnSpan: Int) =
            placed.firstOrNull { row < it.r1 && row + rowSpan > it.r0 && column < it.c1 && column + columnSpan > it.c0 }
        fun put(i: Int, row: Int, column: Int) {
            val r = row.coerceAtMost(rowShift + LAST_LINE_INDEX - 1)
            val c = Cells(r, column, r + asked[i].first.span, column + asked[i].second.span)
            cells[i] = c
            placed += c
        }
        for ((i, a) in asked.withIndex()) put(i, (a.first.first ?: continue) + rowShift, (a.second.first ?: continue) + columnShift)
        // Step 1: the cards with a row of their own, each after the last one of that row.
        val after = HashMap<Int, Int>()
        for ((i, a) in asked.withIndex()) {
            if (a.second.first != null) continue
            val row = (a.first.first ?: continue) + rowShift
            var column = after[row] ?: 0
            while (true) column = over(row, a.first.span, column, a.second.span)?.c1 ?: break
            put(i, row, column)
            after[row] = column + a.second.span
        }
        // Step 3: as many columns as the cards that have one ask for, and the widest of the others.
        val width = maxOf(
            1, tracks + columnShift, placed.maxOfOrNull { it.c1 } ?: 0,
            asked.maxOfOrNull { (it.second.first?.plus(columnShift) ?: 0) + it.second.span } ?: 0,
        )
        // Step 4: the rest, row by row, never back.
        var row = 0
        var column = 0
        for ((i, a) in asked.withIndex()) {
            if (cells[i] != null) continue
            val (span, wide) = a.first.span to a.second.span
            val own = a.second.first?.plus(columnShift)
            if (own != null) {
                if (own < column) row++
                column = own
                while (true) row = over(row, span, column, wide)?.r1 ?: break
            } else {
                while (true) {
                    if (column + wide > width) {
                        row++
                        column = 0
                    }
                    column = over(row, span, column, wide)?.c1 ?: break
                }
            }
            put(i, row, column)
            column += wide
        }
        return Placed(
            rows = maxOf(1, lines + rowShift, placed.maxOfOrNull { it.r1 } ?: 0),
            columns = width,
            cells = cells.map { it!! },
            rowShift = rowShift,
            columnShift = columnShift,
        )
    }
}
