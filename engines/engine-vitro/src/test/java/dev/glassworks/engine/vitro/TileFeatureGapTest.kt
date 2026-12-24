/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A feature that draws nothing keeps its 12 px gap in `hui-card-features`. Every number here is the box Home Assistant
 * 2026.12's own page gave the same tile, 330 px wide: B is a brightness slider, T a toggle, and X a color temperature
 * the light doesn't have (#4058).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class TileFeatureGapTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val types = mapOf('B' to "light-brightness", 'X' to "light-color-temp", 'T' to "toggle")

    private fun light(vararg modes: String) {
        val attributes = mapOf("friendly_name" to "Desk", "supported_color_modes" to modes.toList(), "color_mode" to modes.first(),
            "brightness" to 128, "color_temp_kelvin" to 3500, "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        store.putLocal(EntityState("light.desk", "on", attributes))
        ShadowLooper.idleMainLooper()
    }

    private fun tile(features: String, inline: Boolean): TileCardView {
        val position = if (inline) """"features_position":"inline",""" else ""
        val list = features.toList().joinToString(",") { """{"type":"${types.getValue(it)}"}""" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.desk",$position"features":[$list]}"""))
        return TileCardView(testContext(activity, store), config).also {
            activity.setContentView(FrameLayout(activity).apply { addView(it, FrameLayout.LayoutParams(330, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        }
    }

    private fun lay(tile: TileCardView, height: Int? = null) {
        ShadowLooper.idleMainLooper()
        val spec = height?.let { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        tile.measure(View.MeasureSpec.makeMeasureSpec(330, View.MeasureSpec.EXACTLY), spec)
        tile.layout(0, 0, 330, tile.measuredHeight)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    private fun views(tile: View) = all(tile).filter { (it.tag as? String)?.startsWith("tile-feature:") == true }

    /** The features that show, "left,top,width,height" each. */
    private fun boxes(tile: ViewGroup) = views(tile).filter { it.isShown }.joinToString(" ") { v ->
        val r = Rect(0, 0, v.width, v.height).also { tile.offsetDescendantRectToMyCoords(v, it) }
        "${r.left},${r.top},${r.width()},${r.height()}"
    }

    private fun check(features: String, inline: Boolean, height: Int, boxes: String, given: Int? = null) {
        val tile = tile(features, inline)
        lay(tile, given)
        assertEquals("$features, inline $inline: its height", given ?: height, tile.height)
        assertEquals("$features, inline $inline", boxes, boxes(tile))
        if (!inline && given == null) assertEquals("$features: its exact height", height.toFloat(), tile.exactHeightPx, 0.01f)
    }

    @Test
    fun aHiddenFeatureKeepsItsGapInAColumn() {
        light("brightness")
        check("B", false, 110, "12,56,306,42")
        check("X", false, 68, "")
        check("XB", false, 122, "12,68,306,42")
        check("BX", false, 122, "12,56,306,42")
        check("BXT", false, 176, "12,56,306,42 12,122,306,42")
        check("XX", false, 80, "")
        check("BXX", false, 134, "12,56,306,42")
    }

    @Test
    fun aHiddenFeatureKeepsItsGapAndItsHalfUnderAnInlineOne() {
        light("brightness")
        check("BXX", true, 68, "177,10,141,36")
        check("BXXT", true, 122, "177,10,141,36 12,68,306,42")
        check("BTX", true, 110, "177,10,141,36 12,56,141,42")
        // The second column's box is 165 to 318 px: 12 px inset and the divider's 1 px come before the feature.
        check("BXT", true, 110, "177,10,141,36 178,56,140,42")
    }

    @Test
    fun inFixedRowsTheFeaturesStandAtTheBottomWithTheirGaps() {
        light("brightness")
        check("XB", false, 0, "12,130,306,42", given = 184)
        check("BX", false, 0, "12,118,306,42", given = 184)
        check("BXT", false, 0, "12,128,306,42 12,194,306,42", given = 248)
    }

    @Test
    fun theGapComesAndGoesWithTheStateInTheSameViews() {
        light("color_temp")
        val tile = tile("XBX", inline = false)
        lay(tile)
        val before = views(tile)
        assertEquals("12,56,306,42 12,110,306,42 12,164,306,42", boxes(tile))
        assertEquals(218, tile.height)
        repeat(2) {
            light("brightness")
            lay(tile)
            assertEquals("12,68,306,42", boxes(tile))
            assertEquals(134, tile.height)
            assertEquals(134f, tile.exactHeightPx, 0.01f)
            light("color_temp")
            lay(tile)
            assertEquals("12,56,306,42 12,110,306,42 12,164,306,42", boxes(tile))
            assertEquals(218, tile.height)
        }
        assertEquals("not built again", before, views(tile))
    }
}
