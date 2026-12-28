/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.rebuildForColumns
import dev.glassworks.engine.vitro.ui.viewColumnsStable
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Verifies in-place sections reflow on column-count/breakpoint changes (#4784 PR B):
 * - Pixel-for-pixel identical rendering vs full rebuild at every column count (1, 2, 3, 4), in both directions,
 *   including crossing the 600 dp narrow/wide column-gap breakpoint, with and without a non-tabbed view sidebar,
 *   while scrolled, with a More Info dialog open, and in RTL.
 * - Strict fallback to [rebuildForColumns] whenever visibility (`view_columns`), responsive header, tabbed sidebar,
 *   multi-column section span clamping, or a pending sliced build cannot be proven identical.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1600dp-h900dp-mdpi")
class SectionsReflowTest {
    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun store(): EntityStore = EntityStore().apply {
        putLocal(EntityState("light.lounge", "on", mapOf("friendly_name" to "Lounge Lamp", "brightness" to 180)))
        putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Kitchen Light")))
        putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Living Temp", "unit_of_measurement" to "°C")))
        putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Ceiling Fan")))
        putLocal(EntityState("binary_sensor.door", "off", mapOf("friendly_name" to "Front Door", "device_class" to "door")))
    }

    private fun tile(entity: String, cols: Int = 6) = JSONObject()
        .put("type", "tile")
        .put("entity", entity)
        .put("grid_options", JSONObject().put("columns", cols))

    private fun section(
        title: String,
        vararg cards: JSONObject,
        columnSpan: Int? = null,
        background: Boolean = false,
        visibility: JSONArray? = null,
    ): JSONObject = JSONObject().apply {
        put("type", "grid")
        put("title", title)
        put("cards", JSONArray().apply { cards.forEach(::put) })
        if (columnSpan != null) put("column_span", columnSpan)
        if (background) put("background", JSONObject().put("type", "color").put("color", "#223344"))
        if (visibility != null) put("visibility", visibility)
    }

    private fun sectionsDashboard(
        sections: JSONArray,
        maxColumns: Int = 4,
        sidebar: JSONObject? = null,
        header: JSONObject? = null,
        footer: JSONObject? = null,
    ): JSONObject {
        val view = JSONObject()
            .put("title", "Home")
            .put("type", "sections")
            .put("max_columns", maxColumns)
            .put("sections", sections)
        if (sidebar != null) view.put("sidebar", sidebar)
        if (header != null) view.put("header", header)
        if (footer != null) view.put("footer", footer)
        return JSONObject().put("views", JSONArray().put(view))
    }

    private fun richSections(): JSONArray = JSONArray()
        .put(section("Lighting", tile("light.lounge"), tile("light.kitchen"), tile("switch.fan", 12), background = true))
        .put(section("Climate", tile("sensor.temp", 12), tile("binary_sensor.door", 6), tile("light.lounge", 6)))
        .put(section("Security", tile("binary_sensor.door", 12), tile("light.kitchen", 6), tile("switch.fan", 6)))
        .put(section("Summary", JSONObject().put("type", "markdown").put("content", "Status **nominal** across rooms."), tile("sensor.temp", 12)))
        .put(section("Controls", tile("light.lounge", 6), tile("light.kitchen", 6), tile("switch.fan", 6), tile("binary_sensor.door", 6)))
        .put(section("Extra", tile("sensor.temp", 6), tile("light.lounge", 6), tile("light.kitchen", 12)))

    private fun layout(owner: VitroView, widthPx: Int, heightPx: Int) {
        owner.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
        owner.layout(0, 0, widthPx, heightPx)
    }

    private fun settleReflow(activity: Activity, owner: VitroView, widthPx: Int, heightPx: Int) {
        org.robolectric.RuntimeEnvironment.setQualifiers("w${widthPx}dp-h${heightPx}dp-mdpi")
        owner.layoutParams = (owner.layoutParams ?: ViewGroup.LayoutParams(widthPx, heightPx)).apply {
            width = widthPx
            height = heightPx
        }
        owner.dispatchConfigurationChanged(activity.resources.configuration)
        layout(owner, widthPx, heightPx)
        ShadowLooper.idleMainLooper()
        layout(owner, widthPx, heightPx)
        ShadowLooper.idleMainLooper()
        layout(owner, widthPx, heightPx)
    }

    private fun renderBitmap(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun assertBitmapsIdentical(label: String, expected: Bitmap, actual: Bitmap) {
        assertEquals("$label width", expected.width, actual.width)
        assertEquals("$label height", expected.height, actual.height)
        val w = expected.width
        val h = expected.height
        val rowA = IntArray(w)
        val rowB = IntArray(w)
        var diffs = 0
        var first = ""
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        var maxCh = 0
        for (y in 0 until h) {
            expected.getPixels(rowA, 0, w, 0, y, w, 1)
            actual.getPixels(rowB, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (rowA[x] != rowB[x]) {
                    val a = rowA[x]
                    val b = rowB[x]
                    val ch = maxOf(
                        kotlin.math.abs(((a ushr 24) and 0xFF) - ((b ushr 24) and 0xFF)),
                        kotlin.math.abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
                        kotlin.math.abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)),
                        kotlin.math.abs((a and 0xFF) - (b and 0xFF)),
                    )
                    if (ch > maxCh) maxCh = ch
                    if (diffs == 0) {
                        first = "first diff at ($x,$y): expected=#${Integer.toHexString(a)} actual=#${Integer.toHexString(b)}"
                    }
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                    diffs++
                }
            }
        }
        assertEquals("$label must match full rebuild pixel-for-pixel ($first bbox=[$minX..$maxX,$minY..$maxY] maxCh=$maxCh)", 0, diffs)
    }

    private fun buildOwner(
        activity: Activity,
        dashJson: JSONObject,
        widthPx: Int,
        heightPx: Int,
        rtl: Boolean = false,
        dark: Boolean = true,
        st: EntityStore = store(),
    ): VitroView {
        if (rtl) {
            activity.applicationInfo.flags =
                activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        }
        val owner = VitroView(activity, st, 0xFF111111.toInt()).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            darkMode = dark
            useTestSession(testSession(store = st))
            applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
        }
        activity.setContentView(owner, ViewGroup.LayoutParams(widthPx, heightPx))
        owner.setDashboard(LovelaceParser.parseDashboard(dashJson), null)
        settleReflow(activity, owner, widthPx, heightPx)
        return owner
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reflowMatchesFullRebuildPixelForPixelAcrossAllColumnCountsBothWaysAndRtl() {
        // Widths choosing 1 (500, narrow gap 8dp), 2 (800, wide gap 32dp), 3 (1160), 4 (1500) columns.
        val widths = listOf(1500, 1160, 800, 500, 800, 1160, 1500)
        val expectedCols = listOf(4, 3, 2, 1, 2, 3, 4)
        val heightPx = 800
        val dash = sectionsDashboard(
            richSections(),
            maxColumns = 4,
            sidebar = JSONObject().put("sections", JSONArray().put(section("Side", tile("sensor.temp", 12)))),
            footer = JSONObject().put("card", JSONObject().put("type", "markdown").put("content", "Footer")),
        )

        try {
            for (rtl in listOf(false, true)) {
                org.robolectric.RuntimeEnvironment.setQualifiers("w${widths.first()}dp-h${heightPx}dp-mdpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildOwner(ctrl.get(), dash, widths.first(), heightPx, rtl = rtl)
                    val initialFrame = all(owner).filterIsInstance<SectionsViewLayout>().single()
                    val initialFirstCard = (initialFrame.content as HaGridLayout).getChildAt(0)

                    for (i in 1 until widths.size) {
                        val w = widths[i]
                        val cols = expectedCols[i]
                        settleReflow(ctrl.get(), owner, w, heightPx)
                        val frameNow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                        assertSame("rtl=$rtl step=$i (w=$w) must reuse SectionsViewLayout", initialFrame, frameNow)
                        assertSame("rtl=$rtl step=$i (w=$w) must reuse section views", initialFirstCard, (frameNow.content as HaGridLayout).getChildAt(0))
                        assertEquals("rtl=$rtl step=$i column count", cols, frameNow.columnCount)

                        val actual = renderBitmap(owner)
                        lateinit var expected: Bitmap
                        Robolectric.buildActivity(Activity::class.java).setup().use { freshCtrl ->
                            val fresh = buildOwner(freshCtrl.get(), dash, w, heightPx, rtl = rtl)
                            expected = renderBitmap(fresh)
                        }
                        try {
                            assertBitmapsIdentical("rtl=$rtl step=$i w=$w cols=$cols", expected, actual)
                        } finally {
                            actual.recycle()
                            expected.recycle()
                        }
                    }
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reflowWhileScrolledMatchesRebuildForColumnsScrollAndPixels() {
        val tall = JSONArray()
        for (i in 0 until 12) {
            tall.put(section("Room $i", tile("light.lounge", 6), tile("light.kitchen", 6), tile("switch.fan", 12)))
        }
        val dash = sectionsDashboard(tall, maxColumns = 4)
        val heightPx = 360 // Short viewport so every column count scrolls.
        val transitions = listOf(1160 to 800, 800 to 500, 500 to 1160)

        try {
            for ((fromW, toW) in transitions) {
                lateinit var reflowBmp: Bitmap
                lateinit var rebuildBmp: Bitmap
                var reflowScrollY = -1
                var rebuildScrollY = -1

                org.robolectric.RuntimeEnvironment.setQualifiers("w${fromW}dp-h${heightPx}dp-mdpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildOwner(ctrl.get(), dash, fromW, heightPx)
                    val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                    val scroll = all(owner).filterIsInstance<ScrollView>().first()
                    val range = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                    assertTrue("test view must be scrollable at $fromW (range=$range)", range > 100)
                    scroll.scrollTo(0, range / 2)

                    settleReflow(ctrl.get(), owner, toW, heightPx)
                    assertSame("scrolled reflow $fromW->$toW must reuse SectionsViewLayout", frameBefore, all(owner).filterIsInstance<SectionsViewLayout>().single())
                    reflowScrollY = scroll.scrollY
                    reflowBmp = renderBitmap(owner)
                }

                org.robolectric.RuntimeEnvironment.setQualifiers("w${fromW}dp-h${heightPx}dp-mdpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildOwner(ctrl.get(), dash, fromW, heightPx)
                    val scroll = all(owner).filterIsInstance<ScrollView>().first()
                    val range = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                    scroll.scrollTo(0, range / 2)

                    // Match the exact resize-before-rebuild sequence of rebuildForColumns.
                    org.robolectric.RuntimeEnvironment.setQualifiers("w${toW}dp-h${heightPx}dp-mdpi")
                    owner.layoutParams = owner.layoutParams.apply { width = toW; height = heightPx }
                    owner.dispatchConfigurationChanged(ctrl.get().resources.configuration)
                    layout(owner, toW, heightPx)
                    owner.rebuildForColumns(0)
                    settleReflow(ctrl.get(), owner, toW, heightPx)
                    rebuildScrollY = all(owner).filterIsInstance<ScrollView>().first().scrollY
                    rebuildBmp = renderBitmap(owner)
                }

                try {
                    assertEquals("scrollY after $fromW->$toW must match rebuildForColumns", rebuildScrollY, reflowScrollY)
                    assertBitmapsIdentical("scrolled $fromW->$toW", rebuildBmp, reflowBmp)
                } finally {
                    reflowBmp.recycle()
                    rebuildBmp.recycle()
                }
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reflowWithDialogOpenKeepsDialogAliveAndMatchesFullRebuild() {
        val dash = sectionsDashboard(richSections(), maxColumns = 4)
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val savedScale = scale.reader
        scale.reader = { 0f }
        try {
            lateinit var reflowBmp: Bitmap
            lateinit var rebuildBmp: Bitmap

            // Open More Info at 1160x720 (wide dialog > 870 dp) and reflow to 800x720 (3 -> 2 cols)
            // vs rebuildForColumns(0) with the same open dialog (MoreInfoSheet keeps its initial wide mode,
            // matching HA's ha-adaptive-dialog).
            org.robolectric.RuntimeEnvironment.setQualifiers("w1160dp-h720dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), dash, 1160, 720)
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.openMoreInfo("light.lounge")
                settleReflow(ctrl.get(), owner, 1160, 720)
                ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                layout(owner, 1160, 720)
                val sheetBefore = requireNotNull(owner.openSheet)

                settleReflow(ctrl.get(), owner, 800, 720)
                ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                layout(owner, 800, 720)
                assertSame("reflow with dialog open must reuse SectionsViewLayout", frameBefore, all(owner).filterIsInstance<SectionsViewLayout>().single())
                assertSame("open MoreInfoSheet must stay alive across reflow", sheetBefore, owner.openSheet)
                reflowBmp = renderBitmap(owner)
            }

            org.robolectric.RuntimeEnvironment.setQualifiers("w1160dp-h720dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), dash, 1160, 720)
                owner.openMoreInfo("light.lounge")
                settleReflow(ctrl.get(), owner, 1160, 720)
                ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                layout(owner, 1160, 720)

                org.robolectric.RuntimeEnvironment.setQualifiers("w800dp-h720dp-mdpi")
                owner.layoutParams = owner.layoutParams.apply { width = 800; height = 720 }
                owner.dispatchConfigurationChanged(ctrl.get().resources.configuration)
                layout(owner, 800, 720)
                owner.rebuildForColumns(0)
                settleReflow(ctrl.get(), owner, 800, 720)
                ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                layout(owner, 800, 720)
                rebuildBmp = renderBitmap(owner)
            }

            try {
                assertBitmapsIdentical("reflow with MoreInfo dialog open", rebuildBmp, reflowBmp)
            } finally {
                reflowBmp.recycle()
                rebuildBmp.recycle()
            }
        } finally {
            scale.reader = savedScale
            org.robolectric.RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun fallsBackToFullRebuildWhenViewColumnsConditionHeaderTabModeOrSpanChanges() {
        try {
            // 1. view_columns condition stable (min: 2 across 3 -> 2) reflows in place; crossing 2 -> 1 falls back.
            val vcCond = JSONArray().put(JSONObject().put("condition", "view_columns").put("min", 2))
            val vcDash = sectionsDashboard(
                JSONArray()
                    .put(section("Always", tile("light.lounge", 12)))
                    .put(section("DesktopOnly", tile("light.kitchen", 12), visibility = vcCond))
                    .put(section("Third", tile("sensor.temp", 12))),
                maxColumns = 4,
            )
            org.robolectric.RuntimeEnvironment.setQualifiers("w1160dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), vcDash, 1160, 700)
                val f3 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                // 3 -> 2: min:2 stays true -> in-place reflow.
                settleReflow(ctrl.get(), owner, 800, 700)
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("stable view_columns (3->2) must reflow in place", f3, f2)
                assertEquals(View.VISIBLE, (f2.content as HaGridLayout).getChildAt(1).visibility)
                // 2 -> 1: min:2 flips true->false -> full rebuild fallback.
                settleReflow(ctrl.get(), owner, 500, 700)
                val f1 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("changing view_columns (2->1) must fall back to full rebuild", f2, f1)
                assertEquals(View.GONE, (f1.content as HaGridLayout).getChildAt(1).visibility)
            }

            // 2. Tabbed sidebar crossing 2 -> 1 falls back to full rebuild so SidebarTabsView & boxPins are created.
            val tabbedDash = sectionsDashboard(
                JSONArray().put(section("Main", tile("light.lounge", 12))).put(section("Other", tile("light.kitchen", 12))),
                maxColumns = 3,
                sidebar = JSONObject()
                    .put("content_label", "Main")
                    .put("sidebar_label", "Side")
                    .put("sections", JSONArray().put(section("Side", tile("sensor.temp", 12)))),
            )
            org.robolectric.RuntimeEnvironment.setQualifiers("w1160dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), tabbedDash, 1160, 700)
                val fWide = all(owner).filterIsInstance<SectionsViewLayout>().single()
                settleReflow(ctrl.get(), owner, 500, 700)
                val fNarrow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("tabbed sidebar entering 1 col must fall back to rebuild", fWide, fNarrow)
                assertTrue(fNarrow.tabsUsed())
            }

            // 3. Multi-column section (column_span: 2): 3 -> 2 keeps span=2 (in-place); 2 -> 1 clamps span 2->1 (fallback).
            val spanDash = sectionsDashboard(
                JSONArray()
                    .put(section("Wide", tile("light.lounge", 18), columnSpan = 2))
                    .put(section("Single", tile("light.kitchen", 12))),
                maxColumns = 4,
            )
            org.robolectric.RuntimeEnvironment.setQualifiers("w1160dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), spanDash, 1160, 700)
                val f3 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                settleReflow(ctrl.get(), owner, 800, 700)
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("column_span:2 across 3->2 keeps span=2 and reflows in place", f3, f2)
                settleReflow(ctrl.get(), owner, 500, 700)
                val f1 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("column_span:2 clamping 2->1 must fall back to full rebuild", f2, f1)
            }

            // 4. Responsive header crossing 768 dp falls back to full rebuild.
            val respDash = sectionsDashboard(
                JSONArray().put(section("Main", tile("light.lounge", 12))).put(section("Second", tile("light.kitchen", 12))),
                maxColumns = 3,
                header = JSONObject()
                    .put("layout", "responsive")
                    .put("card", JSONObject().put("type", "markdown").put("content", "# Welcome")),
            )
            org.robolectric.RuntimeEnvironment.setQualifiers("w900dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), respDash, 900, 700)
                val fWide = all(owner).filterIsInstance<SectionsViewLayout>().single()
                settleReflow(ctrl.get(), owner, 700, 700)
                val fNarrow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("responsive header crossing 768 dp must fall back to full rebuild", fWide, fNarrow)
            }
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun viewColumnsStableChecksNestedCardJsonAndFailsClosedOnUnparseableCondition() {
        val nested = sectionsDashboard(
            JSONArray().put(
                section(
                    "Nested",
                    JSONObject()
                        .put("type", "vertical-stack")
                        .put(
                            "cards",
                            JSONArray().put(
                                tile("light.lounge", 12).put(
                                    "visibility",
                                    JSONArray().put(JSONObject().put("condition", "view_columns").put("max", 2)),
                                ),
                            ),
                        ),
                ),
            ),
        )
        val view = LovelaceParser.parseDashboard(nested).views.single()
        assertTrue("1 <-> 2 keeps max:2 true", view.viewColumnsStable(1, 2))
        assertFalse("2 <-> 3 flips nested max:2", view.viewColumnsStable(2, 3))

        val broken = sectionsDashboard(
            JSONArray().put(
                section(
                    "Broken",
                    tile("light.lounge", 12).put(
                        "visibility",
                        JSONArray().put(JSONObject().put("condition", "view_columns").put("min", "not-a-number")),
                    ),
                ),
            ),
        )
        val brokenView = LovelaceParser.parseDashboard(broken).views.single()
        assertFalse("unparseable view_columns must fail closed", brokenView.viewColumnsStable(2, 3))
    }
}
