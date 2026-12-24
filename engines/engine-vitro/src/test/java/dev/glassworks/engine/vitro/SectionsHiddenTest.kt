/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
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
import java.util.concurrent.TimeUnit

/**
 * A section whose cards are all hidden takes no cell in HA's sections view (`hui-section.ts` `_updateVisibility`:
 * `content.length > 0 && content.every((element) => element.hidden)` sets `hidden`, and `hui-sections-view.ts` has
 * `.section:has(hui-section[hidden]) { display: none }` and counts `--content-column-count` from the span of the
 * sections that are not hidden). The cells and the columns follow a state change live, as HA's `hidden` does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-land-mdpi")
class SectionsHiddenTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun tile(entity: String) = JSONObject().put("type", "tile").put("entity", entity)

    private fun conditional(gate: String, card: JSONObject) = JSONObject()
        .put("type", "conditional")
        .put("conditions", JSONArray().put(JSONObject().put("condition", "state").put("entity", gate).put("state", "on")))
        .put("card", card)

    private fun section(vararg cards: JSONObject, span: Int? = null) = JSONObject().put("type", "grid").apply {
        put("cards", JSONArray().also { a -> cards.forEach(a::put) })
        span?.let { put("column_span", it) }
    }

    private fun sectionsView(vararg sections: JSONObject, maxColumns: Int? = null, dense: Boolean = false): VitroView {
        for (n in listOf("a", "b", "c", "x", "y")) store.putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to n.uppercase())))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            fetchHistory = { _, _, done -> done(emptyMap()) },
            haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
        )
        val view = JSONObject().put("type", "sections").put("title", "Home").apply { maxColumns?.let { put("max_columns", it) }; if (dense) put("dense_section_placement", true) }
            .put("sections", JSONArray().also { a -> sections.forEach(a::put) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        return vv
    }

    private fun draw(v: View, advanceMs: Long = 0) {
        ShadowLooper.idleMainLooper()
        if (advanceMs > 0) ShadowLooper.idleMainLooper(advanceMs, TimeUnit.MILLISECONDS)
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The sections view's own grid: the outermost [HaGridLayout], whose children are the sections. */
    private fun grid(vv: VitroView): HaGridLayout = all(vv).filterIsInstance<HaGridLayout>().first()

    private fun put(entity: String, state: String) = store.putLocal(EntityState(entity, state, mapOf("friendly_name" to entity)))

    @Test fun aSectionWhoseOnlyCardIsHiddenTakesNoCellAndTheNextSectionTakesItsPlace() {
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(tile("light.a")),
            section(conditional("input_boolean.gate", tile("light.b"))),
            section(tile("light.c")),
        )
        val grid = grid(vv)
        val (first, hidden, third) = (0 until 3).map { grid.getChildAt(it) }
        assertEquals("the section is dropped from the grid", View.GONE, hidden.visibility)
        assertEquals("the columns count the two sections that show", 2, grid.columns)
        // Beside the first section, one column over, as in HA (not in a third column, with a gap where it was).
        assertEquals(first.top, third.top)
        assertEquals(first.width, third.width)
        assertTrue(third.left > first.right)
        assertTrue("two columns, not three: 1032 px of content centered ends at 1236, three would end at 1408", third.right < 1300)
    }

    @Test fun aSectionComesBackWhenItsCardIsShownAndGoesWhenItsHidden() {
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(tile("light.a")),
            section(conditional("input_boolean.gate", tile("light.b"))),
            section(tile("light.c")),
        )
        val grid = grid(vv)
        assertEquals(2, grid.columns)
        val (first, second, third) = (0 until 3).map { grid.getChildAt(it) }
        val twoColumnLeft = third.left

        put("input_boolean.gate", "on")
        draw(vv, advanceMs = 400)
        assertEquals("the section is back", View.VISIBLE, second.visibility)
        assertEquals("and the columns count it", 3, grid.columns)
        assertEquals(first.top, second.top)
        assertTrue("it takes the second column and the third section moves to the third", second.left > first.left && third.left > second.left)
        assertTrue(third.left > twoColumnLeft)

        put("input_boolean.gate", "off")
        draw(vv, advanceMs = 400)
        assertEquals("gone again once its card is", View.GONE, second.visibility)
        assertEquals(2, grid.columns)
        assertEquals("the third section is back in the second column", twoColumnLeft, third.left)
    }

    @Test fun aSectionWithOneHiddenAndOneShownCardStays() {
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(tile("light.a")),
            section(conditional("input_boolean.gate", tile("light.b")), tile("light.x")),
            section(tile("light.c")),
        )
        val grid = grid(vv)
        val second = grid.getChildAt(1)
        assertEquals(View.VISIBLE, second.visibility)
        assertEquals(3, grid.columns)
        val inner = second as HaGridLayout
        assertEquals("the hidden card leaves no cell in the section, the shown one has it", 1, (0 until inner.childCount).count { inner.getChildAt(it).visibility != View.GONE })

        // The shown card hides too: now every card of the section is, and the section goes.
        put("light.x", "on")
        put("input_boolean.gate", "off")
        val vv2 = sectionsView(
            section(tile("light.a")),
            section(conditional("input_boolean.gate", tile("light.b")), conditional("input_boolean.gate", tile("light.x"))),
            section(tile("light.c")),
        )
        assertEquals(View.GONE, grid(vv2).getChildAt(1).visibility)
        assertEquals(2, grid(vv2).columns)
    }

    /** `dense_section_placement` (hui-sections-view's `.content.dense`): a later section fills a hole, and only there. */
    @Test fun aDenseViewFillsTheHoleAWideSectionLeaves() {
        fun view(dense: Boolean, max: Int = 3) = sectionsView(
            section(tile("light.a"), span = 2), section(tile("light.b"), span = 2), section(tile("light.c")), maxColumns = max, dense = dense,
        )
        fun places(vv: VitroView) = grid(vv).let { g -> (0 until 3).map { g.getChildAt(it) } }
        val (a, b, c) = places(view(true))
        assertTrue("beside the first", c.top == a.top && c.left > a.right)
        assertTrue(b.top > a.top && b.left == a.left)
        val (_, b2, c2) = places(view(false))
        assertTrue("without it, beside the second", c2.top == b2.top && c2.left > b2.right)
        // One column has no holes: the config's order.
        val (x, y, z) = places(view(true, max = 1))
        assertTrue(x.top < y.top && y.top < z.top)
        assertEquals(listOf(x.left, x.left), listOf(y.left, z.left))
    }

    @Test fun aDenseViewsHoleMovesWithTheSectionsThatShow() {
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(conditional("input_boolean.gate", tile("light.a")), span = 2), section(tile("light.b"), span = 2), section(tile("light.x"), span = 2), section(tile("light.c")),
            maxColumns = 3, dense = true,
        )
        val grid = grid(vv)
        fun at(i: Int) = grid.getChildAt(i)
        assertEquals("beside the first that shows", at(1).top, at(3).top)
        put("input_boolean.gate", "on")
        draw(vv, advanceMs = 400)
        assertTrue(at(0).top < at(1).top)
        assertEquals("the hole beside the one that came back", at(0).top, at(3).top)
    }

    @Test fun aDenseViewIsMirroredRightToLeft() {
        val before = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val vv = sectionsView(section(tile("light.a"), span = 2), section(tile("light.b"), span = 2), section(tile("light.c")), maxColumns = 3, dense = true)
            val (a, b, c) = grid(vv).let { g -> (0 until 3).map { g.getChildAt(it) } }
            assertEquals(a.top, c.top)
            assertTrue("the hole is on the left", c.right < a.left)
            assertEquals(a.right, b.right)
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test fun aSectionWithoutCardsStays() {
        val vv = sectionsView(section(tile("light.a")), section(), section(tile("light.c")))
        val grid = grid(vv)
        assertEquals(View.VISIBLE, grid.getChildAt(1).visibility)
        assertEquals(3, grid.columns)
    }

    @Test fun aWideSectionCountsItsSpanAmongTheColumnsThatShow() {
        // A 2-column section and a section beside a hidden one: HA counts 2 + 1 columns, the hidden one none.
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(tile("light.a"), span = 2),
            section(conditional("input_boolean.gate", tile("light.b"))),
            section(tile("light.c")),
        )
        val grid = grid(vv)
        assertEquals(3, grid.columns)
        val wide = grid.getChildAt(0)
        assertTrue("two columns wide", wide.width > grid.getChildAt(2).width)
    }

    @Test fun aHiddenSectionLeavesNoRowGapBehind() {
        // One column: the sections stack, a row gap (24 px at 1 px a dp) apart. The device run's screens had a hidden
        // conditional's section in each row of a batch, and every row under it sat 24 px low per hidden row.
        put("input_boolean.gate", "off")
        val vv = sectionsView(
            section(tile("light.a")),
            section(conditional("input_boolean.gate", tile("light.b"))),
            section(tile("light.c")),
            maxColumns = 1,
        )
        val grid = grid(vv)
        val (first, hidden, third) = (0 until 3).map { grid.getChildAt(it) }
        assertEquals(View.GONE, hidden.visibility)
        assertEquals(1, grid.columns)
        assertEquals("one row gap between the shown sections", first.bottom + 24, third.top)
    }
}
