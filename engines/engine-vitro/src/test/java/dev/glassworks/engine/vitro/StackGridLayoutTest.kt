/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.sectionsMaxColumns
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/**
 * HA's stack and grid cards (`hui-stack-card`, `hui-grid-card`): the grid's square cells (HA's default), the stacks'
 * and the grid's `title`, the gaps around hidden cards, and a `position: fixed` card in a layout-card view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StackGridLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val density get() = activity.resources.displayMetrics.density

    private fun store() = EntityStore().apply {
        for (n in listOf("a", "b", "c", "d")) putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to "Lamp ${n.uppercase()}")))
        putLocal(EntityState("input_boolean.guest", "off", emptyMap()))
    }

    private fun render(store: EntityStore, viewJson: String, width: Int = 1280): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$viewJson]}""")), null)
        ShadowLooper.idleMainLooper()
        lay(vv, width)
        return vv
    }

    private fun lay(vv: VitroView, width: Int) {
        vv.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, width, 800)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun tiles(v: View) = all(v).filterIsInstance<TileCardView>()

    /** [v]'s left and top inside [ancestor]. */
    private fun offsetIn(v: View, ancestor: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var cur: View = v
        while (cur !== ancestor) {
            x += cur.left
            y += cur.top
            cur = cur.parent as View
        }
        return x to y
    }

    private fun gridView(grid: String) = """{"title": "Home", "cards": [$grid]}"""

    @Test fun gridKeepsEmptyTracksAndOnlyAllocatesOccupiedCells() {
        fun grid(columns: Int): GridCardLayout {
            val card = """{"type":"grid","columns":$columns,"cards":[{"type":"tile","entity":"light.a"},{"type":"tile","entity":"light.b"}]}"""
            return all(render(store(), gridView(card))).filterIsInstance<GridCardLayout>().single()
        }
        val eight = grid(8)
        assertEquals((eight.width - 7 * eight.gap) / 8f, eight.track, 0.01f)
        val sparse = grid(Int.MAX_VALUE)
        assertEquals(0, sparse.getChildAt(1).width)
        assertEquals(1, sparse.rowHeights.size)
    }

    @Test fun sectionsUseTheConfiguredMaximumOrTheNumberThatFits() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"type":"sections","max_columns":8}"""))
        val host = VitroView(activity, store(), 0)
        val ctx = testContext(activity)
        assertEquals(8, host.sectionsMaxColumns(view, ctx, 3200))
        assertEquals(7, host.sectionsMaxColumns(view, ctx, 2496))
        assertEquals(4, host.sectionsMaxColumns(view, ctx, 1440))
    }

    @Test
    fun aGridIsSquareUnlessTheConfigTurnsItOff() {
        // HA's `square` is on unless `square: false`: every cell is as tall as a column is wide.
        val cards = """[{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}, {"type": "tile", "entity": "light.c"}, {"type": "tile", "entity": "light.d"}]"""
        for (square in listOf("", "\"square\": true,")) {
            val vv = render(store(), gridView("""{"type": "grid", "columns": 3, $square "cards": $cards}"""))
            val shown = tiles(vv)
            assertEquals(4, shown.size)
            for (t in shown) assertTrue("square '$square': ${t.width}x${t.height}", abs(t.width - t.height) <= 1)
            // Two rows as tall as a column is wide to a fraction of a px (158.67 of a masonry column's 492), the grid's 8 px gap
            // between them, and each edge rounded where it falls.
            val grid = all(vv).filterIsInstance<GridCardLayout>().single()
            val cell = (grid.width - 2 * 8f * density) / 3
            val rows = listOf(0f to cell, cell + 8 * density to 2 * cell + 8 * density).map { (from, to) -> Math.round(from) to Math.round(to) }
            assertEquals(rows, listOf(shown[0], shown[3]).map { offsetIn(it, grid).second.let { top -> top to top + it.height } })
        }

        // `square: false`: each row as tall as its tallest card (a tile is 56 px).
        val flat = render(store(), gridView("""{"type": "grid", "columns": 3, "square": false, "cards": $cards}"""))
        for (t in tiles(flat)) {
            assertEquals(Math.round(56 * density), t.height)
            assertTrue(t.width > t.height)
        }
    }

    @Test
    fun aSquareRowGrowsToItsTallestCard() {
        // A card taller than a column is wide makes every row that tall (`grid-auto-rows: 1fr`).
        val vv = render(store(), gridView("""{"type": "grid", "columns": 6, "cards": [
            {"type": "markdown", "content": "one\n\ntwo\n\nthree\n\nfour\n\nfive\n\nsix\n\nseven"},
            {"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}, {"type": "tile", "entity": "light.c"},
            {"type": "tile", "entity": "light.d"}, {"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]}"""))
        val grid = all(vv).filterIsInstance<GridCardLayout>().single()
        val rows = grid.rowHeights
        assertEquals(2, rows.size)
        assertEquals(rows[0], rows[1])
        val t = tiles(vv)
        assertTrue("${rows[0]} > ${t[0].width}", rows[0] > t[0].width)
        for (tile in t) assertEquals(rows[0], tile.height)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStacksTitleNeverBreaksInsideAWord() {
        // `h1.card-header` has no `overflow-wrap`: "Den" in a 39 px box stays whole and runs on past it, over the gap.
        for (type in listOf("grid", "vertical-stack", "horizontal-stack")) {
            for ((title, lines) in listOf("Downstairs" to 1, "The Downstairs" to 2)) {
                val stack = """{"type": "$type", "title": "$title", "columns": 1, "square": false, "cards": [{"type": "tile", "entity": "light.a"}]}"""
                val vv = render(store(), """{"type": "panel", "cards": [{"type": "horizontal-stack", "cards": [$stack, {"type": "tile", "entity": "light.b"}]}]}""", width = 180)
                fun text() = all(vv).filterIsInstance<TextView>().single { it.textSize == 24 * density }
                val what = "$type: $title"
                assertEquals(what, lines, text().lineCount)
                assertEquals(what, title.split(' ').take(lines), text().text.toString().split('\n'))
                val row = all(vv).filterIsInstance<HorizontalStackRow>().first()
                assertTrue("$what: wider than its column", text().width > row.getChildAt(0).width)
                val cuts = generateSequence(text().parent as? View) { it.parent as? View }.takeWhile { it !== row.parent }
                    .filterIsInstance<ViewGroup>().filter { it.clipChildren || (it.clipToPadding && it.paddingLeft + it.paddingRight > 0) }
                assertEquals("$what: cut", emptyList<String>(), cuts.map { it.javaClass.simpleName }.toList())
                // With room for it, one line, and the row clips as before.
                lay(vv, 1280)
                assertEquals(what, title, text().text.toString())
                assertEquals(what, 1, text().lineCount)
                assertTrue(what, row.clipChildren)
            }
        }
    }

    @Test
    fun aHiddenCardTakesNoGridCell() {
        // `[hidden]` cards take no cell: the cards after it move up a place.
        val vv = render(store(), gridView("""{"type": "grid", "columns": 2, "square": false, "cards": [
            {"type": "tile", "entity": "light.a", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}]},
            {"type": "tile", "entity": "light.b"}, {"type": "tile", "entity": "light.c"}]}"""))
        val grid = all(vv).filterIsInstance<GridCardLayout>().single()
        val (b, c) = tiles(vv).filter { it.visibility == View.VISIBLE }
        assertEquals(0 to 0, offsetIn(b, grid))
        assertEquals(0, offsetIn(c, grid).second)
        assertEquals(1, grid.rowHeights.size)
    }

    @Test
    fun aHiddenCardLeavesNoStackGap() {
        // The stack's `gap` is between shown cards only: a hidden first card leaves none above the next.
        for (type in listOf("vertical-stack", "horizontal-stack")) {
            val vv = render(store(), gridView("""{"type": "$type", "cards": [
                {"type": "tile", "entity": "light.a", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}]},
                {"type": "tile", "entity": "light.b"}, {"type": "tile", "entity": "light.c"}]}"""))
            val (_, b, c) = tiles(vv)
            val stack = b.parent as View
            assertEquals(type, 0 to 0, offsetIn(b, stack))
            val gap = Math.round(8 * density)
            if (type == "vertical-stack") assertEquals(b.height + gap, offsetIn(c, stack).second)
            else assertEquals(b.width + gap, offsetIn(c, stack).first)
        }
    }

    @Test
    fun aHorizontalStackRoundsEachCardsEdgesAsGeckoViewDoes() {
        // #2206: hui-horizontal-stack-card's cards are `flex: 1 1 0` shares of the width less the 8 px gap. In 151 px
        // each is 71.5 px: GeckoView rounds each edge, [0, 72) and [80, 151); a LinearLayout's weights floored the
        // first share, [0, 71) and [79, 151) (the census card at w150 and 1.5x: the second stack a device px left).
        val vv = render(store(), gridView("""{"type": "horizontal-stack", "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]}"""))
        val first = tiles(vv).first()
        var parent = first.parent
        while (!(parent is android.widget.LinearLayout && parent.orientation == android.widget.LinearLayout.HORIZONTAL && parent.childCount == 2)) parent = (parent as View).parent
        val stack = parent as android.widget.LinearLayout
        fun place(rtl: Boolean): List<Pair<Int, Int>> {
            stack.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            val width = 151 + stack.paddingLeft + stack.paddingRight
            stack.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
            stack.layout(0, 0, width, 200)
            return (0 until 2).map { stack.getChildAt(it) }.map { it.left - stack.paddingLeft to it.right - stack.paddingLeft }
        }
        assertEquals(listOf(0 to 72, 80 to 151), place(rtl = false))
        // Mirrored: the first card is the rightmost, [79.5, 151), and its left edge rounds to 80. (An app that doesn't
        // say it supports RTL never lays out right to left.)
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            assertEquals(listOf(80 to 151, 0 to 72), place(rtl = true))
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    /** A [HorizontalStackRow] of [n] plain cards with an 8 px gap, laid out [width] px wide: each card's [left, right). */
    private fun rowEdges(n: Int, width: Int, rtl: Boolean = false, parent: android.widget.FrameLayout? = null): List<Pair<Int, Int>> {
        val row = dev.glassworks.engine.vitro.ui.HorizontalStackRow(activity, 8).apply {
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(8, 0) }
            showDividers = android.widget.LinearLayout.SHOW_DIVIDER_MIDDLE
            repeat(n) { addView(View(activity), android.widget.LinearLayout.LayoutParams(0, 20, 1f)) }
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        }
        val root: View = parent?.apply { addView(row, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, 20)) } ?: row
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(20, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 20)
        return (0 until n).map { row.getChildAt(it) }.map { it.left to it.right }
    }

    @Test
    fun aHorizontalStackRoundsItsEdgesExactlyWhereAFloatWouldMissATie() {
        // CodeRabbit on #2841: 405 px, an 8 px gap and six cards put the third card's end at exactly 198.5, which a
        // float reads as 198.49998: 198, a 60 px card, and the fourth a px early. Ties round up, as GeckoView's do.
        val ltr = listOf(0 to 61, 69 to 130, 138 to 199, 207 to 267, 275 to 336, 344 to 405)
        assertEquals(ltr, rowEdges(6, 405))
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            // Mirrored, each physical edge rounds where it falls: here, the left-to-right cards in reverse.
            assertEquals(ltr.reversed(), rowEdges(6, 405, rtl = true))
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun aHorizontalStackSharesItsSectionCardsExactWidth() {
        // A row spanning a section card 150.8 CSS px wide (its track in GeckoView; the card is laid out 151 px) shares
        // 150.8: [0, 71.4) and [79.4, 150.8), so [0, 71) and [79, 151), where its whole 151 px gives [0, 72) and [80, 151).
        // At 1.5x a 497.8 CSS px card is 746.7 px: GeckoView's second card there starts at 379, not 380.
        fun card() = android.widget.FrameLayout(activity).apply {
            layoutParams = dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12).apply { exactWidthCss = 150.8f }
        }
        assertEquals(listOf(0 to 71, 79 to 151), rowEdges(2, 151, parent = card()))
        // Inside a card not that width (a nested stack's share), the row's own whole px.
        assertEquals(listOf(0 to 76, 84 to 160), rowEdges(2, 160, parent = card()))
    }

    @Test
    fun aHorizontalStackNarrowerThanItsGapsGivesItsCardsNoWidth() {
        // Three cards and two 8 px gaps in 10 px: CSS's `flex: 1 1 0` cards shrink to nothing and the gaps overflow.
        // A negative share must not become a negative width (-1 and -2 are MATCH_PARENT and WRAP_CONTENT).
        val row = dev.glassworks.engine.vitro.ui.HorizontalStackRow(activity, 8)
        repeat(3) { row.addView(View(activity), android.widget.LinearLayout.LayoutParams(0, 20, 1f)) }
        row.measure(View.MeasureSpec.makeMeasureSpec(10, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(20, View.MeasureSpec.EXACTLY))
        assertEquals(listOf(0, 0, 0), (0 until 3).map { (row.getChildAt(it).layoutParams as android.widget.LinearLayout.LayoutParams).width })
        assertEquals(listOf(0, 0, 0), (0 until 3).map { row.getChildAt(it).measuredWidth })
    }

    @Test
    fun stacksAndTheGridShowTheirTitleAsHaDoes() {
        for (type in listOf("vertical-stack", "horizontal-stack", "grid")) {
            val vv = render(store(), gridView("""{"type": "$type", "title": "Lights", "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]}"""))
            val title = all(vv).filterIsInstance<TextView>().single { it.text.toString() == "Lights" }
            // h1.card-header: 24 px, `padding: 24px 16px 16px`, above the cards.
            assertEquals(type, 24f * density, title.textSize, 0.5f)
            assertEquals(Math.round(24 * density), title.paddingTop)
            assertEquals(Math.round(16 * density), title.paddingBottom)
            assertEquals(Math.round(16 * density), title.paddingStart)
            // A vertical stack's title is in a block that reports its exact height (#2475): the host is its parent then.
            val host = (title.parent as View).let { if (it is dev.glassworks.engine.vitro.ui.ExactTextBlock) it.parent as View else it }
            val firstTile = tiles(vv).first()
            assertEquals(type, title.height, offsetIn(firstTile, host).second)
        }
        // No title, no header.
        val untitled = render(store(), gridView("""{"type": "vertical-stack", "title": "", "cards": [{"type": "tile", "entity": "light.a"}]}"""))
        assertFalse(all(untitled).filterIsInstance<TextView>().any { it.paddingTop == Math.round(24 * density) && it.textSize == 24f * density })
    }

    @Test
    fun aTitledSquareGridKeepsItsCellsSquare() {
        val vv = render(store(), gridView("""{"type": "grid", "title": "Lights", "columns": 2, "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]}"""))
        for (t in tiles(vv)) assertTrue("${t.width}x${t.height}", abs(t.width - t.height) <= 1)
    }

    @Test
    fun aFixedCardInALayoutCardViewIsPinned() {
        // card-mod `position: fixed` in a layout-card view: the card goes to the overlay (as in the masonry, sidebar
        // and sections views), and its host keeps an empty slot in the layout.
        for (layout in listOf("custom:masonry-layout", "custom:grid-layout", "custom:vertical-layout", "custom:horizontal-layout")) {
            val vv = render(store(), """{"title": "Home", "type": "$layout", "cards": [
                {"type": "tile", "entity": "light.a", "name": "Scrolling"},
                {"type": "tile", "entity": "light.b", "name": "Pinned",
                 "card_mod": {"style": "ha-card { position: fixed; right: 24px; bottom: 24px; width: 132px; }"}},
                {"type": "tile", "entity": "light.c", "name": "After"}]}""")
            val pinned = tiles(vv.overlayLayer)
            assertEquals(layout, 1, pinned.size)
            assertTrue(layout, all(vv.overlayLayer).filterIsInstance<TextView>().any { it.text.toString() == "Pinned" })
            val scrolling = tiles(vv).filter { it !in pinned }
            assertEquals(layout, 2, scrolling.size)
            // The empty slot it leaves, as HA lays it out (the view-layout-fixed parity cases): in a column its margins
            // collapse through it, so the next card sits the usual 8 px below; the grid keeps its cell, 4 + 8 px of
            // margins, between the two cards' own margins (8 below, 4 above).
            val (before, after) = scrolling.map { offsetIn(it, vv).second }
            val gap = after - before - scrolling[0].height
            when (layout) {
                "custom:masonry-layout", "custom:vertical-layout" -> assertEquals(layout, Math.round(8 * density), gap)
                "custom:grid-layout" -> assertEquals(layout, Math.round(24 * density), gap)
            }
        }
    }

    @Test
    fun aPinnedSlotsVisibilityListenerEndsWithTheView() {
        // A pinned card with a visibility condition leaves a slot that follows it too. That slot must be in the tree
        // (attached with its column), so its store listener ends when the view is detached, in every layout.
        @Suppress("UNCHECKED_CAST")
        fun listeners(store: EntityStore, id: String): Int =
            (EntityStore::class.java.getDeclaredField("listeners").apply { isAccessible = true }.get(store) as Map<String, List<*>>)[id]?.size ?: 0
        for (layout in listOf("custom:masonry-layout", "custom:grid-layout", "custom:vertical-layout", "custom:horizontal-layout")) {
            val store = store()
            val vv = render(store, """{"title": "Home", "type": "$layout", "cards": [
                {"type": "tile", "entity": "light.a"},
                {"type": "tile", "entity": "light.b", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}],
                 "card_mod": {"style": "ha-card { position: fixed; bottom: 0; }"}}]}""")
            activity.setContentView(vv)
            ShadowLooper.idleMainLooper()
            val slot = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.LayoutCardView.PinnedSlot>().single()
            assertTrue(layout, slot.isAttachedToWindow)
            assertTrue(layout, listeners(store, "input_boolean.guest") > 0)
            // Hidden with its card, and there with it once the condition is met.
            assertEquals(layout, View.GONE, slot.visibility)
            val pinned = tiles(vv.overlayLayer).single()
            assertFalse(layout, pinned.isShown)
            store.putLocal(EntityState("input_boolean.guest", "on", emptyMap()))
            ShadowLooper.idleMainLooper()
            assertEquals(layout, View.VISIBLE, slot.visibility)
            assertTrue(layout, slot.isAttachedToWindow)
            assertTrue(layout, pinned.isShown)
            activity.setContentView(View(activity))
            ShadowLooper.idleMainLooper()
            assertEquals(layout, 0, listeners(store, "input_boolean.guest"))
        }
    }

    /** Home Assistant gives a view's layout its cards in hui-cards, which read `visibility`; a layout-card in a view makes its own without. */
    @Test
    fun aCardsVisibilityCountsInALayoutCardViewAndNotInALayoutCard() {
        val cards = """[{"type": "tile", "entity": "light.a"},
            {"type": "tile", "entity": "light.b", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}]}]"""
        for (layout in listOf("masonry", "grid", "vertical", "horizontal")) {
            val store = store()
            val vv = render(store, """{"title": "Home", "type": "custom:$layout-layout", "cards": $cards}""")
            activity.setContentView(vv)
            ShadowLooper.idleMainLooper()
            assertEquals(layout, listOf(true, false), tiles(vv).map { it.isShown })
            store.putLocal(EntityState("input_boolean.guest", "on", emptyMap()))
            ShadowLooper.idleMainLooper()
            assertEquals(layout, listOf(true, true), tiles(vv).map { it.isShown })
            val card = render(store(), """{"title": "Home", "cards": [{"type": "custom:layout-card", "layout_type": "$layout", "cards": $cards}]}""")
            activity.setContentView(card)
            ShadowLooper.idleMainLooper()
            assertEquals("$layout, in a card", listOf(true, true), tiles(card).map { it.isShown })
        }
    }

    @Test
    fun aFixedFirstCardRaisesTheColumnsTopMargin() {
        // Its empty slot's 8 px bottom margin collapses with the next card's 4 px top margin: 8 px above the first.
        fun firstTop(cards: String) = render(store(), """{"title": "Home", "type": "custom:masonry-layout", "cards": [$cards]}""")
            .let { vv -> tiles(vv).first { it.parent !== vv.overlayLayer }.let { offsetIn(it, vv).second } }
        val plain = firstTop("""{"type": "tile", "entity": "light.a"}""")
        val pinnedFirst = firstTop("""{"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { position: fixed; bottom: 0; }"}},
            {"type": "tile", "entity": "light.a"}""")
        assertEquals(Math.round(4 * density), pinnedFirst - plain)
    }
}
