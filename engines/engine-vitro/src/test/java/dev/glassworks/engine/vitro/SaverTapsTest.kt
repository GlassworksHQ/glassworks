/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** What one tap on a view over the screensaver does: a button works, everything else closes the screensaver ([dev.glassworks.engine.vitro.ui.SaverTaps]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class SaverTapsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private lateinit var activity: Activity
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var root: FrameLayout
    private val host = RecordingHost()
    private var wakes = 0
    private var shown: View? = null
    private var handle: AutoCloseable? = null

    private fun entity(id: String, state: String, attributes: String = "{}") {
        server.initialEntities.put(id, JSONObject().put("s", state).put("a", JSONObject(attributes)))
    }

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        entity("light.desk", "off", """{"friendly_name": "Desk", "supported_color_modes": ["brightness"], "brightness": 100}""")
        entity("lock.door", "locked", """{"friendly_name": "Door"}""")
        entity("cover.garage", "closed", """{"friendly_name": "Garage", "device_class": "garage", "supported_features": 3}""")
        entity("cover.blind", "closed", """{"friendly_name": "Blind", "device_class": "blind", "supported_features": 3}""")
        entity("group.doors", "off", """{"entity_id": ["light.desk", "lock.door"]}""")
        entity("group.house", "off", """{"entity_id": ["light.desk", "group.doors"]}""")
        entity("cover.unknown", "closed", """{"friendly_name": "Cover", "supported_features": 3}""")
        entity("script.night", "off", """{"friendly_name": "Good night"}""")
        entity("sensor.garden", "8.5", """{"friendly_name": "Garden"}""")
        server.dashboards = JSONArray("""[{"url_path": "wall-test", "title": "Wall"}, {"url_path": "idle", "title": "Idle"}]""")
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
        server.dashboardConfigs = mapOf("wall-test" to JSONObject("""{"views": [{"path": "living", "cards": [{"type": "entities", "entities": ["sensor.garden"]}]}]}"""))
        engine = VitroEngine(
            fallback = RecordingEngine(), settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        root = FrameLayout(activity).apply { addView(page.view) }
        activity.setContentView(root)
        page.load("${FakeHaServer.BASE}/wall-test/living")
        awaitCondition("ready", tick = { later(20) }) { host.messages("ready").isNotEmpty() }
    }

    @After
    fun tearDown() {
        page.close()
        server.shutdown()
    }

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private val main get() = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** The view over the screensaver with only [card] on it. */
    private fun show(card: String): View {
        shown?.let(root::removeView)
        wakes = 0
        server.dashboardConfigs = server.dashboardConfigs + ("idle" to JSONObject("""{"views": [{"title": "Idle", "path": "idle", "cards": [$card]}]}"""))
        val block = ViewBlock("idle", "idle", 360, true, taps = ViewBlock.Taps { wakes++ })
        handle = page.openBlock(block) { v, _ -> v?.let { shown = it; root.addView(it, FrameLayout.LayoutParams(420, ViewGroup.LayoutParams.WRAP_CONTENT)) } }
        awaitCondition("the view", tick = { later(100) }) { shown?.parent === root }
        later(500)
        return shown!!
    }

    private fun calls() = server.callsSent(main) { later(20) }.map { it.optString("domain") + "." + it.optString("service") }

    /** The middle of [v], in the window. */
    private fun at(v: View): Pair<Float, Float> = IntArray(2).also(v::getLocationInWindow).let { it[0] + v.width / 2f to it[1] + v.height / 2f }

    private fun takes(at: Pair<Float, Float>) = (shown as ViewBlock.TapTarget).takesTap(at.first, at.second)

    /** One finger, from Core's question on: a touch no card takes closes the screensaver before the view hears of it. */
    private fun tap(at: Pair<Float, Float>, to: Pair<Float, Float> = at) {
        if (!takes(at)) return
        val window = IntArray(2).also(shown!!::getLocationInWindow)
        val now = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, p: Pair<Float, Float>) = MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), action, p.first - window[0], p.second - window[1], 0).let {
            shown!!.dispatchTouchEvent(it)
            it.recycle()
        }
        send(MotionEvent.ACTION_DOWN, at)
        later(40)
        if (to != at) send(MotionEvent.ACTION_MOVE, to)
        later(40)
        send(MotionEvent.ACTION_UP, to)
        later(1_000)
        awaitCondition("sent", tick = { later(20) }) { wakes > 0 || server.commands("call_service").isNotEmpty() }
    }

    private fun tile(entity: String, action: String = """{"action": "toggle"}""") = """{"type": "tile", "entity": "$entity", "tap_action": $action, "icon_tap_action": $action}"""
    private inline fun <reified T : View> card(json: String): T = all(show(json)).filterIsInstance<T>().first()

    @Test
    fun aButtonWorksAndTheScreensaverStays() {
        val button = card<dev.glassworks.engine.vitro.cards.TileCardView>(tile("light.desk"))
        tap(at(button))
        assertEquals(listOf("light.turn_on"), calls())
        assertEquals(0, wakes)
    }

    @Test
    fun aScriptWithADoubleTapBesideItWaitsForThatAndStillStays() {
        val night = """{"type": "button", "entity": "script.night", "tap_action": {"action": "perform-action", "perform_action": "script.night"}, "double_tap_action": {"action": "more-info"}}"""
        tap(at(card<dev.glassworks.engine.vitro.ui.CardSurface>(night)))
        assertEquals(listOf("script.night"), calls())
        assertEquals(0, wakes)
    }

    @Test
    fun whatNeedsTheDashboardClosesTheScreensaver() {
        for (action in listOf(
            """{"action": "more-info"}""", """{"action": "navigate", "navigation_path": "/wall-test/other"}""", """{"action": "assist"}""",
            """{"action": "url", "url_path": "https://example.com"}""", """{"action": "toggle", "confirmation": true}""",
        )) {
            tap(at(card<dev.glassworks.engine.vitro.cards.TileCardView>(tile("light.desk", action))))
            assertEquals(action, 1, wakes)
            assertEquals(action, emptyList<String>(), calls())
            assertEquals("$action opens nothing under it", null, main.openSheet)
        }
    }

    @Test
    fun aLockAndAGarageDoorNeverMoveFromHere() {
        fun toggles(target: String, service: String = "homeassistant.toggle") = tile("light.desk", """{"action": "perform-action", "perform_action": "$service", "target": $target}""")
        fun applies(entities: String) = tile("light.desk", """{"action": "perform-action", "perform_action": "scene.apply", "data": {"entities": $entities}}""")
        for (card in listOf(
            tile("lock.door"), tile("cover.garage"), tile("group.doors"), tile("cover.unknown"),
            // Only the action names these: the view doesn't follow them.
            toggles("""{"entity_id": "group.doors"}"""), toggles("""{"entity_id": ["light.desk", "cover.garage"]}"""),
            toggles("""{"entity_id": "cover.garage"}""", "cover.open_cover"), toggles("""{"area_id": "hall"}"""), toggles("""{"entity_id": "all"}""", "cover.open_cover"),
            applies("""{"lock.door": "unlocked"}"""), applies("""{"light.desk": "on", " Cover.garage": {"state": "open"}}"""),
            toggles("""{"device_id": "abc"}""", "zwave_js.set_value"),
            // As Home Assistant reads them.
            toggles("""{"area_id": "hall"}""", "Lock.unlock"), toggles("""{"entity_id": [" LOCK.door"]}"""), toggles("""{"entity_id": "Cover.garage"}""", " Cover.open_cover"),
        )) {
            tap(at(card<dev.glassworks.engine.vitro.cards.TileCardView>(card)))
            assertEquals(card, 1, wakes)
            assertEquals(card, emptyList<String>(), calls())
        }
        tap(at(card<dev.glassworks.engine.vitro.cards.TileCardView>(tile("cover.blind"))))
        assertEquals("a blind does", listOf("cover.open_cover"), calls())
    }

    /** The view follows both groups, and only the one inside the other has the lock. */
    @Test
    fun aLockInAGroupInAGroupStaysToo() {
        val view = show("""{"type": "vertical-stack", "cards": [${tile("group.house")}, {"type": "entities", "entities": ["group.doors", "lock.door"]}]}""")
        tap(at(all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().first()))
        assertEquals(1, wakes)
        assertEquals(emptyList<String>(), calls())
    }

    private fun runButton() = all(show("""{"type": "entities", "entities": ["script.night"]}""")).last { it.isClickable && it.hasOnClickListeners() }

    /** It asks Home Assistant for the script's fields first, however long that takes. */
    @Test
    fun aScriptRowRunsAndTheScreensaverStays() {
        server.services = JSONObject("""{"script": {"night": {"fields": {}}}}""")
        val at = at(runButton())
        assertTrue(takes(at))
        server.holdTypes += "get_services"
        val window = IntArray(2).also(shown!!::getLocationInWindow)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) shown!!.dispatchTouchEvent(MotionEvent.obtain(now, now, action, at.first - window[0], at.second - window[1], 0))
        later(3_000)
        assertEquals("it waits for the answer", 0, wakes)
        server.release("get_services")
        awaitCondition("run", tick = { later(20) }) { server.commands("call_service").isNotEmpty() || wakes > 0 }
        later(1_000)
        assertEquals(listOf("script.turn_on"), calls())
        assertEquals(0, wakes)
    }

    @Test
    fun aScriptWithFieldsToFillInClosesTheScreensaver() {
        server.services = JSONObject("""{"script": {"night": {"fields": {"room": {"name": "Room"}}}}}""")
        tap(at(runButton()))
        assertEquals(1, wakes)
        assertEquals(emptyList<String>(), calls())
    }

    /** Its first tap still waits for a second one as the screensaver goes. */
    @Test
    fun aTapThatWaitsDoesNothingOnceTheViewIsClosed() {
        val night = """{"type": "button", "entity": "script.night", "tap_action": {"action": "perform-action", "perform_action": "script.night"}, "double_tap_action": {"action": "toggle"}}"""
        val at = at(card<dev.glassworks.engine.vitro.ui.CardSurface>(night))
        val window = IntArray(2).also(shown!!::getLocationInWindow)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) shown!!.dispatchTouchEvent(MotionEvent.obtain(now, now, action, at.first - window[0], at.second - window[1], 0))
        handle!!.close()
        later(2_000)
        assertEquals(emptyList<String>(), calls())
        assertEquals(0, wakes)
    }

    /** On a dashboard − and + wait for another press. Here the next touch may close the card. */
    @Test
    fun aThermostatsButtonsSendAtOnce() {
        entity("climate.hall", "heat", """{"friendly_name": "Hall", "temperature": 20, "current_temperature": 19, "min_temp": 7, "max_temp": 35, "target_temp_step": 0.5, "hvac_modes": ["heat", "off"], "supported_features": 1}""")
        val view = show("""{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature"}]}""")
        val plus = all(view).filter { it.isClickable && it.hasOnClickListeners() && takes(at(it)) }.last()
        tap(at(plus))
        assertEquals(listOf("climate.set_temperature"), calls())
        assertEquals(0, wakes)
    }

    @Test
    fun aLightInAWholeRoomMayGoOff() {
        tap(at(card<dev.glassworks.engine.vitro.cards.TileCardView>(tile("light.desk", """{"action": "perform-action", "perform_action": "light.turn_off", "target": {"area_id": "hall"}}"""))))
        assertEquals(listOf("light.turn_off"), calls())
        assertEquals(0, wakes)
    }

    @Test
    fun aLockedCardIsLeftToThePanel() {
        val card = card<dev.glassworks.engine.vitro.ui.CardSurface>("""{"type": "custom:button-card", "entity": "light.desk", "tap_action": {"action": "toggle"}, "lock": {"enabled": true}}""")
        assertFalse(takes(at(card)))
    }

    @Test
    fun aSliderAndACardWithNothingToDoLeaveTheTouchToThePanel() {
        val slider = """{"type": "tile", "entity": "light.desk", "features": [{"type": "light-brightness"}]}"""
        assertFalse("a slider", takes(at(card<dev.glassworks.engine.vitro.cards.HaHorizontalSliderView>(slider))))
        val words = show("""{"type": "markdown", "content": "Hello"}""")
        assertFalse("words", takes(at(words)))
        assertFalse("outside its cards", takes(1f to 1f))
    }

    @Test
    fun aFingerThatSlidesClosesTheScreensaver() {
        val (x, y) = at(card<dev.glassworks.engine.vitro.cards.TileCardView>(tile("light.desk")))
        tap(x to y, x - 60 to y)
        assertEquals(1, wakes)
        assertEquals(emptyList<String>(), calls())
    }

    @Test
    fun aTapThatDoesNothingClosesTheScreensaver() {
        val card = card<dev.glassworks.engine.vitro.ui.CardSurface>("""{"type": "button", "entity": "light.desk", "tap_action": {"action": "none"}, "hold_action": {"action": "toggle"}}""")
        val middle = at(card)
        if (!takes(middle)) return // the panel closes it at once
        tap(middle)
        assertEquals(1, wakes)
        assertEquals(emptyList<String>(), calls())
    }

    private fun month(): dev.glassworks.engine.vitro.cards.CalendarWeeksView {
        entity("calendar.family", "off", """{"friendly_name": "Family", "supported_features": 7}""")
        val today = java.time.LocalDate.now()
        server.calendarEvents = JSONArray().apply {
            for (i in 0L..5L) put(JSONObject().put("summary", "Bins $i").put("start", "$today").put("end", "${today.plusDays(1)}"))
        }
        val card = card<dev.glassworks.engine.vitro.cards.CalendarCardView>("""{"type": "calendar", "entities": ["calendar.family"]}""")
        awaitCondition("events", tick = { later(50) }) { all(card).any { it.isClickable && it.contentDescription == "Bins 0" } }
        return all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.CalendarWeeksView>().single()
    }

    private fun quiet(what: String, wakes: Int) {
        assertEquals(what, wakes, this.wakes)
        assertEquals(what, emptyList<String>(), calls())
        assertFalse(what, org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
        assertEquals("$what opens no popover", null, shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing })
        assertEquals("$what opens nothing under it", null, main.openSheet)
    }

    /** An event asks for its details and a day for its own view: both are the dashboard's. A finger that slides scrolls nothing. */
    @Test
    fun aCalendarsMonthClosesTheScreensaverAndChangesNothing() {
        var weeks = month()
        assertEquals("as tall as its events, so nothing to scroll", null, weeks.scroll)
        tap(at(all(weeks).first { it.isClickable && it.contentDescription == "Bins 0" }))
        quiet("an event", 1)

        weeks = month()
        val event = at(all(weeks).first { it.isClickable && it.contentDescription == "Bins 0" })
        val top = weeks.getChildAt(0).top
        tap(event, event.first to event.second - 80)
        quiet("a drag from an event", 1)
        assertEquals(top, weeks.getChildAt(0).top)

        // The room of a day: no card takes it, so the panel closes the screensaver at once.
        val corner = IntArray(2).also(weeks::getLocationInWindow).let { it[0] + 4f to it[1] + weeks.height - 4f }
        assertFalse("a day", takes(corner))

        // And if a finger got to the weeks all the same: a tap turns to the day, a drag does nothing.
        fun finger(vararg ys: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            ys.forEachIndexed { i, y ->
                val action = if (i == 0) MotionEvent.ACTION_DOWN else if (i == ys.lastIndex) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                MotionEvent.obtain(now, now + i * 20L, action, 4f, y, 0).let { weeks.dispatchTouchEvent(it); it.recycle() }
            }
        }
        weeks = month()
        finger(weeks.height - 4f, weeks.height - 60f, weeks.height - 120f)
        later(1_000)
        quiet("a drag on the weeks", 0)
        assertTrue("still the month", weeks.isAttachedToWindow)
        // The month stays until Home Assistant has sent the day's events, so a slow answer may not look like a lost tap (#5487).
        server.answerDelayMs = { if (it == "calendar/event/subscribe") 150L else 0L }
        val asked = server.commands("calendar/event/subscribe").size
        finger(weeks.height - 4f, weeks.height - 4f)
        awaitCondition("the day", tick = { later(20) }) { !weeks.isAttachedToWindow }
        val day = server.commands("calendar/event/subscribe").drop(asked).single()
        val hours = Duration.between(java.time.Instant.parse(day.getString("start")), java.time.Instant.parse(day.getString("end"))).toHours()
        assertTrue("one day, not $hours h", hours in 23..25) // The clocks may change on it.
        later(1_000)
        quiet("a tap on the weeks", 0)
    }

    /** Any view of a card that takes a finger by itself says what it does there, or is known to change nothing in Home Assistant. */
    @Test
    fun everyControlThatTakesAFingerSaysSo() {
        val changesNothing = setOf(
            "ChartTaps.kt", "ZoomableChart.kt", // a chart's own tooltip and zoom
            "HaAlert.kt", "MarkdownRenderer.kt", "TodoDescription.kt", // links, which close the screensaver
            "EarlyTouches.kt", // a dialog's
            "ControlSwitchGestures.kt", // a toggle: the frame round the cards ends a finger that slides
            "BubbleMediaPlayer.kt", // the room between its parts
            "BubbleAlarmKeypad.kt", // only the gaps between keys in a popup that cannot open over the screensaver
            "CalendarWeeksView.kt", "MiniGraphChart.kt", "ChartZoomSlider.kt", "FeatureRows.kt", "SwipeCard.kt",
            "CameraPlayerOverlay.kt", "CameraStreamBadge.kt", "CameraStreamInfo.kt", // no live camera there
        )
        val cards = java.io.File(RepoFiles.root, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards")
        val silent = cards.walk().filter { it.extension == "kt" && it.readText().let { t -> "override fun onTouchEvent" in t || "setOnTouchListener" in t } }
            .filterNot { it.name in changesNothing || it.name.startsWith("MoreInfo") || "Dialog" in it.name || "Picker" in it.name || "Sheet" in it.name }
            .filterNot { "DragControl" in it.readText() }.map { it.name }.toList()
        assertEquals(emptyList<String>(), silent)
    }
}
