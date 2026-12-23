/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** swipe-card 5.0.0's pages as Swiper 6.8.4 turns them: `onTouchEnd.js`, `onTouchMove.js`, `slideTo.js`, `autoplay.js`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(manifest = Config.NONE, sdk = [34], qualifiers = "w960dp-h600dp-mdpi")
class SwipeCardTest {
    private lateinit var activity: Activity

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Frames 16 ms apart, so a page can be looked at on its way.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun tearDown() {
        ShadowChoreographer.setPaused(false)
        activity.finish()
    }

    /** A pager 300 px wide with [n] cards; each card takes no touch, or the first is a button ([button]). */
    private fun pager(n: Int, parameters: String = "{}", extra: String = "", button: Boolean = false): SwipeCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val cards = List(n) { """{"type":"markdown","content":"Card $it"}""" }.joinToString(",")
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card"$extra,"parameters":$parameters,"cards":[$cards]}"""))
        val v = SwipeCardView(ctx, config) { View(activity).apply { minimumHeight = 100; isClickable = button } }
        activity.setContentView(v, ViewGroup.LayoutParams(300, 100))
        idle(32)
        assertEquals("laid out", 300, v.width)
        return v
    }

    /** [ms] go by, a frame every 16 ms. */
    private fun idle(ms: Long) {
        for (at in 0 until ms step 16) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(minOf(16, ms - at)))
    }

    /** A finger down at [from], through [to] and up there, [ms] after it came down. */
    private fun drag(v: SwipeCardView, from: Float, to: Float, ms: Long, up: Boolean = true) {
        fun send(action: Int, x: Float, at: Long) {
            val e = MotionEvent.obtain(1_000, 1_000 + at, action, x, 50f, 0)
            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, from, 0)
        send(MotionEvent.ACTION_MOVE, (from + to) / 2, ms / 2)
        send(MotionEvent.ACTION_MOVE, to, ms)
        if (up) send(MotionEvent.ACTION_UP, to, ms)
    }

    private fun lefts(v: SwipeCardView) = (0 until v.childCount).map { v.getChildAt(it).left }
    private fun page(v: SwipeCardView): Int { idle(1_000); return lefts(v).indexOf(0) }

    @Test fun aQuickSwipeTurnsThePageHoweverShort() {
        val v = pager(3)
        drag(v, 200f, 175f, 120)
        assertEquals(1, page(v))
        drag(v, 175f, 200f, 300)
        assertEquals("300 ms is still quick", 0, page(v))
    }

    @Test fun aSlowDragTurnsThePagePastHalfTheCard() {
        val v = pager(3)
        drag(v, 250f, 110f, 600)
        assertEquals("140 of 300 px", 0, page(v))
        drag(v, 250f, 100f, 600)
        assertEquals("half", 1, page(v))
        drag(v, 50f, 198f, 600)
        assertEquals("148 px back", 1, page(v))
        drag(v, 50f, 200f, 600)
        assertEquals("half back", 0, page(v))
    }

    @Test fun aLongDragPassesSeveralCards() {
        val v = pager(6, """{"slidesPerView":3}""")
        drag(v, 290f, 70f, 600)
        assertEquals("2.2 cards", 2, page(v))
        drag(v, 290f, 70f, 200)
        assertEquals("quick: the next one after 2.2, but the last page is 3", 3, page(v))
        drag(v, 10f, 230f, 200)
        assertEquals("quick, 2.2 back", 0, page(v))
    }

    @Test fun withLoopADragGoesRoundTheEnds() {
        val v = pager(4, """{"loop":true}""")
        drag(v, 100f, 130f, 100)
        assertEquals(3, page(v))
        drag(v, 130f, 100f, 100)
        assertEquals(0, page(v))
    }

    @Test fun pastTheEndsThePagerFollowsSlower() {
        val v = pager(3)
        drag(v, 100f, 200f, 100, up = false)
        // `resistanceRatio: 0.85`: 100^0.85 - 1.
        assertEquals(49, lefts(v)[0])
    }

    @Test fun theNextPageComesFromTheSideTheFingerPullsItFrom() {
        for (parameters in listOf("{}", """{"loop":true}""")) {
            val v = pager(3, parameters)
            drag(v, 250f, 90f, 200)
            idle(80)
            val (from, to) = lefts(v)
            assertTrue("$parameters: the old page leaves to the left: $from", from in -299..-161)
            assertEquals("$parameters: the new one right behind it", from + 300, to)
        }
    }

    /** updateSlides.js: the slides share what the gaps leave, and the last page has the last slide against the end. */
    @Test fun aFractionOfACardLeavesTheLastOneAPageOfItsOwn() {
        val v = pager(3, """{"slidesPerView":1.5,"pagination":{}}""")
        assertEquals(200, v.getChildAt(0).width)
        assertEquals(listOf("dots", 3), listOf("dots", dots(v).size))
        drag(v, 250f, 220f, 100)
        idle(1_000)
        assertEquals(listOf(-200, 0, 200), lefts(v))
        drag(v, 250f, 220f, 100)
        idle(1_000)
        assertEquals("its end at 300", listOf(-300, -100, 100), lefts(v))
        drag(v, 220f, 250f, 100)
        idle(1_000)
        assertEquals(listOf(-200, 0, 200), lefts(v))
        val gaps = pager(3, """{"slidesPerView":1.2,"spaceBetween":50}""")
        assertEquals("(300 - 0.2 * 50) / 1.2", 242, gaps.getChildAt(0).width)
        assertEquals(292, gaps.getChildAt(1).left)
        assertEquals("a start card is still one", 1, pager(3, extra = ""","start_card":2""").let(::page))
    }

    /** The dots' middles, px from the top, or from the left ([x]). */
    private fun dots(v: SwipeCardView, x: Boolean = false): List<Float> = ArrayList<Float>().also { found ->
        v.draw(object : android.graphics.Canvas(android.graphics.Bitmap.createBitmap(300, 100, android.graphics.Bitmap.Config.ARGB_8888)) {
            override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: android.graphics.Paint) { found += if (x) cx else cy }
        })
    }

    /** Measured in Chromium with Swiper's CSS and Home Assistant's 14 px on 22.4 px lines: 20.4 px above the bottom. */
    @Test fun theDotsStandOnATextLineAndOneAloneIsntShown() {
        val two = dots(pager(2, """{"pagination":{}}"""))
        assertEquals(2, two.size)
        assertEquals(100f - 20.4f, two[0], 0.3f)
        assertEquals(emptyList<Float>(), dots(pager(1, """{"pagination":{}}""")))
    }

    /** `dir="rtl"`: the first card is on the right, and a swipe to the right brings the next one from the left. */
    @Test fun rightToLeftThePagerRunsTheOtherWay() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val v = pager(3, """{"slidesPerView":1.5,"pagination":{}}""")
            assertEquals(listOf(100, -100, -300), lefts(v))
            drag(v, 220f, 250f, 100)
            idle(1_000)
            assertEquals(listOf(300, 100, -100), lefts(v))
            assertEquals("the second dot of three stays in the middle, the first is on its right", listOf(166f, 150f, 134f), dots(v, x = true))
            drag(v, 250f, 220f, 100)
            idle(1_000)
            assertEquals(listOf(100, -100, -300), lefts(v))
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun autoplayBringsTheNextPageFromTheRight() {
        for (parameters in listOf("""{"autoplay":{"delay":1000}}""", """{"loop":true,"autoplay":{"delay":1000}}""")) {
            val v = pager(2, parameters)
            idle(1_000 + 100)
            val (from, to) = lefts(v)
            assertTrue("$parameters: $from", from in -299..-1)
            assertEquals(parameters, from + 300, to)
        }
    }

    /** `waitForTransition`: the next wait starts once the page has turned. */
    @Test fun autoplayWaitsFromTheEndOfTheTurn() {
        val v = pager(5, """{"speed":400,"autoplay":{"delay":1000}}""")
        idle(1_000 + 400 + 800)
        assertEquals(0, lefts(v)[1])
        idle(300)
        assertTrue("on its way to the next", lefts(v)[1] < 0)
    }

    @Test fun aTapLeavesAutoplayRunningAndASwipeEndsIt() {
        val v = pager(3, """{"autoplay":{"delay":1000}}""", button = true)
        drag(v, 100f, 100f, 50)
        assertTrue(v.autoplayPosted)
        idle(1_400)
        assertEquals(0, lefts(v)[1])
        drag(v, 200f, 100f, 100)
        assertFalse(v.autoplayPosted)
        assertEquals(2, page(v))
        idle(5_000)
        assertEquals(2, lefts(v).indexOf(0))
    }

    @Test fun aBulletAndAResetEndAutoplayToo() {
        val v = pager(3, """{"pagination":{"clickable":true},"autoplay":{"delay":1000}}""")
        val y = 100f - 20.4f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, 166f, y, 0)
            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        assertEquals(2, page(v))
        assertFalse(v.autoplayPosted)
        val again = pager(3, """{"autoplay":{"delay":1000}}""", extra = ""","reset_after":0.5""")
        idle(1_000 + 900 + 400)
        assertEquals(0, lefts(again)[0])
        assertFalse(again.autoplayPosted)
    }
}
