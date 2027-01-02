/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** A returned generated panel draws the exact same pixels as a freshly built one, even after live state updates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardShelfStrategyPixelTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val beganMs = 1_792_074_600_000L

    @After
    fun tearDown() {
        VitroClock.reset()
        HaText.reset()
    }

    private fun setupServer(): FakeHaServer = FakeHaServer().apply {
        haConfig = JSONObject(
            """{"location_name":"Maple House","time_zone":"UTC","currency":"USD","version":"2026.12.0",
                "state":"RUNNING","recovery_mode":false,"components":[],
                "unit_system":{"temperature":"°C","length":"km"}}""",
        )
        otherPanels = mapOf("home" to "home", "light" to "light", "security" to "security")
        dashboards = JSONArray("""[{"url_path":"dash-a","title":"A"}]""")
        dashboardConfigs = mapOf(
            "dash-a" to JSONObject("""{"views":[{"title":"Main","path":"main","cards":[{"type":"tile","entity":"light.a"}]}]}"""),
        )
        areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge","floor_id":"ground"}]""")
        floorRegistry = JSONArray("""[{"floor_id":"ground","name":"Ground Floor","level":0}]""")
        entityRegistryDisplay = JSONObject(
            """{"entities":[
                {"ei":"light.a","ai":"lounge","lb":[]},
                {"ei":"lock.front","ai":"lounge","lb":[]}
            ]}""",
        )
        initialEntities = JSONObject()
            .put("light.a", entity("off", "Lounge Lamp"))
            .put("lock.front", entity("locked", "Front Door"))
        systemData["home"] = JSONObject().put("hide_welcome_message", true)
        currentUser = JSONObject("""{"id":"user-alice","name":"Alice","is_owner":false,"is_admin":true}""")
    }

    private fun entity(state: String, name: String) = JSONObject()
        .put("s", state)
        .put("a", JSONObject().put("friendly_name", name))
        .put("lc", 1700000000.0)
        .put("lu", 1700000000.0)

    private fun idle(ms: Long = 0L) = shadowOf(Looper.getMainLooper()).run { if (ms > 0) idleFor(Duration.ofMillis(ms)); idle() }
    private fun settle() = repeat(8) { idle(); Thread.sleep(5) }

    private fun capture(view: View): Bitmap {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 800, 600)
        settle()
        return Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.BLACK)
            view.draw(canvas)
        }
    }

    private fun diffPixels(a: Bitmap, b: Bitmap): String {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        var diff = 0
        var minX = Int.MAX_VALUE
        var maxX = -1
        var minY = Int.MAX_VALUE
        var maxY = -1
        var sampleA = 0
        var sampleB = 0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                val i = y * a.width + x
                if (pa[i] != pb[i]) {
                    if (diff == 0) {
                        sampleA = pa[i]
                        sampleB = pb[i]
                    }
                    diff++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (diff == 0) "0" else "$diff bbox=($minX..$maxX, $minY..$maxY) fresh=#${Integer.toHexString(sampleA)} returned=#${Integer.toHexString(sampleB)}"
    }

    private fun openHost(server: FakeHaServer): Triple<VitroEngine, Page, VitroView> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = RecordingHost()
        val engine = VitroEngine(
            RecordingEngine(), { EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main") }, { true },
            { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
        ).apply { warmStart = false }
        val page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        idle()
        val vv = (page.view as ViewGroup).getChildAt(0) as VitroView
        return Triple(engine, page, vv)
    }

    private fun closeHost(engine: VitroEngine, page: Page, server: FakeHaServer) {
        runCatching { engine.islandServer.stop() }
        runCatching { (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.close() }
        runCatching { page.close() }
        server.shutdown()
    }

    private fun verifyPixelParity(panel: String) {
        VitroClock.freeze(beganMs)
        HaText.reset()
        HaText.install("en", STRINGS)

        // 1. Returned-from-shelf panel after live state changes while shelved.
        val serverReturned = setupServer()
        val (eng1, page1, vv1) = openHost(serverReturned)
        val returnedBmp: Bitmap
        try {
            page1.load("$base/$panel")
            awaitCondition("$panel built", tick = { idle() }) { vv1.currentViewBuilt && vv1.drawnDashboard() == panel }
            settle()
            val tree = vv1.viewCache[0]!!

            page1.load("$base/dash-a/main")
            awaitCondition("dash-a built", tick = { idle() }) { vv1.currentViewBuilt && vv1.drawnDashboard() == "dash-a" }
            settle()
            assertEquals("$panel shelved", panel, vv1.shelf.held?.key?.dashboardPath)

            // Live state changes while shelved!
            serverReturned.initialEntities.put("light.a", entity("on", "Lounge Lamp"))
            serverReturned.initialEntities.put("lock.front", entity("unlocked", "Front Door"))
            vv1.store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lounge Lamp")))
            vv1.store.putLocal(EntityState("lock.front", "unlocked", mapOf("friendly_name" to "Front Door")))
            settle()

            page1.load("$base/$panel")
            awaitCondition("$panel returned", tick = { idle() }) { vv1.currentViewBuilt && vv1.drawnDashboard() == panel }
            settle()
            assertSame("$panel restored same view", tree, vv1.viewCache[0])
            returnedBmp = capture(page1.view)
        } finally {
            closeHost(eng1, page1, serverReturned)
        }

        // 2. Freshly built panel with the exact same navigation history and post-change states (shelf cleared).
        val serverFresh = setupServer().apply {
            initialEntities.put("light.a", entity("on", "Lounge Lamp"))
            initialEntities.put("lock.front", entity("unlocked", "Front Door"))
        }
        val (eng2, page2, vv2) = openHost(serverFresh)
        val freshBmp: Bitmap
        try {
            page2.load("$base/dash-a/main")
            awaitCondition("fresh dash-a built", tick = { idle() }) { vv2.currentViewBuilt && vv2.drawnDashboard() == "dash-a" }
            settle()
            vv2.shelf.clear()
            page2.load("$base/$panel")
            awaitCondition("fresh $panel built", tick = { idle() }) { vv2.currentViewBuilt && vv2.drawnDashboard() == panel }
            settle()
            freshBmp = capture(page2.view)
        } finally {
            closeHost(eng2, page2, serverFresh)
        }

        assertEquals("$panel returned vs fresh pixel diff", "0", diffPixels(freshBmp, returnedBmp))
    }

    @Test fun homeReturnedMatchesFreshPixels() = verifyPixelParity("home")

    @Test fun lightReturnedMatchesFreshPixels() = verifyPixelParity("light")

    @Test fun securityReturnedMatchesFreshPixels() = verifyPixelParity("security")

    private companion object {
        val STRINGS = mapOf(
            "panel.home" to "Home",
            "panel.light" to "Lights",
            "panel.security" to "Security",
            "ui.panel.lovelace.strategy.home.areas" to "Areas",
            "ui.panel.lovelace.strategy.home.other_areas" to "Other areas",
            "ui.panel.lovelace.strategy.home.devices" to "Devices",
            "ui.panel.lovelace.strategy.home.summaries" to "Summaries",
            "ui.panel.lovelace.strategy.light.on" to "On",
            "ui.panel.lovelace.strategy.light.off" to "Off",
            "ui.panel.lovelace.strategy.light.turn_on_area" to "Turn on {area}",
            "ui.panel.lovelace.strategy.light.turn_off_area" to "Turn off {area}",
            "ui.panel.lovelace.strategy.light.lights" to "Lights",
            "ui.panel.lovelace.strategy.light.other_lights" to "Other lights",
            "ui.panel.lovelace.strategy.security.devices" to "Devices",
            "ui.panel.lovelace.strategy.security.other_devices" to "Other devices",
            "ui.card.home-summary.count_lights_on" to "{count} on",
            "ui.card.home-summary.all_lights_off" to "All off",
            "ui.card.home-summary.count_locks_unlocked" to "{count} lock unlocked",
            "ui.card.home-summary.all_secure" to "All secure",
        )
    }
}
