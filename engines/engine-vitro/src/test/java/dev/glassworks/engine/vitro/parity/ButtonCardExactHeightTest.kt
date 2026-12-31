/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.VerticalStackInCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testTheme
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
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

/**
 * What a button-card reports as its exact height (#3500), by GeckoView's arithmetic at 1.5x: a 16.8 px line is 33 device
 * px, 4% of a width is floored to an app unit, a 1 px border is 1 device px. One it can't tell is NaN, never a guess.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class ButtonCardExactHeightTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val ctx = testContext(activity, EntityStore(), theme = testTheme(), cardLayout = "grid")

    private fun button(json: String) = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject(json).put("type", "custom:button-card")))

    private fun View.pass(px: Int) {
        ShadowLooper.idleMainLooper()
        measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** In a cell whose exact width is known. */
    private fun <T : View> T.inCell(px: Int): T = also {
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(it, HaGridLayout.LayoutParams(1)) }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(px, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        repeat(3) { grid.pass(px) }
    }

    private fun exact(card: View) = ExactHeight.of(card, card.measuredHeight)

    private fun text(card: View, what: String) = ParityViews.all(card).filterIsInstance<TextView>().first { it.text.toString() == what }

    @Test fun aStretchedButtonKeepsItsHeightWhenOnlyItsNeighborAsksAgain() {
        var beside: Block? = null
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:vertical-stack-in-card","horizontal":true,"cards":[
            {"type":"custom:button-card","icon":"mdi:home","show_name":false,"size":"24px","styles":{"card":[{"padding":"5.1px 0"}]}},
            {"type":"custom:button-card","section_mode":true,"icon":"mdi:home","show_name":false,"size":"24px","styles":{"card":[{"padding":"5.1px 0"}]}},
            {"type":"tile","entity":"light.a"}]}"""))
        val row = VerticalStackInCardView(ctx, config) { c ->
            if (c.type == "tile") Block(activity, 60.4f).also { beside = it } else CustomButtonCardView(ctx, c)
        }.inCell(486)
        // 36 px of icon and 15.3 of padding, stretched to 60.
        val (button, slot) = row.children.filterIsInstance<CustomButtonCardView>()
        assertEquals(listOf(60, 60), listOf(button.height, slot.height))
        val before = exact(row)
        assertEquals(62.4, before, 0.01)
        repeat(3) {
            beside!!.requestLayout()
            (row.parent as View).pass(486)
            assertEquals("pass $it", before, exact(row), 0.0)
        }
        assertTrue("a section's slot decides its height: ${exact(slot)}", exact(slot).isNaN())
    }

    @Test fun everyLineOfAWrappedTextIsGeckoViewsLine() {
        val card = button("""{"show_icon":false,"name":"Living Room","styles":{"card":[{"padding":"0"}],"name":[{"white-space":"normal"}]}}""").inCell(120)
        val name = text(card, "Living Room")
        assertEquals(2, name.lineCount)
        assertEquals("the second baseline is a line under the first", 33, name.layout.getLineBaseline(1) - name.layout.getLineBaseline(0))
        assertEquals(68, card.measuredHeight)
        assertEquals(68.0, exact(card), 0.01)
        val one = button("""{"show_icon":false,"name":"Living Room","styles":{"card":[{"padding":"0"}],"name":[{"white-space":"normal"}]}}""").inCell(486)
        assertEquals(35.0, exact(one), 0.01)
    }

    /** Lines of 1.5 x 16.8 px are 37.8 device px, stacked unrounded: three are 113.4. */
    @Test fun aLineHeightOfItsOwnIsExact() {
        fun card(name: String, more: String) = button("""{"show_icon":false,"name":"$name","styles":{"card":[{"padding":"0"}],"name":[{"line-height":"1.5"}$more]}}""").inCell(120)
        val one = card("Lamp", "")
        assertEquals(40, one.measuredHeight)
        assertEquals(39.8, exact(one), 0.02)
        assertEquals("with paddings of 3.1 px", 49.1, exact(card("Lamp", """,{"padding":"3.1px 0"}""")), 0.02)
        val three = card("Living Room Lamp", """,{"white-space":"normal"}""")
        assertEquals(3, text(three, "Living Room Lamp").lineCount)
        assertEquals(115.4, exact(three), 0.02)
        assertEquals(115, three.measuredHeight)
    }

    /** 5 lines of 1.8 x 14 px at 440 dpi are 346.5 device px, and in Floats a hair less. */
    @Test @Config(qualifiers = "440dpi") fun linesThatEndAtHalfAPxAreExact() = halfAPx("A\\nB\\nC\\nD\\nE", 5, 346.5)

    @Test @Config(qualifiers = "200dpi") fun oneLineThatEndsAtHalfAPxIsExact() = halfAPx("Lamp", 1, 31.5)

    private fun halfAPx(name: String, lines: Int, height: Double) {
        val card = button("""{"show_icon":false,"name":"$name","styles":{"card":[{"padding":"0"},{"border":"none"}],"name":[{"font-size":"14px"},{"line-height":"1.8"},{"white-space":"pre-line"}]}}""").inCell(486)
        assertEquals(lines, text(card, name.replace("\\n", "\n")).lineCount)
        assertEquals(height, exact(card), 0.02)
        assertEquals(kotlin.math.ceil(height).toInt(), card.measuredHeight)
    }

    /** The paddings over and under a cell are rounded together: 7.5 and 7.5 device px are 15, not 8 and 8. */
    @Test fun aCellsPaddingsAreRoundedOnce() {
        for (cell in listOf("""{"height":"30px"}""", """{"height":"60px"},{"max-height":"30px"}""", """{"height":"30px"},{"max-height":"100%"}""")) {
            val card = button("""{"icon":"mdi:home","name":"Lamp","styles":{"card":[{"padding":"0"}],"img_cell":[$cell,{"padding":"5px 0"}]}}""").inCell(486)
            // 45 px of cell, 15 of paddings, a 33 px line and 2 of border.
            assertEquals(cell, 95, card.measuredHeight)
            assertEquals(cell, 95.0, exact(card), 0.01)
        }
        val limited = button("""{"icon":"mdi:home","name":"Lamp","styles":{"card":[{"padding":"0"}],"img_cell":[{"max-height":"30.2px"}]}}""").inCell(486)
        assertEquals("a square icon cut off at 30.2 px", 80.3, exact(limited), 0.02)
    }

    @Test fun anEmptyCustomFieldIsOnlyItsPadding() {
        // button-card draws `<div id="a" class="ellipsis"></div>`: no line in it. A blank one collapses (`white-space: nowrap`).
        for ((value, style) in listOf("" to "", " " to "", "" to ""","custom_fields":{"a":[{"line-height":"40px"}]}""")) {
            val card = button("""{"show_icon":false,"name":"Lamp","custom_fields":{"a":"$value"},"styles":{"card":[{"padding":"0"}]$style}}""").inCell(486)
            assertEquals("\"$value\"$style", 35, card.measuredHeight)
            assertEquals("\"$value\"$style", 35.0, exact(card), 0.01)
        }
        val padded = button("""{"show_icon":false,"name":"Lamp","custom_fields":{"a":""},"styles":{"card":[{"padding":"0"}],"custom_fields":{"a":[{"padding":"3.1px 0"}]}}}""").inCell(486)
        assertEquals(44.3, exact(padded), 0.01)
    }

    @Test fun eachSideOfTheBorderCountsAsItIs() {
        fun card(width: String, more: String) = button("""{$more,"card_mod":{"style":"ha-card { border-width: $width }"}}""").inCell(504)
        // 40.3 px of padding, a 33 px line and 1 of border.
        val named = card("0 0 1px 0", """"show_icon":false,"name":"Lamp"""")
        assertEquals(74, named.measuredHeight)
        assertEquals(74.3, exact(named), 0.01)
        // The icon is 40% of the whole 504 px, 201.6, under 2 px of border; between two sides of 1 px, 40% of 502 floored to an app unit.
        assertEquals(243.9, exact(card("1px 0", """"icon":"mdi:home","show_name":false""")), 0.02)
        assertEquals(241.075, exact(card("0 1px", """"icon":"mdi:home","show_name":false""")), 0.02)
    }

    @Test fun aBlankCardIsAsTallAsItsPadding() {
        for ((padding, height) in listOf("0" to 0f, "5.1px 0" to 15.3f)) {
            val card = button("""{"color_type":"blank-card","styles":{"card":[{"padding":"$padding"}]}}""")
            val under = Block(activity, 20f)
            val column = ExactStackColumn(activity)
            for (v in listOf(Block(activity, 10.4f), card, under)) column.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            column.inCell(486)
            assertEquals("padding $padding", height.toDouble(), exact(card), 0.01)
            assertEquals("the run goes on", 30.4 + height, column.exactHeightPx.toDouble(), 0.01)
            assertEquals("padding $padding", Math.round(10.4f + height), under.top)
        }
        assertEquals(60.75, exact(button("""{"color_type":"blank-card","styles":{"card":[{"height":"40.5px"}]}}""").inCell(486)), 0.01)
    }

    @Test fun aHeightThatFollowsAWidthNobodyKnowsIsNotExact() {
        // A masonry column's width is rounded down to a px: up to one short.
        fun loose(json: String) = button(json).also { v -> FrameLayout(activity).apply { addView(v) }.pass(486) }
        val flat = """"styles":{"card":[{"padding":"3.1px 0"}]}"""
        for (json in listOf("""{"icon":"mdi:home","show_name":false}""", """{"icon":"mdi:home","show_name":false,$flat}""", """{"icon":"mdi:home","aspect_ratio":"3/1"}""",
            """{"icon":"mdi:home","show_name":false,"size":"24px"}""")) assertTrue(json, exact(loose(json)).isNaN())
        assertEquals("an icon of its own size", 47.3, exact(loose("""{"icon":"mdi:home","show_name":false,"size":"24px",$flat}""")), 0.01)
        assertEquals("a line", 44.3, exact(loose("""{"show_icon":false,"name":"Lamp",$flat}""")), 0.01)
        assertEquals("a height of its own", 60.75, exact(loose("""{"icon":"mdi:home","styles":{"card":[{"height":"40.5px"}]}}""")), 0.01)
    }

    @Test fun aButtonInABorderedStackIsExactFromItsFirstMeasure() {
        // Nothing asks for a second one. 484 of the stack's 486 px: 4% is 19.35 over and under a 33 px line.
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:vertical-stack-in-card","cards":[{"type":"custom:button-card","show_icon":false,"name":"Lamp"}]}"""))
        val stack = VerticalStackInCardView(ctx, config) { c -> CustomButtonCardView(ctx, c) }
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(stack, HaGridLayout.LayoutParams(1)) }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        grid.pass(486)
        assertEquals(71.7, exact(stack.children.single()), 0.01)
        assertEquals(73.7, exact(stack), 0.01)
    }

    @Test fun aRowsShareIsOfTheExactWidthRoundIt() {
        // A third of 1024 px is 341.333, which a masonry column tells its cards (#4446): 4% and 40% of the row's share of it.
        val json = """{"icon":"mdi:home","name":"Lamp"}"""
        fun row(vararg cards: View) = HorizontalStackRow(activity, 8).apply { cards.forEach(::addView) }
        fun stack(vararg cards: View) = ExactStackColumn(activity).apply { for (c in cards) addView(c, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        fun masonry(card: View) = MasonryColumnsLayout(activity) { 1000 }.apply { for (v in listOf(card, View(activity), View(activity))) addView(stack(v)) }
        for (n in 1..2) {
            val buttons = List(n) { button(json) }
            val row = row().apply { for (b in buttons) addView(stack(b)) }
            masonry(row).pass(1024)
            assertEquals(341, row.width)
            for (b in buttons) {
                val share = (1024.0 / 3 - 8 * (n - 1)) / n
                assertEquals("the row's share", share.toFloat(), ((b.parent as View).layoutParams as CarrierParams).exactWidthPx, 1e-3f)
                assertEquals("$n in a masonry column", 0.08 * share + 2 + 0.4 * (share - 2) + 33, exact(b), 0.06)
            }
        }
        // A `grid` card's columns are its own: a third of 486 px less two gaps, laid out in whole px.
        val inGrid = button(json)
        GridCardLayout(activity, 3, 12, false).apply { for (v in listOf(row(inGrid), View(activity), View(activity))) addView(v) }.inCell(487)
        assertTrue("in a grid card: ${exact(inGrid)}", exact(inGrid).isNaN())
        // In a section's cell the shares are exact, a row in a row's too: 4% and 40% of 239 px and of 115.5.
        val (one, two) = button(json) to button(json)
        row(row(one, View(activity)), two).inCell(486)
        assertEquals(2 * 9.55 + 2 + 94.8 + 33, exact(two), 0.06)
        assertEquals(2 * 4.6 + 2 + 45.4 + 33, exact(one), 0.06)
    }

    @Test fun whatVitroDoesntDrawAsHaIsNotExact() {
        fun card(more: String) = exact(button("""{"show_icon":false,"name":"Lamp",$more}""").inCell(486))
        for (name in listOf("""{"margin-top":"5%"}""", """{"padding":"5% 0"}""")) assertTrue(name, card(""""styles":{"name":[$name]}""").isNaN())
        assertEquals("7.1.1 returns the blank card before its ratio's box", 0.0, exact(button("""{"color_type":"blank-card","aspect_ratio":"3/1"}""").inCell(486)), 0.01)
        // `pre-line` collapses blanks, not a new line.
        val style = """"styles":{"card":[{"padding":"0"}],"custom_fields":{"a":[{"white-space":"pre-line"}]}}"""
        assertEquals(35.0, card(""""custom_fields":{"a":"  "},$style"""), 0.01)
        assertTrue("a new line keeps its line", card(""""custom_fields":{"a":" \n "},$style""").let { it.isNaN() || it > 60 })
    }

    @Test fun aPictureInACellOfUnknownWidthIsNotExact() {
        val card = button("""{"show_name":false,"show_entity_picture":true,"entity_picture":"/local/none.png","size":"100%","styles":{"card":[{"padding":"0"}],"img_cell":[{"max-width":"50.5px"}]}}""").inCell(486)
        val cell = ParityViews.all(card).first { it is dev.glassworks.engine.vitro.cards.ButtonGridLayout.NaturalHeight } as dev.glassworks.engine.vitro.cards.ButtonGridLayout.NaturalHeight
        assertTrue("its cell's: ${cell.exactNaturalHeight(Float.NaN, Float.NaN)}", cell.exactNaturalHeight(Float.NaN, Float.NaN).isNaN())
        assertTrue(exact(card).isNaN())
    }

    private class Block(activity: Activity, override val exactHeightPx: Float) : View(activity), ExactHeight {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w),
            if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else Math.round(exactHeightPx))
    }
}
