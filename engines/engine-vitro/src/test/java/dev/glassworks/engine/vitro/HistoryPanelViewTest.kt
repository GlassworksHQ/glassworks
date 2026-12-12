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
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import org.json.JSONArray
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
    private var backs = 0
    private val frontend = ArrayList<String>()
    private val temp = "sensor.office_temperature"
    private val range = "start_date=2025-12-10T13%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z"
    private val connection = ArrayList<(Boolean) -> Unit>()

    private fun panel(url: String = "/history?entity_id=$door&$range", wide: Boolean = false, reroute: (String) -> String? = { null }): HistoryPanelView {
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
            // HA's connection: the panel's watches on it, until their handles drop them.
            watchConnection = { onChange -> connection += onChange; { connection -= onChange } },
        )
        val ctx = testContext(activity, store, session = session, viewIndex = -1)
        val view = HistoryPanelView(ctx, HistoryQuery.of(url, nowMs), { frontend += it }, { navigated += it }, { backs++ }, wide, reroute)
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
        // The first range's stream answers late: dropped, still loading.
        val firstStats = statsCalls.removeAt(0)
        first.onEvent(doorStream("on" to nowMs - 3 * 3_600_000L), true)
        idle()
        assertTrue(charts(view).isEmpty())
        // The second range's stream answers; its statistics haven't: still loading.
        subs[1].onEvent(doorStream("off" to nowMs), true)
        idle()
        assertTrue(charts(view).isEmpty())
        // The first range's statistics land now, with the door's: not this range's, so it still waits for its own.
        firstStats(true, JSONObject().put(door, org.json.JSONArray()), null)
        idle()
        assertTrue("the first range's statistics don't finish this one", charts(view).isEmpty())
        assertTrue(HaText.ui("ui.panel.history.no_results_title") !in texts(view))
        // The second range's statistics: it draws.
        answerStats()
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

    private fun putTemp() {
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(temp, JSONObject()
            .put("s", "21.3").put("lc", (nowMs - 600_000) / 1000.0)
            .put("a", JSONObject().put("friendly_name", "Office Temperature").put("unit_of_measurement", "°C").put("device_class", "temperature")))))
        idle()
    }

    /** The remove button (HA's `ui.common.remove`) of the pane's row named [name]. */
    private fun removeRow(view: View, name: String) {
        val row = all(view).filterIsInstance<TextView>().first { it.text.toString() == name }.parent.parent as ViewGroup
        all(row).first { it.contentDescription?.toString() == HaText.ui("ui.common.remove") }.performClick()
        idle()
    }

    /** HA's answers for the range on screen (its history and statistics): the sources are enabled again. */
    private fun settle() {
        subs.lastOrNull()?.onEvent(JSONObject().put("states", JSONObject()), true)
        while (statsCalls.isNotEmpty()) statsCalls.removeAt(0)(true, JSONObject(), null)
        idle()
    }

    private fun pane(view: View) = all(view).filterIsInstance<dev.glassworks.engine.vitro.panels.SourcesPaneView>().single()

    private fun tap(view: View, description: String) {
        all(view).first { it.contentDescription?.toString() == description }.performClick()
        idle()
    }

    private fun withRegisteredSources(check: () -> Unit) {
        val previous = HaLocale.current
        try {
            putDoor()
            putTemp()
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()
                .put(JSONObject().put("ei", door).put("di", "entry").put("en", "Contact").put("np", "device"))
                .put(JSONObject().put("ei", temp).put("di", "desk").put("en", "Temperature").put("np", "device"))))
            HaDisplay.applyDevices(JSONArray()
                .put(JSONObject().put("id", "entry").put("name", "Door").put("area_id", "hall"))
                .put(JSONObject().put("id", "desk").put("name", "Desk")))
            HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", "hall").put("name", "Hall")))
            check()
        } finally {
            HaLocale.set(previous, notify = false)
            HaDisplay.reset()
        }
    }

    private fun withChildDevices(check: (String) -> Unit) = withRegisteredSources {
        // Desk has the same parent as Door but stops at its own name.
        HaDisplay.applyDevices(JSONArray("""[
            {"id":"hub","name":"Hub","name_by_user":" Bridge ","area_id":"hall"},
            {"id":"entry","name":" Door ","parent_device_id":"hub","next_name_part":"parent_device"},
            {"id":"desk","name":"Desk","parent_device_id":"hub"}
        ]"""))
        for ((language, separator) in listOf("en" to "▸", "he" to "◂")) {
            HaLocale.set(HaLocale.current.copy(language = language), notify = false)
            check(separator)
        }
    }

    @Test
    fun historyUsesTheIdForAnEmptyRegistryEntryAndTheFriendlyNameForAMissingEntry() = withRegisteredSources {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", door))))
        val result = HaHistory.compute(store::get, emptyMap(), listOf(door, temp), null)
        assertEquals(door, result.timeline.single().name)
        assertEquals("Office Temperature", result.line.single().data.single().name)
    }

    @Test
    fun historyRequestsTheParentExplicitlyEvenWhenTheDeviceStopsTheChain() = withChildDevices { separator ->
        // Frontend 20261125.1: history.ts passes DEFAULT_ENTITY_NAME explicitly (followContext=false).
        val result = HaHistory.compute(store::get, emptyMap(), listOf(door, temp), null)
        assertEquals("Bridge $separator Desk $separator Temperature", result.line.single().data.single().name)
        assertEquals("Bridge $separator Door $separator Contact", result.timeline.single().name)
    }

    @Test
    fun pickerInheritsTheAreaButOnlyNamesTheParentReachedByBothLinks() = withChildDevices { separator ->
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
        settle()
        val labels = texts(pane(view))
        assertTrue(labels.toString(), "Hall $separator Bridge $separator Door" in labels)
        assertTrue(labels.toString(), "Hall $separator Desk" in labels)
    }

    @Test
    fun chartAndTimelineUseTheHaLanguageForTheDeviceSeparator() = withRegisteredSources {
        for ((language, separator) in listOf("en" to "▸", "he" to "◂")) {
            HaLocale.set(HaLocale.current.copy(language = language), notify = false)
            val result = HaHistory.compute(store::get, emptyMap(), listOf(door, temp), null)
            assertEquals("Desk $separator Temperature", result.line.single().data.single().name)
            assertEquals("Door $separator Contact", result.timeline.single().name)
        }
    }

    @Test
    fun sourcesUseTheHaLanguageForTheAreaSeparator() = withRegisteredSources {
        for ((language, separator) in listOf("en" to "▸", "ar" to "◂")) {
            HaLocale.set(HaLocale.current.copy(language = language), notify = false)
            val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
            settle()
            val labels = texts(pane(view))
            assertTrue(labels.toString(), "Hall $separator Door" in labels)
            assertTrue(labels.toString(), "Desk" in labels)
        }
    }

    @Test
    fun wideThePaneListsTheTargetsAndRemovingOneMovesTheUrl() {
        putDoor()
        putTemp()
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
        settle()
        assertTrue(view.paneShown)
        val sources = HaText.ui("ui.panel.history.sources_count", "count" to 2)
        // The pane's header chip; the toolbar's is left out while the pane shows (`_sourcesShown() && !narrow`).
        assertEquals(listOf(sources), texts(view).filter { it == sources })
        assertTrue(texts(view).containsAll(listOf("Front Door", "Office Temperature", HaText.ui("ui.components.target-picker.type.entities"),
            HaText.ui("ui.components.target-picker.add_target"), HaText.ui("ui.components.filter-entity-types.caption"),
            HaText.ui("ui.panel.config.integrations.caption"))))
        // The door's remove button: the URL replaced without it, the history asked for the temperature alone.
        removeRow(view, "Front Door")
        assertEquals("/history?entity_id=$temp&$range", navigated.last())
        assertEquals(listOf(temp), (0 until subs.last().msg.getJSONArray("entity_ids").length()).map { subs.last().msg.getJSONArray("entity_ids").getString(it) })
        assertTrue("Front Door" !in texts(view))
        assertTrue(HaText.ui("ui.panel.history.sources_count", "count" to 1) in texts(view))
        // Clear: no targets, HA's start states in the pane and the results.
        settle()
        tap(view, HaText.ui("ui.components.subpage-data-table.clear_filter"))
        assertEquals("/history?$range", navigated.last())
        assertTrue(texts(view).containsAll(listOf(HaText.ui("ui.panel.history.no_targets"), HaText.ui("ui.panel.history.start_search_title"))))
        assertTrue("nothing to clear", all(view).none { it.contentDescription?.toString() == HaText.ui("ui.components.subpage-data-table.clear_filter") })
        assertTrue("all stays native", frontend.isEmpty())
    }

    @Test
    fun wideThePaneClosesFromItsChipAndTheToolbarsReopensIt() {
        putDoor()
        val view = panel(wide = true)
        settle()
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        fun chips() = all(view).filterIsInstance<TextView>().filter { it.text.toString() == label }.toList()
        chips().single().let { (it.parent as View).performClick() }
        idle()
        assertTrue(!view.paneShown)
        assertTrue("Front Door" !in texts(view))
        chips().single().let { (it.parent as View).performClick() }
        idle()
        assertTrue(view.paneShown)
        assertTrue("Front Door" in texts(view))
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun wideAddTargetAndTheFiltersOpenHasPicker() {
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        assertEquals(List(3) { "/history?entity_id=$door&$range" }, frontend)
    }

    @Test
    fun wideATargetHaHasNoneOfReadsEntityNotFound() {
        val missing = "sensor.missing_meter"
        val view = panel("/history?entity_id=$missing&$range", wide = true)
        assertTrue(missing in texts(view))
        assertTrue("not before HA answered", HaText.ui("ui.components.target-picker.entity_not_found") !in texts(view))
        // HA's answer covers it without a state: it doesn't exist.
        store.markSnapshot(emptySet())
        idle()
        assertTrue(texts(view).toString(), HaText.ui("ui.components.target-picker.entity_not_found") in texts(view))
    }

    @Test
    fun narrowTheChipIsHasSheet() {
        putDoor()
        val view = panel()
        settle()
        assertTrue(!view.paneShown)
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        (all(view).filterIsInstance<TextView>().single { it.text.toString() == label }.parent as View).performClick()
        idle()
        assertEquals(listOf("/history?entity_id=$door&$range"), frontend)
    }

    @Test
    fun statisticsTheConnectionLostAreAskedAgainWhenHaIsBack() {
        putDoor()
        val view = panel()
        subs[0].onEvent(doorStream("off" to nowMs), true)
        // The statistics fail with the connection: the history draws without them meanwhile.
        statsCalls.removeAt(0)(false, null, JSONObject().put("code", "disconnected"))
        idle()
        assertEquals(1, charts(view).size)
        assertEquals("waits for HA's connection", 1, connection.size)
        // HA is back: the same range's statistics again, once; the watch goes.
        connection.toList().forEach { it(true) }
        idle()
        assertEquals(1, statsCalls.size)
        assertTrue(connection.isEmpty())
        answerStats()
        assertEquals(1, charts(view).size)
        // HA's own refusal stands: nothing to wait for.
        all(view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        idle()
        statsCalls.removeAt(0)(false, null, JSONObject().put("code", "unauthorized"))
        idle()
        assertTrue(connection.isEmpty())
    }

    @Test
    fun aRangeMovedDropsTheWaitForTheConnection() {
        putDoor()
        val view = panel()
        statsCalls.removeAt(0)(false, null, JSONObject().put("code", "disconnected"))
        idle()
        assertEquals(1, connection.size)
        all(view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        idle()
        assertTrue("the old range's wait is dropped", connection.isEmpty())
        assertEquals("only the new range's statistics", 1, statsCalls.size)
    }

    @Test
    fun theBackArrowStaysTheBackArrowWhenTheRangeMoves() {
        putDoor()
        val view = panel("/history?entity_id=$door&$range&back=1")
        all(view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        idle()
        assertTrue("the URL drops back=1", !navigated.last().contains("back="))
        tap(view, HaText.ui("ui.common.back"))
        assertEquals(1, backs)
        assertTrue("the sidebar isn't HA's to open here", frontend.isEmpty())
    }

    @Test
    fun wideATargetChangeIsRoutedAsANavigationIs() {
        putDoor()
        putTemp()
        // HA's frontend showed the temperature alone (its stored filters may narrow it), and holds stored targets
        // (so no targets at all is its too).
        val record = dev.glassworks.engine.vitro.panels.FrontendHistoryTargets.fresh()
        record.saw("http://192.0.2.10:8123/history?entity_id=$temp")
        val routes = { path: String -> dev.glassworks.engine.vitro.panels.NativePanels.frontendReason("http://192.0.2.10:8123$path", 1280f, record) }
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true, reroute = routes)
        settle()
        // Removing the door leaves HA's set: HA's frontend at the new URL, nothing moved here.
        removeRow(view, "Front Door")
        assertEquals(listOf("/history?entity_id=$temp&$range"), frontend)
        assertTrue(navigated.isEmpty())
        assertTrue("the panel as it was", "Front Door" in texts(view))
        // Clearing leaves none, which HA fills with its stored targets: HA's frontend too.
        tap(view, HaText.ui("ui.components.subpage-data-table.clear_filter"))
        assertEquals("/history?$range", frontend.last())
        assertTrue(navigated.isEmpty())
    }

    @Test
    fun wideTheChartsAreDrawnAgainAtTheWidthThePaneLeaves() {
        putDoor()
        val view = panel(wide = true)
        subs[0].onEvent(doorStream("off" to nowMs), true)
        answerStats()
        val beside = view.renderedWidthCss
        assertTrue("drawn beside the pane: $beside", beside > 0)
        // The pane closes: drawn again once laid out at the results' new width (the activity's layout), not before.
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        (all(view).filterIsInstance<TextView>().first { it.text.toString() == label }.parent as View).performClick()
        idle()
        assertEquals("the pane's 340 px back to the charts", beside + 340.0, view.renderedWidthCss, 2.0)
    }

    @Test
    fun widePaneRowsFollowTheirEntitiesWhileThePaneShows() {
        putDoor()
        val before = store.listenerCount(door)
        val view = panel(wide = true)
        settle()
        assertTrue("Front Door" in texts(view))
        // HA renames the door: its row reads the new name.
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(door, JSONObject()
            .put("s", "off").put("lc", (nowMs - 600_000) / 1000.0)
            .put("a", JSONObject().put("friendly_name", "Main Door").put("device_class", "door")))))
        idle()
        assertTrue(texts(view).toString(), "Main Door" in texts(view))
        // The pane closes: its rows stop following.
        val following = store.listenerCount(door)
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        (all(view).filterIsInstance<TextView>().first { it.text.toString() == label }.parent as View).performClick()
        idle()
        assertTrue("$following > ${store.listenerCount(door)} >= $before", store.listenerCount(door) < following)
    }

    @Test
    fun wideTheEntitiesGroupCollapsesAndExpands() {
        putDoor()
        putTemp()
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
        settle()
        val entities = HaText.ui("ui.components.target-picker.type.entities")
        tap(view, entities)
        assertTrue("collapsed: its count, no rows", "$entities (2)" in texts(view) && "Front Door" !in texts(view))
        tap(view, "$entities (2)")
        assertTrue("expanded again", "Front Door" in texts(view) && "$entities (2)" !in texts(view))
    }

    @Test
    fun wideThePaneDrawnAgainKeepsItsScroll() {
        // Enough targets to scroll the pane.
        val ids = (0 until 40).map { "sensor.s$it" }
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().apply {
            for (id in ids) put(id, JSONObject().put("s", "1").put("a", JSONObject().put("friendly_name", id.removePrefix("sensor."))))
        }))
        idle()
        val view = panel("/history?entity_id=${ids.joinToString("%2C")}&$range", wide = true)
        settle()
        val scroller = all(pane(view)).filterIsInstance<android.widget.ScrollView>().single()
        scroller.scrollTo(0, 200)
        assertEquals(200, pane(view).state.scrollY)
        // A target goes: the pane is drawn again, as far down as it was.
        removeRow(view, "s39")
        idle()
        assertEquals(200, all(pane(view)).filterIsInstance<android.widget.ScrollView>().single().scrollY)
    }

    @Test
    fun aPaneDrawnAgainKeepsItsGroupCollapsed() {
        putDoor()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity, store, viewIndex = -1)
        val q = HistoryQuery.of("/history?entity_id=$door&$range", nowMs)
        val pane = dev.glassworks.engine.vitro.panels.SourcesPaneView(ctx, q, "x", {}, {}, {}, {},
            restored = dev.glassworks.engine.vitro.panels.SourcesPaneView.State(entitiesOpen = false))
        val shown = all(pane).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue(shown.toString(), HaText.ui("ui.components.target-picker.type.entities") + " (1)" in shown && "Front Door" !in shown)
        assertEquals(false, pane.state.entitiesOpen)
    }

    @Test
    fun wideRemovingTheLastEntityLeavesTheStartStates() {
        putDoor()
        val view = panel(wide = true)
        settle()
        removeRow(view, "Front Door")
        assertEquals("/history?$range", navigated.last())
        assertTrue(texts(view).containsAll(listOf(HaText.ui("ui.panel.history.no_targets"), HaText.ui("ui.panel.history.start_search_title"))))
        assertEquals(HaText.ui("ui.panel.history.sources"), texts(view).first { it.startsWith(HaText.ui("ui.panel.history.sources")) })
    }

    @Test
    fun aTargetNotFoundDrawsThePaneOnceNotOnEverySnapshot() {
        val missing = "sensor.missing_meter"
        val view = panel("/history?entity_id=$missing&$range", wide = true)
        val first = pane(view)
        store.markSnapshot(emptySet())
        idle()
        assertTrue(HaText.ui("ui.components.target-picker.entity_not_found") in texts(view))
        val builds = first.builds
        // Later snapshots that change nothing for it: the same pane, its rows not drawn again.
        store.resetSnapshot()
        store.markSnapshot(emptySet())
        idle()
        assertTrue("the same pane", pane(view) === first)
        assertEquals(builds, first.builds)
    }

    @Test
    fun aRemovedTargetIsNoLongerFollowed() {
        putDoor()
        val missing = "sensor.missing_meter"
        val view = panel("/history?entity_id=$door%2C$missing&$range", wide = true)
        settle()
        assertTrue(store.listenerCount(missing) > 0)
        removeRow(view, missing)
        assertEquals("neither the panel nor its pane follows it", 0, store.listenerCount(missing))
    }

    @Test
    fun whileTheHistoryLoadsTheSourcesAreDisabledAsHas() {
        putDoor()
        val view = panel(wide = true)
        fun enabled(description: String) = all(view).first { it.contentDescription?.toString() == description }.isEnabled
        val clear = HaText.ui("ui.components.subpage-data-table.clear_filter")
        val remove = HaText.ui("ui.common.remove")
        assertTrue("loading", !enabled(clear) && !enabled(remove))
        // A tap meanwhile does nothing.
        removeRow(view, "Front Door")
        assertTrue(navigated.isEmpty())
        subs[0].onEvent(doorStream("off" to nowMs), true)
        answerStats()
        assertTrue("loaded", enabled(clear) && enabled(remove))
        // Narrow: the toolbar's chip, the same.
        val narrow = panel()
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        val chip = all(narrow).filterIsInstance<TextView>().first { it.text.toString() == label }.parent as View
        assertTrue(!chip.isEnabled)
        chip.performClick()
        idle()
        assertTrue("no sheet while loading", frontend.isEmpty())
    }
}
