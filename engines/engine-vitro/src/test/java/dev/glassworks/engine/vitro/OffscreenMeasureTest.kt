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
import android.util.Base64
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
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

    private inner class Page(private val activity: Activity, dock: String, rtl: Boolean = false, picture: Boolean = false, late: String? = null) {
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
                sections.put(JSONObject().put("type", "grid").put("cards", cards))
            }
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
            pass()
            ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 300, TimeUnit.MILLISECONDS)
        }

        /** The slide and the layouts of a toggle, short of the time the cards wait. */
        fun toggle() {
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

        fun picture(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
    }

    private fun pages(from: String, rtl: Boolean = false, picture: Boolean = false, late: String? = null, check: (Page, Page) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { a ->
            Robolectric.buildActivity(Activity::class.java).setup().use { b ->
                check(Page(a.get(), from, rtl, picture, late), Page(b.get(), if (from == "auto") "docked" else "auto", rtl, picture, late))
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
        page.owner.renderView(1, forceRebuild = false)
        page.settle()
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
        for (y in 0..end step 100) {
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
        fun Page.img() = all(frame).filterIsInstance<PictureCardView>().single().let { card -> all(card).filterIsInstance<ImageView>().first { it.drawable != null || it.width == card.width } }
        fun Page.shown() = (img().drawable as? BitmapDrawable)?.bitmap?.let { it.width to it.height }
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
        assertTrue("it's shown", fresh.shown() != null)
        assertEquals(fresh.shown(), page.shown())
        assertEquals(fresh.at(fresh.img()), page.at(page.img()))
    }

    /** Numbers that change several times a second lay the page out again and again. The cards don't wait for that to end. */
    @Test
    fun aPageThatNeverRestsCatchesUpToo() = pages("docked") { page, fresh ->
        page.toggle()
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
}
