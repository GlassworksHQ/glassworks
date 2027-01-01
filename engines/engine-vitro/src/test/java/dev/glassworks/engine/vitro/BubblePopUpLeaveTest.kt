/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.util.ReflectionHelpers

/**
 * A Bubble Card pop-up left open as the page goes elsewhere. Bubble Card 3.4.3 runs an old one's `close_action` with the
 * change of address (cards/pop-up/helpers.js:3102 and 2875). A standalone one's waits for its slide, which ends with the view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BubblePopUpLeaveTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main")
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val fallback = RecordingEngine().also { it.started = settings } // History opens natively beside a frontend that runs
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var vv: VitroView

    @Before fun setUp() {
        server.resources = JSONArray().put(JSONObject().put("url", "/hacsfiles/Bubble-Card/bubble-card.js").put("type", "module"))
        server.dashboards = JSONArray(listOf("dash-a", "dash-b").map { JSONObject().put("url_path", it).put("title", it) })
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        engine = VitroEngine(
            fallback, { settings }, { true }, { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
        ).apply { warmStart = false }
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        vv = (page.view as ViewGroup).getChildAt(0) as VitroView
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching { ReflectionHelpers.getField<HaDashboardClient>(page, "client").close() }
        runCatching { page.close() }
        server.shutdown()
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).run { if (ms > 0) idleFor(Duration.ofMillis(ms)); idle() }
    private fun await(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { idle() }, cond = cond)

    private fun service(name: String) = """{"action": "perform-action", "perform_action": "script.$name"}"""
    private fun tile(name: String) = """{"type": "tile", "entity": "light.lounge_lamp", "name": "$name"}"""
    private fun old(hash: String, closeAction: String) =
        """{"type": "vertical-stack", "cards": [{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "$hash", "name": "Room", "close_action": $closeAction}, ${tile("In $hash")}]}"""
    private fun standalone(hash: String, closeAction: String) =
        """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "$hash", "name": "Room", "close_action": $closeAction, "cards": [${tile("In $hash")}]}"""

    /** Dashboard A with [popUps] on its first view, opened at the first one of them. */
    private fun open(vararg popUps: String, hash: String = "#room") {
        server.dashboardConfigs = mapOf(
            "dash-a" to JSONObject("""{"views": [
                {"path": "main", "cards": [${tile("Main")}, ${popUps.joinToString()}]},
                {"path": "other", "cards": [${tile("Other")}, ${old("#there", service("there_closed"))}]}
            ]}"""),
            "dash-b" to JSONObject("""{"views": [{"path": "main", "cards": [${tile("B")}]}]}"""),
        )
        page.load("$base/dash-a/main")
        await("ready") { host.messages("ready").isNotEmpty() && vv.currentViewBuilt }
        go(hash)
        idle(500)
        assertTrue("the pop-up is open", vv.popUps.showing)
        assertEquals(emptyList<String>(), calls())
    }

    /** As a card's `navigate` does. */
    private fun go(path: String) {
        val ctx = vv.cardContext(ThemeResolver.resolve(vv.themeCatalog, true), vv.currentViewIndex)!!
        ctx.performAction(ActionConfig("navigate", navigationPath = path), null)
        idle()
    }

    /** What was called, once anything still on its way would have gone out. */
    private fun calls(): List<String> {
        repeat(5) { idle(200); Thread.sleep(10) }
        return server.commands("call_service").map { it.getString("domain") + "." + it.getString("service") }
    }

    private fun at(url: String) = await("at $url") { host.locations.last() == "$base$url" && vv.currentViewBuilt && vv.popUps.sheet == null }
    private fun toDashboardB() {
        go("/dash-b/main")
        await("dashboard B shows") { vv.dashboard?.views?.size == 1 && vv.currentViewBuilt }
    }

    @Test fun anotherViewRunsAnOldPopUpsCloseActionOnce() {
        open(old("#room", service("closed")))
        go("/dash-a/other")
        at("/dash-a/other")
        assertEquals(listOf("script.closed"), calls())
        page.goBack()
        at("/dash-a/main")
        assertEquals("nor on the way back", listOf("script.closed"), calls())
    }

    @Test fun anotherDashboardRunsItOnceAlsoAfterTheShelfBringsTheFirstBack() {
        open(old("#room", service("closed")))
        val tree = vv.viewCache[0]
        toDashboardB()
        assertEquals(listOf("script.closed"), calls())
        assertNotNull("on the shelf", vv.shelf.held)
        go("/dash-a/main")
        at("/dash-a/main")
        assertSame("from the shelf", tree, vv.viewCache[0])
        toDashboardB()
        assertEquals("the pop-up wasn't open again", listOf("script.closed"), calls())
    }

    @Test fun aNativePanelRunsItOnce() {
        open(old("#room", service("closed")))
        go("/history")
        await("History is open") { NativePanels.isOpen(vv) }
        assertEquals(listOf("script.closed"), calls())
        page.goBack()
        at("/dash-a/main")
        assertEquals(listOf("script.closed"), calls())
    }

    @Test fun onePopUpThatIsClosingAlreadyRunsItNoSecondTime() {
        open(old("#room", service("closed")))
        assertTrue(vv.popUps.close())
        assertNotNull("still sliding away", vv.popUps.sheet)
        go("/dash-a/other")
        at("/dash-a/other")
        assertEquals(listOf("script.closed"), calls())
    }

    @Test fun aLostConnectionRunsNothing() {
        open(old("#room", service("closed")))
        server.dropConnection()
        idle(100)
        assertEquals(emptyList<String>(), calls())
        assertTrue("it stays open", vv.popUps.showing)
    }

    @Test fun anotherSignInRunsNothing() {
        open(old("#room", service("closed")))
        ReflectionHelpers.setField(vv.session, "signIn", 1L) // what the pop-up is from; the page's own is another one by now
        go("/dash-a/other")
        assertEquals(emptyList<String>(), calls())
    }

    @Test fun anotherServerRunsNothing() {
        open(old("#room", service("closed")))
        page.load("https://192.0.2.20/dash-a/other")
        assertEquals(emptyList<String>(), calls())
    }

    @Test fun aStandalonePopUpRunsNothingAsItsSlideNeverEnds() {
        open(standalone("#room", service("closed")))
        go("/dash-a/other")
        at("/dash-a/other")
        assertEquals(emptyList<String>(), calls())
    }

    /** `hasIncomingPopupNavigation`: Bubble knows the pop-ups of the view that's left, and not the next one's. */
    @Test fun anotherPopUpOfTheSameViewKeepsItFromRunningAndTheNextViewsDoesNot() {
        open(old("#room", service("closed")), old("#hall", service("hall_closed")))
        go("#hall")
        assertEquals("from one to the other", emptyList<String>(), calls())
        go("/dash-a/other#there")
        await("the next view's pop-up is open") { vv.currentViewIndex == 1 && vv.popUps.showing }
        assertEquals(listOf("script.hall_closed"), calls())
    }

    /** Bubble's goes over the page somebody chose (read in tap-actions.js). Here they get where they were going. */
    @Test fun aCloseActionThatLeadsElsewhereOrAsksLeavesTheWayAlone() {
        val ask = service("closed").dropLast(1) + """, "confirmation": {"text": "Sure?"}}"""
        open(
            old("#room", """{"action": "navigate", "navigation_path": "/dash-b/main"}"""), old("#more", """{"action": "more-info", "entity": "light.lounge_lamp"}"""),
            old("#ask", ask),
        )
        for (hash in listOf("#room", "#more", "#ask")) {
            if (!vv.popUps.showing) go("/dash-a/main$hash")
            idle(500)
            assertTrue(hash, vv.popUps.showing)
            go("/dash-a/other")
            at("/dash-a/other")
            idle(500)
            assertEquals(hash, 1, vv.currentViewIndex)
            assertEquals("$hash: nothing over the page", null, vv.openSheet)
            assertFalse(hash, dev.glassworks.engine.vitro.ui.OpenWindows.hasModalDialog(vv))
            assertEquals(hash, emptyList<String>(), calls())
            go("/dash-a/main")
            at("/dash-a/main")
        }
    }
}
