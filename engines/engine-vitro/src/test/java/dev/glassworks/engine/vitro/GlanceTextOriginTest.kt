/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.GlanceGrid
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #2933: a glance's names and states start and are clipped where GeckoView puts their box, `.entity div` in each
 * `calc(100% / columns)` column of the card's exact width, to a fraction of a px. The device parity census case at w150
 * (two glances in a 225 px horizontal stack, each card's share 106.5 px at 1.5x): GeckoView draws the card's 1 px
 * border as 1 device px, so each column is (106.5 - 2 - 48) / 2 = 28.25 px and each box 28.25 - 12 = 16.25 px, from
 * 31.0 and 59.25 in the first card and 149.5 and 177.75 in the second (it starts at 118.5). GeckoView draws each line
 * from its box's exact left, glyphs at fractional positions, and clips it at the box's right.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class GlanceTextOriginTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp get() = activity.resources.displayMetrics.density

    private val stores = ArrayList<EntityStore>()

    /** The census glance; [fromHa]: its entities as HA's subscription delivers them, so one can go missing. */
    private fun glance(fromHa: Boolean = false, config: String = CENSUS): GlanceCardView {
        val store = EntityStore().apply {
            if (fromHa) {
                val owner = Any()
                resetSnapshot(owner)
                applyCompressedEvent(JSONObject("""{"a": {"input_number.t": $T, "sensor.h": $H}}"""))
                markSnapshot(setOf("input_number.t", "sensor.h"), owner)
            } else {
                putLocal(EntityState("input_number.t", "45", mapOf("friendly_name" to "T", "unit_of_measurement" to "%")))
                putLocal(EntityState("sensor.h", "72", mapOf("friendly_name" to "H", "unit_of_measurement" to "%")))
            }
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        stores += store
        return GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject(config)))
    }

    /** The census stack at [width] px: two glances, 8 px apart, as hui-horizontal-stack-card lays them out. */
    private fun stack(width: Int, fromHa: Boolean = false): Pair<HorizontalStackRow, List<GlanceCardView>> {
        val cards = listOf(glance(fromHa), glance(fromHa))
        val row = HorizontalStackRow(activity, Math.round(8 * dp)).apply {
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply { setSize(Math.round(8 * dp), 0) }
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            for (c in cards) addView(c, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        repeat(2) {
            ShadowLooper.idleMainLooper()
            row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
            row.layout(0, 0, width, 400)
        }
        return row to cards
    }

    private fun leftIn(v: View, ancestor: View): Int {
        var x = 0
        var cur: View = v
        while (cur !== ancestor) { x += cur.left; cur = cur.parent as View }
        return x
    }

    private fun texts(v: View): List<GeckoCutText> =
        if (v is GeckoCutText) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } } ?: emptyList()

    @Test
    fun eachNameAndStateStartsAndIsClippedWhereGeckoViewPutsItsBox() {
        val (row, cards) = stack(225)
        // GeckoView's box lefts, from the stack's left: the first card's two columns, then the second card's.
        val lefts = listOf(listOf(31.0f, 59.25f), listOf(149.5f, 177.75f))
        for ((k, card) in cards.withIndex()) {
            val lines = texts(card).filter { it.text.isNotEmpty() }
            for (t in lines) {
                // Its column: which half of the card its view sits in.
                val column = if (leftIn(t, card) < card.width / 2) 0 else 1
                val left = lefts[k][column]
                assertEquals("card $k '${t.text}' exactBox", 16.25f, t.exactBox ?: Float.NaN, 1e-3f)
                assertEquals("card $k '${t.text}' starts at its box's exact left", left, leftIn(t, row) + t.drawLeftPx() + t.textOriginPx, 1e-3f)
                assertEquals("card $k '${t.text}' clipped at its box's right", left + 16.25f, leftIn(t, row) + t.drawClipRightPx(), 1e-3f)
            }
        }
    }

    @Test
    fun aBoxAtAWholePxDrawsWhereItIsLaidOut() {
        // The first card's first column starts at 31.0: nothing moves.
        val (_, cards) = stack(225)
        val target = texts(cards[0]).first { it.text.toString() == "Target" }
        assertEquals(0f, target.textOriginPx, 0f)
    }

    /** Each glance grid in [v], in order. */
    private fun grids(v: View): List<GlanceGrid> =
        if (v is GlanceGrid) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { grids(g.getChildAt(it)) } } ?: emptyList()

    /** Each text's [GeckoCutText.exactBox] in [row], in order. */
    private fun boxes(row: View) = texts(row).map { it.exactBox }

    /** Asks [v] and every view in it for a new measure, as a parent does when a sibling or the width changes. */
    private fun forceAll(v: View) {
        v.forceLayout()
        (v as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) forceAll(g.getChildAt(i)) }
    }

    /**
     * One measure and one layout of [row] at [width]: the texts' boxes after the measure, and after the layout. Every
     * view is asked for a new measure first: with the same spec and nothing asking, the measure is a cache hit and the
     * card's onMeasure (its columns' boxes) wouldn't run at all.
     */
    private fun pass(row: View, width: Int): Pair<List<Float?>, List<Float?>> {
        ShadowLooper.idleMainLooper()
        forceAll(row)
        val grids = grids(row)
        val before = grids.map { it.columnPasses }
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        assertEquals("every glance's grid measured its columns again", List(grids.size) { true }, grids.indices.map { grids[it].columnPasses > before[it] })
        val measured = boxes(row)
        row.layout(0, 0, width, 400)
        return measured to boxes(row)
    }

    @Test
    fun aRelayoutOrARebindWithTheSameBoxesCostsNoExtraLayout() {
        // Scrolling relays a card out and a state push rebinds it (#2933 review). A text asks for a layout only when its
        // box changes (GeckoCutText.exactBox), so with the same boxes neither the measure nor the layout may change one:
        // a box the measure puts back and the layout sets again would ask for a layout on every pass.
        val (row, _) = stack(225)
        val exact = List(8) { 16.25f }
        repeat(2) {
            val (measured, laid) = pass(row, 225)
            assertEquals("a relayout: after the measure", exact, measured)
            assertEquals("a relayout: after the layout", exact, laid)
        }
        for (store in stores) {
            store.putLocal(EntityState("input_number.t", "45", mapOf("friendly_name" to "T", "unit_of_measurement" to "%")))
            store.putLocal(EntityState("sensor.h", "72", mapOf("friendly_name" to "H", "unit_of_measurement" to "%")))
        }
        val (measured, laid) = pass(row, 225)
        assertEquals("a rebind: after the measure", exact, measured)
        assertEquals("a rebind: after the layout", exact, laid)
    }

    /** A canvas that notes each translate and clipRect it's asked for. */
    private class Notes(b: android.graphics.Bitmap) : android.graphics.Canvas(b) {
        val translates = ArrayList<Float>()
        val clipRights = ArrayList<Float>()
        val clipLefts = ArrayList<Float>()
        override fun translate(dx: Float, dy: Float) { translates += dx; super.translate(dx, dy) }
        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean {
            clipLefts += left
            clipRights += right
            return super.clipRect(left, top, right, bottom)
        }
    }

    @Test
    fun eachLineIsDrawnFromItsExactLeftAndClippedAtItsExactRight() {
        val (_, cards) = stack(225)
        // The second card's second column: its box starts at 177.75, a quarter px left of where its view is laid out.
        val now = texts(cards[1]).first { it.text.toString() == "Now" }
        assertEquals(-0.25f, now.textOriginPx, 1e-3f)
        val notes = Notes(android.graphics.Bitmap.createBitmap(now.width.coerceAtLeast(1), now.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888))
        now.draw(notes)
        assertEquals(true, notes.translates.any { Math.abs(it - -0.25f) < 1e-3f })
        assertEquals(true, notes.clipRights.any { Math.abs(it - (now.scrollX + now.drawClipRightPx())) < 1e-3f })
    }

    @Test
    fun anItemThatStartsWarningIsCutInTheWarningsOwnBoxAndPlacedAgainOnceItIsBack() {
        // Two widths: an even row and an odd one, where a row's whole-px widths (while it warns) and its shares split
        // the odd px differently, so an item back from warning must have its share again.
        for (width in listOf(600, 601)) warnAndComeBack(width)
    }

    private fun warnAndComeBack(width: Int) {
        // t-glance-added-to-removed (#2933's device compare): an entity HA stops having turns its item into
        // hui-glance-card's warning, 2 px in from its column and 8 px padded, "Entity not found" and the entity id cut
        // with an ellipsis in that narrower box. Placed at its exact box before it warned, it kept that box, its origin
        // and the exact clip: Vitro cut "Entity" and "light.li" where GeckoView drew "Entit…" and "light…".
        stores.clear()
        val (row, _) = stack(width, fromHa = true)
        val item = grids(row)[0].cells[1]
        val lines = listOf(item.name as GeckoCutText, item.state as GeckoCutText)
        assertEquals("placed at its exact box first", listOf(true, true), lines.map { it.clipAtExactBox })
        stores[0].applyCompressedEvent(JSONObject("""{"r": ["sensor.h"]}"""))
        pass(row, width)
        assertEquals("Entity not found", lines[0].text.toString())
        val cell = lines[0].parent as View
        val inner = (cell.width - cell.paddingLeft - cell.paddingRight).toFloat()
        for (t in lines) {
            assertEquals("'${t.text}' isn't clipped at an exact box while it warns", false, t.clipAtExactBox)
            assertEquals("'${t.text}' is drawn where it's laid out", 0f, t.textOriginPx, 0f)
            assertEquals("'${t.text}' is cut in the warning's own box", inner, t.exactBox!!, 1f)
        }
        stores[0].applyCompressedEvent(JSONObject("""{"a": {"sensor.h": $H}}"""))
        pass(row, width)
        assertEquals("Now", lines[0].text.toString())
        // Back, it lands where an item that never warned does: the same stack drawn fresh.
        val (freshRow, _) = stack(width, fromHa = true)
        val freshItem = grids(freshRow)[0].cells[1]
        val fresh = listOf(freshItem.name as GeckoCutText, freshItem.state as GeckoCutText)
        for ((t, f) in lines.zip(fresh)) {
            assertEquals("'${t.text}' is clipped at its exact box again", true, t.clipAtExactBox)
            assertEquals("w$width: '${t.text}' has a fresh item's box", f.exactBox!!, t.exactBox!!, 0f)
            assertEquals("w$width: '${t.text}' starts where a fresh item's does", f.textOriginPx, t.textOriginPx, 0f)
            assertEquals("w$width: '${t.text}' is laid out where a fresh item's is", leftIn(f, freshRow), leftIn(t, row))
            assertEquals("w$width: '${t.text}''s item is as wide as a fresh one", (f.parent as View).width, (t.parent as View).width)
        }
    }

    @Test
    fun aLineIsClippedAtItsBoxsExactLeftAsWellAsItsRight() {
        // GeckoView's `.entity div` clips its overflow at the box: ink before a fractional left is hidden as surely as ink
        // past the right (#2950 review). Clipped at the view's whole-px edge instead, a box a quarter px in showed that
        // quarter, and one a quarter px out lost it.
        val (_, cards) = stack(225)
        val now = texts(cards[1]).first { it.text.toString() == "Now" }
        for (origin in listOf(0.25f, -0.25f)) {
            now.textOriginPx = origin
            val notes = Notes(android.graphics.Bitmap.createBitmap(now.width.coerceAtLeast(1), now.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888))
            now.draw(notes)
            val left = now.scrollX + now.compoundPaddingLeft + origin
            assertEquals("origin $origin: clipped from the box's exact left", true, notes.clipLefts.any { Math.abs(it - left) < 1e-3f })
            assertEquals("origin $origin: and at its exact right", true, notes.clipRights.any { Math.abs(it - (left + now.exactBox!!)) < 1e-3f })
        }
    }

    @Test
    fun eachLinesExactBoxIsInsideWhatItsParentLetsItDraw() {
        // The line is clipped at its box's exact edges in its own draw; a parent that clips its children cuts it at the
        // view's whole-px bounds first. So the box, origin and all, must lie inside what the view's parent lets it draw
        // (#2950 review: the right edge may be up to a px past the laid-out view).
        for (width in listOf(150, 225, 324, 498)) {
            val (row, _) = stack(width)
            for (t in texts(row).filter { it.clipAtExactBox }) {
                val parent = t.parent as ViewGroup
                val (lo, hi) = if (parent.clipChildren) 0f to t.width.toFloat() else -t.left.toFloat() to (parent.width - t.left).toFloat()
                val left = t.compoundPaddingLeft + t.textOriginPx
                assertEquals("w$width '${t.text}': box left $left in [$lo, $hi]", true, left >= lo - 1e-3f)
                assertEquals("w$width '${t.text}': box right ${t.drawClipRightPx()} in [$lo, $hi]", true, t.drawClipRightPx() <= hi + 1e-3f)
            }
        }
    }

    @Test
    fun aRightToLeftRowPutsEachLineAndIconInItsMirroredColumn() {
        // In a right-to-left row, `.entities`' first item is on the right (#2950 review): each name and state starts at
        // the mirrored column's exact left, each icon at its centre, counted from the inline start. Three items in four
        // columns: the row's spare column is on the left.
        val card = glance(config = """{"type": "glance", "show_name": true, "show_state": true, "columns": 4, "entities": [
            {"entity": "input_number.t", "name": "Target"}, {"entity": "sensor.h", "name": "Now"}, {"entity": "input_number.t", "name": "Set"}]}""")
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val host = android.widget.FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(host)
            host.addView(card)
            repeat(2) {
                ShadowLooper.idleMainLooper()
                card.measure(View.MeasureSpec.makeMeasureSpec(401, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            val grid = grids(card).single()
            assertEquals(View.LAYOUT_DIRECTION_RTL, grid.layoutDirection)
            val insets = card.contentInsets
            val f = dev.glassworks.engine.vitro.ui.ExactOrigin.of(card)
            val rowStart = insets[0] + 16f * dp
            val colW = (card.width - insets[0] - insets[2] - 32f * dp) / 4f
            for ((k, c) in grid.cells.withIndex()) {
                val mirrored = rowStart + (4 - 1 - k) * colW
                val cell = (c.name ?: c.state)!!.parent as View
                for (t in listOfNotNull(c.name as? GeckoCutText, c.state as? GeckoCutText)) {
                    val want = f + mirrored + cell.paddingLeft
                    assertEquals("item $k '${t.text}' starts at its mirrored column's exact left", want, leftIn(t, card) + t.drawLeftPx() + t.textOriginPx, 1e-3f)
                }
                val icon = c.icon!!
                val centre = mirrored + colW / 2f - 12f * dp
                assertEquals("item $k's icon snaps to its mirrored column's centre", dev.glassworks.engine.vitro.ui.ExactOrigin.snap(f, centre.toDouble()), leftIn(icon, card))
            }
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    private companion object {
        const val CENSUS = """{"type": "glance", "show_name": true, "show_state": true, "columns": 2, "entities": [
            {"entity": "input_number.t", "name": "Target"}, {"entity": "sensor.h", "name": "Now"}]}"""
        const val T = """{"s": "45", "a": {"friendly_name": "T", "unit_of_measurement": "%"}}"""
        const val H = """{"s": "72", "a": {"friendly_name": "H", "unit_of_measurement": "%"}}"""
    }
}
