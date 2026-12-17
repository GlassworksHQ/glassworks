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

    private fun glance(): GlanceCardView {
        val store = EntityStore().apply {
            putLocal(EntityState("input_number.t", "45", mapOf("friendly_name" to "T", "unit_of_measurement" to "%")))
            putLocal(EntityState("sensor.h", "72", mapOf("friendly_name" to "H", "unit_of_measurement" to "%")))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        stores += store
        return GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "glance", "show_name": true, "show_state": true,
            "columns": 2, "entities": [{"entity": "input_number.t", "name": "Target"}, {"entity": "sensor.h", "name": "Now"}]}""")))
    }

    /** The census stack at [width] px: two glances, 8 px apart, as hui-horizontal-stack-card lays them out. */
    private fun stack(width: Int): Pair<HorizontalStackRow, List<GlanceCardView>> {
        val cards = listOf(glance(), glance())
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
        override fun translate(dx: Float, dy: Float) { translates += dx; super.translate(dx, dy) }
        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean { clipRights += right; return super.clipRect(left, top, right, bottom) }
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
}

