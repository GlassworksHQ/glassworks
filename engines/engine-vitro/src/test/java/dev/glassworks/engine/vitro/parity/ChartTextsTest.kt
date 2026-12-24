/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import dev.glassworks.engine.vitro.device.ChartsInView
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The texts inside a chart are compared like any other: words and place ([ChartTexts], #3528). Its three real misses go red. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChartTextsTest {
    private class T(val text: String, val x: Double, val cy: Double, val w: Double, val align: String)

    /** A gas chart's axis, its months and its names: the numbers hang from their right, the months from their middle. */
    private fun axis(max: String = "1.2") = listOf(T(max, 40.0, 10.0, 18.0, "right"), T("0.6", 40.0, 60.0, 18.0, "right"), T("0", 40.0, 110.0, 7.0, "right"))
    private fun months(vararg names: String) = names.mapIndexed { i, n -> T(n, 80.0 + 60 * i, 130.0, 20.0, "center") }

    /** The dump of a card at ([x], [y]) CSS px whose chart holds [texts], each at its anchor in the chart. */
    private fun dump(web: Boolean, texts: List<T>?, x: Double = 30.0, y: Double = 20.0, canvases: Int = 1, wider: Double = 0.0): JSONObject {
        val k = if (web) 1.0 else 1.5
        val list = texts?.let { all ->
            JSONArray(all.map { t ->
                val w = t.w + wider
                val left = when (t.align) { "right" -> t.x - w; "center" -> t.x - w / 2; else -> t.x }
                JSONObject().put("text", t.text).put("x", (x + left) * k).put("w", w * k).put("cy", (y + t.cy) * k).apply { if (web) put("align", t.align) }
            })
        } ?: JSONObject.NULL
        val chart = JSONObject().put("x", x * k).put("y", y * k).put("w", 300 * k).put("h", 150 * k).put("texts", list)
        return JSONObject().put("charts", JSONArray(List(canvases) { chart })).apply { if (web) put("dpr", 1.5).put("viewX", 0).put("viewY", 0) }
    }

    private val slot = intArrayOf(45, 30, 450, 225)

    private fun problems(page: List<T>, vitro: List<T>) = ChartTexts.problems(dump(true, page, canvases = 2), dump(false, vitro, wider = 1.0), slot, slot, 1.5f)

    @Test
    fun theSameTextsInTheSamePlacePass() {
        val all = axis() + months("Jan", "Feb", "Mar")
        assertEquals("a width a px apart doesn't count, nor a second canvas", emptyList<String>(), problems(all, all))
    }

    @Test
    fun aWrongAxisMaximumFails() =
        assertEquals(listOf("not in Vitro's chart: “1.2”", "extra in Vitro's chart: “1.4”"), problems(axis(), axis("1.4")))

    @Test
    fun aWrongMonthFails() {
        assertEquals(listOf("not in Vitro's chart: “Mar”", "extra in Vitro's chart: “Apr”"), problems(months("Jan", "Feb", "Mar"), months("Jan", "Feb", "Apr")))
        // The right words, two of them in each other's place.
        assertEquals(2, problems(months("Jan", "Feb", "Mar"), months("Jan", "Mar", "Feb")).count { "drawn off its place" in it && "90 device px" in it })
    }

    @Test
    fun aNoDataTextInTheWrongPlaceFails() {
        fun lines(first: Double, gap: Double) = listOf(T("No statistics found", 150.0, first, 110.0, "center"), T("They take a while", 150.0, first + gap, 95.0, "center"))
        assertEquals(
            listOf("drawn off its place: “They take a while” in the chart, 6 device px up", "drawn off its place: “No statistics found” in the chart, 9 device px down"),
            problems(lines(60.0, 24.0), lines(66.0, 14.0)),
        )
    }

    /** One CSS px, as [ParityGates.placeProblems] allows other texts: exactly that passes. */
    @Test
    fun theLimitIsTheOtherTextsAndBothWays() {
        fun moved(dx: Double, dy: Double) = problems(axis(), axis().map { T(it.text, it.x + dx, it.cy + dy, it.w, it.align) })
        assertEquals(emptyList<String>(), moved(1.0, -1.0))
        assertEquals("drawn off its place: “0” in the chart, 2.3 device px down and 7.5 device px to the left", moved(-5.0, 1.5).first { "“0”" in it })
        assertEquals(3, moved(-5.0, 1.5).size)
    }

    @Test
    fun aRepeatedLabelsNeighbourKeepsItsPartner() {
        val hours = listOf(T("00:00", 40.0, 130.0, 30.0, "center"), T("00:00", 140.0, 130.0, 30.0, "center"), T("00:00", 240.0, 130.0, 30.0, "center"))
        assertEquals(listOf("not in Vitro's chart: “00:00”"), problems(hours, hours.drop(1)))
    }

    /** A flow chart 150 px wide (the measuring run, `rtl-he-energy-sankey`): its names are .2 px letters, stacked. */
    @Test
    fun aTextTooSmallToDrawIsLeftOutOnBothSidesOnly() {
        fun sized(web: Boolean, texts: List<T>, size: Double) = dump(web, texts).also { d ->
            val all = d.getJSONArray("charts").getJSONObject(0).getJSONArray("texts")
            for (i in 0 until all.length()) all.getJSONObject(i).run { if (web) put("font", "normal normal ${size}px Roboto") else put("size", size * 1.5) }
        }
        val letters = listOf(T("a", 40.0, 41.3, .1, "left"), T("a", 40.0, 41.7, .1, "left"))
        val lower = letters.map { T(it.text, it.x, it.cy + 1.4, it.w, it.align) }
        assertEquals(emptyList<String>(), ChartTexts.problems(sized(true, letters, .2), sized(false, lower, .2), slot, slot, 1.5f))
        assertEquals(2, ChartTexts.problems(sized(true, letters, 12.0), sized(false, lower, .2), slot, slot, 1.5f).size)
        assertEquals("at a size one can read, they are judged", 1, ChartTexts.problems(sized(true, letters, 12.0), sized(false, lower, 12.0), slot, slot, 1.5f).size)
    }

    private fun sized(web: Boolean, texts: List<T>, size: Double) = dump(web, texts).also { d ->
        val all = d.getJSONArray("charts").getJSONObject(0).getJSONArray("texts")
        for (i in 0 until all.length()) all.getJSONObject(i).run { if (web) put("font", "normal normal ${size}px Roboto") else put("size", size * 1.5) }
    }

    /** What the battery's "2.4 kWh" was in `w150/energy-sankey-vertical-light` (run 51479952167): one more letter on one side's line. */
    private fun label(first: String, second: String, dx: Double = 0.0, dy: Double = 0.0) = listOf(
        T("Battery", 96.7, 78.0, 13.25, "center"), T(first, 96.7 + dx, 82.2 + dy, 12.65, "center"), T(second, 96.7 + dx, 86.4 + dy, 2.3, "center"),
    )

    private fun broken(vitro: List<T>, size: Double = 4.186, page: List<T> = label("\u200E2.4\u00A0kW", "h"), notes: MutableList<String> = ArrayList()) =
        ChartTexts.problems(sized(true, page, size), sized(false, vitro, size * 1.0057), slot, slot, 1.5f, notes)

    @Test
    fun aLabelTooSmallToReadMayBreakALetterApartAndIsCounted() {
        val notes = ArrayList<String>()
        assertEquals(emptyList<String>(), broken(label("\u200E2.4\u00A0k", "Wh"), notes = notes))
        assertEquals(listOf("${ChartTexts.REBROKEN} 1: “2.4 kW|h” on the web, “2.4 k|Wh” in Vitro"), notes)
        assertEquals(1, ChartTexts.rebroken(notes))
        assertEquals("not a chart left out", 0, ChartTexts.leftOut(notes))
        assertEquals("the other way round", emptyList<String>(), broken(label("2.4 kW", "h"), page = label("2.4 k", "Wh")))
        val same = ArrayList<String>()
        broken(label("2.4 kW", "h"), notes = same)
        assertEquals("nothing to note", emptyList<String>(), same)
    }

    @Test
    fun aLabelBrokenElsewhereFailsWhenItCanBeReadOrMoreIsWrong() {
        assertEquals("from 6 px on", 4, broken(label("2.4 k", "Wh"), size = 6.0).size)
        assertEquals("two letters apart", 4, broken(label("2.4 ", "kWh")).size)
        assertEquals("a lost letter", 2, broken(label("2.4 k", "h")).size)
        assertEquals("another letter", 4, broken(label("2.4 k", "Vh")).size)
        assertEquals("an extra letter", 4, broken(label("2.4 k", "Whh")).size)
        assertEquals("a lost space", 4, broken(label("2.4k", "Wh")).size)
        assertEquals("a line that isn't there", 3, broken(label("2.4 k", "Wh").dropLast(1)).size)
        assertEquals("off its place, down", 4, broken(label("2.4 k", "Wh", dy = 1.5)).size)
        assertEquals("off its place, sideways", 4, broken(label("2.4 k", "Wh", dx = 1.5)).size)
        // The page's "h", taken with "2.4 kW", isn't there a second time for two more lines of Vitro's.
        val twice = label("2.4 k", "Wh") + T("hx", 96.7, 86.4, 4.0, "center") + T("yz", 96.7, 90.6, 4.0, "center")
        assertEquals("a line counts once", 3, broken(twice, page = label("2.4 kW", "h") + T("xyz", 96.7, 90.6, 6.0, "center")).size)
        assertEquals("the page's lines aren't one label", 4, broken(label("2.4 k", "Wh"), page = label("2.4 kW", "h").let { it.dropLast(1) + T("h", 60.0, 86.4, 2.3, "center") }).size)
    }

    @Test
    fun anotherCardsChartAndADumpWithoutListsAreLeftOut() {
        val elsewhere = intArrayOf(600, 30, 450, 225)
        assertEquals(emptyList<String>(), ChartTexts.problems(dump(true, axis()), dump(false, axis("9")), elsewhere, elsewhere, 1.5f))
        assertEquals(emptyList<String>(), ChartTexts.problems(JSONObject().put("charts", JSONArray()), JSONObject().put("charts", JSONArray()), slot, slot, 1.5f))
        val old = dump(true, axis()).also { it.getJSONArray("charts").getJSONObject(0).remove("texts") }
        assertEquals("a render from before the lists", listOf("the chart's texts on the web couldn't be read"), ChartTexts.problems(old, dump(false, axis()), slot, slot, 1.5f))
        assertEquals("a chart only Vitro draws", 3, ChartTexts.problems(JSONObject().put("charts", JSONArray()), dump(false, axis()), slot, slot, 1.5f).size)
        assertEquals("never silently", listOf("the chart's texts on the web couldn't be read"), ChartTexts.problems(dump(true, null), dump(false, axis()), slot, slot, 1.5f))
    }

    /** Below the screen HA's page holds a chart's changes back, so its layout there is one nobody sees. */
    @Test
    fun aChartHomeAssistantHoldsBackIsNotedAndNotJudged() {
        val page = dump(true, axis()).also { it.getJSONArray("charts").getJSONObject(0).put("waiting", true) }
        val notes = ArrayList<String>()
        assertEquals(emptyList<String>(), ChartTexts.problems(page, dump(false, axis("1.4")), slot, slot, 1.5f, notes))
        assertEquals(1, ChartTexts.leftOut(notes))
    }

    /** Once scrolled to, it's judged at the place it had in the picture; one the page didn't get to stays out. */
    @Test
    fun aChartReadOnceScrolledToIsJudged() {
        val held = dump(true, axis().map { T(it.text, it.x - 7.5, it.cy, it.w, it.align) }).also { it.getJSONArray("charts").getJSONObject(0).put("waiting", true) }
        assertTrue(ChartsInView.wanted(held))
        val fresh = dump(true, axis(), x = 0.0, y = 0.0).getJSONArray("charts").getJSONObject(0).getJSONArray("texts")
        val answer = dump(true, axis(), y = -400.0).put("chartsInView", JSONArray().put(JSONObject().put("at", 0).put("texts", fresh)))
        ChartsInView.merge(held, answer)
        assertTrue(!ChartsInView.wanted(held))
        assertEquals(emptyList<String>(), ChartTexts.problems(held, dump(false, axis()), slot, slot, 1.5f))
        assertEquals(2, ChartTexts.problems(held, dump(false, axis("1.4")), slot, slot, 1.5f).size)
        val missed = dump(true, axis()).also { it.getJSONArray("charts").getJSONObject(0).put("waiting", true) }
        ChartsInView.merge(missed, dump(true, axis()).put("chartsInView", JSONArray()))
        ChartsInView.merge(missed, null)
        assertTrue(ChartsInView.wanted(missed))
    }

    /** `ChartView.labels` measures and lists every text anew: for this reader alone, so a draw makes nothing for it. */
    @Test
    fun theAppNeverListsItsChartTexts() {
        val main = File(RepoFiles.root, "engines/engine-vitro/src/main/java")
        val callers = main.walk().filter { it.extension == "kt" }.flatMap { f -> f.readLines().filter { Regex("""(?<!fun )\blabels\(\)""").containsMatchIn(it) }.map { "${f.name}: ${it.trim()}" } }.toList()
        assertEquals(emptyList<String>(), callers)
        assertTrue(File(main, "dev/glassworks/engine/vitro/cards/HaChart.kt").readText().contains("internal fun labels(): List<Label>"))
    }
}
