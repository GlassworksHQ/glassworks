/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.LayerPool
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.exp

/** A see-through card's `box-shadow` (#3533): the part of it outside the border box, by CSS's own arithmetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BoxShadowsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply { putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen"))) }
    private val ctx = testContext(activity, store, theme = testTheme(), cardLayout = "grid")

    private fun tile(style: String): TileCardView {
        val config = LovelaceParser.parseCard(JSONObject().put("type", "tile").put("entity", "light.kitchen").put("card_mod", JSONObject().put("style", style)))
        return TileCardView(ctx, config).apply { applyCardMod(config) }
    }

    private fun lay(v: View, w: Int, h: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    /** [card] in a row as the stacks build it, 60 px in from every edge, over white. */
    private fun drawn(card: View, w: Int = 200, h: Int = 100): Bitmap {
        val row = HorizontalStackRow(activity, 8).apply { addView(card, LinearLayout.LayoutParams(0, h, 1f)); setPadding(60, 60, 60, 60) }
        lay(row, w + 120, h + 120)
        assertEquals(listOf(60, 60, 60 + w, 60 + h), listOf(card.left, card.top, card.right, card.bottom))
        return Bitmap.createBitmap(w + 120, h + 120, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); row.draw(Canvas(it)) }
    }

    /** The share of a shadow's color [d] px past its shape's straight edge, blurred to [sigma]: half at the edge. */
    private fun past(d: Double, sigma: Double): Double {
        var sum = 0.0
        val step = sigma / 200
        var x = d
        while (x < d + 6 * sigma) { sum += exp(-0.5 * (x / sigma) * (x / sigma)) * step; x += step }
        return sum / (sigma * Math.sqrt(2 * Math.PI))
    }

    private fun dark(bmp: Bitmap, x: Int, y: Int) = (255 - Color.red(bmp.getPixel(x, y))) / 255.0

    @Test fun aSeeThroughCardsShadowIsDrawnAroundItAndNeverUnderIt() {
        val bare = drawn(tile("ha-card { background: transparent; }"))
        val card = tile("ha-card { background: transparent; box-shadow: 0 2px 8px rgba(0,0,0,0.5); }")
        val bmp = drawn(card)
        // Halfway along each side, 4 px of deviation, the shape 2 px down.
        for (d in listOf(0, 2, 5, 9)) {
            assertEquals("$d px under it", 0.5 * past(d + 0.5 - 2, 4.0), dark(bmp, 160, 160 + d), 0.02)
            assertEquals("$d px over it", 0.5 * past(d + 0.5 + 2, 4.0), dark(bmp, 160, 59 - d), 0.02)
            assertEquals("$d px left of it", 0.5 * past(d + 0.5, 4.0), dark(bmp, 59 - d, 110), 0.02)
            assertEquals("$d px right of it", 0.5 * past(d + 0.5, 4.0), dark(bmp, 260 + d, 110), 0.02)
        }
        for (y in 62 until 158) for (x in 75 until 245) assertEquals("inside at $x, $y", bare.getPixel(x, y), bmp.getPixel(x, y))
        assertEquals("no elevation shadow too", 0f, card.elevation, 0f)
        assertTrue("no layer, which would cut it", LayerPool.spillsPastCard(card))
    }

    @Test fun withNoBorderEitherItKeepsTheCardsCorners() {
        val bmp = drawn(tile("ha-card { background: none; border: none; border-radius: 20px; box-shadow: 0 0 0 3px rgba(255,0,0,1); }"))
        fun red(x: Int, y: Int) = Color.green(bmp.getPixel(x, y)) < 40 && Color.red(bmp.getPixel(x, y)) > 240
        assertTrue("a 3 px ring, its spread", (1..3).all { red(160, 159 + it) } && !red(160, 163) && !red(160, 159))
        assertTrue("round its corner", !red(61, 61) && !red(58, 58) && red(64, 64))
    }

    @Test fun aFilledCardCastsTheSameElevationAsBefore() {
        for (fill in listOf("#202020", "rgba(20,20,20,0.3)", "linear-gradient(red, blue)")) {
            val card = tile("ha-card { background: $fill; box-shadow: 0 2px 8px rgba(0,0,0,0.5); }")
            assertEquals(fill, 6f, card.elevation, 0f)
            val without = drawn(tile("ha-card { background: $fill; }"))
            assertTrue("$fill draws nothing itself", drawn(card).sameAs(without))
            assertTrue(!LayerPool.spillsPastCard(card))
        }
    }

    @Test fun theShadowComesAndGoesWithTheFill() {
        val card = tile("ha-card { background: transparent; box-shadow: 0 2px 8px black; }")
        for ((css, elevation, shows) in listOf(
            Triple("ha-card { background: #202020; box-shadow: 0 2px 8px black; }", 6f, false),
            Triple("ha-card { background: transparent; box-shadow: 0 2px 8px black; }", 0f, true),
            Triple("ha-card { background: transparent; box-shadow: none; }", 0f, false),
            Triple("ha-card { background: transparent; box-shadow: 0 2px 8px black; }", 0f, true),
        )) {
            card.applyStyleCss(css)
            (card.parent as? ViewGroup)?.removeView(card)
            assertEquals(css, elevation, card.elevation, 0f)
            assertEquals(css, shows, dark(drawn(card), 160, 162) > 0.2)
        }
        (card.parent as ViewGroup).removeView(card)
        card.makeBorderless()
        assertTrue("a stack that takes shadows off", dark(drawn(card), 160, 162) == 0.0)
    }

    @Test fun aPictureKeepsItsRoundCornersInsideTheShadow() {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"picture","image":"/local/none.png","card_mod":{"style":"ha-card { background: transparent; border-radius: 30px; box-shadow: 0 2px 8px rgba(0,0,0,0.5); }"}}"""))
        val card: CardSurface = PictureCardView(ctx, config).apply { applyCardMod(config) }
        card.removeAllViews()
        card.addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val bmp = drawn(card, h = 113)
        assertTrue("the shadow shows", dark(bmp, 160, 175) > 0.2)
        assertEquals("the picture is there", Color.GREEN, bmp.getPixel(160, 110))
        for ((x, y) in listOf(62 to 62, 257 to 62, 62 to 170, 257 to 170)) assertTrue("not past its corner at $x, $y", bmp.getPixel(x, y).let { abs(Color.green(it) - Color.red(it)) < 8 })
    }

    @Test fun aShadowIsReadAsCssWritesIt() {
        val text = 0xFF102030.toInt()
        val half = 0x80000000.toInt()
        val cases = mapOf(
            "0 2px 8px rgba(0,0,0,0.5)" to listOf(BoxShadow(0f, 2f, 8f, 0f, half)),
            "rgba(0, 0, 0, 0.5) 1px -2px" to listOf(BoxShadow(1f, -2f, 0f, 0f, half)),
            "0px 0px 4px 1px red, inset 0 0 4px red, 0 1px 2px #000" to listOf(BoxShadow(0f, 0f, 4f, 1f, Color.RED), BoxShadow(0f, 1f, 2f, 0f, Color.BLACK)),
            "0 0 5px" to listOf(BoxShadow(0f, 0f, 5f, 0f, text)),
            "0 0 5px currentColor" to listOf(BoxShadow(0f, 0f, 5f, 0f, text)),
            "0 0 5px transparent" to emptyList(), "none" to emptyList(), "" to emptyList(),
            // Not read: the card keeps its elevation.
            "0 0.1em 5px red" to null, "0 0 -5px red" to null, "0 0 5px nocolor" to null, "red" to null,
        )
        for ((css, want) in cases) assertEquals(css, want, BoxShadows.parse(css, text))
    }

    /** An elevation has no ring and no color, so a filled card draws such a shadow itself (#4293). */
    @Test fun aFilledCardDrawsARingAndAGlowOfItsOwn() {
        val card = tile("ha-card { background: #202020; border: none; border-radius: 0; box-shadow: 0 0 0 3px rgb(255,0,0); }")
        val bmp = drawn(card)
        fun red(x: Int, y: Int) = Color.green(bmp.getPixel(x, y)) < 40 && Color.red(bmp.getPixel(x, y)) > 240
        assertTrue("a 3 px ring", (0..2).all { red(160, 160 + it) } && !red(160, 163) && !red(160, 158))
        assertEquals(0f, card.elevation, 0f)
        assertEquals("a glow", 0f, tile("ha-card { background: #202020; box-shadow: 0 0 10px #03a9f4; }").elevation, 0f)
        assertTrue("a plain dark one stays an elevation", tile("ha-card { background: #202020; box-shadow: 0 2px 8px #000; }").elevation > 0f)
    }

    /** A blurred shadow is worked out once and copied after that, by every card that has it, and looks as it does worked out in place. */
    @Test fun aBlurIsWorkedOutOnceForAllTheCardsThatHaveIt() {
        val layers = BoxShadows.parse("0 3px 10px 2px rgba(3,169,244,0.8), 0 0 4px red", Color.BLACK)!!
        val radii = floatArrayOf(12f, 12f, 20f, 20f, 0f, 0f, 5f, 5f)
        fun draw(w: Int, h: Int, how: (Canvas, RectF) -> Unit) = Bitmap.createBitmap(w + 100, h + 100, Bitmap.Config.ARGB_8888)
            .also { how(Canvas(it), RectF(50f, 50f, 50f + w, 50f + h)) }
        // A big card, one narrower than its corners need, and a tiny one.
        for ((w, h) in listOf(400 to 300, 60 to 300, 25 to 25)) {
            val radii = if (w < 32) FloatArray(8) { 8f } else radii
            // Skia blurs a shape this small up to 10 levels apart in two px of a corner, by where on a canvas it's painted.
            val apart = if (w < 32) 12 else 6
            val inPlace = draw(w, h) { c, box -> BoxShadows(layers, 1f, 20f).paint(c, box, radii) }
            val copied = draw(w, h) { c, box -> BoxShadows(layers, 1f, 20f).draw(c, box, radii) }
            for (y in 0 until h + 100) for (x in 0 until w + 100) {
                val (a, b) = inPlace.getPixel(x, y) to copied.getPixel(x, y)
                assertTrue("$w x $h at $x, $y: ${Integer.toHexString(a)}, ${Integer.toHexString(b)}", abs(Color.alpha(a) - Color.alpha(b)) <= apart && listOf(16, 8, 0).all { sh -> abs((a shr sh and 255) * Color.alpha(a) - (b shr sh and 255) * Color.alpha(b)) <= apart * 255 })
            }
        }
    }

    /** The cards share a small glow's bitmap. A wide blur would be megabytes, so it's drawn in place, and no card has one. */
    @Test fun tenCardsShareOneBitmapAndAWideBlurHasNone() {
        fun page(shadow: String): Int {
            val before = BoxShadows.made
            val cards = List(10) { tile("ha-card { background: transparent; box-shadow: $shadow; }") }
            for ((i, card) in cards.withIndex()) repeat(3) {
                (card.parent as? ViewGroup)?.removeView(card)
                val bmp = drawn(card, w = 200 + 10 * i)
                assertTrue("$shadow shows", dark(bmp, 160, 164) > 0.02)
            }
            return BoxShadows.made - before
        }
        assertEquals("a glow", 1, page("0 0 12px 2px #000001"))
        assertEquals("0 20px 60px", 0, page("0 20px 60px rgba(0,0,0,0.6)"))
    }

    /** Below Android 9 a hardware canvas has no live blur: a wide one on a filled card stays an elevation there, a small one doesn't. */
    @Test @Config(sdk = [26]) fun onAnOlderPanelAWideBlurStaysAnElevation() {
        assertTrue(tile("ha-card { background: #202020; box-shadow: 0 0 60px #03a9f4; }").elevation > 0f)
        assertEquals(0f, tile("ha-card { background: #202020; box-shadow: 0 0 12px #03a9f4; }").elevation, 0f)
    }
}
