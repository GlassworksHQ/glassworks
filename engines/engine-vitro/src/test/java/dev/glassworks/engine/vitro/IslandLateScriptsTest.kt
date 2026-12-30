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
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Web cards whose script file came late, on the engine's own page (#5450): after a power cut HACS's files come after Home Assistant
 * answers, and the card stayed the error card. The page's side (what it notes, and how it adds a file again) is
 * island-hass.test.mjs's; when a file is asked for is [LateScriptsTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandLateScriptsTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer().apply {
        dashboardConfig = JSONObject(
            """{"views": [
              {"path": "a", "cards": [
                {"type": "custom:acme-card", "entity": "light.lounge_lamp"},
                {"type": "custom:acme-card", "entity": "sensor.kitchen_temp"},
                {"type": "custom:other-card", "entity": "light.lounge_lamp"}]},
              {"path": "b", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""",
        )
    }
    private val asked = CopyOnWriteArrayList<String>()
    private val served = ConcurrentHashMap.newKeySet<String>()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        engine = VitroEngine(
            fallback = fallback, settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/a") },
            enabled = { true }, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        page.load("$base/wall-test/a")
        awaitMain("three web cards") { host.messages("ready").size == 1 && pages().size == 3 }
        view().session!!.lateScripts.there = { file -> asked += file; file in served }
        slots().values.forEach { it.onConnected {} }
        idle()
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching {
            (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.close()
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)
    private fun view() = (page.view as ViewGroup).getChildAt(0) as VitroView
    private fun pages() = fallback.opens.indices.filter { fallback.opens[it].background == Color.TRANSPARENT }.map { fallback.pages[it] }
    private fun open() = pages().filterNot { it.closed }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Suppress("UNCHECKED_CAST")
    private fun slots() = VitroIslandServer::class.java.getDeclaredField("slots").apply { isAccessible = true }
        .get(engine.islandServer) as Map<String, VitroIslandServer.SlotHandler>

    private fun cards(): List<WebIslandCardView> {
        val out = ArrayList<WebIslandCardView>()
        fun walk(v: View) { if (v is WebIslandCardView) out += v else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(view())
        return out
    }

    /** What the panel tells [card]'s page from here on. */
    private fun bridge(card: WebIslandCardView): List<JSONObject> {
        val sent = CopyOnWriteArrayList<JSONObject>()
        slots().getValue(card.islandSlotId!!).onConnected { sent += it }
        idle()
        sent.clear()
        return sent
    }

    private fun says(card: WebIslandCardView, msg: JSONObject) {
        slots().getValue(card.islandSlotId!!).onMessage(msg) {}
        idle()
    }

    private fun misses(card: WebIslandCardView, vararg files: String) {
        says(card, JSONObject().put("type", "scriptsMissing").put("files", JSONArray(files.toList())).put("again", false))
        says(card, JSONObject().put("type", "cardError").put("message", "Custom element doesn't exist: acme-card.").put("waiting", true))
    }

    private fun List<JSONObject>.added() = filter { it.optString("type") == "addScript" }.map { it.getString("file") }

    @Test fun aFileThatComesLateIsAskedForOnceForAllItsCardsAndTheyGetItInTheirPages() {
        val (one, two, other) = cards()
        val toOne = bridge(one); val toTwo = bridge(two); val toOther = bridge(other)
        misses(one, HACS); misses(two, HACS)
        assertTrue(one.waitingForScript && two.waitingForScript)
        assertFalse(other.waitingForScript)
        val loads = pages().map { it.loads.size }

        pass(2_000)
        awaitMain("the first try") { asked.size == 1 }
        assertEquals("not there yet", emptyList<String>(), toOne.added())
        served += HACS
        pass(8_000)
        awaitMain("both pages add it") { toOne.added() == listOf(HACS) && toTwo.added() == listOf(HACS) }
        assertEquals("one request a try, not one per card", 2, asked.size)
        assertEquals("a card that misses nothing hears nothing", emptyList<String>(), toOther.added())

        for (card in listOf(one, two)) says(card, JSONObject().put("type", "cardDefined"))
        assertFalse(one.waitingForScript || two.waitingForScript)
        assertEquals("the same cards", listOf(one, two, other), cards())
        assertEquals("in the same pages, none loaded again", loads, pages().map { it.loads.size })
        assertEquals(3, open().size)
        pass(3_600_000)
        assertEquals(2, asked.size)
    }

    @Test fun aCardThatGaveUpItsWaitIsBuiltAgainWhenItsFileComesAndTheOthersKeepTheirPages() {
        val (one, two, other) = cards()
        misses(one, HACS)
        // Another error is the card's own: its file didn't fail.
        says(two, JSONObject().put("type", "cardError").put("message", "You need to define an entity"))
        assertNotNull(two.failure)
        for (ms in listOf(2_000L, 8_000L, 50_000L)) { val n = asked.size; pass(ms); awaitMain("a try") { asked.size == n + 1 } }
        pass(WebIslandCardView.SCRIPT_WAIT_MS)
        assertNotNull("the wait is over", one.failure)
        assertEquals("its page closed with it", 1, open().size)
        val kept = open().single()

        // Another dashboard, and back: what HA's frontend, the screen off or a view change come to.
        served += HACS
        page.load("$base/wall-test/b"); idle()
        page.load("$base/wall-test/a")
        awaitMain("built again, in a new page") { cards().size == 3 && cards().count { it.failure == null } >= 2 }
        assertEquals(4, asked.size)
        val now = cards()
        assertNotSame(one, now[0])
        assertNull(now[0].failure)
        assertNotNull(now[0].islandSlotId)
        assertTrue("the working card's page stays, and loads nothing", kept in open() && kept.loads.size == 1)
        pass(3_600_000)
        assertEquals(4, asked.size)
    }

    @Test fun aCardTakenOffTheDashboardIsAskedForNoMore() {
        val (one, two, _) = cards()
        misses(one, HACS); misses(two, HACS)
        pass(2_000)
        awaitMain("a try") { asked.size == 1 }
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""")
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("the edit is built") { cards().isEmpty() }
        pass(3_600_000)
        assertEquals(1, asked.size)
    }

    @Test fun aSessionSignedOutAsksForNothingMore() {
        val late = view().session!!.lateScripts
        val (one, two, _) = cards()
        misses(one, HACS); misses(two, HACS)
        // One of them gave up its wait: it's kept for its file, without a page.
        pass(2_000)
        awaitMain("a try") { asked.size == 1 }
        two.fail("draw", IllegalStateException("made up"))
        idle()
        page.onSignedOut()
        idle()
        val before = asked.size
        served += HACS
        late.shown()
        pass(3_600_000)
        assertEquals(before, asked.size)
    }

    /** A page says which of the dashboard's own files it misses: any other address it names is never asked for. */
    @Test fun onlyTheDashboardsOwnFilesAreAskedFor() {
        val one = cards().first()
        misses(one, "/api/services/homeassistant/restart", "https://example.com/tracker.js", "//example.com/x.js", "/local/legacy.js")
        pass(2_000)
        awaitMain("one try") { asked.isNotEmpty() }
        pass(1_000)
        assertEquals(listOf("/local/legacy.js"), asked)
    }

    /** A page handed to the next build of its card says again what it misses: that card gets the file. */
    @Test fun aPageHandedOverStillGetsItsFile() {
        val other = cards()[2]
        says(other, JSONObject().put("type", "scriptsMissing").put("files", JSONArray(listOf(HACS))).put("again", false))
        view().setUserTheme("night", true)
        idle()
        val next = cards()[2]
        assertNotSame(other, next)
        assertSame(other.islandConfig.raw, next.islandConfig.raw)
        val sent = bridge(next)
        says(next, JSONObject().put("type", "scriptsMissing").put("files", JSONArray(listOf(HACS))).put("again", false))
        served += HACS
        pass(2_000)
        awaitMain("the card that holds the page now passes it on") { sent.added() == listOf(HACS) }
        assertEquals(1, asked.size)
    }

    private companion object {
        /** [FakeHaServer]'s own resource. */
        const val HACS = "/hacsfiles/acme/acme-card.js"
    }
}
