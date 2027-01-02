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
import dev.glassworks.engine.vitro.cards.LogbookTimeline
import dev.glassworks.engine.vitro.cards.logbookPath
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaTarget
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import org.junit.Rule

/** What the logbook card shows as its stream loads, fails, grows and ages (`ha-logbook`, frontend 20261125.5), #3708 to #3710. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookCardFeedTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private class Sub(val msg: JSONObject, val event: (JSONObject, Boolean) -> Unit, val error: (JSONObject?) -> Unit)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var now = 1_794_499_680_000L
    private val subs = ArrayList<Sub>()
    private val opened = ArrayList<String>()

    /** What asked for Home Assistant's token for its pictures. */
    private val pictures = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val watched = LinkedHashSet<String>()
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
            subscribeWs = { msg, event, error -> subs += Sub(msg, { e, _ -> event(e) }, error); {} },
            subscribeWsFresh = { msg, event, error -> subs += Sub(msg(), event, error); {} },
            watchEntity = { watched += it },
            callWs = { msg, done -> if (msg.getString("type") == "brands/access_token") pictures += done },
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

    @After fun forgetWords() = HaDisplay.reset()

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
        assertEquals("a button to TalkBack", "android.widget.Button", line.createAccessibilityNodeInfo().className)
        assertTrue(line.performClick())
        assertEquals(listOf(logbookPath(HaTarget(listOf("light.accent")), now, now - 48 * 3_600_000L)), opened)
        assertTrue(opened.single(), "2026-11-10T16" in opened.single())
    }

    @Test fun theLimitCountsMatchingActivityAndShowMoreOpensTheOrdinaryRange() {
        val c = shown(options = """, "hours_to_show": 168, "state_filter": ["on"]""")
        val history = (5000 downTo 1).map { row(it, if (it > 3000) "on" else "off") }
        // As on the socket reader, parse the history before the main thread gets its bounded list.
        val stream = subs.last()
        val first = java.util.concurrent.FutureTask {
            stream.event(JSONObject().put("events", JSONArray(history)), true)
        }
        Thread(first).start()
        first.get(10, java.util.concurrent.TimeUnit.SECONDS)
        idle()
        val timeline = all(c).filterIsInstance<LogbookTimeline>().single()
        val before = timeline.entries
        assertEquals(2000, timeline.list.count)
        assertTrue(before.all { it.state == "on" })
        assertEquals(now / 1000.0 - 3001, before.first().whenSec, 0.0)
        send(row(0, "off"))
        assertSame("no redraw for an excluded event", before, timeline.entries)
        send(row(0, "on"))
        assertEquals(2000, timeline.entries.size)
        assertEquals(now / 1000.0, timeline.entries.first().whenSec, 0.0)
        assertSame("reuse earlier rows", before.first(), timeline.entries[1])
        assertSame(before[1998], timeline.entries.last())
        assertEquals(2001, timeline.list.count)
        timeline.list.setSelection(2000)
        idle()
        assertTrue(all(c).filterIsInstance<TextView>().single { it.text.toString() == more }.performClick())
        assertEquals(listOf(logbookPath(HaTarget(listOf("light.accent")), now, now - 168 * 3_600_000L)), opened)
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

    /** #4060: the pinned date came after every row, and at the top a second time. */
    @Test fun thePinnedDateIsReadBeforeTheRowsAndNeverTwice() {
        val c = shown(options = """, "hours_to_show": 72""")
        send((400 downTo 1).map { row(it * 300) }, first = true)
        val timeline = all(c).filterIsInstance<LogbookTimeline>().single()
        val pinned = all(timeline).filterIsInstance<TextView>().first()
        assertEquals(list(c).id, pinned.accessibilityTraversalBefore)
        assertTrue(list(c).id != View.NO_ID)
        assertEquals("the list's own line says it", View.IMPORTANT_FOR_ACCESSIBILITY_NO, pinned.importantForAccessibility)
        list(c).setSelection(20)
        idle()
        assertEquals("scrolled away", View.IMPORTANT_FOR_ACCESSIBILITY_YES, pinned.importantForAccessibility)
        list(c).setSelection(0)
        idle()
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, pinned.importantForAccessibility)
    }

    /** The minute that comes while the card is hidden for a moment isn't its last: "Today" is still right after midnight. */
    @Test fun aCardHiddenForAMomentAsTheMinuteComesKeepsCountingThem() {
        val c = shown()
        send(row(60), first = true)
        val today = texts(c).first { "·" in it }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(58))
        c.visibility = View.GONE
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        c.visibility = View.VISIBLE
        idle()
        now += 86_400_000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
        idle()
        assertTrue(texts(c).toString(), today !in texts(c) && texts(c).any { "Yesterday" in it })
    }

    @Test fun aScrollPutsTheDateIntoWordsOnceADay() {
        val c = shown(options = """, "hours_to_show": 72""")
        send((400 downTo 1).map { row(it * 300) }, first = true)
        val timeline = all(c).filterIsInstance<LogbookTimeline>().single()
        fun pinned() = all(timeline).filterIsInstance<TextView>().first().text.toString()
        val today = pinned()
        val before = timeline.datesWritten
        for (p in 1..60) { list(c).setSelection(p); idle() }
        assertEquals("one day", before, timeline.datesWritten)
        assertEquals(today, pinned())
        list(c).setSelection(300)
        idle()
        assertEquals("another", before + 1, timeline.datesWritten)
        assertTrue(pinned(), "Yesterday" in pinned())
        // Midnight passes, and the next frame of a scroll says so.
        now += 86_400_000
        list(c).setSelection(301)
        idle()
        assertFalse(pinned(), "Yesterday" in pinned())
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
        org.robolectric.shadows.ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        c.visibility = View.VISIBLE
        idle()
        assertEquals("asked again", before + 1, subs.size)
        assertTrue(texts(c).toString(), "On" in texts(c))
        assertEquals(0, all(c).filterIsInstance<HaSpinner>().size)
        send(row(60, "off"), first = true)
        assertTrue(texts(c).toString(), "Off" in texts(c) && "On" !in texts(c))
    }

    /** #4118 with #3834: the token for the integrations' pictures is asked for again every half hour, but not by a hidden card. */
    @Test fun aHiddenCardAsksForNoPictures() {
        val c = shown()
        val caused = row(60).put("context_event_type", "call_service").put("context_domain", "hue").put("context_service", "pair")
        send(caused, first = true)
        assertEquals(1, pictures.size)
        pictures.single()(true, JSONObject().put("token", "made-up"), null)
        idle()
        c.visibility = View.INVISIBLE
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(31))
        assertEquals("the half hour", 1, pictures.size)
        // An invisible list still lays its rows out.
        list(c).invalidateViews()
        c.requestLayout()
        idle()
        assertEquals("its rows drawn again", 1, pictures.size)
        c.visibility = View.VISIBLE
        idle()
        send(caused, first = true)
        assertEquals("shown again", 2, pictures.size)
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

    @Test fun aCardNextToATallerOneKeepsItsListAt385Px() {
        val c = card()
        val row = HorizontalStackRow(activity, 0).apply {
            // As the stack's builder adds them: as tall as the row.
            addView(c, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(View(activity).apply { minimumHeight = 1000 }, android.widget.LinearLayout.LayoutParams(0, 1000, 1f))
        }
        activity.setContentView(android.widget.ScrollView(activity).apply { addView(row) })
        idle()
        send((100 downTo 1).map { row(it * 60) }, first = true)
        assertEquals("the card is as tall as the row", 1000, c.height)
        assertEquals(385f * activity.resources.displayMetrics.density, list(c).height.toFloat(), 0.5f)
    }

    @Test fun openingAViewAsksForTheRowsOnce() {
        shown()
        assertEquals(1, subs.size)
    }

    @Test fun halfAnHourCounts() {
        val c = shown(options = """, "hours_to_show": 1.5""")
        assertEquals(LogbookCardView.isoMillis(now - 5_400_000), subs.last().msg.getString("start_time"))
        send(row(4000, "off"), first = true)
        now += 60_000
        send(row(1))
        assertEquals("68 minutes old", 2, list(c).count)
    }

    @Test fun aScrollFromBeforeANewStartDoesntHoldItsRows() {
        val c = shown()
        send((100 downTo 1).map { row(it * 60) }, first = true)
        // The new connection's rows are on their way to the main thread when the list scrolls.
        subs.last().event(JSONObject().put("events", JSONArray(listOf(row(60)))), true)
        list(c).setSelection(40)
        val list = list(c)
        list.measure(View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(list.height, View.MeasureSpec.EXACTLY))
        list.layout(list.left, list.top, list.right, list.bottom)
        assertEquals("the setup: it scrolled", 40, list.firstVisiblePosition)
        idle()
        send(row(1, "off"))
        assertEquals("live", 2, list(c).count)
    }

    @Test fun aCardThatIsGoneListensToNothing() {
        val c = shown()
        send(row(60, id = "light.unknown"), first = true)
        assertTrue("light.unknown" in watched)
        assertEquals(1, store.snapshotListenerCount())
        activity.setContentView(View(activity))
        idle()
        assertEquals(0, store.snapshotListenerCount())
        assertFalse(c.isAttachedToWindow)
    }

    // ---- What a row says, and its dot ----

    @Test fun wordsThatComeAfterTheRowsAreReadThen() {
        store.putLocal(EntityState("binary_sensor.motion", "on", mapOf("friendly_name" to "Motion", "device_class" to "motion")))
        val c = shown("""["binary_sensor.motion"]""")
        send(row(60, "on", "binary_sensor.motion"), first = true)
        assertFalse("Spotted" in texts(c))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.binary_sensor.entity_component.motion.state.on", "Spotted")), true, listOf("binary_sensor"))
        store.renotifyAll()
        idle()
        assertTrue(texts(c).toString(), "Spotted" in texts(c))
    }

    @Test fun theEntitiesARowNamesAreAskedForToo() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.far", "en": "Far"}]}"""))
        val c = shown("""["light.accent", "lock.front"]""")
        send(
            JSONObject().put("name", "Hub").put("domain", "hub").put("message", "turned off light.far at 10.30").put("when", now / 1000.0 - 90),
            row(60).put("context_state", "on").put("context_entity_id", "binary_sensor.door"),
            JSONObject().put("name", "Night").put("domain", "automation").put("entity_id", "automation.night").put("message", "triggered by state of sensor.sun")
                .put("source", "state of sensor.sun").put("when", now / 1000.0 - 30), first = true)
        // The row's own light has a state already: asked for all the same, as a dialog may have brought it.
        assertEquals("in the rows only, and no word that's just like an id", setOf("light.far", "binary_sensor.door", "sensor.sun", "automation.night", "light.accent"), watched)
        assertTrue(texts(c).toString(), "turned off light.far at 10.30" in texts(c))
        val icons = all(c).filterIsInstance<MdiIconView>().size
        // Home Assistant answers, once for all of them.
        store.putLocal(EntityState("light.far", "off", mapOf("friendly_name" to "Far")))
        store.putLocal(EntityState("binary_sensor.door", "on", mapOf("friendly_name" to "Door")))
        store.markSnapshot(watched)
        idle()
        assertTrue(texts(c).toString(), "turned off Far at 10.30" in texts(c))
        assertEquals("the light's cause has its badge", icons + 1, all(c).filterIsInstance<MdiIconView>().size)
    }

    @Test fun anEntityThatIsGoneHasADotInAListOnly() {
        store.markSnapshot(emptySet())
        val c = shown("""["light.gone", "automation.gone"]""")
        send(row(60, "on", "light.gone"), JSONObject().put("name", "Gone").put("domain", "automation").put("entity_id", "automation.gone")
            .put("message", "triggered").put("when", now / 1000.0 - 30), first = true)
        assertEquals(listOf(ctx.theme.color("light-blue-color"), ctx.theme.secondaryTextColor), dots(c))
        val alone = shown("""["light.gone"]""")
        send(row(60, "on", "light.gone"), first = true)
        assertEquals(listOf(Color.TRANSPARENT), dots(alone))
    }

    @Test fun aClearedTextIsItsEntitysRow() {
        store.putLocal(EntityState("input_text.note", "", mapOf("friendly_name" to "Note")))
        val c = shown("""["input_text.note", "light.accent"]""")
        send(row(60, "", "input_text.note"), first = true)
        assertEquals(listOf(ctx.theme.secondaryTextColor), dots(c))
    }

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
