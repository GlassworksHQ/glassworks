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
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Absolute Lovelace query links (`?more-info-entity-id=...`, `?conversation=1`, `?edit=1`) (#3456).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AbsoluteQueryLinkTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val start = "$base/wall-test/start"
    private val other = "$base/wall-test/other"
    private val living = "$base/wall-test/living"
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = start)

    private val lifecycle = Robolectric.buildActivity(Activity::class.java)
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = lifecycle.setup().get()
        host.trust = { true }
        server.haConfig.put("components", JSONArray().put("conversation"))
        server.dashboards = JSONArray()
            .put(JSONObject().put("url_path", "wall-test").put("title", "Wall"))
            .put(JSONObject().put("url_path", "dash-b").put("title", "Dash B"))
            .put(JSONObject().put("url_path", "web-only").put("title", "Web Only"))
        server.dashboardConfig = JSONObject(WALL_DASHBOARD)
        server.dashboardConfigs = mapOf(
            "dash-b" to JSONObject(DASH_B),
            "web-only" to JSONObject("""{"strategy":{"type":"areas"}}"""),
        )
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun engine(fb: RecordingEngine) = VitroEngine(
        fallback = fb, settings = { settings }, enabled = { true },
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
    ).also { engines += it }

    private fun page(e: VitroEngine): Page = e.open(activity, host, Color.BLACK).also {
        opened += it
        activity.setContentView(it.view)
        idle()
    }

    private fun readyPage(fb: RecordingEngine, url: String = start): Page = page(engine(fb)).also {
        it.load(url)
        awaitMain("ready") { host.portMessages.any { m -> m.optString("type") == "ready" } }
        host.portMessages.clear()
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    private fun RecordingEngine.fallbackOpen() = opens.single { it.background == Color.BLACK }
    private fun RecordingEngine.fallbackPage() = pages[opens.indexOf(fallbackOpen())]

    private fun assertNative(page: Page, fp: RecordingPage) {
        settleHandoff()
        assertEquals("the native view is in front", View.VISIBLE, vitroView(page).visibility)
        assertEquals("the fallback page is gone", View.GONE, fp.view.visibility)
    }

    private fun assertFallback(page: Page, fp: RecordingPage) {
        settleHandoff()
        assertEquals("the native view is gone", View.GONE, vitroView(page).visibility)
        assertEquals("the fallback page is in front", View.VISIBLE, fp.view.visibility)
    }

    private fun tapNavigate(page: Page, path: String, replace: Boolean = false) {
        val vv = vitroView(page)
        val ctx = vv.cardContext(ThemeResolver.resolve(vv.themeCatalog, true), vv.currentViewIndex)!!
        ctx.performAction(ActionConfig("navigate", navigationPath = path, replace = replace), null)
        idle()
    }

    @Test fun moreInfoQueryLinkOpensNativeSheetWhenSupportedAndKeepsCleanHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        val vv = vitroView(page)

        // Cross-view with default info tab -> switches to `living`, opens native MoreInfoSheet.
        tapNavigate(page, "/wall-test/living?more-info-entity-id=light.lounge_lamp")
        awaitMain("native More Info sheet opened") { vv.openSheet != null }
        assertTrue("no fallback opened for native More Info", fb.opens.none { it.background == Color.BLACK })
        assertEquals(living, host.locations.last())

        // Back closes the sheet, second Back goes to `start`.
        page.goBack()
        idle()
        assertNull("sheet closed", vv.openSheet)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())

        // Same-view with explicit `more-info-view=info` -> opens native sheet without duplicating `start`.
        tapNavigate(page, "/wall-test/start?more-info-entity-id=light.lounge_lamp&more-info-view=info")
        awaitMain("same-view native sheet opened") { vv.openSheet != null }
        assertTrue("still no fallback", fb.opens.none { it.background == Color.BLACK })
        page.goBack()
        idle()
        assertNull(vv.openSheet)
        assertFalse("no duplicate history entry on same view", page.canGoBack)
    }

    @Test fun moreInfoQueryLinkFallsBackViaDashboardHandBackForHaOnlyEntityAndNonInfoView() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)

        // Cross-view with HA-only entity (`person.alex`) -> opens fallback via DashboardHandBack.
        tapNavigate(page, "/wall-test/living?more-info-entity-id=person.alex")
        awaitMain("fallback opened for person.alex") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$living?more-info-entity-id=person.alex"), fp.loads.toList())
        assertFallback(page, fp)

        // HA strips then restores then closes the dialog -> hands back to `living`, Back goes to `start`.
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex")
        fpHost.onLocationChange(living)
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex&more-info-view=info")
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange(living)
        awaitMain("handed back to living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())

        // Non-info tab (`more-info-view=history`) -> opens fallback via DashboardHandBack even for native entity.
        tapNavigate(page, "/wall-test/living?more-info-entity-id=light.lounge_lamp&more-info-view=history")
        awaitMain("fallback opened for history tab") { fp.loads.lastOrNull() == "$living?more-info-entity-id=light.lounge_lamp&more-info-view=history" }
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?more-info-entity-id=light.lounge_lamp&more-info-view=history")
        fpHost.onLocationChange(living)
        idle()
        fpHost.onLocationChange("$living?more-info-entity-id=light.lounge_lamp&more-info-view=history")
        fpHost.onLocationChange(living)
        awaitMain("handed back after history tab close") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    @Test fun conversationQueryLinkUsesExistingAssistPathAndClearsParam() {
        val fb = RecordingEngine()
        val requests = mutableListOf<Boolean>()
        host.assist = { requests.add(it) }
        val page = readyPage(fb, start)

        // Same-view `?conversation=1` -> uses Assist pane, no fallback, clean URL, no duplicate Back entry.
        tapNavigate(page, "/wall-test/start?conversation=1")
        awaitMain("same-view assist opened") { requests.size == 1 }
        assertEquals(listOf(false), requests)
        assertTrue("no fallback when Assist pane handles it", fb.pages.isEmpty())
        assertEquals(start, host.locations.last())
        assertFalse("same-view conversation link adds no Back step", page.canGoBack)

        // Cross-view `?conversation=1` -> navigates to `living` (clean URL) and opens Assist pane.
        tapNavigate(page, "/wall-test/living?conversation=1")
        awaitMain("cross-view assist opened") { requests.size == 2 }
        assertEquals(listOf(false, false), requests)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())

        // Without an Assist pane -> uses AssistDialog's temporary overlay (`glassworks_assist=1`).
        host.assist = { false }
        tapNavigate(page, "/wall-test/other?conversation=1")
        awaitMain("assist dialog opened") { fb.pages.any { it.loads.any { u -> "glassworks_assist=1" in u } } }
        assertEquals(other, host.locations.last())
        assertTrue(page.canGoBack)
        page.goBack()
        idle()
        assertEquals(other, host.locations.last())
    }

    @Test fun editQueryLinkOpensInFrontendHandsBackOnDoneAndSkipsNonAdminOrYaml() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)

        // Cross-view `?edit=1` opens HA's frontend.
        tapNavigate(page, "/wall-test/living?edit=1")
        awaitMain("edit opened fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$living?edit=1"), fp.loads.toList())
        assertFallback(page, fp)

        // Real HA sequence: about:blank -> living?edit=1 -> living (hui-root clears edit) -> living?edit=1 (editMode=true) -> living (Done).
        fpHost.onLocationChange("about:blank")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        assertEquals("stays in HA editor without reload", 1, fp.loads.size)

        // Tapping Done removes ?edit=1 -> hands back natively to `living` (Finding 1).
        fpHost.onLocationChange(living)
        awaitMain("handed back to living on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back from living goes to start without reopening editor", start, host.locations.last())

        // Finding 2a: edit `living`, switch to `other?edit=1` in HA's editor, Done (`other`), Back -> `start`.
        tapNavigate(page, "/wall-test/living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange("$other?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(other)
        awaitMain("handed back to other on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back after edit-switch-Done goes to start", start, host.locations.last())

        // Finding 2b: `/wall-test?edit=1` (no view path), Done (`/wall-test/start`), Back must not reopen edit or repeat start.
        tapNavigate(page, "/wall-test?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange("$base/wall-test?edit=1")
        fpHost.onLocationChange(start)
        fpHost.onLocationChange("$start?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(start)
        awaitMain("handed back to start on root edit Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(start, host.locations.last())
        assertFalse("no edit URL or duplicate start left in Back history", page.canGoBack)

        // Finding 2c: edit `living`, go to `/energy` in HA, then to Vitro `other`, Back -> `start` (never `living?edit=1`).
        tapNavigate(page, "/wall-test/living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange("$base/energy")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(other)
        awaitMain("handed back to other after energy") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back after edit -> energy -> other goes to start", start, host.locations.last())
    }

    @Test fun editQueryLinkStaysNativeForNonAdminAndYamlDashboard() {
        // Finding 1: non-admin user -> drop `?edit=1` and stay native.
        server.currentUser = JSONObject().put("id", "u-guest").put("name", "Guest").put("is_admin", false)
        val fbNonAdmin = RecordingEngine()
        val pageNonAdmin = readyPage(fbNonAdmin, start)
        awaitMain("currentUser arrived") { vitroView(pageNonAdmin).currentUserId() == "u-guest" }
        tapNavigate(pageNonAdmin, "/wall-test/living?edit=1")
        awaitMain("non-admin landed on living") { host.locations.lastOrNull() == living }
        settleHandoff()
        assertTrue("non-admin ?edit=1 stays native", fbNonAdmin.opens.none { it.background == Color.BLACK })
        assertEquals(View.VISIBLE, vitroView(pageNonAdmin).visibility)

        // Finding 1: YAML-mode dashboard -> drop `?edit=1` and stay native even for admin.
        server.currentUser = JSONObject().put("id", "u-admin").put("name", "Admin").put("is_admin", true)
        server.yamlPanels = setOf("wall-test")
        val fbYaml = RecordingEngine()
        val pageYaml = readyPage(fbYaml, start)
        awaitMain("get_panels arrived") { vitroView(pageYaml).header.yamlDashboard() }
        tapNavigate(pageYaml, "/wall-test/living?edit=1")
        awaitMain("yaml dashboard landed on living") { host.locations.lastOrNull() == living }
        settleHandoff()
        assertTrue("YAML dashboard ?edit=1 stays native", fbYaml.opens.none { it.background == Color.BLACK })
        assertEquals(View.VISIBLE, vitroView(pageYaml).visibility)
    }

    @Test fun unknownMoreInfoViewStaysNativeAndCombinedConversationAndMoreInfoActOnBoth() {
        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = readyPage(fb, start)
        val vv = vitroView(page)

        // Finding 7: unknown `more-info-view` counts as `info` in HA -> stays native.
        tapNavigate(page, "/wall-test/living?more-info-entity-id=light.lounge_lamp&more-info-view=unknown_tab")
        awaitMain("native sheet opened for unknown more-info-view") { vv.openSheet != null }
        assertTrue("no fallback for unknown more-info-view", fb.opens.none { it.background == Color.BLACK })
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()

        // Finding 8: `?conversation=1&more-info-entity-id=...` acts on BOTH Assist and More Info.
        tapNavigate(page, "/wall-test/other?conversation=1&more-info-entity-id=light.lounge_lamp")
        awaitMain("both More Info and Assist opened") { vv.openSheet != null && assistRequests.size == 1 }
        assertTrue("no fallback for native entity + conversation", fb.opens.none { it.background == Color.BLACK })
        assertEquals(other, host.locations.last())
    }

    @Test fun overviewQueryLinkSurvivesHomePanelRedirectAndDoesNotFireOnPreviousDashboard() {
        // Finding 5: Overview -> Home panel redirect keeps `?conversation=1` and delivers Assist on `/home`.
        server.missingDashboards = setOf("lovelace")
        server.haConfig.put("components", JSONArray().put("conversation"))
        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = page(engine(fb))
        page.load("$base/?conversation=1")
        awaitMain("Assist opened after Overview -> Home redirect") { assistRequests.size == 1 }
        assertTrue("redirected to /home (was ${host.locations.lastOrNull()})", host.locations.lastOrNull()?.startsWith("$base/home") == true)

        // Finding 6: pending action tied to target dashboard must not fire on previous view's delayed onMetrics.
        server.missingDashboards = setOf("missing")
        server.holdEntitySnapshot = true
        val fb2 = RecordingEngine()
        val assist2 = mutableListOf<Boolean>()
        host.assist = { assist2.add(it) }
        val page2 = page(engine(fb2))
        page2.load(start)
        val vv2 = vitroView(page2)
        awaitMain("wall-test config arrived while waiting on states") { vv2.dashboard != null }
        val prevMetrics = vv2.onMetrics
        server.holdTypes += "lovelace/config"
        tapNavigate(page2, "/dash-b/plain?conversation=1")
        // Late onMetrics from wall-test's view 0 while dash-b is still fetching must not fire dash-b's pending Assist.
        prevMetrics?.invoke(dev.glassworks.engine.vitro.ui.VitroMetrics(viewIndex = 0))
        idle()
        assertEquals("pending Assist must not fire on previous dashboard's view", 0, assist2.size)
        server.holdEntitySnapshot = false
        server.release("lovelace/config")
        awaitMain("Assist fires once dash-b/plain actually builds") { assist2.size == 1 }
        assertEquals("$base/dash-b/plain", host.locations.last())
    }

    @Test fun coldStartOnEditQueryLinkOpensInFrontendAndBackReturnsToBareView() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$living?edit=1")
        awaitMain("cold start edit opened fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$living?edit=1"), fp.loads.toList())
        assertFallback(page, fp)

        // HA clears `?edit=1` -> enters edit mode (`?edit=1`) -> stays in fallback.
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        settleHandoff()
        assertFallback(page, fp)

        // Back returns to bare `living` natively.
        assertTrue(page.canGoBack)
        page.goBack()
        awaitMain("back to native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    @Test fun queryMatchingUsesParsedParametersNotSubstringsAndHonorsEditPrecedence() {
        // FallbackReturn.inFrontendWorkflow must parse query params, not match substrings.
        assertTrue(FallbackReturn.inFrontendWorkflow("$living?edit=1"))
        assertTrue(FallbackReturn.inFrontendWorkflow("$living?a=1&edit=1&b=2"))
        assertTrue(FallbackReturn.inFrontendWorkflow("$living?more-info-entity-id=light.desk"))
        assertTrue(FallbackReturn.inFrontendWorkflow("$base/?auth_callback=1&code=abc"))
        assertTrue(FallbackReturn.inFrontendWorkflow("$base/?auth_callback"))

        assertFalse("myedit=1 is not edit=1", FallbackReturn.inFrontendWorkflow("$living?myedit=1"))
        assertFalse("edit=0 is not edit=1", FallbackReturn.inFrontendWorkflow("$living?edit=0"))
        assertFalse("edit=10 is not edit=1", FallbackReturn.inFrontendWorkflow("$living?edit=10"))
        assertFalse("edit= is not edit=1", FallbackReturn.inFrontendWorkflow("$living?edit="))
        assertFalse("empty more-info-entity-id", FallbackReturn.inFrontendWorkflow("$living?more-info-entity-id="))
        assertFalse("prefixed more-info-entity-id", FallbackReturn.inFrontendWorkflow("$living?xmore-info-entity-id=light.desk"))
        assertFalse("prefixed auth_callback", FallbackReturn.inFrontendWorkflow("$base/?xauth_callback=1"))
        assertFalse("value containing edit=1", FallbackReturn.inFrontendWorkflow("$living?note=edit%3D1"))

        // Non-matching query params stay native and do not open Assist, More Info or fallback.
        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = readyPage(fb, start)
        for (path in listOf(
            "/wall-test/other?myedit=1",
            "/wall-test/other?edit=0",
            "/wall-test/other?conversation=0",
            "/wall-test/other?myconversation=1",
            "/wall-test/other?more-info-entity-id=",
            "/wall-test/other?xmore-info-entity-id=light.lounge_lamp",
        )) {
            tapNavigate(page, path)
            settleHandoff()
            assertTrue("$path stays native", fb.opens.none { it.background == Color.BLACK })
            assertNull("$path opens no More Info sheet", vitroView(page).openSheet)
            assertTrue("$path opens no Assist", assistRequests.isEmpty())
        }

        // HA checks `if (edit === "1") ... else if (conversation === "1")`: edit wins over conversation.
        tapNavigate(page, "/wall-test/living?edit=1&conversation=1")
        awaitMain("edit wins over conversation") { fb.opens.any { it.background == Color.BLACK } }
        assertTrue("Assist not opened when edit=1 wins", assistRequests.isEmpty())
        assertEquals(listOf("$living?edit=1&conversation=1"), fb.fallbackPage().loads.toList())
    }

    @Test fun crossDashboardAndWebOnlyQueryLinksWorkAndPreserveQueryOnFallback() {
        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = readyPage(fb, start)
        val vv = vitroView(page)

        // Cross-dashboard native More Info link.
        tapNavigate(page, "/dash-b/room?more-info-entity-id=light.lounge_lamp")
        awaitMain("cross-dashboard native sheet opened") { vv.openSheet != null }
        assertTrue("no fallback for cross-dashboard native More Info", fb.opens.none { it.background == Color.BLACK })
        assertEquals("$base/dash-b/room", host.locations.last())
        page.goBack()
        idle()
        assertNull(vv.openSheet)

        // Cross-dashboard `?conversation=1` opens Assist over `dash-b/room` (clean URL).
        tapNavigate(page, "/wall-test/start")
        awaitMain("back on start") { host.locations.lastOrNull() == start }
        tapNavigate(page, "/dash-b/room?conversation=1")
        awaitMain("cross-dashboard assist opened") { assistRequests.size == 1 }
        assertEquals("$base/dash-b/room", host.locations.last())

        // Web-only strategy dashboard with `?more-info-entity-id=...`: HA's frontend receives the original query URL.
        tapNavigate(page, "/web-only/0?more-info-entity-id=light.lounge_lamp")
        awaitMain("web-only fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        assertEquals(listOf("$base/web-only/0?more-info-entity-id=light.lounge_lamp"), fb.fallbackPage().loads.toList())
    }

    private companion object {
        const val WALL_DASHBOARD = """{
            "title": "Wall",
            "views": [
                {"title": "Start", "path": "start", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Other", "path": "other", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}
            ]
        }"""

        const val DASH_B = """{
            "title": "Dash B",
            "views": [
                {"title": "Room", "path": "room", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Plain", "path": "plain", "cards": [{"type": "markdown", "content": "Plain"}]}
            ]
        }"""
    }
}
