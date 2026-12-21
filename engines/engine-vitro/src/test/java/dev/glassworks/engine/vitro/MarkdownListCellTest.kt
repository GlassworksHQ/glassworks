/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdBox
import dev.glassworks.engine.vitro.cards.MdStyle
import dev.glassworks.engine.vitro.cards.MdTableView
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownListCellTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(widthCss: Int): MarkdownCardView {
        val file = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/markdown-list-cell.json")
        val config = LovelaceParser.parseCard(JSONObject(file.readText()).getJSONObject("card"))
        val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), config)
        card.measure(MeasureSpec.makeMeasureSpec(widthCss * 3 / 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    @Test fun aNarrowColumnKeepsTheListIndentAlongsideItsWidestWord() {
        // At 150 CSS px HA keeps the 40 px indent and all 39.3 px of "Pump" together, overflowing the table.
        val pump = ParityViews.textViews(card(150)).single { it.text.toString() == "Pump" }
        assertEquals(1, pump.lineCount)
    }

    private fun columnWidths(limit: Int, extra: View? = null): Pair<Int, Int> {
        fun cell(label: String) = MdTableView.Cell(MdBox(activity, 1.5f).apply {
            addView(TextView(activity).apply { text = label })
        }, MdStyle(), 1)
        val first = cell("one two three four")
        if (extra != null) first.view.addView(extra)
        val second = cell("five six seven eight")
        val table = MdTableView(activity, MdStyle(), listOf(listOf(first, second)), 1.5f)
        table.measure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        return first.view.measuredWidth to second.view.measuredWidth
    }

    @Test fun aGonePaddedBlockDoesNotSqueezeTheNextColumn() {
        val hidden = MdBox(activity, 1.5f).apply {
            setPadding(320, 0, 0, 0)
            visibility = View.GONE
        }
        assertEquals(columnWidths(260), columnWidths(260, hidden))
    }

    @Test fun aGoneTextDoesNotSetThePreferredWidthOfATextCell() {
        val hidden = TextView(activity).apply {
            text = "A much longer line that is no longer shown"
            visibility = View.GONE
        }
        assertEquals(columnWidths(1200), columnWidths(1200, hidden))
    }

    @Test fun bothListItemsInATableCellDrawTheirText() {
        // #3300 at 540 device px and the four parity widths. A bullet can draw outside a zero-height item.
        for (width in listOf(360, 150, 324, 498, 672)) {
            val card = card(width)
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            try {
                card.draw(Canvas(bitmap))
                val labels = ParityViews.all(card).filterIsInstance<TextView>().associateBy { it.text.toString() }
                for (word in listOf("Filter", "Pump")) {
                    val text = labels.getValue(word)
                    val (x, y) = ParityViews.offsetIn(card, text)
                    val ink = (0 until text.height).sumOf { row ->
                        (0 until text.width).count { col -> Color.red(bitmap.getPixel(x.toInt() + col, y.toInt() + row)) > 128 }
                    }
                    assertTrue("w$width $word has $ink ink pixels", ink > 50)
                }
                val first = ParityViews.offsetIn(card, labels.getValue("Filter")).second
                val second = ParityViews.offsetIn(card, labels.getValue("Pump")).second
                assertEquals("w$width one line between items", 37f, second - first, 0f)
            } finally {
                bitmap.recycle()
            }
        }
    }
}
