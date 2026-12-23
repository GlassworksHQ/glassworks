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
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * A service call without a touch, as TalkBack or a web card makes one: what comes back may be its answer, so for a while no
 * number waits for others ([StateDraws.acted]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceCallDrawsAtOnceTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val server = FakeHaServer().apply {
        dashboardConfig = JSONObject("""{"views": [{"title": "Home", "path": "home", "cards": [{"type": "tile", "entity": "sensor.power"}]}]}""")
    }
    private var engine: VitroEngine? = null
    private var page: Page? = null

    @After
    fun tearDown() {
        engine?.let { runCatching { it.islandServer.stop() } }
        page?.let { p ->
            runCatching { p.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(p) as? HaDashboardClient }.getOrNull()?.close()
        }
        server.shutdown()
    }

    @Test
    fun nothingWaitsAfterAServiceCall() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val main = shadowOf(Looper.getMainLooper())
        val host = RecordingHost()
        val e = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "${FakeHaServer.BASE}/wall-test/home") },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            socketFactory = server::connect,
        ).also { engine = it }
        val p = e.open(activity, host, Color.BLACK).also { page = it }
        main.idle()
        val view = (p.view as ViewGroup).getChildAt(0) as VitroView
        p.load("${FakeHaServer.BASE}/wall-test/home")
        awaitCondition("the dashboard is ready", tick = { main.idle() }) { host.messages("ready").isNotEmpty() }
        val session = checkNotNull(view.session)
        val drawn = ArrayList<String>()
        fun number(name: String) = session.stateDraws.draw({ drawn += name }, mayWait = true).also { main.idle() }

        main.idleFor(Duration.ofSeconds(10))
        number("first")
        main.idleFor(Duration.ofMillis(100))
        number("waits")
        assertEquals(listOf("first"), drawn)
        session.callService("script", "turn_on", JSONObject().put("entity_id", "script.evening"), null)
        main.idle()
        assertEquals("the call takes along what waits", listOf("first", "waits"), drawn)
        main.idleFor(Duration.ofMillis(100))
        number("answer")
        assertEquals("the answer", "answer", drawn.last())

        // A to-do item, an update's install and a web card send theirs as a plain command.
        main.idleFor(Duration.ofSeconds(10))
        number("second")
        main.idleFor(Duration.ofMillis(100))
        session.callWs(JSONObject().put("type", "get_services")) { _, _, _ -> }
        number("a question ends no wait")
        assertEquals("second", drawn.last())
        session.callWs(JSONObject().put("type", "call_service").put("domain", "todo").put("service", "add_item")) { _, _, _ -> }
        main.idle()
        assertEquals("a question ends no wait", drawn.last())
        main.idleFor(Duration.ofMillis(100))
        number("its answer")
        assertEquals("its answer", drawn.last())
    }
}
