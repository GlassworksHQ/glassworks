/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptHost
import dev.glassworks.engine.vitro.scripts.CardScriptRunner
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** When the JavaScript of a page's cards ends, and what's left of it then: nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ScriptPagesEndTest {
    private val base = FakeHaServer.BASE
    private val server = FakeHaServer()
    private val host = RecordingHost()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private val vv get() = (page.view as ViewGroup).getChildAt(0) as VitroView
    @Volatile private var token: HaToken = HaToken.Ok(FakeHaServer.TOKEN)
    private var address = "$base/one/main"
    private fun settings() = EngineSettings(listOf("192.0.2.10", "192.0.2.11"), 1f, false, address, cardScripts = true)

    /** Says the state of the card's entity, and that a card called `browser` needs one. */
    private inner class Runner : CardScriptRunner {
        var closed = 0
        var units = 0
        var told = 0
        override fun space(name: String, source: ByteArray) = Unit
        override fun changed(ids: Collection<String>) { told++ }
        override fun close() { closed++ }
        override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
            units++
            val browser = "browser" in args().decodeToString()
            answered(CardScriptAnswer(if (browser) null else """[{"v":"theirs"}]""", listOf("light.a")))
            return object : CardScriptUnit { override fun pause(paused: Boolean) = Unit; override fun end() { units-- } }
        }
    }
    private val runners = ArrayList<Runner>()

    @Before fun setUp() {
        ScriptCards.provider = { _, _ -> Runner().also { runners += it } }
        ScriptCards.start(settings())
        fun dash(vararg names: String) = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "main").put("cards",
            JSONArray(names.map { JSONObject("""{"type":"custom:button-card","entity":"light.a"}""").put("name", "[[[ $it ]]]") }))))
        server.resources = JSONArray("""[{"id": "1", "type": "module", "url": "/hacsfiles/button-card/button-card.js"}]""")
        server.dashboards = JSONArray(listOf("one", "two").map { JSONObject().put("url_path", it).put("title", it).put("require_admin", false) })
        server.dashboardConfigs = mapOf("one" to dash("fine", "browser"), "two" to dash("other"))
        server.initialEntities.put("light.a", JSONObject("""{"s":"on","a":{}}"""))
        engine = VitroEngine(
            fallback = RecordingEngine(), settings = { settings() }, enabled = { true },
            tokenProvider = { _, done -> done(token) }, socketFactory = server::connect,
        ).apply { warmStart = false }
        open()
    }

    private fun open() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(FrameLayout(activity).apply { addView(page.view) })
    }

    @After fun tearDown() {
        page.close()
        engine.islandServer.stop()
        server.shutdown()
        ScriptCards.reset()
    }

    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun shows(words: String) = all(vv).filterIsInstance<android.widget.TextView>().any { it.text.toString() == words }
    private fun go(path: String) {
        page.load("$base/$path/main")
        awaitCondition("$path with its scripts' words", tick = { later(20) }) { vv.dashboard != null && shows("theirs") }
    }
    private fun theHost(): CardScriptHost = vv.session!!.cardScripts(vv.context)!!
    private fun theStore() = page.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(page) as EntityStore

    @Test fun nothingOfTheirsStaysAfterASignOut() {
        go("one")
        val host = theHost()
        awaitCondition("the card that needs a browser", tick = { later(20) }) { ScriptCards.givenUp > 0 }
        assertEquals(1, host.looks.size)
        val store = theStore()
        page.onSignedOut()
        assertEquals("their scripts end at once", listOf(1), runners.map { it.closed })
        assertEquals("no look of a card, which has a state in it", 0, host.looks.size)
        assertEquals("and no card's config", 0, ScriptCards.givenUp)
        later(1_000)
        assertEquals("what was on its way doesn't bring one back", 0, host.looks.size)
        val told = runners[0].told
        store.putLocal(EntityState("light.a", "off", emptyMap()))
        assertEquals("nobody follows the states", told, runners[0].told)
        // Signed in again, as the same user even: on the same session.
        go("one")
        assertEquals("a runner of its own", listOf(1, 0), runners.map { it.closed })
    }

    @Test fun aNewSignInEndsTheLastOnesScriptsAndOnlyThose() {
        go("one")
        token = HaToken.Ok(FakeHaServer.TOKEN, signIn = 1)
        page.load("$base/one/main")
        awaitCondition("the new one's", tick = { later(20) }) { runners.size == 2 && shows("theirs") }
        assertEquals(listOf(1, 0), runners.map { it.closed })
    }

    @Test fun anotherHomeEndsTheLastOnesScripts() {
        go("one")
        val before = theHost()
        awaitCondition("the card that needs a browser", tick = { later(20) }) { ScriptCards.givenUp > 0 }
        address = "http://192.0.2.11:8123/one/main"
        page.load(address)
        assertEquals(listOf(1), runners.map { it.closed })
        assertEquals(0 to 0, before.looks.size to ScriptCards.givenUp)
    }

    @Test fun anotherDashboardOfTheSameHomeGoesOnWithTheSameOne() {
        go("one"); go("two"); go("one")
        assertEquals(listOf(0), runners.map { it.closed })
    }

    @Test fun aPageThatsClosedEndsItsScriptsAndNobodyElses() {
        go("one")
        val first = page
        open()
        go("two")
        first.close()
        assertEquals(listOf(1, 0), runners.map { it.closed })
        assertEquals(1, runners[1].units)
    }

    /** It has the page's session, and lets go of that when it ends. */
    @Test fun aBlockOverThePhotosThatEndsLeavesThePagesScriptsAlone() {
        go("two")
        var block: View? = null
        val open = page.openBlock(ViewBlock("one", "main", 360, true)) { v, _ -> block = v }!!
        awaitCondition("the block", tick = { later(50) }) { block != null || runners[0].units > 1 }
        open.close()
        later(1_000)
        assertEquals(listOf(0), runners.map { it.closed })
        assertEquals("its card goes on", 1, runners[0].units)
    }
}
