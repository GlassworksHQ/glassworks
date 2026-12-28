/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.IslandSpill
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import kotlin.math.abs

/**
 * What an earlier card spills onto an island is given to the island's page, which paints it under its card (#1406, #1404,
 * #1409, #1221, #1121). Home Assistant paints in DOM order: a layout-card's second tile that runs onto the next section
 * is under that section's `ha-card`, which hides it when opaque and shows it when transparent (`card_mod: background:
 * none`, Bubble Card's empty card round its pill) or translucent (the Vitro Glass theme's 4.5% white), and the card's text
 * and icons lie over it. The island's page is a SurfaceView that cuts a hole in the window and paints an opaque backdrop,
 * so what the earlier card painted there is gone; Vitro draws it into a bitmap the island's size and sends it over the
 * bridge ([dev.glassworks.engine.vitro.cards.IslandSpill]), and the page lays it over its backdrop and under its card.
 *
 * The page's SurfaceView is a plain view with a blue fill here, which, as the GeckoView's, covers what lies under it.
 * The spilling tile paints red.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class IslandSpillTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
    private val store = EntityStore()

    /** The threads the spill's encodes ran on. */
    private val encodeThreads = java.util.Collections.synchronizedList(ArrayList<Thread>())
    private val defaultEncoder = IslandSpill.encoder
    private val defaultAllocate = IslandSpill.allocate
    private val defaultLineOf = IslandSpill.lineOf

    /** What [VitroFailures] was told, as it was told. */
    private val reported = java.util.Collections.synchronizedList(ArrayList<Throwable>())

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Each encode on a thread of its own, waited for: off the main thread, as the panel's, and done by the time a
        // test looks at what the page was sent.
        IslandSpill.encoder = java.util.concurrent.Executor { r ->
            Thread { encodeThreads += Thread.currentThread(); r.run() }.apply { start(); join() }
        }
        VitroFailures.listener = { _, _, e -> reported += e }
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
        IslandSpill.encoder = defaultEncoder
        IslandSpill.allocate = defaultAllocate
        IslandSpill.lineOf = defaultLineOf
        VitroFailures.listener = null
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The Vitro Glass theme's card (`home.json`): 4.5% white, a hairline border, 24 px corners. */
    private val glass = ThemeCatalog(
        defaultTheme = "Vitro Glass",
        themes = mapOf(
            "Vitro Glass" to ThemeCatalog.ThemeDefinition(
                base = mapOf(
                    "card-background-color" to "rgba(255, 255, 255, 0.045)",
                    "ha-card-background" to "rgba(255, 255, 255, 0.045)",
                    "ha-card-border-color" to "rgba(255, 255, 255, 0.07)",
                    "ha-card-border-width" to "1px",
                    "ha-card-border-radius" to "24px",
                ),
            ),
        ),
    )

    private fun context(dark: Boolean = true, theme: String? = null) = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = store,
        theme = ThemeResolver.resolve(if (theme != null) glass else ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = islands, openIslandPage = { page(activity) },
    )

    /** The island's page: a view that fills its card with blue, as Gecko's opaque canvas does. */
    private fun page(activity: Activity) = RecordingPage(activity).also { it.view.setBackgroundColor(BLUE) }

    private fun lockCard() = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}"""))

    /** layout-card's tile: a card as wide as the grid's column, painting red. */
    private class Tile(ctx: VitroCardContext, val fill: Int = RED) : CardSurface(ctx) {
        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = fill })
        }
    }

    /** layout-card's grid: its slot is narrower than the tile in it, which paints past it. */
    private class Spiller(ctx: VitroCardContext) : FrameLayout(ctx.context), SpillsPastEdges {
        init { clipChildren = false; clipToPadding = false }
    }

    private class Scene(val root: LinearLayout, val spiller: Spiller, val tile: Tile, val island: WebIslandCardView)

    /**
     * A section 100 px wide holding a tile 200 px wide (so its right half lies in the next section), then a section
     * holding an island 100 px wide. [islandFirst] puts the island before the tile's section instead.
     */
    private fun scene(ctx: VitroCardContext, islandFirst: Boolean = false, restyle: (WebIslandCardView) -> Unit = {}): Scene {
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx)
        val tile = Tile(ctx)
        spiller.addView(tile, FrameLayout.LayoutParams(200, 100))
        val island = WebIslandCardView(ctx, lockCard())
        restyle(island)
        if (islandFirst) {
            root.addView(island, LinearLayout.LayoutParams(100, 100))
            root.addView(spiller, LinearLayout.LayoutParams(100, 100))
        } else {
            root.addView(spiller, LinearLayout.LayoutParams(100, 100))
            root.addView(island, LinearLayout.LayoutParams(100, 100))
        }
        activity.setContentView(root)
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 200, 100)
        return Scene(root, spiller, tile, island)
    }

    private fun draw(root: View): Bitmap {
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        return bmp
    }

    private fun assertColor(expected: Int, actual: Int, tolerance: Int = 2) {
        fun near(a: Int, b: Int) = abs(a - b) <= tolerance
        assertTrue(
            "expected #%08x, was #%08x".format(expected, actual),
            near(Color.red(expected), Color.red(actual)) && near(Color.green(expected), Color.green(actual)) &&
                near(Color.blue(expected), Color.blue(actual)),
        )
    }

    /** The island's page connects its bridge: what it is sent is kept in the returned list. */
    private fun connect(island: WebIslandCardView): MutableList<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val slots = islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>
        val sent = java.util.Collections.synchronizedList(ArrayList<JSONObject>())
        slots.getValue(island.islandSlotId!!).onConnected { sent += it }
        return sent
    }

    /** A frame's pre-draw (where the island reads the cards), then the time a render of its spill waits for at most. */
    private fun settle(root: View, w: Int = root.width, h: Int = root.height) {
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        root.viewTreeObserver.dispatchOnPreDraw()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(RENDER_WAIT_MS))
        // The encode's result, back on the main thread.
        idle()
    }

    /** The last spill message the page was sent, as the page reads it, or null when it was sent none. */
    private fun lastSpill(sent: List<JSONObject>): JSONObject? = synchronized(sent) {
        sent.lastOrNull { it.optString("type") == "spill" }?.let { (it as? VitroIslandServer.Line)?.parsed() ?: it }
    }

    /** The page says where its own card is opaque (CSS px), or that it isn't ([box] null). */
    private fun cover(island: WebIslandCardView, box: List<Double>?, radius: Double = 0.0) {
        val msg = JSONObject().put("type", "cover")
        if (box != null) {
            msg.put("x", box[0]).put("y", box[1]).put("w", box[2]).put("h", box[3])
                .put("r", org.json.JSONArray(listOf(radius, radius, radius, radius)))
        }
        island.handleIslandMessage(msg) {}
    }

    /** The spill the page was last given, as the bitmap it paints; null when it has none. */
    private fun spillOf(sent: List<JSONObject>): Bitmap? {
        val m = lastSpill(sent) ?: return null
        if (m.isNull("url")) return null
        val url = m.getString("url")
        assertTrue(url, url.startsWith("data:image/png;base64,"))
        val png = android.util.Base64.decode(url.removePrefix("data:image/png;base64,"), android.util.Base64.DEFAULT)
        return android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)
    }

    // ------------------------------------------------------------------ what the island's page is given

    @Test
    fun theSpillGoesToThePageUnderItsCardAndNothingIsPaintedOverIt() {
        // #1404: `x-sections-island-cardmod-*`, the island's `ha-card { background: none }`. HA paints the earlier tile,
        // then the island's card over it, then the card's text and icons over that: a layer of the page's, under its
        // card. Painted over the page instead, the tile's own opaque fill hid the lock's name, state and button.
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; border: none; }") }
        val sent = connect(s.island)
        settle(s.root)
        assertColor(checkNotNull(s.island.surfaceColor), draw(s.root).getPixel(150, 50))
        dev.glassworks.engine.vitro.cards.IslandLoad.of(s.island.getChildAt(0))!!.painted()
        val bmp = draw(s.root)
        assertColor(RED, bmp.getPixel(50, 50)) // the tile in its own section
        assertColor(BLUE, bmp.getPixel(150, 50)) // the island: its page, which the window paints nothing over
        val spill = spillOf(sent)
        assertTrue("the page is given the spill", spill != null)
        spill!!
        // The island's size, its whole box red: the tile's right half, from the island's corner.
        assertEquals(100, spill.width)
        assertEquals(100, spill.height)
        assertEquals(RED, spill.getPixel(0, 0))
        assertEquals(RED, spill.getPixel(99, 99))
        // Its size in CSS px, which the page lays it out at (1 CSS px is [VitroCardContext.dp] device px).
        val dp = context().dp.toDouble()
        assertEquals(Math.round(100 / dp * 1000.0) / 1000.0, lastSpill(sent)!!.getDouble("w"), 0.0)
    }

    @Test
    fun anIslandWhoseCardVitroReadsAsOpaqueGetsTheSpillToo() {
        // #1221 (`s-bubble-button_type-custom` at 150 px): Bubble Card draws a pill in a card it leaves empty, which
        // Vitro's theme reads as the dark theme's opaque card color. In HA the alarm chip next to it shows round the pill
        // and under it; the page knows its own card, so it is given the spill and paints its card over it.
        val s = scene(context())
        val sent = connect(s.island)
        settle(s.root)
        assertEquals(RED, spillOf(sent)!!.getPixel(50, 50))
        assertColor(checkNotNull(s.island.surfaceColor), draw(s.root).getPixel(150, 50))
        dev.glassworks.engine.vitro.cards.IslandLoad.of(s.island.getChildAt(0))!!.painted()
        assertColor(BLUE, draw(s.root).getPixel(150, 50))
    }

    @Test
    fun neitherTheColdFillNorTheWaitingTileDrawsTheBrowser() {
        val s = scene(context())
        val browser = s.island.getChildAt(0)
        var draws = 0
        browser.background = object : android.graphics.drawable.ColorDrawable(BLUE) {
            override fun draw(canvas: android.graphics.Canvas) {
                draws++
                super.draw(canvas)
            }
        }
        draw(s.root)
        assertEquals(0, draws)
        dev.glassworks.engine.vitro.cards.IslandLoad.of(browser)!!.painted()
        draw(s.root)
        assertTrue(draws > 0)
        val before = draws
        s.island.showWaitingError("late")
        draw(s.root)
        assertEquals(before, draws)
    }

    @Test
    fun roundedColdFillLeavesTheBackdropInTheCornersAndDrawsTheBorder() {
        val s = scene(context()) {
            it.applyStyleCss("ha-card { background: #2468ac; border: 4px solid red; border-radius: 16px; }")
        }
        val bmp = draw(s.root)
        assertColor(RED, bmp.getPixel(100, 0))
        assertColor(RED, bmp.getPixel(150, 1))
        assertColor(Color.rgb(36, 104, 172), bmp.getPixel(150, 50))
        dev.glassworks.engine.vitro.cards.IslandLoad.of(s.island.getChildAt(0))!!.painted()
        assertColor(BLUE, draw(s.root).getPixel(150, 50))
    }

    @Test
    fun aGlassIslandGetsTheSpillWholeAndItsOwnFillLiesOverIt() {
        // #1406 and #1409: the Glass theme's 4.5% white is the page's own card, which it paints over the spill, as HA.
        val s = scene(context(theme = "Vitro Glass"))
        val sent = connect(s.island)
        settle(s.root)
        val px = spillOf(sent)!!.getPixel(50, 50)
        assertEquals(255, Color.alpha(px))
        assertEquals(RED, px)
    }

    @Test
    fun theCardsRoundTheIslandLieOverTheSpillAsTheirFillsSay() {
        // A card round the island (a stack's) that doesn't hold the spilling tile: HA paints its fill over the tile.
        // Half transparent: half of the tile shows; opaque: none of it.
        fun around(fill: String): Pair<WebIslandCardView, MutableList<JSONObject>> {
            val ctx = context()
            val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
            val spiller = Spiller(ctx).apply { addView(Tile(ctx), FrameLayout.LayoutParams(200, 100)) }
            val outer = object : CardSurface(ctx) {}
            outer.applyStyleCss("ha-card { background: $fill; border: none; }")
            val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
            outer.addView(island, FrameLayout.LayoutParams(100, 100))
            root.addView(spiller, LinearLayout.LayoutParams(100, 100))
            root.addView(outer, LinearLayout.LayoutParams(100, 100))
            activity.setContentView(root)
            val sent = connect(island)
            settle(root, 200, 100)
            return island to sent
        }
        val (_, half) = around("rgba(0, 0, 255, 0.5)")
        assertEquals(128f, Color.alpha(spillOf(half)!!.getPixel(50, 50)).toFloat(), 2f)
        val (_, opaque) = around("#112233")
        assertEquals("nothing for the page under an opaque card", null, spillOf(opaque))
    }

    @Test
    fun aTileInsideTheSameCardAsTheIslandLiesOverThatCardsFill() {
        // A stack with an opaque card holding a layout-card's tile and then the island: the tile lies over the stack's
        // fill in HA, and so it is the page's to paint whole.
        val ctx = context()
        val outer = object : CardSurface(ctx) {}
        outer.applyStyleCss("ha-card { background: #112233; border: none; }")
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx).apply { addView(Tile(ctx), FrameLayout.LayoutParams(200, 100)) }
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        row.addView(spiller, LinearLayout.LayoutParams(100, 100))
        row.addView(island, LinearLayout.LayoutParams(100, 100))
        outer.addView(row, FrameLayout.LayoutParams(200, 100))
        activity.setContentView(outer)
        val sent = connect(island)
        settle(outer, 200, 100)
        assertEquals(RED, spillOf(sent)!!.getPixel(50, 50))
    }

    @Test
    fun theLastSpillClearsAndANewOneAppearsAfterEmptyFrames() {
        val s = scene(context())
        val sent = connect(s.island)
        settle(s.root)
        assertTrue(spillOf(sent) != null)
        s.spiller.removeView(s.tile)
        settle(s.root)
        assertNull(spillOf(sent))
        settle(s.root)
        s.spiller.addView(s.tile)
        settle(s.root)
        assertTrue(spillOf(sent) != null)
    }

    @Test
    fun aWaitingOrPausedIslandNeedsNoSpillUntilItPaintsAgain() {
        val s = scene(context())
        val sent = connect(s.island)
        settle(s.root)
        assertTrue(spillOf(sent) != null)
        s.island.showWaitingError("late")
        settle(s.root)
        assertNull(spillOf(sent))
        s.island.setShown(false)
        s.island.scriptArrived()
        settle(s.root)
        assertNull(spillOf(sent))
        s.island.setShown(true)
        settle(s.root)
        assertTrue(spillOf(sent) != null)
    }

    @Test
    fun aPageThatReconnectsWhilePausedGetsTheSameSpillOnWake() {
        val s = scene(context())
        val first = connect(s.island)
        settle(s.root)
        assertEquals(RED, spillOf(first)?.getPixel(50, 50))

        s.island.setShown(false)
        val next = connect(s.island)
        idle() // The bridge opens and clears its spill. No pre-draw while paused.
        assertNull(lastSpill(next))

        s.island.setShown(true)
        settle(s.root)
        assertEquals(RED, spillOf(next)?.getPixel(50, 50))
    }

    @Test
    fun aSpillClearedByANeighborsRedrawWhilePausedReturnsOnWake() {
        val s = scene(context())
        val sent = connect(s.island)
        settle(s.root)
        assertEquals(RED, spillOf(sent)?.getPixel(50, 50))

        s.island.setShown(false)
        draw(s.tile)
        idle() // The tile's watcher runs without a pre-draw of the island.
        assertNull(spillOf(sent))

        s.island.setShown(true)
        settle(s.root)
        assertEquals(RED, spillOf(sent)?.getPixel(50, 50))
    }

    @Test
    fun onlyTheCardsBeforeTheIslandAreGivenToIt() {
        // A card after the island lies over it as it is: nothing to draw again.
        val first = scene(context(), islandFirst = true) { it.applyStyleCss("ha-card { background: none; }") }
        assertTrue(first.island.spill.cards().isEmpty())
        val last = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        assertEquals(listOf<View>(last.tile), last.island.spill.cards())
    }

    @Test
    fun aCardThatDoesntSpillIsNotDrawnAgain() {
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val tile = Tile(ctx)
        // Not in a layout-card's grid, and its content doesn't spill: the card is where it is, before the island.
        root.addView(tile, LinearLayout.LayoutParams(100, 100))
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        idle()
        assertTrue(island.spill.cards().isEmpty())
    }

    @Test
    fun aCardWithAnIslandInItIsLeftOutBecauseItsSurfaceIsntInItsDrawing() {
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val spiller = Spiller(ctx)
        val other = WebIslandCardView(ctx, lockCard())
        spiller.addView(other, FrameLayout.LayoutParams(200, 100))
        root.addView(spiller, LinearLayout.LayoutParams(100, 100))
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        idle()
        assertTrue(island.spill.cards().isEmpty())
    }

    @Test
    fun theSecondTileOfTheIslandsOwnLayoutCardIsNotGivenToItAsAnEarlierOne() {
        // The island sits in the spiller itself, its tile after it: the tile lies over the island in the tree already.
        val ctx = context()
        val spiller = Spiller(ctx)
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        spiller.addView(island, FrameLayout.LayoutParams(100, 100))
        spiller.addView(Tile(ctx), FrameLayout.LayoutParams(100, 100))
        activity.setContentView(spiller)
        idle()
        assertTrue(island.spill.cards().isEmpty())
        // And a tile before it in the same grid is.
        val earlier = Spiller(ctx)
        val tile = Tile(ctx)
        earlier.addView(tile, FrameLayout.LayoutParams(100, 100))
        val isle = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        earlier.addView(isle, FrameLayout.LayoutParams(100, 100))
        activity.setContentView(earlier)
        idle()
        assertEquals(listOf<View>(tile), isle.spill.cards())
    }

    @Test
    fun aHiddenCardTakesTheSpillAwayAndAFillViewportIslandWantsNone() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        val sent = connect(s.island)
        settle(s.root)
        assertTrue(spillOf(sent) != null)
        s.tile.visibility = View.GONE
        settle(s.root)
        assertEquals("the page's spill is taken away", null, spillOf(sent))
        assertTrue(lastSpill(sent)!!.isNull("url"))
        val full = WebIslandCardView(context(), lockCard(), fillViewport = true)
        assertFalse(full.spillWanted())
    }

    @Test
    fun eachOfTwoSpillingTilesIsDrawnWhereItIsAndTheLaterOneLiesOverTheEarlier() {
        // Two sections, a green tile 300 px wide in the first (100 px), a red one 300 wide in the second (100 px), then a
        // transparent island 300 px wide. Green covers x 0..300 and red 100..400: over the island (200..500) both cover
        // 200..300, red later, and red alone covers 300..400. Each card is placed from the island's corner, not from the
        // last card's.
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        fun section(color: Int) = Spiller(ctx).apply { addView(Tile(ctx, color), FrameLayout.LayoutParams(300, 100)) }
        root.addView(section(GREEN), LinearLayout.LayoutParams(100, 100))
        root.addView(section(RED), LinearLayout.LayoutParams(100, 100))
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        root.addView(island, LinearLayout.LayoutParams(300, 100))
        activity.setContentView(root)
        val sent = connect(island)
        settle(root, 500, 100)
        val spill = spillOf(sent)!!
        // Cropped to where the tiles reach: the island's left 200 px, from its corner.
        assertEquals(200, spill.width)
        assertEquals(0.0, lastSpill(sent)!!.getDouble("x"), 0.0)
        assertEquals(RED, spill.getPixel(50, 50))
        assertEquals(RED, spill.getPixel(150, 50))
    }

    // ------------------------------------------------------------------ what it costs (the batch 7 review)

    @Test
    fun theSpillIsCroppedToWhereTheCardsReachAndThePageIsToldWhere() {
        // A tile 200 x 40, 30 px down its section: over the 100 x 100 island it covers x 0..100, y 30..70. The bitmap is
        // that part, 100 x 40, not the island's 100 x 100, and the page places it 30 px (20 CSS px at 1.5) down.
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx).apply { addView(Tile(ctx), FrameLayout.LayoutParams(200, 40).apply { topMargin = 30 }) }
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        root.addView(spiller, LinearLayout.LayoutParams(100, 100))
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        val sent = connect(island)
        settle(root, 200, 100)
        assertEquals(android.graphics.Rect(0, 30, 100, 70), island.spill.crop)
        val spill = spillOf(sent)!!
        assertEquals(100, spill.width)
        assertEquals(40, spill.height)
        assertEquals(RED, spill.getPixel(0, 0))
        assertEquals(RED, spill.getPixel(99, 39))
        val m = lastSpill(sent)!!
        val dp = ctx.dp.toDouble()
        assertEquals(0.0, m.getDouble("x"), 0.0)
        assertEquals(Math.round(30 / dp * 1000.0) / 1000.0, m.getDouble("y"), 0.0)
        assertEquals(Math.round(40 / dp * 1000.0) / 1000.0, m.getDouble("h"), 0.0)
    }

    @Test
    fun underAnOpaquePageCardOnlyItsRoundedCornersAreDrawn() {
        // HA paints the island's ha-card over the earlier tile: opaque, it hides the tile but at its rounded corners,
        // where the tile shows past the curve. The tile reaches the island's left 50 px; the card (the whole island,
        // 8 CSS px corners: 12 device px, and one antialiased) leaves its two left corners open: a 13 px strip.
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx).apply { addView(Tile(ctx), FrameLayout.LayoutParams(150, 100)) }
        val island = WebIslandCardView(ctx, lockCard())
        root.addView(spiller, LinearLayout.LayoutParams(100, 100))
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        val sent = connect(island)
        settle(root, 200, 100)
        assertEquals("before the page says, the whole reach", 50, spillOf(sent)!!.width)
        val side = 100 / ctx.dp.toDouble()
        cover(island, listOf(0.0, 0.0, side, side), radius = 8.0)
        settle(root, 200, 100)
        assertEquals(android.graphics.Rect(0, 0, 13, 100), island.spill.crop)
        assertEquals(13, spillOf(sent)!!.width)
        // Square corners: nothing of the tile shows, and nothing is drawn or kept for it.
        val allocated = island.spill.allocations
        val renders = island.spill.recordings
        cover(island, listOf(0.0, 0.0, side, side), radius = 0.0)
        settle(root, 200, 100)
        assertEquals("the page's spill is taken away", null, spillOf(sent))
        assertEquals(renders, island.spill.recordings)
        // The page says its card lets it through again (card_mod's `background: none` landed): drawn whole.
        cover(island, null)
        settle(root, 200, 100)
        assertEquals(50, spillOf(sent)!!.width)
        assertTrue(island.spill.allocations >= allocated)
    }

    @Test
    fun aRenderWithNothingToShowAllocatesNoBitmap() {
        // The page's card is opaque and square over the whole island: the tile that reaches it shows nowhere, and the
        // tile's redraws cost nothing.
        val ctx = context()
        val s = scene(ctx)
        val side = 100 / ctx.dp.toDouble()
        val sent = connect(s.island)
        cover(s.island, listOf(0.0, 0.0, side, side))
        settle(s.root)
        repeat(3) {
            s.tile.invalidate()
            s.island.spill.render()
            settle(s.root)
        }
        assertEquals(0, s.island.spill.allocations)
        assertEquals(0, s.island.spill.recordings)
        assertEquals(null, spillOf(sent))
        assertTrue("nothing encoded", encodeThreads.isEmpty())
    }

    @Test
    fun eachRenderPaintsIntoABitmapItReuses() {
        // The tile moves down a pixel at a time: each render's pixels differ, and the two bitmaps (the one the page has,
        // the one the next render paints) are all it ever allocates.
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        val sent = connect(s.island)
        settle(s.root)
        for (step in 1..5) {
            (s.tile.layoutParams as FrameLayout.LayoutParams).topMargin = step
            s.tile.requestLayout()
            settle(s.root)
        }
        assertEquals("each one sent", 6, synchronized(sent) { sent.count { it.optString("type") == "spill" } })
        assertEquals("two bitmaps, reused", 2, s.island.spill.allocations)
    }

    @Test
    fun theEncodeRunsOffTheMainThreadOnABitmapTheMainThreadLeavesAlone() {
        // The PNG, its base64 and the bridge line are made on the encoder: the main thread hands it the bitmap and goes on.
        val queued = ArrayList<Runnable>()
        IslandSpill.encoder = java.util.concurrent.Executor { queued += it }
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        val sent = connect(s.island)
        settle(s.root)
        assertEquals("handed to the encoder", 1, queued.size)
        assertEquals("nothing sent from the main thread", null, lastSpill(sent))
        // The tile moves while the encode is out: rendered into another bitmap, encoded once the first is back.
        (s.tile.layoutParams as FrameLayout.LayoutParams).topMargin = 10
        s.tile.requestLayout()
        settle(s.root)
        assertEquals("one encode at a time", 1, queued.size)
        var ranOn: Thread? = null
        Thread { ranOn = Thread.currentThread(); queued.removeAt(0).run() }.apply { start(); join() }
        idle()
        assertTrue(ranOn !== Looper.getMainLooper().thread)
        // The first encode is older than what the page is to have: not sent, and the newer one is encoded now.
        assertEquals(null, lastSpill(sent))
        assertEquals(1, queued.size)
        Thread { queued.removeAt(0).run() }.apply { start(); join() }
        idle()
        val spill = spillOf(sent)!!
        assertEquals("the tile 10 px down", Math.round(10 / context().dp * 1000.0) / 1000.0, lastSpill(sent)!!.getDouble("y"), 0.0)
        assertEquals(90, spill.height)
        assertEquals(RED, spill.getPixel(50, 50))
    }

    @Test
    fun aHeapWithNoRoomForTheBitmapShowsNoSpillAndIsReportedOnce() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        IslandSpill.allocate = { _, _ -> throw OutOfMemoryError("test heap") }
        val sent = connect(s.island)
        settle(s.root)
        assertEquals(null, spillOf(sent))
        assertEquals(1, reported.count { it is OutOfMemoryError })
        // More frames, and the tile moving: no more tries, no more reports.
        (s.tile.layoutParams as FrameLayout.LayoutParams).topMargin = 10
        s.tile.requestLayout()
        settle(s.root)
        assertEquals(1, reported.count { it is OutOfMemoryError })
        assertEquals(null, s.island.failure)
    }

    @Test
    fun anyThrowableFromTheEncodeIsReportedAndFreesTheEncoder() {
        // An Error that is neither an Exception nor a full heap (a codec's LinkageError, say): caught on the encoder,
        // so its thread and the app go on, reported once, and the bitmap isn't held as out for good.
        val codec = LinkageError("test codec")
        IslandSpill.lineOf = { _, _, _, _ -> throw codec }
        val uncaught = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        IslandSpill.encoder = java.util.concurrent.Executor { r ->
            Thread { r.run() }.apply { setUncaughtExceptionHandler { _, e -> uncaught += e }; start(); join() }
        }
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        val sent = connect(s.island)
        settle(s.root)
        assertEquals("nothing left the encoder's thread", emptyList<Throwable>(), uncaught.toList())
        assertEquals(listOf<Throwable>(codec), reported.filter { it === codec })
        assertEquals(null, spillOf(sent))
        val encoding = IslandSpill::class.java.getDeclaredField("encoding").apply { isAccessible = true }
        assertEquals("the encoder's bitmap is back", null, encoding.get(s.island.spill))
    }

    /** A tile 1700 x 1000 px in a section 100 px wide: it spills over the whole of the 1600 x 1000 px island next to it. */
    private fun bigSpill(): Pair<WebIslandCardView, MutableList<JSONObject>> {
        val ctx = context()
        val islandW = 1600
        val islandH = 1000
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx).apply { addView(Tile(ctx), FrameLayout.LayoutParams(100 + islandW, islandH)) }
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        root.addView(spiller, LinearLayout.LayoutParams(100, islandH))
        root.addView(island, LinearLayout.LayoutParams(islandW, islandH))
        activity.setContentView(root)
        val sent = connect(island)
        settle(root, 100 + islandW, islandH)
        return island to sent
    }

    @Test
    fun theSpillsCapIsTheScreensAndNeverUnderAnS1s() {
        assertEquals(IslandSpill.MAX_SPILL_PIXELS, IslandSpill.maxSpillPixels(1440, 720))
        assertEquals("a smaller screen keeps the S1's", IslandSpill.MAX_SPILL_PIXELS, IslandSpill.maxSpillPixels(800, 480))
        assertEquals(2560L * 1600, IslandSpill.maxSpillPixels(2560, 1600))
        // On the S1's screen (this class's 1440 x 720 px), a 1600 x 1000 px crop is past the cap: no spill, said once.
        val (island, sent) = bigSpill()
        assertEquals(null, spillOf(sent))
        assertEquals(1, reported.count { it is IllegalStateException && "left out" in it.message.orEmpty() })
        assertEquals(0, island.spill.allocations)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun aLargerScreenGetsTheSpillOfACropPastAnS1Screen() {
        // A generic tablet, 2560 x 1600 px: the same 1600 x 1000 px crop fits its screen, so it is drawn.
        val dm = activity.resources.displayMetrics
        assertTrue("${dm.widthPixels} x ${dm.heightPixels}", dm.widthPixels.toLong() * dm.heightPixels > 1600L * 1000)
        val (_, sent) = bigSpill()
        val spill = spillOf(sent)!!
        assertEquals(1600, spill.width)
        assertEquals(1000, spill.height)
        assertEquals(RED, spill.getPixel(1599, 999))
        assertEquals(0, reported.size)
    }

    @Test
    fun thePageHoldsItsSpillUnderItsCardAndOverItsBackdrop() {
        // The page's layer: first in the body, so first among the page's boxes drawn under its normal flow (z-index -1),
        // after the view's own backdrop (html::before comes before the body in the tree), and the bridge's `spill` sets it.
        val html = WebIslandCardView.buildIslandHtml(context(), lockCard())
        val layer = html.indexOf("<div id=\"vitro-spill\" aria-hidden=\"true\"></div>")
        assertTrue("the layer", layer > 0)
        assertTrue("before the card's mount", layer < html.indexOf("<div id=\"mount\"></div>"))
        assertTrue("right after <body>", html.substring(html.indexOf("<body>") + 6, layer).isBlank())
        assertTrue(html.contains("#vitro-spill { position: fixed; left: 0; top: 0; width: 0; height: 0; z-index: -1; pointer-events: none;"))
        assertTrue(html.contains("m.type === 'spill'"))
    }

    // ------------------------------------------------------------------ the alarm panel's chip (#1311)

    @Test
    fun theAlarmChipRunsPastTheHeadersPaddingAndTheCardsEdge() {
        // hui-alarm-panel-card's header has 16 px of padding and no overflow: the "Unavailable" chip in a 150 px card is
        // drawn up to the card's edge and past it, over the card next to it (`m-bubble-state-cover-closed-position`'s
        // crop shows its end). A ViewGroup clips to its padding by default, which cut it 16 px inside the edge.
        store.putLocal(EntityState("alarm_control_panel.house", "unavailable", mapOf("friendly_name" to "House Alarm", "supported_features" to 3)))
        val ctx = context()
        val card = AlarmPanelCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}""")))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val width = (150 * ctx.dp).toInt()
        root.addView(card, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        val chip = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Unavailable" }.parent as View
        val header = chip.parent as ViewGroup
        assertFalse("the header clips to its padding", header.clipToPadding)
        assertFalse("and its children to its bounds", header.clipChildren)
        // The chip's end is past the card's: that is the case this is for.
        val at = IntArray(2).also { chip.getLocationInWindow(it) }
        val cardAt = IntArray(2).also { card.getLocationInWindow(it) }
        assertTrue("the chip ends past the card (${at[0] - cardAt[0] + chip.width} of $width)", at[0] - cardAt[0] + chip.width > width)
        // Painted: a pixel of the chip past the header's padding edge (16 px inside the card's end) and past the card's.
        val bmp = Bitmap.createBitmap(width * 2, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        val y = at[1] - cardAt[1] + chip.height / 2
        val inPadding = width - (4 * ctx.dp).toInt()
        val pastCard = width + (4 * ctx.dp).toInt()
        assertTrue("chip at the padding's edge", Color.alpha(bmp.getPixel(inPadding, y)) > 0 && bmp.getPixel(inPadding, y) != ctx.theme.cardBackgroundColor)
        assertTrue("chip past the card", Color.alpha(bmp.getPixel(pastCard, y)) > 0)
    }

    @Test
    fun aCardThatStartsAndStopsSpillingAfterLayoutUpdatesTheIslandsSpill() {
        // #4693: a card that isn't built to spill (and isn't inside a SpillsPastEdges container) discovers at layout
        // that its content overflows and calls spillContent(), then later unspillContent(). IslandSpill must re-walk
        // its tree on both transitions so the island receives the spill and clears it when spilling stops.
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val card = CardSurface(ctx)
        val overflow = object : View(activity) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = RED })
            }
        }
        card.addView(overflow, FrameLayout.LayoutParams(160, 100))
        val island = WebIslandCardView(ctx, lockCard()).apply {
            applyStyleCss("ha-card { background: none; border: none; }")
        }
        root.addView(card, LinearLayout.LayoutParams(100, 100))
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        val sent = connect(island)
        settle(root, w = 200, h = 100)
        assertNull("before spillContent, card is not tracked as spilling", spillOf(sent))

        // Card starts spilling after layout without any attach/detach.
        card.spillContent(overflow)
        settle(root, w = 200, h = 100)
        val spill = spillOf(sent)
        assertTrue("island must discover card after spillContent", spill != null)
        assertColor(RED, spill!!.getPixel(20, 50))

        // Card stops spilling after layout without any attach/detach.
        card.unspillContent(overflow)
        settle(root, w = 200, h = 100)
        assertNull("island must drop card and clear spill after unspillContent", spillOf(sent))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        val RED = Color.rgb(255, 0, 0)
        val BLUE = Color.rgb(0, 0, 255)
        val GREEN = Color.rgb(0, 255, 0)

        /** Past the longest a render of an island's spill waits ([IslandSpill.MIN_GAP_MS]). */
        const val RENDER_WAIT_MS = 200L
    }
}
