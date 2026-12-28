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
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.Backdrop
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.IslandLoad
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What an island's page paints under its card, and where it sits in its card. The page draws the card's whole
 * `ha-card`, so it fills the card from its outer edge. Gecko gives the page an opaque canvas, so the page paints what
 * lies under the island itself: the one color there (the view's, or a stack-in-card's own fill under the cards it
 * holds), or on a view that isn't one color (a gradient) the view's own background, placed where the island sits.
 * Found by the device parity run's island cards in containers (#1226, #1255, #1211).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandBackdropTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        showWindow(activity.window.decorView)
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
    }

    private val WebIslandCardView.coldFill get() = getChildAt(0)?.let { IslandLoad.of(it)?.fill }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun context(dark: Boolean = true, viewBackground: String? = null, opened: (RecordingPage) -> Unit = {}) = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), dark, viewBackground = viewBackground), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = islands, openIslandPage = { RecordingPage(activity).also(opened) },
    )

    private fun lockCard() = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}"""))

    /** What a page connecting now is sent, the main thread's part included. */
    private fun connect(): List<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it }
        idle()
        return sent
    }

    /** The theme message a page connecting now gets: its `css`. */
    private fun themeCssSent(): String = connect().first { it.optString("type") == "theme" }.getString("css")

    private fun show(v: View, widthPx: Int = 600) {
        val root = FrameLayout(activity)
        root.addView(v, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, widthPx, root.measuredHeight)
    }

    @Test
    fun thePageFillsTheCardFromItsOuterEdgeNotOneBorderIn() {
        // HA's theme gives the card a 1 px border: the page draws it itself, so the frame doesn't inset it by one more.
        val ctx = context()
        assertTrue("the theme has a border", ctx.theme.cardBorderWidthDp > 0f)
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val page = island.getChildAt(0)
        assertEquals(0, page.left)
        assertEquals(0, page.top)
        assertEquals(island.width, page.width)
        assertEquals("as tall as the page", page.height, island.height)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun theFillUsesTheCardsWholeSlotAtEveryDensityAndBorder() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f, 3f)) {
                metrics.density = density
                for (border in listOf(0, 1, 4)) {
                    lateinit var page: RecordingPage
                    val ctx = context { page = it }
                    assertEquals(density, ctx.dp, 0f)
                    val card = WebIslandCardView(ctx, lockCard())
                    card.applyStyleCss("ha-card { background: #2468ac; border: ${border}px solid red; }")
                    show(card, widthPx = 337)
                    assertEquals(Color.rgb(36, 104, 172), page.surfaceFill)
                    assertEquals(listOf(0, 0, 337, card.height), page.view.run { listOf(left, top, right, bottom) })
                    assertEquals(1, card.childCount)
                    card.release()
                }
            }
        } finally {
            metrics.density = original
        }
    }

    @Test
    fun thePageClearsToTheResolvedFillEvenWhenThePageDrawsItsOwnCard() {
        lateinit var page: RecordingPage
        val card = WebIslandCardView(context(viewBackground = "#244060") { page = it }, lockCard())
        show(card)
        assertEquals(Color.rgb(28, 28, 28), page.surfaceFill)
        card.applyStyleCss("ha-card { background: rgba(255,255,255,.25); }")
        assertEquals(Color.rgb(91, 112, 136), page.surfaceFill)
        card.applyStyleCss("ha-card { background: transparent; }")
        assertEquals(Color.rgb(36, 64, 96), page.surfaceFill)
        card.applyStyleCss("ha-card { background: linear-gradient(to right, #245eaa, #d44b6c); }")
        assertEquals(Color.rgb(36, 94, 170), page.surfaceFill)
    }

    @Test
    fun aThemeChangeDuringTheWaitUsesTheNewFillWithoutCopyingPrivateContent() {
        lateinit var first: RecordingPage
        val dark = WebIslandCardView(context { first = it }, lockCard())
        show(dark)
        dark.showWaitingError("late")
        assertEquals(Color.rgb(28, 28, 28), first.surfaceFill)
        assertEquals(null, dark.handOff())
        assertTrue(first.closed)
        lateinit var next: RecordingPage
        val light = WebIslandCardView(context(dark = false) { next = it }, lockCard())
        (next.view as ViewGroup).addView(object : View(activity), dev.glassworks.engine.ShowsPrivate {})
        show(light)
        assertTrue(dev.glassworks.engine.ShowsPrivate.on(light))
        light.showWaitingError("late")
        light.scriptArrived()
        light.handleIslandMessage(JSONObject().put("type", "resize").put("height", 176)) {}
        idle()
        assertEquals(Color.WHITE, next.surfaceFill)
        assertEquals(0, next.captures)
        assertEquals(1, light.childCount)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun coldFillFollowsTheThemeAndLeavesAtPaintWaitOrStall() {
        fun cold(): WebIslandCardView = WebIslandCardView(context(), lockCard()).also {
            show(it)
            assertEquals(it.surfaceColor, it.coldFill!!.color)
        }
        val card = cold()
        card.applyStyleCss("ha-card { background: #2468ac; }")
        assertEquals(Color.rgb(36, 104, 172), card.coldFill!!.color)
        IslandLoad.of(card.getChildAt(0))!!.painted()
        assertEquals(null, card.coldFill)
        for (full in listOf(false, true)) {
            val measured = WebIslandCardView(context(), lockCard(), fillViewport = full)
            show(measured)
            measured.handleIslandMessage(JSONObject().put("type", "resize").put("height", 219)) {}
            idle()
            assertTrue("a measurement can precede paint", measured.coldFill != null)
            IslandLoad.of(measured.getChildAt(0))!!.painted()
            assertEquals(null, measured.coldFill)
        }
        val waiting = cold()
        waiting.showWaitingError("late")
        assertEquals(null, waiting.coldFill)
        val stalled = cold()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(IslandLoad.STALLED_MS + 1))
        assertEquals(null, stalled.coldFill)
        val removed = cold()
        (removed.parent as ViewGroup).removeView(removed)
        assertEquals(null, removed.coldFill)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun theDashboardScrollsThroughTheFillWithoutSendingBlindTaps() {
        val touch = mutableListOf<Int>()
        val card = WebIslandCardView(context { page ->
            page.view.setOnTouchListener { _, ev -> touch += ev.actionMasked; true }
        }, lockCard())
        val scroll = android.widget.ScrollView(activity)
        val column = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
        column.addView(card, 320, 240)
        column.addView(View(activity), 320, 800)
        scroll.addView(column)
        activity.setContentView(scroll)
        idle()
        scroll.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 320, 240)
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, ms: Long, y: Float) {
            val event = MotionEvent.obtain(at, at + ms, action, 80f, y, 0)
            try { scroll.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0, 145f)
        send(MotionEvent.ACTION_MOVE, 20, 80f)
        send(MotionEvent.ACTION_MOVE, 40, 20f)
        send(MotionEvent.ACTION_UP, 60, 20f)
        assertTrue(card.coldFill != null)
        assertTrue(touch.isEmpty())
        assertTrue(scroll.scrollY > 0)
        fun tap(paint: Boolean = false) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(at, at, action, 40f, 40f, 0)
                try { card.dispatchTouchEvent(event) } finally { event.recycle() }
                if (paint) IslandLoad.of(card.getChildAt(0))!!.painted()
            }
        }
        tap(paint = true)
        assertTrue("down on the fill, up on the page", touch.isEmpty())
        tap()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), touch)
        touch.clear()
        card.showWaitingError("late")
        tap()
        assertTrue("waiting tile", touch.isEmpty())
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun aPaintBelongsToThePageAcrossAttachVisibilityAndHandoff() {
        for (events in listOf(
            "paint attach hide show detach attach release" to "0000000",
            "connect attach hide pause show paint release" to "0100100",
            "attach off pause on detach attach paint release" to "10010100",
            "attach sleep pause wake paint release" to "100100",
            "connect attach park paint adopt attach release" to "0100000",
            "connect attach park adopt attach theme paint release" to "01001100",
            "paint attach park adopt attach release" to "000010",
        )) {
            lateinit var page: RecordingPage
            val ctx = context { page = it }
            var card = WebIslandCardView(ctx, lockCard())
            var parked: WebIslandCardView.Island? = null
            val root = FrameLayout(activity)
            activity.setContentView(root)
            for ((index, event) in events.first.split(" ").withIndex()) {
                when (event) {
                    "connect" -> connect()
                    "attach" -> root.addView(card, 320, 160)
                    "hide" -> root.visibility = View.GONE
                    "show" -> root.visibility = View.VISIBLE
                    "pause" -> shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
                    "sleep" -> hideWindow(root)
                    "wake" -> showWindow(root)
                    "off" -> card.setShown(false)
                    "on" -> card.setShown(true)
                    "paint" -> IslandLoad.of(page.view)!!.painted()
                    "detach" -> root.removeView(card)
                    "park" -> parked = checkNotNull(card.handOff())
                    "adopt" -> card = WebIslandCardView(ctx, lockCard(), adopted = checkNotNull(parked))
                    "theme" -> card.applyStyleCss("ha-card { background: #456789; }")
                    "release" -> card.release()
                }
                val covered = events.second[index] == '1'
                val detail = "${events.first} after $event"
                assertEquals(detail, covered, card.coldFill != null)
                assertEquals(detail, null, page.view.clipBounds)
                assertEquals(detail, covered, page.view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                assertEquals(detail, ctx.px(160f), page.view.layoutParams.height)
                if (event == "theme") assertEquals(Color.rgb(69, 103, 137), page.surfaceFill)
            }
        }
    }

    @Test fun theWaitingTileStartsAtItsOwnHeightAndShrinksThePageOnlyOnce() {
        lateinit var page: RecordingPage
        val card = WebIslandCardView(context { page = it }, lockCard())
        show(card)
        val original = page.view.height
        card.showWaitingError("late")
        val tile = card.getChildAt(1)
        repeat(3) {
            val width = 500 + it
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST))
            card.layout(0, 0, width, card.measuredHeight)
            assertTrue(tile.height in 1 until original)
            assertEquals(original, page.view.height)
            assertEquals(1, page.view.clipBounds?.height())
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(48))
        assertEquals(1, page.view.height)
        card.scriptArrived()
        card.release()
        assertEquals(null, page.view.clipBounds)
    }

    @Test fun onlyShownTimeCountsTowardTheEscapeTimeout() {
        val card = WebIslandCardView(context(), lockCard())
        show(card)
        fun waitMs(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        waitMs(3000)
        card.setShown(false)
        waitMs(6000)
        card.setShown(true)
        waitMs(1750)
        assertTrue(card.coldFill != null)
        waitMs(500)
        assertEquals(null, card.coldFill)
    }

    @Test fun aPageCreatedBehindHomeAssistantWaitsForItsFirstVisiblePaint() {
        val surfaces = IslandSurfaces()
        val ctx = context { page ->
            surfaces.prepare(page.view)
            (page.view as ViewGroup).addView(android.view.SurfaceView(activity))
            surfaces.hide(page.view)
        }
        val card = WebIslandCardView(ctx, lockCard())
        show(card)
        val load = IslandLoad.of(card.getChildAt(0))!!
        assertEquals(null, load.fill)
        load.painted()
        surfaces.show()
        assertTrue("restored surface stays covered until JS frame reply", load.fill != null)
        load.composited()
        assertTrue("onFirstComposite is only a hint for JS-bridged islands", load.fill != null)
        load.frame(load.surfaceGen)
        assertEquals(null, load.fill)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun aRestoredSurfaceWaitsForBothFallbackHideAndFrameAndTimesOutAtFiveSeconds() {
        val surfaces = IslandSurfaces()
        val touches = mutableListOf<Int>()
        lateinit var page: RecordingPage
        lateinit var sv: android.view.SurfaceView
        val card = WebIslandCardView(context { p ->
            page = p
            surfaces.prepare(p.view)
            sv = android.view.SurfaceView(activity)
            (p.view as ViewGroup).addView(sv)
            p.view.addView(object : View(activity), dev.glassworks.engine.ShowsPrivate {})
            p.view.setOnTouchListener { _, ev -> touches += ev.actionMasked; true }
        }, lockCard())
        val baseBackground = card.background
        show(card)
        val sent = connect() as CopyOnWriteArrayList<JSONObject>
        val load = IslandLoad.of(page.view)!!
        load.painted()
        assertFalse(load.covered)

        // Frame first, then fallback hides: stays covered until both complete.
        surfaces.fallbackShowing()
        assertTrue(load.covered)
        assertTrue(load.hides(page.view))
        assertEquals(null, card.foreground)
        assertEquals(null, page.view.foreground)
        assertTrue(baseBackground === card.background)
        surfaces.hide(card)
        // Stale composite/frame while hidden must be ignored.
        load.composited()
        load.frame(load.surfaceGen)
        surfaces.show()
        assertTrue(load.covered)
        // Stale older surface generation and lone onFirstComposite do not uncover.
        load.frame(load.surfaceGen - 1)
        load.composited()
        assertTrue("wrong generation or composite alone does not uncover", load.covered)
        load.frame(load.surfaceGen)
        assertTrue("still waiting for fallback to hide", load.covered)
        surfaces.fallbackHidden()
        assertFalse(load.covered)

        // Fallback hides first, then frame arrives: stale older gen MUST be rejected even with fallback gone.
        surfaces.fallbackShowing()
        surfaces.hide(card)
        surfaces.show()
        surfaces.fallbackHidden()
        assertTrue("still waiting for restored surface frame", load.covered)
        load.frame(load.surfaceGen - 1)
        assertTrue("stale surfaceGen reply rejected after fallbackHidden", load.covered)
        load.frame(load.surfaceGen)
        assertFalse(load.covered)

        // surfaceDestroyed bumps surfaceGen once; surfaces.show() while waiting keeps that gen and sends ONE request at surfaceChanged.
        val holder = shadowOf(sv).fakeSurfaceHolder
        val genBeforeDestroy = load.surfaceGen
        sent.clear()
        surfaces.hide(card)
        holder.callbacks.toList().forEach { it.surfaceDestroyed(holder) }
        val genAfterDestroy = load.surfaceGen
        assertTrue("surfaceDestroyed increments surfaceGen", genAfterDestroy > genBeforeDestroy)
        surfaces.show()
        assertEquals("show() while surfaceWaiting does not double-bump surfaceGen", genAfterDestroy, load.surfaceGen)
        assertTrue(load.covered)
        assertEquals("no frame request while surface is destroyed", 0, sent.count { it.optString("type") == "frame" })
        load.frame(genBeforeDestroy)
        load.frame(load.surfaceGen)
        load.composited()
        assertTrue("replies rejected while no surface exists", load.covered)
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 200, 120) }
        val restoreReq = sent.filter { it.optString("type") == "frame" }
        assertEquals("one frame request on restored surfaceChanged", 1, restoreReq.size)
        assertEquals(load.surfaceGen, restoreReq.single().getInt("id"))
        assertEquals("restored surface asks with its real height", 120, restoreReq.single().getInt("height"))
        assertEquals("restored surface asks for 1 animation frame", 1, restoreReq.single().getInt("frames"))
        // Order 1: JS frame arrives before onFirstComposite -> stays covered until composite arrives.
        load.frame(load.surfaceGen)
        assertTrue("restored 1-frame reply still waits for onFirstComposite", load.covered)
        load.composited()
        assertFalse("uncovers once both 1-frame reply and composite arrived", load.covered)
        // Order 2: onFirstComposite arrives before JS frame -> stays covered until JS frame.
        holder.callbacks.toList().forEach { it.surfaceDestroyed(holder) }
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 200, 120) }
        load.composited()
        assertTrue("composite alone stays covered until 1-frame reply", load.covered)
        load.frame(load.surfaceGen)
        assertFalse(load.covered)

        // Stalled leave or missing frame: 5 s timeout uncovers and restores touch.
        surfaces.fallbackShowing()
        surfaces.hide(card)
        surfaces.show()
        val at = android.os.SystemClock.uptimeMillis()
        fun tap() {
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val ev = MotionEvent.obtain(at, at, a, 40f, 40f, 0)
                try { card.dispatchTouchEvent(ev) } finally { ev.recycle() }
            }
        }
        tap()
        assertTrue("touch blocked while covered", touches.isEmpty())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(IslandLoad.STALLED_MS + 1))
        assertFalse(load.covered)
        tap()
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), touches)
        card.setShown(false)
        card.setShown(true)
        assertFalse("timeout does not flash fill again on next show", load.covered)
        assertEquals(0, page.captures)
        assertTrue(dev.glassworks.engine.ShowsPrivate.on(card))
        card.release()
        assertEquals("released load is untracked immediately", 0, surfaces.trackedCount)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun anIframeCardCoversItsFrameRejectsPreSurfaceCompositeAndUnblocksOnError() {
        val surfaces = IslandSurfaces()
        val touches = mutableListOf<Int>()
        lateinit var page: RecordingPage
        lateinit var sv: android.view.SurfaceView
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.org/","title":"Weather"}"""))
        val card = IframeCardView(context { p ->
            page = p
            surfaces.prepare(p.view)
            sv = android.view.SurfaceView(activity)
            (p.view as ViewGroup).addView(sv)
            p.view.setOnTouchListener { _, ev -> touches += ev.actionMasked; true }
        }, cfg)
        val baseBackground = card.background
        show(card)
        val load = IslandLoad.of(page.view)!!
        assertTrue("iframe covers its cold load until first paint", load.covered)
        load.painted()
        assertFalse(load.covered)
        assertEquals(1, surfaces.trackedCount)

        surfaces.fallbackShowing()
        assertTrue(load.covered)
        assertEquals(null, load.fill)
        assertTrue(load.hides(page.view))
        assertEquals(null, card.foreground)
        assertEquals(null, page.view.foreground)
        assertTrue(baseBackground === card.background)
        val at = android.os.SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
        try { card.dispatchTouchEvent(down) } finally { down.recycle() }
        assertTrue(touches.isEmpty())

        // Stale onFirstComposite between surfaceDestroyed and surfaceChanged is rejected (Astra #7).
        surfaces.hide(card)
        val holder = shadowOf(sv).fakeSurfaceHolder
        holder.callbacks.toList().forEach { it.surfaceDestroyed(holder) }
        surfaces.show()
        surfaces.fallbackHidden()
        load.composited()
        assertTrue("pre-surfaceChanged composite must be rejected", load.covered)
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 200, 120) }
        load.composited()
        assertFalse(load.covered)
        assertFalse(load.hides(page.view))
        assertEquals(0, page.captures)

        // Failing while covered must release, unblock focus/input, and untrack (Astra #6).
        surfaces.fallbackShowing()
        assertTrue(load.covered)
        assertEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, card.descendantFocusability)
        card.showErrorTile()
        assertFalse(load.covered)
        assertNotEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, card.descendantFocusability)
        assertEquals(0, surfaces.trackedCount)
    }

    @Test fun quickCancelLeavesNativeCardsAndScrolledOffIslandsUncovered() {
        val surfaces = IslandSurfaces()
        val root = FrameLayout(activity)
        val nativeCard = dev.glassworks.engine.vitro.ui.CardSurface(context())
        val baseNativeBg = nativeCard.background
        lateinit var visiblePage: RecordingPage
        lateinit var offscreenPage: RecordingPage
        val visible = WebIslandCardView(context { visiblePage = it; surfaces.prepare(it.view) }, lockCard())
        val offscreen = WebIslandCardView(context { offscreenPage = it; surfaces.prepare(it.view) }, lockCard())
        root.addView(nativeCard, 320, 160)
        root.addView(visible, 320, 160)
        root.addView(offscreen, 320, 160)
        activity.setContentView(root)
        idle()
        IslandLoad.of(visiblePage.view)!!.painted()
        IslandLoad.of(offscreenPage.view)!!.painted()
        offscreen.setShown(false)

        surfaces.fallbackShowing()
        assertTrue("visible island covered while fallback overlaps", IslandLoad.of(visiblePage.view)!!.covered)
        assertFalse("off-screen island not covered", IslandLoad.of(offscreenPage.view)!!.covered)
        assertTrue(baseNativeBg === nativeCard.background)
        assertEquals(null, nativeCard.foreground)

        // Quick cancel before hide(): uncovers immediately and scrolling back never flashes.
        surfaces.fallbackHidden()
        assertFalse(IslandLoad.of(visiblePage.view)!!.covered)
        offscreen.setShown(true)
        assertFalse(IslandLoad.of(offscreenPage.view)!!.covered)
    }

    @Test fun lateScriptGrowthDefersOnceHandlesShrinkBackSetActiveAndFallbackOverlap() {
        val surfaces = IslandSurfaces()
        lateinit var page: RecordingPage
        val card = WebIslandCardView(context { page = it; surfaces.prepare(it.view) }, lockCard())
        show(card)
        val sent = connect() as CopyOnWriteArrayList<JSONObject>
        val load = IslandLoad.of(page.view)!!
        load.painted()
        assertFalse(load.covered)

        // 1. Late script arriving while HA fallback is still visible stays covered (Astra #5).
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 80)
        surfaces.fallbackShowing()
        card.scriptArrived()
        assertTrue("late script during pending fallback hide stays covered", load.covered)
        surfaces.fallbackHidden()
        assertFalse(load.covered)

        // 2. Grow 56 px -> 176 px with connected bridge: ZERO requests while deferred, ONE request with height=176 & frames=2 after layout.
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.scriptArrived()
        // First resize 1 -> 56 lays out immediately and asks once for height=56, frames=2.
        sent.clear()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        assertTrue(load.covered)
        val firstGrowReqs = sent.filter { it.optString("type") == "frame" }
        assertEquals(1, firstGrowReqs.size)
        assertEquals(56, firstGrowReqs.single().getInt("height"))
        assertEquals(2, firstGrowReqs.single().getInt("frames"))
        load.frame(load.surfaceGen)
        assertFalse(load.covered)

        // Second resize 56 -> 176 covers and defers 1 frame with ZERO premature height=0 requests.
        sent.clear()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 176)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        assertTrue(load.covered)
        assertEquals("deferred growth keeps 56 px height on cover frame", 56, page.view.height)
        assertEquals("zero frame requests before target height is laid out", 0, sent.count { it.optString("type") == "frame" })
        load.frame(load.surfaceGen)
        assertTrue("premature frame reply while deferred must be ignored", load.covered)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        val secondGrowReqs = sent.filter { it.optString("type") == "frame" }
        assertEquals("exactly one frame request per growth generation", 1, secondGrowReqs.size)
        assertEquals(load.surfaceGen, secondGrowReqs.single().getInt("id"))
        assertEquals(176, secondGrowReqs.single().getInt("height"))
        assertEquals(2, secondGrowReqs.single().getInt("frames"))
        load.frame(load.surfaceGen)
        assertFalse(load.covered)

        // 3. Shrink back to 56 px before deferred grow runs uncovers immediately with zero requests (PR 3 fault #2).
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.scriptArrived()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        load.frame(load.surfaceGen)
        sent.clear()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 176)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        assertTrue(load.covered)
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        assertFalse("shrinking back before grow ran must uncover immediately", load.covered)
        assertEquals(0, sent.count { it.optString("type") == "frame" })

        // 4. Growth laid out while paused (setShown(false)) then resumed via setShown(true) without resize uncovers via JS frame (PR 3 fault #4).
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.scriptArrived()
        card.setShown(false)
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 176)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        card.setShown(true)
        assertTrue(load.covered)
        load.frame(load.surfaceGen)
        assertFalse("JS frame uncovers after setActive(true) without needing resize", load.covered)
    }

    @Test fun lateScriptRecoveryPausesWhileHiddenAndSurvivesHandover() {
        val surfaces = IslandSurfaces()
        lateinit var page: RecordingPage
        val ctx = context { page = it; surfaces.prepare(it.view) }
        val card = WebIslandCardView(ctx, lockCard())
        show(card)
        connect()
        val load = IslandLoad.of(page.view)!!
        load.painted()

        // Recovery window pauses while card is hidden (does not expire over 6 s hidden).
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.scriptArrived()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        load.frame(load.surfaceGen)
        card.setShown(false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(6))
        card.setShown(true)
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 176)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        assertTrue("recovery stayed active across hidden pause and covered deferred growth", load.covered)

        // Handover while deferred growth is pending carries the pending growth to the adopting card.
        val handed = checkNotNull(card.handOff())
        val adopted = WebIslandCardView(ctx, lockCard(), adopted = handed)
        val sent = connect() as CopyOnWriteArrayList<JSONObject>
        val root = FrameLayout(activity)
        root.addView(adopted, FrameLayout.LayoutParams(320, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        assertTrue("adopted card stays covered during pending growth", load.covered)
        assertEquals("zero frame requests on adopted card before layout", 0, sent.count { it.optString("type") == "frame" })
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, 320, root.measuredHeight)
        val reqs = sent.filter { it.optString("type") == "frame" }
        assertEquals("adopted card sends one frame request for 176 px growth", 1, reqs.size)
        assertEquals(176, reqs.single().getInt("height"))
        assertEquals(2, reqs.single().getInt("frames"))
        load.frame(load.surfaceGen)
        assertFalse(load.covered)
        adopted.release()
    }

    @Test fun closingAHandedOffIslandUntracksBothWebIslandsAndIframes() {
        val surfaces = IslandSurfaces()
        val web = WebIslandCardView(context { surfaces.prepare(it.view) }, lockCard())
        show(web)
        assertEquals(1, surfaces.trackedCount)
        val parkedWeb = checkNotNull(web.handOff())
        assertEquals(1, surfaces.trackedCount)
        parkedWeb.close()
        assertEquals("closing pooled web island untracks it", 0, surfaces.trackedCount)

        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.org/","title":"Weather"}"""))
        val iframe = IframeCardView(context { surfaces.prepare(it.view) }, cfg)
        show(iframe)
        assertEquals(1, surfaces.trackedCount)
        val parkedIframe = checkNotNull(iframe.handOff())
        assertEquals(1, surfaces.trackedCount)
        parkedIframe.close()
        assertEquals("closing pooled iframe island untracks it", 0, surfaces.trackedCount)
    }

    @Test
    @Config(sdk = [23, 34])
    fun quickCancelRestoresFocusOnlyWhenNothingElseTookIt() {
        val surfaces = IslandSurfaces()
        lateinit var page: RecordingPage
        val card = WebIslandCardView(context { page = it; surfaces.prepare(it.view) }, lockCard())
        val field = View(activity).apply { isFocusableInTouchMode = true }
        (page.view as ViewGroup).addView(field)
        val firstSibling = View(activity).apply { isFocusableInTouchMode = true }
        val chosenSibling = View(activity).apply { isFocusableInTouchMode = true }
        val root = FrameLayout(activity)
        root.addView(card, 320, 160)
        root.addView(firstSibling, 100, 100)
        root.addView(chosenSibling, 100, 100)
        activity.setContentView(root)
        idle()
        IslandLoad.of(page.view)!!.painted()
        assertTrue(field.requestFocus())
        assertTrue(field.isFocused)

        // Quick cancel: clearFocus may auto-focus firstSibling, and nothing else moves focus -> field regains focus on unblock.
        surfaces.fallbackShowing()
        assertFalse(field.isFocused)
        surfaces.fallbackHidden()
        assertTrue("focus restored after quick cancel unblocks", field.isFocused)

        // Another view explicitly takes focus while covered -> unblock does not steal it.
        surfaces.fallbackShowing()
        assertFalse(field.isFocused)
        assertTrue(chosenSibling.requestFocus())
        assertTrue(chosenSibling.isFocused)
        surfaces.fallbackHidden()
        assertTrue("explicitly focused sibling keeps focus", chosenSibling.isFocused)
        assertFalse(field.isFocused)
    }

    @Test fun secondSurfaceResizeWhileWaitingReasksWithNewHeightAndKeepsCompositeState() {
        val surfaces = IslandSurfaces()
        lateinit var page: RecordingPage
        lateinit var sv: android.view.SurfaceView
        val card = WebIslandCardView(context { p ->
            page = p
            surfaces.prepare(p.view)
            sv = android.view.SurfaceView(activity)
            (p.view as ViewGroup).addView(sv)
        }, lockCard())
        show(card)
        val sent = connect() as CopyOnWriteArrayList<JSONObject>
        val load = IslandLoad.of(page.view)!!
        load.painted()

        // Restore at 120 px, composite arrives, then surface resizes to 220 px before JS replies.
        val holder = shadowOf(sv).fakeSurfaceHolder
        sent.clear()
        holder.callbacks.toList().forEach { it.surfaceDestroyed(holder) }
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 200, 120) }
        idle()
        val firstGen = load.surfaceGen
        assertEquals(1, sent.count { it.optString("type") == "frame" })
        assertEquals(120, sent.last { it.optString("type") == "frame" }.getInt("height"))
        assertEquals(1, sent.last { it.optString("type") == "frame" }.getInt("frames"))
        load.composited()
        assertTrue("still waiting for frame after composite", load.covered)

        // Second surfaceChanged brings new height 220 px: bumps gen, re-asks with height=220 & frames=2, no second composite needed.
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 200, 220) }
        assertEquals(firstGen + 1, load.surfaceGen)
        val frameReqs = sent.filter { it.optString("type") == "frame" }
        assertEquals(2, frameReqs.size)
        assertEquals(load.surfaceGen, frameReqs.last().getInt("id"))
        assertEquals(220, frameReqs.last().getInt("height"))
        assertEquals(2, frameReqs.last().getInt("frames"))
        load.frame(firstGen)
        assertTrue("stale 120 px frame reply is rejected", load.covered)
        load.frame(load.surfaceGen)
        assertFalse("220 px reply uncovers without waiting for a second onFirstComposite", load.covered)
    }

    @Test fun growthDuringRestoreStillWaitsForRestoresCompositeAndSkipsDuplicateBridgeRequest() {
        val surfaces = IslandSurfaces()
        lateinit var page: RecordingPage
        lateinit var sv: android.view.SurfaceView
        val card = WebIslandCardView(context { p ->
            page = p
            surfaces.prepare(p.view)
            sv = android.view.SurfaceView(activity)
            (p.view as ViewGroup).addView(sv)
        }, lockCard())
        show(card)
        val load = IslandLoad.of(page.view)!!
        load.painted()

        // Prepare late-script recovery at 56 px.
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        card.showWaitingError("late")
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(56, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
        card.scriptArrived()
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 56)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 56)
        load.frame(load.surfaceGen)

        // Surface destroyed and restored at 56 px (compositePending == true), bridge connects without draining posted callback yet.
        val holder = shadowOf(sv).fakeSurfaceHolder
        holder.callbacks.toList().forEach { it.surfaceDestroyed(holder) }
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, android.graphics.PixelFormat.RGBA_8888, 320, 56) }
        idle()
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it } // queues bridgeConnected() on main looper without running it yet

        // Growth 56 -> 176 happens while compositePending is STILL true, before posted bridgeConnected() drains.
        page.view.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 176)
        card.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        card.layout(0, 0, 320, 176)
        val gen = load.surfaceGen
        assertEquals("growth sent once after layout", 1, sent.count { it.optString("type") == "frame" && it.optInt("id") == gen })
        idle() // drains posted bridgeConnected() -> must NOT send a duplicate for the same sender + gen
        val growReqs = sent.filter { it.optString("type") == "frame" && it.optInt("id") == gen }
        assertEquals("posted bridgeConnected does not duplicate the already-sent request", 1, growReqs.size)
        assertEquals(176, growReqs.single().getInt("height"))
        assertEquals(2, growReqs.single().getInt("frames"))

        // JS frame arrives for 176 px BEFORE restore's onFirstComposite: must stay covered until composite arrives.
        load.frame(gen)
        assertTrue("growth during restore still waits for restore's onFirstComposite", load.covered)
        load.composited()
        assertFalse("uncovers once restore's onFirstComposite arrives", load.covered)
    }

    @Test
    @Config(sdk = [23, 34])
    fun coveringAnActiveGestureCancelsItOnceAndFiltersPointersUntilPaint() {
        val touches = mutableListOf<Int>()
        val pointers = mutableListOf<Int>()
        val card = WebIslandCardView(context { page ->
            page.view.setOnTouchListener { _, event -> touches += event.actionMasked; true }
            page.view.setOnHoverListener { _, event -> pointers += event.actionMasked; true }
            page.view.setOnGenericMotionListener { _, event -> pointers += event.actionMasked; true }
        }, lockCard())
        show(card)
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, x: Float = 40f, mouse: Boolean = false) {
            val event = MotionEvent.obtain(at, at, action, x, 40f, 0)
            try {
                if (mouse) {
                    event.source = android.view.InputDevice.SOURCE_MOUSE
                    (card.parent as ViewGroup).dispatchGenericMotionEvent(event)
                } else card.dispatchTouchEvent(event)
            } finally { event.recycle() }
        }
        fun point() {
            send(MotionEvent.ACTION_HOVER_ENTER, mouse = true)
            send(MotionEvent.ACTION_HOVER_MOVE, mouse = true)
            send(MotionEvent.ACTION_SCROLL, mouse = true)
        }
        point()
        assertTrue(pointers.isEmpty())
        IslandLoad.of(card.getChildAt(0))!!.painted()
        point()
        assertTrue(MotionEvent.ACTION_HOVER_MOVE in pointers)
        assertTrue(MotionEvent.ACTION_SCROLL in pointers)
        pointers.clear()
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_MOVE, 180f)
        card.showWaitingError("late")
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL), touches)
        point()
        assertTrue(pointers.isEmpty())
        card.scriptArrived()
        send(MotionEvent.ACTION_UP)
        assertEquals(3, touches.size)
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_UP)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), touches.takeLast(2))
    }

    @Test fun anUnclaimedDownAndAnOldAttachmentCannotCancelAnotherGesture() {
        val card = WebIslandCardView(context(), lockCard())
        val root = object : FrameLayout(activity) {
            var released = 0
            override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
                if (!disallowIntercept) released++
                super.requestDisallowInterceptTouchEvent(disallowIntercept)
            }
        }
        activity.setContentView(root)
        root.addView(card, 320, 160)
        idle()
        val browser = card.getChildAt(0)
        IslandLoad.of(browser)!!.painted()
        fun down(): Boolean {
            val event = MotionEvent.obtain(10, 10, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
            return try { card.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        assertFalse(down())
        root.released = 0
        card.showWaitingError("late")
        assertEquals(0, root.released)
        card.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_A))
        card.scriptArrived()
        browser.setOnTouchListener { _, _ -> true }
        assertTrue(down())
        root.removeView(card)
        root.addView(card, 320, 160)
        root.released = 0
        assertFalse(IslandLoad.of(browser)!!.interceptKey(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_A)))
        card.showWaitingError("late")
        assertEquals(0, root.released)
    }

    @Test fun aTimeoutBeforeThePostedCallbackDoesNotFlashOnShow() {
        val card = WebIslandCardView(context(), lockCard())
        show(card)
        assertTrue(card.coldFill != null)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(IslandLoad.STALLED_MS))
        card.setShown(false)
        card.setShown(true)
        assertEquals(null, card.coldFill)
    }

    @Test
    @Config(sdk = [23, 25, 34])
    fun aCoveredPageCannotTakeFocusOrKeys() {
        lateinit var page: RecordingPage
        val card = WebIslandCardView(context { page = it }, lockCard())
        var keys = 0
        val field = View(activity).apply {
            isFocusableInTouchMode = true
            setOnKeyListener { _, _, _ -> keys++; true }
        }
        (page.view as ViewGroup).addView(field)
        val original = page.view.importantForAccessibility
        val focus = card.descendantFocusability
        show(card)
        fun key(code: Int) = card.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        fun covered() {
            assertFalse(field.isFocused)
            if (!dev.glassworks.platform.Platform.hasFocusableAuto) assertFalse(field.isFocusable)
            assertFalse(field.requestFocus())
            // A keyboard user can still focus the card itself. Even then, keys must pass to the host.
            card.isFocusableInTouchMode = true
            assertTrue(card.requestFocus())
            card.setOnKeyListener { _, _, _ -> keys++; true }
            assertFalse(key(android.view.KeyEvent.KEYCODE_A))
            assertFalse(key(android.view.KeyEvent.KEYCODE_BACK))
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.view.importantForAccessibility)
        }
        fun open() {
            assertEquals(original, page.view.importantForAccessibility)
            assertEquals(focus, card.descendantFocusability)
            assertTrue(field.isFocusableInTouchMode)
            assertTrue(field.requestFocus())
            assertFalse(card.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_A)))
            assertTrue(key(android.view.KeyEvent.KEYCODE_A))
        }
        covered()
        IslandLoad.of(page.view)!!.painted()
        open()
        card.showWaitingError("late")
        covered()
        card.scriptArrived()
        open()
        assertEquals(2, keys)
        card.showWaitingError("late")
        card.release()
        assertEquals(original, page.view.importantForAccessibility)
        assertEquals(focus, card.descendantFocusability)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aTranslucentCardLeavesItsRealBackdropVisibleDuringLoad() {
        lateinit var page: RecordingPage
        val ctx = context(viewBackground = "linear-gradient(red, blue)") { page = it }
        val card = WebIslandCardView(ctx, lockCard())
        card.applyCardMod(lockCard(), surfaceOnly = true)
        val css = "ha-card { background: rgba(255,255,255,.25); border: none; border-radius: 28px 0 0 0; }"
        card.applyStyleCss(css)
        val prior = card.background
        show(card)
        assertTrue(prior === card.background)
        card.applyStyleCss(css)
        val styled = card.background
        assertEquals(null, card.foreground)
        assertEquals(null, page.surfaceFill)
        assertEquals(64, Color.alpha(card.coldFill!!.color))
        assertEquals(null, card.getChildAt(0).clipBounds)
        val pixels = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        canvas.drawColor(Color.BLUE)
        card.draw(canvas)
        assertEquals(Color.BLUE, pixels.getPixel(0, 0))
        assertEquals(Color.rgb(64, 64, 255), pixels.getPixel(300, 40))
        assertEquals(Color.rgb(64, 64, 255), pixels.getPixel(599, 0))
        IslandLoad.of(card.getChildAt(0))!!.painted()
        assertTrue(styled === card.background)
        canvas.drawColor(Color.BLUE)
        card.draw(canvas)
        assertEquals(Color.BLUE, pixels.getPixel(300, 40))
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aTemplateDuringColdLoadKeepsTheBorderlessFrameAndItsInset() {
        val card = WebIslandCardView(context(viewBackground = "linear-gradient(red, blue)"), lockCard())
        card.applyCardMod(lockCard(), surfaceOnly = true)
        card.makeBorderless()
        val base = card.background
        show(card)
        card.applyStyleCss("ha-card { background: rgba(255,255,255,.25); border: 4px solid red; border-radius: 0; }")
        val frame = card.background as dev.glassworks.engine.vitro.ui.HaCardDrawable
        frame.bottomInset = 8
        val pixels = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        canvas.drawColor(Color.BLUE)
        card.draw(canvas)
        assertEquals(Color.rgb(64, 64, 255), pixels.getPixel(1, 40))
        assertEquals(Color.BLUE, pixels.getPixel(300, card.height - 1))
        card.applyStyleCss("ha-card { color: blue; }")
        IslandLoad.of(card.getChildAt(0))!!.painted()
        assertTrue(base === card.background)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aViewportFillHasSquareCornersEvenWithAnUnevenRadius() {
        val card = WebIslandCardView(context(), lockCard(), fillViewport = true)
        card.applyCardMod(lockCard(), surfaceOnly = true)
        card.applyStyleCss("ha-card { background: transparent; border: none; border-radius: 32px 0 0 0; }")
        show(card)
        card.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, 400, 400)
        assertTrue(card.surfaceCorners != null)
        val pixels = android.graphics.Bitmap.createBitmap(card.width, card.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        canvas.drawColor(Color.RED)
        card.draw(canvas)
        assertEquals(card.surfaceColor, pixels.getPixel(0, 0))
    }

    @Test fun theClearMatchesThePagesRootAndAllItsGradientLayers() {
        val ctx = context(viewBackground = "#244060")
        val full = WebIslandCardView(ctx, lockCard(), fillViewport = true)
        show(full)
        assertEquals(ctx.theme.backgroundColor, full.surfaceColor)
        full.showWaitingError("late")
        full.scriptArrived()
        full.layout(0, 0, 400, 400)
        assertEquals(null, full.coldFill)
        val card = WebIslandCardView(ctx, lockCard())
        show(card)
        card.applyStyleCss("ha-card { background-image: linear-gradient(transparent, white); }")
        assertEquals(ctx.theme.cardBackgroundColor, card.surfaceColor)
        card.applyStyleCss("ha-card { background: linear-gradient(transparent, white), linear-gradient(#245eaa, black); }")
        assertEquals(Color.rgb(36, 94, 170), card.surfaceColor)
    }

    private fun panelIslandStyles(wrapped: Boolean, square: String = "0"): List<String> {
        val stack = """{"type":"vertical-stack","cards":[{"type":"custom:acme-lock-card","entity":"lock.front_door"}]}"""
        val root = if (wrapped) """{"type":"custom:mod-card","card":$stack}""" else stack
        val view = VitroView(activity, EntityStore(), Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(islandServer = this@IslandBackdropTest.islands, openIslandPage = { RecordingPage(activity) })
            val page = ThemeCatalog.ThemeDefinition(mapOf(
                "ha-card-border-width" to "2px",
                "ha-card-border-radius" to "8px",
                "ha-card-box-shadow" to "0px 2px 6px #000",
                "ha-border-radius-square" to square,
                "corner" to "2px",
            ))
            setThemes(ThemeCatalog(defaultTheme = "Page", themes = mapOf("Page" to page)))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$root]}]}""")), null)
        }
        activity.setContentView(view)
        idle()
        // Check both the page's first paint and the CSS the bridge sends on connect.
        return listOf(slot().html.substringAfter(":root {").substringBefore("}"), themeCssSent())
    }

    @Test fun theIslandInsideAModCardInheritsThePanelShape() {
        for (css in panelIslandStyles(wrapped = true)) {
            assertTrue(css.contains("--ha-card-border-width: 0;"))
            assertTrue(css.contains("--ha-card-border-radius: 0;"))
            assertTrue(css.contains("--ha-card-box-shadow: none;"))
        }
    }

    @Test fun thePanelIslandUsesTheSameCalculatedRadiusAsNativeCards() {
        for (css in panelIslandStyles(wrapped = true, square = "calc(var(--corner) + 4px)")) {
            assertTrue(css.contains("--ha-card-border-radius: 6.0px;"))
        }
    }

    @Test fun theIslandInsideADirectPanelStackKeepsTheUsualShape() {
        for (css in panelIslandStyles(wrapped = false)) {
            assertTrue(css.contains("--ha-card-border-width: 2px;"))
            assertTrue(css.contains("--ha-card-border-radius: 8px;"))
            assertTrue(css.contains("--ha-card-box-shadow: 0px 2px 6px #000;"))
            assertFalse(css.contains("--ha-card-border-width: 0;"))
            assertFalse(css.contains("--ha-card-border-radius: 0;"))
            assertFalse(css.contains("--ha-card-box-shadow: none;"))
        }
    }

    @Test
    fun onAViewOfOneColorThePagePaintsIt() {
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val sent = connect()
        val css = sent.first { it.optString("type") == "theme" }.getString("css")
        assertTrue(css.contains("html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }"))
        assertFalse(css.contains("::before"))
        assertTrue("nothing to place on one color", sent.none { it.optString("type") == "backdrop" })
    }

    @Test
    fun onAGradientViewThePagePaintsTheViewsBackgroundWhereTheIslandSits() {
        // Gecko's canvas is opaque: a transparent page showed white, not the view under it.
        val gradient = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f"
        val ctx = context(viewBackground = gradient)
        val island = WebIslandCardView(ctx, lockCard())
        val root = FrameLayout(activity)
        root.addView(island, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = 60; topMargin = 90 })
        activity.setContentView(root)
        idle()
        val sent = connect()
        val css = sent.first { it.optString("type") == "theme" }.getString("css")
        assertTrue(css, css.contains("html:root::before {"))
        assertTrue(css, css.contains("background: $gradient; background-attachment: scroll;"))
        // Outside a VitroView (here), the window's root stands for the view's background.
        val place = sent.last { it.optString("type") == "backdrop" }
        val mine = IntArray(2).also { island.getLocationInWindow(it) }
        val its = IntArray(2).also { island.rootView.getLocationInWindow(it) }
        assertEquals(-(mine[0] - its[0]) / ctx.dp, place.getDouble("x").toFloat(), 0.01f)
        assertEquals(-(mine[1] - its[1]) / ctx.dp, place.getDouble("y").toFloat(), 0.01f)
        assertEquals(island.rootView.width / ctx.dp, place.getDouble("w").toFloat(), 0.01f)

        // Scrolled 40 px up: the next frame tells the page, so the background stays where the view's is.
        val socket = CopyOnWriteArrayList<JSONObject>()
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        handler.onConnected { socket += it }
        idle()
        socket.clear()
        root.scrollTo(0, 40)
        island.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(-(mine[1] - 40 - its[1]) / ctx.dp, socket.single { it.optString("type") == "backdrop" }.getDouble("y").toFloat(), 0.01f)
        island.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("only when it moved", 1, socket.count { it.optString("type") == "backdrop" })
    }

    @Test
    fun aPageThatReconnectsWhilePausedGetsTheSamePlaceOnWake() = reconnect(waiting = false)

    @Test
    fun aWaitingPageGetsItsPlaceOnceTheScriptArrives() = reconnect(waiting = true)

    private fun reconnect(waiting: Boolean) {
        val ctx = context(viewBackground = "linear-gradient(red, blue)")
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val first = connect().last { it.optString("type") == "backdrop" }
        if (waiting) island.showWaitingError("late") else island.setShown(false)
        val sent = CopyOnWriteArrayList<JSONObject>()
        slot().onConnected { sent += it }
        idle()
        island.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(sent.none { it.optString("type") == "backdrop" })
        if (waiting) island.scriptArrived() else island.setShown(true)
        repeat(2) { island.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(first.toString(), sent.single { it.optString("type") == "backdrop" }.toString())
    }

    @Test
    fun thePlaceIsInCssPixels() {
        val m = WebIslandCardView.placeMessage(30, 45, 1620, 900, 1.5f)
        assertEquals("backdrop", m.getString("type"))
        assertEquals(-20.0, m.getDouble("x"), 0.0)
        assertEquals(-30.0, m.getDouble("y"), 0.0)
        assertEquals(1080.0, m.getDouble("w"), 0.0)
        assertEquals(600.0, m.getDouble("h"), 0.0)
    }

    @Test
    @Config(sdk = [23, 34])
    fun inAStackInCardThePagePaintsTheStacksFillNotTheView() {
        // stack-in-card takes its cards' backgrounds off: HA shows the stack's own ha-card under them.
        val ctx = context(dark = false)
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [{"type": "custom:acme-lock-card", "entity": "lock.front_door"}]}"""))
        val stack = StackInCardView(ctx, cfg, build = { WebIslandCardView(ctx, it) })
        show(stack)
        val css = themeCssSent()
        assertNotEquals("the light theme's card and view differ", ctx.theme.cardBackgroundColor, ctx.theme.backgroundColor)
        assertTrue(css, css.contains("html:root { background-color: ${ctx.theme.hex(ctx.theme.cardBackgroundColor)}; }"))
    }

    @Test
    fun theFirstPaintOfAnIslandInAStackInCardIsTheStacksFill() {
        // The page's HTML (its first paint) had the view's color, and only the theme message on connect had the
        // stack's: the HTML takes the island's backdrop too, known as the stack takes the card, before it's attached.
        val ctx = context(dark = false)
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [{"type": "custom:acme-lock-card", "entity": "lock.front_door"}]}"""))
        val stack = StackInCardView(ctx, cfg, build = { WebIslandCardView(ctx, it) })
        val card = "html:root { background-color: ${ctx.theme.hex(ctx.theme.cardBackgroundColor)}; }"
        val view = "html:root { background-color: ${ctx.theme.hex(ctx.theme.backgroundColor)}; }"
        val before = slot().html
        assertTrue(before, before.contains(card))
        assertFalse(before.contains(view))
        show(stack)
        assertTrue("and once placed", slot().html.contains(card))
    }

    @Test
    fun aPageThatConnectsWhileAnotherIsOpenGetsWhereTheIslandSits() {
        // A replacement socket connects while the old one is open. Its placement was posted while the bridge was still
        // seeding it: it could run before the socket was a sender, reach only the old page, and mark the place sent.
        val ctx = context(viewBackground = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f")
        val island = WebIslandCardView(ctx, lockCard())
        show(island)
        val handler = slot()
        handler.onConnected { }
        idle()
        val newer = CopyOnWriteArrayList<JSONObject>()
        val seeding = CountDownLatch(1)
        val go = CountDownLatch(1)
        val bridge = Thread {
            handler.onConnected { m ->
                newer += m
                if (m.optString("type") == "auth") {
                    seeding.countDown()
                    go.await(5, TimeUnit.SECONDS)
                }
            }
        }
        bridge.start()
        assertTrue(seeding.await(5, TimeUnit.SECONDS))
        idle() // what the main thread has queued runs while the bridge is still seeding the new socket
        go.countDown()
        bridge.join(5000)
        idle()
        assertTrue(newer.joinToString(" | "), newer.any { it.optString("type") == "backdrop" })
    }

    @Test
    fun aPageThatConnectsBeforeItsIslandAttachesOntoAFillGetsThatBackdrop() {
        // #1329: an island's page loads before the island is attached (a view built ahead), so its socket can still be
        // seeding when the island attaches. The seed sends its theme (the backdrop then: the view's) first and registers
        // the socket last; the attach's backdrop (a card's fill under it) went to the senders registered then, none,
        // and the page kept the view's color under its card until the next theme or placement message.
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        val red = dev.glassworks.engine.vitro.ui.CardSurface(ctx).apply { setBackgroundColor(Color.RED); addView(island) }
        val handler = slot()
        val page = CopyOnWriteArrayList<JSONObject>()
        val seeding = CountDownLatch(1)
        val go = CountDownLatch(1)
        val bridge = Thread {
            handler.onConnected { m ->
                page += m
                if (m.optString("type") == "auth") {
                    seeding.countDown()
                    go.await(5, TimeUnit.SECONDS)
                }
            }
        }
        bridge.start()
        assertTrue(seeding.await(5, TimeUnit.SECONDS))
        // While the bridge is still seeding: the island attaches, on the red card.
        show(red)
        idle()
        go.countDown()
        bridge.join(5000)
        idle()
        val css = page.last { it.optString("type") == "theme" }.getString("css")
        assertTrue(page.joinToString(" | ") { it.optString("type") }, css.contains("html:root { background-color: ${ctx.theme.hex(Color.RED)}; }"))
    }

    @Test
    fun fillsAreCompositedOntoTheFirstOpaqueOneOrKeptOverAViewThatIsntOneColor() {
        val solid = context()
        val view = solid.theme.backgroundColor
        assertEquals(Backdrop(view, emptyList()), WebIslandCardView.backdropOf(solid, emptyList()))
        assertEquals(Backdrop(Color.RED, emptyList()), WebIslandCardView.backdropOf(solid, listOf(Color.RED, Color.BLUE)))
        assertEquals(
            Backdrop(WebIslandCardView.over(Color.argb(128, 255, 255, 255), Color.RED), emptyList()),
            WebIslandCardView.backdropOf(solid, listOf(Color.argb(128, 255, 255, 255), Color.RED)),
        )
        val gradient = context(viewBackground = "radial-gradient(900px 600px at 110% 120%, rgba(167, 139, 250, 0.14), transparent 60%), #0a0b0f")
        val glass = Color.argb(12, 255, 255, 255)
        assertEquals(Backdrop(null, listOf(glass)), WebIslandCardView.backdropOf(gradient, listOf(glass, Color.TRANSPARENT)))
    }

    /** The island server's slot (the last registered). */
    private fun slot(): VitroIslandServer.SlotHandler {
        @Suppress("UNCHECKED_CAST")
        return (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
    }

    @Test
    fun aTranslucentFillIsCompositedOverWhatIsUnderIt() {
        assertEquals(Color.rgb(128, 128, 128), WebIslandCardView.over(Color.argb(128, 255, 255, 255), Color.BLACK))
        assertEquals(Color.RED, WebIslandCardView.over(Color.RED, Color.BLUE))
        assertEquals(Color.BLUE, WebIslandCardView.over(Color.TRANSPARENT, Color.BLUE))
    }

    @Test
    fun theIslandsHeightIsRoundedToTheNearestDevicePixel() {
        val ctx = context()
        val island = WebIslandCardView(ctx, lockCard())
        assertEquals(Math.round(171.33 * ctx.dp).toInt(), island.islandHeightPx(171.33))
        assertEquals(1, island.islandHeightPx(0.0))
    }

    @Test
    @Config(sdk = [27, 34])
    fun iframeColdLoadCoversWithCardSurfaceAcrossThemesAndBackdrops() {
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"http://192.0.2.20/panel","title":"Monitor"}"""))
        // Dark theme: card keeps its own dark CardSurface while covering, sets compositor surface color, and paints wrapper with it.
        lateinit var darkPage: RecordingPage
        val darkCtx = context(dark = true) { darkPage = it }
        val darkCard = IframeCardView(darkCtx, cfg)
        val darkBg = darkCard.background
        show(darkCard)
        val darkLoad = IslandLoad.of(darkPage.view)!!
        assertTrue("iframe cold load must cover until its frame is ready", darkLoad.covered)
        assertTrue("covered iframe skips drawing its GeckoView child", darkLoad.hides(darkPage.view))
        assertEquals("no IslandFill: native CardSurface draws the background", null, darkLoad.fill)
        assertTrue("card background is untouched", darkBg === darkCard.background)
        assertEquals("dark card compositor surface color matches card background", darkCtx.theme.cardBackgroundColor, darkPage.surfaceFill)
        assertTrue("wrapper HTML paints dark card background for transparent pages", darkCard.html.contains("background: ${darkCtx.theme.hex(darkCtx.theme.cardBackgroundColor)};"))
        // First contentful paint lifts the cover without waiting for window.load (streams, slow subresources).
        darkLoad.painted()
        assertFalse("first paint lifts iframe cold cover", darkLoad.covered)

        // Light theme: uses light card surface color, never dark or hardcoded.
        lateinit var lightPage: RecordingPage
        val lightCtx = context(dark = false) { lightPage = it }
        val lightCard = IframeCardView(lightCtx, cfg)
        show(lightCard)
        val lightLoad = IslandLoad.of(lightPage.view)!!
        assertTrue("light iframe cold load covers", lightLoad.covered)
        assertEquals(lightCtx.theme.cardBackgroundColor, lightPage.surfaceFill)
        assertTrue(lightCard.html.contains("background: ${lightCtx.theme.hex(lightCtx.theme.cardBackgroundColor)};"))

        // hide_background on a solid dark view: card is transparent natively, wrapper & clear color use the view's dark background.
        val hiddenCfg = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"http://192.0.2.20/panel","hide_background":true}"""))
        lateinit var hiddenPage: RecordingPage
        val hiddenCard = IframeCardView(context(dark = true) { hiddenPage = it }, hiddenCfg)
        show(hiddenCard)
        assertTrue(IslandLoad.of(hiddenPage.view)!!.covered)
        assertEquals(darkCtx.theme.backgroundColor, hiddenPage.surfaceFill)
        assertTrue(hiddenCard.html.contains("background: ${darkCtx.theme.hex(darkCtx.theme.backgroundColor)};"))

        // hide_background on a gradient/picture view: neither cover nor wrapper paints a wrong solid color.
        lateinit var gradPage: RecordingPage
        val gradCtx = context(dark = true, viewBackground = "linear-gradient(180deg, #111, #333)") { gradPage = it }
        val gradCard = IframeCardView(gradCtx, hiddenCfg)
        show(gradCard)
        assertTrue(IslandLoad.of(gradPage.view)!!.covered)
        assertEquals("gradient backdrop leaves compositor surface transparent", null, gradPage.surfaceFill)
        assertTrue("gradient backdrop keeps wrapper background transparent", gradCard.html.contains("background: transparent;"))
    }

    @Test
    @Config(sdk = [27, 34])
    fun iframeColdLoadHandlesFirstPaintTimeoutAndHandOff() {
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"http://192.0.2.20/panel","title":"Monitor"}"""))

        // Slow page / stream: covered until first paint, then uncovers and lets input through.
        lateinit var page1: RecordingPage
        val touches = mutableListOf<Int>()
        val card1 = IframeCardView(context(dark = true) { p ->
            page1 = p
            p.view.setOnTouchListener { _, ev -> touches += ev.actionMasked; true }
        }, cfg)
        show(card1)
        val load1 = IslandLoad.of(page1.view)!!
        assertTrue(load1.covered)
        val at = android.os.SystemClock.uptimeMillis()
        val blockedDown = MotionEvent.obtain(at, at, MotionEvent.ACTION_DOWN, 40f, 40f, 0)
        try { card1.dispatchTouchEvent(blockedDown) } finally { blockedDown.recycle() }
        assertTrue("touches blocked while cold-covered", touches.isEmpty())
        load1.painted()
        assertFalse("first paint lifts cover", load1.covered)
        assertFalse(load1.hides(page1.view))

        // Page that never paints uncovers at STALLED_MS (5 s) and unblocks focus/input.
        lateinit var hangPage: RecordingPage
        val hangCard = IframeCardView(context(dark = true) { hangPage = it }, cfg)
        show(hangCard)
        val hangLoad = IslandLoad.of(hangPage.view)!!
        assertTrue(hangLoad.covered)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(IslandLoad.STALLED_MS + 50))
        assertFalse("hung iframe uncovers after STALLED_MS", hangLoad.covered)
        assertNotEquals(ViewGroup.FOCUS_BLOCK_DESCENDANTS, hangCard.descendantFocusability)

        // Hand-off mid-cold-load keeps the cover, and does not re-cover an already-painted iframe.
        lateinit var handedPage: RecordingPage
        val before = IframeCardView(context(dark = true) { handedPage = it }, cfg)
        show(before)
        val handedLoad = IslandLoad.of(handedPage.view)!!
        assertTrue(handedLoad.covered)
        val parked = checkNotNull(before.handOff())
        val adopted = IframeCardView(context(dark = true), cfg, adopted = parked)
        show(adopted)
        assertTrue("adopted cold iframe stays covered", handedLoad.covered)
        handedLoad.painted()
        assertFalse("first paint lifts adopted iframe cover", handedLoad.covered)
        val parkedPainted = checkNotNull(adopted.handOff())
        val adoptedPainted = IframeCardView(context(dark = true), cfg, adopted = parkedPainted)
        show(adoptedPainted)
        assertFalse("already-painted adopted iframe stays uncovered", handedLoad.covered)
    }
}
