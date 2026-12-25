/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntitiesScroll
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** The rows of an entities card that's lower than they are scroll inside it, as in Home Assistant (#4194). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w540dp-h800dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntitiesScrollTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val asked = ArrayList<String>()
    private val store = EntityStore().apply {
        for (i in 1..6) putLocal(EntityState("switch.s$i", "off", mapOf("friendly_name" to "Switch $i")))
        putLocal(EntityState("input_number.level", "5", mapOf("friendly_name" to "Level", "min" to 0, "max" to 10, "step" to 1, "mode" to "slider")))
    }

    private fun view(cards: String, type: String = "sections"): VitroView {
        val filler = (1..30).joinToString(",") { """{"type":"markdown","content":"Card $it"}""" }
        val body = if (type == "sections") """"sections":[{"type":"grid","cards":[$cards,$filler]}]""" else """"cards":[$cards]"""
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, openMoreInfo = { asked += "more $it" }, callService = { d, s, _, _ -> asked += "$d.$s" })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"$type","path":"home",$body}]}""")), null)
        }
        activity.setContentView(vv)
        settle(vv)
        return vv
    }

    private fun settle(vv: VitroView) {
        repeat(3) {
            ShadowLooper.idleMainLooper(40, TimeUnit.MILLISECONDS)
            vv.measure(MeasureSpec.makeMeasureSpec(540, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
            vv.layout(0, 0, 540, 800)
        }
    }

    private inline fun <reified T : View> VitroView.all(): List<T> = ParityViews.all(this).filterIsInstance<T>().toList()
    private val VitroView.card get() = all<EntitiesCardView>().first()
    private val VitroView.list get() = ParityViews.all(all<EntitiesScroll>().single()).filterIsInstance<ScrollView>().single()
    private val VitroView.page get() = currentScroll()!!
    /** Where [v] is on the page. A scroller's own `offsetDescendantRectToMyCoords` counts how far it's scrolled too. */
    private fun VitroView.at(v: View): Rect {
        val page = IntArray(2).also(::getLocationInWindow)
        val own = IntArray(2).also(v::getLocationInWindow)
        return Rect(0, 0, v.width, v.height).apply { offset(own[0] - page[0], own[1] - page[1]) }
    }
    private val VitroView.rows get() = ParityViews.all(card).filter { it is EntityRowView || it is EntityRowLayout }.toList()

    /** A finger from ([x], [y]) by ([dx], [dy]), held still at the end so that nothing flies on. */
    private fun VitroView.swipe(x: Int, y: Int, dy: Int, dx: Int = 0) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x + dx * part, y + dy * part, 0)
            dispatchTouchEvent(e)
            e.recycle()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..10) send(MotionEvent.ACTION_MOVE, i / 10f)
        repeat(12) { send(MotionEvent.ACTION_MOVE, 1f) }
        send(MotionEvent.ACTION_UP, 1f)
        settle(this)
    }

    private fun VitroView.swipeRows(dy: Int) = at(list).let { swipe(it.left + 60, it.top + 30, dy) }
    private fun VitroView.tap(v: View) = at(v).let { swipe(it.centerX(), it.centerY(), 0) }

    private fun low(more: String = "", rows: String = "4") =
        """{"type":"entities","title":"Kitchen","grid_options":{"columns":12,"rows":$rows},"entities":[$SIX]$more}"""

    @Test
    fun theLastRowCanBeReachedAndSwitched() {
        val vv = view(low())
        val end = vv.list.getChildAt(0).height - vv.list.height
        assertTrue("the rows don't fit: $end", end > 60)
        assertTrue("the last one is past the card", vv.at(vv.rows.last()).top > vv.at(vv.card).bottom)
        repeat(8) { if (vv.list.scrollY < end) vv.swipeRows(-(end - vv.list.scrollY).coerceAtMost(120) - 30) }
        assertEquals("the list first", end, vv.list.scrollY)
        val last = vv.all<HaSwitchView>().last()
        assertTrue(vv.at(vv.card).contains(vv.at(last)))
        assertEquals("a swipe is no tap", emptyList<String>(), asked)
        vv.tap(last)
        assertEquals(listOf("switch.turn_on"), asked)
    }

    @Test
    fun thePageMovesOnceTheListIsAtItsEnd() {
        val vv = view(low())
        vv.swipeRows(-100)
        assertTrue(vv.list.scrollY > 0)
        assertEquals("the page waits", 0, vv.page.scrollY)
        repeat(4) { vv.swipeRows(-100) }
        assertEquals(vv.list.getChildAt(0).height - vv.list.height, vv.list.scrollY)
        assertTrue("then the page", vv.page.scrollY > 0)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aCardWithRoomForItsRowsLeavesTheSwipeToThePage() {
        val vv = view(low(rows = "9"))
        assertTrue(vv.list.getChildAt(0).height <= vv.list.height)
        vv.swipeRows(-100)
        assertEquals(0, vv.list.scrollY)
        assertTrue(vv.page.scrollY > 0)
        assertEquals(emptyList<String>(), asked)
    }

    /** With room for every row the scroller changes nothing: not a px of the card, and the page has the swipe from its first move. */
    @Config(qualifiers = "w540dp-h800dp-port-hdpi")
    @Test
    fun aCardWithRoomForItsRowsLooksAsWithoutAScroller() {
        val inside = """"entities":[{"entity":"input_number.level"},{"entity":"switch.s1","secondary_info":"last-changed"},{"type":"divider"},"switch.s2"]"""
        for (title in listOf("", """"title":"Kitchen",""")) {
            fun drawn(options: String): Bitmap {
                val vv = view("""{"type":"entities",$title$inside$options}""")
                assertEquals(if (options.isEmpty()) 0 else 1, vv.all<EntitiesScroll>().size)
                return Bitmap.createBitmap(vv.card.width, vv.card.height, Bitmap.Config.ARGB_8888).also { vv.card.draw(Canvas(it)) }
            }
            val plain = drawn("")
            val roomy = drawn(""","grid_options":{"columns":12,"rows":7}""")
            assertTrue("it's the taller one", roomy.height > plain.height)
            // Down to where the lower card's round corners begin.
            val rows = plain.height - 24
            fun pixels(b: Bitmap) = IntArray(b.width * rows).also { b.getPixels(it, 0, b.width, 0, 0, b.width, rows) }
            assertTrue("something is drawn", pixels(plain).distinct().size > 20)
            assertArrayEquals(title, pixels(plain), pixels(roomy))
        }
        val vv = view("""{"type":"entities",$inside,"grid_options":{"columns":12,"rows":7}}""")
        val row = vv.at(vv.rows.last())
        val moved = ArrayList<Int>()
        vv.page.setOnScrollChangeListener { _, _, y, _, _ -> moved += y }
        vv.swipe(row.left + 60, row.centerY(), dy = -90)
        assertTrue("the page follows the finger: $moved", moved.size > 3)
        assertEquals(0, vv.list.scrollY)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun onlyACardWithAHeightOfItsOwnHasAScroller() {
        for (options in listOf("", ""","grid_options":{"columns":12}""", ""","grid_options":{"rows":"auto"}""", ""","card_mod":{"style":"ha-card { height: auto; }"}"""))
            assertEquals(options, 0, view("""{"type":"entities","entities":[$SIX]$options}""").all<EntitiesScroll>().size)
        for (options in listOf(""","grid_options":{"rows":3}""", ""","layout_options":{"grid_rows":3}""", ""","card_mod":{"style":"ha-card { height: 200px !important; }"}"""))
            assertEquals(options, 1, view("""{"type":"entities","entities":[$SIX]$options}""").all<EntitiesScroll>().size)
        assertEquals("a masonry view has no such rows", 0, view(low(), "masonry").all<EntitiesScroll>().size)
    }

    @Test
    fun theTitleAndTheFooterStay() {
        val vv = view(low(""","footer":{"type":"buttons","entities":["switch.s1"]}"""))
        val title = vv.all<TextView>().first { it.text.toString() == "Kitchen" }
        val scroll = vv.all<EntitiesScroll>().single()
        val footer = (scroll.parent as ViewGroup).let { it.getChildAt(it.childCount - 1) }
        assertTrue("the footer is at the card's end", vv.at(footer).bottom in vv.at(vv.card).bottom - 2..vv.at(vv.card).bottom)
        val before = vv.at(title) to vv.at(footer)
        vv.swipeRows(-90)
        assertTrue(vv.list.scrollY > 0)
        assertEquals(before, vv.at(title) to vv.at(footer))
    }

    @Test
    fun aSliderInTheListStillSlides() {
        val vv = view("""{"type":"entities","grid_options":{"columns":12,"rows":3},"entities":["input_number.level",$SIX]}""")
        val at = vv.at(vv.all<HaRowSlider>().single())
        vv.swipe(at.centerX(), at.centerY(), dy = 0, dx = at.width() / 3)
        assertEquals(listOf("input_number.set_value"), asked)
        assertEquals(0, vv.list.scrollY)
    }

    /** With the list and the page both at their end nothing can move: the swipe is still none on the switch it began on. */
    @Test
    fun aSwipeThatMovesNothingIsNoTap() {
        val vv = view("""{"type":"entities","entities":[$SIX],"card_mod":{"style":"ha-card { height: 200px !important; }"}}""", "panel")
        repeat(5) { vv.swipeRows(-100) }
        val end = vv.list.scrollY
        assertEquals(vv.list.getChildAt(0).height - vv.list.height, end)
        val switch = vv.at(vv.all<HaSwitchView>().last())
        // As short as a swipe can be, so that the finger is still on the switch, or just off it, as it's lifted.
        vv.swipe(switch.centerX(), switch.bottom - 2, dy = -(ViewConfiguration.get(activity).scaledTouchSlop + 6))
        assertEquals(emptyList<String>(), asked)
        val row = vv.at(vv.rows.last())
        vv.swipe(row.left + 60, row.bottom - 4, dy = -30)
        assertEquals(end, vv.list.scrollY)
        assertEquals(emptyList<String>(), asked)
    }

    /** In Hebrew, which alone turns the page round on a panel (`pageRtl`). */
    @Test
    fun aRightToLeftPageScrollsTheSame() {
        val before = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"))
        try {
            val vv = view(low())
            val switches = vv.all<HaSwitchView>()
            assertTrue("the switches are on the left", switches.all { vv.at(it).centerX() < 270 })
            vv.swipeRows(-90)
            assertTrue(vv.list.scrollY > 0)
            assertEquals(0, vv.page.scrollY)
            assertEquals("nothing moves sideways", 0, vv.list.scrollX)
            vv.tap(vv.all<HaSwitchView>()[3])
            assertEquals(listOf("switch.turn_on"), asked)
        } finally {
            HaLocale.set(before)
        }
    }

    /** The slot's card is a stack, a condition or a filter: the card in it is as low, and its own config says nothing of it. */
    @Test
    fun aCardInALowStackOrConditionScrollsToo() {
        val slot = """"grid_options":{"columns":12,"rows":3}"""
        val card = """{"type":"entities","entities":[$SIX]}"""
        for (outer in listOf(
            """{"type":"horizontal-stack",$slot,"cards":[$card,{"type":"markdown","content":"Beside"}]}""",
            """{"type":"vertical-stack",$slot,"cards":[$card]}""",
            """{"type":"horizontal-stack",$slot,"cards":[{"type":"vertical-stack","cards":[$card]}]}""",
            """{"type":"grid","columns":1,"square":false,$slot,"cards":[$card]}""",
            """{"type":"conditional","conditions":[{"entity":"switch.s1","state":"off"}],$slot,"card":$card}""",
            """{"type":"entity-filter",$slot,"entities":[$SIX],"conditions":[{"condition":"state","state":"off"}]}""",
            """{"type":"custom:auto-entities",$slot,"card":{"type":"entities"},"filter":{"include":[{"domain":"switch"}]}}""",
            """{"type":"entities",$slot,"theme":"night","entities":[$SIX]}""",
        )) {
            asked.clear()
            store.putLocal(EntityState("switch.s6", "off", mapOf("friendly_name" to "Switch 6")))
            val vv = view(outer)
            assertTrue("$outer is low", vv.list.getChildAt(0).height > vv.list.height)
            vv.swipeRows(-80)
            assertTrue(outer, vv.list.scrollY > 0)
            assertEquals(outer, 0, vv.page.scrollY)
            repeat(4) { if (vv.list.scrollY < vv.list.getChildAt(0).height - vv.list.height) vv.swipeRows(-80) }
            vv.tap(vv.all<HaSwitchView>().last())
            assertEquals(outer, listOf("switch.turn_on"), asked)
        }
        assertEquals("the same without a set number of rows", 0, view("""{"type":"horizontal-stack","cards":[$card]}""").all<EntitiesScroll>().size)
    }

    /** Measured on Home Assistant's page: `:host` sets a stack's height, and the card in it scrolls its rows (2026.12). */
    @Test
    fun aCardInAPanelsStackWithACardModHeightScrollsToo() {
        fun mod(height: String) = """"card_mod":{"style":":host { height: $height; }"}"""
        val card = """{"type":"entities","entities":[$SIX]}"""
        fun outers(mod: String) = listOf(
            """{"type":"horizontal-stack",$mod,"cards":[$card,{"type":"markdown","content":"Beside"}]}""",
            """{"type":"custom:auto-entities",$mod,"card":{"type":"entities"},"filter":{"include":[{"domain":"switch"}]}}""",
        )
        for (outer in outers(mod("200px !important")) + outers(mod("25% !important"))) {
            asked.clear()
            store.putLocal(EntityState("switch.s6", "off", mapOf("friendly_name" to "Switch 6")))
            val vv = view(outer, "panel")
            assertEquals(outer, 200, vv.at(vv.card).height())
            repeat(4) { if (vv.list.scrollY < vv.list.getChildAt(0).height - vv.list.height) vv.swipeRows(-80) }
            vv.tap(vv.all<HaSwitchView>().last())
            assertEquals(outer, listOf("switch.turn_on"), asked)
        }
        // No height that counts: the card is as tall as its rows, or as the view.
        for (free in listOf("200px", "auto !important")) for (outer in outers(mod(free))) {
            val vv = view(outer, "panel")
            assertEquals(outer, 0, vv.all<EntitiesScroll>().size)
            assertTrue(outer, vv.at(vv.rows.last()).bottom <= vv.at(vv.card).bottom)
        }
    }

    /** Measured there too: in a vertical stack and a grid card the cards keep their own heights, and the page scrolls. */
    @Test
    fun aPanelsVerticalStackKeepsItsCardsWhateverItsHeight() {
        val card = """{"type":"entities","entities":[$SIX]}"""
        val cards = "$card,$card,$card,{\"type\":\"markdown\",\"content\":\"The last one\"}"
        for (height in listOf("100% !important", "200px !important")) {
            val mod = """"card_mod":{"style":":host { height: $height; }"}"""
            for (outer in listOf(
                """{"type":"vertical-stack",$mod,"cards":[$cards]}""",
                """{"type":"grid","columns":1,"square":false,$mod,"cards":[$cards]}""",
                """{"type":"horizontal-stack",$mod,"cards":[{"type":"vertical-stack","cards":[$cards]}]}""",
            )) {
                val vv = view(outer, "panel")
                assertEquals(outer, 0, vv.all<EntitiesScroll>().size)
                assertEquals(outer, listOf(314, 314, 314), vv.all<EntitiesCardView>().map { it.height })
                val page = vv.all<ScrollView>().first()
                page.scrollTo(0, 100_000)
                val last = vv.at(vv.all<TextView>().single { it.text.toString() == "The last one" })
                assertTrue("$outer: the page scrolls to the last card: $last", page.scrollY > 0 && last.height() > 10 && last.bottom <= 800)
            }
        }
    }

    /** In a section Vitro leaves such a stack its own height, so every row is there without scrolling. */
    @Test
    fun aStackWithACardModHeightInASectionShowsEveryRow() {
        val card = """{"type":"entities","entities":[$SIX]}"""
        for (type in listOf("horizontal-stack", "vertical-stack")) {
            val vv = view("""{"type":"$type","card_mod":{"style":":host { height: 200px !important; }"},"cards":[$card]}""")
            assertEquals(0, vv.all<EntitiesScroll>().size)
            assertTrue(vv.at(vv.rows.last()).bottom <= vv.at(vv.card).bottom)
        }
    }

    /** A title's 64.8 px at 1.5x and rows of 44.8: each row where it is in a card without a scroller. */
    @Config(qualifiers = "w540dp-h800dp-port-hdpi")
    @Test
    fun atRestEveryRowIsWhereItWas() {
        val rows = """{"entity":"switch.s1","secondary_info":"last-changed"},{"type":"divider"},"switch.s2",{"type":"section","label":"More"},{"entity":"switch.s3","secondary_info":"last-changed"},"switch.s4""""
        fun tops(more: String): List<Int> {
            val vv = view("""{"type":"entities","title":"Kitchen","entities":[$rows]$more}""")
            assertEquals(if (more.isEmpty()) 0 else 1, vv.all<EntitiesScroll>().size)
            val col = vv.rows.first().parent as ViewGroup
            return (0 until col.childCount).map { col.getChildAt(it) }.filter { !(it is ViewGroup && ParityViews.all(it).any { t -> (t as? TextView)?.text?.toString() == "Kitchen" }) }
                .map { vv.at(it).top - vv.at(vv.card).top }
        }
        assertEquals(tops(""), tops(""","grid_options":{"columns":12,"rows":12}"""))
    }

    /** A row that goes shortens the list: it isn't left scrolled past its end. */
    @Test
    fun aRowThatGoesPullsTheListBack() {
        val hidden = """{"type":"conditional","conditions":[{"entity":"switch.s1","state":"off"}],"row":{"entity":"switch.s2"}}"""
        val vv = view("""{"type":"entities","grid_options":{"columns":12,"rows":4},"entities":[$SIX,$hidden]}""")
        repeat(5) { vv.swipeRows(-100) }
        val before = vv.list.scrollY
        store.putLocal(EntityState("switch.s1", "on", mapOf("friendly_name" to "Switch 1")))
        settle(vv)
        val end = vv.list.getChildAt(0).height - vv.list.height
        assertEquals("a row and its gap less, as far as there's still something to scroll", (before - 48).coerceAtLeast(0), end.coerceAtLeast(0))
        assertEquals(end.coerceAtLeast(0), vv.list.scrollY)
    }

    private companion object {
        val SIX = (1..6).joinToString(",") { "\"switch.s$it\"" }
    }
}
