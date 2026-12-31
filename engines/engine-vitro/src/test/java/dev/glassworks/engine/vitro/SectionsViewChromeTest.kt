/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.SidebarColumn
import dev.glassworks.engine.vitro.ui.SidebarTabsView
import dev.glassworks.engine.vitro.ui.ViewHeaderLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * HA's sections view around its sections (`hui-sections-view.ts`), as HA's Home dashboard uses it: the sidebar
 * (`hui-view-sidebar.ts`) in a column of its own after the sections, or under them with a single column; the header
 * (`hui-view-header.ts`) with its card and the badges, by its layout; and `view_columns` conditions, which read the
 * view's column count. At 1440 px: the wrapper is padded 32 px a side (1376 px inside), and four 320 px columns fit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-land-mdpi")
class SectionsViewChromeTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val templates = CopyOnWriteArrayList<String>()

    private fun tile(entity: String) = JSONObject().put("type", "tile").put("entity", entity)
    private fun heading(text: String) = JSONObject().put("type", "heading").put("heading", text)
    private fun cards(vararg c: JSONObject) = JSONArray().also { a -> c.forEach(a::put) }
    private fun section(vararg c: JSONObject, span: Int? = null) =
        JSONObject().put("type", "grid").put("cards", cards(*c)).apply { span?.let { put("column_span", it) } }
    private fun viewColumns(min: Int? = null, max: Int? = null) = JSONArray().put(
        JSONObject().put("condition", "view_columns").apply { min?.let { put("min", it) }; max?.let { put("max", it) } },
    )

    private fun render(view: JSONObject, w: Int = 1440, h: Int = 720, setup: (VitroView) -> Unit = {}): VitroView {
        for (n in listOf("a", "b", "c")) store.putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to n.uppercase())))
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            fetchHistory = { _, _, done -> done(emptyMap()) },
            haUser = { JSONObject().put("id", "u1").put("name", "Wall Panel").put("is_admin", false) },
            subscribeTemplate = { t, _ -> templates += t; {} },
        )
        setup(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view.put("type", "sections")))), null)
        activity.setContentView(vv)
        draw(vv, w, h)
        return vv
    }

    private fun draw(v: View, w: Int, h: Int) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified T : View> VitroView.find(): T = all(this).filterIsInstance<T>().first()
    private fun VitroView.grid(): HaGridLayout = all(this).filterIsInstance<HaGridLayout>().first()
    private fun near(expected: Int, actual: Int, what: String) = assertTrue("$what: $actual, not $expected", abs(expected - actual) <= 1)

    @Test @Config(qualifiers = "w1215dp-h900dp-land-213dpi")
    fun theToolbarAndBothSectionsGapsKeepTheirPixelsAtFourThirds() {
        fun wide(id: String) = tile(id).put("grid_options", JSONObject().put("columns", "full"))
        val view = JSONObject().put("sections", cards(section(wide("light.a"), wide("light.b"))))
        val vv = render(view, w = 1620, h = 1200) { it.hideHeader = false }
        val tiles = all(vv).filterIsInstance<TileCardView>()
        val first = GeckoSnap.topIn(tiles.first(), vv)
        val second = GeckoSnap.topIn(tiles.last(), vv)
        // 56 CSS px for the toolbar, 24 above the section (80 -> 107), then 56 + 8 = 64 to the second card (144 -> 192):
        // rounding the 56 px card to 75 and the 8 px gap to 11 separately put the second card at 193 (#4767).
        assertEquals(107, first)
        assertEquals(192, second)
    }

    // #2566: the exposed dashboard behind dialog-code-text, without opening the dialog.
    private fun checkFrontDoor(width: Int, height: Int, columns: Int, left: Int) {
        checkFrontDoor(width, height, columns, left, dark = true, edge = left)
        checkFrontDoor(width, height, columns, left, dark = false, edge = left + 1)
    }

    private fun checkFrontDoor(width: Int, height: Int, columns: Int, left: Int, dark: Boolean, edge: Int) {
        val theme = ThemeCatalog.ThemeDefinition(mapOf(
            "ha-view-sections-column-min-width" to "150px",
            "ha-view-sections-column-max-width" to "150px",
            "ha-view-sections-column-gap" to "24px",
        ), hasLight = true, hasDark = true)
        store.putLocal(EntityState("lock.front_door", "locked", mapOf("friendly_name" to "Front Door")))
        val doorConfig = tile("lock.front_door").put("grid_options", JSONObject().put("columns", "full"))
            .put("features", cards(JSONObject().put("type", "lock-commands")))
        val view = JSONObject().put("max_columns", 6).put("theme", "Grid")
            .put("sections", cards(section(doorConfig, span = 4), section(tile("light.a"), span = 2)))
        val vv = render(view, w = width, h = height) {
            it.applyKiosk(JSONObject("""{"hideHeader":true,"hideSidebar":true}"""))
            it.setThemes(ThemeCatalog(themes = mapOf("Grid" to theme)))
            it.setUserTheme("Grid", dark)
        }
        assertEquals(dark, vv.darkMode)
        val door = vv.find<TileCardView>()
        val xy = IntArray(2)
        door.getLocationInWindow(xy)
        // The dashboard toolbar is outside the sections wrapper.
        val sections = vv.find<SectionsViewLayout>()
        val y = GeckoSnap.topIn(door, sections)
        assertEquals(listOf(columns, left, 36, 1008), listOf(vv.grid().columns, xy[0], y, door.width))
        // First pixel brighter than the dashboard at y60. The light border is darker than the page.
        val strip = Bitmap.createBitmap(left + 4, 61, Bitmap.Config.ARGB_8888)
        vv.draw(Canvas(strip).apply { translate(0f, -GeckoSnap.topIn(sections, vv).toFloat()) })
        fun red(x: Int) = Color.red(strip.getPixel(x, 60))
        assertEquals(edge, (left - 2 until strip.width).first { red(it) > red(left - 3) })
        strip.recycle()
        val texts = all(door).filterIsInstance<android.widget.TextView>()
        fun baseline(word: String): Int {
            val line = texts.first { it.text.toString() == word }
            return GeckoSnap.topIn(line, door) + line.baseline + line.translationY.toInt()
        }
        // At y=36 GeckoView paints Front Door at baseline 82 and Locked at 108.
        val locked = texts.first { it.text.toString() == "Locked" } as GeckoCutText
        assertEquals(0, locked.lineBoxShiftPx)
        assertEquals(listOf(46, 72), listOf(baseline("Front Door"), baseline("Locked")))
        assertEquals(108, y + baseline("Locked"))
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theCompactSectionsGridSnapsTheHalfPixelOnTheLeft() {
        // Five 225 px columns and four 36 px gaps leave 171 px.
        checkFrontDoor(1440, 720, columns = 5, left = 86)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLockedLineSharesTheUnroundedCenterOfTheTileInfoRow() {
        checkFrontDoor(1620, 1080, columns = 6, left = 45)
    }

    // ---- The sidebar ----

    @Test fun theSidebarTakesAColumnOfItsOwnAfterTheSections() {
        // HA's Home: max_columns 3, sections spanning 3. Three columns (min(4 that fit, 3 + the sidebar's 1, max 3)):
        // the sections in two, the sidebar in the third. (1376 - 2 * 32) / 3 = 437.3 px a column.
        val vv = render(JSONObject().put("max_columns", 3)
            .put("sections", JSONArray().put(section(tile("light.a"), span = 3)))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b"))))))
        val grid = vv.grid()
        val sidebar = vv.find<SidebarColumn>()
        assertEquals("the sections get all but the sidebar's column", 2, grid.columns)
        assertEquals(View.VISIBLE, sidebar.visibility)
        near(907, grid.width, "two columns and a gap")
        near(437, sidebar.width, "one column")
        assertEquals(sidebar.top, grid.top)
        assertEquals("a column gap apart", grid.right + 32, sidebar.left)
        near(1440 - 32, sidebar.right, "the wrapper's right edge")
    }

    @Test fun theSidebarsColumnCountsTowardTheViewsColumns() {
        // Sections spanning 2 of the 4 columns that fit: HA's `--column-count` is min(4, 2 + the sidebar's 1) = 3, so
        // the wrapper is three columns wide (all of the 1376 px) and the sidebar is one of them, not a share of two.
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"), span = 2)))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b"))))))
        val grid = vv.grid()
        val sidebar = vv.find<SidebarColumn>()
        assertEquals(2, grid.columns)
        near(437, sidebar.width, "a third of the wrapper, less its gaps")
        near(907, grid.width, "two columns and a gap")
        near(1440 - 32, sidebar.right, "the wrapper's right edge")
    }

    @Test fun aSidebarItsConditionsHideGivesItsColumnBack() {
        val vv = render(JSONObject().put("max_columns", 3)
            .put("sections", JSONArray().put(section(tile("light.a"), span = 3)))
            .put("sidebar", JSONObject().put("visibility", viewColumns(min = 5)).put("sections", JSONArray().put(section(tile("light.b"))))))
        assertEquals("four columns fit, not five", View.GONE, vv.find<SidebarColumn>().visibility)
        assertEquals(3, vv.grid().columns)
        near(1376, vv.grid().width, "the whole wrapper")
    }

    @Test fun aSidebarBesideSectionsAllHiddenTakesItsOwnTrack() {
        // Every section hidden (max 1 of the 4 that fit): HA's `--column-count` is min(4, 0 + 1) = 1, and its grid
        // still has the content's track and the sidebar's: the 500 px wrapper split in two, a gap between.
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a")).put("visibility", viewColumns(max = 1))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b"))))))
        val sidebar = vv.find<SidebarColumn>()
        near((500 - 32) / 2, sidebar.width, "half the one column, less the gap")
        assertEquals("the wrapper centered (470 to 970), the sidebar in its second track", 470 + 234 + 32, sidebar.left)
    }

    @Test fun aPinnedTileLikeCardIsAsTallAsTheViewport() {
        // tileCardStyle's `ha-card { height: 100% }` (#1661): pinned with card-mod's `position: fixed`, HA resolves the
        // 100% against the viewport, so a shortcut is as tall as the view; it'd be its own height otherwise.
        val pinned = JSONObject().put("type", "shortcut").put("label", "Kitchen")
            .put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 16px; right: 16px; width: 200px; }"))
        val vv = render(JSONObject().put("sections", JSONArray().put(section(tile("light.a"), pinned))))
        val card = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.ShortcutCardView>().single()
        assertEquals("the viewport's height", vv.height, card.height)
    }

    @Test @Config(qualifiers = "w1200dp-h720dp-land-mdpi")
    fun sectionsUseTheWidthLeftByTheDockAndReflowOnCollapse() {
        val vv = render(JSONObject().put("max_columns", 3)
            .put("sections", JSONArray().put(section(tile("light.a"), span = 3))), w = 1200) {
            it.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        }
        fun columns(): Int {
            draw(vv, 1200, 720)
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            draw(vv, 1200, 720)
            return vv.grid().columns
        }
        // Three 320px columns plus four 32px gaps require 1088px.
        assertEquals("944px after the expanded dock", 2, columns())
        vv.sidebar.toggle()
        assertEquals("1144px beside the rail", 3, columns())
    }

    @Test fun aWidenedSectionsViewTakesHaColumnsSidebarAndViewColumnsAgain() {
        // #1646: HA's `_maxColumns` follows the view's width (a rotation, a split screen, a dock), and its grid, its
        // sidebar's place and its `view_columns` conditions with it. The frames handle those configuration changes
        // themselves (`configChanges` screenSize|smallestScreenSize|screenLayout): Vitro builds the view again when
        // the count at the window's new width differs from the one it was built for.
        org.robolectric.RuntimeEnvironment.setQualifiers("w400dp-h800dp-port-mdpi")
        try {
            val vv = render(JSONObject()
                .put("sections", JSONArray().put(section(
                    tile("light.a").put("visibility", viewColumns(max = 1)),
                    tile("light.b").put("visibility", viewColumns(min = 2)),
                    tile("light.c").put("visibility", JSONArray().put(JSONObject().put("condition", "and").put("conditions", viewColumns(min = 2)))))))
                .put("sidebar", JSONObject().put("sections", JSONArray().put(section(heading("Summaries"))))), w = 400, h = 800)
            fun shown(e: String) = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().single { it.config.entity == e }.isShown
            fun reconfigure(qualifiers: String, w: Int, h: Int) {
                org.robolectric.RuntimeEnvironment.setQualifiers(qualifiers)
                assertEquals("the window's width", w, activity.resources.displayMetrics.widthPixels)
                vv.layoutParams = vv.layoutParams.apply { width = w; height = h } // as Android lays it out in the window's new size
                vv.dispatchConfigurationChanged(activity.resources.configuration)
                draw(vv, w, h)
                ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                draw(vv, w, h)
            }
            assertEquals("one column", 1, vv.grid().columns)
            assertTrue("one column: the sidebar under the sections", vv.find<SidebarColumn>().top >= vv.grid().bottom)
            assertTrue(shown("light.a"))
            assertFalse(shown("light.b"))
            reconfigure("w1440dp-h720dp-land-mdpi", 1440, 720)
            val grid = vv.grid()
            val sidebar = vv.find<SidebarColumn>()
            assertEquals("1440 px: one section's column beside the sidebar's", 1, grid.columns)
            assertEquals("the sidebar beside the sections, at their top", grid.top, sidebar.top)
            assertTrue("the sidebar to the right of the sections: ${sidebar.left} vs ${grid.right}", sidebar.left >= grid.right)
            assertFalse("several columns: max 1 hides", shown("light.a"))
            assertTrue("several columns: min 2 shows", shown("light.b"))
            assertTrue("several columns: and(min 2) shows", shown("light.c"))
            reconfigure("w400dp-h800dp-port-mdpi", 400, 800)
            assertEquals("back to one column", 1, vv.grid().columns)
            assertTrue("back to one column: the sidebar under the sections again", vv.find<SidebarColumn>().top >= vv.grid().bottom)
            assertTrue(shown("light.a"))
            assertFalse(shown("light.b"))
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
        }
    }

    @Test fun aConfigurationChangeAloneKeepsTheColumnsOfThePagesWidth() {
        // The display is another, and the page in it still 400 px wide: Home Assistant's page would keep its column (#4159).
        org.robolectric.RuntimeEnvironment.setQualifiers("w400dp-h800dp-port-mdpi")
        try {
            val vv = render(JSONObject().put("sections", JSONArray().put(section(tile("light.a"))))
                .put("sidebar", JSONObject().put("sections", JSONArray().put(section(heading("Summaries"))))), w = 400, h = 800)
            vv.layoutParams = vv.layoutParams.apply { width = 400; height = 800 }
            assertTrue("one column: stacked", vv.find<SidebarColumn>().top >= vv.grid().bottom)
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
            vv.dispatchConfigurationChanged(activity.resources.configuration)
            draw(vv, 400, 800)
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            draw(vv, 400, 800)
            assertTrue("stacked still", vv.find<SidebarColumn>().top >= vv.grid().bottom)
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
        }
    }

    @Test fun aRebuildForANewColumnCountKeepsTheScrollWhereItWas() {
        // HA re-lays its sections out in place on a resize, so the page stays about where it was; Vitro's rebuild keeps
        // the same share of the scroll range instead of jumping to the top.
        org.robolectric.RuntimeEnvironment.setQualifiers("w400dp-h800dp-port-mdpi")
        try {
            val sections = JSONArray()
            // Long enough to scroll at four columns too.
            for (i in 0 until 30) sections.put(section(tile("light.a"), tile("light.b"), tile("light.c"), tile("light.a")))
            val vv = render(JSONObject().put("sections", sections), w = 400, h = 800)
            fun scroll() = vv.currentScroll()!!
            fun range(s: android.widget.ScrollView) = (s.getChildAt(0).height - s.height).coerceAtLeast(0)
            val before = scroll()
            assertTrue("a long page at one column: ${range(before)}", range(before) > 800)
            before.scrollTo(0, range(before) / 2)
            draw(vv, 400, 800)
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
            vv.dispatchConfigurationChanged(activity.resources.configuration)
            draw(vv, 1440, 720)
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            draw(vv, 1440, 720)
            ShadowLooper.idleMainLooper()
            draw(vv, 1440, 720)
            val after = scroll()
            assertTrue("the view was built again", after !== before)
            val r = range(after)
            assertTrue("still a page to scroll: $r", r > 0)
            val share = after.scrollY.toFloat() / r
            assertTrue("about halfway down still: ${after.scrollY} of $r", share in 0.35f..0.65f)
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
        }
    }

    @Test fun aWidthWithTheSameColumnCountBuildsNothingAgain() {
        // A window resized to another width with the same count (`max_columns: 2` at 1440 and 1000 px) keeps the tree.
        try {
            val vv = render(JSONObject().put("max_columns", 2)
                .put("sections", JSONArray().put(section(tile("light.a"))).put(section(tile("light.b")))))
            val tile = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().first()
            org.robolectric.RuntimeEnvironment.setQualifiers("w1000dp-h720dp-land-mdpi")
            vv.dispatchConfigurationChanged(activity.resources.configuration)
            draw(vv, 1000, 720)
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            draw(vv, 1000, 720)
            assertTrue("the same tree", tile === all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().first())
            assertEquals(2, vv.grid().columns)
        } finally {
            org.robolectric.RuntimeEnvironment.setQualifiers("w1440dp-h720dp-land-mdpi")
        }
    }

    @Test fun aPinnedCardOfAHiddenSidebarIsHiddenWithIt() {
        // card-mod's `position: fixed` takes a card to the view's overlay: the sidebar's conditions go with it.
        val pinned = tile("light.c").put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 16px; right: 16px; }"))
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"))))
            .put("sidebar", JSONObject().put("visibility", viewColumns(min = 5)).put("sections", JSONArray().put(section(pinned)))))
        val card = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().single { it.config.entity == "light.c" }
        assertFalse("hidden with the sidebar: not drawn, not tappable", card.isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun withASingleColumnTheSidebarGoesUnderTheSections() {
        // 400 px: one 320 px column fits (the narrow 8 px gap): the sidebar stacks under the sections, as wide.
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b"))))), w = 400, h = 800)
        val grid = vv.grid()
        val sidebar = vv.find<SidebarColumn>()
        assertEquals(1, grid.columns)
        assertEquals(grid.left, sidebar.left)
        assertEquals(grid.width, sidebar.width)
        assertEquals("a row gap under the sections", grid.bottom + 24, sidebar.top)
    }

    // ---- The sidebar's tabs (HA's single-column tab switcher) ----

    private fun tiles(n: Int, entity: String) = JSONObject().put("type", "grid").put("cards", JSONArray().apply { repeat(n) { put(tile(entity)) } })

    private fun labelled(visibility: JSONArray? = null, tiles: Int = 1, sideTiles: Int = 1) = JSONObject()
        .put("sections", JSONArray().put(tiles(tiles, "light.a")))
        .put("sidebar", JSONObject().put("sections", JSONArray().put(tiles(sideTiles, "light.b")))
            .put("content_label", "Devices").put("sidebar_label", "Activity").apply { visibility?.let { put("visibility", it) } })

    /** The view on screen's sections grid and sidebar (a cached view's are in the tree too). */
    private fun VitroView.shownGrid(): HaGridLayout = all(currentScroll()!!).filterIsInstance<HaGridLayout>().first()
    private fun VitroView.shownSidebar(): SidebarColumn = all(currentScroll()!!).filterIsInstance<SidebarColumn>().first()

    private fun VitroView.tabs(): SidebarTabsView? = all(this).filterIsInstance<SidebarTabsView>().firstOrNull()

    private fun SidebarTabsView.option(label: String): View =
        all(this).first { it.isClickable && it.contentDescription == label }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun withASingleColumnALabelledSidebarIsATabOfItsOwn() {
        // `useSidebarTabs`: a single column, a sidebar shown, both tabs labelled. The pill floats 12 px over the
        // bottom (`position: fixed`), centered, 56 px tall and at least 280 px wide, and the content shows alone.
        // Forty tiles, two to a row: taller than the screen, so the page's height is its content's (a short page fills
        // the screen).
        val vv = render(labelled(tiles = 40), w = 400, h = 800)
        val tabs = vv.tabs()
        assertTrue("the tab switcher", tabs != null && tabs.isShown)
        tabs!!
        assertEquals(56, tabs.height)
        assertTrue("at least 280 px: ${tabs.width}", tabs.width >= 280)
        near(800 - 12, tabs.bottom, "12 px over the viewport's bottom")
        near(200, (tabs.left + tabs.right) / 2, "centered")
        val grid = vv.grid()
        val sidebar = vv.find<SidebarColumn>()
        assertTrue("the content tab", grid.isShown)
        assertFalse("the sidebar waits for its tab", sidebar.isShown)
        // `.wrapper.has-sidebar-tabs .content { padding-bottom: 56 + 12 px }`: the page scrolls the last card above the pill.
        val frame = vv.find<SectionsViewLayout>()
        assertEquals("the row gap, the content, the pill's room and the row gap", 24 + grid.height + 68 + 24, frame.height)
    }

    /** `ha-control-select` is a flex row: a right-to-left page has the content's tab at the right (#1893). */
    @Test fun theTabsRunFromThePagesOwnSide() {
        val before = dev.glassworks.engine.vitro.data.HaLocale.current
        try {
            for (dpi in listOf(160, 213, 240, 320, 420)) for (language in listOf("en", "he")) {
                org.robolectric.RuntimeEnvironment.setQualifiers("w480dp-h480dp-port-${dpi}dpi")
                dev.glassworks.engine.vitro.data.HaLocale.set(before.copy(language = language))
                val side = 480 * dpi / 160
                val vv = render(labelled(), w = side, h = side)
                val tabs = vv.tabs()!!
                val (devices, activity) = tabs.option("Devices") to tabs.option("Activity")
                val (first, last) = if (language == "he") activity to devices else devices to activity
                assertTrue("$language at $dpi dpi", first.right < last.left)
                assertTrue("$language at $dpi dpi: the same room at both ends", kotlin.math.abs(first.left - (tabs.width - last.right)) <= 1)
                activity.performClick()
                assertTrue("$language at $dpi dpi: the tapped tab is chosen", tabs.sidebarChosen && activity.background != null)
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(before)
        }
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun theSidebarTabShowsTheSidebarWhereTheContentWas() {
        val vv = render(labelled(), w = 400, h = 800)
        fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
        val contentTop = top(vv.grid())
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        val sidebar = vv.find<SidebarColumn>()
        assertFalse("the content waits for its tab", vv.grid().isShown)
        assertTrue(sidebar.isShown)
        assertTrue("the content was under the row gap: $contentTop", contentTop > 0)
        assertEquals("in the content's place", contentTop, top(sidebar))
        // Back to the content.
        vv.tabs()!!.option("Devices").performClick()
        draw(vv, 400, 800)
        assertTrue(vv.grid().isShown)
        assertFalse(vv.find<SidebarColumn>().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun onlyTheShownTabsSectionsAreInTheDocument() {
        // The other tab is `display: none`: its cards have no slot on the page.
        val vv = render(labelled(), w = 400, h = 800)
        val frame = vv.find<SectionsViewLayout>()
        val side = vv.find<SidebarColumn>().let { c -> (0 until c.childCount).map(c::getChildAt) }
        val own = frame.sectionsInDocumentOrder()
        assertTrue("the content's sections", own.isNotEmpty() && own.none { it in side })
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        assertEquals("the sidebar's alone", side, frame.sectionsInDocumentOrder())
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aPinnedCardGoesWithItsTab() {
        // A card-mod `position: fixed` card sits in the view's overlay, but in HA it's inside its tab: the other tab
        // is `display: none`, and a fixed box inside one isn't drawn. Each tab's pinned card shows only with its tab.
        fun pinned(entity: String) = tile(entity).put("card_mod", JSONObject().put("style", "ha-card { position: fixed; right: 24px; bottom: 96px; width: 160px; }"))
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"), pinned("light.c"))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b"), pinned("light.b"))))
                .put("content_label", "Devices").put("sidebar_label", "Activity")), w = 400, h = 800)
        fun shownPinned() = all(vv.overlayLayer).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>()
            .filter { it.isShown }.map { it.config.raw.optString("entity") }
        assertEquals("the content's", listOf("light.c"), shownPinned())
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        assertEquals("the sidebar's", listOf("light.b"), shownPinned())
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun theTabChosenStaysWhenTheViewIsBuiltAgain() {
        // HA keeps the tab in the page's history state: the view drawn again (a theme, a config) shows the same tab.
        val vv = render(labelled(), w = 400, h = 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        vv.setUserTheme(null, true)
        draw(vv, 400, 800)
        assertTrue("the sidebar's tab still", vv.find<SidebarColumn>().isShown)
        assertFalse(vv.grid().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aLongTabComesBackWhereItWasLeft() {
        // HA's `_toggleView` keeps each tab's `scrollY` and goes back to it once the tab is drawn. A short sidebar's
        // tab is laid out last: a scroll made before the content is laid out again would be clamped to the sidebar's
        // height, and the content would come back at its top.
        val vv = render(labelled(tiles = 40, sideTiles = 1), w = 400, h = 800)
        vv.currentScroll()!!.scrollTo(0, 500)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        assertEquals("the short sidebar at its top", 0, vv.currentScroll()!!.scrollY)
        vv.tabs()!!.option("Devices").performClick()
        draw(vv, 400, 800)
        assertEquals("the content where it was left", 500, vv.currentScroll()!!.scrollY)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun bothTabsScrollsStayWhenTheViewIsBuiltAgain() {
        val vv = render(labelled(tiles = 40, sideTiles = 40), w = 400, h = 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        vv.currentScroll()!!.scrollTo(0, 300)
        vv.tabs()!!.option("Devices").performClick()
        draw(vv, 400, 800)
        vv.setUserTheme(null, true)
        draw(vv, 400, 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        assertEquals("the sidebar's, kept through the view built again", 300, vv.currentScroll()!!.scrollY)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aSidebarHiddenAfterTheBuildTakesItsTabWithIt() {
        // `_handleSidebarVisibilityChanged`: the sidebar hidden resets the tab to the content's, so it shows again on
        // the content's tab.
        store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        val gate = JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.gate").put("state", "on"))
        val vv = render(labelled(gate), w = 400, h = 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        store.putLocal(EntityState("input_boolean.gate", "off", emptyMap()))
        draw(vv, 400, 800)
        assertFalse("no tabs while the sidebar is hidden", vv.tabs()!!.isShown)
        assertTrue(vv.grid().isShown)
        store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        draw(vv, 400, 800)
        assertTrue(vv.tabs()!!.isShown)
        assertTrue("back on the content's tab", vv.grid().isShown)
        assertFalse(vv.find<SidebarColumn>().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun theTabStaysThroughAnotherViewAndBackButNotAnotherDashboard() {
        val vv = render(labelled().put("path", "home"), w = 400, h = 800)
        val other = JSONObject().put("path", "other").put("type", "sections").put("sections", JSONArray().put(section(tile("light.c"))))
        val two = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(labelled().put("path", "home").put("type", "sections")).put(other)))
        vv.setDashboard(two, "home")
        draw(vv, 400, 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        vv.navigateToView("other")
        draw(vv, 400, 800)
        vv.navigateToView("home")
        draw(vv, 400, 800)
        assertTrue("the sidebar's tab, as it was left", vv.find<SidebarColumn>().isShown)
        // Another server (or dashboard): its views start on the content's tab, whatever this one's were.
        vv.resetForServer()
        vv.setDashboard(two, "home")
        draw(vv, 400, 800)
        assertTrue(vv.grid().isShown)
        assertFalse(vv.find<SidebarColumn>().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aThemeChangeKeepsTheShownTabsScroll() {
        // CodeRabbit on #1957: HA re-renders in place, so a theme change leaves the page where it was scrolled.
        val vv = render(labelled(tiles = 40), w = 400, h = 800)
        vv.currentScroll()!!.scrollTo(0, 500)
        vv.setUserTheme(null, true)
        draw(vv, 400, 800)
        assertEquals(500, vv.currentScroll()!!.scrollY)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aSidebarThatStartsHiddenForgetsItsTab() {
        // CodeRabbit on #1957: the sidebar's tab chosen, then the dashboard updated so the sidebar starts hidden: HA's
        // `_sidebarTabActive` is false then, so the content's tab is the one shown when the sidebar shows again.
        store.putLocal(EntityState("input_boolean.gate", "off", emptyMap()))
        val vv = render(labelled().put("path", "home"), w = 400, h = 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        val gate = JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.gate").put("state", "on"))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(labelled(gate).put("path", "home").put("type", "sections")))), "home")
        draw(vv, 400, 800)
        store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        draw(vv, 400, 800)
        assertTrue("the content's tab", vv.shownGrid().isShown)
        assertFalse(vv.shownSidebar().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aCachedViewsSidebarHidingLeavesTheShownViewsScrollAlone() {
        // CodeRabbit on #1957: A's sidebar's tab chosen and scrolled, then B shown. A's sidebar hiding meanwhile sends A
        // back to its content's tab, on A's own scroll, never the one on screen.
        store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        val gate = JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.gate").put("state", "on"))
        val vv = render(labelled(gate, tiles = 40, sideTiles = 40).put("path", "a"), w = 400, h = 800)
        val b = JSONObject().put("path", "b").put("type", "sections").put("sections", JSONArray().put(tiles(40, "light.c")))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray()
            .put(labelled(gate, tiles = 40, sideTiles = 40).put("path", "a").put("type", "sections")).put(b))), "a")
        draw(vv, 400, 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        vv.currentScroll()!!.scrollTo(0, 300)
        vv.navigateToView("b")
        draw(vv, 400, 800)
        vv.currentScroll()!!.scrollTo(0, 200)
        store.putLocal(EntityState("input_boolean.gate", "off", emptyMap()))
        draw(vv, 400, 800)
        // B laid out again (its content, a rotation): nothing of A's waits to scroll it.
        vv.currentScroll()!!.requestLayout()
        draw(vv, 400, 800)
        assertEquals("B's scroll, untouched", 200, vv.currentScroll()!!.scrollY)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aViewsTabFollowsItWhenTheViewsAreReordered() {
        // CodeRabbit on #1957: the tab chosen is the view's (its `path`), not its place: views reordered by a refresh of
        // the same dashboard don't hand one view's tab to another.
        fun dash(vararg paths: String) = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().apply {
            paths.forEach { put(labelled().put("path", it).put("type", "sections")) }
        }))
        val vv = render(labelled().put("path", "a"), w = 400, h = 800)
        vv.setDashboard(dash("a", "b"), "a")
        draw(vv, 400, 800)
        vv.tabs()!!.option("Activity").performClick()
        draw(vv, 400, 800)
        vv.setDashboard(dash("b", "a"), "b")
        draw(vv, 400, 800)
        assertTrue("b, now first: its content's tab", vv.shownGrid().isShown)
        vv.navigateToView("a")
        draw(vv, 400, 800)
        assertTrue("a: its sidebar's tab still", vv.shownSidebar().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun anUnlabelledSidebarStillStacksWithNoTabs() {
        val vv = render(JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.b")))).put("content_label", "Devices")), w = 400, h = 800)
        assertNull("one label isn't both", vv.tabs()?.takeIf { it.isShown })
        assertTrue(vv.find<SidebarColumn>().isShown)
        assertTrue(vv.grid().isShown)
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun aSidebarItsConditionsHideTakesItsTabWithIt() {
        // `hasSidebar` is false while the sidebar is hidden: no tabs, the content shows (and the tab resets to it).
        val vv = render(labelled(viewColumns(min = 2)), w = 400, h = 800)
        assertNull(vv.tabs()?.takeIf { it.isShown })
        assertTrue(vv.grid().isShown)
    }

    @Test fun withMoreColumnsTheSidebarIsBesideTheSectionsWithNoTabs() {
        val vv = render(labelled())
        assertNull(vv.tabs()?.takeIf { it.isShown })
        assertTrue(vv.grid().isShown)
        assertTrue(vv.find<SidebarColumn>().isShown)
        assertEquals(vv.grid().top, vv.find<SidebarColumn>().top)
    }

    /** A card whose content runs 200 px past its slot, as layout-card's tracks run past a 150 px section. */
    private class Spill(context: android.content.Context) : android.widget.FrameLayout(context) {
        val wide = View(context)
        init {
            clipChildren = false
            addView(wide)
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 56)
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = wide.layout(0, 0, width + 200, height)
    }

    @Test fun aCardSpillingPastItsSectionDrawsOverTheViewsPaddingAsInHa() {
        // One one-column section: the wrapper is 500 px, centered (470 to 970). HA's boxes are `overflow: visible`, so
        // the card's 200 px past its section show over the view's padding: only the window cuts what it draws.
        var spill: Spill? = null
        render(JSONObject().put("sections", JSONArray().put(section(JSONObject().put("type", "markdown").put("content", "x")))), setup = { vv ->
            vv.testCards = { c, _ -> if (c.type == "markdown") Spill(activity).also { spill = it } else null }
        })
        val shown = android.graphics.Rect()
        assertTrue(spill!!.wide.getGlobalVisibleRect(shown))
        assertEquals("drawn to its own end, not cut at the sections' edge (970)", 470 + 500 + 200, shown.right)
    }

    @Test fun aViewsSectionsInHaDocumentOrderEndWithTheSidebarsWhileItShows() {
        // The order the parity dumps (host and device) take card slots in: `hui-view-sidebar` after the sections.
        fun view(sidebarVisibility: JSONArray?) = JSONObject()
            .put("sections", JSONArray().put(section(tile("light.a"))).put(section(tile("light.b"))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(tile("light.c")))).apply { sidebarVisibility?.let { put("visibility", it) } })
        val vv = render(view(null))
        val frame = vv.find<SectionsViewLayout>()
        val order = frame.sectionsInDocumentOrder()
        assertEquals(3, order.size)
        assertEquals("the sidebar's section last", vv.find<SidebarColumn>().getChildAt(0), order.last())
        val hidden = render(view(viewColumns(min = 5))).find<SectionsViewLayout>()
        assertEquals("a hidden sidebar has no slots", 2, hidden.sectionsInDocumentOrder().size)
    }

    // ---- view_columns ----

    @Test fun viewColumnsConditionsReadTheViewsColumnCount() {
        // Four columns fit: HA's Home shows its mobile summaries with `max: 1` only on a single column.
        val vv = render(JSONObject()
            .put("sections", JSONArray()
                .put(section(tile("light.a")).put("visibility", viewColumns(max = 1)))
                .put(section(tile("light.b")).put("visibility", viewColumns(min = 2)))
                .put(section(tile("light.c").put("visibility", viewColumns(min = 5)), tile("light.a")))))
        val grid = vv.grid()
        assertEquals("max 1 of 4", View.GONE, grid.getChildAt(0).visibility)
        assertEquals("min 2 of 4", View.VISIBLE, grid.getChildAt(1).visibility)
        val third = grid.getChildAt(2) as HaGridLayout
        assertEquals("a card's own min 5 of 4", View.GONE, third.getChildAt(0).visibility)
    }

    @Test fun aViewColumnsConditionHoldsOutsideASectionsViewAndFailsClosedOnALimitItCantRead() {
        val c = VisibilityCondition.parse(JSONObject().put("condition", "view_columns").put("min", 2))
        assertTrue("no column count: HA's `if (!context.max_columns) return true`", c.evaluate({ null }))
        assertTrue(c.evaluate({ null }, viewColumns = 2))
        assertFalse(c.evaluate({ null }, viewColumns = 1))
        val max = VisibilityCondition.parse(JSONObject().put("condition", "view_columns").put("max", "1"))
        assertTrue("numeric text compares as JavaScript's <= does", max.evaluate({ null }, viewColumns = 1))
        assertFalse(max.evaluate({ null }, viewColumns = 3))
        val bad = VisibilityCondition.parse(JSONObject().put("condition", "view_columns").put("min", "wide"))
        assertFalse("a limit that isn't a number can't be told", bad.evaluate({ null }, viewColumns = 3))
    }

    // ---- The header ----

    // A section four columns wide: the wrapper is too (min(1376, 4 x 500 + 3 x 32)), as the header is. With one
    // column, HA's wrapper, header and all, is that one column's 500 px.
    private fun headerView(layout: String?, badgesTop: Boolean = false) = JSONObject()
        .put("sections", JSONArray().put(section(tile("light.a"), span = 4)))
        .put("badges", JSONArray().put("light.b"))
        .put("header", JSONObject().put("card", JSONObject().put("type", "markdown").put("text_only", true).put("content", "## Hi")).apply {
            layout?.let { put("layout", it) }
            if (badgesTop) put("badges_position", "top")
        })

    private fun VitroView.headingAndBadges(): Pair<View, View> {
        val header = find<ViewHeaderLayout>()
        return header.getChildAt(0) to header.getChildAt(1)
    }

    @Test fun aHeaderCardTakesTheViewsRowsAndASectionCardTheGrids() {
        // #3437 review: a sections grid sets `--row-height`/`--row-gap` from `--ha-section-grid-row-*`
        // (hui-grid-section.ts:227-229), but the view header isn't in a grid section: it inherits the view's own,
        // `--ha-view-sections-row-height` (56 px) and `--ha-view-sections-row-gap` (24 px) (hui-sections-view.ts:548-549).
        // A theme of 64 px grid rows and 12 px gaps: a large Bubble separator (0.8 rows) is 56 * 0.8 + 24 * -0.2 = 40 in
        // the header and 64 * 0.8 + 12 * -0.2 = 48.8 in a section.
        val theme = ThemeCatalog.ThemeDefinition(mapOf("ha-section-grid-row-height" to "64px", "ha-section-grid-row-gap" to "12px"), hasLight = true, hasDark = true)
        val separator = JSONObject().put("type", "custom:bubble-card").put("card_type", "separator").put("name", "Lights")
        val view = JSONObject().put("theme", "Rows").put("header", JSONObject().put("card", separator))
            .put("sections", JSONArray().put(section(JSONObject(separator.toString()))))
        val vv = render(view) {
            it.setThemes(ThemeCatalog(themes = mapOf("Rows" to theme)))
            it.setUserTheme("Rows", false)
        }
        val dp = activity.resources.displayMetrics.density
        val bubbles = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.BubbleCardView>()
        val inHeader = bubbles.single { b -> generateSequence(b.parent) { it.parent }.any { it is ViewHeaderLayout } }
        val inSection = bubbles.single { it !== inHeader }
        assertEquals("the header's, from the view's rows", 40f * dp, inHeader.exactHeightPx, 1e-2f)
        assertEquals("the section's, from the grid's", 48.8f * dp, inSection.exactHeightPx, 1e-2f)
    }

    @Test fun aCenteredHeaderStacksItsCardOverTheBadgesInTheMiddle() {
        val vv = render(headerView(null))
        val (heading, badges) = vv.headingAndBadges()
        assertEquals("at most 700 px", 700, heading.width)
        assertEquals("centered in the 1376 px wrapper", (1376 - 700) / 2, heading.left)
        assertEquals("16 px under the card", heading.bottom + 16, badges.top)
        // The header sits in the wrapper, a row gap down; the sections a row gap under it.
        val header = vv.find<ViewHeaderLayout>()
        assertEquals(32, header.left)
        assertEquals(24, header.top)
        assertEquals(header.bottom + 24, vv.grid().top)
    }

    @Test fun theHeaderIsAsWideAsTheViewsColumns() {
        val vv = render(headerView(null).put("sections", JSONArray().put(section(tile("light.a")))))
        val (heading, _) = vv.headingAndBadges()
        assertEquals("one column: the wrapper is 500 px, and the heading fills it", 500, heading.width)
        assertEquals("the wrapper centered in the window", (1440 - 500) / 2, vv.find<ViewHeaderLayout>().left)
    }

    @Test fun theHeadingIsAtLeastAnXlLineTall() {
        // `.heading { min-height: calc(var(--ha-font-size-xl) * var(--ha-line-height-condensed) + 4px) }`: HA's theme
        // has 20 px and 1.2, so 28 px for a card shorter than that.
        val vv = render(headerView(null), setup = { v ->
            v.testCards = { c, _ -> if (c.type == "markdown") View(activity).apply { minimumHeight = 0 } else null }
        })
        val (heading, _) = vv.headingAndBadges()
        assertEquals(28, heading.height)
    }

    @Test fun aStartHeaderAndBadgesOnTopPutTheBadgesFirstAtTheStart() {
        val vv = render(headerView("start", badgesTop = true))
        val (heading, badges) = vv.headingAndBadges()
        assertEquals(0, heading.left)
        assertEquals("the badges over the card", badges.bottom + 16, heading.top)
    }

    @Test fun fractionalDockUsesTheSamePixelWidthForBuildAndResize() {
        // Build without attaching. A mismatched resize listener would keep posting rebuilds forever.
        val metrics = activity.resources.displayMetrics
        val original = android.util.DisplayMetrics().apply { setTo(metrics) }
        try {
            metrics.widthPixels = 1140
            metrics.density = 1.15f
            val vv = VitroView(activity, store, 0)
            vv.useTestSession()
            vv.applyKiosk(JSONObject().put("hideSidebar", false))
            vv.sidebar.prepare(1140)
            assertEquals(294, vv.sidebar.inset)
            val view = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"sections","max_columns":3,"sections":[{"type":"grid","cards":[]}]}]}""")).views.single()
            val ctx = requireNotNull(vv.cardContext(vv.headerTheme(), 0))
            vv.buildViewTree(view, ctx)
            // The usable 846 px / 1.15 is below the 736 dp needed for two columns.
            assertEquals(1, ctx.scope.viewColumns)
        } finally {
            metrics.setTo(original)
        }
    }

    @Config(qualifiers = "w1000dp-h720dp-land-mdpi")
    @Test fun responsiveHeaderUsesTheViewportWhileColumnsUseTheSpaceBesideTheDock() {
        // hui-view-header.ts uses @media (min-width: 768px) even when a 256px dock leaves 744px.
        val vv = render(headerView("responsive"), w = 1000) {
            it.applyKiosk(JSONObject().put("hideSidebar", false))
            it.sidebar.prepare(1000)
        }
        repeat(2) {
            draw(vv, 1000, 720)
            val (heading, badges) = vv.headingAndBadges()
            assertEquals(2, vv.grid().columns)
            assertEquals(heading.right + 8, badges.left)
            vv.sidebar.toggle()
        }
    }

    @Test fun aResponsiveHeaderPutsTheCardAndTheBadgesSideBySideFrom768Px() {
        val vv = render(headerView("responsive"))
        val (heading, badges) = vv.headingAndBadges()
        assertEquals("half the row each (flex: 1), 8 px between", (1376 - 8) / 2, heading.width)
        assertEquals(heading.right + 8, badges.left)
        assertEquals("aligned at the bottom", heading.bottom, badges.bottom)
    }

    @Config(qualifiers = "w600dp-h800dp-port-mdpi")
    @Test fun aResponsiveHeaderStacksBelow768Px() {
        val vv = render(headerView("responsive"), w = 600, h = 800)
        val (heading, badges) = vv.headingAndBadges()
        assertEquals(0, heading.left)
        assertEquals(heading.bottom + 16, badges.top)
    }

    @Test fun aHeaderWithNothingToShowTakesNoRoom() {
        // No card, and the one badge hidden by its condition: HA's header is `hidden`, no padding above the sections.
        store.putLocal(EntityState("input_boolean.gate", "off", emptyMap()))
        val badge = JSONObject().put("type", "entity").put("entity", "light.b")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.gate").put("state", "on")))
        val vv = render(JSONObject().put("sections", JSONArray().put(section(tile("light.a")))).put("badges", JSONArray().put(badge)))
        assertEquals("only the container's row gap above the sections", 24, vv.grid().top)
    }

    @Test fun theHeaderCardsTemplateGetsHaMarkdownCardVariables() {
        // HA's Home header: "## Welcome {{ user }}", which HA's markdown card renders with `user`, the user's name.
        render(JSONObject().put("sections", JSONArray().put(section(tile("light.a"))))
            .put("header", JSONObject().put("card", JSONObject().put("type", "markdown").put("text_only", true).put("content", "## Welcome {{ user }}"))))
        val sent = templates.single { "Welcome" in it }
        assertTrue(sent, sent.startsWith("{% set user = \"Wall Panel\" %}"))
        assertTrue(sent.endsWith("## Welcome {{ user }}"))
    }

    @Test fun theHeaderCardGreetsTheUsersNewNameOnceHaSendsIt() {
        // HA's markdown card subscribes again when `hass.user` changes: a name changed in HA greets the new one, without
        // a reconnect or a new dashboard.
        var name = "Alice"
        val watchers = CopyOnWriteArrayList<() -> Unit>()
        val ended = CopyOnWriteArrayList<String>()
        render(JSONObject().put("sections", JSONArray().put(section(tile("light.a"))))
            .put("header", JSONObject().put("card", JSONObject().put("type", "markdown").put("text_only", true).put("content", "## Welcome {{ user }}"))),
            setup = { v ->
                v.useTestSession(testSession(
                    store = v.store,
                    fetchHistory = { _, _, done -> done(emptyMap()) },
                    haUser = { JSONObject().put("id", "u1").put("name", name) },
                    subscribeTemplate = { t, _ -> templates += t; { ended += t } },
                    watchToken = { onChange -> watchers += onChange; { watchers -= onChange } },
                ))
            })
        assertTrue(templates.single { "Welcome" in it }.startsWith("{% set user = \"Alice\" %}"))
        // HA sends the user again, unchanged (a reconnect): the subscription stays.
        watchers.forEach { it() }
        ShadowLooper.idleMainLooper()
        assertEquals(1, templates.count { "Welcome" in it })
        name = "Bob"
        watchers.forEach { it() }
        ShadowLooper.idleMainLooper()
        val sent = templates.filter { "Welcome" in it }
        assertEquals(2, sent.size)
        assertTrue(sent.last(), sent.last().startsWith("{% set user = \"Bob\" %}"))
        assertEquals("Alice's subscription ended", listOf(sent.first()), ended)
    }

    @Test fun aSectionsViewWithOnlyBadgesIsStillDrawnAsOne() {
        // `sections: []` and badges, no header card or sidebar: HA's sections view, its header holding the badges, and
        // `view_columns` reading its column count (four fit: a badge for a single column hides).
        val narrowOnly = JSONObject().put("type", "entity").put("entity", "light.b").put("visibility", viewColumns(max = 1))
        val vv = render(JSONObject().put("sections", JSONArray())
            .put("badges", JSONArray().put(JSONObject().put("type", "entity").put("entity", "light.a")).put(narrowOnly)))
        val header = all(vv).filterIsInstance<ViewHeaderLayout>().firstOrNull()
        assertTrue("drawn as a sections view, its badges in the header", header != null && all(vv).any { it is SectionsViewLayout })
        val pills = ((header!!.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup)
        assertEquals("the single-column badge hidden", listOf(View.VISIBLE, View.GONE), (0 until pills.childCount).map { pills.getChildAt(it).visibility })
    }

    // ---- The header's badges: HA's `badges_wrap` ----

    private fun manyBadges(wrap: String?) = JSONObject()
        .put("sections", JSONArray().put(section(tile("light.a"))))
        .put("badges", JSONArray().apply { repeat(12) { put("light.${listOf("a", "b", "c")[it % 3]}") } })
        .put("header", JSONObject().put("layout", "start").apply { wrap?.let { put("badges_wrap", it) } })

    private fun VitroView.pills(): List<View> {
        val badges = find<ViewHeaderLayout>().getChildAt(0) as ViewGroup
        val row = badges.getChildAt(0) as ViewGroup
        return (0 until row.childCount).map(row::getChildAt)
    }

    @Test fun theHeadersBadgesWrapOntoMoreRowsByDefault() {
        // HA's default `badges_wrap: wrap`: `.badges { flex-wrap: wrap; gap: 8px }`, twelve badges on a 500 px column.
        val vv = render(manyBadges(null))
        val pills = vv.pills()
        val rows = pills.map { it.top }.distinct()
        assertTrue("more than one row: $rows", rows.size > 1)
        val row = pills.first().parent as View
        assertTrue("every badge inside the header's width", pills.all { it.right <= row.width })
        assertEquals("8 px between rows", rows[0] + pills.first().height + 8, rows[1])
    }

    @Test fun theHeadersBadgesScrollInOneRowWithBadgesWrapScroll() {
        val vv = render(manyBadges("scroll"))
        assertEquals("one row", 1, vv.pills().map { it.top }.distinct().size)
    }

    /** `hui-view-header` gives them no margin, where a masonry view's have `4px 8px` (#4352). */
    @Test fun theHeadersBadgesStartAtItsEdgeAndAMasonryViewsEightPxIn() {
        for (wrap in listOf(null, "scroll")) assertEquals("$wrap", 0, render(manyBadges(wrap)).pills().first().left)
        val vv = render(manyBadges(null))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [{"type": "tile", "entity": "light.a"}], "badges": ["light.a"]}]}""")), null)
        draw(vv, 1440, 720)
        val row = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.BadgeWrapRow>().single()
        assertEquals(listOf(8, 8), listOf(row.paddingLeft, row.paddingRight))
    }

    /** How many rows a `responsive` header's twelve badges take that `badges_wrap: scroll` keeps on one. */
    private fun rowsBesideTheCard(w: Int, h: Int): Int {
        val card = JSONObject().put("type", "markdown").put("text_only", true).put("content", "## Hi")
        val view = manyBadges("scroll").put("header", JSONObject().put("layout", "responsive").put("badges_wrap", "scroll").put("card", card))
        val pills = all(render(view, w = w, h = h)).filterIsInstance<dev.glassworks.engine.vitro.ui.BadgePill>()
        return pills.map { p -> IntArray(2).also(p::getLocationInWindow)[1] }.distinct().size
    }

    /** `.layout.responsive.badges-scroll.has-heading` sets `--badges-wrap` back to `wrap` from 768 px on. */
    @Test fun besideTheHeadersCardTheyWrapWhateverBadgesWrapSays() = assertTrue(rowsBesideTheCard(1440, 720) > 1)

    @Config(qualifiers = "w600dp-h800dp-port-mdpi")
    @Test fun underTheHeadersCardTheyScroll() = assertEquals(1, rowsBesideTheCard(600, 800))

    @Test fun theParitySlotsPairEachPinnedCardWithItsOwnPlaceholder() {
        // The sidebar is built before the sections, so its pinned card enters the overlay first; the slots list the
        // sections first, as HA's document does: each placeholder still takes its own card.
        fun pinned(name: String) = tile("light.a").put("name", name)
            .put("card_mod", JSONObject().put("style", "ha-card { position: fixed; bottom: 8px; left: 8px; width: 200px; }"))
        val vv = render(JSONObject().put("sections", JSONArray().put(section(pinned("Main pin"), tile("light.b"))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(section(pinned("Side pin"), tile("light.c"))))))
        val overlay = (0 until vv.overlayLayer.childCount).map { vv.overlayLayer.getChildAt(it) }.first { it.visibility == View.VISIBLE } as ViewGroup
        val pins = (0 until overlay.childCount).map { overlay.getChildAt(it) }
        val content = vv.currentScroll()!!.getChildAt(0)
        val slots = dev.glassworks.engine.vitro.parity.ParityViews.cardSlots(content, pins)
        fun pinName(v: View) = all(v).filterIsInstance<android.widget.TextView>().map { it.text.toString() }.firstOrNull { it.endsWith(" pin") }
        assertEquals(listOf("Main pin", "Side pin"), slots.mapNotNull(::pinName))
    }

    @Test fun aSectionsViewWithOnlyAHeaderIsStillDrawnAsOne() {
        val vv = render(JSONObject().put("sections", JSONArray())
            .put("header", JSONObject().put("card", JSONObject().put("type", "markdown").put("content", "# Hi"))))
        val frame = all(vv).filterIsInstance<SectionsViewLayout>().firstOrNull()
        assertTrue("drawn as a sections view, header and all", frame != null && frame.header != null)
        assertNull(vv.dashboard?.views?.single()?.webFallbackReason)
    }

    @Test fun sectionsWiderThanFourColumnsSpanAllFittingColumns() {
        val theme = ThemeCatalog.ThemeDefinition(
            mapOf(
                "ha-view-sections-column-min-width" to "150px",
                "ha-view-sections-column-max-width" to "200px",
                "ha-view-sections-column-gap" to "16px",
            ),
            hasLight = true,
            hasDark = true,
        )
        val view = JSONObject()
            .put("max_columns", 6)
            .put("theme", "Wide")
            .put("sections", cards(section(tile("light.a"), span = 5), section(tile("light.b"), span = 1)))
        val vv = render(view, w = 1440, h = 720) {
            it.setThemes(ThemeCatalog(themes = mapOf("Wide" to theme)))
            it.setUserTheme("Wide", true)
        }
        assertNull("column_span > 4 stays native", vv.dashboard?.views?.single()?.webFallbackReason)
        val outer = vv.grid()
        assertEquals("six columns fit and are used", 6, outer.columns)
        val firstSection = outer.getChildAt(0) as HaGridLayout
        val secondSection = outer.getChildAt(1) as HaGridLayout
        assertEquals("5-column section gets 5 * 12 = 60 grid columns", 60, firstSection.columns)
        assertEquals("1-column section gets 12 grid columns", 12, secondSection.columns)
        assertEquals("both sections sit on the same row", firstSection.top, secondSection.top)
        assertTrue("5-column section is wider than 4x the 1-column section", firstSection.width > 4 * secondSection.width)
    }

    @Test fun headingCardAndSectionTitleRenderTemplateBracesLiterally() {
        val literalA = "{{ states('sensor.a') }}"
        val literalB = "{% if true %}Kitchen{% endif %}"
        val view = JSONObject().put(
            "sections",
            cards(
                section(heading(literalA), tile("light.a")).put("title", literalB),
            ),
        )
        val vv = render(view)
        assertNull("template-like braces in heading and section title stay native", vv.dashboard?.views?.single()?.webFallbackReason)
        assertTrue("no Jinja template subscribed for literal heading/title", templates.isEmpty())
        val texts = all(vv).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue("heading card keeps literal braces: $texts", literalA in texts)
        assertTrue("section title keeps literal braces: $texts", literalB in texts)
    }
}
