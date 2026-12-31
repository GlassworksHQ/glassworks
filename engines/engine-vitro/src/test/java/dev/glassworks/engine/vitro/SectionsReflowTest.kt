/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.rebuildForColumns
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.restoreScrollShare
import dev.glassworks.engine.vitro.ui.viewColumnsStable
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Verifies in-place sections reflow on sidebar dock width changes (#4784 PR B):
 * - Pixel-for-pixel viewport parity AND exact bounds of every card across the entire scrollable view vs a fresh
 *   build, across column transitions 4<->3, 3<->2, 2<->1 in both directions, in LTR and RTL, and at densities
 *   1.0, 1.5, and 2.625.
 * - Scrolled reflow preserves proportional scroll share and stops any running fling before restoring.
 * - Open More Info dialog stays alive and matches `rebuildForColumns` pixel-for-pixel.
 * - Fall back to `rebuildForColumns` when a window resize triggers a grid change (pinned `%` cards, `phoneSized` chip rows,
 *   responsive headers), hidden or visible multi-column section span changes, `view_columns` condition flips,
 *   tabbed sidebar mode switches, and in-progress sliced builds.
 * - Detached-then-reattached `asked` reset, hidden cached view resized while on another view, and back-to-back
 *   dock toggles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1600dp-h900dp-mdpi")
class SectionsReflowTest {
    @Test
    fun returningToACachedGridKeepsTheUnsentTodo() = checkUnsentField(todo = true)

    @Test
    fun returningToACachedGridKeepsTheUnsentTextRow() = checkUnsentField(todo = false)

    @Test
    fun aViewWaitingForStatesKeepsBothViewsUnsentTextSeparate() = checkUnsentField(todo = true, wait = true)

    private fun checkUnsentField(todo: Boolean, wait: Boolean = false) {
        val st = store().apply {
            putLocal(EntityState("todo.shopping", "0", mapOf("supported_features" to 127)))
            putLocal(EntityState("input_text.note", "old", mapOf("min" to 0, "max" to 100, "mode" to "text")))
        }
        val list = JSONObject("""{"type":"todo-list","entity":"todo.shopping"}""")
        val card = if (todo) list else JSONObject("""{"type":"entities","entities":["input_text.note"]}""")
        val sections = JSONArray().put(section("Notes", card)).put(section("Wide", tile("light.lounge", 18), columnSpan = 3))
        val other = section("Second", JSONObject(list.toString()), tile(if (wait) "light.late" else "light.lounge"))
        val dash = sectionsDashboard(sections)
        dash.getJSONArray("views").put(JSONObject().put("title", "Other").put("type", "sections")
            .put("sections", JSONArray().put(other)))
        RuntimeEnvironment.setQualifiers("w1280dp-h500dp-mdpi")
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, 1280, 500, st = st)
                fun input(index: Int = 0) = all(requireNotNull(owner.viewCache[index])).filterIsInstance<EditText>().single()
                val before = input()
                before.setText("unsent")
                owner.holdFirstBuildForStatesMs = 5000
                owner.renderView(1, forceRebuild = false)
                if (wait) {
                    assertNull(owner.viewCache[1])
                    st.putLocal(EntityState("light.late", "on", emptyMap()))
                }
                settleDock(owner, 1280, 500)
                assertSame(before, input())
                assertEquals("still in the cached view", "unsent", before.text.toString())
                assertEquals("", input(1).text.toString())
                input(1).setText("other draft")
                owner.sidebar.toggle()
                owner.renderView(0, forceRebuild = false)
                settleDock(owner, 1280, 500)
                assertNotSame("the wide section now spans three columns", before, input())
                assertEquals("after rebuilding", "unsent", input().text.toString())
                owner.renderView(1, forceRebuild = false)
                settleDock(owner, 1280, 500)
                assertEquals("the view left behind", "other draft", input(1).text.toString())
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun scrollShareWaitsForContentAndNeverOverridesANewerScroll() {
        for (userScroll in listOf(0, 37)) {
            val scroll = ScrollView(RuntimeEnvironment.getApplication())
            val child = View(scroll.context)
            child.minimumHeight = 100
            scroll.addView(child)
            val exact = MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY)
            scroll.restoreScrollShare(0.5f)
            scroll.measure(exact, exact)
            scroll.layout(0, 0, 100, 100)
            assertEquals(0, scroll.scrollY)
            child.minimumHeight = 500
            scroll.measure(exact, exact)
            // The child grew before the scroller's next layout callback.
            child.layout(0, 0, 100, child.measuredHeight)
            scroll.scrollTo(0, userScroll)
            assertEquals(userScroll, scroll.scrollY)
            scroll.layout(0, 0, 100, 100)
            assertEquals(500, child.height)
            assertEquals(if (userScroll == 0) 200 else userScroll, scroll.scrollY)
            scroll.scrollTo(0, 88)
            scroll.requestLayout()
            scroll.measure(exact, exact)
            scroll.layout(0, 0, 100, 100)
            assertEquals(88, scroll.scrollY)
        }
    }

    @Test
    fun returningToACachedGridThatMustRebuildKeepsTheScrollShare() = checkGridReturn(250)

    @Test
    fun returningToAnUnscrolledGridStartsAtTheTop() = checkGridReturn(0)

    @Test
    fun returningToAnEvictedGridRestoresTheSavedOffsetOnlyOnce() = checkGridReturn(75, evict = true)

    private fun checkGridReturn(offset: Int, evict: Boolean = false) {
        val sections = richSections().put(section("Wide", tile("light.lounge", 18), columnSpan = 3))
        val dash = sectionsDashboard(sections)
        dash.getJSONArray("views").put(JSONObject().put("title", "Other").put("type", "sections")
            .put("sections", JSONArray().put(section("Second", tile("light.lounge", 12)))))
        RuntimeEnvironment.setQualifiers("w1280dp-h500dp-mdpi")
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, 1280, 500, dock = "docked")
                fun ScrollView.range() = getChildAt(0).height - height
                val before = requireNotNull(owner.currentScroll())
                val oldRange = before.range()
                assertTrue(oldRange > offset)
                before.scrollTo(0, offset)
                assertEquals(offset, before.scrollY)
                owner.renderView(1, forceRebuild = false)
                settleDock(owner, 1280, 500)
                if (evict) owner.keptViews.drop(0)
                owner.sidebar.toggle()
                owner.renderView(0, forceRebuild = false)
                layout(owner, 1280, 500)
                val after = requireNotNull(owner.currentScroll())
                assertNotSame("the wide section now spans three columns", before, after)
                assertTrue(after.range() > 100 && after.range() != oldRange)
                val expected = if (evict) offset else (offset.toFloat() / oldRange * after.range()).roundToInt()
                assertEquals("first frame", expected, after.scrollY)
                after.scrollTo(0, 100)
                after.requestLayout()
                settleDock(owner, 1280, 500)
                assertEquals("later layouts keep the user's position", 100, after.scrollY)
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun switchingBeforeTheNextLayoutUsesTheCollapsedDockOnTheFirstFrame() {
        val dash = sectionsDashboard(richSections(), maxColumns = 4)
        dash.getJSONArray("views").put(JSONObject().put("title", "Other").put("type", "sections")
            .put("max_columns", 4).put("sections", richSections()))
        RuntimeEnvironment.setQualifiers("w1280dp-h800dp-mdpi")
        try {
            for (cached in listOf(false, true)) {
                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildDockedOwner(ctrl.get(), dash, 1280, 800, dock = "docked")
                    fun visibleGrid() = all(owner).filterIsInstance<SectionsViewLayout>().single { it.isShown }
                    val previous = if (cached) {
                        owner.renderView(1, forceRebuild = false)
                        settleDock(owner, 1280, 800)
                        val frame = visibleGrid()
                        val cards = all(frame).filterIsInstance<CardSurface>().toList()
                        assertTrue(cards.isNotEmpty())
                        owner.renderView(0, forceRebuild = false)
                        settleDock(owner, 1280, 800)
                        frame to cards
                    } else null
                    assertEquals(2, visibleGrid().columnCount)
                    owner.sidebar.toggle()
                    owner.renderView(1, forceRebuild = false)
                    layout(owner, 1280, 800)
                    assertEquals(56, owner.sidebar.inset)
                    val shown = visibleGrid()
                    assertEquals("first frame, cached=$cached", 3, shown.columnCount)
                    previous?.let { (frame, cards) ->
                        assertSame(frame, shown)
                        val now = all(shown).filterIsInstance<CardSurface>().toList()
                        assertEquals(cards.size, now.size)
                        cards.forEachIndexed { i, card -> assertSame("cached card $i", card, now[i]) }
                    }
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    private val sidebarPanels = listOf(
        SidebarPanel("lovelace", "Overview", "mdi:view-dashboard", dashboard = true, admin = false, show = true, defaultVisible = true, configured = true),
        SidebarPanel("energy", "Energy", "mdi:lightning-bolt", dashboard = false, admin = false, show = true, defaultVisible = true, configured = true),
    )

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
        .put(section("Upstairs", tile("light.lounge", 12), tile("switch.fan", 6), tile("sensor.temp", 6)))
        .put(section("Garage", tile("binary_sensor.door", 12), tile("light.kitchen", 12)))

    private fun layout(owner: VitroView, widthPx: Int, heightPx: Int) {
        owner.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
        owner.layout(0, 0, widthPx, heightPx)
    }

    private fun settleDock(owner: VitroView, widthPx: Int, heightPx: Int) {
        layout(owner, widthPx, heightPx)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        layout(owner, widthPx, heightPx)
        // Cards off the screen get their layout after the page has been still for a moment.
        ShadowLooper.idleMainLooper(ViewportCull.WAIT_MS + 100, TimeUnit.MILLISECONDS)
        layout(owner, widthPx, heightPx)
    }

    private fun settleWindowResize(activity: Activity, owner: VitroView, qualifier: String, widthPx: Int, heightPx: Int) {
        RuntimeEnvironment.setQualifiers(qualifier)
        owner.layoutParams = (owner.layoutParams ?: ViewGroup.LayoutParams(widthPx, heightPx)).apply {
            width = widthPx
            height = heightPx
        }
        owner.dispatchConfigurationChanged(activity.resources.configuration)
        settleDock(owner, widthPx, heightPx)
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
                        abs(((a ushr 24) and 0xFF) - ((b ushr 24) and 0xFF)),
                        abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
                        abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)),
                        abs((a and 0xFF) - (b and 0xFF)),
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

    /** Capture snapped bounds and unsnapped cell heights throughout the view, including below the viewport. */
    private fun allSectionCardBounds(frame: SectionsViewLayout): List<String> {
        fun relRect(v: View, root: View): Rect {
            var x = 0
            var y = 0
            var cur: View? = v
            while (cur != null && cur !== root) {
                x += cur.left
                y += cur.top
                cur = cur.parent as? View
            }
            return Rect(x, y, x + v.width, y + v.height)
        }
        val out = ArrayList<String>()
        val grids = ArrayList<HaGridLayout>()
        val contentGrid = frame.content as HaGridLayout
        for (i in 0 until contentGrid.childCount) (contentGrid.getChildAt(i) as? HaGridLayout)?.let(grids::add)
        (frame.sidebar as? ViewGroup)?.let { sb ->
            for (i in 0 until sb.childCount) (sb.getChildAt(i) as? HaGridLayout)?.let(grids::add)
        }
        grids.forEachIndexed { sIdx, secGrid ->
            val sr = relRect(secGrid, frame)
            out += "sec[$sIdx](${secGrid.visibility}):${sr.left},${sr.top},${sr.right},${sr.bottom}"
            for (cIdx in 0 until secGrid.childCount) {
                val child = secGrid.getChildAt(cIdx)
                val cr = relRect(child, frame)
                val exact = (child.layoutParams as HaGridLayout.LayoutParams).exactHeightPx
                out += "sec[$sIdx].child[$cIdx](${child.javaClass.simpleName},${child.visibility}):${cr.left},${cr.top},${cr.right},${cr.bottom} measured=${child.measuredHeight} exact=$exact"
            }
        }
        frame.footer?.let { f ->
            val fr = relRect(f, frame)
            out += "footer(${f.visibility}):${fr.left},${fr.top},${fr.right},${fr.bottom}"
        }
        return out
    }

    private fun buildDockedOwner(
        activity: Activity,
        dashJson: JSONObject,
        widthPx: Int,
        heightPx: Int,
        dock: String = "docked",
        rtl: Boolean = false,
        dark: Boolean = true,
        hideSidebar: Boolean = false,
        st: EntityStore = store(),
    ): VitroView {
        if (rtl) {
            activity.applicationInfo.flags =
                activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        }
        val owner = VitroView(activity, st, 0xFF111111.toInt()).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            darkMode = dark
            sidebar.panels = { sidebarPanels }
            useTestSession(
                testSession(
                    store = st,
                    haUser = { JSONObject("""{"id":"sam","name":"Sam","is_admin":true}""") },
                    pageStorage = { JSONObject().put("dockedSidebar", JSONObject.quote(dock)) },
                    subscribeWs = { msg, cb, _ ->
                        if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                        val stop: () -> Unit = {}
                        stop
                    },
                ),
            )
            applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", hideSidebar))
        }
        activity.setContentView(owner, ViewGroup.LayoutParams(widthPx, heightPx))
        // Lay out once before setDashboard so viewport and sidebar.inset match the docked window on the initial build.
        layout(owner, widthPx, heightPx)
        owner.setDashboard(LovelaceParser.parseDashboard(dashJson), null)
        settleDock(owner, widthPx, heightPx)
        return owner
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dockReflowMatchesFullRebuildForPixelsAndAllCardBoundsAcrossColumnCountsDensitiesAndRtl() {
        val sections = richSections()
        // A fractional slot exercises the exact cell height passed to the tile, even if its bounds round identically.
        sections.getJSONObject(0).getJSONArray("cards").getJSONObject(0).getJSONObject("grid_options").put("rows", 1.3)
        val dash = sectionsDashboard(
            sections,
            maxColumns = 4,
            sidebar = JSONObject().put("sections", JSONArray().put(section("Side", tile("sensor.temp", 12)))),
            footer = JSONObject().put("card", JSONObject().put("type", "markdown").put("content", "Footer")),
        )
        data class Case(val wDp: Int, val hDp: Int, val dpi: String, val density: Float, val expandedCols: Int, val collapsedCols: Int, val rtl: Boolean)
        val cases = listOf(
            // 4 <-> 3 columns (1500 dp: expanded 1244 dp = 3 cols, collapsed 1444 dp = 4 cols)
            Case(1500, 800, "mdpi", 1f, 3, 4, rtl = false),
            Case(1500, 800, "mdpi", 1f, 3, 4, rtl = true),
            // 3 <-> 2 columns (1280 dp Shelly XL: expanded 1024 dp = 2 cols, collapsed 1224 dp = 3 cols) at 1.0, 1.5, 2.625
            Case(1280, 800, "mdpi", 1f, 2, 3, rtl = false),
            Case(1280, 800, "mdpi", 1f, 2, 3, rtl = true),
            Case(1280, 800, "hdpi", 1.5f, 2, 3, rtl = false),
            Case(1280, 800, "420dpi", 2.625f, 2, 3, rtl = false),
            // 2 <-> 1 columns (872 dp: expanded 616 dp = 1 col, collapsed 816 dp = 2 cols) at 1.0 and 1.5
            Case(872, 800, "mdpi", 1f, 1, 2, rtl = false),
            Case(872, 800, "mdpi", 1f, 1, 2, rtl = true),
            Case(872, 800, "hdpi", 1.5f, 1, 2, rtl = false),
        )
        try {
            for (c in cases) {
                val q = "w${c.wDp}dp-h${c.hDp}dp-${c.dpi}"
                val wPx = (c.wDp * c.density).roundToInt()
                val hPx = (c.hDp * c.density).roundToInt()
                RuntimeEnvironment.setQualifiers(q)
                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildDockedOwner(ctrl.get(), dash, wPx, hPx, dock = "docked", rtl = c.rtl)
                    val initialFrame = all(owner).filterIsInstance<SectionsViewLayout>().single()
                    val initialFirstSection = (initialFrame.content as HaGridLayout).getChildAt(0)
                    assertEquals("initial expanded cols ($c)", c.expandedCols, initialFrame.columnCount)

                    // Both directions: expanded -> collapsed -> expanded.
                    for ((step, targetDock, expectedCols) in listOf(
                        Triple("collapse", "auto", c.collapsedCols),
                        Triple("expand", "docked", c.expandedCols),
                    )) {
                        owner.sidebar.toggle()
                        settleDock(owner, wPx, hPx)
                        val frameNow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                        assertSame("$c $step must reuse SectionsViewLayout", initialFrame, frameNow)
                        assertSame("$c $step must reuse section views", initialFirstSection, (frameNow.content as HaGridLayout).getChildAt(0))
                        assertEquals("$c $step columnCount", expectedCols, frameNow.columnCount)

                        val firstTile = all(initialFirstSection).filterIsInstance<TileCardView>().first()
                        val slot = firstTile.layoutParams as HaGridLayout.LayoutParams
                        assertEquals("$c $step tile height for 1.3 rows", 75.2f * c.density, slot.exactHeightPx, 0.001f)
                        val actualBounds = allSectionCardBounds(frameNow)
                        val actualBmp = renderBitmap(owner)
                        lateinit var expectedBounds: List<String>
                        lateinit var expectedBmp: Bitmap
                        Robolectric.buildActivity(Activity::class.java).setup().use { freshCtrl ->
                            val fresh = buildDockedOwner(freshCtrl.get(), dash, wPx, hPx, dock = targetDock, rtl = c.rtl)
                            expectedBounds = allSectionCardBounds(all(fresh).filterIsInstance<SectionsViewLayout>().single())
                            expectedBmp = renderBitmap(fresh)
                        }
                        try {
                            assertTrue("bounds list should cover all sections including below viewport", actualBounds.size > 20)
                            assertEquals("$c $step all card bounds across entire view", expectedBounds, actualBounds)
                            assertBitmapsIdentical("$c $step", expectedBmp, actualBmp)
                        } finally {
                            actualBmp.recycle()
                            expectedBmp.recycle()
                        }
                    }
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    private fun withWarmingSections(check: (VitroView) -> Unit) {
        val dash = sectionsDashboard(richSections())
        val views = dash.getJSONArray("views")
        views.getJSONObject(0).put("path", "home")
        views.put(JSONObject(views.getJSONObject(0).toString()).put("path", "rooms").put("title", "Rooms"))
        views.getJSONObject(0).getJSONArray("sections").getJSONObject(0).getJSONArray("cards").getJSONObject(0)
            .put("tap_action", JSONObject("""{"action":"navigate","navigation_path":"/lovelace/rooms"}"""))
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = buildDockedOwner(ctrl.get(), dash, 1280, 360)
            owner.resourcesList = emptyList()
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(1024L shl 20, 128L shl 20, 2048L shl 20, false)
            }
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.onScreenStateChanged()
            check(owner)
        }
    }

    private fun sectionsFrame(owner: VitroView, index: Int) =
        all(checkNotNull(owner.viewCache[index])).filterIsInstance<SectionsViewLayout>().single()

    @Test
    @Config(qualifiers = "w1280dp-h360dp-mdpi")
    fun dockChangeReplacesOldWidthPreparationAndPromotedSectionsCanReflow() {
        withWarmingSections { owner ->
            ShadowLooper.idleMainLooper(4_000, TimeUnit.MILLISECONDS)
            assertTrue(1 in owner.viewCache.preparedViews && 1 !in owner.viewCache.unfinished)
            val old = sectionsFrame(owner, 1)
            assertEquals(2, old.columnCount)
            owner.sidebar.toggle()
            settleDock(owner, 1280, 360)
            assertFalse("The old width must never be available on a tap", 1 in owner.viewCache)
            ShadowLooper.idleMainLooper(4_000, TimeUnit.MILLISECONDS)
            val warmed = sectionsFrame(owner, 1)
            assertNotSame(old, warmed)
            assertEquals(3, warmed.columnCount)
            assertTrue(owner.navigateToView("rooms"))
            settleDock(owner, 1280, 360)
            assertSame(warmed, sectionsFrame(owner, 1))
            owner.sidebar.toggle()
            settleDock(owner, 1280, 360)
            assertSame("A promoted grid must support in-place reflow too", warmed, sectionsFrame(owner, 1))
            assertEquals(2, warmed.columnCount)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h360dp-mdpi")
    fun dockChangeCancelsOnlyTheBackgroundSlices() {
        withWarmingSections { owner ->
            val visible = sectionsFrame(owner, 0)
            val pending = ArrayDeque<Runnable>()
            owner.scheduler.postSlice = { task, _ ->
                pending.addLast(task)
                val cancel = { pending.remove(task); Unit }
                cancel
            }
            ShadowLooper.idleMainLooper(IdleViewPreparer.IDLE_DELAY_MS + 50, TimeUnit.MILLISECONDS)
            while (pending.isNotEmpty() && owner.scheduler.building == null) pending.removeFirst().run()
            assertTrue(owner.scheduler.building?.foreground == false)
            assertTrue(1 in owner.viewCache.unfinished)
            owner.sidebar.toggle()
            settleDock(owner, 1280, 360)
            assertSame(visible, sectionsFrame(owner, 0))
            assertEquals(3, visible.columnCount)
            assertTrue(pending.isEmpty())
            assertTrue(owner.scheduler.building == null)
            assertFalse(1 in owner.viewCache.unfinished || 1 in owner.viewCache.preparedViews || 1 in owner.viewCache)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h360dp-mdpi")
    fun dockChangeKeepsFocusAndScrollOnTheVisibleTreeDuringWarming() {
        withWarmingSections { owner ->
            ShadowLooper.idleMainLooper(4_000, TimeUnit.MILLISECONDS)
            assertTrue(1 in owner.viewCache.preparedViews)
            val oldPrepared = checkNotNull(owner.viewCache[1])
            val frame = sectionsFrame(owner, 0)
            val scroll = checkNotNull(owner.viewCache[0]) as ScrollView
            val tile = all(frame).filterIsInstance<TileCardView>().first()
            tile.isFocusableInTouchMode = true
            assertTrue(tile.requestFocus())
            val range = scroll.getChildAt(0).height - scroll.height
            assertTrue(range > 0)
            scroll.scrollTo(0, range / 2)
            val share = scroll.scrollY.toFloat() / range
            owner.sidebar.toggle()
            settleDock(owner, 1280, 360)
            assertTrue("the hidden tree had the old dock width", owner.viewCache[1] !== oldPrepared)
            assertSame(frame, sectionsFrame(owner, 0))
            assertSame(tile, owner.findFocus())
            val newRange = scroll.getChildAt(0).height - scroll.height
            assertTrue(newRange > 0)
            assertEquals((newRange * share).roundToInt(), scroll.scrollY)
        }
    }

    private fun withTwoTallSections(check: (VitroView, SectionsViewLayout, ScrollView) -> Unit) {
        val sections = JSONArray()
        repeat(2) { i ->
            val room = section("Room $i")
            repeat(18) { room.getJSONArray("cards").put(tile("light.lounge", 12)) }
            sections.put(room)
        }
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = buildDockedOwner(ctrl.get(), sectionsDashboard(sections), 1280, 360)
            val frame = all(owner).filterIsInstance<SectionsViewLayout>().single()
            val scroll = all(owner).filterIsInstance<ScrollView>().first()
            assertEquals(2, frame.columnCount)
            assertTrue(scroll.getChildAt(0).height - scroll.height > 600)
            scroll.scrollTo(0, 100)
            check(owner, frame, scroll)
            assertSame(frame, all(owner).filterIsInstance<SectionsViewLayout>().single())
            assertEquals(2, frame.columnCount)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h360dp-mdpi")
    fun extraColumnCapacityDoesNotRestoreAnOldScrollOnUnrelatedLayout() {
        withTwoTallSections { owner, frame, scroll ->
            owner.sidebar.toggle()
            settleDock(owner, 1280, 360)
            scroll.scrollTo(0, 350)
            frame.requestLayout()
            settleDock(owner, 1280, 360)
            assertEquals("unrelated layout must keep the user's new position", 350, scroll.scrollY)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h360dp-mdpi")
    fun extraColumnCapacityDoesNotStopAFling() {
        withTwoTallSections { owner, _, scroll ->
            scroll.fling(1500)
            owner.sidebar.toggle()
            layout(owner, 1280, 360)
            ShadowLooper.idleMainLooper()
            val y = scroll.scrollY
            ShadowLooper.idleMainLooper(80, TimeUnit.MILLISECONDS)
            scroll.computeScroll()
            assertTrue("the original fling must keep moving", scroll.scrollY > y)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun gridLayoutCardRebuildsItsSidebarDependentChildren() {
        val withDock = tile("light.lounge").put("view_layout", JSONObject("""{"show":{"sidebar":"shown"}}"""))
        val withRail = tile("light.kitchen").put("view_layout", JSONObject("""{"show":{"sidebar":"hidden"}}"""))
        val grid = JSONObject().put("type", "custom:layout-card").put("layout_type", "custom:grid-layout")
            .put("cards", JSONArray().put(withDock).put(withRail))
        val dash = sectionsDashboard(JSONArray().put(section("Lights", grid)))
        val view = LovelaceParser.parseDashboard(dash).views.single()
        assertFalse("sidebar filters require rebuilding even for gap-only changes", view.viewColumnsStable(2, 2))
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = buildDockedOwner(ctrl.get(), dash, 1280, 800)
            fun frame() = all(owner).filterIsInstance<SectionsViewLayout>().single()
            fun entity() = all(frame()).filterIsInstance<TileCardView>().single().config.entity
            val initial = frame()
            assertEquals("light.lounge", entity())
            owner.sidebar.toggle()
            settleDock(owner, 1280, 800)
            assertEquals("light.kitchen", entity())
            assertNotSame(initial, frame())
            owner.sidebar.toggle()
            settleDock(owner, 1280, 800)
            assertEquals("light.lounge", entity())
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dockReflowWhileScrolledStopsFlingAndMatchesRebuild() {
        val tall = JSONArray()
        for (i in 0 until 12) {
            tall.put(section("Room $i", tile("light.lounge", 6), tile("light.kitchen", 6), tile("switch.fan", 12)))
        }
        val dash = sectionsDashboard(tall, maxColumns = 4)
        val wPx = 1280
        val hPx = 360
        RuntimeEnvironment.setQualifiers("w1280dp-h360dp-mdpi")
        try {
            for (startDock in listOf("auto", "docked")) {
                lateinit var reflowBmp: Bitmap
                lateinit var rebuildBmp: Bitmap
                lateinit var reflowBounds: List<String>
                lateinit var rebuildBounds: List<String>
                var startShare = 0f
                var reflowScrollY = -1
                var rebuildScrollY = -1

                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val owner = buildDockedOwner(ctrl.get(), dash, wPx, hPx, dock = startDock)
                    val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                    val scroll = all(owner).filterIsInstance<ScrollView>().first()
                    val range = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                    assertTrue("test view must be scrollable (range=$range)", range > 200)
                    scroll.scrollTo(0, range / 2)
                    startShare = scroll.scrollY.toFloat() / range

                    owner.sidebar.toggle()
                    settleDock(owner, wPx, hPx)
                    val frameAfter = all(owner).filterIsInstance<SectionsViewLayout>().single()
                    assertSame("scrolled dock toggle must reuse SectionsViewLayout", frameBefore, frameAfter)
                    reflowScrollY = scroll.scrollY
                    assertTrue("reflow must keep a positive scroll offset", reflowScrollY > 0)
                    assertEquals((startShare * (scroll.getChildAt(0).height - scroll.height)).roundToInt(), reflowScrollY)
                    reflowBounds = allSectionCardBounds(frameAfter)
                    reflowBmp = renderBitmap(owner)
                    assertEquals("draw()/computeScroll() must not snap scrollY back after reflow", reflowScrollY, scroll.scrollY)
                }

                Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                    val targetDock = if (startDock == "auto") "docked" else "auto"
                    val owner = buildDockedOwner(ctrl.get(), dash, wPx, hPx, dock = targetDock)
                    val scroll = all(owner).filterIsInstance<ScrollView>().first()
                    scroll.scrollTo(0, (startShare * (scroll.getChildAt(0).height - scroll.height)).roundToInt())
                    settleDock(owner, wPx, hPx)
                    rebuildScrollY = scroll.scrollY
                    rebuildBounds = allSectionCardBounds(all(owner).filterIsInstance<SectionsViewLayout>().single())
                    rebuildBmp = renderBitmap(owner)
                }

                try {
                    assertEquals("scrollY after dock toggle from $startDock", rebuildScrollY, reflowScrollY)
                    assertEquals("all card bounds after scrolled dock toggle", rebuildBounds, reflowBounds)
                    assertBitmapsIdentical("scrolled dock toggle from $startDock", rebuildBmp, reflowBmp)
                } finally {
                    reflowBmp.recycle()
                    rebuildBmp.recycle()
                }
            }

            // Running fling must be aborted so it cannot overwrite the restored scroll share on subsequent frames.
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, wPx, hPx, dock = "auto")
                val scroll = all(owner).filterIsInstance<ScrollView>().first()
                val range = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                scroll.scrollTo(0, range / 2)
                scroll.fling(6000)
                owner.sidebar.toggle()
                settleDock(owner, wPx, hPx)
                val settledY = scroll.scrollY
                ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
                scroll.computeScroll()
                assertEquals("running fling must stay stopped after reflow restores scroll position", settledY, scroll.scrollY)
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun dockReflowWithDialogOpenKeepsDialogAliveAndMatchesRebuild() {
        val dash = sectionsDashboard(richSections(), maxColumns = 4)
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val savedScale = scale.reader
        scale.reader = { 0f }
        RuntimeEnvironment.setQualifiers("w1280dp-h720dp-mdpi")
        try {
            lateinit var reflowBmp: Bitmap
            lateinit var rebuildBmp: Bitmap

            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, 1280, 720, dock = "auto")
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.openMoreInfo("light.lounge")
                settleDock(owner, 1280, 720)
                val sheetBefore = requireNotNull(owner.openSheet)

                owner.sidebar.toggle()
                settleDock(owner, 1280, 720)
                assertSame("dock reflow with dialog open must reuse SectionsViewLayout", frameBefore, all(owner).filterIsInstance<SectionsViewLayout>().single())
                assertSame("open MoreInfoSheet must stay alive across dock reflow", sheetBefore, owner.openSheet)
                reflowBmp = renderBitmap(owner)
            }

            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, 1280, 720, dock = "auto")
                owner.openMoreInfo("light.lounge")
                settleDock(owner, 1280, 720)

                owner.sidebar.toggle()
                layout(owner, 1280, 720)
                ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
                layout(owner, 1280, 720)
                owner.rebuildForColumns(0)
                settleDock(owner, 1280, 720)
                rebuildBmp = renderBitmap(owner)
            }

            try {
                assertBitmapsIdentical("dock reflow with MoreInfo dialog open", rebuildBmp, reflowBmp)
            } finally {
                reflowBmp.recycle()
                rebuildBmp.recycle()
            }
        } finally {
            scale.reader = savedScale
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun windowSizeChangeWithPinnedCardAndButtonsRowFallsBackToFreshBuild() {
        try {
            // 1. Pinned tile with % lengths (left: 25%, width: 50%) through 1280x800 -> 800x1280 window change.
            val pinnedTile = tile("light.lounge", 12).put(
                "card_mod",
                JSONObject().put("style", "ha-card { position: fixed; bottom: 24px; left: 25%; width: 50%; }"),
            )
            val pinnedDash = sectionsDashboard(
                JSONArray()
                    .put(section("Main", pinnedTile, tile("light.kitchen", 12)))
                    .put(section("Second", tile("sensor.temp", 12)))
                    .put(section("Third", tile("switch.fan", 12))),
                maxColumns = 4,
            )
            RuntimeEnvironment.setQualifiers("w1280dp-h800dp-mdpi")
            lateinit var resizedBmp: Bitmap
            lateinit var freshBmp: Bitmap
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), pinnedDash, 1280, 800, hideSidebar = true)
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                settleWindowResize(ctrl.get(), owner, "w800dp-h1280dp-mdpi", 800, 1280)
                val frameAfter = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("window size change must fall back to full rebuild", frameBefore, frameAfter)
                resizedBmp = renderBitmap(owner)
            }
            RuntimeEnvironment.setQualifiers("w800dp-h1280dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val fresh = buildDockedOwner(ctrl.get(), pinnedDash, 800, 1280, hideSidebar = true)
                freshBmp = renderBitmap(fresh)
            }
            try {
                assertBitmapsIdentical("pinned % tile after window resize 1280x800->800x1280", freshBmp, resizedBmp)
            } finally {
                resizedBmp.recycle()
                freshBmp.recycle()
            }

            // 2. Entities card with buttons chip row across phoneSized change (400x900 -> 900x900).
            val buttonsCard = JSONObject()
                .put("type", "entities")
                .put("title", "Quick")
                .put(
                    "entities",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "buttons")
                            .put("entities", JSONArray().put("light.lounge").put("light.kitchen").put("switch.fan")),
                    ),
                )
            val buttonsDash = sectionsDashboard(
                JSONArray().put(section("Chips", buttonsCard)).put(section("Other", tile("sensor.temp", 12))),
                maxColumns = 3,
            )
            RuntimeEnvironment.setQualifiers("w400dp-h900dp-mdpi")
            lateinit var chipResizedBmp: Bitmap
            lateinit var chipFreshBmp: Bitmap
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), buttonsDash, 400, 900, hideSidebar = true)
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()
                settleWindowResize(ctrl.get(), owner, "w900dp-h900dp-mdpi", 900, 900)
                val frameAfter = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("window resize across phoneSized must fall back to full rebuild", frameBefore, frameAfter)
                chipResizedBmp = renderBitmap(owner)
            }
            RuntimeEnvironment.setQualifiers("w900dp-h900dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val fresh = buildDockedOwner(ctrl.get(), buttonsDash, 900, 900, hideSidebar = true)
                chipFreshBmp = renderBitmap(fresh)
            }
            try {
                assertBitmapsIdentical("buttons chip row after window resize 400x900->900x900", chipFreshBmp, chipResizedBmp)
            } finally {
                chipResizedBmp.recycle()
                chipFreshBmp.recycle()
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun hiddenWideSectionRevealedAfterWideningFallsBackSoCardGetsFullSpan() {
        val st = store().apply {
            putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Ceiling Fan")))
        }
        val stateCond = JSONArray().put(
            JSONObject().put("condition", "state").put("entity", "switch.fan").put("state", "on"),
        )
        val dash = sectionsDashboard(
            JSONArray()
                .put(section("WideHidden", tile("light.lounge", 18), columnSpan = 2, visibility = stateCond))
                .put(section("Visible", tile("light.kitchen", 12))),
            maxColumns = 3,
        )
        RuntimeEnvironment.setQualifiers("w872dp-h700dp-mdpi")
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), dash, 872, 700, dock = "docked", st = st)
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()

                // Collapse dock (872 - 256 = 616 dp -> 872 - 56 = 816 dp; 1 col -> 2 cols) while WideHidden is hidden.
                owner.sidebar.toggle()
                settleDock(owner, 872, 700)
                val frameAfter = all(owner).filterIsInstance<SectionsViewLayout>().single()

                // Reveal WideHidden: its card must have full 18-column span, not 12 clamped from the 1-col build.
                st.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Ceiling Fan")))
                ShadowLooper.idleMainLooper()
                layout(owner, 872, 700)
                val wideSection = (frameAfter.content as HaGridLayout).getChildAt(0) as HaGridLayout
                assertEquals(View.VISIBLE, wideSection.visibility)
                assertEquals(24, wideSection.columns)
                val card = all(wideSection).filterIsInstance<TileCardView>().single()
                val lp = card.layoutParams as HaGridLayout.LayoutParams
                assertEquals("revealed wide section card must span 18 tracks, not old 1-col clamp", 18, lp.span)
                assertNotSame("hidden column_span:2 section changing clamped span must fall back to full rebuild", frameBefore, frameAfter)
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    fun fallsBackOnViewColumnsTabbedSidebarMultiColSpanAndSlicedBuild() {
        try {
            // 1. view_columns: stable 3 -> 2 (dock toggle at 1280 dp) reflows in place; crossing 2 -> 1 (dock toggle at 872 dp) falls back.
            val vcCond = JSONArray().put(JSONObject().put("condition", "view_columns").put("min", 2))
            val vcDash = sectionsDashboard(
                JSONArray()
                    .put(section("Always", tile("light.lounge", 12)))
                    .put(section("DesktopOnly", tile("light.kitchen", 12), visibility = vcCond))
                    .put(section("Third", tile("sensor.temp", 12))),
                maxColumns = 4,
            )
            RuntimeEnvironment.setQualifiers("w1280dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), vcDash, 1280, 700, dock = "auto")
                val f3 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.sidebar.toggle()
                settleDock(owner, 1280, 700)
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("stable view_columns (3->2) must reflow in place", f3, f2)
                assertEquals(View.VISIBLE, (f2.content as HaGridLayout).getChildAt(1).visibility)
            }
            RuntimeEnvironment.setQualifiers("w872dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), vcDash, 872, 700, dock = "auto")
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertEquals(View.VISIBLE, (f2.content as HaGridLayout).getChildAt(1).visibility)
                owner.sidebar.toggle()
                settleDock(owner, 872, 700)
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
            RuntimeEnvironment.setQualifiers("w872dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), tabbedDash, 872, 700, dock = "auto")
                val fWide = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.sidebar.toggle()
                settleDock(owner, 872, 700)
                val fNarrow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("tabbed sidebar entering 1 col must fall back to rebuild", fWide, fNarrow)
                assertTrue(fNarrow.tabsUsed())
            }

            // 3. Multi-column section (column_span: 2): 3 -> 2 keeps span=2 (in-place); 2 -> 1 clamps 2 -> 1 (fallback).
            val spanDash = sectionsDashboard(
                JSONArray()
                    .put(section("Wide", tile("light.lounge", 18), columnSpan = 2))
                    .put(section("Single", tile("light.kitchen", 12))),
                maxColumns = 4,
            )
            RuntimeEnvironment.setQualifiers("w1280dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), spanDash, 1280, 700, dock = "auto")
                val f3 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.sidebar.toggle()
                settleDock(owner, 1280, 700)
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("column_span:2 across 3->2 keeps span=2 and reflows in place", f3, f2)
            }
            RuntimeEnvironment.setQualifiers("w872dp-h700dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), spanDash, 872, 700, dock = "auto")
                val f2 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.sidebar.toggle()
                settleDock(owner, 872, 700)
                val f1 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("column_span:2 clamping 2->1 must fall back to full rebuild", f2, f1)
            }

            // 4. In-progress SlicedBuild for this view falls back to rebuildForColumns instead of reflowing placeholders.
            val manySections = JSONArray()
            for (i in 0 until 24) {
                manySections.put(section("Sec $i", tile("light.lounge", 6), tile("light.kitchen", 6), tile("switch.fan", 12)))
            }
            val slicedDash = sectionsDashboard(manySections, maxColumns = 4)
            RuntimeEnvironment.setQualifiers("w1280dp-h400dp-mdpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val st = store()
                val owner = VitroView(ctrl.get(), st, 0xFF111111.toInt()).apply {
                    darkMode = true
                    sidebar.panels = { sidebarPanels }
                    var clock = 0L
                    scheduler.sliceSections = true
                    scheduler.sliceClock = { clock += 5; clock }
                    scheduler.postSlice = { _, _ -> {} } // hold SlicedBuild open so scheduler.building != null
                    useTestSession(
                        testSession(
                            store = st,
                            haUser = { JSONObject("""{"id":"sam","name":"Sam","is_admin":true}""") },
                            pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") },
                            subscribeWs = { msg, cb, _ ->
                                if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                                val stop: () -> Unit = {}
                                stop
                            },
                        ),
                    )
                    applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":false}"""))
                }
                ctrl.get().setContentView(owner, ViewGroup.LayoutParams(1280, 400))
                layout(owner, 1280, 400)
                owner.setDashboard(LovelaceParser.parseDashboard(slicedDash), null)
                layout(owner, 1280, 400)
                assertEquals("SlicedBuild must be active for view 0", 0, owner.scheduler.building?.index)
                val frameBefore = all(owner).filterIsInstance<SectionsViewLayout>().single()

                owner.sidebar.toggle()
                settleDock(owner, 1280, 400)
                val frameAfter = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertNotSame("dock toggle during active SlicedBuild must fall back to rebuild", frameBefore, frameAfter)
                assertEquals(3, frameAfter.columnCount)
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun detachedTreeResetsAskedHiddenCachedViewAndBackToBackDockTogglesSettleCleanly() {
        val view0 = JSONObject()
            .put("title", "Home")
            .put("type", "sections")
            .put("max_columns", 4)
            .put("sections", richSections())
        val view1 = JSONObject()
            .put("title", "Other")
            .put("type", "sections")
            .put("max_columns", 4)
            .put("sections", JSONArray().put(section("Second", tile("light.lounge", 12))))
        val twoViewDash = JSONObject().put("views", JSONArray().put(view0).put(view1))
        RuntimeEnvironment.setQualifiers("w1280dp-h800dp-mdpi")
        try {
            // 1. Hidden cached view 0 resized via dock toggle while viewing view 1 settles to 2 cols on return.
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), twoViewDash, 1280, 800, dock = "auto")
                assertEquals(3, all(owner).filterIsInstance<SectionsViewLayout>().single().columnCount)

                owner.renderView(1, forceRebuild = false)
                settleDock(owner, 1280, 800)
                // Expand dock while view 0 is cached & hidden.
                owner.sidebar.toggle()
                settleDock(owner, 1280, 800)

                // Return to view 0: must match 2-column layout at expanded dock.
                owner.renderView(0, forceRebuild = false)
                settleDock(owner, 1280, 800)
                val visibleFrames = all(owner).filterIsInstance<SectionsViewLayout>().filter { it.isShown }.toList()
                assertEquals(1, visibleFrames.size)
                assertEquals("cached view 0 returning after dock change must have 2 columns", 2, visibleFrames.single().columnCount)
            }

            // 2. Detaching before the posted reflow runs resets `asked`, so re-attaching still reacts to dock changes.
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), sectionsDashboard(richSections(), maxColumns = 4), 1280, 800, dock = "docked")
                val frame = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertEquals(2, frame.columnCount)

                // Collapse dock (inset flips 256->56 immediately) -> posts reflow -> detach BEFORE looper drains so !isAttachedToWindow resets `asked`.
                owner.sidebar.toggle()
                layout(owner, 1280, 800)
                val parent = owner.parent as ViewGroup
                parent.removeView(owner)
                ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)

                // Re-attach: `asked` must have been reset so the view now reflows to 3 columns.
                parent.addView(owner, ViewGroup.LayoutParams(1280, 800))
                settleDock(owner, 1280, 800)
                val frameNow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("re-attached tree should still reflow in place", frame, frameNow)
                assertEquals("re-attached tree must not be stuck with asked=true", 3, frameNow.columnCount)
            }

            // 3. Back-to-back dock toggles (toggle -> immediate toggle -> toggle) settle cleanly with 0 pixel diffs.
            val singleDash = sectionsDashboard(richSections(), maxColumns = 4)
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildDockedOwner(ctrl.get(), singleDash, 1280, 800, dock = "auto")
                val frame0 = all(owner).filterIsInstance<SectionsViewLayout>().single()
                owner.sidebar.toggle()
                layout(owner, 1280, 800)
                owner.sidebar.toggle()
                layout(owner, 1280, 800)
                owner.sidebar.toggle()
                settleDock(owner, 1280, 800)

                val frameNow = all(owner).filterIsInstance<SectionsViewLayout>().single()
                assertSame("back-to-back dock toggles must reuse SectionsViewLayout", frame0, frameNow)
                assertEquals(2, frameNow.columnCount)
                val actualBmp = renderBitmap(owner)
                lateinit var expectedBmp: Bitmap
                Robolectric.buildActivity(Activity::class.java).setup().use { freshCtrl ->
                    val fresh = buildDockedOwner(freshCtrl.get(), singleDash, 1280, 800, dock = "docked")
                    expectedBmp = renderBitmap(fresh)
                }
                try {
                    assertBitmapsIdentical("back-to-back dock toggles", expectedBmp, actualBmp)
                } finally {
                    actualBmp.recycle()
                    expectedBmp.recycle()
                }
            }
        } finally {
            RuntimeEnvironment.setQualifiers("w1600dp-h900dp-mdpi")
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
