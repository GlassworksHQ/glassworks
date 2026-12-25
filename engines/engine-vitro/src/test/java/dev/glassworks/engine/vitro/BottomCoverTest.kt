/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.Lifted
import dev.glassworks.engine.vitro.ui.PinnedFrame
import dev.glassworks.engine.vitro.ui.PinnedLifts
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.SidebarTabsView
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * The audio tab over the page's bottom edge (#3996): a page scrolls its last row clear of it, what floats at the bottom
 * moves up only from right under it, and nothing on the screen moves by itself. At mdpi, so CSS px are device px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class BottomCoverTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private lateinit var vv: VitroView
    private var w = 960
    private var h = 480

    private fun tile(i: Int) = JSONObject().put("type", "tile").put("entity", "light.l$i")
    private fun tiles(n: Int) = JSONArray().apply { for (i in 0 until n) put(tile(i)) }
    private fun sections(n: Int) = JSONObject().put("type", "sections").put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", tiles(n))))
    private fun masonry(n: Int) = JSONObject().put("cards", tiles(n))
    private fun pinned(css: String) = tile(0).put("card_mod", JSONObject().put("style", ":host { position: fixed; $css }"))

    private fun show(view: JSONObject, width: Int = 960, height: Int = 480, insets: WindowInsets? = null, rtl: Boolean = false) {
        w = width
        h = height
        for (i in 0 until 40) store.putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Light $i")))
        vv = VitroView(activity, store, 0)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        if (rtl) vv.layoutDirection = View.LAYOUT_DIRECTION_RTL
        // As large as the test says in the window's own layouts too, which come in between.
        activity.setContentView(FrameLayout(activity).also { it.addView(vv, FrameLayout.LayoutParams(w, h)) })
        if (insets != null) vv.dispatchApplyWindowInsets(insets)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        layout()
    }

    private fun idle(ms: Long = 20) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun layout() = repeat(3) {
        idle()
        vv.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        vv.layout(0, 0, w, h)
    }

    /** The tab's 200 x 56 px around [center], or gone. The page has stood still for a while. */
    private fun tab(center: Int = w / 2) = cover(area(center))
    private fun area(center: Int) = place(vv).let { (x, y) -> Rect(x + center - 100, y + h - 56, x + center + 100, y + h) }
    private fun cover(area: Rect?) {
        idle(500)
        vv.bottomCover.set(area)
        idle(300)
        layout()
    }

    private fun place(v: View) = IntArray(2).also(v::getLocationInWindow).let { it[0] to it[1] }
    private fun bottom(v: View) = place(v).second + v.height - place(vv).second
    private fun top(v: View) = place(v).second - place(vv).second
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified T : View> find(): T = all(vv).filterIsInstance<T>().first()
    private val scroll: ScrollView get() = requireNotNull(vv.currentScroll())
    private fun toEnd() { scroll.scrollTo(0, 100_000); layout() }
    /** What a frame says after a scroll. */
    private fun scrolled() { ReflectionHelpers.callInstanceMethod<Any?>(vv.viewTreeObserver, "dispatchOnScrollChanged") }
    private fun pin() = find<PinnedFrame>().getChildAt(0)

    private fun touch(action: Int) = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, 5f, 5f, 0).let { vv.dispatchTouchEvent(it); it.recycle() }

    @Test fun aLongPageScrollsItsLastRowClearAndNothingOnTheScreenMoves() {
        for ((what, view) in listOf("masonry" to masonry(40), "sections" to sections(40), "subview" to masonry(40).put("subview", true))) {
            show(view)
            toEnd()
            val at = scroll.scrollY
            val end = bottom(scroll.getChildAt(0))
            tab()
            assertEquals("$what: stays where it was", at to end, scroll.scrollY to bottom(scroll.getChildAt(0)))
            toEnd()
            assertEquals("$what: clear of the tab", end - 56, bottom(scroll.getChildAt(0)))
            assertEquals(at + 56, scroll.scrollY)
            // The tab goes while the page stands in that room: it isn't pulled back down.
            cover(null)
            assertEquals("$what: not pulled back", at + 56, scroll.scrollY)
            scroll.scrollTo(0, at - 10)
            scrolled()
            layout()
            assertEquals("$what: the room is gone once it's scrolled out", 0, scroll.paddingBottom)
            toEnd()
            assertEquals(at, scroll.scrollY)
        }
    }

    @Test fun aPageTakenAwayWhileItsRoomWaitsLosesItOnceItIsBack() {
        show(masonry(40))
        tab()
        toEnd()
        cover(null)
        val page = scroll
        assertEquals("it waits", 56, page.paddingBottom)
        val parent = page.parent as ViewGroup
        parent.removeView(page)
        scrolled()
        assertEquals("the window's scrolls no longer reach it", 56, page.paddingBottom)
        page.scrollTo(0, 0)
        parent.addView(page)
        layout()
        assertEquals(0, page.paddingBottom)
    }

    @Test fun aPageThatFitsStaysAsTallAsTheScreen() {
        for (view in listOf(masonry(1), sections(1))) {
            show(view)
            val before = scroll.getChildAt(0).height
            tab()
            assertEquals("as tall as without the tab", before, scroll.getChildAt(0).height)
            assertEquals(0, scroll.scrollY)
            toEnd()
            assertEquals("and scrolls by the tab's height", 56, scroll.scrollY)
            scroll.scrollTo(0, 0)
            cover(null)
            assertEquals(before to 0, scroll.getChildAt(0).height to scroll.paddingBottom)
            toEnd()
            assertEquals(0, scroll.scrollY)
        }
    }

    @Test fun aPanelViewKeepsItsSizeAndDoesntScroll() {
        val card = JSONObject().put("type", "vertical-stack").put("cards", tiles(1))
        for (view in listOf(card, JSONObject().put("type", "map").put("entities", JSONArray()))) {
            show(JSONObject().put("type", "panel").put("cards", JSONArray().put(view)))
            fun sizes() = all(vv.contentHost).map { it.width to it.height }
            val before = sizes()
            tab()
            assertEquals(before, sizes())
            vv.currentScroll()?.let { toEnd(); assertEquals(0, it.scrollY) }
        }
        // One that's taller than the view scrolls clear.
        show(JSONObject().put("type", "panel").put("cards", JSONArray().put(JSONObject().put("type", "vertical-stack").put("cards", tiles(20)))))
        toEnd()
        val end = scroll.scrollY
        tab()
        toEnd()
        assertEquals(end + 56, scroll.scrollY)
    }

    @Test fun theSafeAreaIsPartOfTheRoom() {
        show(masonry(40), insets = WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 0, 0, 24)).build())
        assertEquals(24, scroll.paddingBottom)
        tab()
        assertEquals("the larger of the two", 56, scroll.paddingBottom)
        cover(null)
        assertEquals(24, scroll.paddingBottom)
        assertEquals(false, scroll.clipToPadding)
    }

    @Test fun aFooterMovesUpAsAWholeAndBack() {
        for (n in listOf(1, 40)) {
            show(sections(n).put("footer", JSONObject().put("card", tile(1))))
            val footer = find<ViewFooterLayout>()
            assertEquals("24 px over the bottom", h - 24, bottom(footer))
            tab()
            assertEquals("$n cards: over the tab", h - 56, bottom(footer))
            scroll.scrollTo(0, 60)
            assertEquals(h - 56, bottom(footer))
            toEnd()
            assertEquals("at the page's end", h - 56, bottom(footer))
            scroll.scrollTo(0, 0)
            cover(null)
            assertEquals(h - 24, bottom(footer))
        }
    }

    /** Over Android's own bar the footer's card is higher up: from 360 to 416 px here, 8 px over the tab. */
    @Test fun aFooterThatsClearOfTheTabAlreadyStays() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1))),
            insets = WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 0, 0, 40)).build())
        val footer = find<ViewFooterLayout>()
        val was = bottom(footer.card)
        assertEquals(h - 24 - 40, was)
        tab()
        assertEquals(was, bottom(footer.card))
        assertEquals("nor does it push a pinned card", null, find<SectionsViewLayout>().footerLifted())
    }

    @Test fun aFooterBesideTheTabStays() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1)).put("max_width", 200)))
        tab(center = 120)
        assertEquals(h - 24, bottom(find<ViewFooterLayout>()))
    }

    @Test @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun theSidebarsTabsMoveUpWithAndWithoutAFooter() {
        val sidebar = JSONObject().put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", tiles(1)))).put("content_label", "Devices").put("sidebar_label", "Activity")
        for (footer in listOf(false, true)) {
            show(sections(30).put("sidebar", sidebar).apply { if (footer) put("footer", JSONObject().put("card", tile(1))) }, width = 400, height = 800)
            val tabs = find<SidebarTabsView>()
            assertEquals("footer $footer", h - 12, bottom(tabs))
            tab()
            assertEquals("footer $footer", h - 56, bottom(tabs))
            scroll.scrollTo(0, 90)
            layout()
            assertEquals("footer $footer, scrolled", h - 56, bottom(tabs))
            cover(null)
            assertEquals("footer $footer", h - 12, bottom(tabs))
        }
    }

    @Test fun onlyAPinnedCardUnderTheTabMovesUp() {
        for (rtl in listOf(false, true)) {
            for ((css, moves) in listOf("bottom: 16px; left: 380px; width: 200px; height: 56px" to true, "bottom: 16px; left: 16px; width: 200px; height: 56px" to false, "bottom: 80px; left: 380px; width: 200px; height: 56px" to false)) {
                show(masonry(1).apply { getJSONArray("cards").put(pinned(css)) }, rtl = rtl)
                val was = bottom(pin())
                tab()
                assertEquals("$css, rtl $rtl", if (moves) h - 56 else was, bottom(pin()))
                cover(null)
                assertEquals(css, was, bottom(pin()))
            }
        }
        // The tab stands aside of a timer: it's where it is that counts.
        show(masonry(1).apply { getJSONArray("cards").put(pinned("bottom: 16px; left: 16px; width: 200px; height: 56px")) })
        tab(center = 120)
        assertEquals(h - 56, bottom(pin()))
        tab()
        assertEquals("and moves back as the tab does", h - 16, bottom(pin()))
    }

    @Test fun pinnedCardsAboveOneAnotherMoveTogether() {
        // 56 px tall: from 408 to 464, from 344 to 400, and one beside them.
        show(masonry(1).apply {
            getJSONArray("cards").put(pinned("bottom: 16px; left: 380px; width: 200px; height: 56px")).put(pinned("bottom: 80px; left: 380px; width: 200px; height: 56px"))
                .put(pinned("bottom: 80px; left: 16px; width: 200px; height: 56px"))
        })
        fun ends() = find<PinnedFrame>().let { f -> (0 until f.childCount).map { bottom(f.getChildAt(it)) } }
        val were = ends()
        assertEquals(listOf(h - 16, h - 80, h - 80), were)
        tab()
        assertEquals("by the same 40 px, the one beside them not", listOf(h - 56, h - 120, h - 80), ends())
        cover(null)
        assertEquals(were, ends())
        // Over a footer that moves up by 32 px.
        show(sections(1).put("footer", JSONObject().put("card", tile(1))).apply {
            getJSONArray("sections").getJSONObject(0).getJSONArray("cards").put(pinned("bottom: 100px; left: 380px; width: 200px; height: 56px"))
        })
        tab()
        assertEquals(h - 56 to h - 132, bottom(find<ViewFooterLayout>()) to bottom(pin()))
        cover(null)
        assertEquals(h - 100, bottom(pin()))
    }

    @Test fun whatAPinnedCardWouldRunIntoGoesAlongOrNoneOfThemDoes() {
        val area = Rect(380, 424, 580, 480)
        fun by(vararg boxes: Rect, footer: Lifted? = null) = PinnedLifts.of(boxes.toList(), area, 0, footer).toList()
        val low = Rect(400, 400, 560, 470)
        assertEquals("alone", listOf(46), by(low))
        assertEquals("three on top of each other, in any order", listOf(46, 46, 46), by(Rect(400, 200, 560, 280), low, Rect(400, 290, 560, 390)))
        assertEquals("one far enough above stays", listOf(46, 0), by(low, Rect(400, 200, 560, 350)))
        assertEquals("no room over the upper one", listOf(0, 0), by(low, Rect(400, 10, 560, 390)))
        assertEquals("nor over the third", listOf(0, 0, 0), by(low, Rect(400, 290, 560, 390), Rect(400, 0, 560, 280)))
        assertEquals("another one under the tab still moves", listOf(0, 0, 36), by(Rect(400, 400, 460, 470), Rect(400, 10, 460, 390), Rect(500, 420, 560, 460)))
        assertEquals("what lies on it goes along", listOf(46, 46), by(low, Rect(420, 410, 440, 420)))
        assertEquals("a background as tall as the page doesn't", listOf(0, 46), by(Rect(300, 0, 700, 480), low))
        assertEquals("the larger of two pushes", listOf(46, 26, 46), by(Rect(380, 400, 470, 470), Rect(480, 400, 580, 450), Rect(380, 330, 580, 395)))
        assertEquals("a hidden one", listOf(0, 46), PinnedLifts.of(listOf(null, low), area, 0).toList())
        assertEquals("over a footer", listOf(32), by(Rect(0, 300, 100, 390), footer = Lifted(Rect(0, 400, 960, 456), 32)))
    }

    @Test fun aPinnedCardAsTallAsTheScreenStays() {
        show(masonry(1).apply { getJSONArray("cards").put(pinned("top: 0; left: 380px; width: 200px; height: 100%")) })
        val was = top(pin()) to pin().height
        tab()
        assertEquals(was, top(pin()) to pin().height)
    }

    @Test fun aViewBuiltWhileTheTabShowsIsClearOfItToo() {
        show(masonry(1))
        tab()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray()
            .put(sections(40).put("footer", JSONObject().put("card", tile(1)))))), null)
        layout()
        assertEquals(56, scroll.paddingBottom)
        assertEquals(h - 56, bottom(find<ViewFooterLayout>()))
        assertTrue(find<SectionsViewLayout>().height > h)
    }

    @Test fun nothingMovesUnderAFingerOrWhileThePageScrolls() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1))))
        val footer = find<ViewFooterLayout>()
        idle(500)
        touch(MotionEvent.ACTION_DOWN)
        vv.bottomCover.set(area(w / 2))
        idle(2000)
        assertEquals("a finger is down", h - 24, bottom(footer))
        touch(MotionEvent.ACTION_UP)
        repeat(10) {
            idle(50)
            scroll.scrollBy(0, 5)
            scrolled()
            assertEquals("the page still runs on", h - 24, bottom(footer))
        }
        idle(200)
        assertEquals("it stands still", h - 56, bottom(footer))
        // Gone and back during a touch: as if nothing had been.
        touch(MotionEvent.ACTION_DOWN)
        vv.bottomCover.set(null)
        vv.bottomCover.set(area(w / 2))
        touch(MotionEvent.ACTION_CANCEL)
        idle(500)
        assertEquals(h - 56, bottom(footer))
    }

    /** A down that nothing on the page takes: Android sends it no up, and no cancel either. */
    @Test fun aTouchThePageDoesntTakeHoldsNothingUp() {
        vv = VitroView(activity, store, 0)
        activity.setContentView(FrameLayout(activity).also { it.addView(vv, FrameLayout.LayoutParams(w, h)) })
        layout()
        val down = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN, 5f, 5f, 0)
        assertEquals("nothing there yet", false, vv.dispatchTouchEvent(down))
        down.recycle()
        val area = area(w / 2)
        vv.bottomCover.set(area)
        idle(500)
        assertEquals(area, vv.bottomCover.area)
    }

    /** A mouse wheel moves the page for a person, however long. */
    @Test fun nothingMovesWhileAWheelScrollsThePage() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1))))
        val footer = find<ViewFooterLayout>()
        idle(500)
        vv.bottomCover.set(null)
        fun wheel() {
            val at = MotionEvent.PointerCoords().apply { x = 50f; y = 50f; setAxisValue(MotionEvent.AXIS_VSCROLL, -1f) }
            val mouse = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val now = SystemClock.uptimeMillis()
            MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(mouse), arrayOf(at), 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0)
                .let { vv.dispatchGenericMotionEvent(it); it.recycle() }
        }
        wheel()
        vv.bottomCover.set(area(w / 2))
        repeat(80) { idle(100); wheel(); scrolled() }
        assertEquals("after eight seconds", h - 24, bottom(footer))
        idle(300)
        assertEquals("it stands still", h - 56, bottom(footer))
    }

    @Test fun aTitleThatAlwaysRunsHoldsItUpForFiveSecondsAtMost() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1))))
        val footer = find<ViewFooterLayout>()
        fun runs(ms: Int) = repeat(ms / 100) { idle(100); scrolled() }
        runs(1000)
        vv.bottomCover.set(area(w / 2))
        runs(4500)
        assertEquals("it might be a fling", h - 24, bottom(footer))
        runs(1000)
        assertEquals(h - 56, bottom(footer))
        // The five seconds start once the finger is gone.
        touch(MotionEvent.ACTION_DOWN)
        vv.bottomCover.set(null)
        runs(8000)
        assertEquals(h - 56, bottom(footer))
        touch(MotionEvent.ACTION_UP)
        runs(4500)
        assertEquals(h - 56, bottom(footer))
        runs(1000)
        assertEquals(h - 24, bottom(footer))
    }

    @Test fun withoutTheTabNothingIsMeasuredOrMoved() {
        show(sections(40).put("footer", JSONObject().put("card", tile(1))))
        idle(500)
        fun asked() = all(vv).filter { it.isLayoutRequested }.size
        val before = asked()
        vv.bottomCover.set(null)
        assertEquals(before, asked())
        assertEquals(0 to true, scroll.paddingBottom to scroll.clipToPadding)
    }
}
