/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CardFeaturesBox
import dev.glassworks.engine.vitro.cards.DateTimeFields
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactTextBlock
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.dashboardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

/** A card's own CSS sizes add up before they're rounded (#3493): cut one by one, each lost up to a px at 1.33x and 2.625x. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UncutCardSizesTest {
    private val page by lazy { dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null) }
    private val dp get() = page.resources.displayMetrics.density

    private fun <V : View> V.at(widthCss: Float): V = apply {
        measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).roundToInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** 32, a 64 px icon, 16, a 32 px line, 16, a 22.4 px line, 16, a 40 px button and 32. */
    private fun emptyState() {
        val card = EmptyStateCardView(testContext(page), LovelaceParser.parseCard(JSONObject(
            """{"type": "empty-state", "content_only": true, "icon": "mdi:home", "title": "Welcome", "content": "Nothing here", "buttons": [{"text": "Edit"}]}""")))
        card.at(324f)
        assertEquals("$dp", 270.4f * dp, card.exactHeightPx - card.paddingTop - card.paddingBottom, 0.05f)
        assertEquals("$dp", 270.4f * dp, (card.height - card.paddingTop - card.paddingBottom).toFloat(), 1f)
        // Its rows are in the middle: where they are on their own, and half of what a cell has over it further down.
        val column = card.getChildAt(0) as ViewGroup
        fun rows(what: String, down: Int) {
            for ((i, css) in listOf(32f, 112f, 160f, 198.4f).withIndex()) assertEquals("$dp, $what, row $i", card.paddingTop + css * dp + down, column.top + column.getChildAt(i).top.toFloat(), 1f)
        }
        rows("alone", 0)
        val own = card.height
        card.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(own + 40, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        rows("in a cell", 20)
    }

    private class Fixed(context: Context, private val px: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = px
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), px.roundToInt())
    }

    /** Five rows of 56 px and the 8 px between them: every row starts and ends where GeckoView draws it. */
    private fun gridRows() {
        val gap = (8 * dp).toInt()
        val grid = GridCardLayout(page, 2, gap, square = false).apply {
            gapLostPx = 8 * dp - gap
            repeat(10) { addView(Fixed(page, 56 * dp)) }
        }.at(324f)
        assertEquals("$dp", 312 * dp, grid.exactHeightPx, 0.05f)
        assertEquals("$dp", (312 * dp).roundToInt(), grid.height)
        assertEquals("$dp", (0..4).map { ExactOrigin.roundHalfUp(64.0 * it * dp) }, (0..4).map { grid.getChildAt(2 * it).top })
        assertEquals("$dp", ExactOrigin.roundHalfUp((grid.width + 8.0 * dp) / 2), grid.getChildAt(1).left)
    }

    /** The 1 px line under each text field: 2 or 3 device px at 2.625x, by where its row falls. Rows of 64 px and 8 between them, 16 px in. */
    private fun fieldLines() {
        val store = EntityStore().apply {
            repeat(6) { putLocal(EntityState("input_text.t$it", "Text", mapOf("friendly_name" to "Name", "min" to 0, "max" to 100, "mode" to "text"))) }
        }
        lines(card(store, "input_text.t"), listOf((250 * dp).toInt()))
    }

    /** The same under a row's date and the hour and minute beside it. */
    private fun dateLines() {
        val store = EntityStore().apply {
            repeat(6) { putLocal(EntityState("input_datetime.t$it", "2026-11-12 10:08:00", mapOf("friendly_name" to "Name", "has_date" to true, "has_time" to true, "year" to 2026, "month" to 11, "day" to 12, "hour" to 10, "minute" to 8, "second" to 0))) }
        }
        val card = card(store, "input_datetime.t")
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
        val fields = all(card).filterIsInstance<DateTimeFields>()
        assertEquals(6, fields.size)
        lines(card, listOf(fields[0].date, fields[0].time).map { Rect(0, 0, it.width, it.height).also { r -> card.offsetDescendantRectToMyCoords(it, r) }.left + (12 * dp).toInt() })
    }

    private fun card(store: EntityStore, id: String): EntitiesCardView {
        val rows = (0 until 6).joinToString { "\"$id$it\"" }
        return EntitiesCardView(testContext(page, store), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [$rows]}"""))).at(400f)
    }

    private fun lines(card: View, across: List<Int>) {
        val picture = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
        for (x in across) for (i in 0 until 6) {
            val from = card.paddingTop + (16.0 + 72 * i) * dp
            val top = ExactOrigin.roundHalfUp(from + 55 * dp)
            val end = ExactOrigin.roundHalfUp(from + 56 * dp)
            val line = picture.getPixel(x, top)
            assertEquals("$dp, line $i at $x", List(end - top) { line }, (top until end).map { picture.getPixel(x, it) })
            assertNotEquals("$dp, over line $i at $x", line, picture.getPixel(x, top - 1))
            assertNotEquals("$dp, under line $i at $x", line, picture.getPixel(x, end))
        }
    }

    /** Under a thermostat's dial: a 42 px row, a hidden one's gap, another row and 12 under it, 12 px apart. */
    private fun features() {
        val rows = List(3) { View(page) }
        rows[1].visibility = View.GONE
        val box = CardFeaturesBox(testContext(page), rows).at(324f)
        assertEquals("$dp", (120 * dp).roundToInt(), box.height)
        assertEquals("$dp", listOf(0f, 66f).map { (it * dp).roundToInt() to ((it + 42) * dp).roundToInt() }, listOf(rows[0], rows[2]).map { it.top to it.bottom })
    }

    /** 16, a 22.4 px name, the 56 px badge, a 22.4 px state, 12 and 4. A stack keeps its fractions only past a card that reports its own. */
    private fun glance() {
        val store = EntityStore().apply { putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Fan"))) }
        for ((title, css) in listOf("" to 132.8f, """"title": "Rooms", """ to 189.6f)) {
            val card = GlanceCardView(testContext(page, store), LovelaceParser.parseCard(JSONObject("""{"type": "glance", $title"entities": ["switch.a"]}"""))).at(324f)
            assertEquals("$dp $title", css * dp + card.paddingTop + card.paddingBottom, card.exactHeightPx, 0.05f)
            assertEquals("$dp $title", card.exactHeightPx.toDouble(), ExactHeight.of(card, card.measuredHeight), 0.01)
        }
    }

    /** A stack's title on one line and on more: 24, 28.8 a line and 16. */
    private fun titles() {
        for (width in listOf(324f, 150f)) {
            val text = cssBlockText(testContext(page), 24f, Color.WHITE).apply {
                text = "Layout child"
                testContext(page).let { setPadding(it.px(16f), it.px(24f), it.px(16f), it.px(16f)); lineBox(it, this, 24f, 1.2f, gecko = true) }
            }
            val block = ExactTextBlock(page, text, 24f, 16f).at(width)
            assertEquals("$dp at $width", (40 + 28.8f * text.lineCount) * dp, block.exactHeightPx, 0.05f)
            assertEquals("$dp at $width", block.exactHeightPx.toDouble(), ExactHeight.of(block, block.measuredHeight), 0.01)
        }
    }

    private fun sizes() {
        titles()
        glance()
        features()
        fieldLines()
        dateLines()
        emptyState()
        gridRows()
    }

    @Test @Config(qualifiers = "mdpi") fun at1() = sizes()
    @Test @Config(qualifiers = "tvdpi") fun at133() = sizes()
    @Test @Config(qualifiers = "hdpi") fun at15() = sizes()
    @Test @Config(qualifiers = "xhdpi") fun at2() = sizes()
    @Test @Config(qualifiers = "420dpi") fun at2625() = sizes()
}
