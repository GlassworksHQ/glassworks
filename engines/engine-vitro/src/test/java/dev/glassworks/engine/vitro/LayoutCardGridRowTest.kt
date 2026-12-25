/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * layout-card's grid stretches each card to its row (CSS grid's `align-self: stretch`, #1042), and an incomplete row
 * (one card and the filler for the free track) keeps its card's own height. Android 10's LinearLayout, measured
 * without an exact height, sizes a row of `MATCH_PARENT` cards and a fixed-height filler by the filler alone, so the
 * row stretches its cards itself ([LayoutCardView.GridRow]). Run at API 29, the S1's Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class LayoutCardGridRowTest {
    private val ctx by lazy {
        VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = "http://homeassistant.local:8123",
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "made-up-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    /** A card [heightPx] tall that takes any taller height it's given, as a card's surface does. */
    private class Block(context: android.content.Context, private val heightPx: Int) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else heightPx
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
        }
    }

    private fun grid(vararg heights: Int, layout: String = """"grid-template-columns": "1fr 1fr""""): Pair<LayoutCardView, List<View>> {
        val cards = heights.joinToString(",") { """{"type": "tile", "entity": "light.h$it"}""" }
        val cfg = LovelaceParser.parseCard(
            JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {$layout}, "cards": [$cards]}"""),
        )
        val built = ArrayList<View>()
        val build: (CardConfig) -> View = { c -> Block(ctx.context, c.entity!!.removePrefix("light.h").toInt()).also { built += it } }
        val view = LayoutCardView(ctx, cfg, build, widthDp = 960)
        view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to built
    }

    @Test fun aCardBesideATallerOneGrowsToTheRow() {
        val (_, cards) = grid(165, 84)
        assertEquals(165, cards[0].height)
        assertEquals(165, cards[1].height)
    }

    @Test fun aRowWithOneCardKeepsTheCardsHeight() {
        // The free track is a filler: the card stays 165 px, not the filler's 1 px.
        val (_, cards) = grid(165)
        assertEquals(165, cards[0].height)
        // The third card starts a row of its own beside a filler, at its own height.
        val (_, three) = grid(120, 90, 150)
        assertEquals(listOf(120, 120, 150), three.map { it.height })
    }

    /** `margin: 4px 4px 8px` round every card: the space is the same between any two of them. */
    @Test fun everyCardKeepsBothItsSideMargins() {
        fun between(cards: List<View>) = cards.zipWithNext { a, b -> b.left - a.right }
        val (_, three) = grid(50, 50, 50, layout = """"grid-template-columns": "300px 300px 300px"""")
        assertEquals(listOf(8, 8), between(three))
        val (_, four) = grid(50, 50, 50, 50, layout = """"grid-template-columns": "repeat(4, 200px)", "grid-gap": "10px"""")
        assertEquals(listOf(18, 18, 18), between(four))
    }
}
