/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CssCorners
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.UnreadCss
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * `--ha-tile-icon-border-radius` and `--ha-card-features-border-radius`, as Home Assistant's page took the same values in
 * 2026.10, 2026.11 and 2026.12 (#3878).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ThemeCornersTest {
    private fun corners(value: String) = CssCorners.parse(value, emCss = 14f)

    /** Top left, top right, bottom right, bottom left: across, down. */
    private fun check(value: String, w: Float, h: Float, vararg radii: Float) =
        assertArrayEquals(value, radii, corners(value)!!.radii(w, h, dp = 1f), 0.01f)

    @Test
    fun theValuesThemesUseAreRead() {
        assertEquals(12f, corners("12px")!!.even!!, 0f)
        assertEquals(10f, corners("calc(6px + 4px)")!!.even!!, 0f)
        assertEquals("below 0 is 0", 0f, corners("calc(4px - 8px)")!!.even!!, 0f)
        assertEquals("of the 14 px text around it", 14f, corners("1em")!!.even!!, 0f)
        assertEquals(0f, corners("0")!!.even!!, 0f)
        check("8px 16px", 36f, 36f, 8f, 8f, 16f, 16f, 8f, 8f, 16f, 16f)
        check("1px 2px 3px 4px", 36f, 36f, 1f, 1f, 2f, 2f, 3f, 3f, 4f, 4f)
    }

    @Test
    fun absoluteLengthsUseTheCssInchOf96Pixels() {
        for (inch in listOf("72pt", "6pc", "1in", "2.54cm", "25.4mm", "101.6Q")) {
            assertEquals(inch, 96f, corners(inch)!!.even!!, 0.001f)
        }
        assertEquals(26.6667f, corners("20pt")!!.even!!, 0.001f)
        check("calc(3pt + 1pc) 1in / 1q 0", 250f, 220f, 20f, 0.945f, 96f, 0f, 20f, 0.945f, 96f, 0f)
    }

    @Test
    fun aPercentageIsOfTheWidthAcrossAndOfTheHeightDown() {
        assertNull("known only with the box", corners("50%")!!.even)
        check("50%", 36f, 36f, 18f, 18f, 18f, 18f, 18f, 18f, 18f, 18f)
        check("30%", 300f, 40f, 90f, 12f, 90f, 12f, 90f, 12f, 90f, 12f)
    }

    @Test
    fun theTwoAxesExpandIndependentlyAndShrinkTogether() {
        check("calc(20px / 2) 5% / 15% 2px 3px", 200f, 100f, 10f, 15f, 10f, 2f, 10f, 3f, 10f, 2f)
        check("80px 20px / 10px 30px", 50f, 80f, 40f, 5f, 10f, 15f, 40f, 5f, 10f, 15f)
        assertArrayEquals(floatArrayOf(4f, 2f, 8f, 6f, 4f, 2f, 8f, 6f), corners("8px 4px / 6px 2px")!!.flipped().radii(50f, 50f, 1f), 0f)
        for (bad in listOf("4px /", "4px / / 4px", "4px / 5px / 6px")) assertEquals(bad, 0f, corners(bad)!!.even!!, 0f)
    }

    @Test
    fun cornersThatWouldOverlapShrinkTogether() {
        // CSS Backgrounds 3, 4.5: all by the one factor that makes the tightest side fit.
        check("30px", 36f, 36f, 18f, 18f, 18f, 18f, 18f, 18f, 18f, 18f)
        check("40px 20px", 36f, 36f, 24f, 24f, 12f, 12f, 24f, 24f, 12f, 12f)
    }

    @Test
    fun whatABrowserCantReadIsSquareAndWhatOnlyVitroCantIsHomeAssistantsOwn() {
        for (value in listOf("none", "banana", "-4px", "12", "1px 2px 3px 4px 5px", "4px red")) assertEquals(value, 0f, corners(value)!!.even!!, 0f)
        for (value in listOf("calc(50% - 2px)", "min(4px, 1vw)", "min(4px, 50%)", "1vw", "2ch 4px")) assertNull(value, corners(value))
    }

    @Test
    fun aCalculationIsReadWholeAsABrowserReadsIt() {
        for ((value, px) in listOf(
            "calc((2px + 1em) / 2)" to 8f, "calc(3*4px)" to 12f, "CALC( 4PX - -4px )" to 8f,
            "calc(calc(1px + 1px) * 2)" to 4f, "calc(1rem)" to 14f,
            "min(4px, 8px)" to 4f, "clamp(2px, 1em, 10px)" to 10f,
        )) {
            assertEquals(value, px, corners(value)!!.even!!, 0.001f)
        }
        check("max(1px, 2px) 4px", 50f, 50f, 2f, 2f, 4f, 4f, 2f, 2f, 4f, 4f)
        check("calc(40% / 2)", 40f, 20f, 8f, 4f, 8f, 4f, 8f, 4f, 8f, 4f)
        val square = listOf(
            "calc(12)", "calc(8px+4px)", "calc(8px +4px)", "calc(4px * 2px)", "calc(12px / 2px)", "calc(banana)", "calc()", "calc(4px", "calc(4px))", "calc(1 + 4px)",
            "calc(4foo + 4px)", "calc(sqrt(16))", "min(4)", "min(4px, 2)", "clamp(1px, 2px)", "foo(4px)", "calc(foo(4px))", "calc(4px,)",
        )
        for (value in square) assertEquals(value, 0f, corners(value)!!.even!!, 0f)
        val unread = listOf(
            "calc(1vw + 4px)", "calc(sqrt(16) * 1px)", "clamp(1px, 2vw, 3px)", "max(1px, 2vw) 4px", "calc(round(up, 4px, 3px) + 1px)", "calc(env(x, 4px))", "var(--missing)",
            "(".repeat(100_000).let { "calc($it" },
        )
        for (value in unread) assertNull(value.take(40), corners(value))
    }

    @Test
    fun whatLooksLikeALengthAndIsntIsSquare() {
        for (value in listOf("12foo", "12.px", "12.", "1e", "4px 12foo", "4px / foo", "/ 4px", "4px /", "+-4px", "4 px", "\"4px\"")) assertEquals(value, 0f, corners(value)!!.even!!, 0f)
        assertEquals("1e1px is 10", 10f, corners("1e1px")!!.even!!, 0f)
        assertEquals(0f, corners("0vw")!!.even!!, 0f)
    }

    @Test
    fun aVeryLongNumberIsReadInNoTime() {
        val from = System.nanoTime()
        assertEquals(0f, corners("1".repeat(60_000) + "foo")!!.even!!, 0f)
        assertTrue("under a second", System.nanoTime() - from < 1_000_000_000L)
    }

    @Test
    fun aBoxThatStaysTheSameGivesTheSameRadii() {
        val corners = corners("8px 16px")!!
        assertSame(corners.radii(300f, 42f, 1f), corners.radii(300f, 42f, 1f))
        assertEquals("another box has its own", 5f, corners.radii(300f, 15f, 1f)[0], 0.01f)
    }

    @Test
    fun aValueOnlyABrowserReadsIsLoggedOnce() {
        assertTrue(UnreadCss.note("x", "1vw"))
        assertFalse(UnreadCss.note("x", "1vw"))
        assertTrue(UnreadCss.note("x", "2vw"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun oneLengthDrawsTheSameAsFourOfIt() {
        val box = RectF(3f, 2f, 40f, 30f)
        val even = corners("6px")!!.path(box, 1f, Path())
        val each = Path().apply { addRoundRect(box, corners("6px")!!.radii(box.width(), box.height(), 1f), Path.Direction.CW) }
        assertTrue(even.op(each, Path.Op.XOR) && even.isEmpty)
    }

    @Test
    fun aMediaPlayersPictureHasFourPixelsAtMost() {
        fun most(value: String) = corners(value)!!.atMost(4f).radii(36f, 36f, dp = 1f)[0]
        assertEquals(4f, most("12px"), 0f)
        assertEquals(2f, most("2px"), 0f)
        assertEquals(4f, most("50%"), 0f)
        assertEquals(1.8f, most("5%"), 0.01f)
        assertEquals("min() takes no list: square, as in Home Assistant", 0f, most("8px 16px"), 0f)
        assertEquals("nor one of the same length twice", 0f, most("12px 12px"), 0f)
    }

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()

    private fun tile(json: String, vars: Map<String, String> = emptyMap(), card: Map<String, String> = emptyMap()): TileCardView {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")))
        val ctx = testContext(activity, store, theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), true, "T"), cardVars = card)
        val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(330, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        ShadowLooper.idleMainLooper()
        tile.measure(View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        tile.layout(0, 0, 330, tile.measuredHeight)
        return tile
    }

    private fun drawn(tile: View) = Bitmap.createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also { tile.draw(Canvas(it)) }

    private val buttons = """{"type":"tile","entity":"light.desk","icon_tap_action":{"action":"toggle"},"features":[{"type":"light-brightness"},{"type":"toggle"}]}"""

    /** Whether the shape behind the icon reaches the corner of its 36 px box, and a feature the corner of its. */
    private fun cornersFilled(b: Bitmap): Pair<Boolean, Boolean> {
        val card = b.getPixel(165, 3)
        return (b.getPixel(11, 11) != card) to (b.getPixel(13, 57) != card)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aThemesCornersReachTheIconAndTheFeatures() {
        val square = mapOf("ha-tile-icon-border-radius" to "0", "ha-card-features-border-radius" to "0")
        assertEquals(false to false, cornersFilled(drawn(tile(buttons))))
        assertEquals(true to true, cornersFilled(drawn(tile(buttons, vars = square))))
        assertEquals("a card_mod's too", true to true, cornersFilled(drawn(tile(buttons, card = square))))
        assertEquals("each its own", true to false, cornersFilled(drawn(tile(buttons, vars = square - "ha-card-features-border-radius"))))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSlidersBarHasTheThemesCornersUpToEightPixels() {
        // Half full: the bar ends, with its handle, near the middle of the 306 px track. Its corner there is filled or not.
        fun squareEnd(vars: Map<String, String>): Boolean {
            val b = drawn(tile(buttons, vars = vars))
            fun full(y: Int) = (165..185).count { x -> b.getPixel(x, y) == b.getPixel(100, 70) }
            // The top row, and one under any corner but over the handle.
            return full(56) == full(65)
        }
        assertTrue("square", squareEnd(mapOf("ha-card-features-border-radius" to "0")))
        assertFalse("HA's own", squareEnd(emptyMap()))
        assertFalse(squareEnd(mapOf("ha-card-features-border-radius" to "20px")))
        assertTrue("two values make min() invalid", squareEnd(mapOf("ha-card-features-border-radius" to "20px 4px")))
    }

    /** A theme that turns dark at sunset, with other corners then: the view on screen, and one kept from before. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aThemesOtherCornersAtSunsetReachKeptViewsToo() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")))
        val page = VitroView(activity, store, 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0; useTestSession() }
        activity.setContentView(page)
        fun mode(radius: String) = JSONObject().put("ha-tile-icon-border-radius", radius).put("ha-card-features-border-radius", radius)
        val theme = JSONObject().put("modes", JSONObject().put("light", mode("0")).put("dark", mode("50%")))
        page.setThemes(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", theme)).put("default_theme", "T")))
        page.setUserTheme("T", false)
        // In a stack: a panel view may stretch a card of its own.
        fun view(path: String) = """{"path":"$path","type":"panel","cards":[{"type":"vertical-stack","cards":[$buttons]}]}"""
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${view("a")},${view("b")}]}""")), "a")
        fun shown(view: String): Pair<Boolean, Boolean> {
            page.navigateToView(view)
            repeat(3) {
                ShadowLooper.idleMainLooper()
                page.measure(View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                page.layout(0, 0, 330, 600)
            }
            return cornersFilled(drawn(tiles(page).single { it.isShown }))
        }
        assertEquals(true to true, shown("b"))
        assertEquals(true to true, shown("a"))
        page.setUserTheme("T", true)
        assertEquals("on screen", false to false, shown("a"))
        assertEquals("kept", false to false, shown("b"))
    }

    private fun tiles(v: View): List<TileCardView> =
        listOfNotNull(v as? TileCardView) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { tiles(g.getChildAt(it)) } }.orEmpty())
}
