/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.shadowReachPx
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

    /** Swiper 6.8.4's extend() copies a present null `pagination.type` over its default, drawing no pagination; a blank `pagination:` keeps bullets. */
    @Test fun blankPaginationTypeDrawsNoDotsWhileBlankPaginationKeepsBullets() {
        assertEquals("pagination.type: null draws no dots", emptyList<Float>(), dots(pager(2, """{"pagination":{"type":null}}""")))
        assertEquals("pagination.type: empty draws no dots", emptyList<Float>(), dots(pager(2, """{"pagination":{"type":""}}""")))
        assertEquals("pagination: null keeps bullets", 2, dots(pager(2, """{"pagination":null}""")).size)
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

    /** One event for each of [steps]: an action, x, y, and ms after the finger came down. */
    private fun touch(v: View, vararg steps: Any) {
        for (k in steps.indices step 4) {
            val at = 1_000L + (steps[k + 3] as Int)
            val e = MotionEvent.obtain(1_000, at, steps[k] as Int, (steps[k + 1] as Int).toFloat(), (steps[k + 2] as Int).toFloat(), 0)
            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
        }
    }

    /** The same with two fingers down. */
    private fun two(v: View, action: Int, x1: Int, x2: Int, ms: Int) {
        val props = Array(2) { MotionEvent.PointerProperties().apply { id = it } }
        val at = Array(2) { k -> MotionEvent.PointerCoords().apply { x = (if (k == 0) x1 else x2).toFloat(); y = 50f; pressure = 1f; size = 1f } }
        val e = MotionEvent.obtain(1_000, 1_000L + ms, action, 2, props, at, 0, 0, 1f, 1f, 0, 0, 0, 0)
        try { v.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    private fun hebrew(run: () -> Unit) {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try { run() } finally { HaLocale.set(FrontendLocale(), notify = false) }
    }

    /** A fast finger can cross the slop and lift with one move between: the move a card's touch is taken with counts. */
    @Test fun aSwipeOfOneMoveTurnsThePageBothWays() {
        fun check(way: Int) {
            for (button in listOf(true, false)) {
                val v = pager(3, button = button)
                fun swipe(by: Int) = touch(v, DOWN, 150, 50, 0, MOVE, 150 + by, 50, 40, UP, 150 + by, 50, 80)
                swipe(-50 * way)
                assertEquals("$way, a button: $button, forward", 1, page(v))
                swipe(50 * way)
                assertEquals("$way, a button: $button, back", 0, page(v))
            }
        }
        check(1)
        hebrew { check(-1) }
    }

    /** `touchAngle: 45`: a finger that goes more down than across is the page's until it lifts. */
    @Test fun aSwipeDownThePageTurnsNothing() {
        for (button in listOf(false, true)) {
            val v = pager(3, """{"autoplay":{"delay":60000}}""", button = button)
            touch(v, DOWN, 200, 10, 0, MOVE, 190, 45, 100, MOVE, 180, 85, 200, UP, 180, 85, 200)
            assertEquals("a button: $button", 0, page(v))
            assertTrue("a button: $button, autoplay goes on", v.autoplayPosted)
            touch(v, DOWN, 200, 20, 0, MOVE, 195, 50, 50, MOVE, 60, 60, 150, UP, 60, 60, 200)
            assertEquals("a button: $button, across later on", 0, page(v))
        }
    }

    /** Over a real card the same finger is no tap either: it moved too far. */
    @Test fun aSwipeDownACardRunsNothing() {
        val ran = ArrayList<String>()
        val store = EntityStore().apply { putLocal(dev.glassworks.engine.vitro.data.EntityState("light.a", "on", emptyMap())) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { domain, service, _, _ -> ran += "$domain.$service" }, navigate = {}, openMoreInfo = { ran += it }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        for (type in listOf("button", "tile")) {
            val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[{"type":"$type","entity":"light.a"},{"type":"$type","entity":"light.a"}]}"""))
            val v = SwipeCardView(ctx, config) { if (type == "button") dev.glassworks.engine.vitro.cards.ButtonCardView(ctx, it) else dev.glassworks.engine.vitro.cards.TileCardView(ctx, it) }
            activity.setContentView(v, ViewGroup.LayoutParams(300, 200))
            idle(32)
            ran.clear()
            touch(v, DOWN, 200, 10, 0, MOVE, 195, 30, 100, MOVE, 190, 50, 200, UP, 190, 50, 200)
            idle(1_000)
            assertEquals(type, emptyList<String>(), ran)
            touch(v, DOWN, 200, 20, 0, UP, 200, 20, 50)
            idle(1_000)
            assertEquals("$type: a tap", 1, ran.size)
        }
    }

    /** Once it's the pager's swipe, a page that scrolls can't take it over as the finger curves. */
    @Test fun aPageThatScrollsLeavesASwipeAlone() {
        for (button in listOf(true, false)) {
            val v = pager(3, button = button)
            (v.parent as ViewGroup).removeView(v)
            val scroll = android.widget.ScrollView(activity)
            val column = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
            column.addView(v, 300, 100)
            column.addView(View(activity), 300, 2_000)
            scroll.addView(column)
            activity.setContentView(scroll, ViewGroup.LayoutParams(300, 300))
            idle(32)
            touch(scroll, DOWN, 250, 90, 0, MOVE, 225, 88, 50, MOVE, 205, 50, 100, MOVE, 195, 10, 150, UP, 195, 10, 150)
            assertEquals("a button: $button", 0, scroll.scrollY)
            assertEquals("a button: $button", 1, page(v))
        }
    }

    /** `.swiper-pagination` lies over the cards, across the whole pager. */
    @Test fun aTapOnThePaginationNeverReachesTheCard() {
        var taps = 0
        fun tapped(v: SwipeCardView): SwipeCardView = v.also { taps = 0; for (i in 0 until it.childCount) it.getChildAt(i).setOnClickListener { taps++ } }
        val y = 80
        for (type in listOf("bullets", "fraction")) for (clickable in listOf(true, false)) {
            val what = "$type, clickable $clickable"
            val v = tapped(pager(3, """{"pagination":{"type":"$type","clickable":$clickable}}""", button = true))
            touch(v, DOWN, 166, y, 0, UP, 166, y, 50)
            assertEquals(what, if (clickable && type == "bullets") 2 else 0, page(v))
            touch(v, DOWN, 20, y, 0, UP, 20, y, 50)
            idle(100)
            assertEquals(what, 0, taps)
            touch(v, DOWN, 20, 30, 0, UP, 20, 30, 50)
            idle(100)
            assertEquals("$what: above it, the card", 1, taps)
        }
        val v = tapped(pager(3, """{"pagination":{"clickable":true}}""", button = true))
        touch(v, DOWN, 166, y, 0, UP, 150, y, 50)
        assertEquals("lifted on another dot", 0, page(v))
        touch(v, DOWN, 166, y, 0, MOVE, 100, y, 50, UP, 100, y, 80)
        assertEquals("a swipe from the dots", 1, page(v))
        val none = tapped(pager(3, button = true))
        touch(none, DOWN, 166, y, 0, UP, 166, y, 50)
        idle(100)
        assertEquals("no pagination", 1, taps)
    }

    /** Measured in Home Assistant's page: with one page the bullets' line has no height, and "1 / 1" still takes the tap. */
    @Test fun withOnePageTheBulletsLineIsTheCards() {
        fun taps(cards: Int, parameters: String): Int {
            var taps = 0
            val v = pager(cards, parameters, button = true)
            for (i in 0 until v.childCount) v.getChildAt(i).setOnClickListener { taps++ }
            for (x in listOf(20, 150)) touch(v, DOWN, x, 80, 0, UP, x, 80, 50)
            idle(100)
            return taps
        }
        assertEquals("one card", 2, taps(1, """{"pagination":{"clickable":true}}"""))
        assertEquals("one card in a loop", 2, taps(1, """{"pagination":{},"loop":true}"""))
        assertEquals("all cards at once", 2, taps(3, """{"pagination":{},"slidesPerView":3}"""))
        assertEquals("1 / 1", 0, taps(1, """{"pagination":{"type":"fraction"}}"""))
        assertEquals("two pages", 0, taps(2, """{"pagination":{}}"""))
    }

    /** `targetTouches.length > 1` moves nothing, and the first finger to lift ends the swipe. */
    @Test fun aSecondFingerMovesNothing() {
        for (button in listOf(true, false)) {
            val v = pager(3, button = button)
            touch(v, DOWN, 200, 50, 0, MOVE, 180, 50, 400)
            assertEquals(-20, lefts(v)[0])
            two(v, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 180, 280, 420)
            two(v, MotionEvent.ACTION_MOVE, 100, 290, 440)
            assertEquals("a button: $button", -20, lefts(v)[0])
            two(v, MotionEvent.ACTION_POINTER_UP, 100, 290, 460)
            touch(v, MOVE, 290, 50, 480, MOVE, 60, 50, 500, UP, 60, 50, 520)
            assertEquals("a button: $button, sprung back", 0, page(v))
        }
    }

    @Test fun aPagerThatLeavesInMidTurnComesBackOnItsPage() {
        val v = pager(3)
        val root = v.parent as ViewGroup
        fun away() { root.removeView(v); idle(32); root.addView(v, ViewGroup.LayoutParams(300, 100)); idle(32) }
        drag(v, 250f, 200f, 100)
        idle(80)
        assertTrue("on its way", lefts(v)[1] > 0)
        away()
        assertEquals(listOf(-300, 0, 300), lefts(v))
        drag(v, 250f, 200f, 100, up = false)
        away()
        assertEquals("under a finger", listOf(-300, 0, 300), lefts(v))
    }

    @Test fun withLoopOneCardStaysAndTwoShareTheWayRound() {
        val one = pager(1, """{"loop":true,"autoplay":{"delay":1000}}""")
        for (k in 0 until 20) { idle(100); assertEquals(0, lefts(one)[0]) }
        val v = pager(2, """{"loop":true,"slidesPerView":2,"speed":1000,"autoplay":{"delay":1000}}""")
        v.getChildAt(0).setBackgroundColor(android.graphics.Color.RED)
        v.getChildAt(1).setBackgroundColor(android.graphics.Color.BLUE)
        assertEquals(listOf(0, 150), lefts(v))
        idle(1_000 + 300)
        val at = lefts(v)[0]
        assertTrue("$at", at in -149..-1)
        val b = android.graphics.Bitmap.createBitmap(300, 100, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(b))
        assertEquals("the first card comes in on the right as it leaves", android.graphics.Color.RED, b.getPixel(298, 50))
        assertEquals(android.graphics.Color.RED, b.getPixel(0, 50))
        idle(2_000 - 300)
        assertEquals(listOf(150, 0), lefts(v))
    }

    @Test fun autoplaysOptions() {
        fun after(options: String, ms: Long, cards: Int = 3, more: String = "", start: Int = 1): SwipeCardView =
            pager(cards, """{"autoplay":{$options}$more}""", extra = ""","start_card":$start""").also { idle(ms) }
        assertEquals("a delay as text", 1, page(after(""""delay":"1000"""", 500)))
        assertFalse("off", after(""""delay":1000,"enabled":false""", 1_400).autoplayPosted)
        assertEquals("backward, from the first to the last", 2, lefts(after(""""delay":1000,"reverseDirection":true""", 1_400)).indexOf(0))
        assertEquals("backward", 1, lefts(after(""""delay":1000,"reverseDirection":true""", 1_400, start = 3)).indexOf(0))
        assertEquals("backward in a loop", 2, lefts(after(""""delay":1000,"reverseDirection":true""", 1_400, more = ""","loop":true""")).indexOf(0))
        val ends = after(""""delay":1000,"stopOnLastSlide":true""", 6_000)
        assertEquals("stays on the last", 2, lefts(ends).indexOf(0))
        assertFalse(ends.autoplayPosted)
        val quick = after(""""delay":1000,"waitForTransition":false""", 2_100, more = ""","speed":600""")
        assertTrue("the second wait began with the first turn: ${lefts(quick)}", lefts(quick)[1] < 0)
    }

    /** `disableOnInteraction: false`: autoplay waits out the swipe, and its own delay after it. */
    @Test fun autoplayGoesOnAfterASwipeWhenAsked() {
        val v = pager(5, """{"autoplay":{"delay":1000,"disableOnInteraction":false}}""")
        drag(v, 250f, 200f, 100, up = false)
        idle(3_000)
        assertEquals("held under the finger", -50, lefts(v)[0])
        touch(v, UP, 200, 50, 3_100)
        idle(300 + 900)
        assertEquals("sprung back", 0, lefts(v)[0])
        idle(500)
        assertEquals(1, lefts(v).indexOf(0))
    }

    @Test fun theSpaceCanBeAShareOfThePager() {
        val v = pager(3, """{"spaceBetween":"10%"}""")
        assertEquals(listOf(0, 330, 660), lefts(v))
    }

    /** `.swiper-container { overflow: hidden }`: the pages beside the shown one don't draw over the section next to it, which clips nothing. */
    @Test fun thePagesBesideTheShownOneAreCut() {
        for ((parameters, dragged) in listOf("{}" to 0, """{"spaceBetween":20}""" to -40, """{"loop":true}""" to 40)) {
            val v = pager(3, parameters)
            for (i in 0 until v.childCount) v.getChildAt(i).setBackgroundColor(Color.RED)
            (v.parent as ViewGroup).removeView(v)
            val section = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false; addView(v, FrameLayout.LayoutParams(300, 100).apply { leftMargin = 100; topMargin = 20 }) }
            activity.setContentView(section, ViewGroup.LayoutParams(500, 140))
            idle(32)
            if (dragged != 0) drag(v, 150f, 150f + dragged, 100, up = false)
            val drawn = Bitmap.createBitmap(500, 140, Bitmap.Config.ARGB_8888).also { section.draw(Canvas(it)) }
            val red = (0 until 140).flatMap { y -> (0 until 500).filter { x -> drawn.getPixel(x, y) == Color.RED }.map { it to y } }
            assertTrue("$parameters: its own page shows", (250 to 70) in red)
            assertEquals("$parameters: past its edge", emptyList<Pair<Int, Int>>(), red.filter { (x, y) -> x !in 100 until 400 || y !in 20 until 120 }.take(3))
        }
    }

    /** #4817: off-screen swipe-card slides pause timers/caches and catch up as soon as they slide into view. */
    @Test fun offScreenSlidesPauseAndResumeOnSwipeDragLoopMultiViewAndCull() {
        val store = EntityStore().apply {
            for (i in 0..2) putLocal(EntityState("lock.door_$i", "unlocked", mapOf("friendly_name" to "Door $i"), lastChanged = 1_700_000_000.0))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            now = { 1_700_000_300_000L },
        )
        fun cardPager(parameters: String = "{}"): Pair<SwipeCardView, List<AlertCardView>> {
            val cards = (0..2).joinToString(",") { """{"type":"alert","entity":"lock.door_$it"}""" }
            val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":$parameters,"cards":[$cards]}"""))
            val built = ArrayList<AlertCardView>()
            val pager = SwipeCardView(ctx, cfg) { c -> AlertCardView(ctx, c).also { built += it } }
            activity.setContentView(pager, ViewGroup.LayoutParams(300, 120))
            idle(32)
            return pager to built
        }

        // 1) Initial state: only slide 0 runs; slides 1 & 2 are paused with timers stopped.
        val (p, alerts) = cardPager()
        assertEquals(listOf(false, true, true), alerts.map { it.paused })
        assertEquals(listOf(true, false, false), alerts.map { it.tickPosted })

        // 2) Partial drag immediately un-pauses the incoming slide before it finishes settling.
        drag(p, 250f, 220f, 100, up = false)
        assertEquals("slide 1 wakes as it enters viewport", listOf(false, false, true), alerts.map { it.paused })
        assertTrue(alerts[1].tickPosted)

        // 3) Completing swipe to slide 1 pauses slide 0 and keeps slide 1 running.
        drag(p, 250f, 50f, 150)
        assertEquals(1, page(p))
        assertEquals(listOf(true, false, true), alerts.map { it.paused })
        assertEquals(listOf(false, true, false), alerts.map { it.tickPosted })

        // 4) Composes cleanly with ViewportCull (setCulled) and VitroView (setViewHidden): un-culling resumes only active slide.
        alerts.forEach { it.setCulled(true) }
        assertEquals(listOf(true, true, true), alerts.map { it.paused })
        alerts.forEach { it.setCulled(false) }
        assertEquals("inactive slides stay paused after un-cull", listOf(true, false, true), alerts.map { it.paused })
        alerts.forEach { it.setViewHidden(true) }
        assertEquals(listOf(true, true, true), alerts.map { it.paused })
        alerts.forEach { it.setViewHidden(false) }
        assertEquals("inactive slides stay paused after view shown", listOf(true, false, true), alerts.map { it.paused })

        // 5) slidesPerView: 1.5 shows slides 0 and 1, pauses slide 2; swiping to page 1 hides slide 0 and wakes slide 2.
        val (multi, mAlerts) = cardPager("""{"slidesPerView":1.5}""")
        assertEquals(listOf(false, false, true), mAlerts.map { it.paused })
        drag(multi, 250f, 220f, 100)
        idle(1_000)
        assertEquals(listOf(true, false, false), mAlerts.map { it.paused })

        // 6) loop: true dragging backwards from slide 0 wraps slide 2 into view via drawTheOtherEnd and wakes it.
        val (looped, lAlerts) = cardPager("""{"loop":true}""")
        assertEquals(listOf(false, true, true), lAlerts.map { it.paused })
        drag(looped, 100f, 140f, 100, up = false)
        assertFalse("wrapped slide 2 wakes during loop drag", lAlerts[2].paused)

        // 7) Nested SwipeCard: hiding outer slide pauses inner autoplay and inner active slide; returning restores only inner active slide.
        val innerBuilt = ArrayList<AlertCardView>()
        val innerCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":{"autoplay":{"delay":1000}},"cards":[{"type":"alert","entity":"lock.door_0"},{"type":"alert","entity":"lock.door_1"}]}"""))
        val inner = SwipeCardView(ctx, innerCfg) { c -> AlertCardView(ctx, c).also { innerBuilt += it } }
        val outerCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":{},"cards":[{"type":"alert","entity":"lock.door_2"},{"type":"markdown","content":"inner"}]}"""))
        var slot = 0
        val outer = SwipeCardView(ctx, outerCfg) { c -> if (slot++ == 0) AlertCardView(ctx, c) else inner }
        activity.setContentView(outer, ViewGroup.LayoutParams(300, 120))
        idle(32)
        assertFalse("inner autoplay paused while outer slide 1 is off-screen", inner.autoplayPosted)
        assertEquals(listOf(true, true), innerBuilt.map { it.paused })
        drag(outer, 250f, 50f, 150)
        assertEquals(1, page(outer))
        assertTrue("inner autoplay resumes when outer slide 1 shows", inner.autoplayPosted)
        assertEquals("only inner active slide wakes", listOf(false, true), innerBuilt.map { it.paused })

        // 8) RTL: slide 0 active, slides 1 & 2 paused.
        val savedLocale = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            val (rtlPager, rtlAlerts) = cardPager()
            assertEquals(listOf(false, true, true), rtlAlerts.map { it.paused })
            drag(rtlPager, 50f, 250f, 150)
            idle(1_000)
            assertEquals(listOf(true, false, true), rtlAlerts.map { it.paused })
        } finally {
            HaLocale.set(savedLocale, notify = false)
        }

        // 9) Off-screen slides skip drawChild so paused cards don't re-draw or re-allocate cached bitmaps behind the clip.
        val draws = IntArray(2)
        val drawCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[{"type":"markdown","content":"0"},{"type":"markdown","content":"1"}]}"""))
        var drawSlot = 0
        val drawPager = SwipeCardView(ctx, drawCfg) {
            val idx = drawSlot++
            object : View(activity) {
                init { minimumHeight = 40 }
                override fun onDraw(canvas: Canvas) { draws[idx]++ }
            }
        }
        activity.setContentView(drawPager, ViewGroup.LayoutParams(300, 120))
        idle(32)
        val bmp = Bitmap.createBitmap(300, 120, Bitmap.Config.ARGB_8888)
        drawPager.draw(Canvas(bmp))
        assertTrue("active slide drew", draws[0] > 0)
        assertEquals("off-screen slide skipped draw", 0, draws[1])
        drag(drawPager, 250f, 220f, 100, up = false)
        drawPager.draw(Canvas(bmp))
        assertTrue("incoming slide draws during drag", draws[1] > 0)

        // 10) Dynamic child replacement (auto-entities / entity-filter via ViewportCull.contentChanged) inside an off-screen slide pauses immediately and unpauses cleanly.
        val holder = FrameLayout(activity)
        val dynCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[{"type":"alert","entity":"lock.door_0"},{"type":"markdown","content":"dyn"}]}"""))
        var dynSlot = 0
        val dynPager = SwipeCardView(ctx, dynCfg) { c -> if (dynSlot++ == 0) AlertCardView(ctx, c) else holder }
        activity.setContentView(dynPager, ViewGroup.LayoutParams(300, 120))
        idle(32)
        val added = AlertCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"alert","entity":"lock.door_1"}""")))
        holder.addView(added)
        dev.glassworks.engine.vitro.ui.ViewportCull.contentChanged(holder)
        assertTrue("dynamically added child in hidden slide pauses immediately", added.paused)
        assertFalse("dynamically added child's timer is not posted", added.tickPosted)
        // Idempotent: a second contentChanged doesn't double-count.
        dev.glassworks.engine.vitro.ui.ViewportCull.contentChanged(holder)
        drag(dynPager, 250f, 50f, 150)
        assertFalse("dynamically added child resumes cleanly when swiped into view", added.paused)
        assertTrue(added.tickPosted)
    }

    /** #4817: off-screen slides still apply live content/template changes so the pager keeps its tallest-slide height without jumping on swipe. */
    @Test fun offScreenSlideContentUpdatesGrowPagerWithoutJumpingOnSwipe() {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.a", "10", mapOf("friendly_name" to "A")))
            putLocal(EntityState("sensor.b", "20", mapOf("friendly_name" to "B")))
            putLocal(EntityState("sensor.c", "30", mapOf("friendly_name" to "C")))
            putLocal(EntityState("binary_sensor.extra", "off", mapOf("friendly_name" to "Extra")))
        }
        val listeners = ArrayList<(String) -> Unit>()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, cb -> listeners += cb; { listeners -= cb } },
        )

        // 1) Markdown template answered 500 ms after first layout with 6 lines grows the pager immediately while slide 1 stays paused.
        val mdCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[
            {"type":"markdown","content":"One"},
            {"type":"markdown","content":"{{ states('sensor.note') }}"}
        ]}"""))
        val mdCards = ArrayList<dev.glassworks.engine.vitro.cards.MarkdownCardView>()
        val mdPager = SwipeCardView(ctx, mdCfg) { c -> dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx, c).also { mdCards += it } }
        activity.setContentView(mdPager, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle(32)
        val mdBefore = mdPager.height
        assertTrue("slide 1 paused before template arrives", mdCards[1].paused)
        assertTrue("template subscribed", listeners.isNotEmpty())
        idle(500)
        listeners.last().invoke("Line 1\n\nLine 2\n\nLine 3\n\nLine 4\n\nLine 5\n\nLine 6")
        idle(64)
        val mdAfter = mdPager.height
        assertTrue("slide 1 stays paused while off-screen", mdCards[1].paused)
        assertTrue("pager grew when off-screen template answered ($mdBefore -> $mdAfter)", mdAfter > mdBefore)
        assertEquals("pager matches off-screen slide height", mdCards[1].height, mdAfter)
        drag(mdPager, 250f, 50f, 150)
        assertEquals(1, page(mdPager))
        assertEquals("no height jump when swiping to slide 1", mdAfter, mdPager.height)

        // 2) Entities card gaining rows on state change grows the pager immediately while slide 1 stays paused.
        val entCfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[
            {"type":"markdown","content":"One"},
            {"type":"entities","entities":[
                "sensor.a",
                {"type":"conditional","conditions":[{"entity":"binary_sensor.extra","state":"on"}],"row":{"entity":"sensor.b"}},
                {"type":"conditional","conditions":[{"entity":"binary_sensor.extra","state":"on"}],"row":{"entity":"sensor.c"}}
            ]}
        ]}"""))
        lateinit var entCard: dev.glassworks.engine.vitro.cards.EntitiesCardView
        var slot = 0
        val entPager = SwipeCardView(ctx, entCfg) { c ->
            if (slot++ == 0) dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx, c)
            else dev.glassworks.engine.vitro.cards.EntitiesCardView(ctx, c).also { entCard = it }
        }
        activity.setContentView(entPager, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle(32)
        val entBefore = entPager.height
        assertTrue("entities slide paused while off-screen", entCard.paused)
        store.putLocal(EntityState("binary_sensor.extra", "on", mapOf("friendly_name" to "Extra")))
        idle(64)
        val entAfter = entPager.height
        assertTrue("entities slide stays paused while off-screen", entCard.paused)
        assertTrue("pager grew when off-screen entities card gained rows ($entBefore -> $entAfter)", entAfter > entBefore)
        assertEquals("pager matches off-screen entities height", entCard.height, entAfter)
        drag(entPager, 250f, 50f, 150)
        assertEquals(1, page(entPager))
        assertEquals("no height jump when swiping to entities slide", entAfter, entPager.height)
    }

    /** #4817: neighbor slide shadows still reach into the pager at small gaps, while slides whose painted area clears the pager skip drawing. */
    @Test fun offScreenNeighborShadowReachesIntoPagerAtSmallGaps() {
        val shadowTheme = ThemeResolver.resolve(
            ThemeCatalog(
                defaultTheme = "Shadowed",
                defaultDarkTheme = "Shadowed",
                themes = mapOf("Shadowed" to ThemeCatalog.ThemeDefinition(base = mapOf(
                    "ha-card-background" to "rgba(0, 0, 0, 0)",
                    "ha-card-border-width" to "1px",
                    "ha-card-border-color" to "rgba(0, 0, 0, 0)",
                    "ha-card-box-shadow" to "0px 0px 12px 4px rgba(255, 0, 0, 1)",
                ))),
            ),
            true,
        )
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = shadowTheme, resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        fun runGap(gap: Int, spill: Boolean = false): Pair<Boolean, IntArray> {
            val draws = IntArray(3)
            val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":{"spaceBetween":$gap},"cards":[
                {"type":"markdown","content":"0"},{"type":"markdown","content":"1"},{"type":"markdown","content":"2"}
            ]}"""))
            var idx = 0
            val pager = SwipeCardView(ctx, cfg) {
                val k = idx++
                if (k == 0) {
                    object : View(activity) {
                        init { minimumHeight = 80 }
                        override fun onDraw(canvas: Canvas) { draws[0]++ }
                    }
                } else {
                    object : dev.glassworks.engine.vitro.ui.CardSurface(ctx) {
                        init {
                            contentSpills = spill && k == 1
                            addView(View(ctx.context).apply { minimumHeight = 80 }, LayoutParams(LayoutParams.MATCH_PARENT, 80))
                        }
                        override fun dispatchDraw(canvas: Canvas) {
                            draws[k]++
                            super.dispatchDraw(canvas)
                        }
                    }
                }
            }
            activity.setContentView(pager, ViewGroup.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
            idle(32)
            assertTrue("gap=$gap: slide 1 paused", (pager.getChildAt(1) as dev.glassworks.engine.vitro.ui.CardSurface).paused)
            assertTrue("gap=$gap: slide 2 paused", (pager.getChildAt(2) as dev.glassworks.engine.vitro.ui.CardSurface).paused)
            draws.fill(0)
            val bmp = Bitmap.createBitmap(300, pager.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            pager.draw(Canvas(bmp))
            val hasRedAtRightEdge = (0 until bmp.height).any { y ->
                val p = bmp.getPixel(299, y)
                Color.alpha(p) > 0 && Color.red(p) > 0
            }
            return hasRedAtRightEdge to draws
        }

        val (red0, draws0) = runGap(0)
        assertTrue("gap=0: neighbor shadow reaches into pager", red0)
        assertTrue("gap=0: slide 1 drew for its shadow", draws0[1] > 0)
        assertEquals("gap=0: far slide 2 skipped draw", 0, draws0[2])

        val (red8, draws8) = runGap(8)
        assertTrue("gap=8: neighbor shadow reaches into pager", red8)
        assertTrue("gap=8: slide 1 drew for its shadow", draws8[1] > 0)
        assertEquals("gap=8: far slide 2 skipped draw", 0, draws8[2])

        // The second slide can paint outside its box even with no finite bound on that distance.
        assertTrue("a spilling neighbor still casts its shadow", runGap(8, spill = true).first)

        val (red40, draws40) = runGap(40)
        assertFalse("gap=40: neighbor shadow clears pager", red40)
        assertEquals("gap=40: slide 1 skipped draw once shadow clears pager", 0, draws40[1])
        assertEquals("gap=40: far slide 2 skipped draw", 0, draws40[2])
    }

    @Test @Config(qualifiers = "w1000dp-h400dp-mdpi")
    fun offScreenSlidesAreClippedOutOfVisibleRectsInNarrowPagerRtlLoopAndMultiPerView() {
        fun check(label: String, paramsJson: String, count: Int, rtl: Boolean = false, visibleIndices: Set<Int>, extra: ((SwipeCardView, List<View>) -> Unit)? = null) {
            val saved = HaLocale.current
            if (rtl) HaLocale.set(saved.copy(language = "he"), notify = false)
            try {
                val cardsJson = (0 until count).joinToString(",") { """{"type":"markdown","content":"$it"}""" }
                val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":$paramsJson,"cards":[$cardsJson]}"""))
                val leaves = ArrayList<View>()
                val ctx = VitroCardContext(
                    context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
                    theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
                    callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                )
                val pager = SwipeCardView(ctx, cfg) {
                    val leaf = View(activity).apply { minimumHeight = 80 }
                    leaves += leaf
                    android.widget.FrameLayout(activity).apply { addView(leaf, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 80)) }
                }
                val host = android.widget.FrameLayout(activity).apply {
                    clipChildren = false
                    addView(pager, android.widget.FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 350 })
                }
                activity.setContentView(host, ViewGroup.LayoutParams(1000, 400))
                idle(32)
                val global = android.graphics.Rect()
                val local = android.graphics.Rect()
                for (i in 0 until count) {
                    val want = i in visibleIndices
                    assertEquals("$label slide $i getGlobalVisibleRect", want, leaves[i].getGlobalVisibleRect(global))
                    assertEquals("$label slide $i getLocalVisibleRect", want, leaves[i].getLocalVisibleRect(local))
                }
                extra?.invoke(pager, leaves)
            } finally {
                HaLocale.set(saved, notify = false)
            }
        }

        check("narrow LTR", "{}", count = 2, visibleIndices = setOf(0)) { pager, leaves ->
            val evDown = MotionEvent.obtain(0, 0, DOWN, 280f, 40f, 0)
            val evMove = MotionEvent.obtain(0, 10, MOVE, 180f, 40f, 0)
            try {
                pager.onTouchEvent(evDown)
                pager.onTouchEvent(evMove)
            } finally {
                evDown.recycle()
                evMove.recycle()
            }
            val local = android.graphics.Rect()
            assertTrue("dragged-in slide 1 has visible rect", leaves[1].getLocalVisibleRect(local))
            assertEquals("dragged-in slide 1 clipped to visible 100 px", android.graphics.Rect(0, 0, 100, 80), local)
        }
        check("narrow RTL", "{}", count = 2, rtl = true, visibleIndices = setOf(0))
        check("loop", """{"loop":true}""", count = 3, visibleIndices = setOf(0))
        check("slidesPerView=2", """{"slidesPerView":2}""", count = 3, visibleIndices = setOf(0, 1))
        check("slidesPerView=1.5", """{"slidesPerView":1.5}""", count = 3, visibleIndices = setOf(0, 1))
    }

    @Test fun growingLiveShadowRecordsThePagerAgainWhenTheNeighborWasSkipped() {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":{"spaceBetween":24},
            "cards":[{"type":"markdown","content":"0"},{"type":"markdown","content":"1"}]}"""))
        val neighbor = dev.glassworks.engine.vitro.ui.CardSurface(ctx).apply {
            minimumHeight = 80
            applyStyleCss("ha-card { box-shadow: 0px 0px 2px 2px red; }")
        }
        var first = true
        var recordings = 0
        val pager = SwipeCardView(ctx, cfg) {
            if (first) View(activity).apply { first = false; minimumHeight = 80 } else neighbor
        }
        pager.background = object : android.graphics.drawable.ColorDrawable(Color.WHITE) {
            override fun draw(canvas: Canvas) { recordings++; super.draw(canvas) }
        }
        activity.setContentView(pager, ViewGroup.LayoutParams(300, 100))
        idle(32)
        hardwareFrame(pager)
        assertTrue("initial pager recording", recordings > 0)
        assertTrue(neighbor.paused && neighbor.shadowReachPx in 1..24)
        val before = recordings
        neighbor.applyStyleCss("ha-card { box-shadow: 0px 0px 24px 16px red; }")
        assertTrue(neighbor.shadowReachPx > 24)
        hardwareFrame(pager)
        assertTrue("the pager must now include the neighboring shadow", recordings > before)
    }

    @Test
    fun slideWithThemeShadowRedrawsColorAndChildChangesOnHardwareCanvas() {
        val theme = ThemeResolver.resolve(
            ThemeCatalog(
                defaultTheme = "Shadowed",
                defaultDarkTheme = "Shadowed",
                themes = mapOf("Shadowed" to ThemeCatalog.ThemeDefinition(base = mapOf(
                    "ha-card-box-shadow" to "0px 0px 12px 4px rgba(255, 0, 0, 1)",
                ))),
            ),
            false,
        )
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = theme, resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        var fillColor = Color.BLUE
        var lastRecordedColor = 0
        var cardDraws = 0
        var badgeDraws = 0
        val badge = object : View(activity) {
            init { visibility = View.GONE }
            override fun onDraw(canvas: Canvas) {
                badgeDraws++
                canvas.drawColor(Color.GREEN)
            }
        }
        lateinit var slideCard: dev.glassworks.engine.vitro.ui.CardSurface
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[{"type":"markdown","content":"0"},{"type":"markdown","content":"1"}]}"""))
        var idx = 0
        val pager = SwipeCardView(ctx, cfg) {
            val k = idx++
            object : dev.glassworks.engine.vitro.ui.CardSurface(ctx) {
                init {
                    if (k == 0) {
                        slideCard = this
                        addView(badge, LayoutParams(40, 40))
                    } else {
                        addView(View(ctx.context).apply { minimumHeight = 80 }, LayoutParams(LayoutParams.MATCH_PARENT, 80))
                    }
                }
                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    if (k == 0) {
                        cardDraws++
                        lastRecordedColor = fillColor
                        val p = android.graphics.Paint().apply { color = fillColor }
                        canvas.drawRect(60f, 10f, 120f, 70f, p)
                    }
                }
            }.apply { minimumHeight = 80 }
        }
        activity.setContentView(pager, ViewGroup.LayoutParams(300, 100))
        idle(32)

        val renderNodeField = View::class.java.getDeclaredField("mRenderNode").apply { isAccessible = true }
        fun hasDisplayList(v: View) = (renderNodeField.get(v) as android.graphics.RenderNode).hasDisplayList()

        // Frame 1: hardware display-list pass records pager and references the slide's own RenderNode.
        hardwareFrame(pager)
        assertEquals("frame 1 recorded blue", Color.BLUE, lastRecordedColor)
        assertTrue("slide card owns a live RenderNode referenced by pager", hasDisplayList(slideCard))
        assertEquals("frame 1 hidden badge not drawn", 0, badgeDraws)

        // Frame 2: invalidate ONLY the slide card (color change), never invalidating the pager.
        val drawsAfterFrame1 = cardDraws
        fillColor = Color.MAGENTA
        slideCard.invalidate()
        hardwareFrame(pager)
        assertTrue("frame 2 re-recorded slide card without redrawing pager", cardDraws > drawsAfterFrame1)
        assertEquals("frame 2 recorded magenta", Color.MAGENTA, lastRecordedColor)

        // Frame 3: show a child inside the slide card, then hide it again.
        val drawsAfterFrame2 = cardDraws
        badge.visibility = View.VISIBLE
        idle(32)
        hardwareFrame(pager)
        assertTrue("frame 3 recorded shown badge", badgeDraws > 0)
        assertTrue("frame 3 re-recorded slide card for shown badge", cardDraws > drawsAfterFrame2)

        val drawsAfterFrame3 = cardDraws
        val badgeDrawsAfterFrame3 = badgeDraws
        badge.visibility = View.GONE
        idle(32)
        hardwareFrame(pager)
        assertTrue("frame 4 re-recorded slide card for hidden badge", cardDraws > drawsAfterFrame3)
        assertEquals("frame 4 hidden badge no longer drawn", badgeDrawsAfterFrame3, badgeDraws)
    }

    private companion object {
        const val DOWN = MotionEvent.ACTION_DOWN
        const val MOVE = MotionEvent.ACTION_MOVE
        const val UP = MotionEvent.ACTION_UP
    }
}
