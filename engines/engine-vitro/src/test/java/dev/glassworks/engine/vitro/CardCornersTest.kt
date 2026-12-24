/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.FeatureTextButton
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.time.Duration
import java.util.concurrent.TimeUnit

/** The corner variables on cards as they're drawn: a `card_mod` template's answer, Mushroom's template card, and each control. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardCornersTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        val light = mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("hs"), "color_mode" to "hs", "hs_color" to listOf(330, 60))
        putLocal(EntityState("light.desk", "on", light))
    }
    private val answers = LinkedHashMap<String, (String) -> Unit>()

    private fun context(vars: Map<String, String> = emptyMap()): VitroCardContext =
        testContext(activity, store, theme = ThemeResolver.resolve(themes(vars), true, "T"))

    private fun themes(vars: Map<String, String>) =
        ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T"))

    private fun <V : View> lay(v: V, w: Int = 330, h: Int = 0): V = v.apply {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, if (h > 0) View.MeasureSpec.EXACTLY else View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, w, measuredHeight)
    }

    private fun card(json: String, vars: Map<String, String> = emptyMap()): TileCardView {
        val tile = TileCardView(context(vars), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(FrameLayout(activity).apply { addView(tile, FrameLayout.LayoutParams(330, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        repeat(6) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS) }
        return lay(tile)
    }

    private fun drawn(v: View) = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    private val square = mapOf("ha-tile-icon-border-radius" to "0", "ha-card-features-border-radius" to "0")

    /** A page of one view, its templates' answers in [answers]. The card is in a stack: a panel view may stretch a card of its own. */
    private fun page(card: JSONObject, vars: Map<String, String> = emptyMap()): VitroView {
        val page = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(subscribeTemplate = { t, on -> answers[t] = on; {} })
        }
        activity.setContentView(page)
        page.setThemes(themes(vars))
        page.setUserTheme("T", true)
        val stack = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(card))
        val view = JSONObject().put("path", "a").put("type", "panel").put("cards", JSONArray().put(stack))
        page.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), "a")
        return page
    }

    private fun tiles(v: View): List<TileCardView> =
        listOfNotNull(v as? TileCardView) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { tiles(g.getChildAt(it)) } }.orEmpty())

    /** Whether the shape behind the icon reaches the corner of its 36 px box, and the first feature the corner of its. */
    private fun cornersFilled(tile: View): Pair<Boolean, Boolean> {
        val b = drawn(tile)
        val card = b.getPixel(165, 3)
        return (b.getPixel(11, 11) != card) to (b.getPixel(13, 57) != card)
    }

    private fun VitroView.corners(): List<Pair<Boolean, Boolean>> {
        repeat(3) { ShadowLooper.idleMainLooper(); lay(this, 330, 600) }
        return tiles(this).map(::cornersFilled)
    }

    private fun tile(style: String? = null) = JSONObject(
        """{"type":"tile","entity":"light.desk","icon_tap_action":{"action":"toggle"},"features":[{"type":"light-brightness"},{"type":"toggle"}]}""",
    ).apply { if (style != null) put("card_mod", JSONObject().put("style", style)) }

    @Test
    fun aCardModTemplatesCornersComeWithItsAnswer() {
        val style = "ha-card { --ha-tile-icon-border-radius: {{ r }}px; --ha-card-features-border-radius: {{ f }}px; }"
        val page = page(tile(style))
        assertEquals("Home Assistant's own until the answer", listOf(false to false), page.corners())
        fun answer(css: String) = answers.getValue(style)(css)
        answer("ha-card { --ha-tile-icon-border-radius: 0px; --ha-card-features-border-radius: 0px; }")
        assertEquals(listOf(true to true), page.corners())
        answer("ha-card { --ha-tile-icon-border-radius: 0px; --ha-card-features-border-radius: 12px; }")
        assertEquals("only one of them changed", listOf(true to false), page.corners())
        answer("ha-card { color: red; }")
        assertEquals("it sets none now", listOf(false to false), page.corners())
    }

    @Test
    fun aTemplatesAnswerHidesNoneOfTheThemesCorners() {
        val style = "ha-card { {% if x %} --ha-tile-icon-border-radius: 18px; {% endif %} }"
        val page = page(tile(style), square)
        assertEquals("the theme's until the answer", listOf(true to true), page.corners())
        answers.getValue(style)("ha-card { --ha-tile-icon-border-radius: 18px; }")
        assertEquals(listOf(false to true), page.corners())
        answers.getValue(style)("ha-card { }")
        assertEquals("the line left out: the theme's again", listOf(true to true), page.corners())
    }

    @Test
    fun aTemplatesCornersReachTheCardsInsideThatSetNone() {
        val style = "ha-card { --ha-tile-icon-border-radius: {{ r }}px; }"
        val stack = JSONObject().put("type", "vertical-stack").put(
            "cards",
            JSONArray().put(tile()).put(tile("ha-card { --ha-tile-icon-border-radius: 18px; }")).put(tile("ha-card { --ha-tile-icon-border-radius: {{ own }}px; }")),
        )
        val page = page(JSONObject().put("type", "custom:mod-card").put("card", stack).put("card_mod", JSONObject().put("style", style)))
        assertEquals(listOf(false, false, false), page.corners().map { it.first })
        answers.getValue(style)("ha-card { --ha-tile-icon-border-radius: 0px; }")
        assertEquals("the second has its own, the third none yet", listOf(true, false, true), page.corners().map { it.first })
        answers.getValue("ha-card { --ha-tile-icon-border-radius: {{ own }}px; }")("ha-card { --ha-tile-icon-border-radius: 18px; }")
        assertEquals(listOf(true, false, false), page.corners().map { it.first })
        answers.getValue(style)("ha-card { }")
        assertEquals(listOf(false, false, false), page.corners().map { it.first })
    }

    @Test
    fun aCardThatConditionsCanHideTakesThemToo() {
        val style = "ha-card { --ha-tile-icon-border-radius: {{ r }}px; }"
        val conditions = JSONArray().put(JSONObject().put("condition", "state").put("entity", "light.desk").put("state", "on"))
        val page = page(tile(style).put("visibility", conditions))
        assertEquals(listOf(false), page.corners().map { it.first })
        answers.getValue(style)("ha-card { --ha-tile-icon-border-radius: 0px; }")
        assertEquals(listOf(true), page.corners().map { it.first })
        val parent = testContext(activity, store).scope
        assertSame("the gate's scope is the one it's in, but for the gate", parent.corners, parent.withGate(CardGate(null, shown = true)).corners)
    }

    private fun template(options: String) = """{"type":"custom:mushroom-template-card","primary":"Desk",$options}"""

    @Test
    fun mushroomsTemplateCardTakesHomeAssistantsCornersAndNotMushrooms() {
        val lamp = template(""""entity":"light.desk","icon":"mdi:lamp","color":"red","features":[{"type":"light-brightness"}]""")
        assertEquals(false to false, cornersFilled(card(lamp)))
        assertEquals(true to true, cornersFilled(card(lamp, square)))
        assertEquals("its other cards' variable", false to false, cornersFilled(card(lamp, mapOf("mush-icon-border-radius" to "0px"))))
    }

    @Test
    fun aMushroomTemplateCardsPictureIsCutToThem() {
        val dot = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=="
        fun filled(icon: String, vars: Map<String, String> = emptyMap()): Boolean {
            val tile = card(template(""""icon":"$icon","picture":"$dot""""), vars)
            val until = System.nanoTime() + 5_000_000_000L
            var b = drawn(tile)
            while (b.getPixel(28, 28) != Color.RED && System.nanoTime() < until) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                Thread.sleep(5)
                b = drawn(lay(tile))
            }
            assertEquals("$icon: the picture came", Color.RED, b.getPixel(28, 28))
            return b.getPixel(10, 10) == Color.RED
        }
        assertFalse("round", filled("mdi:lamp"))
        assertTrue(filled("mdi:lamp", square))
        assertTrue("ha-tile-icon.weather is square, whatever the theme says", filled("weather-sunny", mapOf("ha-tile-icon-border-radius" to "18px")))
    }

    @Test
    fun theHuesWindowHasTheThemesCornersUpToEightPixels() {
        // The white at the window's top row: its width, less its corners.
        fun top(radius: String?): Int {
            val tile = card(
                """{"type":"tile","entity":"light.desk","features":[{"type":"light-color"}]}""",
                if (radius == null) emptyMap() else mapOf("ha-card-features-border-radius" to radius),
            )
            val color = tile.findViewWithTag<ViewGroup>("tile-feature:light-color")
            color.getChildAt(0).performClick()
            repeat(10) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS) }
            lay(tile)
            val b = drawn(color.getChildAt(0))
            return (0 until b.width).count { b.getPixel(it, 0) == Color.WHITE }
        }
        val own = top(null)
        assertTrue("round: $own", own in 0..3)
        val full = top("0")
        assertTrue("two fifths of the feature's 42 px: $full", full in 16..17)
        assertEquals(own, top("20px"))
        assertTrue(top("2px") in own + 1 until full)
        assertEquals("min() takes no list", full, top("20px 20px"))
    }

    @Test
    fun aTextButtonsContentIsCutToCornersOfDifferentLengths() {
        val button = FeatureTextButton(context(mapOf("ha-card-features-border-radius" to "16px 0")))
        button.addView(View(activity).apply { setBackgroundColor(Color.RED) }, FrameLayout.LayoutParams(-1, -1))
        val b = drawn(lay(button, 100, 42))
        assertEquals("the round one", 0, b.getPixel(1, 1))
        assertEquals(Color.RED, b.getPixel(98, 1))
    }

    @Test
    fun aSwitchsKnobIsSquareWithSeveralValues() {
        // calc(var(--control-switch-border-radius) - var(--control-switch-padding)): a calculation takes no list. It's on, at the right.
        fun filled(radius: String): Boolean {
            val b = drawn(card("""{"type":"tile","entity":"light.desk","features":[{"type":"toggle"}]}""", mapOf("ha-card-features-border-radius" to radius)))
            return b.getPixel(316, 57) == b.getPixel(200, 60)
        }
        assertFalse(filled("12px"))
        assertTrue(filled("12px 12px"))
    }

    @Test
    fun theColorTemperatureBarKeepsItsCornersSidesRightToLeft() {
        // A view resolves right to left only in an app that says it supports it.
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        fun bar(direction: Int): Bitmap {
            val bar = HaColorTempBarView(context(mapOf("ha-card-features-border-radius" to "16px 0"))) {}
            bar.bind(2700, 6500, null, active = true, disabled = false)
            val host = FrameLayout(activity).apply { layoutDirection = direction; addView(bar, FrameLayout.LayoutParams(200, 40)) }
            activity.setContentView(host)
            ShadowLooper.idleMainLooper()
            lay(host, 200, 40)
            return drawn(bar)
        }
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val b = bar(direction)
            assertEquals("$direction: the top left is round", 0, Color.alpha(b.getPixel(1, 1)))
            assertEquals("$direction: the top right is square", 255, Color.alpha(b.getPixel(198, 1)))
        }
        activity.applicationInfo.flags = flags
    }

    /** What the red channel adds up to in each row of a corner: its edge, softened pixels included. */
    private fun rows(b: Bitmap, x: Int, y: Int, size: Int) = (y until y + size).map { row -> (x until x + size).sumOf { Color.red(b.getPixel(it, row)) } }

    @Test
    fun withoutAVariableACardIsDrawnAsBeforeThem() {
        // As measured on the version before Vitro read the variables.
        for (vars in listOf(emptyMap(), mapOf("ha-card-features-border-radius" to "12px"), mapOf("ha-tile-icon-border-radius" to "calc(50% - 2px)"))) {
            val b = drawn(card(tile().toString(), vars))
            val icon = rows(b, 10, 10, 18)
            assertEquals("$vars", BEFORE, listOf(icon, rows(b, 12, 56, 12), rows(b, 160, 56, 24), rows(b, 306, 110, 12)).joinToString("\n"))
        }
        val lamp = """"entity":"light.desk","icon":"mdi:lamp","color":"red""""
        assertEquals("a template card's icon", BEFORE_TEMPLATE, rows(drawn(card(template(lamp))), 10, 10, 18).joinToString())
    }

    @Test
    fun theCheckersKnowWhichCardsReadThem() {
        for (name in listOf("ha-tile-icon-border-radius", "ha-card-features-border-radius", "ha-picture-border-radius")) assertTrue(name, name in VitroSupport.CARD_VARIABLES)
        assertTrue("custom:mushroom-template-card" in VitroSupport.CARD_VARIABLE_READERS.getValue("ha-tile-icon-border-radius"))
        assertTrue("custom:mushroom-template-card" in VitroSupport.CARD_VARIABLE_READERS.getValue("ha-card-features-border-radius"))
        assertEquals(setOf("tile"), VitroSupport.CARD_VARIABLE_READERS["ha-picture-border-radius"])
    }

    private companion object {
        /** The icon's top left corner, the slider's, the end of its bar, and the switch's top right one. */
        val BEFORE = """
            [671, 822, 909, 982, 1036, 1084, 1123, 1162, 1620, 1997, 2216, 2349, 2455, 2526, 2574, 2577, 2535, 2497]
            [1028, 1629, 1992, 2277, 2471, 2671, 2772, 2856, 2936, 3012, 3049, 3055]
            [2709, 3081, 3353, 3442, 3566, 3640, 3669, 3697, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713, 3713]
            [1025, 1628, 1993, 2273, 2475, 2671, 2772, 2857, 2935, 3012, 3049, 3055]
        """.trimIndent()
        const val BEFORE_TEMPLATE = "662, 807, 891, 961, 1012, 1058, 1095, 1133, 1884, 1971, 2048, 2121, 2201, 2267, 2334, 2403, 2459, 2521"
    }
}
