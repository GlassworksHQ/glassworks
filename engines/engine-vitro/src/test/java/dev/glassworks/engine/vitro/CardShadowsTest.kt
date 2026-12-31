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
import android.graphics.RectF
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardGlass
import dev.glassworks.engine.vitro.ui.CardShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.Holders
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.ScrollPath
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.drawsShadow
import dev.glassworks.engine.vitro.ui.shadowSurface
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/** The cards' shadows drawn on what the cards stand on (#4386, #4097). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w960dp-h1200dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardShadowsTest {
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val tile = """{"type":"tile","entity":"light.a"}"""
    private lateinit var view: VitroView
    private var template: ((String) -> Unit)? = null

    private val worker = CardGlass.worker

    @Before fun atOnce() {
        CardGlass.worker = java.util.concurrent.Executor { it.run() }
        // Most of these change a card more often than they draw it, which Android wouldn't tell: they look at every card, as below Android 8.
        CardShadows.told = { false }
    }

    private val told = CardShadows.told

    @After fun close() {
        CardShadows.told = told
        CardGlass.worker = worker
        controller.close()
    }

    private fun show(shown: String, fill: String = "transparent", shadow: String = "0 0 0 6px rgb(255,0,0)", vararg more: Pair<String, String>) {
        val theme = ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-background" to fill, "ha-card-box-shadow" to shadow, "ha-card-border-width" to "0px") + more)))
        view = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.ALL
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> template = answer; { template = null } })
            setThemes(theme)
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$shown]}""")), null)
        }
        controller.get().setContentView(view)
        repeat(4) { frame() }
    }

    private fun frame() {
        ShadowLooper.idleMainLooper()
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 1200)
        view.viewTreeObserver.dispatchOnGlobalLayout()
        view.viewTreeObserver.dispatchOnPreDraw()
    }

    private fun picture() = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    private val cards get() = ParityViews.all(view).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }.toList()
    private fun at(c: View) = Rect(0, 0, c.width, c.height).also { view.offsetDescendantRectToMyCoords(c, it) }
    private fun apart(p: Int, q: Int) = maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
    /** [bmp] with the card itself blanked. */
    private fun outside(c: View, bmp: Bitmap) = bmp.copy(Bitmap.Config.ARGB_8888, true).also { Canvas(it).drawRect(at(c), android.graphics.Paint()) }
    private fun layers(c: View) = generateSequence(c) { it.parent as? View }.takeWhile { it !== view }.count { it.layerType == View.LAYER_TYPE_HARDWARE }

    /** Red [by] px past the middle of each of its sides. */
    private fun assertRing(c: View, bmp: Bitmap, by: Int = 4) {
        val b = at(c)
        for ((x, y) in listOf(b.left - by to b.centerY(), b.right + by - 1 to b.centerY(), b.centerX() to b.top - by, b.centerX() to b.bottom + by - 1)) {
            if (x in 0 until 960 && y in 0 until 1200) assertEquals("round ${b.toShortString()} at $x, $y", Color.RED, bmp.getPixel(x, y))
        }
    }

    private fun assertOnGround(count: Int) {
        assertEquals(count, cards.size)
        assertTrue("none draws its own", cards.none { it.drawsShadow || it.elevation != 0f })
        val bmp = picture()
        for (c in cards) assertRing(c, bmp)
        assertEquals("one layer round each", List(count) { 1 }, cards.map(::layers))
    }

    private val stacked = """$tile,{"type":"vertical-stack","cards":[$tile,{"type":"horizontal-stack","cards":[$tile,$tile]}]},$tile"""

    @Test fun onlyOrderShadowsWhileThereIsOneToCast() {
        val ordered = CardShadows.ordered
        val recorded = CardShadows.recorded
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", fill = "white", shadow = "none")
        assertEquals(ordered, CardShadows.ordered)
        assertEquals(recorded, CardShadows.recorded)
        val card = cards.last()
        val plain = picture()
        repeat(2) {
            card.applyStyleCss("ha-card { box-shadow: 0 0 0 6px red; }")
            frame()
            assertRing(card, picture())
            assertTrue(card.shadowSurface?.shadowElsewhere == true)
            card.offsetTopAndBottom(-20)
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("overlaps the shadowless card", card.drawsShadow)
            card.offsetTopAndBottom(20)
            repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
            assertTrue("back on the ground", card.shadowSurface?.shadowElsewhere == true)
            card.applyStyleCss("ha-card { box-shadow: none; }")
            frame()
            assertTrue("no ring left", plain.sameAs(picture()))
            val settled = CardShadows.ordered to CardShadows.recorded
            card.offsetTopAndBottom(1)
            view.viewTreeObserver.dispatchOnPreDraw()
            card.offsetTopAndBottom(-1)
            frame()
            assertEquals(settled, CardShadows.ordered to CardShadows.recorded)
        }
    }

    @Test fun masonry() = show("""{"type":"masonry","cards":[$stacked]}""").run { assertOnGround(5) }

    @Test fun filled() = show("""{"type":"masonry","cards":[$stacked]}""", fill = "rgb(30, 44, 66)").run { assertOnGround(5) }

    @Test fun tinted() = show("""{"type":"masonry","cards":[$stacked]}""", fill = "rgba(30, 44, 66, 0.4)").run { assertOnGround(5) }

    @Test fun aCardWithoutASurfaceDropsItsUnevenShadowToo() {
        val markdown = """{"type":"markdown","text_only":true,"content":"Words"}"""
        show("""{"type":"masonry","cards":[$markdown]}""", "white", "0 0 0 6px red", "ha-card-border-radius" to "28px 0")
        val card = ParityViews.all(view).filterIsInstance<CardSurface>().single { it.cardType == "markdown" }
        val b = at(card)
        val bmp = picture()
        assertEquals("no ring", bmp.getPixel(b.centerX(), b.bottom + 60), bmp.getPixel(b.centerX(), b.bottom + 3))
        assertTrue(card.background == null && card.shadowSurface == null && !card.drawsShadow && card.elevation == 0f)
    }

    @Test fun aTemplateMovesThePaneFillAndClipBetweenUnevenAndEvenCorners() {
        val styled = """{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { border-radius: {{ radius }}; }"}}"""
        show("""{"type":"masonry","cards":[$styled]}""", "white")
        val card = cards.single()
        val content = View(card.context).apply { setBackgroundColor(Color.GREEN) }
        card.addView(content, ViewGroup.LayoutParams(12, 12))
        for (radius in listOf("28px 0", "0px", "28px 0")) {
            template!!("ha-card { border-radius: $radius; }")
            repeat(2) { frame() }
            assertOnGround(1)
            val b = at(card)
            val bmp = picture()
            val round = radius != "0px"
            assertEquals("pane $radius", !round, bmp.getPixel(b.left + 2, b.top - 3) == Color.RED)
            assertEquals("content $radius", !round, bmp.getPixel(b.left + 2, b.top + 2) == Color.GREEN)
            val fill = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            card.background.draw(Canvas(fill))
            assertEquals("fill $radius", !round, fill.getPixel(2, 2) == Color.WHITE)
            assertEquals("opposite corner $radius", Color.WHITE, fill.getPixel(card.width - 3, 2))
        }
    }

    @Test fun theGroundFollowsUnevenCornersWhenAStyleChanges() {
        show("""{"type":"masonry","cards":[$tile]}""")
        val card = cards.single()
        for ((radius, left) in listOf("25% 0 / 50% 0" to true, "0 24px" to false, "0" to false)) {
            card.applyStyleCss("ha-card { border-radius: $radius; }")
            frame()
            assertOnGround(1)
            val b = at(card)
            val bmp = picture()
            assertEquals(radius, !left, bmp.getPixel(b.left + 2, b.top - 3) == Color.RED)
            assertEquals(radius, left || radius == "0", bmp.getPixel(b.right - 3, b.top - 3) == Color.RED)
        }
    }

    @Test fun theGroundDrawsAnUnevenRingOnlyOnce() {
        show("""{"type":"masonry","cards":[$tile]}""", "white", "0 0 0 6px rgba(255,0,0,0.5)", "ha-card-border-radius" to "28px 0")
        val c = cards.single()
        val b = at(c)
        val bmp = picture()
        assertTrue("the card can keep its layer", !c.drawsShadow && c.elevation == 0f && layers(c) == 1)
        val page = bmp.getPixel(b.centerX(), b.bottom + 60)
        val red = Color.red(bmp.getPixel(b.centerX(), b.top - 3))
        assertEquals("half-red ring", (255 + Color.red(page)) / 2f, red.toFloat(), 2f)
        assertEquals("around the arc", red, Color.red(bmp.getPixel(b.left + 6, b.top + 6)))
    }

    @Test fun aButtonPictureCanReplaceTheFillWhileTheGroundKeepsTheShadow() {
        val button = """{"type":"custom:button-card","entity":"light.a","styles":{"card":[{"border-radius":"25% 0 / 50% 0"}]}}"""
        show("""{"type":"masonry","cards":[$button]}""")
        val c = ParityViews.all(view).filterIsInstance<CardSurface>().single()
        val b = at(c)
        val plain = c.background
        for (fill in listOf(plain, android.graphics.drawable.ColorDrawable(Color.TRANSPARENT), plain)) {
            c.background = fill
            frame()
            val bmp = picture()
            assertTrue(!c.drawsShadow && c.elevation == 0f)
            assertRing(c, bmp)
            assertTrue(bmp.getPixel(b.left + 2, b.top - 3) != Color.RED)
            assertEquals(Color.RED, bmp.getPixel(b.right - 3, b.top - 3))
        }
    }

    @Test fun sidebar() = show("""{"type":"sidebar","cards":[$tile,{"type":"tile","entity":"light.a","view_layout":{"position":"sidebar"}}]}""").run { assertOnGround(2) }

    @Test fun sections() = show("""{"type":"sections","sections":[{"cards":[$tile,$tile]},{"cards":[$tile]}]}""").run { assertOnGround(3) }

    /** A panel view's cards have no shadow of the theme's, as in Home Assistant, only one of their own. */
    @Test fun panel() {
        val own = """{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { box-shadow: 0 0 0 6px rgb(255,0,0); }"}}"""
        show("""{"type":"panel","cards":[{"type":"vertical-stack","cards":[$tile,$own]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(0,0,255)")
        assertTrue("none draws its own", cards.none { it.drawsShadow || it.elevation != 0f })
        assertRing(cards[1], picture(), by = 3)
    }

    /** A panel view's only card is what the view scrolls: nothing in there to draw its shadow on, so it keeps it, and its surface. */
    @Test fun aPanelsOnlyCardKeepsItsShadow() {
        show("""{"type":"panel","cards":[{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { box-shadow: 0 0 0 6px rgb(255,0,0); }"}}]}""")
        val card = cards.single()
        assertTrue("its own surface", card.background is HaCardDrawable)
        assertTrue("and shadow", card.drawsShadow)
        card.applyStyleCss("ha-card { background: rgb(0, 80, 0); box-shadow: none; }")
        repeat(2) { frame() }
        assertEquals("a new style shows", Color.rgb(0, 80, 0), picture().getPixel(at(card).centerX(), at(card).bottom - 20))
    }

    /** Over the section's own color, not under it. */
    @Test fun aColoredSection() = show("""{"type":"sections","sections":[{"background":{"color":"#0000ff","opacity":100},"cards":[$tile,$tile]}]}""").run { assertOnGround(2) }

    /** Nor does the section's edge cut a wide one. */
    @Test fun aWideShadowPastAColoredSection() {
        show("""{"type":"sections","sections":[{"background":{"color":"#0000ff","opacity":100},"cards":[$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
        assertRing(cards.single(), picture(), by = 18)
    }

    /** A card's shadow lies on the card before it, over what's in it, and under the one after it. */
    @Test fun aLaterCardsShadowIsOverTheOneBefore() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
        val (first, second) = cards.map(::at)
        val bmp = picture()
        assertTrue("a gap of ${second.top - first.bottom}", second.top - first.bottom in 1..12)
        assertEquals("on the first one's edge", Color.RED, bmp.getPixel(first.centerX(), first.bottom - 3))
        assertEquals("not on the second", Color.WHITE, bmp.getPixel(second.centerX(), second.top + 3))
        assertEquals("nor further than it reaches", Color.WHITE, bmp.getPixel(first.centerX(), first.bottom - 14))
    }

    /** The same picture as when each card draws its own, one after the other, with a soft shadow that reaches others. */
    @Test fun aSoftShadowIsTheSameAsDrawnCardByCard() {
        show("""{"type":"masonry","cards":[{"type":"grid","columns":2,"square":false,"cards":[$tile,$tile,$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 8px 32px rgba(255,0,0,0.4)")
        val ground = picture()
        val boxes = cards.map(::at)
        // Card by card, on a plain page: past the cards, and on them below their content.
        val want = Bitmap.createBitmap(960, 1200, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            canvas.drawColor(ground.getPixel(950, 1190))
            for (c in cards) {
                val b = at(c)
                val s = c.background as HaCardDrawable
                s.castAt(canvas, RectF(b)) {}
                canvas.save()
                canvas.translate(b.left.toFloat(), b.top.toFloat())
                s.draw(canvas)
                canvas.restore()
            }
        }
        var most = 0
        var on = 0
        for (b in boxes) for (d in 1..6) for ((x, y) in listOf(b.centerX() to b.bottom - d, b.right - d to b.centerY(), b.centerX() to b.bottom + d, b.right + d to b.centerY())) {
            val (p, q) = want.getPixel(x, y) to ground.getPixel(x, y)
            if (Color.green(p) in 200..252) on++
            most = maxOf(most, abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
        }
        assertTrue("$on places on a card are in another's shadow", on > 10)
        assertTrue("off by $most of 255", most <= 2)
    }

    @Test fun theShadowMovesAndFadesWithItsCard() {
        show("""{"type":"masonry","cards":[$tile]}""")
        val card = cards.single()
        val b = at(card)
        val page = picture().getPixel(b.centerX(), b.bottom + 60)
        card.translationY = 100f
        view.viewTreeObserver.dispatchOnPreDraw()
        picture().let { bmp ->
            assertEquals("gone from there", page, bmp.getPixel(b.centerX(), b.top - 4))
            assertEquals("with the card", Color.RED, bmp.getPixel(b.centerX(), b.bottom + 103))
        }
        card.translationY = 0f
        card.alpha = 0.5f
        view.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("half", Color.green(page) / 2f, Color.green(picture().getPixel(b.centerX(), b.top - 4)).toFloat(), 2f)
        card.alpha = 1f
        view.viewTreeObserver.dispatchOnPreDraw()
        assertRing(card, picture())
    }

    /** The shadow of a card that moves or fades is drawn apart: the page's are worked out and recorded only as it starts and stops. The stack it's in has no layer meanwhile, and gets it back. */
    @Test fun aMovingCardsShadowIsDrawnApart() {
        for (fill in listOf("transparent", "rgb(30, 44, 66)")) {
            show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]},$tile]}""", fill = fill)
            val card = cards[1]
            card.translationY = 1f
            view.viewTreeObserver.dispatchOnPreDraw()
            val (ordered, recorded) = CardShadows.ordered to CardShadows.recorded
            for (y in 2..9) {
                card.translationY = y.toFloat()
                card.alpha = 1f - y / 100f
                ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                view.viewTreeObserver.dispatchOnPreDraw()
            }
            assertEquals("$fill: the pairs aren't worked out again", ordered, CardShadows.ordered)
            assertEquals("$fill: nor the page's shadows recorded", recorded, CardShadows.recorded)
            assertEquals("$fill: but for the stack it moves in, each has its layer", listOf(0, 0, 1), cards.map(::layers))
            card.alpha = 1f
            view.viewTreeObserver.dispatchOnPreDraw()
            val b = at(card)
            picture().let { bmp -> for ((x, y) in listOf(b.left - 4 to b.centerY(), b.right + 3 to b.centerY() + 9)) assertEquals("$fill: at $x, $y", Color.RED, bmp.getPixel(x, y)) }
            card.translationY = 0f
            view.viewTreeObserver.dispatchOnPreDraw()
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("$fill: still again", recorded + 1, CardShadows.recorded)
            assertOnGround(3)
        }
    }

    /** Over the card before it and under the one after it, as when it stands. */
    @Test fun aFadingCardsShadowLiesAsBefore() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
        cards[1].alpha = 0.5f
        view.viewTreeObserver.dispatchOnPreDraw()
        val (first, _, third) = cards.map(::at)
        val bmp = picture()
        assertEquals("half red on the first", 127f, Color.green(bmp.getPixel(first.centerX(), first.bottom - 3)).toFloat(), 2f)
        assertEquals("not on the third", Color.WHITE, bmp.getPixel(third.centerX(), third.top + 3))
    }

    /** A page half black, half white, whose cards are glass. */
    private fun glass(shadow: String, scrolls: Boolean, count: Int = 2) {
        val b = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).apply { for (y in 0 until 40) for (x in 0 until 60) setPixel(x, y, if (x < 30) Color.BLACK else Color.WHITE) }
        val png = android.util.Base64.encodeToString(java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), android.util.Base64.NO_WRAP)
        show(
            """{"type":"masonry","background":{"image":"data:image/png;base64,$png","size":"cover","attachment":"${if (scrolls) "scroll" else "fixed"}"},"cards":[{"type":"vertical-stack","cards":[${List(count) { tile }.joinToString()}]}]}""",
            fill = "rgba(0, 0, 200, 0.4)", shadow = shadow, "ha-card-backdrop-filter" to "blur(12px)", "ha-card-border-radius" to "16px",
        )
        // The image threads decode the picture, however long that takes: more frames don't wait for them (#4690).
        awaitCondition("the page's background", tick = { frame() }) { view.backdropController.activeImageDrawableForTests != null }
        repeat(3) { frame() }
        // Glass is only made for what's near the screen.
        assertTrue("glass", cards.all { it.background is HaCardDrawable } && view.backdropController.glass.shownPieces.let { if (count == 2) it.size == cards.size else it.isNotEmpty() })
    }

    /** The shadow of the card before it shows on a card with glass, under the card's own color, with either kind of background. */
    @Test fun aShadowLiesOnTheGlassAfterIt() {
        for (scrolls in listOf(false, true)) {
            glass("none", scrolls)
            val without = picture()
            assertTrue("the glass has the color", cards.all { (it.background as HaCardDrawable).fillElsewhere })
            glass("0 0 0 24px rgb(255,0,0)", scrolls)
            val bmp = picture()
            assertEquals("a card draws its color itself where a shadow is under it", listOf(true, false), cards.map { (it.background as HaCardDrawable).fillElsewhere })
            val b = at(cards[1])
            assertEquals("in the gap", Color.RED, bmp.getPixel(b.centerX(), b.top - 3))
            // Blue by 0.4 over red, whatever is behind.
            for (y in 1..12) bmp.getPixel(b.centerX(), b.top + y).let { p ->
                assertEquals("scrolls: $scrolls, $y px into the glass", listOf(153f, 80f), listOf(Color.red(p).toFloat(), Color.blue(p).toFloat()).mapIndexed { n, c -> if (abs(c - listOf(153f, 80f)[n]) <= 2) listOf(153f, 80f)[n] else c })
            }
            // Within a rounding step: the card paints its color now, not the glass.
            for (y in 20..24) assertTrue("not further than it reaches", apart(without.getPixel(b.centerX(), b.top + y), bmp.getPixel(b.centerX(), b.top + y)) <= 2)
        }
    }

    /** Beside a glass card's round corners a neighbor's soft shadow goes on evenly: no edge where the card's box begins. */
    @Test fun noBoxShowsBesideARoundCorner() {
        for (scrolls in listOf(false, true)) {
            glass("0 8px 32px rgba(0,0,0,0.4)", scrolls)
            val bmp = picture()
            val b = at(cards[1])
            for (d in 0..2) {
                assertTrue("across the left edge, $d px down", apart(bmp.getPixel(b.left - 1, b.top + d), bmp.getPixel(b.left, b.top + d)) <= 2)
                assertTrue("across the top edge, $d px in", apart(bmp.getPixel(b.left + d, b.top - 1), bmp.getPixel(b.left + d, b.top)) <= 2)
                assertTrue("across the right edge, $d px down", apart(bmp.getPixel(b.right, b.top + d), bmp.getPixel(b.right - 1, b.top + d)) <= 2)
            }
        }
    }

    /** The page's own background, there before the shadows, still has itself drawn again when it changes. */
    @Test fun theBackgroundUnderThemStillChanges() {
        glass("0 0 0 6px rgb(255,0,0)", scrolls = true)
        val ground = generateSequence<View>(cards[0]) { it.parent as? View }.first { it.background is CardShadows.Sheet }
        val sheet = ground.background as CardShadows.Sheet
        assertTrue("the glass and its picture are in it", sheet.inner != null)
        assertTrue(sheet.inner!!.callback === sheet && sheet.callback === ground)
    }

    /** With a foreground of its own there, a shadow is all under the cards, and whole. */
    @Test fun aGroundWithAForeground() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", shadow = "0 0 0 24px rgb(255,0,0)")
        val ground = generateSequence<View>(cards[0]) { it.parent as? View }.first { it.background is CardShadows.Sheet }
        ground.foreground = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        ground.background.invalidateSelf()
        val first = at(cards[0])
        assertEquals("on the see-through card before it", Color.RED, picture().getPixel(first.centerX(), first.bottom - 3))
    }

    /** The shadows go with the scroll. It neither works anything out nor records a shadow again. */
    @Test fun aScrollRecordsNoShadow() {
        for (scrolls in listOf(false, true)) {
            glass("0 0 0 6px rgb(255,0,0)", scrolls)
            val scroll = ParityViews.all(view).filterIsInstance<android.widget.ScrollView>().first { s -> generateSequence<View>(cards[0]) { it.parent as? View }.any { it === s } }
            scroll.getChildAt(0).bottom += 400
            view.viewTreeObserver.dispatchOnPreDraw()
            val (ordered, recorded) = CardShadows.ordered to CardShadows.recorded
            for (y in 1..30) {
                scroll.scrollTo(0, y)
                view.viewTreeObserver.dispatchOnPreDraw()
            }
            assertEquals(30, scroll.scrollY)
            assertRing(cards[1], picture())
            assertEquals("scrolls along: $scrolls, worked out", ordered, CardShadows.ordered)
            assertEquals("scrolls along: $scrolls, recorded", recorded, CardShadows.recorded)
        }
    }

    /** A frame looks at what holds the cards once, not again for each card; and only cards near each other are asked for a shadow between them. */
    @Test fun manyCardsCostLittleMore() {
        val counts = listOf(10, 40).map { n ->
            show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[${List(n) { tile }.joinToString()}]}]}""", shadow = "0 8px 32px rgba(255,0,0,0.4)")
            assertEquals(n, cards.size)
            val climbed = Holders.climbed
            view.viewTreeObserver.dispatchOnPreDraw()
            val weighed = CardShadows.weighed
            val ordered = CardShadows.ordered
            cards.last().let { it.offsetTopAndBottom(1) }
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("one card laid out elsewhere", 1, CardShadows.ordered - ordered)
            (Holders.climbed - climbed) / 2 to CardShadows.weighed - weighed
        }
        assertTrue("a frame looks at something: $counts", counts[0].first > 0)
        assertEquals("views looked at for 10 cards and for 40", counts[0].first, counts[1].first)
        assertEquals("each asks only the one before it", listOf(9, 39), counts.map { it.second })
    }

    /** A page at rest asks for nothing. */
    @Test fun atRestNothingIsRecorded() {
        glass("0 0 0 6px rgb(255,0,0)", scrolls = false)
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        val recorded = CardShadows.recorded
        repeat(5) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(recorded, CardShadows.recorded)
    }

    /** Two cards fade at once, each as far as it is, with no layer for either. */
    @Test fun twoCardsFade() {
        show("""{"type":"masonry","cards":[$tile,$tile]}""", shadow = "0 0 0 6px rgb(255,0,0), 0 0 0 5px rgb(255,0,0)")
        val page = Color.green(picture().getPixel(940, 1100))
        cards[0].alpha = 0.5f
        cards[1].alpha = 0.25f
        view.viewTreeObserver.dispatchOnPreDraw()
        val bmp = picture()
        // On the sides where the other one's shadow isn't.
        val (first, second) = cards.map(::at)
        assertEquals("the first", page * 0.5f, Color.green(bmp.getPixel(first.centerX(), first.top - 4)).toFloat(), 2f)
        assertEquals("the second", page * 0.75f, Color.green(bmp.getPixel(second.centerX(), second.bottom + 4)).toFloat(), 2f)
    }

    /** A soft one's copies are paler by themselves, and one that's painted takes a layer no larger than it is. */
    @Test fun aPaleShadowTakesNoWholeLayer() {
        val layers = ArrayList<android.graphics.RectF>()
        val canvas = object : Canvas(Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)) {
            override fun saveLayerAlpha(l: Float, t: Float, r: Float, b: Float, alpha: Int): Int { layers += RectF(l, t, r, b); return super.saveLayerAlpha(l, t, r, b, alpha) }
        }
        val parsed = { css: String -> dev.glassworks.engine.vitro.ui.BoxShadows.parse(css, Color.BLACK)!! }
        val box = RectF(200f, 200f, 500f, 300f)
        dev.glassworks.engine.vitro.ui.BoxShadows(parsed("0 2px 8px black"), 1f, 12f).draw(canvas, box, FloatArray(8) { 12f }, alpha = 0.5f)
        assertEquals("copied", 0, layers.size)
        dev.glassworks.engine.vitro.ui.BoxShadows(parsed("0 0 0 6px black"), 1f, 12f).draw(canvas, box, FloatArray(8) { 12f }, alpha = 0.5f)
        assertTrue("painted: $layers", layers.single().let { it.width() < 330 && it.height() < 130 })
    }

    /** Cards pulled over each other: the later one draws its own, over the one before it. */
    @Test fun aCardOverAnotherDrawsItsOwn() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""")
        cards[1].let { it.offsetTopAndBottom(-20) }
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(listOf(false, true), cards.map { it.drawsShadow })
        cards[1].let { it.offsetTopAndBottom(20) }
        repeat(3) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertOnGround(2)
    }

    /** A card shifted onto the one before it, by a style of its own, draws its own shadow there, over that one. */
    @Test fun aCardShiftedOntoAnotherDrawsItsOwn() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""")
        cards[1].translationY = -30f
        view.viewTreeObserver.dispatchOnPreDraw()
        ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        repeat(3) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertEquals(listOf(false, true), cards.map { it.drawsShadow })
    }

    /**
     * A card that stands moved, scaled or turned, by a style of its own: its shadow lies on the card before it, and under the one after, as
     * any other's.
     */
    @Test fun aCardThatStandsMovedLiesOnTheOneBefore() {
        fun stand(how: (View) -> Unit): Pair<Bitmap, List<Rect>> {
            show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
            how(cards[1])
            view.viewTreeObserver.dispatchOnPreDraw()
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
            return picture() to cards.map(::at)
        }
        for ((name, how) in listOf<Pair<String, (View) -> Unit>>("moved" to { it.translationX = 30f }, "scaled" to { it.scaleX = 0.9f }, "turned" to { it.rotation = 0.5f })) {
            val (bmp, at) = stand(how)
            val (first, second, third) = at
            assertTrue("$name: the ground draws it", cards.none { it.drawsShadow })
            assertEquals("$name: on the first", Color.RED, bmp.getPixel(first.centerX(), first.bottom - 3))
            assertEquals("$name: in the gap", Color.RED, bmp.getPixel(second.centerX(), second.top - 5))
            assertEquals("$name: not on the third", Color.WHITE, bmp.getPixel(third.centerX(), third.top + 6))
        }
        // The one before stands moved: the next one's shadow is on it where it is now.
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
        cards[0].translationX = 30f
        view.viewTreeObserver.dispatchOnPreDraw()
        ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        val first = at(cards[0])
        assertEquals("on the moved one", Color.RED, picture().getPixel(first.centerX(), first.bottom - 3))
    }

    /** A fading card's shadow is left out where a later card is seen, not where that would be without being shifted. */
    @Test fun aFadingCardsShadowIsCutWhereALaterOneIsSeen() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(255,0,0)")
        cards[1].translationY = 30f
        frame()
        ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        frame()
        val second = at(cards[1])
        cards[0].alpha = 0.5f
        frame()
        val bmp = picture()
        // Between the two, where the second would be without being shifted: the first one's ring, half as strong, on the page.
        val (page, ring) = bmp.getPixel(940, 1100) to bmp.getPixel(second.centerX(), second.top + 3)
        val half = listOf((Color.red(page) + 255) / 2f, Color.green(page) / 2f, Color.blue(page) / 2f)
        for ((want, got) in half.zip(listOf(Color.red(ring), Color.green(ring), Color.blue(ring)))) assertEquals("the ring where the second card would be: $half", want, got.toFloat(), 2f)
    }

    private val many = 60
    private val long = """{"type":"masonry","cards":[{"type":"vertical-stack","cards":[${List(many) { tile }.joinToString()}]}]}"""

    /** Takes all but the first [left] cards off their stack, and returns what puts the next ones back, a batch at a time. */
    private fun batches(left: Int, size: Int): List<() -> Unit> {
        val all = cards
        val items = all.map { c -> generateSequence<View>(c) { it.parent as? View }.first { v -> (v.parent as ViewGroup).let { p -> all.count { ParityViews.all(p).contains(it) } > 1 } } }
        val stack = items[0].parent as ViewGroup
        items.drop(left).forEach(stack::removeView)
        frame()
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        frame()
        return items.drop(left).chunked(size).map { b -> { b.forEach { stack.addView(it) }; frame() } }
    }

    /** While a page is built in batches below the screen, none of its shadows is recorded for that, however many cards it has by then; at the end all are, once. */
    @Test fun aBatchOutOfSightRecordsNothing() {
        for (glassy in listOf(false, true)) {
            if (glassy) glass("0 0 0 6px rgb(255,0,0)", scrolls = true, count = many) else show(long)
            val batches = batches(30, 5)
            val recorded = CardShadows.recorded
            val casts = batches.map { batch ->
                val before = CardShadows.cast
                batch()
                picture()
                CardShadows.cast - before
            }
            if (!glassy) assertEquals("asked for again", recorded, CardShadows.recorded)
            assertEquals("glass $glassy: shadows drawn after each batch, $casts", 1, casts.distinct().size)
            ShadowLooper.idleMainLooper(CardShadows.WAIT_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            val before = CardShadows.cast
            picture()
            assertTrue("glass $glassy: and all at the end", CardShadows.cast - before >= many)
        }
    }

    /** Cards whose shadow is drawn as the view records its background and its foreground again, as Android does whenever it gets a card or its glass changes. */
    private fun castAgain(): Int {
        val ground = ParityViews.all(view).first { it.background is CardShadows.Sheet }
        val before = CardShadows.cast
        val node = android.graphics.RenderNode("test").apply { setPosition(0, 0, ground.width, ground.height) }
        val canvas = node.beginRecording()
        assertTrue(canvas.isHardwareAccelerated)
        // As the view does before it draws them.
        for (sheet in listOfNotNull(ground.background, ground.foreground)) { sheet.setBounds(0, 0, ground.width, ground.height); sheet.draw(canvas) }
        node.endRecording()
        return CardShadows.cast - before
    }

    /** From Android 10 on the shadows are kept: a batch out of sight draws none again, whatever the glass does, and a change draws them. */
    @Test fun theShadowsAreKept() {
        for (glassy in listOf(false, true)) {
            if (glassy) glass("0 0 0 6px rgb(255,0,0)", scrolls = true, count = many) else show(long)
            val batches = batches(30, 5)
            assertTrue("glass $glassy: at first", castAgain() > 0)
            assertEquals("glass $glassy: nothing changed", 0, castAgain())
            assertEquals("glass $glassy: after each batch", List(batches.size) { 0 }, batches.map { it(); castAgain() })
            ShadowLooper.idleMainLooper(CardShadows.WAIT_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue("glass $glassy: all at the end", castAgain() >= many)
            assertEquals("glass $glassy: once", 0, castAgain())
            cards[0].offsetTopAndBottom(-1)
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("glass $glassy: one laid out elsewhere", castAgain() > 0)
            (cards[0].background as HaCardDrawable).cornerRadius = 3f
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("glass $glassy: other corners", castAgain() > 0)
        }
    }

    @Test fun aDeferredShadowCannotReplayTheLastVisibleShadow() {
        show(long, fill = "white", shadow = "none")
        val a = cards[1]
        val b = cards.last()
        val shadow = "ha-card { box-shadow: 0 0 0 16px red; }"
        val plain = picture()
        a.applyStyleCss(shadow)
        frame()
        assertTrue(castAgain() > 0)
        assertEquals("the visible shadow is recorded", 0, castAgain())
        val ground = ParityViews.all(view).first { it.background is CardShadows.Sheet }
        val sheets = listOf(ground.background, ground.foreground).filterIsInstance<CardShadows.Sheet>()
        assertEquals("both sides of the previous card", 2, sheets.size)
        val stale = CardShadows.Sheet::class.java.getDeclaredField("stale").apply { isAccessible = true }
        assertTrue(sheets.none { stale.getBoolean(it) })

        a.applyStyleCss("ha-card { box-shadow: none; }")
        frame()
        assertTrue(ground.background !is CardShadows.Sheet && ground.foreground == null)
        val recorded = CardShadows.recorded
        assertTrue(at(b).top > view.height)
        b.applyStyleCss(shadow)
        view.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("the off-screen shadow waits", recorded, CardShadows.recorded)
        assertTrue(ground.background === sheets[0] && ground.foreground === sheets[1])
        // The hardware canvas replays a valid RenderNode even when drawUnder would cast nothing.
        assertTrue("neither sheet can replay A", sheets.all { stale.getBoolean(it) })
        assertEquals("B still waits", 0, castAgain())
        assertTrue(plain.sameAs(picture()))
        ShadowLooper.idleMainLooper(CardShadows.WAIT_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue("B is recorded after the wait", castAgain() > 0)
    }

    /** Android throws recordings away, say when it's short of memory: the shadows are drawn again then, though nothing about them changed. */
    @Test fun aRecordingThrownAwayIsMadeAgain() {
        show("""{"type":"masonry","cards":[$stacked]}""")
        val all = castAgain()
        assertEquals("kept", 0, castAgain())
        val ground = ParityViews.all(view).first { it.background is CardShadows.Sheet }
        for (sheet in listOfNotNull(ground.background, ground.foreground)) {
            val kept = CardShadows.Sheet::class.java.getDeclaredField("kept").apply { isAccessible = true }.get(sheet)!!
            // One without a recording: Robolectric's discardDisplayList leaves it there.
            val none = android.graphics.RenderNode("none").also { assertTrue(!it.hasDisplayList()) }
            kept.javaClass.getDeclaredField("node").apply { isAccessible = true }.set(kept, none)
        }
        assertEquals("drawn again", all, castAgain())
        assertOnGround(5) // a canvas of a bitmap has no use for a recording
    }

    /** Below it they're drawn along, and none is missing. */
    @Test @Config(sdk = [28]) fun belowAndroid10TheyAreDrawnAlong() = show("""{"type":"masonry","cards":[$stacked]}""").run { assertOnGround(5) }

    /** A card on the screen that fades while the page is built has its shadow drawn again in each frame, though others wait out of sight: only its own. */
    @Test fun aFadeWhileThePageIsBuiltTakesItsShadowAlong() {
        show(long)
        val batches = batches(30, 5)
        cards[0].alpha = 0.95f
        frame()
        val recorded = CardShadows.recorded
        for (batch in batches) for (added in listOf(true, false)) {
            val renewed = CardShadows.renewed
            cards[0].alpha -= 0.05f
            if (added) batch() else view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("with a batch $added", CardShadows.renewed > renewed)
        }
        assertEquals("not the page's", recorded, CardShadows.recorded)
    }

    /** A card that's scaled up has a shadow as much wider, which still gets to the card before it. */
    @Test fun aScaledCardsShadowReachesAsFarAsItsDrawn() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 7px rgb(255,0,0)")
        val (first, second) = cards
        assertEquals("not as it is", Color.WHITE, picture().getPixel(at(first).centerX(), at(first).bottom - 2))
        second.pivotY = 0f
        second.scaleY = 2f
        frame()
        ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        frame()
        assertEquals("but twice as high", Color.RED, picture().getPixel(at(first).centerX(), at(first).bottom - 2))
    }

    /** As the window draws after each frame's look: every view records itself, and what changes after that is told again. */
    private fun drawn() {
        view.viewTreeObserver.dispatchOnDraw()
        val node = android.graphics.RenderNode("window").apply { setPosition(0, 0, view.width, view.height) }
        view.draw(node.beginRecording())
        node.endRecording()
    }

    private fun next() {
        view.viewTreeObserver.dispatchOnPreDraw()
        drawn()
    }

    /** A frame that only scrolls looks at no card, whether the theme has a shadow or not, and one in which a card changes only at that. */
    @Test fun aFrameLooksOnlyAtWhatChanged() {
        for (shadow in listOf("none", "0 0 0 6px rgb(255,0,0)")) {
            show(long, fill = "rgb(255,255,255)", shadow = shadow)
            CardShadows.told = told
            assertTrue("Android tells here, too", told(view))
            repeat(3) { next() }
            val scroll = generateSequence<View>(cards[0]) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first()
            val before = CardShadows.looked
            for (y in 1..40) { scroll.scrollTo(0, y * 20); next() }
            assertEquals("$shadow: a scroll", before, CardShadows.looked)
            // Between two cards coming into sight or leaving it, there's nothing to look for either (#4604).
            val noted = CardShadows.noted
            for (y in 1..20) { scroll.scrollTo(0, 800 + y % 2); next() }
            assertEquals("$shadow: nothing noted", noted, CardShadows.noted)
            cards[20].alpha = 0.5f
            next()
            assertEquals("$shadow: one card", 1, CardShadows.looked - before)
        }
    }

    /** Whatever changes is seen in the next frame: a look at every card after it finds nothing more, and changes no px. */
    @Test fun aChangeIsSeenAtOnce() {
        val stacks = """{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile,{"type":"horizontal-stack","cards":[$tile,$tile]}]},$tile]}"""
        fun row() = generateSequence<View>(cards[2]) { it.parent as? View }.first { g -> g is ViewGroup && ParityViews.all(g).contains(cards[3]) }
        val changes = listOf<Pair<String, () -> Unit>>(
            "opacity" to { cards[1].alpha = 0.4f },
            "place" to { cards[0].translationX = 40f },
            "size" to { cards[4].scaleX = 0.8f },
            "hidden" to { cards[2].visibility = View.INVISIBLE },
            "shown again" to { cards[2].visibility = View.VISIBLE },
            "its fill" to { cards[1].applyStyleCss("ha-card { background: rgb(0, 80, 0); }") },
            "its shadow" to { cards[1].applyStyleCss("ha-card { box-shadow: 0 0 0 3px rgb(0,0,255); }") },
            "none" to { cards[1].applyStyleCss("ha-card { box-shadow: none; }") },
            "its corners" to { (cards[4].background as HaCardDrawable).cornerRadius = 20f },
            "its stack's opacity" to { row().alpha = 0.5f },
            "its stack's place" to { row().translationY = 6f },
            "its stack hidden" to { row().visibility = View.INVISIBLE },
            "its stack shown again" to { row().visibility = View.VISIBLE },
            "its stack in software" to { row().setLayerType(View.LAYER_TYPE_SOFTWARE, null); cards[2].alpha = 0.7f },
            "taken off, with no layout yet" to { cards[2].let { c -> (c.parent as ViewGroup).removeView(c) } },
        )
        show(stacks, fill = "rgb(255,255,255)")
        for ((what, change) in changes) {
            CardShadows.told = told
            repeat(2) { next() }
            change()
            next()
            val seen = picture()
            val (recorded, ordered) = CardShadows.recorded to CardShadows.ordered
            CardShadows.told = { false }
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("$what: nothing left to draw again", recorded to ordered, CardShadows.recorded to CardShadows.ordered)
            assertTrue("$what: the same picture", picture().sameAs(seen))
        }
    }

    /** A card that's added, as auto-entities does for a new match, has its shadow in the first frame it's in. */
    @Test fun anAddedCardHasItsShadowAtOnce() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile,$tile]}]}""", fill = "rgb(255,255,255)")
        CardShadows.told = told
        repeat(2) { next() }
        val all = picture()
        val card = cards[1]
        val stack = card.parent as ViewGroup
        val at = stack.indexOfChild(card)
        fun laid(change: () -> Unit) {
            change()
            view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 1200)
            next()
        }
        laid { stack.removeView(card) }
        assertTrue("without it", !picture().sameAs(all))
        laid { stack.addView(card, at) }
        assertRing(card, picture())
        assertTrue("as before", picture().sameAs(all))
    }

    /** Views that change while nothing is drawn aren't held on to without end. */
    @Test fun changesPileUpOnlySoFar() {
        show(long, fill = "rgb(255,255,255)")
        CardShadows.told = told
        repeat(2) { next() }
        view.visibility = View.INVISIBLE
        val group = cards[0].parent as ViewGroup
        val before = CardShadows.looked
        repeat(CardShadows.MOST + 1) { view.onDescendantInvalidated(group, android.widget.FrameLayout(view.context)) }
        next()
        assertEquals("not while it's hidden", before, CardShadows.looked)
        view.visibility = View.VISIBLE
        next()
        assertEquals("then all of them", many, CardShadows.looked - before)
    }

    /** Something else in front of the dashboard: nothing of it is drawn, and Android tells only a card's first change. The last one counts once it's back. */
    @Test fun aChangeBehindAnotherPageIsSeenOnceItsBack() {
        show(long, fill = "rgb(255,255,255)")
        CardShadows.told = told
        repeat(2) { next() }
        view.visibility = View.INVISIBLE
        view.viewTreeObserver.dispatchOnPreDraw()
        for (radius in listOf(4f, 28f)) {
            (cards[1].background as HaCardDrawable).cornerRadius = radius
            view.viewTreeObserver.dispatchOnPreDraw() // the window goes on drawing
        }
        view.visibility = View.VISIBLE
        next()
        CardShadows.told = { false }
        val recorded = CardShadows.recorded
        view.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("nothing left to draw again", recorded, CardShadows.recorded)
    }

    /**
     * A frame that's looked at and then not drawn, as something keeps it back, or the window isn't seen (an app in front, the screen off):
     * what a card does till it's drawn isn't told, and counts all the same.
     */
    @Test fun aChangeAfterAFrameThatWasntDrawnIsSeen() {
        for (seen in listOf(true, false)) for (first in listOf("one card", "a layout", "its stack", "the page shown again")) {
            CardShadows.told = { false }
            show(long, fill = "rgb(255,255,255)")
            CardShadows.told = told
            repeat(2) { next() }
            val card = cards[1]
            if (!seen) view.dispatchWindowVisibilityChanged(View.GONE)
            // All of it is to be drawn again. Then the look, and no draw.
            card.invalidate()
            when (first) {
                "a layout" -> view.viewTreeObserver.dispatchOnGlobalLayout()
                "its stack" -> { (card.parent as View).alpha = 0.99f }
                "the page shown again" -> view.contentHost.getChildAt(0).let { page ->
                    page.visibility = View.INVISIBLE
                    next()
                    card.invalidate()
                    page.visibility = View.VISIBLE
                }
            }
            view.viewTreeObserver.dispatchOnPreDraw()
            (card.background as HaCardDrawable).cornerRadius = 28f
            if (!seen) { view.viewTreeObserver.dispatchOnPreDraw(); view.dispatchWindowVisibilityChanged(View.VISIBLE) }
            next()
            CardShadows.told = { false }
            val recorded = CardShadows.recorded
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("$first, in a window that's seen $seen: nothing left to draw again", recorded, CardShadows.recorded)
            CardShadows.told = told
            next()
            // Those that faded with their stack are followed till they've been still.
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            repeat(2) { next() }
            val looked = CardShadows.looked
            next()
            assertEquals("$first: and once it's drawn, none is looked at", looked, CardShadows.looked)
        }
    }

    /** The view in [ground]'s overlay that draws the shadows on their way. */
    private fun movingOn(ground: View): View {
        val overlay = ViewGroup::class.java.getMethod("getOverlay").invoke(ground)!!
        return (android.view.ViewOverlay::class.java.getDeclaredField("mOverlayViewGroup").apply { isAccessible = true }.get(overlay) as ViewGroup).getChildAt(0)
    }

    /** Whether [v] is to record itself again. */
    private fun toRecord(v: View) = View::class.java.getDeclaredField("mPrivateFlags").apply { isAccessible = true }.getInt(v) and 0x80000000.toInt() != 0

    /** A button-card blinks inside its container, which would be painted anew on its layer in each frame: it has none meanwhile, with a shadow in the theme or without. */
    @Test fun whatHoldsABlinkingCardHasNoLayerMeanwhile() {
        for (shadow in listOf("none", "0 0 0 6px rgb(255,0,0)")) {
            CardShadows.told = { false }
            show("""{"type":"masonry","cards":[{"type":"custom:button-card","entity":"light.a","name":"Hi"},$tile]}""", fill = "rgb(255,255,255)", shadow = shadow)
            CardShadows.told = told
            repeat(2) { next() }
            val surface = ParityViews.all(view).filterIsInstance<CardSurface>().first { it.cardType != "tile" }
            val holder = generateSequence(surface.parent as? View) { it.parent as? View }.takeWhile { it !== view }.first { it.layerType == View.LAYER_TYPE_HARDWARE }
            surface.alpha = 0.7f
            next()
            assertEquals("$shadow: as it fades", View.LAYER_TYPE_NONE, holder.layerType)
            for (alpha in listOf(0.4f, 0f, 0.5f)) { surface.alpha = alpha; next(); assertEquals("$shadow, $alpha", View.LAYER_TYPE_NONE, holder.layerType) }
            surface.alpha = 1f
            next()
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            repeat(2) { next() }
            assertEquals("$shadow: and once it's still", View.LAYER_TYPE_HARDWARE, holder.layerType)
        }
    }

    /** The same card is taken out while it blinks, or the whole dashboard is, and the stack keeps its size: it has its layer back all the same. */
    @Test fun aStackHasItsLayerBackOnceItsBlinkingCardIsGone() {
        for (shadow in listOf("none", "0 0 0 6px rgb(255,0,0)")) for (gone in listOf("the card", "the dashboard")) {
            val what = "$shadow, $gone"
            CardShadows.told = { false }
            show("""{"type":"masonry","cards":[{"type":"horizontal-stack","cards":[$tile,$tile,$tile]}]}""", fill = "rgb(255,255,255)", shadow = shadow)
            CardShadows.told = told
            repeat(2) { next() }
            val card = cards[1]
            val holder = generateSequence(card.parent as? View) { it.parent as? View }.takeWhile { it !== view }.first { it.layerType == View.LAYER_TYPE_HARDWARE }
            fun fade() {
                for (alpha in listOf(0.7f, 0.4f)) { card.alpha = alpha; next() }
                assertEquals("$what: as it fades", View.LAYER_TYPE_NONE, holder.layerType)
            }
            fade()
            val size = holder.width to holder.height
            if (gone == "the card") {
                val row = card.parent as ViewGroup
                val at = row.indexOfChild(card)
                row.removeView(card)
                repeat(2) { frame(); drawn() }
                assertEquals("$what: as large as before", size, holder.width to holder.height)
                assertEquals("$what: without it", View.LAYER_TYPE_HARDWARE, holder.layerType)
                row.addView(card, at)
            } else {
                controller.get().setContentView(View(controller.get()))
                assertEquals("$what: while it's away", View.LAYER_TYPE_HARDWARE, holder.layerType)
                controller.get().setContentView(view)
            }
            repeat(2) { frame(); drawn() }
            // Back, it goes on fading.
            fade()
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            repeat(2) { next() }
            assertEquals("$what: still again", View.LAYER_TYPE_HARDWARE, holder.layerType)
        }
    }

    /** A card that pulses and wanders off the page: its shadow has another size and place in each frame, is whole in each, and is gone from where it was. */
    @Test fun aPulsesShadowIsWholeWhereverItIs() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile,$tile]}]}""")
        CardShadows.told = told
        val card = cards[1]
        val ground = ParityViews.all(view).first { it.background is CardShadows.Sheet }
        card.scaleX = 1.01f
        repeat(2) { next() }
        val moving = movingOn(ground)
        val base = at(card)
        val page = picture().getPixel(940, 8)
        val recorded = CardShadows.recorded
        var was: RectF? = null
        for (i in 1..10) {
            card.scaleX = 1f + 0.03f * (i % 4)
            card.scaleY = 1f + 0.02f * (i % 4)
            card.translationX = -30f * i
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("$i: the page isn't to record itself again", !toRecord(ground))
            drawn()
            val now = RectF(0f, 0f, card.width.toFloat(), card.height.toFloat()).also(card.matrix::mapRect).apply { offset(base.left.toFloat(), base.top.toFloat()) }
            val seen = RectF(moving.left.toFloat(), moving.top.toFloat(), moving.right.toFloat(), moving.bottom.toFloat()).apply { offset(at(ground).left.toFloat(), at(ground).top.toFloat()) }
            assertTrue("$i: $seen holds the card at $now and its shadow", seen.contains(RectF(now).apply { inset(-6f, -6f) }))
            val bmp = picture()
            for ((what, x) in listOf("left" to now.left - 3, "right" to now.right + 3)) if (x >= 0) assertEquals("$i: $what", Color.RED, bmp.getPixel(x.toInt(), base.centerY()))
            was?.let { assertEquals("$i: where it was", page, bmp.getPixel(it.right.toInt() + 3, base.centerY())) }
            was = now
        }
        assertTrue("past the page's edge at the end: $was", was!!.left < 0)
        assertEquals("the page's shadows weren't recorded for it", recorded, CardShadows.recorded)
    }

    /** A blink has only its own shadow drawn again: the page's aren't recorded for it, nor worked out as the card is gone for a moment. */
    @Test fun aBlinkLeavesThePageAlone() {
        show(long, fill = "transparent")
        CardShadows.told = told
        cards[0].alpha = 0.9f
        repeat(2) { next() }
        val ground = ParityViews.all(view).first { it.background is CardShadows.Sheet }
        // What's painted anew is as large as the shadow, not as the page.
        val moving = movingOn(ground)
        assertEquals("round the card", listOf(cards[0].width + 14, cards[0].height + 14), listOf(moving.width, moving.height))
        val (recorded, ordered) = CardShadows.recorded to CardShadows.ordered
        for (alpha in listOf(0.5f, 0.1f, 0f, 0f, 0.2f, 0.8f, 0f, 1f, 0.4f)) {
            cards[0].alpha = alpha
            val renewed = CardShadows.renewed
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("$alpha: its shadow", alpha == 0f || CardShadows.renewed > renewed)
            assertTrue("$alpha: the page isn't to record itself again", !toRecord(ground))
            drawn()
        }
        assertEquals("nor its shadows", recorded to ordered, CardShadows.recorded to CardShadows.ordered)
        // It stops while the card is gone: no shadow stays behind, at once and once the page has it again.
        val beside = at(cards[0]).let { it.left - 4 to it.centerY() }
        cards[0].alpha = 0f
        next()
        val page = picture().getPixel(940, 8)
        assertEquals("gone with the card", page, picture().getPixel(beside.first, beside.second))
        ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
        repeat(2) { next() }
        assertEquals("and stays gone", page, picture().getPixel(beside.first, beside.second))
        cards[0].alpha = 1f
        next()
        assertEquals("back with it", Color.RED, picture().getPixel(beside.first, beside.second))
    }

    /** A card too far off screen isn't drawn, so Android doesn't tell all it does. It's looked at as it comes back. */
    @Test fun aCardThatChangedFarOffScreenIsSeenAsItComesBack() {
        val culls = ScrollPath.cull
        ScrollPath.cull = true
        try {
            show("""{"type":"masonry","cards":[${List(120) { tile }.joinToString()}]}""", fill = "rgb(255,255,255)")
            CardShadows.told = told
            repeat(3) { frame(); drawn() }
            repeat(2) { next() }
            val last = cards.maxBy { at(it).bottom }
            assertTrue("left out", last.culled)
            // All of it is to be drawn, as after any change in it, which it isn't: its column records itself without it.
            last.invalidate()
            (last.parent as View).invalidate()
            next()
            // Till it's drawn, Android doesn't tell that its surface changed.
            val looked = CardShadows.looked
            (last.background as HaCardDrawable).cornerRadius = 28f
            (last.parent as View).invalidate()
            next()
            assertEquals("not told", 0, CardShadows.looked - looked)
            val scroll = generateSequence<View>(last) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first()
            scroll.scrollTo(0, 100_000)
            next()
            assertTrue("back", !last.culled)
            assertRing(last, picture())
            CardShadows.told = { false }
            val recorded = CardShadows.recorded
            view.viewTreeObserver.dispatchOnPreDraw()
            assertEquals("nothing left to draw again", recorded, CardShadows.recorded)
        } finally {
            ScrollPath.cull = culls
        }
    }

    /** Who scrolls down before the page is complete finds the shadows there in the same frame. */
    @Test fun aScrollWhileThePageIsBuiltFindsThem() {
        show(long)
        val batches = batches(30, 5)
        val scroll = generateSequence<View>(cards[0]) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().first()
        batches.take(3).forEach { it() }
        val last = cards[44]
        scroll.scrollTo(0, 100_000)
        view.viewTreeObserver.dispatchOnPreDraw()
        assertTrue("it's on the screen", at(last).let { it.top > 0 && it.bottom < 1200 })
        assertRing(last, picture())
        // The next batch comes right there.
        batches[3]()
        scroll.scrollTo(0, 100_000)
        view.viewTreeObserver.dispatchOnPreDraw()
        assertRing(cards[49], picture())
    }

    /** A soft shadow that was pale in a fade is as strong as before once it's over: its copies share a paint. */
    @Test fun aSoftShadowIsWholeAgainAfterAFade() {
        for (shadow in listOf("0 8px 32px rgba(0,0,0,0.4)", "0 2px 6px rgba(0,0,0,0.45)", "0 2px 6px red, 0 4px 9px blue")) {
            show("""{"type":"masonry","cards":[$tile]}""", fill = "rgb(255,255,255)", shadow = shadow)
            val before = picture()
            val card = cards.single()
            card.alpha = 0.5f
            view.viewTreeObserver.dispatchOnPreDraw()
            assertTrue("$shadow: paler", !picture().sameAs(before))
            card.alpha = 1f
            view.viewTreeObserver.dispatchOnPreDraw()
            // Its round corners aside: there the smooth edge lies under the shadow till then, not over it.
            assertTrue("$shadow: at once", outside(card, picture()).sameAs(outside(card, before)))
            ShadowLooper.idleMainLooper(CardShadows.STILL_MS + 10, java.util.concurrent.TimeUnit.MILLISECONDS)
            repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
            assertTrue("$shadow: and still", picture().sameAs(before))
        }
    }

    /** Below Android 9, where a wide shadow isn't shown, a card in a theme that has one gets its layer all the same. */
    @Test @Config(sdk = [27]) fun aLayerWhereTheShadowIsNotShown() {
        show("""{"type":"masonry","cards":[$stacked]}""", shadow = "0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)")
        assertEquals(List(5) { 1 }, cards.map(::layers))
    }

    /** A card_mod takes the shadow off and gives it back. */
    @Test fun aCardModChangesIt() {
        show("""{"type":"masonry","cards":[$tile]}""", fill = "rgb(30, 44, 66)")
        val card = cards.single()
        val b = at(card)
        card.applyStyleCss("ha-card { box-shadow: none; }")
        repeat(2) { frame() }
        picture().let { assertEquals("none", it.getPixel(b.centerX(), b.bottom + 60), it.getPixel(b.centerX(), b.bottom + 3)) }
        card.applyStyleCss("ha-card { box-shadow: 0 0 0 6px rgb(255,0,0); }")
        repeat(2) { frame() }
        assertRing(cards.single(), picture())
        assertOnGround(1)
    }

    /** A `min()` box-shadow evaluates and paints its shadow natively. */
    @Test fun minShadowDrawsAtEvaluatedSize() {
        show("""{"type":"masonry","cards":[$tile]}""", fill = "rgb(255,255,255)", shadow = "0 0 min(4px, 1em) rgb(255,0,0)")
        val c = cards.single()
        val b = at(c)
        val bmp = picture()
        val outsidePx = bmp.getPixel(b.centerX(), b.bottom + 1)
        assertTrue("min(4px, 1em) shadow tints outside card: ${Integer.toHexString(outsidePx)}", Color.red(outsidePx) > 0)
        // Spread with min(6px, 1em) at 14px em draws a solid 6px red ring.
        c.applyStyleCss("ha-card { box-shadow: 0 0 0 min(6px, 1em) rgb(255,0,0); }")
        repeat(2) { frame() }
        assertRing(c, picture())
    }
}
