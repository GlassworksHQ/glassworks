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
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HaHistory
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    /** Its client never goes to the network for HA's frontend files. */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val nowMs = 1_765_382_400_000L // 2025-12-10T16:00:00Z
    private val door = "binary_sensor.front_door"

    /** One `history/stream` subscription the panel asked for. */
    private class Sub(val msg: JSONObject, val onEvent: (JSONObject, Boolean) -> Unit, val onError: (JSONObject?) -> Unit) {
        var closed = false
    }

    private val subs = ArrayList<Sub>()
    private val statsCalls = ArrayList<(Boolean, Any?, JSONObject?) -> Unit>()
    private val watched = ArrayList<String>()
    private val statsAsked = ArrayList<JSONObject>()
    private val metadataAsked = ArrayList<JSONObject>()

    /** HA's answer to `recorder/get_statistics_metadata`; null: refused. */
    private var metadata: (((Boolean, Any?, JSONObject?) -> Unit) -> Unit)? = null
    private val store = EntityStore()
    private val navigated = ArrayList<String>()
    private var backs = 0
    private val frontend = ArrayList<String>()
    private val temp = "sensor.office_temperature"
    private val range = "start_date=2025-12-10T13%3A00%3A00.000Z&end_date=2025-12-10T16%3A00%3A00.000Z"
    private val connection = ArrayList<(Boolean) -> Unit>()
    private var connected = true
    private var epoch = 0L

    /** The picker's reads HA answers ([pickerAnswers]); null: HA refuses them. */
    private var pickerAsked: ArrayList<JSONObject>? = null
    private var refuseWords = false
    private var panelTheme = testTheme()

    /** When set, the picker's answers wait here until a test runs them (HA still answering). */
    private var pickerHeld: ArrayList<() -> Unit>? = null

    /** Before the test: another class can have left some that never come, as its main thread is gone. */
    private val onTheirWay = graphWorkLeft()

    /** Nothing this test started is left on the graph threads, for the next one to wait for. */
    @After
    fun nothingIsOnItsWay() = awaitThat("nothing on its way") { GraphWork.pending.get() <= onTheirWay }

    private fun answerPicker() {
        val held = pickerHeld!!.toList()
        pickerHeld!!.clear()
        held.forEach { it() }
        idle()
    }
    private val kitchen = "light.kitchen_ceiling"
    private val pickerAnswers: Map<String, Any> by lazy {
        mapOf(
            "config/entity_registry/list_for_display" to JSONObject().put("entity_categories", JSONObject()).put("entities", org.json.JSONArray()
                .put(JSONObject().put("ei", kitchen).put("en", "Kitchen Ceiling").put("di", "dev_lamp").put("lb", org.json.JSONArray()))
                .put(JSONObject().put("ei", temp).put("en", "Office Temperature").put("ai", "office").put("lb", org.json.JSONArray()))),
            "config/device_registry/list" to org.json.JSONArray().put(JSONObject().put("id", "dev_lamp").put("name", "Ceiling Lamp")
                .put("area_id", "kitchen").put("config_entries", org.json.JSONArray().put("entry_hue")).put("labels", org.json.JSONArray())),
            "config/area_registry/list" to org.json.JSONArray()
                .put(JSONObject().put("area_id", "kitchen").put("name", "Kitchen").put("floor_id", "ground").put("labels", org.json.JSONArray()).put("aliases", org.json.JSONArray()))
                .put(JSONObject().put("area_id", "office").put("name", "Office").put("labels", org.json.JSONArray()).put("aliases", org.json.JSONArray())),
            "config/floor_registry/list" to org.json.JSONArray().put(JSONObject().put("floor_id", "ground").put("name", "Ground Floor").put("level", 0).put("aliases", org.json.JSONArray())),
            "config/label_registry/list" to org.json.JSONArray().put(JSONObject().put("label_id", "night").put("name", "Night").put("icon", "mdi:weather-night")),
            "config_entries/get" to org.json.JSONArray().put(JSONObject().put("entry_id", "entry_hue").put("domain", "hue")),
            "frontend/get_translations" to JSONObject().put("resources", JSONObject().put("component.hue.title", "Philips Hue").put("component.binary_sensor.title", "Contact sensor")),
            "get_states" to org.json.JSONArray()
                .put(JSONObject().put("entity_id", kitchen).put("state", "on").put("attributes", JSONObject().put("friendly_name", "Kitchen Ceiling").put("icon", "mdi:ceiling-light")))
                .put(JSONObject().put("entity_id", temp).put("state", "21.3").put("attributes", JSONObject().put("friendly_name", "Office Temperature")))
                .put(JSONObject().put("entity_id", door).put("state", "off").put("attributes", JSONObject().put("friendly_name", "Front Door"))),
        )
    }

    private fun panel(url: String = "/history?entity_id=$door&$range", wide: Boolean = false,
        types: List<String> = emptyList(), reroute: (String) -> String? = { null }, client: HaDashboardClient? = null): HistoryPanelView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(
            store = store,
            now = { nowMs },
            subscribeWsFresh = client?.let { it::subscribeWsFresh } ?: { message, onEvent, onError ->
                val sub = Sub(message(), onEvent, onError)
                subs += sub
                ({ sub.closed = true })
            },
            callWs = { msg, done ->
                val type = msg.optString("type")
                when {
                    type == "recorder/statistics_during_period" -> { statsAsked += msg; statsCalls += done }
                    type == "recorder/get_statistics_metadata" && metadata != null -> { metadataAsked += msg; metadata!!(done) }
                    pickerAsked != null && type == "entity/source" ->
                        done(true, JSONObject().put(door, JSONObject().put("domain", "hue")), null)
                    pickerAsked != null && type == "brands/access_token" -> {
                        pickerAsked!! += msg
                        done(false, null, null)
                    }
                    pickerAsked != null && type == "manifest/list" ->
                        done(true, JSONArray("""[{"domain":"demo","name":"Demo"},{"domain":"hue","name":"Hue"}]"""), null)
                    pickerAsked != null && type in pickerAnswers -> {
                        pickerAsked!! += msg
                        val answer = { done(!refuseWords || type != "frontend/get_translations", pickerAnswers[type], null) }
                        pickerHeld?.add(answer) ?: answer()
                    }
                    pickerHeld != null && type in pickerAnswers -> pickerHeld!!.add { done(false, null, null) }
                    else -> done(false, null, null)
                }
            },
            watchEntity = { watched += it },
            // HA's connection: the panel's watches on it, until their handles drop them.
            watchConnection = { onChange -> connection += onChange; { connection -= onChange } },
            haConnected = { connected },
            haConnectionEpoch = { epoch },
        )
        val ctx = testContext(activity, store, theme = panelTheme, session = session, viewIndex = -1)
        val view = HistoryPanelView(ctx, HistoryQuery.of(url, nowMs).copy(
            filters = dev.glassworks.engine.vitro.panels.RecorderFilters(types = types)),
            { frontend += it }, { navigated += it }, { backs++ }, wide, reroute, java.util.concurrent.Executor { it.run() })
        view.saveSources = { change, done -> done(RecorderPreferences.parse(change.patch)) }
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

    @Test
    fun changeSourcesUsesThePlainButtonLabelColor() {
        // ha-panel-history.ts:429 and wa.globals.ts:12 (20261125.1): plain brand text uses on-primary-normal.
        fun labelColor(): Int = all(panel("/history", wide = true)).filterIsInstance<TextView>()
            .single { it.text.toString() == HaText.ui("ui.panel.history.change_sources") }.currentTextColor

        panelTheme = testTheme(dark = false)
        assertEquals(0xFF009AC7.toInt(), labelColor())
        panelTheme = testTheme(dark = true)
        assertEquals(0xFF37C8FD.toInt(), labelColor())
        panelTheme = panelTheme.copy(vars = panelTheme.vars + ("ha-color-on-primary-normal" to "#123456"))
        assertEquals(0xFF123456.toInt(), labelColor())
    }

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

    /**
     * Home Assistant restarts under the open page, and the panel is back before `history` is loaded (`unknown_command`):
     * the charts stay, as in HA, whose `subscribeHistoryStream` swallows a failure to subscribe again (data/history.ts).
     */
    @Test
    fun aRestartThatHasntLoadedHistoryYetLeavesTheCharts() {
        putDoor()
        val server = FakeHaServer()
        server.historyStream = doorStream("off" to nowMs - 7_200_000, "on" to nowMs - 3_600_000)
        val client = HaDashboardClient(haBase = FakeHaServer.BASE, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(), connect = server::connect, listener = object : HaDashboardClient.Listener {})
        try {
            client.start(null)
            awaitThat("connected") { server.commands("get_config").isNotEmpty() }
            val view = panel(client = client)
            answerStats()
            awaitThat("the chart") { charts(view).size == 1 }
            fun starts(state: String) { server.haConfig = JSONObject(server.haConfig.toString()).put("state", state) }
            starts("NOT_RUNNING")
            server.notLoaded = setOf("history/stream")
            server.dropConnection()
            awaitThat("asked too early") { server.commands("history/stream").size == 2 }
            repeat(100) { idle(); Thread.sleep(2) }
            assertEquals(texts(view).toString(), 1, charts(view).size)
            fun words() = layout(view).let { charts(view).single().builtScene!!.texts.map { it.text }.toSet() }
            val before = words()
            server.notLoaded = emptySet()
            server.historyStream = doorStream("off" to nowMs - 7_200_000)
            starts("RUNNING")
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
            awaitThat("asked again once it runs") { server.commands("history/stream").size == 3 }
            awaitThat("the new answer drawn, without the opening: $before") { charts(view).size == 1 && words() != before }
            assertEquals("$before, ${words()}", 1 to emptySet<String>(), (before - words()).size to words() - before)
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-hdpi")
    fun emptyStateSnapsTheHeadingAndButtonFromTheExactColumnTop() {
        val view = panel()
        subs[0].onEvent(JSONObject().put("states", JSONObject()), true)
        answerStats()
        fun label(key: String) = all(view).filterIsInstance<TextView>().single {
            it.text.toString() == HaText.ui("ui.panel.history.$key")
        }
        val heading = label("no_results_title")
        val description = label("no_results")
        val button = label("change_sources")
        val col = heading.parent as View
        val area = col.parent as View
        val snap = dev.glassworks.engine.vitro.cards.GeckoSnap
        val dp = 1.5f
        for (height in listOf(1920, 1921, 1920)) {
            view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1080, height)
            // 64 px of padding, 64 px icon, three 16 px gaps, 24 px heading, description and 40 px button.
            val exact = (240f + description.lineCount * 22.4f) * dp
            val top = (area.height - exact) / 2f
            val titleY = snap.au(top + 112f * dp, dp) + snap.baselineInLine(heading.paint, 24 * 60, dp)
            val buttonY = snap.centeredBaseline(snap.au(top + exact - 72f * dp, dp), 40 * 60, 1008, button.paint, dp)
            assertEquals("heading at $height", snap.snap(titleY, dp), col.top + heading.top + heading.baseline)
            assertEquals("button at $height", buttonY, col.top + button.top + button.baseline)
        }
    }

    /**
     * #3125 review: on a screen too short for the empty state (here at twice the text size), the column keeps
     * FrameLayout's place inside the results, its heading in view, rather than a centered top above them.
     */
    @Test
    @Config(qualifiers = "w720dp-h300dp-hdpi")
    fun aShortScreenKeepsTheEmptyStateInsideTheResults() {
        panelTheme = testTheme().copy(fontScale = 2f)
        val view = panel()
        subs[0].onEvent(JSONObject().put("states", JSONObject()), true)
        answerStats()
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(450, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 450)
        val heading = all(view).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui("ui.panel.history.no_results_title") }
        val col = heading.parent as View
        val area = col.parent as View
        assertTrue("the column (${col.top}..${col.bottom}) inside its ${area.height} px", col.top >= 0 && col.bottom <= area.height)
    }

    @Test
    @Config(qualifiers = "w721dp-h1280dp-hdpi")
    fun aChartsLegendStartsAtItsExactBottom() {
        putTemp()
        val view = panel("/history?entity_id=$temp&$range")
        subs[0].onEvent(JSONObject().put("states", JSONObject().put(temp, org.json.JSONArray((0..3).map { JSONObject().put("s", "2$it").put("lu", (nowMs - it * 600_000L) / 1000.0) }))), true)
        answerStats()
        layout(view)
        val chart = charts(view).single()
        val legend = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.ChartLegendView>().single()
        assertEquals(chart.heightCss * 1.5f - chart.height, legend.origin(), 1e-3f)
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
    @Config(qualifiers = "w960dp-h480dp-hdpi")
    fun theRangeUsesTheStepIconSizeAndTwoWholePixelBorders() {
        val view = panel(wide = true)
        layout(view)
        val next = all(view).first { it.contentDescription == HaText.ui("ui.common.next") }
        val pill = next.parent as ViewGroup
        // ha-date-range-nav: 32 CSS px plus two snapped 1 px strokes, not 34 scaled together.
        assertEquals(50, pill.height)
        for (button in listOf(pill.getChildAt(0), next)) {
            assertEquals(48, button.height)
            val glyph = (button as ViewGroup).getChildAt(0)
            assertEquals(30, glyph.width)
            assertEquals(30, glyph.height)
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-hdpi")
    fun theRangeEndsAtTheNearestPixelAndBothArrowsKeepTheirHitBoxes() {
        val zone = HaLocale.deviceTimeZone
        val locale = HaLocale.current
        try {
            HaLocale.deviceTimeZone = { java.util.TimeZone.getTimeZone("UTC") }
            HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
            checkRangeSteps()
        } finally {
            HaLocale.deviceTimeZone = zone
            HaLocale.set(locale, notify = false)
        }
    }

    private fun checkRangeSteps() {
        val dates = "start_date=2025-11-11T10%3A00%3A00.000Z&end_date=2025-11-12T10%3A00%3A00.000Z"
        val view = panel("/history?entity_id=$door&$dates", wide = true)
        val next = all(view).first { it.contentDescription == HaText.ui("ui.common.next") }
        val previous = all(view).first { it.contentDescription == HaText.ui("ui.common.previous") }
        val pill = next.parent as ViewGroup
        val label = all(pill).filterIsInstance<TextView>().single()
        assertEquals("Nov 11, 10:00 AM – Nov 12, 10:00 AM", label.text.toString())
        layout(view)
        assertEquals(1, label.lineCount)
        assertEquals(1, previous.left)
        assertEquals(49, previous.right)
        // GeckoView: the label begins at 635 and spans 309.25 device px. The 16 CSS px
        // end inset puts the divider at 968, relative to the pill's left edge at 534.
        // Use the host's advance for its installed font.
        val divider = 635 - 534 + Math.round(android.text.Layout.getDesiredWidth(label.text, label.paint)) + 24
        assertEquals(divider, pill.getChildAt(3).left)
        assertEquals(divider + 1, next.left)
        assertEquals(divider + 49, next.right)
        for (x in listOf(next.left + 1, previous.right - 2)) {
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(0, 0, action, x.toFloat(), pill.height / 2f, 0)
                assertTrue(pill.dispatchTouchEvent(event))
                event.recycle()
            }
            idle()
        }
        assertEquals(2, navigated.size)
        assertTrue(navigated.first().contains("start_date=2025-11-12T10%3A00"))
        assertTrue(navigated.last().contains("start_date=2025-11-11T10%3A00"))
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
        // So are its statistics: this range still waits for its own answers.
        firstStats(true, JSONObject().put(door, org.json.JSONArray()), null)
        idle()
        assertTrue("the first range's statistics don't finish this one", charts(view).isEmpty())
        assertTrue(HaText.ui("ui.panel.history.no_results_title") !in texts(view))
        // The second range's stream: it draws, and its statistics join it.
        subs[1].onEvent(doorStream("off" to nowMs), true)
        idle()
        assertEquals(1, charts(view).size)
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

    /** The sources list every picked entity: one a filter leaves out of the charts needs its state for its name and icon too. */
    @Test
    fun aPickedTargetTheFiltersLeaveOutIsAskedOfHaAndNamedInTheSources() {
        pickerAsked = ArrayList()
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true, types = listOf("binary_sensor"))
        assertEquals("only the door is queried", listOf(door), subs.single().let { s -> s.msg.getJSONArray("entity_ids").let { a -> (0 until a.length()).map(a::getString) } })
        assertEquals("both are asked for", setOf(door, temp), watched.toSet())
        layout(view)
        assertTrue("${texts(view)}", temp in texts(view))
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState(temp, "21.3", mapOf("friendly_name" to "Office Temperature", "device_class" to "temperature")))
        idle()
        layout(view)
        assertTrue("${texts(view)}", "Office Temperature" in texts(view) && temp !in texts(view))
    }

    @Test
    fun filtersThatLeaveNothingToQueryStillAskForThePickedTargets() {
        panel("/history?entity_id=$door%2C$temp&$range", types = listOf("light"))
        assertTrue("nothing is queried", subs.isEmpty())
        assertEquals(setOf(door, temp), watched.toSet())
    }

    private fun awaitThat(what: String, there: () -> Boolean) {
        repeat(1_000) {
            idle()
            if (there()) return
            Thread.sleep(2)
        }
        error("never: $what")
    }

    /** [from] to [to] seconds before the range's end, a value every four: 2,700 of them fill it. */
    private fun temps(from: Int, to: Int) = JSONObject().put("states", JSONObject().put(temp, JSONArray((from downTo to step 4).map {
        JSONObject().put("s", (200 + it % 17) / 10.0).put("lu", rangeEnd / 1000.0 - it)
    })))
    private val rangeEnd = java.time.Instant.parse("2025-12-10T16:00:00Z").toEpochMilli()

    private fun statsIn(view: HistoryPanelView) = org.robolectric.util.ReflectionHelpers.getField<Boolean>(view, "statsDone")

    private fun waiting(view: HistoryPanelView) =
        org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.cards.HistoryWork>(view, "work").waiting

    /** A long range's answers are joined, and its lines made, off the main thread: the spinner stays until they're there. */
    @Test
    fun aLongRangeLoadsUntilItsLinesAreMadeAndTheOldChartsStayForANewValue() {
        putTemp()
        val view = panel("/history?entity_id=$temp&$range")
        val held = java.util.concurrent.CountDownLatch(1)
        GraphWork.lines.execute { held.await() }
        try {
            subs[0].onEvent(temps(10_800, 8), true)
            answerStats()
            awaitThat("the lines are asked for") { waiting(view) }
            awaitThat("the statistics are there, and ask for them again") { statsIn(view) }
            assertTrue("no chart, no empty words", view.isLoading && charts(view).isEmpty())
            assertFalse(HaText.ui("ui.panel.history.no_results_title") in texts(view))
        } finally {
            held.countDown()
        }
        awaitThat("the chart, with no newer one on its way") { charts(view).isNotEmpty() && !waiting(view) }
        assertFalse(view.isLoading)
        val first = charts(view).single()
        val again = java.util.concurrent.CountDownLatch(1)
        GraphWork.lines.execute { again.await() }
        try {
            subs[0].onEvent(temps(4, 0), false)
            awaitThat("the new lines are asked for") { waiting(view) }
            assertEquals("the chart stays meanwhile", first, charts(view).single())
        } finally {
            again.countDown()
        }
        awaitThat("a new one") { charts(view).single() !== first }
    }

    /**
     * A long range asks for its lines twice, for the history and once more with the statistics. The first chart stays until the
     * second one's lines are made, and gives way to it at once: the panel is never empty in between (#4307).
     */
    @Test
    fun aChartStaysUntilTheNextOnesLinesAreMade() {
        putTemp()
        val view = panel("/history?entity_id=$temp&$range")
        val (one, two) = List(2) { java.util.concurrent.CountDownLatch(1) }
        GraphWork.lines.execute { one.await() }
        try {
            subs[0].onEvent(temps(10_800, 8), true)
            awaitThat("the history's lines are asked for") { waiting(view) }
            // Behind those, and before the ones the statistics ask for.
            GraphWork.lines.execute { two.await() }
            answerStats()
            awaitThat("the statistics are there") { statsIn(view) }
            one.countDown()
            awaitThat("the history's chart") { charts(view).isNotEmpty() }
            val first = charts(view).single()
            repeat(20) { idle(); Thread.sleep(2) }
            assertTrue("the next one is being made", waiting(view))
            assertEquals("it stays meanwhile", first, charts(view).single())
            assertFalse(view.isLoading)
            two.countDown()
            awaitThat("the next chart") { charts(view).single() !== first }
            assertFalse("the last one", waiting(view))
        } finally {
            one.countDown()
            two.countDown()
        }
    }

    @Test
    fun whatComesForALongRangeAfterItFailedOrAfterAnotherWasAskedForIsntShown() {
        putTemp()
        for (gone in listOf("failed", "another range")) {
            val view = panel("/history?entity_id=$temp&$range")
            val held = java.util.concurrent.CountDownLatch(1)
            GraphWork.lines.execute { held.await() }
            try {
                subs.last().onEvent(temps(10_800, 0), true)
                answerStats()
                awaitThat("the lines are asked for") { waiting(view) }
                if (gone == "failed") subs.last().onError(null) else HistoryPanelView::class.java.getDeclaredMethod("cancelLoad").apply { isAccessible = true }.invoke(view)
                idle()
            } finally {
                held.countDown()
            }
            // The lines thread is through with them, and so is the main one.
            val done = java.util.concurrent.CountDownLatch(1)
            GraphWork.lines.execute { done.countDown() }
            done.await()
            idle()
            assertTrue(gone, charts(view).isEmpty())
            if (gone == "failed") assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(view))
        }
    }

    /** The lines being made as the stream fails are of a history that's gone: the loading goes on until the statistics are there. */
    @Test
    fun aStreamThatFailsBeforeTheStatisticsAnswerLeavesItsLinesUndrawn() {
        putTemp()
        for (finger in listOf(false, true)) {
            val view = panel("/history?entity_id=$temp&$range")
            val held = java.util.concurrent.CountDownLatch(1)
            GraphWork.lines.execute { held.await() }
            val zoom = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.panels.HistoryZoom>(view, "zoom")
            val touched = org.robolectric.util.ReflectionHelpers.getField<MutableSet<ChartView>>(zoom, "touched")
            try {
                subs.last().onEvent(temps(10_800, 0), true)
                awaitThat("the lines are asked for") { waiting(view) }
                if (finger) {
                    // They're ready, but a finger is on the charts: they wait for it to go.
                    touched += ChartView(view.context, 1f)
                    held.countDown()
                    awaitThat("the lines") { !waiting(view) }
                }
                subs.last().onError(null)
                idle()
            } finally {
                held.countDown()
            }
            val done = java.util.concurrent.CountDownLatch(1)
            GraphWork.lines.execute { done.countDown() }
            done.await()
            idle()
            if (finger) {
                touched.clear()
                org.robolectric.util.ReflectionHelpers.getField<(() -> Unit)?>(zoom, "waiting")?.invoke()
                idle()
            }
            assertTrue("finger $finger: no chart", charts(view).isEmpty())
            assertTrue("finger $finger: still loading", view.isLoading)
            answerStats()
            awaitThat("nothing found") { HaText.ui("ui.panel.history.no_results_title") in texts(view) }
            assertFalse(view.isLoading)
        }
    }

    /** Statistics being read as Home Assistant refuses them, asked again: its last word counts. */
    @Test
    fun statisticsRefusedOnASecondAskingDontComeBackFromTheFirst() {
        val lost = JSONObject().put("code", "disconnected")
        metadata = { it(false, null, lost) }
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range")
        val held = java.util.concurrent.CountDownLatch(1)
        val reads = org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.Executor>(GraphWork, "executor")
        reads.execute { held.await() }
        try {
            statsCalls.removeAt(0)(true, JSONObject().put(solar, JSONArray((1_200 downTo 1).map {
                JSONObject().put("start", nowMs - it * 9_000L).put("end", nowMs - (it - 1) * 9_000L).put("state", it % 7)
            })), null)
            idle()
            assertTrue("they're being read", view.isLoading)
            metadata = { it(true, JSONArray(solarMetadata), null) }
            connection.toList().forEach { it(true) }
            idle()
            statsCalls.removeAt(0)(false, null, JSONObject().put("code", "unknown_error"))
            idle()
            assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(view))
        } finally {
            held.countDown()
        }
        // They're read, and any lines of them made.
        for (thread in listOf(reads, GraphWork.lines)) {
            val done = java.util.concurrent.CountDownLatch(1)
            thread.execute { done.countDown() }
            done.await()
            idle()
        }
        assertTrue("the refusal stands", charts(view).isEmpty())
        assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(view))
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
    fun removingATargetWaitsForHAAndHandsOffOnAnUnconfirmedWrite() {
        putDoor()
        val view = panel(wide = true)
        settle()
        val original = view.shown.path()
        var pending: ((RecorderPreferences?) -> Unit)? = null
        view.saveSources = { change, done ->
            assertEquals("{}", change.patch.getString("historyPickedValue"))
            pending = done
        }
        removeRow(view, "Front Door")
        assertEquals(original, view.shown.path())
        assertTrue(navigated.isEmpty() && frontend.isEmpty())
        assertTrue(all(view).filter { it.contentDescription == HaText.ui("ui.common.remove") }.none { it.isEnabled })
        fun pendingIndicator() = all(pane(view)).any { it is HaSpinner && it.visibility == View.VISIBLE }
        assertTrue("indicate a pending edit beside the confirmed sources", pendingIndicator())
        pending!!(null)
        assertTrue(!pendingIndicator())
        assertEquals(listOf("/history?$range"), frontend)
        assertTrue(navigated.isEmpty())
    }

    @Test
    fun losingTheReplyAfterHAStoredTheEditLetsTheStoredSelectionWin() {
        putDoor()
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
        settle()
        lateinit var stored: RecorderPreferences
        view.saveSources = { edit, done ->
            stored = RecorderPreferences.parse(edit.patch)
            done(null)
        }
        removeRow(view, "Front Door")
        assertEquals("/history?$range", frontend.single())
        val mounted = stored.applyTo(HistoryQuery.of(frontend.single(), nowMs))
        assertEquals(listOf(temp), mounted.entityIds)
    }

    @Test
    fun filterAndCalendarWaitForTheWriteAndHandOffTheConfirmedSelectionOnce() {
        putDoor()
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true)
        settle()
        lateinit var acknowledge: () -> Unit
        view.saveSources = { edit, done -> acknowledge = { done(RecorderPreferences.parse(edit.patch)) } }
        removeRow(view, "Front Door")
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        assertTrue("filter handoff while saving", frontend.isEmpty())
        val date = all(view).filterIsInstance<TextView>().single { " – " in it.text }
        val calendar = date.parent as View
        val pill = calendar.parent as View
        val controls = all(pill).filter { it.isClickable }.toList()
        assertEquals(3, controls.size)
        assertTrue(controls.none { it.isEnabled })
        assertTrue(pill.alpha < 1f)
        calendar.performClick()
        assertTrue("calendar handoff while saving", frontend.isEmpty())
        acknowledge()
        assertTrue(controls.all { it.isEnabled })
        assertEquals(1f, pill.alpha, 0f)
        assertEquals(listOf("/history?entity_id=$temp&$range"), frontend)
        assertTrue(navigated.isEmpty())
    }

    @Test
    fun aLateSourceWriteCannotReopenAPanelOrNavigateAfterStop() {
        putDoor()
        val view = panel(wide = true)
        settle()
        var reply: (() -> Unit)? = null
        view.saveSources = { change, done -> reply = { done(RecorderPreferences.parse(change.patch)) } }
        removeRow(view, "Front Door")
        view.stop()
        reply!!()
        assertTrue(navigated.isEmpty() && frontend.isEmpty())
    }

    @Test
    fun clearingOneFilterKeepsTheTargetsAndDoesNotChangeTheAddress() {
        putDoor()
        pickerAsked = ArrayList()
        val view = panel(wide = true, types = listOf("binary_sensor"))
        settle()
        val before = view.shown
        var saved: JSONObject? = null
        view.saveSources = { change, done ->
            saved = change.patch
            done(RecorderPreferences.parse(change.patch))
        }
        val clear = HaText.ui("ui.components.subpage-data-table.clear_filter")
        all(view).filter { it.contentDescription == clear }.last().performClick()
        assertEquals("{}", saved!!.getString("historySourceFilters"))
        assertEquals(1, saved.length())
        assertEquals(before.targets, view.shown.targets)
        assertTrue(!view.shown.filters.active)
        assertTrue(navigated.isEmpty() && frontend.isEmpty())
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
    fun typeSearchSavesTheVisibleKeyAndWaitsForConfirmation() {
        putDoor()
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        assertTrue("native Type", frontend.isEmpty())
        val search = all(pane(view)).filterIsInstance<android.widget.EditText>().single()
        search.requestFocus()
        search.setText("ConTAct")
        idle()
        layout(view)
        val changes = mutableListOf<dev.glassworks.engine.vitro.panels.RecorderEdit>()
        lateinit var confirm: () -> Unit
        view.saveSources = { edit, done ->
            changes += edit
            confirm = { done(RecorderPreferences.parse(edit.patch)) }
        }
        val row = all(pane(view)).single { it.tag == "binary_sensor" }
        row.performClick()
        row.performClick()
        assertEquals(listOf("binary_sensor"), changes.single().next.filters.types)
        assertTrue(view.shown.filters.types.isEmpty())
        confirm()
        idle()
        settle()
        layout(view)
        assertEquals(listOf("binary_sensor"), view.shown.filters.types)
        val restored = all(pane(view)).filterIsInstance<android.widget.EditText>().single()
        assertEquals("contact", restored.text.toString())
        assertEquals(restored.length(), restored.selectionStart)
        assertEquals(restored.length(), restored.selectionEnd)
        assertTrue(restored.hasFocus())
        restored.setText("no matches here")
        layout(view)
        assertTrue(all(pane(view)).none { it.tag == "binary_sensor" })
        tap(pane(view), HaText.ui("ui.common.clear"))
        layout(view)
        assertTrue(restored.text.isEmpty() && restored.hasFocus())
        assertTrue(all(pane(view)).any { it.tag == "binary_sensor" })
        assertEquals(1, changes.size)
        assertTrue(navigated.isEmpty())
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun aSecondTypeTapCannotOverwriteTheConfirmedSelectionWhileSourcesReload() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        pickerHeld = arrayListOf()
        fun choose(key: String) = all(pane(view)).single { it.tag == key }.performClick()
        choose("sensor")
        assertEquals(listOf("sensor"), view.shown.filters.types)
        assertTrue(pickerHeld!!.isNotEmpty())
        choose("light")
        assertEquals(listOf("sensor"), view.shown.filters.types)
        answerPicker()
        layout(view)
        choose("light")
        assertEquals(listOf("sensor", "light"), view.shown.filters.types)
    }

    @Test
    fun missingTypeTranslationsHandOffInsteadOfDisplayingSlugs() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        refuseWords = true
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        assertEquals(1, frontend.size)
    }

    @Test
    fun openingTypeReusesTheResolvedClassesAndShowsProgressUntilTranslated() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true, types = listOf("binary_sensor"))
        settle()
        pickerHeld = arrayListOf()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        fun loading() = all(pane(view)).any { it is HaSpinner && it.isShown }
        assertTrue(loading())
        assertEquals(1, pickerAsked!!.count { it.optString("type") == "get_states" })
        answerPicker()
        layout(view)
        assertTrue(!loading())
        assertTrue(all(pane(view)).any { it.tag == "binary_sensor" })
    }

    @Test
    fun aReattachedTypeListDropsTheOldResponseAndAcceptsTheNewOne() {
        val view = panel(wide = true)
        settle()
        pickerHeld = arrayListOf()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        val old = pickerHeld!!.toList()
        pickerHeld!!.clear()
        val parent = view.parent as ViewGroup
        parent.removeView(view)
        pickerAsked = arrayListOf()
        parent.addView(view)
        settle()
        old.forEach { it() }
        idle()
        assertTrue(frontend.isEmpty())
        answerPicker()
        layout(view)
        all(pane(view)).single { it.tag == "light" }.performClick()
        assertEquals(listOf("light"), view.shown.filters.types)
    }

    /** Same 1x geometry as the GeckoView captures, with two one-line entity targets. */
    private fun openSources(dark: Boolean): ViewGroup {
        panelTheme = testTheme(dark)
        putDoor()
        putTemp()
        pickerAsked = arrayListOf()
        (pickerAnswers.getValue("get_states") as JSONArray).put(JSONObject().put("entity_id", "binary_sensor.window")
            .put("attributes", JSONObject().put("device_class", "window")))
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true, types = listOf("binary_sensor/none"))
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        return pane(view)
    }

    private fun painted(v: View): android.graphics.Bitmap {
        val bitmap = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bitmap))
        return bitmap
    }

    private fun checkboxPixels(
        checked: Boolean, mixed: Boolean = false, scale: Float = 1f, vars: Map<String, String> = emptyMap(),
    ): android.graphics.Bitmap {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val theme = testTheme(false).copy(fontScale = scale, vars = vars)
        val box = dev.glassworks.engine.vitro.ui.HaCheckbox(testContext(activity, theme = theme), checked, mixed)
        val spec = View.MeasureSpec.makeMeasureSpec(20, View.MeasureSpec.EXACTLY)
        box.measure(spec, spec)
        box.layout(0, 0, 20, 20)
        return painted(box)
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun checkboxColorsFollowThemeReferencesAndTheNeutralPalette() {
        val vars = mapOf(
            "ha-checkbox-border-color" to "var(--ha-color-border-neutral-normal)",
            "ha-color-border-neutral-normal" to "var(--ha-color-neutral-60)",
            "ha-color-neutral-60" to "#724511",
            "ha-checkbox-checked-background-color" to "var(--ha-color-fill-primary-loud-resting)",
            "ha-color-fill-primary-loud-resting" to "var(--active)",
            "active" to "#000000",
            "ha-checkbox-checked-icon-color" to "var(--wa-color-brand-on-loud)",
            "wa-color-brand-on-loud" to "var(--contrast)",
            "contrast" to "#00ff00",
        )
        val border = 0xFF724511.toInt()
        assertEquals(border, checkboxPixels(false, vars = vars).getPixel(0, 10))
        assertEquals(border, checkboxPixels(false, vars = mapOf("ha-color-neutral-60" to "#724511")).getPixel(0, 10))
        val marked = checkboxPixels(false, mixed = true, vars = vars)
        assertEquals(android.graphics.Color.BLACK, marked.getPixel(5, 4))
        val center = marked.getPixel(10, 10)
        assertTrue(android.graphics.Color.green(center) > 180)
        assertEquals(0, android.graphics.Color.red(center))
        assertEquals(0, android.graphics.Color.blue(center))
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun doubleFontScaleKeepsBothMarksInsideTheFixedControl() {
        val tick = checkboxPixels(true, scale = 2f)
        val dash = checkboxPixels(false, mixed = true, scale = 2f)
        fun ink(image: android.graphics.Bitmap, y: Int) = (0 until 20).filter { x ->
            android.graphics.Color.red(image.getPixel(x, y)) > 64
        }
        // The 16-unit SVG grows up to the space inside the 2 px border.
        assertEquals((4..15).toList(), ink(dash, 10))
        assertTrue(2 in ink(tick, 12))
        assertTrue(15 in ink(tick, 5))
        for (y in 4..16) assertTrue(ink(tick, y).all { it in 2..17 })
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun typeCheckboxesDrawTheNeutralOutlineAndRoundEndedMarks() {
        for (dark in listOf(false, true)) {
            val pane = openSources(dark)
            fun box(key: String): android.graphics.Bitmap {
                val row = all(pane).single { it.tag == key } as ViewGroup
                val box = row.getChildAt(row.childCount - 1)
                assertEquals(20, box.width)
                assertEquals(20, box.height)
                assertEquals(4f, (box.background as android.graphics.drawable.GradientDrawable).cornerRadius, 0f)
                return painted(box)
            }
            val empty = box("binary_sensor/window")
            val border = if (dark) 0xFF7A7A7A.toInt() else 0xFF989898.toInt()
            assertEquals(border, empty.getPixel(1, 10))
            assertEquals(0, empty.getPixel(2, 10))
            assertEquals(0, empty.getPixel(0, 0))
            // A 2-unit round stroke in the scaled 16-unit icon. Its center falls between pixels.
            val mixed = box("binary_sensor")
            for (y in 8..11) {
                val span = (0 until 20).filter { x -> android.graphics.Color.red(mixed.getPixel(x, y)) > 128 }
                assertEquals(if (y in 9..10) (6..13).toList() else emptyList<Int>(), span)
            }
            for (y in 9..10) assertTrue(android.graphics.Color.red(mixed.getPixel(10, y)) in 180..220)
            val tick = box("binary_sensor/none")
            assertTrue(android.graphics.Color.red(tick.getPixel(4, 11)) > 190)
            assertEquals(panelTheme.primaryColor, tick.getPixel(7, 10))
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun sourcesGroupRoundsTheBandAndCentersItsLabelsOnGeckoBaselines() {
        for (dark in listOf(false, true)) {
            val pane = openSources(dark)
            val bitmap = painted(pane)
            assertEquals(if (dark) 0xFF141414.toInt() else 0xFFF3F3F3.toInt(), bitmap.getPixel(120, 73))
            assertEquals(0, bitmap.getPixel(17, 73))
            // ha-target-picker-item-row uses on-neutral-normal, distinct from secondary text in dark mode.
            val name = all(pane).filterIsInstance<TextView>().single { it.text.toString() == "Front Door" }
            val row = name.parent.parent as ViewGroup
            val icon = row.getChildAt(0) as dev.glassworks.engine.vitro.ui.MdiIconView
            assertEquals(if (dark) 0xFF989898.toInt() else 0xFF5E5E5E.toInt(), icon.tintColor)
            fun baseline(text: String): Int {
                val label = all(pane).filterIsInstance<TextView>().single { it.text.toString() == text }
                val rect = android.graphics.Rect()
                pane.offsetDescendantRectToMyCoords(label, rect)
                return rect.top + label.baseline
            }
            assertEquals(94, baseline(HaText.ui("ui.components.target-picker.type.entities")))
            assertEquals(138, baseline("Front Door"))
            assertEquals(194, baseline("Office Temperature"))
            assertEquals(308, baseline(HaText.ui("ui.components.filter-entity-types.caption")))
        }
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-hdpi")
    fun theExpandedFilterKeepsItsContentHeightInsideTheScrolledSourcesPane() {
        val pane = openSources(dark = true)
        val scroll = all(pane).filterIsInstance<android.widget.ScrollView>().single()
        val field = all(pane).filterIsInstance<android.widget.EditText>().single().parent as View
        for (height in listOf(636, 564)) {
            pane.measure(View.MeasureSpec.makeMeasureSpec(509, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            pane.layout(0, 0, 509, height)
            scroll.scrollTo(0, pane.height)
            val rect = android.graphics.Rect(0, 0, field.width, field.height)
            pane.offsetDescendantRectToMyCoords(field, rect)
            // From the bottom: min(360 CSS px, scrollport) of filter content, including
            // the Type header (48), gap (4) and field (40). The border sits outside it.
            assertEquals(height - minOf(540, height - 84) + 138, rect.bottom)
        }
    }

    @Test
    fun theSearchClearButtonUsesTheInputTintAndRestoresTheUnfilteredList() {
        for (dark in listOf(false, true)) {
            val pane = openSources(dark)
            val search = all(pane).filterIsInstance<android.widget.EditText>().single()
            val clear = all(search.parent as View).single { it.contentDescription == HaText.ui("ui.common.clear") }
                as dev.glassworks.engine.vitro.ui.MdiIconView
            assertEquals(View.GONE, clear.visibility)
            search.setText("absent")
            val list = all(pane).filterIsInstance<android.widget.ListView>().single()
            assertEquals(0, list.count)
            assertEquals(View.VISIBLE, clear.visibility)
            assertEquals(if (dark) 0xFFCCCCCC.toInt() else 0xFF5E5E5E.toInt(), clear.tintColor)
            clear.performClick()
            assertTrue(search.hasFocus())
            assertTrue(search.text.isEmpty())
            assertTrue(list.count > 0)
            assertEquals(View.GONE, clear.visibility)
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun sourcesActionsAlignAndSearchUsesTheInputPalette() {
        for (dark in listOf(false, true)) {
            val pane = openSources(dark)
            val header = pane.getChildAt(0) as ViewGroup
            val chip = header.getChildAt(0)
            assertEquals(12, chip.top)
            assertEquals(38, android.graphics.Color.alpha(painted(chip).getPixel(16, 4)))
            val clear = HaText.ui("ui.components.subpage-data-table.clear_filter")
            val buttons = all(pane).filter { it.contentDescription == clear }.toList()
            assertEquals(listOf(275, 275), buttons.map { it.left })
            val search = all(pane).filterIsInstance<android.widget.EditText>().single()
            assertEquals(0xFF989898.toInt(), search.currentHintTextColor)
            assertEquals(if (dark) 0xFF5E5E5E.toInt() else 0xFFE6E6E6.toInt(), painted(search.parent as View).getPixel(40, 0))
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun sourceControlsSnapAfterTheFractionalLabelAdvance() {
        val pane = openSources(false)
        val chip = (pane.getChildAt(0) as ViewGroup).getChildAt(0)
        val label = all(chip).filterIsInstance<TextView>().single()
        // 8 + 18 + 8 before the label and 16 after. Type has 8 before the badge.
        fun advance(v: TextView) = Math.round(v.paint.getRunAdvance(v.text, 0, v.length(), 0, v.length(), false, v.length()))
        assertEquals(50 + advance(label), chip.width)
        val type = all(pane).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui("ui.components.filter-entity-types.caption") }
        val badge = all(type.parent as View).filterIsInstance<TextView>().single { it.text.toString() == "1" }
        assertEquals(type.left + advance(type) + 8, badge.left)
        assertEquals(12, badge.baseline)
        assertEquals(5, badge.paddingLeft + badge.layout.getLineLeft(0).toInt())

        // The host font need not have the same fractional advance as the device's for a particular count.
        val ctx = testContext(pane.context, theme = panelTheme)
        for (count in listOf(1, 10)) {
            val sample = dev.glassworks.engine.vitro.panels.sourcesChip(ctx, "Sources: $count", true) {}
            sample.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.makeMeasureSpec(32, View.MeasureSpec.EXACTLY))
            val value = all(sample).filterIsInstance<TextView>().single()
            assertEquals(50 + advance(value), sample.measuredWidth)
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h1920dp-mdpi")
    fun addTargetTextStartsAtTheSlotGapWithoutAnotherCenteringPass() {
        val pane = openSources(false)
        val label = all(pane).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui("ui.components.target-picker.add_target") }
        assertEquals(9 + 24 + 4, label.left)
        assertEquals(android.text.Layout.Alignment.ALIGN_NORMAL, label.layout.alignment)
    }

    @Test
    fun mixedTypeAnnouncesPartialSelectionAndUsesTheTheme() {
        // HA's page has `--ha-color-fill-primary-loud-resting` with every theme: the checked box's fill follows it.
        panelTheme = panelTheme.copy(
            primaryColor = android.graphics.Color.MAGENTA,
            vars = panelTheme.vars + ("ha-color-fill-primary-loud-resting" to "#ff00ff"),
        )
        pickerAsked = arrayListOf()
        (pickerAnswers.getValue("get_states") as JSONArray).put(JSONObject().put("entity_id", "binary_sensor.window")
            .put("attributes", JSONObject().put("device_class", "window")))
        val view = panel(wide = true, types = listOf("binary_sensor/none"))
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        val parent = all(pane(view)).single { it.tag == "binary_sensor" } as ViewGroup
        val info = parent.createAccessibilityNodeInfo()
        assertTrue(info.isCheckable)
        val partial = HaText.ui("ui.components.list-item-option.partly_selected")
        assertTrue(partial.isNotBlank())
        assertEquals(partial, info.stateDescription?.toString())
        val box = parent.getChildAt(parent.childCount - 1)
        assertEquals(panelTheme.primaryColor, (box.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor)
    }

    @Test
    @Config(sdk = [29])
    fun mixedTypeIncludesTheStateInTheSpokenLabelBeforeAndroidEleven() {
        pickerAsked = arrayListOf()
        (pickerAnswers.getValue("get_states") as JSONArray).put(JSONObject().put("entity_id", "binary_sensor.window")
            .put("attributes", JSONObject().put("device_class", "window")))
        val view = panel(wide = true, types = listOf("binary_sensor/none"))
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        val info = all(pane(view)).single { it.tag == "binary_sensor" }.createAccessibilityNodeInfo()
        assertEquals("Contact sensor, " + HaText.ui("ui.components.list-item-option.partly_selected"), info.contentDescription)
    }

    @Test
    fun expandedTypeCapsItsMinimumAtTheScrollablePaneHeight() {
        pickerAsked = arrayListOf()
        val view = panel("/history?entity_id=$door%2C$temp%2C$kitchen&$range", wide = true)
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        val scale = view.resources.displayMetrics.density
        fun checkHeight(height: Int) {
            view.measure(View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((scale * height).toInt(), View.MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val header = all(pane(view)).first { it.contentDescription == HaText.ui("ui.components.filter-entity-types.caption") }
            val viewport = all(pane(view)).filterIsInstance<android.widget.ScrollView>().single()
            assertTrue(viewport.height > 0)
            assertEquals(minOf(viewport.height, (scale * 360).toInt()), (header.parent as View).height)
        }
        checkHeight(350)
        checkHeight(520)
    }

    @Test
    fun savingDisablesVisibleAndRebuiltTypeOptionsUntilReloadFinishes() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        fun row(key: String) = all(pane(view)).single { it.tag == key }
        lateinit var confirm: () -> Unit
        var writes = 0
        view.saveSources = { edit, done ->
            writes++
            confirm = { done(RecorderPreferences.parse(edit.patch)) }
        }
        val original = row("binary_sensor")
        original.performClick()
        assertTrue(!original.isEnabled && !original.createAccessibilityNodeInfo().isEnabled)
        assertTrue(original.alpha < 1f)
        all(pane(view)).filterIsInstance<android.widget.EditText>().single().setText("light")
        layout(view)
        val rebuilt = row("light")
        assertTrue(!rebuilt.isEnabled && !rebuilt.createAccessibilityNodeInfo().isEnabled)
        rebuilt.performClick()
        assertEquals(1, writes)
        confirm()
        idle()
        settle()
        layout(view)
        val enabled = row("light")
        assertTrue(enabled.isEnabled && enabled.createAccessibilityNodeInfo().isEnabled)
        assertEquals(1f, enabled.alpha, 0f)
        enabled.performClick()
        assertEquals(2, writes)
    }

    @Test
    fun integrationsUseHaDomainIconsThenReserveTheBrandSlot() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        layout(view)
        fun first(key: String) = (all(pane(view)).single { it.tag == key } as ViewGroup).getChildAt(0)
        val demo = first("demo") as dev.glassworks.engine.vitro.ui.MdiIconView
        assertEquals("mdi:home-assistant", demo.icon)
        val brand = first("hue")
        assertTrue(brand is android.widget.ImageView)
        assertEquals(demo.width, brand.width)
        assertEquals(1, pickerAsked!!.count { it.optString("type") == "brands/access_token" })
        val watching = connection.size
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        assertEquals(watching - 1, connection.size)
    }

    @Test
    fun missingIntegrationTitlesHandOffEvenWhenManifestsArrive() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        refuseWords = true
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        assertEquals(1, frontend.size)
        assertTrue(all(pane(view)).none { it.tag == "hue" })
    }

    @Test
    fun eachFilterKeepsItsOwnSearchAcrossSwitchesSavesAndCollapse() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        val type = HaText.ui("ui.components.filter-entity-types.caption")
        val integrations = HaText.ui("ui.panel.config.integrations.caption")
        fun toggle(label: String) {
            tap(view, label)
            layout(view)
        }
        fun field() = all(pane(view)).filterIsInstance<android.widget.EditText>().single()
        fun expect(text: String, found: String, absent: String) {
            assertEquals(text, field().text.toString())
            assertEquals(text.length, field().selectionStart)
            assertEquals(text.length, field().selectionEnd)
            assertTrue(all(pane(view)).any { it.tag == found })
            assertTrue(all(pane(view)).none { it.tag == absent })
        }
        toggle(type)
        field().setText("contact")
        toggle(integrations)
        assertEquals("", field().text.toString())
        field().setText("phil")
        layout(view)
        all(pane(view)).single { it.tag == "hue" }.performClick()
        idle()
        settle()
        layout(view)
        toggle(type)
        expect("contact", "binary_sensor", "light")
        toggle(integrations)
        expect("phil", "hue", "demo")
        toggle(integrations)
        toggle(integrations)
        expect("phil", "hue", "demo")
        tap(pane(view), HaText.ui("ui.common.clear"))
        toggle(type)
        expect("contact", "binary_sensor", "light")
        toggle(integrations)
        assertEquals("", field().text.toString())
        assertTrue(all(pane(view)).any { it.tag == "demo" })
    }

    @Test
    fun switchingFiltersRestoresOnlyTheirOwnSelectionsAndExpandedRows() {
        pickerAsked = arrayListOf()
        (pickerAnswers.getValue("get_states") as JSONArray).put(JSONObject().put("entity_id", "binary_sensor.window")
            .put("attributes", JSONObject().put("device_class", "window")))
        val view = panel(wide = true)
        settle()
        val type = HaText.ui("ui.components.filter-entity-types.caption")
        val integrations = HaText.ui("ui.panel.config.integrations.caption")
        fun open(label: String) {
            tap(view, label)
            layout(view)
        }
        fun row(key: String) = all(pane(view)).single { it.tag == key }
        fun select(key: String) {
            row(key).performClick()
            idle()
            settle()
            layout(view)
        }
        fun checked(key: String) = row(key).createAccessibilityNodeInfo().isChecked

        open(type)
        tap(row("binary_sensor"), HaText.ui("ui.components.filter-entity-types.expand"))
        layout(view)
        select("binary_sensor/none")
        open(integrations)
        assertFalse(checked("hue"))
        select("hue")
        open(type)
        assertTrue(checked("binary_sensor/none"))
        assertFalse(checked("binary_sensor/window"))
        assertEquals(setOf("binary_sensor"), pane(view).state.filter!!.expanded)
        open(integrations)
        assertTrue(checked("hue"))
        assertFalse(checked("demo"))
        assertEquals(listOf("binary_sensor/none"), view.shown.filters.types)
        assertEquals(listOf("hue"), view.shown.filters.integrations)
        assertTrue("Integrations restored Type expansion", pane(view).state.filter!!.expanded.isEmpty())
    }

    @Test
    fun switchingToIntegrationsReplacesTypeAndWritesTheTranslatedResultsDomain() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true, types = listOf("binary_sensor"))
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        assertTrue(all(pane(view)).any { it.tag == "binary_sensor" })
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        layout(view)
        fun field() = all(pane(view)).filterIsInstance<android.widget.EditText>().single()
        assertTrue(frontend.isEmpty())
        assertTrue(all(pane(view)).none { it.tag == "binary_sensor" })
        field().requestFocus()
        field().setText("PHIL")
        assertEquals("phil", field().text.toString())
        assertEquals(4, field().selectionStart)
        assertEquals(4, field().selectionEnd)
        layout(view)
        assertTrue(all(pane(view)).none { it.tag == "demo" })
        all(pane(view)).single { it.tag == "hue" }.performClick()
        idle()
        settle()
        layout(view)
        assertEquals(listOf("hue"), view.shown.filters.integrations)
        assertEquals(listOf("binary_sensor"), view.shown.filters.types)
        assertEquals("phil", field().text.toString())
        assertEquals(field().length(), field().selectionStart)
        assertEquals(field().length(), field().selectionEnd)
        assertTrue(field().hasFocus())
        assertTrue(frontend.isEmpty())
        assertTrue(navigated.isEmpty())
    }

    @Test
    fun typeRequestsKeepTheFullLanguageTag() {
        val previous = HaLocale.current
        try {
            pickerAsked = arrayListOf()
            val view = panel(wide = true)
            settle()
            HaLocale.set(previous.copy(language = "zh-Hant"), notify = false)
            tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
            val requests = pickerAsked!!.filter { it.optString("type") == "frontend/get_translations" }
            assertEquals(setOf("title", "entity_component"), requests.map { it.getString("category") }.toSet())
            assertTrue(requests.all { it.getString("language") == "zh-Hant" })
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun aNewClassWhileTypeIsOpenPreventsBroadeningTheSavedFilter() {
        pickerAsked = arrayListOf()
        val states = pickerAnswers.getValue("get_states") as JSONArray
        fun add(dc: String) {
            states.put(JSONObject().put("entity_id", "binary_sensor.$dc").put("attributes", JSONObject().put("device_class", dc)))
        }
        add("door")
        val view = panel(wide = true, types = listOf("binary_sensor/none"))
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        val row = all(pane(view)).single { it.tag == "binary_sensor/door" }
        add("motion") // Not a watched target. HA now has a third class.
        row.performClick()
        idle()
        settle()
        layout(view)
        assertEquals(listOf("binary_sensor/none", "binary_sensor/door"), view.shown.filters.types)
        assertTrue(all(pane(view)).any { it.tag == "binary_sensor/motion" })
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun closingTypeWhileAClassChoiceIsBeingVerifiedDropsTheEdit() {
        pickerAsked = arrayListOf()
        val states = pickerAnswers.getValue("get_states") as JSONArray
        states.put(JSONObject().put("entity_id", "binary_sensor.side").put("attributes", JSONObject().put("device_class", "door")))
        val view = panel(wide = true, types = listOf("binary_sensor/none"))
        settle()
        val header = HaText.ui("ui.components.filter-entity-types.caption")
        tap(view, header)
        layout(view)
        pickerHeld = arrayListOf()
        view.saveSources = { _, _ -> error("No stale write after leaving Type") }
        val row = all(pane(view)).single { it.tag == "binary_sensor/door" }
        repeat(2) { row.performClick() }
        assertEquals(1, pickerHeld!!.size)
        tap(view, header)
        answerPicker()
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun stoppedTypeReadCannotHandOffThePreviousPage() {
        val view = panel(wide = true)
        settle()
        pickerHeld = arrayListOf() // HA will refuse get_states after navigation.
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        assertTrue(pickerHeld!!.isNotEmpty())
        view.stop()
        answerPicker()
        assertTrue("late refusal must not leave the new page", frontend.isEmpty())
    }

    @Test
    fun typeChildClickUsesItsKeyAndKeepsTheDomainOpenAfterTheWrite() {
        pickerAsked = arrayListOf()
        val states = pickerAnswers.getValue("get_states") as JSONArray
        states.put(JSONObject().put("entity_id", "binary_sensor.side").put("attributes", JSONObject().put("device_class", "door")))
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        layout(view)
        fun options() = all(pane(view)).filter { it.tag is String && it.tag.toString().startsWith("binary_sensor/") }
        assertTrue(options().none())
        tap(view, HaText.ui("ui.components.filter-entity-types.expand"))
        layout(view)
        assertEquals(listOf("binary_sensor/door", "binary_sensor/none"), options().map { it.tag }.toList())
        options().last().performClick()
        idle()
        settle()
        layout(view)
        assertEquals(listOf("binary_sensor/none"), view.shown.filters.types)
        assertEquals("binary_sensor/none", options().single { it.createAccessibilityNodeInfo().isChecked }.tag)
        val checked = options().last().createAccessibilityNodeInfo()
        assertTrue("HA exposes a checked option", checked.isCheckable && checked.isChecked)
        options().first().performClick()
        idle()
        settle()
        layout(view)
        assertEquals(listOf("binary_sensor"), view.shown.filters.types)
        assertEquals(2, options().count { it.createAccessibilityNodeInfo().isChecked })
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun closingTypeDropsALateStateSnapshot() {
        pickerAsked = arrayListOf()
        val view = panel(wide = true)
        settle()
        pickerHeld = arrayListOf()
        repeat(2) { tap(view, HaText.ui("ui.components.filter-entity-types.caption")) }
        assertTrue(pickerHeld!!.isNotEmpty())
        answerPicker()
        assertTrue(all(pane(view)).none { it is android.widget.EditText })
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun wideAddTargetWithoutHasListsAndTheFiltersOpenHasPicker() {
        putDoor()
        val view = panel(wide = true)
        settle()
        // HA refuses the picker's reads: HA's own picker.
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        assertEquals(null, view.shownPicker)
        tap(view, HaText.ui("ui.components.filter-entity-types.caption"))
        tap(view, HaText.ui("ui.panel.config.integrations.caption"))
        assertEquals(List(3) { "/history?entity_id=$door&$range" }, frontend)
    }

    private fun item(r: dev.glassworks.engine.vitro.panels.TargetPickerItems.Row) =
        r as? dev.glassworks.engine.vitro.panels.TargetPickerItems.Row.Item

    private fun shownItems(view: HistoryPanelView) = view.shownPicker!!.shownRows.mapNotNull { item(it)?.primary }

    @Test
    fun parityFreezesOnlyThePickerCaretAndKeepsTheSearchFocused() {
        putDoor()
        pickerAsked = ArrayList()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val search = all(view.shownPicker!!.searchField).filterIsInstance<android.widget.EditText>().single()
        assertTrue(search.requestFocus())
        search.setText("office")
        search.setSelection(3)
        assertTrue(search.isCursorVisible)
        // The picker overlays the panel as a sibling in the page.
        dev.glassworks.engine.vitro.device.VitroDump.holdStill(view.parent as ViewGroup)
        assertFalse(search.isCursorVisible)
        assertTrue(search.isFocused)
        assertEquals("office", search.text.toString())
        assertEquals(3, search.selectionStart)
    }

    @Test
    fun wideAddTargetOpensThePickerAndAnEntityPickedIsAddedNatively() {
        putDoor()
        pickerAsked = ArrayList()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        // HA's lists asked once each; the door already picked isn't offered again.
        assertEquals(pickerAnswers.keys.toSet(), pickerAsked!!.map { it.getString("type") }.toSet())
        assertEquals(pickerAnswers.size, pickerAsked!!.size)
        assertTrue(shownItems(view).toString(), shownItems(view).containsAll(listOf("Kitchen Ceiling", "Office Temperature", "Ceiling Lamp", "Kitchen", "Office", "Ground Floor", "Night")))
        assertTrue("Front Door" !in shownItems(view))
        // A search narrows it as HA's does.
        picker.type("office temp")
        idle()
        assertEquals("Office Temperature", shownItems(view).first())
        // Picked: added last, natively, and the picker closes.
        picker.pick(picker.shownRows.indexOfFirst { item(it)?.primary == "Office Temperature" })
        idle()
        assertEquals(null, view.shownPicker)
        assertEquals("/history?entity_id=$door%2C$temp&$range", navigated.last())
        assertTrue(frontend.isEmpty())
    }

    @Test
    fun wideTheSectionChipsNarrowThePickerToOneSection() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        tap(picker, HaText.ui("ui.components.target-picker.type.devices"))
        assertEquals(listOf("Ceiling Lamp"), shownItems(view))
        // The chip on again: every section.
        tap(picker, HaText.ui("ui.components.target-picker.type.devices"))
        assertTrue(shownItems(view).containsAll(listOf("Kitchen Ceiling", "Ceiling Lamp", "Night")))
        tap(picker, HaText.ui("ui.components.target-picker.type.labels"))
        assertEquals(listOf("Night"), shownItems(view))
    }

    @Test
    fun wideADevicePickedIsRoutedAsANavigationTo() {
        pickerAsked = ArrayList()
        putDoor()
        val routed = ArrayList<String>()
        val view = panel(wide = true, reroute = { url -> routed += url; if ("device_id" in url) "a device" else null })
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        picker.pick(picker.shownRows.indexOfFirst { item(it)?.primary == "Ceiling Lamp" })
        idle()
        assertEquals(listOf("/history?entity_id=$door&device_id=dev_lamp&$range"), frontend)
        assertEquals(null, view.shownPicker)
    }

    @Test
    fun aTapOutsideThePickerClosesIt() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        picker.performClick()
        idle()
        assertEquals(null, view.shownPicker)
        assertEquals(null, picker.parent)
        assertTrue(navigated.isEmpty() && frontend.isEmpty())
    }

    @Test
    fun anEntityTheDashboardDoesntFollowHasItsIconFromThePickersStates() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        // The kitchen light is in no card (not in the store): `state-badge` draws it from the picker's own states, its
        // icon attribute and its active color, as it does the door's from the store.
        val (icon, color) = picker.rowIcon(kitchen)!!
        assertEquals("mdi:ceiling-light", icon)
        val (_, offColor) = picker.rowIcon(temp)!!
        assertTrue("on: the light's active color, not the secondary text's", color != offColor)
    }

    @Test
    fun thePaneClosedWhileThePickerLoadsOpensNothing() {
        pickerAsked = ArrayList()
        pickerHeld = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val failures = dev.glassworks.engine.vitro.VitroFailures.contained
        // HA hasn't answered; the pane's chip closes the pane, Add target with it.
        val label = HaText.ui("ui.panel.history.sources_count", "count" to 1)
        all(view).filterIsInstance<TextView>().single { it.text.toString() == label }.let { (it.parent as View).performClick() }
        idle()
        assertTrue(!view.paneShown)
        answerPicker()
        assertEquals(null, view.shownPicker)
        assertTrue(frontend.isEmpty())
        // Not anchored to the button the pane took with it (that throws, and the guarded handler reports it).
        assertEquals(failures, dev.glassworks.engine.vitro.VitroFailures.contained)
        // Reopened, Add target opens it again.
        all(view).filterIsInstance<TextView>().single { it.text.toString() == label }.let { (it.parent as View).performClick() }
        idle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        answerPicker()
        assertTrue(view.shownPicker != null)
    }

    @Test
    fun aPickerLoadThePanelStoppedOpensNothing() {
        pickerAsked = ArrayList()
        pickerHeld = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        // Stopped (the engine's page changed) while HA answers, the panel still on screen: that load is over.
        view.stop()
        answerPicker()
        assertEquals(null, view.shownPicker)
    }

    @Test
    fun aPickerLoadThePanelLeftNeitherOpensNorHandsOff() {
        pickerHeld = ArrayList() // HA refuses, late
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val host = view.parent as ViewGroup
        (host.parent as ViewGroup).removeView(host)
        idle()
        answerPicker()
        assertEquals(null, view.shownPicker)
        assertTrue("no hand-off from a page already left: $frontend", frontend.isEmpty())
    }

    private fun enter(picker: View) {
        all(picker).filterIsInstance<android.widget.EditText>().single().onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
        idle()
    }

    @Test
    fun enterPicksTheTopMatchTheOnlyOptionOrNothing() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        // No search, several options: nothing is highlighted, and Enter picks nothing (`_initializeSelectedIndex`).
        enter(view.shownPicker!!)
        assertTrue("still open", view.shownPicker != null)
        assertTrue(navigated.isEmpty())
        // A search highlights its top match, and Enter (or the keyboard's Search) picks it.
        view.shownPicker!!.type("office temp")
        idle()
        enter(view.shownPicker!!)
        assertEquals(null, view.shownPicker)
        assertEquals("/history?entity_id=$door%2C$temp&$range", navigated.last())
        // One option (the Labels chip): Enter picks it, searched or not. (Add target waits for the new history.)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        tap(view.shownPicker!!, HaText.ui("ui.components.target-picker.type.labels"))
        enter(view.shownPicker!!)
        assertEquals(null, view.shownPicker)
        assertTrue(navigated.last(), navigated.last().contains("label_id=night"))
    }

    @Test
    fun thePopoverFlipsOverAddTargetWhenItsResultsDontFitUnder() {
        val place = dev.glassworks.engine.vitro.panels.TargetPickerView.Companion::popoverPlacement
        // 600 px tall at 1x: the cap is min(70vh, 400) = 400.
        assertEquals("room under it", 100 to 400, place(600, 60, 100, 16, 1f))
        // Add target near the bottom (a 1024 x 600 panel with five targets): over it, its whole cap.
        assertEquals("flipped over it", 80 to 400, place(600, 480, 520, 16, 1f))
        // Room for the cap on neither side: the side with more, as tall as it less 16 px (`auto-size-padding`).
        assertEquals("under, the roomier", 300 to 284, place(600, 260, 300, 16, 1f))
        assertEquals("over, the roomier", 16 to 314, place(600, 330, 370, 16, 1f))
    }

    private fun backClosesOnlyThePicker(view: HistoryPanelView) {
        val picker = view.shownPicker!!
        assertTrue("the picker has focus", picker.hasFocus())
        // Through the window, as the Back key comes: the picker takes it, so the activity's Back never runs.
        val root = picker.rootView
        assertTrue(root.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)))
        assertTrue(root.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)))
        idle()
        assertEquals(null, view.shownPicker)
        assertTrue(view.isAttachedToWindow && view.paneShown)
        assertEquals(0, backs)
        assertTrue(navigated.isEmpty() && frontend.isEmpty())
    }

    @Test
    fun backClosesThePickerAndStaysOnThePanel() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        backClosesOnlyThePicker(view)
        // With the search field focused (typing), Back still closes the picker first.
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val again = view.shownPicker!!
        all(again).filterIsInstance<android.widget.EditText>().single().requestFocus()
        again.rootView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
        again.rootView.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ESCAPE))
        idle()
        assertEquals(null, view.shownPicker)
    }

    @Test
    fun backClosesThePickerAfterFilteringOutTheSelectedRowAndAfterTappingASection() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        // ListView owns keyboard focus for its selected row. Remove that row without refocusing Search.
        val list = picker.rowList
        assertTrue(list.requestFocusFromTouch())
        list.setSelection(picker.shownRows.indexOfFirst { item(it)?.target == kitchen })
        idle()
        assertTrue(list.isFocused)
        assertEquals(kitchen, item(picker.shownRows[list.selectedItemPosition])?.target)
        picker.type("office temp")
        idle()
        assertTrue(picker.shownRows.none { item(it)?.target == kitchen })
        assertEquals("Office Temperature", shownItems(view).first())
        backClosesOnlyThePicker(view)

        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        tap(view.shownPicker!!, HaText.ui("ui.components.target-picker.type.devices"))
        assertEquals(listOf("Ceiling Lamp"), shownItems(view))
        backClosesOnlyThePicker(view)
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-finger-keyshidden-nokeys")
    fun openingThePickerOnATouchPanelFocusesSearchWithoutShowingTheKeyboard() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        val keyboard = shadowOf(view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
        assertFalse(keyboard.isSoftInputVisible)
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        val search = all(picker.searchField).filterIsInstance<android.widget.EditText>().single()
        assertTrue(search.isFocused)
        assertFalse(keyboard.isSoftInputVisible)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun thePickerIsAPopoverWhereHaOpensOneAndASheetWhereNarrow() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        assertTrue("1280 x 800: a popover", !view.shownPicker!!.isSheet)
        assertEquals("no scrim under a popover", null, view.shownPicker!!.background)
    }

    @Test
    fun thePickerIsASheetUpTo870Wide() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        assertTrue("720 wide: a sheet", view.shownPicker!!.isSheet)
        // HA's scrim, `brightness(68%)`: black at 32 % over the page.
        assertEquals(0x52000000, (view.shownPicker!!.background as android.graphics.drawable.ColorDrawable).color)
    }

    @Test
    fun thePanelDetachedWithThePickerOpenLeavesNoPicker() {
        pickerAsked = ArrayList()
        putDoor()
        val view = panel(wide = true)
        settle()
        tap(view, HaText.ui("ui.components.target-picker.add_target"))
        val picker = view.shownPicker!!
        val host = view.parent as ViewGroup
        // As a page change drops the page (setContentView): the host detaches, walking its children in order, the panel
        // before the picker. The walk survives, and the picker goes after it.
        (host.parent as ViewGroup).removeView(host)
        idle()
        assertEquals(null, view.shownPicker)
        assertEquals(null, picker.parent)
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-hdpi")
    fun missingSourcesStackTheirTwoLinesAtGeckoBaselines() {
        val ids = listOf("sensor.missing_meter", "sensor.missing_lamp", "sensor.missing_door")
        val view = panel("/history?entity_id=${ids.joinToString("%2C")}&$range", wide = true)
        store.markSnapshot(emptySet())
        idle()
        layout(view)
        val labels = all(pane(view)).filterIsInstance<TextView>().toList()
        val names = ids.map { id -> labels.single { it.text.toString() == id } }
        val warnings = labels.filter { it.text.toString() == HaText.ui("ui.components.target-picker.entity_not_found") }
        val rows = names.map { it.parent.parent as ViewGroup }
        val group = rows.first().parent as ViewGroup
        fun baseline(label: TextView): Int {
            val rect = android.graphics.Rect()
            group.offsetDescendantRectToMyCoords(label, rect)
            return rect.top + label.baseline - rows.first().top
        }
        // wide/history-panel-no-results: GeckoView puts the baselines 42 and 72 px down the first
        // row. The next row starts 65.6 CSS px (98.4 device px) later, before snapping.
        assertEquals(listOf(98, 99, 98), rows.map { it.height })
        assertEquals(listOf(42, 140, 239), names.map(::baseline))
        assertEquals(listOf(72, 170, 269), warnings.map(::baseline))
        fun childTops(index: Int) = rows.map { it.top - rows.first().top + it.getChildAt(index).top }
        assertEquals("entity icons", listOf(31, 130, 228), childTops(0))
        assertEquals("remove buttons", listOf(25, 124, 222), childTops(2))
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
    fun changingTheRangeClearsTheOldChartWhileSavedTypesResolve() {
        putDoor()
        pickerAsked = ArrayList()
        val view = panel(wide = true, types = listOf("binary_sensor"))
        subs.single().onEvent(doorStream("off" to nowMs), true)
        answerStats()
        assertEquals(1, charts(view).size)
        pickerHeld = ArrayList()
        all(view).first { it.contentDescription == HaText.ui("ui.common.next") }.performClick()
        idle()
        assertEquals(1, pickerHeld!!.size)
        assertTrue("the old chart cannot appear under the new dates", charts(view).isEmpty())
        answerPicker()
        assertEquals(2, subs.size)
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
    fun aSeriesOfOnlyUnavailableStatesHasNoValueAxisAndTakesNoneFromAnother() {
        // #3759: the chart is there, with its unit and times, and no numbers beside it.
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState(temp, "unavailable", mapOf("friendly_name" to "Office", "unit_of_measurement" to "°C", "device_class" to "temperature")))
        // From 1:22 on: between two time labels, as one at the very start would move the plot in for itself.
        val later = range.replace("13%3A00", "13%3A22")
        val hall = "sensor.hall_temperature"
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState(hall, "20", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C", "device_class" to "temperature")))
        fun states(vararg steps: Pair<String, Long>) = JSONArray(steps.map { (s, ago) -> JSONObject().put("s", s).put("lu", (nowMs - ago) / 1000.0) })
        val gone = states("unavailable" to 10_000_000L, "unknown" to 7_200_000L, "unavailable" to 3_600_000L)
        var unitAt = 0f
        var unitY = 0f
        fun numbers(url: String, history: JSONObject): List<String> {
            subs.clear()
            val view = panel(url)
            subs.single().onEvent(JSONObject().put("states", history), true)
            answerStats()
            val words = chartTexts(view)
            assertTrue(words.toString(), "°C" in words && words.any { ":" in it })
            val scene = charts(view).single().builtScene!!
            unitAt = scene.texts.single { it.text == "°C" }.x
            unitY = scene.texts.single { it.text == "°C" }.cy
            return words.filter { it.toDoubleOrNull() != null }
        }
        assertEquals(emptyList<String>(), numbers("/history?entity_id=$temp&$later", JSONObject().put(temp, gone)))
        assertEquals("no room is kept for them, only the unit's own margin", 3f, unitAt, 0.01f)
        assertEquals("the unit right over the plot", 7f, unitY, 0.01f)
        val both = numbers("/history?entity_id=$temp%2C$hall&$later",
            JSONObject().put(temp, gone).put(hall, states("18" to 10_000_000L, "22" to 3_600_000L)))
        assertTrue(both.toString(), both.size > 1 && both.all { it.toDouble() in 17.0..23.0 })
        assertTrue("$unitAt", unitAt > 20f)
    }

    private val solar = "energy:solar_total"
    private val solarMetadata = """[{"statistic_id":"$solar","name":"Solar","source":"energy","statistics_unit_of_measurement":"kWh"}]"""
    private fun ids(m: JSONObject, key: String) = m.getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }
    private fun solarStats() = JSONObject().put(solar, JSONArray().put(JSONObject().put("start", nowMs - 7_200_000L).put("end", nowMs - 3_600_000L).put("state", 4.5))
        .put(JSONObject().put("start", nowMs - 3_600_000L).put("end", nowMs - 1_000L).put("state", 5.5)))
    private fun chartTexts(view: View): List<String> {
        layout(view)
        return charts(view).flatMap { c -> c.builtScene?.texts.orEmpty().map { it.text } }
    }
    private fun loading(view: View) = all(view).any { it is HaSpinner && it.isShown }

    @Test
    fun anExternalStatisticLeavesTheOtherEntitiesTheirHistory() {
        putDoor()
        metadata = { it(true, JSONArray(solarMetadata), null) }
        val view = panel("/history?entity_id=$door%2C${solar.replace(":", "%3A")}&$range")
        assertEquals("HA refuses a stream that names it", listOf(door), ids(subs.single().msg, "entity_ids"))
        assertEquals(listOf(door, solar), ids(statsAsked.single(), "statistic_ids"))
        assertEquals(listOf(solar), ids(metadataAsked.first(), "statistic_ids"))
        assertEquals("it isn't an entity to follow", listOf(door), watched)
        subs[0].onEvent(doorStream("off" to nowMs - 3 * 3_600_000L, "on" to nowMs - 3_600_000L), true)
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        val words = chartTexts(view)
        assertTrue(words.toString(), "Front Door" in words && "kWh" in words)
        assertTrue(texts(view).toString(), all(view).any { it.contentDescription?.toString() == "Solar" || (it as? TextView)?.text?.toString() == "Solar" })
    }

    @Test
    fun externalStatisticsAloneNeedNoStreamAndEndTheLoading() {
        metadata = { it(true, JSONArray(solarMetadata), null) }
        val url = "/history?entity_id=${solar.replace(":", "%3A")}&$range"
        val view = panel(url)
        assertTrue(subs.isEmpty())
        assertTrue(loading(view))
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertFalse(loading(view))
        assertTrue("kWh" in chartTexts(view))
        // The statistics fail: nothing found, not a spinner for ever.
        val failed = panel(url)
        answerStats(ok = false)
        assertFalse(loading(failed))
        assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(failed))
    }

    @Test
    fun withoutItsMetadataAnExternalStatisticIsStillDrawnBesideTheOthers() {
        putDoor()
        metadata = { it(false, null, JSONObject().put("code", "unknown_error")) }
        val view = panel("/history?entity_id=$door%2C${solar.replace(":", "%3A")}&$range")
        subs[0].onEvent(doorStream("off" to nowMs - 3 * 3_600_000L, "on" to nowMs - 3_600_000L), true)
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertTrue("Front Door" in chartTexts(view))
        assertEquals(2, charts(view).size)
        // Named by its id's words, as HA names what it has no attributes of.
        assertTrue(texts(view).toString(), all(view).any { it.contentDescription?.toString() == "energy:solar total" || (it as? TextView)?.text?.toString() == "energy:solar total" })
    }

    @Test
    fun theMetadataCanAnswerAfterTheStatistics() {
        var held: ((Boolean, Any?, JSONObject?) -> Unit)? = null
        metadata = { held = it }
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range")
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertTrue("both", loading(view))
        held!!(true, JSONArray(solarMetadata), null)
        idle()
        assertTrue("kWh" in chartTexts(view))
    }

    /** `_stateHistory || _statisticsHistory`: what's there shows, and the statistics join it. */
    @Test
    fun theLiveHistoryDoesntWaitForTheStatisticsOrTheirNames() {
        var held: ((Boolean, Any?, JSONObject?) -> Unit)? = null
        metadata = { held = it }
        val view = panel("/history?entity_id=$door%2C${solar.replace(":", "%3A")}&$range")
        // Nothing of the door, not even its state now: not "nothing found" while the statistics may still have something.
        subs[0].onEvent(JSONObject().put("states", JSONObject()), true)
        idle()
        assertTrue(loading(view))
        assertTrue(HaText.ui("ui.panel.history.no_results_title") !in texts(view))
        putDoor()
        subs[0].onEvent(doorStream("off" to nowMs - 3 * 3_600_000L, "on" to nowMs - 3_600_000L), true)
        idle()
        assertFalse("no answer of the others' is needed", loading(view))
        assertTrue("Front Door" in chartTexts(view))
        assertEquals(1, charts(view).size)
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertEquals("a statistic waits for its name and unit, as in Home Assistant", 1, charts(view).size)
        held!!(true, JSONArray(solarMetadata), null)
        idle()
        assertEquals(2, charts(view).size)
        assertTrue("kWh" in chartTexts(view))
    }

    @Test
    fun anExternalStatisticsNameTheConnectionLostIsAskedForAgain() {
        metadata = { it(false, null, JSONObject().put("code", "disconnected")) }
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range", wide = true)
        val notFound = HaText.ui("ui.components.target-picker.entity_not_found")
        assertTrue("no answer isn't an answer: ${texts(pane(view))}", notFound !in texts(pane(view)))
        assertTrue(solar in texts(pane(view)))
        metadata = { it(true, JSONArray(solarMetadata), null) }
        connection.toList().forEach { it(true) }
        idle()
        assertTrue(texts(pane(view)).toString(), texts(pane(view)).containsAll(listOf("Solar", "energy")))
        assertTrue("nothing left to wait for", connection.isEmpty())
        // The chart's name and unit come again too.
        while (statsCalls.isNotEmpty()) statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertTrue("kWh" in chartTexts(view))
        // Home Assistant's own refusal stands.
        metadata = { it(false, null, JSONObject().put("code", "unknown_error")) }
        val refused = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range", wide = true)
        assertTrue(notFound in texts(pane(refused)))
        assertTrue(connection.isEmpty())
    }

    @Test
    fun statisticsStayWhileTheConnectionComesAndGoes() {
        val lost = JSONObject().put("code", "disconnected")
        val named: ((Boolean, Any?, JSONObject?) -> Unit) -> Unit = { it(true, JSONArray(solarMetadata), null) }
        val nameLost: ((Boolean, Any?, JSONObject?) -> Unit) -> Unit = { it(false, null, lost) }
        fun back() {
            assertEquals("it waits for the connection", 1, connection.size)
            connection.toList().forEach { it(true) }
            idle()
        }
        metadata = nameLost
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range")
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertEquals("shown without its name meanwhile", 1, charts(view).size)
        // The name comes, and this time the statistics are lost: the last ones stay, with the name.
        metadata = named
        back()
        statsCalls.removeAt(0)(false, null, lost)
        idle()
        assertEquals(1, charts(view).size)
        assertTrue(chartTexts(view).toString(), "kWh" in chartTexts(view))
        // The other way around: the name stays.
        metadata = nameLost
        back()
        statsCalls.removeAt(0)(true, solarStats(), null)
        idle()
        assertTrue(chartTexts(view).toString(), "kWh" in chartTexts(view))
        // Home Assistant's own refusal stands.
        metadata = named
        back()
        statsCalls.removeAt(0)(false, null, JSONObject().put("code", "unknown_error"))
        idle()
        assertTrue(charts(view).isEmpty())
        assertTrue(connection.isEmpty())
    }

    /** The watch tells of changes only: a connection back before the wait begins would never be heard of. */
    @Test
    fun aConnectionBackBeforeTheWaitBeginsIsntMissed() {
        var asked = 0
        metadata = { asked++; it(false, null, JSONObject().put("code", "disconnected")); epoch = 1 }
        panel("/history?entity_id=${solar.replace(":", "%3A")}&$range")
        assertEquals("the chart's name: again at once, then no more on the same connection", 2, asked)
        assertEquals(1, connection.size)
        connection.clear()
        epoch = 0
        asked = 0
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val session = testSession(callWs = { _, done -> metadata!!(done) }, watchConnection = { onChange -> connection += onChange; { connection -= onChange } },
            haConnected = { connected }, haConnectionEpoch = { epoch })
        val pane = dev.glassworks.engine.vitro.panels.ExternalStatistics(testContext(activity, store, session = session, viewIndex = -1), listOf(solar)) { }
        pane.load()
        idle()
        assertEquals("the pane's the same", 2, asked)
        assertEquals(1, connection.size)
        pane.stop()
        // Back, and gone again since: nothing to ask yet.
        epoch = 0
        asked = 0
        connected = false
        pane.load()
        idle()
        assertEquals(1, asked)
        pane.stop()
        assertTrue(connection.isEmpty())
    }

    @Test
    fun aPaneTakenOffTheScreenStopsWaitingForTheConnection() {
        metadata = { it(false, null, JSONObject().put("code", "send_failed")) }
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range", wide = true)
        assertTrue(connection.isNotEmpty())
        (view.parent as ViewGroup).removeView(view)
        idle()
        assertTrue("$connection", connection.isEmpty())
    }

    @Test
    fun anIdWithAColonHaKnowsNothingOfIsNotFound() {
        putDoor()
        metadata = { it(true, JSONArray(), null) }
        val view = panel("/history?entity_id=$door%2Cno%3Asuch&$range", wide = true)
        subs[0].onEvent(doorStream("off" to nowMs - 3 * 3_600_000L, "on" to nowMs - 3_600_000L), true)
        answerStats()
        assertEquals(1, charts(view).size)
        assertTrue("Front Door" in chartTexts(view))
        assertTrue(texts(pane(view)).containsAll(listOf("no:such", HaText.ui("ui.components.target-picker.entity_not_found"))))
        // Alone: nothing found.
        val alone = panel("/history?entity_id=no%3Asuch&$range")
        answerStats()
        assertTrue(HaText.ui("ui.panel.history.no_results_title") in texts(alone))
    }

    @Test
    fun aKnownOneHasItsNameAndIntegrationInThePane() {
        metadata = { it(true, JSONArray(solarMetadata), null) }
        val view = panel("/history?entity_id=${solar.replace(":", "%3A")}&$range", wide = true)
        assertTrue(texts(pane(view)).toString(), texts(pane(view)).containsAll(listOf("Solar", "energy")))
        assertTrue(HaText.ui("ui.components.target-picker.entity_not_found") !in texts(pane(view)))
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
        val routes = { _: String -> "let HA handle this navigation" }
        val view = panel("/history?entity_id=$door%2C$temp&$range", wide = true, reroute = routes)
        settle()
        // Removing the door leaves HA's set: HA's frontend at the new URL, nothing moved here.
        removeRow(view, "Front Door")
        assertEquals(listOf("/history?entity_id=$temp&$range"), frontend)
        assertTrue(navigated.isEmpty())
        assertTrue("the panel as it was", "Front Door" in texts(view))
        // The first panel has handed off. Clear from a new panel and hand off with the empty selection.
        val second = panel("/history?entity_id=$temp&$range", wide = true, reroute = routes)
        settle()
        tap(second, HaText.ui("ui.components.subpage-data-table.clear_filter"))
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

    private val battery = "sensor.phone_battery"

    private fun putBattery(state: String) {
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(battery, JSONObject()
            .put("s", state).put("lc", (nowMs - 480_000) / 1000.0)
            .put("a", JSONObject().put("friendly_name", "Phone Battery").put("device_class", "battery").put("unit_of_measurement", "%")))))
        idle()
    }

    /** Core's sensor icons for a battery (frontend/get_icons, HA 2026.12): its level's step, as HA's `range` reads it. */
    private fun sensorIcons() = HaDisplay.applyIcons(JSONObject().put("resources", JSONObject().put("sensor", JSONObject()
        .put("battery", JSONObject("""{"default":"mdi:battery-unknown","range":{"0":"mdi:battery-alert","10":"mdi:battery-10",
            "20":"mdi:battery-20","30":"mdi:battery-30","40":"mdi:battery-40","50":"mdi:battery-50","60":"mdi:battery-60",
            "70":"mdi:battery-70","80":"mdi:battery-80","90":"mdi:battery-90","100":"mdi:battery"}}""")))), true, listOf("sensor"))

    /** The source pane for the battery, not attached yet, as the panel builds it. */
    private fun batteryPane(): Pair<Activity, dev.glassworks.engine.vitro.panels.SourcesPaneView> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = testContext(activity, store, viewIndex = -1)
        val q = HistoryQuery.of("/history?entity_id=$battery&$range", nowMs)
        return activity to dev.glassworks.engine.vitro.panels.SourcesPaneView(ctx, q, "x", {}, {}, {}, {})
    }

    private fun rowIcon(pane: View): String {
        val name = all(pane).filterIsInstance<TextView>().single { it.text.toString() == "Phone Battery" }
        return ((name.parent.parent as ViewGroup).getChildAt(0) as dev.glassworks.engine.vitro.ui.MdiIconView).icon
    }

    @Test
    fun aBatterySourceRowDrawsItsLevelsIcon() {
        // #3179: HA's ha-state-icon for a battery at 88 %: core's range step at or under it, battery-80.
        try {
            sensorIcons()
            putBattery("88")
            val (_, pane) = batteryPane()
            assertEquals("mdi:battery-80", rowIcon(pane))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun aBatterySourceRowDrawsTheIconsThatLandedBeforeItWasShown() {
        // #3179: the rows are built before the pane is attached, and HA's icons land in between: the store's renotify
        // reaches no row then, so the pane looks again as it's attached, not keeping battery-unknown, the icon of a
        // battery whose level icons haven't loaded.
        try {
            putBattery("88")
            val (activity, pane) = batteryPane()
            assertEquals("the setup: no level icons yet", "mdi:battery-unknown", rowIcon(pane))
            sensorIcons()
            store.renotifyAll()
            idle()
            activity.setContentView(pane)
            idle()
            assertEquals("mdi:battery-80", rowIcon(pane))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test
    fun aBatterySourceRowFollowsALevelThatArrivesAfterIt() {
        // #3179: a battery first unknown, then at 88 % once the row is shown: the row draws the level's icon.
        try {
            sensorIcons()
            putBattery("unknown")
            val (activity, pane) = batteryPane()
            activity.setContentView(pane)
            idle()
            assertEquals("mdi:battery-unknown", rowIcon(pane))
            putBattery("88")
            idle()
            assertEquals("mdi:battery-80", rowIcon(pane))
        } finally {
            HaDisplay.reset()
        }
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
