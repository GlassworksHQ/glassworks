/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.engine.vitro.ui.borderSurface
import dev.glassworks.engine.vitro.ui.drawsShadow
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
import java.util.concurrent.TimeUnit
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
            assertTrue("$fill: no layer, which would cut it", LayerPool.spillsPastCard(card))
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

    private fun paintedRadius(declaration: String): Bitmap {
        val card = CardSurface(ctx)
        card.applyStyleCss("ha-card { background: red; border: none; box-shadow: none; $declaration }")
        return drawn(card)
    }

    @Test fun aCardRadiusVariableKeepsItsPhysicalCornersOnARightToLeftPage() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val b = paintedRadius("--ha-card-border-radius: 25% 0 / 40% 0")
            assertEquals(listOf(Color.WHITE, Color.RED, Color.RED, Color.WHITE),
                listOf(63 to 63, 256 to 63, 63 to 156, 256 to 156).map { (x, y) -> b.getPixel(x, y) })
        } finally {
            HaLocale.set(FrontendLocale(), notify = false)
        }
    }

    @Test fun aCalculatedRadiusUsesTheResultOnEveryCorner() {
        val ten = paintedRadius("border-radius: 10px")
        for (value in listOf("calc(20px / 2)", "calc(6px + 4px)")) {
            assertTrue(value, ten.sameAs(paintedRadius("border-radius: $value")))
        }
    }

    @Test fun anInvalidSlashLeavesThePreviousRadiusOrTheTheme() {
        val theme = paintedRadius("")
        val large = paintedRadius("border-radius: 28px")
        for (value in listOf("4px /", "4px / / 4px", "4px / 5px / 6px")) {
            assertTrue(value, large.sameAs(paintedRadius("border-radius: 28px; border-radius: $value !important")))
            assertTrue(value, theme.sameAs(paintedRadius("border-radius: $value")))
        }
    }

    @Test fun aCardModClipsTheGradientAndItsChildAgainWhenTheCornersChange() {
        val card = CardSurface(ctx)
        fun style(radius: String) = card.applyStyleCss("ha-card { background: linear-gradient(red, red); border: none; border-radius: $radius; }")
        style("25% 0 / 40% 0")
        lay(card, 200, 100)
        fun corners(): List<Int> {
            val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bmp))
            return listOf(3 to 3, 196 to 3, 3 to 96, 196 to 96).map { (x, y) -> bmp.getPixel(x, y) }
        }
        assertEquals(listOf(0, Color.RED, Color.RED, 0), corners())
        card.addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lay(card, 200, 100)
        assertEquals(listOf(0, Color.GREEN, Color.GREEN, 0), corners())
        style("0 40px")
        assertEquals(listOf(Color.GREEN, 0, 0, Color.GREEN), corners())
        card.makeSeamless(keepBackground = true, keepRadius = false)
        assertEquals(List(4) { Color.GREEN }, corners())
    }

    /** The path clips paid for by one recording, including any the card applies to its children. */
    private fun clips(card: CardSurface): Int {
        val canvas = object : Canvas(Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)) {
            var paths = 0
            override fun clipPath(path: Path): Boolean { paths++; return super.clipPath(path) }
        }
        card.draw(canvas)
        return canvas.paths
    }

    @Test fun unevenCornersOnlyClipContentThatReachesTheirArcs() {
        val card = CardSurface(ctx)
        card.applyStyleCss("ha-card { border: none; border-radius: 20px 4px; box-shadow: none; }")
        applyHaRipple(card, 12f, true)
        val child = View(activity).apply { setBackgroundColor(Color.GREEN) }
        val params = FrameLayout.LayoutParams(12, 12)
        card.addView(child, params)
        fun at(x: Int, y: Int): Int {
            params.leftMargin = x
            params.topMargin = y
            child.layoutParams = params
            lay(card, 200, 100)
            return clips(card)
        }
        assertEquals("inset content and the card's own ripple", 0, at(16, 16))
        assertEquals("clear of the small corner", 0, at(185, 3))
        assertEquals("inside the large corner", 1, at(3, 3))
        assertEquals("inset again", 0, at(16, 16))
        card.applyStyleCss("ha-card { border: none; border-radius: 90% 0 / 80% 0; box-shadow: none; }")
        assertEquals("an arc past the middle of the card", 1, at(55, 3))
    }

    @Test fun aPercentageThatMakesACircleUsesTheRoundOutlineUntilTheCardResizes() {
        val card = CardSurface(ctx)
        card.addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        fun check(radius: String, width: Int, paths: Int, outline: Float) {
            card.applyStyleCss("ha-card { border: none; border-radius: $radius; box-shadow: none; }")
            lay(card, width, 100)
            assertEquals("$radius at $width", paths, clips(card))
            assertEquals("$radius at $width", paths == 0, card.clipToOutline)
            if (paths == 0) assertEquals(outline, OutlineClip.clipRadius(card), 0f)
        }
        check("10px 10px / 10px", 200, 0, 10f)
        check("50%", 100, 0, 50f)
        check("50%", 200, 1, 0f)
        check("50%", 100, 0, 50f)
    }

    @Test @Config(sdk = [27]) fun onAnOlderPanelAWideBlurOnUnevenCornersKeepsElevation() {
        fun shadow(fill: String, radius: String) = tile("ha-card { background: $fill; border-radius: $radius; box-shadow: 0 0 60px #03a9f4; }")
        val ordinary = shadow("#202020", "20px")
        val uneven = shadow("#202020", "20px 4px")
        assertTrue(ordinary.elevation > 0f)
        assertTrue(!uneven.drawsShadow)
        assertEquals(ordinary.elevation, uneven.elevation, 0f)
        assertEquals(0f, shadow("transparent", "20px 4px").elevation, 0f)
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
            "0 0.5em calc(2px * 3 + 1rem) color-mix(in srgb, rgb(255, 0, 0) 100%, #000)" to listOf(BoxShadow(0f, 7f, 20f, 0f, Color.RED)),
            "0 0 5px transparent" to emptyList(), "none" to emptyList(), "" to emptyList(),
            // Not read: the card keeps its elevation.
            "0 1vh 5px red" to null, "0 0 calc(1vw + 2px) red" to null, "0 0 10% red" to null, "0 0 -5px red" to null, "0 0 5px nocolor" to null, "red" to null,
        )
        for ((css, want) in cases) assertEquals(css, want, BoxShadows.parse(css, text))
    }

    /** Lengths no screen has room for are held to what one can show: nothing overflows, and a page-wide ring still covers the page. */
    @Test fun hugeLengthsAreHeld() {
        val huge = "100000000000000000000px"
        for (css in listOf("0 0 $huge black", "0 0 0 $huge black", "$huge -$huge 4px black", "0 0 10px -$huge black")) {
            val layers = BoxShadows.parse(css, Color.BLACK)!!
            val held = BoxShadows(layers, 2f, 12f)
            assertTrue("$css: ${held.reach}", held.reach in 0..100_000)
            held.draw(Canvas(page), RectF(150f, 150f, 650f, 450f), FloatArray(8) { 12f })
        }
        page.eraseColor(Color.WHITE)
        BoxShadows(BoxShadows.parse("0 0 0 9999px red", Color.BLACK)!!, 1f, 12f).draw(Canvas(page), RectF(150f, 150f, 650f, 450f), FloatArray(8) { 12f })
        assertEquals("the page's corner", Color.RED, page.getPixel(799, 699))
    }

    /** A copy cut at any fraction of a px takes nothing from past its picture. */
    @Test fun aCutCopyStaysInsideItsPicture() {
        val canvas = object : Canvas(page) {
            override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
                assertTrue("$src in ${bitmap.width} x ${bitmap.height}", src!!.left >= 0 && src.top >= 0 && src.right <= bitmap.width && src.bottom <= bitmap.height && !src.isEmpty)
                super.drawBitmap(bitmap, src, dst, paint)
            }
        }
        for (css in listOf("0 14px 38px rgba(0,0,0,0.34)", "0 2px 6px rgba(0,0,0,0.45)")) for (f in 0..9) {
            val cut = RectF(100f + f / 10f, 90f - f / 7f, 700f + f / 3f, 500f + f / 9f)
            BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, 1f, 18f).draw(canvas, RectF(150f, 150f, 650f, 450f), FloatArray(8) { 18f }, only = cut)
        }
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
            val apart = 2
            val inPlace = draw(w, h) { c, box -> BoxShadows(layers, 1f, 20f).paint(c, box, radii, exact = true) }
            val copied = draw(w, h) { c, box -> BoxShadows(layers, 1f, 20f).draw(c, box, radii) }
            for (y in 0 until h + 100) for (x in 0 until w + 100) {
                val (a, b) = inPlace.getPixel(x, y) to copied.getPixel(x, y)
                assertTrue("$w x $h at $x, $y: ${Integer.toHexString(a)}, ${Integer.toHexString(b)}", abs(Color.alpha(a) - Color.alpha(b)) <= apart && listOf(16, 8, 0).all { sh -> abs((a shr sh and 255) * Color.alpha(a) - (b shr sh and 255) * Color.alpha(b)) <= apart * 255 })
            }
        }
    }

    /** Cards with one shadow share its bitmap, whatever their width, a wide blur's too (#4391). */
    @Test fun tenCardsShareOneBitmap() {
        for (shadow in listOf("0 0 12px 2px #000001", "0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)", "0 20px 60px rgba(0,0,0,0.6)")) {
            val before = BoxShadows.made
            val cards = List(10) { tile("ha-card { background: transparent; box-shadow: $shadow; }") }
            for ((i, card) in cards.withIndex()) repeat(3) {
                (card.parent as? ViewGroup)?.removeView(card)
                assertTrue("$shadow shows", dark(drawn(card, w = 400 + 10 * i), 260, 164) > 0.02)
            }
            assertEquals(shadow, 1, BoxShadows.made - before)
        }
    }

    /** A blur too wide to keep whole is kept smaller and looks the same, a thin line beside it as sharp, and it's cut at a see-through card's edge. */
    @Test fun aWideBlurIsKeptSmall() {
        val radii = FloatArray(8) { 30f }
        for (css in listOf("0 20px 46px rgba(0,0,0,0.5)", "0 1px 2px rgba(0,0,0,0.6), 0 12px 40px rgba(3,169,244,0.8)", "-10px -10px 60px red, 10px 10px 60px blue")) {
            BoxShadows.tiles.clear()
            val layers = BoxShadows.parse(css, Color.BLACK)!!
            val held = BoxShadows(layers, 2f, 36f)
            fun draw(how: (Canvas, RectF) -> Unit) = Bitmap.createBitmap(900, 800, Bitmap.Config.ARGB_8888)
                .also { it.eraseColor(Color.WHITE); how(Canvas(it), RectF(250f, 250f, 651f, 551f)) }
            val inPlace = draw { c, box -> BoxShadows(layers, 2f).paint(c, box, radii, exact = true) }
            val kept = draw { c, box -> held.draw(c, box, radii) }
            var most = 0
            // The canvas cuts a small one at the card's edge.
            for (y in 0 until 800) for (x in 0 until 900) if (!atRoundEdge(x, y, RectF(250f, 250f, 651f, 551f), 30f)) {
                val (a, b) = inPlace.getPixel(x, y) to kept.getPixel(x, y)
                most = maxOf(most, listOf(16, 8, 0).maxOf { sh -> abs((a shr sh and 255) - (b shr sh and 255)) })
            }
            assertTrue("$css: off by $most of 255", most <= 3)
            // The card holds its tiles: it's asked last, so they're still there.
            assertTrue("$css: every tile under 512 KB", BoxShadows.tiles.values.mapNotNull { it.get() }.let { it.isNotEmpty() && it.all { t -> t.bitmap!!.byteCount <= 512 * 1024 } } && held.shows)
        }
    }

    private fun kb() = BoxShadows.tiles.values.sumOf { it.get()?.bitmap?.byteCount ?: 0 } / 1024

    /** What a dashboard full of one theme's shadow holds: soft ones as wide as themes have them, over ten heights of card. */
    @Test fun theStoredShadowsStaySmall() {
        for (css in listOf("0 8px 32px rgba(0,0,0,0.37)", "0 20px 60px rgba(0,0,0,0.5)", "0 0 20px 3px #03a9f4, 0 0 4px #03a9f4", "0 1px 2px red, 0 0 46px #03a9f4", "6px 6px 0 #000")) {
            BoxShadows.tiles.clear()
            val layers = BoxShadows.parse(css, Color.BLACK)!!
            val page = Canvas(Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888))
            val cards = (84..840 step 84).flatMap { h -> List(3) { BoxShadows(layers, 1.5f, 18f).apply { draw(page, RectF(0f, 0f, 700f, h.toFloat()), FloatArray(8) { 18f }) } } }
            assertTrue("$css: ${kb()} KB for ${cards.size} cards", kb() <= 2048)
        }
    }

    /** A wide one's blur is the browser's, which is the graphics chip's too: a software one alone comes out up to 9 % narrower. */
    @Test fun aStoredBlurIsAsWideAsTheBrowsers() {
        val worst = ArrayList<String>()
        for (radius in listOf(0f, 18f)) for (sigma in listOf(18.0, 22.0, 27.0)) {
            val bmp = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
            BoxShadows(listOf(BoxShadow(0f, 0f, (2 * sigma).toFloat(), 0f, Color.BLACK)), 1f, 20f).draw(Canvas(bmp), RectF(100f, 100f, 400f, 400f), FloatArray(8) { radius })
            for (d in 0..(2.5 * sigma).toInt()) {
                val (want, got) = past(d + 0.5, sigma) to dark(bmp, 250, 400 + d)
                if (abs(want - got) > 0.018) worst += "radius $radius, sigma $sigma, $d px: %.3f, not %.3f".format(got, want)
            }
        }
        assertEquals("", worst.joinToString("\n"))
    }

    /** A card that grows (a pop-up opens) draws a wide shadow in place until its size is final, and only then keeps a bitmap. */
    @Test fun aGrowingCardKeepsOneBitmap() {
        val card = tile("ha-card { background: transparent; box-shadow: 0 4px 38px rgb(0,1,0); }")
        val host = FrameLayout(activity).apply { clipChildren = false; addView(card, FrameLayout.LayoutParams(200, 60)) }
        activity.setContentView(host)
        fun draw(h: Int): Bitmap {
            card.layout(40, 40, 240, 40 + h)
            return Bitmap.createBitmap(280, 300, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); host.draw(Canvas(it)) }
        }
        draw(60)
        val before = BoxShadows.made
        // Up to some 150 px each height has a tile of its own; a taller card stretches one.
        for (h in 62..84 step 2) assertTrue("at $h", dark(draw(h), 140, 40 + h + 4) > 0.2)
        assertEquals("while it grows", before, BoxShadows.made)
        val growing = draw(86)
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        val settled = draw(86)
        assertEquals("its final size", before + 1, BoxShadows.made)
        assertEquals("looks the same", dark(growing, 140, 130), dark(settled, 140, 130), 0.02)
    }

    /** Two frames of one height in the middle of it don't make a bitmap: the size has to stay a while. */
    @Test fun aCardThatGrowsInStepsMakesNoBitmapOnTheWay() {
        BoxShadows.tiles.clear()
        val held = BoxShadows(glass, 1f, 18f)
        val before = BoxShadows.made
        var asked = 0
        fun draw(h: Int) = held.draw(Canvas(page), RectF(150f, 150f, 650f, 150f + h), FloatArray(8) { 18f }) { asked++ }
        draw(60)
        assertEquals("one that stands has its bitmap at once", 1, BoxShadows.made - before)
        for (h in listOf(62, 62, 64, 64, 64)) {
            ShadowLooper.idleMainLooper(30, TimeUnit.MILLISECONDS)
            draw(h)
        }
        assertEquals("while it grows", 1, BoxShadows.made - before)
        assertEquals("once for each new size", 2, asked)
        ShadowLooper.idleMainLooper(BoxShadows.SETTLED_MS, TimeUnit.MILLISECONDS)
        draw(64)
        assertEquals("its final size", 2, BoxShadows.made - before)
    }

    /** One card asks for a radius of 100 px, one for 50, and both are drawn with 50: a bitmap of alpha alone isn't the other's, in color. */
    @Test fun cardsOfOneSizeKeepTheirColor() {
        val red = BoxShadows.parse("0 0 20px red", Color.BLACK)!!
        for (order in listOf(listOf(100f, 50f), listOf(50f, 100f))) {
            BoxShadows.tiles.clear()
            // Held, so that the second finds the first one's bitmap.
            val held = order.map { BoxShadows(red, 1f, it) }
            for ((i, shadows) in held.withIndex()) {
                val bmp = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
                shadows.draw(Canvas(bmp), RectF(50f, 50f, 250f, 150f), FloatArray(8) { 50f })
                val under = bmp.getPixel(150, 152)
                assertTrue("$order, card $i: ${Integer.toHexString(under)}", Color.red(under) > 250 && Color.green(under) < 5 && Color.alpha(under) in 80..127)
            }
            assertEquals("each its own", 2, BoxShadows.tiles.size)
        }
    }

    /** With no memory for a bitmap a shadow is drawn in place, and the next try waits. */
    @Test fun withoutMemoryItIsDrawnInPlace() {
        val make = BoxShadows.bitmapOf
        for (css in listOf("0 14px 38px rgba(0,0,0,0.34)", "0 2px 6px rgba(0,0,0,0.45)")) {
            BoxShadows.tiles.clear()
            var tried = 0
            val held = BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, 1f, 18f)
            page.eraseColor(Color.WHITE)
            held.paint(Canvas(page), RectF(150f, 150f, 650f, 450f), FloatArray(8) { 18f })
            val inPlace = IntArray(800 * 700).also { page.getPixels(it, 0, 800, 0, 0, 800, 700) }
            try {
                BoxShadows.bitmapOf = { _, _, _ -> tried++; throw OutOfMemoryError("test") }
                repeat(10) { assertTrue("$css, frame $it", inPlace.contentEquals(held.at(300))) }
                assertEquals(css, 1, tried)
            } finally { BoxShadows.bitmapOf = make }
            ShadowLooper.idleMainLooper(BoxShadows.NO_MEMORY_MS, TimeUnit.MILLISECONDS)
            val before = BoxShadows.made
            held.at(300)
            assertEquals("$css: there's memory again", 1, BoxShadows.made - before)
        }
        BoxShadows.noneBefore = 0 // the next test's clock starts over
    }

    /** One whose bitmap fits in 256 KB with its own colors has the bitmap it had before wide ones were kept too: four bytes a px. */
    @Test fun aSmallShadowKeepsItsBitmap() {
        for ((css, bytes) in listOf("0 2px 6px rgba(0,0,0,0.45)" to 4, "0 14px 38px rgba(0,0,0,0.34)" to 1)) {
            BoxShadows.tiles.clear()
            val held = BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, 1f, 18f)
            held.at(60)
            val bitmap = BoxShadows.tiles.values.single().get()!!.bitmap!!
            assertEquals(css, bytes, bitmap.byteCount / (bitmap.width * bitmap.height))
            assertTrue("$css: nothing changes it any more", !bitmap.isMutable)
        }
    }

    /** Copied without filtering, which a new Paint has on from Android 10: a small one without a Paint at all, as ever. */
    @Test fun aShadowIsCopiedUnfiltered() {
        for ((css, filtered) in listOf("0 2px 6px rgba(0,0,0,0.45)" to null, "0 14px 38px rgba(0,0,0,0.34)" to false)) {
            val with = ArrayList<Boolean?>()
            val canvas = object : Canvas(page) {
                override fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) { with += paint?.isFilterBitmap }
            }
            BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, 1f, 18f).draw(canvas, RectF(150f, 150f, 650f, 450f), FloatArray(8) { 18f })
            assertEquals(css, List(8) { filtered }, with)
        }
    }

    private val glass = BoxShadows.parse("0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)", Color.BLACK)!!
    private val page = Bitmap.createBitmap(800, 700, Bitmap.Config.ARGB_8888)
    private fun BoxShadows.at(h: Int): IntArray {
        page.eraseColor(Color.WHITE)
        draw(Canvas(page), RectF(150f, 150f, 650f, 150f + h), FloatArray(8) { 18f })
        return IntArray(800 * 700).also { page.getPixels(it, 0, 800, 0, 0, 800, 700) }
    }

    /** With [bytes] for all shadows, cards of 20 heights: none has the bitmap of another. */
    private fun capped(bytes: Long, run: (Map<Int, BoxShadows>) -> Unit) {
        BoxShadows.tiles.clear()
        BoxShadows.mostTogether = bytes
        try { run((20..96 step 4).associateWith { BoxShadows(glass, 1f, 18f) }) } finally { BoxShadows.mostTogether = BoxShadows.MOST_TOGETHER }
    }

    /** A screen with more shadows than fit draws the rest in place, and scrolling over it makes nothing twice. */
    @Test fun moreThanFitAreDrawnInPlace() = capped(500 * 1024L) { cards ->
        val before = BoxShadows.made
        val first = cards.map { (h, held) -> held.at(h) }
        val made = BoxShadows.made - before
        assertTrue("$made of ${cards.size}, ${kb()} KB", made in 2 until cards.size && kb() <= 500)
        repeat(10) {
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            for ((i, card) in cards.entries.withIndex()) assertTrue("${card.key} px, round $it", first[i].contentEquals(card.value.at(card.key)))
        }
        assertEquals("no other made", made, BoxShadows.made - before)
        for ((i, card) in cards.entries.withIndex()) {
            // A software canvas's own blur, or the browser's in a bitmap ([GaussShadow]).
            val looks = listOf(false, true).map { exact ->
                page.eraseColor(Color.WHITE)
                BoxShadows(glass, 1f, 18f).paint(Canvas(page), RectF(150f, 150f, 650f, 150f + card.key), FloatArray(8) { 18f }, exact)
                IntArray(800 * 700).also { page.getPixels(it, 0, 800, 0, 0, 800, 700) }
            }
            assertTrue("${card.key} px looks the same", looks.any { look -> look.indices.all { abs(Color.red(look[it]) - Color.red(first[i][it])) <= 2 } })
        }
    }

    /** Those of a view that's been left make room for the next one's, the ones drawn longest ago first. */
    @Test fun theOldestMakeRoom() = capped(200 * 1024L) { cards ->
        val (left, next) = cards.entries.toList().let { it.take(3) to it.drop(3).take(2) }
        for ((h, held) in left) { held.at(h); ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS) }
        ShadowLooper.idleMainLooper(BoxShadows.RESTED_MS, TimeUnit.MILLISECONDS)
        left.last().let { (h, held) -> held.at(h) }
        val before = BoxShadows.made
        for ((h, held) in next) held.at(h)
        assertTrue("${kb()} KB", kb() <= 200)
        assertEquals("each has a bitmap", 2, BoxShadows.made - before)
        left.last().let { (h, held) -> held.at(h) }
        assertEquals("the one just drawn stayed", 2, BoxShadows.made - before)
    }

    /** A wide shadow that a panel below Android 9 can't show costs the card nothing: neither its layer nor a clip of its content. */
    @Test @Config(sdk = [27]) fun onAnOlderPanelAShadowNobodySeesCostsNothing() {
        val wide = "0 14px 38px rgba(0,0,0,0.34), 0 2px 10px rgba(0,0,0,0.24)"
        val card = tile("ha-card { background: transparent; box-shadow: $wide; }")
        assertTrue("not drawn", !card.drawsShadow)
        assertEquals("nor an elevation, which shows nothing here", 0f, card.elevation, 0f)
        assertTrue("so a layer cuts nothing", !LayerPool.spillsPastCard(card))
        assertTrue("it looks like one without a shadow", drawn(card).sameAs(drawn(tile("ha-card { background: transparent; box-shadow: none; }"))))
        assertTrue("a small one shows there", tile("ha-card { background: transparent; box-shadow: 0 2px 6px rgba(0,0,0,0.45); }").drawsShadow)
    }

    /** Below Android 9 a hardware canvas has no live blur: a wide one on a filled card stays an elevation there, a small one doesn't. */
    @Test @Config(sdk = [26]) fun onAnOlderPanelAWideBlurStaysAnElevation() {
        assertTrue(tile("ha-card { background: #202020; box-shadow: 0 0 60px #03a9f4; }").elevation > 0f)
        assertEquals(0f, tile("ha-card { background: #202020; box-shadow: 0 0 12px #03a9f4; }").elevation, 0f)
    }

    /** An inset shadow is inside the border, over the fill and any gradients, under the content, and takes nothing off the card's layer. */
    @Test fun anInsetShadowIsDrawnInsideTheCard() {
        val box = "border: 2px solid rgb(0,0,255); border-radius: 0;"
        val lines = "box-shadow: inset 3px 3px 0 rgb(255,0,0), inset -4px -4px 0 rgb(0,255,0);"
        for (fill in listOf("#ffffff", "transparent", "linear-gradient(#ffffff, #ffffff)")) {
            val card = tile("ha-card { background: $fill; $box $lines }")
            val bmp = drawn(card)
            fun at(x: Int, y: Int) = bmp.getPixel(60 + x, 60 + y)
            for (x in 0..1) assertEquals("$fill: the border", Color.BLUE, at(x, 50))
            for (x in 2..4) assertEquals("$fill: left, $x", Color.RED, at(x, 50))
            assertEquals("$fill: past it", Color.WHITE, at(5, 50))
            for (x in 194..197) assertEquals("$fill: right, $x", Color.GREEN, at(x, 50))
            for (y in 2..4) assertEquals("$fill: top, $y", Color.RED, at(150, y))
            for (y in 94..97) assertEquals("$fill: bottom, $y", Color.GREEN, at(150, y))
            assertEquals("$fill: nothing outside", Color.WHITE, bmp.getPixel(58, 110))
            assertTrue("$fill: it keeps its layer", !LayerPool.spillsPastCard(card))
            assertEquals(fill, 0f, card.elevation, 0f)
        }
        // A picture covers it, as in Home Assistant.
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"picture","image":"/local/none.png","card_mod":{"style":"ha-card { border: none; box-shadow: inset 0 0 0 9px red; }"}}"""))
        val card: CardSurface = PictureCardView(ctx, config).apply { applyCardMod(config) }
        card.removeAllViews()
        card.addView(View(activity).apply { setBackgroundColor(Color.GREEN) }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        assertEquals(Color.GREEN, drawn(card, h = 113).getPixel(64, 116))
        // vertical-stack-in-card takes it off with the rest.
        val held = tile("ha-card { background: #ffffff; border: none; border-radius: 0; box-shadow: inset 0 0 0 9px red; }").apply { makeBorderless() }
        assertEquals(Color.WHITE, drawn(held).getPixel(63, 110))
    }

    /** A browser drops a declaration it can't read: the one before it stays, and alone it's as if it weren't there. */
    @Test fun anInvalidShadowIsDropped() {
        val rest = "background: #ffffff; border: none; border-radius: 0;"
        for (css in listOf("0 2 4px red", "0 0 4px nocolor", "0 0 -4px red")) {
            val after = drawn(tile("ha-card { $rest box-shadow: 0 0 0 3px red; box-shadow: $css; }"))
            assertEquals("$css: the one before it", Color.RED, after.getPixel(58, 110))
            val alone = tile("ha-card { $rest box-shadow: $css; }")
            assertTrue(css, drawn(alone).sameAs(drawn(tile("ha-card { $rest }"))))
            assertEquals(css, 0f, alone.elevation, 0f)
        }
    }

    /** An em is the card's own font size, and a list in ems or a `calc()` still counts as one that shows. */
    @Test fun emsFollowTheCardsFontSize() {
        fun ring(css: String) = drawn(tile("ha-card { background: #ffffff; border: none; border-radius: 0; $css }"))
        val plain = ring("box-shadow: 0 0 0 1em red;")
        val large = ring("font-size: 20px; box-shadow: 0 0 0 calc(1em + 1px) red;")
        assertEquals("14 px", listOf(Color.RED, Color.WHITE), listOf(plain.getPixel(47, 110), plain.getPixel(45, 110)))
        assertEquals("21 px", listOf(Color.RED, Color.WHITE), listOf(large.getPixel(40, 110), large.getPixel(38, 110)))
    }

    /** With a negative spread the hole is larger than the box, however far: nothing past it shows (`-3px` leaves a little of its blur). */
    @Test fun aNegativeSpreadTakesAnInsetBlurAway() {
        fun at(css: String): (Int, Int) -> Double {
            val layers = BoxShadows.parse(css, Color.BLACK, inset = true)!!
            val bmp = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); BoxShadows(layers, 1f, 0f, inside = true).draw(Canvas(it), RectF(50f, 50f, 250f, 250f), FloatArray(8)) }
            return { x, y -> dark(bmp, x, y) }
        }
        val far = at("inset 0 0 40px -59px #000")
        for (d in 0..20) assertEquals("$d px in", 0.0, far(150, 50 + d), 0.004)
        val near = at("inset 0 0 6px -3px #000")
        for (d in 0..6) assertEquals("$d px in", past(d + 0.5 + 3, 3.0), near(150, 50 + d), 0.03)
        val moved = at("inset 0 5px 6px -3px #000")
        for (d in 0..6) {
            assertEquals("$d px down", past(d + 0.5 - 2, 3.0), moved(150, 50 + d), 0.03)
            assertEquals("$d px up", 0.0, moved(150, 249 - d), 0.02)
        }
    }

    /** The inside edge of a ring is smooth too, even when a blurred layer was drawn first (#4739). */
    @Test fun aSharpRingSmoothsItsInnerCorners() {
        for (css in listOf("0 0 0 4px red", "0 0 0 4px red, 0 0 8px blue")) {
            val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            val shadows = BoxShadows(BoxShadows.parse(css, Color.BLACK)!!, 1f, 40f)
            // The bitmap canvas smooths clips. Make the cut in whole pixels as on the panel.
            val canvas = object : Canvas(bmp) {
                override fun clipPath(path: Path): Boolean {
                    val pixels = Region()
                    pixels.setPath(path, Region(clipBounds))
                    return super.clipPath(pixels.boundaryPath)
                }
            }
            shadows.paint(canvas, RectF(20f, 20f, 180f, 180f), FloatArray(8) { 40f })
            // The inner curve crosses the diagonal at 60 - 40 / sqrt(2) = 31.72 px.
            assertEquals(css, Color.RED, bmp.getPixel(30, 30))
            val edge = bmp.getPixel(31, 31)
            assertTrue("$css: inner edge alpha ${Color.alpha(edge)}", Color.alpha(edge) in 1..254 && Color.red(edge) > Color.blue(edge))
            assertEquals(css, Color.TRANSPARENT, bmp.getPixel(33, 33))
        }
    }

    private val scales = listOf(1f, 1.33f, 1.5f, 2f, 2.625f)

    /** GeckoView at 1×, 1.5× and 2× draws only the right and bottom at a half pixel, and nothing below it. */
    @Test fun thinRingsFollowTheBrowserAtHalfAPixel() {
        for (dp in scales) for (spread in listOf(0.25f, 0.3f, 0.5f)) {
            val bitmap = Bitmap.createBitmap(120, 100, Bitmap.Config.ARGB_8888)
            val shadows = BoxShadows(listOf(BoxShadow(0f, 0f, 0f, spread, Color.RED)), dp)
            shadows.paint(Canvas(bitmap), RectF(10f, 10f, 110f, 90f), FloatArray(8) { 16f })
            val first = if (spread * dp > 0.5f) Color.RED else Color.TRANSPARENT
            val last = if (spread * dp >= 0.5f) Color.RED else Color.TRANSPARENT
            assertEquals("$spread at $dp", listOf(first, first, last, last),
                listOf(bitmap.getPixel(9, 50), bitmap.getPixel(60, 9), bitmap.getPixel(110, 50), bitmap.getPixel(60, 90)))
        }
    }

    @Test fun aSharpRingRoundsTheFinalEdgeOfAFractionalBox() {
        val box = RectF(20.5f, 24.25f, 180.75f, 105.5f)
        for (dp in scales) {
            val bitmap = Bitmap.createBitmap(210, 130, Bitmap.Config.ARGB_8888)
            val shadows = BoxShadows(listOf(BoxShadow(0.25f, -0.5f, 0f, 3f, Color.RED)), dp)
            shadows.paint(Canvas(bitmap), box, FloatArray(8) { 13f })
            fun edge(at: Float, side: Int, pixel: (Int) -> Int) {
                val start = kotlin.math.floor(at + 0.5f).toInt()
                assertEquals("$dp outside $at", Color.TRANSPARENT, pixel(if (side < 0) start - 1 else start))
                assertEquals("$dp inside $at", Color.RED, pixel(if (side < 0) start else start - 1))
            }
            edge(box.left - 2.75f * dp, -1) { bitmap.getPixel(it, 60) }
            edge(box.right + 3.25f * dp, 1) { bitmap.getPixel(it, 60) }
            edge(box.top - 3.5f * dp, -1) { bitmap.getPixel(100, it) }
            edge(box.bottom + 2.5f * dp, 1) { bitmap.getPixel(100, it) }
        }
    }

    @Test fun sharpRingsReuseTheirPathsUntilTheBoxOrCornersChange() {
        for (dp in scales) {
            val box = RectF(20f, 20f, 180f, 110f)
            val radii = FloatArray(8) { 12f }
            val shadows = BoxShadows(BoxShadows.parse("0 0 0 2px red, 4px 2px 0 1px blue", Color.BLACK)!!, dp)
            val seen = ArrayList<Pair<Path, Int>>()
            val canvas = object : Canvas(Bitmap.createBitmap(220, 140, Bitmap.Config.ARGB_8888)) {
                override fun drawPath(path: Path, paint: Paint) {
                    seen += path to path.generationId
                    super.drawPath(path, paint)
                }
            }
            fun draw(): List<Pair<Path, Int>> {
                seen.clear()
                shadows.paint(canvas, box, radii)
                assertEquals(2, seen.size)
                return seen.toList()
            }
            val first = draw()
            assertEquals("same shape at $dp", first, draw())
            box.right -= 12f
            val resized = draw()
            assertTrue(first != resized)
            radii[0] = 20f
            assertTrue(resized != draw())
        }
    }

    /** At 1.5x GeckoView rounds the outer bounds of a 3 CSS px ring to whole screen pixels. */
    @Test fun aSharpRingSnapsEachEdge() {
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val shadows = BoxShadows(BoxShadows.parse("0 0 0 3px red", Color.BLACK)!!, 1.5f, 36f)
        shadows.draw(Canvas(bmp), RectF(20f, 20f, 180f, 180f), FloatArray(8) { 36f })
        for (i in 14..186) {
            val expected = if (i in 16..19 || i in 180..184) Color.RED else Color.TRANSPARENT
            assertEquals("horizontal at $i", expected, bmp.getPixel(i, 100))
            assertEquals("vertical at $i", expected, bmp.getPixel(100, i))
        }
    }

    /** A sharp line is one smooth shape: on the screen, a cut along the round corner would leave steps. */
    @Test fun aSharpInsetLineCutsNothing() {
        var cuts = 0
        val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
        val canvas = object : Canvas(bmp) { override fun clipPath(path: Path): Boolean { cuts++; return super.clipPath(path) } }
        BoxShadows(BoxShadows.parse("inset 0 0 0 4px red, inset 6px 0 blue", Color.BLACK, inset = true)!!, 1f, 40f, inside = true).draw(canvas, RectF(20f, 20f, 180f, 180f), FloatArray(8) { 40f })
        assertEquals(0, cuts)
        assertEquals(listOf(Color.WHITE, Color.RED, Color.RED, Color.BLUE, Color.WHITE, Color.RED), listOf(19, 20, 23, 25, 26, 179).map { bmp.getPixel(it, 100) })
        assertEquals("outside the corner", Color.WHITE, bmp.getPixel(29, 29))
        assertEquals("on its curve", Color.RED, bmp.getPixel(33, 33))
    }

    /** CSS paints it over the fill and under the border: a see-through border keeps its color where the two meet at a round corner. */
    @Test fun anInsetShadowIsUnderTheBorder() {
        for (fill in listOf("transparent", "linear-gradient(#ffffff, #ffffff)", "rgba(255,255,255,0.5)")) {
            val order = ArrayList<Int>()
            val card = tile("ha-card { background: $fill; border: 2px solid rgba(0,0,255,0.5); box-shadow: inset 0 0 0 3px rgb(255,0,0); }")
            lay(card, 200, 100)
            card.borderSurface!!.apply { setBounds(0, 0, 200, 100) }.draw(object : Canvas(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)) {
                override fun drawPath(path: Path, paint: Paint) { order += paint.color or 0xFF000000.toInt(); super.drawPath(path, paint) }
                override fun drawDoubleRoundRect(a: RectF, ar: FloatArray, b: RectF, br: FloatArray, paint: Paint) { order += paint.color or 0xFF000000.toInt(); super.drawDoubleRoundRect(a, ar, b, br, paint) }
            })
            assertEquals(fill, listOf(Color.RED, Color.BLUE), order.takeLast(2))
        }
    }

    /** Below Android 9 a hardware canvas has no live blur (the NSPanel Pro 120): sharp lines show there all the same, alone or beside a wide blur. */
    @Test @Config(sdk = [26, 27]) fun onAnOlderPanelSharpLinesShow() {
        fun shown(css: String, radius: Float?, corner: Float, inset: Boolean): Bitmap {
            val bmp = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
            val hardware = object : Canvas(bmp) { override fun isHardwareAccelerated() = true }
            BoxShadows(BoxShadows.parse(css, Color.BLACK, inset)!!, 1f, radius, inside = inset).draw(hardware, RectF(100f, 100f, 400f, 400f), FloatArray(8) { corner })
            return bmp
        }
        fun red(b: Bitmap, x: Int) = b.getPixel(x, 250).let { Color.red(it) > 240 && Color.green(it) < 30 && Color.blue(it) < 30 }
        for ((radius, corner) in listOf(0f to 0f, 18f to 18f, null to 150f)) {
            val name = "corners of $radius"
            for (css in listOf("inset 0 0 0 2px red", "inset 0 0 0 2px red, inset 0 0 200px 9px #00f")) {
                val b = shown(css, radius, corner, true)
                assertTrue("$name, $css", red(b, 100) && red(b, 101) && red(b, 399) && !red(b, 102) && !red(b, 99))
            }
            val ring = shown("0 0 0 3px red, 0 0 200px #00f", radius, corner, false)
            assertTrue("$name, a ring", red(ring, 97) && red(ring, 402) && !red(ring, 100) && !red(ring, 96))
            assertEquals("$name: the wide blur alone isn't there", Color.WHITE, shown("0 0 200px #00f", radius, corner, false).getPixel(90, 250))
        }
        val percent = shown("inset 0 0 8px red", null, 150f, true)
        assertTrue("a small blur, corners in percent", Color.green(percent.getPixel(100, 250)) < 200)
        val card = tile("ha-card { background: transparent; box-shadow: 0 0 0 3px red, 0 0 200px #00f; }")
        assertTrue("the card draws its ring", card.drawsShadow)
    }

    /** In corners of their own sizes (#4569), it goes round each as the border does. */
    @Test fun anInsetShadowFollowsUnevenCorners() {
        for (fill in listOf("#ffffff", "transparent", "linear-gradient(#ffffff, #ffffff)")) {
            val bmp = drawn(tile("ha-card { background: $fill; border: none; border-radius: 40px 0 10px 0; box-shadow: inset 0 0 0 4px rgb(255,0,0); }"))
            fun at(x: Int, y: Int) = bmp.getPixel(60 + x, 60 + y)
            // 40 px round: the curve crosses the diagonal at 40 - 40 / √2 = 11.7 px, and the line ends 4 / √2 = 2.8 px further in.
            assertEquals("$fill: outside the round corner", Color.WHITE, at(9, 9))
            assertEquals("$fill: on its curve", Color.RED, at(13, 13))
            assertEquals("$fill: inside it", Color.WHITE, at(17, 17))
            assertEquals("$fill: the square one", listOf(Color.RED, Color.RED, Color.WHITE), listOf(at(199, 0), at(196, 3), at(194, 5)))
        }
    }

    /** Its blur, spread and offset are the browser's, kept whole or in parts, in a big card and one too small for its reach. */
    @Test fun anInsetBlurIsAsWideAsTheBrowsers() {
        for (sigma in listOf(2.5, 6.0, 11.0, 24.0)) {
            val bmp = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }
            val shadow = BoxShadows(listOf(BoxShadow(0f, 0f, (2 * sigma).toFloat(), 0f, Color.BLACK)), 1f, 12f, inside = true)
            shadow.draw(Canvas(bmp), RectF(50f, 50f, 450f, 450f), FloatArray(8) { 12f })
            for (d in 0..(2.5 * sigma).toInt()) assertEquals("sigma $sigma, $d px in", past(d + 0.5, sigma), dark(bmp, 250, 50 + d), 0.03)
            for (d in 1..9) assertEquals("nothing outside", Color.WHITE, bmp.getPixel(250, 50 - d))
        }
        // `inset 0 48px 40px -32px`, a light from above: 16 px of offset left at the top, none at the sides.
        val layers = BoxShadows.parse("inset 0 48px 40px -32px #000, 0 0 9px red", Color.BLACK, inset = true)!!
        assertEquals(1, layers.size)
        val bmp = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); BoxShadows(layers, 1f, 0f, inside = true).draw(Canvas(it), RectF(50f, 50f, 450f, 450f), FloatArray(8)) }
        assertEquals("16 px down is its edge", 0.5, dark(bmp, 250, 66), 0.03)
        assertTrue("little at the side", dark(bmp, 52, 300) < 0.1 && dark(bmp, 250, 440) < 0.02)
        for (h in listOf(30, 60, 120)) {
            fun one(how: BoxShadows.(Canvas, RectF) -> Unit) = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
                .also { it.eraseColor(Color.WHITE); BoxShadows(layers, 1f, 8f, inside = true).how(Canvas(it), RectF(20f, 20f, 280f, 20f + h)) }
            val (kept, place) = one { c, b -> draw(c, b, FloatArray(8) { 8f }) } to one { c, b -> paint(c, b, FloatArray(8) { 8f }) }
            for (y in 20 until 20 + h step 3) for (x in listOf(24, 60, 150, 270)) assertEquals("$h high at $x, $y", dark(place, x, y), dark(kept, x, y), 0.03)
        }
    }

    /** Below Android 10 a kept shadow is drawn in one step: to the px as in its copies, for cards of any size, cut by others, and pale. */
    @Test @Config(sdk = [27, 34]) fun onePatchLooksLikeItsCopies() {
        val patches = BoxShadows.patches
        try {
            for (css in listOf("0 2px 6px rgba(0,0,0,0.45)", "0 0 8px 1px red, 1px 2px 4px blue", "-3px 4px 5px #0f0")) for (dp in listOf(1f, 1.33f, 1.5f)) {
                val layers = BoxShadows.parse(css, Color.BLACK)!!
                for (box in listOf(RectF(40f, 40f, 440f, 160f), RectF(40f, 40f, 71f, 63f), RectF(40f, 40f, 300f, 58f))) {
                    val cuts = listOf(emptyList(), listOf(RectF(30f, 20f, 90f, 37f)), listOf(RectF(10f, 50f, 38f, 90f), RectF(200f, 100f, 500f, 300f)))
                    for (except in cuts) for (only in listOf(null, RectF(20f, 20f, 120f, 45f))) for (alpha in listOf(1f, 0.4f)) {
                        val (patch, copies) = listOf(true, false).map { one ->
                            BoxShadows.patches = one
                            Bitmap.createBitmap(500, 220, Bitmap.Config.ARGB_8888).also { bmp ->
                                bmp.eraseColor(Color.WHITE)
                                BoxShadows(layers, dp, 12f * dp).draw(Canvas(bmp), box, FloatArray(8) { 12f * dp }, only, except, alpha)
                            }
                        }
                        var most = 0
                        for (y in 0 until 220) for (x in 0 until 500) {
                            val (p, q) = patch.getPixel(x, y) to copies.getPixel(x, y)
                            if (p != q) most = maxOf(most, abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
                        }
                        // Pale ones are rounded another way.
                        assertTrue("$css at $dp round $box, but $except, in $only, $alpha: off by $most of 255", most <= if (alpha < 1f) 1 else 0)
                        if (only == null) assertTrue("$css: there's something", (0 until 220).any { y -> patch.getPixel(box.centerX().toInt(), y) != Color.WHITE })
                    }
                }
            }
        } finally {
            BoxShadows.patches = patches
        }
    }

    /**
     * A shadow with negative spread plus an offset starts further in from the corner than its outer [BoxShadows.reach];
     * its tile must size the corner region past the fade so stretched middle strips match in-place drawing along all
     * four sides and corners (#4418).
     */
    @Test fun negativeSpreadWithOffsetMatchesInPlaceAlongAllSidesAndCorners() {
        val cases = listOf(
            "10px 10px 10px -10px rgba(0,0,0,0.5)",
            "-10px 10px 10px -10px rgba(0,0,0,0.5)",
            "10px -10px 10px -10px rgba(0,0,0,0.5)",
            "-10px -10px 10px -10px rgba(0,0,0,0.5)",
            "14px 0px 10px -10px rgba(0,0,0,0.5)",
            "-14px 0px 10px -10px rgba(0,0,0,0.5)",
            "0px 14px 10px -10px rgba(0,0,0,0.5)",
            "0px -14px 10px -10px rgba(0,0,0,0.5)",
            "20px 20px 20px -20px rgba(0,0,0,0.5)",
            "-20px -20px 20px -20px rgba(0,0,0,0.5)",
        )
        val radiiCss = listOf(0f, 8f, 12f, 16f)
        for (dp in scales) {
            for (css in cases) {
                val layers = BoxShadows.parse(css, Color.BLACK)!!
                val l = layers.single()
                val cornerPx = kotlin.math.ceil((1.5f * l.blur + maxOf(abs(l.dx), abs(l.dy)) + (-l.spread).coerceAtLeast(0f)) * dp).toInt() + 1
                for (rCss in radiiCss) {
                    BoxShadows.tiles.clear()
                    val r = rCss * dp
                    val radii = FloatArray(8) { r }
                    val held = BoxShadows(layers, dp, r)
                    val pad = held.reach + 4
                    // Wide and tall enough that all four sides stretch the tile's middle strip.
                    val side = 2 * (kotlin.math.ceil(r).toInt() + cornerPx) + 24
                    val w = side + 2 * pad
                    val h = side + 2 * pad
                    val box = RectF(pad.toFloat(), pad.toFloat(), (pad + side).toFloat(), (pad + side).toFloat())

                    val inPlace = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val tiled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    held.paint(Canvas(inPlace), box, radii, exact = true)
                    held.draw(Canvas(tiled), box, radii)

                    var maxDiff = 0
                    var worstX = 0
                    var worstY = 0
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            val d = abs(Color.alpha(inPlace.getPixel(x, y)) - Color.alpha(tiled.getPixel(x, y)))
                            if (d > maxDiff) {
                                maxDiff = d
                                worstX = x
                                worstY = y
                            }
                        }
                    }
                    assertTrue(
                        "$css dp=$dp r=$rCss: max alpha diff $maxDiff/255 at ($worstX,$worstY) " +
                            "(inPlace=${Color.alpha(inPlace.getPixel(worstX, worstY))}, tiled=${Color.alpha(tiled.getPixel(worstX, worstY))})",
                        maxDiff <= 2,
                    )
                }
            }
        }
    }

    /** Zero and positive spreads keep the exact same tile dimensions (corner = ceil(r) + reach) as before. */
    @Test fun zeroAndPositiveSpreadKeepExistingTileDimensions() {
        for (css in listOf("0 2px 6px rgba(0,0,0,0.45)", "0 14px 38px rgba(0,0,0,0.34)", "10px 10px 10px 0px rgba(0,0,0,0.5)", "4px 6px 12px 3px rgba(0,0,0,0.4)")) {
            for (dp in listOf(1f, 1.5f, 2f)) {
                BoxShadows.tiles.clear()
                val layers = BoxShadows.parse(css, Color.BLACK)!!
                val r = 12f * dp
                val held = BoxShadows(layers, dp, r)
                val expectedSide = 2 * (kotlin.math.ceil(r).toInt() + held.reach) + 1
                val boxSide = expectedSide + 40
                val pad = held.reach + 4
                val bmp = Bitmap.createBitmap(boxSide + 2 * pad, boxSide + 2 * pad, Bitmap.Config.ARGB_8888)
                held.draw(Canvas(bmp), RectF(pad.toFloat(), pad.toFloat(), (pad + boxSide).toFloat(), (pad + boxSide).toFloat()), FloatArray(8) { r })
                val key = BoxShadows.tiles.keys.single()
                assertEquals("$css dp=$dp width", expectedSide, key.width)
                assertEquals("$css dp=$dp height", expectedSide, key.height)
            }
        }
    }
}
