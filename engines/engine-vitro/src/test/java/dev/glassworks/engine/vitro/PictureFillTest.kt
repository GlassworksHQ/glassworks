/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import dev.glassworks.engine.vitro.cards.GlanceBar
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.ByteArrayOutputStream

/**
 * The picture cards in a container that stretches them (`ha-card { height: 100% }`, frontend 20261125.5, #3724): each
 * fills the height it's given. hui-image covers the card with a picture of no `aspect_ratio`, keeps one with it at the
 * top, and hui-picture-card keeps its picture's own shape there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PictureFillTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }

    /** A picture [w] by [h]. */
    private fun png(w: Int, h: Int): String {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun children(card: PictureCardView) = (0 until card.childCount).map { card.getChildAt(it) }

    /** The card with its picture loaded, 300 px wide and [height] tall (null: its own height). */
    private fun laidOut(type: String, picture: String, extra: String = "", height: Int? = null, layout: String? = null): PictureCardView {
        val card = PictureCardView(testContext(activity, store, cardLayout = layout), LovelaceParser.parseCard(JSONObject(
            """{"type": "$type", "entity": "light.a", "entities": [], "title": "A", "image": "$picture"$extra}""")))
        activity.setContentView(card)
        val end = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < end && image(card).drawable == null) {
            idleMainLooper()
            Thread.sleep(5)
        }
        val spec = if (height != null) View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        (card.parent as ViewGroup).removeView(card)
        card.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), spec)
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    private fun image(card: PictureCardView) = children(card).filterIsInstance<ImageView>().first()

    private fun inner(card: PictureCardView) = card.height - card.paddingTop - card.paddingBottom

    @Test
    fun aStretchedCardFillsWhatItIsGiven() {
        for (type in listOf("picture", "picture-entity", "picture-glance")) for (given in listOf(200, 100)) {
            assertEquals("$type given $given", given, laidOut(type, png(300, 150), height = given).height)
        }
        val glance = laidOut("picture-glance", png(300, 30), height = 200)
        assertEquals("its bar at the bottom", inner(glance), children(glance).filterIsInstance<GlanceBar>().single().bottom - glance.paddingTop)
    }

    @Test
    fun aPictureOfItsOwnShapeCoversAStretchedCard() {
        for (type in listOf("picture-entity", "picture-glance")) {
            val card = laidOut(type, png(300, 30), height = 200)
            assertEquals(type, inner(card), image(card).height)
        }
    }

    @Test
    fun anAspectRatioStaysAtTheTop() {
        for (type in listOf("picture-entity", "picture-glance")) {
            val card = laidOut(type, png(300, 30), """, "aspect_ratio": "4:1"""", height = 200)
            assertEquals(type, (card.width - card.paddingLeft - card.paddingRight) / 4f, image(card).height.toFloat(), 1f)
            assertEquals(type, card.paddingTop, image(card).top)
            val rows = laidOut(type, png(300, 30), """, "aspect_ratio": "4:1", "grid_options": {"rows": 3}""", height = 200, layout = "grid")
            assertEquals("$type, dropped with fixed rows", inner(rows), image(rows).height)
        }
    }

    /** hui-picture-card never reads `aspect_ratio` (#4503); the other two do. */
    @Test
    fun aPictureCardHasNoAspectRatio() {
        val ratio = """, "aspect_ratio": "4:1""""
        assertEquals(laidOut("picture", png(300, 150)).height, laidOut("picture", png(300, 150), ratio).height)
        assertTrue(laidOut("picture-glance", png(300, 150)).height > laidOut("picture-glance", png(300, 150), ratio).height)
    }

    /** Its box's whole px, not cropped to them: GeckoView draws a 480 by 300 one 1006 px wide into 629 px, not 628.75 (#2207). */
    @Test
    fun aPictureFillsABoxOfItsOwnShape() {
        for (type in listOf("picture", "picture-entity", "picture-glance")) {
            assertEquals(type, ImageView.ScaleType.FIT_XY, image(laidOut(type, png(480, 300))).scaleType)
        }
        assertEquals("a box of another shape", ImageView.ScaleType.CENTER_CROP, image(laidOut("picture-entity", png(480, 300), """, "aspect_ratio": "2:1"""")).scaleType)
        assertEquals("a card of another height", ImageView.ScaleType.CENTER_CROP, image(laidOut("picture-entity", png(480, 300), height = 250)).scaleType)
        assertEquals("the picture card's keeps its shape there", ImageView.ScaleType.FIT_XY, image(laidOut("picture", png(480, 300), height = 250)).scaleType)
    }

    @Test
    fun aPictureCardKeepsItsPicturesShape() {
        for (given in listOf(200, 60)) {
            val card = laidOut("picture", png(300, 100), height = given)
            assertEquals("given $given", (card.width - card.paddingLeft - card.paddingRight) / 3f, image(card).height.toFloat(), 1f)
            assertEquals(card.paddingTop, image(card).top)
        }
    }

    @Test
    fun withoutAHeightEachKeepsItsOwnAndItsMinimum() {
        for ((type, min) in listOf("picture" to 0, "picture-glance" to 48, "picture-entity" to 75)) {
            assertEquals("$type, tall", 150f, laidOut(type, png(300, 150)).height.toFloat(), 3f)
            val wide = laidOut(type, png(300, 6))
            assertEquals("$type, wide", maxOf(min.toFloat(), 6f + wide.paddingTop + wide.paddingBottom), wide.height.toFloat(), 2f)
        }
    }

    @Test
    fun aCardThatMadeItsRowThatTallIsCoveredToo() {
        // Two cards at their 75 px minimum: the row is as tall as they are, and still stretches them.
        val cards = List(2) { laidOut("picture-entity", png(300, 6)) }
        val grid = GridCardLayout(activity, 2, 8, false)
        for (c in cards) grid.addView(c, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.measure(View.MeasureSpec.makeMeasureSpec(608, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        for (c in cards) assertEquals(inner(c), image(c).height)
        // Another card's picture loads, say: the grid measures again, these cards from Android's measure cache.
        repeat(2) {
            grid.requestLayout()
            grid.measure(View.MeasureSpec.makeMeasureSpec(608, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            for (c in cards) assertEquals("laid out again", inner(c), image(c).height)
        }
    }

    /**
     * The device run's `picture-state-image` at 498 CSS px (#4104): two columns of 367.5 device px, whose square pictures
     * are as tall. GeckoView's grid is 747 px; rows of whole px made it 748, the second row's labels 2 px low.
     */
    @Test
    fun aGridsPicturesAreAsTallAsTheirExactColumns() {
        for (type in listOf("picture", "picture-entity", "picture-glance")) {
            val cards = List(4) { laidOut(type, png(300, 300)) }
            val grid = GridCardLayout(activity, 2, 12, false)
            for (c in cards) grid.addView(c, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            grid.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 747f / activity.resources.displayMetrics.density }
            grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            assertEquals(type, 747f, grid.exactHeightPx, 0.05f)
            assertEquals(type, 747, grid.height)
        }
    }

    /** The device run's `picture-svg-floorplan-large` at 498 CSS px (#4482): a column of 746.7 px, laid out at 747. */
    @Test
    fun aPictureIsAsTallAsItsExactWidthMakesIt() {
        val card = laidOut("picture", png(320, 200))
        card.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 746.7f / activity.resources.displayMetrics.density }
        card.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val pad = card.paddingTop + card.paddingBottom
        assertEquals(Math.round((746.7f - card.paddingLeft - card.paddingRight) / 1.6f) + pad, card.measuredHeight)
        assertEquals("a px less than at its whole width", Math.round((747f - card.paddingLeft - card.paddingRight) / 1.6f) + pad - 1, card.measuredHeight)
    }

    /** The device run's `picture-grid-row-shapes` at 498 CSS px: a 4:1 picture above its card's bottom ends where its exact place rounds to. */
    @Test
    fun aPictureThatDoesntFillItsCardEndsAtItsExactPlace() {
        var checked = 0
        for (width in 747..752) {
            val wide = laidOut("picture-glance", png(300, 300), """, "aspect_ratio": "4:1"""")
            val grid = GridCardLayout(activity, 2, 12, false)
            for (c in listOf(laidOut("picture", png(300, 300)), laidOut("picture", png(300, 300)), wide, laidOut("picture", png(300, 300)))) {
                grid.addView(c, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            grid.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = width / activity.resources.displayMetrics.density }
            grid.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            val column = (width - 12) / 2.0
            val end = column + 12 + wide.paddingTop + (column - wide.paddingLeft - wide.paddingRight) / 4
            assertEquals("$width px", Math.floor(end + 0.5).toInt(), wide.top + image(wide).bottom)
            if (Math.round((wide.width - wide.paddingLeft - wide.paddingRight) / 4f) != image(wide).height) checked++
        }
        assertTrue("its own whole height isn't always it", checked > 0)
    }

    /** A padding wider than the card leaves the picture a px each way, not a height below nothing. */
    @Test
    fun aPaddingWiderThanTheCardDoesntTurnThePictureOver() {
        val wide = laidOut("picture", png(300, 300), """, "aspect_ratio": "4:1"""").apply { setPadding(400, 0, 400, 0) }
        val grid = GridCardLayout(activity, 2, 12, false)
        for (c in listOf(laidOut("picture", png(300, 300)), wide)) grid.addView(c, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 747 / activity.resources.displayMetrics.density }
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertTrue("its neighbor stretches it", wide.height > 300)
        assertEquals(wide.paddingTop, image(wide).top)
        assertEquals(1, image(wide).height)
    }

    @Test
    fun beforeItsPictureLoadsACardIsMeasuredOnceAndKeepsHasBox() {
        // hui-image's `.ratio` box, 16:9 until an image has loaded: 100 px wide it's shorter than the card's minimum.
        val card = PictureCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject(
            """{"type": "picture-entity", "entity": "light.a", "image": "/local/none.png"}""")))
        val grid = GridCardLayout(activity, 1, 8, false)
        grid.addView(card, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        grid.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals(1, card.measures)
        assertEquals((card.width - card.paddingLeft - card.paddingRight) * 9 / 16f, image(card).height.toFloat(), 1f)
    }
}
