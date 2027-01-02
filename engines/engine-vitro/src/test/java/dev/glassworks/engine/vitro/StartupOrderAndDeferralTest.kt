/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import dev.glassworks.engine.vitro.data.DisplayRequests
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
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
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Verifies Point 4:
 * - `auth/current_user` and `get_panels` go out BEFORE `subscribe_entities`.
 * - The access gate stays enforced: a cached dashboard is NEVER shown until Home Assistant confirms access.
 * - `config/device_registry/list` and `frontend/get_icons` wait until after the first paint when no visible card needs
 *   them, and are sent immediately before first paint when a visible card does need them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StartupOrderAndDeferralTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private lateinit var activity: Activity
    private val server = FakeHaServer()
    private val clients = ArrayList<HaDashboardClient>()

    @Before
    fun setUp() {
        HaDisplay.reset()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After
    fun tearDown() {
        clients.forEach { it.close() }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun jwtToken(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val h = enc.encodeToString("""{"alg":"HS256"}""".toByteArray())
        val p = enc.encodeToString("""{"iss":"signin-test-4"}""".toByteArray())
        return "$h.$p.sig"
    }

    @Test
    fun authCurrentUserAndGetPanelsGoBeforeSubscribeEntities() {
        val store = EntityStore()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = store,
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            deferUntilFirstPaint = true,
        ).also { clients += it }

        client.followEntities(setOf("sensor.kitchen_temp"))
        client.start("wall-test")

        awaitCondition("subscribe_entities sent") { server.commands("subscribe_entities").isNotEmpty() }
        val sent = server.received.toList().drop(1) // after `auth`
        val userIdx = sent.indexOfFirst { it.getString("type") == "auth/current_user" }
        val panelsIdx = sent.indexOfFirst { it.getString("type") == "get_panels" }
        val subIdx = sent.indexOfFirst { it.getString("type") == "subscribe_entities" }
        assertTrue("auth/current_user sent before subscribe_entities ($userIdx < $subIdx)", userIdx in 0 until subIdx)
        assertTrue("get_panels sent before subscribe_entities ($panelsIdx < $subIdx)", panelsIdx in 0 until subIdx)
    }

    @Test
    fun deviceRegistryAndIconsWaitUntilFirstPaintWhenNoVisibleCardNeedsThem() {
        val store = EntityStore()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = store,
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            deferUntilFirstPaint = true,
        ).also { clients += it }

        val snapshotHandled = CountDownLatch(1)
        client.onEntitySnapshotsSettled = snapshotHandled::countDown
        client.followEntities(setOf("sensor.kitchen_temp", "light.lounge_lamp"))
        client.start("wall-test")

        awaitCondition("area registry answered") { server.answered.contains("config/area_registry/list") }
        assertTrue("what the states' names and icons need is asked for, or put aside", snapshotHandled.await(10, TimeUnit.SECONDS))
        answerToPing(client)

        assertEquals(
            "device_registry deferred before first paint",
            0,
            server.commands("config/device_registry/list").size,
        )
        assertEquals(
            "get_icons deferred before first paint for core-domain entities",
            0,
            server.commands("frontend/get_icons").size,
        )

        // First paint happens: both device registry and icons are flushed immediately.
        client.onFirstPaint()
        awaitCondition("device_registry and icons sent after first paint") {
            server.commands("config/device_registry/list").isNotEmpty() &&
                server.commands("frontend/get_icons").isNotEmpty()
        }
    }

    /** What was sent before this has reached the server: it answers in order. */
    private fun answerToPing(client: HaDashboardClient) {
        val answered = CountDownLatch(1)
        client.callWs(JSONObject().put("type", "ping")) { _, _, _ -> answered.countDown() }
        assertTrue("ping answered", answered.await(10, TimeUnit.SECONDS))
    }

    /** A batch that began on a connection that's gone comes late: what the next one put aside for the first paint is still asked for. */
    @Test
    fun aLateBatchOfTheLastConnectionLeavesTheIconsThatWait() {
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = EntityStore(),
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            deferUntilFirstPaint = true,
        ).also { clients += it }
        client.followEntities(setOf("sensor.kitchen_temp", "light.lounge_lamp"))
        client.start("wall-test")
        awaitCondition("connected") { client.connection != null }
        val ended = client.connection!!
        val again = CountDownLatch(1)
        server.dropConnection()
        awaitCondition("gone") { client.connection == null }
        client.onEntitySnapshotsSettled = again::countDown
        assertTrue("connected again, the icons put aside", again.await(20, TimeUnit.SECONDS))
        answerToPing(client)
        assertEquals("they wait", 0, server.commands("frontend/get_icons").size)

        fun Any.part(name: String): Any = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)!!
        (client.part("metadata").part("requests") as DisplayRequests).load(ended, listOf("light.lounge_lamp"), deferIcons = true)
        client.onFirstPaint()
        awaitCondition("asked for with the first paint") { server.commands("frontend/get_icons").isNotEmpty() }
    }

    @Test
    fun deviceRegistryAndIconsAreFetchedBeforeFirstPaintWhenVisibleCardNeedsThem() {
        val store = EntityStore()
        val client = HaDashboardClient(
            haBase = FakeHaServer.BASE,
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) },
            store = store,
            connect = server::connect,
            listener = object : HaDashboardClient.Listener {},
            deferUntilFirstPaint = true,
        ).also { clients += it }

        // A view with an area card (needs device registry) and a custom-domain entity (needs HA icons).
        val cfg = LovelaceParser.parseDashboard(
            JSONObject().put(
                "views",
                JSONArray().put(
                    JSONObject().put("title", "Rooms").put(
                        "cards",
                        JSONArray()
                            .put(JSONObject().put("type", "area").put("area", "kitchen"))
                            .put(JSONObject().put("type", "tile").put("entity", "custom_widget.dial_1")),
                    ),
                ),
            ),
        )
        client.followEntities(setOf("custom_widget.dial_1"))
        client.start("wall-test")
        awaitCondition("connected and area registry answered") { server.answered.contains("config/area_registry/list") }

        client.noteVisibleView(cfg.views.first())
        awaitCondition("device_registry and icons flushed before first paint") {
            server.commands("config/device_registry/list").isNotEmpty() &&
                server.commands("frontend/get_icons").isNotEmpty()
        }
    }

    @Test
    fun cachedDashboardStillWaitsForAccessConfirmationBeforeShowing() {
        val token = jwtToken()
        server.acceptedTokens = setOf(token)
        // Seed warm-start cache for an admin-only dashboard, then connect as a non-admin user with get_panels held.
        server.currentUser = JSONObject("""{"id": "kid-user", "name": "Kid", "is_owner": false, "is_admin": false}""")
        val cache = WarmDashboardCache.of(activity)
        val key = WarmDashboardCache.Key.of(FakeHaServer.BASE, "signin-test-4")!!
        val keptJson = """{"views":[{"title":"Admin","cards":[{"type":"tile","entity":"sensor.kitchen_temp"}]}]}"""
        cache.putDashboard(key, "admin-only", keptJson)

        // Its config's answer is held too: that one's refusal ends the wait by itself.
        server.holdTypes += listOf("get_panels", "lovelace/config")
        val host = RecordingHost()
        val fallback = RecordingEngine()
        val engine = VitroEngine(
            fallback = fallback,
            enabled = { true },
            settings = { dev.glassworks.engine.EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "${FakeHaServer.BASE}/admin-only/0") },
            tokenProvider = { _, done -> done(HaToken.Ok(token)) },
            socketFactory = server::connect,
        ).also { it.warmStart = true }
        try {
            val page = engine.open(activity, host, Color.BLACK)
            try {
                val view = page.javaClass.getDeclaredField("vitroView").apply { isAccessible = true }.get(page) as VitroView
                fun look() {
                    idle()
                    assertFalse("the kept dashboard is never on screen", view.dashboard?.views.orEmpty().any { it.title == "Admin" })
                }
                page.load("${FakeHaServer.BASE}/admin-only/0")
                awaitCondition("get_panels held on server", tick = ::look) { server.commands("get_panels").isNotEmpty() }
                idle()
                assertTrue("cached dashboard must NOT show before get_panels confirms access", host.messages("ready").isEmpty())

                // Release get_panels: admin-only is refused for the non-admin user, never shown from cache.
                server.release("get_panels")
                val client = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient
                awaitCondition("access known", tick = ::look) { client.accessKnown() }
                repeat(20) { look(); Thread.sleep(10) }
                server.release("lovelace/config")
                awaitCondition("refused, and left to Home Assistant's page", tick = ::look) { fallback.opens.isNotEmpty() }
                look()
                assertFalse("refused dashboard must not signal native ready", host.messages("ready").any { it.optString("why") == "vitro" })
            } finally {
                page.close()
            }
        } finally {
            engine.islandServer.stop()
        }
    }
}
