/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.BubbleFallback
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.IslandBudget
import dev.glassworks.engine.vitro.compat.IslandFrontend
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.model.LovelaceResourceList
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.HeaderActions
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cardFailedInIsland
import dev.glassworks.engine.vitro.ui.headerBackground
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What Vitro can't draw goes to Home Assistant's own frontend, never to an empty page, an empty island or a wrong
 * row ([WebFallback]): strategy dashboards, views and sections, built-in cards with no native renderer, and the
 * special `entities` rows Vitro doesn't draw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WebFallbackTest {
    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    /** The picture loads a test starts are all back before the next test: one in flight lands in its looper (D28). */
    private val pendingImagesBefore = dev.glassworks.engine.vitro.ui.VitroCardContext.pendingImageLoads.get()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        IslandFrontend.clear()
    }

    @After fun tearDown() {
        // The servers and clients close whether or not the picture loads came back (that failure still fails the test).
        try {
            awaitImageLoads(pendingImagesBefore)
        } finally {
            IslandFrontend.clear()
            engines.forEach { runCatching { it.islandServer.stop() } }
            opened.forEach { page ->
                runCatching {
                    val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                    (f.get(page) as? HaDashboardClient)?.close()
                }
            }
            server.shutdown()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun page(panel: EngineSettings = settings, parity: Boolean = false): Page {
        val engine = VitroEngine(
            fallback = fallback, settings = { panel }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        ).also { engines += it }
        if (parity) engine.logParityScreens = true
        return engine.open(activity, host, Color.BLACK).also {
            opened += it
            vitroView(it).hideHeader = false
            activity.setContentView(it.view)
            idle()
        }
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** The page's own fallback (opened with the page's background); islands open theirs transparent. */
    private fun pageFallback(): RecordingPage? = fallback.opens.indexOfFirst { it.background == Color.BLACK }.takeIf { it >= 0 }?.let { fallback.pages[it] }
    private fun pageFallbackHost() = fallback.opens.single { it.background == Color.BLACK }.host
    private fun islandOpens() = fallback.opens.count { it.background == Color.TRANSPARENT }

    private fun views(vararg views: String) = JSONObject("""{"views": [${views.joinToString(",")}]}""")

    private val living = """{"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""

    private fun openSidebarDashboard(): Page {
        server.dashboardConfig = views(living)
        val page = page()
        val vv = vitroView(page)
        vv.applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        page.load("$base/wall-test/living")
        awaitMain("native dashboard") { host.messages("ready").isNotEmpty() }
        return page
    }

    @Test fun sidebarEntitySubscriptionsOutliveTheDashboardConfig() {
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"person.sam"},{"ei":"update.bridge"}]}""")
        val page = openSidebarDashboard()
        fun followed(): Set<String> {
            val stopped = server.commands("unsubscribe_events").map { it.getInt("subscription") }
            return server.commands("subscribe_entities").filter { it.getInt("id") !in stopped }.flatMap { msg ->
                val ids = msg.optJSONArray("entity_ids") ?: return@flatMap emptyList<String>()
                (0 until ids.length()).map { ids.getString(it) }
            }.toSet()
        }
        val sidebar = setOf("person.sam", "update.bridge")
        awaitMain("sidebar follows the profile and updates") {
            shadowOf(Looper.getMainLooper()).idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            followed().containsAll(sidebar)
        }
        server.dashboardConfigs = mapOf("admin-only" to views(living.replace("light.lounge_lamp", "light.desk")))
        page.load("$base/admin-only/living")
        awaitMain("another dashboard") { "light.desk" in followed() }
        assertTrue("active subscriptions after the switch: ${followed()}", followed().containsAll(sidebar))
    }

    @Test fun sidebarTracksAPanelRenameWithoutReopening() {
        server.panelTitles = mapOf("wall-test" to "Family")
        val vv = vitroView(openSidebarDashboard())
        vv.header.invokeAction(HeaderAction.SIDEBAR)
        fun row(name: String) = treeOf(vv.sidebar).any { it.isShown && it.contentDescription == name }
        awaitMain("original panel") { row("Family") && server.eventSubscriptionId("panels_updated") != null }
        server.panelTitles = mapOf("wall-test" to "Upstairs")
        server.pushPanelsUpdated()
        awaitMain("panel renamed while open") { row("Upstairs") }
        assertFalse(row("Family"))
    }

    @Test fun sidebarSendsACustomPanelStraightToHa() {
        server.otherPanels = mapOf("office-tools" to "iframe")
        server.panelTitles = mapOf("office-tools" to "Office tools")
        val vv = vitroView(openSidebarDashboard())
        vv.header.invokeAction(HeaderAction.SIDEBAR)
        awaitMain("iframe panel") { treeOf(vv.sidebar).any { it.contentDescription == "Office tools" } }
        val requests = server.commands("lovelace/config").size
        treeOf(vv.sidebar).single { it.contentDescription == "Office tools" }.performClick()
        awaitMain("HA draws the panel") { pageFallback()?.loads?.lastOrNull() == "$base/office-tools" }
        assertEquals(requests, server.commands("lovelace/config").size)
    }

    @Test fun sidebarAcceptsTheFinalDockReportAfterBack() {
        val page = openSidebarDashboard()
        val vv = vitroView(page)
        page.load("$base/config")
        awaitMain("web settings") { pageFallback()?.loads?.lastOrNull() == "$base/config" }
        val frontend = pageFallbackHost()
        val port = object : PagePort {
            override val url = "$base/config"
            override val topLevel = true
            override fun post(message: JSONObject) = Unit
        }
        frontend.onConnect(port)
        page.goBack()
        awaitMain("native dashboard again") { vv.isShown && vv.currentViewBuilt }
        val storage = JSONObject().put("dockedSidebar", JSONObject.quote("auto"))
        frontend.onPortMessage(port, JSONObject().put("type", "pageStorage").put("json", storage.toString()))
        vv.sidebar.prepare(vv.px(960f))
        assertEquals(vv.px(56f), vv.sidebar.inset)
    }

    @Test fun sidebarOpensHistoryNativelyThenOpensNotificationsInHaOnThatPanel() {
        fallback.started = settings // a warm frontend can supply History's recorder preferences
        val vv = vitroView(openSidebarDashboard())
        vv.sidebar.panels = { listOf(requireNotNull(dev.glassworks.engine.vitro.data.SidebarPanel.of(
            "history", JSONObject("""{"title":"history"}""")))) }
        fun click(label: String) {
            awaitMain(label) { treeOf(vv).any { it.isShown && it.contentDescription == label } }
            treeOf(vv).last { it.isShown && it.contentDescription == label }.performClick()
            idle()
        }
        click("Sidebar toggle")
        click("History")
        awaitMain("native History") { dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vv) }
        assertNull(pageFallback())
        click("Sidebar toggle")
        click("Notifications")
        val history = "$base/history"
        awaitMain("notifications over History") { pageFallback()?.loads?.lastOrNull() == history }
        val commands = mutableListOf<String>()
        val port = object : PagePort {
            override val url = history
            override val topLevel = true
            override fun post(message: JSONObject) { if (message.optString("type") == "headerAction") commands += message.getString("key") }
        }
        pageFallbackHost().onConnect(port)
        pageFallbackHost().onPortMessage(port, JSONObject().put("type", "ready"))
        assertEquals(listOf(HeaderAction.NOTIFICATIONS.key), commands)
    }

    @Test fun aSidebarHoldOpensHasSidebarEditorOnThePageShownAndComesBackToIt() {
        // #2197: the hold itself is DashboardSidebarTest's. Here: HA's editor on the view's page, and the native view
        // again when HA reports its dialog closed.
        fallback.started = settings
        val page = openSidebarDashboard()
        val vv = vitroView(page)
        vv.sidebar.panels = { listOf(requireNotNull(dev.glassworks.engine.vitro.data.SidebarPanel.of(
            "history", JSONObject("""{"title":"history"}""")))) }
        fun click(label: String) {
            awaitMain(label) { treeOf(vv).any { it.isShown && it.contentDescription == label } }
            treeOf(vv).last { it.isShown && it.contentDescription == label }.performClick()
            idle()
        }
        val commands = mutableListOf<String>()
        fun document(address: String) = object : PagePort {
            override val url = address
            override val topLevel = true
            override fun post(message: JSONObject) { if (message.optString("type") == "headerAction") commands += message.getString("key") }
        }.also {
            pageFallbackHost().onConnect(it)
            pageFallbackHost().onPortMessage(it, JSONObject().put("type", "ready"))
        }
        val view = requireNotNull(host.locations.lastOrNull())
        click("Sidebar toggle")
        vv.sidebar.editSidebar()
        idle()
        assertFalse(vv.sidebar.open)
        awaitMain("the editor over the view") { pageFallback()?.loads?.lastOrNull() == view }
        val shown = document(view)
        assertEquals(listOf("ui.sidebar.edit_sidebar"), commands)
        pageFallbackHost().onPortMessage(shown, JSONObject().put("type", "headerClosed"))
        awaitMain("the native view again") { vv.isShown && vv.currentViewBuilt }
        assertEquals(view, host.locations.last())
    }

    @Test fun aSidebarHoldOnANativePanelOpensHasSidebarEditorOnThatPanel() {
        fallback.started = settings // a warm frontend can supply History's recorder preferences
        val vv = vitroView(openSidebarDashboard())
        vv.sidebar.panels = { listOf(requireNotNull(dev.glassworks.engine.vitro.data.SidebarPanel.of(
            "history", JSONObject("""{"title":"history"}""")))) }
        fun click(label: String) {
            awaitMain(label) { treeOf(vv).any { it.isShown && it.contentDescription == label } }
            treeOf(vv).last { it.isShown && it.contentDescription == label }.performClick()
            idle()
        }
        click("Sidebar toggle")
        click("History")
        awaitMain("native History") { dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vv) }
        click("Sidebar toggle")
        vv.sidebar.editSidebar()
        idle()
        val history = "$base/history"
        awaitMain("the editor over History") { pageFallback()?.loads?.lastOrNull() == history }
        val commands = mutableListOf<String>()
        val port = object : PagePort {
            override val url = history
            override val topLevel = true
            override fun post(message: JSONObject) { if (message.optString("type") == "headerAction") commands += message.getString("key") }
        }
        pageFallbackHost().onConnect(port)
        pageFallbackHost().onPortMessage(port, JSONObject().put("type", "ready"))
        assertEquals(listOf("ui.sidebar.edit_sidebar"), commands)
    }

    @Test fun sidebarOpensNativelyClosesOnBackAndRoutesSettingsToHa() {
        server.panelTitles = mapOf("wall-test" to "Wall")
        val page = openSidebarDashboard()
        val vv = vitroView(page)
        fun click(label: String) = treeOf(vv).first { it.isShown && it.contentDescription == label }.performClick()
        click("Sidebar toggle")
        idle()
        assertNull("no frontend needed for the drawer", pageFallback())
        assertTrue(page.canGoBack)
        assertTrue(treeOf(vv).any { it.isShown && it.contentDescription == "Wall Panel" })
        page.goBack()
        idle()
        assertFalse(treeOf(vv).any { it.isShown && it.contentDescription == "Wall Panel" })
        click("Sidebar toggle")
        idle()
        click("Settings")
        awaitMain("web settings") { pageFallback()?.loads?.lastOrNull() == "$base/config" }
        page.goBack()
        awaitMain("native dashboard again") { vv.isShown && vv.currentViewBuilt }
    }

    @Test fun headerCanEditAnEmptyDashboardAtItsRoot() {
        server.dashboardConfig = views()
        val page = page()
        val root = "$base/wall-test"
        page.load(root)
        awaitMain("native empty dashboard") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(page)
        assertTrue(vv.dashboard!!.views.isEmpty())
        vv.header.invokeAction(HeaderAction.EDIT)
        assertEquals(root, pageFallback()?.loads?.single()?.trimEnd('/'))
    }

    @Test fun headerUnusedEntitiesStaysInTheFrontendUntilReturningToARealView() {
        val url = "$base/wall-test/hass-unused-entities"
        assertFalse(FallbackReturn.handsBack(url, base) { false })
        assertTrue(FallbackReturn.handsBack("$base/wall-test/living", base) { false })
        server.dashboardConfig = views(living)
        server.yamlPanels = setOf("wall-test")
        val page = page()
        page.load(url)
        awaitMain("the special HA view") { pageFallback()?.loads?.contains(url) == true }
    }

    @Test fun headerReturningFromReloadResourcesReadsTheChangedUrls() = reloadResources(confirm = false)

    @Test fun headerConfirmingReloadReturnsOnTheNextDocumentWithoutRepeatingTheAction() = reloadResources(confirm = true)

    @Test fun headerReloadHoldsTheIslandUntilTheNewResourcesArrive() =
        reloadResources(confirm = true, slow = true)

    @Test fun headerReloadTimeoutBuildsWithoutTheOldScriptsAndAcceptsALateAnswer() =
        reloadResources(confirm = false, slow = true, timeout = true)

    private fun reloadResources(confirm: Boolean, slow: Boolean = false, timeout: Boolean = false) {
        server.dashboardConfig = if (slow) views("""{"path":"living","cards":[{"type":"custom:acme-a-card"}]}""") else views(living)
        server.resources = org.json.JSONArray("""[{"url":"/local/old.js","type":"module"}]""")
        server.yamlResources = true
        val page = page()
        val url = "$base/wall-test/living"
        page.load(url)
        val vv = vitroView(page)
        awaitMain("native dashboard") { host.messages("ready").isNotEmpty() && vv.header.yamlResources }
        val reads = server.commands("lovelace/resources").size
        val builds = mutableListOf<List<String>>()
        if (slow) {
            assertEquals(1, islandOpens())
            assertEquals("/local/old.js", vv.resourcesList.single().url)
            val record = vv.onMetrics
            vv.onMetrics = { builds.add(vv.resourcesList.map { it.url }); record?.invoke(it) }
            server.holdTypes += "lovelace/resources"
        }
        vv.header.invokeAction(HeaderAction.RELOAD)
        val ha = pageFallbackHost()
        var taps = 0
        fun connect() = object : PagePort {
            override val url = "$base/wall-test/living"
            override val topLevel = true
            override fun post(message: JSONObject) { if (message.optString("type") == "headerAction") taps++ }
        }.also {
            ha.onConnect(it)
            ha.onPortMessage(it, JSONObject().put("type", "ready"))
        }
        val document = connect()
        server.resources = org.json.JSONArray("""[{"url":"/local/new.js","type":"module"}]""")
        if (confirm) connect() else ha.onPortMessage(document, JSONObject().put("type", "headerClosed"))
        // The frontend's own ready messages have been forwarded. The native return is queued.
        val ready = host.messages("ready").size
        assertEquals(1, taps)
        awaitMain("back on the native dashboard") { !page.canGoBack }
        if (slow) {
            awaitMain("reload requested") { server.commands("lovelace/resources").size > reads }
            assertFalse("the cached island must not be shown on return", vv.currentViewBuilt)
            assertTrue(treeOf(vv).none { it is WebIslandCardView })
            assertEquals(ready, host.messages("ready").size)
            assertTrue(builds.isEmpty())
            if (timeout) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(vv.holdFirstBuildForResourcesMs + 1))
                assertEquals("timeout uses no scripts", listOf(emptyList<String>()), builds)
                assertTrue(vv.currentViewBuilt)
            }
            server.release("lovelace/resources")
            awaitMain("new island built") { vv.currentViewBuilt && builds.lastOrNull() == listOf("/local/new.js") }
            assertEquals(if (timeout) 2 else 1, builds.size)
            assertTrue(treeOf(vv).any { it is WebIslandCardView })
            assertTrue(host.messages("ready").size > ready)
        }
        awaitMain("refetched resources on the existing client") { vv.resourcesList.map { it.url } == listOf("/local/new.js") }
        assertEquals(reads + 1, server.commands("lovelace/resources").size)
    }

    @Test fun yamlHeaderFollowsThePanelAndResourceModesAndTheUsersRights() {
        server.dashboardConfig = views(living)
        server.yamlPanels = setOf("wall-test")
        server.yamlResources = true
        server.currentUser = JSONObject("""{"id":"member","is_admin":false}""")
        val page = page()
        page.load("$base/wall-test/living")
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        val view = vitroView(page)
        awaitMain("YAML resource mode") { view.header.yamlResources }
        fun menu(): List<String> {
            val exact = View.MeasureSpec.EXACTLY
            view.measure(View.MeasureSpec.makeMeasureSpec(324, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
            view.layout(0, 0, 324, 480)
            treeOf(view).single { it.contentDescription == "Open dashboard menu" }.performClick()
            val rows = treeOf(view).filterIsInstance<TextView>().filter { (it.parent as? View)?.isClickable == true }
                .map { it.text.toString() }.toList()
            assertTrue(view.goBack())
            return rows
        }
        assertEquals(listOf("Search Home Assistant", "Refresh", "Unused entities", "Reload resources"), menu())
        server.yamlPanels = emptySet()
        server.panelTitles = mapOf("wall-test" to "Updated")
        server.pushPanelsUpdated()
        awaitMain("updated panel") { view.panelTitle() == "Updated" }
        assertEquals(listOf("Search Home Assistant", "Reload resources"), menu())
    }

    @Test fun aHeaderActionGoesOnlyToItsOwnFrontendDocumentAndBackReturnsToTheSameView() {
        server.dashboardConfig = views(living)
        val page = page()
        val url = "$base/wall-test/living"
        page.load(url)
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        val view = vitroView(page)
        fun measure() {
            val exact = View.MeasureSpec.EXACTLY
            view.measure(View.MeasureSpec.makeMeasureSpec(324, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
            view.layout(0, 0, 324, 480)
        }
        measure()
        assertTrue(treeOf(view).single { it.contentDescription == "Open dashboard menu" }.performClick())
        assertTrue(page.canGoBack)
        page.goBack()
        assertTrue(treeOf(view).none { it is TextView && it.text == "Search Home Assistant" })
        assertTrue(treeOf(view).single { it.contentDescription == "Open dashboard menu" }.performClick())
        measure()
        val text = treeOf(view).filterIsInstance<TextView>().single { it.text == "Search Home Assistant" }
        assertTrue((text.parent as View).performClick())
        val web = requireNotNull(pageFallback())
        assertEquals(url, web.loads.single())
        val ha = pageFallbackHost()
        ha.onLocationChange(url)
        idle()
        val commands = mutableListOf<String>()
        fun connect(address: String, top: Boolean) = object : PagePort {
            override val url = address
            override val topLevel = top
            override fun post(message: JSONObject) {
                if (message.optString("type") == "headerAction") commands += message.getString("key")
            }
        }.also {
            ha.onConnect(it)
            repeat(2) { _ -> ha.onPortMessage(it, JSONObject().put("type", "ready")) }
        }
        val other = connect("https://example.com/wall-test/living", true)
        connect(url, false)
        assertTrue(commands.isEmpty())
        val right = connect(url, true)
        assertEquals(listOf("ui.panel.lovelace.menu.search_home_assistant"), commands)
        val close = JSONObject().put("type", "headerClosed")
        ha.onPortMessage(other, close)
        idle()
        assertTrue(page.canGoBack)
        ha.onPortMessage(right, close)
        awaitMain("dialog closed") { !page.canGoBack }
        assertEquals(url, host.locations.last())
    }

    // ---- HA's Home panel ----

    /** Each view in [root]'s tree. */
    private fun treeOf(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(treeOf(root.getChildAt(i)))
    }

    /**
     * HA's page opened from the Home panel (a device's own page) and going around the panel (its subviews, its root, the
     * overview, its editor) stays HA's page, and a registry change (which generates the panel again) doesn't load it again.
     */
    @Test fun homeAssistantsPageGoingAroundTheHomePanelStaysItsPageAndIsNeverLoadedAgain() {
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge"}]""")
        server.dashboardConfig = views(living)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val readies = host.messages("ready").size
        p.load("$base/home/other-devices")
        awaitMain("Other devices, or HA's frontend for it") { host.messages("ready").size > readies || pageFallback()?.loads?.isNotEmpty() == true }
        val vv = vitroView(p)
        assertNull("an administrator's is native: ${pageFallback()?.loads}", pageFallback())
        assertEquals("other-devices", vv.dashboard!!.views[vv.currentViewIndex].path)
        val opened = "$base/config/devices/device/desk"
        p.load(opened)
        awaitMain("the device in HA's frontend") { pageFallback()?.loads?.isNotEmpty() == true }
        val fp = pageFallback()!!
        assertEquals(View.GONE, vv.visibility)
        for (url in listOf("$base/home/overview", "$base/home/areas-lounge", "$base/home", "$base/home/media-players",
            "$base/home/other-devices", "$base/home/areas-attic", "$base/home/overview?edit=1")) {
            pageFallbackHost().onLocationChange(url)
            idle()
        }
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        Thread.sleep(300)
        idle()
        assertEquals("loaded once, never again", listOf(opened), fp.loads.toList())
        assertEquals("never restarted", 0, fp.restarts)
        assertEquals(View.GONE, vv.visibility)
    }

    /**
     * A panel set to the Home panel draws it natively from a cold start, before the connection has Home Assistant's
     * config (#1855: it started on HA's page, and HA's page never handed it back). Back on it has nowhere to go.
     */
    @Test fun aColdStartOnTheHomePanelIsVitrosAndBackLoadsNothing() {
        server.areaRegistry = org.json.JSONArray("""[{"area_id": "lounge", "name": "Lounge"}]""")
        val p = page(settings.copy(dashboard = "$base/home"))
        p.load("$base/home")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        assertNull("drawn natively: ${pageFallback()?.loads}", pageFallback())
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals("overview", vv.dashboard!!.views[vv.currentViewIndex].path)
        assertEquals("$base/home/overview", host.locations.last())
        assertFalse("nowhere to go back to", p.canGoBack)
        p.goBack()
        idle()
        assertNull(pageFallback())
        assertEquals(View.VISIBLE, vv.visibility)
    }

    @Test fun aMemberStartingInAnAreaGetsItsDeviceHeadingFromTheRegistry() {
        server.currentUser = JSONObject("""{"id":"member","name":"Member","is_owner":false,"is_admin":false}""")
        server.otherPanels = mapOf("home" to "home")
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"lounge","name":"Lounge"}]""")
        server.initialEntities = JSONObject("""{"switch.desk":{"s":"on","a":{}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"switch.desk","di":"strip"}],"entity_categories":{}}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id":"strip","area_id":"lounge","name":"Strip","name_by_user":"Desk"}]""")
        val url = "$base/home/areas-lounge"
        val p = page(settings.copy(dashboard = url))
        p.load(url)
        awaitMain("area from a cold start") { host.messages("ready").isNotEmpty() || pageFallback() != null }
        assertNull(pageFallback())
        val view = vitroView(p).let { it.dashboard!!.views[it.currentViewIndex] }
        assertEquals("areas-lounge", view.path)
        assertEquals("Desk", view.sections.last().cards.first().raw.getString("heading"))
        assertFalse(view.sections.last().cards.first().raw.has("tap_action"))
        assertFalse(HeaderAction.EDIT_AREA in HeaderActions.forView(vitroView(p), true).overflow)
        assertNull(server.eventSubscriptionId("user_updated"))
    }

    @Test fun roomVisitsReuseTheOverviewAndTheConnectionsUser() {
        val url = "$base/home/overview"
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"empty","name":"Empty"},{"area_id":"hall","name":"Hall"}]""")
        val p = page(settings.copy(dashboard = url))
        p.load(url)
        val vv = vitroView(p)
        awaitMain("overview built") { vv.viewCache[0] != null }
        val overview = vv.viewCache[0]
        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        for (room in listOf("empty", "hall")) {
            p.load("$base/home/areas-$room")
            awaitMain("room built") { vv.dashboard?.views?.getOrNull(vv.currentViewIndex)?.path == "areas-$room" && vv.currentViewOnScreen }
            assertTrue(HeaderAction.EDIT_AREA in HeaderActions.forView(vv, false).buttons)
            assertTrue(HeaderAction.EDIT_AREA in HeaderActions.forView(vv, true).overflow)
        }
        p.load(url)
        awaitMain("returned to overview") { vv.currentViewIndex == 0 && vv.currentViewOnScreen }
        assertTrue(overview === vv.viewCache[0])
        assertEquals(1, server.commands("auth/current_user").size)
        assertEquals(1, server.commands("get_states").size)
        assertNull(server.eventSubscriptionId("user_updated"))
    }

    /** Recovery mode from a cold start: the Home panel's recovery-mode view is HA's frontend's, as on a load once known. */
    @Test fun aColdStartOnTheHomePanelInRecoveryModeIsHAsPage() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("recovery_mode", true)
        val p = page(settings.copy(dashboard = "$base/home"))
        p.load("$base/home")
        awaitMain("HA's frontend") { pageFallback()?.loads?.isNotEmpty() == true }
        // Its one view, which has no path (HA's `recovery-mode` card).
        assertEquals(listOf("$base/home/0"), pageFallback()!!.loads.toList())
        assertEquals(View.GONE, vitroView(p).visibility)
    }

    /** A cold start while Home Assistant starts: the Home panel's starting card, natively. */
    @Test fun aColdStartOnTheHomePanelWhileHomeAssistantStartsDrawsItsStartingCard() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        val p = page(settings.copy(dashboard = "$base/home"))
        p.load("$base/home")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("drawn natively", pageFallback())
        assertTrue("the starting card", treeOf(vitroView(p)).any { it is dev.glassworks.engine.vitro.cards.StartingCardView })
    }

    /**
     * Home Assistant's config read while it was starting: HA's page going to the Home panel stays HA's page all the
     * same (it draws its own starting card), and the connection's config follows Home Assistant's start
     * (`core_config_updated`), so the panel then loads with its overview, natively.
     */
    @Test fun aConfigReadWhileHomeAssistantStartedNeverReloadsHAsPageOnTheHomePanel() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        server.dashboardConfig = views(living)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        p.load("$base/todo")
        idle()
        val fp = pageFallback()!!
        pageFallbackHost().onLocationChange("$base/home")
        idle()
        Thread.sleep(200)
        idle()
        assertEquals("no reload", listOf("$base/todo"), fp.loads.toList())
        assertEquals(View.GONE, vitroView(p).visibility)

        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        val asked = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("read again") { server.commands("get_config").size > asked }
        Thread.sleep(200)
        idle()
        val readies = host.messages("ready").size
        p.load("$base/home")
        awaitMain("the overview") { host.messages("ready").size > readies }
        assertEquals("not HA's page", listOf("$base/todo"), fp.loads.toList())
        assertEquals(View.VISIBLE, vitroView(p).visibility)
    }

    /** HA's page going to the Home panel from another page stays HA's page: the panel's views are its frontend's. */
    @Test fun theHomePanelFromHAsPageStaysThere() {
        server.dashboardConfig = views(living)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        p.load("$base/todo")
        idle()
        val fp = pageFallback()!!
        assertEquals(listOf("$base/todo"), fp.loads.toList())
        pageFallbackHost().onLocationChange("$base/home")
        idle()
        pageFallbackHost().onLocationChange("$base/home/overview")
        idle()
        assertEquals("no reload", listOf("$base/todo"), fp.loads.toList())
        assertEquals(View.GONE, vitroView(p).visibility)
        // Opened (not handed back): its overview, natively.
        val readies = host.messages("ready").size
        p.load("$base/home")
        awaitMain("the overview") { host.messages("ready").size > readies }
        assertEquals(listOf("$base/todo"), fp.loads.toList())
        assertEquals(View.VISIBLE, vitroView(p).visibility)
    }

    /**
     * While Home Assistant starts, the Home panel's only view is the starting card, which Vitro draws. Once it has
     * started (`core_config_updated`), its overview, which Vitro draws too.
     */
    @Test fun whileHomeAssistantStartsVitroDrawsTheHomePanelsStartingCardThenItsOverview() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
        server.dashboardConfig = views(living)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val readies = host.messages("ready").size
        p.load("$base/home")
        awaitMain("ready") { host.messages("ready").size > readies }
        val vv = vitroView(p)
        assertNull("drawn natively", pageFallback())
        assertEquals(View.VISIBLE, vv.visibility)
        assertTrue("the starting card", treeOf(vv).any { it is dev.glassworks.engine.vitro.cards.StartingCardView })

        server.haConfig = JSONObject(server.haConfig.toString()).put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("the overview, natively") { vv.dashboard?.views?.firstOrNull()?.path == "overview" && !treeOf(vv).any { it is dev.glassworks.engine.vitro.cards.StartingCardView } }
        Thread.sleep(300)
        idle()
        assertNull("never HA's page: ${pageFallback()?.loads}", pageFallback())
        assertEquals(View.VISIBLE, vv.visibility)
    }

    // ---- Strategies ----

    @Test fun aStrategyDashboardShowsInHomeAssistantsFrontend() {
        // What HA stores for a dashboard made from a strategy (Map, Areas, ...): no views, a strategy.
        server.dashboardConfig = JSONObject("""{"strategy": {"type": "original-states"}}""")
        val p = page()
        p.load("$base/wall-test")
        awaitMain("fallback") { pageFallback() != null }
        idle()
        assertEquals(listOf("$base/wall-test"), pageFallback()!!.loads)
        assertEquals(View.GONE, vitroView(p).visibility)
        assertEquals(View.VISIBLE, pageFallback()!!.view.visibility)
        assertTrue("Vitro signals no ready of its own: the fallback page does", host.messages("ready").isEmpty())
    }

    @Test fun anIframeOfAHomeAssistantPageAtItsFullAddressShowsInHomeAssistantsFrontend() {
        // #799 review: HA's X-Frame-Options: SAMEORIGIN refuses its own page in a loopback island, whether the card
        // names it by path or by its full address.
        server.dashboardConfig = views(living, """{"title": "Plan", "path": "plan", "cards": [
            {"type": "vertical-stack", "cards": [{"type": "iframe", "url": "$base/local/plan.html"}]}]}""")
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("the native view needs no fallback", pageFallback())

        p.load("$base/wall-test/plan")
        idle()
        assertEquals(listOf("$base/wall-test/plan"), pageFallback()!!.loads)
        assertEquals(View.GONE, vitroView(p).visibility)
        assertEquals("no island for the frame HA would refuse", 0, islandOpens())
    }

    @Test fun anIframeUrlIsHomeAssistantsWhenItIsOnItsOrigin() {
        val ha = "https://homeassistant.local:8123"
        assertTrue(WebFallback.sameOriginIframe("/local/plan.html", ha))
        assertTrue(WebFallback.sameOriginIframe("plan.html", ha))
        assertTrue(WebFallback.sameOriginIframe("https://homeassistant.local:8123/local/plan.html", ha))
        assertTrue("the scheme and host are case-insensitive", WebFallback.sameOriginIframe("HTTPS://HomeAssistant.local:8123/x", ha))
        assertTrue("scheme-relative takes HA's scheme", WebFallback.sameOriginIframe("//homeassistant.local:8123/x", ha))
        assertTrue("the default port is the same origin", WebFallback.sameOriginIframe("https://192.0.2.10/x", "https://192.0.2.10:443"))
        assertFalse("another port", WebFallback.sameOriginIframe("https://homeassistant.local/x", ha))
        assertFalse("another scheme", WebFallback.sameOriginIframe("http://homeassistant.local:8123/x", ha))
        assertFalse("another host", WebFallback.sameOriginIframe("https://example.com/", ha))
        assertFalse(WebFallback.sameOriginIframe("//example.com/x", ha))
        // Without HA's origin, only what HA resolves itself is its own (as the view's own reason reads it).
        assertTrue(WebFallback.sameOriginIframe("/local/plan.html"))
        assertFalse(WebFallback.sameOriginIframe("https://homeassistant.local:8123/local/plan.html"))

        fun reason(card: String) = WebFallback.haIframeReason(LovelaceParser.parseView(0, JSONObject("""{"cards": [$card]}""")), ha)
        assertEquals("an `iframe` card of a Home Assistant page", reason("""{"type": "iframe", "url": "$ha/local/plan.html"}"""))
        assertEquals("inside a stack too", "an `iframe` card of a Home Assistant page",
            reason("""{"type": "horizontal-stack", "cards": [{"type": "iframe", "url": "$ha/local/plan.html"}]}"""))
        assertNull(reason("""{"type": "iframe", "url": "https://example.com/"}"""))
        assertNull("no origin known: nothing to compare", WebFallback.haIframeReason(
            LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "iframe", "url": "$ha/x"}]}""")), null))
    }

    @Test fun aDashboardWithAStrategyIgnoresItsViews() {
        // HA generates a dashboard from its strategy whatever else the config holds.
        server.dashboardConfig = JSONObject("""{"strategy": {"type": "custom:my-strategy"}, "views": [$living]}""")
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/living"), pageFallback()!!.loads)
        assertEquals(View.GONE, vitroView(p).visibility)
    }

    @Test fun aStrategyViewShowsInHomeAssistantsFrontendAndTheOtherViewsStayNative() {
        server.dashboardConfig = views(living, """{"title": "Areas", "path": "areas", "strategy": {"type": "areas"}}""")
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("the native view needs no fallback", pageFallback())

        p.load("$base/wall-test/areas")
        idle()
        assertEquals(listOf("$base/wall-test/areas"), pageFallback()!!.loads)
        assertEquals(View.GONE, vitroView(p).visibility)

        // Back to a native view (a host navigate: idle return, a notification closing): drawn again from memory.
        val fetches = server.commands("lovelace/config").size
        host.ports.single().post(JSONObject().put("type", "navigate").put("url", "$base/wall-test/living"))
        idle()
        settleHandoff()
        assertEquals(View.VISIBLE, vitroView(p).visibility)
        assertEquals(View.GONE, pageFallback()!!.view.visibility)
        assertEquals("no refetch for the dashboard it already has", fetches, server.commands("lovelace/config").size)
    }

    @Test fun aShownDashboardThatBecomesAStrategyIsFetchedAgainNotRestored() {
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }

        // Edited in HA into a strategy dashboard: the live refresh hands it to HA's frontend.
        server.dashboardConfig = JSONObject("""{"strategy": {"type": "original-states"}}""")
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/living"), pageFallback()!!.loads)

        // Back to it (a host navigate): its old native views are stale. It's asked for again and HA's frontend shows it.
        val fetches = server.commands("lovelace/config").size
        host.ports.single().post(JSONObject().put("type", "navigate").put("url", "$base/wall-test/living"))
        awaitMain("fallback again") { pageFallback()!!.loads.size == 2 }
        assertEquals(fetches + 1, server.commands("lovelace/config").size)
        assertEquals(View.GONE, vitroView(p).visibility)
        assertEquals(View.VISIBLE, pageFallback()!!.view.visibility)
    }

    @Test fun aStrategySectionSendsItsViewToTheFallback() {
        server.dashboardConfig = views("""{"title": "Home", "path": "home", "type": "sections", "sections": [
            {"type": "grid", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
            {"strategy": {"type": "custom:room-section"}}]}""")
        val p = page()
        p.load("$base/wall-test/home")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/home"), pageFallback()!!.loads)
    }

    @Test fun aDefaultViewThatIsAStrategyOpensByItsIndex() {
        // A view strategy Vitro doesn't generate (it generates `original-states` itself).
        server.dashboardConfig = views("""{"title": "Areas", "strategy": {"type": "areas"}}""")
        page().load("$base/wall-test")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/0"), pageFallback()!!.loads)
    }

    // ---- Built-in cards Vitro doesn't draw ----

    @Test fun aViewWithAMapCardShowsInHomeAssistantsFrontendWithNoIsland() {
        server.dashboardConfig = views(living, """{"title": "Map", "path": "map", "cards": [
            {"type": "map", "entities": ["light.lounge_lamp"]}]}""")
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }

        // A tab tap, as the user does it.
        val vv = vitroView(p)
        tab(vv, "Map").performClick()
        idle()
        assertEquals(listOf("$base/wall-test/map"), pageFallback()!!.loads)
        assertEquals(View.GONE, vv.visibility)
        assertEquals("the map card costs no island session", 0, islandOpens())
    }

    @Test fun anIframeCardIsAnIslandOfItsOwnAndItsViewStaysNative() {
        server.dashboardConfig = views("""{"title": "Cam", "path": "cam", "type": "panel", "cards": [
            {"type": "iframe", "url": "https://example.com/", "allow": "fullscreen; autoplay"}]}""")
        page().load("$base/wall-test/cam")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("the view is drawn natively", pageFallback())
        assertEquals("one browser page, for the iframe's own page", 1, islandOpens())
        val island = fallback.pages[fallback.opens.indexOfFirst { it.host !== host }]
        assertTrue(island.loads.single(), island.loads.single().contains("/__vitro/island/"))
    }

    // ---- How many islands one view runs (#799 D2) ----

    private val manyIslands = """{"title": "Many", "path": "many", "cards": [
        {"type": "custom:acme-a-card"},
        {"type": "vertical-stack", "cards": [{"type": "custom:acme-b-card"}, {"type": "custom:acme-c-card"}]}]}"""

    @Test fun aViewWithMoreIslandsThanTheDeviceRunsShowsInHomeAssistantsFrontend() {
        server.dashboardConfig = views(living, manyIslands)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        vv.islandBudget = 2
        tab(vv, "Many").performClick()
        idle()
        assertEquals(listOf("$base/wall-test/many"), pageFallback()!!.loads)
        assertEquals("three browser pages would cost more than HA's one: none opens", 0, islandOpens())
    }

    @Test fun aViewWithinTheIslandBudgetIsDrawnWithItsIslands() {
        server.dashboardConfig = views(living, manyIslands)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        vv.islandBudget = 3
        tab(vv, "Many").performClick()
        idle()
        assertNull("drawn natively", pageFallback())
        assertEquals(3, islandOpens())
    }

    // ---- A Bubble card no island can draw (#939) ----

    private val timedSlider = """{"entity": "light.lounge_lamp", "sub_button_type": "slider",
        "visibility": [{"condition": "time", "after": "08:00:00"}]}"""
    private val bubbleSubButtons = """{"title": "Bubble", "path": "bubble", "cards": [
        {"type": "vertical-stack", "cards": [{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lounge_lamp",
          "sub_button": {"bottom": [$timedSlider]}}]}]}"""
    private val bubblePlain = """{"title": "Plain", "path": "plain", "cards": [
        {"type": "custom:bubble-card", "card_type": "button", "entity": "light.lounge_lamp"}]}"""

    @Test fun aBubbleCardVitroCantDrawWithNoBubbleScriptShowsInHomeAssistantsFrontend() {
        // Vitro draws a slider but cannot apply its time condition. The fake HA doesn't load bubble-card.js for an island.
        server.dashboardConfig = views(living, bubbleSubButtons)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        tab(vv, "Bubble").performClick()
        idle()
        assertEquals(listOf("$base/wall-test/bubble"), pageFallback()!!.loads)
        assertEquals(0, islandOpens())
    }

    @Test fun aBubbleCardVitroDrawsStaysNativeWithoutBubblesScript() {
        server.dashboardConfig = views(living, bubblePlain)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        tab(vv, "Plain").performClick()
        idle()
        assertNull("drawn natively", pageFallback())
        // The same resources, now known to come with Bubble modules (only Bubble's script applies them): the view
        // is built again, in HA's frontend.
        val same = vv.resourcesList.toList()
        vv.resourcesList = LovelaceResourceList(same, bubbleModules = true)
        idle()
        assertEquals(listOf("$base/wall-test/plain"), pageFallback()!!.loads)
    }

    // ---- The first decision waits for the resources (tablet Vitro run 3) ----

    /**
     * A VitroView as the engine sets it up for a cold start: the first build waits for the resources' answer. Records
     * each view it hands to HA's frontend, and each view it builds.
     */
    private class ColdView(val vv: VitroView, val web: MutableList<String>, val built: MutableList<Int>)

    private fun coldView(dashboard: JSONObject, path: String, holdMs: Long = 5_000): ColdView {
        val store = EntityStore().apply { putLocal(EntityState("light.lounge_lamp", "on", mapOf("friendly_name" to "Lounge"))) }
        val vv = VitroView(activity, store, Color.BLACK)
        vv.holdFirstBuildForStatesMs = 0
        vv.holdFirstBuildForResourcesMs = holdMs
        val web = ArrayList<String>()
        val built = ArrayList<Int>()
        vv.onWebView = { v, decision -> web += "${v.path}: ${decision.reason}" }
        vv.onMetrics = { built += vv.currentViewIndex }
        vv.useTestSession(
            haBase = base,
            accessToken = { FakeHaServer.TOKEN },
        )
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(dashboard), path)
        idle()
        return ColdView(vv, web, built)
    }

    private val bubbleScript = LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js?hacstag=343", "module")

    @Test fun aColdStartDecidesOnceTheResourcesAreKnown() {
        // The config lands before the resources (Bubble's modules check holds them back): the view whose sub-button only
        // Bubble's island draws went to HA's frontend ("no Lovelace resource loads Bubble Card's script"), then came
        // back once they landed. Now it waits, and the first decision is the one that stands.
        val c = coldView(views(living, bubbleSubButtons), "bubble")
        assertEquals("nothing is decided before the resources", emptyList<String>(), c.web)
        assertEquals(emptyList<Int>(), c.built)
        assertFalse(c.vv.currentViewBuilt)
        c.vv.resourcesList = LovelaceResourceList(listOf(bubbleScript), bubbleModules = false)
        idle()
        assertEquals("an island draws it: Vitro's view", emptyList<String>(), c.web)
        assertEquals(listOf(1), c.built)
        assertTrue(c.vv.currentViewBuilt)
    }

    @Test fun aColdStartThatGoesToHomeAssistantsFrontendBuildsNoOtherView() {
        // Without Bubble's script the view goes to HA's frontend once the answer says so, and the dashboard's first
        // view, which the page never showed, isn't built behind it (tablet Vitro run 3 built `bubble` there).
        val c = coldView(views(living, bubbleSubButtons), "bubble")
        c.vv.resourcesList = LovelaceResourceList(emptyList(), bubbleModules = false)
        idle()
        assertEquals(1, c.web.size)
        assertTrue(c.web.single(), c.web.single().startsWith("bubble: a Bubble card Vitro doesn't draw as Bubble does"))
        assertEquals(emptyList<Int>(), c.built)
        // Resources that change later rebuild the view the page went to HA's frontend for, not the first one.
        c.vv.resourcesList = LovelaceResourceList(listOf(LovelaceResource("/local/other.js", "module")), bubbleModules = false)
        idle()
        assertEquals(2, c.web.size)
        assertEquals(emptyList<Int>(), c.built)
    }

    @Test fun aRebuildDuringTheWaitKeepsTheRequestedView() {
        // Greptile on #952: the user's light or dark choice (or any rebuild) landing while the requested view waits for
        // the resources rendered the index before it, which took the wait over: the page then opened the first view.
        val c = coldView(views(living, bubblePlain), "plain")
        assertEquals(1, c.vv.currentViewIndex)
        c.vv.setUserTheme(null, dark = !c.vv.darkMode)
        idle()
        assertEquals("nothing built while it waits", emptyList<Int>(), c.built)
        assertEquals(1, c.vv.currentViewIndex)
        c.vv.resourcesList = LovelaceResourceList(listOf(bubbleScript), bubbleModules = false)
        idle()
        assertEquals("the requested view, once", listOf(1), c.built)
        assertEquals(emptyList<String>(), c.web)
    }

    @Test fun theViewTabsTakeHomeAssistantsHeaderColorNotTheCards() {
        // HA's hui-root toolbar: --app-header-background-color, which HA's theme sets to --sidebar-background-color and
        // that to --card-background-color. A theme with transparent cards (--ha-card-background) keeps its toolbar
        // (Greptile on #952: the tabs took the card-only color, and went transparent).
        val vv = VitroView(activity, EntityStore(), Color.BLACK)
        fun theme(vararg vars: Pair<String, String>, dark: Boolean = true) = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(
            dev.glassworks.engine.vitro.theme.ThemeCatalog(themes = mapOf("t" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(base = mapOf(*vars)))),
            dark, "t",
        )
        val glass = theme("ha-card-background" to "transparent")
        assertEquals("the card itself is transparent", Color.TRANSPARENT, glass.cardBackgroundColor and 0xFF000000.toInt())
        assertEquals("HA's dark --card-background-color", 0xFF1C1C1C.toInt(), headerBackground(glass))
        assertEquals(0xFFFFFFFF.toInt(), headerBackground(theme("ha-card-background" to "rgba(0, 0, 0, 0)", dark = false)))
        // A theme's own header, or its sidebar, wins, as in HA.
        assertEquals(0xFF123456.toInt(), headerBackground(theme("ha-card-background" to "transparent", "app-header-background-color" to "#123456")))
        assertEquals(0xFF654321.toInt(), headerBackground(theme("sidebar-background-color" to "#654321")))
        assertEquals(0xFF222233.toInt(), headerBackground(theme("card-background-color" to "#222233")))
    }

    @Test fun aColdStartWithoutAnAnswerBuildsAfterTheWait() {
        val c = coldView(views(living, bubblePlain), "plain", holdMs = 2_000)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_900))
        assertEquals(emptyList<Int>(), c.built)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        assertEquals("built as if there were none", listOf(1), c.built)
        assertTrue(c.vv.resourcesKnown)
        // A later answer is a change like any other: the view is built again.
        c.vv.resourcesList = LovelaceResourceList(listOf(bubbleScript), bubbleModules = false)
        idle()
        assertEquals(listOf(1, 1), c.built)
    }

    @Test fun anEmptyFirstAnswerReleasesTheWait() {
        // The list the view assumed (none) is still an answer: the held build goes ahead.
        val c = coldView(views(living, bubblePlain), "plain")
        c.vv.resourcesList = emptyList()
        idle()
        assertEquals(listOf(1), c.built)
        assertEquals(emptyList<String>(), c.web)
    }

    @Test fun bubbleFallbackFollowsTheIslandsScriptsAndBubblesModules() {
        fun view(card: String) = LovelaceParser.parseView(0, JSONObject("""{"cards": [$card]}"""))
        fun withSubButton(sub: String) = view("""{"type": "custom:bubble-card", "entity": "light.lounge_lamp", "sub_button": [$sub]}""")
        val slider = withSubButton("""{"entity": "light.lounge_lamp", "sub_button_type": "slider"}""")
        val sub = withSubButton(timedSlider)
        val plain = view("""{"type": "custom:bubble-card", "entity": "switch.fan"}""")
        fun scripts(bubble: Boolean, modules: Boolean) = IslandScripts.of(LovelaceResourceList(
            if (bubble) listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js?hacstag=343", "module")) else emptyList(), modules,
        ))
        assertNull("Vitro draws the slider", BubbleFallback.reason(slider, scripts(bubble = false, modules = false)))
        assertNotNull("only Bubble checks the time", BubbleFallback.reason(sub, scripts(bubble = false, modules = false)))
        assertNull("the island draws it", BubbleFallback.reason(sub, scripts(bubble = true, modules = false)))
        assertNull("Vitro draws it as Bubble does", BubbleFallback.reason(plain, scripts(bubble = false, modules = false)))
        assertNotNull("modules only Bubble's script applies", BubbleFallback.reason(plain, scripts(bubble = false, modules = true)))
        assertNull("the island applies them", BubbleFallback.reason(plain, scripts(bubble = true, modules = true)))
        assertNull(BubbleFallback.reason(sub, IslandScripts.ANY))
    }

    @Test fun theIslandCountIsWhatTheViewsBuildOpens() {
        fun count(cards: String) = IslandBudget.islandCount(
            LovelaceParser.parseView(0, JSONObject("""{"cards": [$cards]}""")), IslandScripts.ANY,
        )
        assertEquals(0, count("""{"type": "tile", "entity": "light.lounge_lamp"}"""))
        assertEquals(1, count("""{"type": "custom:acme-a-card"}"""))
        assertEquals("the cards a stack holds", 2, count("""{"type": "grid", "cards": [{"type": "custom:acme-a-card"},
            {"type": "conditional", "conditions": [], "card": {"type": "custom:acme-b-card"}}, {"type": "tile", "entity": "light.a"}]}"""))
        assertEquals("an island draws the cards inside it in its own page", 1, count("""{"type": "custom:acme-wrap-card",
            "cards": [{"type": "custom:acme-a-card"}, {"type": "custom:acme-b-card"}]}"""))
        assertEquals("an iframe is a page of its own", 1, count("""{"type": "iframe", "url": "https://example.com/"}"""))
        assertEquals("auto-entities' generated cards count once, inside the card they fill", 1, count("""{"type": "custom:auto-entities",
            "card_param": "cards", "card": {"type": "grid"},
            "filter": {"include": [{"domain": "light", "options": {"type": "iframe", "url": "https://example.com/"}}]}}"""))
        assertEquals("a panel view builds its first card", 1, IslandBudget.islandCount(LovelaceParser.parseView(0, JSONObject(
            """{"type": "panel", "cards": [{"type": "custom:acme-a-card"}, {"type": "custom:acme-b-card"}]}""")), IslandScripts.ANY))
    }

    @Test fun theBudgetFollowsTheDevicesMemory() {
        assertEquals(IslandBudget.SMALL, IslandBudget.forTotalMem(1_073_741_824L))
        // The S1 reads 2.07 GB: a 2 GB panel.
        assertEquals(IslandBudget.MEDIUM, IslandBudget.forTotalMem(2_070_000_000L))
        assertEquals(IslandBudget.LARGE, IslandBudget.forTotalMem(7_800_000_000L))
    }

    // ---- A link in an island (#799 D7) ----

    @Test fun aLinkInAnIslandOpensInThePanelsPageAndTheCardStays() {
        server.dashboardConfig = views("""{"title": "Home", "path": "home", "cards": [{"type": "custom:acme-a-card"}]}""")
        val p = page()
        p.load("$base/wall-test/home")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val i = fallback.opens.indexOfFirst { it.background == Color.TRANSPARENT }
        val islandHost = fallback.opens[i].host
        val islandUrl = fallback.pages[i].loads.single()
        islandHost.onTyped()
        assertEquals("somebody types in the card (#4190)", 1, host.typed)
        assertFalse("the dashboard keeps its size for the keyboard, with the card in it (#4204)", islandHost.clearsKeyboard)
        assertTrue("its own page loads", islandHost.allowsLoad(islandUrl))
        assertTrue(islandHost.allowsLoad("about:blank"))
        // The island page is under the island server's capability (`/<cap>/__vitro/island/<id>`).
        val inside = islandUrl.substringBefore("/__vitro/")
        val origin = Regex("^http://[^/]+").find(islandUrl)!!.value
        assertFalse("another host that starts like the island's", islandHost.allowsLoad("$origin.example.com/"))
        assertFalse("a calendar event's link", islandHost.allowsLoad("https://www.example.com/events/1.html"))
        assertFalse("nothing but a web address is opened elsewhere", islandHost.allowsLoad("javascript:alert(1)"))
        // Another document the island server proxies from HA: HA's own page for it, never the card's window, and
        // never with the capability (HA's page never sees it), whether the card's link had it or not.
        assertFalse("a proxied HA document", islandHost.allowsLoad("$inside/local/help.html"))
        assertFalse("a proxied HA document by its absolute path", islandHost.allowsLoad("$origin/local/help.html"))
        idle()
        assertEquals("the island stays on its page", listOf(islandUrl), fallback.pages[i].loads)
        // Web addresses open in the panel's page, as a native card's url action does, in the order they came.
        assertEquals(
            listOf("$origin.example.com/", "https://www.example.com/events/1.html", "$base/local/help.html", "$base/local/help.html"),
            pageFallback()?.loads,
        )
    }

    @Test fun aBuiltInCardNestedInAStackOrAutoEntitiesCounts() {
        fun reason(card: String) = WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject("""{"cards": [$card]}""")))
        assertEquals("the built-in `map` card", reason("""{"type": "vertical-stack", "cards": [{"type": "tile"}, {"type": "map"}]}"""))
        assertEquals("the built-in `recovery-mode` card", reason("""{"type": "conditional", "conditions": [], "card": {"type": "recovery-mode"}}"""))
        assertEquals("the built-in `map` card", reason("""{"type": "custom:auto-entities", "card": {"type": "map"}, "filter": {"include": [{"domain": "person"}]}}"""))
        assertEquals("the built-in `map` card", reason("""{"type": "custom:layout-card", "layout_type": "masonry", "cards": [{"type": "map"}]}"""))
        assertNull("a custom card goes to its island", reason("""{"type": "custom:acme-card"}"""))
        assertNull(reason("""{"type": "grid", "cards": [{"type": "tile"}, {"type": "entities", "entities": ["light.a"]}]}"""))
    }

    // ---- Custom cards that draw with HA's own elements (an island's needsFrontend) ----

    // An entity the fake HA has: the view's first build waits for its states.
    private val study = """{"type": "custom:better-thermostat-normal-climate-card", "entity": "light.lounge_lamp"}"""
    private val climateView = """{"title": "Climate", "path": "climate", "cards": [$study]}"""
    private val dialTags = listOf("ha-big-number", "ha-control-circular-slider")

    @Test fun handOffLogDoesNotTrustAHarnessShapedDashboardPath() {
        val url = "$base/vitro-harness/b070"
        assertEquals("Routing non-dashboard URL to fallback engine: …", fallbackLog(url, null))
        assertEquals("Vitro doesn't draw `custom:other`; Home Assistant's frontend shows …",
            fallbackLog(url, WebFallback.Decision("private reason", "custom:private-room")))
        server.dashboardConfig = views(climateView.replace("\"climate\"", "\"b070\""))
        val p = page()
        p.load(url)
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val view = vitroView(p)
        org.robolectric.shadows.ShadowLog.clear()
        view.cardFailedInIsland(view.dashboard!!.views.single().cards.single(), "private reason")
        idle()
        assertEquals(listOf(url), pageFallback()!!.loads)
        val line = org.robolectric.shadows.ShadowLog.getLogsForTag("Glassworks.Vitro")
            .single { "Vitro doesn't draw" in it.msg }.msg
        assertEquals("Vitro doesn't draw `custom:other`; Home Assistant's frontend shows …", line)
    }

    @Test fun handOffLogKeepsOnlyRecognizedDashboardErrorCodes() {
        for (code in listOf("config_not_found", "config_unreadable", "message_too_large", "disconnected", "send_failed")) {
            assertEquals(code, logDashboardError(code))
        }
        assertEquals("other", logDashboardError("config_not_found\nprivate"))
    }

    @Test fun handOffLogOmitsTheOriginQueryAndFreeFormReason() {
        val url = "$base/vitro-harness/b400?view=other#section"
        val reason = "on `upstairs`, a `custom:mushroom-template-card` with `sensor.plants` and a private title"
        assertEquals(
            "Vitro doesn't draw `custom:mushroom-template-card`; Home Assistant's frontend shows http://…/vitro-harness/b400?…",
            fallbackLog(url, WebFallback.Decision(reason, "custom:mushroom-template-card"), parity = true),
        )
        assertEquals("Vitro doesn't draw this view; Home Assistant's frontend shows http://…/vitro-harness/b400?…",
            fallbackLog(url, WebFallback.Decision(reason), parity = true))
        assertEquals("Routing non-dashboard URL to fallback engine: http://…/vitro-harness/b400?…", fallbackLog(url, null, parity = true))
    }

    @Test fun handOffLogNamesOnlySupportedTypesAndNumberedHarnessScreens() {
        for ((type, safe) in listOf(
            "custom:private-room-192-0-2-7" to "custom:other", "custom:a\nb" to "custom:other",
            "tile" to "tile", "custom:auto-entities" to "custom:auto-entities",
            "private-room" to "unknown", "tile` from a private title" to "unknown",
        )) {
            val decision = WebFallback.Decision("private reason", type)
            assertEquals("Vitro doesn't draw `$safe`; Home Assistant's frontend shows http://…/vitro-harness/b070a-1b",
                fallbackLog("$base/vitro-harness/b070a-1b", decision, parity = true))
            for (path in listOf("private-dashboard/study", "vitro-harness/private-room", "vitro-harness/b012/private")) {
                assertFalse("dashboard path", "private" in fallbackLog("$base/$path", decision, parity = true))
                assertFalse("non-dashboard URL", "private" in fallbackLog("$base/$path", null, parity = true))
            }
        }
    }

    private fun loggedHandOff(path: String) = org.robolectric.shadows.ShadowLog.getLogsForTag("Glassworks.Vitro")
        .map { it.msg }.single { "/vitro-harness/$path" in it }

    @Test fun handOffLogUsesTheFailedCardEvenWhenTheViewNameIsACardType() {
        server.dashboardConfig = views(climateView.replace("Climate", "tile").replace("\"climate\"", "\"b072\""))
        val p = page(parity = true)
        p.load("$base/vitro-harness/b072")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val view = vitroView(p)
        org.robolectric.shadows.ShadowLog.clear()
        view.cardFailedInIsland(view.dashboard!!.views.single().cards.single(), "view `tile`: the island failed")
        idle()
        val line = loggedHandOff("b072")
        assertTrue(line, "`custom:other`" in line)
        assertFalse(line, "`tile`" in line)
    }

    @Test fun handOffLogRedactsANestedMapOutsideTheCoreCardSet() {
        server.dashboardConfig = views(living, """{"title":"Map","path":"b071","cards":[
            {"type":"vertical-stack","cards":[{"type":"tile"},{"type":"map"}]}]}""")
        val p = page(parity = true)
        p.load("$base/vitro-harness/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        org.robolectric.shadows.ShadowLog.clear()
        tab(vitroView(p), "Map").performClick()
        idle()
        val line = loggedHandOff("b071")
        assertTrue(line, "`unknown`" in line)
    }

    @Test fun islandHandOffRedactsTheTypeButKeepsTheBatchOnceInTheParityLog() {
        server.dashboardConfig = views(climateView.replace("\"climate\"", "\"b070\""))
        val p = page(parity = true)
        p.load("$base/vitro-harness/b070")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val island = islandOf(vitroView(p), "custom:better-thermostat-normal-climate-card")
        org.robolectric.shadows.ShadowLog.clear()
        island.handleIslandMessage(needsFrontend(dialTags, listOf("better-thermostat-normal-climate-card"))) {
            throw AssertionError("no reply")
        }
        idle()
        assertEquals(listOf("$base/vitro-harness/b070"), pageFallback()!!.loads)
        val line = loggedHandOff("b070")
        val sample = java.io.File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/test/frontend-handoff.txt")
        assertEquals(sample.readText().trim(), line)
        assertTrue(line, "`custom:other`" in line)
    }

    @Test fun islandBuildAndFailureLogsKeepPrivateConfigOutOfLogcat() {
        val type = "custom:private-room-192-0-2-7"
        server.dashboardConfig = views("""{"title":"private title","path":"private-room","cards":[{"type":"$type"}]}""")
        val p = page()
        org.robolectric.shadows.ShadowLog.clear()
        p.load("$base/private-dashboard/private-room")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val view = vitroView(p)
        val card = view.dashboard!!.views.single().cards.single()
        assertEquals(type, card.type)
        islandOf(view, type).showWaitingError("private script")
        view.cardFailedInIsland(card, "private details")
        idle()
        val lines = org.robolectric.shadows.ShadowLog.getLogs().map { it.msg }
        assertTrue(lines.toString(), lines.any { "built in " in it && "islands=1" in it })
        assertTrue(lines.toString(), lines.any { "Island custom:other: its script" in it })
        assertTrue(lines.toString(), lines.any { "Island custom:other: handed to HA's frontend" in it })
        assertTrue(lines.toString(), lines.none { "private" in it })
    }

    @Test fun noCustomCardIsNamedTheIslandsReportIsWhatSendsOne() {
        // No list of cards: Better Thermostat's climate card is an island like any other until its island reports.
        fun view(card: String) = LovelaceParser.parseView(0, JSONObject("""{"cards": [$card]}"""))
        assertNull(WebFallback.viewReason(view(study)))
        val learned = { c: dev.glassworks.engine.vitro.model.CardConfig ->
            if (c.type == "custom:better-thermostat-normal-climate-card") "a dial" else null
        }
        assertEquals("a dial", WebFallback.viewReason(view(study), learned))
        assertEquals("nested too", "a dial", WebFallback.viewReason(view("""{"type": "vertical-stack", "cards": [$study]}"""), learned))
        assertNull(
            "the mini card stays an island",
            WebFallback.viewReason(view("""{"type": "custom:better-thermostat-mini-climate-card", "entity": "climate.study"}"""), learned),
        )
        assertEquals(
            "the view's own reason comes first",
            "the built-in `map` card",
            WebFallback.viewReason(view("""{"type": "map"}, $study"""), learned),
        )
    }

    @Test fun theDecisionIsPerCardTypeAndScriptVersion() {
        val v1 = listOf(dev.glassworks.engine.vitro.model.LovelaceResource("/hacsfiles/bt/bt.js?hacstag=340", "module"))
        val v2 = listOf(dev.glassworks.engine.vitro.model.LovelaceResource("/hacsfiles/bt/bt.js?hacstag=350", "module"))
        val type = "custom:better-thermostat-normal-climate-card"
        assertTrue(IslandFrontend.record(v1, type, dialTags))
        assertFalse("once is enough: no flapping", IslandFrontend.record(v1, type, listOf("ha-big-number")))
        assertEquals(
            "a `$type` card (it draws with Home Assistant's `ha-big-number`, `ha-control-circular-slider`, which only its frontend has)",
            IslandFrontend.reason(v1, type),
        )
        assertEquals("the same scripts in another order", IslandFrontend.reason(v1, type), IslandFrontend.reason(v1.reversed(), type))
        assertNull("another card type", IslandFrontend.reason(v1, "custom:better-thermostat-mini-climate-card"))
        assertNull("a new release of the scripts is looked at again", IslandFrontend.reason(v2, type))
    }

    /** The island of [vv] that draws [type]. */
    private fun islandOf(vv: VitroView, type: String): WebIslandCardView {
        fun find(v: View): WebIslandCardView? {
            if (v is WebIslandCardView && v.config.type == type) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return find(vv) ?: error("no island of $type")
    }

    private fun needsFrontend(tags: List<String>, cards: List<String>) = JSONObject()
        .put("type", "needsFrontend").put("tags", org.json.JSONArray(tags)).put("cards", org.json.JSONArray(cards))

    @Test fun anIslandThatReportsHasElementsSendsItsViewToHomeAssistantsFrontendForTheSession() {
        server.dashboardConfig = views(living, climateView)
        val p = page()
        p.load("$base/wall-test/climate")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        assertNull("drawn natively, with an island, until the island reports", pageFallback())
        assertEquals(1, islandOpens())
        val islandPage = fallback.pages[fallback.opens.indexOfFirst { it.background == Color.TRANSPARENT }]

        // What frontend-watch.js sends once the dial stayed undefined.
        islandOf(vv, "custom:better-thermostat-normal-climate-card")
            .handleIslandMessage(needsFrontend(dialTags, listOf("better-thermostat-normal-climate-card"))) { throw AssertionError("no reply") }
        idle()
        val fp = pageFallback()!!
        assertEquals(listOf("$base/wall-test/climate"), fp.loads)
        assertEquals(View.GONE, vv.visibility)
        assertTrue("the view's island closed: its tree never shows again", islandPage.closed)

        // HA's frontend reports the view it draws: not handed back to Vitro, which would only find the same again.
        pageFallbackHost().onLocationChange("$base/wall-test/climate")
        idle()
        assertEquals(View.GONE, vv.visibility)
        assertEquals(listOf("$base/wall-test/climate"), fp.loads)

        // The other view is native; back on the climate tab, the view goes to HA's frontend straight away, no island.
        p.load("$base/wall-test/living")
        awaitMain("living") { vv.visibility == View.VISIBLE && vv.currentViewIndex == 0 }
        tab(vv, "Climate").performClick()
        idle()
        assertEquals(View.GONE, vv.visibility)
        assertEquals("no new island for a card the session knows", 1, islandOpens())
        assertEquals("$base/wall-test/climate", pageFallback()!!.loads.last())
    }

    @Test fun aReportWithNoTagsOrAfterTheFirstChangesNothing() {
        server.dashboardConfig = views(climateView)
        val p = page()
        p.load("$base/wall-test/climate")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val island = islandOf(vitroView(p), "custom:better-thermostat-normal-climate-card")
        // Not element names (a page that sends anything): ignored.
        island.handleIslandMessage(needsFrontend(listOf("<b>", "Ha-X", "nohyphen"), emptyList())) { throw AssertionError("no reply") }
        idle()
        assertNull(pageFallback())
        assertTrue(IslandFrontend.isEmpty)
    }

    @Test fun anIslandWrapperBuildingBuiltInHaCardsSendsViewToWebViewOnce() {
        // Dynamic/opaque configs the static check can't see (no static `card:`/`cards:` built-in child): the island
        // opens, calls loadCardHelpers().createCardElement() for a built-in type, reports needsFrontend once, and the
        // handoff is remembered for the rest of the session.
        val cases = listOf(
            Triple("wrap-stack", "custom:acme-stack-wrapper", "hui-vertical-stack-card"),
            Triple("wrap-grid", "custom:acme-grid-wrapper", "hui-grid-card"),
            Triple("wrap-markdown", "custom:acme-md-wrapper", "hui-markdown-card"),
        )
        val extraViews = cases.map { (path, cardType, _) ->
            """{"title": "$path", "path": "$path", "cards": [{"type": "$cardType", "entity": "light.lounge_lamp"}]}"""
        }
        server.dashboardConfig = views(living, *extraViews.toTypedArray())
        val p = page()
        val vv = vitroView(p)
        val expectedLoads = ArrayList<String>()
        for ((index, entry) in cases.withIndex()) {
            val (path, cardType, tag) = entry
            val url = "$base/wall-test/$path"
            p.load(url)
            awaitMain("view:$path") { vv.visibility == View.VISIBLE && vv.currentViewIndex == index + 1 && vv.currentViewBuilt }
            val opensBeforeReport = islandOpens()
            val island = islandOf(vv, cardType)
            val owner = cardType.removePrefix("custom:")
            island.handleIslandMessage(needsFrontend(listOf(tag), listOf(owner))) { throw AssertionError("no reply") }
            // A second report from the same island is ignored by needsFrontendSent.
            island.handleIslandMessage(needsFrontend(listOf(tag), listOf(owner))) { throw AssertionError("no reply") }
            idle()
            expectedLoads += url
            val fp = pageFallback()
            assertNotNull("$tag: engine routes view to web view", fp)
            assertEquals("$tag: web view loads HA frontend once", expectedLoads, fp!!.loads)
            assertEquals("$tag: Vitro view hidden", View.GONE, vv.visibility)

            // Navigating to a native view and returning remembers the handoff for the session: no new island opens.
            p.load("$base/wall-test/living")
            awaitMain("back-to-living:$path") { vv.visibility == View.VISIBLE && vv.currentViewIndex == 0 }
            tab(vv, path).performClick()
            idle()
            expectedLoads += url
            assertEquals("$tag: remembered for session, no new island", opensBeforeReport, islandOpens())
            assertEquals("$tag: returns straight to HA frontend", expectedLoads, fp.loads)
            assertEquals("$tag: Vitro view hidden on return", View.GONE, vv.visibility)
        }
    }

    @Test fun anUnknownCustomWrapperAroundABuiltInCardRoutesStraightToWebView() {
        fun view(card: String) = LovelaceParser.parseView(0, JSONObject("""{"title": "Test", "path": "test", "cards": [$card]}"""))

        // Unknown custom wrappers around built-in HA types (direct or nested) go straight to HA's frontend up front.
        val builtInWrappers = listOf(
            "vertical-stack" to """{"type": "custom:acme-mod-card", "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}}""",
            "grid" to """{"type": "custom:acme-wrapper", "cards": [{"type": "custom:mushroom-entity-card", "entity": "light.lounge_lamp"}, {"type": "grid", "cards": []}]}""",
            "markdown" to """{"type": "custom:acme-outer", "card": {"type": "custom:acme-inner", "card": {"type": "markdown", "content": "hi"}}}""",
            "tile" to """{"type": "custom:acme-wrapper", "cards": [{"type": "custom:mod-card", "card": {"type": "tile", "entity": "light.lounge_lamp"}}]}""",
            "entities" to """{"type": "custom:acme-wrapper", "card": {"type": "entities", "entities": ["light.lounge_lamp"]}}""",
        )
        for ((innerType, cardJson) in builtInWrappers) {
            val v = view(cardJson)
            val reason = WebFallback.viewReason(v)
            assertNotNull("expected HA frontend for $innerType", reason)
            assertTrue("reason names $innerType: $reason", "`$innerType`" in reason!!)
            val report = CompatChecker.check(v)
            assertEquals("no islands for $innerType", emptyList<Any>(), report.islands)
            assertEquals("view routed to HA frontend for $innerType", 1, report.webPages.size)
            val planned = VitroDrawing.planned(v, IslandScripts.ANY, IslandBudget.LARGE, null) { null }
            assertNotNull("Labs reports HA frontend instead of browser view for $innerType", planned.frontend)
            assertEquals("no browser views listed for $innerType", emptyList<Any>(), planned.islands)
        }

        // An island card whose nested cards are all `custom:` stays an island.
        val allCustom = view("""{"type": "custom:acme-wrapper", "cards": [
            {"type": "custom:mushroom-entity-card", "entity": "light.lounge_lamp"},
            {"type": "custom:acme-inner", "card": {"type": "custom:apexcharts-card"}}]}""")
        assertNull("all-custom nested wrapper stays an island", WebFallback.viewReason(allCustom))
        assertEquals(1, CompatChecker.check(allCustom).islands.size)

        // Native wrappers Vitro draws recurse as today, so their built-in children stay native.
        val nativeWrappers = listOf(
            """{"type": "custom:mod-card", "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}}""",
            """{"type": "custom:stack-in-card", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}, {"type": "markdown", "content": "hi"}]}""",
            """{"type": "custom:vertical-stack-in-card", "cards": [{"type": "entities", "entities": ["light.lounge_lamp"]}]}""",
            """{"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"domain": "light"}]}}""",
        )
        for (cardJson in nativeWrappers) {
            val v = view(cardJson)
            assertNull("native wrapper stays native: $cardJson", WebFallback.viewReason(v))
            assertEquals("no islands for native wrapper: $cardJson", emptyList<Any>(), CompatChecker.check(v).islands)
        }

        // End-to-end in VitroEngine: unknown wrapper around vertical-stack routes straight to HA's web view with zero
        // island opens, while an unknown wrapper around only custom: cards still opens its island.
        server.dashboardConfig = views(
            living,
            """{"title": "Wrapped", "path": "wrapped", "cards": [{"type": "custom:acme-mod-card", "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}}]}""",
            """{"title": "CustomWrap", "path": "custom-wrap", "cards": [{"type": "custom:acme-wrapper", "card": {"type": "custom:mushroom-entity-card", "entity": "light.lounge_lamp"}}]}""",
        )
        val p = page()
        val vv = vitroView(p)
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }

        tab(vv, "Wrapped").performClick()
        idle()
        assertEquals(listOf("$base/wall-test/wrapped"), pageFallback()!!.loads)
        assertEquals(View.GONE, vv.visibility)
        assertEquals("no island started for a wrapper bound to fail", 0, islandOpens())

        p.load("$base/wall-test/custom-wrap")
        awaitMain("custom-wrap") { vv.visibility == View.VISIBLE && vv.currentViewIndex == 2 }
        assertEquals("all-custom wrapper stays an island", 1, islandOpens())
        assertEquals("no extra frontend load for all-custom wrapper", listOf("$base/wall-test/wrapped"), pageFallback()!!.loads)
    }

    @Test fun aReportingIslandInAViewWithNoPageIsOnlyRemembered() {
        // A view with no page (no onWebView) can't leave: it stays as it is, and builds no new island to ask again.
        val store = EntityStore()
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession(
            testSession(
                store = store,
                haBase = base,
                // As the engine's: the view's resources when the island's view was built.
                needsFrontend = { view, card, tags, owners -> vv.cardNeedsFrontend(card, tags, owners, view.resources) },
            ),
        )
        vv.setDashboard(LovelaceParser.parseDashboard(views(climateView)), null)
        activity.setContentView(vv)
        idle()
        val island = islandOf(vv, "custom:better-thermostat-normal-climate-card")
        island.handleIslandMessage(needsFrontend(dialTags, emptyList())) { throw AssertionError("no reply") }
        idle()
        assertNotNull(IslandFrontend.reason(emptyList(), "custom:better-thermostat-normal-climate-card"))
        assertTrue("the same island still draws", islandOf(vv, "custom:better-thermostat-normal-climate-card") === island)
    }

    // ---- The way back ----

    private val mapView = """{"title": "Map", "path": "map", "cards": [{"type": "map", "entities": ["light.lounge_lamp"]}]}"""
    private val areasView = """{"title": "Areas", "path": "areas", "strategy": {"type": "areas"}}"""

    @Test fun backFromAMapViewReturnsToTheNativeViewBeforeIt() {
        server.dashboardConfig = views(living, mapView)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)
        tab(vv, "Map").performClick()
        idle()
        val fp = pageFallback()!!
        assertEquals(View.VISIBLE, fp.view.visibility)

        // HA's frontend reports the map view it draws: no hand-back to Vitro (which would only send it here again).
        pageFallbackHost().onLocationChange("$base/wall-test/map")
        idle()
        assertEquals(View.GONE, vv.visibility)
        assertEquals("the map view loaded once", listOf("$base/wall-test/map"), fp.loads)

        // Back: HA's page has no history of its own, so it returns to the native view the tab tap left.
        p.goBack()
        idle()
        settleHandoff()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(View.GONE, fp.view.visibility)
        assertEquals(0, vv.currentViewIndex)
        assertEquals("$base/wall-test/living", host.locations.last())
    }

    @Test fun backAndReloadFromAStrategyViewReturnToTheNativeViewBeforeIt() {
        server.dashboardConfig = views(living, areasView)
        val p = page()
        p.load("$base/wall-test/living")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        val vv = vitroView(p)

        p.load("$base/wall-test/areas")
        idle()
        val fp = pageFallback()!!
        assertEquals(View.GONE, vv.visibility)
        assertTrue(p.canGoBack)

        // Reload dashboard returns to the native view, not to the strategy view the page shows.
        p.reload()
        idle()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(0, vv.currentViewIndex)
        assertEquals("not a reload of HA's page", 0, fp.reloads)

        // And Back from the strategy view does too.
        p.load("$base/wall-test/areas")
        idle()
        assertEquals(View.GONE, vv.visibility)
        p.goBack()
        idle()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(0, vv.currentViewIndex)
    }

    @Test fun startingOnAMapViewBackGoesToTheDashboardThePanelIsSetTo() {
        server.dashboardConfig = views(living, mapView)
        val p = page()
        p.load("$base/wall-test/map")
        awaitMain("fallback") { pageFallback() != null }
        val vv = vitroView(p)
        assertEquals(View.GONE, vv.visibility)

        // The map view is no return target: Back goes to the panel's dashboard (its living view).
        p.goBack()
        idle()
        assertEquals(View.VISIBLE, vv.visibility)
        assertEquals(0, vv.currentViewIndex)
    }

    @Test fun aStrategyDashboardHomeAssistantsFrontendReportsIsNotHandedBack() {
        server.dashboardConfig = JSONObject("""{"strategy": {"type": "original-states"}}""")
        val p = page()
        p.load("$base/wall-test")
        awaitMain("fallback") { pageFallback() != null }
        val fetches = server.commands("lovelace/config").size

        pageFallbackHost().onLocationChange("$base/wall-test/0")
        idle()
        assertEquals(View.GONE, vitroView(p).visibility)
        assertEquals("not fetched again", fetches, server.commands("lovelace/config").size)
        assertEquals(listOf("$base/wall-test"), pageFallback()!!.loads)
    }

    // ---- entities rows Vitro doesn't draw ----

    @Test fun aViewWithACustomRowShowsInHomeAssistantsFrontend() {
        server.dashboardConfig = views("""{"title": "Banner", "path": "banner", "cards": [{"type": "entities", "entities": [
            {"type": "custom:banner-row", "view": "0"}]}]}""")
        page().load("$base/wall-test/banner")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/banner"), pageFallback()!!.loads)
    }

    @Test fun everySpecialRowVitroDoesntDrawCountsAndTheOnesItDrawsDont() {
        fun reason(row: String) = WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "entities", "entities": ["light.a", $row]}]}""",
        )))
        for (t in listOf("climate-entity", "custom:template-entity-row")) {
            assertTrue(t, reason("""{"type": "$t", "name": "x", "entity": "light.b"}""")!!.startsWith("`entities` `entities[1].type: $t` isn't drawn natively"))
        }
        // In a conditional row too.
        assertEquals("`entities` `entities[1].row.type: custom:banner-row` isn't drawn natively: a row type Vitro doesn't draw as HA does (another domain's *-entity type or another custom row)", reason(
            """{"type": "conditional", "conditions": [], "row": {"type": "custom:banner-row", "view": "0"}}""",
        ))
        // The rows Vitro draws natively.
        for (domain in listOf(
            "input_number", "number", "input_select", "select", "script", "scene", "button", "input_button", "lock", "cover",
            "device_tracker", "person", "group", "remote", "vacuum", "alert", "event", "update", "timer",
            "media_player", "text", "input_text", "date", "time", "datetime", "input_datetime", "weather",
        )) {
            assertNull(domain, reason("\"$domain.x\""))
        }
        for (row in listOf(
            """{"type": "divider"}""", """{"type": "section", "label": "Lights"}""",
            """{"type": "attribute", "entity": "sun.sun", "attribute": "elevation", "suffix": "°"}""",
            """{"type": "simple-entity", "entity": "light.b"}""",
            """{"type": "toggle-entity", "entity": "binary_sensor.door"}""",
            """{"entity": "light.b"}""", "\"light.b\"", "\"sensor.b\"", "\"input_boolean.b\"",
            """{"type": "button", "name": "Go", "tap_action": {"action": "toggle"}}""",
            """{"type": "call-service", "name": "Ring", "action": "script.ring"}""",
            """{"type": "text", "name": "Wi-Fi", "text": "Guest"}""",
            """{"type": "weblink", "url": "https://example.com/"}""",
            """{"type": "cast", "view": "tv", "dashboard": "lovelace", "hide_if_unavailable": true}""",
            """{"type": "buttons", "entities": ["light.a", "light.b"]}""",
            """{"type": "conditional", "conditions": [{"condition": "state", "entity": "light.a", "state": "on"}], "row": {"type": "text", "name": "a", "text": "b"}}""",
        )) {
            assertNull(row, reason(row))
        }
        // An action can open Assist without moving the view to HA's frontend.
        assertNull(reason("""{"type": "button", "name": "Go", "double_tap_action": {"action": "toggle"}}"""))
        assertNull(reason("""{"type": "buttons", "entities": [{"entity": "light.a", "double_tap_action": {"action": "more-info"}}]}"""))
        for (gesture in listOf("tap_action", "hold_action", "double_tap_action")) {
            assertNull(reason("""{"type":"button","name":"Ask","$gesture":{"action":"assist"}}"""))
            assertNull(reason("""{"type":"buttons","entities":[{"entity":"light.a","$gesture":{"action":"assist"}}]}"""))
        }
        // In the cards an entity-filter builds too.
        assertNotNull(WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "entity-filter", "entities": ["light.a"], "card": {"type": "map"}}]}""",
        ))))
    }

    // ---- auto-entities' matches, checked at run time ----

    private fun autoEntitiesView(filter: String) =
        views("""{"title": "Auto", "path": "auto", "cards": [{"type": "custom:auto-entities", "filter": {"include": [$filter]}}]}""")

    private fun withEntity(id: String, state: String) {
        server.initialEntities = JSONObject(server.initialEntities.toString())
            .put(id, JSONObject("""{"s": "$state", "a": {"friendly_name": "Garage"}, "lc": 1700000000.0, "lu": 1700000000.0}"""))
    }

    @Test fun autoEntitiesMatchingOnlyRowsVitroDrawsStaysNative() {
        // A cover in the home, but the filter matches the lights only: every row is one Vitro draws.
        withEntity("cover.garage", "closed")
        server.dashboardConfig = autoEntitiesView("""{"domain": "light"}""")
        val p = page()
        p.load("$base/wall-test/auto")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        // auto-entities builds its rows from the states once they're in: wait for the row, not one turn of the looper.
        awaitMain("the matched light's row") { hasText(vitroView(p), "Lounge Lamp") }
        assertNull("no fallback page", pageFallback())
        assertEquals(View.VISIBLE, vitroView(p).visibility)
    }

    @Test fun autoEntitiesMatchingCoverRowsStaysNative() {
        withEntity("cover.garage", "closed")
        server.dashboardConfig = autoEntitiesView("""{"domain": "cover"}""")
        val p = page()
        p.load("$base/wall-test/auto")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        awaitMain("the matched cover") { hasText(vitroView(p), "Garage") }
        assertNull(pageFallback())
    }

    @Test fun autoEntitiesMatchingARowVitroDoesntDrawOpensTheViewInHomeAssistantsFrontend() {
        // The config passes the strict rule, but what it matches (a row with a color Vitro doesn't read) doesn't.
        withEntity("weather.garden", "closed")
        server.dashboardConfig = autoEntitiesView("""{"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}""")
        assertNull("the config alone is native", WebFallback.viewReason(LovelaceParser.parseView(0, server.dashboardConfig.getJSONArray("views").getJSONObject(0))))
        page().load("$base/wall-test/auto")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/auto"), pageFallback()!!.loads)
    }

    // A slow Home Assistant, or a slow panel: HA's first `subscribe_entities` event (every state) lands late. Held back
    // ([FakeHaServer.holdEntitySnapshot]) and sent by the test, before or after the view's wait for it runs out.

    /** The page has asked HA for every entity (an auto-entities view follows them all). */
    private fun awaitEveryEntitySubscribed() =
        awaitMain("every entity subscribed") { server.commands("subscribe_entities").any { !it.has("entity_ids") } }

    /** HA's held first event for every entity: its snapshot, on the newest connection. */
    private fun sendHeldSnapshot() {
        val id = server.sockets.last().received.last { it.optString("type") == "subscribe_entities" && !it.has("entity_ids") }.optInt("id")
        server.pushEvent(id, JSONObject().put("a", server.initialEntities))
    }

    /** The view's wait for its first states runs out ([VitroView.holdFirstBuildForStatesMs]): it builds without them. */
    private fun waitRunsOut() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))

    @Test fun anAutoEntitiesViewWaitsForItsStatesAndIsReadyWithItsRows() {
        // Built before its states, an auto-entities view would match nothing, and say it's ready with no rows.
        withEntity("cover.garage", "closed")
        server.holdEntitySnapshot = true
        server.dashboardConfig = autoEntitiesView("""{"domain": "light"}""")
        val p = page()
        p.load("$base/wall-test/auto")
        awaitEveryEntitySubscribed()
        idle()
        assertTrue("not ready before its states", host.messages("ready").isEmpty())

        sendHeldSnapshot()
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("no fallback page", pageFallback())
        assertTrue("its rows are there when it's ready", hasText(vitroView(p), "Lounge Lamp"))
    }

    @Test fun anAutoEntitiesViewWhoseLateStatesMatchARowVitroDoesntDrawOpensInHomeAssistantsFrontend() {
        withEntity("weather.garden", "closed")
        server.holdEntitySnapshot = true
        server.dashboardConfig = autoEntitiesView("""{"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}""")
        page().load("$base/wall-test/auto")
        awaitEveryEntitySubscribed()
        idle()
        assertNull(pageFallback())

        sendHeldSnapshot()
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/auto"), pageFallback()!!.loads)
    }

    @Test fun statesThatLandAfterTheWaitRanOutFillAnAutoEntitiesViewBuiltWithout() {
        withEntity("cover.garage", "closed")
        server.holdEntitySnapshot = true
        server.dashboardConfig = autoEntitiesView("""{"domain": "light"}""")
        val p = page()
        p.load("$base/wall-test/auto")
        awaitEveryEntitySubscribed()
        waitRunsOut()
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertFalse("built without states: nothing matched yet", hasText(vitroView(p), "Lounge Lamp"))

        sendHeldSnapshot()
        awaitMain("the matched row") { hasText(vitroView(p), "Lounge Lamp") }
        assertNull("no fallback page", pageFallback())
    }

    @Test fun statesThatLandAfterTheWaitRanOutAndMatchARowVitroDoesntDrawOpenTheViewInHomeAssistantsFrontend() {
        withEntity("weather.garden", "closed")
        server.holdEntitySnapshot = true
        server.dashboardConfig = autoEntitiesView("""{"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}""")
        page().load("$base/wall-test/auto")
        awaitEveryEntitySubscribed()
        waitRunsOut()
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        assertNull("nothing matched yet: native", pageFallback())

        sendHeldSnapshot()
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/auto"), pageFallback()!!.loads)
    }

    @Test fun anEntityThatAppearsAndMatchesARowVitroDoesntDrawSendsTheViewOnScreenToHomeAssistantsFrontend() {
        server.dashboardConfig = autoEntitiesView("""{"domain": "light"}, {"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}""")
        val p = page()
        p.load("$base/wall-test/auto")
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        idle()
        assertNull("only the lamp matches yet: native", pageFallback())

        // A weather joins Home Assistant: the filter matches it, and its row is one Vitro doesn't draw.
        server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject().put("a", JSONObject().put(
            "weather.garden", JSONObject("""{"s": "open", "a": {"friendly_name": "Garden"}, "lc": 1700000000.0, "lu": 1700000000.0}"""),
        )))
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/auto"), pageFallback()!!.loads)
    }

    @Test fun theMatchedRowsAreDecidedFromTheStatesOfNow() {
        val view = LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "vertical-stack", "cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "light"}, {"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}]}}]}]}""",
        ))
        val lamp = EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp"))
        val garden = EntityState("weather.garden", "closed", mapOf("friendly_name" to "Garden"))
        fun reason(vararg states: EntityState) = WebFallback.matchedRowsReason(view, IslandScripts.ANY, states.toList()) { id -> states.firstOrNull { it.entityId == id } }
        assertNull(reason(lamp))
        // The matches keep the states' order (HA's `hass.states`, where the lamp came first): the weather is the second row.
        assertEquals(
            true,
            reason(lamp, garden)!!.startsWith("a row `custom:auto-entities` matched: `entities` `entities[1].color` isn't drawn natively"),
        )
        // The weather gone again: native again (nothing is remembered).
        assertNull(reason(lamp))
        // A rule's own `options` are what the config can't check: a row option Vitro doesn't draw on a matched row
        // goes to HA's frontend.
        val options = LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "light", "options": {"color": "oklch(0.7 0.1 150)"}}]}}]}""",
        ))
        assertNull(WebFallback.viewReason(options))
        assertNotNull(WebFallback.matchedRowsReason(options, IslandScripts.ANY, listOf(lamp)) { lamp.takeIf { l -> l.entityId == it } })
    }

    @Test fun autoEntitiesChecksCoverOptionsOnceTheFilterMatches() {
        val garage = EntityState("cover.garage", "closed", mapOf("friendly_name" to "Garage"))
        fun reason(options: String): String? {
            val view = LovelaceParser.parseView(0, JSONObject(
                """{"cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "cover", "options": $options}]}}]}""",
            ))
            assertNull(WebFallback.viewReason(view))
            return WebFallback.matchedRowsReason(view, IslandScripts.ANY, listOf(garage)) { garage.takeIf { g -> g.entityId == it } }
        }
        assertNull(reason("""{"secondary_info": "last-changed"}"""))
        assertNull(reason("""{"state_color": false}"""))
        assertNotNull(reason("""{"color": "oklch(0.7 0.1 150)"}"""))
    }

    @Test fun autoEntitiesCanDrawAMatchedCoverAsATile() {
        val garage = EntityState("cover.garage", "closed", mapOf("friendly_name" to "Garage"))
        // With `card_param: cards`, check the matched card with its entity. Vitro can draw a cover tile.
        val tiles = LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "custom:auto-entities", "card_param": "cards", "card": {"type": "grid"}, "filter": {"include": [{"domain": "cover"}]}}]}""",
        ))
        assertNull(WebFallback.matchedRowsReason(tiles, IslandScripts.ANY, listOf(garage)) { garage.takeIf { g -> g.entityId == it } })
        // A view without auto-entities isn't walked.
        assertNull(WebFallback.matchedRowsReason(LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "tile", "entity": "cover.garage"}]}""")),
            IslandScripts.ANY, listOf(garage)) { null })
    }

    @Test fun aNestedAutoEntitiesHasItsOwnMatchesCheckedToo() {
        // The outer card matches lights; its `card:` is another auto-entities that adds weathers to the lights it's given.
        val view = LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "light"}]},
                "card": {"type": "custom:auto-entities", "filter": {"include": [{"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}]}}}]}""",
        ))
        val lamp = EntityState("light.lamp", "on", mapOf("friendly_name" to "Lamp"))
        val garden = EntityState("weather.garden", "closed", mapOf("friendly_name" to "Garden"))
        fun reason(v: dev.glassworks.engine.vitro.model.ViewConfig, vararg states: EntityState) =
            WebFallback.matchedRowsReason(v, IslandScripts.ANY, states.toList()) { id -> states.firstOrNull { it.entityId == id } }
        assertNull(reason(view, lamp))
        assertEquals(
            true,
            reason(view, lamp, garden)!!.startsWith("a row `custom:auto-entities` matched: `entities` `entities[1].color` isn't drawn natively"),
        )
        // Two levels down, inside a stack: the innermost one's weather is found as well.
        val deep = LovelaceParser.parseView(0, JSONObject(
            """{"cards": [{"type": "vertical-stack", "cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "light"}]},
                "card": {"type": "custom:auto-entities", "filter": {"include": [{"domain": "switch"}]},
                  "card": {"type": "custom:auto-entities", "filter": {"include": [{"domain": "weather", "options": {"color": "oklch(0.7 0.1 150)"}}]}}}}]}]}""",
        ))
        assertNull(reason(deep, lamp))
        assertNotNull(reason(deep, lamp, garden))
    }

    @Test fun theReportSaysAnAutoEntitiesViewIsNativeIfItsMatchedRowsAre() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "custom:auto-entities", "filter": {"include": [{"domain": "light"}]}}]}"""))
        val report = CompatChecker.check(view)
        assertTrue(report.format(), report.notes.any { it.second == WebFallback.MATCHED_ROWS_NOTE })
        assertTrue(report.format(), WebFallback.MATCHED_ROWS_NOTE in report.format())
    }

    // ---- View layouts ----

    @Test fun aViewLayoutVitroDoesntDrawGoesToTheFallbackAndHasLayoutsStayNative() {
        fun reason(type: String) = WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject(
            """{"type": "$type", "cards": [{"type": "tile", "entity": "light.a"}]}""",
        )))
        for (t in listOf("masonry", "panel", "sidebar", "sections", "custom:masonry-layout", "custom:grid-layout",
            "custom:horizontal-layout", "custom:vertical-layout")) {
            assertNull(t, reason(t))
        }
        assertEquals("a `custom:kiosk-layout` view (a layout Vitro doesn't draw)", reason("custom:kiosk-layout"))
        assertEquals("a `grid-layout` view (a layout Vitro doesn't draw)", reason("grid-layout"))
    }

    @Test fun aViewWithAnUnknownLayoutOpensInTheFallback() {
        server.dashboardConfig = views("""{"title": "Odd", "path": "odd", "type": "custom:kiosk-layout", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}""")
        page().load("$base/wall-test/odd")
        awaitMain("fallback") { pageFallback() != null }
        assertEquals(listOf("$base/wall-test/odd"), pageFallback()!!.loads)
    }

    // ---- Shortcut defaults only HA's frontend knows ----

    @Test fun aBlankShortcutLabelNeedsThePagesTitleEvenWithAnExplicitIcon() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[{"type":"shortcut","label":null,"icon":"mdi:home",
            "tap_action":{"action":"navigate","navigation_path":"/lovelace/kitchen"}}]}"""))
        assertEquals("a `shortcut` card that shows the page it opens by its title or icon", WebFallback.viewReason(view))
    }

    @Test fun aBlankShortcutIconNeedsTheServicesIconEvenWithAnExplicitLabel() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards":[{"type":"shortcut","icon":null,"label":"Lights out",
            "tap_action":{"action":"perform-action","perform_action":"light.turn_off"}}]}"""))
        assertEquals("a `shortcut` card that shows its action's name or icon", WebFallback.viewReason(view))
    }

    @Test fun aShortcutNamedByThePageItOpensGoesToTheFallback() {
        fun reason(card: String) = WebFallback.viewReason(LovelaceParser.parseView(0, JSONObject("""{"cards": [$card]}""")))
        assertEquals("a `shortcut` card that shows the page it opens by its title or icon",
            reason("""{"type": "shortcut", "tap_action": {"action": "navigate", "navigation_path": "/lovelace/kitchen"}}"""))
        assertEquals("a `shortcut` card that shows its action's name or icon",
            reason("""{"type": "shortcut", "label": "Lights out", "tap_action": {"action": "perform-action", "perform_action": "light.turn_off"}}"""))
        for (card in listOf(
            """{"type": "shortcut"}""",
            """{"type": "shortcut", "label": "Kitchen", "icon": "mdi:knife", "tap_action": {"action": "navigate", "navigation_path": "/lovelace/kitchen"}}""",
            """{"type": "shortcut", "tap_action": {"action": "navigate", "navigation_path": "/config/areas/area/kitchen"}}""",
            """{"type": "shortcut", "tap_action": {"action": "navigate", "navigation_path": "/config/automation"}}""",
            """{"type": "shortcut", "tap_action": {"action": "url", "url_path": "https://example.com/"}}""",
        )) {
            assertNull(card, reason(card))
        }
        for (gesture in listOf("tap_action", "hold_action", "double_tap_action")) {
            assertNull(reason("""{"type":"shortcut","$gesture":{"action":"assist"}}"""))
            assertNull(reason("""{"type":"shortcut","label":"Ask","icon":"mdi:microphone","$gesture":{"action":"assist","start_listening":true,"pipeline_id":"preferred"}}"""))
        }
        assertNull(reason("""{"type": "shortcut", "label": "Go", "icon": "mdi:home", "double_tap_action": {"action": "navigate", "navigation_path": "/x"}}"""))
        // HA's own pages can't be framed from a loopback page (HA sends X-Frame-Options: SAMEORIGIN).
        assertEquals("an `iframe` card of a Home Assistant page", reason("""{"type": "iframe", "url": "/local/plan.html"}"""))
        assertEquals("an `iframe` card of a Home Assistant page", reason("""{"type": "iframe", "url": "plan.html"}"""))
        assertNull(reason("""{"type": "iframe", "url": "https://example.com/"}"""))
        assertNull(reason("""{"type": "alert", "entity": "binary_sensor.d", "tap_action": {"action": "assist"}}"""))
        assertEquals("`statistic` `footer` isn't drawn natively", reason(
            """{"type": "statistic", "entity": "sensor.e", "stat_type": "change", "period": {}, "footer": {"type": "graph", "entity": "sensor.e"}}""",
        ))
        assertNull(reason("""{"type": "alert", "entity": "binary_sensor.d", "double_tap_action": {"action": "more-info"}}"""))
    }

    // ---- The compatibility checker says so ----

    @Test fun theCheckerReportsWhatHomeAssistantsFrontendShowsInsteadOfAnIsland() {
        val report = CompatChecker.check(LovelaceParser.parseDashboard(views(living, """{"title": "Map", "path": "map", "cards": [{"type": "map"}]}""")))
        assertEquals("only the native view's cards are listed", 1, report.entries.size)
        assertTrue(report.islands.isEmpty())
        assertEquals(listOf("view map" to "the built-in `map` card"), report.webPages)
        assertTrue(report.format(), report.format().contains("HA FRONTEND view map: the built-in `map` card"))
        assertFalse(report.format().contains("fully native"))

        val strategy = CompatChecker.check(LovelaceParser.parseDashboard(JSONObject("""{"strategy": {"type": "areas"}}""")))
        assertEquals("the dashboard", strategy.webPages.single().first)
    }

    // ---- Every built-in card HA has ----

    /**
     * Every card type Home Assistant 2026.11's frontend creates (`create-card-element.ts` in frontend 20261028.8: its
     * always-loaded and lazy-loaded types). Each one is either drawn natively, or sends its view to HA's frontend:
     * never an island (which can't draw built-in cards) and never an empty element.
     */
    private val ha202611CardTypes = listOf(
        // ALWAYS_LOADED_TYPES
        "entity", "entities", "button", "entity-button", "glance", "grid", "section", "light", "sensor", "thermostat",
        "weather-forecast", "tile", "heading",
        // LAZY_LOAD_TYPES
        "alarm-panel", "area", "calendar", "conditional", "empty-state", "energy-compare", "energy-carbon-consumed-gauge",
        "energy-date-selection", "energy-devices-graph", "energy-devices-detail-graph", "energy-distribution",
        "energy-gas-graph", "energy-water-graph", "energy-grid-neutrality-gauge", "energy-grid-balance",
        "energy-solar-consumed-gauge", "energy-self-sufficiency-gauge", "energy-solar-graph", "energy-sources-table",
        "energy-usage-graph", "energy-sankey", "water-sankey", "water-flow-sankey", "power-sources-graph", "power-sankey",
        // From 2026.12 on.
        "gas-sankey", "gas-flow-sankey", "timer-list",
        // From 2027.1 on.
        "energy-heat-graph", "energy-resource-graph", "heat-sankey", "energy-resource-sankey", "energy-resource-flow-sankey",
        "gas-devices-graph", "gas-devices-detail-graph", "water-devices-graph", "water-devices-detail-graph", "heat-devices-graph", "heat-devices-detail-graph",
        "entity-filter", "error", "home-summary", "shortcut", "discovered-devices", "repairs", "alert", "updates", "gauge",
        "history-graph", "horizontal-stack", "distribution", "humidifier", "iframe", "logbook", "map", "markdown", "clock",
        "date", "media-control", "picture-elements", "picture-entity", "picture-glance", "picture", "plant-status",
        "recovery-mode", "toggle-group", "todo-list", "shopping-list", "starting", "statistics-graph", "statistic",
        "vertical-stack",
    )

    @Test fun everyBuiltInCardOfHa2026_11IsNativeOrGoesToTheFallback() {
        assertEquals("the list has no duplicates", ha202611CardTypes.size, ha202611CardTypes.toSet().size)
        assertTrue(
            "Vitro's native set names only cards HA has: ${VitroSupport.CORE_CARD_TYPES - ha202611CardTypes.toSet()}",
            ha202611CardTypes.containsAll(VitroSupport.CORE_CARD_TYPES),
        )
        val store = EntityStore()
        store.putLocal(EntityState("light.lounge_lamp", "on", mapOf("friendly_name" to "Lounge Lamp")))
        val native = ArrayList<String>()
        val web = ArrayList<String>()
        for (type in ha202611CardTypes) {
            val card = JSONObject(minimalCard(type))
            val view = LovelaceParser.parseView(0, JSONObject().put("cards", org.json.JSONArray().put(card)))
            val reason = view.webFallbackReason
            if (type in VitroSupport.CORE_CARD_TYPES) {
                assertNull("$type is drawn natively", reason)
                assertFalse("$type is built native, not in an island", buildsAnIsland(store, card))
                native += type
            } else {
                assertEquals("$type goes to HA's frontend", "the built-in `$type` card", reason)
                web += type
            }
        }
        println("native: ${native.size} $native\nHA's frontend: ${web.size} $web")
        assertEquals(ha202611CardTypes.size, native.size + web.size)
    }

    /** A config each built-in type builds from; HA's own `getStubConfig` shapes, cut down. */
    private fun minimalCard(type: String): String = when (type) {
        "grid", "horizontal-stack", "vertical-stack" -> """{"type": "$type", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}"""
        "conditional" -> """{"type": "$type", "conditions": [], "card": {"type": "tile", "entity": "light.lounge_lamp"}}"""
        "entities", "glance", "entity-filter", "logbook", "history-graph", "statistics-graph", "map" ->
            """{"type": "$type", "entities": ["light.lounge_lamp"]}"""
        "picture-elements" -> """{"type": "$type", "image": "/local/plan.png", "elements": []}"""
        "picture-glance" -> """{"type": "$type", "image": "/local/plan.png", "entities": ["light.lounge_lamp"]}"""
        "picture" -> """{"type": "$type", "image": "/local/plan.png"}"""
        "statistic" -> """{"type": "$type", "entity": "sensor.energy", "stat_type": "change", "period": {"calendar": {"period": "month"}}}"""
        "plant-status" -> """{"type": "$type", "entity": "plant.fern"}"""
        "alert" -> """{"type": "$type", "entity": "binary_sensor.door"}"""
        "home-summary" -> """{"type": "$type", "summary": "light"}"""
        "updates", "repairs", "discovered-devices", "starting" -> """{"type": "$type"}"""
        "energy-distribution", "energy-grid-neutrality-gauge", "energy-self-sufficiency-gauge", "energy-solar-consumed-gauge",
        "energy-carbon-consumed-gauge", "energy-date-selection", "energy-compare",
        "energy-usage-graph", "energy-solar-graph", "energy-gas-graph", "energy-water-graph", "energy-devices-graph",
        "energy-devices-detail-graph", "power-sources-graph",
        "energy-sources-table", "energy-grid-balance", "energy-sankey", "power-sankey",
        "water-sankey", "gas-sankey", "water-flow-sankey", "gas-flow-sankey" -> """{"type": "$type"}"""
        "energy-heat-graph", "energy-resource-graph", "heat-sankey", "energy-resource-sankey", "energy-resource-flow-sankey",
        "gas-devices-graph", "gas-devices-detail-graph", "water-devices-graph", "water-devices-detail-graph", "heat-devices-graph", "heat-devices-detail-graph" -> """{"type": "$type", "resource": "heat"}"""
        "empty-state" -> """{"type": "$type", "title": "Welcome"}"""
        "timer-list" -> """{"type": "$type", "entity": "timer_list.kitchen"}"""
        "toggle-group", "distribution" -> """{"type": "$type", "entities": ["light.lounge_lamp"]}"""
        "iframe" -> """{"type": "$type", "url": "https://example.com/"}"""
        "date", "shortcut", "section" -> """{"type": "$type"}"""
        "shopping-list" -> """{"type": "$type"}"""
        "markdown" -> """{"type": "$type", "content": "Hello"}"""
        "heading" -> """{"type": "$type", "heading": "Lights"}"""
        "clock" -> """{"type": "$type"}"""
        "calendar" -> """{"type": "$type", "entities": ["calendar.home"]}"""
        "area" -> """{"type": "$type", "area": "lounge"}"""
        "todo-list" -> """{"type": "$type", "entity": "todo.shopping"}"""
        "sensor" -> """{"type": "$type", "entity": "sensor.power"}"""
        "thermostat" -> """{"type": "$type", "entity": "climate.lounge"}"""
        "humidifier" -> """{"type": "$type", "entity": "humidifier.lounge"}"""
        "weather-forecast" -> """{"type": "$type", "entity": "weather.home", "forecast_type": "daily"}"""
        "media-control" -> """{"type": "$type", "entity": "media_player.lounge"}"""
        "alarm-panel" -> """{"type": "$type", "entity": "alarm_control_panel.home"}"""
        else -> """{"type": "$type", "entity": "light.lounge_lamp"}"""
    }

    private fun buildsAnIsland(store: EntityStore, card: JSONObject): Boolean {
        val vv = VitroView(activity, store, Color.BLACK)
        vv.useTestSession(
            haBase = base,
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", org.json.JSONArray().put(
            JSONObject().put("cards", org.json.JSONArray().put(card)),
        ))), null)
        activity.setContentView(vv)
        idle()
        fun walk(v: View): Boolean = v is WebIslandCardView || (v is ViewGroup && (0 until v.childCount).any { walk(v.getChildAt(it)) })
        return walk(vv)
    }

    /** The tab whose label is [title]. */
    private fun tab(vv: VitroView, title: String): View {
        fun find(v: View): View? {
            if (v.isClickable && v.tag is Int && v is ViewGroup && hasText(v, title)) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return find(vv) ?: error("no tab $title")
    }

    private fun hasText(v: View, text: String): Boolean =
        text in drawnWords(v) || (v is ViewGroup && (0 until v.childCount).any { hasText(v.getChildAt(it), text) })
}
