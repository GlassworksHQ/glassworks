/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * layout-card's columns stand where GeckoView draws them at every density: tracks, gaps, margins and paddings uncut,
 * each edge rounded once where it falls on the page (#3493). A width cut to whole px in each column put the third of
 * three 5 px too far left at 1.33x, and 1.5x hid it. The places are layout-card 2.4.7's CSS worked out for a card
 * 324 CSS px wide, as the parity run draws `layout-card-three-columns`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LayoutCardExactColumnsTest {
    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(), haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private class Block(context: android.content.Context) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 40)
    }

    /** A card as laid out: its edges in the layout-card, px, and the fraction and exact width it was told. */
    private data class Laid(val left: Int, val right: Int, val fraction: Float, val exactWidth: Float?)

    /** How many columns or rows the layout-card last laid out by [lay] has. */
    private var columns = 0

    /** [n] cards in a layout-card [css] CSS px wide that starts [origin] of a device px past the px it's drawn at. [learns]: it's told its exact width only once it's laid out. */
    private fun lay(type: String, layout: String, n: Int, css: Float, origin: Float, spans: Map<Int, String> = emptyMap(), learns: Boolean = false): List<Laid> {
        val cards = (0 until n).joinToString(",") { i -> """{"type": "tile", "entity": "light.a"${spans[i]?.let { s -> ""","view_layout": {"grid-column": "$s"}""" } ?: ""}}""" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:$type-layout", "layout": $layout, "cards": [$cards]}"""))
        val blocks = ArrayList<View>()
        val build: (CardConfig) -> View = { Block(ctx.context).also { blocks += it } }
        val exact = css * ctx.dp
        val card = LayoutCardView(ctx, config, build, widthDp = 1280)
        val row = LinearLayout(ctx.context)
        val width = ExactOrigin.roundHalfUp(origin.toDouble() + exact) - ExactOrigin.roundHalfUp(origin.toDouble())
        // Handed over as a horizontal stack hands its cards theirs.
        row.addView(object : android.widget.FrameLayout(ctx.context) {
            init { addView(card) }
        }, 0, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        val holder = row.getChildAt(0)
        holder.layoutParams = CarrierParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply { originFraction = origin; if (!learns) { exactWidthPx = exact; widthKnown = true } }
        row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        columns = card.tracks.size
        if (learns) {
            ExactOrigin.give(holder, origin, exact, widthKnown = true)
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1, MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        }
        return blocks.map { v ->
            val left = generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left }
            Laid(left, left + v.width, ExactOrigin.of(v), ExactOrigin.exactWidthOf(v))
        }
    }

    /** [want]: each card's left and right edge in the layout-card, CSS px. */
    private fun check(what: String, want: List<Pair<Double, Double>>, got: List<Laid>, origin: Float) {
        val dp = ctx.dp.toDouble()
        fun at(css: Double) = ExactOrigin.roundHalfUp(origin + css * dp)
        assertEquals("$what at ${ctx.dp}x from $origin", want.map { at(it.first) to at(it.second) }, got.map { it.left to it.right })
        for ((w, g) in want.zip(got)) {
            assertEquals("$what at ${ctx.dp}x: the card's fraction", ExactOrigin.fraction(origin + w.first * dp), g.fraction, 0.01f)
            assertEquals("$what at ${ctx.dp}x: the card's exact width", ((w.second - w.first) * dp).toFloat(), g.exactWidth ?: Float.NaN, 0.02f)
        }
    }

    private fun everyLayout() {
        for (origin in listOf(0f, 0.25f, -0.5f)) {
            // `margin: 0 4px` round the grid, and every card in `margin: 4px 4px 8px` inside its track.
            fun columns(n: Int, gap: Double): List<Pair<Double, Double>> {
                val track = (316.0 - gap * (n - 1)) / n
                return (0 until n).map { i -> (8 + i * (track + gap)).let { it to it + track - 8 } }
            }
            for ((n, template) in listOf(2 to "1fr 1fr", 3 to "1fr 1fr 1fr", 5 to "repeat(5, 1fr)")) {
                check(template, columns(n, 0.0) + columns(n, 0.0), lay("grid", """{"grid-template-columns": "$template"}""", 2 * n, 324f, origin), origin)
                check("$template with gaps", columns(n, 7.0), lay("grid", """{"grid-template-columns": "$template", "grid-gap": "7px"}""", n, 324f, origin), origin)
            }
            // A share of the grid's own width, and what's left of it.
            check("30% 1fr", listOf(8.0 to 94.8, 102.8 to 316.0), lay("grid", """{"grid-template-columns": "30% 1fr"}""", 2, 324f, origin), origin)
            // A card over two tracks and their gap, then one that starts in the third of the next row.
            val track = (316.0 - 2 * 7) / 3
            val far = 4 + 2 * (track + 7)
            check(
                "spans", listOf(8.0 to 2 * track + 7, far + 4 to far + track - 4, far + 4 to far + track - 4),
                lay("grid", """{"grid-template-columns": "1fr 1fr 1fr", "grid-gap": "7px"}""", 3, 324f, origin, mapOf(0 to "span 2", 2 to "3 / 4")), origin,
            )
            // The column layouts: as wide as fits between `width` and `max_width`, in the middle.
            check("columns", columns(3, 0.0), lay("horizontal", """{"width": 100}""", 3, 324f, origin), origin)
            check("narrow columns", listOf(58.0 to 158.0, 166.0 to 266.0), lay("horizontal", """{"width": 100, "max_width": 108}""", 2, 324f, origin), origin)
            // 600 CSS px are two columns, each 300 at least: 8 more than the margins leave, so 4 past them on both sides.
            check("two of 300", listOf(4.0 to 296.0, 304.0 to 596.0), lay("horizontal", "{}", 2, 600f, origin), origin)
        }
    }

    @Test @Config(qualifiers = "tvdpi") fun at133() = everyLayout()

    @Test @Config(qualifiers = "hdpi") fun at15() = everyLayout()

    @Test @Config(qualifiers = "420dpi") fun at2625() = everyLayout()

    /**
     * layout-card's `Math.floor(width / 300)`, at most four, from the width HA gives it. At 1.33x 900 CSS px are laid
     * out 1198 px wide, 899.9 CSS px, and at 2.625x they can be 2362, as many as 899.8: two columns, not three.
     */
    private fun asManyAsHomeAssistant() {
        for (origin in listOf(0f, 0.25f, -0.5f)) for ((css, want) in listOf(299f to 1, 300f to 1, 301f to 1, 599f to 1, 600f to 2, 601f to 2, 899f to 2, 900f to 3, 901f to 3)) {
            for (type in listOf("horizontal", "masonry")) {
                lay(type, "{}", 20, css, origin)
                assertEquals("$type columns in $css CSS px at ${ctx.dp}x from $origin", want, columns)
            }
        }
    }

    /** Told its exact width after a layout, at the same whole px, it shares that one out. */
    @Test @Config(qualifiers = "tvdpi") fun anExactWidthThatComesLater() {
        val track = 316.0 / 3
        val want = (0 until 3).map { i -> (8 + i * track).let { it to it + track - 8 } }
        check("grid", want, lay("grid", """{"grid-template-columns": "1fr 1fr 1fr"}""", 3, 324f, 0f, learns = true), 0f)
        check("columns", want, lay("horizontal", """{"width": 100}""", 3, 324f, 0f, learns = true), 0f)
    }

    @Test @Config(qualifiers = "tvdpi") fun asManyColumnsAsHomeAssistantAt133() = asManyAsHomeAssistant()

    @Test @Config(qualifiers = "420dpi") fun asManyColumnsAsHomeAssistantAt2625() = asManyAsHomeAssistant()

    /**
     * A card that hides ([View.GONE], as a `visibility` condition does it) and shows again, in a row of three. In a grid
     * the next card takes its cell, as CSS places what's shown; in the column layouts its column stays, empty.
     */
    @Test @Config(qualifiers = "tvdpi") fun aCardHiddenAndShownAgainInARow() {
        // The first of a row too: the next card stands at the grid's edge then, whatever the gap and the padding are.
        for ((layout, gap, edge) in listOf(Triple(""""grid-gap": "8px"""", 8.0, 0.0), Triple(""""padding": "4px 20px"""", 0.0, 20.0), Triple(""""grid-gap": "8px", "margin": "0 13px"""", 8.0, 9.0))) for (gone in 0..2) {
            val inner = 316 - 2 * edge
            val wide = (inner - 2 * gap) / 3
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr 1fr", $layout}, "cards": [{"type": "tile"}, {"type": "tile"}, {"type": "tile"}, {"type": "tile"}]}"""))
            val blocks = ArrayList<View>()
            val card = LayoutCardView(ctx, config, { Block(ctx.context).also { blocks += it } }, widthDp = 1280)
            blocks[gone].visibility = View.GONE
            card.measure(MeasureSpec.makeMeasureSpec(Math.round(324 * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            blocks.filter { it.visibility != View.GONE }.forEachIndexed { i, v ->
                val left = generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left }
                val want = 4 + edge + i * (wide + gap) + 4
                assertEquals("$layout, card $gone hidden: the left of the one in column $i", want * ctx.dp, left.toDouble(), 1.0)
                assertEquals("$layout, card $gone hidden: the right of the one in column $i", (want + wide - 8) * ctx.dp, (left + v.width).toDouble(), 1.0)
            }
        }
        val track = 316.0 / 3
        fun at(column: Int) = (8 + column * track).let { Math.round((it * ctx.dp)).toInt() to Math.round((it + track - 8) * ctx.dp).toInt() }
        for ((type, layout, hidden) in listOf(
            Triple("grid", """{"grid-template-columns": "1fr 1fr 1fr"}""", listOf(0 to at(0), 2 to at(1))),
            Triple("horizontal", """{"width": 100}""", listOf(0 to at(0), 2 to at(2))),
        )) {
            val cards = List(3) { """{"type": "tile", "entity": "light.a"}""" }
            val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:$type-layout", "layout": $layout, "cards": $cards}"""))
            val blocks = ArrayList<View>()
            val card = LayoutCardView(ctx, config, { Block(ctx.context).also { blocks += it } }, widthDp = 1280)
            fun places(): List<Pair<Int, Int>> {
                card.measure(MeasureSpec.makeMeasureSpec(Math.round(324 * ctx.dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                return blocks.map { v -> generateSequence(v) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left }.let { it to it + v.width } }
            }
            fun near(what: String, want: Pair<Int, Int>, got: Pair<Int, Int>) {
                assertEquals("$type, $what: left", want.first.toFloat(), got.first.toFloat(), 1f)
                assertEquals("$type, $what: right", want.second.toFloat(), got.second.toFloat(), 1f)
            }
            val shown = places()
            for (i in 0..2) near("card $i", at(i), shown[i])
            blocks[1].visibility = View.GONE
            val now = places()
            for ((i, want) in hidden) near("card $i beside a hidden one", want, now[i])
            blocks[1].visibility = View.VISIBLE
            assertEquals("$type, shown again", shown, places())
        }
    }

    /** A right-to-left page starts at the right, in the grid and in the column layouts, and its margins stay at their own side. */
    @Test @Config(qualifiers = "tvdpi") fun fromTheRight() {
        val saved = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val track = 316.0 / 3
            val want = (0 until 3).map { i -> (8 + (2 - i) * track).let { it to it + track - 8 } }
            check("grid", want, lay("grid", """{"grid-template-columns": "1fr 1fr 1fr"}""", 3, 324f, 0.25f), 0.25f)
            check("columns", want, lay("horizontal", """{"width": 100}""", 3, 324f, 0.25f), 0.25f)
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }
}
