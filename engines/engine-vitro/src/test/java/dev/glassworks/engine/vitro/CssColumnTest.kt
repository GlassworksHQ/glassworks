/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.hebrewLine
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.math.floor

/** Rows of a card at densities where a CSS size is no whole number of device px ([CssColumn], #3493). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class CssColumnTest {
    private lateinit var activity: Activity
    private val store = EntityStore()

    private fun at(dpi: Int): VitroCardContext {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(dpi / 160f, activity.resources.displayMetrics.density, 0.001f)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun halfUp(px: Double) = floor(px + 0.5).toInt()
    private fun View.lay(width: Int, height: Int = 0) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, if (height > 0) MeasureSpec.EXACTLY else MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }

    @Test fun oppositeRoundingErrorsCancelInTheHeightButStillShiftTheRows() {
        val ctx = at(200)
        val column = CssColumn(activity)
        val controls = View(activity)
        column.addView(View(activity), ctx.cssRow(MATCH_PARENT, 50f))
        column.addView(controls, ctx.cssRow(MATCH_PARENT, 42f))
        column.lay(405)
        assertEquals(63, controls.top)
        // The 1 CSS px border loses a quarter pixel on both sides. Only the bottom padding gives it back.
        column.around(-0.25f, 0, 0, lostBottom = 0.5f)
        column.lay(405)
        assertEquals(115, column.height)
        assertEquals(62, controls.top)
        column.around(-0.25f, 0, 0, lostTop = 0.5f)
        column.lay(405)
        assertEquals(63, controls.top)
    }

    /** A table's rows, as long as the energy sources': 14 of 52 px under one of 56. */
    @Test fun rowsAddUpUncutAndTouchEachOther() {
        for (dpi in listOf(160, 213, 240, 320, 420, 480)) {
            val ctx = at(dpi)
            val column = CssColumn(activity)
            val sizes = listOf(56f) + List(14) { 52f }
            for (h in sizes) column.addView(View(activity).apply { minimumHeight = ctx.px(h) }, ctx.cssRow(MATCH_PARENT, h, least = true))
            column.lay(300)
            var css = 0.0
            for ((i, h) in sizes.withIndex()) {
                val row = column.getChildAt(i)
                assertEquals("$dpi dpi: row $i starts", halfUp(css * ctx.dp), row.top)
                css += h
                assertEquals("$dpi dpi: and ends where the next begins", halfUp(css * ctx.dp), row.bottom)
            }
            assertEquals("$dpi dpi: as high as they are", halfUp(css * ctx.dp), column.height)
        }
    }

    /** Where no size has a fraction it lays out as the LinearLayout it was: 1x and 2x, and 1.5x for even sizes. */
    @Test fun withoutFractionsItsAPlainLinearLayout() {
        for (dpi in listOf(160, 240, 320)) {
            val ctx = at(dpi)
            fun fill(column: LinearLayout, row: (Float, Float) -> LinearLayout.LayoutParams) = column.apply {
                for ((h, gap) in listOf(56f to 0f, 42f to 12f, 42f to 12f, 32f to 8f)) addView(View(activity), row(h, gap))
                addView(View(activity).apply { minimumHeight = 37 }, LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val css = fill(CssColumn(activity).apply { cssPadding(ctx, 0, 12f, 0, 16f) }) { h, gap -> ctx.cssRow(MATCH_PARENT, h, bottom = gap) }
            val plain = fill(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ctx.px(12f), 0, ctx.px(16f)) }) { h, gap ->
                LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(h)).apply { bottomMargin = ctx.px(gap) }
            }
            fun places(v: ViewGroup) = (0 until v.childCount).map { v.getChildAt(it).run { listOf(top, bottom) } } + listOf(listOf(v.height))
            css.lay(300); plain.lay(300)
            assertEquals("$dpi dpi", places(plain), places(css))
        }
    }

    /** In a slot of fixed height the row with a weight takes the room that's left, and the last row ends at the slot's end. */
    @Test fun inAFixedSlotTheLastRowEndsWithIt() {
        for (dpi in listOf(213, 420)) {
            val ctx = at(dpi)
            val column = CssColumn(activity)
            column.addView(View(activity).apply { minimumHeight = ctx.px(56f) }, ctx.cssRow(MATCH_PARENT, 56f, least = true).apply { weight = 1f })
            repeat(3) { column.addView(View(activity), ctx.cssRow(MATCH_PARENT, 42f, bottom = 12f)) }
            val slot = halfUp((56 + 3 * 54 + 20) * ctx.dp.toDouble())
            column.lay(300, slot)
            for (i in 1..3) assertEquals("$dpi dpi: feature $i", (slot - (54 * (4 - i)) * ctx.dp).toDouble(), column.getChildAt(i).top.toDouble(), 0.51)
            assertEquals("$dpi dpi", slot, column.height)
        }
    }

    /**
     * Where each part of a card is at 1x, in CSS px, is where it is at every density, but for its border, which GeckoView cuts to
     * whole px (2 for 2.625), and the px each edge is rounded to. [slack]: a text's own height is whole px at each density.
     */
    private fun sameAtEveryDensity(slack: Double, build: (VitroCardContext) -> View, parts: (View) -> List<View>) {
        lateinit var exact: () -> Float
        fun places(dpi: Int): Pair<Float, List<Pair<Int, Int>>> {
            val ctx = at(dpi)
            val card = build(ctx)
            activity.setContentView(card, ViewGroup.LayoutParams((324 * ctx.dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            ShadowLooper.idleMainLooper()
            exact = { (card as ExactHeight).exactHeightPx }
            val from = IntArray(2).also(card::getLocationInWindow)[1]
            return ctx.dp to listOf(0 to card.height) + parts(card).map { v -> (IntArray(2).also(v::getLocationInWindow)[1] - from).let { it to it + v.height } }
        }
        val (_, css) = places(160)
        assertTrue("$css", css.size > 3)
        for (dpi in listOf(213, 420)) {
            val (dp, px) = places(dpi)
            assertEquals("$dpi dpi: the card is as high as it says", exact(), px[0].second.toFloat(), 0.51f)
            for ((i, p) in px.withIndex()) {
                assertTrue("$dpi dpi: part $i from ${p.first}, ${css[i].first * dp} in CSS", abs(p.first - css[i].first * dp) <= slack)
                assertTrue("$dpi dpi: part $i to ${p.second}, ${css[i].second * dp} in CSS", abs(p.second - css[i].second * dp) <= slack)
            }
        }
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun theAlarmPanelsKeysAndButtons() {
        store.putLocal(EntityState("alarm_control_panel.home", "disarmed", mapOf("friendly_name" to "Home", "code_format" to "number", "supported_features" to 3)))
        sameAtEveryDensity(1.76, { AlarmPanelCardView(it, LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.home", "states": ["arm_home", "arm_away", "arm_night"]}"""))) }) { card ->
            all(card).filter { it.isClickable && it.isShown && it.contentDescription?.length == 1 }.also { assertEquals(10, it.size) }
        }
    }

    @Test fun aTilesFeatures() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness"))))
        // Alone and with one feature too: a tile's border takes part of a px off its column.
        for (count in 0..1) for (dpi in listOf(160, 213, 240, 320, 420, 480)) {
            val ctx = at(dpi)
            val one = List(count) { """{"type": "light-brightness"}""" }.joinToString()
            val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.desk", "features": [$one]}""")))
            tile.lay((324 * ctx.dp).toInt())
            assertEquals("$dpi dpi, $count features", halfUp(tile.exactHeightPx.toDouble()), tile.measuredHeight)
        }
        val features = List(6) { """{"type": "light-brightness"}""" }.joinToString()
        sameAtEveryDensity(1.76, { TileCardView(it, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.desk", "features": [$features]}"""))) }) { card ->
            (all(card).first { it is CssColumn } as ViewGroup).let { c -> (1 until c.childCount).map(c::getChildAt) }.also { assertEquals(6, it.size) }
        }
    }

    /** An entities card: 16 px round rows of 40 px, 8 px apart, and two of them in a stack, 8 px apart too. */
    @Test fun anEntitiesCardsRowsAndAStacksGap() {
        for (name in listOf("a", "b", "c")) store.putLocal(EntityState("switch.$name", "on", mapOf("friendly_name" to name)))
        val card = """{"type": "entities", "entities": ["switch.a", "switch.b", "switch.c"]}"""
        for (dpi in listOf(160, 213, 240, 320, 420, 480)) {
            val ctx = at(dpi)
            val one = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject(card)))
            one.lay((324 * ctx.dp).toInt())
            val own = (16 + 3 * 40 + 2 * 8 + 16) * ctx.dp
            val border = one.exactHeightPx - own
            assertTrue("$dpi dpi: ${one.exactHeightPx} for $own and its border", border >= 0f && border <= 2 * ctx.dp + 0.01f)
            val stack = ExactStackColumn(activity).apply {
                dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(0, ctx.px(8f)) }
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
                gapLostPx = 8f * ctx.dp - ctx.px(8f)
            }
            repeat(4) { stack.addView(EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject(card))), LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            stack.lay((324 * ctx.dp).toInt())
            val each = one.exactHeightPx + 8 * ctx.dp
            for (i in 0..3) assertEquals("$dpi dpi: card $i", (i * each).toDouble(), stack.getChildAt(i).top.toDouble(), 0.51)
            assertEquals("$dpi dpi: the stack", 4 * each - 8 * ctx.dp, stack.exactHeightPx, 0.02f)
        }
    }

    /** stack-in-card's own gap, uncut as a vertical stack's: each further card adds its height and 8 CSS px. */
    @Test fun aStackInCardsGap() {
        store.putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "a")))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val ctx = at(dpi)
            fun stack(count: Int): StackInCardView {
                val cards = List(count) { """{"type": "entities", "entities": ["switch.a"]}""" }.joinToString()
                return StackInCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:stack-in-card", "cards": [$cards]}""")), { EntitiesCardView(ctx, it) })
                    .apply { lay((324 * ctx.dp).toInt()) }
            }
            val card = (stack(1).children[0] as ExactHeight).exactHeightPx
            assertEquals("$dpi dpi", 3 * (card + 8 * ctx.dp), stack(4).exactHeightPx - stack(1).exactHeightPx, 0.02f)
        }
    }

    /** A dropdown's label and value sit in a `<button>`, whose lines are the font's normal ones: closer than at 1.4. */
    @Test fun aDropdownsLinesAreAButtons() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "supported_features" to 4, "effect" to "rainbow", "effect_list" to listOf("rainbow"))))
        val ctx = at(320)
        val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.desk", "features": [{"type": "light-effect"}]}""")))
        tile.lay((324 * ctx.dp).toInt())
        val lines = all(tile).filterIsInstance<TextView>().filter { it.text.toString() in listOf("Effect", "rainbow") }
        assertEquals(2, lines.size)
        for (tv in lines) {
            val fm = tv.paint.fontMetrics
            assertEquals("${tv.text}", CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize, tv.typeface)[0].toInt(), tv.height)
        }
    }

    /** A plain tile in a section's slot: its info row fills it to the px, so its name and state stay in its middle. */
    @Test fun aPlainTilesRowFillsItsSlot() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        for (dpi in listOf(160, 213, 240, 320, 420, 480)) {
            val ctx = at(dpi)
            val tile = TileCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.desk"}""")))
            tile.lay((324 * ctx.dp).toInt(), halfUp(56.0 * ctx.dp))
            val column = all(tile).first { it is CssColumn } as ViewGroup
            val row = column.getChildAt(0)
            assertEquals("$dpi dpi", listOf(0, column.height), listOf(row.top, row.bottom))
        }
    }

    /** More Info's menu: its label is 12 px over a value and inherits 10 pt from the button alone, and each has its own line, also when it goes back. */
    @Test fun aMenusLabelTakesTheLineOfItsSizeEachTime() {
        for (dpi in listOf(160, 240, 320, 420)) {
            val menu = HaControlSelectMenu(at(dpi), "mdi:fan", "Fan mode")
            val (label, value) = all(menu).filterIsInstance<TextView>()
            fun line(sizeCss: Float): Int {
                val fm = android.text.TextPaint(label.paint).apply { textSize = sizeCss * dpi / 160f }.fontMetrics
                return CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, sizeCss * dpi / 160f, label.typeface)[0].toInt()
            }
            val options = listOf("auto" to "Auto")
            fun heights() = listOf(label.layoutParams.height, value.layoutParams.height)
            for ((picked, own) in listOf("auto" to 12f, null to (40f / 3f), "auto" to 12f)) {
                menu.bind(options, picked, true)
                menu.setLabel("Fan mode")
                assertEquals("$dpi dpi, $picked", listOf(line(own), line(14f)), heights())
            }
        }
    }

    /** A Hebrew option in an English More Info: both lines are as high as their fonts make them, nothing of them is cut, and Latin letters after it have their own again. */
    @Test fun aMenusLinesHaveRoomForHebrewOnAnEnglishPage() {
        val hebrew = "\u05D8\u05DC\u05D5\u05D5\u05D9\u05D6\u05D9\u05D4"
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            val ctx = at(dpi)
            val menu = HaControlSelectMenu(ctx, "mdi:fan", "Fan mode")
            activity.setContentView(menu, ViewGroup.LayoutParams(ctx.px(160f), ctx.px(48f)))
            val (label, value) = all(menu).filterIsInstance<TextView>()
            val options = listOf("he" to hebrew, "en" to "Auto")
            fun bind(picked: String, name: String): List<Int> {
                menu.bind(options, picked, true)
                menu.setLabel(name)
                ShadowLooper.idleMainLooper()
                menu.measure(MeasureSpec.makeMeasureSpec(ctx.px(160f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(48f), MeasureSpec.EXACTLY))
                menu.layout(0, 0, menu.measuredWidth, menu.measuredHeight)
                return listOf(label.height, value.height, label.top + label.drawnBaseline, value.top + value.drawnBaseline)
            }
            val latin = bind("en", "Fan mode")
            val both = bind("he", hebrew)
            // HA's `<button>`: Noto Sans Hebrew's ascent and descent, each rounded out (30 and 26 px at 1.5x).
            assertEquals("$dpi dpi", listOf(label, value).map { hebrewLine(hebrew, it.textSize)!!.sum() }, both.take(2))
            for (tv in listOf(label, value)) {
                val (above, below) = hebrewLine(hebrew, tv.textSize)!!
                assertTrue("$dpi dpi: over the letters", tv.drawnBaseline >= above)
                assertTrue("$dpi dpi: under them", tv.height - tv.drawnBaseline >= below)
            }
            assertEquals("$dpi dpi: Latin again, on the baselines of a fresh menu", latin, bind("en", "Fan mode"))
        }
    }
}
