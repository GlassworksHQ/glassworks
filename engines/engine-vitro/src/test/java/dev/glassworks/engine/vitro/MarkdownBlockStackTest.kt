/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Spanned
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdColumn
import dev.glassworks.engine.vitro.cards.MdImageView
import dev.glassworks.engine.vitro.cards.MdLinkSpan
import dev.glassworks.engine.vitro.cards.MdSheet
import dev.glassworks.engine.vitro.cards.MdTableView
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SidebarColumn
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Markdown card's lines where GeckoView, the panels' web engine, draws them at 1.5x: each baseline on the device px
 * nearest its exact place, the blocks stacked unrounded (#2647, #2648). Device run 50469585110 (`w324/markdown-basic`,
 * main 0f2224bb) had Vitro's lines 1 or 2 px off HA's from the paragraph's second line down, and the card 2 px short.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownBlockStackTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun card(content: String, sheet: String = "", width: Int = 324): MarkdownCardView {
        val config = JSONObject().put("type", "markdown").put("content", content)
        if (sheet.isNotEmpty()) config.put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", sheet)))
        val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
        card.measure(MeasureSpec.makeMeasureSpec(width * 3 / 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    /** Each text's lines' baselines in [card], device px from its top, in the order they're drawn. */
    private fun baselines(card: View): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        fun top(v: View): Int = if (v === card) 0 else v.top + top(v.parent as View)
        fun walk(v: View) {
            if (v.visibility == View.GONE) return
            if (v is TextView && v.layout != null && v.text.isNotBlank()) {
                for (line in 0 until v.layout.lineCount) {
                    val text = v.text.subSequence(v.layout.getLineStart(line), v.layout.getLineEnd(line)).toString().trim()
                    out += text to top(v) + v.paddingTop + v.layout.getLineBaseline(line)
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(card)
        return out.sortedBy { it.second }
    }

    @Test fun aLinesBaselineIsWhereGeckoSnapsItsExactPlaceNotTheRoundedTopPlusTheRoundedSplit() {
        // 20 px Roboto on a 32 px line (HA's 1.6): GeckoView's ascent and descent are 28 + 8 device px, the leading
        // halved, 34 px over the baseline; Blink's whole-CSS-px split gave 35 (#2648: the text a px low).
        val one = baselines(card("Purple", "ha-markdown-element p { font-size: 20px; margin: 0 }"))
        assertEquals(1, one.size)
        // HA's 14 px lines, 33.6 device px apart: the second baseline 57 px under the first line's top (33.6 + 23.8), 33
        // px under the first's (24), where the rounded split put it 34 px under.
        val two = baselines(card("Kitchen<br>Hall"))
        assertEquals(listOf("Kitchen", "Hall"), two.map { it.first })
        assertEquals(33, two[1].second - two[0].second)
        val single = baselines(card("Kitchen"))
        // From the same top, the 20 px line's baseline is 34 - 24 = 10 px lower than a 14 px one's (24 both ways).
        assertEquals(10, one[0].second - single[0].second)
    }

    @Test fun aBlockOnAFractionalTopSnapsItsBaselinesFromThatTop() {
        // Two one-line paragraphs, no margin: the second's exact top is 33.6 px down, drawn at 34, and its baseline at
        // 33.6 + 23.8 = 57.4 is 57, one px over the drawn top plus its own 24.
        val lines = baselines(card("Kitchen\n\nHall", "ha-markdown-element p { margin: 0 }"))
        assertEquals(listOf("Kitchen", "Hall"), lines.map { it.first })
        assertEquals(33, lines[1].second - lines[0].second)
    }

    @Test fun aBlockIsDrawnWhereItsExactTopRoundsNotUnderItsNeighboursRoundedMargins() {
        // 0.4 CSS px between two one-line paragraphs is 0.6 device px: the second's exact top is 34.2, drawn at 34, and its
        // baseline at 58; whole-px blocks put it under 34 + 1 px of margin, at 35, its baseline at 59.
        val lines = baselines(card("Kitchen\n\nHall", "ha-markdown-element p { margin: 0 0 0.4px }"))
        assertEquals(listOf("Kitchen", "Hall"), lines.map { it.first })
        assertEquals(34, lines[1].second - lines[0].second)
    }

    @Test fun theBlocksStackUnroundedSoEachLineLandsWhereGeckoDrawsIt() {
        val md = "# Living room\n## Evening\nThe lights dim at **sunset** and the blinds close at *ten*.\n\n" +
            "- Lamp on\n- Blinds open\n- Fan low\n\n[Open settings](/config)"
        val lines = baselines(card(md)).filter { it.first != "Living room" && it.first != "Evening" }
        // GeckoView's baselines (device run 50469585110, w324: the dump's boxes plus Roboto's 20 px ascent, rounded),
        // from the paragraph's first: its second line 33.6 px down, each list item 34.6 (the bullet's line is taller).
        assertEquals(
            listOf("The lights dim at sunset and the blinds close" to 0, "at ten." to 33, "Lamp on" to 89, "Blinds open" to 124,
                "Fan low" to 158, "Open settings" to 213),
            lines.map { it.first to it.second - lines[0].second },
        )
    }

    @Test fun theCardIsAsTallAsItsBlocksExactBottomRounded() {
        val md = "# Living room\n## Evening\nThe lights dim at **sunset** and the blinds close at *ten*.\n\n" +
            "- Lamp on\n- Blinds open\n- Fan low\n\n[Open settings](/config)"
        // GeckoView's card: 296.43 CSS px, 444.65 device px, drawn 445 (the dump's slot, w324); whole-px blocks: 443.
        assertEquals(445, card(md).measuredHeight)
    }

    // ---- #3235 review ----

    /** [md] rendered as a card does it ([MarkdownRenderer.render]) into a column [width] CSS px wide, laid out. */
    private fun rendered(renderer: MarkdownRenderer, into: LinearLayout, md: String, sheet: String, width: Int = 324): LinearLayout {
        renderer.render(md, into, renderer.defaultRootStyle(), MdSheet.parse(sheet))
        into.measure(MeasureSpec.makeMeasureSpec(width * 3 / 2, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        into.layout(0, 0, into.measuredWidth, into.measuredHeight)
        return into
    }

    @Test fun aCutBlockOnAFractionalTopSnapsItsBaselinesFromThatTop() {
        // `white-space: nowrap` draws a paragraph as a cut text (MdLineText): its second block's top is 33.6 px down, its
        // baseline 57, as a wrapping one's (Grok, #3235).
        val lines = baselines(card("Kitchen\n\nHall", "ha-markdown-element p { margin: 0; white-space: nowrap }"))
        assertEquals(listOf("Kitchen", "Hall"), lines.map { it.first })
        assertEquals(33, lines[1].second - lines[0].second)
    }

    @Test fun aBlockImageHandsOnItsExactHeight() {
        // A 21 CSS px image is 31.5 device px: the paragraph under it starts there, drawn at 32, its baseline at
        // 31.5 + 23.8 = 55.3, 55 px under the image's top, where its whole 32 px put it at 56.
        val card = card("![x](/local/x.png)\n\nHall", "ha-markdown-element p { margin: 0 } ha-markdown-element img { display: block; width: 10px; height: 21px }")
        val image = all(card).filterIsInstance<MdImageView>().single()
        val hall = baselines(card).single { it.first == "Hall" }.second
        assertEquals(55, hall - top(card, image))
    }

    @Test fun aNestedListInAQuoteStacksFromTheQuotesFractionalPadding() {
        // A quote 0.4 CSS px (0.6 device px) padded over a list of 22.4 px items, one nested: the items' tops at 0.6, 34.2
        // and 67.8 px, their baselines 24, 58 and 92 px under the quote's top (whole-px padding: 25, 59, 93).
        val card = card(
            "> - a\n>   - b\n> - c",
            "ha-markdown-element blockquote { margin: 0; padding: 0.4px 0 } ha-markdown-element ul { margin: 0; padding-left: 0; list-style: none }",
        )
        val quote = all(card).first { it is dev.glassworks.engine.vitro.cards.MdBox && all(it).any { t -> t is TextView && t.text.toString() == "a" } }
        val lines = baselines(card)
        assertEquals(listOf(24, 58, 92), listOf("a", "b", "c").map { n -> lines.single { it.first == n }.second - top(card, quote) })
    }

    @Test fun anInPlaceUpdateSnapsTheBlocksUnderItAgain() {
        // The first paragraph grows from one line to several in place (the same text views): the quoted "Hall" under it,
        // a block in a nested box, takes its new exact top's fraction, its baseline 33.6 x lines + 23.8 down (Codacy).
        val renderer = MarkdownRenderer(testContext(activity, theme = testTheme(true)))
        val into = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val sheet = "ha-markdown-element p { margin: 0 } ha-markdown-element blockquote { margin: 0; padding: 0 }"
        rendered(renderer, into, "Kitchen\n\n> Hall", sheet, width = 150)
        val hallView = all(into).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }
        rendered(renderer, into, "Kitchen lamps and the hall lights are on\n\n> Hall", sheet, width = 150)
        assertSame("updated in place", hallView, all(into).filterIsInstance<TextView>().single { it.text.toString() == "Hall" })
        val first = all(into).filterIsInstance<TextView>().first { it.text.startsWith("Kitchen") }
        val n = first.layout.lineCount
        assertTrue("it wraps", n > 1)
        val lines = baselines(into)
        val hall = lines.single { it.first == "Hall" }.second
        assertEquals(Math.floor(33.6 * n + 23.8 + 0.5).toInt() - 24, hall - lines.first().second)
    }

    @Test fun aRenderOfOneBlockOrTwoKeepsOneColumnAndItsLinks() {
        val navigated = ArrayList<String>()
        val renderer = MarkdownRenderer(testContext(activity, theme = testTheme(true), session = testSession(navigate = { navigated += it })))
        val into = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (md in listOf("[go](/lovelace/a)", "Kitchen\n\n[go](/lovelace/a)", "[go](/lovelace/a)")) {
            rendered(renderer, into, md, "")
            assertEquals(md, 1, into.childCount)
            assertTrue(md, into.getChildAt(0) is MdColumn)
            val link = all(into).filterIsInstance<TextView>().single { it.text.toString() == "go" }
            val span = (link.text as Spanned).getSpans(0, link.text.length, MdLinkSpan::class.java).single()
            assertEquals("/lovelace/a", span.href)
            // A tap on it goes there: its touch listener is the new view's.
            val x = link.totalPaddingLeft + link.layout.getLineWidth(0) / 2f
            val y = link.totalPaddingTop + (link.layout.getLineTop(0) + link.layout.getLineBottom(0)) / 2f
            val t = SystemClock.uptimeMillis()
            val before = navigated.size
            link.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            link.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, y, 0))
            assertEquals(md, before + 1, navigated.size)
        }
    }

    /** A view [exact] device px tall in a stack, laid out at its rounded height: a card above at a fractional height. */
    private class Above(context: android.content.Context, override val exactHeightPx: Float) : View(context), ExactHeight {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exactHeightPx))
    }

    @Test fun aCardOfOneBlockSnapsFromItsCellsFraction() {
        // Under a 0.6 px block in a stack, a card's exact top is 0.6, drawn at 1: its first baseline 0.6 + 23.8 = 24.4
        // past its content's top, 23 under the drawn one (Grok, Codacy #3235).
        fun firstBaseline(md: String): Int {
            val stack = ExactStackColumn(activity)
            stack.addView(Above(activity, 0.6f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val config = JSONObject().put("type", "markdown").put("content", md)
            val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
            stack.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            stack.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            stack.layout(0, 0, stack.measuredWidth, stack.measuredHeight)
            stack.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            stack.layout(0, 0, stack.measuredWidth, stack.measuredHeight)
            val root = all(card).filterIsInstance<MdColumn>().single()
            return baselines(card).first().second - top(card, root)
        }
        assertEquals(23, firstBaseline("Kitchen"))
        // A card of several blocks reports no exact height, so the stack places it at whole px and gives it no fraction
        // (#3007): its lines snap from its drawn top, a px under GeckoView's (#3244).
        assertEquals(24, firstBaseline("Kitchen\n\nHall"))
    }

    @Test fun aCardInAGridSnapsFromItsCellsFractionInTheMeasureThatCounts() {
        // A sections grid (stretched rows) and a masonry column (none): under a 0.6 px row, a card that fills its own row
        // is never stretched, so it's the measure after its cell's fraction is written that its lines take (Grok, #3235).
        for (stretch in listOf(true, false)) {
            fun firstBaseline(md: String): Int {
                val grid = HaGridLayout(activity, 1, 0, 0, stretch)
                grid.addView(Above(activity, 0.6f), HaGridLayout.LayoutParams(1))
                val config = JSONObject().put("type", "markdown").put("content", md)
                val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
                grid.addView(card, HaGridLayout.LayoutParams(1))
                grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
                val root = all(card).filterIsInstance<MdColumn>().single()
                return baselines(card).first().second - top(card, root)
            }
            assertEquals("stretch $stretch: one block", 23, firstBaseline("Kitchen"))
            // Several blocks report no exact height (#3244), but the card's row is the first past the exact ones, drawn at its
            // exact top rounded: it gets that top's fraction too (#3235 review). A stack still gives it none (above).
            assertEquals("stretch $stretch: two blocks", 23, firstBaseline("Kitchen\n\nHall"))
        }
    }

    /** [md] as a Markdown card, and its first baseline from its root column's top, after [host] lays it out in 486 px. */
    private fun cardIn(md: String, host: (MarkdownCardView) -> ViewGroup): Int {
        val config = JSONObject().put("type", "markdown").put("content", md)
        val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
        val root = host(card)
        root.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        return baselines(card).first().second - top(card, all(card).filterIsInstance<MdColumn>().single())
    }

    @Test fun aCardInANestedGridOrAStackOfTwoGetsItsCellsFraction() {
        // Under a 0.6 px row, a section's grid of its own, or a stack of two cards, holds the card: each hands the
        // fraction on as it measures (MeasuresFromOriginY), so the card's first baseline is 23, as GeckoView's (Grok, #3235).
        // An outer grid that doesn't stretch its rows measures its cells once, so only the marker re-measures them. Each
        // holds two views, so it's the grid's or the stack's own marker, not the card's through a wrapper, that counts.
        for (stretch in listOf(true, false)) {
            fun underFractionalRow(inner: ViewGroup) = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(Above(activity, 0.6f), HaGridLayout.LayoutParams(1))
                addView(inner, HaGridLayout.LayoutParams(1))
            }
            val inGrid = cardIn("Kitchen") { card ->
                underFractionalRow(HaGridLayout(activity, 1, 0, 0, true).apply {
                    addView(Above(activity, 30f), HaGridLayout.LayoutParams(1))
                    addView(card, HaGridLayout.LayoutParams(1))
                })
            }
            assertEquals("stretch $stretch: second in a nested grid", 23, inGrid)
            val inStack = cardIn("Kitchen") { card ->
                underFractionalRow(ExactStackColumn(activity).apply {
                    addView(Above(activity, 30f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                })
            }
            assertEquals("stretch $stretch: second in a stack of two", 23, inStack)
        }
    }

    @Test fun aCardBesideAnotherInAHorizontalStackGetsItsCellsFraction() {
        // A horizontal stack of two holds no marker of its own and reports no exact height: its row is the first past the
        // exact ones, drawn at its exact top rounded, so it gets that top's fraction, and the cell is measured again because
        // a card in it reads it (#3235 review). The card's first baseline is 23 under a 0.6 px row, as GeckoView's.
        for (stretch in listOf(true, false)) {
            val inRow = cardIn("Kitchen") { card ->
                HaGridLayout(activity, 1, 0, 0, stretch).apply {
                    addView(Above(activity, 0.6f), HaGridLayout.LayoutParams(1))
                    addView(dev.glassworks.engine.vitro.ui.HorizontalStackRow(activity, 0).apply {
                        addView(Above(activity, 30f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    }, HaGridLayout.LayoutParams(1))
                }
            }
            assertEquals("stretch $stretch: beside another card", 23, inRow)
        }
    }

    /** A card [h] px tall, its whole height exact, with nothing that reads its fraction: it counts how often it's measured. */
    private fun plainCard(h: Int) = object : dev.glassworks.engine.vitro.ui.CardSurface(testContext(activity, theme = testTheme(true))), ExactHeight {
        init { addView(View(activity), LayoutParams(LayoutParams.MATCH_PARENT, h)) }
        // Its own height, as a card reports it: not the height a stretched row gives it.
        override val exactHeightPx get() = (paddingTop + getChildAt(0).measuredHeight + paddingBottom).toFloat()
    }

    /**
     * Each card's measures in a column of sections ([column]) whose first holds only a heading [heading] px tall: below
     * it, three sections of four cards each, 40 and 80 px tall beside each other (the short one stretched in a stretched
     * row), then two of 56. With them, the fractions the later sections got.
     */
    private fun sectionMeasures(heading: Float, column: (List<View>) -> ViewGroup): Pair<List<Int>, List<Float>> {
        val cards = ArrayList<dev.glassworks.engine.vitro.ui.CardSurface>()
        val sections = listOf<View>(HaGridLayout(activity, 1, 0, 0, true).apply { addView(Above(activity, heading), HaGridLayout.LayoutParams(1)) }) +
            List(3) {
                HaGridLayout(activity, 2, 0, 0, true).apply {
                    for (h in listOf(40, 80, 56, 56)) plainCard(h).also { c -> cards += c; addView(c, HaGridLayout.LayoutParams(1)) }
                }
            }
        val root = column(sections)
        root.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val given = sections.drop(1).map { (it.layoutParams as ExactOrigin.CarrierY).originFractionY }
        return cards.map { it.measures } to given
    }

    @Test fun aNewFractionMeasuresOnlyWhatReadsIt() {
        // A heading 0.6 px past whole px in the first section gives every later section a new fraction. Each section's
        // grid measures again, but its cards, which don't read the fraction, are measured as under a whole heading:
        // stretched or not (#3235 review).
        for (stretch in listOf(true, false)) {
            fun grid(sections: List<View>) = HaGridLayout(activity, 1, 0, 0, stretch).apply { sections.forEach { addView(it, HaGridLayout.LayoutParams(1)) } }
            val (whole, _) = sectionMeasures(40f, ::grid)
            val (fractional, given) = sectionMeasures(40.6f, ::grid)
            assertTrue("stretch $stretch: the later sections got a new fraction: $given", given.all { it != 0f })
            assertEquals("stretch $stretch: each card measured as under a whole heading", whole, fractional)
        }
    }

    @Test fun aSidebarsNewFractionMeasuresOnlyWhatReadsIt() {
        // The same in a sections sidebar, which gives its sections their fractions itself (#3235 review).
        fun sidebar(sections: List<View>) = SidebarColumn(activity, 0).apply { sections.forEach { addView(it) } }
        val (whole, _) = sectionMeasures(40f, ::sidebar)
        val (fractional, given) = sectionMeasures(40.6f, ::sidebar)
        assertTrue("the later sections got a new fraction: $given", given.all { it != 0f })
        assertEquals("each card measured as under a whole heading", whole, fractional)
    }

    /** A card [exact] px tall, which can change between passes: a heading whose height moves what's under it. */
    private class Resizable(context: android.content.Context, var exact: Float) : View(context), ExactHeight {
        override val exactHeightPx get() = exact
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
    }

    private fun markdownCard(md: String) = MarkdownCardView(
        testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(JSONObject().put("type", "markdown").put("content", md)),
    )

    @Test fun aMarkdownCardSnapsFromANewFractionOnALaterPass() {
        // Laid out under a whole heading, then the heading becomes 40.6 px: on the next pass the card's lines snap from its
        // new fraction, as a card built under that heading does. It's the column inside the card that reads the fraction,
        // not only the card: a later pass measures neither again unless the new fraction forces them (#3235 review).
        for (stretch in listOf(true, false)) for (md in listOf("Kitchen", "> Kitchen")) {
            fun laidOut(above: Resizable, card: MarkdownCardView): HaGridLayout = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(card, HaGridLayout.LayoutParams(1))
                measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }
            fun firstBaseline(card: MarkdownCardView) = baselines(card).first().second - top(card, all(card).filterIsInstance<MdColumn>().single())
            val fresh = markdownCard(md).also { laidOut(Resizable(activity, 40.6f), it) }
            val above = Resizable(activity, 40f)
            val card = markdownCard(md)
            val grid = laidOut(above, card)
            above.exact = 40.6f
            above.requestLayout()
            grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals("stretch $stretch, '$md': as a card built under that heading", firstBaseline(fresh), firstBaseline(card))
        }
    }

    @Test fun aCardUnderACardThatMeasuredToAnotherHeightGetsItsNewFraction() {
        // A one-block card under a 0.6 px row measures a px shorter for its fraction. The rows under it move, and the
        // card of several blocks in the next row (the first past the exact ones) is then drawn at its exact top rounded:
        // it gets that top's fraction, and sits at the first card's bottom (#3235 review).
        for (stretch in listOf(true, false)) {
            val first = markdownCard("Kitchen")
            val second = markdownCard("Kitchen\n\nHall")
            val grid = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(Resizable(activity, 0.6f), HaGridLayout.LayoutParams(1))
                addView(first, HaGridLayout.LayoutParams(1))
                addView(second, HaGridLayout.LayoutParams(1))
                measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }
            val exactTop = 0.6 + first.exactHeightPx
            assertNotEquals("the second card's exact top is a fraction of a px", 0f, ExactOrigin.fraction(exactTop), 0.001f)
            assertEquals("stretch $stretch: the second card's fraction", ExactOrigin.fraction(exactTop),
                (second.layoutParams as HaGridLayout.LayoutParams).originFractionY, 0.001f)
            assertEquals("stretch $stretch: at the first's bottom", first.bottom, second.top)
            assertEquals("stretch $stretch: the grid ends at the second card's bottom", second.bottom, grid.measuredHeight)
        }
    }

    /** A card whose exact height follows its own fraction, 40.6 px less it: each new fraction moves every card under it. */
    private class FractionTall(context: android.content.Context) : View(context), ExactHeight, dev.glassworks.engine.vitro.ui.MeasuresFromOriginY {
        override var exactHeightPx = 40.6f
            private set
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            exactHeightPx = 40.6f - ExactOrigin.ofY(this)
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exactHeightPx))
        }
    }

    @Test fun aChainOfCardsThatMoveTheCardsUnderThemSettles() {
        // Under a 0.6 px heading, each card's new fraction changes its height and so every top under it: the grid gives
        // fractions again until none changes, so the last card's is its exact top's, however long the chain (#3235 review).
        for (stretch in listOf(true, false)) {
            val cards = List(5) { FractionTall(activity) }
            val grid: HaGridLayout = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(Resizable(activity, 0.6f), HaGridLayout.LayoutParams(1))
                cards.forEach { addView(it, HaGridLayout.LayoutParams(1)) }
                measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }
            var top = 0.6
            for ((n, c) in cards.withIndex()) {
                assertEquals("stretch $stretch: card ${n + 1}'s fraction", ExactOrigin.fraction(top),
                    (c.layoutParams as HaGridLayout.LayoutParams).originFractionY, 0.001f)
                top += c.exactHeightPx
            }
            assertEquals("stretch $stretch: the grid ends at the last card's exact bottom", top.toFloat(), grid.exactHeightPx, 0.001f)
        }
    }

    /** [cards] under a 0.6 px heading in [column], measured once: each card's fraction against its exact top. */
    private fun chainIn(column: ViewGroup, cards: List<FractionTall>) {
        column.addView(Resizable(activity, 0.6f))
        cards.forEach { column.addView(it) }
        column.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        column.layout(0, 0, column.measuredWidth, column.measuredHeight)
        var top = 0.6
        for ((n, c) in cards.withIndex()) {
            assertEquals("${column.javaClass.simpleName}: card ${n + 1}'s fraction", ExactOrigin.fraction(top),
                (c.layoutParams as ExactOrigin.CarrierY).originFractionY, 0.001f)
            top += c.exactHeightPx
        }
    }

    @Test fun aChainOfCardsInAStackSettlesInOneMeasure() {
        // A vertical stack gives its cards their fractions until none changes, as a grid does (#3235 review).
        chainIn(ExactStackColumn(activity), List(5) { FractionTall(activity) })
    }

    @Test fun aChainOfSectionsInASidebarSettlesInOneMeasure() {
        // And so does a sections sidebar (#3235 review).
        chainIn(SidebarColumn(activity, 0), List(5) { FractionTall(activity) })
    }

    /**
     * Not the loop's regression guard: a one-block card's exact height doesn't follow its fraction, so these settle in two
     * passes and pass on a loop capped at three too. [aChainOfCardsThatMoveTheCardsUnderThemSettles] is the guard.
     */
    @Test fun fourMarkdownCardsUnderAFractionalHeadingEachSnapFromTheirOwnTop() {
        // Four one-block cards, each a px shorter for its fraction than from a whole top: the last one's fraction is its
        // exact top's, and its lines are where a card built under that top draws them (#3235 review).
        for (stretch in listOf(true, false)) {
            val cards = List(4) { markdownCard("Kitchen") }
            HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(Resizable(activity, 0.6f), HaGridLayout.LayoutParams(1))
                cards.forEach { addView(it, HaGridLayout.LayoutParams(1)) }
                measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }
            fun alone(top: Float): MarkdownCardView = markdownCard("Kitchen").also { c ->
                HaGridLayout(activity, 1, 0, 0, stretch).apply {
                    addView(Resizable(activity, top), HaGridLayout.LayoutParams(1))
                    addView(c, HaGridLayout.LayoutParams(1))
                    measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                    layout(0, 0, measuredWidth, measuredHeight)
                }
            }
            assertNotEquals("stretch $stretch: the first card measured to another height for its fraction", alone(1f).height, cards[0].height)
            val lastTop = 0.6 + cards.dropLast(1).sumOf { it.exactHeightPx.toDouble() }
            val last = cards.last()
            assertEquals("stretch $stretch: the last card's fraction", ExactOrigin.fraction(lastTop),
                (last.layoutParams as HaGridLayout.LayoutParams).originFractionY, 0.001f)
            fun firstBaseline(card: MarkdownCardView) = baselines(card).first().second - top(card, all(card).filterIsInstance<MdColumn>().single())
            assertEquals("stretch $stretch: the last card's lines", firstBaseline(alone(lastTop.toFloat())), firstBaseline(last))
        }
    }

    @Test fun aTileKeepsItsMeasureWhenItsRowGetsANewFraction() {
        // Laid out once, then the card above becomes 40.6 px: the tiles' row gets a new fraction on the next pass. They
        // don't read it, so neither is forced to measure again, the short one stretched beside the tall one included
        // (#3235 review).
        for (stretch in listOf(true, false)) {
            val above = object : View(activity), ExactHeight {
                var exact = 40f
                override val exactHeightPx get() = exact
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Math.round(exact))
            }
            val tiles = listOf(plainCard(40), plainCard(80))
            val grid = HaGridLayout(activity, 2, 0, 0, stretch).apply {
                addView(above, HaGridLayout.LayoutParams(2))
                tiles.forEach { addView(it, HaGridLayout.LayoutParams(1)) }
            }
            fun pass() {
                grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            }
            pass()
            val before = tiles.map { it.measures }
            above.exact = 40.6f
            above.requestLayout()
            pass()
            assertTrue("stretch $stretch: the row got a new fraction", tiles.all { (it.layoutParams as HaGridLayout.LayoutParams).originFractionY != 0f })
            assertEquals("stretch $stretch: the tiles keep their measure", before, tiles.map { it.measures })
        }
    }

    @Test fun aRowIsAsTallAsItsCardMeasuresForItsFraction() {
        // Three 33.6 px lines, 100.8 px: 101 px from a whole top, 100 from 0.6 past one. The card in the row after a 0.6 px
        // one measures again for its fraction, and its row follows it: the next row starts at its bottom (#3235 review).
        fun laidOut(above: Float, stretch: Boolean): Pair<View, View> {
            val config = JSONObject().put("type", "markdown").put("content", "Kitchen\n\nHall\n\nPorch")
                .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", "ha-markdown-element p { margin: 0 }")))
            val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
            val below = Above(activity, 20f)
            val grid = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(Above(activity, above), HaGridLayout.LayoutParams(1))
                addView(card, HaGridLayout.LayoutParams(1))
                addView(below, HaGridLayout.LayoutParams(1))
            }
            grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            return card to below
        }
        for (stretch in listOf(true, false)) {
            val (whole, _) = laidOut(1f, stretch)
            val (card, below) = laidOut(0.6f, stretch)
            assertNotEquals("stretch $stretch: the card's row is the height it measures to for its fraction", whole.height, card.height)
            assertEquals("stretch $stretch: the next row starts at its bottom", card.bottom, below.top)
        }
    }

    @Test fun aFractionRemeasuredCardKeepsItsSettledRowHeightOnLaterSameWidthPass() {
        // #3466 review: after fraction settlement remeasures a Markdown card to a shorter height (1 px -> 0.6 px above),
        // another child requesting a same-width pass must not read stale naturalMainHeight/naturalExact from the cache.
        for (stretch in listOf(true, false)) {
            val config = JSONObject().put("type", "markdown").put("content", "Kitchen\n\nHall\n\nPorch")
                .put("card_mod", JSONObject().put("style", JSONObject().put("ha-markdown$", "ha-markdown-element p { margin: 0 }")))
            val above = Resizable(activity, 1f)
            val card = MarkdownCardView(testContext(activity, theme = testTheme(true)), LovelaceParser.parseCard(config))
            val below = Above(activity, 20f)
            val grid = HaGridLayout(activity, 1, 0, 0, stretch).apply {
                addView(above, HaGridLayout.LayoutParams(1))
                addView(card, HaGridLayout.LayoutParams(1))
                addView(below, HaGridLayout.LayoutParams(1))
            }
            fun pass() {
                grid.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            }
            pass()
            val wholeHeight = card.height
            above.exact = 0.6f
            above.requestLayout()
            pass()
            val settledHeight = card.height
            val settledBelowTop = below.top
            assertTrue("stretch $stretch: settled shorter ($settledHeight vs $wholeHeight)", settledHeight < wholeHeight)
            assertEquals("stretch $stretch: below starts at settled bottom", card.bottom, settledBelowTop)
            // Another child triggers a same-width pass while the Markdown card itself is untouched.
            below.requestLayout()
            pass()
            assertEquals("stretch $stretch: row height does not revert on same-width pass", settledHeight, card.height)
            assertEquals("stretch $stretch: row under Markdown card does not move", settledBelowTop, below.top)
        }
    }

    @Test fun aMasonryColumnGivesACardItsFraction() {
        // A masonry or sidebar column carries its cards' exact-top fractions (#3444): under a 0.6 px card (drawn at 1,
        // fraction -0.4), the Markdown card's lines snap from that top to GeckoView's 23 (was 24 on main before
        // CardColumn carried fractions), while the card's own box and content column stay at their drawn top.
        val wholeCard = markdownCard("Kitchen")
        val fracCard = markdownCard("Kitchen")
        fun layInColumn(above: Float, card: MarkdownCardView): dev.glassworks.engine.vitro.ui.CardColumn =
            dev.glassworks.engine.vitro.ui.CardColumn(activity, 0, 0).apply {
                addView(Above(activity, above), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                layout(0, 0, measuredWidth, measuredHeight)
            }
        layInColumn(1f, wholeCard)
        layInColumn(0.6f, fracCard)
        val wholeRoot = all(wholeCard).filterIsInstance<MdColumn>().single()
        val fracRoot = all(fracCard).filterIsInstance<MdColumn>().single()
        assertEquals("card top stays at rounded 1 px", wholeCard.top, fracCard.top)
        assertEquals("content column top inside card stays unchanged", top(wholeCard, wholeRoot), top(fracCard, fracRoot))
        assertEquals("fraction carried on CardParams", -0.4f, ExactOrigin.ofY(fracCard), 0.001f)
        assertEquals("whole-top baseline stays 24", 24, baselines(wholeCard).first().second - top(wholeCard, wholeRoot))
        assertEquals("fractional-top baseline snaps to GeckoView's 23", 23, baselines(fracCard).first().second - top(fracCard, fracRoot))
    }

    @Test fun aRuleIsItsSnappedBorderTallAndTheTextUnderItStartsThere() {
        // HA's hr is a 1 CSS px top border, 1 device px at 1.5x as GeckoView snaps borders: the paragraph under a 33.6 px
        // one and the rule starts at 34.6, drawn at 35, its baseline 58, 34 under the first's (Grok, #3235).
        val card = card("Kitchen\n\n---\n\nHall", "ha-markdown-element p { margin: 0 } ha-markdown-element hr { margin: 0 }")
        val rule = all(card).single { it.tag == MarkdownRenderer.RULE_TAG }
        assertEquals(1, rule.measuredHeight)
        val lines = baselines(card)
        assertEquals(34, lines.single { it.first == "Hall" }.second - lines.single { it.first == "Kitchen" }.second)
        assertTrue("the rule above Hall's line", top(card, rule) + rule.height <= top(card, all(card).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }))
    }

    /** The rule's height in [card] and whether the paragraph under it starts at or under its bottom. */
    private fun ruleUnder(): Pair<Int, Boolean> {
        val card = card("Kitchen\n\n---\n\nHall", "ha-markdown-element p { margin: 0 } ha-markdown-element hr { margin: 0 }")
        val rule = all(card).single { it.tag == MarkdownRenderer.RULE_TAG }
        val hall = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }
        return rule.measuredHeight to (top(card, rule) + rule.height <= top(card, hall))
    }

    // GeckoView floors a border to whole device px, never under 1 (CardSurface.borderPx): HA's 1 CSS px rule is 2 px at
    // 2.625x, not 2.625, as at 1.5x it's 1 (Grok, #3235). At 2x it's 2 snapped or not, so that scale tells nothing.
    @Test @Config(qualifiers = "420dpi") fun aRuleIsTwoDevicePxAt2625x() = assertEquals(2 to true, ruleUnder())

    @Test fun aTableHandsOnItsExactHeight() {
        // Cells padded 0.4 CSS px over and under: the table is 72.6 device px, laid out at 73. The paragraph under it
        // starts at 72.6, its baseline at 72.6 + 23.8 = 96.4, 96 px under the table's top; from the table's whole 73 px
        // it would be 97 (Grok, #3235).
        val card = card(
            "| a |\n|---|\n| b |\n\nHall",
            "ha-markdown-element p { margin: 0 } ha-markdown-element table { margin: 0 } ha-markdown-element td, ha-markdown-element th { padding-block: 0.4px }",
        )
        val table = all(card).filterIsInstance<MdTableView>().single()
        val exact = Math.floor(table.exactHeightPx + 23.8 + 0.5).toInt()
        assertNotEquals("the exact and the whole height put the line on different px", Math.floor(table.measuredHeight + 23.8 + 0.5).toInt(), exact)
        val hall = baselines(card).single { it.first == "Hall" }.second
        assertEquals(exact, hall - top(card, table))
    }

    @Test fun aSingleBlocksFractionalTopMarginReachesItsBaseline() {
        // A lone paragraph 0.4 CSS px (0.6 device px) down: drawn at 1, its baseline at 0.6 + 23.8 = 24.4, 24 under the
        // content's top, where a margin rounded first put it at 1 + 24 (Codacy #3235).
        val card = card("Kitchen", "ha-markdown-element > p:first-child { margin-top: 0.4px }")
        val root = all(card).filterIsInstance<MdColumn>().single()
        assertEquals(24, baselines(card).single().second - top(card, root))
    }

    @Test fun marginsThatPullTheBottomAboveTheTopLeaveAnEmptyColumn() {
        // Two paragraphs, each 200 CSS px of negative margin under it: the column is 0 tall, never less, and the second
        // paragraph sits where its margins put it, over the first (Codacy #3235).
        val card = card("Kitchen\n\nHall", "ha-markdown-element p { margin: 0 0 -200px }")
        val root = all(card).filterIsInstance<MdColumn>().single()
        // A negative measured height would read as a huge one (View keeps only its size bits): exactly 0.
        assertEquals(0, root.measuredHeight)
        assertEquals(0f, root.stack.exactHeight)
        val kitchen = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Kitchen" }
        val hall = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }
        assertTrue("Hall ${top(card, hall)} over Kitchen ${top(card, kitchen)}", top(card, hall) < top(card, kitchen))
    }

    @Test fun aRegisteredFaceIsTakenAtItsOwnMetricsNotABuiltInOneWithItsAscent() {
        // A web font with Roboto's hhea ascent but typo metrics of its own (USE_TYPO_METRICS): its ascent and descent are
        // its typo ones, not Roboto's, when the face drawing the text is known (Codacy #3235).
        val face = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        CssLineBoxSpan.registerWebFace(2048, 1900, -700, 2000, -620, 0, useTypo = true, typeface = face)
        try {
            val size = 21f
            val ascent = 1900f / 2048f * size
            val descent = 700f / 2048f * size
            val own = CssLineBoxSpan.geckoAscentDescent(ascent, descent, size, face).toList()
            assertEquals(listOf(Math.round(2000f / 2048f * size), Math.round(620f / 2048f * size)), own)
            assertNotEquals(own, CssLineBoxSpan.geckoAscentDescent(ascent, descent, size).toList())
        } finally {
            CssLineBoxSpan.forgetWebFace(face)
        }
    }

    /**
     * The parity corpus's markdown-table rows: a 15 px name and unit beside a 17 px value, 9 px over each line, no other
     * padding (`role="presentation"`, as the corpus: HA's sheet then drops the cells' 0.25em block padding, which would
     * differ between the 15 and 17 px cells). A presentation table's cells are `vertical-align: middle` by HA's own rule,
     * which a card-mod `td` rule doesn't outweigh; [valign] is the attribute HA's sheet reads instead.
     */
    private fun roomTable(valign: String = ""): MarkdownCardView {
        val td = if (valign.isEmpty()) "<td>" else "<td valign=\"$valign\">"
        return card(
            "<table role=\"presentation\"><tr>${td}Living Room</td>${td}21.4°</td>${td}47%</td></tr>" +
                "<tr>${td}Fridge</td>${td}3.4°</td>${td}49 W</td></tr></table>",
            "ha-markdown-element table { width: 100%; border-spacing: 0; } " +
                "ha-markdown-element td { font-size: 15px; line-height: 1.6; padding-top: 9px; white-space: nowrap; } " +
                "ha-markdown-element td:nth-child(2) { text-align: right; font-size: 17px; }",
            width = 672,
        )
    }

    @Test
    fun aMiddleCellsLineSitsWhereItsRowCentresIt() {
        // w672/markdown-table on #3235's device run 50684010503: the 15 px cells drew 1.7 to 2 device px above GeckoView's,
        // the 17 px values in place. A `td` is `vertical-align: middle`: its 24 px line is centred in the 27.2 px the value
        // makes the row, 2.4 device px down, and the cell's exact stack has to put it there too, on every pass. Baselines,
        // Gecko's way: the value's round(top + 13.5 + 28.9), the name's round(top + 13.5 + 2.4 + 25.5), a px above it.
        val card = roomTable()
        repeat(2) { pass ->
            if (pass == 1) {
                card.forceLayoutTree()
                card.measure(MeasureSpec.makeMeasureSpec(card.width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            val b = baselines(card).toMap()
            assertEquals("pass $pass: $b", -1, b.getValue("Living Room") - b.getValue("21.4°"))
            assertEquals("pass $pass: $b", -1, b.getValue("47%") - b.getValue("21.4°"))
            assertEquals("pass $pass: $b", -1, b.getValue("Fridge") - b.getValue("3.4°"))
            assertEquals("pass $pass: $b", -1, b.getValue("49 W") - b.getValue("3.4°"))
        }
        // `valign="top"` keeps the line at the cell's top: 2.4 px higher, so its baseline rounds 2 or 3 px up.
        val top = baselines(roomTable("top")).toMap()
        val middle = baselines(card).toMap()
        assertTrue("$top vs $middle", (middle.getValue("Living Room") - top.getValue("Living Room")) in 2..3)
        assertEquals(middle.getValue("21.4°"), top.getValue("21.4°"))
        // `valign="bottom"`: the whole 4.8 px of room above the line, 2 or 3 px under the middle's baseline.
        val bottom = baselines(roomTable("bottom")).toMap()
        assertTrue("$bottom vs $middle", (bottom.getValue("Living Room") - middle.getValue("Living Room")) in 2..3)
        assertEquals(middle.getValue("21.4°"), bottom.getValue("21.4°"))
    }

    @Test
    fun aRowsTallestCellKeepsItsLineWhateverItsVerticalAlign() {
        // A plain table (not `role="presentation"`) keeps HA's 0.25em block padding, so its 15 px cells pad 0.5 CSS px
        // less than the 17 px value: the value is the row's tallest cell and has no room to move in, top, middle or
        // bottom. Its room has to come from the heights the table sized the row by: the cell's whole-px height left it
        // a fraction, and its baseline moved a px at the bottom.
        fun values(align: String) = baselines(card(
            "<table><tr><td>Living Room</td><td>21.4°</td></tr><tr><td>Fridge</td><td>3.4°</td></tr></table>",
            "ha-markdown-element table { width: 100%; border-spacing: 0; } " +
                "ha-markdown-element td { font-size: 15px; line-height: 1.6; padding-top: 9px; white-space: nowrap; vertical-align: $align; } " +
                "ha-markdown-element td:nth-child(2) { text-align: right; font-size: 17px; }",
            width = 672,
        )).toMap().let { listOf(it.getValue("21.4°"), it.getValue("3.4°")) }
        val middle = values("middle")
        assertEquals(middle, values("top"))
        assertEquals(middle, values("bottom"))
    }

    @Test
    fun aListCellSizesItsRowByItsExactMarginsAndShiftsItsNeighbourByThem() {
        // #3292: a `ul` in a cell keeps its 1em margins, 22.5 device px at 15 px, which lay out as whole-px 23s. The row is
        // as tall as the list's exact stack, not a px taller, and the 17 px value beside it sits half that exact room down.
        val card = card(
            "<table role=\"presentation\"><tr><td><ul><li>One</li></ul></td><td>21.4°</td></tr></table>",
            "ha-markdown-element table { width: 100%; border-spacing: 0; } " +
                "ha-markdown-element td { font-size: 15px; line-height: 1.6; padding-top: 9px; } " +
                "ha-markdown-element td:nth-child(2) { text-align: right; font-size: 17px; }",
            width = 672,
        )
        val table = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.MdTableView>().single()
        val cells = (0 until table.childCount).map { table.getChildAt(it) }.filterIsInstance<dev.glassworks.engine.vitro.cards.MdBox>()
        val (list, value) = cells
        val ul = list.getChildAt(0)
        val lp = ul.layoutParams as dev.glassworks.engine.vitro.cards.MdBlockParams
        assertTrue("the margins are a fraction: ${lp.topMargin} vs ${lp.exactTop}", lp.exactTop.toInt().toFloat() != lp.exactTop)
        val listExact = lp.exactTop + dev.glassworks.engine.vitro.cards.MdStack.exactOf(ul) + lp.exactBottom
        // 9 px of padding over each cell (13.5 device px), none under (a presentation table).
        assertEquals(13.5 + listExact, table.exactHeightPx.toDouble(), 0.01)
        assertEquals((listExact - 40.8) / 2, value.stack.shift.toDouble(), 0.01)
    }

    private fun View.forceLayoutTree() {
        forceLayout()
        (this as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) g.getChildAt(i).forceLayoutTree() }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun top(root: View, v: View): Int = if (v === root) 0 else v.top + top(root, v.parent as View)
}
