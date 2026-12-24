/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CssMinContent
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView.GridItem
import dev.glassworks.engine.vitro.cards.LayoutCardView.Track
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * layout-card's grid sizes its columns as CSS Grid does: a bare `1fr` is `minmax(auto, 1fr)`, so a column is never
 * narrower than the min-content of a card in it (css-grid-1 §7.2.4 and §11.7). HA's `1fr 1fr` round a Mushroom lock
 * card at 150 px gives the card's column its whole min-content and lets the grid overflow; Vitro split the width in
 * halves (device parity run: `x-layout-card-island-*` at w150). `minmax(0, 1fr)` keeps its 0 minimum.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class LayoutCardMinContentTest {
    private val fr = Track(1f, 0f, autoMin = true)

    @Test fun aColumnKeepsTheMinContentOfItsCard() {
        // 150 px, the lock card's min-content 230 (margins included): its column takes 230, the other nothing.
        assertArrayEquals(floatArrayOf(230f, 0f), LayoutCardView.trackSizes(listOf(fr, fr), 0f, 150f, listOf(GridItem(0, 1, 230f))), 0.01f)
        // Two cards wider than their halves: each keeps its own min-content, and the grid overflows.
        assertArrayEquals(
            floatArrayOf(170f, 160f),
            LayoutCardView.trackSizes(listOf(fr, fr), 0f, 316f, listOf(GridItem(0, 1, 170f), GridItem(1, 1, 160f))), 0.01f,
        )
        // One card wider than its half: it keeps its min-content, the other column takes the rest.
        assertArrayEquals(
            floatArrayOf(170f, 146f),
            LayoutCardView.trackSizes(listOf(fr, fr), 0f, 316f, listOf(GridItem(0, 1, 170f), GridItem(1, 1, 100f))), 0.01f,
        )
        // Cards narrower than their share change nothing.
        assertArrayEquals(
            floatArrayOf(158f, 158f),
            LayoutCardView.trackSizes(listOf(fr, fr), 0f, 316f, listOf(GridItem(0, 1, 120f), GridItem(1, 1, 100f))), 0.01f,
        )
    }

    @Test fun aZeroMinimumAndFixedTracksIgnoreTheCards() {
        val zero = LayoutCardView.parseColumns("minmax(0, 1fr) minmax(0, 1fr)", 150)
        assertEquals(listOf(Track(1f, 0f), Track(1f, 0f)), zero)
        assertArrayEquals(floatArrayOf(75f, 75f), LayoutCardView.trackSizes(zero, 0f, 150f, listOf(GridItem(0, 1, 230f))), 0.01f)
        // A fixed track takes its size; the `fr` one the rest, past the gutter.
        val mixed = LayoutCardView.parseColumns("100px 1fr", 300)
        assertArrayEquals(floatArrayOf(100f, 192f), LayoutCardView.trackSizes(mixed, 8f, 300f, listOf(GridItem(0, 1, 150f))), 0.01f)
        // `minmax(200px, 1fr)` keeps 200 even where its share is less.
        val floor = LayoutCardView.parseColumns("minmax(200px, 1fr) 1fr", 300)
        assertArrayEquals(floatArrayOf(200f, 100f), LayoutCardView.trackSizes(floor, 0f, 300f, emptyList()), 0.01f)
        // `minmax(auto, 1fr)` is a bare `1fr`.
        assertEquals(fr, LayoutCardView.parseColumns("minmax(auto, 1fr)", 300)[0])
    }

    @Test fun aFixedMaximumIsAGrowthLimit() {
        // #814 (layout-card grid): `minmax(100px, 300px)` starts at 100 and grows toward 300 only as far as the width
        // allows (css-grid-1 §11.6), where Vitro made it 300 wide at every width. Each size is Chromium's (2026-12-16).
        val pair = LayoutCardView.parseColumns("minmax(100px, 300px) minmax(100px, 300px)", 400)
        assertEquals(listOf(Track(0f, 100f, maxDp = 300f), Track(0f, 100f, maxDp = 300f)), pair)
        assertArrayEquals(floatArrayOf(200f, 200f), LayoutCardView.trackSizes(pair, 0f, 400f, emptyList()), 0.01f)
        assertArrayEquals(floatArrayOf(195f, 195f), LayoutCardView.trackSizes(pair, 10f, 400f, emptyList()), 0.01f)
        assertArrayEquals(floatArrayOf(300f, 300f), LayoutCardView.trackSizes(pair, 0f, 800f, emptyList()), 0.01f)
        assertArrayEquals(floatArrayOf(100f, 100f), LayoutCardView.trackSizes(pair, 0f, 150f, emptyList()), 0.01f)
        // Equal shares, each track stopping at its own limit.
        val uneven = LayoutCardView.parseColumns("minmax(100px, 150px) minmax(100px, 300px)", 400)
        assertArrayEquals(floatArrayOf(150f, 250f), LayoutCardView.trackSizes(uneven, 0f, 400f, emptyList()), 0.01f)
        val fixedFirst = LayoutCardView.parseColumns("200px minmax(100px, 400px)", 450)
        assertArrayEquals(floatArrayOf(200f, 250f), LayoutCardView.trackSizes(fixedFirst, 0f, 450f, emptyList()), 0.01f)
        // The growth comes before the `fr` track's share: what an 80 px card in the `fr` track keeps is all it gets.
        val withFr = LayoutCardView.parseColumns("minmax(100px, 300px) 1fr", 300)
        assertArrayEquals(floatArrayOf(300f, 0f), LayoutCardView.trackSizes(withFr, 0f, 300f, emptyList()), 0.01f)
        assertArrayEquals(floatArrayOf(220f, 80f), LayoutCardView.trackSizes(withFr, 0f, 300f, listOf(GridItem(1, 1, 80f))), 0.01f)
        assertArrayEquals(floatArrayOf(300f, 300f), LayoutCardView.trackSizes(withFr, 0f, 600f, emptyList()), 0.01f)
        // A percentage maximum is a growth limit too.
        val percent = LayoutCardView.parseColumns("minmax(0px, 50%) 1fr", 800)
        assertArrayEquals(floatArrayOf(400f, 400f), LayoutCardView.trackSizes(percent, 0f, 800f, emptyList()), 0.01f)
        // An `auto` minimum under a fixed maximum is the card's min-content clamped to it.
        val auto = LayoutCardView.parseColumns("minmax(auto, 200px) 1fr", 300)
        assertEquals(Track(0f, 0f, autoMin = true, maxDp = 200f), auto[0])
        assertArrayEquals(floatArrayOf(200f, 100f), LayoutCardView.trackSizes(auto, 0f, 300f, listOf(GridItem(0, 1, 250f))), 0.01f)
        assertArrayEquals(floatArrayOf(200f, 100f), LayoutCardView.trackSizes(auto, 0f, 300f, listOf(GridItem(0, 1, 50f))), 0.01f)
        // auto-fill counts a track at its fixed maximum (§7.2.3.2): three of `minmax(200px, 300px)` in 1000, at 300.
        val fill = LayoutCardView.parseColumns("repeat(auto-fill, minmax(200px, 300px))", 1000, 20f)
        assertEquals(3, fill.size)
        assertArrayEquals(floatArrayOf(300f, 300f, 300f), LayoutCardView.trackSizes(fill, 20f, 1000f, emptyList()), 0.01f)
        // A maximum below the minimum is the minimum.
        assertEquals(Track(0f, 300f), LayoutCardView.parseColumns("minmax(300px, 100px)", 800)[0])
    }

    @Test fun aSpanningCardWidensItsAutoMinimumTracksUpToTheirLimits() {
        // css-grid-1 §11.5 step 3: a card spanning tracks with an `auto` minimum and no flexible one raises their base
        // sizes by its min-content, shared equally and each stopping at its growth limit, its automatic minimum
        // clamped to the sum of the tracks' fixed maxima (§6.6). Each size is Chromium's (2026-12-16).
        val pair = LayoutCardView.parseColumns("minmax(auto, 200px) minmax(auto, 200px)", 100)
        assertArrayEquals(floatArrayOf(150f, 150f), LayoutCardView.trackSizes(pair, 0f, 100f, listOf(GridItem(0, 2, 300f))), 0.01f)
        assertArrayEquals(floatArrayOf(145f, 145f), LayoutCardView.trackSizes(pair, 10f, 100f, listOf(GridItem(0, 2, 300f))), 0.01f)
        // Wide enough, the maximize step takes both to their limits.
        assertArrayEquals(floatArrayOf(200f, 200f), LayoutCardView.trackSizes(pair, 0f, 500f, listOf(GridItem(0, 2, 300f))), 0.01f)
        // A 500 px card's minimum is clamped to the 400 the two can reach.
        assertArrayEquals(floatArrayOf(200f, 200f), LayoutCardView.trackSizes(pair, 0f, 100f, listOf(GridItem(0, 2, 500f))), 0.01f)
        // A track at its limit passes the rest of the share on: 150 100.
        val uneven = LayoutCardView.parseColumns("minmax(auto, 200px) minmax(auto, 100px)", 100)
        assertArrayEquals(floatArrayOf(150f, 100f), LayoutCardView.trackSizes(uneven, 0f, 100f, listOf(GridItem(0, 2, 250f))), 0.01f)
        // Only tracks with an `auto` minimum take it: a fixed track or a fixed minimum keeps its size.
        val fixed = LayoutCardView.parseColumns("minmax(auto, 200px) 100px", 100)
        assertArrayEquals(floatArrayOf(200f, 100f), LayoutCardView.trackSizes(fixed, 0f, 100f, listOf(GridItem(0, 2, 300f))), 0.01f)
        val fixedMin = LayoutCardView.parseColumns("minmax(auto, 200px) minmax(100px, 300px)", 100)
        assertArrayEquals(floatArrayOf(200f, 100f), LayoutCardView.trackSizes(fixedMin, 0f, 100f, listOf(GridItem(0, 2, 300f))), 0.01f)
        // After the cards in one track: 180 first, then the spanning card's 120 shared, the first stopping at 200.
        assertArrayEquals(
            floatArrayOf(200f, 100f),
            LayoutCardView.trackSizes(pair, 0f, 100f, listOf(GridItem(0, 2, 300f), GridItem(0, 1, 180f))), 0.01f,
        )
        // Spanning a flexible track, the card has no automatic minimum (§6.6): the maximize step alone, 100 0.
        val withFr = LayoutCardView.parseColumns("minmax(auto, 200px) 1fr", 100)
        assertArrayEquals(floatArrayOf(100f, 0f), LayoutCardView.trackSizes(withFr, 0f, 100f, listOf(GridItem(0, 2, 300f))), 0.01f)
    }

    @Test fun aSpanningCardOverFlexibleTracksHasNoAutomaticMinimum() {
        // css-grid-1 §6.6: a card spanning several tracks of which one is flexible has an automatic minimum of 0, so
        // a 260 px card over two of 3 x 1fr in 300 px leaves them 100 each and overflows (Chromium: 100px 100px 100px).
        assertArrayEquals(
            floatArrayOf(100f, 100f, 100f),
            LayoutCardView.trackSizes(listOf(fr, fr, fr), 0f, 300f, listOf(GridItem(0, 2, 260f))), 0.01f,
        )
        // An explicit min-width of 260 still counts: what the two lack goes to them by flex factor, and the fr found
        // again leaves the third 40 (Chromium: 130px 130px 40px).
        assertArrayEquals(
            floatArrayOf(130f, 130f, 40f),
            LayoutCardView.trackSizes(listOf(fr, fr, fr), 0f, 300f, listOf(GridItem(0, 2, 260f, explicitMinDp = 260f))), 0.01f,
        )
        // The same card alone in the first track keeps its min-content (Chromium: 260px 20px 20px).
        assertArrayEquals(
            floatArrayOf(260f, 20f, 20f),
            LayoutCardView.trackSizes(listOf(fr, fr, fr), 0f, 300f, listOf(GridItem(0, 1, 260f))), 0.01f,
        )
    }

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

    /** A card that knows its min-content, as an island does once its page reports it. */
    private class MinCard(context: android.content.Context, var minPx: Int) : View(context), CssMinContent {
        var asked = false
        override fun minContentWidthPx() = minPx
        override fun wantMinContent() { asked = true }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 80)
    }

    private fun layoutCard(template: String, widthPx: Int, vararg mins: Int): Pair<LayoutCardView, List<View>> {
        val cards = mins.indices.joinToString(",") { """{"type": "custom:made-up-card", "n": $it}""" }
        val cfg = LovelaceParser.parseCard(
            JSONObject("""{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "$template"}, "cards": [$cards]}"""),
        )
        val built = ArrayList<View>()
        // The second card sits in a frame, as a card-mod `margin` puts one: its min-content is found through it.
        val build: (CardConfig) -> View = { c ->
            val n = c.raw.optInt("n")
            val card = MinCard(ctx.context, mins[n])
            built += card
            if (n == 1) FrameLayout(ctx.context).apply { addView(card) } else card
        }
        val view = LayoutCardView(ctx, cfg, build, widthDp = widthPx)
        view.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to built
    }

    @Test fun aCardWiderThanItsHalfKeepsItsMinContent() {
        // 150 wide, grid-layout's 4 + 4 margin round it: 142 inside. Cards' margins 4 + 4 in each track.
        val (_, cards) = layoutCard("1fr 1fr", 150, 220, 0)
        assertTrue((cards[0] as MinCard).asked)
        assertTrue("found through the frame", (cards[1] as MinCard).asked)
        // The first card is as wide as its min-content; the second gets the 0 its track has left.
        assertEquals(220, cards[0].width)
        assertEquals(0, cards[1].width)
    }

    @Test fun aMinContentThatArrivesLaterResizesTheColumns() {
        val (grid, cards) = layoutCard("1fr 1fr", 300, 0, 0)
        // 300 less grid-layout's 8 px, halves of 146 less the cards' 8 px margins.
        assertEquals(138, cards[0].width)
        // The page's report: the island takes it and asks for a layout, as WebIslandCardView does.
        (cards[0] as MinCard).minPx = 200
        cards[0].requestLayout()
        grid.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals(200, cards[0].width)
        // 292 - 208 = 84 for the second track, less its margins.
        assertEquals(76, cards[1].width)
    }

    @Test fun aZeroMinimumNeverAsks() {
        val (_, cards) = layoutCard("minmax(0, 1fr) minmax(0, 1fr)", 150, 220, 0)
        assertTrue(cards.none { (it as MinCard).asked })
        assertEquals(cards[0].width, cards[1].width)
    }

    @Test fun anIslandMeasuresItsMinContentAgainWhenAFontArrives() {
        // Device run 46832386994: a Mushroom lock card in a Glass theme (Inter) reported its min-content before Inter loaded,
        // Roboto's 7 css px narrower, and never again, so its `1fr` column came out narrower than HA's (x-layout-card-island-*-glass).
        val html = WebIslandCardView.buildIslandHtml(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}""")))
        assertTrue("on every batch of fonts that finishes", html.contains("document.fonts.addEventListener('loadingdone', fontsMoved)"))
        assertTrue("and for those already loading", html.contains("document.fonts.ready.then(fontsMoved)"))
        assertTrue("the forced report", html.contains("if (resizeNow) resizeNow(true)"))
    }
}
