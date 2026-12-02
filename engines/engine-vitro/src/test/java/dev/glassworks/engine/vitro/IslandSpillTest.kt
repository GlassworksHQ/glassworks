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
 * What an earlier card spills onto an island lies over the island's page where the island's card lets it through
 * (#1406, #1404, #1409, #1121). Home Assistant paints in DOM order: a layout-card's second tile that runs onto the next
 * section is under that section's `ha-card`, which hides it when opaque and shows it when transparent (`card_mod:
 * background: none`) or translucent (the Vitro Glass theme's 4.5% white). The island's page is a SurfaceView that cuts a
 * hole in the window and paints an opaque backdrop, so what the earlier card painted there is gone; the island draws it
 * again over its page ([dev.glassworks.engine.vitro.cards.IslandSpill]).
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

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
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

    // ------------------------------------------------------------------ what the island's card lets through

    @Test
    fun aCardThatSaysBackgroundNoneLetsEverythingThrough() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; border: none; }") }
        assertEquals(1f, s.island.letsThrough(), 0.001f)
    }

    @Test
    fun anOpaqueCardLetsNothingThrough() {
        // HA's dark theme: the card color is opaque, so the island's `ha-card` hides what is under it.
        val s = scene(context())
        assertEquals(0f, s.island.letsThrough(), 0.001f)
        // A card_mod fill that is opaque, too.
        val t = scene(context()) { it.applyStyleCss("ha-card { background: #112233; }") }
        assertEquals(0f, t.island.letsThrough(), 0.001f)
    }

    @Test
    fun theGlassThemesFillLetsAllButItsShareThrough() {
        val ctx = context(theme = "Vitro Glass")
        val fill = Color.alpha(ctx.theme.cardBackgroundColor)
        assertTrue("the Glass theme's card is translucent: $fill", fill in 1..254)
        val s = scene(ctx)
        assertEquals(1f - fill / 255f, s.island.letsThrough(), 0.001f)
    }

    @Test
    fun aTranslucentCardModFillAndAnOpacityCountByTheirProduct() {
        val half = scene(context()) { it.applyStyleCss("ha-card { background: rgba(0, 0, 255, 0.5); }") }
        assertEquals(1f - 0.5f, half.island.letsThrough(), 0.01f)
        val faded = scene(context()) { it.applyStyleCss("ha-card { background: #0000ff; opacity: 0.25; }") }
        assertEquals(1f - 0.25f, faded.island.letsThrough(), 0.01f)
    }

    @Test
    fun aGradientIsLeftAsItWasBecauseItsAlphaCantBeTold() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: linear-gradient(red, rgba(0, 0, 255, 0.2)); }") }
        assertEquals(0f, s.island.letsThrough(), 0f)
    }

    @Test
    fun aCardInsideAnOpaqueCardLetsNothingThroughEither() {
        // The fills of the cards round the island lie over what is under them as well.
        val ctx = context()
        val outer = object : CardSurface(ctx) {}
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; }") }
        outer.addView(island)
        activity.setContentView(outer)
        idle()
        assertEquals(0f, island.letsThrough(), 0.001f)
    }

    // ------------------------------------------------------------------ what is painted over the island

    @Test
    fun aSpillShowsThroughAnIslandWhoseCardIsTransparent() {
        // #1404: `x-sections-island-cardmod-*`, the island's `ha-card { background: none }`.
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; border: none; }") }
        val bmp = draw(s.root)
        assertColor(RED, bmp.getPixel(50, 50)) // the tile in its own section
        assertColor(RED, bmp.getPixel(150, 50)) // and its spill over the island, over the page's blue
    }

    @Test
    fun aReplayedCardPaintsItsContentAndBorderButNotItsFillSoTheIslandsInkStaysVisible() {
        // #1343 (`x-layout-card-tile-plain-dark` at 150 px): the layout-card's second tile spills onto the next section's
        // island, whose card is transparent. HA paints the tile's fill, then its ink, then the island's ink over both. The
        // replay's opaque tile fill covered the island, so its text ("Front Door") was gone: the tile's "Patio Heater" had
        // 69% of the ink HA's pixels hold (the report's weight -30.2%; the strips' ink sums 138,856 against 201,277).
        // The fill is left out of the replay: the island's page shows where it was, the tile's text and border over it.
        val ctx = context()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false }
        val spiller = Spiller(ctx)
        val grey = Color.rgb(40, 40, 40)
        val tile = object : CardSurface(ctx) {
            override fun onDraw(canvas: Canvas) {
                canvas.drawRect(140f, 40f, 160f, 60f, android.graphics.Paint().apply { color = RED })
            }
        }.apply {
            background = HaCardDrawable().apply { setColor(grey); setStroke(1, Color.argb(255, 255, 255, 0)) }
        }
        spiller.addView(tile, FrameLayout.LayoutParams(200, 100))
        val island = WebIslandCardView(ctx, lockCard()).also { it.applyStyleCss("ha-card { background: none; border: none; }") }
        root.addView(spiller, LinearLayout.LayoutParams(100, 100))
        root.addView(island, LinearLayout.LayoutParams(100, 100))
        activity.setContentView(root)
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 200, 100)
        val bmp = draw(root)
        assertColor(grey, bmp.getPixel(50, 20)) // the tile's fill in its own section, as always
        assertColor(RED, bmp.getPixel(150, 50)) // the tile's content over the island
        assertColor(BLUE, bmp.getPixel(120, 20)) // the page, where the fill was
        assertColor(Color.rgb(255, 255, 0), bmp.getPixel(199, 50)) // the tile's right border
        assertColor(Color.rgb(255, 255, 0), bmp.getPixel(150, 0)) // and its top one
    }

    @Test
    fun anOpaqueCardHidesTheSpillAsHaDoes() {
        // `x-sections-island-plain-dark`, which already matched: HA's opaque `ha-card` lies over the spill.
        val s = scene(context())
        val bmp = draw(s.root)
        assertColor(RED, bmp.getPixel(50, 50))
        assertColor(BLUE, bmp.getPixel(150, 50))
    }

    @Test
    fun aTranslucentCardLetsTheSpillThroughByWhatItLeavesOpen() {
        // #1406 and #1409, the Glass theme: 4.5% white over the spill.
        val ctx = context(theme = "Vitro Glass")
        val share = 1f - Color.alpha(ctx.theme.cardBackgroundColor) / 255f
        val s = scene(ctx)
        val px = draw(s.root).getPixel(150, 50)
        val red = Color.red(px)
        // Over the blue page, the red tile at `share`: red is `share * 255`, blue is what is left of the page's.
        assertEquals((share * 255).toInt().toFloat(), red.toFloat(), 3f)
        assertEquals(((1f - share) * 255).toInt().toFloat(), Color.blue(px).toFloat(), 3f)
    }

    @Test
    fun aHalfTransparentCardShowsHalfOfTheSpill() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: rgba(0, 0, 255, 0.5); }") }
        val px = draw(s.root).getPixel(150, 50)
        assertEquals(128f, Color.red(px).toFloat(), 3f)
        assertEquals(127f, Color.blue(px).toFloat(), 3f)
    }

    @Test
    fun theSpillIsClippedToTheIslandAndNothingPaintsPastIt() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        // The scene is 200 wide; an island 100 wide at x = 100 is clipped to it: its own box only.
        val wide = Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888)
        s.root.draw(Canvas(wide))
        assertEquals("nothing is drawn past the root", Color.TRANSPARENT, wide.getPixel(250, 50))
    }

    @Test
    fun onlyTheCardsBeforeTheIslandAreDrawnOverIt() {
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
    fun aCardWithAnIslandInItIsLeftOutBecauseASurfaceCantBeDrawnTwice() {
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
    fun theSecondTileOfTheIslandsOwnLayoutCardIsNotDrawnOverItAsAnEarlierOne() {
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
    fun aFillViewportIslandAndAHiddenCardDrawNothingOver() {
        val s = scene(context()) { it.applyStyleCss("ha-card { background: none; }") }
        s.tile.visibility = View.GONE
        assertColor(BLUE, draw(s.root).getPixel(150, 50))
        val full = WebIslandCardView(context(), lockCard(), fillViewport = true)
        assertEquals(0f, full.letsThrough(), 0f)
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
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 500, 100)
        val bmp = draw(root)
        assertColor(RED, bmp.getPixel(250, 50))
        assertColor(RED, bmp.getPixel(350, 50))
        assertColor(BLUE, bmp.getPixel(450, 50))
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

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private companion object {
        val RED = Color.rgb(255, 0, 0)
        val BLUE = Color.rgb(0, 0, 255)
        val GREEN = Color.rgb(0, 255, 0)
    }
}
