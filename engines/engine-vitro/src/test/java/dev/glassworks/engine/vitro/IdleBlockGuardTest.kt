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
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

/**
 * What a view over the screensaver must never do (#3923): act on a touch, a key or TalkBack; show what's no longer so; or
 * show a card Home Assistant wouldn't.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class IdleBlockGuardTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer()
    private lateinit var activity: Activity
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var root: FrameLayout
    private val host = RecordingHost()

    private fun idle(vararg cards: String, type: String = "masonry") = JSONObject("""{"views": [{"title": "Idle", "path": "idle", "type": "$type", "cards": [${cards.joinToString()}]}]}""")
    private val lamp = """{"type": "tile", "entity": "light.desk", "tap_action": {"action": "toggle"}, "icon_tap_action": {"action": "toggle"}}"""
    private val garden = """{"type": "entities", "entities": ["sensor.garden"]}"""

    private fun boards(admin: Boolean) = JSONArray("""[{"url_path": "wall-test", "title": "Wall", "require_admin": false}, {"url_path": "idle", "title": "Idle", "require_admin": $admin}]""")

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboardConfigs = mapOf(
            "idle" to idle(lamp, garden),
            "wall-test" to JSONObject("""{"views": [{"title": "Living", "path": "living", "cards": [{"type": "entities", "entities": ["sensor.living"]}]}]}"""),
        )
        server.dashboards = boards(admin = false)
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.initialEntities.put("light.desk", JSONObject("""{"s": "off", "a": {"friendly_name": "Desk", "supported_color_modes": ["onoff"]}}"""))
        server.initialEntities.put("sensor.garden", JSONObject("""{"s": "8.5", "a": {"friendly_name": "Garden", "unit_of_measurement": "°C"}}"""))
        server.initialEntities.put("sensor.living", JSONObject("""{"s": "21.5", "a": {"friendly_name": "Living", "unit_of_measurement": "°C"}}"""))
        val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "${FakeHaServer.BASE}/wall-test/living")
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
        engine.islandServer.stop()
        server.shutdown()
    }

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun wait(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { later(100) }, cond = cond)

    /** The view as the panel keeps it: what it was last given, on top of the page. */
    private inner class Over {
        var shown: View? = null
        var problem: ViewProblem? = null
        var times = 0
        val handle = page.openBlock(ViewBlock("idle", "idle", 360, true)) { v, p ->
            shown?.let(root::removeView)
            shown = v
            problem = p
            times++
            v?.let { root.addView(it, FrameLayout.LayoutParams(420, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        }!!

        init {
            wait("an answer") { times > 0 }
            later(500)
        }

        /** What the block itself holds, to wait for what it did with an answer. */
        fun <T> field(name: String): T = org.robolectric.util.ReflectionHelpers.getField(handle, name)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).flatMap(::drawnWords)
    private fun calls() = server.callsSent(main) { later(100) }

    // ---- Nothing of it stays behind

    /** Each opening and each edit reads the view anew. Kept answers about it grew the app all night (#4154). */
    @Test
    fun openedAgainAndAgainItLeavesNothingInThePage() {
        fun kept(over: Over) = org.robolectric.util.ReflectionHelpers.getField<Map<*, *>>(over.field<VitroView>("page").islands, "scriptVerdicts").size
        val first = Over()
        val before = kept(first)
        first.handle.close()
        first.shown?.let(root::removeView)
        repeat(50) {
            val over = Over()
            assertNotNull("shown", over.shown)
            assertEquals("opening ${it + 2}", before, kept(over))
            // An edit while it's up is read again too.
            if (it < 3) {
                val times = over.times
                server.dashboardConfigs = server.dashboardConfigs + ("idle" to idle(lamp, """{"type": "entities", "title": "Edit $it", "entities": ["sensor.garden"]}"""))
                changed("lovelace_updated", JSONObject().put("url_path", "idle"))
                wait("the edit") { over.times > times }
                assertEquals("edit ${it + 1}", before, kept(over))
            }
            over.handle.close()
            over.shown?.let(root::removeView)
        }
        // The page's own view has its answer; the block's has none.
        assertTrue("kept: $before", before <= 1)
    }

    // ---- Nothing on it can be used

    /** A finger was on the dashboard as the screensaver came: Core lets that gesture go on, and a second finger joins it. */
    @Test
    fun aSecondFingerOnATileDoesNothing() {
        val over = Over()
        val tile = all(over.shown!!).filterIsInstance<TileCardView>().single()
        // Where the tile is in [root], which gets the touches below; the window has a title bar above it.
        val at = android.graphics.Rect(0, 0, tile.width, tile.height).also { root.offsetDescendantRectToMyCoords(tile, it) }
        val x = at.exactCenterX()
        val y = at.exactCenterY()
        assertTrue("laid out: $at", tile.width > 50 && tile.height > 20 && at.left in 0..root.width && at.bottom in 1..root.height)
        fun props(id: Int) = MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        fun coords(x: Float, y: Float) = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        fun send(action: Int, vararg at: Pair<Float, Float>) {
            val now = android.os.SystemClock.uptimeMillis()
            val p = Array(at.size) { props(it) }
            val c = Array(at.size) { coords(at[it].first, at[it].second) }
            root.dispatchTouchEvent(MotionEvent.obtain(now, now, action, at.size, p, c, 0, 0, 1f, 1f, 0, 0, 0, 0))
            later(30)
        }
        // Something on the dashboard that takes the first finger, as a card does: without it Android drops the whole gesture.
        root.addView(View(activity).apply { isClickable = true }, 0, FrameLayout.LayoutParams(60, 60, android.view.Gravity.BOTTOM or android.view.Gravity.RIGHT))
        root.getChildAt(0).bringToFront()
        later(100)
        val first = root.width - 20f to root.height - 20f
        send(MotionEvent.ACTION_DOWN, first)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), first, x to y)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), first, x to y)
        send(MotionEvent.ACTION_UP, first)
        later(1_000)
        assertEquals(emptyList<JSONObject>(), calls())
    }

    @Test
    fun aKeyboardCantReachIt() {
        val over = Over()
        val tile = all(over.shown!!).filterIsInstance<TileCardView>().single()
        for (v in all(tile)) {
            v.isFocusable = true
            v.isFocusableInTouchMode = true
            assertFalse("$v took the focus", v.requestFocus())
        }
    }

    @Test
    fun talkBackHearsWhatItIsAndNothingInside() {
        val block = Over().shown!!
        assertEquals("Idle", block.contentDescription?.toString())
        assertTrue("nothing inside it", all(block).drop(1).any { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
    }

    /** TalkBack's double tap comes as an action on the view itself, past every touch and key. */
    @Test
    fun anAccessibilityClickDoesNothing() {
        val block = Over().shown!!
        for (v in all(block)) if (v.isClickable || v.hasOnClickListeners()) v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        later(1_000)
        assertEquals(emptyList<JSONObject>(), calls())
        assertNull("no dialog on the page under it", main.openSheet)
    }

    // ---- It shows nothing that's no longer so

    @Test
    fun itGoesWhenHomeAssistantStaysAway() {
        val over = Over()
        assertNotNull(over.shown)
        server.refuseConnections = true
        server.dropConnection()
        wait("it goes") { over.shown == null }
        assertEquals(ViewProblem.OFFLINE, over.problem)
    }

    @Test
    fun aShortBreakLeavesItUp() {
        val over = Over()
        val before = over.shown
        val connections = server.sockets.size
        server.dropConnection()
        wait("back") { server.sockets.size > connections && server.sockets.last().received.any { it.optString("type") == "subscribe_entities" } }
        wait("sure again") { !over.field<Boolean>("doubted") }
        later(60_000)
        assertTrue("the same view", over.shown === before)
        assertEquals(1, over.times)
    }

    /** The connection goes while the view waits for its states: it's built with none, and must not stay. */
    @Test
    fun aConnectionLostWhileItWaitsIsTimedToo() {
        server.holdEntitySnapshot = true
        val said = ArrayList<Pair<View?, ViewProblem?>>()
        page.openBlock(ViewBlock("idle", "idle", 360, true)) { v, p -> said += v to p }
        wait("it follows its entities") { server.commands("subscribe_entities").any { "light.desk" in it.toString() } }
        server.refuseConnections = true
        server.dropConnection()
        wait("it goes") { said.lastOrNull()?.second == ViewProblem.OFFLINE }
        assertNull(said.last().first)
        val times = said.size
        later(60_000)
        assertEquals("and nothing comes after it", times, said.size)
    }

    /** An edit taken back while its new version still waits for states: the view that's up keeps following its own. */
    @Test
    fun anUndoneEditLeavesTheViewLive() {
        val over = Over()
        val before = over.shown
        server.holdEntitySnapshot = true
        server.dashboardConfigs += "idle" to idle("""{"type": "entities", "entities": ["sensor.attic"]}""")
        // The clock moves only by the steps here, 0.9 s in all while the new version waits, which it does for up to 1.5 s.
        fun edited() {
            changed("lovelace_updated", JSONObject().put("url_path", "idle"))
            heard()
            later(600) // the block reads again half a second after it heard
        }
        fun still(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { later(0) }, cond = cond)
        edited()
        still("the new version waits") { over.field<Any?>("coming") != null }
        later(300)
        still("for its entities") { server.commands("subscribe_entities").any { "sensor.attic" in it.toString() } }
        server.dashboardConfigs += "idle" to idle(lamp, garden)
        edited()
        still("the new version is dropped") { over.field<Any?>("coming") == null }
        later(5_000)
        assertTrue("the same view", over.shown === before)
        val store = main.store
        assertNotNull("its entities are still followed", store["sensor.garden"])
        assertNotNull(store["light.desk"])
    }

    private val main get() = (page.view as ViewGroup).getChildAt(0) as dev.glassworks.engine.vitro.ui.VitroView

    /** Waits, with the clock standing still, until everything Home Assistant has said so far was read: it's read in order, and so is this answer. */
    private fun heard() {
        val read = java.util.concurrent.CountDownLatch(1)
        main.session!!.callWs(JSONObject().put("type", "lovelace/config").put("url_path", "wall-test")) { _, _, _ -> read.countDown() }
        assertTrue("read", read.await(10, java.util.concurrent.TimeUnit.SECONDS))
    }

    /** Home Assistant says it changed something, to everyone who listens for that on the newest connection. */
    private fun changed(event: String, data: JSONObject = JSONObject()) {
        val s = server.sockets.last()
        for (m in s.received) if (m.optString("type") == "subscribe_events" && m.optString("event_type") == event) {
            server.pushEvent(m.getInt("id"), JSONObject().put("event_type", event).put("data", data))
        }
    }

    @Test
    fun anEditShowsAndADeletionTakesItAway() {
        val over = Over()
        assertEquals(1, all(over.shown!!).count { it is TileCardView })
        server.dashboardConfigs += "idle" to idle(garden)
        changed("lovelace_updated", JSONObject().put("url_path", "idle"))
        wait("the edit") { over.shown?.let { v -> all(v).none { it is TileCardView } && texts(v).any { "8.5" in it } } == true }
        val times = over.times
        changed("lovelace_updated", JSONObject().put("url_path", "wall-test"))
        later(10_000)
        assertEquals("another dashboard's edit changes nothing here", times, over.times)
        server.missingDashboards += "idle"
        changed("lovelace_updated", JSONObject().put("url_path", "idle"))
        wait("it goes") { over.shown == null }
        assertEquals(ViewProblem.MISSING, over.problem)
    }

    @Test
    fun aDashboardMadeAdminOnlyMeanwhileGoes() {
        val over = Over()
        assertNotNull(over.shown)
        server.dashboards = boards(admin = true)
        changed("panels_updated")
        wait("it goes") { over.shown == null }
        assertEquals(ViewProblem.MISSING, over.problem)
    }

    /** Home Assistant is there, but doesn't say who may open what after it changed: nobody knows that this panel still may. */
    @Test
    fun anAnswerThatNeverComesTakesItAway() {
        val over = Over()
        assertNotNull(over.shown)
        server.holdPanels = true
        changed("panels_updated")
        wait("it goes") { over.shown == null }
        assertEquals(ViewProblem.OFFLINE, over.problem)
    }

    // ---- And only what Home Assistant shows

    @Test
    fun aPanelViewIsItsFirstCardAlone() {
        server.dashboardConfigs += "idle" to idle(garden, """{"type": "custom:acme-card"}""", lamp, type = "panel")
        val block = Over().shown!!
        assertTrue(texts(block).any { "8.5" in it })
        assertTrue("no web page", all(block).none { it is IslandCard })
        assertEquals(1, all(block).filterIsInstance<CardSurface>().count { it is EntitiesCardView || it is TileCardView })
    }
}
