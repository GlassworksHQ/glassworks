/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.data.SidebarPreferences
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h640dp-mdpi")
class JanuarySidebarTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val metrics = activity.resources.displayMetrics
    private val originalDensity = metrics.density
    private val originalFlags = activity.applicationInfo.flags
    private val originalLocale = HaLocale.current
    private val store = EntityStore()
    private lateinit var owner: VitroView
    private var dashboard = "board"
    private var url: String? = null
    private val visits = mutableListOf<String>()
    private var user = "Sam Rivera"
    private val panels = checkNotNull(HaPanels.parse(JSONObject("""{"success":true,"result":{
        "board":{"title":"Board"},
        "board/lab":{"title":"Lab"},
        "board/lab/logs":{"title":"Logs"},
        "board/storage":{"title":"Storage"},
        "board/private":{"title":"Private","show_in_sidebar":false},
        "board/detail":{"title":"Detail","default_visible":false},
        "other":{"title":"Other"}
    }}"""))).sidebar

    @After fun restore() {
        activity.setContentView(View(activity))
        activity.applicationInfo.flags = originalFlags
        metrics.density = originalDensity
        HaLocale.set(originalLocale, notify = false)
        HaDisplay.reset()
    }

    private fun mount(version: String = "2027.1.0b0", dp: Float = 1f, rtl: Boolean = false) {
        metrics.density = dp
        activity.applicationInfo.flags = originalFlags or ApplicationInfo.FLAG_SUPPORTS_RTL
        HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
        val storage = JSONObject().put("dockedSidebar", JSONObject.quote("docked"))
        owner = VitroView(activity, store, 0).apply {
            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            drawnDashboard = { this@JanuarySidebarTest.dashboard }
            sidebar.panels = { panels }
            useTestSession(testSession(store, haConfig = { JSONObject().put("version", version) },
                haUser = { JSONObject().put("id", "sam").put("name", user).put("is_admin", true) },
                pageUrl = { url }, pageStorage = { storage }, navigate = { visits += it },
                subscribeWs = { msg, callback, _ ->
                    if (msg.optString("key") == "sidebar") {
                        callback(JSONObject("""{"value":{"hiddenPanels":["board/storage"]}}"""))
                    }
                    val stop: () -> Unit = {}
                    stop
                }))
            setThemes(ThemeCatalog(haVersion = version))
            applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        }
        activity.setContentView(owner)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[
            {"title":"Kitchen","path":"kitchen","cards":[]},
            {"title":"Lab","path":"lab","cards":[{"type":"tile","entity":"sensor.hall"}]},
            {"title":"Outdoors","path":"laboratory","cards":[]}
        ]}""")), null)
        layout()
    }

    private fun layout() {
        idleMainLooper()
        fun exact(css: Int) = View.MeasureSpec.makeMeasureSpec((css * metrics.density).roundToInt(), View.MeasureSpec.EXACTLY)
        owner.measure(exact(960), exact(640))
        owner.layout(0, 0, owner.measuredWidth, owner.measuredHeight)
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun row(path: String) = all(owner.sidebar).single { it.tag == path }
    private fun selected(vararg path: String) {
        assertEquals(path.toList(), all(owner.sidebar).filter { it.tag is String && it.isSelected }.map { it.tag }.toList())
    }

    @Test fun onlyWholeSegmentsWinAndBackReusesTheSameRows() {
        mount()
        selected("board")
        val lab = row("board/lab")
        lab.performClick()
        assertEquals(listOf("/board/lab"), visits)
        assertTrue(owner.navigateToView("lab"))
        layout()
        selected("board/lab")
        assertTrue(owner.navigateToView("laboratory"))
        layout()
        selected("board")
        assertTrue(owner.goBack())
        layout()
        selected("board/lab")
        assertSame(lab, row("board/lab"))
        for ((root, expected) in listOf("board/lab/logs" to "board/lab/logs", "other" to "other",
            "board/lab/missing" to "board/lab", "board/private" to "board", "board/detail" to "board",
            "board/storage" to "board", "board/unlisted" to "board")) {
            dashboard = root
            owner.sidebar.selectionChanged()
            selected(expected)
        }
        dashboard = "missing/child"
        owner.sidebar.selectionChanged()
        selected()
        assertTrue(all(owner.sidebar).none { it.tag in listOf("board/storage", "board/detail", "board/private") })
    }

    /** A row below a view's own path: the page's address says it, as the view alone would light its parent. */
    @Test fun theDeepestRowOfTheAddressIsSelectedUntilTheViewChanges() {
        mount()
        fun open(path: String, view: String) {
            url = "http://homeassistant.local:8123/$path"
            assertTrue(owner.navigateToView(view))
            layout()
        }
        open("board/lab/logs?kiosk=1#top", "lab")
        selected("board/lab/logs")
        open("board/lab", "lab")
        selected("board/lab")
        open("board/lab/logs/today", "lab")
        selected("board/lab/logs")
        // A tab tap picks the view before the address follows it.
        assertTrue(owner.navigateToView("laboratory"))
        layout()
        selected("board")
    }

    @Test fun aNestedPathIsAPanelOnlyOnTheSameHomeAssistant() {
        for (path in listOf("a", "a/b", "a/b-c/d")) assertEquals(path, SidebarPanel.of(path, JSONObject())?.path)
        for (path in listOf("/host/path", "a//b", "a/", "a/..", "a/%2e.", "a/b%2fc", "a/b%5Cc", "a/b?q", "a/b#fragment")) {
            assertNull(path, SidebarPanel.of(path, JSONObject()))
        }
    }

    /** A guard: these were ignored before 2027.1 too. */
    @Test fun guardOldSidebarSettingsThatAreNoListsAreIgnored() {
        for (bad in listOf("{", "null", "{}", "false", "42", "\"not a list\"")) {
            val prefs = SidebarPreferences.read(null, null, null,
                JSONObject().put("sidebarHiddenPanels", bad).put("sidebarPanelOrder", bad))
            assertTrue(prefs.order.isEmpty() && prefs.hidden.isEmpty())
        }
    }

    @Test fun profileStartsBesideTheOtherLabelsAndTheOldReleasesKeepTheirGap() {
        for (rtl in listOf(false, true)) for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            user = (if (rtl) "שם ארוך במיוחד " else "A long profile name ").repeat(4)
            for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0", "2027.1.0")) {
                mount(version, dp, rtl)
                fun label(path: String, text: String) = all(row(path)).filterIsInstance<TextView>().single { it.text.toString() == text }
                fun start(path: String, text: String): Int {
                    val label = label(path, text)
                    assertTrue(label.width > 0 && label.right <= row(path).width)
                    return if (rtl) row(path).width - label.right else label.left
                }
                val delta = start("profile", user) - start("board", "Board")
                val january = version.startsWith("2027")
                // A 40 px avatar 4 px in, then 32 px 8 px in from 2026.11, each with 16 px after it.
                val old = if (version.startsWith("2026.10")) 64 else 60
                assertEquals(if (january) 0 else (old * dp).roundToInt() - (56 * dp).roundToInt(), delta)
                // Every supported release lists it; only its highlight is new.
                row("board/lab")
                assertEquals(user, row("profile").contentDescription)
            }
        }
    }

    @Test fun updateBadgesLeaveTheSelectedTabAndAnUnrelatedSensorLeavesFocusAlone() {
        store.putLocal(EntityState("sensor.hall", "7", emptyMap()))
        mount()
        owner.navigateToView("lab")
        layout()
        fun tab() = all(owner).first { it.tag == 1 && it.isClickable }
        fun badge(name: String) {
            layout()
            assertEquals(name, row("config").contentDescription)
            assertTrue(tab().isSelected)
            selected("board/lab")
        }
        badge("Settings")
        store.putLocal(EntityState("update.skipped", "off", mapOf("skipped_version" to "2", "supported_features" to 1)))
        store.putLocal(EntityState("update.empty", "unavailable", mapOf("supported_features" to 1)))
        store.putLocal(EntityState("update.info", "on", mapOf("supported_features" to 2)))
        badge("Settings")
        store.putLocal(EntityState("update.ready", "on", mapOf("supported_features" to 5)))
        badge("Settings, 1")
        val selectedTab = tab()
        val before = row("board/lab")
        assertTrue(before.requestFocusFromTouch())
        store.putLocal(EntityState("sensor.hall", "8", emptyMap()))
        badge("Settings, 1")
        assertSame(before, owner.findFocus())
        assertSame(selectedTab, tab())
        assertTrue(all(owner).filterIsInstance<TextView>().any { it.text.toString() == "8" })
        store.putLocal(EntityState("update.ready", "unavailable", mapOf("supported_features" to 5)))
        badge("Settings")
        owner.applyKiosk(JSONObject().put("hideSidebar", true))
        layout()
        assertFalse(owner.sidebar.isShown)
    }
}
