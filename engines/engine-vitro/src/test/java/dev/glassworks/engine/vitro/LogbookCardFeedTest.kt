/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookNode
import dev.glassworks.engine.vitro.cards.LogbookRow
import dev.glassworks.engine.vitro.cards.logbookPath
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the logbook card shows as its stream loads, fails, grows and ages (`ha-logbook`, frontend 20261125.5), #3708 to #3710. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookCardFeedTest {
    private class Sub(val event: (JSONObject, Boolean) -> Unit, val error: (JSONObject?) -> Unit)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = 1_794_499_680_000L
    private val subs = ArrayList<Sub>()
    private val opened = ArrayList<String>()
    private val store = EntityStore().apply {
        putLocal(EntityState("light.accent", "on", mapOf("friendly_name" to "Accent")))
        putLocal(EntityState("lock.front", "locked", mapOf("friendly_name" to "Front door")))
        putLocal(EntityState("select.mode", "eco", mapOf("friendly_name" to "Mode", "options" to listOf("eco", "boost"))))
    }
    private lateinit var ctx: VitroCardContext

    private fun card(entities: String = """["light.accent"]""", options: String = ""): LogbookCardView {
        ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = testTheme(), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { opened += it }, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, event, error -> subs += Sub({ e, _ -> event(e) }, error); {} },
            subscribeWsFresh = { _, event, error -> subs += Sub(event, error); {} },
            now = { now },
        )
        return LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": $entities$options}""")))
    }

    private fun shown(entities: String = """["light.accent"]""", options: String = "", width: Int = 400): LogbookCardView {
        val c = card(entities, options)
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(c, ViewGroup.LayoutParams((width * dp).toInt(), (400 * dp).toInt()))
        idle()
        return c
    }

    private fun idle() = repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun list(v: View) = all(v).filterIsInstance<ListView>().single()
    private fun row(agoSec: Int, state: String = "on", id: String = "light.accent") =
        JSONObject().put("entity_id", id).put("state", state).put("when", now / 1000.0 - agoSec)
    private fun send(vararg rows: JSONObject, first: Boolean = false) = send(rows.toList(), first)
    private fun send(rows: List<JSONObject>, first: Boolean = false) {
        subs.last().event(JSONObject().put("events", JSONArray(rows)), first)
        idle()
    }
    private val none get() = HaText.ui("ui.components.logbook.entries_not_found")
    private val more get() = HaText.ui("ui.dialogs.more_info_control.show_more")

    @Test fun aSpinnerTurnsUntilHomeAssistantAnswers() {
        val c = shown()
        assertEquals(1, all(c).filterIsInstance<HaSpinner>().size)
        assertFalse(none in texts(c))
        send(emptyList(), first = true)
        assertEquals(0, all(c).filterIsInstance<HaSpinner>().size)
        assertTrue(none in texts(c))
        // Home Assistant sends the hours' rows after an empty start.
        send(row(60))
        assertTrue(texts(c).toString(), "On" in texts(c) && none !in texts(c))
    }

    @Test fun aRequestHomeAssistantTurnsDownSaysWhy() {
        val c = shown()
        subs.last().error(null)
        idle()
        assertEquals("no connection yet: still loading", 1, all(c).filterIsInstance<HaSpinner>().size)
        subs.last().error(JSONObject().put("code", "unknown_error").put("message", "Not today"))
        idle()
        assertEquals(listOf(HaText.ui("ui.components.logbook.retrieval_error") + ": Not today"), texts(c))
    }

    @Test fun rowsPastTheHoursGoWhenANewOneComes() {
        val c = shown(options = """, "hours_to_show": 1""")
        send(row(3000, "off"), row(60), first = true)
        assertEquals(2, list(c).count)
        now += 1_200_000
        send(row(5, "off"))
        assertEquals("the first is 70 minutes old", 2, list(c).count)
        assertEquals(2, all(c).filterIsInstance<LogbookRow>().size)
    }

    @Test fun twoThousandRowsStayAndShowMoreOpensTheRest() {
        val c = shown(options = """, "hours_to_show": 48""")
        send((2000 downTo 1).map { row(it * 60) }, first = true)
        assertEquals("all of them, and no line under them", 2000, list(c).count)
        send(row(1, "off"))
        val list = list(c)
        assertEquals("the newest 2,000 and the line", 2001, list.count)
        list.setSelection(2000)
        idle()
        val line = all(c).filterIsInstance<TextView>().single { it.text.toString() == more }
        assertTrue(line.performClick())
        assertEquals(listOf(logbookPath(listOf("light.accent"), now, now - 48 * 3_600_000L)), opened)
        assertTrue(opened.single(), "2026-11-10T16" in opened.single())
    }

    @Test fun onlyTheRowsInViewAreMadeAndTheMinuteLeavesThemBe() {
        val c = shown()
        send((500 downTo 1).map { row(it * 60) }, first = true)
        val rows = all(c).filterIsInstance<LogbookRow>()
        assertTrue("${rows.size} rows for a card of 400 px", rows.size in 5..15)
        now += 180_000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3))
        rows.zip(all(c).filterIsInstance<LogbookRow>()).forEach { (a, b) -> assertSame(a, b) }
        val today = texts(c).first { "·" in it }
        // Past midnight the same day has another word.
        now += 86_400_000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        idle()
        assertTrue(texts(c).toString(), today !in texts(c) && texts(c).any { "Yesterday" in it })
    }

    @Test fun newRowsWaitWhileTheListIsScrolledDown() {
        val c = shown()
        send((100 downTo 1).map { row(it * 60) }, first = true)
        list(c).setSelection(40)
        idle()
        send(row(2, "off"))
        assertEquals("the rows being read stay where they are", 100, list(c).count)
        assertEquals(40, list(c).firstVisiblePosition)
        list(c).setSelection(0)
        idle()
        assertEquals(101, list(c).count)
        assertTrue(texts(c).toString(), "Off" in texts(c))
    }

    @Test fun aNewConnectionStartsOverAtTheTop() {
        val c = shown()
        send((100 downTo 1).map { row(it * 60) }, first = true)
        list(c).setSelection(40)
        idle()
        send((60 downTo 1).map { row(it * 60) }, first = true)
        assertEquals("the hours again, not twice", 60, list(c).count)
        assertEquals(0, list(c).firstVisiblePosition)
        send(row(1, "off"))
        assertEquals("live again", 61, list(c).count)
    }

    @Test fun aCardShownAgainKeepsItsRowsUntilTheNewOnesCome() {
        val c = shown()
        send(row(60), first = true)
        val before = subs.size
        c.visibility = View.GONE
        idle()
        c.visibility = View.VISIBLE
        idle()
        assertEquals("asked again", before + 1, subs.size)
        assertTrue(texts(c).toString(), "On" in texts(c))
        assertEquals(0, all(c).filterIsInstance<HaSpinner>().size)
        send(row(60, "off"), first = true)
        assertTrue(texts(c).toString(), "Off" in texts(c) && "On" !in texts(c))
    }

    @Test fun outsideAGridItsListIs385PxAndScrolls() {
        val c = card()
        val column = android.widget.ScrollView(activity).apply { addView(c, ViewGroup.LayoutParams(600, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(column)
        idle()
        send((100 downTo 1).map { row(it * 60) }, first = true)
        val dp = activity.resources.displayMetrics.density
        assertEquals(385f * dp, list(c).height.toFloat(), 0.5f)
    }

    // ---- What a row says, and its dot ----

    private fun run(domain: String, agoSec: Int = 60, vararg extra: Pair<String, String>) =
        JSONObject().put("entity_id", "$domain.night").put("name", "Good night").put("domain", domain).put("when", now / 1000.0 - agoSec)
            .apply { extra.forEach { (k, v) -> put(k, v) } }

    @Test fun aRunSaysWhatHomeAssistantCallsIt() {
        val c = shown("""["automation.night"]""")
        send(run("automation", extra = arrayOf("message" to "triggered by state of light.accent")), first = true)
        val says = texts(c)
        assertFalse(says.toString(), says.any { "light.accent" in it })
        assertTrue(says.toString(), HaText.ui("ui.components.logbook.automation_triggered").replaceFirstChar { it.uppercaseChar() } in says)
    }

    @Test fun aMessageNamesTheEntityInItInAList() {
        val c = shown("""["light.accent", "lock.front"]""")
        send(JSONObject().put("name", "Hub").put("domain", "hub").put("message", "turned off light.accent early").put("when", now / 1000.0 - 60), first = true)
        // `text-transform: capitalize` is on an inline row's first letter only.
        assertTrue(texts(c).toString(), "turned off Accent early" in texts(c))
    }

    private fun dots(v: View) = all(v).filterIsInstance<LogbookNode>().map { it.color }

    @Test fun aListsDotsHaveTheirStatesColorsAndOneEntitysTheTimelines() {
        val c = shown("""["light.accent", "lock.front", "select.mode"]""")
        send(row(180, "boost", "select.mode"), row(120, "off"), row(60, "unlocked", "lock.front"), first = true)
        fun was(id: String, state: String) = HaStateColor.of(ctx, store[id]!!.copy(state = state)) ?: ctx.theme.secondaryTextColor
        assertEquals(listOf(was("lock.front", "unlocked"), was("light.accent", "off"), was("select.mode", "boost")), dots(c))
        // The timeline's color for a select's state is one of its palette's.
        assertTrue(HaTimelineChart.stateColor(ctx, "select.mode", "boost") != was("select.mode", "boost"))

        val alone = shown("""["lock.front"]""")
        send(row(60, "unlocked", "lock.front"), first = true)
        assertEquals(listOf(HaTimelineChart.stateColor(ctx, "lock.front", "unlocked")), dots(alone))
    }

    @Test fun aSelectsDotIsItsStatesColorAloneToo() {
        val c = shown("""["select.mode"]""")
        send(row(60, "boost", "select.mode"), first = true)
        val want = HaStateColor.of(ctx, store["select.mode"]!!.copy(state = "boost")) ?: ctx.theme.secondaryTextColor
        assertEquals(listOf(want), dots(c))
        assertTrue(want != Color.TRANSPARENT)
    }
}
