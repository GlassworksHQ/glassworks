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
 * mini-graph-card's bound labels (`.graph__labels`, style.js:317-341): a column of two chips as tall as the graph,
 * `justify-content: space-between`. On a wide card the min sits at the graph's bottom; on a narrow one (150 px wide,
 * the graph ~30 px tall) the chips don't fit, the column packs from the top, and the min hangs below the graph where
 * ha-card cuts it off: it never rides up over the max (the device run's w150 two-axes case, CI job 145928585906).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measuring: the layout follows each text's width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphCardLabelsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private fun card(activity: Activity): MiniGraphCardView {
        val now = 1_794_499_680_000L
        fun series(lo: Double, hi: Double) = (0..24).map { HistoryPoint((now - (24 - it) * 3_600_000L) / 1000.0, lo + (hi - lo) * (it % 5) / 4.0) }
        val history = mapOf("sensor.temperature" to series(19.9, 22.8), "sensor.humidity" to series(58.0, 74.0))
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { ids, _, done -> done(ids.associateWith { history.getValue(it) }) }, subscribeTemplate = { _, _ -> {} },
            now = { now },
        )
        // corpus/x-census-mini-graph-card-two-axes-labels.json's card.
        return MiniGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", "name": "Lounge climate",
            "points_per_hour": 6, "min_bound_range": 5, "min_bound_range_secondary": 2, "show": {"labels": true, "labels_secondary": true},
            "entities": [{"entity": "sensor.temperature", "name": "Temperature"}, {"entity": "sensor.humidity", "name": "Humidity", "y_axis": "secondary"}]}""")))
    }

    private fun labelsAt(widthCss: Int): List<ViewGroup> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val card = card(activity)
        ShadowLooper.idleMainLooper()
        val dp = activity.resources.displayMetrics.density
        val w = (widthCss * dp).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val out = ArrayList<ViewGroup>()
        fun walk(v: View) {
            if (v is MiniGraphLayout.Labels) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(card)
        return out
    }

    private fun texts(l: ViewGroup) = (l.getChildAt(0) as TextView) to (l.getChildAt(1) as TextView)

    @Test
    fun onANarrowCardTheMinHangsBelowTheMaxNeverOverIt() {
        val labels = labelsAt(150)
        assertEquals("both axes are labeled", 2, labels.size)
        for (l in labels) {
            val (max, min) = texts(l)
            assertTrue("${max.text} / ${min.text}: the labels have their values", max.text.isNotEmpty() && min.text.isNotEmpty())
            assertTrue("${l.height} px tall: the two chips don't fit", l.height < 2 * (max.height + 8))
            assertTrue("the min (${min.text}, top ${min.top}) starts below the max (${max.text}, bottom ${max.bottom})", min.top >= max.bottom)
            assertTrue("the min hangs past the graph's bottom, cut off there", min.bottom > l.height)
        }
    }

    /** The baselines GeckoView has for the same rows and graph at 1.5x (the device run's bars-hourly): 263 and 309 px down the card. */
    @Test
    @Config(qualifiers = "w1080dp-h720dp-hdpi")
    fun theLabelsBaselinesAreWhereGeckoViewRoundsThem() {
        for (l in labelsAt(324)) {
            var top = 0
            var v: View = l
            while (v !is MiniGraphCardView) { top += v.top; v = v.parent as View }
            val (max, min) = texts(l)
            assertEquals(listOf(263, 309), listOf(max, min).map { top + it.top + it.baseline })
        }
    }

    @Test
    fun onAWideCardTheMinSitsAtTheGraphsBottom() {
        for (l in labelsAt(498)) {
            val (max, min) = texts(l)
            assertTrue("${min.text} fits inside the graph", min.bottom < l.height)
            // `space-between`: the min's line as far from the bottom as the max's is from the top (the column's padding and the
            // chip's). Both texts sit up to a px lower than their lines, where GeckoView rounds their baselines.
            assertTrue("${min.text} sits at the bottom: ${l.height - min.bottom} px under it, ${max.top} px over the max", kotlin.math.abs((l.height - min.bottom) - max.top) <= 2)
        }
    }
}
