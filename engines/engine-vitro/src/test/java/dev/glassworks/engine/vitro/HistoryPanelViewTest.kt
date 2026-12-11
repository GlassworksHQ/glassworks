/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * HA's History panel drawn natively (#1736), against HA's answers one at a time: a refused or failed history request,
 * an empty one, a range moved while a load is still on its way, and a target the dashboard doesn't show.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryPanelViewTest {
    private val nowMs = 1_765_382_400_000L // 2025-12-10T16:00:00Z
    private val door = "binary_sensor.front_door"

    /** One `history/stream` subscription the panel asked for. */
    private class Sub(val msg: JSONObject, val onEvent: (JSONObject, Boolean) -> Unit, val onError: (JSONObject?) -> Unit) {
        var closed = false
    }

    private val subs = ArrayList<Sub>()
    private val statsCalls = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val watched = ArrayList<String>()
    private val store = EntityStore()
    private val navigated = ArrayList<String>()

    private fun panel(url: String = "/history?entity_id=$door&start_date=2025-12-10T13%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z"): HistoryPanelView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(
            store = store,
            now = { nowMs },
            subscribeWsFresh = { message, onEvent, onError ->
                val sub = Sub(message(), onEvent, onError)
                subs += sub
                ({ sub.closed = true })
            },
            callWs = { msg, done -> if (msg.optString("type") == "recorder/statistics_during_period") statsCalls += done else done(false, null, null) },
            watchEntity = { watched += it },
        )
        val ctx = testContext(activity, store, session = session, viewIndex = -1)
        val view = HistoryPanelView(ctx, HistoryQuery.of(url, nowMs), {}, { navigated += it }, {})
        activity.setContentView(FrameLayout(activity).apply { addView(view, ViewGroup.LayoutParams(-1, -1)) })
        idle()
        return view
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layout(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 1920)
    }

    private fun texts(v: View): List<String> = all(v).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun charts(v: View) = all(v).filterIsInstance<ChartView>().toList()

    private fun doorStream(vararg steps: Pair<String, Long>) = JSONObject().put(
        "states",
        JSONObject().put(door, org.json.JSONArray(steps.map { (s, at) -> JSONObject().put("s", s).put("lu", at / 1000.0) })),
    )

    private fun answerStats(ok: Boolean = true) {
        statsCalls.removeAt(0)(ok, if (ok) JSONObject() else null, null)
        idle()
    }

    private fun putDoor() {
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(door, JSONObject()
            .put("s", "off").put("lc", (nowMs - 600_000) / 1000.0)
            .put("a", JSONObject().put("friendly_name", "Front Door").put("device_class", "door")))))
        idle()
    }

    @Test
    fun aRefusedHistoryRequestShowsNothingFound() {
        putDoor()
        val view = panel()
        assertEquals(1, subs.size)
        subs[0].onError(JSONObject().put("code", "unauthorized"))
        answerStats(ok = false)
        // `_subscribed.catch`: an empty history; the statistics failed too: HA's "nothing found" state.
        assertTrue(texts(view).toString(), HaText.ui("ui.panel.history.no_results_title") in texts(view))
        assertTrue(charts(view).isEmpty())
    }

    @Test
    fun anEmptyAnswerShowsNothingFoundUntilTheTargetsStateFillsIt() {
        val view = panel()
        subs[0].onEvent(JSONObject().put("states", JSONObject()), true)
        answerStats()
        assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(view))
        // `computeHistory` draws an entity HA answered nothing for from its current state, once there is one.
        putDoor()
        assertEquals(1, charts(view).size)
    }

    @Test
    fun aRangeMovedWhileTheFirstLoadsDropsTheFirstsAnswer() {
        putDoor()
        val view = panel()
        val first = subs.single()
        all(view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        idle()
        // The URL moved (replaced), the first subscription closed, a second asked for the next three hours.
        assertEquals(1, navigated.size)
        assertTrue(navigated[0], navigated[0].contains("start_date=2025-12-10T16%3A00%3A00.000Z"))
        assertTrue("the first subscription is closed", first.closed)
        assertEquals(2, subs.size)
        assertEquals("2025-12-10T16:00:00.000Z", subs[1].msg.getString("start_time"))
        // The first range's answers land late, after the second range's statistics: dropped, still loading.
        val firstStats = statsCalls.removeAt(0)
        answerStats()
        first.onEvent(doorStream("on" to nowMs - 3 * 3_600_000L), true)
        firstStats(true, JSONObject(), null)
        idle()
        assertTrue(charts(view).isEmpty())
        assertTrue(HaText.ui("ui.panel.history.no_results_title") !in texts(view))
        // The second range's answer draws.
        subs[1].onEvent(doorStream("off" to nowMs), true)
        idle()
        assertEquals(1, charts(view).size)
    }

    @Test
    fun aTargetTheDashboardDoesntShowIsAskedOfHaAndDrawnWithItsState() {
        // The store has no state for the door (it's on no card of the dashboard): the panel asks HA for it.
        val view = panel()
        assertEquals(listOf(door), watched)
        subs[0].onEvent(doorStream("off" to nowMs - 3 * 3_600_000L, "on" to nowMs - 3_600_000L), true)
        answerStats()
        // Its state lands: the charts again, with its name.
        putDoor()
        layout(view)
        val names = charts(view).flatMap { c -> c.builtScene?.texts.orEmpty().map { it.text } }
        assertTrue(names.toString(), "Front Door" in names)
        // Followed once: a later state doesn't ask again.
        putDoor()
        assertEquals(listOf(door), watched)
    }
}
