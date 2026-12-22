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
import dev.glassworks.engine.vitro.cards.CardHeaderRow
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.LogbookInlineLine
import dev.glassworks.engine.vitro.cards.LogbookList
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A card's 24 px title on the px GeckoView draws it on (#3507): its baseline is 65.1 device px under the card's top at
 * 1.5x (the border, 20 CSS px of padding and 34.1 of a 43.2 px line), so 65 from a whole px, where Vitro had 64. Measured
 * on HA's page for the history graph, clock weather, alarm panel, shopping list and iframe cards; the others build the
 * same `h1.card-header`. The header with a link ([CardHeaderRow]) follows the card's exact top too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardTitleBaselineTest {
    private val root = ParityFiles.committed
    private val frame = ParityFrame.load().first { it.id == "s1" }

    @Test fun everyTitleIsWhereGeckoViewDrawsIt() {
        val got = listOf(
            "history-graph-legend-more" to "Temperatures", "statistics-graph" to "Temperature", "s-logbook-title-living-room" to "Living Room",
            "clock-weather-card-de-fahrenheit" to "Wetter", "s-shopping-list-title-living-room" to "Living Room",
            "s-todo-list-title-living-room" to "Living Room", "s-iframe-title-living-room" to "Living Room", "bar-card" to "Printer ink",
        ).map { (id, title) -> id to baselines(id, title, 0..0).single() }
        assertEquals(got.map { it.first to 65 }, got)
    }

    @Test fun anAlarmPanelsNameIsThereOnTwoLinesAndCenteredOnOne() {
        // Beside its 48 px state chip, one line is 2.4 px further down. On two lines it's the taller one.
        assertEquals(listOf(68), baselines("s-alarm-panel-base", "House Alarm", 0..0))
        assertEquals(listOf(65), baselines("s-alarm-panel-base", "House Alarm", 0..0, width = 225))
    }

    @Test fun aHeaderWithALinkFollowsItsCardsExactTop() {
        for ((id, title) in listOf("history-graph-legend-more" to "Temperatures", "statistics-graph" to "Temperature", "s-logbook-title-living-room" to "Living Room")) {
            assertEquals(id, (0..9).map { ExactOrigin.roundHalfUp(it / 10.0 + 65.1) }, baselines(id, title, 0..9))
        }
    }

    @Test fun aLogbooksListFollowsItsCardsExactTopToo() {
        // Titled, the list starts under 1 px of border, 30 of padding and a 43.2 px line; without a title, under 24 px of padding.
        for ((id, from) in listOf("s-logbook-title-living-room" to 74.2, "s-logbook-base" to 25.0)) draw(id) { card, place ->
            val got = (0..9).map { tenth ->
                val grid = place(tenth)
                val list = ParityViews.all(card).filterIsInstance<LogbookList>().single()
                // The day pinned over the list, which hides the list's own, and the first row's time.
                val day = ParityViews.all(card).filterIsInstance<TextView>().first { it.isShown && it.textSize == 21f }
                val time = ParityViews.all(list).filterIsInstance<LogbookInlineLine>().first().let { row -> ParityViews.all(row).filterIsInstance<TextView>().first { it.textSize == 18f } }
                listOf(day, time).map { top(it, grid) + it.baseline - 100 }
            }
            // `.floating-date`: 12 px of padding and 23.8 of a 33.6 px line. The row is 57.6 px down, its 24 px line in the
            // middle of 59 px, 18 to its baseline, which GeckoView rounds down.
            val want = (0..9).map { t -> listOf(ExactOrigin.roundHalfUp(t / 10.0 + from + 35.8), Math.floor(t / 10.0 + from + 57.6 + 17.5 + 18 + 1e-3).toInt()) }
            assertEquals(id, want, got)
        }
    }

    @Test fun theLinksChevronSitsOnTheTitlesMiddle() {
        // On HA's page the 18 px glyph covers rows 47 to 64, 9 px down its 36 px icon.
        draw("history-graph-legend-more") { card, place ->
            val grid = place(0)
            val row = ParityViews.all(card).filterIsInstance<CardHeaderRow>().single()
            assertEquals(38, top(ParityViews.all(row).filterIsInstance<MdiIconView>().single(), grid) - 100)
        }
    }

    /** The [title]'s baseline in [id]'s card, px under where it's drawn from 100 px down the page, at each tenth. */
    private fun baselines(id: String, title: String, tenths: IntRange, width: Int = 486): List<Int> {
        val got = ArrayList<Int>()
        draw(id, width) { card, place ->
            for (tenth in tenths) {
                val grid = place(tenth)
                val text = ParityViews.all(card).filterIsInstance<TextView>().first { it.isShown && it.textSize == 36f && it.text.toString().trim('\u200E') == title }
                got += top(text, grid) + text.baseline - 100
            }
        }
        return got
    }

    private fun top(v: View, grid: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== grid }.sumOf { it.top }

    /** [id]'s card, and a way to lay it out [width] px wide under a card 100 px and some tenths tall. */
    private fun draw(id: String, width: Int = 486, test: (card: View, place: (Int) -> View) -> Unit) {
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val case = ParityCase.parse(id, JSONObject(root.resolve("corpus/$id.json").readText()))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = ParityRenderer(activity, frame, root, ParityShared.load(root)).render(case, ParityReference.find(root, frame, case), drawBitmap = false).slotViews.first()
            test(card) { tenth ->
                (card.parent as? ViewGroup)?.removeView(card)
                val above = object : View(activity), ExactHeight {
                    override val exactHeightPx = 100f + tenth / 10f
                    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exactHeightPx))
                }
                val grid = HaGridLayout(activity, 1, 0, 0, true).apply { addView(above, HaGridLayout.LayoutParams(1)); addView(card, HaGridLayout.LayoutParams(1)) }
                activity.setContentView(FrameLayout(activity).apply { addView(grid, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)) })
                repeat(3) {
                    do ShadowLooper.idleMainLooper() while (GraphWork.pending.get() > 0)
                    grid.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                    grid.layout(0, 0, width, grid.measuredHeight)
                }
                grid
            }
        }
    }
}
