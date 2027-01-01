/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.OwnHeightSlot
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.dashboardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Cards of a fixed height that nobody sees wait for their layout at the sidebar's new width (#4784). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h500dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OffscreenMeasureTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** From dark to light: a flat one would be in full color. */
    private val photo: String by lazy {
        val pixels = Bitmap.createBitmap(IntArray(1920 * 1080) { (it / 1920 / 5).let { c -> Color.rgb(c, c, 40) } }, 1920, 1080, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { pixels.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private inner class Page(private val activity: Activity, dock: String, rtl: Boolean = false, picture: Boolean = false, late: String? = null, last: JSONObject? = null) {
        val store = EntityStore()
        private val density = activity.resources.displayMetrics.density
        private val width = Math.round(1280 * density)
        private val height = Math.round(500 * density)
        val owner: VitroView

        /** Layouts asked of the window, less [SurfaceRecovery]'s: it asks as no frame is ever drawn here. */
        var asked = 0
        private val window = object : FrameLayout(activity) {
            override fun requestLayout() {
                super.requestLayout()
                if (Throwable().stackTrace.none { it.className.endsWith("SurfaceRecovery") }) asked++
            }
        }

        init {
            val sections = JSONArray()
            repeat(9) { i ->
                val cards = JSONArray().put(JSONObject().put("type", "heading").put("heading", "Room $i"))
                repeat(12) { j ->
                    val id = "light.room_${i}_$j"
                    if (id != late) store.putLocal(EntityState(id, if (j % 2 == 0) "on" else "off", mapOf("friendly_name" to "A lamp with a long name $j")))
                    val rows: Any = if (j == 3) 1.3 else if (j == 7) 2 else 1
                    cards.put(JSONObject().put("type", "tile").put("entity", id).put("grid_options", JSONObject().put("columns", if (j % 5 == 0) 12 else 6).put("rows", rows)))
                }
                if (picture && i == 8) cards.put(JSONObject().put("type", "picture").put("image", photo).put("grid_options", JSONObject().put("columns", 12).put("rows", 4)))
                if (last != null && i == 8) cards.put(last)
                sections.put(JSONObject().put("type", "grid").put("cards", cards))
            }
            store.putLocal(EntityState("light.last", "off", mapOf("friendly_name" to "The last one", "supported_color_modes" to listOf("brightness"))))
            store.putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C")))
            val room = JSONObject().put("title", "Rooms").put("type", "sections").put("max_columns", 4).put("sections", sections)
            val other = JSONObject().put("title", "Other").put("cards", JSONArray())
            if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
                if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
                useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }, pageStorage = { JSONObject().put("dockedSidebar", JSONObject.quote(dock)) }))
                applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", false))
                if (late != null) holdFirstBuildForStatesMs = 1_000
            }
            window.addView(owner, ViewGroup.LayoutParams(width, height))
            activity.setContentView(window, ViewGroup.LayoutParams(width, height))
            pass()
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(room).put(other))), null)
            settle()
        }

        fun pass() {
            owner.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            owner.layout(0, 0, width, height)
        }

        fun settle() = repeat(4) {
            go()
            pass()
            ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 300, TimeUnit.MILLISECONDS)
        }

        val cull get() = (scroll as ViewportCull.Scroller).cull!!
        fun go() = cull.follow(false)

        /** The cell of a section's grid [card] is in, and whether it waits. */
        fun cell(card: View) = generateSequence(card) { it.parent as? View }.first { it.parent is HaGridLayout }
        fun waits(card: View) = cell(card).let { (it.layoutParams as HaGridLayout.LayoutParams).waitingSpec != null }
        val waiting get() = cards.count { waits(it) }

        /** The slide and the layouts of a toggle. None of the cards that wait has its turn until [go]. */
        fun toggle() {
            cull.follow(true)
            owner.sidebar.toggle()
            pass()
            ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
            repeat(2) {
                pass()
                ShadowLooper.idleMainLooper()
            }
        }

        val frame get() = all(owner.viewCache.getValue(0)).filterIsInstance<SectionsViewLayout>().single()
        val cards get() = all(frame).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }
        val scroll get() = all(owner).filterIsInstance<ScrollView>().first { it.getChildAt(0) === frame }

        fun at(v: View) = Rect(0, 0, v.width, v.height).also { frame.offsetDescendantRectToMyCoords(v, it) }

        /** Where everything in [card] is. */
        fun places(card: View) = all(card).filter { it.visibility != View.GONE }.map { it.javaClass.simpleName to at(it) }

        fun wrong(fresh: Page) = cards.indices.filter { places(cards[it]) != fresh.places(fresh.cards[it]) }

        /** Frames 16 ms apart, and a clock on which each card's layout takes [ms]. For one pair of pages a test: the frames stay so. */
        fun slowly(ms: Double) {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            cull.nanos = { (cards.sumOf { it.layouts } * ms * 1_000_000).toLong() }
        }

        fun picture(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
    }

    private fun pages(from: String, rtl: Boolean = false, picture: Boolean = false, late: String? = null, last: JSONObject? = null, check: (Page, Page) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            Robolectric.buildActivity(Activity::class.java).setup().use { b ->
                check(Page(a.get(), from, rtl, picture, late, last), Page(b.get(), if (from == "auto") "docked" else "auto", rtl, picture, late, last))
            }
        }
    }

    private fun waitsAndCatchesUp(rtl: Boolean = false) {
        for (from in listOf("docked", "auto")) pages(from, rtl) { page, fresh ->
            val before = page.cards.map { it.layouts }
            page.toggle()
            val waited = page.cards.indices.filter { page.cards[it].layouts == before[it] }
            assertTrue("$from: most of the cards wait, ${waited.size} do", waited.size > page.cards.size / 3)
            for (i in waited) {
                val (now, end) = page.at(page.cards[i]) to fresh.at(fresh.cards[i])
                assertTrue("$from: card $i is at its height already: $now, $end", Math.abs(now.top - end.top) <= 1 && Math.abs(now.bottom - end.bottom) <= 1)
            }
            page.settle()
            for (i in page.cards.indices) assertEquals("$from: card $i", fresh.places(fresh.cards[i]), page.places(page.cards[i]))
        }
    }

    @Test fun cardsOffTheScreenWaitAndCatchUp() = waitsAndCatchesUp()
    @Test fun inARightToLeftPage() = waitsAndCatchesUp(rtl = true)
    @Test @Config(qualifiers = "w1280dp-h500dp-hdpi") fun atOneAndAHalf() = waitsAndCatchesUp()
    @Test @Config(qualifiers = "w1280dp-h500dp-420dpi") fun atTwoAndFiveEighths() = waitsAndCatchesUp()

    @Test
    fun whoeverScrollsAtOnceSeesThemRight() = pages("docked") { page, fresh ->
        page.toggle()
        val end = page.scroll.getChildAt(0).height - page.scroll.height
        assertEquals(end, fresh.scroll.getChildAt(0).height - fresh.scroll.height)
        // A jump to the end, then back up in steps.
        for (y in listOf(end) + (end downTo 0 step 170)) {
            page.scroll.scrollTo(0, y)
            fresh.scroll.scrollTo(0, y)
            assertTrue("at $y", fresh.picture().sameAs(page.picture()))
        }
    }

    @Test
    fun aStateThatChangesMeanwhileIsShown() = pages("docked") { page, fresh ->
        page.toggle()
        for (p in listOf(page, fresh)) p.store.putLocal(EntityState("light.room_8_4", "on", mapOf("friendly_name" to "Renamed", "brightness" to 120)))
        page.settle()
        fresh.settle()
        for (i in page.cards.indices) assertEquals("card $i", fresh.places(fresh.cards[i]), page.places(page.cards[i]))
        for (p in listOf(page, fresh)) p.scroll.scrollTo(0, 100_000)
        assertTrue(fresh.picture().sameAs(page.picture()))
    }

    @Test
    fun aPageLeftWhileTheyWaitIsRightOnReturn() = pages("docked") { page, fresh ->
        page.toggle()
        page.go()
        page.owner.renderView(1, forceRebuild = false)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        page.owner.renderView(0, forceRebuild = false)
        page.settle()
        for (i in page.cards.indices) assertEquals("card $i", fresh.places(fresh.cards[i]), page.places(page.cards[i]))
    }

    /** Cards that get their layout by scrolling, outside a layout of the page: what looks after one still gets its turn, once. */
    @Test
    fun oneLayoutFollowsWhenScrollingFinishesThem() = pages("docked") { page, _ ->
        page.toggle()
        val end = page.scroll.getChildAt(0).height - page.scroll.height
        page.asked = 0
        page.go()
        for (y in 1..end step 100) {
            page.scroll.scrollTo(0, y)
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        }
        assertEquals("none while it scrolls", 0, page.asked)
        ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 300, TimeUnit.MILLISECONDS)
        assertEquals("one for all of them", 1, page.asked)
        ShadowLooper.idleMainLooper(3_000, TimeUnit.MILLISECONDS)
        assertEquals("and no more", 1, page.asked)
    }

    @Test
    fun aPictureScrolledToAtOnceIsAsLargeAsOnAFreshPage() = pages("docked", picture = true) { page, fresh ->
        fun Page.img(): ImageView? =
            all(frame).filterIsInstance<PictureCardView>().singleOrNull()?.let { card ->
                all(card).filterIsInstance<ImageView>().firstOrNull { it.drawable != null || it.width == card.width }
            }
        fun Page.shown(): Pair<Int, Int>? = (img()?.drawable as? BitmapDrawable)?.bitmap?.let { it.width to it.height }
        fun Page.describe(): String {
            val card = all(frame).filterIsInstance<PictureCardView>().singleOrNull() ?: return "no PictureCardView"
            val iv = all(card).filterIsInstance<ImageView>().firstOrNull { it.drawable != null || it.width == card.width }
                ?: return "no matching ImageView (card.width=${card.width}, imageViews=${all(card).filterIsInstance<ImageView>().map { "${it.width}x${it.height}:${it.drawable?.javaClass?.simpleName}" }})"
            val bmp = (iv.drawable as? BitmapDrawable)?.bitmap
                ?: return "ImageView has no BitmapDrawable (drawable=${iv.drawable?.javaClass?.simpleName}, size=${iv.width}x${iv.height})"
            return "${bmp.width}x${bmp.height} (at ${at(iv)})"
        }
        page.toggle()
        for (p in listOf(page, fresh)) p.scroll.scrollTo(0, 100_000)
        val until = System.currentTimeMillis() + 10_000
        while ((page.shown() == null || page.shown() != fresh.shown()) && System.currentTimeMillis() < until) {
            for (p in listOf(page, fresh)) {
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                p.pass()
            }
            Thread.sleep(10)
        }
        val freshImg = fresh.img()
        val pageImg = page.img()
        val freshShown = fresh.shown()
        val pageShown = page.shown()
        assertTrue(
            "picture did not load on both pages within 10 s (fresh=${fresh.describe()}, page=${page.describe()})",
            freshShown != null && pageShown != null && freshImg != null && pageImg != null,
        )
        assertEquals("picture size mismatch (fresh=${fresh.describe()}, page=${page.describe()})", freshShown, pageShown)
        assertEquals(fresh.at(freshImg!!), page.at(pageImg!!))
    }

    /** Numbers that change several times a second lay the page out again and again. The cards don't wait for that to end. */
    @Test
    fun aPageThatNeverRestsCatchesUpToo() = pages("docked") { page, fresh ->
        page.toggle()
        page.go()
        repeat(16) {
            page.cards.first().requestLayout()
            page.pass()
            ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        }
        for (i in page.cards.indices) assertEquals("card $i", fresh.at(fresh.cards[i]), page.at(page.cards[i]))
    }

    /** A held-back card isn't drawn, and nothing lays the page out as it's let go ([HaGridLayout.holdBack]). */
    private fun heldBack(rest: Boolean) = pages("docked") { page, fresh ->
        page.toggle()
        val card = page.cards.last()
        val grid = generateSequence<View>(card) { it.parent as? View }.filterIsInstance<HaGridLayout>().first()
        val cell = generateSequence<View>(card) { it.parent as? View }.first { it.parent === grid }
        assertTrue("it waits", (cell.layoutParams as HaGridLayout.LayoutParams).waitingSpec != null)
        grid.holdBack(cell, true)
        if (rest) page.go()
        if (rest) ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 300, TimeUnit.MILLISECONDS)
        for (p in listOf(page, fresh)) p.scroll.scrollTo(0, 100_000)
        page.picture()
        page.asked = 0
        grid.holdBack(cell, false)
        assertTrue("held back till now, rest=$rest", fresh.picture().sameAs(page.picture()))
        assertEquals("rest=$rest", fresh.places(fresh.cards.last()), page.places(card))
        assertEquals("no layout was needed", 0, page.asked)
    }

    @Test fun aHeldBackCardIsRightAsItsLetGoAtOnce() = heldBack(rest = false)
    @Test fun aHeldBackCardIsRightAsItsLetGoLater() = heldBack(rest = true)

    /** Home Assistant 2027.1's loading slot: the card's first state comes while it waits, or after. */
    private fun loadingSlot(rest: Boolean) = pages("docked", late = "light.room_8_4") { page, fresh ->
        fun Page.slow() = cards.first { (it as TileCardView).config.entity == "light.room_8_4" }
        page.toggle()
        assertTrue("its place is kept", page.slow().loadingSlot != null && fresh.slow().loadingSlot != null)
        if (rest) page.go()
        if (rest) ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 300, TimeUnit.MILLISECONDS)
        for (p in listOf(page, fresh)) {
            p.store.putLocal(EntityState("light.room_8_4", "on", mapOf("friendly_name" to "A lamp that came late")))
            p.scroll.scrollTo(0, 100_000)
            ShadowLooper.idleMainLooper()
        }
        assertTrue(page.slow().loadingSlot == null)
        assertTrue("as it came, rest=$rest", fresh.picture().sameAs(page.picture()))
        for (p in listOf(page, fresh)) p.settle()
        for (i in page.cards.indices) assertEquals("card $i, rest=$rest", fresh.places(fresh.cards[i]), page.places(page.cards[i]))
    }

    @Test fun aCardWhoseFirstStateComesWhileItWaits() = loadingSlot(rest = false)
    @Test fun aCardWhoseFirstStateComesAfterItWaited() = loadingSlot(rest = true)

    /** A card higher than its slot shows past it, where the slot's edges don't tell the culling: it never waits. */
    @Test
    fun aCardThatRunsPastItsSlotIsSeenWhole() {
        val clock = JSONObject().put("type", "custom:clock-weather-card").put("entity", "weather.home").put("grid_options", JSONObject().put("columns", 12).put("rows", 1))
        pages("docked", last = clock) { page, fresh ->
            fun Page.slot() = all(frame).filterIsInstance<OwnHeightSlot>().single()
            page.toggle()
            assertTrue("it runs past its slot", page.slot().runsPastSlotPx > 0)
            assertTrue("it doesn't wait", !page.waits(page.slot()))
            assertTrue("others do", page.waiting > 0)
            assertEquals(fresh.places(fresh.slot()), page.places(page.slot()))
            // Its end alone comes on screen from below, then all of it.
            for (y in 0..page.scroll.getChildAt(0).height - page.scroll.height step 90) {
                for (p in listOf(page, fresh)) p.scroll.scrollTo(0, y)
                assertTrue("at $y", fresh.picture().sameAs(page.picture()))
            }
        }
    }

    /** A Mushroom card's controls come as its light goes on, and its slot is a row higher. */
    @Test
    fun rowsThatChangeMeanwhileCountAtOnce() {
        val light = JSONObject().put("type", "custom:mushroom-light-card").put("entity", "light.last").put("show_brightness_control", true).put("collapsible_controls", true)
        pages("docked", last = light) { page, fresh ->
            fun Page.light() = all(frame).filterIsInstance<CardSurface>().single { it.cardType == "custom:mushroom-light-card" }
            page.toggle()
            assertTrue("it waits", page.waits(page.light()))
            val before = page.cell(page.light()).height
            for (p in listOf(page, fresh)) {
                p.store.putLocal(EntityState("light.last", "on", mapOf("friendly_name" to "The last one", "brightness" to 120, "supported_color_modes" to listOf("brightness"))))
                ShadowLooper.idleMainLooper()
                p.pass()
            }
            assertTrue("a row higher", page.cell(page.light()).height > before)
            assertEquals(fresh.at(fresh.cell(fresh.light())), page.at(page.cell(page.light())))
            for (p in listOf(page, fresh)) p.settle()
            assertEquals(fresh.places(fresh.light()), page.places(page.light()))
            assertEquals(emptyList<Int>(), page.wrong(fresh))
        }
    }

    /** One that waits is hidden and shown again, and one is taken out and put back. */
    @Test
    fun aCardHiddenOrTakenOutWhileItWaits() = pages("docked") { page, fresh ->
        page.toggle()
        val (hidden, removed) = page.cards.indices.filter { page.waits(page.cards[it]) }.takeLast(2)
        val cells = listOf(page, fresh).map { p -> p.cell(p.cards[hidden]) to p.cell(p.cards[removed]) }
        val grids = cells.map { it.second.parent as HaGridLayout }
        val at = grids.mapIndexed { i, grid -> grid.indexOfChild(cells[i].second) }
        val kept = page.cards to fresh.cards
        cells.forEachIndexed { i, (hide, remove) ->
            hide.visibility = View.GONE
            grids[i].removeView(remove)
        }
        for (p in listOf(page, fresh)) p.settle()
        for (i in kept.first.indices) if (i != hidden && i != removed) assertEquals("card $i without them", fresh.places(kept.second[i]), page.places(kept.first[i]))
        page.asked = 0
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals("nothing goes on", 0, page.asked)
        cells.forEachIndexed { i, (hide, remove) ->
            hide.visibility = View.VISIBLE
            grids[i].addView(remove, at[i])
        }
        for (p in listOf(page, fresh)) p.settle()
        assertEquals(emptyList<Int>(), page.wrong(fresh))
        for (p in listOf(page, fresh)) p.scroll.scrollTo(0, 100_000)
        assertTrue(fresh.picture().sameAs(page.picture()))
    }

    private fun frame() = ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)

    /** One card a frame has its turn, and the page goes by faster than that. */
    @Test
    fun aFastFlickNeverShowsAnEmptyCard() = pages("docked") { page, fresh ->
        page.toggle()
        page.slowly(100.0)
        page.go()
        val end = page.scroll.getChildAt(0).height - page.scroll.height
        for (y in (0..end step 230) + (end downTo 0 step 310)) {
            for (p in listOf(page, fresh)) p.scroll.scrollTo(0, y)
            assertTrue("at $y", fresh.picture().sameAs(page.picture()))
            frame()
            assertTrue("a frame later at $y", fresh.picture().sameAs(page.picture()))
        }
    }

    /** Left while they wait, or changed while another page shows: the first frame of the page is right. */
    @Test
    fun theFirstFrameOnReturnIsRight() {
        for (away in listOf(false, true)) pages("docked") { page, fresh ->
            if (!away) page.toggle()
            page.go()
            for (p in listOf(page, fresh)) p.owner.renderView(1, forceRebuild = false)
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            if (away) {
                page.owner.sidebar.toggle()
                page.pass()
                ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            }
            for (p in listOf(page, fresh)) {
                p.owner.renderView(0, forceRebuild = false)
                p.pass()
            }
            assertTrue("changed away=$away", fresh.picture().sameAs(page.picture()))
        }
    }

    @Test
    fun aCardTalkBackOrAKeyboardGetsToHasItsLayout() = pages("docked") { page, fresh ->
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java)).run {
            setEnabled(true)
            setTouchExplorationEnabled(true)
        }
        page.toggle()
        val (read, focused) = page.cards.indices.filter { page.waits(page.cards[it]) }.takeLast(2)
        page.cards[read].performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        page.cards[focused].isFocusableInTouchMode = true
        assertTrue(page.cards[focused].requestFocus())
        for (i in listOf(read, focused)) {
            assertTrue("card $i has it", !page.waits(page.cards[i]))
            assertEquals(fresh.places(fresh.cards[i]), page.places(page.cards[i]))
        }
    }

    /** The time counts for all cards of a frame together: 4 ms, or 3 while the page scrolls, and one card at least. */
    private fun turns(ms: Double, scrolls: Boolean, most: Int) = pages("docked") { page, fresh ->
        page.toggle()
        val far = page.cards.filter { page.waits(it) }.associateWith { maxOf(0, page.at(page.cell(it)).top - page.scroll.height) }
        page.slowly(ms)
        page.go()
        val each = mutableListOf<Int>()
        var y = 0
        while (page.waiting > 0 && each.size < 500) {
            val before = page.waiting
            // A pixel back and forth: none comes on screen by it.
            if (scrolls) page.scroll.scrollTo(0, ++y % 2)
            frame()
            each += before - page.waiting
            val (left, done) = far.keys.partition { page.waits(it) }
            if (left.isNotEmpty() && done.isNotEmpty()) assertTrue("the nearest first", done.maxOf { far.getValue(it) } <= left.minOf { far.getValue(it) } + 2)
        }
        assertEquals("$ms ms, scrolls=$scrolls: $each", most, each.max())
        assertTrue("each frame does some: $each", each.dropWhile { it == 0 }.dropLast(1).all { it == most })
        if (scrolls) for (p in listOf(page, fresh)) p.scroll.scrollTo(0, 0)
        assertEquals(emptyList<Int>(), page.wrong(fresh))
    }

    @Test fun threeShortOnesInAFrame() = turns(1.5, scrolls = false, most = 3)
    @Test fun twoShortOnesWhileThePageScrolls() = turns(1.5, scrolls = true, most = 2)
    @Test fun oneLongOneInAFrame() = turns(100.0, scrolls = false, most = 1)
    @Test fun oneLongOneWhileThePageScrolls() = turns(100.0, scrolls = true, most = 1)

    /** Nothing is done for a page nobody sees. */
    private fun hidden(hide: (VitroView, Boolean) -> Unit) = pages("docked") { page, fresh ->
        page.toggle()
        page.slowly(100.0)
        page.go()
        repeat(5) { frame() }
        val scroll = page.scroll
        val waits = page.waiting
        assertTrue("some are done, $waits wait", waits in 1 until page.cards.size - 5)
        hide(page.owner, true)
        repeat(40) { frame() }
        assertEquals(waits, page.waiting)
        hide(page.owner, false)
        page.pass()
        repeat(300) { frame() }
        assertTrue(page.scroll === scroll)
        assertEquals(emptyList<Int>(), page.wrong(fresh))
    }

    @Test fun underTheScreensaver() = hidden { v, on -> v.cover.set(on) }
    @Test fun withTheScreenOff() = hidden { v, on -> v.cover.setDark(on) }
    @Test fun underAssist() = hidden { v, on -> v.cover.assistCovering = on }
    @Test fun behindAnotherApp() = hidden { v, on -> v.activityShown = !on }
    @Test fun behindHomeAssistantsPage() = hidden { v, on -> v.dashboardShown = !on }
    @Test fun behindAnotherView() = hidden { v, on -> v.renderView(if (on) 1 else 0, forceRebuild = false) }

    @Test
    fun aSecondToggleInTheMiddleStartsOver() = pages("docked") { page, fresh ->
        val first = page.cards.map { page.places(it) }
        page.toggle()
        page.slowly(100.0)
        page.go()
        repeat(8) { frame() }
        assertTrue("in the middle", page.waiting > 5)
        for (docked in listOf(true, false)) {
            page.owner.sidebar.toggle()
            page.pass()
            var slides = 0
            while (page.owner.sidebar.motion.running && slides < 100) {
                val before = page.waiting
                frame()
                if (page.owner.sidebar.motion.running) assertTrue("none during the slide", page.waiting >= before)
                slides++
            }
            assertTrue("it slides", slides in 1 until 100)
            page.pass()
            if (docked) repeat(6) { frame() } else repeat(300) { frame() }
            if (docked) assertTrue("in the middle again", page.waiting > 5)
        }
        assertEquals(emptyList<Int>(), page.wrong(fresh))
        page.toggle()
        page.go()
        repeat(300) { frame() }
        assertEquals("as at first", first, page.cards.map { page.places(it) })
    }

    /** The first cards are done and the page isn't still yet: the layout they ask for waits for the second toggle's cards too. */
    private fun closingLayout(from: String) = pages(from) { page, _ ->
        page.toggle()
        page.slowly(0.0)
        page.asked = 0
        page.scroll.scrollTo(0, 1)
        page.go()
        repeat(22) { frame() }
        assertEquals("all are done", 0, page.waiting)
        assertEquals("the page scrolled just now", 0, page.asked)
        page.owner.sidebar.toggle()
        page.pass()
        // The page takes its new width before the sidebar closes, or once it's open.
        assertEquals("more wait now", from == "auto", page.waiting > 0)
        page.asked = 0
        // Half a second after the scroll.
        repeat(12) { frame() }
        assertTrue("it slides", page.owner.sidebar.motion.running)
        assertEquals("none in the slide", 0, page.asked)
        repeat(100) { frame() }
        assertEquals(0, page.waiting)
        assertTrue("one follows", page.asked > 0)
    }

    @Test fun theLayoutAfterTheCardsStaysOutOfAClosingSlide() = closingLayout("auto")
    @Test fun theLayoutAfterTheCardsStaysOutOfAnOpeningSlide() = closingLayout("docked")

    /** A cell as wide in whole px as before, whose stack's cards share a new exact width, stops waiting before its turn. */
    private fun aStackThatNoLongerWaits() = Robolectric.buildActivity(Activity::class.java).setup().use { a ->
        val activity = a.get()
        val page = dashboardContext(activity, null) // the page's scale, by which its cells and stacks count
        val dp = page.resources.displayMetrics.density
        val gap = Math.round(8 * dp)

        class Section(width: Int) {
            val stack = HorizontalStackRow(page, gap).apply {
                dividerDrawable = GradientDrawable().apply { setSize(gap, 0) }
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
                repeat(3) { addView(View(page), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)) }
            }
            val grid = HaGridLayout(page, 12, 8 * dp, 8 * dp, false).apply {
                cullsChildren = true
                addView(View(page), HaGridLayout.LayoutParams(12, 3_000))
                addView(FrameLayout(page).apply { addView(stack) }, HaGridLayout.LayoutParams(7, 100))
            }
            val cell = grid.getChildAt(1)
            val scroll = ViewportCull.Scroller(page).apply { addView(grid) }
            val cull = ViewportCull(scroll).also { scroll.cull = it }

            init {
                activity.setContentView(FrameLayout(activity).apply { addView(scroll) })
                size(width)
                cull.update()
            }

            fun size(width: Int) {
                scroll.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY))
                scroll.layout(0, 0, width, 400)
            }

            val shares get() = (0 until stack.childCount).map { stack.getChildAt(it).run { Triple(left, right, (layoutParams as CarrierParams).originFraction) } }
        }

        var cases = 0
        for (width in 400..460) {
            val (before, after) = Section(width).let { it.cell.width to it.shares } to Section(width + 1).let { it.cell.width to it.shares }
            if (before.first != after.first || before.second == after.second) continue
            cases++
            val section = Section(width)
            section.size(width + 1)
            assertTrue("$width: it waits", section.grid.waits(section.cell))
            assertEquals("$width: as before", before.second, section.shares)
            // Every card is drawn from now on.
            section.cull.release()
            section.grid.requestLayout()
            section.size(width + 1)
            assertTrue("$width: it doesn't", !section.grid.waits(section.cell))
            assertEquals("$width at $dp", after.second, section.shares)
        }
        assertTrue("a width with new shares in the same cell at $dp", cases > 0)
    }

    @Test fun aStackThatNoLongerWaitsAtOne() = aStackThatNoLongerWaits()
    @Test @Config(qualifiers = "w1280dp-h500dp-tvdpi") fun aStackThatNoLongerWaitsAtOneAndAThird() = aStackThatNoLongerWaits()
    @Test @Config(qualifiers = "w1280dp-h500dp-hdpi") fun aStackThatNoLongerWaitsAtOneAndAHalf() = aStackThatNoLongerWaits()
    @Test @Config(qualifiers = "w1280dp-h500dp-xhdpi") fun aStackThatNoLongerWaitsAtTwo() = aStackThatNoLongerWaits()
    @Test @Config(qualifiers = "w1280dp-h500dp-420dpi") fun aStackThatNoLongerWaitsAtTwoAndFiveEighths() = aStackThatNoLongerWaits()
}
