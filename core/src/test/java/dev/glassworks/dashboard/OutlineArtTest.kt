/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.dashboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import dev.glassworks.dashboard.DashboardOutline.Kind
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The picture of a dashboard has its cards where Home Assistant puts them on a screen that wide. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutlineArtTest {
    private val made = JSONObject(RepoFiles.inModule("src/test/resources/dev/glassworks/dashboard/made-up.json").readText())
    private val look = HomeLook.of(made.getJSONObject("themes"), null, night = true)
    private fun outline(name: String) = DashboardOutline.of(made.getJSONObject(name))!!
    private val rooms = DashboardOutline.ofRooms(made.getJSONArray("areas"), made.getJSONArray("floors"))!!

    @Before fun font() { RepoFiles.inModule("src/main/res/font/inter.ttf").readBytes().let { f -> Inter.load = { f } } }

    private fun art(o: DashboardOutline, sidebar: Boolean = false) = OutlineArt(RuntimeEnvironment.getApplication(), "Home", o, look, sidebar)
    private fun boxes(o: DashboardOutline, w: Int, h: Int = 800, sidebar: Boolean = false) = art(o, sidebar).places(w.toFloat(), h.toFloat())
    /** The left edges of what the view's sections or cards start with. */
    private fun columns(b: List<Pair<DashboardOutline.Item, RectF>>) = b.map { it.second.left.toInt() }.distinct().size

    @Test fun nothingOverlapsOrLeavesTheScreen() {
        for (o in listOf(outline("home"), outline("energy"), outline("music"), rooms, DashboardOutline.STAND_IN)) for (w in listOf(320, 375, 480, 960, 1280, 1920)) for (side in listOf(false, true)) {
            val all = boxes(o, w, sidebar = side).map { it.second }
            assertTrue("$w", all.isNotEmpty() && all.all { it.left >= (if (side && w > 870) 256 else 0) && it.right <= w + .5f && it.top >= OutlineArt.HEADER })
            for ((i, a) in all.withIndex()) for (b in all.drop(i + 1)) assertTrue("$w: $a $b", !RectF(a).apply { inset(.5f, .5f) }.intersect(b))
        }
    }

    @Test fun sectionsStandSideBySideOnceEachHasRoom() {
        fun headings(w: Int, side: Boolean = false) = boxes(outline("home"), w, sidebar = side).filter { it.first.kind == Kind.HEADING }.map { it.second }
        assertEquals("a phone and a small square panel: one under the other", listOf(1, 1), listOf(375, 480).map { w -> headings(w).map { it.left }.distinct().size })
        assertEquals("960: two, and the third below", listOf(2, 2), headings(960).let { h -> listOf(h.map { it.left }.distinct().size, h.map { it.top }.distinct().size) })
        assertEquals("1280: three in a row", 1, headings(1280).map { it.top }.distinct().size)
        assertEquals("less room beside the sidebar", 2, headings(1100, side = true).map { it.left }.distinct().size)
    }

    @Test fun masonryHasAColumnForEach300Pixels() {
        val alone = DashboardOutline(List(9) { DashboardOutline.Group(listOf(DashboardOutline.Item(Kind.GRAPH))) }, 1, DashboardOutline.Form.MASONRY)
        assertEquals(listOf(1, 1, 2, 3, 4), listOf(320, 599, 600, 960, 1280).map { columns(boxes(alone, it)) })
        assertEquals("one less beside the sidebar", 3, columns(boxes(alone, 1280, sidebar = true)))
    }

    @Test fun aSpanningSectionAndAPanelTakeTheWidth() {
        val floor = DashboardOutline(listOf(DashboardOutline.Group(List(7) { DashboardOutline.Item(Kind.ROOM, columns = 4) }, span = 3)), 0, most = 3)
        assertEquals("rooms on one, two and three columns", listOf(3, 6, 7), listOf(480, 960, 1280).map { columns(boxes(floor, it)) })
        val map = DashboardOutline(listOf(DashboardOutline.Group(listOf(DashboardOutline.Item(Kind.PICTURE)))), 1, DashboardOutline.Form.PANEL)
        assertEquals(RectF(0f, OutlineArt.HEADER, 960f, 900f), boxes(map, 960, 900).single().second)
    }

    /** The way into a dashboard is one drawing that grows. */
    @Test fun aCardAloneGrowsWithTheScreen() {
        val art = art(DashboardOutline(listOf(DashboardOutline.Group(listOf(DashboardOutline.Item(Kind.PICTURE)))), 1, DashboardOutline.Form.PANEL))
        val b = Bitmap.createBitmap(375, 800, Bitmap.Config.ARGB_8888)
        art.draw(Canvas(b), 375f, 300f)
        art.draw(Canvas(b), 375f, 800f)
        assertTrue("the card is still there further down", b.getPixel(187, 780) != look.page)
    }

    @Test fun aNarrowCardKeepsWhatsDrawnOnIt() {
        val nothing = android.graphics.Color.TRANSPARENT
        for (kind in listOf(Kind.DIAL, Kind.GRAPH)) {
            val o = DashboardOutline(listOf(DashboardOutline.Group(listOf(DashboardOutline.Item(kind, columns = 2)))), 1)
            val b = Bitmap.createBitmap(375, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(nothing) }
            val card = boxes(o, 375).single().second
            art(o).draw(Canvas(b), 375f, 300f)
            for (x in listOf(card.left.toInt() - 3, card.right.toInt() + 3)) for (y in card.top.toInt()..card.bottom.toInt()) assertEquals("$kind at $x,$y", look.page, b.getPixel(x, y))
        }
    }

    @Test fun theDrawingHasTheHomesColors() {
        val b = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
        art(DashboardOutline.STAND_IN).draw(Canvas(b), 960f, 480f)
        assertEquals(look.header, b.getPixel(900, 4))
        assertEquals(look.page, b.getPixel(4, 470))
    }
}
