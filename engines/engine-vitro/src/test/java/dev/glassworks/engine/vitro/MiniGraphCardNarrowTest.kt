/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniGraphLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.junit.Rule

/**
 * mini-graph-card on a card 150 px wide, as the device run draws every card (CI job on #1580 at 1b6ea30): its states
 * and extrema shrink as CSS flex items do (style.js:115-216, 364-389) instead of running into each other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measuring: the layout follows each text's width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphCardNarrowTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val now = 1_794_499_680_000L

    private fun card(json: String, states: Map<String, Pair<String, String>>, widthCss: Int = 150): MiniGraphCardView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        for ((id, s) in states) store.putLocal(EntityState(id, s.first, mapOf("friendly_name" to id, "unit_of_measurement" to s.second)))
        fun series(lo: Double, hi: Double) = (0..24).map { HistoryPoint((now - (24 - it) * 3_600_000L) / 1000.0, lo + (hi - lo) * (it % 5) / 4.0) }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { ids, _, done -> done(ids.associateWith { series(19.98, 22.72) }) }, subscribeTemplate = { _, _ -> {} },
            now = { now },
        )
        val card = MiniGraphCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
        ShadowLooper.idleMainLooper()
        val w = (widthCss * activity.resources.displayMetrics.density).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        return card
    }

    private fun text(v: View, s: String): TextView {
        if (v is TextView && v.text.toString() == s) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) runCatching { return text(v.getChildAt(i), s) }
        throw NoSuchElementException(s)
    }

    private fun natural(tv: TextView): Int = Math.ceil(tv.paint.measureText(tv.text.toString()).toDouble()).toInt()

    /** [tv]'s left and right in the card's coordinates. */
    private fun span(tv: TextView): IntRange {
        var x = tv.left
        var p = tv.parent
        while (p is View && p !is MiniGraphCardView) { x += p.left; p = p.parent }
        return x until x + tv.width
    }

    @Test
    fun oneStateKeepsItsValueWholeAndCutsTheUnit() {
        // corpus x-census-mini-graph-card-week-line-no-icon: HA shows "2,026.3" whole and what's left of "W".
        val card = card("""{"type": "custom:mini-graph-card", "name": "Load", "show": {"icon": false}, "entities": ["sensor.power"]}""",
            mapOf("sensor.power" to ("2026.3" to "W")))
        val value = text(card, "2,026.3")
        val unit = text(card, "W")
        assertTrue("the value is as wide as its text (${value.width} for ${natural(value)})", value.width >= natural(value))

        assertTrue("the unit gets what's left, under its own width (${unit.width} < ${natural(unit)})", unit.width < natural(unit))
    }

    @Test
    fun twoStatesShrinkInProportionWithoutOverlapping() {
        // corpus mini-graph-card-three-series: HA shows "2…" and "67", the units cut to nothing.
        val card = card("""{"type": "custom:mini-graph-card", "name": "House", "show": {"icon": false},
            "entities": [{"entity": "sensor.temp"}, {"entity": "sensor.hum", "show_state": true}]}""",
            mapOf("sensor.temp" to ("21.4" to "°C"), "sensor.hum" to ("67" to "%")))
        val primary = text(card, "21.4")
        val secondary = text(card, "67")
        assertTrue("the primary value's box is narrower than its text (${primary.width} < ${natural(primary)})", primary.width < natural(primary))
        assertTrue("the primary state (${span(primary)}) ends before the secondary (${span(secondary)}) starts",
            span(text(card, "°C")).last < span(secondary).first)
    }

    @Test
    fun theExtremaWrapInsteadOfRunningIntoEachOther() {
        // corpus mini-graph-card-extrema-average: HA shows "19.98" over "°C", and "4:50" over "PM".
        val card = card("""{"type": "custom:mini-graph-card", "show": {"extrema": true, "average": true}, "entities": ["sensor.temp"]}""",
            mapOf("sensor.temp" to ("21.4" to "°C")))
        val min = text(card, "Min")
        val avg = text(card, "Avg")
        val max = text(card, "Max")

        assertTrue("Min (${span(min)}) ends before Avg (${span(avg)}) starts", span(min).last < span(avg).first)
        assertTrue("Avg (${span(avg)}) ends before Max (${span(max)}) starts", span(avg).last < span(max).first)
        val minValue = card.findAllTexts().first { it.text.toString().startsWith("19.98") }
        assertEquals("19.98 °C wraps onto two lines", 2, minValue.lineCount)
        assertTrue("…inside its item's box", span(minValue).last < span(avg).first)
        // The times wrap too: the browser's toLocaleString writes a breakable space before AM/PM (the device run's
        // GeckoView wrapped "4:50 PM" onto two lines, CI on #1580 at 312aff481), never ICU's U+202F.
        val times = card.findAllTexts().filter { it.text.endsWith("AM") || it.text.endsWith("PM") }
        assertEquals("the min's and the max's times", 2, times.size)
        for (t in times) {
            assertTrue("${t.text} has a plain space", ' ' in t.text && ' ' !in t.text)
            assertEquals("${t.text} wraps onto two lines", 2, t.lineCount)
        }
    }

    @Test
    fun boxesThatTouchInCssShareAnEdgeInDevicePx() {
        // The browser snaps each box's edges to the px grid, so two flex items that touch in CSS touch on screen. A box
        // laid out at round(x) and sized round(w) instead ran a px into the next one when x and w had fractions that
        // rounded the same way (CI's fonts at 150 px: Avg's views 56..94 and Max's 94..132, #1580 at be0eaafc1). No
        // font is involved: this is the snapping rule itself, over fractional positions, widths and densities.
        assertEquals("x 54.6 + 38.6 ends at 93.2: the box is 38 px, not round(38.6) = 39", 38, MiniGraphLayout.snappedPx(54.6f, 38.6f, 1f))
        for (dp in floatArrayOf(1f, 1.5f, 2f, 2.625f)) {
            for (i in 0 until 40) {
                val x = 16f + i * 0.37f
                val w = 30f + i * 0.29f
                val left = Math.round(x * dp)
                val right = left + MiniGraphLayout.snappedPx(x, w, dp)
                assertEquals("at ${dp}x, a box from $x, $w wide, ends where the next one starts", Math.round((x + w) * dp), right)
            }
        }
    }

    @Test
    fun theExtremaRowsStandOneLineHeightApart() {
        // At 324 px nothing wraps, and the rows stand 1.6em (22.4 px) apart as HA's line boxes do: stacking each
        // view's rounded height drifted the third row ~1 device px down (CI on #1580 at 312aff481, w324).
        val card = card("""{"type": "custom:mini-graph-card", "show": {"extrema": true}, "entities": ["sensor.temp"]}""",
            mapOf("sensor.temp" to ("21.4" to "°C")), widthCss = 324)
        val layout = generateSequence(text(card, "Min").parent) { it.parent }.filterIsInstance<MiniGraphLayout>().first()
        val min = layout.cssBox(text(card, "Min"))!!
        val value = layout.cssBox(card.findAllTexts().first { it.text.startsWith("19.98") })!!
        val time = layout.cssBox(card.findAllTexts().first { it.text.endsWith("PM") || it.text.endsWith("AM") })!!
        assertEquals("the value's row is one 22.4 px line under the type's", 22.4f, value.top - min.top, 0.001f)
        assertEquals("the time's row is two 22.4 px lines under the type's", 44.8f, time.top - min.top, 0.001f)
    }

    /** GeckoView's card is 198.2 CSS px tall, 297 device px at 1.5x (corpus/mini-graph-card-bars-many.json): its rows and its graph are rounded once. */
    @Test
    @Config(qualifiers = "w1080dp-h720dp-hdpi")
    fun theRowsAndTheGraphAreRoundedTogether() {
        val card = card("""{"type": "custom:mini-graph-card", "entities": ["sensor.t"], "bar_spacing": 1, "height": 60, "show": {"graph": "bar", "extrema": true, "icon": false}}""",
            mapOf("sensor.t" to ("21.4" to "°C")))
        assertEquals(297, card.measuredHeight)
    }

    private fun View.findAllTexts(): List<TextView> {
        val out = ArrayList<TextView>()
        fun walk(v: View) {
            if (v is TextView) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(this)
        return out
    }
}
