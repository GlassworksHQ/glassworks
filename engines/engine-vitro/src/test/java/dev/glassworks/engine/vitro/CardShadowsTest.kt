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
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.drawsShadow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @After fun close() = controller.close()

    private fun show(shown: String, fill: String = "transparent", shadow: String = "0 0 0 6px rgb(255,0,0)") {
        val theme = ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-background" to fill, "ha-card-box-shadow" to shadow, "ha-card-border-width" to "0px"))))
        view = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            layerPool.cardLayers = LayerPool.CardLayers.ALL
            useTestSession(accessToken = { FakeHaServer.TOKEN })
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

    @Test fun masonry() = show("""{"type":"masonry","cards":[$stacked]}""").run { assertOnGround(5) }

    @Test fun filled() = show("""{"type":"masonry","cards":[$stacked]}""", fill = "rgb(30, 44, 66)").run { assertOnGround(5) }

    @Test fun tinted() = show("""{"type":"masonry","cards":[$stacked]}""", fill = "rgba(30, 44, 66, 0.4)").run { assertOnGround(5) }

    @Test fun sidebar() = show("""{"type":"sidebar","cards":[$tile,{"type":"tile","entity":"light.a","view_layout":{"position":"sidebar"}}]}""").run { assertOnGround(2) }

    @Test fun sections() = show("""{"type":"sections","sections":[{"cards":[$tile,$tile]},{"cards":[$tile]}]}""").run { assertOnGround(3) }

    /** A panel view's cards have no shadow of the theme's, as in Home Assistant, only one of their own. */
    @Test fun panel() {
        val own = """{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { box-shadow: 0 0 0 6px rgb(255,0,0); }"}}"""
        show("""{"type":"panel","cards":[{"type":"vertical-stack","cards":[$tile,$own]}]}""", fill = "rgb(255,255,255)", shadow = "0 0 0 20px rgb(0,0,255)")
        assertTrue("none draws its own", cards.none { it.drawsShadow || it.elevation != 0f })
        assertRing(cards[1], picture(), by = 3)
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
                s.castAt(canvas, android.graphics.RectF(b)) {}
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

    /** A moving card isn't taken for one that lies on the first: its shadow, and so its layer, stays as it was. */
    @Test fun aMovingCardKeepsItsLayer() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""")
        val second = cards[1]
        second.translationX = 7f
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertTrue("none draws its own", cards.none { it.drawsShadow })
        assertEquals(listOf(1, 1), cards.map(::layers))
        second.translationX = 0f
        repeat(2) { view.viewTreeObserver.dispatchOnPreDraw() }
        assertOnGround(2)
    }

    /** Under a card with glass there's nothing of the shadow of the one before it, but beside its round corners there is. */
    @Test fun aShadowStopsAtTheGlassAfterIt() {
        show("""{"type":"masonry","cards":[{"type":"vertical-stack","cards":[$tile,$tile]}]}""", shadow = "0 0 0 24px rgb(255,0,0)")
        val b = at(cards[1])
        fun red(bmp: Bitmap, x: Int, y: Int) = bmp.getPixel(x, y) == Color.RED
        picture().let { assertTrue("it shows through a card without glass", red(it, b.centerX(), b.top + 3)) }
        (cards[1].background as HaCardDrawable).fillElsewhere = true // as CardGlass does
        view.viewTreeObserver.dispatchOnPreDraw()
        picture().let { bmp ->
            for (y in 1..12) assertTrue("$y px into the glass", !red(bmp, b.centerX(), b.top + y))
            assertTrue("beside its corners", red(bmp, b.left, b.top) && red(bmp, b.right - 1, b.top))
        }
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
}
