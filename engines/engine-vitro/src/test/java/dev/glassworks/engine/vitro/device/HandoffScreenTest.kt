/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.NoHaFrontendFetch
import dev.glassworks.engine.vitro.RecordingEngine
import dev.glassworks.engine.vitro.RecordingHost
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.awaitCondition
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.device.ScreenReadiness.Poll
import dev.glassworks.engine.vitro.ui.VitroView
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

/** A screen Vitro hands to HA's frontend, as the device parity run polls it (#3454): the real engine, a page that never says it's ready. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffScreenTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val server = FakeHaServer()
    private val host = RecordingHost()
    private val web = RecordingEngine(paints = false)
    private lateinit var engine: VitroEngine
    private lateinit var page: Page

    @Before fun open() {
        server.missingDashboards = setOf("lovelace")
        server.dashboards = org.json.JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "web-test").put("title", "Web"))
        server.dashboardConfigs = mapOf("web-test" to JSONObject("""{"strategy": {"type": "areas"}}"""))
        val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")
        engine = VitroEngine(web, { settings }, enabled = { true }, testDashboard = { null },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        page.load("$base/wall-test/living")
        awaitCondition("ready", tick = { after(0) }) { host.messages("ready").isNotEmpty() }
    }

    @After fun close() {
        runCatching { engine.islandServer.stop() }
        runCatching { (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.close() }
        server.shutdown()
    }

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun nativeView(): VitroView? = VitroDump.vitroView(page.view)

    /** As DeviceParityRun polls Vitro's screen. */
    private fun dump() = VitroDump.dump(page.view, 1f, handedOff = HandoffScreen.handedOff(engine)).put("covered", HandoffScreen.covered(engine, page))
    private fun poll(d: JSONObject, waitedMs: Long, expect: Int = 16) = ScreenReadiness.poll(d, expect, waitedMs, loaded = true, otherSlots = 8)

    @Test fun aDashboardVitroDrawsIsItsOwn() {
        val d = dump()
        assertTrue(d.getBoolean("native"))
        assertFalse(d.getBoolean("covered"))
        assertTrue(d.getJSONArray("slots").length() > 0)
        assertEquals(Poll.CAPTURE, poll(d, 1_000, expect = 1))
    }

    @Test fun aScreenHandedToHasFrontendIsNeverAnEmptyNativeOneWhileTheCurtainCoversIt() {
        page.load("$base/web-test")
        awaitCondition("handed off", tick = { after(0) }) { web.pages.any { p -> p.loads.any { "web-test" in it } } }
        // What the run saw in b772 and b774: the native view on screen, over a page that says nothing.
        assertEquals(View.VISIBLE, nativeView()?.visibility)
        val covered = dump()
        assertFalse("handed off", covered.getBoolean("native"))
        assertTrue("under the curtain", covered.getBoolean("covered"))
        assertEquals("none of it is Vitro's", 0, covered.getJSONArray("slots").length())
        for (waited in listOf(1_000L, 9_000L, 15_001L, 59_000L)) assertEquals("$waited ms", Poll.WAIT, poll(covered, waited))
        assertEquals("nor when HA draws nothing there", Poll.WAIT, poll(covered, 15_001, expect = 0))
        assertTrue(ScreenReadiness.covered(null, covered))

        // The curtain gives up on a page that says nothing. From then on the screen is HA's, for the driver to split.
        after(11_000)
        assertEquals(null, nativeView())
        val shown = dump()
        assertFalse(shown.getBoolean("native"))
        assertFalse(shown.getBoolean("covered"))
        assertEquals(Poll.WAIT, poll(shown, 1_000))
        assertEquals(Poll.FRONTEND, poll(shown, 15_001))
        assertFalse(ScreenReadiness.covered(shown, shown))
        assertTrue("a screenshot begun under the curtain", ScreenReadiness.covered(covered, shown))
    }

    @Test fun aMoreInfoHomeAssistantDrawsIsCapturedOnlyOnceTheCurtainIsGone() {
        nativeView()!!.openMoreInfo("person.alex")
        after(0)
        // HA's dialog, as the probe in its page reads it: up and still, under the native view.
        fun dialog() = JSONObject("""{"slots":[{"x":0,"y":0,"w":100,"h":100}]}""").put("covered", HandoffScreen.covered(engine, page))
        val under = dialog()
        assertTrue(under.getBoolean("covered"))
        assertEquals(Poll.WAIT, poll(under, 6_000, expect = 1))
        after(11_000)
        assertEquals(Poll.CAPTURE, poll(dialog(), 12_000, expect = 1))
    }

    @Test fun theNativeViewBackFromHasFrontendIsVitrosAgain() {
        page.load("$base/web-test")
        awaitCondition("handed off", tick = { after(0) }) { HandoffScreen.handedOff(engine) }
        after(11_000)
        page.goBack()
        awaitCondition("native again", tick = { after(20) }) { nativeView() != null && !HandoffScreen.handedOff(engine) }
        assertFalse(HandoffScreen.covered(engine, page))
        assertTrue(dump().getBoolean("native"))
    }
}
