/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.readyAhead
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** A sections page of which only some cards are built ahead: it ends as a page built in one go, and nothing drawn moves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class SectionsPreparationTest {
    /** A card of its own color and height: it draws itself, so a frame shows which cards are there and where. */
    private inner class Block(val key: String, private val css: Float) : View(activity) {
        private val paint = Paint().apply { color = Color.rgb(key.hashCode() and 0x7f or 0x80, key.hashCode() shr 8 and 0xff, key.hashCode() shr 16 and 0xff) }
        var taps = 0

        init {
            setOnClickListener { taps++ }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val own = (css * resources.displayMetrics.density).roundToInt()
            val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else own
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), height)
        }

        override fun onDraw(canvas: Canvas) {
            drawn += key
            canvas.drawRect(1f, 1f, width - 1f, height - 1f, paint)
        }

        fun at(root: View): Rect {
            val xy = IntArray(2).also(::getLocationInWindow)
            val from = IntArray(2).also(root::getLocationInWindow)
            return Rect(xy[0] - from[0], xy[1] - from[1], xy[0] - from[0] + width, xy[1] - from[1] + height)
        }
    }

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val drawn = ArrayList<String>()

    private inner class Page(config: JSONObject, val store: EntityStore = EntityStore(), dock: String? = null) {
        private val window = Robolectric.buildActivity(Activity::class.java).setup().get()
        val owner = VitroView(window, store, Color.BLACK)
        val frames = ArrayDeque<Runnable>()
        val made = LinkedHashMap<String, Block>()
        private var clock = 0L
        private val density = activity.resources.displayMetrics.density
        val width = (1280 * density).roundToInt()
        val height = (800 * density).roundToInt()

        init {
            if (dock == null) owner.useTestSession() else {
                owner.useTestSession(testSession(store = store, pageStorage = { JSONObject().put("dockedSidebar", JSONObject.quote(dock)) }))
                owner.applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", false))
            }
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false) }
            owner.testCards = { card, _ -> nameOf(card)?.let { (key, css) -> Block(key, css).also { made[key] = it } } }
            window.setContentView(owner, FrameLayout.LayoutParams(width, height))
            layout()
            owner.scheduler.sliceClock = { clock += 20L; clock }
            owner.scheduler.postSlice = { task, _ ->
                frames.addLast(task)
                val cancel = { frames.remove(task); Unit }
                cancel
            }
            val home = """{"path":"home","cards":[{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/room"}}]}"""
            val views = JSONArray().put(JSONObject(home)).put(JSONObject(config.toString()).put("path", "room"))
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", views)), "home")
            while (frames.isNotEmpty()) step()
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, width, height)
        }

        /** Lays out and draws: what's on the picture now, by card. */
        fun frame(): Map<String, Rect> {
            layout()
            drawn.clear()
            // Robolectric's ShadowView.setLayerType skips destroyDrawingCache() when a card leaves LAYER_TYPE_HARDWARE,
            // leaving a stale software drawing cache that bypasses Block.onDraw on subsequent software Canvas frames.
            for (card in made.values) {
                card.destroyDrawingCache()
                card.invalidate()
                (card.parent as? View)?.let { p ->
                    p.destroyDrawingCache()
                    p.invalidate()
                }
            }
            owner.draw(Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)))
            return drawn.distinct().filter { it in made }.associateWith { made.getValue(it).at(owner) }
        }

        fun step() {
            frames.removeFirst().run()
            layout()
        }

        fun prepare(slices: Int = Int.MAX_VALUE) {
            idle(IdleViewPreparer.IDLE_DELAY_MS + 300)
            var left = slices
            while (frames.isNotEmpty() && left-- > 0) step()
            if (slices == Int.MAX_VALUE) {
                idle(300)
                while (frames.isNotEmpty()) step()
                assertTrue("prepared", 1 in owner.viewCache.preparedViews && 1 !in owner.viewCache.unfinished)
            }
        }

        fun places(): Map<String, Rect> {
            val scroll = owner.currentScroll()?.scrollY ?: 0
            return made.toSortedMap().mapValues { (_, card) -> card.at(owner).apply { offset(0, scroll) } }
        }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** Cards are named and sized by an option they support, so the page stays native. */
    private fun nameOf(card: CardConfig): Pair<String, Float>? {
        val text = card.raw.optString("content") + card.raw.optString("title")
        if (!text.startsWith("#")) return null
        return text.substringBefore(' ') to text.substringAfter(' ').toFloat()
    }

    private fun ready(name: String, css: Double) = """{"type":"markdown","content":"#$name $css"}"""

    /** A history graph waits for the page to open. Its real height differs from the one planned from the config. */
    private fun late(name: String, css: Double, grid: String = "") =
        """{"type":"history-graph","title":"#$name $css","entities":["sensor.a"]$grid}"""

    /** A web card waits too, and goes by its route: Vitro has no renderer for this type. */
    private fun web(name: String, css: Double, grid: String = "") = """{"type":"custom:acme-card","title":"#$name $css"$grid}"""

    private fun withWebCards(rows: Int = 14) = page(
        section((0 until rows).map { if (it % 4 == 1) web("a$it", 233.3) else ready("a$it", 101.7) }),
        section((0 until rows).map { if (it % 5 == 0) web("b$it", 91.4) else ready("b$it", 77.6) }),
        section((0 until rows).map { if (it % 4 == 3) web("c$it", 305.2, ""","grid_options":{"rows":4}""") else ready("c$it", 120.5) }),
        section((0 until rows).map { if (it % 6 == 0) web("d$it", 180.9) else ready("d$it", 64.0) }, ""","column_span":2"""),
        extra = ""","max_columns":3""",
    )

    private fun section(cards: List<String>, extra: String = "") = """{"type":"grid"$extra,"cards":[${cards.joinToString()}]}"""

    private fun page(vararg sections: String, extra: String = "") = JSONObject("""{"type":"sections"$extra,"sections":[${sections.joinToString()}]}""")

    /** Three columns of cards, every fourth one late, of heights that don't end on whole pixels. */
    private fun mixed(rows: Int = 14) = page(
        section((0 until rows).map { if (it % 4 == 1) late("a$it", 233.3) else ready("a$it", 101.7) }),
        section((0 until rows).map { if (it % 5 == 2) late("b$it", 91.4) else ready("b$it", 77.6) }),
        section((0 until rows).map { if (it % 4 == 3) late("c$it", 305.2, ""","grid_options":{"rows":4}""") else ready("c$it", 120.5) }),
        section((0 until rows).map { if (it % 6 == 0) late("d$it", 180.9) else ready("d$it", 64.0) }, ""","column_span":2"""),
        section(listOf(ready("e0", 88.0), late("e1", 140.0), ready("e2", 90.0))),
        extra = ""","max_columns":3""",
    )

    private fun cold(config: JSONObject, dock: String? = null) = Page(config, dock = dock).apply {
        owner.idlePreparer.stop()
        owner.navigateToView("room")
        layout()
        while (frames.isNotEmpty()) step()
    }

    private fun endsAsACoolOne(config: JSONObject, slices: Int = Int.MAX_VALUE) {
        val expected = cold(config).places()
        val warm = Page(config).apply { prepare(slices) }
        val ahead = warm.made.keys.toSet()
        if (slices == Int.MAX_VALUE) {
            assertTrue("some cards are built, not all: $ahead", ahead.isNotEmpty() && ahead.size < expected.size)
            assertTrue(warm.owner.dashboard!!.views[1].sections.flatMap { it.cards }.filter { nameOf(it)!!.first in ahead }.all(CardConfig::readyAhead))
        }
        val tree = warm.owner.viewCache[1]
        warm.owner.navigateToView("room")
        // From the first frame on: what's drawn stays where it is, and stays drawn.
        val seen = LinkedHashMap<String, Rect>()
        fun look(when_: String) {
            val now = warm.frame()
            for ((key, at) in seen) assertEquals("$when_: card $key", at, now[key])
            seen += now
        }
        look("the first frame")
        val first = seen.size
        assertTrue("the first screen is there", first > 5)
        var n = 0
        while (warm.frames.isNotEmpty()) {
            warm.frames.removeFirst().run()
            look("after ${++n} chunks")
        }
        if (tree != null) assertSame(tree, warm.owner.viewCache[1])
        assertEquals(expected, warm.places())
        assertNull(warm.owner.viewCache.unfinished[1])
        // Down the page: no card is still held back.
        val all = HashSet(seen.keys)
        val scroll = warm.owner.currentScroll()!!
        for (y in 0..scroll.getChildAt(0).height step warm.height / 2) {
            scroll.scrollTo(0, y)
            all += warm.frame().keys
        }
        assertEquals(expected.keys, all.toSortedSet())
    }

    @Test fun atOne() = endsAsACoolOne(mixed())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-213dpi") fun atOneAndAThird() = endsAsACoolOne(mixed())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun atOneAndAHalf() = endsAsACoolOne(mixed())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun atTwo() = endsAsACoolOne(mixed())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-420dpi") fun atTwoAndFiveEighths() = endsAsACoolOne(mixed())
    @Test fun dense() = endsAsACoolOne(mixed().put("dense_section_placement", true))
    @Test fun oneColumn() = endsAsACoolOne(mixed().put("max_columns", 1))

    @Test fun webCardsAtOne() = endsAsACoolOne(withWebCards())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-213dpi") fun webCardsAtOneAndAThird() = endsAsACoolOne(withWebCards())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-hdpi") fun webCardsAtOneAndAHalf() = endsAsACoolOne(withWebCards())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-xhdpi") fun webCardsAtTwo() = endsAsACoolOne(withWebCards())
    @Test @Config(qualifiers = "w1280dp-h800dp-land-420dpi") fun webCardsAtTwoAndFiveEighths() = endsAsACoolOne(withWebCards())

    @Test fun aTapAtAnyPointFinishesThePage() {
        for (slices in listOf(0, 1, 2, 3, 5, 8, 13, 21)) for (page in listOf(mixed(), withWebCards())) endsAsACoolOne(page, slices)
    }

    /** While cards above are still to come, a ready one below isn't drawn, and a tap where it will be does nothing. */
    @Test fun aCardHeldBackIsNeitherDrawnNorTouched() {
        val warm = Page(mixed(30)).apply { prepare() }
        warm.owner.navigateToView("room")
        warm.layout()
        val scroll = warm.owner.currentScroll()!!
        scroll.scrollTo(0, (scroll.getChildAt(0).height - scroll.height) / 2)
        val shown = warm.frame()
        val held = warm.made.values.first { it.key !in shown && it.at(warm.owner).let { r -> r.top > 100 && r.bottom < warm.height - 100 } }
        fun tap() {
            val at = held.at(warm.owner)
            val t = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(t, t + 10, action, at.exactCenterX(), at.exactCenterY(), 0)
                warm.owner.dispatchTouchEvent(e)
                e.recycle()
            }
            idle(100)
        }
        tap()
        assertEquals(0, held.taps)
        while (warm.frames.isNotEmpty()) warm.step()
        scroll.scrollBy(0, held.at(warm.owner).top - 200)
        assertTrue(held.key in warm.frame())
        tap()
        assertEquals(1, held.taps)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    /** The sidebar opens or closes while cards are still to come: the page ends as one opened at that width, with every card once (#4784). */
    @Test fun aSidebarToggleWhileCardsAreHeldBackLosesNone() {
        for ((from, to) in listOf("docked" to "auto", "auto" to "docked")) {
            val expected = cold(mixed(30), to)
            for (chunks in listOf(0, 1, 4)) {
                val case = "$from to $to after $chunks chunks"
                val warm = Page(mixed(30), dock = from).apply { prepare() }
                warm.owner.navigateToView("room")
                warm.layout()
                repeat(chunks) { warm.step() }
                fun grid() = all(warm.owner.viewCache.getValue(1)).filterIsInstance<SectionsViewLayout>().single()
                fun blocks() = all(warm.owner.viewCache.getValue(1)).filterIsInstance<Block>().map { it.key }.toList()
                assertTrue("$case: still filling in", 1 in warm.owner.viewCache.unfinished && blocks().size < expected.made.size)
                val ready = blocks().toSet()
                val scroll = warm.owner.currentScroll()!!
                val drawn = HashSet<String>()
                for (y in 0..scroll.getChildAt(0).height step warm.height / 2) {
                    scroll.scrollTo(0, y)
                    drawn += warm.frame().keys
                }
                assertTrue("$case: ready cards are held back", (ready - drawn).isNotEmpty())
                scroll.scrollTo(0, 0)
                val columns = grid().columnCount

                warm.owner.sidebar.toggle()
                repeat(4) {
                    warm.layout()
                    idle(300)
                    while (warm.frames.isNotEmpty()) warm.step()
                }
                assertNull(case, warm.owner.viewCache.unfinished[1])
                assertEquals(case, if (to == "auto") 2 to 3 else 3 to 2, columns to grid().columnCount)
                assertEquals("$case: every card once", expected.made.keys.sorted(), blocks().sorted())
                assertEquals(case, expected.places(), warm.places())
                val seen = HashSet<String>()
                for (y in 0..warm.owner.currentScroll()!!.getChildAt(0).height step warm.height / 2) {
                    warm.owner.currentScroll()!!.scrollTo(0, y)
                    seen += warm.frame().keys
                }
                assertEquals("$case: none stays hidden", expected.made.keys.toSortedSet(), seen.toSortedSet())
            }
        }
    }

    /** Somebody flings into the part still being filled in: a card that was drawn stays, and none jumps under the finger. */
    @Test fun nothingMovesForSomeoneWhoScrolledAhead() {
        for (at in listOf(0.2, 0.4, 0.6, 0.9)) {
            val warm = Page(mixed(30)).apply { prepare() }
            warm.owner.navigateToView("room")
            warm.layout()
            val scroll = warm.owner.currentScroll()!!
            scroll.scrollTo(0, ((scroll.getChildAt(0).height - scroll.height) * at).toInt())
            val from = scroll.scrollY
            var before = warm.frame()
            var n = 0
            while (warm.frames.isNotEmpty()) {
                warm.frames.removeFirst().run()
                val now = warm.frame()
                assertEquals(from, scroll.scrollY)
                for ((key, place) in before) if (Rect.intersects(place, Rect(0, 0, warm.width, warm.height))) {
                    assertEquals("at $at after ${++n} chunks: card $key", place, now[key])
                }
                before = now
            }
        }
    }

    @Test fun aSectionWithConditionsWaitsAndTheOthersDoNot() {
        val gate = ""","visibility":[{"condition":"state","entity":"light.gate","state":"on"}]"""
        val config = page(section(listOf(ready("a", 80.0), ready("b", 90.0))), section(listOf(ready("c", 80.0)), gate), section(listOf(ready("d", 60.0))), extra = ""","max_columns":2""")
        fun put(page: Page, on: Boolean) = page.store.putLocal(EntityState("light.gate", if (on) "on" else "off", emptyMap()))
        for (before in listOf(false, true)) for (after in listOf(false, true)) {
            val expected = Page(config).apply {
                put(this, after)
                owner.idlePreparer.stop()
                idle(50)
                owner.navigateToView("room")
                while (frames.isNotEmpty()) step()
            }
            val warm = Page(config)
            put(warm, before)
            warm.prepare()
            assertEquals(setOf("#a", "#b", "#d"), warm.made.keys.toSet())
            val tree = warm.owner.viewCache[1]
            put(warm, after)
            idle(50)
            warm.owner.navigateToView("room")
            val first = warm.frame()
            assertSame(tree, warm.owner.viewCache[1])
            assertEquals("from $before to $after", expected.frame(), first)
            while (warm.frames.isNotEmpty()) warm.step()
            assertEquals("from $before to $after", expected.frame(), warm.frame())
        }
    }

    /** One dashboard for phones and panels: only the sections this many columns show are built, and again after a change. */
    @Test fun aSectionForThisManyColumnsIsBuiltAhead() {
        fun only(columns: String) = ""","visibility":[{"condition":"view_columns",$columns}]"""
        val config = page(section(listOf(ready("phone", 80.0)), only(""""max":1""")), section(listOf(ready("panel", 80.0)), only(""""min":2""")), extra = ""","max_columns":3""")
        val warm = Page(config).apply { prepare() }
        assertEquals(setOf("#panel"), warm.made.keys.toSet())
        warm.owner.layoutParams.width = 480
        warm.owner.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(warm.height, View.MeasureSpec.EXACTLY))
        warm.owner.layout(0, 0, 480, warm.height)
        warm.made.clear()
        idle(IdleViewPreparer.IDLE_DELAY_MS + 300)
        repeat(3) {
            while (warm.frames.isNotEmpty()) warm.frames.removeFirst().run()
            idle(300)
        }
        assertEquals(setOf("#phone"), warm.made.keys.toSet())
        assertTrue(1 in warm.owner.viewCache.preparedViews)
    }

    @Test fun theDeferredCardsAskForNoStateBeforeOpening() {
        val warm = Page(page(section(listOf(ready("a", 80.0), late("b", 200.0)))))
        warm.owner.holdFirstBuildForStatesMs = 1_000L
        warm.prepare()
        assertEquals(setOf("#a"), warm.made.keys.toSet())
        assertFalse(warm.owner.idlePreparer.isScheduled)
    }

    private fun VitroView.count(): Int {
        fun views(v: View): Int = 1 + if (v is ViewGroup) (0 until v.childCount).sumOf { views(v.getChildAt(it)) } else 0
        return views(viewCache.getValue(1))
    }

    @Test fun nothingIsLeftOverInTheOpenPage() {
        val cold = cold(mixed())
        val warm = Page(mixed()).apply { prepare() }
        warm.owner.navigateToView("room")
        while (warm.frames.isNotEmpty()) warm.step()
        assertEquals(cold.owner.count(), warm.owner.count())
    }
}
