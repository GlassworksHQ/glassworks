/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.closeNativePanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Verifies in-place sidebar highlight moves (#4868), in-place dock expand/collapse & settle (#4784 PR A),
 * pixel-for-pixel parity with full rebuilds across light/dark, LTR/RTL, collapsed/expanded, and densities,
 * full-rebuild triggers for every non-selection input, accessibility/keyboard focus preservation, cached
 * problems count, and slow first-frame slide clock restart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h640dp-mdpi")
class SidebarReuseTest {
    private val ref = JSONObject(File("src/test/resources/dev/glassworks/engine/vitro/dashboard-sidebar.json").readText())
    private val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", ref.get("panels")))).sidebar
    private val savedLocale = HaLocale.current

    @Before
    fun setUp() {
        HaText.reset()
        HaDisplay.reset()
        HaLocale.reset()
    }

    @After
    fun tearDown() {
        HaText.reset()
        HaDisplay.reset()
        HaLocale.set(savedLocale, notify = false)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun layout(owner: VitroView, widthPx: Int, heightPx: Int, idle: Boolean = true) {
        if (idle) ShadowLooper.idleMainLooper()
        owner.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(heightPx, MeasureSpec.EXACTLY))
        owner.layout(0, 0, widthPx, heightPx)
    }

    private fun renderSidebarBitmap(owner: VitroView): Bitmap {
        val sb = owner.sidebar
        val bmp = Bitmap.createBitmap(sb.width.coerceAtLeast(1), sb.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        sb.draw(Canvas(bmp))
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
        for (y in 0 until h) {
            expected.getPixels(rowA, 0, w, 0, y, w, 1)
            actual.getPixels(rowB, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (rowA[x] != rowB[x]) {
                    if (diffs == 0) {
                        first = "first diff at ($x,$y): expected=#${Integer.toHexString(rowA[x])} actual=#${Integer.toHexString(rowB[x])}"
                    }
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                    diffs++
                }
            }
        }
        assertEquals("$label must match full rebuild pixel-for-pixel ($first bbox=[$minX..$maxX,$minY..$maxY])", 0, diffs)
    }

    private fun buildOwner(
        activity: Activity,
        dark: Boolean,
        rtl: Boolean,
        density: Float,
        dock: String = "docked",
        selectedPath: () -> String = { "home" },
        panelList: () -> List<SidebarPanel> = { panels },
        userProvider: () -> JSONObject = { JSONObject("""{"id":"sam","name":"Sam Rivera","is_admin":true}""") },
        appRowList: () -> List<SidebarRow> = { emptyList() },
        notices: Int = 2,
        repairs: Int = 1,
        store: EntityStore = EntityStore(),
    ): VitroView {
        val res = activity.resources
        val dm = res.displayMetrics
        dm.density = density
        dm.scaledDensity = density * res.configuration.fontScale
        dm.densityDpi = (density * 160f).toInt()
        if (rtl) {
            activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        }
        val storage = JSONObject().put("dockedSidebar", JSONObject.quote(dock))
        val vv = VitroView(activity, store, 0).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            darkMode = dark
            drawnDashboard = selectedPath
            sidebar.panels = panelList
            sidebar.appRows = appRowList
            useTestSession(testSession(
                store = store,
                haUser = userProvider,
                pageStorage = { JSONObject(storage.toString()) },
                subscribeWs = { msg, cb, _ ->
                    if (msg.optString("key") == "sidebar") cb(JSONObject().put("value", JSONObject.NULL))
                    val stop: () -> Unit = {}
                    stop
                },
                subscribeWsFresh = { _, cb, _ ->
                    val map = JSONObject()
                    repeat(notices) { i -> map.put("n$i", JSONObject()) }
                    cb(JSONObject().put("type", "current").put("notifications", map), true)
                    val stop: () -> Unit = {}
                    stop
                },
                callWs = { msg, done ->
                    if (msg.optString("type") == "repairs/list_issues") {
                        val issues = org.json.JSONArray()
                        repeat(repairs) { issues.put(JSONObject().put("ignored", false)) }
                        done(true, JSONObject().put("issues", issues), null)
                    }
                },
            ))
            applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        }
        activity.setContentView(vv)
        return vv
    }

    @Test
    fun dashboardSwitchAndNativePanelSwitchReuseSidebarViewsAndMoveSelectionInPlace() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            var current = "home"
            val owner = buildOwner(ctrl.get(), dark = true, rtl = false, density = 1f, selectedPath = { current })
            val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"One","cards":[]},{"title":"Two","cards":[]}]}"""))
            owner.setDashboard(dash, null)
            layout(owner, 960, 640)

            val panelBefore = requireNotNull(owner.sidebar.panelView)
            val homeRow = all(owner.sidebar).single { it.tag == "home" }
            val energyRow = all(owner.sidebar).single { it.tag == "energy" }
            val configRow = all(owner.sidebar).single { it.tag == "config" }
            val profileRow = all(owner.sidebar).single { it.tag == "profile" }
            val historyRow = all(owner.sidebar).single { it.tag == "history" }
            assertTrue(homeRow.isSelected)
            assertFalse(energyRow.isSelected)

            // Dashboard switch via renderView / selectionChanged reuses exact panelView and row instances.
            current = "energy"
            owner.sidebar.selectionChanged()
            layout(owner, 960, 640)
            assertSame("dashboard switch must reuse panelView", panelBefore, owner.sidebar.panelView)
            assertSame("row views must be reused", energyRow, all(owner.sidebar).single { it.tag == "energy" })
            assertFalse(homeRow.isSelected)
            assertTrue(energyRow.isSelected)
            assertEquals(null, homeRow.background)
            assertTrue(energyRow.background != null)
            assertFalse(homeRow.createAccessibilityNodeInfo().isSelected)
            assertTrue(energyRow.createAccessibilityNodeInfo().isSelected)

            // Switch to config (badge row) and profile (avatar row without MdiIconView).
            current = "config"
            owner.sidebar.selectionChanged()
            assertSame(panelBefore, owner.sidebar.panelView)
            assertTrue(configRow.isSelected)
            assertEquals("Settings, 1", configRow.contentDescription)

            current = "profile"
            owner.sidebar.selectionChanged()
            assertSame(panelBefore, owner.sidebar.panelView)
            assertFalse(configRow.isSelected)
            assertTrue(profileRow.isSelected)

            // Native panel open + close reuses sidebar views and tracks History highlight.
            assertTrue(owner.showRecorderPanel(
                "https://homeassistant.local/history", 1_700_000_000_000L, {}, {}, {},
                query = HistoryQuery.of("https://homeassistant.local/history", 1_700_000_000_000L),
            ))
            layout(owner, 960, 640)
            assertSame("opening native panel must reuse panelView", panelBefore, owner.sidebar.panelView)
            assertTrue(historyRow.isSelected)
            assertFalse(profileRow.isSelected)

            assertTrue(owner.closeNativePanel())
            layout(owner, 960, 640)
            assertSame("closing native panel must reuse panelView", panelBefore, owner.sidebar.panelView)
            assertFalse(historyRow.isSelected)
            assertTrue(profileRow.isSelected)
        }
    }

    @Test
    fun dockToggleCollapseAndExpandReuseSidebarViewsAndPreserveFocus() {
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val savedScale = scale.reader
        scale.reader = { 1f }
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                var current = "home"
                val appRows = listOf(SidebarRow("settings", "Glassworks", "M2,2H22V22H2Z") {})
                val owner = buildOwner(
                    ctrl.get(), dark = true, rtl = false, density = 1f,
                    selectedPath = { current }, appRowList = { appRows },
                )
                layout(owner, 960, 640)
                val panelView = requireNotNull(owner.sidebar.panelView)
                val toggleBtn = all(owner.sidebar).single { it.tag == HeaderAction.SIDEBAR }
                val homeRow = all(owner.sidebar).single { it.tag == "home" }
                assertTrue(toggleBtn.requestFocus())
                assertTrue(toggleBtn.isFocused)

                // Collapse: frame 0 + animation + settle must keep exact same panelView, rows, and focus.
                owner.sidebar.toggle()
                layout(owner, 960, 640, idle = false)
                assertSame("collapse frame 0 must reuse panelView", panelView, owner.sidebar.panelView)
                requireNotNull(owner.sidebar.motion.animator).end()
                layout(owner, 960, 640, idle = false)
                assertSame("collapse settle must reuse panelView", panelView, owner.sidebar.panelView)
                assertSame("toggle button reused and stays focused", toggleBtn, all(owner.sidebar).single { it.tag == HeaderAction.SIDEBAR })
                assertTrue("focus stays on toggle button after collapse settle", toggleBtn.isFocused)
                assertEquals(56, owner.sidebar.inset)
                // While collapsed, notifications row has only its badge TextView (label detached, matching fresh build).
                val notifRow = all(owner.sidebar).single { it.tag == "notifications" }
                assertEquals(1, all(notifRow).filterIsInstance<TextView>().count())

                // Change selection while collapsed, then expand again: reused labels must carry updated selection color.
                current = "energy"
                owner.sidebar.selectionChanged()
                assertSame(panelView, owner.sidebar.panelView)
                assertFalse(homeRow.isSelected)
                assertTrue(all(owner.sidebar).single { it.tag == "energy" }.isSelected)

                owner.sidebar.toggle()
                layout(owner, 960, 640, idle = false)
                assertSame("expand frame 0 must reuse panelView", panelView, owner.sidebar.panelView)
                requireNotNull(owner.sidebar.motion.animator).end()
                layout(owner, 960, 640, idle = false)
                assertSame("expand settle must reuse panelView", panelView, owner.sidebar.panelView)
                assertEquals(256, owner.sidebar.inset)
                assertTrue("focus stays on toggle button after expand settle", toggleBtn.isFocused)
                val energyLabel = all(all(owner.sidebar).single { it.tag == "energy" }).filterIsInstance<TextView>().single()
                assertEquals(1f, energyLabel.alpha, 0.001f)
            }
        } finally {
            scale.reader = savedScale
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inPlaceHighlightAndTogglePixelsMatchFullRebuildAcrossLightDarkRtlAndDensities() {
        val densities = listOf(0.75f, 1f, 1.5f, 2f, 2.625f, 3f)
        val appRows = listOf(SidebarRow("settings", "Glassworks", "M2,2H22V22H2Z") {})
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val savedScale = scale.reader
        scale.reader = { 0f } // Instant toggle so we compare settled pixels cleanly.
        try {
            for (density in densities) {
                val widthPx = (960f * density).toInt()
                val heightPx = (640f * density).toInt()
                for (dark in listOf(false, true)) {
                    for (rtl in listOf(false, true)) {
                        val tag = "d=$density dark=$dark rtl=$rtl"
                        // 1. Expanded: switch home -> work -> profile -> config in place vs fresh full rebuild at config.
                        lateinit var inPlaceExpanded: Bitmap
                        lateinit var freshExpanded: Bitmap
                        lateinit var inPlaceCollapsed: Bitmap
                        lateinit var freshCollapsed: Bitmap
                        lateinit var inPlaceReexpanded: Bitmap
                        lateinit var freshReexpanded: Bitmap

                        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                            var current = "home"
                            val owner = buildOwner(
                                ctrl.get(), dark = dark, rtl = rtl, density = density, dock = "docked",
                                selectedPath = { current }, appRowList = { appRows },
                            )
                            layout(owner, widthPx, heightPx)
                            val reused = requireNotNull(owner.sidebar.panelView)

                            current = "energy"
                            owner.sidebar.selectionChanged()
                            current = "profile"
                            owner.sidebar.selectionChanged()
                            current = "config"
                            owner.sidebar.selectionChanged()
                            layout(owner, widthPx, heightPx, idle = false)
                            assertSame("$tag expanded highlight reused", reused, owner.sidebar.panelView)
                            inPlaceExpanded = renderSidebarBitmap(owner)

                            // Collapse in place from expanded -> rail.
                            owner.sidebar.toggle()
                            layout(owner, widthPx, heightPx, idle = false)
                            assertSame("$tag collapse reused", reused, owner.sidebar.panelView)
                            inPlaceCollapsed = renderSidebarBitmap(owner)

                            // Switch selection while collapsed, then re-expand in place.
                            current = "history"
                            owner.sidebar.selectionChanged()
                            owner.sidebar.toggle()
                            layout(owner, widthPx, heightPx, idle = false)
                            assertSame("$tag re-expand reused", reused, owner.sidebar.panelView)
                            inPlaceReexpanded = renderSidebarBitmap(owner)
                        }

                        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                            val owner = buildOwner(
                                ctrl.get(), dark = dark, rtl = rtl, density = density, dock = "docked",
                                selectedPath = { "config" }, appRowList = { appRows },
                            )
                            layout(owner, widthPx, heightPx)
                            freshExpanded = renderSidebarBitmap(owner)
                        }
                        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                            val owner = buildOwner(
                                ctrl.get(), dark = dark, rtl = rtl, density = density, dock = "auto",
                                selectedPath = { "config" }, appRowList = { appRows },
                            )
                            layout(owner, widthPx, heightPx)
                            freshCollapsed = renderSidebarBitmap(owner)
                        }
                        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                            val owner = buildOwner(
                                ctrl.get(), dark = dark, rtl = rtl, density = density, dock = "docked",
                                selectedPath = { "history" }, appRowList = { appRows },
                            )
                            layout(owner, widthPx, heightPx)
                            freshReexpanded = renderSidebarBitmap(owner)
                        }

                        try {
                            assertBitmapsIdentical("$tag expanded select", freshExpanded, inPlaceExpanded)
                            assertBitmapsIdentical("$tag collapsed toggle", freshCollapsed, inPlaceCollapsed)
                            assertBitmapsIdentical("$tag re-expanded after collapsed select", freshReexpanded, inPlaceReexpanded)
                        } finally {
                            inPlaceExpanded.recycle(); freshExpanded.recycle()
                            inPlaceCollapsed.recycle(); freshCollapsed.recycle()
                            inPlaceReexpanded.recycle(); freshReexpanded.recycle()
                        }
                    }
                }
            }
        } finally {
            scale.reader = savedScale
        }
    }

    @Test
    fun everyNonSelectionInputChangeForcesAFullRebuild() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val store = EntityStore()
            store.putLocal(EntityState("person.sam", "home", mapOf("user_id" to "sam", "entity_picture" to "/local/a.jpg")))
            var currentPanels = panels
            var currentUser = JSONObject("""{"id":"sam","name":"Sam","is_admin":true}""")
            var currentAppRows = listOf(SidebarRow("settings", "Glassworks", "M2,2H22V22H2Z") {})
            lateinit var notifyCb: (JSONObject, Boolean) -> Unit
            lateinit var sidebarPrefsCb: (JSONObject) -> Unit

            val owner = VitroView(ctrl.get(), store, 0).apply {
                darkMode = false
                drawnDashboard = { "home" }
                sidebar.panels = { currentPanels }
                sidebar.appRows = { currentAppRows }
                useTestSession(testSession(
                    store = store,
                    haUser = { currentUser },
                    pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") },
                    subscribeWs = { msg, cb, _ ->
                        if (msg.optString("key") == "sidebar") {
                            sidebarPrefsCb = cb
                            cb(JSONObject().put("value", JSONObject.NULL))
                        }
                        val stop: () -> Unit = {}
                        stop
                    },
                    subscribeWsFresh = { _, cb, _ ->
                        notifyCb = cb
                        cb(JSONObject("""{"type":"current","notifications":{}}"""), true)
                        val stop: () -> Unit = {}
                        stop
                    },
                ))
                applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
            }
            ctrl.get().setContentView(owner)
            layout(owner, 960, 640)

            fun expectRebuild(reason: String, mutate: () -> Unit) {
                val before = requireNotNull(owner.sidebar.panelView)
                mutate()
                owner.sidebar.selectionChanged()
                layout(owner, 960, 640)
                val after = requireNotNull(owner.sidebar.panelView)
                assertNotSame("$reason must force a full rebuild", before, after)
            }

            // 1. Panel list / name change
            expectRebuild("panel name change") {
                currentPanels = panels.map { if (it.path == "energy") it.copy(title = "Power") else it }
            }
            // 2. Panel order & hidden rows via SidebarPreferences
            expectRebuild("panel order/hidden change") {
                sidebarPrefsCb(JSONObject("""{"value":{"panelOrder":["history","work"],"hiddenPanels":["map"]}}"""))
                ShadowLooper.idleMainLooper()
            }
            // 3. Notifications badge count
            expectRebuild("notification badge change") {
                notifyCb(JSONObject("""{"type":"added","notifications":{"n1":{}}}"""), false)
                ShadowLooper.idleMainLooper()
            }
            // 4. Problems badge via update.* entity state (cached count)
            expectRebuild("update problems badge change") {
                store.putLocal(EntityState("update.core", "on", mapOf("supported_features" to 1)))
                ShadowLooper.idleMainLooper()
            }
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Settings, 1" })
            // 5. User name change
            expectRebuild("user name change") {
                currentUser = JSONObject("""{"id":"sam","name":"Samuel","is_admin":true}""")
            }
            // 6. Person avatar picture change
            expectRebuild("person avatar picture change") {
                store.putLocal(EntityState("person.sam", "home", mapOf("user_id" to "sam", "entity_picture" to "/local/b.jpg")))
                ShadowLooper.idleMainLooper()
            }
            // 7. Admin access change
            expectRebuild("admin role change") {
                currentUser = JSONObject("""{"id":"sam","name":"Samuel","is_admin":false}""")
            }
            // 8. Dark mode change
            expectRebuild("dark mode change") {
                owner.darkMode = true
            }
            // 9. Theme change
            expectRebuild("theme change") {
                owner.setThemes(ThemeCatalog(themes = mapOf("Ocean" to ThemeCatalog.ThemeDefinition(mapOf("sidebar-background-color" to "#102030")))))
                owner.setUserTheme("Ocean", true)
            }
            // 10. Language / HaText change
            expectRebuild("HaText language change") {
                HaText.install("de", mapOf("ui.notification_drawer.title" to "Benachrichtigungen"))
            }
            // 11. Locale collation change (even without HaText change)
            expectRebuild("HaLocale language change") {
                HaLocale.set(FrontendLocale(language = "sv"), notify = false)
            }
            // 12. Text size / fontScale change
            expectRebuild("fontScale change") {
                val cfg = Configuration(ctrl.get().resources.configuration).apply { fontScale = 1.25f }
                @Suppress("DEPRECATION")
                ctrl.get().resources.updateConfiguration(cfg, ctrl.get().resources.displayMetrics)
            }
            // 13. Layout direction (LTR -> RTL)
            expectRebuild("layoutDirection RTL change") {
                ctrl.get().applicationInfo.flags =
                    ctrl.get().applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
                owner.layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            // 14. App rows change
            expectRebuild("appRows change") {
                currentAppRows = listOf(SidebarRow("settings", "Settings", "M2,2H22V22H2Z") {})
            }
            // 15. Drawer mode switch (wide -> narrow)
            val beforeDrawer = requireNotNull(owner.sidebar.panelView)
            layout(owner, 324, 640)
            owner.sidebar.toggle()
            layout(owner, 324, 640)
            assertNotSame("dock -> drawer transition must rebuild", beforeDrawer, owner.sidebar.panelView)
        }
    }

    @Test
    fun cachedProblemsCountTracksUpdatesAndRegistryAndIgnoresUnrelatedUpdateAttributes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val store = EntityStore()
            val owner = buildOwner(ctrl.get(), dark = true, rtl = false, density = 1f, repairs = 0, store = store)
            layout(owner, 960, 640)
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Settings" })

            // Turning on an installable update increments Settings badge to 1.
            store.putLocal(EntityState("update.ha", "on", mapOf("supported_features" to 1, "in_progress" to false)))
            layout(owner, 960, 640)
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Settings, 1" })

            // Unrelated attribute churn on the same active update does NOT change count or trigger a rebuild.
            val panelSteady = requireNotNull(owner.sidebar.panelView)
            store.putLocal(EntityState("update.ha", "on", mapOf("supported_features" to 1, "in_progress" to true)))
            layout(owner, 960, 640)
            assertSame("unchanged problems count must not rebuild sidebar", panelSteady, owner.sidebar.panelView)

            // Hiding the update in HaDisplay registry drops Settings badge back to 0.
            HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"update.ha","hb":true}]}"""))
            store.renotifyAll()
            layout(owner, 960, 640)
            assertTrue(all(owner.sidebar).any { it.contentDescription == "Settings" })
        }
    }

    @Test
    fun slowFirstFrameRestartsSlideClockOnceForBothPartialAndOverDurationStalls() {
        val scale = dev.glassworks.engine.vitro.cards.AnimatorScale
        val savedScale = scale.reader
        scale.reader = { 1f }
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
                val owner = buildOwner(ctrl.get(), dark = true, rtl = false, density = 1f)
                layout(owner, 960, 640)
                var nowMs = 1_000L
                owner.sidebar.motion.uptimeMs = { nowMs }

                // Case 1: 120 ms stall on frame 0 (< 250 ms) restarts clock at 0 ms so the slide doesn't jump ahead.
                owner.sidebar.toggle()
                layout(owner, 960, 640, idle = false)
                val anim1 = requireNotNull(owner.sidebar.motion.animator)
                nowMs += 120L
                anim1.currentPlayTime = 120L
                assertEquals("clock re-anchored to 0 after 120 ms frame-0 stall", 0L, anim1.currentPlayTime)
                // Subsequent tick advances normally (restart happens at most once).
                nowMs += 125L
                anim1.currentPlayTime = 125L
                assertEquals(125L, anim1.currentPlayTime)
                anim1.end()
                layout(owner, 960, 640, idle = false)
                assertEquals(56, owner.sidebar.inset)

                // Case 2: 350 ms stall on frame 0 (>= 330 ms expand duration) replaces with a fresh running clock instead of settling immediately.
                owner.sidebar.toggle()
                layout(owner, 960, 640, idle = false)
                val anim2 = requireNotNull(owner.sidebar.motion.animator)
                nowMs += 350L
                anim2.currentPlayTime = anim2.duration
                val restarted = requireNotNull(owner.sidebar.motion.animator)
                assertNotSame("over-duration frame-0 stall must start a fresh clock", anim2, restarted)
                assertTrue(owner.sidebar.motion.running)
                restarted.end()
                layout(owner, 960, 640, idle = false)
                assertEquals(256, owner.sidebar.inset)
            }
        } finally {
            scale.reader = savedScale
        }
    }
}
