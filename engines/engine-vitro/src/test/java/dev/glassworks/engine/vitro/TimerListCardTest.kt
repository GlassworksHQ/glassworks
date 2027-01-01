/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TimerListCardView
import dev.glassworks.engine.vitro.cards.TimerListCreateDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDuration
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.ListedTimer
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToInt

/** hui-timer-list-card and ha-timer-list (#5712): what it lists, what each button sends, when it counts and when it rests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-land-mdpi")
class TimerListCardTest {
    /** A dialog outlives the test that opened it. */
    @After fun closeDialog() { TimerListCreateDialog.lastShown?.dismiss() }

    private class Ask(val msg: JSONObject, val event: (JSONObject) -> Unit, val error: (JSONObject?) -> Unit, var ended: Boolean = false)

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
    private val store = EntityStore()
    private val asks = ArrayList<Ask>()
    private val calls = ArrayList<String>()
    private val sent = ArrayList<JSONObject>()
    private var answer: (((Boolean, Any?, JSONObject?) -> Unit)) -> Unit = { it(true, null, null) }
    private val start = 1_800_000_000_000L
    private val begun = android.os.SystemClock.elapsedRealtime()
    private fun now() = start + android.os.SystemClock.elapsedRealtime() - begun

    private fun entity(state: String = "1", features: Int = 63) =
        store.putLocal(EntityState("timer_list.kitchen", state, mapOf("friendly_name" to "Kitchen", "supported_features" to features)))

    private fun timer(id: String, status: String, name: String? = id, left: Long = 60, total: Long = 120, ended: Long = 0) = JSONObject()
        .put("timer_id", id).put("name", name ?: JSONObject.NULL).put("status", status).put("created_duration", total).put("total_duration", total)
        .put("finishes_at", if (status == "active") Instant.ofEpochMilli(now() + left * 1000).toString() else JSONObject.NULL)
        .put("paused_remaining", if (status == "paused") left else JSONObject.NULL)
        .put("ended_at", if (status == "finished") Instant.ofEpochMilli(now() - ended * 1000).toString() else JSONObject.NULL)

    private fun timers(vararg t: JSONObject) = JSONObject().put("type", "timers").put("timers", JSONArray(t.toList()))
    private fun change(event: String, t: JSONObject) = JSONObject().put("type", "change").put("event_type", event).put("timer", t)

    private fun card(json: String = "{}", context: Context = activity, border: Int = 1, attach: Boolean = true): TimerListCardView {
        val theme = testTheme(catalog = ThemeCatalog(themes = mapOf("b" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-border-width" to "${border}px")))), name = "b")
        val session = testSession(
            store = store, now = ::now,
            subscribeWs = { msg, event, error -> Ask(msg, event, error).let { a -> asks += a; { a.ended = true } } },
            callService = { domain, service, data, target -> calls += "$domain.$service $data $target" },
            callWs = { msg, done -> sent += msg; answer(done) },
        )
        val config = JSONObject(json).put("type", "timer-list").put("entity", "timer_list.kitchen")
        return TimerListCardView(testContext(context, store, theme, session = session), LovelaceParser.parseCard(config)).apply {
            applyTheme(theme)
            if (attach) activity.setContentView(this)
            idle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun TimerListCardView.gets(message: JSONObject) { asks.last().event(message); idle() }
    private val TimerListCardView.lines get() = shownRows.map { "${it.time.text} ${it.name.text}" }

    @Test fun finishedOnesComeFirstThenTheSoonestAndEndedOnesStayOut() {
        entity()
        val card = card()
        assertEquals("""{"type":"timer_list\/item\/subscribe","entity_id":"timer_list.kitchen"}""".replace("\\/", "/"), asks.single().msg.toString().replace("\\/", "/"))
        assertNull("nothing is said before Home Assistant answered", card.says)
        card.gets(timers(timer("Tea", "paused", left = 5), timer("Cake", "active", left = 3700), timer("Pasta", "active", left = 61), timer("Rice", "finished", ended = 301), timer("Eggs", "finished", ended = 10), timer("Soup", "cancelled")))
        assertEquals(listOf("0:00 Eggs (finished)", "1:01 Pasta", "1:01:40 Cake", "0:05 Tea (paused)"), card.lines)
        card.gets(change("removed", timer("Eggs", "finished")))
        card.gets(change("paused", timer("Pasta", "paused", left = 50)))
        card.gets(change("created", timer("New", "active", name = null, left = 30, total = 330)))
        assertEquals(listOf("0:30 5 minutes, 30 seconds", "1:01:40 Cake", "0:05 Tea (paused)", "0:50 Pasta (paused)"), card.lines)
        card.gets(timers(timer("Twice", "active", left = 9), timer("Twice", "active", left = 9)))
        assertEquals("one id is one row", listOf("0:09 Twice"), card.lines)
        assertNull(card.failure)
        card.gets(timers())
        assertEquals("No active timers", card.says)
    }

    @Test fun eachButtonSendsWhatHomeAssistantsDoesAndNothingElseDoes() {
        entity()
        val card = card()
        card.gets(timers(timer("Pasta", "active"), timer("Tea", "paused"), timer("Eggs", "finished")))
        pass(3000)
        assertEquals("nothing by itself", emptyList<String>(), calls)
        val (eggs, pasta, tea) = card.shownRows
        pasta.addMinute.performClick()
        pasta.pause.performClick()
        tea.pause.performClick()
        pasta.end.performClick()
        pass(600)
        eggs.end.performClick()
        val to = """{"entity_id":"timer_list.kitchen"}"""
        assertEquals(listOf(
            """timer_list.add_time {"timer_id":"Pasta","duration":{"minutes":1}} $to""", """timer_list.pause_timer {"timer_id":"Pasta"} $to""",
            """timer_list.unpause_timer {"timer_id":"Tea"} $to""", """timer_list.cancel_timer {"timer_id":"Pasta"} $to""", """timer_list.remove_timer {"timer_id":"Eggs"} $to""",
        ), calls)
        assertEquals("Pause, Pasta", pasta.pause.contentDescription)
        assertEquals("a finished one takes no more time", listOf(View.GONE, View.GONE, View.VISIBLE), listOf(eggs.addMinute, eggs.pause, eggs.end).map { it.visibility })
    }

    @Test fun theSecondTapOfADoubleTapDoesNotEndTheNextTimer() {
        entity()
        val card = card()
        card.gets(timers(timer("One", "active", left = 10), timer("Two", "active", left = 20)))
        card.shownRows[0].end.performClick()
        card.gets(change("cancelled", timer("One", "cancelled")))
        card.shownRows[0].end.performClick()
        assertEquals(1, calls.size)
        pass(600)
        card.shownRows[0].end.performClick()
        assertEquals(2, calls.size)
    }

    /** [card] alone in a wide page, [width] px wide with room on both sides of it. */
    private fun page(card: View, width: Int) = FrameLayout(activity).also { page ->
        (card.parent as? ViewGroup)?.removeView(card)
        page.addView(card, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 300 })
        activity.setContentView(page)
        idle()
        page.lay()
    }

    private fun View.lay() {
        measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY))
        layout(0, 0, 960, 700)
    }

    private fun ViewGroup.boxOf(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }

    private fun View.tap(x: Float, y: Float) {
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(at, at, action, x, y, 0)
            dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
    }

    /** At 110 px the tap is on Pause where it's past the card's edge, which the card itself never hears of. */
    @Test fun theSecondTapOfADoubleTapDoesNotHitTheTimerThatMovedUp() {
        for ((button, width) in listOf("add_time" to 400, "pause_timer" to 400, "pause_timer" to 110)) {
            val label = "$button at $width px"
            calls.clear()
            entity()
            val card = card()
            val page = page(card, width)
            card.gets(timers(timer("One", "active", left = 10), timer("Two", "active", left = 20)))
            page.lay()
            val at = page.boxOf(card.shownRows[0].let { if (button == "add_time") it.addMinute else it.pause })
            val x = if (width == 110) at.right - 2f else at.exactCenterX()
            if (width == 110) assertTrue("$label: past the card", x > card.right)
            page.tap(x, at.exactCenterY())
            card.gets(if (button == "add_time") change("updated", timer("One", "active", left = 70)) else change("paused", timer("One", "paused", left = 10)))
            page.lay()
            assertEquals("$label: another one is under the finger", "Two", card.shownRows[0].name.text.toString())
            page.tap(x, at.exactCenterY())
            assertEquals("$label: $calls", 1, calls.size)
            pass(600)
            page.tap(x, at.exactCenterY())
            assertEquals(label, listOf("One", "Two"), calls.map { it.substringAfter("timer_id\":\"").substringBefore('"') })
            assertTrue(label, calls.all { button in it })
        }
    }

    @Test fun twoQuickTapsOnOneTimerAddTwoMinutes() {
        entity()
        val card = card()
        val page = page(card, 400)
        card.gets(timers(timer("One", "active", left = 10), timer("Two", "active", left = 200)))
        page.lay()
        val at = page.boxOf(card.shownRows[0].addMinute)
        repeat(2) { page.tap(at.exactCenterX(), at.exactCenterY()) }
        assertEquals(2, calls.count { "add_time" in it && "One" in it })
    }

    /** 100 px: Cancel lies past the card's edge altogether, and Pause is half out. */
    @Test fun aTapPastTheEdgeHitsTheButtonThatIsThere() {
        entity()
        val original = HaLocale.current
        for (language in listOf("en", "he")) try {
            HaLocale.set(original.copy(language = language), notify = false)
            val card = card()
            val page = page(card, 100)
            card.gets(timers(timer("Pasta", "active", left = 3720)))
            page.lay()
            val row = card.shownRows[0]
            val end = page.boxOf(row.end)
            assertTrue("$language: out of the card", if (language == "he") end.right <= card.left + 17 else end.left >= card.right - 17)
            for ((button, action) in listOf(row.addMinute to "add_time", row.pause to "pause_timer", row.end to "cancel_timer")) {
                val at = page.boxOf(button)
                for (x in listOf(at.left + 2f, at.exactCenterX(), at.right - 2f)) {
                    calls.clear()
                    page.tap(x, at.exactCenterY())
                    assertEquals("$language: $action at $x", listOf("timer_list.$action"), calls.map { it.substringBefore(' ') })
                    pass(600)
                }
            }
            calls.clear()
            page.tap(if (language == "he") card.right - 6f else card.left + 6f, end.exactCenterY())
            page.tap(if (language == "he") end.left - 6f else end.right + 6f, end.exactCenterY())
            assertEquals("$language: nothing beside them", emptyList<String>(), calls)
        } finally {
            HaLocale.set(original, notify = false)
        }
    }

    @Test fun aCardHiddenByItsVisibilityRestsAndCatchesUp() {
        entity()
        val card = card()
        val page = page(card, 400)
        card.gets(timers(timer("Pasta", "active", left = 90)))
        assertTrue(card.ticking)
        var left = 90
        for (hidden in listOf(card, page)) {
            hidden.visibility = View.GONE
            idle()
            val before = card.seconds to card.draws
            assertFalse(card.ticking)
            pass(5000)
            assertEquals("it rests", before, card.seconds to card.draws)
            card.gets(change("updated", timer("Pasta", "active", left = (left - 5).toLong())))
            assertFalse("news doesn't start it", card.ticking)
            pass(5000)
            hidden.visibility = View.VISIBLE
            idle()
            left -= 10
            assertEquals("1:%02d".format(left - 60).takeIf { left >= 60 } ?: "0:$left", card.shownRows[0].time.text.toString())
            assertTrue("and goes on", card.ticking)
        }
    }

    /** Home Assistant ties a subscription to the entity as it was: reloaded, it's another one. */
    @Test fun anEntityReloadedWhileTheCardIsOutOfSightIsSubscribedToAgain() {
        for (away in listOf<TimerListCardView.(Boolean) -> Unit>({ setCulled(it) }, { setViewHidden(it) })) {
            asks.clear()
            entity()
            val card = card()
            card.gets(timers(timer("Pasta", "active")))
            card.away(true)
            entity(state = "unavailable")
            idle()
            entity()
            idle()
            assertEquals(listOf(true, false), asks.map { it.ended })
            card.away(false)
            idle()
            assertEquals("once", 2, asks.size)
            card.gets(timers(timer("Tea", "active")))
            assertEquals(listOf("1:00 Tea"), card.lines)
            entity(state = "2")
            idle()
            assertEquals("another number of timers is no reload", 2, asks.size)
        }
    }

    @Test fun onlyWhatTheEntityTakesIsOffered() {
        entity(features = 0)
        val card = card()
        card.gets(timers(timer("Pasta", "active"), timer("Eggs", "finished")))
        assertTrue(card.shownRows.flatMap { listOf(it.addMinute, it.pause, it.end) }.all { it.visibility == View.GONE })
        assertEquals(View.GONE, card.createButton?.visibility)
        entity(features = 1)
        idle()
        assertEquals(View.VISIBLE, card.createButton?.visibility)
        assertNull(card("""{"hide_create": true}""").createButton)
    }

    @Test fun itCountsOnceASecondWithoutALayoutAndRestsWhenNothingMoves() {
        entity()
        val card = card()
        card.gets(timers(timer("Pasta", "active", left = 90), timer("Tea", "paused")))
        val draws = card.draws
        pass(3000)
        assertEquals("1:27", card.shownRows[0].time.text.toString())
        assertEquals("three seconds, no full draw", 3 to draws, card.seconds to card.draws)
        assertFalse("a second asks for no layout", card.isLayoutRequested)
        card.setCulled(true)
        val before = card.seconds
        pass(5000)
        assertEquals("out of sight it rests", before, card.seconds)
        assertFalse(card.ticking)
        card.setCulled(false)
        idle()
        assertEquals("1:22", card.shownRows[0].time.text.toString())
        card.gets(timers(timer("Tea", "paused")))
        assertFalse("nothing moves", card.ticking)
        card.gets(timers(timer("Eggs", "finished", ended = 290)))
        val rest = card.seconds
        pass(9_000)
        assertEquals("a finished one waits for its five minutes", rest, card.seconds)
        pass(1_100)
        assertEquals("No active timers", card.says)
    }

    @Test fun anEntityThatComesBackIsSubscribedToAgain() {
        entity()
        val card = card()
        card.gets(timers(timer("Pasta", "active")))
        entity(state = "unavailable")
        idle()
        assertEquals("Unavailable", card.says)
        assertTrue(asks.single().ended)
        assertFalse(card.createButton!!.isEnabled)
        asks.single().event(timers(timer("Late", "active")))
        idle()
        assertEquals("what an ended subscription still brings is dropped", 0, card.shownRows.size)
        entity()
        idle()
        assertEquals(2, asks.size)
        card.gets(timers(timer("Pasta", "active")))
        assertEquals(1, card.shownRows.size)
        asks.last().error(JSONObject().put("code", "not_found"))
        idle()
        assertEquals("a refused one waits for the entity to change", 2, asks.size)
        entity(state = "2")
        idle()
        assertEquals(3, asks.size)
        activity.setContentView(View(activity))
        idle()
        assertTrue("off the page it ends", asks.all { it.ended })
        assertFalse(card.ticking)
    }

    /** 150 px wide, as a card in three columns of a section: the time and every button are there, and a tap past the row's end lands. */
    @Test fun aNarrowCardKeepsTheTimeAndEveryButton() {
        entity()
        for (language in listOf("en", "he")) {
            val original = HaLocale.current
            try {
                HaLocale.set(original.copy(language = language), notify = false)
                calls.clear()
                val card = card()
                card.gets(timers(timer("Pasta", "active", left = 3720)))
                card.measure(MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                val row = card.shownRows[0]
                assertTrue("$language: the whole time", row.time.width >= row.time.paint.measureText("1:02:00"))
                assertEquals(listOf(48, 48), listOf(row.pause.width, row.end.width))
                assertTrue("$language: the last one runs over", row.line.over > 0)
                val at = android.graphics.Rect(0, 0, row.end.width, row.end.height).also { card.offsetDescendantRectToMyCoords(row.end, it) }
                val x = if (language == "he") 1f else 149f
                assertTrue("$language: under the finger", x > at.left && x < at.right)
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    val e = android.view.MotionEvent.obtain(0, 10, action, x, at.exactCenterY(), 0)
                    card.dispatchTouchEvent(e)
                    e.recycle()
                }
                pass(600)
                assertEquals(language, 1, calls.count { "cancel_timer" in it })
            } finally {
                HaLocale.set(original, notify = false)
            }
        }
    }

    @Test fun aNarrowAddButtonWrapsItsWordsAndAWideOneCentersThemWithItsIcon() {
        entity()
        val card = card()
        fun parts(width: Int): Triple<View, MdiIconView, TextView> {
            card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val button = card.createButton as ViewGroup
            val inside = (0 until button.childCount).map(button::getChildAt)
            return Triple(button, inside.filterIsInstance<MdiIconView>().single(), inside.filterIsInstance<TextView>().single())
        }
        parts(120).let { (button, _, words) ->
            assertEquals(2, words.lineCount)
            assertEquals(40, button.height)
        }
        parts(500).let { (button, icon, words) ->
            assertEquals(1, words.lineCount)
            assertEquals("as much room on both sides", icon.left - 9f, button.width - 17f - words.right, 1.5f)
        }
    }

    @Test fun addTimerSendsOneTimerAndShowsWhatHomeAssistantRefuses() {
        entity()
        val card = card()
        card.createButton!!.performClick()
        idle()
        val dialog = TimerListCreateDialog.lastView!!
        assertTrue("five minutes at first", dialog.start.isEnabled)
        dialog.field.type(1, "0")
        assertFalse("no duration", dialog.start.isEnabled)
        dialog.start.performClick()
        assertEquals(0, sent.size)
        dialog.field.type(2, "90")
        dialog.name.type("  Pasta ")
        answer = { it(false, null, JSONObject().put("message", "Too many timers")) }
        dialog.start.performClick()
        idle()
        assertEquals("Too many timers", dialog.error.contentDescription)
        assertEquals(View.VISIBLE, dialog.error.visibility)
        assertTrue(TimerListCreateDialog.lastShown!!.isShowing)
        var done: ((Boolean, Any?, JSONObject?) -> Unit)? = null
        answer = { done = it }
        dialog.start.performClick()
        dialog.start.performClick()
        assertEquals("once, however often it's tapped", 2, sent.size)
        assertEquals("""{"hours":0,"minutes":1,"seconds":30} Pasta timer_list.kitchen create_timer""", sent.last().let {
            val data = it.getJSONObject("service_data")
            "${data.getJSONObject("duration")} ${data.getString("name")} ${it.getJSONObject("target").getString("entity_id")} ${it.getString("service")}"
        })
        done!!(true, null, null)
        pass(1000)
        assertFalse(TimerListCreateDialog.lastShown?.isShowing == true)
    }

    @Test fun startDoesNothingOnceTheDialogIsClosing() {
        entity()
        card().createButton!!.performClick()
        idle()
        val dialog = TimerListCreateDialog.lastView!!
        dialog.cancel.performClick()
        assertTrue("it's still fading out", TimerListCreateDialog.lastShown!!.isShowing)
        dialog.start.performClick()
        assertEquals(0, sent.size)
        pass(1000)
        assertEquals(0, sent.size)
    }

    @Test fun addTimerWithoutANameOrAChangeSendsFiveMinutes() {
        entity()
        card().createButton!!.performClick()
        idle()
        TimerListCreateDialog.lastView!!.start.performClick()
        assertEquals("""{"duration":{"minutes":5}}""", sent.single().getJSONObject("service_data").toString())
        pass(1000)
    }

    @Test fun wordsAndConfigErrors() {
        assertEquals(listOf("0:35", "9:53", "1:02:05", "0:01"), listOf(35.0, 592.2, 3725.0, 0.1).map(ListedTimer::clock))
        assertEquals(listOf("1 hour, 1 minute, 1 second", "2 hours", "5 minutes", ""), listOf(3661L, 7200L, 300L, 0L).map { HaDuration.long(it) })
        val german = HaLocale.current.copy(language = "de")
        assertEquals("1 Stunde, 30 Minuten und 30 Sekunden", HaDuration.long(5430, german))
        fun error(json: String) = HaConfigErrors.of(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals("Specify an entity from within the timer_list domain", error("""{"type": "timer-list", "entity": "timer.tea"}"""))
        assertEquals("Specify an entity from within the timer_list domain", error("""{"type": "timer-list"}"""))
        assertNull(error("""{"type": "timer-list", "entity": "timer_list.kitchen"}"""))
    }

    @Test fun theCardIsAsHighAsItsCssSizesAtEveryDensityAndBorder() {
        entity()
        for (dp in listOf(1f, 4f / 3, 1.5f, 2f, 2.625f)) for (border in listOf(0, 1, 4)) for (title in listOf("", "Kitchen")) for (css in listOf(300, 420)) {
            val label = "density $dp, border $border, title '$title', $css px"
            val config = Configuration().apply { densityDpi = (dp * 160).roundToInt() }
            val context = activity.createConfigurationContext(config).apply { resources.displayMetrics.density = dp }
            val card = card("""{"title": "$title"}""", context, border)
            card.gets(timers(timer("Pasta with a very long name that does not fit", "active", left = 4000), timer("Tea", "paused"), timer("Eggs", "finished")))
            card.measure(MeasureSpec.makeMeasureSpec((css * dp).roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val row = 24 * 1.2f + 14 * 1.6f + 4 + 4
            val expected = card.paddingTop + card.paddingBottom + ((if (title == "") 0f else 20 + 28.8f + 24) + 16 + 40 + 16 + 3 * row + 2 * 16 + 16) * dp
            assertEquals(label, expected, card.exactHeightPx, 0.1f)
            assertEquals(label, expected, card.height.toFloat(), 0.51f)
            for (r in card.shownRows) {
                val line = r.line
                val parts = (0 until line.childCount).map(line::getChildAt).filter { it.visibility == View.VISIBLE }
                assertTrue("$label: the name under the time", r.name.top >= r.time.bottom - 1)
                assertTrue("$label: nothing over its neighbor", (parts - r.time).zipWithNext().plus(r.time to parts[2]).all { (a, b) -> a.right <= b.left })
                assertTrue("$label: inside the row", parts.last().right <= line.width && parts.all { it.top >= 0 && it.bottom <= line.height + 1 })
                assertTrue("$label: the bar under it", r.bar.top >= line.bottom && r.bar.height >= (4 * dp).toInt())
            }
        }
    }
}
