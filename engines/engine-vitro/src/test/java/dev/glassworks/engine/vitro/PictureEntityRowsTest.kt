/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.PictureAspect
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    @get:Rule val pictures = PictureLoads()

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
                {"type": "picture-entity", "entity": "sensor.porch", "state_image": {"unavailable": "/local/porch.jpg"} $options},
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

    @Test
    fun unparseableOrNonStringAspectRatioFillsLegacyFixedRowsSlotAndUsesNaturalAspect() {
        // YAML unquoted `16:9` arrives as the base-60 number 969: HA's parseAspectRatio returns null,
        // so the legacy grid_rows path fills the slot instead of building a ~1 px box.
        val (numeric, _) = laidOut(""", "aspect_ratio": 969, "layout_options": {"grid_rows": 3, "grid_columns": 2}""")
        assertEquals(slot(3), numeric.height)
        assertEquals(numeric.height - numeric.paddingTop - numeric.paddingBottom, image(numeric).height)

        // Invalid string aspect_ratio also returns null and fills the slot instead of falling back to 16:9.
        val (invalid, _) = laidOut(""", "aspect_ratio": "not-a-ratio", "layout_options": {"grid_rows": 3, "grid_columns": 2}""")
        assertEquals(slot(3), invalid.height)
        assertEquals(invalid.height - invalid.paddingTop - invalid.paddingBottom, image(invalid).height)

        // Outside fixed rows, numeric 969 is ignored too (default 16:9 before load, not 1 px tall).
        val (freeNumeric, _) = laidOut(""", "aspect_ratio": 969, "grid_options": {"columns": 6}""")
        val inner = freeNumeric.width - freeNumeric.paddingLeft - freeNumeric.paddingRight
        assertEquals(Math.round(inner / (16f / 9f)), freeNumeric.height - freeNumeric.paddingTop - freeNumeric.paddingBottom)

        assertNull(PictureAspect.parseOrNull(969))
        assertNull(PictureAspect.parseOrNull(""))
        assertNull(PictureAspect.parseOrNull("0:0"))
        assertNull(PictureAspect.parseOrNull("0%"))
        assertNull(PictureAspect.parseOrNull("-2:1"))
        assertNull(PictureAspect.parseOrNull("wide"))
        assertNull(PictureAspect.parseOrNull("16:9:3"))
        assertEquals(16f / 9f, PictureAspect.parseOrNull("16:9")!!, 1e-5f)
        assertEquals(4f / 3f, PictureAspect.parseOrNull("4x3")!!, 1e-5f)
        assertEquals(2f, PictureAspect.parseOrNull("50%")!!, 1e-5f)
        assertEquals(1.5f, PictureAspect.parseOrNull("1.5")!!, 1e-5f)
        assertEquals(0.5f, PictureAspect.parseOrNull(".5")!!, 1e-5f)
    }

    @Test
    fun pictureEntityInsideSectionConditionalKeepsItsAspectRatio() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.porch", "12", mapOf("friendly_name" to "Porch")))
        store.putLocal(EntityState("input_boolean.show", "on", mapOf("friendly_name" to "Show")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"title": "Home", "type": "sections",
                    "sections": [{"type": "grid", "cards": [
                        {"type": "conditional",
                         "conditions": [{"condition": "state", "entity": "input_boolean.show", "state": "on"}],
                         "grid_options": {"rows": 2, "columns": 6},
                         "card": {"type": "picture-entity", "entity": "sensor.porch", "state_image": {"unavailable": "/local/porch.jpg"},
                             "aspect_ratio": "1:1", "grid_options": {"rows": 2, "columns": 6}}}]}]}]}""",
                ),
            ),
            null,
        )
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        ShadowLooper.idleMainLooper()
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        val card = all(vv).filterIsInstance<PictureCardView>().single()
        val inner = card.width - card.paddingLeft - card.paddingRight
        assertTrue("expected wide enough column for 1:1 > 2 rows", inner > slot(2))
        // The slot holds the card, and its picture keeps the ratio from the top, cut by the card (picture-conditional-rows).
        assertEquals("held to its rows", slot(2), card.height)
        assertEquals("conditional does not pass layout=grid, so picture-entity keeps its 1:1 aspect ratio", inner, image(card).height)
    }

    /** [view] (a masonry or sections view holding one picture-entity) laid out at 1280 x 800, its picture loaded at [w] x [h]. */
    private fun loaded(view: String, w: Int, h: Int): PictureCardView {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.porch", "12", mapOf("friendly_name" to "Porch")))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        fun pass() {
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            ShadowLooper.idleMainLooper()
        }
        pass()
        val card = all(vv).filterIsInstance<PictureCardView>().single()
        // The picture arrives: its natural shape is the card's (no `aspect_ratio`).
        PictureCardView::class.java.getDeclaredMethod("showBitmap", android.graphics.Bitmap::class.java).apply { isAccessible = true }
            .invoke(card, android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888))
        pass()
        pass()
        return card
    }

    @Test
    fun aWidePictureKeepsItsNaturalHeightInAMasonryCardButFillsASectionsSlot() {
        // #1740, captured from HA (picture-entity-wide-masonry / -wide-sections): with no `aspect_ratio`, hui-image and
        // its img are `height: 100%`. In a masonry column the card's height is auto (only `min-height: 75px`), so the
        // percentage is auto: a 15:1 picture keeps its natural height at the top and the card shows below it. A
        // sections slot stretches the card (a grid item's height is definite), so there the picture fills the card.
        val card = """{"type": "picture-entity", "entity": "sensor.porch", "state_image": {"unavailable": "/local/banner.png"}}"""
        val masonry = loaded("""{"title": "Home", "cards": [$card]}""", 960, 64)
        val inner = masonry.width - masonry.paddingLeft - masonry.paddingRight
        val natural = Math.round(inner / 15f)
        assertTrue("15:1 under 75 px at ${masonry.width} px: $natural", natural + masonry.paddingTop + masonry.paddingBottom < 75)
        assertEquals("masonry: the card at its min-height", 75, masonry.height)
        assertEquals("masonry: the picture at its natural height", natural, image(masonry).height)
        assertEquals("masonry: at the card's top", masonry.paddingTop, image(masonry).top)
        val sections = loaded("""{"title": "Home", "type": "sections", "sections": [{"type": "grid", "cards": [$card]}]}""", 960, 64)
        assertEquals("sections: the card at its min-height", 75, sections.height)
        assertEquals("sections: the picture fills the card", sections.height - sections.paddingTop - sections.paddingBottom, image(sections).height)
    }

    @Test
    fun pictureEntityAlwaysKeepsMinimumHeightOf75PxOutsideFixedRows() {
        // 5:1 in a 6-column (~246 px) slot gives ~49 px content height, which HA clamps to min-height: 75px
        // on ha-card while hui-image stays in its 49 px ratio box at the top of the card.
        val (card, _) = laidOut(""", "aspect_ratio": "5:1", "grid_options": {"columns": 6}""")
        val inner = card.width - card.paddingLeft - card.paddingRight
        val expectedImgH = Math.round(inner / 5f)
        assertTrue("expected 5:1 content height under 75 px, got $expectedImgH", expectedImgH + card.paddingTop + card.paddingBottom < 75)
        assertEquals(75, card.height)
        assertEquals("hui-image stays in its ratio box instead of stretching to 75 px", expectedImgH, image(card).height)
        assertEquals("hui-image sits at the top of the card", card.paddingTop, image(card).top)
    }
}
