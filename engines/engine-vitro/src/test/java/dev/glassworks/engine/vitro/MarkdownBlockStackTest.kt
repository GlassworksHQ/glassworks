/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
}
