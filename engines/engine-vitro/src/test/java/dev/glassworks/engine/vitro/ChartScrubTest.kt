/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartTaps
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.HaLineChart
import dev.glassworks.engine.vitro.cards.HistoryLineWords
import dev.glassworks.engine.vitro.cards.LineEntity
import dev.glassworks.engine.vitro.cards.LineState
import dev.glassworks.engine.vitro.cards.LineUnit
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.stateHistoryLineSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/** What's kept while a finger goes along a history chart: the chart under the line as one layer, and what the box says. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class ChartScrubTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val now = 1_765_382_400_000L
    private val hour = 3_600_000L
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()

    @After fun close() = ChartTips.close()

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }

    /** A history chart in a stack, whose template gives the stack its colors with the second one's argument. */
    private fun chart(check: (ChartView, (String) -> Unit) -> Unit) {
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        store.putLocal(EntityState("sensor.in", "20", mapOf("friendly_name" to "Inside", "unit_of_measurement" to "°C")))
        val view = VitroView(activity, store, Color.BLACK)
        var answer: ((String) -> Unit)? = null
        val session = view.useTestSession(testSession(store, now = { now }, haConfig = { JSONObject().put("version", "2026.12.1") },
            subscribeTemplate = { _, send -> answer = send; { answer = null } }))
        val stack = """{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[{"type":"tile","entity":"light.desk"}]}"""
        val root = view.buildCard(LovelaceParser.parseCard(JSONObject(stack)), testContext(activity, store, session = session), false)
        try {
            activity.setContentView(FrameLayout(activity).also { it.addView(root, FrameLayout.LayoutParams(400, 400)) })
            idle()
            val tile = ParityViews.all(root).filterIsInstance<TileCardView>().single()
            val ctx = tile.cardContext
            val states = listOf(4 to "20", 3 to "22", 2 to "21", 1 to "23").map { (h, s) -> LineState(s, (now - h * hour).toDouble()) }
            val unit = LineUnit("°C", mutableListOf(LineEntity("sensor.in", "Inside", states, null)))
            val spec = stateHistoryLineSpec(ctx, unit, now - 4 * hour, now, 360.0, emptyMap(), emptyMap(), true, null, null, null, false).first
            val host = ZoomableChart(ctx)
            tile.addView(host)
            host.draw(160f) { _, w, h -> HaLineChart.scene(spec, w, ctx, h) }
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 360, 160)
            val taps = ChartTaps(ctx)
            taps.begin()
            host.says(taps, "line") { HistoryLineWords(ctx, unit, spec) }
            taps.done()
            idle()
            check(host.chart) { css -> checkNotNull(answer).invoke(":host { $css }"); idle() }
        } finally {
            ChartTips.close()
            releaseBuildListeners(root)
        }
    }

    private fun ChartView.touch(action: Int, along: Float) {
        val plot = builtScene!!.plot!!
        val at = SystemClock.uptimeMillis()
        MotionEvent.obtain(at, at, action, plot.left + plot.width() * along, 60f, 0).let { dispatchTouchEvent(it); it.recycle() }
        idle()
    }

    @Test fun aWholeDragHasOneLayerWhichGoesWithTheBox() = chart { chart, _ ->
        chart.touch(MotionEvent.ACTION_DOWN, 0.05f)
        chart.touch(MotionEvent.ACTION_MOVE, 0.15f)
        hardwareFrame(chart)
        val layer = chart.baseCache
        assertNotNull("the chart is a layer", layer)
        val said = LinkedHashSet<String>()
        for (step in 2..9) {
            chart.touch(MotionEvent.ACTION_MOVE, step / 10f)
            hardwareFrame(chart)
            assertSame("the same one at $step", layer, chart.baseCache)
            said += ChartTips.showing!!.words
        }
        assertEquals("the box went along: $said", 4, said.size)
        chart.touch(MotionEvent.ACTION_UP, 0.9f)
        assertSame("it stays with the box", layer, chart.baseCache)
        ChartTips.close()
        assertNull("and goes with it", chart.baseCache)
    }

    @Test fun anOpenBoxsLineTakesTheNewInfoColor() = chart { chart, colors ->
        fun line() = chart.over!!.strokes.last().color
        chart.touch(MotionEvent.ACTION_DOWN, 0.5f)
        chart.touch(MotionEvent.ACTION_UP, 0.5f)
        val before = line()
        colors("--info-color: cyan;")
        assertEquals(Color.CYAN, line())
        colors("")
        assertEquals(before, line())
    }
}
