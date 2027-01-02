/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.SidebarColumnsLayout
import dev.glassworks.engine.vitro.ui.SidebarStackLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.islandsIn
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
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
 * Sidebar views (`type: sidebar` and sections views with `sidebar:`) (#5429): both columns prepare ahead in
 * quiet-time slices, hold back web/heavy/conditional cards until open, and reuse the exact prepared view on tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class PreparedSidebarViewsTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val servers = ArrayList<VitroIslandServer>()

    @After fun stop() = servers.forEach { it.stop() }

    private inner class WebPage : Page {
        var closed = false
        override val view = View(activity)
        override fun load(url: String) = Unit
        override fun reload() = Unit
        override fun goBack() = Unit
        override fun restart() = Unit
        override fun post(message: JSONObject) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun close() { closed = true }
    }

    private inner class Host(
        views: List<JSONObject>,
        val width: Int = 1280,
        val height: Int = 800,
        totalMb: Long = 2_048,
        val store: EntityStore = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp A")))
            putLocal(EntityState("sensor.temp", "21", mapOf("friendly_name" to "Temp")))
            putLocal(EntityState("input_boolean.show_side", "off", mapOf("friendly_name" to "Show Side")))
        },
    ) {
        val pages = ArrayList<WebPage>()
        val asked = ArrayList<String>()
        private val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { null }).also { it.ensureStarted(); servers += it }
        val owner = VitroView(activity, store, Color.BLACK)

        init {
            owner.useTestSession(
                testSession(
                    store = store,
                    islandServer = server,
                    openIslandPage = { WebPage().also { pages += it } },
                    callWs = { msg, _ -> asked += msg.optString("type") },
                    callService = { _, _, _, _ -> asked += "service" },
                    fetchHistory = { _, _, _ -> asked += "history" },
                    subscribeTemplate = { _, _ -> asked += "template"; {} },
                    subscribeWs = { msg, _, _ -> asked += msg.optString("type"); {} },
                    subscribeForecast = { _, _, _ -> asked += "forecast"; {} },
                ),
            )
            owner.resourcesList = listOf(LovelaceResource("/local/acme-card.js", "module"))
            owner.onWebView = { _, _ -> asked += "frontend" }
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(totalMb / 2 shl 20, 64L shl 20, totalMb shl 20, false)
            }
            activity.setContentView(owner, FrameLayout.LayoutParams(width, height))
            resize(width, height)
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray(views))), "home")
            resize(width, height)
        }

        fun resize(w: Int, h: Int) {
            owner.layoutParams = FrameLayout.LayoutParams(w, h)
            owner.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, w, h)
        }

        fun webCards() = owner.viewCache.values.sumOf { owner.islandsIn(it).size }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun home(path: String) = JSONObject()
        .put("path", "home").put("title", "Home")
        .put("cards", JSONArray().put(JSONObject().put("type", "button").put("name", "Go")
            .put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "/lovelace/$path"))))

    private fun md(text: String, sidebar: Boolean = false) = JSONObject()
        .put("type", "markdown").put("content", text)
        .apply { if (sidebar) put("view_layout", JSONObject().put("position", "sidebar")) }

    private fun collectTexts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.visibility == View.VISIBLE && !v.text.isNullOrEmpty()) out += v.text.toString()
        if (v is ViewGroup && v.visibility != View.GONE) {
            for (i in 0 until v.childCount) collectTexts(v.getChildAt(i), out)
        }
        return out
    }

    private fun hasDescendant(v: View, clazz: Class<*>): Boolean {
        if (clazz.isInstance(v)) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) if (hasDescendant(v.getChildAt(i), clazz)) return true
        }
        return false
    }

    private inline fun <reified T : View> hasDescendant(v: View): Boolean = hasDescendant(v, T::class.java)

    @Test fun sidebarViewWideAndNarrowPrepareAndOpenSameTree() {
        val sideView = JSONObject().put("path", "side").put("title", "Side").put("type", "sidebar")
            .put("cards", JSONArray().put(md("Main 1")).put(md("Side 1", sidebar = true)).put(md("Main 2")).put(md("Side 2", sidebar = true)))

        for ((width, expectColumns) in listOf(1024 to true, 600 to false)) {
            val host = Host(listOf(home("side"), sideView), width = width, totalMb = 1_024)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

            val prepared = host.owner.viewCache[1]
            assertNotNull("sidebar view at width $width must be prepared", prepared)
            assertTrue(1 in host.owner.viewCache.preparedViews)
            assertFalse(1 in host.owner.viewCache.unfinished)
            assertEquals("zero hidden requests", emptyList<String>(), host.asked)

            host.owner.navigateToView("side")
            host.resize(width, host.height)
            idle(200)
            assertSame("tap at width $width must reuse prepared view", prepared, host.owner.viewCache[1])
            val texts = collectTexts(prepared!!)
            assertTrue("main and side texts present: $texts", listOf("Main 1", "Side 1", "Main 2", "Side 2").all { it in texts })
            if (expectColumns) assertTrue(hasDescendant<SidebarColumnsLayout>(prepared))
            else assertTrue(hasDescendant<SidebarStackLayout>(prepared))
        }
    }

    @Test fun sidebarViewWithWebAndHeavyCardsHoldsThemUntilOpen() {
        val web = JSONObject("""{"type":"custom:acme-card","entity":"light.a","view_layout":{"position":"sidebar"}}""")
        val history = JSONObject("""{"type":"history-graph","entities":["sensor.temp"]}""")
        val sideView = JSONObject().put("path", "side").put("title", "Side").put("type", "sidebar")
            .put("cards", JSONArray().put(md("Main Ready")).put(history).put(md("Side Ready", sidebar = true)).put(web))

        val host = Host(listOf(home("side"), sideView), width = 1024)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("mixed sidebar view must be prepared", prepared)
        assertTrue(1 in host.owner.viewCache.preparedViews)
        assertFalse(1 in host.owner.viewCache.unfinished)
        assertEquals("zero web pages while hidden", 0, host.pages.size)
        assertEquals("zero web cards while hidden", 0, host.webCards())
        assertEquals("zero history/ws while hidden", emptyList<String>(), host.asked)

        host.owner.navigateToView("side")
        host.resize(1024, host.height)
        idle(500)
        assertSame("tap must show prepared mixed sidebar view", prepared, host.owner.viewCache[1])
        assertEquals("web card opens on tap", 1, host.pages.size)
        assertTrue("history graph fetches on tap: ${host.asked}", host.asked.any { it.startsWith("history") })
        val texts = collectTexts(prepared!!)
        assertTrue(texts.contains("Main Ready") && texts.contains("Side Ready"))
    }

    @Test fun sidebarViewRebuildsCleanlyWhenResizedAcrossSplitThreshold() {
        val sideView = JSONObject().put("path", "side").put("title", "Side").put("type", "sidebar")
            .put("cards", JSONArray().put(md("Main 1")).put(md("Side 1", sidebar = true)))
        val host = Host(listOf(home("side"), sideView), width = 1024)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        val prepared = host.owner.viewCache[1]
        assertNotNull(prepared)
        assertTrue(hasDescendant<SidebarColumnsLayout>(prepared!!))

        // Shrink below 760dp before tapping.
        host.resize(600, host.height)
        host.owner.navigateToView("side")
        host.resize(600, host.height)
        idle(200)
        val shown = host.owner.viewCache.getValue(1)
        assertTrue("narrow width must show single-column stack", hasDescendant<SidebarStackLayout>(shown))
        val texts = collectTexts(shown)
        assertTrue("Main 1" in texts && "Side 1" in texts)
    }

    @Test fun sectionsViewWithSidebarWideStackedAndTabbedPrepareAndOpenSameTree() {
        fun sectionsWithSidebar(tabbed: Boolean) = JSONObject().put("path", "sec").put("title", "Sec").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Main Sec 1")))))
            .put("sidebar", JSONObject().apply {
                put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Side Sec 1")))))
                if (tabbed) {
                    put("content_label", "Main")
                    put("sidebar_label", "Side")
                }
            })

        for (case in listOf(Triple(1280, false, "wide"), Triple(480, false, "stacked"), Triple(480, true, "tabbed"))) {
            val (width, tabbed, label) = case
            val host = Host(listOf(home("sec"), sectionsWithSidebar(tabbed)), width = width, totalMb = 1_024)
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

            val prepared = host.owner.viewCache[1]
            assertNotNull("sections+sidebar ($label) must be prepared", prepared)
            assertTrue("$label prepared", 1 in host.owner.viewCache.preparedViews)
            assertFalse("$label finished", 1 in host.owner.viewCache.unfinished)
            assertEquals("$label zero hidden asks", emptyList<String>(), host.asked)

            host.owner.navigateToView("sec")
            host.resize(width, host.height)
            idle(200)
            assertSame("$label tap must reuse prepared view", prepared, host.owner.viewCache[1])
            assertTrue(hasDescendant<SectionsViewLayout>(prepared!!))
            val texts = collectTexts(prepared)
            assertTrue("$label main section shown: $texts", "Main Sec 1" in texts)
            if (!tabbed) assertTrue("$label sidebar shown: $texts", "Side Sec 1" in texts)
        }
    }

    @Test fun sectionsViewWithSidebarMixedWebCardsWaitsUntilOpen() {
        val web = JSONObject("""{"type":"custom:acme-card","entity":"light.a"}""")
        val view = JSONObject().put("path", "sec").put("title", "Sec").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Main Native")).put(web))))
            .put("sidebar", JSONObject().put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Side Native")).put(JSONObject(web.toString()))))))

        val host = Host(listOf(home("sec"), view), width = 1280)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("mixed sections+sidebar must be prepared", prepared)
        assertEquals("zero web pages while hidden", 0, host.pages.size)
        assertEquals("zero web cards while hidden", 0, host.webCards())
        assertEquals("zero asks while hidden", emptyList<String>(), host.asked)

        host.owner.navigateToView("sec")
        host.resize(1280, host.height)
        idle(500)
        assertSame("tap must reuse prepared view", prepared, host.owner.viewCache[1])
        assertEquals("both web cards open on tap", 2, host.pages.size)
        val texts = collectTexts(prepared!!)
        assertTrue("Main Native" in texts && "Side Native" in texts)
    }

    @Test fun sectionsViewWithConditionalSidebarDefersSidebarCardsUntilOpen() {
        val view = JSONObject().put("path", "sec").put("title", "Sec").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Main Always")))))
            .put("sidebar", JSONObject()
                .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.show_side").put("state", "on")))
                .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Hidden Side"))))))

        val host = Host(listOf(home("sec"), view), width = 1280)
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)

        val prepared = host.owner.viewCache[1]
        assertNotNull("sections with conditional sidebar must prepare main section", prepared)
        assertFalse("conditional sidebar card must not be built while hidden", "Hidden Side" in collectTexts(prepared!!))

        host.store.putLocal(EntityState("input_boolean.show_side", "on", mapOf("friendly_name" to "Show Side")))
        host.owner.navigateToView("sec")
        host.resize(1280, host.height)
        idle(300)
        assertSame("tap reuses prepared view", prepared, host.owner.viewCache[1])
        val texts = collectTexts(prepared)
        assertTrue("both main and now-visible sidebar shown: $texts", "Main Always" in texts && "Hidden Side" in texts)
    }

    @Test fun largeSidebarAndTabbedSectionsSplitPlanningIntoPrepSteps() {
        // 100-card type: sidebar view must split slot planning into quiet-time prepSteps (above threshold 40).
        run {
            val cards = JSONArray()
            repeat(70) { i -> cards.put(md("Main $i")) }
            repeat(30) { i -> cards.put(md("Side $i", sidebar = true)) }
            val bigSide = JSONObject().put("path", "big").put("title", "Big").put("type", "sidebar").put("cards", cards)
            val host = Host(listOf(home("big"), bigSide), width = 1024)
            val frames = ArrayDeque<Runnable>()
            host.owner.scheduler.postSlice = { task, _ -> frames.addLast(task); { frames.remove(task) } }
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            while (frames.isNotEmpty() && host.owner.viewCache.unfinished[1] == null) frames.removeFirst().run()
            // After initial buildView, planning must be split into multiple prepSteps rather than one synchronous pass.
            val unfinished = host.owner.viewCache.unfinished[1]
            assertNotNull("100-card sidebar must start as unfinished with prepSteps", unfinished)
            assertTrue("expected >= 6 prepSteps for 100 cards, got ${unfinished!!.prepSteps.size}", unfinished.prepSteps.size >= 6)
            // Tapping mid-prep promotes cleanly and reuses the exact prepared view.
            val prepared = host.owner.viewCache.getValue(1)
            frames.removeFirst().run()
            host.owner.navigateToView("big")
            host.resize(1024, host.height)
            while (frames.isNotEmpty()) frames.removeFirst().run()
            assertSame("tap mid-prep reuses prepared sidebar view", prepared, host.owner.viewCache[1])
            val texts = collectTexts(prepared)
            assertTrue("Main 0" in texts && "Side 0" in texts)
        }

        // 100-card tabbed sections view with sidebar must split both sidebar and main sections into prepSteps.
        run {
            val mainSecs = JSONArray()
            repeat(7) { s ->
                mainSecs.put(JSONObject().put("type", "grid").put("cards", JSONArray((0 until 10).map { k -> md("M$s-$k") })))
            }
            val sideSecs = JSONArray()
            repeat(3) { s ->
                sideSecs.put(JSONObject().put("type", "grid").put("cards", JSONArray((0 until 10).map { k -> md("S$s-$k") })))
            }
            val bigTabbed = JSONObject().put("path", "tab").put("title", "Tab").put("type", "sections")
                .put("sections", mainSecs)
                .put("sidebar", JSONObject().put("sections", sideSecs).put("content_label", "Main").put("sidebar_label", "Side"))
            val host = Host(listOf(home("tab"), bigTabbed), width = 480)
            val frames = ArrayDeque<Runnable>()
            host.owner.scheduler.postSlice = { task, _ -> frames.addLast(task); { frames.remove(task) } }
            idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
            while (frames.isNotEmpty() && host.owner.viewCache.unfinished[1] == null) frames.removeFirst().run()
            val unfinished = host.owner.viewCache.unfinished[1]
            assertNotNull("100-card tabbed sections+sidebar must split into prepSteps", unfinished)
            assertTrue("expected >= 10 prepSteps across sidebar + main sections, got ${unfinished!!.prepSteps.size}", unfinished.prepSteps.size >= 10)
            val prepared = host.owner.viewCache.getValue(1)
            frames.removeFirst().run()
            host.owner.navigateToView("tab")
            host.resize(480, host.height)
            while (frames.isNotEmpty()) frames.removeFirst().run()
            assertSame("tap mid-prep reuses prepared tabbed view", prepared, host.owner.viewCache[1])
            assertTrue("M0-0" in collectTexts(prepared))
        }
    }

    @Test fun preparingTabbedSectionsWithHiddenSidebarPreservesChosenTab() {
        val view = JSONObject().put("path", "sec").put("title", "Sec").put("type", "sections")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Main Body")))))
            .put("sidebar", JSONObject()
                .put("content_label", "Main")
                .put("sidebar_label", "Side")
                .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.show_side").put("state", "on")))
                .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(md("Side Body"))))))

        val host = Host(listOf(home("sec"), view), width = 480)
        val viewKey = host.owner.viewCache.viewKey(host.owner.dashboard!!.views[1])
        // Simulate user previously choosing the sidebar tab.
        host.owner.viewCache.sidebarTabs += viewKey

        // Prepare while input_boolean.show_side is off (sidebar hidden): must NOT clear the user's chosen tab.
        idle(IdleViewPreparer.IDLE_DELAY_MS + 1_000)
        assertNotNull(host.owner.viewCache[1])
        assertTrue("idle prep must not clear user's chosen sidebar tab", viewKey in host.owner.viewCache.sidebarTabs)

        // Sidebar becomes visible before user taps -> user's chosen sidebar tab is still active on open!
        host.store.putLocal(EntityState("input_boolean.show_side", "on", mapOf("friendly_name" to "Show Side")))
        host.owner.navigateToView("sec")
        host.resize(480, host.height)
        idle(200)
        assertTrue("chosen sidebar tab remains set when sidebar returns before open", viewKey in host.owner.viewCache.sidebarTabs)
    }
}
