/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.CssMinContent
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.ExactHeight
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Where a layout-card grid draws its cards (#5568), against Chromium's boxes: `layout-grid-cases.json`, written by
 * tools/vitro-parity/grid-oracle.mjs. At mdpi a dp is a CSS px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class LayoutCardPlacesTest {
    private val cases = JSONObject(
        javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/compat/layout-grid-cases.json")!!.use { it.readBytes().toString(Charsets.UTF_8) },
    )

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.numbers() = (0 until length()).map { getDouble(it) }

    /** A card as wide and as high as its content where nothing stretches it. */
    private class Box(context: android.content.Context, private val w: Int, private val h: Int) : View(context), CssMinContent, ExactHeight {
        override val exactHeightPx: Float get() = h.toFloat()
        override fun minContentWidthPx(): Int = w
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec), if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else h,
        )
    }

    /** A grid [width] px wide with [layout], its cards as `[view_layout, content width, content height]`: their boxes and its height. */
    private fun grid(width: Int, layout: JSONObject, cards: JSONArray, rtl: Boolean = false): Pair<List<List<Int>>, Int> {
        val config = JSONObject().put("type", "custom:layout-card").put("layout_type", "custom:grid-layout")
            .put("layout", JSONObject(layout.toString()).put("margin", 0).put("padding", 0))
            .put("cards", JSONArray((0 until cards.length()).map { i -> JSONObject().put("type", "tile").put("entity", "light.b$i").put("view_layout", cards.getJSONArray(i).getJSONObject(0)) }))
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val boxes = ArrayList<Box>()
        val view = LayoutCardView(testContext(activity), LovelaceParser.parseCard(config), { card ->
            val c = cards.getJSONArray(card.entity!!.removePrefix("light.b").toInt())
            Box(activity, c.getInt(1), c.getInt(2)).also { boxes += it }
        }, widthDp = width)
        if (rtl) {
            activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        activity.setContentView(view)
        repeat(2) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        return boxes.map { b ->
            var x = 0
            var y = 0
            var cur: View? = b
            while (cur != null && cur !== view) { x += cur.left; y += cur.top; cur = cur.parent as? View }
            listOf(x, y, b.width, b.height)
        } to view.measuredHeight
    }

    @Test fun everyBoxIsWhereChromiumDrawsIt() {
        for (c in cases.getJSONArray("boxes").objects()) {
            val (boxes, height) = grid(c.getInt("width"), c.getJSONObject("layout"), c.getJSONArray("cards"))
            val want = c.getJSONArray("boxes").let { a -> (0 until a.length()).map { a.getJSONArray(it).numbers() } }
            // Whole px here, thousandths there.
            val near = boxes.indices.all { i -> boxes[i].indices.all { abs(boxes[i][it] - want[i][it]) <= 1.0 } } && abs(height - c.getDouble("height")) <= 1.0
            assertTrue("${c.getString("what")}: $boxes, $height high, want $want, ${c.getDouble("height")}", near)
        }
    }

    /** In a right-to-left page a grid's columns, and `start` in them, begin on the right. */
    @Test fun aRightToLeftPageMirrorsThePlaces() {
        for (c in cases.getJSONArray("boxes").objects()) {
            val width = c.getInt("width")
            val (ltr, _) = grid(width, c.getJSONObject("layout"), c.getJSONArray("cards"))
            val (rtl, _) = grid(width, c.getJSONObject("layout"), c.getJSONArray("cards"), rtl = true)
            for (i in ltr.indices) assertTrue("${c.getString("what")} $i: ${rtl[i]} for ${ltr[i]}", abs(width - ltr[i][0] - ltr[i][2] - rtl[i][0]) <= 1)
        }
    }

    /** `addStyles` sets a query's keys after the layout's own, so its `grid-gap` goes over a `grid-row-gap` the layout has later. */
    @Test fun aQuerysGapsGoOverTheLayoutsOwnWhateverTheirOrder() {
        val layout = JSONObject("""{"grid-template-columns":"1fr","grid-gap":"3px","grid-row-gap":"40px","mediaquery":{"(min-width: 1px)":{"grid-gap":"10px"}}}""")
        assertEquals(listOf("grid-template-columns", "grid-row-gap", "mediaquery", "grid-gap"), LayoutGrids.now(layout) { true }.keys().asSequence().toList())
        val cards = JSONArray("[[{},40,20],[{},40,20]]")
        assertEquals("the second card's top", 4 + 20 + 8 + 10 + 4, grid(300, layout, cards).first[1][1])
    }
}
