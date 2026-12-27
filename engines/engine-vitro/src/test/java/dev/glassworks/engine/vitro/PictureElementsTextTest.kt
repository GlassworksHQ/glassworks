/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.PictureElementsCardView
import dev.glassworks.engine.vitro.cards.elementAlpha
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** The text CSS of picture-elements' `style` and the order elements are drawn in (#3993). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureElementsTextTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density

    @Before
    fun setUp() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("unit_of_measurement" to "°C")))
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(elements: String, themeVars: Map<String, String> = emptyMap()): PictureElementsCardView {
        val theme = testTheme().let { it.copy(vars = it.vars + themeVars) }
        val card = PictureElementsCardView(testContext(activity, store, theme = theme), LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "camera_image": "camera.floor_plan", "elements": [$elements]}""")))
        activity.setContentView(card)
        idleMainLooper()
        return card
    }

    private fun floor(card: View) = all(card).first { it.javaClass.simpleName == "FloorplanLayout" } as ViewGroup
    private fun label(style: String, more: String = "") = """{"type": "state-label", "entity": "sensor.t", $more "style": {"left": "50%", "top": "50%", $style}}"""
    private fun reason(element: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [$element]}""")))
    private fun text(card: View) = all(card).filterIsInstance<TextView>().single()

    @Test
    fun aFontSizeInPercentIsOfTheSizeAroundTheElement() {
        assertEquals(14f * 1.2f * dp, text(card(label(""""font-size": "120%""""))).textSize, 0.1f)
        assertEquals("the theme's own text size", 20f * 1.5f * dp, text(card(label(""""font-size": "150%""""), mapOf("ha-font-size-m" to "20px"))).textSize, 0.1f)
        assertEquals("and without a size of its own", 20f * dp, text(card(label(""""opacity": 1"""), mapOf("ha-font-size-m" to "20px"))).textSize, 0.1f)
        // card-mod can set one on this card's ha-card, which Vitro doesn't follow: HA's page draws that view.
        val modded = LovelaceParser.parseCard(JSONObject("""{"type": "picture-elements", "image": "/x.png", "elements": [${label(""""font-size": "150%"""")}], "card_mod": {"style": "ha-card { font-size: 30px }"}}"""))
        assertTrue(modded.compat.notes.toString(), modded.compat.notes.any { "font-size" in it })
    }

    @Test
    fun aLabelTakesItsWeightAndItsBackgroundIsItsWholeBox() {
        val card = card(label(""""font-weight": "bold", "background-color": "rgb(54, 65, 78)""""))
        assertEquals(700, dev.glassworks.engine.vitro.ui.VitroFonts.system(700).let { bold -> if (text(card).typeface == bold) 700 else 400 })
        val host = floor(card).getChildAt(1)
        assertEquals(Color.rgb(54, 65, 78), (host.background as ColorDrawable).color)
        assertTrue("its 8 px padding too", host.width >= text(card).layout.getLineWidth(0) + 16 * dp - 1)
        val sized = floor(card(label(""""width": "150px", "height": "60px", "background-color": "red""""))).getChildAt(1)
        assertEquals("a sized one's box", (150 * dp).toInt() to (60 * dp).toInt(), sized.width to sized.height)
        assertEquals(Color.RED, (sized.background as ColorDrawable).color)
    }

    /** As HA's page draws them on an Android 10 emulator, and no Android has the desktop fonts. */
    @Test
    fun aFontTheDeviceLacksIsThePagesOwn() {
        fun face(family: String) = text(card(label(""""font-family": "$family""""))).typeface
        val fonts = dev.glassworks.engine.vitro.ui.VitroFonts
        for (name in listOf("Roboto", "Candara", "Helvetica", "Trebuchet MS", "Courier New", "Courier", "Times New Roman, sans-serif")) assertEquals(name, fonts.system(400), face(name))
        assertEquals(Typeface.create(Typeface.SERIF, Typeface.NORMAL), face("Candara, serif"))
        assertEquals(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL), face("'Courier New', monospace"))
        val before = HaLocale.current
        HaLocale.set(FrontendLocale(language = "ka"), notify = false)
        try {
            assertEquals("a Georgian page's own font is a serif", Typeface.create(Typeface.SERIF, Typeface.NORMAL), face("Candara"))
            assertEquals(fonts.system(400), face("Candara, sans-serif"))
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test
    fun aRightToLeftLabelTurnsItsTextAndNotItsPlace() {
        fun at(direction: String, more: String = "") = card(label(""""direction": "$direction"$more""", """"prefix": "a: ", """))
        val ltr = at("ltr")
        val rtl = at("rtl")
        assertEquals(floor(ltr).getChildAt(1).left, floor(rtl).getChildAt(1).left)
        assertEquals(1, text(ltr).layout.getParagraphDirection(0))
        assertEquals(-1, text(rtl).layout.getParagraphDirection(0))
        // A box of its own: the text starts at its right.
        val sized = floor(at("rtl", """, "width": "200px"""")).getChildAt(1) as ViewGroup
        assertEquals(sized.width, sized.getChildAt(0).right)
        assertEquals(0, (floor(at("ltr", """, "width": "200px"""")).getChildAt(1) as ViewGroup).getChildAt(0).left)
    }

    @Test
    fun aSharpShadowIsTheTextMovedInItsColor() {
        val card = card(label(""""font-size": "40px", "color": "#00ff00", "text-shadow": "30px 40px red""""))
        val floor = floor(card)
        val bmp = Bitmap.createBitmap(floor.width, floor.height, Bitmap.Config.ARGB_8888).also { floor.draw(Canvas(it)) }
        fun box(test: (Int) -> Boolean): List<Int> {
            val hits = (0 until bmp.height).flatMap { y -> (0 until bmp.width).filter { x -> test(bmp.getPixel(x, y)) }.map { it to y } }
            return listOf(hits.minOf { it.first }, hits.minOf { it.second })
        }
        val green = box { Color.green(it) > 200 && Color.red(it) < 50 }
        val red = box { Color.red(it) > 200 && Color.green(it) < 50 }
        assertEquals((30 * dp).toInt(), red[0] - green[0])
        assertEquals((40 * dp).toInt(), red[1] - green[1])
    }

    @Test
    fun aBlurredShadowIsAndroids() {
        val v = text(card(label(""""text-shadow": "0px 1px 80px black"""")))
        assertEquals((80 * dp / 2 - 0.5f) / 0.57735f, v.shadowRadius, 0.1f)
        assertEquals(dp, v.shadowDy, 0.01f)
        assertEquals("a color CSS doesn't know drops it", 0f, text(card(label(""""text-shadow": "0px 0px 8px nosuch""""))).shadowRadius, 0f)
    }

    @Test
    fun theOpacityFilterIsTimesTheOpacity() {
        fun set(css: String) = elementAlpha(JSONObject("{$css}"))
        fun of(css: String) = set(css) ?: error("$css sets no opacity")
        assertNull("the view keeps the alpha it has", set(""))
        assertNull(elementAlpha(null))
        assertEquals("and one CSS doesn't know is none", null, set(""""opacity": "half""""))
        assertEquals(0.5f, of(""""opacity": 0.5"""), 0f)
        assertEquals(1f, of(""""opacity": 3"""), 0f)
        assertEquals(0.7f, of(""""filter": "opacity(70%)""""), 1e-4f)
        assertEquals(0.35f, of(""""filter": "opacity(.7)", "opacity": 0.5"""), 1e-4f)
        assertEquals(1f, of(""""filter": "opacity(200%)""""), 0f)
    }

    @Test
    fun elementsAreDrawnByTheirLayerThenInOrder() {
        fun order(vararg z: String?) = floor(card(z.mapIndexed { i, v -> label(if (v == null) """"opacity": 1""" else """"z-index": $v""", """"prefix": "$i ", """) }.joinToString(",")))
            .let { f -> (1 until f.childCount).map { text(f.getChildAt(it)).text.take(1) }.joinToString("") }
        assertEquals("0123", order(null, "0", "\"auto\"", null))
        assertEquals("1203", order("2", "1", "\"1\"", "2"))
        assertNotNull("behind the card", reason(label(""""z-index": -1""")))
        assertNotNull(reason(label(""""z-index": 1.5""")))
    }

    @Test
    fun otherTextCssStaysWithHasPage() {
        for (style in listOf(
            """"font-size": "1.5em"""", """"font-weight": "bolder"""", """"direction": "inherit"""", """"text-shadow": "1px 1px red, 2px 2px blue"""",
            """"text-shadow": "1px 1px var(--x)"""", """"filter": "blur(2px)"""", """"pointer-events": "all"""", """"border": "2px dashed red"""",
            """"font-family": "var(--f)"""", """"font-family": "Arial !important"""", """"font-family": "initial"""", """"text-decoration": "underline"""",
        )) assertNotNull(style, reason(label(style)))
        for (style in listOf(""""font-family": "Candara"""", """"font-family": "'Trebuchet MS', Arial, serif"""", """"font-family": "segment7"""", """"font-family": "Assistant, sans-serif"""", """"font-family": "cursive"""", """"font-weight": 400""", """"font-weight": "700"""", """"direction": "rtl"""", """"pointer-events": "none"""", """"z-index": "2"""", """"text-shadow": "1px 1px black"""")) assertNull(style, reason(label(style)))
        val icon = """{"type": "state-icon", "entity": "light.a", "style": {"left": "50%", "top": "50%", "--iron-icon-width": "200%", "--iron-icon-height": "200%"}}"""
        assertNull(reason(icon))
    }
}
