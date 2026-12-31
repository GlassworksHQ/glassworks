/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.OwnHeightSlot
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.ReachingScrollView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** clock-weather-card in a section slot with a fixed number of rows (#4233): as high as its content, whatever the slot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h600dp-mdpi")
class OwnHeightSlotTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val opened = ArrayList<String>()

    @After fun close() {
        activity.setContentView(View(activity))
        activity.finish()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** [above] tiles, the weather card or tall graph in [rows], and [below] more tiles. */
    private fun shown(rows: String, above: Int = 0, below: Int = 1, css: String = "", graph: String? = null): VitroView {
        val store = EntityStore().apply {
            if (graph != null) putLocal(EntityState("sensor.a", "21", emptyMap()))
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
            putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C")))
        }
        val tile = """{"type": "tile", "entity": "light.a", "grid_options": {"columns": 12, "rows": 1}}"""
        val weather = """{"type": "custom:clock-weather-card", "entity": "weather.home", "grid_options": {"columns": 12, "rows": $rows}, "card_mod": {"style": "$css"}}"""
        val first = if (graph == null) weather else JSONObject(graph)
            .put("grid_options", JSONObject().put("columns", 12).put("rows", rows.toInt())).toString()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, openMoreInfo = { opened += it })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [${(List(above) { tile } + first + List(below) { tile }).joinToString()}]}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, if (graph != null) FrameLayout.LayoutParams(432, 400) else FrameLayout.LayoutParams(480, 600)) })
        idle(800)
        return vv
    }

    private fun VitroView.weather() = all(this).filterIsInstance<ClockWeatherCardView>().single()
    private fun VitroView.top(v: View) = IntArray(2).also(v::getLocationInWindow)[1] - IntArray(2).also(::getLocationInWindow)[1]

    @Test fun itKeepsItsOwnHeightInAnySlot() {
        val own = shown("\"auto\"").weather().height
        assertTrue("its header is higher than a row: $own", own > 56)
        for ((rows, slot) in mapOf("1" to 56, "8" to 504)) {
            val vv = shown(rows)
            val card = vv.weather()
            assertEquals("$rows rows: the card", own, card.height)
            assertEquals("$rows rows: its slot", slot, (card.parent as OwnHeightSlot).height)
            assertEquals("$rows rows: the next card stands under the slot", vv.top(card) + slot + 8, vv.top(all(vv).filterIsInstance<TileCardView>().single()))
        }
        assertEquals("a card_mod height fills the slot", 504, shown("8", css = "ha-card { height: 100%; }").weather().height)
    }

    @Test fun theTallGraphIsDrawnAfterItsSlotHasScrolledAway() {
        val graph = """{"type":"custom:mini-graph-card","group":true,"entities":["sensor.a"],"height":1000}"""
        checkCulling(shown("1", below = 30, graph = graph), 300)
        checkCulling(shown("1", below = 30, graph = """{"type":"vertical-stack","cards":[$graph]}"""), 300)
    }

    @Test fun theWeatherCardIsDrawnAfterItsSlotHasScrolledAway() {
        checkCulling(shown("1", below = 30, css = "ha-card { padding-bottom: 700px; }"), 420)
    }

    private fun checkCulling(vv: VitroView, distance: Int) {
        val slot = all(vv).filterIsInstance<OwnHeightSlot>().single()
        val cell = generateSequence<View>(slot) { it.parent as? View }.first { it.parent is HaGridLayout }
        val cull = checkNotNull(vv.currentCull())
        val scroll = all(vv).filterIsInstance<ReachingScrollView>().single { it.isShown }
        fun scrolled(y: Int): Boolean {
            scroll.scrollTo(0, y)
            idle(50)
            cull.update()
            return cull.skips(cell)
        }
        assertEquals(56, cell.height)
        assertTrue("the end is still visible, height ${slot.card.height}", slot.card.height > distance)
        assertTrue("draw the part past the slot", !scrolled(distance))
        assertTrue("stop drawing past the card", scrolled(slot.card.height + scroll.height))
        assertTrue("draw it again on the way back", !scrolled(distance))
    }

    @Test fun aViewScrollsToItsEnd() {
        val vv = shown("1", above = 12, below = 0)
        val card = vv.weather()
        val scroll = all(vv).filterIsInstance<ReachingScrollView>().single { it.isShown }
        scroll.scrollTo(0, 5000)
        idle(50)
        assertEquals("the card's end is the screen's", 600, vv.top(card) + card.height)
        // A tap there is still the card's own.
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(now, now, action, 240f, 590f, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
        idle(400)
        assertEquals(listOf("weather.home"), opened)
    }
}
