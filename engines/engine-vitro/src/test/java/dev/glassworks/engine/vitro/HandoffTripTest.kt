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
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration

/**
 * The trip to HA's frontend and back on a whole page (#3454): what ends the wait, what a page left behind can still say,
 * and a dashboard that comes back by itself once Vitro can draw it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffTripTest {
    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private lateinit var activity: Activity
    private val server = FakeHaServer()
    private val host = RecordingHost()
    private val fb = RecordingEngine(paints = false)
    private lateinit var engine: VitroEngine
    private lateinit var page: Page

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboards = JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "web-test").put("title", "Web"))
        server.dashboardConfigs = mapOf("web-test" to JSONObject("""{"strategy": {"type": "areas"}}"""))
        engine = VitroEngine(
            fallback = fb, settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = living) },
            enabled = { true }, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        page.load(living)
        awaitCondition("ready", tick = { idle() }) { host.messages("ready").isNotEmpty() }
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching {
            val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
            (f.get(page) as? HaDashboardClient)?.close()
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val native get() = (page.view as ViewGroup).getChildAt(0) as VitroView
    private val opened get() = fb.opens.single { it.background == Color.BLACK }
    private val frontend: PageHost get() = opened.host
    private val fp get() = fb.pages[fb.opens.indexOf(opened)]

    /** A document of HA's page, with the helper in it. */
    private inner class Document(override val url: String, override val topLevel: Boolean = true) : PagePort {
        override fun post(message: JSONObject) {}
        fun says(type: String) { frontend.onPortMessage(this, JSONObject().put("type", type)); idle() }
    }

    /** HA's page at [url] starts, and its helper connects. */
    private fun document(url: String, topLevel: Boolean = true) = Document(url, topLevel).also {
        if (topLevel) frontend.onPageStart(url)
        frontend.onConnect(it)
        idle()
    }

    private fun open(url: String) { page.load(url); idle() }
    private fun covered(why: String) { settleHandoff(); assertEquals(why, View.VISIBLE, native.visibility) }
    private fun uncovered(why: String) { settleHandoff(); assertEquals(why, View.GONE, native.visibility); assertEquals(why, View.VISIBLE, fp.view.visibility) }

    @Test fun theNativeViewStaysUntilHomeAssistantsPageIsReadyNotJustPainted() {
        open("$base/energy")
        val doc = document("$base/energy")
        doc.says("launch")
        frontend.onFirstPaint() // HA's launch screen, with its own "Loading..."
        frontend.onPageStop(true)
        covered("HA's own launch screen isn't its page")
        after(12_000)
        covered("a slow start, still going")
        doc.says("ready")
        uncovered("ready")
    }

    @Test fun aPageThatSaysNothingIsUncoveredAfterTenSecondsAndASlowStartAfterFortyFive() {
        open("$base/energy")
        frontend.onFirstPaint()
        after(9_000)
        covered("no word yet")
        after(1_500)
        uncovered("no helper on this page")

        page.goBack(); settleHandoff()
        open("$base/energy")
        document("$base/energy").says("launch")
        after(43_000)
        covered("HA said it is loading")
        after(3_000)
        uncovered("45 s")
    }

    @Test fun aStartHomeAssistantCantFinishShowsItsOwnMessage() {
        open("$base/energy")
        val doc = document("$base/energy")
        doc.says("launch")
        doc.says("startFailed")
        uncovered("its error")
    }

    @Test fun onlyTheTopDocumentOfThisTripEndsTheWait() {
        open("$base/energy")
        document("$base/energy", topLevel = false).says("ready")
        covered("a frame's word")
        val left = document("$base/energy")
        page.goBack()
        settleHandoff()
        covered("cancelled")

        // The page left behind says it's ready while the next one loads.
        open("$base/todo")
        left.says("ready")
        left.says("startFailed")
        covered("the cancelled page's word")
        // Its connection can come late too.
        Document("$base/energy").also { frontend.onConnect(it) }.says("ready")
        covered("a late connection of the cancelled page")
        document("$base/todo").says("ready")
        uncovered("this trip's")
    }

    @Test fun backWhileItLoadsCancelsAndNothingOpensLaterByItself() {
        open("$base/energy")
        val doc = document("$base/energy")
        doc.says("launch")
        fp.canGoBack = true // HA's page has a step of its own already: Back cancels all the same
        page.goBack()
        idle()
        assertEquals("no step inside HA's page", 0, fp.backs)
        assertEquals("the page goes", View.GONE, fp.view.visibility)
        val locations = host.locations.size
        frontend.onFirstPaint()
        frontend.onLocationChange("$base/energy")
        frontend.onPageStop(true)
        doc.says("ready")
        after(60_000)
        covered("still the dashboard a minute later")
        assertEquals(View.GONE, fp.view.visibility)
        assertFalse("and nothing says HA's page is up", host.locations.drop(locations).any { it?.contains("/energy") == true })
    }

    @Test fun aDashboardComesBackByItselfOnceAnEditMakesItOneVitroDraws() {
        open("$base/web-test/home")
        awaitCondition("left to HA", tick = { idle() }) { fb.opens.any { it.background == Color.BLACK } }
        document("$base/web-test/home").says("ready")
        uncovered("a strategy")
        fun edited(path: String) { server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated").put("data", JSONObject().put("url_path", path))); after(500) }

        edited("web-test")
        uncovered("still a strategy")
        server.dashboardConfigs = mapOf("web-test" to JSONObject("""{"views": [{"title": "Home", "path": "home", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}"""))
        edited("wall-test")
        uncovered("another dashboard's edit")
        // Saved with the editor open: it stays until the editor closes.
        frontend.onLocationChange("$base/web-test/home?edit=1")
        edited("web-test")
        uncovered("the editor is open")
        frontend.onLocationChange("$base/web-test/home")
        awaitCondition("back by itself", tick = { idle() }) { native.visibility == View.VISIBLE && fp.view.visibility == View.GONE }
        awaitCondition("the edited dashboard", tick = { idle() }) { native.dashboard?.views?.singleOrNull()?.title == "Home" }
        assertTrue(page.canGoBack)
    }

    @Test fun eachTripIsTimedInTheLogWithoutSayingWhere() {
        open("$base/energy")
        val doc = document("$base/energy")
        after(400)
        frontend.onFirstPaint()
        after(1_000)
        doc.says("ready")
        settleHandoff()
        page.goBack()
        settleHandoff()
        val lines = ShadowLog.getLogs().map { it.msg.orEmpty() }.filter { "revealed" in it }
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue(lines[0], Regex("""Hand-off: first paint 4\d\d ms, ready 14\d\d ms, revealed 1[67]\d\d ms""").containsMatchIn(lines[0]))
        assertTrue(lines[1], Regex("""Return: revealed [23]\d\d ms""").containsMatchIn(lines[1]))
        assertFalse(lines.toString(), lines.any { "energy" in it || "192.0.2.10" in it })
    }
}
