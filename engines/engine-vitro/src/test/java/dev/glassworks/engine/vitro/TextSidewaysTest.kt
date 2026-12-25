/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ForecastLabelsRow
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCentre
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Texts stand sideways where their exact widths put them, not where whole px add up to (#3003): up to 2 px off on a 1.5x panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextSidewaysTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun forget() = HaLocale.reset()

    private fun exact(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
    private fun lay(v: View, width: Int) {
        v.measure(exact(width), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        v.draw(Canvas(Bitmap.createBitmap(v.width, maxOf(1, v.height), Bitmap.Config.ARGB_8888)))
    }
    private fun inBothDirections(check: (rtl: Boolean) -> Unit) = listOf(false, true).forEach { rtl ->
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        check(rtl)
    }

    /** Where [v]'s one line starts in [root] and how wide it is, px, as it's drawn. */
    private fun line(v: TextView, root: View): Pair<Float, Float> {
        var x = 0f
        var at: View = v
        while (at !== root) { x += at.left + at.translationX; at = at.parent as View }
        val l = v.layout
        val inside = if (GeckoTextCentre.isHorizontallyCentred(v.gravity, v.layoutDirection)) {
            GeckoTextCentre.androidCentredLeft(l, v.width - v.compoundPaddingLeft - v.compoundPaddingRight, v.paint)
        } else l.getLineLeft(0)
        return x + v.compoundPaddingLeft + inside + ((v as? GeckoCutText)?.textOriginPx ?: 0f) to android.text.Layout.getDesiredWidth(v.text, v.paint)
    }
    private fun middle(v: TextView, root: View) = line(v, root).let { (x, w) -> x + w / 2f }

    /** Seven days under seven bars, in a feature whose exact box starts half a px in: each label's middle is its bar's. */
    @Test fun forecastLabelsStandUnderTheirBars() = inBothDirections { rtl ->
        val row = ForecastLabelsRow(testContext(activity, EntityStore()))
        val days = listOf("T", "F", "S", "S", "M", "T", "W")
        row.setEqual(days)
        lay(row, 332)
        for ((origin, track) in listOf(0f to 332f, 0.5f to 331.2f)) {
            row.setTrack(origin, track)
            lay(row, 332)
            for (i in days.indices) {
                val bar = (if (rtl) days.lastIndex - i else i) + 0.5f
                assertEquals("$i in $track, rtl $rtl", origin + bar * track / days.size, middle(row.getChildAt(i) as TextView, row), 0.1f)
            }
        }
        row.setSpaceBetween(listOf("6 AM", "12 PM", "6 PM", "12 AM"))
        lay(row, 332)
        val lines = (0 until 4).map { line(row.getChildAt(it) as TextView, row) }.sortedBy { it.first }
        assertEquals("the first starts the row", 0.5f, lines.first().first, 0.1f)
        assertEquals("the last ends it", 331.7f, lines.last().let { it.first + it.second }, 0.1f)
        val gaps = lines.zipWithNext { a, b -> b.first - a.first - a.second }
        for (g in gaps) assertEquals("the room between them is the same: $gaps", gaps[0], g, 0.1f)
    }

    /** A centered row of names, each a fraction of a px wide: as much room before the first toggle as after the last name. */
    @Test fun aLegendsRowIsCenteredByItsNamesOwnWidths() = inBothDirections { rtl ->
        val ctx = testContext(activity, EntityStore())
        assertTrue(ctx.touch)
        val legend = ChartLegendView(ctx)
        val names = listOf("Battery charge", "Low tariff", "Solar", "Battery discharge")
        legend.setItems(names.map { LegendItem(it, it, 0xFF4269D0.toInt(), null) })
        lay(legend, 1100)
        val texts = ParityViews.all(legend).filterIsInstance<TextView>().filter { it.text.toString() in names && it.width > 0 }.toList()
        assertEquals(names.size, texts.size)
        assertEquals("one row", 1, texts.map { (it.parent as View).top }.distinct().size)
        val ends = texts.map { t ->
            val (x, w) = line(t, legend)
            // On a touch screen: 11 px, its toggle and 4 px more.
            val before = listOf(11f, 18f, 4f).sumOf { Math.round(it * ctx.dp) }
            if (rtl) x to x + w + before else x - before to x + w
        }.sortedBy { it.first }
        assertEquals("rtl $rtl: $ends", ends.first().first, 1100 - ends.last().second, 0.1f)
        val gaps = ends.zipWithNext { a, b -> b.first - a.second }
        for (g in gaps) assertEquals("the same gap between them: $gaps", gaps[0], g, 0.1f)
    }

    /** A vertical tile's two lines are centered on each other to a fraction of a px, however wide they are. */
    @Test fun aVerticalTilesLinesAreCenteredExactly() {
        for ((name, state) in listOf("Movie night" to "on", "Office Blind" to "off", "A" to "on")) {
            val store = EntityStore().apply { putLocal(EntityState("switch.a", state, mapOf("friendly_name" to name))) }
            val card = TileCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.a","vertical":true}""")))
            activity.setContentView(FrameLayout(activity).apply { addView(card) })
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            lay(card, 369)
            val lines = listOf(card.titleView, card.stateView)
            for (t in lines) {
                assertTrue((t as GeckoCutText).centreExactly)
                val (x, w) = line(t, t)
                assertEquals("$name: \"${t.text}\" in its box", (t.width - w) / 2f, x, 0.1f)
            }
        }
    }
}
