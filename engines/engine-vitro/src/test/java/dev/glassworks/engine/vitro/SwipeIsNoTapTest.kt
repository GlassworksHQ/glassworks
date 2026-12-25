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
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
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

/**
 * A finger that moves is no tap on the card it started on (#4246), here on cards Vitro draws itself: wherever the view is, and
 * whether or not it can scroll that way. A card in a web view: tools/vitro-parity/test/island-swipe-tap.test.mjs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h600dp-mdpi")
class SwipeIsNoTapTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val called = ArrayList<String>()

    @After fun close() {
        activity.setContentView(View(activity))
        activity.finish()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun dashboard(tiles: Int): VitroView {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
        val tile = """{"type": "tile", "entity": "light.a", "tap_action": {"action": "toggle"}, "hold_action": {"action": "toggle"}}"""
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, callService = { domain, service, _, _ -> called += "$domain.$service" })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "sections", "sections": [{"type": "grid", "cards": [${List(tiles) { tile }.joinToString()}]}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle(600)
        return vv
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** A finger from the middle of [card] by [dx], [dy] px in [steps] moves; none is a tap. */
    private fun VitroView.finger(card: View, dx: Int, dy: Int, steps: Int) {
        val at = IntArray(2).also(card::getLocationInWindow)
        val own = IntArray(2).also(::getLocationInWindow)
        val (x, y) = at[0] - own[0] + card.width / 2f to at[1] - own[1] + card.height / 2f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + dx * part, y + dy * part, 0).let { dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..steps) { idle(16); send(MotionEvent.ACTION_MOVE, i / steps.toFloat()) }
        send(MotionEvent.ACTION_UP, if (steps == 0) 0f else 1f)
        idle(700)
    }

    private fun swipeAll(vv: VitroView, card: View, where: String) {
        for ((name, by) in mapOf("up" to (0 to -200), "down" to (0 to 200), "left" to (-200 to 0), "right" to (200 to 0))) for (steps in listOf(1, 12)) {
            vv.finger(card, by.first, by.second, steps)
            assertEquals("$where, $name in $steps moves", emptyList<String>(), called)
        }
    }

    @Test fun aSwipeOnATileSwitchesNothingWhereverTheViewIs() {
        val vv = dashboard(40)
        val scroll = all(vv).filterIsInstance<ScrollView>().first { it.isShown }
        val end = scroll.getChildAt(0).height - scroll.height
        assertTrue("the view scrolls", end > 200)
        val tiles = all(vv).filterIsInstance<TileCardView>()
        for ((where, y, card) in listOf(Triple("at the top", 0, tiles[3]), Triple("in the middle", end / 2, tiles[9]), Triple("at the end", end, tiles.last()))) {
            for ((name, by) in mapOf("up" to (0 to -200), "down" to (0 to 200), "left" to (-200 to 0), "right" to (200 to 0))) for (steps in listOf(1, 12)) {
                scroll.scrollTo(0, y)
                idle(50)
                vv.finger(card, by.first, by.second, steps)
                assertEquals("$where, $name in $steps moves", emptyList<String>(), called)
            }
        }
        scroll.scrollTo(0, end)
        idle(50)
        vv.finger(tiles.last(), 0, 0, 0)
        assertEquals("a tap still switches it", listOf("light.toggle"), called.map { it.replace("turn_off", "toggle") })
    }

    @Test fun norInAViewThatDoesntScroll() {
        val vv = dashboard(2)
        swipeAll(vv, all(vv).filterIsInstance<TileCardView>().first(), "a short view")
    }
}
