/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroView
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

/**
 * A gauge as tall as GeckoView lays it out (#3467), at 1.5x: 197.367 CSS px at the gauge's full 250 px, 128.433 in a
 * 150 px cell (run 50898182920's boxes). What's under it keeps the fraction, a tile's step icons too (#3457).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp-port-hdpi")
class GaugeExactHeightTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.ink", "74", mapOf("friendly_name" to "Ink", "unit_of_measurement" to "%")))
        putLocal(EntityState("sensor.off", "unavailable", mapOf("friendly_name" to "Off")))
        putLocal(EntityState("number.level", "40", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1)))
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    /** A gauge at its own height in a cell [css] px wide, and its exact height, device px. */
    private fun exact(css: Float, options: String = "", prepare: (GaugeCardView) -> Unit = {}): Double {
        val dp = activity.resources.displayMetrics.density
        val card = GaugeCardView(testContext(activity, store, cardLayout = "grid"),
            LovelaceParser.parseCard(JSONObject("""{"type":"gauge","entity":"sensor.ink"$options}"""))).also(prepare)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(card, HaGridLayout.LayoutParams(1)) }
        repeat(2) {
            grid.measure(MeasureSpec.makeMeasureSpec(Math.round(css * dp), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        return ExactHeight.of(card, card.measuredHeight)
    }

    @Test fun aGaugeReportsGeckoViewsHeight() {
        assertEquals(296.05, exact(672f), 1e-3)
        assertEquals(296.05, exact(324f), 1e-3)
        // Under 250 px the gauge is 55% as tall as its own width: 124.667 px here.
        assertEquals(192.65, exact(150f), 1e-3)
        assertEquals("no name line", 254.05, exact(498f, ""","name":"""""), 1e-3)
        assertEquals("no name line", 150.65, exact(150f, ""","name":"""""), 1e-3)
        assertEquals(296.05, exact(498f, ""","needle":true"""), 1e-3)
    }

    @Test fun itsWarningIsAsTallAsHasErrorCard() {
        assertEquals(84.25, exact(498f, ""","entity":"sensor.off""""), 1e-3)
    }

    @Test fun oneSizedBySomethingElseReportsNone() {
        assertTrue("card_mod padding", exact(498f) { it.setPadding(0, 6, 0, 6) }.isNaN())
    }

    @Test fun aRowUnderA150PxGaugeStartsWhereGeckoViewPutsIt() {
        // HA: 192.65 px and the 36 px gap, 228.65 (row 6381 on batch b614's screen, where whole px gave 6380).
        val grid = HaGridLayout(activity, 1, 0, 36, false).apply {
            addView(GaugeCardView(testContext(activity, store, cardLayout = "grid"),
                LovelaceParser.parseCard(JSONObject("""{"type":"gauge","entity":"sensor.ink"}"""))), HaGridLayout.LayoutParams(1))
            addView(TileCardView(testContext(activity, store, cardLayout = "grid"), LovelaceParser.parseCard(JSONObject(NUMBER))),
                HaGridLayout.LayoutParams.slot(1, 120f, 1.5f, rowSpan = 2))
        }
        repeat(2) {
            grid.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        assertEquals(229, grid.getChildAt(1).top)
    }

    /** Where [cards], each in a section of its own over the next, put the last one's step icons, device px under its top. */
    private fun stepIcons(cards: List<String>): Pair<List<Int>, List<Float>> {
        val sections = cards.joinToString(",") { """{"type":"grid","cards":[$it]}""" }
        val vitro = VitroView(activity, store, 0xFF000000.toInt()).apply {
            useTestSession()
            holdFirstBuildForStatesMs = 0
        }
        activity.setContentView(vitro)
        vitro.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"sections","max_columns":1,"sections":[$sections]}]}""")), null)
        repeat(3) {
            ShadowLooper.idleMainLooper()
            vitro.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(2400, MeasureSpec.EXACTLY))
            vitro.layout(0, 0, 720, 2400)
        }
        val tile = vitro.all().filterIsInstance<TileCardView>().single()
        fun top(v: View, from: View) = generateSequence(v) { it.parent as View }.takeWhile { it !== from }.sumOf { (it.top + it.translationY).toDouble() }.toFloat()
        val gauges = vitro.all().filterIsInstance<GaugeCardView>()
        val icons = tile.all().filterIsInstance<MdiIconView>().filter { it.icon == "mdi:minus" || it.icon == "mdi:plus" }
        return (gauges + tile).map { Math.round(top(it, vitro) - top(gauges[0], vitro)) } to icons.map { top(it, tile) }
    }

    @Test fun aTilesStepIconsUnderFourGaugesRoundFromTheirExactTop() {
        val gauge = """{"type":"gauge","entity":"sensor.ink"}"""
        // As in batch b614: a gauge with no entity is HA's error card, 56 px.
        val (tops, icons) = stepIcons(List(3) { gauge } + """{"type":"gauge"}""" + gauge + NUMBER)
        // 296.05 px a gauge, 84 the error card and 36 between sections: the tile is at 1448.2.
        assertEquals(listOf(0, 332, 664, 1116, 1448), tops)
        assertEquals("120.35 + .2", listOf(121f, 121f), icons)
    }

    private companion object {
        const val NUMBER = """{"type":"tile","entity":"number.level","features":[{"type":"numeric-input","style":"buttons"}]}"""
    }
}
