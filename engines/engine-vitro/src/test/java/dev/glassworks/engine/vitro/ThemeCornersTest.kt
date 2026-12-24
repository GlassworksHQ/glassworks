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
import dev.glassworks.engine.vitro.cards.UnreadCss
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun aPercentageIsOfTheWidthAcrossAndOfTheHeightDown() {
        assertNull("known only with the box", corners("50%")!!.even)
        check("50%", 36f, 36f, 18f, 18f, 18f, 18f, 18f, 18f, 18f, 18f)
        check("30%", 300f, 40f, 90f, 12f, 90f, 12f, 90f, 12f, 90f, 12f)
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
        for (value in listOf("calc(50% - 2px)", "8px / 4px", "min(4px, 8px)", "1vw", "2pt 4px")) assertNull(value, corners(value))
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

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aThemeWithHomeAssistantsOwnCornersDrawsTheSame() {
        val plain = drawn(tile(buttons))
        assertTrue(plain.sameAs(drawn(tile(buttons, vars = mapOf("ha-card-features-border-radius" to "12px")))))
        assertTrue("nor does one that sets something else", plain.sameAs(drawn(tile(buttons, vars = mapOf("x" to "4px")))))
        assertTrue("one that only a browser reads", plain.sameAs(drawn(tile(buttons, vars = mapOf("ha-tile-icon-border-radius" to "calc(50% - 2px)")))))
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
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"a","type":"panel","cards":[$buttons]},{"path":"b","type":"panel","cards":[$buttons]}]}""")), "a")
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
