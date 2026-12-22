/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AreaCardView
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.stepIconInsetAu
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The − and + of a tile's `numeric-input` and `target-temperature` under a fractional card top, as GeckoView draws them
 * (#3457). Its boxes put them 120.35 device px under a 2-row tile's top at 1.5x, on every one of the 116 icons of run
 * 50894824645, so from a fraction of 0.15 they round a px lower: at 3860.2 (run 50898182920, w498) they're at 3981, not
 * the 3980 a whole-px card gives. A 20 px feature icon sits at a whole offset (116 px) and never moves.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class TileStepIconOriginYTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density
    private val store = EntityStore().apply {
        putLocal(EntityState("number.level", "40", mapOf("friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1)))
        putLocal(EntityState("climate.hall", "heat", mapOf("friendly_name" to "Hall", "supported_features" to 1, "temperature" to 20,
            "min_temp" to 7, "max_temp" to 35, "hvac_modes" to listOf("off", "heat"))))
        putLocal(EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp")))
        putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan")))
    }

    @After fun close() = HaDisplay.reset()

    /** GeckoView's own number: the svg 20.85 px (834 app units) into the feature's row at 1.5x. */
    @Test fun theInsetIsTheOneGeckoViewsBoxesHave() = assertEquals(834, stepIconInsetAu(testContext(activity, store)))

    /** A block [exact] device px tall above the tile: its exact height puts the tile's top where it says. */
    private class Above(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    private class Laid(val grid: HaGridLayout, val above: Above, val tile: TileCardView)

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun pass(l: Laid) {
        l.grid.measure(MeasureSpec.makeMeasureSpec((498 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        l.grid.layout(0, 0, l.grid.measuredWidth, l.grid.measuredHeight)
    }

    private fun laid(top: Float, json: String, rows: Int = 2): Laid {
        val config = LovelaceParser.parseCard(JSONObject(json))
        val tile = TileCardView(testContext(activity, store, cardLayout = "grid"), config).apply { applyCardMod(config) }
        val above = Above(activity, top)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(tile, if (rows == 0) HaGridLayout.LayoutParams(1) else HaGridLayout.LayoutParams.slot(1, rows * 56f + (rows - 1) * 8f, dp, rowSpan = rows))
        }
        return Laid(grid, above, tile).also(::pass)
    }

    /** Where each icon named [names] is drawn under its card's top, device px. */
    private fun icons(l: Laid, names: List<String> = STEPS): List<Float> = l.tile.all().filterIsInstance<MdiIconView>()
        .filter { it.icon in names && it.isShownIn(l.tile) }
        .map { icon -> generateSequence(icon as View) { it.parent as View }.takeWhile { it !== l.tile }.sumOf { (it.top + it.translationY).toDouble() }.toFloat() }

    private fun View.isShownIn(card: View) = generateSequence(this) { it.parent as? View }.takeWhile { it !== card }.all { it.visibility == View.VISIBLE }

    @Test fun theStepIconsRoundFromTheCardsExactTop() {
        for (card in listOf(NUMBER, CLIMATE)) {
            val moved = listOf(0f, 0.1f, 0.2f, 0.35f, -0.3f, -0.45f).map { f -> icons(laid(5800f + f, card)) }
            // round_half_up(f + 120.35), with the card's own top at round_half_up(f).
            assertEquals(card, listOf(120f, 120f, 121f, 121f, 120f, 120f).map { listOf(it, it) }, moved)
        }
    }

    @Test fun aNewFractionAloneMovesThem() {
        val l = laid(5800f, NUMBER)
        val tile = l.tile
        val box = tile.top to tile.height
        for ((top, at) in listOf(5800.2f to 121f, 5800f to 120f, 5800.35f to 121f, 5799.8f to 120f)) {
            l.above.exact = top
            l.above.requestLayout()
            pass(l)
            assertSame(tile, l.grid.getChildAt(1))
            assertEquals("the card itself stays where it was", box, tile.top to tile.height)
            assertEquals("$top", listOf(at, at), icons(l))
        }
    }

    @Test fun anotherFeatureUnderThemKeepsTheOffset() {
        val two = """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature"},{"type":"climate-hvac-modes"}]}"""
        // The hvac row's 54 CSS px are whole here (81 px), so the step icons keep their .35.
        val (whole, moved) = listOf(5800f, 5800.2f).map { icons(laid(it, two, rows = 3)) }
        assertEquals(whole.map { it + 1 }, moved)
    }

    @Test fun iconsAtAWholeOffsetNeverMove() {
        val modes = """{"type":"tile","entity":"climate.hall","features":[{"type":"climate-hvac-modes"}]}"""
        val names = listOf("mdi:fire", "mdi:power")
        val whole = icons(laid(5800f, modes), names)
        assertEquals(2, whole.size)
        for (f in listOf(0.2f, 0.35f, 0.49f, -0.3f)) assertEquals("$f", whole, icons(laid(5800f + f, modes), names))
    }

    @Test fun fractionalCardModPaddingBottomKeepsExactCssOffsetAt15x() {
        // #3466 review: at 1.5x, `padding-bottom: 5px` is 7.5 device px in GeckoView (truncated to 7 in cssPaddingBottomPx).
        // For a 2-row tile (slot 180 px, containerMarginPx -0.5, feature 81 px, inset 20.85 px), exact icon top is
        // 180 + 0.5 - 7.5 - 81 + 20.85 = 112.85 (not 113.35), so f = +0.35 stays put and f = -0.4 moves up 1 px.
        val padded = NUMBER.replace(
            "\"type\":\"tile\"",
            "\"type\":\"tile\",\"card_mod\":{\"style\":\"ha-card { padding-bottom: 5px; }\"}",
        )
        val whole = icons(laid(5800f, padded))
        assertEquals("f = +0.35 stays at whole offset", whole, icons(laid(5800.35f, padded)))
        assertEquals("f = -0.4 rounds down 1 px", whole.map { it - 1f }, icons(laid(5799.6f, padded)))
    }

    @Test fun nonCappingMaxHeightAndNonExceedingMinHeightKeepExactStepIconOffset() {
        // #3482: a 2-row tile is 120 CSS px at 1.5x. Limits that cannot affect it (max-height: 300px, min-height: 80px)
        // keep the exact fractional shift at f = 0.2; limits that apply or aren't plain px fall back to the whole-top place.
        fun withStyle(style: String) = NUMBER.replace("\"type\":\"tile\"", "\"type\":\"tile\",\"card_mod\":{\"style\":\"ha-card { $style }\"}")
        val base = icons(laid(5800.2f, NUMBER))
        val whole = icons(laid(5800f, NUMBER))
        assertEquals("max-height: 300px on 120px tile keeps fractional shift", base, icons(laid(5800.2f, withStyle("max-height: 300px;"))))
        assertEquals("min-height: 80px on 120px tile keeps fractional shift", base, icons(laid(5800.2f, withStyle("min-height: 80px;"))))
        assertEquals("max-height: 100px caps 120px tile -> fallback", whole, icons(laid(5800.2f, withStyle("max-height: 100px;"))))
        assertEquals("non-literal max-height: 50% -> fallback", whole, icons(laid(5800.2f, withStyle("max-height: 50%;"))))
        assertEquals("min-height: 200px exceeds 120px tile -> fallback", whole, icons(laid(5800.2f, withStyle("min-height: 200px;"))))
        assertEquals("non-literal min-height: 50% -> fallback", whole, icons(laid(5800.2f, withStyle("min-height: 50%;"))))
    }

    @Test fun whereTheOffsetIsntKnownTheyStayAsTheyWere() {
        // At its content's height, beside the info, and in a Mushroom template card: no reading of GeckoView's to go by.
        for ((card, rows) in listOf(
            NUMBER to 0,
            NUMBER.replace("\"type\":\"tile\"", "\"type\":\"tile\",\"features_position\":\"inline\"") to 1,
            NUMBER.replace("\"type\":\"tile\"", "\"type\":\"custom:mushroom-template-card\",\"primary\":\"Level\"") to 2,
        )) assertEquals(card, icons(laid(5800f, card, rows)), icons(laid(5800.35f, card, rows)))
    }

    private fun area(top: Float, fields: String, heightCss: Float, ctx: VitroCardContext = testContext(activity, store, cardLayout = "grid")): Pair<AreaCardView, Laid2> {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"area","area":"lounge",$fields}"""))
        val card = AreaCardView(ctx, config)
        val above = Above(activity, top)
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply {
            addView(above, HaGridLayout.LayoutParams(1))
            addView(card, HaGridLayout.LayoutParams.slot(1, heightCss, dp, rowSpan = 2))
        }
        val pass = {
            grid.measure(MeasureSpec.makeMeasureSpec((498 * dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        }
        pass()
        return card to Laid2(above, pass)
    }

    private class Laid2(val above: Above, val pass: () -> Unit)

    /** Where the area's first control button and its icon are drawn under the card's top, device px. */
    private fun control(card: AreaCardView): Pair<Float, Float> {
        val icon = card.all().filterIsInstance<MdiIconView>().first { it.width == 30 && it.isShownIn(card) }
        fun top(v: View) = generateSequence(v) { it.parent as View }.takeWhile { it !== card }.sumOf { (it.top + it.translationY).toDouble() }.toFloat()
        return top(icon.parent as View) to top(icon)
    }

    @Test fun anAreasControlIconsSitWhereGeckoViewPutsThem() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"lounge","name":"Lounge"}]"""))
        val controls = """"features":[{"type":"area-controls","controls":["light.lamp","switch.fan"]}]"""
        // GeckoView's boxes (run 50898182920): the row starts at 99.5, 291.5 or 195.5 px, and the 20 px icon, on a line of
        // its own in the button, 17.95 px into it. Beside the info the button is 36 CSS px, and its icon at 316.95.
        for ((fields, height, want) in listOf(
            Triple(""""display_type":"compact",$controls""", 120f, 100f to 117f),
            Triple(controls, 248f, 292f to 309f),
            Triple(""""display_type":"compact","vertical":true,$controls""", 184f, 196f to 213f),
            Triple(""""features_position":"inline",$controls""", 248f, 304f to 317f),
        )) {
            assertEquals(fields, want, control(area(5800f, fields, height).first))
            // From the card's exact top: .45 + .2 rounds up, .45 - .3 doesn't.
            assertEquals(fields, if (want.second == 317f) 317f else want.second + 1, control(area(5800.2f, fields, height).first).second)
            assertEquals(fields, want.second, control(area(5799.7f, fields, height).first).second)
        }
        // A new fraction alone moves the icon, not the card.
        val (card, laid) = area(5800f, """"display_type":"compact",$controls""", 120f)
        laid.above.exact = 5800.2f
        laid.above.requestLayout()
        laid.pass()
        assertEquals(100f to 118f, control(card))
    }

    /** A theme whose body font is [family], as a theme's YAML sets it. */
    private fun themeIn(family: String) = testTheme(catalog = ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("Own", JSONObject().put("ha-font-family-body", family))), null), name = "Own")

    /** How far a 20 px `ha-icon` sits into a 63 px button on a 14 px medium line of [family], app units. */
    private fun insetAu(family: String) = SpecialRows.iconInsetAu(android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = VitroFonts.typeface(activity, 500, 14f, fontFamily = family)
        textSize = 14f * dp
    }, dp, 42f, iconCss = 20f)

    @Test fun anAreasControlIconsAreOnALineOfTheThemesFont() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"lounge","name":"Lounge"}]"""))
        val fields = """"display_type":"compact","features":[{"type":"area-controls","controls":["light.lamp","switch.fan"]}]"""
        // The row starts at 99.5 px.
        fun want(family: String) = Math.floor(99.5 + insetAu(family) / 40.0 + 0.5).toFloat()
        val own = "cursive"
        assertNotEquals("a font that puts the icon on another px", want(VitroFonts.HA_DEFAULT), want(own))
        fun icon(ctx: VitroCardContext) = control(area(5800f, fields, 120f, ctx).first).second
        assertEquals("the default's", want(VitroFonts.HA_DEFAULT), icon(testContext(activity, store, cardLayout = "grid")))
        assertEquals("a theme's own", want(own), icon(testContext(activity, store, theme = themeIn(own), cardLayout = "grid")))
        // `ha-control-button` sets the theme's font itself: a card's own (`ha-card { font-family }`) doesn't reach it.
        assertEquals("a card's own", want(VitroFonts.HA_DEFAULT), icon(testContext(VitroFontContext(activity, own), store, cardLayout = "grid")))
    }

    private fun atAWholeTopNothingMoves() {
        for (card in listOf(NUMBER, CLIMATE)) {
            val tile = laid(5800f, card).tile
            val icons = tile.all().filterIsInstance<MdiIconView>().filter { it.icon in STEPS && it.isShownIn(tile) }
            assertEquals(2, icons.size)
            for (icon in icons) {
                assertEquals(0f, icon.translationY)
                // CssCenterBox's own centering: where main draws it.
                val box = icon.parent as View
                assertEquals(Math.floorDiv(box.height - icon.height + 1, 2), icon.top)
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-mdpi") fun atAWholeTopNothingMovesAt1x() = atAWholeTopNothingMoves()
    @Test @Config(qualifiers = "w960dp-h480dp-land-tvdpi") fun atAWholeTopNothingMovesAtTvdpi() = atAWholeTopNothingMoves()
    @Test fun atAWholeTopNothingMovesAt1Point5x() = atAWholeTopNothingMoves()
    @Test @Config(qualifiers = "w960dp-h480dp-land-xhdpi") fun atAWholeTopNothingMovesAt2x() = atAWholeTopNothingMoves()
    @Test @Config(qualifiers = "w960dp-h480dp-land-420dpi") fun atAWholeTopNothingMovesAt420dpi() = atAWholeTopNothingMoves()

    private companion object {
        val STEPS = listOf("mdi:minus", "mdi:plus")
        const val NUMBER = """{"type":"tile","entity":"number.level","features":[{"type":"numeric-input","style":"buttons"}]}"""
        const val CLIMATE = """{"type":"tile","entity":"climate.hall","features":[{"type":"target-temperature"}]}"""
    }
}
