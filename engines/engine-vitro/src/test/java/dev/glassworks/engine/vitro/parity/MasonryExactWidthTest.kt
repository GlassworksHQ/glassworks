/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.GaugeCardView
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testTheme
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.SidebarColumnsLayout
import dev.glassworks.engine.vitro.ui.SidebarStackLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.floor
import org.junit.Rule
import dev.glassworks.engine.vitro.GraphWorkDrainRule

/**
 * A masonry or sidebar view's columns tell their cards how wide they are to a fraction of a px (#4446), so a card whose height
 * follows its width has GeckoView's height there as it has in a section, and what's under it doesn't drift.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class MasonryExactWidthTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp", "brightness" to 128)))
        putLocal(EntityState("sensor.a", "65", mapOf("friendly_name" to "Tank", "unit_of_measurement" to "%")))
        putLocal(EntityState("plant.a", "ok", mapOf("friendly_name" to "Fern", "moisture" to 40, "unit_of_measurement_dict" to mapOf("moisture" to "%"))))
    }
    private val ctx = testContext(activity, store, theme = testTheme())

    private fun config(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))

    /** Cards whose height follows their width. */
    private val kinds: Map<String, () -> View> = mapOf(
        "button" to { ButtonCardView(ctx, config("""{"type":"button","entity":"light.a"}""")) },
        "gauge" to { GaugeCardView(ctx, config("""{"type":"gauge","entity":"sensor.a"}""")) },
        "light" to { LightCardView(ctx, config("""{"type":"light","entity":"light.a"}""")) },
        "plant-status" to { PlantStatusCardView(ctx, config("""{"type":"plant-status","entity":"plant.a"}""")) },
        "picture-entity" to { PictureCardView(ctx, config("""{"type":"picture-entity","entity":"light.a","image":"/local/a.png","aspect_ratio":"16:9"}""")) },
    )

    /** A section's cell is a whole number of app units (1/40 px here) wide, a third of the page's px isn't. */
    private val near = 0.02

    private fun rhu(x: Double) = floor(x + 0.5 + 1e-6).toInt()

    /** A card in the wrapper a view puts it in, which counts how often it's measured. */
    private class Counted(context: Context, card: View) : FrameLayout(context) {
        var measures = 0

        init { addView(card, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measures++
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** A column with its cards in the view's own margins, 4 px round them and 8 under. */
    private fun column(cards: List<View>) = CardColumn(activity, 6, 0).apply {
        for (c in cards) addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(6, 6, 6, 12) })
    }

    private fun masonry(columns: List<List<View>>) = MasonryColumnsLayout(activity) { 750 }.apply {
        setPadding(6, 6, 6, 0)
        for (cards in columns) addView(column(cards), LinearLayout.LayoutParams(0, WRAP_CONTENT))
    }

    private fun View.pass(px: Int) {
        ShadowLooper.idleMainLooper()
        measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun show(view: View) = activity.setContentView(FrameLayout(activity).apply { addView(view) })

    private fun exact(card: View) = ExactHeight.of(card, card.measuredHeight)

    private fun cards(row: MasonryColumnsLayout, column: Int) = (row.getChildAt(column) as CardColumn).let { c -> (0 until c.childCount).map(c::getChildAt) }

    /** [make]'s exact height in a section's cell as wide as one of [shown] columns of a [page] px page leaves a card. */
    private fun inASection(make: () -> View, page: Int, shown: Int): Double {
        val card = make()
        val cells = page - 12 - 12 * shown
        val grid = HaGridLayout(activity, shown, 0, 0, false).apply { addView(card, HaGridLayout.LayoutParams(1)) }
        show(grid)
        repeat(3) { grid.pass(cells) }
        return exact(card)
    }

    @Test
    fun aCardIsAsTallInAColumnAsInASectionsCellOfItsWidth() {
        for ((name, make) in kinds) for ((page, shown) in listOf(720 to 1, 1069 to 2, 1069 to 3, 1080 to 2, 1493 to 4)) {
            val row = masonry(List(shown) { listOf(make(), make(), make()) })
            show(row)
            // The first pass has it right already.
            row.pass(page)
            val want = inASection(make, page, shown)
            assertTrue("$name reports one", !want.isNaN())
            for (i in 0 until shown) {
                val cards = cards(row, i)
                for (c in cards) assertEquals("$name, $shown in $page px, column $i", want, exact(c), near)
                // Each one 12 px under the last, from there.
                cards.forEachIndexed { k, c -> assertEquals("$name $k, $shown in $page px, column $i", rhu(6 + k * (want + 12)), c.top) }
            }
        }
    }

    @Test
    fun columnsEdgesAreRoundedWhereTheyFall() {
        val row = masonry(List(3) { listOf(kinds.getValue("button")()) })
        show(row)
        row.pass(1069)
        // 1057 px in three: 6, 358.33, 710.67 and 1063.
        assertEquals(listOf(6 to 358, 358 to 711, 711 to 1063), (0 until 3).map(row::getChildAt).map { it.left to it.right })
        // At most 500 px each, in the middle: 0.5 px over.
        val wide = masonry(List(2) { listOf(kinds.getValue("button")()) })
        show(wide)
        wide.pass(1601)
        assertEquals(listOf(51 to 801, 801 to 1551), (0 until 2).map(wide::getChildAt).map { it.left to it.right })
    }

    /** A parent that wraps it offers more than it takes: its columns are in the middle of its own width, inside it. */
    @Test
    fun aRowNarrowerThanItWasOfferedKeepsItsColumnsInside() {
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun lay(row: View, spec: Int) {
            row.measure(spec, any)
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        }
        fun edges(row: MasonryColumnsLayout) = (0 until row.childCount).map(row::getChildAt).map { it.left to it.right }
        val button = kinds.getValue("button")
        val one = masonry(listOf(listOf(button())))
        lay(one, MeasureSpec.makeMeasureSpec(1500, MeasureSpec.AT_MOST))
        assertEquals("750 px and its paddings", 762, one.width)
        assertEquals(listOf(6 to 756), edges(one))
        // All of what's offered is taken by three thirds of it.
        val three = masonry(List(3) { listOf(button()) })
        lay(three, MeasureSpec.makeMeasureSpec(1069, MeasureSpec.AT_MOST))
        assertEquals(1069, three.width)
        assertEquals(listOf(6 to 358, 358 to 711, 711 to 1063), edges(three))
        // Asked how wide it is after it was in the middle of a page, and laid out so.
        lay(one, MeasureSpec.makeMeasureSpec(1500, MeasureSpec.EXACTLY))
        assertEquals(listOf(375 to 1125), edges(one))
        lay(one, any)
        assertEquals(762, one.width)
        assertEquals(listOf(6 to 756), edges(one))
    }

    /** One hidden, or another width as a sidebar opens: the same layout pass has every card at its new height. */
    @Test
    fun theWidthFollowsInTheSamePass() {
        val make = kinds.getValue("button")
        val row = masonry(List(3) { listOf(make(), make()) })
        show(row)
        row.pass(1069)
        assertEquals(inASection(make, 1069, 3), exact(cards(row, 0)[0]), near)
        show(row.also { (it.parent as FrameLayout).removeView(it) })
        cards(row, 2).forEach { it.visibility = View.GONE }
        row.pass(1069)
        val two = inASection(make, 1069, 2)
        assertEquals("a column hidden", two, exact(cards(row, 1)[0]), near)
        assertEquals(rhu(6 + two + 12), cards(row, 1)[1].top)
        cards(row, 2).forEach { it.visibility = View.VISIBLE }
        row.pass(1069 - 384)
        assertEquals("shown again beside an open sidebar", inASection(make, 1069 - 384, 3), exact(cards(row, 1)[0]), near)
    }

    /** Forty cards, among them ones that read where they start as they measure, are each measured once in a pass. */
    @Test
    fun aLongColumnIsMeasuredOnce() {
        // The last two report no exact height: a clock never does, a history graph not before it has its lines.
        val makes = kinds.values.toList() + listOf(
            { MarkdownCardView(ctx, config("""{"type":"markdown","content":"One line\n\nand another"}""")) },
            { ClockCardView(ctx, config("""{"type":"clock"}""")) },
            { HistoryGraphCardView(ctx, config("""{"type":"history-graph","title":"Tank","entities":["sensor.a"]}""")) },
        )
        val cards = List(40) { Counted(activity, makes[it % makes.size]()) }
        val row = masonry(listOf(cards, listOf(kinds.getValue("button")())))
        // Not in the window, which lays it out by itself as well.
        for ((what, page) in listOf("at first" to 1069, "at another width" to 1080, "and back" to 1069)) {
            ShadowLooper.idleMainLooper()
            cards.forEach { it.measures = 0 }
            row.pass(page)
            assertEquals(what, List(40) { 1 }, cards.map { it.measures })
        }
        // A card further down asks for a layout, as each does that comes in while the view builds: the others keep theirs.
        for (pass in 1..3) {
            cards.forEach { it.measures = 0 }
            cards[30].getChildAt(0).requestLayout()
            row.pass(1069)
            assertEquals("pass $pass, only the one that asked", List(40) { if (it == 30) 1 else 0 }, cards.map { it.measures })
        }
    }

    @Test
    fun aSidebarViewsColumnsTellTheirsToo() {
        val make = kinds.getValue("button")
        // A plain view takes all the width it can get, so the side is at its 380 px: 1201 - 12 - 570 are left for the main one.
        val view = SidebarColumnsLayout(activity, column(listOf(make(), make(), View(activity))), column(listOf(make(), make(), View(activity)))).apply { setPadding(6, 6, 6, 0) }
        show(view)
        view.pass(1201)
        fun cards(i: Int) = (view.getChildAt(i) as CardColumn).let { c -> listOf(c.getChildAt(0), c.getChildAt(1)) }
        assertEquals(listOf(6 to 625, 625 to 1195), (0..1).map(view::getChildAt).map { it.left to it.right })
        for ((i, width) in listOf(0 to 619, 1 to 570)) {
            val want = inASection(make, width + 12, 1)
            assertEquals("column $i", want, exact(cards(i)[0]), near)
            assertEquals("column $i", rhu(6 + want + 12), cards(i)[1].top)
        }
        val narrow = SidebarStackLayout(activity).apply { setPadding(6, 6, 6, 0); addView(column(listOf(make())), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        show(narrow)
        narrow.pass(721)
        assertEquals("one column", inASection(make, 721, 1), exact((narrow.getChildAt(0) as CardColumn).getChildAt(0)), near)
    }
}
