/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import dev.glassworks.engine.vitro.cards.isBidiControl
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * The texts inside a card's charts (#3528): axis numbers and dates, names in a pie, "No data". No DOM node and no view holds
 * them, so the text gates never saw them, and the picture's are too coarse for a small number that's wrong. The web dump
 * lists ECharts' own display list (`charts[].texts`, lib/devicepage.mjs) and Vitro's its chart's scene (`ChartView.labels`),
 * each with where the text hangs from, on the screen or below its end.
 *
 * A list says where a text should be, not that it shows: one clipped at the chart's edge or under something else passes.
 * A chart HA's page holds changes back for while it's off the screen is read once scrolled to (`ChartsInView`); one it still
 * holds back then (`waiting`) isn't judged, as it stands as nobody will see it, and the run counts them ([LEFT_OUT]).
 */
internal object ChartTexts {
    /** How a card's note begins that says how many of its charts weren't judged. */
    const val LEFT_OUT = "charts whose texts weren't judged:"

    /** How many charts [notes] say weren't judged. */
    fun leftOut(notes: List<String>): Int = notes.filter { it.startsWith(LEFT_OUT) }.sumOf { it.removePrefix(LEFT_OUT).trim().substringBefore(':').toInt() }

    /**
     * The smallest text that's compared, CSS px. A flow chart 150 px wide shrinks its names to .2 px, a letter a line: they
     * draw nothing, and their letters are nearer to each other than the two sides' charts are. One only one side shrinks is
     * still missing there.
     */
    const val MIN_SIZE_CSS = 1.0

    /** A text on the screen, device px: the edge it hangs from ([x]) and its line's middle. */
    class Item(val text: String, val x: Double, val cy: Double, val left: Double, val width: Double)

    /**
     * What's wrong with the chart texts of the card at [webSlot] and [vitroSlot] (x, y, w, h px): each text only one side
     * has, and each drawn more than [ParityGates.MAX_TEXT_ROWS_CSS] off its place from the slot's corner, up or down, or
     * sideways at the edge it hangs from. Empty where neither side has a chart, or both dumps are from before the lists; a page's
     * render from before them (a cached one) fails, as nothing of its charts could be judged.
     */
    fun problems(web: JSONObject, vitro: JSONObject, webSlot: IntArray, vitroSlot: IntArray, density: Float, notes: MutableList<String>? = null): List<String> {
        if (!lists(web) && !lists(vitro)) return emptyList()
        val dpr = web.optDouble("dpr", density.toDouble())
        val pageCharts = charts(web, webSlot, dpr, web.optDouble("viewX", 0.0), web.optDouble("viewY", 0.0), density)
        val (waiting, shown) = pageCharts.partition { it.waiting }
        if (waiting.isNotEmpty()) notes?.add("$LEFT_OUT ${waiting.size}: HA's page still held changes back, off the screen")
        val page = items(shown) ?: return listOf("the chart's texts on the web couldn't be read")
        val left = items(charts(vitro, vitroSlot, 1.0, 0.0, 0.0, density).filterNot { v -> waiting.any { it.holds(v) } }).orEmpty().toMutableList()
        val limit = ParityGates.MAX_TEXT_ROWS_CSS * density
        val out = ArrayList<String>()
        // The nearest pairs first: a chart repeats its labels ("0", "00:00"), and a missing one mustn't shift the others' partners.
        val pairs = page.flatMap { p -> left.filter { it.text == p.text }.map { v -> p to v } }.sortedBy { (p, v) -> abs(shift(p, v)) + abs(v.cy - p.cy) }
        val paired = HashSet<Item>()
        for ((p, v) in pairs) {
            if (p in paired || v !in left) continue
            paired += p
            left -= v
            val dx = shift(p, v); val dy = v.cy - p.cy
            val off = listOfNotNull(
                "${amount(dy)} device px ${if (dy > 0) "down" else "up"}".takeIf { abs(dy) > limit },
                "${amount(dx)} device px ${if (dx > 0) "to the right" else "to the left"}".takeIf { abs(dx) > limit },
            )
            if (off.isNotEmpty()) out += "drawn off its place: “${p.text}” in the chart, ${off.joinToString(" and ")}"
        }
        page.filter { it !in paired }.forEach { out += "not in Vitro's chart: “${it.text}”" }
        left.forEach { out += "extra in Vitro's chart: “${it.text}”" }
        return out
    }

    private fun lists(dump: JSONObject): Boolean = dump.optJSONArray("charts")?.let { a -> (0 until a.length()).any { a.getJSONObject(it).has("texts") } } == true

    /** How far [v] is right of [p], at the edge the page's text hangs from: the engines measure a text's width a little differently. */
    private fun shift(p: Item, v: Item): Double = when {
        p.x == p.left -> v.left - p.left
        p.x == p.left + p.width -> v.left + v.width - p.x
        else -> v.left + v.width / 2 - p.x
    }

    private fun amount(d: Double): String = (abs(d) * 10).roundToInt().let { if (it % 10 == 0) "${it / 10}" else "${it / 10}.${it % 10}" }

    private val SIZE = Regex("""([\d.]+)px""")

    /** A chart's box and texts, device px from its slot's corner. [texts] is null where they couldn't be read. */
    private class Chart(val x: Double, val y: Double, val w: Double, val h: Double, val waiting: Boolean, val texts: List<Item>?) {
        fun holds(o: Chart) = o.x + o.w / 2 in x..x + w && o.y + o.h / 2 in y..y + h
    }

    /** The charts of [dump] whose middle is in [slot]. */
    private fun charts(dump: JSONObject, slot: IntArray, scale: Double, dx: Double, dy: Double, density: Float): List<Chart> {
        val all = dump.getJSONArray("charts")
        return (0 until all.length()).map { all.getJSONObject(it) }.map { c ->
            val texts = c.optJSONArray("texts")
            Chart(c.getDouble("x") * scale + dx - slot[0], c.getDouble("y") * scale + dy - slot[1], c.getDouble("w") * scale, c.getDouble("h") * scale,
                c.optBoolean("waiting"), texts?.let { a -> (0 until a.length()).mapNotNull { item(a.getJSONObject(it), slot, scale, dx, dy, density) } })
        }.filter { it.x + it.w / 2 in 0.0..slot[2].toDouble() && it.y + it.h / 2 in 0.0..slot[3].toDouble() }
    }

    private fun item(t: JSONObject, slot: IntArray, scale: Double, dx: Double, dy: Double, density: Float): Item? {
        val text = t.getString("text").filterNot { it.isBidiControl() }.replace(Regex("[\\s\\u00A0]+"), " ").trim()
        // The web's is its canvas font, CSS px; Vitro's a size on the screen.
        val size = if (t.has("size")) t.getDouble("size") / density else SIZE.find(t.optString("font"))?.groupValues?.get(1)?.toDouble()
        if (text.isEmpty() || (size != null && size < MIN_SIZE_CSS)) return null
        val left = t.getDouble("x") * scale + dx - slot[0]
        val width = t.getDouble("w") * scale
        val x = when (t.optString("align")) { "right" -> left + width; "center" -> left + width / 2; else -> left }
        return Item(text, x, t.getDouble("cy") * scale + dy - slot[1], left, width)
    }

    /** The texts of [charts], each once: a chart can have several canvases, each listed with all of its texts. Null where one's couldn't be read. */
    private fun items(charts: List<Chart>): List<Item>? =
        if (charts.any { it.texts == null }) null
        else charts.flatMap { it.texts!! }.distinctBy { listOf(it.text, (it.x * 4).roundToInt(), (it.cy * 4).roundToInt()) }
}
