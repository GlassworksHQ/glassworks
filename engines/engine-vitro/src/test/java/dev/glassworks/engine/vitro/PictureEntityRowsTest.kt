/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * hui-picture-entity-card in a sections view's slot of a fixed number of rows (#1685). HA's `ha-card` is `height: 100%`
 * of the slot (`min-height: 75px`, `overflow: hidden`), and `hui-image` fills it, `object-fit: cover`. With
 * `grid_options.rows` a number the card drops its `aspect_ratio` (`ignoreAspectRatio`); a legacy
 * `layout_options.grid_rows` only sizes the slot (hui-card migrates it for the grid, not for the card), so there an
 * `aspect_ratio` keeps the image's box at that shape, from the top, clipped by the card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
class PictureEntityRowsTest {
    @get:Rule val mainThread = MainThreadChecks()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The section's picture-entity (its options in [options]) and the tile under it, laid out at 1280 x 800 css px. */
    private fun laidOut(options: String): Pair<PictureCardView, View> {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.porch", "12", mapOf("friendly_name" to "Porch")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections",
            "sections": [{"type": "grid", "cards": [
                {"type": "picture-entity", "entity": "sensor.porch", "image": "/local/porch.jpg" $options},
                {"type": "tile", "entity": "sensor.porch", "grid_options": {"columns": 12}}]}]}]}""")), null)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        ShadowLooper.idleMainLooper()
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        val card = all(vv).filterIsInstance<PictureCardView>().single()
        val tile = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().single()
        return card to tile
    }

    private fun image(card: PictureCardView): ImageView = all(card).filterIsInstance<ImageView>().first()

    /** `rows * (56 + 8) - 8`: the slot of a section's grid rows (`--row-height: 56px`, `--row-gap: 8px`). */
    private fun slot(rows: Int) = rows * 64 - 8

    @Test
    fun fixedRowsHoldTheCardToTheSlotAndTheImageCoversIt() {
        for (rows in listOf(2, 3, 4)) {
            val (card, tile) = laidOut(""", "grid_options": {"rows": $rows, "columns": 6}""")
            assertEquals("rows: $rows", slot(rows), card.height)
            assertEquals("rows: $rows, the image fills the card", card.height - card.paddingTop - card.paddingBottom, image(card).height)
            assertEquals(ImageView.ScaleType.CENTER_CROP, image(card).scaleType)
            // The next card starts a row gap under the slot, never pushed down.
            assertEquals("rows: $rows", card.top + slot(rows) + 8, tile.top)
        }
    }

    @Test
    fun aFixedRowsAspectRatioIsDroppedAndOneRowKeepsTheCardsMinimumHeight() {
        val (card, _) = laidOut(""", "aspect_ratio": "1:1", "grid_options": {"rows": 2, "columns": 6}""")
        assertEquals(slot(2), card.height)
        assertEquals(card.height - card.paddingTop - card.paddingBottom, image(card).height)
        // `min-height: 75px` over a 56 px slot: the card runs past it, over the gap, and the next row stays where it was.
        val (one, tile) = laidOut(""", "grid_options": {"rows": 1, "columns": 6}""")
        assertEquals(75, one.height)
        assertEquals(one.top + slot(1) + 8, tile.top)
    }

    @Test
    fun legacyGridRowsSizeTheSlotButKeepTheCardsAspectRatio() {
        // No aspect_ratio: the image covers the slot as with grid_options.
        val (plain, _) = laidOut(""", "layout_options": {"grid_rows": 3, "grid_columns": 2}""")
        assertEquals(slot(3), plain.height)
        assertEquals(plain.height - plain.paddingTop - plain.paddingBottom, image(plain).height)
        // aspect_ratio 1:1 still applies: the image's box is square from the top, the card clips it.
        val (square, _) = laidOut(""", "aspect_ratio": "1:1", "layout_options": {"grid_rows": 2, "grid_columns": 2}""")
        assertEquals(slot(2), square.height)
        val inner = square.width - square.paddingLeft - square.paddingRight
        assertTrue("a ${square.width} px card", inner > slot(2))
        assertEquals(inner, image(square).height)
    }

    @Test
    fun withoutFixedRowsTheCardKeepsItsImagesShape() {
        val (card, _) = laidOut(""", "aspect_ratio": "2:1", "grid_options": {"columns": 6}""")
        val inner = card.width - card.paddingLeft - card.paddingRight
        assertEquals(Math.round(inner / 2f), card.height - card.paddingTop - card.paddingBottom)
    }
}
