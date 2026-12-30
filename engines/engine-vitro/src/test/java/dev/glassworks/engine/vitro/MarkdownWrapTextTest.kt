/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.text.Layout
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MdWrapText
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.cssWrap
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.roundToInt

/** A Markdown text's lines in a cell a fraction of a px wide (#3612): what fits GeckoView's width fits here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MarkdownWrapTextTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun lines(v: TextView) = (0 until v.lineCount).map { v.layout.text.substring(v.layout.getLineStart(it), v.layout.getLineEnd(it)).trim() }

    @Test
    fun longEmailLinksUseTheWholeLineBeforeWrapping() {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"Write me@example.com. or <ops@example.com>"}"""))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            val ctx = testContext(RuntimeEnvironment.getApplication())
            val card = MarkdownCardView(ctx, config)
            val view = all(card).filterIsInstance<MdWrapText>().single { '@' in it.text }
            fun shown(css: Int): List<String> {
                view.measure(View.MeasureSpec.makeMeasureSpec((css * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                return lines(view).map { it.replace("\u200E", "") }
            }
            // The 150 px card has 116 px inside its border and padding.
            assertEquals("$dpi dpi", listOf("Write", "me@example.co", "m. or", "ops@example.co", "m"), shown(116))
            assertEquals("Write me@example.com. or ops@example.com", view.text.toString())
            assertEquals(view.text.toString(), view.contentDescription.toString())
            assertEquals("$dpi dpi", listOf("Write me@example.com. or ops@example.com"), shown(400))
        }
    }

    @Test
    fun aTaskAnnouncesTheAddressWithoutTheLineBreakHint() {
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"- [x] Email <ops@example.com>"}"""))
        val card = MarkdownCardView(testContext(activity), config)
        val task = all(card).filterIsInstance<TextView>().single { '@' in it.text }
        assertTrue(task.contentDescription.toString().endsWith("Email ops@example.com"))
        assertTrue(task.text.toString().endsWith("Email ops@example.com"))
    }

    @Test
    fun aLineThatFitsAThirdOfAPxMoreThanItsCardStaysWhole() {
        val ctx = testContext(activity)
        fun card() = MarkdownCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"Line 1"}""")))
        // 150 CSS px: two cards of 106.5 px, 107 and 106 as laid out.
        val row = HorizontalStackRow(activity, 12).apply { addView(card()); addView(card()) }
        val grid = HaGridLayout(activity, 1, 0, 0, false).apply { addView(row, HaGridLayout.LayoutParams(1)) }
        activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(225, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
        val texts = all(row).filterIsInstance<MdWrapText>()
        assertEquals(listOf(57, 56), texts.map { it.width })
        assertEquals(listOf(1, 1), texts.map { it.lineCount })
    }

    /** A 14 px text in the font the card draws it in, whose widths have fractions. */
    private fun text() = MdWrapText(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
        cssTypeface = VitroFonts.typeface(activity, Inter.REGULAR, 14f)
        cssWrap()
    }

    private fun widthOf(text: String) = Layout.getDesiredWidth(text, text().paint)

    /** [text] in a cell exactly [exact] px wide, laid out [px] wide. */
    private fun shown(text: String, exact: Float, px: Int): MdWrapText {
        val v = text().also { it.text = text }
        LinearLayout(activity).addView(v, CarrierParams(px, ViewGroup.LayoutParams.WRAP_CONTENT).apply { exactWidthPx = exact })
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals("the view keeps its width", px, v.measuredWidth)
        return v
    }

    @Test
    fun aLineBreaksWhereItPassesTheExactWidthAndNotBefore() {
        val needs = widthOf("Line 1")
        val down = needs.toInt()
        assertTrue("a width between two px: $needs", needs - down in 0.1f..0.8f)
        for (px in listOf(down, down + 1)) {
            assertEquals("just over, in $px", listOf("Line 1"), lines(shown("Line 1", needs + 0.1f, px)))
            assertEquals("just under, in $px", listOf("Line", "1"), lines(shown("Line 1", needs - 0.1f, px)))
        }
        // Two such lines keep to it together.
        val wider = "Line 1\nLine 1"
        assertEquals(listOf("Line 1", "Line 1"), lines(shown(wider, needs + 0.1f, down)))
        assertEquals(listOf("Line", "1", "Line", "1"), lines(shown(wider, needs - 0.1f, down + 1)))
        // What stays wrong: the first line needs the fraction, and the box a px wider holds a second one that GeckoView
        // breaks. Both break, as before.
        val long = ('a'..'z').flatMap { a -> ('a'..'z').map { b -> "Lin $a$b" } }.first { widthOf(it) in (needs + 0.2f)..(down + 0.95f) }
        assertEquals(listOf("Line", "1", long.substringBefore(' '), long.substringAfter(' ')), lines(shown("Line 1\n$long", needs + 0.1f, down)))
    }

    @Test
    fun aNewTextIsBrokenInItsOwnWidthToo() {
        val needs = widthOf("Line 1")
        // The cell rounded down, and rounded up to a width the new text would fit where it doesn't fit the exact one.
        for (px in listOf(needs.toInt(), needs.toInt() + 1)) {
            val v = shown("Line 1", needs + 0.1f, px)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            v.text = "Line 2"
            assertTrue("it measures again in $px", v.isLayoutRequested)
        }
    }
}
