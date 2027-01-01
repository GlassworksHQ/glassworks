/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.shelf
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

/** What a dashboard on the shelf ([dev.glassworks.engine.vitro.ui.DashboardShelf]) still does, and mustn't do to the one on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardShelfAwayTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var engine: VitroEngine
    private lateinit var page: Page
    private lateinit var vv: VitroView
    private var ready = 0

    @Before fun setUp() {
        server.templateResult = "ha-card { }"
        server.dashboardConfigs = mapOf(
            "dash-a" to dash("""{"type":"tile","entity":"light.a"}"""),
            "dash-b" to dash("""{"type":"tile","entity":"light.b"}"""),
            "dash-slide" to dash("""{"type":"custom:bubble-card","card_type":"button","button_type":"slider","entity":"light.a","tap_to_slide":true}"""),
            "dash-sub" to dash("""{"type":"custom:bubble-card","card_type":"button","button_type":"switch","entity":"light.a",
                "sub_button":{"main":[{"sub_button_type":"slider","entity":"light.a","always_visible":false,"show_background":true}]}}"""),
            "dash-filter" to dash(""), // each test's own
            "dash-auto" to dash("""{"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards","filter":{"include":[
                {"domain":"light","state":"on","options":{"type":"tile"}},
                {"domain":"switch","state":"on","options":{"type":"custom:acme-card"}}]}}"""),
            "dash-size" to dash("""{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { --ha-font-size-m: {{ states('sensor.size') }}; }"}}"""),
        )
        server.dashboards = JSONArray(server.dashboardConfigs.keys.map { JSONObject().put("url_path", it).put("title", it) })
        server.initialEntities = JSONObject().put("light.a", entity("on", """{"brightness":128,"supported_color_modes":["brightness"]}"""))
            .put("light.b", entity("off")).put("switch.web", entity("off"))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        engine = VitroEngine(
            fallback, { EngineSettings(listOf("192.0.2.10"), 1f, false, "$base/dash-a/main") }, { true },
            { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, server::connect,
        ).apply { warmStart = false }
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        idle()
        vv = (page.view as ViewGroup).getChildAt(0) as VitroView
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching { client()?.close() }
        runCatching { page.close() }
        server.shutdown()
    }

    private fun dash(cards: String) = JSONObject("""{"views":[{"title":"Main","path":"main","cards":[$cards]}]}""")
    private fun entity(state: String, attributes: String = "{}") = JSONObject("""{"s":"$state","a":$attributes,"lc":1700000000.0,"lu":1700000000.0}""")
    private fun client() = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient
    private fun idle(ms: Long = 0L) = shadowOf(Looper.getMainLooper()).run { if (ms > 0) idleFor(Duration.ofMillis(ms)); idle() }
    private fun await(what: String, cond: () -> Boolean) = awaitCondition(what, tick = { idle(20) }, cond = cond)
    private fun go(path: String) {
        page.load("$base/$path/main")
        val n = ++ready
        await("$path is ready") { host.messages("ready").size >= n && vv.currentViewBuilt }
        idle(50)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun webPages() = fallback.opens.indices.filter { fallback.opens[it].background == Color.TRANSPARENT }.map { fallback.pages[it] }
    private fun states(id: String, state: String) = vv.store.putLocal(EntityState(id, state, emptyMap()))

    /** An automation opens another dashboard while somebody slides: what the finger does from then on changes nothing. */
    @Test fun aFingerStillOnASliderOfTheShelvedDashboardSendsNothing() {
        go("dash-slide")
        val slider = all(vv.viewCache[0]!!).filterIsInstance<BubbleSliderFrame>().first()
        val at = IntArray(2).also(slider::getLocationInWindow)
        val origin = IntArray(2).also(vv::getLocationInWindow)
        val y = (at[1] - origin[1] + slider.height / 2).toFloat()
        val x = at[0] - origin[0]
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, share: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + slider.width * share, y, 0)
            .also { it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; vv.dispatchTouchEvent(it); it.recycle() }
        touch(MotionEvent.ACTION_DOWN, 0.5f)
        touch(MotionEvent.ACTION_MOVE, 0.6f)
        assertTrue("the finger slides", slider.dragging)
        go("dash-b")
        assertNotNull("on the shelf", vv.shelf.held)
        assertFalse("the slide is over", slider.dragging)
        touch(MotionEvent.ACTION_MOVE, 0.9f)
        touch(MotionEvent.ACTION_UP, 0.9f)
        idle(500)
        repeat(5) { idle(); Thread.sleep(10) }
        assertEquals("nothing is sent", 0, server.commands("call_service").size)
    }

    /** As a dashboard built anew has it, and nothing of the card stays hidden under it. */
    @Test fun aBubbleSliderLeftOpenIsClosedOnTheShelvedDashboard() {
        go("dash-sub")
        val tree = vv.viewCache[0]!!
        val card = all(tree).filterIsInstance<BubbleCardView>().first()
        val layer = card.subLayer!!
        layer.atEnd.first().performClick()
        idle(50)
        assertNotNull("open", layer.openSlider)
        go("dash-b")
        assertSame("on the shelf", tree, vv.shelf.held?.tree)
        assertNull(layer.openSlider)
        go("dash-sub")
        assertSame("from the shelf", tree, vv.viewCache[0])
        assertNull(layer.openSlider)
        assertTrue(layer.atEnd.all { it.alpha == 1f })
    }

    /** A column with a layer of its own has taken its cards' off. One that can't have it any more gives them back. */
    @Test fun aColumnThatComesBackWithoutItsLayerLeavesItToItsCards() {
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        val budget = LayerPool.CardLayerBudget(16L shl 20)
        val card = View(vv.context)
        val column = FrameLayout(vv.context).apply { addView(card, 200, 200) }
        vv.addView(column, 200, 400)
        budget.roots += column
        vv.layerPool.buildingLayers = budget
        vv.layerPool.cacheStaticColumn(vv, column)
        vv.layerPool.buildingLayers = null
        vv.layerPool.watch(card, budget) { v, w, h -> if (!vv.layerPool.hasLayeredAncestor(v) && budget.claim(v, w, h)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE }
        column.layout(0, 0, 200, 400)
        card.layout(0, 0, 200, 200)
        vv.layerPool.again(column)
        assertEquals("the column", View.LAYER_TYPE_HARDWARE, column.layerType)
        budget.park()
        column.addView(TextureView(vv.context)) // a camera started in it
        vv.layerPool.backAgain(budget.unpark())
        assertEquals(View.LAYER_TYPE_NONE, column.layerType)
        assertEquals("its card", View.LAYER_TYPE_HARDWARE, card.layerType)
    }

    @Test fun aCardMadeOnTheShelfWaitsAsTheOthersThereDo() {
        go("dash-auto")
        val tree = vv.viewCache[0]!!
        go("dash-b")
        assertSame(tree, vv.shelf.held?.tree)
        states("light.c", "on")
        await("the new light's card") { all(tree).filterIsInstance<TileCardView>().size == 2 }
        assertTrue("every card there waits", all(tree).filterIsInstance<TileCardView>().all { it.paused })
        go("dash-auto")
        assertSame("from the shelf", tree, vv.viewCache[0])
        assertTrue("and goes on once it's back", all(tree).filterIsInstance<TileCardView>().none { it.paused })
    }

    /** What came on the shelf makes its card as the dashboard is back: that one is for the screen, and goes on with it. */
    @Test fun aCardMadeAsItsDashboardIsBackGoesOn() = filtered("""{"type":"glance"}""") { tree ->
        assertFalse("it doesn't wait", all(tree).filterIsInstance<CardSurface>().single().paused)
    }

    /** None on the shelf, where nobody sees it. As the dashboard is back, a card made for it gets one. */
    @Test fun aBrowserPageOpensAgainAsTheDashboardIsBack() {
        val gate = CardGate(outer = null, shown = true)
        var gone = 0
        gate.onOutdated = { gone++ }
        val base = testContext(vv.context, session = testSession(vv.store, openIslandPage = { null }))
        val ctx = VitroCardContext(base.session, base.scope.withGate(gate))
        assertNotNull("on screen", ctx.openIslandPage)
        gate.setShelved(true)
        assertNull("on the shelf", ctx.openIslandPage)
        assertEquals("its dashboard goes instead", 1, gone)
        gate.beginReturn()
        assertTrue("its cards still hear where they were", gate.isShelved)
        assertNotNull("on its way back", ctx.openIslandPage)
        gate.setShelved(false)
        gate.setShelved(true)
        assertNull("on the shelf again", ctx.openIslandPage)
        assertEquals(2, gone)
    }

    /** An entity-filter around [inner], empty as it's left. Its entity matches on the shelf, and the dashboard is back: [check]. */
    private fun filtered(inner: String, check: (View) -> Unit) {
        server.initialEntities.put("sensor.p", entity("0"))
        server.dashboardConfigs = server.dashboardConfigs + ("dash-filter" to
            dash("""{"type":"entity-filter","entities":["sensor.p"],"state_filter":["1","2"],"show_empty":false,"card":$inner}"""))
        go("dash-filter")
        val tree = vv.viewCache[0]!!
        go("dash-b")
        assertSame("on the shelf", tree, vv.shelf.held?.tree)
        server.initialEntities.put("sensor.p", entity("1"))
        states("sensor.p", "1")
        idle(200)
        go("dash-filter")
        assertSame("from the shelf", tree, vv.viewCache[0])
        check(tree)
    }

    /** Another tab names them, so they take none of the places for what cards ask for beside the config: after the shelf too. */
    @Test fun whatTheConfigNamesTakesNoPlaceOfWhatCardsAskFor() {
        val here = askForWhatAnotherTabNames()
        val tree = vv.viewCache[0]
        go("dash-b")
        go("dash-a")
        assertSame("from the shelf", tree, vv.viewCache[0])
        vv.session!!.watchViewEntities(here, listOf("sensor.one_more"))
        idle(500)
        await("one more is followed") { client()!!.coversEntity("sensor.one_more") }
    }

    /** The same while it's on the shelf: an answer can come just after it's left. */
    @Test fun whatTheConfigNamesTakesNoPlaceOnTheShelfEither() {
        val here = askForWhatAnotherTabNames()
        val tree = vv.viewCache[0]
        go("dash-b")
        val held = vv.shelf.held!!
        assertEquals("all asked for", MAX_RUNTIME_ENTITIES, held.runtimeEntities.size)
        vv.session!!.watchViewEntities(here, listOf("sensor.one_more"))
        idle(500)
        await("one more is followed on the shelf") { client()!!.coversEntity("sensor.one_more") }
        for (i in 2..MAX_RUNTIME_ENTITIES) vv.session!!.watchViewEntities(here, listOf("sensor.more_$i"))
        vv.session!!.watchViewEntities(here, listOf("sensor.too_many"))
        idle(500)
        assertTrue("the last place", "sensor.more_$MAX_RUNTIME_ENTITIES" in held.runtimeEntities)
        assertFalse("none is left", "sensor.too_many" in held.runtimeEntities)
        go("dash-a")
        assertSame("from the shelf", tree, vv.viewCache[0])
        idle(500)
        assertTrue("still followed", client()!!.coversEntity("sensor.one_more"))
    }

    /** The view on screen asks for [MAX_RUNTIME_ENTITIES] zones, which another tab of its dashboard names. */
    private fun askForWhatAnotherTabNames(): ViewBuildTag {
        val zones = (1..MAX_RUNTIME_ENTITIES).map { "zone.z$it" }
        server.dashboardConfigs = server.dashboardConfigs + ("dash-a" to JSONObject().put("views", JSONArray()
            .put(JSONObject("""{"title":"Main","path":"main","cards":[{"type":"tile","entity":"light.a"}]}"""))
            .put(JSONObject().put("title", "Zones").put("path", "zones").put("cards", JSONArray().put(JSONObject().put("type", "entities").put("entities", JSONArray(zones)))))))
        go("dash-a")
        val here = ViewBuildTag(emptyList(), 0, vv.walkGen(), 0)
        zones.forEach { vv.session!!.watchViewEntities(here, listOf(it)) }
        idle(500)
        return here
    }

    /** Nobody would see that it uses a microphone or a camera, and nothing counts its memory. */
    @Test fun noBrowserPageOpensOnTheShelf() {
        go("dash-auto")
        go("dash-b")
        assertNotNull("on the shelf", vv.shelf.held)
        states("switch.web", "on")
        idle(1_000)
        assertEquals("no page nobody sees", 0, webPages().size)
        assertNull("built anew for the next visit", vv.shelf.held)
        server.initialEntities.put("switch.web", entity("on")) // what Home Assistant says as the dashboard is followed anew
        go("dash-auto")
        assertEquals("there it has its page", 1, webPages().count { !it.closed })
    }

    @Test fun aTemplatesNewTextSizeOnTheShelfLeavesTheScreenAlone() {
        go("dash-size")
        val shelved = vv.viewCache[0]
        go("dash-b")
        assertNotNull("on the shelf", vv.shelf.held)
        val shown = vv.viewCache[0]
        server.pushEvent(server.commands("render_template").last().getInt("id"), JSONObject().put("result", "ha-card { --ha-font-size-m: 22px; }"))
        // The answer comes on the socket's thread, and the view would be built a moment after it.
        repeat(20) { idle(200); Thread.sleep(10) }
        assertSame("the dashboard on screen stays as it is", shown, vv.viewCache[0])
        go("dash-size")
        assertNotSame("built with the new size", shelved, vv.viewCache[0])
    }

    /** It moved as its dashboard was left, so it had no layer then. */
    @Test fun aCardThatMovedAsItWasLeftHasItsLayerAgain() {
        go("dash-a")
        val card = all(vv.viewCache[0]!!).filterIsInstance<TileCardView>().first()
        assertEquals("it has one", View.LAYER_TYPE_HARDWARE, card.layerType)
        val mover = View(card.context)
        assertTrue(vv.layerPool.moves(card, mover, true))
        go("dash-b")
        assertEquals("none on the shelf", View.LAYER_TYPE_NONE, card.layerType)
        vv.layerPool.moves(card, mover, false)
        go("dash-a")
        assertSame("from the shelf", card, all(vv.viewCache[0]!!).filterIsInstance<TileCardView>().first())
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
    }

    /** The check every 30 s found the panel signed out while Home Assistant's sign-in page was in front. */
    @Test fun aClientThatGoesTakesTheShelfWithIt() {
        go("dash-a")
        go("dash-b")
        assertNotNull("on the shelf", vv.shelf.held)
        page.javaClass.getDeclaredMethod("retireClient").apply { isAccessible = true }.invoke(page)
        assertNull("its subscriptions were that client's", vv.shelf.held)
    }
}
