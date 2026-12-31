/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dropBuiltViews
import java.time.Duration
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    private fun old(vararg cards: String) =
        """{"type": "vertical-stack", "cards": [{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen"}, ${cards.joinToString()}]}"""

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
            new(tile("Inside"), options = """"shadow_opacity":1,""") to false,
            new(tile("Inside"), options = """"close_on_click":true,""") to false,
            new(tile("Inside"), options = """"close_on_click":"false",""") to false,
            new(tile("Inside"), options = """"auto_close":100,""") to false,
            new(tile("Inside"), options = """"popup_style":"classic",""") to false,
            new(tile("Inside"), options = """"popup_mode": "centered",""") to false,
            // Sub-buttons at the header's end are drawn, along its bottom not: an empty list there is none.
            new(tile("Inside"), options = """"sub_button": {"main": [{"icon": "mdi:fan"}], "bottom": []},""") to true,
            new(tile("Inside"), options = """"sub_button": {"main": [], "bottom": [{"icon": "mdi:fan"}]},""") to false,
            new(tile("Inside"), options = """"button_type": "slider", "entity": "light.desk",""") to false,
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

        // 2. When the remaining budget cannot fit the shell, skip the slide layer rather than exceeding the limit.
        val blockers = ArrayList<View>()
        for (side in listOf(1024, 512, 256, 128, 64)) {
            val stepBytes = LayerPool.layerBytes(side, side)
            while (budget.limit - budget.used >= stepBytes) {
                val b = View(activity).apply {
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    layout(0, 0, side, side)
                }
                budget.roots += b
                assertTrue(budget.claim(b, side, side))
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
}
