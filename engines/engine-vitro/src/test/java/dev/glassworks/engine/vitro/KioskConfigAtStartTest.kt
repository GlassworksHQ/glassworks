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
import org.json.JSONObject
import org.junit.After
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

/**
 * A Vitro page started after Full screen was turned off (#3383: an app restart): the app greets it with its settings as
 * it connects (core's `PageConnect`), and the page shows the header and docks the sidebar as HA does, as before the
 * restart. Before, the app sent a `config` only when a setting changed, and the page kept its defaults, both hidden.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class KioskConfigAtStartTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private lateinit var activity: Activity
    private val server = FakeHaServer().apply { dashboardConfig = JSONObject("""{"views": [{"title": "Home", "path": "home", "cards": []}]}""") }
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * The app as MainActivity greets a page that connects (core's `PageConnect`): its state, then [config], the
     * settings as they are now. Nothing changed since the app started, so it sends no other `config`.
     */
    private class SettingsHost(val recorded: RecordingHost, private val config: JSONObject) : PageHost by recorded {
        override fun onConnect(port: PagePort) {
            recorded.onConnect(port)
            port.post(JSONObject().put("type", "state").put("state", JSONObject()))
            port.post(JSONObject().put("type", "config").put("config", config))
        }
    }

    @Test
    fun aPageStartedWithFullScreenOffShowsTheSidebarAndHeader() {
        val host = SettingsHost(RecordingHost(), JSONObject().put("hideHeader", false).put("hideSidebar", false).put("pageStorage", true))
        val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/home")
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { engines += it }
        val page = engine.open(activity, host, Color.BLACK).also { opened += it }
        idle()
        val view = (page.view as ViewGroup).getChildAt(0) as VitroView
        page.load("$base/wall-test/home")
        awaitCondition("the dashboard is ready", tick = { idle() }) { host.recorded.messages("ready").isNotEmpty() }
        assertFalse("the sidebar isn't hidden", view.header.hideSidebar)
        assertFalse("the header isn't hidden", view.hideHeader)
        // At 1280 dp, with no dock stored, HA docks the sidebar: 256 dp beside the dashboard.
        page.view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        page.view.layout(0, 0, 1280, 800)
        idle()
        assertTrue("the sidebar docked: ${view.sidebar.inset}", view.sidebar.docked)
    }
}
