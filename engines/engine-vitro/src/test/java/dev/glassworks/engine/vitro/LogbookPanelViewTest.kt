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
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.LogbookGlyphNode
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookFeed
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.RecorderCauses
import dev.glassworks.engine.vitro.panels.RecorderFilterView
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookPanelViewTest {
    private val now = 1_765_382_400_000L
    private val url = "/logbook?entity_id=light.kitchen&back=1"
    private val handedOff = mutableListOf<String>()
    private val moved = mutableListOf<String>()
    private var backs = 0
    private class Sub(val msg: JSONObject, val event: (JSONObject, Boolean) -> Unit, val error: (JSONObject?) -> Unit) {
        var closed = false
    }
    private val subs = mutableListOf<Sub>()

    private var manifests: JSONArray? = null
    private var typeStates: JSONArray? = null

    /** What the panel asked Home Assistant for the state of. */
    private val watched = ArrayList<String>()

    private fun panel(
        path: String = url, wide: Boolean = false, budget: Long = Long.MAX_VALUE, causes: List<String> = emptyList(),
        store: EntityStore = EntityStore(), theme: ResolvedTheme = testTheme(),
        reroute: (String) -> String? = { null }, worker: java.util.concurrent.Executor = java.util.concurrent.Executor { it.run() },
    ): LogbookPanelView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(store = store, now = { now }, watchEntity = { watched += it }, callWs = { msg, done ->
            when (msg.optString("type")) {
                "get_states" -> done(typeStates != null, typeStates, null)
                "frontend/get_translations" -> done(true, JSONObject().put("resources", JSONObject()), null)
                "manifest/list" -> done(manifests != null, manifests, null)
                "entity/source" -> done(true, JSONObject().put("light.kitchen", JSONObject().put("domain", "group")), null)
                "config/entity_registry/list_for_display" -> done(true, JSONObject().put("entities", JSONArray()), null)
                else -> done(false, null, null)
            }
        }, subscribeWsFresh = { message, event, error ->
            val sub = Sub(message(), event, error)
            subs += sub
            ({ sub.closed = true })
        })
        val ctx = testContext(activity, store, theme = theme, session = session, viewIndex = -1)
        val panel = LogbookPanelView(ctx, HistoryQuery.of(path, now).copy(
            filters = dev.glassworks.engine.vitro.panels.RecorderFilters(causes = causes)), { handedOff += it }, { moved += it }, { backs++ }, wide,
            reroute, budget = { budget }, worker = worker)
        activity.setContentView(FrameLayout(activity).apply { addView(panel) })
        settle(panel)
        return panel
    }

    private fun settle(v: View) {
        shadowOf(Looper.getMainLooper()).idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 960)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }.toList()
    private fun list(v: View) = all(v).filterIsInstance<ListView>().single()
    private fun tap(v: View, key: String) = all(v).first { it.contentDescription == HaText.ui(key) }.performClick()
    private fun events(count: Int) = JSONObject().put("events", JSONArray().apply {
        repeat(count) { put(JSONObject().put("when", now / 1000 - count + it).put("entity_id", "light.kitchen").put("state", "on")) }
    })

    @Test
    fun unchangedUsersDoNotDiscardTheLastFilteredChunk() {
        val work = mutableListOf<Runnable>()
        val store = EntityStore()
        val v = panel(store = store, causes = listOf("other"), worker = java.util.concurrent.Executor { work += it })
        subs.single().event(events(1), true)
        work.removeAt(0).run()
        settle(v) // The snapshot has queued its cause filter with the current users.
        store.renotifyAll()
        settle(v)
        work.single().run()
        settle(v)
        assertTrue("the last filtered row renders after a display refresh", all(v).any { it is ListView && it.count == 1 })
    }

    @Test
    fun causesFilterRowsWithoutRestrictingTheStreamToAnEntity() {
        val v = panel(path = "/logbook", causes = listOf("automation"))
        val chunk = events(3)
        chunk.getJSONArray("events").getJSONObject(1)
            .put("context_event_type", "automation_triggered").put("context_name", "Bedtime")
        val sub = subs.single()
        assertTrue(!sub.msg.has("entity_ids"))
        sub.event(chunk, true)
        settle(v)
        assertEquals(1, list(v).count)
    }

    @Test
    fun homeWideHasNoEntityFilterAndEmptyIsPlain() {
        val v = panel("/logbook")
        val sub = subs.single()
        assertEquals("logbook/event_stream", sub.msg.getString("type"))
        assertTrue(!sub.msg.has("entity_ids"))
        sub.event(events(0), true)
        settle(v)
        assertTrue(HaText.ui("ui.components.logbook.entries_not_found") in texts(v))
        assertTrue(HaText.ui("ui.panel.logbook.change_sources") !in texts(v))
    }

    /**
     * The panel opened for an entity the dashboard doesn't have: its state is asked for, also with nothing to list, and the
     * source gets its name and icon as it comes. It stood there by its id, with a circle.
     */
    @Test
    fun aSourceTheDashboardDoesntHaveGetsItsNameOnceItsStateComes() {
        val store = EntityStore()
        val v = panel("/logbook?entity_id=binary_sensor.front_door&start_date=2026-11-11T16%3A00%3A00.000Z&end_date=2026-11-12T16%3A00%3A00.000Z", wide = true, store = store)
        subs.last().event(events(0), true)
        settle(v)
        assertTrue("${texts(v)}", "binary_sensor.front_door" in texts(v))
        assertTrue("$watched", "binary_sensor.front_door" in watched)
        store.putLocal(EntityState("binary_sensor.front_door", "off", mapOf("device_class" to "door", "friendly_name" to "Front Door")))
        settle(v)
        assertTrue("${texts(v)}", "Front Door" in texts(v) && "binary_sensor.front_door" !in texts(v))
    }

    private fun changeSources(panel: View) = all(panel).filterIsInstance<TextView>()
        .single { it.text.toString() == HaText.ui("ui.panel.logbook.change_sources") }

    /** `_openSources` (#1960): the pane that is already there is outlined, for a second and a half. */
    @Test
    fun changeSourcesPointsAtThePaneThatIsOpen() {
        val v = panel(wide = true)
        subs.last().event(events(0), true)
        settle(v)
        if (v.sourcesPaneView == null) {
            changeSources(v).performClick()
            settle(v)
            assertFalse("opening it is enough", v.highlight.shown)
        }
        val pane = v.sourcesPaneView!!
        changeSources(v).performClick()
        assertTrue(v.highlight.shown)
        assertTrue("it stays open", v.sourcesPaneView === pane)
        // The row alone: in a bitmap its parents would leave out its overlay, which a screen's canvas draws.
        val row = pane.parent as View
        val bmp = android.graphics.Bitmap.createBitmap(row.width, row.height, android.graphics.Bitmap.Config.ARGB_8888)
        row.draw(android.graphics.Canvas(bmp))
        val at = android.graphics.Rect(pane.left, pane.top, pane.right, pane.bottom)
        val primary = testTheme().primaryColor
        assertEquals("its start edge", primary, bmp.getPixel(at.left, at.centerY()))
        assertEquals("its end border", primary, bmp.getPixel(at.right, at.centerY()))
        assertTrue("2 px of it", bmp.getPixel(at.left + 2, at.centerY()) != primary)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        assertFalse(v.highlight.shown)
        // Closed before the time is up, it would stand over the results.
        changeSources(v).performClick()
        assertTrue(v.highlight.shown)
        // The chip in its header.
        all(v.sourcesPaneView!!).first { it.hasOnClickListeners() }.performClick()
        assertTrue(v.sourcesPaneView == null)
        assertFalse(v.highlight.shown)
    }

    @Test
    fun changeSourcesUsesTheLightLabelColorAndRespectsTheThemeOverride() {
        fun labelColor(theme: ResolvedTheme): Int {
            val view = panel(theme = theme)
            subs.last().event(events(0), true)
            settle(view)
            return changeSources(view).currentTextColor
        }

        val light = testTheme(dark = false)
        val custom = light.copy(vars = light.vars + ("ha-color-on-primary-normal" to "#123456"))
        assertEquals(0xFF009AC7.toInt(), labelColor(light))
        assertEquals(0xFF123456.toInt(), labelColor(custom))
    }

    @Test
    fun theRangeIsFixedAndAnEmptySelectionOffersChangeSources() {
        val v = panel()
        val sub = subs.single()
        assertEquals("logbook/event_stream", sub.msg.getString("type"))
        assertEquals("light.kitchen", sub.msg.getJSONArray("entity_ids").getString(0))
        assertEquals("2025-12-10T15:00:00.000Z", sub.msg.getString("start_time"))
        assertEquals("2025-12-10T18:00:00.000Z", sub.msg.getString("end_time"))
        sub.event(events(0), true)
        settle(v)
        val change = changeSources(v)
        assertEquals(0xFF37C8FD.toInt(), change.currentTextColor)
        change.performClick()
        assertEquals(listOf(v.shown.path()), handedOff)
    }

    @Test
    fun oldRepliesCannotReplaceTheNextRangeOrReopenItAfterStop() {
        val v = panel()
        val old = subs.single()
        old.event(events(2), true)
        tap(v, "ui.common.next")
        assertTrue(old.closed)
        assertEquals(listOf(v.shown.path()), moved)
        assertTrue(moved.single().startsWith("/logbook?entity_id=light.kitchen&"))
        subs.last().event(events(1), true)
        old.event(events(3), false)
        old.error(null)
        settle(v)
        assertEquals(1, list(v).count)
        tap(v, "ui.common.back")
        assertEquals(1, backs)
        v.stop()
        assertTrue(subs.last().closed)
        subs.last().event(events(5), false)
        settle(v)
        assertTrue(handedOff.isEmpty())
    }

    @Test
    fun wideTimelineVirtualizesWithoutTheCardLimitAndReconnectReplacesIt() {
        val v = panel(wide = true)
        val sub = subs.single()
        sub.event(events(250), true)
        sub.event(events(3), false)
        settle(v)
        assertEquals(253, list(v).count)
        assertTrue(list(v).childCount in 1..30)
        assertTrue(all(v).any { it is LogbookGlyphNode })
        sub.event(events(1), true)
        settle(v)
        assertEquals(1, list(v).count)
        all(list(v)).last { it.hasOnClickListeners() }.performClick()
        assertTrue("the entry's detail, over the panel", org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        assertTrue(handedOff.isEmpty())
    }

    @Test
    fun olderRowsStayPutUntilTheNewestRowComesBackIntoView() {
        val v = panel()
        val stream = subs.single()
        stream.event(events(150), true)
        settle(v)
        val rows = list(v)
        rows.scrollListBy(rows.height / 2)
        val first = rows.firstVisiblePosition
        assertTrue(first > 0)
        val reading = rows.adapter.getItem(first)
        for (seconds in listOf(0L, -1L)) {
            stream.event(eventsAgo(seconds), false)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(150, rows.count)
            assertEquals(first, rows.firstVisiblePosition)
            assertEquals(reading, rows.adapter.getItem(first))
        }
        rows.scrollListBy(-rows.height)
        settle(v)
        assertEquals(152, rows.count)
        assertEquals(0, rows.firstVisiblePosition)
        assertEquals(reading, rows.adapter.getItem(first + 2))
    }

    @Test
    fun aReconnectDropsHeldActivityEvenWithACauseFilter() {
        val v = panel(wide = true, causes = listOf("other"))
        val stream = subs.single()
        stream.event(events(100), true)
        settle(v)
        list(v).scrollListBy(list(v).height / 2)
        assertTrue(list(v).firstVisiblePosition > 0)
        stream.event(eventsAgo(0), false)
        settle(v)
        assertEquals(100, list(v).count)
        stream.event(events(2), true)
        settle(v)
        settle(v)
        assertEquals(2, list(v).count)
        assertEquals(0, list(v).firstVisiblePosition)
    }

    @Test
    fun reconnectDiscardsAPostedSnapshotBeforeTheNewWorkerRuns() {
        val work = mutableListOf<Runnable>()
        val v = panel(worker = java.util.concurrent.Executor { work += it })
        val sub = subs.single()
        sub.event(events(3), true)
        work.removeAt(0).run() // Posted to the main thread, which has not drawn it yet.
        sub.event(events(1), true)
        settle(v)
        assertTrue("the old connection must not draw", all(v).none { it is ListView })
        work.single().run()
        settle(v)
        assertEquals(1, list(v).count)
    }

    @Test
    fun reconnectDiscardsAFilteredResultBeforeTheNewWorkerRuns() {
        val work = mutableListOf<Runnable>()
        val v = panel(causes = listOf("other"), worker = java.util.concurrent.Executor { work += it })
        val sub = subs.single()
        sub.event(events(3), true)
        work.removeAt(0).run()
        settle(v)
        work.removeAt(0).run() // The old connection's cause filter posted its result.
        sub.event(events(1), true)
        settle(v)
        assertTrue("the old filtered rows must not draw", all(v).none { it is ListView })
        work.removeAt(0).run()
        settle(v)
        work.single().run()
        settle(v)
        assertEquals(1, list(v).count)
    }

    @Test
    fun reconnectDiscardsAQueuedOverBudgetHandoff() {
        val v = panel(budget = LogbookFeed.BYTES_PER_ROW)
        val sub = subs.single()
        sub.event(events(2), true)
        sub.event(events(1), true) // Reconnected before the main thread took the handoff.
        settle(v)
        assertTrue("the new stream stays native", handedOff.isEmpty())
        assertTrue(!sub.closed)
        assertEquals(1, list(v).count)
        sub.event(events(1), false)
        settle(v)
        assertEquals("the new stream still enforces its budget", listOf(v.shown.path()), handedOff)
    }

    @Test
    fun aCompletedSnapshotCannotRepopulateTheListAfterStop() {
        val v = panel()
        subs.single().event(events(1), true)
        v.stop()
        settle(v)
        assertTrue(all(v).none { it is ListView })
    }

    @Test
    fun overBudgetDropsTheListAndHandsTheCurrentRangeToHaOnce() {
        val v = panel(budget = LogbookFeed.BYTES_PER_ROW)
        val sub = subs.single()
        sub.event(events(1), true)
        settle(v)
        assertEquals(1, list(v).count)
        sub.event(events(1), false)
        sub.event(events(1), false)
        settle(v)
        assertTrue(sub.closed)
        assertTrue(all(v).none { it is ListView })
        assertEquals(listOf(v.shown.path()), handedOff)
    }

    @Test
    fun typeSelectionPreservesTheActivityCauseAndTheOriginalTargets() {
        typeStates = JSONArray("""[{"entity_id":"light.kitchen","attributes":{}},{"entity_id":"sensor.office","attributes":{}}]""")
        val v = panel(wide = true, causes = listOf("automation"))
        subs.single().event(events(1), true)
        settle(v)
        var write: JSONObject? = null
        v.saveSources = { edit, done ->
            write = edit.patch
            done(dev.glassworks.engine.vitro.panels.RecorderPreferences.parse(edit.patch))
        }
        tap(v, "ui.components.filter-entity-types.caption")
        settle(v)
        assertTrue(handedOff.isEmpty())
        all(v).single { it.tag == "sensor" }.performClick()
        settle(v)
        val saved = JSONObject(write!!.getString("logbookSourceFilters"))
        assertEquals("sensor", saved.getJSONArray("types").getString(0))
        assertEquals("automation", saved.getJSONArray("causes").getString(0))
        assertEquals(listOf("light.kitchen"), v.shown.entityIds)
        assertTrue(moved.isEmpty())
        assertTrue(handedOff.isEmpty())
    }

    /**
     * #2285: the wide panel's time (`.time`, a flex column centering its one 19.2 px line) sits on the baseline GeckoView
     * centers it on, halving in app units and drawing it on the nearest device px, not on Android's floored center: a
     * device px above HA's at 1.5 (logbook-panel-stored-integrations-dark, wide: ink 323.2 against 324.2).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aTimelineRowsTimeSitsOnGeckosCenteredBaseline() {
        val v = panel(wide = true)
        subs.single().event(events(1), true)
        settle(v)
        val row = all(list(v)).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().first()
        val time = row.getChildAt(0) as TextView
        val dp = row.resources.displayMetrics.density
        assertEquals(1.5f, dp)
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        val expected = snap.centeredBaseline(0, snap.au(row.height.toFloat(), dp), snap.lineAu(time.paint, dp), time.paint, dp)
        assertEquals("the time's baseline in its ${row.height} px row", expected, time.top + time.baseline)
        assertEquals("a 72 CSS px row", 108, row.height)
        assertEquals("Gecko's baseline in it, as the device strips have it", 60, time.top + time.baseline)
    }

    /** Events [secondsAgo] before now, oldest first, as HA streams them. */
    private fun eventsAgo(vararg secondsAgo: Long) = JSONObject().put("events", JSONArray().apply {
        secondsAgo.sortedDescending().forEach { put(JSONObject().put("when", now / 1000 - it).put("entity_id", "light.kitchen").put("state", "on")) }
    })

    @Test fun wideActivitySnapsTheWholeStackAndSourcesEdgeOnce() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w1080dp-h720dp-land-${dpi}dpi")
            val v = panel(path = "/logbook", wide = true)
            subs.last().event(eventsAgo(100, 200), true)
            shadowOf(Looper.getMainLooper()).idle()
            val width = Math.round(1080f * dpi / 160)
            val height = Math.round(720f * dpi / 160)
            v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, width, height)
            val per = Math.round(60f * 160 / dpi)
            fun snap(au: Int) = (au + per / 2) / per
            fun top(view: View) = dev.glassworks.engine.vitro.cards.GeckoSnap.topIn(view, v)
            val bars = 2 * 56 * 60
            val day = 16 * 60 + 14 * 96 // 16px padding, one 1.6em line
            val items = items(v)
            val pane = all(v).filterIsInstance<dev.glassworks.engine.vitro.panels.SourcesPaneView>().single()
            val divider = (pane.parent as ViewGroup).getChildAt(1)
            assertEquals("bar at $dpi", snap(bars), top(v.toolbarChromeView) + v.toolbarChromeView.height)
            assertEquals("divider at $dpi", snap(340 * 60), divider.right)
            // The date starts the item. Its TextView moves inside that track to snap the baseline.
            val date = items[0].getChildAt(0) as dev.glassworks.engine.vitro.cards.LogbookDate
            assertEquals("day at $dpi", snap(bars), top(items[0]))
            val baseline = dev.glassworks.engine.vitro.cards.GeckoSnap.baselineInLine(date.paint, 14 * 96, dpi / 160f)
            assertEquals("date baseline at $dpi", snap(bars + 16 * 60 + baseline), top(date) + date.baseline)
            assertEquals("first at $dpi", snap(bars + day), top(items[0].getChildAt(1)))
            assertEquals("second at $dpi", snap(bars + day + 72 * 60), top(items[1].getChildAt(0)))
        }
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-213dpi")
    fun wideActivityKeepsTheDayAndRowFractionsAtFourThirds() {
        val v = panel(path = "/logbook", wide = true)
        subs.single().event(eventsAgo(100, 200, 86_400 + 100), true)
        settle(v)
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        val rows = all(list(v)).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().toList()
        // GeckoView's logbook-panel-light at 213 dpi. The second day adds a second 38.4 CSS px header.
        assertEquals(listOf(254, 350, 497), rows.map {
            val time = it.centered!!
            snap.topIn(time, v) + time.baseline
        })
        assertEquals(listOf(201, 297, 444), rows.map { snap.topIn(it, v) })
        assertEquals(453, list(v).let { v.width - it.width })
    }

    private fun items(v: View) = list(v).let { l -> (0 until l.childCount).map { l.getChildAt(it) as dev.glassworks.engine.vitro.cards.LogbookItem } }

    /**
     * #2285: each item of the wide list starts where the exact heights above it end, as lit-virtualizer stacks them, not
     * at the whole px the ListView sums. A day's 38.4 CSS px header is 57.6 device px at 1.5, so the first day's two
     * items end 0.4 px above the whole px the list puts the second day at, and that day's header is 57 px where whole px
     * made it 58: its row a px higher, where HA has it (logbook-panel-light, wide: the second day a px low).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aSecondDaysItemStartsWhereTheExactHeightsAboveItEnd() {
        val v = panel(wide = true)
        subs.single().event(eventsAgo(100, 200, 86_400 + 100), true)
        settle(v)
        val items = items(v)
        assertEquals(3, items.size)
        val header = items[0].getChildAt(0) as dev.glassworks.engine.vitro.cards.LogbookDate
        assertEquals("a day header, 38.4 CSS px", 57.6f, header.fractionalHeight(), 0.001f)
        var exact = 0f
        for ((i, item) in items.withIndex()) {
            assertEquals("item $i's fraction: the exact heights above it, less its whole px", exact - (item.top - items[0].top), item.fraction, 0.001f)
            exact += (0 until item.childCount).sumOf { c ->
                val child = item.getChildAt(c)
                ((child as? dev.glassworks.engine.vitro.cards.FractionalHeight)?.fractionalHeight() ?: child.height.toFloat()).toDouble()
            }.toFloat()
        }
        assertEquals("the second day's item, 0.4 px over its whole px", -0.4f, items[2].fraction, 0.001f)
        assertEquals("the first day's header", 58, items[0].getChildAt(0).height)
        assertEquals("the second day's header, from 0.4 px up", 57, items[2].getChildAt(0).height)
        assertEquals("its row right under it", 57, items[2].getChildAt(1).top)
        assertTrue("stacked in the pass that bound it, none asked for again", items.none { it.isLayoutRequested } && !list(v).isLayoutRequested)
    }

    /**
     * #3038: the narrow list stacks its items from their exact tops too. A row of one line and the time is 54.4 CSS px
     * with its border, so the 60 px minimum: 90 device px. Under the first day's 57.6 px header, the second item starts
     * 0.4 px over its px, the second day's too, and that day's header is 57 px (logbook-panel-entity-narrow: its second
     * day's header and row a px low).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theNarrowListStacksFromItsRowsExactHeights() {
        val v = panel(wide = false)
        subs.single().event(eventsAgo(100, 200, 86_400 + 100), true)
        settle(v)
        val items = items(v)
        assertEquals(3, items.size)
        val rows = items.map { all(it).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single() }
        assertEquals("each row's track, 60 CSS px", listOf(90f, 90f, 90f), rows.map { it.fractionalHeight() })
        assertEquals("each item's fraction", listOf(0f, -0.4f, -0.4f), items.map { Math.round(it.fraction * 1000) / 1000f })
        assertEquals("each day's header", listOf(58, 57), items.filter { it.childCount > 1 }.map { it.getChildAt(0).height })
    }

    /**
     * #3038: a list row with the cause on its own line is as tall as GeckoView's track: 8 + 22.4 + 4 + 12 (the time
     * chip, `line-height: 1`) + 4 + 19.2 + 8 CSS px, 116.4 device px at 1.5, and the border Gecko draws a whole device
     * px under all but a day's last row (the device dump's Kitchen row: 78.27 CSS px).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aListRowWithItsCauseLineIsAsTallAsGeckosTrack() {
        val v = panel(wide = false)
        val chunk = eventsAgo(100, 200)
        for (i in 0 until 2) chunk.getJSONArray("events").getJSONObject(i)
            .put("context_event_type", "automation_triggered").put("context_name", "Bedtime")
        subs.single().event(chunk, true)
        settle(v)
        val rows = items(v).map { all(it).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single() }
        assertEquals("with its border, then a day's last row", listOf(117.4f, 116.4f), rows.map { Math.round(it.fractionalHeight() * 100) / 100f })
        assertEquals("the second item on a whole px: 57.6 + 117.4", 0f, items(v)[1].fraction, 0.001f)
        assertEquals("the first item's height", 175, items(v)[0].height)
    }

    /**
     * #3114 review: the track's lines are the ones drawn, 1.6 times the CSS size in dp at the theme's font scale, not
     * the paint's sp size. At 1.25: 8 + 28 + 4 + 15 (the time chip) + 8 = 63 CSS px, 94.5 device px, and the border's
     * 1 device px over all but a day's last row; the row holds what it draws.
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aListRowAtTheThemesFontScaleIsAsTallAsItsDrawnLines() {
        val v = panel(wide = false, theme = testTheme().copy(fontScale = 1.25f))
        subs.single().event(eventsAgo(100, 200), true)
        settle(v)
        val rows = items(v).map { all(it).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single() }
        assertEquals("with its border, then a day's last row", listOf(95.5f, 94.5f), rows.map { Math.round(it.fractionalHeight() * 100) / 100f })
        for (row in rows) {
            val texts = all(row).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.toList()
            assertTrue("the setup: its two lines", texts.size >= 3)
            for (t in texts) assertTrue("“${t.text}” (${t.top} to ${t.bottom}) is within its ${row.height} px", t.top >= 0 && t.bottom <= row.height)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun listTextFollowsTheDashboardScale() = checkActivityText(wide = false, scale = 1.25f)

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun timelineTextFollowsTheDashboardScale() = checkActivityText(wide = true, scale = 1.25f)

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun androidFontScaleDoesNotResizeActivityText() {
        val previous = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(1.3f)
            checkActivityText(wide = false, scale = 1f)
        } finally {
            RuntimeEnvironment.setFontScale(previous)
        }
    }

    private fun checkActivityText(wide: Boolean, scale: Float) {
        val v = panel(wide = wide, theme = testTheme().copy(fontScale = scale))
        val chunk = eventsAgo(100)
        chunk.getJSONArray("events").getJSONObject(0)
            .put("context_event_type", "automation_triggered").put("context_name", "Bedtime")
        subs.single().event(chunk, true)
        settle(v)
        val item = items(v).single()
        val header = item.getChildAt(0) as TextView
        val row = all(item).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val labels = all(row).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.toList()
        val primary = 14f * 1.5f * scale
        val secondary = 12f * 1.5f * scale
        assertEquals("day header", primary, header.textSize, 0.001f)
        val expected = if (wide) listOf(secondary, primary, secondary) else listOf(primary, primary, secondary, secondary)
        assertEquals("row text sizes", expected, labels.map { it.textSize })
        if (wide) {
            // The 70 px column centers in 72 px. The cause starts at 1 + 8 + 28 + 2 CSS px.
            row.placeAt(0f, 0)
            val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
            val cause = labels.last()
            val baseline = snap.snap(39 * 60 + snap.baselineInLine(cause.paint, 24 * 60, 1.5f), 1.5f)
            assertEquals("cause baseline", baseline, snap.topIn(cause, row) + cause.baseline)
        }
    }

    /** #3114 review: at 2.0, `.body`'s 1 px border is 2 device px; the cause line's row is 78.6 CSS px, 157.2 device px. */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-xhdpi")
    fun aListRowAtXhdpiCountsItsTwoPxBorder() {
        val v = panel(wide = false)
        val chunk = eventsAgo(100, 200)
        for (i in 0 until 2) chunk.getJSONArray("events").getJSONObject(i)
            .put("context_event_type", "automation_triggered").put("context_name", "Bedtime")
        subs.single().event(chunk, true)
        settle(v)
        val rows = items(v).map { all(it).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single() }
        assertEquals(2f, rows[0].resources.displayMetrics.density)
        assertEquals("with its border, then a day's last row", listOf(157.2f, 155.2f), rows.map { Math.round(it.fractionalHeight() * 100) / 100f })
    }

    /**
     * #3038: a list row puts its lines and its chevron where GeckoView does from its exact top: each text's baseline on
     * the device px nearest it, the chevron centered in `.body` above the border on the px nearest its top. From 0.4 px
     * over its px, the first line and the time a px higher than from the px.
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aListRowPutsItsLinesAndChevronWhereGeckoDoesFromItsExactTop() {
        val v = panel(wide = false)
        subs.single().event(eventsAgo(100, 200), true)
        settle(v)
        val row = all(items(v).first()).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val dp = row.resources.displayMetrics.density
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        val texts = all(row).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.toList()
        val subject = texts.first()
        val time = texts.last()
        val chevron = all(row).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().last()
        fun baseline(t: TextView) = snap.topIn(t, row) + t.baseline
        for (fraction in listOf(0f, -0.4f, 0.2f)) {
            row.placeAt(row.top + fraction, row.top)
            val top = snap.au(fraction, dp)
            val line = snap.lineAu(subject.paint, dp)
            assertEquals("the first line from $fraction", snap.snap(top + 480 + snap.baselineInLine(subject.paint, line, dp), dp), baseline(subject))
            val chip = Math.round(time.paint.textSize * snap.perPx(dp))
            val timeTop = top + 480 + line + 240
            assertEquals("the time from $fraction", snap.snap(timeTop + snap.baselineInLine(time.paint, chip, dp), dp), baseline(time))
            assertEquals("the chevron from $fraction", snap.centeredTop(top, 3600 - snap.perPx(dp), chevron.height, dp), snap.topIn(chevron, row))
        }
        row.placeAt(row.top.toFloat(), row.top)
        val whole = listOf(baseline(subject), baseline(time))
        row.placeAt(row.top - 0.4f, row.top)
        assertEquals("a px higher from 0.4 px over the px", whole.map { it - 1 }, listOf(baseline(subject), baseline(time)))
    }

    /**
     * #3039: a day's header puts its text on the baseline GeckoView snaps from its exact top: in the wide timeline, the
     * second day's item starts 0.4 px over its px, and its header's text a px higher than its whole-px line put it (the
     * device run's GeckoView dump: HA's line at 465.6 device px, its baseline at 489; Vitro's at 490).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aSecondDaysHeaderSitsOnGeckosBaselineFromItsExactTop() {
        val v = panel(wide = true)
        subs.single().event(eventsAgo(100, 200, 86_400 + 100), true)
        settle(v)
        val items = items(v)
        val first = items[0].getChildAt(0) as dev.glassworks.engine.vitro.cards.LogbookDate
        val second = items[2].getChildAt(0) as dev.glassworks.engine.vitro.cards.LogbookDate
        assertEquals(-0.4f, items[2].fraction, 0.001f)
        val dp = second.resources.displayMetrics.density
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        fun expected(h: TextView, fraction: Float) =
            snap.snap(snap.au(fraction, dp) + 960 + snap.baselineInLine(h.paint, snap.au(22.4f * dp, dp), dp), dp)
        assertEquals("the first day's header, from its px", expected(first, 0f), first.top + first.baseline)
        assertEquals("the second day's, from 0.4 px over its px", expected(second, -0.4f), second.top + second.baseline)
        assertEquals("a px over the first's", first.top + first.baseline - 1, second.top + second.baseline)
    }

    /**
     * #2285: an item stacks from the fraction the list gives it in the very measure that follows, so a list that binds
     * an item as it scrolls lays it out once: 57.6 px from 0.4 px over its px is 57.
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun anItemStacksFromItsFractionInTheMeasureAfterIt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        class Exact(private val h: Float) : View(activity), dev.glassworks.engine.vitro.cards.FractionalHeight {
            override fun fractionalHeight() = h
        }
        val item = dev.glassworks.engine.vitro.cards.LogbookItem(activity)
        item.addView(Exact(57.6f), android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        item.addView(Exact(108f), android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        item.fraction = -0.4f
        item.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals("the header from 0.4 px over the item's px", 57, item.getChildAt(0).measuredHeight)
        assertEquals(165, item.measuredHeight)
        assertEquals("the next item's fraction", 0.2f, item.nextFraction, 0.001f)
    }

    /**
     * #2285: a row whose exact top is a fraction under its px centers its time from there, as GeckoView snaps it on the
     * page; nothing else in the row or its item moves. In a row of an odd px count, 109 here, any part of a px above its
     * top puts Gecko's baseline a px higher.
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aRowAtAFractionalTopCentersItsTimeFromIt() {
        val v = panel(wide = true)
        subs.single().event(events(1), true)
        settle(v)
        val item = items(v).single()
        val row = all(item).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val time = row.getChildAt(0) as TextView
        val dp = row.resources.displayMetrics.density
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        row.layout(row.left, row.top, row.right, row.top + 109)
        fun others() = all(item).filter { it !== time && (it.parent === row || it.parent === item) }.map { it.top }.toList()
        row.placeAt(row.top.toFloat(), row.top)
        val whole = time.top + time.baseline
        val kept = others()
        row.placeAt(row.top - 0.4f, row.top)
        val expected = snap.centeredBaseline(snap.au(-0.4f, dp), snap.au(109f, dp), snap.lineAu(time.paint, dp), time.paint, dp)
        assertEquals("the time from 0.4 px above the row's px", expected, time.top + time.baseline)
        assertEquals("a px higher than from the px itself", whole - 1, time.top + time.baseline)
        assertEquals("the header, the node and the body keep their tops", kept, others())
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun focusingTheVisibleIntegrationSearchKeepsTheSourcesScrollPosition() {
        manifests = JSONArray("""[{"domain":"group","name":"Group"}]""")
        val v = panel("/logbook?entity_id=light.kitchen%2Clight.desk", wide = true)
        dev.glassworks.engine.vitro.parity.pinPanelViewport(v, 1440, 720)
        subs.single().event(events(1), true)
        fun layout() {
            shadowOf(Looper.getMainLooper()).idle()
            v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 1440, 720)
        }
        layout()
        tap(v, "ui.panel.config.integrations.caption")
        layout()
        val pane = all(v).filterIsInstance<dev.glassworks.engine.vitro.panels.SourcesPaneView>().single()
        val field = all(pane).filterIsInstance<android.widget.EditText>().single()
        field.requestFocus()
        field.setText("grou")
        layout()
        assertTrue(field.hasFocus())
        assertEquals(0, pane.state.scrollY)
        field.clearFocus()
        layout()
        assertFalse(field.hasFocus())
        assertEquals(0, pane.state.scrollY)
    }

    @Test
    fun choosingAnIntegrationRetainsActivityCausesAndRemovingItDropsTheKey() {
        manifests = JSONArray("""[{"domain":"group","name":"Group"}]""")
        val v = panel(wide = true, causes = listOf("script"))
        subs.single().event(events(1), true)
        settle(v)
        val saved = mutableListOf<JSONObject>()
        v.saveSources = { edit, done ->
            saved += JSONObject(edit.patch.getString("logbookSourceFilters"))
            done(dev.glassworks.engine.vitro.panels.RecorderPreferences.parse(edit.patch))
        }
        tap(v, "ui.panel.config.integrations.caption")
        settle(v)
        repeat(2) {
            all(v).single { it.tag == "group" }.performClick()
            settle(v)
            subs.last().event(events(1), true)
            settle(v)
        }
        assertEquals("group", saved.first().getJSONArray("integrations").getString(0))
        assertEquals(2, saved.size)
        assertTrue(!saved.last().has("integrations"))
        assertTrue(saved.all { it.getJSONArray("causes").getString(0) == "script" })
        assertTrue(handedOff.isEmpty())
    }

    private val causeCaption = "ui.components.logbook.cause_filter.caption"

    private fun causeRows(v: View) = all(v).filterIsInstance<RecorderFilterView>()
        .flatMap { all(it) }.filter { it.tag is String && it.createAccessibilityNodeInfo().isCheckable }.toList()

    @Test
    fun causeNamesUseTheFullEntityNameWhenTheRegistryLinksADisplayPart() {
        try {
            HaDisplay.applyDevices(JSONArray("""[{"id":"example","name":"Alex"}]"""))
            HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"person.example","di":"example","en":"Sample","np":"device"}]}"""))
            val person = EntityState("person.example", "home", mapOf("user_id" to "example", "friendly_name" to "Fallback"))
            val rows = RecorderCauses(listOf(person), Locale.ENGLISH).rows("", emptySet())
            assertEquals("Alex Sample", rows.first().label)
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun causesListLinkedPeopleThenGroupsWithoutSearchAndFollowsPersonChanges() {
        val store = EntityStore()
        fun person(id: String, name: String, user: String?) {
            store.putLocal(EntityState("person.$id", "home", mapOf("friendly_name" to name, "user_id" to user)))
        }
        person("sam", "Sam Sample", "sample")
        person("alex", "Alex Example", "example")
        person("guest", "Guest", null)
        val v = panel(wide = true, causes = listOf("user/example", "automation"), store = store)
        subs.single().event(events(1), true)
        settle(v)
        v.saveSources = { _, _ -> error("Opening the list must not write") }
        val listeners = store.anyListenerCount()
        tap(v, causeCaption)
        settle(v)
        assertTrue(handedOff.isEmpty())
        assertTrue(all(v).none { it is android.widget.EditText })
        fun keys() = causeRows(v).map { it.tag }
        assertEquals(listOf("user/example", "user/sample", "automation", "script", "integration", "other"), keys())
        val rows = causeRows(v)
        assertEquals(listOf("Alex Example", "Sam Sample"), rows.take(2).map { it.contentDescription })
        assertTrue("AE" in texts(rows.first()))
        assertEquals(listOf(true, false, true, false, false, false), rows.map { it.createAccessibilityNodeInfo().isChecked })
        person("sam", "Sam Sample", null)
        settle(v)
        assertEquals(listOf("user/example", "automation", "script", "integration", "other"), keys())
        tap(v, causeCaption)
        settle(v)
        assertEquals(listeners, store.anyListenerCount())
    }

    @Test
    fun causeCommandsKeepTheOtherFiltersAndDropTheLastCauseKey() {
        typeStates = JSONArray("""[{"entity_id":"light.kitchen","attributes":{}}]""")
        manifests = JSONArray("""[{"domain":"group","name":"Group"}]""")
        val v = panel(wide = true)
        val saved = mutableListOf<JSONObject>()
        v.saveSources = { edit, done ->
            assertEquals(setOf("logbookSourceFilters"), edit.patch.keys().asSequence().toSet())
            saved += JSONObject(edit.patch.getString("logbookSourceFilters"))
            done(RecorderPreferences.parse(edit.patch))
        }
        fun ready() {
            settle(v)
            subs.last().event(events(1), true)
            settle(v)
        }
        ready()
        for ((caption, key) in listOf("ui.components.filter-entity-types.caption" to "light",
            "ui.panel.config.integrations.caption" to "group")) {
            tap(v, caption)
            settle(v)
            all(v).single { it.tag == key }.performClick()
            ready()
        }
        tap(v, causeCaption)
        settle(v)
        assertTrue(handedOff.isEmpty())
        assertEquals(2, saved.size)
        for (key in listOf("script", "automation", "script", "automation")) {
            causeRows(v).single { it.tag == key }.performClick()
            ready()
            assertEquals("group", saved.last().getJSONArray("integrations").getString(0))
            assertEquals("light", saved.last().getJSONArray("types").getString(0))
            assertEquals(listOf("light.kitchen"), v.shown.entityIds)
        }
        assertEquals(6, saved.size)
        assertEquals("""["script","automation"]""", saved[3].getJSONArray("causes").toString())
        assertEquals("""["automation"]""", saved[4].getJSONArray("causes").toString())
        assertFalse(saved.last().has("causes"))
        assertTrue(moved.isEmpty() && handedOff.isEmpty())
    }

    @Test
    fun missingTypeStatesAndIntegrationManifestsGoToHa() {
        val v = panel(wide = true)
        tap(v, "ui.components.filter-entity-types.caption")
        settle(v)
        tap(v, "ui.panel.config.integrations.caption")
        settle(v)
        assertEquals(List(2) { v.shown.path() }, handedOff)
    }

    @Test
    fun clearingTheLastEntityRechecksTheWholeHomeRangeBeforeSubscribing() {
        val v = panel("/logbook?entity_id=light.kitchen&start_date=2025-12-01&end_date=2025-12-10", wide = true,
            reroute = { path -> if ("entity_id" !in path) "whole home over a day" else null })
        v.saveSources = { change, done ->
            assertEquals("{}", change.patch.getString("logbookSourceFilters"))
            assertEquals("{}", change.patch.getString("logbookPickedValue"))
            done(RecorderPreferences.parse(change.patch))
        }
        tap(v, "ui.components.subpage-data-table.clear_filter")
        assertEquals(1, subs.size)
        assertTrue(handedOff.single().startsWith("/logbook?start_date="))
    }

    @Test
    fun queuedEventsCountAgainstTheBudgetBeforeParsingStarts() {
        val pending = mutableListOf<Runnable>()
        val v = panel(budget = LogbookFeed.BYTES_PER_ROW, worker = java.util.concurrent.Executor { pending += it })
        val sub = subs.single()
        sub.event(events(1), true)
        sub.event(events(1), false)
        sub.event(events(1), false)
        settle(v)
        assertEquals(1, pending.size)
        assertTrue(sub.closed)
        assertEquals(listOf(v.shown.path()), handedOff)
        pending.single().run()
        settle(v)
        assertTrue(all(v).none { it is ListView })
    }

    @Test
    fun aQueuedMessageFromTheOldRangeCannotTriggerAnOverBudgetHandoff() {
        val pending = mutableListOf<Runnable>()
        val v = panel(budget = LogbookFeed.BYTES_PER_ROW, worker = java.util.concurrent.Executor { pending += it })
        subs.single().event(events(10), true)
        tap(v, "ui.common.next")
        subs.last().event(events(1), true)
        pending.forEach { it.run() }
        settle(v)
        assertTrue(handedOff.isEmpty())
        assertEquals(1, list(v).count)
    }

    @Test
    fun aRefusedRangeShowsTheRecorderError() {
        val v = panel()
        subs.single().error(JSONObject().put("message", "Recorder offline"))
        settle(v)
        assertTrue(texts(v).any { it.endsWith("Recorder offline") })
    }

    @Test
    fun theSourcesStayEnabledDuringLoadingAndTheOverflowMenuOpensHa() {
        val v = panel()
        all(v).filterIsInstance<TextView>().single { it.text.toString().contains("Sources") }.let { (it.parent as View).performClick() }
        assertEquals(listOf(v.shown.path()), handedOff)
        tap(v, "ui.common.menu")
        assertEquals(2, handedOff.size)
    }

    /**
     * #3044: the wide timeline's arrow between name and state takes HA's `--disabled-color` (`ha-logbook-entry.ts`
     * `.arrow`: `color: var(--disabled-color)`), not the darker/brighter fallback text color.
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aTimelineRowsArrowUsesTheThemesDisabledColor() {
        val custom = dev.glassworks.engine.vitro.theme.ThemeCatalog(
            defaultTheme = "custom",
            themes = mapOf("custom" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                base = mapOf("disabled-color" to "#2266aa"),
            )),
        )
        val cases = listOf(
            Triple(testTheme(dark = false), "#bdbdbd", 189),
            Triple(testTheme(dark = true), "#464646", 70),
            Triple(testTheme(dark = false, catalog = custom, name = "custom"), "#2266aa", 0x22),
        )
        for ((theme, expectedHex, expectedRed) in cases) {
            subs.clear()
            val v = panel(wide = true, theme = theme)
            subs.single().event(events(1), true)
            settle(v)
            val primary = all(list(v)).filterIsInstance<TextView>().first { it.text.toString().contains("\u2192") }
            val bg = if (theme.dark) 0xFF111111.toInt() else 0xFFFAFAFA.toInt()
            val bmp = android.graphics.Bitmap.createBitmap(primary.width.coerceAtLeast(1), primary.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            canvas.drawColor(bg)
            primary.draw(canvas)
            val arrowIdx = primary.text.toString().indexOf('\u2192')
            val x0 = primary.layout.getPrimaryHorizontal(arrowIdx).toInt().coerceIn(0, bmp.width - 1)
            val x1 = primary.layout.getPrimaryHorizontal(arrowIdx + 1).toInt().coerceIn(x0 + 1, bmp.width)
            var peak = if (theme.dark) 0 else 255
            for (y in 0 until bmp.height) for (x in x0 until x1) {
                val r = android.graphics.Color.red(bmp.getPixel(x, y))
                if (theme.dark) { if (r > peak) peak = r } else { if (r < peak) peak = r }
            }
            assertEquals("theme=${theme.name} dark=${theme.dark} disabled-color in theme.vars", expectedHex, theme.vars["disabled-color"])
            assertEquals("theme=${theme.name} dark=${theme.dark} rendered arrow red channel", expectedRed, peak)
        }
    }

    /**
     * #3024: on the wide timeline, a two-line row (`!lastOfDay`) centers its body in `.body` less its `1px` bottom
     * border using unrounded line boxes and snaps each line baseline with [dev.glassworks.engine.vitro.cards.GeckoSnap],
     * matching GeckoView. A one-line `lastOfDay` row stays where it is. The arrow stays regular weight at
     * `--disabled-color` with 2 CSS px padding (#3044).
     */
    @Test
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun aTwoLineTimelineRowAlignsBothLinesAndArrowWithGecko() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
            putLocal(EntityState("binary_sensor.front_door", "off", mapOf("device_class" to "door", "friendly_name" to "Front Door")))
        }
        val theme = testTheme(dark = false)
        val v = panel(wide = true, store = store, theme = theme)
        val rows = JSONObject().put("events", JSONArray()
            .put(JSONObject().put("when", now / 1000 - 7200).put("entity_id", "binary_sensor.front_door").put("state", "off"))
            .put(JSONObject().put("when", now / 1000 - 2700).put("entity_id", "light.kitchen").put("state", "on")
                .put("context_event_type", "automation_triggered")
                .put("context_domain", "automation")
                .put("context_name", "Morning lights")
                .put("context_entity_id", "automation.morning_lights")))
        subs.single().event(rows, true)
        settle(v)
        val listView = list(v)
        val items = items(v)
        assertEquals(2, items.size)
        val dp = listView.resources.displayMetrics.density
        assertEquals(1.5f, dp)
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        val top0 = items[0].top
        fun baselineInList(tv: TextView): Int {
            var y = tv.baseline
            var cur: View = tv
            while (cur !== listView) { y += cur.top; cur = cur.parent as View }
            return y - top0
        }
        val twoLineRow = all(items[0]).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val twoLineTexts = all(twoLineRow).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.toList()
        val primary0 = twoLineTexts.single { it.text.toString().contains("Kitchen") }
        val cause0 = twoLineTexts.single { it.text.toString().contains("Morning lights") }
        val oneLineRow = all(items[1]).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val primary1 = all(oneLineRow).filterIsInstance<TextView>().single { it.text.toString().contains("Front Door") }

        val r0Au = snap.au(57.6f, dp)
        val r1Au = snap.au(165.6f, dp)
        val rowAu = snap.au(108f, dp)
        val borderAu = 60 // 1 CSS px
        val padAu = 8 * 60
        val gapAu = 2 * 60
        val line1Au = snap.lineAu(primary0.paint, dp)
        val line2Au = snap.lineAu(cause0.paint, dp)
        val content2Top = r0Au + (rowAu - borderAu - (2 * padAu + line1Au + gapAu + line2Au)) / 2
        val expectedK = snap.snap(content2Top + padAu + snap.baselineInLine(primary0.paint, line1Au, dp), dp)
        val expectedB = snap.snap(content2Top + padAu + line1Au + gapAu + snap.baselineInLine(cause0.paint, line2Au, dp), dp)
        val content1Top = r1Au + (rowAu - (2 * padAu + line1Au)) / 2
        val expectedFD = snap.snap(content1Top + padAu + snap.baselineInLine(primary1.paint, line1Au, dp), dp)

        val actualK = baselineInList(primary0)
        val actualB = baselineInList(cause0)
        val actualFD = baselineInList(primary1)
        assertEquals(
            "expected K=$expectedK B=$expectedB FD=$expectedFD; actual K=$actualK B=$actualB FD=$actualFD",
            Triple(expectedK, expectedB, expectedFD),
            Triple(actualK, actualB, actualFD),
        )
        assertEquals("Kitchen at 102 px", 102, actualK)
        assertEquals("By automation matches GeckoSnap", expectedB, actualB)
        assertEquals("Front Door at 227 px", 227, actualFD)

        val spanned = primary0.text as android.text.Spanned
        val arrowIdx = primary0.text.toString().indexOf('→')
        val arrowSpans = spanned.getSpans(arrowIdx, arrowIdx + 1, dev.glassworks.engine.vitro.cards.PaddedSpan::class.java)
        assertEquals(1, arrowSpans.size)
        assertEquals("#bdbdbd", theme.vars["disabled-color"])
        assertFalse(primary0.paint.isFakeBoldText)
        assertFalse(primary0.paint.typeface?.isBold == true)
    }

    /**
     * #3024 (review): at a fractional density (420dpi: 2.625x, 23 au/px), `GeckoSnap.au(189f, 2.625f)` is 4347 au
     * rather than CSS `72px` (4320 au), shifting both baselines of a two-line `!lastOfDay` row by a device px.
     */
    @Test
    @Config(qualifiers = "w1280dp-h480dp-land-420dpi")
    fun aTwoLineTimelineRowUsesExactCssRowHeightAtFractionalDensity() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
            putLocal(EntityState("binary_sensor.front_door", "off", mapOf("device_class" to "door", "friendly_name" to "Front Door")))
        }
        val v = panel(wide = true, store = store, theme = testTheme(dark = false))
        val rows = JSONObject().put("events", JSONArray()
            .put(JSONObject().put("when", now / 1000 - 7200).put("entity_id", "binary_sensor.front_door").put("state", "off"))
            .put(JSONObject().put("when", now / 1000 - 2700).put("entity_id", "light.kitchen").put("state", "on")
                .put("context_event_type", "automation_triggered")
                .put("context_domain", "automation")
                .put("context_name", "Morning lights")
                .put("context_entity_id", "automation.morning_lights")))
        subs.single().event(rows, true)
        shadowOf(Looper.getMainLooper()).idle()
        // settle() hardcodes 1440 px (548 CSS px at 2.625x), too narrow for the wide pane + row without wrapping.
        v.measure(View.MeasureSpec.makeMeasureSpec(2560, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 2560, 1200)
        val dp = list(v).resources.displayMetrics.density
        assertEquals(2.625f, dp)
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        assertEquals(23, snap.perPx(dp))
        val items = items(v)
        val twoLineRow = all(items[0]).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookRow>().single()
        val twoLineTexts = all(twoLineRow).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.toList()
        val primary0 = twoLineTexts.single { it.text.toString().contains("Kitchen") }
        val cause0 = twoLineTexts.single { it.text.toString().contains("Morning lights") }
        assertEquals("primary stays on 1 line at 2560 px", 1, primary0.layout.lineCount)
        assertEquals("cause stays on 1 line at 2560 px", 1, cause0.layout.lineCount)
        // The 112px bars and 38.4px day put this row at 392.35 device px.
        val startAu = (112 + 16) * 60 + 14 * 96
        val start = snap.snap(startAu, dp)
        assertEquals(start, snap.topIn(twoLineRow, v))
        assertEquals("72 CSS px at 23 au per device px", snap.snap(startAu + 72 * 60, dp) - start, twoLineRow.height)
        val topAu = startAu - start * snap.perPx(dp)
        val borderAu = 60
        val padAu = 8 * 60
        val gapAu = 2 * 60
        val line1Au = snap.lineAu(primary0.paint, dp)
        val line2Au = snap.lineAu(cause0.paint, dp)
        val contentAu = 2 * padAu + line1Au + gapAu + line2Au
        val rowAu = maxOf(72 * 60, contentAu + borderAu)
        val contentTopAu = topAu + maxOf(0, (rowAu - borderAu - contentAu) / 2)
        val expectedK = snap.snap(contentTopAu + padAu + snap.baselineInLine(primary0.paint, line1Au, dp), dp)
        val expectedB = snap.snap(contentTopAu + padAu + line1Au + gapAu + snap.baselineInLine(cause0.paint, line2Au, dp), dp)

        fun baselineInRow(tv: TextView): Int {
            var y = tv.baseline
            var cur: View = tv
            while (cur !== twoLineRow) { y += cur.top; cur = cur.parent as View }
            return y
        }
        val actualK = baselineInRow(primary0)
        val actualB = baselineInRow(cause0)
        assertEquals(
            "420dpi exact boxAu=$rowAu (vs rounded ${snap.au(twoLineRow.height.toFloat(), dp)}): expected K=$expectedK B=$expectedB; actual K=$actualK B=$actualB",
            expectedK to expectedB,
            actualK to actualB,
        )
    }

    /** Each row's round icon on the wide page, top to bottom: its glyph and its color, and the circle's. */
    private fun nodes(v: View) = all(v).filterIsInstance<LogbookGlyphNode>().map { n ->
        val glyph = n.getChildAt(0) as dev.glassworks.engine.vitro.ui.MdiIconView
        Triple(glyph.icon, glyph.tintColor, n.color)
    }.toList()

    /** ha-logbook-entry's state-badge for an entity Home Assistant no longer has, all releases: weather.test_house is only a row now. */
    @Test
    fun aRemovedEntitysRowHasTheWarningTriangleOnceHomeAssistantSaidItsGone() {
        val store = EntityStore()
        val owner = Any()
        store.resetSnapshot(owner)
        store.putLocal(EntityState("image_processing.demo_face", "Hans", emptyMap()))
        val v = panel("/logbook", wide = true, store = store)
        fun row(id: String, state: String, ago: Int) = JSONObject().put("when", now / 1000 - ago).put("entity_id", id).put("state", state)
        subs.last().event(JSONObject().put("events", JSONArray().put(row("tts.google_translate_en_com", "unavailable", 4))
            .put(row("weather.old", "sunny", 3).put("icon", "mdi:cat")).put(row("weather.test_house", "unavailable", 2))
            .put(row("image_processing.demo_face", "Hans", 1))), true)
        settle(v)
        val gray = nodes(v).first().third
        val before = listOf("mdi:image-filter-frames", "mdi:weather-cloudy", "mdi:cat", "mdi:speaker-message")
        assertEquals("not known yet", before, nodes(v).map { it.first })
        assertTrue("not known yet", nodes(v).none { it.second == 0xFFFCE588.toInt() })

        val ids = setOf("tts.google_translate_en_com", "weather.old", "weather.test_house")
        requireNotNull(store.recordFailure(ids, owner)).invoke()
        settle(v)
        assertEquals("a read that failed says nothing about them", before, nodes(v).map { it.first })

        // The retry is answered: Home Assistant has none of the three.
        store.retry(ids, owner)
        list(v).let { (it.adapter as android.widget.BaseAdapter).notifyDataSetChanged() }
        settle(v)
        store.markSnapshot(ids, owner)
        settle(v)
        assertEquals(listOf("mdi:image-filter-frames", "mdi:alert", "mdi:cat", "mdi:alert"), nodes(v).map { it.first })
        assertEquals(listOf(false, true, false, true), nodes(v).map { it.second == 0xFFFCE588.toInt() })
        assertEquals("the circle stays gray", gray, nodes(v)[1].third)
    }
}
