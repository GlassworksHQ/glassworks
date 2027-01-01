/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable.Orientation
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

/** hui-root, ha-tab-group and ha-tab-group-tab, frontend 20261125.1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardHeaderTest {
    private val reference = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/dashboard-header.json").readText())
    private fun views(key: String) = reference.getJSONObject("dashboards").getJSONArray(key).toString().removeSurrounding("[", "]")
    private val tabs = views("tabs")

    private fun dashboard(
        views: String, dark: Boolean = true, admin: Boolean = true, conversation: Boolean = false,
        test: VitroView.() -> Unit,
    ) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val view = VitroView(controller.get(), EntityStore(), 0xFF000000.toInt()).apply {
                val userId = if (admin) "owner" else "member"
                currentUserId = { userId }
                useTestSession(
                    haUser = { JSONObject().put("id", userId).put("is_admin", admin) },
                    haConfig = { if (conversation) JSONObject("""{"components":["conversation"]}""") else JSONObject() },
                )
                holdFirstBuildForStatesMs = 0
                darkMode = dark
                hideHeader = false
            }
            controller.get().setContentView(view)
            val config = JSONObject("""{"title":"Dashboard","views":[$views]}""")
            view.setDashboard(LovelaceParser.parseDashboard(config), null)
            view.test()
        }
    }

    private fun VitroView.measureAt(w: Int, h: Int = 300) {
        ShadowLooper.idleMainLooper()
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun VitroView.tab(i: Int) = ParityViews.all(this).first { it.tag == i && it.isClickable }
    private fun VitroView.label(s: String) = ParityViews.all(this).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == s }

    @Test
    fun tabAdvanceUsesTheSingleLineDisplayedTitle() = dashboard("""{"title":"Living\nRoom"},{"title":"Living Room"}""") {
        measureAt(498)
        assertEquals(label("Living Room").width, label("Living\nRoom").width)
    }

    @Test
    fun singleViewTitleAndFullScreenSwitch() {
        dashboard("""{"title":"Living room"},{"title":"Garage","subview":true}""") {
            measureAt(498)
            assertEquals(56, contentHost.top)
            assertEquals(20f, label("Living room").textSize, 0f)
            val built = viewCache[currentViewIndex]
            hideHeader = true
            measureAt(498)
            assertEquals(0, contentHost.top)
            hideHeader = false
            measureAt(498)
            assertEquals(56, contentHost.top)
            assertSame(built, viewCache[currentViewIndex])
        }
        dashboard("{}") {
            measureAt(498)
            assertFalse("a config title is never a panel title", ParityViews.all(this)
                .filterIsInstance<TextView>().any { it.isShown && it.text == "Dashboard" })
        }
    }

    @Test
    fun tabGeometryAndSelectionFollowHuiRoot() {
        val expected = reference.getJSONArray("expected")
        val themes = ThemeCatalog.parse(JSONObject(File("src/test/parity/home.json").readText()).getJSONObject("themes"))
        for (i in 0 until expected.length()) {
            val row = expected.getJSONObject(i)
            val w = row.getInt("width")
            dashboard(views(row.getString("name")), row.getBoolean("dark"), row.getBoolean("admin"), row.getBoolean("conversation")) {
                if (row.has("viewBackground")) setThemes(themes)
                if (row.getBoolean("back")) navigateToView("home")
                measureAt(w)
                if (row.has("viewBackground")) {
                    assertEquals(ThemeResolver.parseColor(row.getString("viewBackground")), (background as ColorDrawable).color)
                }
                val bar = if (row.getBoolean("back")) label(row.getString("title")).parent as View else header
                assertEquals(row.getInt("height"), bar.height)
                assertEquals(ThemeResolver.parseColor(row.getString("background")), (bar.background as ColorDrawable).color)
                val foreground = ThemeResolver.parseColor(row.getString("color"))
                fun left(v: View): Int {
                    fun x(view: View) = IntArray(2).also { view.getLocationInWindow(it) }[0]
                    return x(v) - x(this)
                }
                val nav = row.getJSONArray("nav")
                val actions = row.getJSONArray("buttons")
                val buttons = ParityViews.all(bar).filterIsInstance<MdiIconView>().filter { it.isClickable && it.isShown }
                    .sortedBy { left(it) }.toList()
                assertEquals("buttons at $w", actions.length() + 1, buttons.size)
                buttons.forEachIndexed { index, button ->
                    val expectedButton = if (index == 0) nav else actions.getJSONArray(index - 1)
                    assertEquals(expectedButton.getString(0), button.contentDescription)
                    assertEquals(expectedButton.getInt(1), left(button))
                    assertEquals(expectedButton.getInt(2), button.width)
                    assertEquals(expectedButton.getInt(3), button.height)
                }
                if (row.has("title")) {
                    val title = label(row.getString("title"))
                    val box = row.getJSONArray("box")
                    assertEquals(foreground, title.currentTextColor)
                    assertEquals(row.getDouble("font").toFloat(), title.textSize, 0f)
                    assertEquals(box.getInt(0), left(title))
                    assertEquals(box.getInt(1), title.width)
                    assertEquals(box.getInt(2), title.height)
                } else {
                    val controls = ParityViews.all(bar).filter { it.isShown && it.isClickable &&
                        it.contentDescription in listOf("Next", "Previous") }.toList()
                    val scrollButtons = row.getJSONArray("scrollButtons")
                    assertEquals("overflow chevrons at $w", scrollButtons.length(), controls.size)
                    for ((n, button) in controls.withIndex()) {
                        val box = scrollButtons.getJSONArray(n)
                        assertEquals(box.getInt(0), left(button))
                        assertEquals(box.getInt(1), button.width)
                        assertEquals(box.getInt(2), button.height)
                    }
                    val boxes = row.getJSONArray("tabs")
                    val visible = dashboard!!.views.indices.filter { !dashboard!!.views[it].subview && tab(it).isShown }
                    assertEquals((0 until boxes.length()).map { boxes.getJSONArray(it).getInt(0) }, visible)
                    // Use HA's unhinted advances for the text, retaining the exact measured
                    // icon, gap and padding. Only the cumulative tab edges land on pixels.
                    var edge = boxes.getJSONArray(0).getDouble(1)
                    for (k in visible.indices) {
                        val box = boxes.getJSONArray(k)
                        val item = tab(visible[k])
                        val label = ParityViews.all(item).filterIsInstance<TextView>().singleOrNull()
                        val textWidth = label?.width ?: 0
                        val haText = box.getInt(4)
                        assertEquals("opacity of tab ${visible[k]}", box.getDouble(5).toFloat(), item.alpha, 0f)
                        assertEquals(box.optJSONObject(6) != null, label != null)
                        if (label != null) {
                            val css = box.getJSONObject(6)
                            assertEquals("weight of ${label.text}", css.getInt("weight"), label.typeface.weight)
                            assertEquals(ThemeResolver.parseColor(css.getString("color")), label.currentTextColor)
                            // TextView rounds the unhinted run up to a pixel, independently of the tab.
                            assertEquals("label width of ${label.text}", ceil(css.getDouble("advance")).toInt(), textWidth)
                        }
                        val fixed = box.getInt(2) - haText
                        assertEquals("tab ${visible[k]} at $w", edge.roundToInt(), left(item))
                        if (label != null) assertEquals("label inset", fixed - 16, left(label) - left(item))
                        assertEquals("text width of tab ${visible[k]} at $w", haText.toDouble(), textWidth.toDouble(), 1.0)
                        edge += fixed + (box.optJSONObject(6)?.getDouble("advance") ?: 0.0)
                        assertEquals("end of tab ${visible[k]} at $w", edge.roundToInt(), left(item) + item.width)
                        assertEquals(box.getInt(3), item.height)
                    }
                    val indicator = ParityViews.all(tab(0)).single { it.height == 2 && it.isShown }
                    assertEquals(row.getInt("indicatorY"), indicator.top)
                    assertEquals(foreground, (indicator.background as ColorDrawable).color)
                    assertEquals(foreground, label("Rooms").currentTextColor)
                    assertEquals(24, ParityViews.all(tab(0)).filterIsInstance<MdiIconView>().single().width)
                    assertEquals(row.getDouble("font").toFloat(), label("Rooms").textSize, 0f)
                    assertTrue(tab(0).isSelected)
                    assertEquals("Home", tab(0).contentDescription)
                }
            }
        }
    }

    private fun assertButtonTops(bar: View, count: Int) {
        fun y(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[1]
        assertEquals(84, bar.height)
        val icons = ParityViews.all(bar).filterIsInstance<MdiIconView>().filter { it.isShown && it.isClickable }.toList()
        assertEquals(count, icons.size)
        // hui-root.ts:1506, 84 px toolbar minus a 1 px rule and a 72 px button.
        // GeckoView snaps the resulting 5.5 px top to 6, including the leading toggle or Back.
        for (icon in icons) assertEquals(icon.icon, 6, y(icon) - y(bar))
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun tabStripCarriesTheFractionPastHiddenTabsInBothDirections() {
        // Five 66.13 px runs. The fourth visible label takes the accumulated pixel.
        val views = (0..5).joinToString { """{"title":"Rooms","visible":${it != 1}}""" }
        for (rtl in listOf(false, true)) dashboard(views) {
            val info = context.applicationInfo
            info.flags = info.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            header.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            measureAt(1008)
            assertEquals(View.GONE, tab(1).visibility)
            val visible = listOf(0, 2, 3, 4, 5).map { tab(it) }
            assertEquals(listOf(114, 114, 114, 115, 114), visible.map { it.width })
            val strip = visible.first().parent as View
            assertEquals(571, strip.width)
            assertEquals(listOf(0, 114, 228, 342, 457), visible.map { if (rtl) strip.width - it.right else it.left })
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun dashboardTabsSnapCumulativeAdvancesAtOneAndAHalfDensity() {
        // #2171, frontend 20261125.1. Rooms, Energy, Cameras and Lights advance
        // 66.13, 64.14, 83.89 and 58.11 device pixels at 21 px Roboto Medium.
        for (dark in listOf(false, true)) dashboard(tabs, dark) {
            measureAt(1008)
            fun x(v: View) = IntArray(2).also { v.getLocationInWindow(it) }[0]
            val labels = listOf("Rooms", "Energy", "Cameras", "Lights")
            assertEquals(listOf(234, 348, 460, 592), labels.map { x(label(it)) - x(header) })
            val edges = listOf(78, 162, 324, 436, 568, 674)
            for (i in 0..4) {
                val item = tab(i) as ViewGroup
                val indicator = item.getChildAt(1)
                assertEquals(edges[i], x(item) - x(header))
                assertEquals(edges[i + 1] - edges[i], item.width)
                assertEquals(item.width, indicator.width)
                assertEquals(0, indicator.left)
            }
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun singleViewButtonsRoundToTheNearestPixelInsideTheDivider() {
        for (dark in listOf(false, true)) dashboard(views("single"), dark, conversation = true) {
            for (w in listOf(1080, 1620)) {
                measureAt(w)
                assertButtonTops(header, if (w == 1080) 2 else 5)
            }
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun roomTitleUsesTheWidthOfHomeAssistantsSeparateLetters() {
        dashboard("""{"title":"Home"},{"title":"Office","path":"areas-office","subview":true}""") {
            drawnDashboard = { "home" }
            navigateToView("areas-office")
            measureAt(1620)
            // GeckoView, home-welcome-room-dark at wide: 53.6 CSS px, or 80.4 device px.
            assertEquals(80.4f, label("Office").layout.getLineWidth(0), 1f)
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun subviewBackAndActionsShareTheSingleViewButtonTop() {
        for (dark in listOf(false, true)) dashboard(views("subview"), dark, conversation = true) {
            navigateToView("home")
            for (w in listOf(1080, 1620)) {
                measureAt(w)
                assertButtonTops(label("Upstairs bedroom").parent as View, if (w == 1080) 2 else 5)
            }
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun strategyPanelBackUsesTheSameVerticalCenterWithFixedInsets() = dashboard(views("subview")) {
        drawnDashboard = { "light" }
        useTestSession(testSession(store = store, pageUrl = { "http://192.0.2.10:8123/light?historyBack=1" }))
        navigateToView("home")
        measureAt(1080)
        assertButtonTops(label("Upstairs bedroom").parent as View, 1)
    }

    @Test
    fun strategyPanelToolbarFollowsTopAppBarFixedAndMenuButtonInLtrAndRtl() {
        fun check(rtl: Boolean) {
            val prevLocale = dev.glassworks.engine.vitro.data.HaLocale.current
            try {
                dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale.copy(language = if (rtl) "he" else "en"))
                var url = "http://192.0.2.10:8123/light"
                dashboard("""{"title":"Home"},{"title":"Lights","path":"lights","subview":true}""") {
                    drawnDashboard = { "light" }
                    useTestSession(testSession(store = store, pageUrl = { url }))
                    header.hideSidebar = false
                    hideHeader = false
                    navigateToView("lights")

                    fun bar() = ParityViews.all(this).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single()
                    fun xIn(v: View, root: View): Int {
                        val a = IntArray(2).also { v.getLocationInWindow(it) }[0]
                        val b = IntArray(2).also { root.getLocationInWindow(it) }[0]
                        return a - b
                    }
                    fun startOf(v: View, root: View) = if (rtl) root.width - (xIn(v, root) + v.width) else xIn(v, root)

                    // Narrow bare /light: menu button at 12 px, title at 12 + 48 + 8 = 68 px.
                    header.dockedSidebarRendered = false
                    measureAt(498)
                    val toolbar = bar()
                    val toggle = toolbar.sidebarToggle!!
                    assertEquals(View.GONE, toolbar.backButton.visibility)
                    assertEquals(View.VISIBLE, toggle.visibility)
                    assertEquals(12, startOf(toggle, toolbar))
                    assertEquals(68, startOf(toolbar.titleView, toolbar))

                    // Wide bare /light with docked sidebar: no menu button, title at 12 + 24 = 36 px.
                    header.dockedSidebarRendered = true
                    measureAt(1080)
                    assertEquals(View.GONE, toolbar.backButton.visibility)
                    assertEquals(View.GONE, toggle.visibility)
                    assertEquals(36, startOf(toolbar.titleView, toolbar))

                    // Wide bare /light with always_hidden sidebar: menu button at 12 px, title at 12 + 48 + 24 = 84 px.
                    header.dockedSidebarRendered = false
                    measureAt(1080)
                    assertEquals(View.VISIBLE, toggle.visibility)
                    assertEquals(12, startOf(toggle, toolbar))
                    assertEquals(84, startOf(toolbar.titleView, toolbar))

                    // Switching to ?historyBack=1 flips to the back arrow (mdi:arrow-right in RTL) in place.
                    url = "http://192.0.2.10:8123/light?historyBack=1"
                    refreshHeader()
                    measureAt(1080)
                    assertEquals(View.VISIBLE, toolbar.backButton.visibility)
                    assertEquals(View.GONE, toggle.visibility)
                    assertEquals(if (rtl) "mdi:arrow-right" else "mdi:arrow-left", (toolbar.backButton as MdiIconView).icon)
                    assertEquals(12, startOf(toolbar.backButton, toolbar))
                    assertEquals(84, startOf(toolbar.titleView, toolbar))
                }
            } finally {
                dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale)
            }
        }
        check(rtl = false)
        check(rtl = true)
    }

    @Test fun securityPencilAt1() = securityPencil(1f)
    @Test @Config(qualifiers = "tvdpi") fun securityPencilAt133() = securityPencil(213 / 160f)
    @Test @Config(qualifiers = "hdpi") fun securityPencilAt15() = securityPencil(1.5f)
    @Test @Config(qualifiers = "xhdpi") fun securityPencilAt2() = securityPencil(2f)
    @Test @Config(qualifiers = "420dpi") fun securityPencilAt2625() = securityPencil(2.625f)

    /** ha-top-app-bar-fixed: 12 px, a 48 px button, 24 px to the title, in full screen too. From 480 px square to 1280 wide. */
    private fun securityPencil(density: Float) {
        val prevLocale = dev.glassworks.engine.vitro.data.HaLocale.current
        val long = "Security and safety of the whole house, the garage and the garden shed"
        try {
            for (rtl in listOf(false, true)) for (admin in listOf(true, false)) for (fullScreen in listOf(true, false)) {
                dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale.copy(language = if (rtl) "he" else "en"))
                dashboard("""{"title":"Home"},{"title":"$long","path":"security","subview":true}""", admin = admin) {
                    assertEquals(density, dp, 0.01f)
                    drawnDashboard = { "security" }
                    val user = JSONObject().put("id", "wall").put("is_admin", admin)
                    useTestSession(testSession(store = store, haUser = { user }, pageUrl = { "http://192.0.2.10:8123/security?historyBack=1" }))
                    hideHeader = fullScreen
                    navigateToView("security")
                    for (css in listOf(480, 800, 1280)) {
                        measureAt((css * dp).roundToInt(), (480 * dp).roundToInt())
                        val bar = ParityViews.all(this).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single()
                        fun left(v: View) = IntArray(2).also(v::getLocationInWindow)[0] - IntArray(2).also(bar::getLocationInWindow)[0]
                        fun end(v: View) = if (rtl) left(v) else bar.width - left(v) - v.width
                        val pencil = ParityViews.all(bar).filterIsInstance<MdiIconView>().singleOrNull { it.icon == "mdi:pencil" }
                        val case = "$css px, rtl $rtl, admin $admin, full screen $fullScreen"
                        assertEquals(case, admin, pencil != null)
                        if (pencil == null) {
                            assertEquals(case, px(12f), end(bar.titleView))
                            continue
                        }
                        assertEquals(case, listOf(px(48f), px(48f), px(12f)), listOf(pencil.width, pencil.height, end(pencil)))
                        assertEquals("$case: the title gives way", px(12f) + px(48f) + px(24f), end(bar.titleView))
                        assertTrue(case, pencil.isClickable && pencil.isFocusable && pencil.contentDescription == HeaderAction.EDIT_PANEL.label)
                        val icons = ParityViews.all(bar).filterIsInstance<MdiIconView>().filter { it.isShown }.toList()
                        assertEquals("$case: Back and the pencil only", 2, icons.size)
                        assertEquals("$case: on one line", 1, icons.map { v -> IntArray(2).also(v::getLocationInWindow)[1] }.distinct().size)
                    }
                    user.put("is_admin", !admin)
                    userChanged()
                    measureAt((480 * dp).roundToInt(), (480 * dp).roundToInt())
                    assertEquals("the pencil follows the role", !admin, ParityViews.all(this).any { (it as? MdiIconView)?.icon == "mdi:pencil" })
                }
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale)
        }
    }

    /** ha-home-summary-panel-base.ts: Security's pencil is older, the other three panels have one from 2027.1. */
    @Test fun eachPanelsPencilComesWithItsReleaseForAdministratorsOnly() {
        val releases = mapOf("2026.10.4" to false, "2026.12.2" to false, "2027.1.0b0" to true, "2027.1.0" to true, "" to false)
        for (panel in listOf("light", "climate", "maintenance", "security")) for (admin in listOf(true, false)) for (fullScreen in listOf(true, false)) {
            dashboard("""{"title":"Home"},{"title":"Panel","path":"panel","subview":true}""", admin = admin) {
                drawnDashboard = { panel }
                val config = JSONObject()
                val user = JSONObject().put("id", "wall").put("is_admin", admin)
                useTestSession(testSession(store = store, haConfig = { config }, haUser = { user }, pageUrl = { "http://192.0.2.10:8123/$panel?historyBack=1" }))
                hideHeader = fullScreen
                navigateToView("panel")
                for ((version, january) in releases) {
                    config.put("version", version)
                    refreshHeader()
                    measureAt(480, 480)
                    val case = "$panel on '$version', admin $admin, full screen $fullScreen"
                    val icons = ParityViews.all(this).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single()
                        .let { ParityViews.all(it).filterIsInstance<MdiIconView>().filter { v -> v.isShown }.map { v -> v.icon }.toList() }
                    assertEquals(case, listOfNotNull("mdi:arrow-left", "mdi:pencil".takeIf { admin && (january || panel == "security") }), icons)
                }
            }
        }
    }

    @Test
    fun energyHeaderFollowsHistoryBackAndMirrorsInRtlWithoutSupportsRtl() {
        val prevLocale = dev.glassworks.engine.vitro.data.HaLocale.current
        try {
            dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale.copy(language = "he"))
            var url = "http://192.0.2.10:8123/energy/electricity"
            dashboard("""{"title":"Energy","path":"electricity"}""") {
                drawnDashboard = { "energy" }
                useTestSession(testSession(store = store, pageUrl = { url }))
                header.hideSidebar = false
                hideHeader = false
                header.dockedSidebarRendered = false
                setDashboard(dashboard!!, "electricity")
                measureAt(498)
                val toggle = header.navigationView!!
                assertTrue(toggle is dev.glassworks.engine.vitro.ui.SidebarToggle)
                // Narrow RTL without FLAG_SUPPORTS_RTL: menu button mirrored to right edge (498 - 4 - 48 = 446).
                assertEquals(498 - 4 - 48, toggle.left)

                url = "http://192.0.2.10:8123/energy/electricity?historyBack=1"
                refreshHeader()
                measureAt(498)
                val back = header.navigationView as MdiIconView
                assertEquals("mdi:arrow-right", back.icon)
                assertEquals(498 - 4 - 48, back.left)
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prevLocale)
        }
    }

    @Test
    fun bareEnergyInFullKioskKeepsHeaderWithBackArrowOnlyWhenHistoryExists() = dashboard("""{"title":"Electricity","path":"electricity"}""") {
        var canBack = false
        var backed = 0
        drawnDashboard = { "energy" }
        hasPageBack = { canBack }
        pageBack = { backed++; true }
        useTestSession(testSession(store = store, pageUrl = { "http://192.0.2.10:8123/energy/electricity" }))
        header.hideSidebar = true
        hideHeader = true
        setDashboard(dashboard!!, "electricity")
        measureAt(960)
        assertTrue("bare Energy keeps its header in full kiosk", header.isShown)
        assertEquals("no dead menu button without history", View.GONE, header.navigationView?.visibility)
        assertTrue(label("Electricity").isShown)

        canBack = true
        refreshHeader()
        measureAt(960)
        assertEquals(View.VISIBLE, header.navigationView?.visibility)
        assertEquals("Back", header.navigationView?.contentDescription)
        header.navigationView!!.performClick()
        assertEquals(1, backed)
    }

    @Test
    fun aTappedOverflowKeepsTheTriggerTintWithoutHighlightingAnAction() = dashboard(views("single"), conversation = true) {
        val trigger = openOverflow(w = 672, tap = true)
        val item = label(HeaderAction.ADD.label).parent as View
        assertTrue(trigger.isSelected)
        assertFalse((item.parent as View).hasFocus())
        assertEquals(null, item.background)
        assertTrue(goBack())
        assertFalse(trigger.isSelected)
    }

    private fun VitroView.openOverflow(w: Int = 1080, tap: Boolean = true): View {
        measureAt(w, 1920)
        val button = ParityViews.all(header).single { it.isShown && it.contentDescription == HeaderAction.OVERFLOW.label }
        button.setDropdownTouchMode(tap)
        assertTrue(button.performClick())
        measureAt(w, 1920)
        return button
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun selectedDropdownTriggerPaintsTenPercentOfCurrentColor() {
        for (dark in listOf(false, true)) dashboard(views("single"), dark, conversation = true) {
            val button = openOverflow()
            val pixels = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
            // ha-icon-button::after over the stock surface in the GeckoView captures at 1.5×.
            pixels.eraseColor(if (dark) 0xff1c1c1c.toInt() else 0xffffffff.toInt())
            button.draw(Canvas(pixels))
            val expected = if (dark) 0xff303030.toInt() else 0xffe7e7e7.toInt()
            assertEquals(expected, pixels.getPixel(button.width / 4, button.height / 2))
            pixels.recycle()
            assertTrue(goBack())
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun dropdownOutlineFollowsTheFourCssPixelItemCorners() {
        for (dark in listOf(false, true)) dashboard(views("single"), dark, conversation = true) {
            openOverflow(tap = false)
            val row = label(HeaderAction.ADD.label).parent as View
            val rows = row.parent as View
            val pixels = Bitmap.createBitmap(rows.width, rows.height, Bitmap.Config.ARGB_8888)
            rows.draw(Canvas(pixels))
            // A 6 px inner radius and a 3 px outside outline. GeckoView covers (3, 2)
            // from the outline's outer corner with #989898. Allow Skia edge antialiasing.
            val corner = pixels.getPixel(row.left, row.top - 1)
            assertTrue("focus arc coverage ${Color.alpha(corner)}", Color.alpha(corner) >= 204)
            assertEquals(0, Color.alpha(pixels.getPixel(row.left - 2, row.top - 2)))
            pixels.recycle()
            assertTrue(goBack())
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun overflowLabelsStartAtTheSameFractionalColumnAsGecko() {
        for (dark in listOf(false, true)) dashboard(views("single"), dark, conversation = true) {
            openOverflow()
            val search = label(HeaderAction.SEARCH.label)
            val menu = generateSequence<View>(search) { it.parent as? View }.filterIsInstance<ScrollView>().first()
            // #2281, chrome-header-overflow. The longest label ends 28 device px before the menu edge.
            for (action in listOf(HeaderAction.ADD, HeaderAction.SEARCH, HeaderAction.ASSIST, HeaderAction.EDIT)) {
                val label = label(action.label)
                val row = label.parent as View
                assertEquals(action.label, 817.45f, menu.x + row.x + label.x, 0.1f)
            }
            assertTrue(goBack())
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun overflowMirrorsTheLabelColumnAndClearsTheRemainderWhenClipped() = dashboard(views("single"), conversation = true) {
        val info = context.applicationInfo
        val flags = info.flags
        try {
            info.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
            header.layoutDirection = View.LAYOUT_DIRECTION_RTL
            openOverflow()
            val search = label(HeaderAction.SEARCH.label)
            val add = label(HeaderAction.ADD.label)
            val row = add.parent as View
            val menu = generateSequence<View>(row) { it.parent as? View }.filterIsInstance<ScrollView>().first()
            assertEquals(15, menu.left)
            assertEquals(1080 - 817.45f, menu.x + row.x + add.x + add.width, 0.1f)
            assertEquals(add.translationX, search.translationX, 0f)

            measureAt(240, 600)
            assertTrue(search.layout.getEllipsisCount(0) > 0)
            assertEquals(0f, add.translationX, 0f)
            measureAt(1080, 1920)
            assertEquals(-0.45f, add.translationX, 0.1f)
            assertTrue(goBack())
        } finally {
            info.flags = flags
        }
    }

    @Test
    @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun overflowMatchesTheGeckoViewMenuAtPanelDensity() {
        for (dark in listOf(false, true)) dashboard(views("single"), dark, conversation = true) {
            val button = openOverflow(tap = false)
            val menu = generateSequence<View>(label(HeaderAction.ADD.label)) { it.parent as? View }.filterIsInstance<ScrollView>().first()
            // chrome-header-overflow-{light,dark}: 218.2 × 169.3 CSS px at 1.5 device px per CSS px.
            assertEquals(327, menu.width)
            assertEquals(254, menu.height)
            assertEquals(1065, menu.right)
            assertTrue(button.isSelected)
            val focused = label(HeaderAction.ADD.label)
            val row = focused.parent as View
            val pixels = Bitmap.createBitmap(menu.width, menu.height, Bitmap.Config.ARGB_8888)
            menu.draw(Canvas(pixels))
            // The 2 CSS px focus outline is outside the row, in the menu's 4 CSS px padding.
            assertEquals(0xff989898.toInt(), pixels.getPixel(row.left - 2, row.top + row.height / 2))
            pixels.recycle()
            // GeckoView puts the 21 px Roboto baseline 37 device pixels below the row top.
            assertEquals(37f, focused.y + focused.baseline, 0f)
            val second = label(HeaderAction.SEARCH.label)
            assertEquals(37f, second.y + second.baseline, 0f)
            assertTrue(goBack())
            assertFalse(button.isSelected)
        }
    }

    @Test
    fun menusMatchTheMobileFrontendForBothRoles() {
        val expected = reference.getJSONArray("expected")
        for (i in 0 until expected.length()) {
            val row = expected.getJSONObject(i)
            val w = row.getInt("width")
            if (row.has("tabs")) continue
            val items = row.getJSONArray(if (row.getJSONArray("overflow").length() > 0) "overflow" else "add")
            if (items.length() == 0) continue
            dashboard(views(row.getString("name")), row.getBoolean("dark"), row.getBoolean("admin"), row.getBoolean("conversation")) {
                if (row.getBoolean("back")) navigateToView("home")
                measureAt(w)
                val trigger = row.getJSONArray("buttons").getJSONArray(0).getString(0)
                val button = ParityViews.all(this).single { it.isShown && it.isClickable && it.contentDescription == trigger }
                button.setDropdownTouchMode(tap = false)
                assertTrue(button.performClick())
                measureAt(w)
                fun menuLabels() = ParityViews.all(this).filterIsInstance<TextView>().filter { it.isShown }
                    .map { it.text.toString() }.filter { it != row.getString("title") && it.isNotEmpty() }.toList()
                assertEquals((0 until items.length()).map { items.getString(it) }, menuLabels())
                // Web Awesome's #icon ::slotted(*) adds .75em after the 24px icon in GeckoView.
                val first = label(items.getString(0))
                val scrim = generateSequence<View>(first) { it.parent as? View }.first { it.parent === this }
                assertTrue(scrim.isClickable)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, scrim.importantForAccessibility)
                val menuRow = first.parent as View
                val icon = ParityViews.all(menuRow).filterIsInstance<MdiIconView>().single()
                assertEquals(14, icon.left)
                assertEquals(24, icon.width)
                assertEquals(48, first.left)
                assertEquals(if (row.getBoolean("dark")) 0xff989898.toInt() else 0xff5e5e5e.toInt(), icon.tintColor)
                assertTrue(menuRow.isFocused)
                assertTrue(button.isSelected)
                assertEquals(40, menuRow.height)
                if (w == 150) assertEquals(120, menuRow.width)
                assertTrue(goBack())
                assertFalse(button.isSelected)
                measureAt(w)
                assertTrue(menuLabels().isEmpty())
                assertTrue(label(row.getString("title")).isShown)
            }
        }
    }

    @Test
    fun changingFontScaleReflowsTitleTabsAndBackRowWithoutResizingTheButtons() {
        val expected = reference.getJSONArray("expected")
        for (i in 0 until expected.length()) {
            val row = expected.getJSONObject(i)
            if (row.getBoolean("admin") || row.getBoolean("dark") || row.getInt("width") != 150) continue
            dashboard(views(row.getString("name")), dark = false, admin = false, conversation = row.getBoolean("conversation")) {
                if (row.getBoolean("back")) navigateToView("home")
                measureAt(150)
                val title = row.optString("title", "Rooms")
                assertEquals(row.getDouble("font").toFloat(), label(title).textSize, 0f)
                val scale = ThemeCatalog.ThemeDefinition(mapOf("ha-font-size-scale" to "1.25"))
                setThemes(ThemeCatalog(themes = mapOf("Large" to scale)))
                setUserTheme("Large", false)
                measureAt(150)
                val text = label(title)
                assertEquals(row.getDouble("scaledFont").toFloat(), text.textSize, 0f)
                if (row.has("title")) {
                    assertTrue(text.layout.getEllipsisCount(0) > 0)
                    assertEquals(40, text.height)
                }
                val toolbar = if (row.getBoolean("back")) text.parent as View else header
                assertEquals(56, toolbar.height)
                assertEquals(2, ParityViews.all(toolbar).filterIsInstance<MdiIconView>().count {
                    it.isShown && it.isClickable && it.width == 48 && it.height == 48
                })
            }
        }
    }

    @Test
    fun energyKeepsTheWayBackAndTitleWhenTheHeaderIsHidden() {
        val electricity = """{"title":"Electricity","path":"electricity"}"""
        for (admin in listOf(false, true)) dashboard("{}", admin = admin, conversation = true) {
            val userId = if (admin) "owner" else "member"
            drawnDashboard = { "energy" }
            useTestSession(testSession(
                store = store,
                haUser = { JSONObject().put("id", userId).put("is_admin", admin) },
                haConfig = { JSONObject("""{"components":["conversation"]}""") },
                pageUrl = { "http://192.0.2.10:8123/energy/electricity?historyBack=1" },
            ))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$electricity]}""")), "electricity")
            fun buttons() = ParityViews.all(header).filterIsInstance<MdiIconView>()
                .filter { it.isClickable && it.isShown }.map { it.contentDescription }.toList()
            measureAt(960)
            val actions = if (admin) listOf(HeaderAction.ADD, HeaderAction.SEARCH, HeaderAction.ASSIST, HeaderAction.EDIT)
                else listOf(HeaderAction.SEARCH, HeaderAction.ASSIST)
            assertEquals(listOf("Back") + actions.map { it.label }, buttons())
            hideHeader = true
            measureAt(480)
            assertEquals(listOf("Back"), buttons())
            assertTrue(label("Electricity").isShown)
            assertEquals(56, contentHost.top)
        }
    }

    @Test
    fun homeSuppliesItsOwnEditActionAndRecoveryModeSuppressesDashboardEditing() {
        dashboard("""{"title":"Home","path":"overview"},{"title":"Bedroom","path":"areas-bed","subview":true}""", admin = false) {
            drawnDashboard = { "home" }
            fun buttons() = ParityViews.all(this).filterIsInstance<MdiIconView>()
                .filter { it.isClickable && it.isShown }.map { it.contentDescription }.toList()
            userChanged()
            measureAt(960)
            assertEquals(listOf("Sidebar toggle", "Search Home Assistant", "Edit overview"), buttons())
            navigateToView("areas-bed")
            measureAt(960)
            assertEquals(listOf("Back", "Search Home Assistant"), buttons())
            useTestSession(haUser = { JSONObject().put("is_admin", true) })
            userChanged()
            measureAt(960)
            assertEquals(listOf("Back", "Add to Home Assistant", "Search Home Assistant", "Edit area"), buttons())
            hideHeader = true
            measureAt(960)
            assertEquals(listOf("Back"), buttons())
        }
        dashboard("""{"title":"Room"}""") {
            useTestSession(haUser = { JSONObject().put("is_admin", true) }, haConfig = { JSONObject().put("recovery_mode", true) })
            userChanged()
            measureAt(960)
            assertFalse(ParityViews.all(this).any { it.isShown && it.contentDescription == "Edit dashboard" })
            assertTrue(ParityViews.all(this).any { it.isShown && it.contentDescription == "Add to Home Assistant" })
        }
    }

    @Test
    fun expandedDockTakesOneMasonryColumnAndCollapsingItGivesTheColumnBack() {
        val cards = List(16) { """{"type":"button","entity":"light.hall"}""" }.joinToString(",")
        dashboard("""{"title":"Hall","cards":[$cards]}""") {
            fun count(): Int {
                measureAt(960)
                ShadowLooper.idleMainLooper()
                return ParityViews.all(contentHost).filterIsInstance<dev.glassworks.engine.vitro.ui.MasonryColumnsLayout>().single().childCount
            }
            // hui-masonry-view.ts:304-319 counts viewport media queries, then subtracts
            // exactly one column for the expanded dock. The icon rail takes none.
            assertEquals(3, count())
            applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            assertEquals(2, count())
            sidebar.toggle()
            assertEquals(3, count())
        }
    }

    @Test
    fun wideDashboardDocksTheSidebarAndKeepsWideActionsInTheRemainingSpace() = dashboard(tabs) {
        applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        measureAt(960)
        assertEquals(704, header.width)
        assertFalse(ParityViews.all(header).any { it.isShown && it.contentDescription == "Sidebar toggle" })
        assertTrue(ParityViews.all(header).any { it.isShown && it.contentDescription == "Search Home Assistant" })
        val toggle = ParityViews.all(this).single { it.isShown && it.contentDescription == "Sidebar toggle" }
        toggle.performClick()
        measureAt(960)
        assertEquals(904, header.width)
        measureAt(870)
        assertEquals(870, header.width)
        assertTrue(ParityViews.all(header).any { it.isShown && it.contentDescription == "Sidebar toggle" })
    }

    @Test
    fun theSidebarDotFollowsPersistentNotificationsOnlyWhileTheButtonShows() = dashboard("""{"title":"Hall"}""") {
        var updates: ((JSONObject, Boolean) -> Unit)? = null
        var stops = 0
        useTestSession(testSession(store = store, subscribeWsFresh = { message, receive, _ ->
            assertEquals("persistent_notification/subscribe", message().getString("type"))
            updates = receive
            val stop: () -> Unit = { stops++ }
            stop
        }))
        // Keep Activity relayouts during event delivery at the same width as the toolbar.
        layoutParams = layoutParams.apply { width = 324 }
        header.hideSidebar = false
        header.dockedSidebarRendered = true
        userChanged()
        measureAt(324)
        fun hasDot() = ParityViews.all(header).any { it.isShown && it.width == 16 && it.height == 16 }
        fun send(type: String, ids: String, first: Boolean = false) {
            requireNotNull(updates)(JSONObject("""{"type":"$type","notifications":{$ids}}"""), first)
            measureAt(324)
        }
        assertFalse(hasDot())
        send("current", """"a":{},"b":{}""", true)
        assertTrue(hasDot())
        send("removed", """"a":{}""")
        assertTrue(hasDot())
        send("current", "", true)
        assertFalse(hasDot())
        send("added", """"c":{}""")
        assertTrue(hasDot())
        layoutParams = layoutParams.apply { width = 960 }
        measureAt(960)
        assertEquals(1, stops)
        assertFalse(hasDot())
        assertFalse(ParityViews.all(header).any { it.isShown && it.contentDescription == "Sidebar toggle" })
        layoutParams = layoutParams.apply { width = 324 }
        measureAt(324)
        hideHeader = true
        measureAt(324)
        assertEquals(2, stops)
    }

    @Test
    fun selectingATabSwitchesTheActiveView() {
        dashboard(tabs) {
            measureAt(324)
            assertTrue(tab(1).performClick())
            measureAt(324)
            assertEquals(1, currentViewIndex)
            assertTrue(tab(1).isSelected)
            assertFalse(tab(0).isSelected)
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun tabScrollArrowsMatchTheWebAwesomeInkAndFadeAtBothEnds() {
        for (dark in listOf(false, true)) dashboard(tabs, dark) {
            val surface = if (dark) 28 else 255
            for (width in listOf(225, 486, 747)) {
                measureAt(width)
                val strip = ParityViews.all(header).filterIsInstance<HorizontalScrollView>().single()
                for (right in listOf(true, false)) {
                    strip.scrollTo(if (right) 0 else strip.getChildAt(0).width, 0)
                    val name = if (right) "Next" else "Previous"
                    val button = ParityViews.all(header).single { it.isShown && it.contentDescription == name }
                    assertEquals(32, button.width)
                    val image = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
                    image.eraseColor(Color.rgb(surface, surface, surface))
                    button.draw(Canvas(image))
                    // GeckoView at 498 CSS px (#2172) has a solid tip at x659 and caps at y33 and y51.
                    fun ink(x: Int, y: Int) = kotlin.math.abs(surface - Color.red(image.getPixel(if (right) x else 31 - x, y)))
                    assertTrue("$name tip at $width", ink(22, 42) > 165)
                    // The viewport's left edge snaps first. Its fractional 13.125 px
                    // width leaves a faint last column on the right arrow only.
                    if (right) assertTrue("$name outer edge at $width", ink(23, 42) in 1..45)
                    else assertEquals(0, ink(23, 42))
                    assertTrue("$name caps at $width", ink(13, 33) > 55 && ink(13, 51) > 55)
                    assertEquals(0, ink(13, 42))
                    assertEquals(0, ink(13, 32))
                    assertEquals(0, ink(13, 52))
                    // The fade covers the divider too. Over a uniform surface it must add no dark band.
                    for (x in 0..31) assertTrue(ink(x, 83) <= 1)
                    image.eraseColor(Color.TRANSPARENT)
                    button.draw(Canvas(image))
                    fun alpha(x: Int) = Color.alpha(image.getPixel(if (right) x else 31 - x, 83))
                    assertTrue(alpha(0) < 10 && alpha(15) in 116..130 && alpha(31) > 245)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun firstRevealOfAWiderHomeTabExposesTheClippedEdgeOnlyOnce() {
        for (rtl in listOf(false, true)) for (dark in listOf(false, true)) dashboard(tabs, dark) {
            if (rtl) {
                val info = context.applicationInfo
                info.flags = info.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
                header.layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            // Open directly at 150 CSS px. The header oracle instead resizes an already open dashboard.
            fun layoutHeader() {
                header.measure(MeasureSpec.makeMeasureSpec(225, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(84, MeasureSpec.EXACTLY))
                header.layout(0, 0, 225, 84)
            }
            layoutHeader()
            val scroll = ParityViews.all(header).filterIsInstance<HorizontalScrollView>().single()
            fun button(name: String) = ParityViews.all(header).single { it.contentDescription == name }
            val start = if (rtl) scroll.getChildAt(0).width - scroll.width else 0
            val forward = if (rtl) -1 else 1
            assertEquals(69, scroll.width)
            assertEquals(84, tab(0).width)
            assertEquals("first reveal rtl=$rtl", start + forward * 15, scroll.scrollX)
            assertEquals(if (rtl) 120 else 105, scroll.left + tab(0).left + tab(0).width / 2 - scroll.scrollX)
            assertTrue(button("Next").isShown && button("Previous").isShown)
            button("Previous").performClick()
            assertEquals(start, scroll.scrollX)
            assertFalse(button("Previous").isShown)
            refreshHeader()
            layoutHeader()
            assertEquals("refresh preserves manual scroll", start, scroll.scrollX)
            button("Next").performClick()
            assertEquals(start + forward * 69, scroll.scrollX)
            assertEquals(0, currentViewIndex)
        }
    }

    @Test
    fun rtlOverflowStartsOnTheRightWithNextOnTheLeft() = dashboard(tabs) {
        val info = context.applicationInfo
        info.flags = info.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        header.layoutDirection = View.LAYOUT_DIRECTION_RTL
        // Arabic HA at 150px has a 46px viewport. Web Awesome keeps the 270deg fade
        // on the end button even when that button moves to the physical left.
        measureAt(150)
        val scroll = ParityViews.all(header).filterIsInstance<HorizontalScrollView>().single()
        fun arrow(label: String, edge: Int, tipX: Int, fade: Orientation) {
            val button = ParityViews.all(header).single { it.isShown && it.contentDescription == label }
            assertEquals(edge, button.left)
            val glyph = (button as ViewGroup).getChildAt(0)
            val image = Bitmap.createBitmap(glyph.width, glyph.height, Bitmap.Config.ARGB_8888)
            glyph.draw(Canvas(image))
            assertTrue(Color.alpha(image.getPixel(tipX, 10)) > 128)
            assertEquals(0, Color.alpha(image.getPixel(20 - tipX, 10)))
            assertEquals(fade, (button.background as android.graphics.drawable.GradientDrawable).orientation)
            button.performClick()
        }
        val end = scroll.scrollX
        assertTrue(end > 0)
        arrow("Next", scroll.left, 7, Orientation.RIGHT_LEFT)
        assertEquals(end - 46, scroll.scrollX)
        arrow("Previous", scroll.right - 21, 13, Orientation.LEFT_RIGHT)
        assertEquals(end, scroll.scrollX)
    }

    @Test
    fun overflowChevronsMoveOneViewportWithoutSelectingATab() = dashboard(tabs) {
        measureAt(150)
        val scroll = ParityViews.all(header).filterIsInstance<HorizontalScrollView>().single()
        fun step(label: String) = ParityViews.all(header).single { it.isShown && it.contentDescription == label }.performClick()
        step("Next")
        assertEquals(46, scroll.scrollX)
        step("Previous")
        assertEquals(0, scroll.scrollX)
        assertEquals(0, currentViewIndex)
        navigateToView("4")
        measureAt(150)
        assertFalse(ParityViews.all(header).any { it.isShown && it.contentDescription == "Next" })
    }

    @Test
    fun aDeepLinkRevealsTheSelectedTabAndASubviewHasOnlyItsBackRow() = dashboard(tabs) {
        measureAt(150)
        navigateToView("4")
        measureAt(150)
        val scroll = ParityViews.all(this).filterIsInstance<HorizontalScrollView>().first()
        assertTrue(scroll.scrollX > 0)
        assertTrue(scroll.scrollX + scroll.width >= tab(4).right)
        navigateToView("garage")
        measureAt(150)
        assertEquals(0, contentHost.top)
        assertTrue(label("Garage").isShown)
        assertTrue(goBack())
        measureAt(150)
        assertEquals(56, contentHost.top)
        assertTrue(tab(4).isSelected)
    }

    @Test
    fun subviewOffersBackWhileWaitingForItsFirstState() {
        dashboard("""{"title":"Home"},{"title":"Waiting","path":"waiting","subview":true,
            "cards":[{"type":"tile","entity":"sensor.waiting"}]}""") {
            layoutParams = layoutParams.apply { width = 324 }
            holdFirstBuildForStatesMs = 1_000
            navigateToView("waiting")
            measureAt(324)
            assertFalse(currentViewBuilt)
            assertTrue(label("Waiting").isShown)
            fun hasMenu() = ParityViews.all(contentHost).any { it.isShown && it.contentDescription == "Open dashboard menu" }
            assertTrue(hasMenu())
            val pending = contentHost.getChildAt(0)
            assertFalse(pending.isLayoutRequested)
            hideHeader = true
            assertTrue("rebind the held toolbar at the same width", pending.isLayoutRequested)
            measureAt(324)
            assertFalse("actions hidden during the state wait", hasMenu())
            hideHeader = false
            measureAt(324)
            assertTrue(hasMenu())
            val back = ParityViews.all(this).filterIsInstance<MdiIconView>().single { it.isShown && it.isClickable && it.icon == "mdi:arrow-left" }
            assertTrue(back.performClick())
            measureAt(324)
            assertEquals(0, currentViewIndex)
            assertFalse(back.isShown)
        }
    }

    @Test
    fun headerEvaluatesResolvedFontSizeExpressionsAndKeepsLiteralOverrides() {
        val sizes = mapOf("ha-font-size-scale" to "1.25",
            "ha-font-size-xl" to "calc(20px * var(--ha-font-size-scale))",
            "ha-font-size-m" to "calc(14px * var(--ha-font-size-scale))")
        fun VitroView.applySizes(values: Map<String, String>) {
            setThemes(ThemeCatalog(defaultTheme = "Page", themes = mapOf("Page" to ThemeCatalog.ThemeDefinition(values))))
            measureAt(498)
        }
        dashboard("""{"title":"Hall"}""") {
            applySizes(sizes)
            assertEquals(25f, label("Hall").textSize, 0f)
            applySizes(sizes + ("ha-font-size-xl" to "18px"))
            assertEquals(18f, label("Hall").textSize, 0f)
        }
        dashboard(tabs) {
            applySizes(sizes)
            assertEquals(17.5f, label("Rooms").textSize, 0f)
        }
    }

    @Test
    fun theUserThemeSetsTheToolbarAndSelectionBar() = dashboard(tabs) {
        val colors = mapOf(
            "app-header-background-color" to "#334455", "app-header-text-color" to "#ccddff",
            "app-header-selection-bar-color" to "#ffaa11", "header-height" to "60px",
            "ha-font-weight-medium" to "700",
        )
        setThemes(ThemeCatalog(themes = mapOf("Sea" to ThemeCatalog.ThemeDefinition(colors))))
        setUserTheme("Sea", true)
        measureAt(498)
        assertEquals(60, contentHost.top)
        val toolbar = (contentHost.parent as ViewGroup).getChildAt(0)
        assertEquals(0xff334455.toInt(), (toolbar.background as ColorDrawable).color)
        assertEquals(0xffccddff.toInt(), label("Rooms").currentTextColor)
        assertEquals(700, label("Rooms").typeface.weight)
        val bar = ParityViews.all(tab(0)).single { it.height == 2 }
        assertEquals(0xffffaa11.toInt(), (bar.background as ColorDrawable).color)
        assertEquals(tab(0).width, bar.width)

        val actions = colors + ("wa-font-weight-action" to "400")
        setThemes(ThemeCatalog(themes = mapOf("Sea" to ThemeCatalog.ThemeDefinition(actions))))
        measureAt(498)
        assertEquals(400, label("Rooms").typeface.weight)
    }

    private val cinemaThemes = ThemeCatalog(themes = mapOf(
        "Night" to ThemeCatalog.ThemeDefinition(mapOf(
            "primary-background-color" to "#101020", "app-header-background-color" to "#201040",
            "app-header-text-color" to "#9999ff", "app-header-selection-bar-color" to "#ccaa00",
        )),
        "Day" to ThemeCatalog.ThemeDefinition(mapOf(
            "app-header-background-color" to "#f0f0ff", "app-header-text-color" to "#123456",
            "app-header-selection-bar-color" to "#234567",
        )),
    ))

    @Test
    fun aProfileNameChangeRepaintsTheHeaderWhenEveryViewSetsATheme() = dashboard(
        """{"title":"Living","theme":"Night"},{"title":"Cinema","theme":"Night"}""", dark = false,
    ) {
        setThemes(cinemaThemes.copy(themes = cinemaThemes.themes + mapOf(
            "glass" to cinemaThemes.themes.getValue("Day"), "night" to cinemaThemes.themes.getValue("Night"),
        )))
        setUserTheme("glass", false)
        measureAt(498)
        assertEquals(0xfff0f0ff.toInt(), (header.background as ColorDrawable).color)
        setUserTheme("night", false)
        measureAt(498)
        assertEquals(0xff201040.toInt(), (header.background as ColorDrawable).color)
        assertEquals(0xff9999ff.toInt(), label("Living").currentTextColor)
        assertEquals(0xff101020.toInt(), (background as ColorDrawable).color)
    }

    @Test
    fun viewThemeStopsAtTheViewContainerOnNavigationAndRefresh() = dashboard(
        """{"title":"Living"},{"title":"Cinema","path":"cinema","theme":"Night"}""", dark = false,
    ) {
        setThemes(cinemaThemes)
        setUserTheme("Day", false)
        navigateToView("cinema")
        fun checkToolbar() {
            measureAt(498)
            assertEquals(0xff101020.toInt(), (background as ColorDrawable).color)
            assertEquals(0xfff0f0ff.toInt(), (header.background as ColorDrawable).color)
            assertEquals(0xff123456.toInt(), label("Cinema").currentTextColor)
            val indicator = ParityViews.all(tab(1)).single { it.height == 2 && it.isShown }
            assertEquals(0xff234567.toInt(), (indicator.background as ColorDrawable).color)
        }
        checkToolbar()
        userChanged()
        checkToolbar()
    }

    @Test
    fun backRowFollowsTheUserEvenWhenEveryViewHasItsOwnTheme() = dashboard(
        """{"title":"Living","theme":"Night"},{"title":"Cinema","path":"cinema","theme":"Night","subview":true}""",
        dark = false,
    ) {
        setThemes(cinemaThemes)
        navigateToView("cinema")
        measureAt(498)
        assertEquals(0xffffffff.toInt(), ((label("Cinema").parent as View).background as ColorDrawable).color)
        setUserTheme("Day", false)
        measureAt(498)
        assertEquals(0xff123456.toInt(), label("Cinema").currentTextColor)
        assertEquals(0xfff0f0ff.toInt(), ((label("Cinema").parent as View).background as ColorDrawable).color)
    }

    @Test
    fun refreshingWithoutADashboardHidesAVisibleHeader() = dashboard(tabs) {
        resetForServer()
        // resetForServer clears the header itself. Exercise refresh independently with stale visibility.
        header.visibility = View.VISIBLE
        userChanged()
        assertEquals(View.GONE, header.visibility)
    }

    @Test
    fun headerMockups() {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        for (dark in listOf(false, true)) dashboard(tabs, dark) {
            measureAt(498)
            val image = Bitmap.createBitmap(498, 80, Bitmap.Config.ARGB_8888)
            draw(Canvas(image))
            File(dir, "toolbar-${if (dark) "dark" else "light"}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
