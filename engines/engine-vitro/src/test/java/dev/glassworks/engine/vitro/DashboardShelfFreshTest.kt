/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.subscribeCardModTemplate
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.WhileShown
import dev.glassworks.engine.vitro.ui.shelf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** What a dashboard from the shelf shows is as new as if it had been built again, and it asks for nothing meanwhile that it asks for by the clock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardShelfFreshTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val began = 1_790_000_000_000L

    /** One panel, on [cards]. */
    private inner class Panel(cards: String) {
        val server = FakeHaServer()
        private val host = RecordingHost()
        private val engine: VitroEngine
        private val page: Page
        private val vv: VitroView
        private var ready = 0
        private var ms = 0L

        init {
            VitroClock.freeze(began)
            server.dashboardConfigs = mapOf("dash-a" to dash(cards), "dash-b" to dash("""{"type":"tile","entity":"light.b"}"""))
            server.dashboards = JSONArray(server.dashboardConfigs.keys.map { JSONObject().put("url_path", it).put("title", it) })
            server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid","stat_energy_to":null,"cost_adjustment_day":0}],"device_consumption":[]}""")
            server.initialEntities = JSONObject().put("sensor.p", entity("20")).put("sensor.grid", entity("5")).put("light.b", entity("off"))
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            engine = VitroEngine(
                RecordingEngine(), { EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main") }, { true },
                { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
            ).apply { warmStart = false }
            page = engine.open(activity, host, Color.BLACK)
            activity.setContentView(page.view)
            idle()
            vv = (page.view as ViewGroup).getChildAt(0) as VitroView
            go("dash-a")
        }

        fun go(path: String) {
            page.load("$base/$path/main")
            val n = ++ready
            awaitCondition("$path is ready", tick = { idle() }) { host.messages("ready").size >= n && vv.currentViewBuilt }
            settle()
        }

        private fun idle(by: Long = 0L) = shadowOf(Looper.getMainLooper()).run { if (by > 0) idleFor(Duration.ofMillis(by)); idle() }

        /** Answers come on the socket's thread. */
        private fun settle() = repeat(5) { idle(); Thread.sleep(5) }

        /** The clock and the timers go on together. */
        fun pass(by: Long) {
            val end = ms + by
            while (ms < end) {
                val step = minOf(1_000L, end - ms)
                ms += step
                VitroClock.freeze(began + ms)
                idle(step)
            }
            settle()
        }

        fun changes(value: String) {
            vv.store.putLocal(EntityState("sensor.p", value, mapOf("unit_of_measurement" to "W")))
            settle()
        }

        fun asked(type: String) = server.commands(type).size
        fun onShelf() = vv.shelf.held?.key?.dashboardPath == "dash-a"
        fun tree() = vv.viewCache[0]
        fun store() = vv.store

        fun close() {
            runCatching { engine.islandServer.stop() }
            runCatching { (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.close() }
            runCatching { page.close() }
            server.shutdown()
        }
    }

    private fun dash(cards: String) = JSONObject("""{"views":[{"title":"Main","path":"main","cards":[$cards]}]}""")
    private fun entity(state: String) = JSONObject("""{"s":"$state","a":{"unit_of_measurement":"W"},"lc":1700000000.0,"lu":1700000000.0}""")

    @After fun tearDown() = VitroClock.reset()

    private fun on(cards: String, block: Panel.() -> Unit) = Panel(cards).run { try { block() } finally { close() } }

    private fun Panel.shelve() { go("dash-b"); assertTrue("on the shelf", onShelf()) }
    private fun Panel.back(tree: View?) { go("dash-a"); assertSame("from the shelf", tree, tree()) }

    /** All energy cards of a dashboard share one collection. Its hourly read, at 20 past, comes while they're on the shelf. */
    @Test fun energyIsAskedForOnceAsItsDashboardIsBack() = on(
        """{"type":"energy-sources-table"},{"type":"energy-distribution"},{"type":"energy-usage-graph"}""",
    ) {
        val tree = tree()
        pass(330_000L)
        val before = asked("energy/info")
        shelve()
        pass(100_000L)
        assertEquals("none on the shelf", before, asked("energy/info"))
        back(tree)
        assertEquals("one for all of them as they're back", before + 1, asked("energy/info"))
    }

    /** Both ask every five minutes, and that time comes while they're on the shelf. */
    @Test fun statisticsAreAskedForOnceAsTheirDashboardIsBack() = on(
        """{"type":"statistic","entity":"sensor.p","stat_type":"mean","period":{"calendar":{"period":"day"}}},
           {"type":"statistics-graph","entities":["sensor.p"],"stat_types":["mean"],"period":"5minute"}""",
    ) {
        fun reads() = asked("recorder/statistic_during_period") to asked("recorder/statistics_during_period")
        val tree = tree()
        assertEquals(1 to 1, reads())
        pass(240_000L)
        shelve()
        pass(90_000L)
        assertEquals("none on the shelf", 1 to 1, reads())
        back(tree)
        assertEquals("one as they're back", 2 to 2, reads())
    }

    /** Its condition doesn't hold as it's back. Once it does, the statistic is read every five minutes again. */
    @Test fun aStatisticHiddenAsItIsBackGoesOnOnceItShows() = on(
        """{"type":"statistic","entity":"sensor.p","stat_type":"mean","period":{"calendar":{"period":"day"}},"visibility":[{"condition":"state","entity":"light.b","state":"off"}]}""",
    ) {
        fun reads() = asked("recorder/statistic_during_period")
        fun light(state: String) { store().putLocal(EntityState("light.b", state, emptyMap())); pass(CardGate.KEEP_MS + 1_000L) }
        val tree = tree()
        light("on")
        shelve(); pass(10_000L); server.initialEntities.put("light.b", entity("on")); back(tree)
        light("off")
        val shown = reads()
        pass(310_000L)
        assertEquals("five minutes later", shown + 1, reads())
    }

    /** Back within [CardGate.KEEP_MS], before the graph counts as left: read again only for what changed. */
    @Test fun aMiniGraphReadsWhatChangedAtOnceAfterAQuickReturn() = on("""{"type":"custom:mini-graph-card","entities":["sensor.p"]}""") {
        fun reads() = asked("history/history_during_period")
        val tree = tree()
        val first = reads()
        shelve(); pass(3_000L); back(tree)
        assertEquals("nothing changed", first, reads())
        shelve(); changes("30"); pass(3_000L); back(tree)
        assertEquals("it changed", first + 1, reads())
        shelve(); changes("40"); pass(60_000L); back(tree)
        assertEquals("away for longer, once too", first + 2, reads())
    }

    /** Cards write them as they're built: energy costs, and the home in the energy flow. */
    @Test fun aNewCurrencyOrNameOfTheHomeBuildsItAnew() = on("""{"type":"tile","entity":"sensor.p"}""") {
        for ((key, value) in listOf("currency" to "SEK", "location_name" to "Cottage")) {
            val tree = tree()
            shelve()
            server.haConfig = JSONObject(server.haConfig.toString()).put(key, value)
            val asked = asked("get_config")
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
            awaitCondition("the config is read", tick = { pass(20L) }) { asked("get_config") > asked }
            pass(200L)
            go("dash-a")
            assertNotSame(key, tree, tree())
        }
    }

    /** A condition hides a card just before its dashboard is left. Its own gate closes on the shelf, and ends what it follows. */
    @Test fun aCardHiddenByItsConditionStopsOnTheShelf() {
        val main = Handler(Looper.getMainLooper())
        val view = CardGate(outer = null, shown = true)
        val card = CardGate(outer = view, shown = true)
        val untie = card.tie()
        var stops = 0
        val feed = WhileShown(main, {}, { stops++ }, card)
        feed.follow(true)
        val close = Runnable { card.hide() }
        card.follow(visible = false, main, close)
        feed.follow(false)
        view.setShelved(true)
        feed.follow(false)
        assertTrue(feed.running)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CardGate.KEEP_MS + 100))
        assertFalse(feed.running)
        assertEquals(1, stops)
        card.show()
        feed.follow(false)
        assertTrue("its condition holds again", feed.running)
        view.setShelved(false)
        feed.follow(true)
        card.hide()
        assertTrue("on screen it's told by its own visibility", feed.running)
        untie()
    }

    @Test fun aTemplateWithTheUserAloneAsksAgainOnceItIsBack() {
        val gate = CardGate(outer = null, shown = true)
        var user = "Alice"
        var signedIn: (() -> Unit)? = null
        val asked = ArrayList<String>()
        val store = EntityStore()
        val session = testSession(
            store, haUser = { JSONObject().put("name", user) }, watchToken = { signedIn = it; {} },
            subscribeWs = { m, _, _ -> asked += m.getJSONObject("variables").optString("user"); {} },
        )
        val ctx = testContext(Robolectric.buildActivity(Activity::class.java).setup().get(), store, session = session)
        val end = VitroCardContext(ctx.session, ctx.scope.withGate(gate)).subscribeCardModTemplate("{{ user }}", JSONObject()) {}
        gate.setShelved(true)
        user = "Bob"
        signedIn?.invoke()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("not on the shelf", listOf("Alice"), asked)
        gate.setShelved(false)
        assertEquals(listOf("Alice", "Bob"), asked)
        end()
    }
}
