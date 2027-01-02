/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.tileLinePx
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.TileLineSpec
import dev.glassworks.engine.vitro.ui.TileRowMetrics
import dev.glassworks.engine.vitro.ui.TileVerticalInput
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dropBuiltViews
import dev.glassworks.engine.vitro.ui.tileVerticalGeometry
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A Bubble Card pop-up over a view Vitro draws (#3362): closed it draws nothing, and the address's hash opens it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-mdpi")
class PopUpHostTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        for (id in listOf("light.kitchen", "light.desk")) putLocal(EntityState(id, "on", mapOf("friendly_name" to id)))
    }
    private val moves = ArrayList<String>()
    private var url = "https://ha.example/lovelace/a"
    private var version = "2026.12.0"
    private val vv = VitroView(activity, store, Color.BLACK).also { v ->
        v.holdFirstBuildForStatesMs = 0
        v.useTestSession(haBase = FakeHaServer.BASE, accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) })
        v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
        // What the engine does (bindFrontend): the view is shown at the page's address.
        v.onViewLink = { view -> v.popUps.ask(view, url); false }
        v.popUps.onAddress = { url = it; moves += it }
        activity.setContentView(v)
    }

    private fun tile(name: String) = """{"type": "tile", "entity": "light.kitchen", "name": "$name"}"""
    private fun new(vararg cards: String, options: String = "") =
        """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen", $options "cards": [${cards.joinToString()}]}"""
    private fun old(vararg cards: String, options: String = "") =
        """{"type": "vertical-stack", "cards": [{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", $options "name": "Kitchen"}, ${cards.joinToString()}]}"""

    private fun dashboard(popUp: String, type: String = "masonry"): String {
        val cards = """${tile("On the dashboard")}, $popUp"""
        val body = if (type == "sections") """"type": "sections", "sections": [{"type": "grid", "cards": [$cards]}]""" else """"cards": [$cards]"""
        return """{"views": [{"path": "a", $body}, {"path": "b", "cards": [${tile("Another view")}]}]}"""
    }

    private fun show(config: String, at: String = "a") {
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(config)), at)
        settle()
    }

    private fun settle(ms: Long = 400) {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms / 4))
            vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
            vv.layout(0, 0, 960, 600)
        }
    }

    private fun texts(v: View = vv): List<String> = when {
        v.visibility != View.VISIBLE -> emptyList()
        v is TextView -> listOf(v.text.toString())
        v is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun follow(hash: String) {
        url = url.substringBefore('#') + hash
        vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
        settle()
    }

    private fun sheet(): BubblePopUpSheet = vv.popUps.sheet!!
    private fun sheetHash(): String = org.robolectric.util.ReflectionHelpers.getField<dev.glassworks.engine.vitro.model.BubblePopUp>(sheet(), "popUp").hash

    private fun tap(x: Float, y: Float) {
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, a, x, y, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
        settle()
    }

    @Test fun aClosedPopUpDrawsNothingAndLeavesItsViewNative() {
        for (type in listOf("masonry", "sections")) for (popUp in listOf(new(tile("Inside")), old(tile("Inside")))) {
            show(dashboard(popUp, type))
            assertEquals("$type: $popUp", listOf("On the dashboard"), texts().filter { it in setOf("On the dashboard", "Inside", "Kitchen") })
            assertNull(vv.dashboard!!.views.first().webFallback)
            assertNull(vv.popUps.sheet)
        }
    }

    @Test fun popUpTilesInheritTheSectionOfTheirHost() {
        for (type in listOf("masonry", "sections")) for (popUp in listOf(new(tile("Inside")), old(tile("Inside")))) {
            show(dashboard(popUp, type))
            follow("#kitchen")
            val inside = ParityViews.all(sheet()).filterIsInstance<TileCardView>().single()
            assertEquals("$type: $popUp", type == "sections", inside.cardContext.scope.inGridSection)
            follow("#kitchen")
        }
    }

    @Test fun itsLinkOpensItAndItsOwnCardsShow() {
        for (popUp in listOf(new(tile("Inside")), old(tile("Inside")))) {
            show(dashboard(popUp))
            follow("#kitchen")
            assertTrue(popUp, "Inside" in texts(sheet()) && "Kitchen" in texts(sheet()))
            follow("#kitchen")
            assertNull("the same link again closes it", vv.popUps.sheet)
            assertEquals("https://ha.example/lovelace/a", moves.last())
        }
    }

    @Test fun theAddressOpensItWithTheView() {
        url += "#kitchen"
        show(dashboard(new(tile("Inside"))))
        assertTrue("Inside" in texts(sheet()))
        assertEquals("#kitchen", vv.popUps.hashOn(0))
    }

    @Test fun backATapOutsideAndTheCloseButtonCloseIt() {
        show(dashboard(new(tile("Inside"))))
        val ways = listOf<Pair<String, () -> Unit>>(
            "Back" to { assertTrue(vv.goBack()) },
            "outside" to { tap(10f, 10f) },
            "the button" to { val s = sheet().shell; tap(s.right - 40f, s.top + 40f) },
        )
        for ((what, close) in ways) {
            moves.clear()
            follow("#kitchen")
            tap(480f, 590f)
            assertTrue("$what: a tap in it leaves it open", vv.popUps.showing)
            close()
            assertFalse("$what: nothing left for Back to close, though it still slides away", vv.popUps.showing)
            settle()
            assertNull(what, vv.popUps.sheet)
            assertEquals(what, listOf("https://ha.example/lovelace/a"), moves)
        }
        assertFalse("nothing left to go back to", vv.goBack())
        follow("#kitchen")
        show(dashboard(new(tile("Inside"), options = """"close_by_clicking_outside": false,""")))
        tap(10f, 10f)
        assertTrue(vv.popUps.sheet != null)
    }

    /** A finger from [from] to [to] in [ms], let go [held] ms after its last move. */
    private fun swipe(from: Float, to: Float, ms: Long, held: Long = 0, x: Float = sheet().shell.let { (it.left + it.right) / 2f }) {
        fun send(action: Int, y: Float, at: Long) = MotionEvent.obtain(1_000, 1_000 + at, action, x, y, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, from, 0)
        for (i in 1..10) send(MotionEvent.ACTION_MOVE, from + (to - from) * i / 10, ms * i / 10)
        send(MotionEvent.ACTION_UP, to, ms + held)
        settle()
    }

    @Test fun aVerticalTouchOnAnInlineSliderNeverStartsTheSheetsSwipe() {
        val opts = """"entity":"light.kitchen","sub_button":[{"entity":"light.desk","sub_button_type":"slider","always_visible":true}],"slide_to_close":"header","""
        show(dashboard(new(tile("Inside"), options = opts)))
        follow("#kitchen")
        val slider = ParityViews.all(sheet()).filterIsInstance<dev.glassworks.engine.vitro.cards.BubbleSliderFrame>().single()
        val bounds = android.graphics.Rect()
        slider.getDrawingRect(bounds)
        vv.offsetDescendantRectToMyCoords(slider, bounds)
        swipe(bounds.exactCenterY(), bounds.exactCenterY() + 230f, ms = 200, x = bounds.exactCenterX())
        assertTrue("the slider kept the gesture", vv.popUps.sheet != null)
        assertEquals(0f, sheet().shell.translationY)
    }

    @Test fun aSwipeDownClosesItWhereBubbleLetsIt() {
        fun open(options: String = "", vararg cards: String = arrayOf(tile("Inside"))): View {
            show(dashboard(new(*cards, options = options)))
            if (vv.popUps.sheet == null) follow("#kitchen")
            return sheet().shell
        }
        var s = open()
        swipe(s.top + 30f, s.top + 90f, ms = 400, held = 200)
        assertTrue("a short slow drag puts it back", vv.popUps.sheet != null)
        assertEquals(0f, s.translationY)
        moves.clear()
        swipe(s.top + 30f, s.top + 230f, ms = 200)
        assertNull("a quick one closes it", vv.popUps.sheet)
        assertEquals("and takes the hash off", listOf("https://ha.example/lovelace/a"), moves)

        s = open(""""slide_to_close": false,""")
        swipe(s.top + 30f, s.top + 230f, ms = 200)
        assertTrue("slide_to_close: false", vv.popUps.sheet != null)

        s = open(""""slide_to_close": "header",""")
        swipe(s.top + 150f, s.top + 350f, ms = 200)
        assertTrue("header: not from its cards", vv.popUps.sheet != null)
        swipe(s.top + 30f, s.top + 230f, ms = 200)
        assertNull("header: from its header", vv.popUps.sheet)

        // Its cards scrolled down, the finger scrolls them back instead.
        s = open("", List(40) { tile("Lamp $it") }.joinToString())
        swipe(550f, 250f, ms = 400, held = 200)
        swipe(300f, 500f, ms = 200)
        assertTrue("scrolled away from its top", vv.popUps.sheet != null)
    }

    /** `handleTouchMove`: only a touch that starts downward is the sheet's, whatever it does after. */
    @Test fun aTouchThatStartsSidewaysOrUpNeverMovesIt() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        val s = sheet().shell
        val x = s.left + 60f; val y = s.top + 60f
        fun draw(vararg to: Triple<Float, Float, Long>): Float {
            fun send(action: Int, dx: Float, dy: Float, at: Long) = MotionEvent.obtain(1_000, 1_000 + at, action, x + dx, y + dy, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, 0f, 0f, 0)
            for ((dx, dy, at) in to) send(MotionEvent.ACTION_MOVE, dx, dy, at)
            val moved = s.translationY
            val (dx, dy, at) = to.last()
            send(MotionEvent.ACTION_UP, dx, dy, at + 5)
            settle()
            return moved
        }
        assertEquals("sideways, and down a little on the way", 0f, draw(Triple(60f, 5f, 30), Triple(150f, 15f, 60), Triple(260f, 52f, 95)))
        assertEquals("sideways, then well down", 0f, draw(Triple(40f, 10f, 30), Triple(60f, 120f, 60), Triple(60f, 250f, 95)))
        assertEquals("up, then down", 0f, draw(Triple(0f, -20f, 30), Triple(0f, 90f, 60), Triple(0f, 200f, 95)))
        assertTrue("still open", vv.popUps.sheet != null)
        // A finger that trembles as it lands hasn't started anywhere yet.
        assertTrue("down, and a little sideways", draw(Triple(2f, 0f, 10), Triple(12f, 40f, 30), Triple(30f, 200f, 95)) > 0f)
        assertNull(vv.popUps.sheet)
    }

    /** Bubble listens for a click, which a finger that drags doesn't make (measured on Home Assistant's page: 3 px still is one). */
    @Test fun aDragOutsideItLeavesItOpen() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        val x = sheet().shell.left - 40f
        fun drag(vararg to: Pair<Float, Float>) {
            fun send(action: Int, dx: Float, dy: Float, at: Long) = MotionEvent.obtain(1_000, 1_000 + at, action, x + dx, 200f + dy, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, 0f, 0f, 0)
            to.forEachIndexed { i, (dx, dy) -> send(MotionEvent.ACTION_MOVE, dx, dy, 20L * (i + 1)) }
            send(MotionEvent.ACTION_UP, to.last().first, to.last().second, 20L * (to.size + 1))
            settle()
        }
        drag(0f to 60f, 0f to 140f, 0f to 220f)
        assertTrue("down", vv.popUps.sheet != null)
        drag(-15f to 0f, -30f to 4f)
        assertTrue("sideways", vv.popUps.sheet != null)
        drag(0f to 60f, 0f to 0f)
        assertTrue("and back", vv.popUps.sheet != null)
        drag(3f to 2f)
        assertNull("a tap", vv.popUps.sheet)
    }

    /** `.large .bubble-header-action-button`: one row of the grid each way, whatever the header beside it is. */
    @Test fun itsCloseButtonIsARowTall() {
        fun close(popUp: String, type: String): Pair<Int, Int> {
            show(dashboard(popUp, type)); if (vv.popUps.sheet == null) follow("#kitchen")
            return sheet().closeButton.let { it.width to it.height }.also { follow("#kitchen") }
        }
        assertEquals(56 to 56, close(new(tile("Inside"), options = """"rows": 2,"""), "sections"))
        assertEquals(56 to 56, close(new(tile("Inside")), "sections"))
        val bare = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "cards": [${tile("Inside")}]}"""
        assertEquals("without a header of its own", 56 to 56, close(bare, "sections"))
        assertEquals(50 to 50, close(bare, "masonry"))
        assertEquals(50 to 50, close(new(tile("Inside"), options = """"card_layout": "normal","""), "sections"))
    }

    /** `--bubble-pop-up-content-inline-start`: over the dashboard beside a sidebar that stays, which isn't dimmed. */
    @Test fun besideASidebarItStandsOverTheDashboard() {
        vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
        show(dashboard(new(tile("Inside"))))
        assertEquals("the setup: a docked sidebar", 256, vv.sidebar.inset)
        follow("#kitchen")
        val r = android.graphics.Rect(0, 0, sheet().shell.width, sheet().shell.height).also { vv.offsetDescendantRectToMyCoords(sheet().shell, it) }
        assertEquals("in the middle of the other 704 px", 256 + 82, r.left)
        assertEquals(540, r.width())
        assertEquals("the sidebar is left alone", 256, android.graphics.Rect(0, 0, 1, 1).also { vv.offsetDescendantRectToMyCoords(sheet(), it) }.left)
    }

    @Test fun anotherViewClosesItAndComingBackDoesNotOpenIt() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        url = "https://ha.example/lovelace/b"
        vv.navigateToView("b")
        assertNull("at once", vv.popUps.sheet)
        settle()
        url = "https://ha.example/lovelace/a"
        vv.navigateToView("a")
        settle()
        assertNull(vv.popUps.sheet)
        assertEquals("the page moved, so nothing takes a hash off it", emptyList<String>(), moves)
    }

    @Test fun anEditedDashboardOrANewThemeKeepsItOpen() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        val first = sheet()
        show(dashboard(new(tile("Edited"))))
        assertNotSame(first, sheet())
        assertTrue("Edited" in texts(sheet()) && "Inside" !in texts())
        val second = sheet()
        vv.navigateToView("a")
        settle()
        assertSame("the same view shown again", second, sheet())
        show(dashboard(tile("No pop-up any more")))
        assertNull(vv.popUps.sheet)
    }

    /** A theme can make web cards of what's in it (#3545): more than the page has room for, or with no script to draw them. */
    @Test fun aThemeThatTakesItsCardsAwayClosesIt() {
        val glow = """{"type": "custom:bubble-card", "card_type": "separator", "name": "Den", "styles": ".bubble-line { background: var(--my-glow) }"}"""
        fun theme(glow: String) = vv.setThemes(ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(mapOf("my-glow" to glow)))))
        val script = vv.resourcesList
        for (scripted in listOf(true, false)) {
            url = url.substringBefore('#')
            vv.resourcesList = if (scripted) script else emptyList()
            theme("#123456")
            show(dashboard(new(List(if (scripted) dev.glassworks.engine.vitro.compat.IslandBudget.LARGE + 1 else 1) { glow }.joinToString())))
            follow("#kitchen")
            assertTrue("Den" in texts(sheet()))
            theme("linear-gradient(red, blue)")
            settle()
            assertNull("scripted $scripted", vv.popUps.sheet)
            assertTrue("the dashboard is there", "On the dashboard" in texts())
        }
    }

    /** A made-up 2027.1 may have a card our lists don't know: the pop-up that holds it opens in HA's page, its view stays Vitro's. */
    @Test fun aTypeWeDoNotKnowInAPopUpIsAnErrorCardUntilANewerRelease() {
        show(dashboard(new(tile("Inside"), """{"type": "heat-pump"}""")))
        val view = vv.dashboard!!.views.first()
        assertTrue(vv.popUps.draws(view, "$url#kitchen"))
        version = "2027.1.0"
        assertFalse(vv.popUps.draws(view, "$url#kitchen"))
        assertNull(view.webFallback)
    }

    @Test fun aLinkOnACachedViewChecksTheReleaseAgainWhenTapped() {
        vv.resourcesList = LovelaceResourceList(emptyList(), bubbleModules = false)
        show(dashboard(new(tile("Inside"), """{"type": "heat-pump"}""")))
        val view = vv.dashboard!!.views.first()
        assertTrue("#kitchen" in vv.popUps.linkHashes(view))
        version = "2027.1.0"
        follow("#kitchen")
        assertNull("the newer card needs the frontend", vv.popUps.sheet)
        assertEquals("", vv.popUps.hashOn(0))
    }

    /** One Vitro can't draw whole goes to HA's frontend for its visit; the view stays Vitro's. */
    @Test fun whatVitroCannotDrawOpensInTheFrontend() {
        val island = """{"type": "custom:some-card"}"""
        val cases = mapOf(
            new(tile("Inside")) to true, old(tile("Inside")) to true, new(island) to true,
            new(tile("Inside"), options = """"popup_mode":"default","popup_style":"bubble","shadow_opacity":"0","close_on_click":false,
                "auto_close":0,"background_update":false,"show_previous_button":false,"with_bottom_offset":false,""") to true,
            new(tile("Inside"), options = """"auto_close":100,"open_action":{"action":"toggle"},"close_action":{"action":"perform-action","perform_action":"script.done"},""") to true,
            new(tile("Inside"), options = """"auto_close":"60000","is_sidebar_hidden":true,"back_open":false,"width_mobile":"100%","slide_to_close_distance":400,""") to true,
            new(tile("Inside"), options = """"auto_close":"0",""") to true,
            new(tile("Inside"), options = """"auto_close":"",""") to true,
            new(tile("Inside"), options = """"auto_close":false,""") to true,
            new(tile("Inside"), options = """"shadow_opacity":1,""") to false,
            new(tile("Inside"), options = """"close_on_click":true,""") to false,
            new(tile("Inside"), options = """"close_on_click":"false",""") to false,
            new(tile("Inside"), options = """"auto_close":-1,""") to false,
            new(tile("Inside"), options = """"auto_close":true,""") to false,
            new(tile("Inside"), options = """"auto_close":"soon",""") to false,
            new(tile("Inside"), options = """"open_action":{"action":"fire-dom-event","browser_mod":{}},""") to false,
            new(tile("Inside"), options = """"popup_style":"classic",""") to false,
            new(tile("Inside"), options = """"popup_mode": "centered",""") to false,
            // renderHeaderButton (cards/pop-up/create.js:198) clears sub_button.bottom after setConfig (src/index.js:68-82, 505) validates it.
            new(tile("Inside"), options = """"sub_button": {"main": [{"icon": "mdi:fan"}], "bottom": []},""") to true,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"icon": "mdi:fan", "name": "Fan"}]},""") to true,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"group": [{"icon": "mdi:fan", "name": "Fan"}]}]},""") to true,
            new(tile("Inside"), options = """"sub_button": {"main_layout": "rows", "main": [{"icon": "mdi:fan"}], "bottom": [{"icon": "mdi:lamp"}]}, "rows": 2,""") to true,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": "not-a-list"},""") to false,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": {"icon": "mdi:fan"}},""") to false,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"name": {"states('light.a')": null}}]},""") to false,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"icon": {"mdi:fan": null}}]},""") to false,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"group": [{"name": {"bad": 1}}]}]},""") to false,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"group": [{"icon": {"bad": 1}}]}]},""") to false,
            new(tile("Inside"), options = """"button_type": "slider", "entity": "light.desk",""") to true,
            new(tile("Inside"), options = """"button_type": "slider", "entity": "light.desk", "slider_fill_orientation": "diagonal",""") to false,
            new("""{"type": "map", "entities": []}""") to false,
            new(List(20) { island }.joinToString()) to false,
        )
        for ((popUp, drawn) in cases) {
            show(dashboard(popUp))
            val view = vv.dashboard!!.views.first()
            assertNull(popUp, view.webFallback)
            assertEquals(popUp, drawn, vv.popUps.draws(view, "$url#kitchen"))
            assertFalse("another hash", vv.popUps.draws(view, "$url#bath"))
        }
        show(dashboard(new(tile("Inside"), options = """"trigger": [{"condition": "state", "entity": "light.desk", "state": "on"}],""")))
        assertEquals("a Bubble Card pop-up that opens itself (`trigger`)", vv.dashboard!!.views.first().webFallback?.reason)
        show(dashboard(new(tile("Inside"), options = """"trigger_entity": "light.desk", "trigger_state": "on",""")))
        assertEquals("the older way", "a Bubble Card pop-up that opens itself (`trigger`)", vv.dashboard!!.views.first().webFallback?.reason)
    }

    /** #3596: on a slow panel the sheet moves right after the tap, and the cards there was no time for come after the slide. */
    @Test fun aSlowPopUpSlidesInBeforeItsCardsAreAllMade() {
        val made = ArrayList<String>()
        val times = ArrayList<Long>()
        vv.testCards = { card, _ ->
            if (card.type != "markdown") null else {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(30)) // what a card costs a wall panel
                made += card.raw.getString("content")
                times += android.os.SystemClock.uptimeMillis()
                TextView(activity).apply { text = made.last() }
            }
        }
        fun slow(n: Int) = """{"type": "markdown", "content": "Card $n"}"""
        for (popUp in listOf(new(List(8) { slow(it) }.joinToString()), old(List(8) { slow(it) }.joinToString()))) {
            show(dashboard(popUp))
            made.clear()
            url = url.substringBefore('#') + "#kitchen"
            vv.popUps.follow(vv.dashboard!!.views[0], url)
            val atOnce = made.size
            assertEquals("a second one wouldn't fit in 40 ms: $popUp", 1, atOnce)
            assertTrue("its header is there", "Kitchen" in texts(sheet()))
            times.clear()
            val moves = android.os.SystemClock.uptimeMillis()
            settle(1200)
            assertTrue("none while it slides: ${times.map { it - moves }}", times.first() - moves >= BubblePopUpSheet.SLIDE_MS)
            assertEquals("the rest after it, in order", List(8) { "Card $it" }, made)
            assertEquals(List(8) { "Card $it" }, texts(sheet()).filter { it.startsWith("Card") })
            follow("#kitchen")

            // Closed before they're all made: the rest never are.
            made.clear()
            url = url.substringBefore('#') + "#kitchen"
            vv.popUps.follow(vv.dashboard!!.views[0], url)
            assertTrue(vv.goBack())
            settle(1200)
            assertEquals(atOnce, made.size)
            assertNull(vv.popUps.sheet)

            // Edited while it's open: built again whole, in its place.
            follow("#kitchen")
            settle(1200)
            assertEquals("open and whole: $url ${vv.popUps.sheet}", 8, texts(sheet()).count { it.startsWith("Card") })
            made.clear()
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(popUp).replace("Card 7", "Card 9"))), "a")
            settle()
            assertEquals(List(7) { "Card $it" } + "Card 9", made)
            assertEquals("one right after the other, no frame between", 7 * 30L, times.last() - times[times.size - 8])
            follow("#kitchen")
        }
    }

    // ---- the review of #3596: what happens around the cards that come after the slide

    private val made = ArrayList<String>()
    private val times = ArrayList<Long>()
    /** Cards of [types] that cost a wall panel [ms] each. */
    private fun slowCards(ms: Long = 30, vararg types: String = arrayOf("markdown"), view: (String) -> View? = { TextView(activity).apply { text = it } }) {
        made.clear(); times.clear()
        vv.testCards = { card, _ ->
            if (card.type !in types) null else {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
                made += card.raw.optString("content")
                times += android.os.SystemClock.uptimeMillis()
                view(made.last())
            }
        }
    }
    private fun slow(n: Int, more: String = "") = """{"type": "markdown", "content": "Card $n"$more}"""
    private fun slow(range: IntRange) = range.joinToString { slow(it) }

    /** The link is tapped: what happens before anything else runs. */
    private fun tapLink() { url = url.substringBefore('#') + "#kitchen"; vv.popUps.follow(vv.dashboard!!.views[0], url) }

    private fun realFrames() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @Test fun aCardAddedWhileTheScreenIsOffWaitsLikeTheOthers() {
        show(dashboard(new(slow(0..2), tile("Late"))))
        slowCards()
        tapLink()
        vv.activityShown = false
        settle(1200)
        fun tiles() = ParityViews.all(sheet()).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().toList()
        fun waits(v: View) = org.robolectric.util.ReflectionHelpers.getField<Boolean>(v, "viewHidden")
        assertEquals(listOf(true), tiles().map(::waits))
        vv.activityShown = true
        settle()
        assertEquals("and goes on with the screen", listOf(false), tiles().map(::waits))
    }

    @Test fun anOpenPopUpKeepsTheCardsGoingUnderTheScreensaver() {
        show(dashboard(new(slow(0..2), tile("Late"))))
        slowCards()
        tapLink()
        settle(1200)
        vv.cover.set(true)
        assertFalse("someone left it open", vv.cover.resting)
        fun tiles() = ParityViews.all(sheet()).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().toList()
        assertEquals(listOf(false), tiles().map { org.robolectric.util.ReflectionHelpers.getField<Boolean>(it, "viewHidden") })
    }

    @Test fun aLinkThatClosesItStopsTheRestToo() {
        realFrames()
        show(dashboard(new(slow(0..7))))
        slowCards()
        tapLink()
        settle(400)
        val sofar = made.size
        assertTrue("some of them: $made", sofar in 1..7)
        url = url.substringBefore('#') + "#"
        vv.popUps.follow(vv.dashboard!!.views[0], url)
        settle(1200)
        assertEquals("none while it slides away", sofar, made.size)
        assertNull(vv.popUps.sheet)
    }

    @Test fun theRestComesOnceTheSlideIsOver() {
        realFrames()
        show(dashboard(new(slow(0..4))))
        slowCards(60)
        tapLink()
        assertEquals("one is all there's time for", 1, made.size)
        // Laying the sheet out for its first frame takes long too: the slide starts, and ends, later.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(200))
        // Where the sheet was as the next one was made.
        var stood = -1f
        slowCards(60) { if (stood < 0f) stood = sheet().shell.translationY; TextView(activity) }
        settle(1200)
        assertEquals("the next one is made once the sheet stands", 0f, stood)
        settle(1200)
        assertEquals("$times", listOf(1, 2, 3, 4).map { "Card $it" }, made)
    }

    @Test fun aSlideCutShortStillGetsTheRest() {
        realFrames()
        show(dashboard(new(slow(0..4))))
        // A finger takes the sheet on its way up, and puts it back.
        slowCards(60)
        tapLink()
        settle(200)
        assertTrue("on its way", sheet().shell.translationY > 0f)
        val at = 560f
        fun send(action: Int, y: Float, ms: Long) = MotionEvent.obtain(1_000, 1_000 + ms, action, 480f, y, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, at, 0); send(MotionEvent.ACTION_MOVE, at + 30f, 16); send(MotionEvent.ACTION_UP, at + 30f, 500)
        settle(1600)
        assertEquals("a finger", 5, made.size)
        assertEquals(0f, sheet().shell.translationY)
        follow("#kitchen"); settle(600)
        // The page goes away and comes back.
        slowCards(60)
        tapLink()
        settle(100)
        activity.setContentView(View(activity)); settle(100)
        activity.setContentView(vv); settle(1600)
        assertEquals("a detach", 5, made.size)
    }

    @Test fun withoutAnimationsTheRestComesAtOnce() {
        realFrames()
        val scale = android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).apply { isAccessible = true }
        scale.invoke(null, 0f)
        try {
            show(dashboard(new(slow(0..2))))
            slowCards(60)
            tapLink()
            settle(60)
            assertEquals("$times", 3, made.size)
        } finally { scale.invoke(null, 1f) }
    }

    @Test fun aCardThatCannotBePlacedDoesNotStopTheOnesAfterIt() {
        val taken = View(activity).also { android.widget.FrameLayout(activity).addView(it) } // has a parent: adding it throws, outside any card
        for (popUp in listOf(new(slow(0..5)), old(slow(0..5)))) {
            show(dashboard(popUp))
            slowCards { if (it == "Card 3") taken else TextView(activity).apply { text = it } }
            tapLink()
            settle(1600)
            assertEquals(popUp, listOf(0, 1, 2, 4, 5).map { "Card $it" }, texts(sheet()).filter { it.startsWith("Card") })
            follow("#kitchen")
        }
    }

    @Test fun thePreparedSheetWaitsForTheFingerAndTheScroll() {
        val prepared = ArrayList<String>()
        vv.popUps.onPrepared = { prepared += it.hash }
        show(dashboard(new(tile("Inside"))).replace(tile("On the dashboard"), List(40) { tile("Lamp $it") }.joinToString()))
        fun send(action: Int, y: Float) = MotionEvent.obtain(1_000, 1_000, action, 480f, y, 0).let { vv.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, 300f)
        settle(3000)
        assertEquals("a finger is down", emptyList<String>(), prepared)
        send(MotionEvent.ACTION_CANCEL, 300f)
        val scroll = vv.currentScroll()!!
        repeat(20) { scroll.scrollBy(0, 5); settle(100) }
        assertEquals("the page still moves", emptyList<String>(), prepared)
        settle(1200)
        assertEquals(listOf("#kitchen"), prepared)
    }

    @Test fun cardsThatMayHideThemselvesWaitLikeAnyOther() {
        val rows = (0..5).joinToString { """{"type": "custom:auto-entities", "show_empty": false, "card": {"type": "entities", "title": "Card $it"}, "filter": {"include": [{"domain": "light"}]}}""" }
        show(dashboard(new(rows)))
        assertTrue(vv.popUps.draws(vv.dashboard!!.views.first(), "$url#kitchen"))
        slowCards(30, "custom:auto-entities")
        tapLink()
        assertTrue("$made", made.size <= 1)
        settle(1600)
        assertEquals(6, made.size)
    }

    /** A graph or a calendar isn't started after other cards, when the slide is about to begin. */
    @Test fun aHeavyCardStartsAChunkOfItsOwn() {
        show(dashboard(new(slow(0), """{"type": "calendar", "content": "Card 1", "entities": ["calendar.home"]}""", slow(2))))
        slowCards(5, "markdown", "calendar")
        tapLink()
        assertEquals(listOf("Card 0"), made)
        settle(1200)
        assertEquals(3, made.size)
    }

    /** Two cards as tall as what's in them, side by side: the row gets its height once. */
    @Test fun cardsThatShareARowComeTogether() {
        realFrames()
        val half = """, "grid_options": {"columns": 6, "rows": "auto"}"""
        val fixed = """, "grid_options": {"columns": 6, "rows": 1}"""
        show(dashboard(new(slow(0, half), slow(1, half), slow(2, half), slow(3, half), slow(4, fixed), slow(5, fixed))))
        slowCards()
        tapLink()
        settle(2000)
        val apart = times.zipWithNext { a, b -> b - a > 30 }
        assertEquals("a frame between: $times", listOf(false, true, false, true, true), apart.takeLast(5))
    }

    /** A fast device makes them all before it moves, as before. */
    @Test fun aQuickPopUpIsWholeWhenItSlidesIn() {
        show(dashboard(new(List(8) { tile("Lamp $it") }.joinToString())))
        url += "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[0], url)
        assertEquals(8, texts(sheet()).count { it.startsWith("Lamp") })
    }

    /** #3596: an idle dashboard makes one sheet ahead, without cards, for its code and icons. It leaves nothing behind and makes no second one. */
    @Test fun anIdleDashboardPreparesASheetAndDropsIt() {
        val made = ArrayList<String>()
        vv.testCards = { card, _ -> if (card.type == "markdown") TextView(activity).also { made += "card" } else null }
        fun popUp(hash: String = "#kitchen") = new("""{"type": "markdown", "content": "Inside"}""", options = """"entity": "light.desk", """).replace("#kitchen", hash)
        val prepared = ArrayList<String>()
        show(dashboard(popUp()))
        val before = store.listenerCount("light.desk") to store.anyListenerCount()
        val children = vv.childCount
        vv.popUps.onPrepared = { prepared += it.hash }
        settle(2400)
        assertEquals(listOf("#kitchen"), prepared)
        assertEquals("nothing follows its entity any more", before, store.listenerCount("light.desk") to store.anyListenerCount())
        assertEquals(children, vv.childCount)
        assertEquals("none of its cards", emptyList<String>(), made)
        assertNull(vv.popUps.sheet)
        show(dashboard(popUp("#bath")))
        settle(2400)
        assertEquals("once is enough", listOf("#kitchen"), prepared)
    }

    /** The theme is kept from one opening to the next, and only while it's the same one. */
    @Test fun aNewThemeReachesTheNextOpening() {
        fun themes(card: String) = ThemeCatalog.parse(JSONObject("""{"default_theme": "Own", "themes": {"Own": {"bubble-pop-up-main-background-color": "$card"}}}"""), null)
        fun color(): Int? = (sheet().shell.background as android.graphics.drawable.GradientDrawable).color?.defaultColor
        vv.setThemes(themes("#112233"))
        show(dashboard(new(tile("Inside"))))
        repeat(2) {
            follow("#kitchen")
            assertEquals(Color.parseColor("#112233"), color())
            follow("#kitchen")
        }
        vv.setThemes(themes("#445566"))
        settle()
        follow("#kitchen")
        assertEquals(Color.parseColor("#445566"), color())
    }

    /** One card that throws is an error card in the pop-up; a pop-up that can't be built leaves the dashboard as it was. */
    @Test fun aFailureStaysInThePopUp() {
        val broken = """{"type": "custom:some-card"}"""
        val shared = View(activity).also { android.widget.FrameLayout(activity).addView(it) }
        for (popUp in listOf(new(broken, tile("Inside")), old(broken, tile("Inside")))) {
            vv.testCards = { card, _ -> if (card.type == "custom:some-card") throw IllegalStateException("broken") else null }
            show(dashboard(popUp))
            follow("#kitchen")
            assertTrue("the other card shows: $popUp", "Inside" in texts(sheet()))
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
            assertTrue("in its place", all(sheet()).any { it is dev.glassworks.engine.vitro.ui.ErrorCardView })
            follow("#kitchen")

            vv.testCards = { card, _ -> if (card.type == "custom:some-card") shared else null } // has a parent: adding it throws, outside any card
            follow("#kitchen")
            assertNull(vv.popUps.sheet)
            assertTrue("On the dashboard" in texts())
            assertEquals("the dashboard has the keys again", ViewGroup.FOCUS_AFTER_DESCENDANTS, (vv.insetViews[1] as ViewGroup).descendantFocusability)
            vv.testCards = null
            follow("#kitchen")
            assertTrue("and opens it once it can", "Inside" in texts(sheet()))
            vv.testCards = { card, _ -> if (card.type == "custom:some-card") shared else null }
            show(dashboard(popUp).replace("Inside", "Edited"))
            assertNull("an open one that can't be built again goes", vv.popUps.sheet)
            assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, (vv.insetViews[1] as ViewGroup).descendantFocusability)
            url = url.substringBefore('#')
        }
    }

    /** The window took the page away in the middle of the slide: its animation never calls back. */
    @Test fun aPageTakenAwayWhileItClosesLeavesNoSheetBehind() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        assertTrue(vv.goBack())
        assertTrue("still sliding away", sheet().dismissed)
        activity.setContentView(View(activity))
        settle()
        activity.setContentView(vv)
        settle()
        assertNull(vv.popUps.sheet)
        assertTrue("nothing left to take the touches", (0 until vv.childCount).none { vv.getChildAt(it) is BubblePopUpSheet })
        // Taken away as it opens, it stands open when it's back.
        url += "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[0], url)
        activity.setContentView(View(activity))
        settle()
        activity.setContentView(vv)
        settle()
        assertEquals(0f, sheet().shell.translationY)
    }

    @Test fun aRebuildLeavesItUnderAnOpenMoreInfo() {
        show(dashboard(new(tile("Inside"))))
        follow("#kitchen")
        vv.openMoreInfo("light.desk")
        settle()
        val before = sheet()
        show(dashboard(new(tile("Edited"))))
        assertNotSame(before, sheet())
        val info = vv.openSheet!!
        assertTrue("under More Info", vv.indexOfChild(sheet()) < vv.indexOfChild(info))
        assertEquals("out of the keys' reach", ViewGroup.FOCUS_BLOCK_DESCENDANTS, sheet().descendantFocusability)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, sheet().importantForAccessibility)
    }

    @Test fun itIsNamedAndTakesTheKeysAndGivesThemBack() {
        show(dashboard(new(tile("Inside"))))
        val on = View(activity).apply { isFocusable = true }
        (vv.insetViews[1] as ViewGroup).addView(on, 40, 40)
        settle(8)
        // A keyboard or a D-pad, not a finger: a touch leaves the focus where it was.
        fun touching(yes: Boolean) = org.robolectric.util.ReflectionHelpers.setField(org.robolectric.util.ReflectionHelpers.getField<Any>(vv, "mAttachInfo"), "mInTouchMode", yes)
        touching(false)
        assertTrue(on.requestFocus())
        follow("#kitchen")
        assertEquals("Kitchen", sheet().shell.accessibilityPaneTitle)
        assertSame(sheet().closeButton, vv.findFocus())
        assertTrue(vv.goBack())
        settle()
        assertSame(on, vv.findFocus())
    }

    @Test fun aHeaderWithOnlySubButtonsShowsThem() {
        for ((sub, header) in listOf("""[{"icon": "mdi:fan"}]""" to true, "[]" to false, """{"main": [], "bottom": []}""" to false)) {
            show(dashboard("""{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "sub_button": $sub, "cards": [${tile("Inside")}]}"""))
            follow("#kitchen")
            assertEquals(sub, header, sheet().header != null)
            follow("#kitchen")
        }
    }

    /** `slide_to_close: header`: the header's drag was put back, and the next press is outside. */
    @Test fun aPressAfterAPutBackDragIsItsOwn() {
        show(dashboard(new(tile("Inside"), options = """"slide_to_close": "header", """)))
        follow("#kitchen")
        val top = sheet().shell.top
        swipe(top + 30f, top + 90f, ms = 400, held = 200)
        assertTrue(vv.popUps.sheet != null)
        tap(10f, top + 200f) // beside its cards: a press by the header is looked at anyway
        assertNull("a press outside closes it", vv.popUps.sheet)
    }

    @Test fun theViewFollowsWhatIsInItsPopUps() {
        val rows = """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}"""
        for (popUp in listOf(new(rows), old(rows))) {
            assertTrue(popUp, dev.glassworks.engine.vitro.model.CardRouter.followsAllEntities(LovelaceParser.parseDashboard(JSONObject(dashboard(popUp))).views.first()))
        }
        val config = dashboard(new("""{"type": "tile", "entity": "light.desk"}"""))
        assertTrue("light.desk" in LovelaceParser.parseDashboard(JSONObject(config)).views.first().referencedEntities)
    }

    /** Where HA's page has the pop-up, its header, its close button and its cards in a 1080 x 720 window (measured, docs/research/vitro-bubble-pop-up.md). */
    @Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-mdpi")
    @Test fun itsPartsStandWhereBubblePutsThem() {
        val cards = """{"type": "markdown", "content": "One"}, {"type": "markdown", "content": "Two", "grid_options": {"columns": 6}},
            {"type": "markdown", "content": "Three", "grid_options": {"columns": 6, "rows": 2}}"""
        fun popUp(options: String) = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen", "icon": "mdi:fridge" $options}"""
        fun new(options: String = "") = popUp(""", "cards": [$cards] $options""")
        fun old(options: String = "") = """{"type": "vertical-stack", "cards": [${popUp(options)}, $cards]}"""
        val none = listOf<Int>()
        val header = listOf(288, 74, 440, 50)
        val close = listOf(742, 74, 50, 50)
        val box = listOf(270, 56, 540, 664)
        val oldBox = listOf(270, 56, 540, 720)
        val grid = listOf(listOf(288, 136, 504, 50), listOf(288, 194, 248, 50), listOf(544, 194, 248, 120))
        // The cards get 2 px: their text is in this machine's font. A card in a stack is only as tall as its text: its place alone.
        val cases = listOf(
            new() to listOf(box, header, close) + grid,
            new(""", "buttons_position": "left"""") to listOf(box, listOf(352, 74, 440, 50), listOf(288, 74, 50, 50)) + grid,
            new(""", "show_close_button": false""") to listOf(box, listOf(288, 74, 504, 50), none) + grid,
            new(""", "show_header": false""") to listOf(box, none, none, listOf(288, 74, 504, 50), listOf(288, 132, 248, 50), listOf(544, 132, 248, 120)),
            new(""", "card_layout": "large"""") to listOf(box, listOf(288, 74, 434, 56), listOf(736, 74, 56, 56), listOf(288, 142, 504, 50), listOf(288, 200, 248, 50), listOf(544, 200, 248, 120)),
            new(""", "width_desktop": "720px", "margin_top_desktop": "10vh"""") to
                listOf(listOf(180, 128, 720, 592), listOf(198, 146, 620, 50), listOf(832, 146, 50, 50), listOf(198, 208, 684, 50), listOf(198, 266, 338, 50), listOf(544, 266, 338, 120)),
            old() to listOf(oldBox, header, close, listOf(288, 136, 504)),
            old(""", "show_header": false""") to listOf(oldBox, none, none, listOf(288, 88, 504)),
        )
        for ((config, want) in cases) {
            // The last one is still open, and its link again would close it.
            url = url.substringBefore('#')
            show(dashboard(config))
            follow("#kitchen")
            vv.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1080, 720)
            fun at(v: View?): List<Int> {
                if (v == null || !v.isShown) return none
                val on = IntArray(2).also(v::getLocationInWindow)
                val page = IntArray(2).also(vv::getLocationInWindow)
                return listOf(on[0] - page[0], on[1] - page[1], v.width, v.height)
            }
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
            val inside = all(vv.popUps.content!!).filterIsInstance<dev.glassworks.engine.vitro.cards.MarkdownCardView>()
            assertEquals(3, inside.size)
            assertEquals(config, if ("show_header" in config) listOf(520, 62, 40, 4) else none, at(sheet().handle))
            val got = listOf(at(sheet().shell), at(sheet().header), at(sheet().closeButton)) + inside.map(::at)
            for ((i, w) in want.withIndex()) {
                if (w.isEmpty()) assertEquals("$config part $i", none, got[i])
                for (k in w.indices) assertEquals("$config part $i, got ${got[i]}", w[k].toFloat(), got[i].getOrElse(k) { -1 }.toFloat(), if (i < 3) 1f else 2f)
            }
        }
    }

    private fun openingShell(card: String, height: Int = 600): View {
        show(dashboard(new(card)))
        url += "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views.first(), url)
        vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, height)
        return sheet().shell
    }

    @Test fun slideLayerHasASixMiBLimitEvenWhenTheViewHasRoom() {
        val shell = openingShell(tile("Inside"), 1700)
        val bytes = LayerPool.layerBytes(shell.width, shell.height)
        assertTrue(bytes > 6L * 1024 * 1024 && bytes < vv.viewCache.layerBudgets.getValue(0).limit)
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
    }

    @Test fun slideSkipsLiveCameraGeneratedAfterOpening() {
        val shell = openingShell("""{"type":"custom:auto-entities","card":{"type":"grid"},"card_param":"cards",
            "filter":{"include":[{"domain":"camera","options":{"type":"picture-entity","camera_view":"live"}}]}}""")
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
    }

    @Test fun slideSkipsAreaCameraBeforeItsRegistryArrives() {
        val shell = openingShell("""{"type":"area","area":"kitchen","display_type":"camera"}""")
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
    }

    @Test fun slideSkipsBubbleWhoseNextStyleCanSwitchItToTheWebCard() {
        val shell = openingShell("""{"type":"custom:bubble-card","card_type":"button","entity":"light.kitchen",
            "styles":".bubble-name { {% if is_state(entity, 'on') %} color: #ff0000; {% endif %} }"}""")
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
    }

    @Test fun slideSkipsHorizonThatCanFallBackToWebAtBuildTime() {
        val shell = openingShell("""{"type":"custom:horizon-card"}""")
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
    }

    @Test fun memoryPressureReleasesTheSlideAndItsClaim() {
        val shell = openingShell(tile("Inside"))
        val budget = vv.viewCache.layerBudgets.getValue(0)
        assertTrue(budget.holds(shell))
        vv.keptViews.lowMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
        assertFalse(budget.holds(shell))
        assertFalse(shell in budget.roots)
    }

    @Test fun hidingThePageReleasesTheSlideBeforeTheAnimationEnds() {
        val shell = openingShell(tile("Inside"))
        val budget = vv.viewCache.layerBudgets.getValue(0)
        assertTrue(budget.holds(shell))
        vv.activityShown = false
        assertEquals(View.LAYER_TYPE_NONE, shell.layerType)
        assertFalse(budget.holds(shell))
    }

    /** On a 2 GB panel small cards take what the big ones leave ([LayerPool.CardLayers.BIG]), which a pop-up slides in with. */
    @Test fun smallCardsMakeRoomForTheSlideAndHaveTheirLayersBackAfter() {
        show(dashboard(new(tile("Inside"))))
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        val budget = vv.viewCache.layerBudgets.getValue(0)
        val small = ArrayList<View>()
        while (budget.limit - budget.used >= LayerPool.layerBytes(256, 256)) {
            val card = View(activity)
            val place = 1_000 + small.size
            budget.roots += card
            vv.layerPool.watch(card, budget, place) { v, w, h ->
                if (budget.claim(v, w, h, 0, place)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
            }
            card.layout(0, 0, 256, 256)
            vv.layerPool.again(card)
            assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
            small += card
        }
        val full = budget.used
        url = url.substringBefore('#') + "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
        vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 600)
        assertEquals("the pop-up slides on a layer", View.LAYER_TYPE_HARDWARE, sheet().shell.layerType)
        assertTrue("within the budget", budget.used <= budget.limit)
        assertTrue("some made room, not all", small.count { it.layerType == View.LAYER_TYPE_HARDWARE } in 1 until small.size)
        settle()
        assertEquals("it's open", View.LAYER_TYPE_NONE, sheet().shell.layerType)
        assertEquals("they all have theirs back", small.size, small.count { it.layerType == View.LAYER_TYPE_HARDWARE })
        assertEquals(full, budget.used)
    }

    @Test fun slideLayerCountsAgainstViewBudgetAndSkipsCameraOrWebPopUps() {
        // 1. Plain pop-up claims its slide layer in the active view's budget and releases it once open.
        show(dashboard(new(tile("Inside"))))
        val budget = vv.viewCache.layerBudgets[0]!!
        val beforeUsed = budget.used
        url = url.substringBefore('#') + "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
        vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 600)
        val plainSheet = sheet()
        val shellBytes = LayerPool.layerBytes(plainSheet.shell.width, plainSheet.shell.height)
        assertEquals("shell uses hardware layer during open slide", View.LAYER_TYPE_HARDWARE, plainSheet.shell.layerType)
        assertTrue("shell layer bytes counted in active view budget", budget.used >= beforeUsed + shellBytes)
        settle()
        assertEquals("shell drops hardware layer once open", View.LAYER_TYPE_NONE, plainSheet.shell.layerType)
        assertEquals("budget bytes returned after slide finishes", beforeUsed, budget.used)

        // 2. When big cards leave no room for the shell, skip the slide layer rather than exceeding the limit.
        val blockers = ArrayList<View>()
        for (side in listOf(1024, 512, 256, 128, 64)) {
            val stepBytes = LayerPool.layerBytes(side, side)
            while (budget.limit - budget.used >= stepBytes) {
                val b = View(activity).apply {
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    layout(0, 0, side, side)
                }
                budget.roots += b
                assertTrue(budget.claim(b, side, side, rank = 1))
                blockers += b
            }
        }
        assertTrue("remaining budget must be smaller than shell layer", budget.limit - budget.used < shellBytes)
        vv.popUps.close()
        assertEquals("shell skips close slide layer when over budget", View.LAYER_TYPE_NONE, plainSheet.shell.layerType)
        settle()
        for (b in blockers) {
            budget.release(b)
            budget.roots.remove(b)
        }

        // 3. Pop-up whose config contains a camera card never layers its shell while sliding.
        url = url.substringBefore('#')
        show(dashboard(new("""{"type": "picture-entity", "entity": "camera.front", "camera_view": "live"}""")))
        url = url.substringBefore('#') + "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
        vv.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 600)
        assertEquals("camera pop-up skips shell slide layer", View.LAYER_TYPE_NONE, sheet().shell.layerType)
        settle()

        // 4. Bulk view drop clears cached per-view layer budgets so stale view roots are released.
        assertTrue("active view budget recorded before drop", vv.viewCache.layerBudgets.isNotEmpty())
        vv.dropBuiltViews(keepIslands = false)
        assertTrue("dropBuiltViews clears layerBudgets", vv.viewCache.layerBudgets.isEmpty())
    }

    // ---- pop-up lifecycle: auto_close, close_on_click, open_action, close_action

    private fun setupLifecycleSession(
        isAdmin: Boolean = true,
        services: MutableList<String> = ArrayList(),
        navigations: MutableList<String> = ArrayList(),
    ) {
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        vv.useTestSession(
            testSession(
                store = store,
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                haConfig = { JSONObject().put("version", version) },
                haUser = { JSONObject().put("id", "user-1").put("is_admin", isAdmin) },
                callService = { domain, service, _, _ -> services += "$domain.$service" },
                navigate = { path ->
                    navigations += path
                    val at = path.indexOf('#')
                    if (at >= 0) follow(path.substring(at))
                },
                showToast = vv::showToast,
            ),
        )
    }

    private fun touchAt(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long = downTime) {
        val ev = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        vv.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun centerOf(v: View): Pair<Float, Float> {
        val on = IntArray(2).also(v::getLocationInWindow)
        val page = IntArray(2).also(vv::getLocationInWindow)
        return (on[0] - page[0] + v.width / 2f) to (on[1] - page[1] + v.height / 2f)
    }

    @Test fun autoCloseClosesAfterDelayResetsOnTouchAndIgnoresZeroOrEmpty() {
        for (disabled in listOf("0", "\"0\"", "\"\"", "false")) {
            url = url.substringBefore('#')
            show(dashboard(new(tile("Inside"), options = """"auto_close": $disabled,""")))
            follow("#kitchen")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            assertTrue("auto_close=$disabled stays open", vv.popUps.showing)
            vv.popUps.close(); settle()
        }

        // Numeric string and positive number arm after open settle, reset on touch inside, then close.
        for (raw in listOf("2000", "\"2000\"")) {
            url = url.substringBefore('#')
            show(dashboard(new(tile("Inside"), options = """"auto_close": $raw,""")))
            follow("#kitchen")
            assertTrue(vv.popUps.showing)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000))
            assertTrue("still open before deadline", vv.popUps.showing)
            val s = sheet().shell
            val cx = (s.left + s.right) / 2f
            val cy = (s.top + s.bottom) / 2f
            touchAt(MotionEvent.ACTION_DOWN, cx, cy, 100L)
            touchAt(MotionEvent.ACTION_UP, cx, cy, 100L, 120L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
            assertTrue("touch inside reset auto_close", vv.popUps.showing)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            assertFalse("closes after full reset window", vv.popUps.showing)
            settle()
        }
    }

    @Test fun autoCloseDefersDuringDragMoreInfoDialogAndEditTextFocusAndStopsOnDetach() {
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        show(dashboard(new(tile("Inside"), options = """"auto_close": 2000,""")))
        follow("#kitchen")
        val s = sheet().shell
        val cx = (s.left + s.right) / 2f
        val cy = (s.top + s.bottom) / 2f

        // 1. Finger held down (drag in progress): never cuts off the drag.
        touchAt(MotionEvent.ACTION_DOWN, cx, cy, 10L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
        assertTrue("held finger defers auto_close", vv.popUps.showing)
        touchAt(MotionEvent.ACTION_UP, cx, cy, 10L, 2510L)

        // 2. More Info over the pop-up defers auto_close.
        vv.openMoreInfo("light.kitchen", null)
        settle(100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
        assertTrue("More Info defers auto_close", vv.popUps.showing)
        vv.closeMoreInfo()
        settle(100)
        assertTrue("still open right after closing More Info", vv.popUps.showing)

        // 3. Open menu / window over the pop-up defers auto_close.
        var menuOpen = true
        dev.glassworks.engine.vitro.ui.OpenWindows.add(
            dev.glassworks.engine.vitro.ui.OpenWindows.Window(activity, sheet(), menu = true, showing = { menuOpen }, close = { menuOpen = false }),
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
        assertTrue("open menu defers auto_close", vv.popUps.showing)
        menuOpen = false

        // 4. Focused EditText with active typing inside the pop-up defers auto_close.
        val input = android.widget.EditText(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        sheet().shell.addView(input)
        assertTrue(input.requestFocus())
        input.setText("typing")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
        assertTrue("actively typed EditText defers auto_close", vv.popUps.showing)
        input.clearFocus()
        sheet().shell.removeView(input)

        // 5. Detach cancels timers so nothing closes while detached; reattach resumes without re-opening.
        val parent = vv.parent as ViewGroup
        parent.removeView(vv)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertTrue("timer stopped while detached", vv.popUps.showing)
        parent.addView(vv)
        settle(100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
        assertFalse("resumed timer closes after reattach", vv.popUps.showing)
        settle()
    }

    @Test fun openAndCloseActionsFireOncePerRealOpenCloseIncludingDirectHashAndNeverOnRebuildWakeReconnectReloadOrRestore() {
        val services = ArrayList<String>()
        setupLifecycleSession(services = services)
        val pop = new(
            tile("Inside"),
            options = """"entity":"light.kitchen","open_action":{"action":"perform-action","perform_action":"script.opened"},"close_action":{"action":"perform-action","perform_action":"script.closed"},""",
        )

        // 1. Direct page open with #hash fires open_action once (matches Bubble create.js:167 -> completePopupOpen).
        url = "https://ha.example/lovelace/a#kitchen"
        show(dashboard(pop))
        assertEquals(listOf("script.opened"), services)

        // 2. View rebuild (theme change) rebuilds the sheet and does NOT fire open_action or close_action.
        val beforeRebuild = sheet()
        vv.setThemes(ThemeCatalog("rebuilt", themes = mapOf("rebuilt" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#123456")))))
        settle()
        assertNotSame("view rebuild replaced the sheet", beforeRebuild, sheet())
        assertEquals("view rebuild must not re-fire", listOf("script.opened"), services)

        // 3. Panel wake (activityShown false->true and detach/reattach) does NOT fire open_action or close_action.
        vv.activityShown = false
        vv.activityShown = true
        val parent = vv.parent as ViewGroup
        parent.removeView(vv)
        parent.addView(vv)
        settle()
        assertEquals("panel wake must not re-fire", listOf("script.opened"), services)

        // 4. Connection restored does NOT fire open_action or close_action.
        vv.connectionRestored()
        settle()
        assertEquals("reconnect must not re-fire", listOf("script.opened"), services)

        // 5. Dashboard config reload (including with a new view inserted before view "a") restores in place without firing.
        val reloaded = """{"views": [{"path": "intro", "cards": [${tile("Intro")}]}, {"path": "a", "cards": [${tile("On the dashboard")}, $pop]}]}"""
        show(reloaded, at = "a")
        assertEquals("config reload / restore must not re-fire", listOf("script.opened"), services)

        // 6. Real close fires close_action exactly once (second close while dismissing is a no-op).
        assertTrue(vv.popUps.close())
        assertFalse(vv.popUps.close())
        settle()
        assertEquals(listOf("script.opened", "script.closed"), services)

        // 7. Switching directly from #kitchen to #bath suppresses #kitchen's close_action (!hasIncomingPopupNavigation).
        services.clear()
        val bath = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#bath","name":"Bath","open_action":{"action":"perform-action","perform_action":"script.bath_open"},"close_action":{"action":"perform-action","perform_action":"script.bath_close"},"cards":[${tile("Bath")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $pop, $bath]}]}""")
        follow("#kitchen")
        assertEquals(listOf("script.opened"), services)
        follow("#bath")
        assertEquals("switching pop-ups skips outgoing close_action", listOf("script.opened", "script.bath_open"), services)
        vv.popUps.close(); settle()
        assertEquals(listOf("script.opened", "script.bath_open", "script.bath_close"), services)
    }

    @Test fun openActionLoopGuardPreventsCircularAndSelfPopUpNavigation() {
        val navs = ArrayList<String>()
        setupLifecycleSession(navigations = navs)
        val selfPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#self","name":"Self","open_action":{"action":"navigate","navigation_path":"#self"},"cards":[${tile("Self")}]}"""
        val aPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#a","name":"A","open_action":{"action":"navigate","navigation_path":"#b"},"cards":[${tile("A")}]}"""
        val bPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#b","name":"B","open_action":{"action":"navigate","navigation_path":"#a"},"cards":[${tile("B")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $selfPop, $aPop, $bPop]}]}""")

        follow("#self")
        assertTrue("self-navigating open_action stays open without looping", vv.popUps.showing)
        assertEquals(listOf("/#self"), navs)
        vv.popUps.close(); settle()

        navs.clear()
        follow("#a")
        assertTrue("circular A->B->A stops at B without looping", vv.popUps.showing)
        assertEquals(listOf("/#b", "/#a"), navs)
        vv.popUps.close(); settle()
    }

    @Test fun openAndCloseActionsUseTheSharedTapPathForConfirmationAdminAndMissingEntity() {
        val services = ArrayList<String>()
        val navs = ArrayList<String>()
        setupLifecycleSession(isAdmin = false, services = services, navigations = navs)

        // 1. Confirmation blocks open_action until confirmed.
        val confirmed = new(tile("Inside"), options = """"open_action":{"action":"perform-action","perform_action":"script.guarded","confirmation":{"text":"Run?"}},""")
        show(dashboard(confirmed))
        follow("#kitchen")
        assertTrue("confirmation dialog must gate open_action", services.isEmpty())
        assertTrue("confirmation dialog is open", dev.glassworks.engine.vitro.ui.OpenWindows.hasModalDialog(vv))
        dev.glassworks.engine.vitro.ui.OpenWindows.leave(vv)
        vv.popUps.close(); settle()

        // 2. Non-admin check blocks Home panel admin fire-dom-event.
        val adminOnly = new(tile("Inside"), options = """"open_action":{"action":"fire-dom-event","home_panel":{"type":"add_integration"}},""")
        url = "https://ha.example/home/overview"
        show(dashboard(adminOnly))
        follow("#kitchen")
        assertTrue("non-admin open_action blocked by shared path", navs.isEmpty())
        vv.popUps.close(); settle()

        // 3. Missing entity on toggle triggers HA's shared missing-entity toast and calls no service.
        vv.toastsHost.clear()
        val missingToggle = new(tile("Inside"), options = """"open_action":{"action":"toggle"},""")
        url = "https://ha.example/lovelace/a"
        show(dashboard(missingToggle))
        follow("#kitchen")
        assertTrue("toggle without entity calls no service", services.isEmpty())
        assertTrue("shared tap path shows missing-entity toast", vv.toastsHost.activeToastView != null)
        vv.popUps.close(); settle()
    }

    @Test fun standaloneCloseActionWaitsForExitSlidePlusFrameAndLegacyRunsAtOnce() {
        val services = ArrayList<String>()
        setupLifecycleSession(services = services)

        // 1. Standalone pop-up: close_action does NOT fire synchronously on close(); it waits for the exit slide + 1 frame.
        val standalone = new(tile("Inside"), options = """"close_action":{"action":"perform-action","perform_action":"script.standalone_closed"},""")
        show(dashboard(standalone))
        follow("#kitchen")
        assertTrue(vv.popUps.close())
        assertTrue("standalone close_action must wait for exit slide", services.isEmpty())
        settle()
        assertEquals(listOf("script.standalone_closed"), services)

        // 2. Standalone pop-up reopened during exit slide suppresses close_action.
        services.clear()
        follow("#kitchen")
        assertTrue(vv.popUps.close())
        assertTrue("still waiting for exit slide", services.isEmpty())
        follow("#kitchen")
        assertTrue("reopened pop-up is showing", vv.popUps.showing)
        assertTrue("reopening same pop-up during exit slide cancels close_action", services.isEmpty())
        vv.popUps.close(); settle()
        assertEquals(listOf("script.standalone_closed"), services)

        // 3. Another pop-up taking over during exit slide suppresses outgoing close_action.
        services.clear()
        val bath = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#bath","name":"Bath","cards":[${tile("Bath")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $standalone, $bath]}]}""")
        follow("#kitchen")
        assertTrue(vv.popUps.close())
        follow("#bath")
        assertTrue("another pop-up taking over during exit slide cancels close_action", services.isEmpty())
        vv.popUps.close(); settle()

        // 4. Legacy (old) pop-up runs close_action immediately on close() (helpers.js:2875).
        services.clear()
        val legacy = old(tile("Inside"), options = """"close_action":{"action":"perform-action","perform_action":"script.legacy_closed"},""")
        url = "https://ha.example/lovelace/a"
        show(dashboard(legacy))
        follow("#kitchen")
        assertTrue(vv.popUps.close())
        assertEquals("legacy close_action runs synchronously on close()", listOf("script.legacy_closed"), services)
        settle()
        assertEquals("legacy close_action fires only once", listOf("script.legacy_closed"), services)
    }

    @Test fun rebuildOrDetachDuringEntranceSlideStillRunsOpenActionAndAutoCloseOnce() {
        val services = ArrayList<String>()
        setupLifecycleSession(services = services)
        val pop = new(
            tile("Inside"),
            options = """"auto_close":1500,"open_action":{"action":"perform-action","perform_action":"script.opened"},""",
        )

        // 1. Rebuild mid-slide (before entrance animation finishes) must still run open_action once and arm auto_close.
        show(dashboard(pop))
        url = url.substringBefore('#') + "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[0], url)
        assertTrue("still mid-slide", sheet().opening)
        assertTrue("open_action has not fired yet mid-slide", services.isEmpty())
        vv.setThemes(ThemeCatalog("mid", themes = mapOf("mid" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#223344")))))
        settle(100)
        assertEquals("rebuild mid-slide still fires open_action once", listOf("script.opened"), services)
        assertTrue("still open before auto_close", vv.popUps.showing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertFalse("rebuild mid-slide still arms auto_close", vv.popUps.showing)
        settle()

        // 2. Detach mid-slide then reattach must not fire while detached, and must fire once + arm auto_close on reattach.
        services.clear()
        url = url.substringBefore('#')
        show(dashboard(pop))
        url = url.substringBefore('#') + "#kitchen"
        vv.popUps.follow(vv.dashboard!!.views[0], url)
        assertTrue("still mid-slide", sheet().opening)
        val parent = vv.parent as ViewGroup
        parent.removeView(vv)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2000))
        assertTrue("must not fire open_action while detached", services.isEmpty())
        assertTrue("must not auto_close while detached", vv.popUps.showing)
        parent.addView(vv)
        settle(100)
        assertEquals("reattach fires open_action once", listOf("script.opened"), services)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertFalse("reattach arms auto_close", vv.popUps.showing)
        settle()
    }

    @Test fun postedOpenActionLoopKeepsAddressAndPopUpInSyncAndTimerLoopRunsFullRounds() {
        val navs = ArrayList<String>()
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        vv.useTestSession(
            testSession(
                store = store,
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                haConfig = { JSONObject().put("version", version) },
                navigate = { path ->
                    navs += path
                    val at = path.indexOf('#')
                    if (at >= 0 && navs.size <= 10) {
                        val hash = path.substring(at)
                        // Simulate VitroEngine moving address and posting navigation on the next main-looper turn.
                        vv.post {
                            url = url.substringBefore('#') + hash
                            vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
                        }
                    }
                },
            ),
        )
        val aPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#a","name":"A","open_action":{"action":"navigate","navigation_path":"#b"},"cards":[${tile("A")}]}"""
        val bPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#b","name":"B","open_action":{"action":"navigate","navigation_path":"#a"},"cards":[${tile("B")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $aPop, $bPop]}]}""")

        follow("#a")
        settle(800)
        assertTrue("posted open_action loop stops at #b", vv.popUps.showing)
        assertEquals("visible pop-up is #b", "#b", sheetHash())
        assertEquals("page address agrees with visible pop-up #b", "https://ha.example/lovelace/a#b", url)
        assertEquals("loop stopped after A->B->A attempt", listOf("/#b", "/#a"), navs)
        vv.popUps.close(); settle()

        // User-configured timer loop (auto_close + close_action) takes its full delay each round and touch/Back stay responsive.
        navs.clear()
        val ta = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#ta","name":"TA","auto_close":1500,"close_action":{"action":"navigate","navigation_path":"#tb"},"cards":[${tile("TA")}]}"""
        val tb = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#tb","name":"TB","auto_close":1500,"close_action":{"action":"navigate","navigation_path":"#ta"},"cards":[${tile("TB")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $ta, $tb]}]}""")
        follow("#ta")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertEquals("round 1 stays on #ta for full auto_close", "#ta", sheetHash())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1200))
        assertEquals("round 1 opens #tb after exit slide", "#tb", sheetHash())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals("round 2 stays on #tb for full auto_close", "#tb", sheetHash())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1400))
        assertEquals("round 2 returns to #ta after exit slide", "#ta", sheetHash())
        // Touch inside resets the timer window so the person can always interrupt.
        val s = sheet().shell
        touchAt(MotionEvent.ACTION_DOWN, (s.left + s.right) / 2f, (s.top + s.bottom) / 2f, 100L)
        touchAt(MotionEvent.ACTION_UP, (s.left + s.right) / 2f, (s.top + s.bottom) / 2f, 100L, 120L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1000))
        assertEquals("touch kept #ta open", "#ta", sheetHash())
        vv.popUps.reset()
    }

    @Test fun actionLoopGuardExpiresAfterWindowSoLaterUntouchedOpensWorkWhileSlowLoopStillStops() {
        val navs = ArrayList<String>()
        var hopDelayMs = 0L
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        vv.useTestSession(
            testSession(
                store = store,
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                haConfig = { JSONObject().put("version", version) },
                navigate = { path ->
                    navs += path
                    if (navs.size <= 10) {
                        val at = path.indexOf('#')
                        val nextUrl = if (at >= 0) url.substringBefore('#') + path.substring(at) else "https://ha.example$path"
                        vv.postDelayed({
                            url = nextUrl
                            vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
                        }, hopDelayMs)
                    }
                },
            ),
        )

        // 1. #a navigates to a plain page via open_action; 10 s later without any touch, asking for #a opens natively.
        val plainNavPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#a","name":"A","open_action":{"action":"navigate","navigation_path":"/lovelace/a"},"cards":[${tile("A")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $plainNavPop]}]}""")
        follow("#a")
        settle(500)
        assertFalse("plain-page navigation closed #a", vv.popUps.showing)
        assertEquals(listOf("/lovelace/a"), navs)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        val view = vv.dashboard!!.views[vv.currentViewIndex]
        url = "https://ha.example/lovelace/a#a"
        assertTrue("after 10 s untouched, ask() accepts #a natively", vv.popUps.ask(view, url))
        vv.popUps.shown(view, rebuilt = false)
        assertTrue("#a opens natively again", vv.popUps.showing)
        assertEquals("#a", sheetHash())
        settle(500)
        assertEquals("reopened #a ran its open_action again", listOf("/lovelace/a", "/lovelace/a"), navs)
        vv.popUps.reset()

        // 2. A->B->A loop still stops even when each hop takes 1 s (slow panel).
        navs.clear()
        hopDelayMs = 1_000L
        val aPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#a","name":"A","open_action":{"action":"navigate","navigation_path":"#b"},"cards":[${tile("A")}]}"""
        val bPop = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#b","name":"B","open_action":{"action":"navigate","navigation_path":"#a"},"cards":[${tile("B")}]}"""
        url = "https://ha.example/lovelace/a"
        show("""{"views":[{"path":"a","cards":[${tile("Home")}, $aPop, $bPop]}]}""")
        follow("#a")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1100))
        settle(400)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1100))
        settle(400)
        assertTrue("slow 1 s/hop A->B->A loop stops at #b", vv.popUps.showing)
        assertEquals("visible pop-up stays #b", "#b", sheetHash())
        assertEquals("address agrees with visible pop-up #b", "https://ha.example/lovelace/a#b", url)
        assertEquals("loop stopped after A->B->A", listOf("/#b", "/#a"), navs)
        vv.popUps.close(); settle()
    }

    @Test fun autoClosePausesWhileHiddenBehindWebFrontendActivityStoppedOrAsleepAndRestartsFullTimeOnReturn() {
        val services = ArrayList<String>()
        setupLifecycleSession(services = services)
        val pop = new(
            tile("Inside"),
            options = """"auto_close":2000,"open_action":{"action":"perform-action","perform_action":"script.opened"},""",
        )

        // 1. Opening while hidden behind web frontend (dashboardShown = false) must not fire open_action or auto_close.
        vv.dashboardShown = false
        show(dashboard(pop))
        follow("#kitchen")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertTrue("hidden behind web frontend: open_action deferred", services.isEmpty())
        assertTrue("hidden behind web frontend: stays open", vv.popUps.showing)
        vv.dashboardShown = true
        settle(100)
        assertEquals("returning to dashboard fires open_action once", listOf("script.opened"), services)

        // 2. Halfway through auto_close, hiding behind web frontend pauses; returning restarts full 2000 ms.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1200))
        assertTrue(vv.popUps.showing)
        vv.dashboardShown = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertTrue("paused while hidden behind web frontend", vv.popUps.showing)
        vv.dashboardShown = true
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        assertTrue("restarted full 2000 ms on return from web frontend", vv.popUps.showing)

        // 3. Activity stopped pauses; returning restarts full 2000 ms.
        vv.activityShown = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertTrue("paused while activity stopped", vv.popUps.showing)
        vv.activityShown = true
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        assertTrue("restarted full 2000 ms on activity resume", vv.popUps.showing)

        // 4. Screen asleep (cover dark) pauses; waking restarts full 2000 ms, then closes after full delay.
        vv.cover.setDark(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5000))
        assertTrue("paused while screen asleep", vv.popUps.showing)
        vv.cover.setDark(false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1500))
        assertTrue("restarted full 2000 ms on screen wake", vv.popUps.showing)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        assertFalse("closes after full 2000 ms once visible", vv.popUps.showing)
        assertEquals("open_action still fired only once", listOf("script.opened"), services)
        settle()
    }

    @Test fun newDashboardWithSameViewIndexAndHashDoesNotInheritPopUpLifecycleFlags() {
        val services = ArrayList<String>()
        setupLifecycleSession(services = services)
        val dashA = new(tile("Dash A"), options = """"open_action":{"action":"perform-action","perform_action":"script.opened_a"},""")
        val dashB = new(tile("Dash B"), options = """"open_action":{"action":"perform-action","perform_action":"script.opened_b"},""")

        url = "https://ha.example/lovelace/a#kitchen"
        show(dashboard(dashA))
        assertEquals(listOf("script.opened_a"), services)

        // Switch to a different dashboard whose view 0 also has #kitchen: must not inherit openActionFired.
        url = "https://ha.example/dashboard-two/a#kitchen"
        show(dashboard(dashB))
        assertEquals("new dashboard fires its own open_action", listOf("script.opened_a", "script.opened_b"), services)
        vv.popUps.close(); settle()
    }

    @Test fun detachClearsTouchedAndIdleFocusedFieldAfterDoneDoesNotHoldPopUpOpenForever() {
        dev.glassworks.engine.vitro.ui.OpenWindows.page(vv)
        show(dashboard(new(tile("Inside"), options = """"auto_close":1500,""")))
        follow("#kitchen")
        val s = sheet().shell
        val cx = (s.left + s.right) / 2f
        val cy = (s.top + s.bottom) / 2f

        // 1. Detaching while a finger is down (without ACTION_UP) must clear touched so auto_close works after reattach.
        touchAt(MotionEvent.ACTION_DOWN, cx, cy, 10L)
        val parent = vv.parent as ViewGroup
        parent.removeView(vv)
        parent.addView(vv)
        settle(100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertFalse("touched was cleared on detach so auto_close can finish", vv.popUps.showing)
        settle()

        // 2. A focused EditText left idle (e.g. to-do input after pressing Done) must not hold the pop-up open forever.
        url = url.substringBefore('#')
        show(dashboard(new(tile("Inside"), options = """"auto_close":1500,""")))
        follow("#kitchen")
        val input = android.widget.EditText(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        sheet().shell.addView(input)
        assertTrue(input.requestFocus())
        input.setText("Milk")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertTrue("defers while text was actively edited", vv.popUps.showing)
        // Done submits and leaves the focused field unchanged: auto_close finishes once idle.
        input.setText("")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertFalse("idle focused EditText after Done does not hold pop-up open forever", vv.popUps.showing)
        settle()
    }

    @Test fun popUpHeaderGridLayoutsAndClearedBottomSubButtonsAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val w = Math.round(960 * dp)
                val h = Math.round(600 * dp)
                fun layoutPopUp() {
                    repeat(4) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                        vv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                        vv.layout(0, 0, w, h)
                    }
                }

                // 1. large-2-rows and large-sub-buttons-grid size both header and close button to large (56 dp) in masonry.
                for (layout in listOf("large-2-rows", "large-sub-buttons-grid")) {
                    url = url.substringBefore('#')
                    val pop = new(
                        tile("Inside"),
                        options = """"card_layout":"$layout","sub_button":[{"entity":"light.kitchen","icon":"mdi:lamp"},{"entity":"light.desk","icon":"mdi:desk"}],""",
                    )
                    vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(pop, "masonry"))), "a")
                    layoutPopUp()
                    url = url.substringBefore('#') + "#kitchen"
                    vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
                    layoutPopUp()
                    val s = sheet()
                    val expected56 = Math.round(56 * dp)
                    assertEquals("dp=$dp $layout header height", expected56, s.header!!.measuredHeight)
                    assertEquals("dp=$dp $layout close button width", expected56, s.closeButton.width)
                    assertEquals("dp=$dp $layout close button height", expected56, s.closeButton.height)
                    val subViews = s.header!!.subLayer!!.views.values.toList()
                    assertEquals(2, subViews.size)
                    val expectedSubH = Math.round((if (layout == "large-2-rows") 20f else 36f) * dp)
                    for (sv in subViews) {
                        assertEquals("dp=$dp $layout sub height", expectedSubH.toFloat(), sv.height.toFloat(), 1f)
                        assertTrue("dp=$dp $layout sub inside header", sv.top >= 0 && sv.bottom <= s.header!!.measuredHeight)
                    }
                    vv.popUps.close(); layoutPopUp()
                }

                // 2. sub_button.bottom on a pop-up: never drawn in header, still counts for _hasHeaderContent and upgrades normal -> large.
                url = url.substringBefore('#')
                val bottomOnly = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#kitchen","card_layout":"normal","sub_button":{"bottom":[{"entity":"light.kitchen","icon":"mdi:lamp"}]},"cards":[${tile("Inside")}]}"""
                vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(bottomOnly, "masonry"))), "a")
                layoutPopUp()
                url = url.substringBefore('#') + "#kitchen"
                vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
                layoutPopUp()
                val bs = sheet()
                assertTrue("dp=$dp bottom-only pop-up keeps header (_hasHeaderContent)", bs.header != null)
                assertNull("dp=$dp bottom sub-buttons are cleared before rendering header", bs.header!!.subLayer)
                assertEquals("dp=$dp bottom upgrades header to large", Math.round(56 * dp), bs.header!!.measuredHeight)
                assertEquals("dp=$dp bottom upgrades close button to large", Math.round(56 * dp), bs.closeButton.height)
                vv.popUps.close(); layoutPopUp()
            }
        } finally {
            metrics.density = saved
        }
    }

    @Test fun popUpHeaderFollowsSectionRowSizeIgnoresMasonryRowsAndDropsMainLayout() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        try {
            val fourMain = """{"entity":"light.kitchen","icon":"mdi:lamp"},{"entity":"light.desk","icon":"mdi:desk"},{"entity":"switch.fan","icon":"mdi:fan"},{"entity":"switch.pump","icon":"mdi:water-pump"}"""
            val threeMain = """{"entity":"light.kitchen","icon":"mdi:lamp"},{"entity":"light.desk","icon":"mdi:desk"},{"entity":"switch.fan","icon":"mdi:fan"}"""
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val w = Math.round(960 * dp)
                val h = Math.round(600 * dp)
                fun layoutPopUp() {
                    repeat(4) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                        vv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                        vv.layout(0, 0, w, h)
                    }
                }
                fun openPop(pop: String, viewType: String): BubblePopUpSheet {
                    url = url.substringBefore('#')
                    vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(pop, viewType))), "a")
                    layoutPopUp()
                    url = url.substringBefore('#') + "#kitchen"
                    vv.popUps.follow(vv.dashboard!!.views[vv.currentViewIndex], url)
                    layoutPopUp()
                    return sheet()
                }
                fun closePop() { vv.popUps.close(); layoutPopUp() }

                // 1. Sections 64 px rows, 8 px gap: standalone pop-up inherits --row-size from hui-grid-section
                // via getGridOptions() / grid_options.rows / layout_options.grid_rows (index.js:506,563).
                vv.setThemes(
                    ThemeCatalog(
                        "tall",
                        themes = mapOf("tall" to ThemeCatalog.ThemeDefinition(mapOf("ha-section-grid-row-height" to "64px", "ha-section-grid-row-gap" to "8px"))),
                    ),
                )
                val expected64 = Math.round(64 * dp)
                val expected136 = Math.round(136 * dp)
                for (rowOpt in listOf(""""rows":2""", """"grid_options":{"rows":2}""", """"layout_options":{"grid_rows":2}""")) {
                    val pop = new(tile("Inside"), options = """"card_layout":"large-2-rows",$rowOpt,"sub_button":{"main":[$fourMain]},""")
                    val s = openPop(pop, "sections")
                    assertEquals("dp=$dp $rowOpt header inherits section --row-size: 2 (136 dp)", expected136, s.header!!.measuredHeight)
                    assertEquals("dp=$dp $rowOpt close button stays 1 row (64 dp)", expected64, s.closeButton.height)
                    val subs = s.header!!.subLayer!!.views.values.toList()
                    assertEquals(4, subs.size)
                    // 4 buttons in repeat(2*2, ...) -> 4 rows x 1 column, 20 dp tall, 4 dp gap, inside 136 dp header.
                    assertEquals("dp=$dp $rowOpt 4 rows of sub-buttons", 4, subs.map { it.top }.distinct().size)
                    assertEquals("dp=$dp $rowOpt 1 column of sub-buttons", 1, subs.map { it.left }.distinct().size)
                    for (sv in subs) {
                        assertEquals("dp=$dp $rowOpt sub height 20 dp", Math.round(20f * dp).toFloat(), sv.height.toFloat(), 1f)
                        assertTrue("dp=$dp $rowOpt sub inside 136 dp header", sv.top >= 0 && sv.bottom <= expected136)
                    }
                    closePop()
                }

                // 2. Sections 64 px rows: large-sub-buttons-grid + rows: 2 -> 136 dp header, 2 rows x 2 columns.
                val gridPop = new(tile("Inside"), options = """"card_layout":"large-sub-buttons-grid","rows":2,"sub_button":{"main":[$threeMain]},""")
                val gs = openPop(gridPop, "sections")
                assertEquals("dp=$dp large-sub-buttons-grid header 136 dp", expected136, gs.header!!.measuredHeight)
                assertEquals("dp=$dp large-sub-buttons-grid close button 64 dp", expected64, gs.closeButton.height)
                val gSubs = gs.header!!.subLayer!!.views.values.toList()
                assertEquals(3, gSubs.size)
                assertEquals("dp=$dp large-sub-buttons-grid 2 rows", 2, gSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp large-sub-buttons-grid 2 columns", 2, gSubs.map { it.left }.distinct().size)
                closePop()

                // 3. Sections 64 px rows: fractional rows: 1.5 -> 100 dp header, 3 rows x 2 columns in large-2-rows; plain large rows: 2 -> 136 dp.
                val fracPop = new(tile("Inside"), options = """"card_layout":"large-2-rows","rows":1.5,"sub_button":{"main":[$fourMain]},""")
                val fs = openPop(fracPop, "sections")
                assertEquals("dp=$dp rows:1.5 header 100 dp", Math.round(100 * dp), fs.header!!.measuredHeight)
                val fSubs = fs.header!!.subLayer!!.views.values.toList()
                assertEquals("dp=$dp rows:1.5 3 rows", 3, fSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp rows:1.5 2 columns", 2, fSubs.map { it.left }.distinct().size)
                closePop()

                val plainLarge = new(tile("Inside"), options = """"card_layout":"large","rows":2,""")
                val pls = openPop(plainLarge, "sections")
                assertEquals("dp=$dp plain large rows:2 header 136 dp", expected136, pls.header!!.measuredHeight)
                assertEquals("dp=$dp plain large close button 64 dp", expected64, pls.closeButton.height)
                closePop()

                // 4. Sections 64 px rows where hui-grid-section sets no --row-size (string "2", grid_options auto, or legacy stack inner rows):
                // header stays 1 row (64 dp) and 4 sub-buttons stay 2x2.
                for (pop in listOf(
                    new(tile("Inside"), options = """"card_layout":"large-2-rows","rows":"2","sub_button":{"main":[$fourMain]},"""),
                    new(tile("Inside"), options = """"card_layout":"large-2-rows","rows":2,"grid_options":{"rows":"auto"},"sub_button":{"main":[$fourMain]},"""),
                    old(tile("Inside"), options = """"card_layout":"large-2-rows","rows":2,"sub_button":{"main":[$fourMain]},"""),
                )) {
                    val s = openPop(pop, "sections")
                    assertEquals("dp=$dp non-inherited stays 64 dp", expected64, s.header!!.measuredHeight)
                    val subs = s.header!!.subLayer!!.views.values.toList()
                    assertEquals("dp=$dp non-inherited 2 rows", 2, subs.map { it.top }.distinct().size)
                    assertEquals("dp=$dp non-inherited 2 columns", 2, subs.map { it.left }.distinct().size)
                    closePop()
                }

                // 5. Sections 48 px rows, 8 px gap: rows: 2 -> 104 dp header, 48 dp close button, 4 rows x 1 column.
                vv.setThemes(
                    ThemeCatalog(
                        "compact",
                        themes = mapOf("compact" to ThemeCatalog.ThemeDefinition(mapOf("ha-section-grid-row-height" to "48px", "ha-section-grid-row-gap" to "8px"))),
                    ),
                )
                val compactPop = new(tile("Inside"), options = """"card_layout":"large-2-rows","rows":2,"sub_button":{"main":[$fourMain]},""")
                val cs = openPop(compactPop, "sections")
                assertEquals("dp=$dp 48px rows:2 header 104 dp", Math.round(104 * dp), cs.header!!.measuredHeight)
                assertEquals("dp=$dp 48px close button 48 dp", Math.round(48 * dp), cs.closeButton.height)
                val cSubs = cs.header!!.subLayer!!.views.values.toList()
                assertEquals("dp=$dp 48px rows:2 4 rows", 4, cSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp 48px rows:2 1 column", 1, cSubs.map { it.left }.distinct().size)
                closePop()

                // 6. Masonry (no hui-grid-section): applyRowSize skips pop-ups, so rows: 2 stays 56 dp (2x2);
                // and renderHeaderButton drops main_layout and bottom.
                vv.setThemes(ThemeCatalog("default", themes = emptyMap()))
                val expected56 = Math.round(56 * dp)
                for (rowOpt in listOf(""""rows":2""", """"grid_options":{"rows":2}""")) {
                    val masonryRows = new(tile("Inside"), options = """"card_layout":"large-2-rows",$rowOpt,"sub_button":{"main":[$fourMain]},""")
                    val mrs = openPop(masonryRows, "masonry")
                    assertEquals("dp=$dp masonry $rowOpt stays 56 dp", expected56, mrs.header!!.measuredHeight)
                    val mrSubs = mrs.header!!.subLayer!!.views.values.toList()
                    assertEquals("dp=$dp masonry $rowOpt 2 rows", 2, mrSubs.map { it.top }.distinct().size)
                    assertEquals("dp=$dp masonry $rowOpt 2 columns", 2, mrSubs.map { it.left }.distinct().size)
                    closePop()
                }

                val mainLayoutPop = new(
                    tile("Inside"),
                    options = """"card_layout":"large-2-rows","sub_button":{"main_layout":"rows","main":[$threeMain],"bottom":[{"entity":"switch.pump","icon":"mdi:water-pump"}]},""",
                )
                val ms = openPop(mainLayoutPop, "masonry")
                assertEquals("dp=$dp masonry header height 56 dp", expected56, ms.header!!.measuredHeight)
                val mSubs = ms.header!!.subLayer!!.views.values.toList()
                assertEquals("dp=$dp bottom dropped, 3 main buttons kept", 3, mSubs.size)
                assertEquals("dp=$dp main_layout dropped -> 2 rows in grid", 2, mSubs.map { it.top }.distinct().size)
                assertEquals("dp=$dp main_layout dropped -> 2 columns in grid", 2, mSubs.map { it.left }.distinct().size)
                for (sv in mSubs) {
                    assertEquals("dp=$dp large-2-rows sub height 20 dp", Math.round(20f * dp).toFloat(), sv.height.toFloat(), 1f)
                    assertTrue("dp=$dp sub inside 56 dp header", sv.top >= 0 && sv.bottom <= expected56)
                }
                closePop()
            }
        } finally {
            metrics.density = saved
        }
    }

    /**
     * `wide/bubble-pop-up-sections-48-grid`: a tile inside a standalone Bubble pop-up inherits `--row-height: 48px`
     * from `.bubble-cards-container` (`pop-up/cards/styles.css:11`) and `hui-grid-section` (`hui-grid-section.ts:229`),
     * so `ha-tile-container`'s `.content` centers icon and labels in 48 dp instead of 56 dp. Legacy pop-ups in masonry
     * have neither grid and keep 56 dp.
     */
    @Test fun popUpTileInheritsRowHeightAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        val threeMain = """{"entity":"light.kitchen","icon":"mdi:lamp"},{"entity":"light.desk","icon":"mdi:desk"},{"entity":"switch.fan","icon":"mdi:fan"}"""
        fun findTile(v: View): TileCardView? {
            if (v is TileCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findTile(v.getChildAt(i))?.let { return it }
            return null
        }
        fun topIn(v: View, ancestor: View): Int = if (v === ancestor) 0 else v.top + topIn(v.parent as View, ancestor)
        fun iconBadgeOf(t: TileCardView): View = TileCardView::class.java.getDeclaredField("iconBadge").apply { isAccessible = true }.get(t) as View
        fun lineSpec(tv: TextView, linePx: Float): TileLineSpec {
            val fm = tv.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, linePx, tv.typeface)
            return TileLineSpec(if (tv.visibility == View.GONE) 0.0 else linePx.toDouble(), above.toDouble(), tv.visibility == View.VISIBLE)
        }
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val w = Math.round(960 * dp)
                val h = Math.round(600 * dp)
                // VitroView caches resources.displayMetrics.density at construction, so build one per density.
                val host = VitroView(activity, store, Color.BLACK).also { v ->
                    v.holdFirstBuildForStatesMs = 0
                    v.useTestSession(haBase = FakeHaServer.BASE, accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) })
                    v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
                    v.onViewLink = { view -> v.popUps.ask(view, url); false }
                    v.popUps.onAddress = { url = it }
                    activity.setContentView(v)
                }
                fun layoutPopUp() {
                    repeat(4) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                        host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                        host.layout(0, 0, w, h)
                    }
                }
                host.setThemes(
                    ThemeCatalog(
                        "compact",
                        themes = mapOf("compact" to ThemeCatalog.ThemeDefinition(mapOf("ha-section-grid-row-height" to "48px", "ha-section-grid-row-gap" to "8px"))),
                    ),
                )
                fun openTile(pop: String, viewType: String): TileCardView {
                    url = url.substringBefore('#')
                    host.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(pop, viewType))), "a")
                    layoutPopUp()
                    url = url.substringBefore('#') + "#kitchen"
                    host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
                    layoutPopUp()
                    return findTile(host.popUps.sheet!!)!!
                }
                fun closePop() {
                    host.popUps.close()
                    layoutPopUp()
                }

                // 1. Standalone pop-up in sections 48 px and in masonry 48 px: tile centers inside 48 dp.
                val standalone = new(tile("Hall lamp"), options = """"card_layout":"large-sub-buttons-grid","sub_button":{"main":[$threeMain]},""")
                for (vt in listOf("sections", "masonry")) {
                    val t = openTile(standalone, vt)
                    assertEquals("dp=$dp $vt standalone tile outer box 48 dp", Math.round(48 * dp), t.height)
                    val ctx = t.cardContext
                    val (pLine, sLine) = tileLinePx(ctx, t.infoStyle)
                    val over = t.containerMarginPx.toDouble()
                    val expected = tileVerticalGeometry(TileVerticalInput(
                        cardFractionY = ExactOrigin.ofY(t),
                        contentTopPx = over,
                        allocatedRowHeightPx = 48.0 * dp - 2.0 * over,
                        vertical = false, fixedInfo = false,
                        primary = lineSpec(t.titleView, pLine),
                        secondary = lineSpec(t.stateView, sLine),
                        svgInsetPx = ExactOrigin.tileSvgInsetAu(ctx).toDouble() / GeckoSnap.perPx(dp),
                        dp = dp,
                        metrics = TileRowMetrics.ha(dp, vertical = false, fixedInfo = false).copy(minRowHeightPx = 48.0 * dp),
                    ))
                    assertEquals("dp=$dp $vt tile svg centered in 48 dp", expected.svgTop, topIn(iconBadgeOf(t), t))
                    assertEquals("dp=$dp $vt tile title centered in 48 dp", expected.primaryBaseline, topIn(t.titleView, t) + t.titleView.drawnBaseline + Math.round(t.titleView.translationY))
                    assertEquals("dp=$dp $vt tile state centered in 48 dp", expected.secondaryBaseline, topIn(t.stateView, t) + t.stateView.drawnBaseline + Math.round(t.stateView.translationY))
                    closePop()
                }

                // 2. Legacy (old) pop-up in masonry: no hui-grid-section and no .bubble-cards-container -> keeps 56 dp.
                val legacy = old(tile("Hall lamp"), options = """"card_layout":"large-sub-buttons-grid","sub_button":{"main":[$threeMain]},""")
                val lt = openTile(legacy, "masonry")
                assertEquals("dp=$dp legacy masonry tile keeps 56 dp", 56f * dp + 2f * lt.containerMarginPx, lt.exactHeightPx, 0.05f)
                closePop()
            }
        } finally {
            metrics.density = saved
            activity.setContentView(vv)
        }
    }

    /**
     * `layout_options.grid_rows` applies only to direct grid cards (sections grid and standalone pop-up grid,
     * `pop-up/cards/create.js:1014,1035`), never to a separator (which sets `--row-size: 0.8` explicitly,
     * `tools/utils.js:1153`) and never to cards nested inside a stack in a section.
     */
    @Test fun bubbleLayoutOptionsGridRowsFollowsDirectGridScopeAndSkipsSeparators() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        fun allBubbles(v: View): List<BubbleCardView> =
            (if (v is BubbleCardView) listOf(v) else emptyList()) +
                ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { allBubbles(g.getChildAt(it)) } } ?: emptyList())
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                val w = Math.round(960 * dp)
                val h = Math.round(600 * dp)
                val host = VitroView(activity, store, Color.BLACK).also { v ->
                    v.holdFirstBuildForStatesMs = 0
                    v.useTestSession(haBase = FakeHaServer.BASE, accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) })
                    v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
                    v.onViewLink = { view -> v.popUps.ask(view, url); false }
                    v.popUps.onAddress = { url = it }
                    activity.setContentView(v)
                }
                fun settleHost() {
                    repeat(4) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                        host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                        host.layout(0, 0, w, h)
                    }
                }

                // 1-3. Sections view (56 px rows, 8 px gap): separator with grid_rows 1, button in vertical-stack with grid_rows 2, direct button with grid_rows 2.
                val sepJson = """{"type":"custom:bubble-card","card_type":"separator","name":"Sep","layout_options":{"grid_rows":1}}"""
                val stackJson = """{"type":"vertical-stack","cards":[{"type":"custom:bubble-card","card_type":"button","entity":"light.kitchen","name":"Stacked","card_layout":"large","layout_options":{"grid_rows":2}}]}"""
                val directJson = """{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","name":"Direct","card_layout":"large","layout_options":{"grid_rows":2}}"""
                url = url.substringBefore('#')
                host.setDashboard(LovelaceParser.parseDashboard(JSONObject(
                    """{"views":[{"path":"a","type":"sections","sections":[{"type":"grid","cards":[$sepJson,$stackJson,$directJson]}]}]}""",
                )), "a")
                settleHost()
                val bubbles = allBubbles(host)
                assertEquals("dp=$dp 3 Bubble cards built in section", 3, bubbles.size)
                assertEquals("dp=$dp separator keeps 0.8 rows (43.2 dp)", Math.round(43.2f * dp), bubbles[0].getChildAt(0).measuredHeight)
                assertEquals("dp=$dp separator exactHeightPx 43.2 dp", 43.2f * dp, bubbles[0].exactHeightPx, 0.05f)
                assertEquals("dp=$dp vertical-stack button ignores grid_rows (56 dp)", Math.round(56f * dp), bubbles[1].getChildAt(0).measuredHeight)
                assertEquals("dp=$dp direct section button uses grid_rows: 2 (120 dp)", Math.round(120f * dp), bubbles[2].getChildAt(0).measuredHeight)

                // 4. Standalone pop-up in a masonry view: direct button with layout_options.grid_rows: 2 (with or without card_layout) draws 120 dp.
                val popBtnLarge = """{"type":"custom:bubble-card","card_type":"button","entity":"light.kitchen","name":"PopLarge","card_layout":"large","layout_options":{"grid_rows":2}}"""
                val popBtnDefault = """{"type":"custom:bubble-card","card_type":"button","entity":"light.desk","name":"PopDefault","layout_options":{"grid_rows":2}}"""
                val pop = new(popBtnLarge, popBtnDefault)
                url = url.substringBefore('#')
                host.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard(pop, "masonry"))), "a")
                settleHost()
                url = url.substringBefore('#') + "#kitchen"
                host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
                settleHost()
                val popBubbles = allBubbles(host.popUps.sheet!!.scroller)
                assertEquals("dp=$dp 2 Bubble cards inside standalone masonry pop-up", 2, popBubbles.size)
                assertEquals("dp=$dp masonry standalone pop-up large button uses grid_rows: 2 (120 dp)", Math.round(120f * dp), popBubbles[0].getChildAt(0).measuredHeight)
                assertEquals("dp=$dp masonry standalone pop-up default-layout button upgrades to large and uses grid_rows: 2 (120 dp)", Math.round(120f * dp), popBubbles[1].getChildAt(0).measuredHeight)
                host.popUps.close()
                settleHost()
            }
        } finally {
            metrics.density = saved
            activity.setContentView(vv)
        }
    }

    /** Pop-up header with `button_type: slider` delegates to `handleButton` (cards/pop-up/create.js:186-210), steps sub-button contrast from the slider fill (sub-button/utils.js:244), and separates horizontal drags from slide-to-close. */
    @Test
    fun popUpHeaderSliderDrawsDragsAndStepsSubButtonsAtEveryPanelDensity() {
        val metrics = activity.resources.displayMetrics
        val saved = metrics.density
        val sent = ArrayList<String>()
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                sent.clear()
                val localStore = EntityStore().apply {
                    putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")))
                    putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
                }
                val popJson = """{
                    "type":"custom:bubble-card","card_type":"pop-up","hash":"#kitchen","name":"Kitchen",
                    "entity":"light.kitchen","button_type":"slider","use_accent_color":true,
                    "tap_to_slide":true,"slider_value_position":"right","allow_light_slider_to_0":true,
                    "sub_button":[{"entity":"switch.fan","icon":"mdi:fan","show_background":true}],
                    "cards":[{"type":"tile","entity":"light.kitchen"}]
                }"""
                val parsed = LovelaceParser.parseCard(JSONObject(popJson))
                assertTrue("dp=$dp pop-up slider header should be native: ${parsed.unsupportedOptions}", parsed.unsupportedOptions.isEmpty())
                val bad = LovelaceParser.parseCard(JSONObject(popJson).put("slider_fill_orientation", "diagonal"))
                assertTrue("dp=$dp invalid slider option on slider pop-up must fall back", bad.unsupportedOptions.isNotEmpty())
                val host = VitroView(activity, localStore, Color.BLACK).also { v ->
                    v.holdFirstBuildForStatesMs = 0
                    v.useTestSession(
                        haBase = FakeHaServer.BASE,
                        accessToken = { FakeHaServer.TOKEN },
                        callService = { d, s, data, _ -> sent += "$d.$s:${data?.optString("entity_id")}:${data?.opt("brightness")}" },
                        haConfig = { JSONObject().put("version", version) },
                    )
                    v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
                    v.onViewLink = { view -> v.popUps.ask(view, url); false }
                    v.popUps.onAddress = { url = it }
                    activity.setContentView(v)
                }
                val wPx = Math.round(450 * dp); val hPx = Math.round(700 * dp)
                fun settle() {
                    repeat(4) {
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                        host.measure(MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY))
                        host.layout(0, 0, wPx, hPx)
                    }
                }
                url = url.substringBefore('#')
                host.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"a","type":"masonry","cards":[$popJson]}]}""")), "a")
                settle()
                url = url.substringBefore('#') + "#kitchen"
                host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
                settle()
                val sheet = requireNotNull(host.popUps.sheet) { "dp=$dp pop-up sheet opened" }
                val header = requireNotNull(sheet.header) { "dp=$dp pop-up header built" }
                val slider = ParityViews.all(header).filterIsInstance<BubbleSliderFrame>().single()
                assertEquals("dp=$dp header height 50 dp", Math.round(50 * dp), header.measuredHeight)
                assertEquals("dp=$dp slider at 50%", 50.2, slider.percentage, 0.5)
                // Sub-button on pop-up slider header gets exact behindOnSlider contrast color (sub-button/utils.js:244) and steps away from it.
                val expectedFill = header.palette.behindOnSlider(localStore["light.kitchen"], header.raw)
                assertEquals("dp=$dp subLayer cardColor equals pop-up slider fill", expectedFill, header.subLayer!!.cardColor)
                val fanBtn = header.subLayer!!.atEnd.single()
                val fanBg = (fanBtn.background as GradientDrawable).color!!.defaultColor
                assertTrue("dp=$dp fan sub-button stepped away from slider fill ($fanBg vs $expectedFill)", fanBg != expectedFill)
                val expectedFanBg = header.palette.subButton(localStore["switch.fan"], header.raw.getJSONArray("sub_button").getJSONObject(0), header.raw, false, expectedFill).background
                assertEquals("dp=$dp fan sub-button got exact stepped color", expectedFanBg, fanBg)

                fun sheetRect(v: View): Rect = Rect(0, 0, v.width, v.height).also { sheet.offsetDescendantRectToMyCoords(v, it) }
                fun dragSheet(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int = 6, stepMs: Long = 15L) {
                    val t0 = SystemClock.uptimeMillis()
                    fun emit(action: Int, x: Float, y: Float, dt: Long) {
                        val ev = MotionEvent.obtain(t0, t0 + dt, action, x, y, 0)
                        try { sheet.dispatchTouchEvent(ev) } finally { ev.recycle() }
                    }
                    emit(MotionEvent.ACTION_DOWN, x0, y0, 0)
                    for (i in 1..steps) {
                        val f = i.toFloat() / steps
                        emit(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, stepMs * i)
                    }
                    emit(MotionEvent.ACTION_UP, x1, y1, stepMs * (steps + 1))
                }

                // 1. Horizontal drag through the sheet slides the header slider without closing pop-up.
                val sr = sheetRect(slider)
                dragSheet(sr.left + sr.width() * 0.25f, sr.exactCenterY(), sr.left + sr.width() * 0.72f, sr.exactCenterY())
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                assertNotNull("dp=$dp pop-up stays open after horizontal slider drag", host.popUps.sheet)
                assertEquals("dp=$dp slider sent brightness", 1, sent.size)
                assertTrue("dp=$dp sent light.turn_on", sent[0].startsWith("light.turn_on:light.kitchen:"))

                // 2. Finding 6: downward drag on tap_to_slide slider body is blocked from slide-to-close (`slide-to-close.js:229-233`).
                dragSheet(sr.exactCenterX(), sr.exactCenterY(), sr.exactCenterX(), sr.exactCenterY() + 300f * dp)
                settle()
                assertNotNull("dp=$dp tap_to_slide header must block downward slide-to-close", host.popUps.sheet)

                // 3. Finding 6: downward drag starting on the header's icon STILL closes the pop-up (`slider/create.js:954`).
                val ir = sheetRect(requireNotNull(header.iconTarget) { "dp=$dp header iconTarget" })
                dragSheet(ir.exactCenterX(), ir.exactCenterY(), ir.exactCenterX(), ir.exactCenterY() + 300f * dp)
                settle()
                assertNull("dp=$dp downward drag from icon closes pop-up", host.popUps.sheet)
            }
        } finally {
            metrics.density = saved
            activity.setContentView(vv)
        }
    }

    /** Finding 5: pop-up styles receive the `:not(...)` confinement guard (`tools/style-processor.js:174-195`), so `.bubble-range-fill` opacity (on/off) and background (off) win without `!important`, while background when on still needs `!important`. */
    @Test
    fun popUpSliderHeaderRangeFillStylesApplyWithoutImportantWhenConfined() {
        val localStore = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180, "rgb_color" to listOf(255, 160, 60), "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb")))
        }
        val host = VitroView(activity, localStore, Color.BLACK).also { v ->
            v.holdFirstBuildForStatesMs = 0
            v.useTestSession(
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> },
                haConfig = { JSONObject().put("version", version) },
            )
            v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
            v.onViewLink = { view -> v.popUps.ask(view, url); false }
            v.popUps.onAddress = { url = it }
            activity.setContentView(v)
        }
        fun openSliderColor(popStyles: String): Int {
            val popJson = JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#k","name":"Kitchen","entity":"light.kitchen","button_type":"slider","cards":[]}""")
                .put("styles", popStyles)
            val dash = JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("path", "a").put("type", "masonry").put("cards", org.json.JSONArray().put(popJson))))
            url = url.substringBefore('#')
            host.setDashboard(LovelaceParser.parseDashboard(dash), "a")
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY))
                host.layout(0, 0, 450, 700)
            }
            url = url.substringBefore('#') + "#k"
            host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY))
                host.layout(0, 0, 450, 700)
            }
            val color = ParityViews.all(host.popUps.sheet!!.header!!).filterIsInstance<BubbleSliderFrame>().single().track.paintedColor
            host.popUps.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            return color
        }
        try {
            // 1. Light ON without !important: opacity wins (0.4 -> alpha 102), background does NOT override `.slider-use-light-color !important`.
            val onNoImp = openSliderColor(".bubble-range-fill { opacity: 0.4; background-color: #112233; }")
            assertEquals("light ON: opacity without !important applies", Math.round(0.4f * 255), Color.alpha(onNoImp))
            assertTrue("light ON: background without !important stays light color", Color.rgb(Color.red(onNoImp), Color.green(onNoImp), Color.blue(onNoImp)) != Color.rgb(0x11, 0x22, 0x33))

            // 2. Light ON with !important: background DOES override.
            val onImp = openSliderColor(".bubble-range-fill { opacity: 0.4; background-color: #112233 !important; }")
            assertEquals("light ON: background with !important applies", Color.argb(Math.round(0.4f * 255), 0x11, 0x22, 0x33), onImp)

            // 3. Light OFF without !important: BOTH opacity and background win by order over `.is-light .bubble-range-fill`.
            localStore.putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Kitchen", "supported_color_modes" to listOf("rgb"))))
            val offNoImp = openSliderColor(".bubble-range-fill { opacity: 0.4; background-color: #112233; }")
            assertEquals("light OFF: both background and opacity apply without !important", Color.argb(Math.round(0.4f * 255), 0x11, 0x22, 0x33), offNoImp)

            // 4. Colored light header contrast color (use_accent_color: false) matches stepped light RGB, not accent.
            localStore.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180, "rgb_color" to listOf(255, 80, 40), "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb")))
            val popJson = JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#k","name":"Kitchen","entity":"light.kitchen","button_type":"slider","sub_button":[{"entity":"light.kitchen","icon":"mdi:lamp","show_background":true}],"cards":[]}""")
            val dash = JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("path", "a").put("type", "masonry").put("cards", org.json.JSONArray().put(popJson))))
            url = url.substringBefore('#')
            host.setDashboard(LovelaceParser.parseDashboard(dash), "a")
            repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150)); host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY)); host.layout(0, 0, 450, 700) }
            url = url.substringBefore('#') + "#k"
            host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
            repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150)); host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY)); host.layout(0, 0, 450, 700) }
            val hdr = host.popUps.sheet!!.header!!
            val expectedLightFill = hdr.palette.behindOnSlider(localStore["light.kitchen"], hdr.raw)
            assertEquals("colored light pop-up slider cardColor matches stepped light RGB", expectedLightFill, hdr.subLayer!!.cardColor)
            val subBg = (hdr.subLayer!!.atEnd.single().background as GradientDrawable).color!!.defaultColor
            assertTrue("same-light sub-button steps away from colored light slider fill", subBg != expectedLightFill)
            host.popUps.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        } finally {
            activity.setContentView(vv)
        }
    }

    /** Defect A: on a pop-up, `.bubble-sub-button-slider .bubble-range-fill.slider-use-light-color` has 3 classes (`sub-button/styles.css:550`), beating the pop-up's 2-class confined `.bubble-range-fill:not(...)` for opacity while on; background while on also needs `!important`, while off takes both without `!important`. */
    @Test
    fun popUpSubButtonLightSlidersKeepOpacityThreeClassRuleAndBackgroundSpecificity() {
        val localStore = EntityStore().apply {
            putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen", "brightness" to 180, "rgb_color" to listOf(255, 160, 60), "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb")))
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 160, "rgb_color" to listOf(255, 80, 40), "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb")))
        }
        val host = VitroView(activity, localStore, Color.BLACK).also { v ->
            v.holdFirstBuildForStatesMs = 0
            v.useTestSession(
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> },
                haConfig = { JSONObject().put("version", version) },
            )
            v.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), bubbleModules = false)
            v.onViewLink = { view -> v.popUps.ask(view, url); false }
            v.popUps.onAddress = { url = it }
            activity.setContentView(v)
        }
        fun openWith(popStyles: String): Triple<Int, Int, Int> {
            val popJson = JSONObject("""{
                "type":"custom:bubble-card","card_type":"pop-up","hash":"#k","name":"Kitchen",
                "entity":"light.kitchen","button_type":"slider",
                "sub_button":[
                    {"sub_button_type":"slider","entity":"light.desk","always_visible":true},
                    {"sub_button_type":"slider","entity":"light.desk","always_visible":false}
                ],
                "cards":[]
            }""").put("styles", popStyles)
            val dash = JSONObject().put("views", org.json.JSONArray().put(JSONObject().put("path", "a").put("type", "masonry").put("cards", org.json.JSONArray().put(popJson))))
            url = url.substringBefore('#')
            host.setDashboard(LovelaceParser.parseDashboard(dash), "a")
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY))
                host.layout(0, 0, 450, 700)
            }
            url = url.substringBefore('#') + "#k"
            host.popUps.follow(host.dashboard!!.views[host.currentViewIndex], url)
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
                host.measure(MeasureSpec.makeMeasureSpec(450, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(700, MeasureSpec.EXACTLY))
                host.layout(0, 0, 450, 700)
            }
            val header = host.popUps.sheet!!.header!!
            val layer = header.subLayer!!
            val headerSlider = ParityViews.all(header).filterIsInstance<BubbleSliderFrame>().first { it.parent !== layer.atEnd[0] }
            val inlineSlider = ParityViews.all(layer.atEnd[0]).filterIsInstance<BubbleSliderFrame>().single()
            assertTrue(layer.atEnd[1].performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val win = requireNotNull(shadowOf(activity.application).latestPopupWindow)
            val openedSlider = ParityViews.all(win.contentView).filterIsInstance<BubbleSliderFrame>().single()
            val result = Triple(headerSlider.track.paintedColor, inlineSlider.track.paintedColor, openedSlider.track.paintedColor)
            win.dismiss()
            host.popUps.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            return result
        }
        try {
            // 1. Light ON without !important: header takes opacity 0.4, inline & opened light sub-sliders keep opacity 1.0 (3-class rule), none take background.
            val (hdrOn, inlineOn, openedOn) = openWith(".bubble-range-fill { opacity: 0.4; background-color: #112233; }")
            assertEquals("header light slider takes opacity 0.4 without !important", Math.round(0.4f * 255), Color.alpha(hdrOn))
            assertEquals("inline light sub-slider keeps opacity 1.0 without !important", 255, Color.alpha(inlineOn))
            assertEquals("opened light sub-slider keeps opacity 1.0 without !important", 255, Color.alpha(openedOn))
            for ((name, c) in listOf("header" to hdrOn, "inline" to inlineOn, "opened" to openedOn)) {
                assertTrue("$name light slider ON ignores background without !important", Color.rgb(Color.red(c), Color.green(c), Color.blue(c)) != Color.rgb(0x11, 0x22, 0x33))
            }

            // 2. Light ON with !important: inline & opened sub-sliders take both opacity and background.
            val (_, inlineImp, openedImp) = openWith(".bubble-range-fill { opacity: 0.4 !important; background-color: #112233 !important; }")
            val expectedImp = Color.argb(Math.round(0.4f * 255), 0x11, 0x22, 0x33)
            assertEquals("inline light sub-slider ON takes !important opacity + background", expectedImp, inlineImp)
            assertEquals("opened light sub-slider ON takes !important opacity + background", expectedImp, openedImp)

            // 3. Light OFF without !important: inline & opened sub-sliders take both opacity and background (confined 2-class beats .is-light .bubble-range-fill).
            localStore.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("rgb"))))
            val (_, inlineOff, openedOff) = openWith(".bubble-range-fill { opacity: 0.4; background-color: #112233; }")
            assertEquals("inline light sub-slider OFF takes opacity + background without !important", expectedImp, inlineOff)
            assertEquals("opened light sub-slider OFF takes opacity + background without !important", expectedImp, openedOff)
        } finally {
            activity.setContentView(vv)
        }
    }

    @Test
    fun rtlPopUpSheetPlacesCloseButtonAndHeaderInLogicalOrder() {
        val savedLocale = HaLocale.current
        HaLocale.set(FrontendLocale(language = "ar"), notify = false)
        try {
            fun openAndMeasure(extra: String): BubblePopUpSheet {
                url = "https://ha.local/lovelace/0"
                val pop = new(tile("Inside"), options = extra)
                vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"0","cards":[$pop]}]}""")), "a")
                repeat(3) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    vv.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
                    vv.layout(0, 0, 1080, 720)
                }
                url = "https://ha.local/lovelace/0#kitchen"
                vv.popUps.follow(vv.dashboard!!.views[0], url)
                repeat(4) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                    vv.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
                    vv.layout(0, 0, 1080, 720)
                }
                return sheet()
            }
            val rtlDefault = openAndMeasure("")
            assertTrue("default RTL puts close button left of header", rtlDefault.closeButton.right < rtlDefault.header!!.left)
            vv.popUps.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

            val rtlButtonsLeft = openAndMeasure(""""buttons_position":"left",""")
            assertTrue("buttons_position: left in RTL puts close button right of header", rtlButtonsLeft.header!!.right < rtlButtonsLeft.closeButton.left)
            vv.popUps.close()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        } finally {
            HaLocale.set(savedLocale, notify = false)
        }
    }
}
