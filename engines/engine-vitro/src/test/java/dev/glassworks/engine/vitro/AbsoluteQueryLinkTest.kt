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
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HeaderAction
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
import java.time.Duration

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
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private inner class HelperDoc(private val fpHost: PageHost, override val url: String, override val topLevel: Boolean = true) : PagePort {
        val asked = ArrayList<String>()
        override fun post(message: JSONObject) {
            asked += message.optString("type")
            if (message.has("seq")) fpHost.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")))
        }
        fun says(type: String) { fpHost.onPortMessage(this, JSONObject().put("type", type)); idle() }
    }

    private fun connectHelper(fpHost: PageHost, url: String): HelperDoc = HelperDoc(fpHost, url).also {
        fpHost.onPageStart(url)
        fpHost.onConnect(it)
        idle()
    }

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

    @Test fun backFromBrowseMediaReturnsToTheDashboardViewThatOpenedIt() {
        val fb = RecordingEngine()
        val page = readyPage(fb, living)
        val path = "/media-browser/media_player.lounge"
        tapNavigate(page, path)
        awaitMain("media browser") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        assertEquals(base + path, fp.loads.last())
        val fpHost = fb.fallbackOpen().host
        fpHost.onLocationChange(base + path)
        connectHelper(fpHost, base + path).says("ready")
        assertFallback(page, fp)
        assertTrue(page.canGoBack)
        page.goBack()
        awaitMain("back to the original dashboard") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    /** A link in Home Assistant's own dialog, on a panel with its sidebar: the page stays, as any page of its does (#4302). */
    @Test fun aLinkInHomeAssistantsDialogStaysOpenWithItsSidebarAndTheUsualWaysLeadBack() {
        val device = "$base/config/devices/device/a"
        for (way in listOf("Back", "the idle return")) {
            host.portMessages.clear()
            val fb = RecordingEngine()
            val page = readyPage(fb, start)
            vitroView(page).header.hideSidebar = false
            tapNavigate(page, "/wall-test/living?more-info-entity-id=person.alex")
            awaitMain("Home Assistant's dialog") { fb.opens.any { it.background == Color.BLACK } }
            val fp = fb.fallbackPage()
            val fpHost = fb.fallbackOpen().host
            val dialog = "$living?more-info-entity-id=person.alex&more-info-view=info"
            fpHost.onLocationChange(dialog)
            connectHelper(fpHost, dialog)
            fpHost.onLocationChange(living)
            fpHost.onLocationChange(dialog)
            idle()
            fpHost.onLocationChange(living)
            fpHost.onLocationChange(device)
            after(3_000)
            assertFallback(page, fp)
            assertEquals(way, device, host.locations.last())
            if (way == "Back") page.goBack() else page.loadHome(start)
            idle()
            assertNative(page, fp)
            // Back: the dashboard under the dialog. The idle return: the one it's told to.
            assertEquals(way, if (way == "Back") living else start, host.locations.last())
        }
    }

    @Test fun aLinkInHomeAssistantsDialogBringsTheDashboardBackWithoutItsSidebar() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living?more-info-entity-id=person.alex")
        awaitMain("Home Assistant's dialog") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex&more-info-view=info")
        idle()
        // Without the page's own address in between: the order that let people out.
        fpHost.onLocationChange("$base/config/devices/device/a")
        awaitMain("the dashboard") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        assertFalse("the host never hears of that page", host.locations.any { it != null && "/config" in it })
    }

    /** The panel's owner has a panel at a path like a dashboard's, and someone may go elsewhere just as the dashboard comes back (#4302). */
    @Test fun aPanelIsAWayOutTooAndANewNavigationGoesFirst() {
        server.otherPanels = mapOf("office-tools" to "iframe")
        for (elsewhere in listOf(false, true)) {
            val fb = RecordingEngine()
            val page = readyPage(fb, start)
            tapNavigate(page, "/wall-test/living?more-info-entity-id=person.alex")
            awaitMain("Home Assistant's dialog") { fb.opens.any { it.background == Color.BLACK } }
            val fp = fb.fallbackPage()
            val fpHost = fb.fallbackOpen().host
            fpHost.onLocationChange("$living?more-info-entity-id=person.alex&more-info-view=info")
            idle()
            fpHost.onLocationChange("$base/office-tools")
            if (!elsewhere) {
                awaitMain("the dashboard") { vitroView(page).visibility == View.VISIBLE }
                assertNative(page, fp)
                continue
            }
            page.load("$base/todo")
            after(3_000)
            assertFallback(page, fp)
            assertEquals("$base/todo", fp.loads.last())
        }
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

    private fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** `more-info-view=details` is Vitro's for every entity and everybody. Its arrow leads to the entity's dialog, Home Assistant's own for a person. */
    @Test fun aLinkToAnEntitysDetailsStaysNative() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        val vv = vitroView(page)
        for (entity in listOf("light.lounge_lamp", "person.alex")) {
            tapNavigate(page, "/wall-test/living?more-info-entity-id=$entity&more-info-view=details")
            awaitMain("$entity's details opened") { vv.openSheet != null }
            assertTrue("no page of Home Assistant's", fb.opens.none { it.background == Color.BLACK })
            assertTrue("private", dev.glassworks.engine.ShowsPrivate.on(vv.openSheet))
            val arrow = all(vv.openSheet!!).single { it.isClickable && it.contentDescription == dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.back_to_info") }
            arrow.performClick()
            if (entity == "person.alex") break
            idle()
            assertNotNull("the dialog itself", vv.openSheet)
            assertFalse(dev.glassworks.engine.ShowsPrivate.on(vv.openSheet))
            page.goBack()
            idle()
            assertNull(vv.openSheet)
        }
        awaitMain("a person's dialog is Home Assistant's") { fb.opens.any { it.background == Color.BLACK } }
        assertEquals("$living?more-info-entity-id=person.alex", fb.fallbackPage().loads.last())
    }

    /** A tapped address can carry a signature (an attribute's, #2473): the log has none of it, nor when it can't be opened. */
    @Test fun aTappedAddressIsInNoLogLine() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        val ctx = vitroView(page).let { it.cardContext(ThemeResolver.resolve(it.themeCatalog, true), it.currentViewIndex)!! }
        val secret = "not-to-be-seen"
        val home = start.substringBefore("/wall-test")
        org.robolectric.shadows.ShadowLog.clear()
        for (address in listOf(
            "https://pictures.example/a.jpg?sig=$secret", "https://user:$secret@pictures.example/$secret#$secret", "$home/api/image/$secret?authSig=$secret",
            "$home/wall-test/living?authSig=$secret", "https://no such place/$secret", "http://[$secret", "https://%$secret",
        )) {
            ctx.performAction(ActionConfig("url", urlPath = address), null)
            idle()
            fb.opens.lastOrNull { it.background == Color.BLACK }?.host?.let { h -> h.onPageStart(address); h.onLocationChange(address); h.onPageStop(false) }
            idle()
        }
        assertTrue("one of them opened", fb.pages.any { p -> p.loads.any { secret in it } })
        for (l in org.robolectric.shadows.ShadowLog.getLogs()) assertFalse("${l.tag}: ${l.msg}", secret in l.msg.orEmpty() || secret in l.throwable?.toString().orEmpty())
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

        // Real HA sequence: about:blank -> living?edit=1 -> living (hui-root clears edit) -> living?edit=1 (editMode=true) -> living (Done + frontendIdle).
        val doc1 = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("about:blank")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        doc1.says("ready")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        assertEquals("stays in HA editor without reload", 1, fp.loads.size)

        // Tapping Done removes ?edit=1 and page confirms frontendIdle -> hands back natively to `living`.
        fpHost.onLocationChange(living)
        doc1.says("frontendIdle")
        awaitMain("handed back to living on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back from living goes to start without reopening editor", start, host.locations.last())

        // Finding 2a: edit `living`, switch to `other?edit=1` (with HA's strip-and-restore), Done (`other` + frontendIdle), Back -> `start`.
        tapNavigate(page, "/wall-test/living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        val doc2 = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        doc2.says("ready")
        fpHost.onLocationChange("$other?edit=1")
        fpHost.onLocationChange(other)
        fpHost.onLocationChange("$other?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(other)
        doc2.says("frontendIdle")
        awaitMain("handed back to other on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back after edit-switch-Done goes to start", start, host.locations.last())

        // Finding 2b: `/wall-test?edit=1` (no view path) with HA's fill-in + strip-and-restore, Done (`/wall-test/start` + frontendIdle).
        tapNavigate(page, "/wall-test?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        val doc3 = connectHelper(fpHost, "$base/wall-test?edit=1")
        fpHost.onLocationChange("$base/wall-test?edit=1")
        fpHost.onLocationChange("$start?edit=1")
        fpHost.onLocationChange(start)
        fpHost.onLocationChange("$start?edit=1")
        doc3.says("ready")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(start)
        doc3.says("frontendIdle")
        awaitMain("handed back to start on root edit Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(start, host.locations.last())
        assertFalse("no edit URL or duplicate start left in Back history", page.canGoBack)

        // Finding 2c: edit `living`, go to `/todo` in HA, then to Vitro `other`, Back -> `start` (never `living?edit=1`).
        tapNavigate(page, "/wall-test/living?edit=1")
        settleHandoff()
        assertFallback(page, fp)
        val doc4 = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        doc4.says("ready")
        fpHost.onLocationChange("$base/todo")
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

    @Test fun editQueryLinkSurvivesStripAndRestoreDuringEditingAndHandsBackOnlyWhenPageConfirmsIdle() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)

        // Open `?edit=1` on `living`.
        tapNavigate(page, "/wall-test/living?edit=1")
        awaitMain("edit opened fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        val doc = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        doc.says("ready")
        assertFallback(page, fp)

        // 1. View-tab switch in editor: HA emits `/other?edit=1`, strips to `/other`, then restores `/other?edit=1`.
        // Even if the main looper drains on `/other` before HA restores `?edit=1`, Vitro must NOT rip the editor away.
        fpHost.onLocationChange("$other?edit=1")
        fpHost.onLocationChange(other)
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$other?edit=1")
        idle()
        assertFallback(page, fp)

        // 2. Closing raw config editor: `hui-root` remounts, strips to `/other`, then restores `/other?edit=1`.
        fpHost.onLocationChange(other)
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$other?edit=1")
        idle()
        assertFallback(page, fp)

        // 3. Page reload while editing: new document connects and sends ready; strip-and-restore stays in editor.
        val doc2 = connectHelper(fpHost, "$other?edit=1")
        fpHost.onLocationChange("$other?edit=1")
        fpHost.onLocationChange(other)
        doc2.says("ready")
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$other?edit=1")
        idle()
        assertFallback(page, fp)

        // 4. Done: HA drops `?edit=1` and the page confirms `frontendIdle` -> hands back natively to `other`, Back -> `start`.
        fpHost.onLocationChange(other)
        idle()
        assertFallback(page, fp)
        assertTrue("helper was asked whenIdle", "whenIdle" in doc2.asked)
        doc2.says("frontendIdle")
        awaitMain("handed back to other on frontendIdle") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back from other goes to start", start, host.locations.last())

        // 5. Root link `/wall-test?edit=1`: HA fills in `/wall-test/start?edit=1`, strips to `/wall-test/start`,
        // then restores `/wall-test/start?edit=1`; must stay in editor until Done + `frontendIdle`.
        tapNavigate(page, "/wall-test?edit=1")
        idle()
        val doc3 = connectHelper(fpHost, "$base/wall-test?edit=1")
        fpHost.onLocationChange("$base/wall-test?edit=1")
        fpHost.onLocationChange("$start?edit=1")
        doc3.says("ready")
        fpHost.onLocationChange(start)
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$start?edit=1")
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange(start)
        doc3.says("frontendIdle")
        awaitMain("handed back to start on root edit Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(start, host.locations.last())
        assertFalse("no duplicate start or edit URL in history", page.canGoBack)
    }

    @Test fun editQueryLinkWithoutHelperOrOnColdStartNonAdminDoesNotStrandPanel() {
        // 1. Cold start as non-admin with `?edit=1`: `canEdit` is unknown at load time, HA strips `?edit=1`
        // and never restores it, page confirms `frontendIdle` -> hands back natively instead of stranding.
        server.currentUser = JSONObject().put("id", "u-guest").put("name", "Guest").put("is_admin", false)
        val fbCold = RecordingEngine(paints = false)
        val coldPage = page(engine(fbCold))
        coldPage.load("$living?edit=1")
        awaitMain("cold start edit opened fallback") { fbCold.opens.any { it.background == Color.BLACK } }
        val fpCold = fbCold.fallbackPage()
        val fpColdHost = fbCold.fallbackOpen().host
        val coldDoc = connectHelper(fpColdHost, "$living?edit=1")
        fpColdHost.onLocationChange("$living?edit=1")
        fpColdHost.onLocationChange(living)
        coldDoc.says("ready")
        assertTrue("asked whenIdle on cold-start ?edit=1", "whenIdle" in coldDoc.asked)
        coldDoc.says("frontendIdle")
        awaitMain("cold start non-admin returned to native living") { vitroView(coldPage).visibility == View.VISIBLE }
        assertNative(coldPage, fpCold)
        assertEquals(living, host.locations.last())

        // 2. Stored strategy (`original-states`) YAML editor closed unsaved without any URL change:
        // stays in HA while `hui-editor` is open, returns natively once page sends `frontendIdle`.
        server.currentUser = JSONObject().put("id", "u-admin").put("name", "Admin").put("is_admin", true)
        val fbStrat = RecordingEngine(paints = false)
        val stratPage = readyPage(fbStrat, start)
        tapNavigate(stratPage, "/wall-test/living?edit=1")
        awaitMain("strategy edit opened fallback") { fbStrat.opens.any { it.background == Color.BLACK } }
        val fpStrat = fbStrat.fallbackPage()
        val fpStratHost = fbStrat.fallbackOpen().host
        val stratDoc = connectHelper(fpStratHost, "$living?edit=1")
        fpStratHost.onLocationChange("$living?edit=1")
        fpStratHost.onLocationChange(living)
        stratDoc.says("ready")
        after(5_000)
        assertFallback(stratPage, fpStrat)
        stratDoc.says("frontendIdle")
        awaitMain("returned natively when strategy YAML editor closed unsaved") { vitroView(stratPage).visibility == View.VISIBLE }
        assertNative(stratPage, fpStrat)

        // 3. Without a page helper connected, HA's page keeps the panel after `?edit=1` is stripped (never stealing
        // unsaved edits in Take Control / Raw YAML editor on a timer); Back returns cleanly to native `start`, and
        // connecting the helper later still asks `whenIdle` and hands back once `frontendIdle` arrives (#3550).
        val fbNoHelper = RecordingEngine(paints = false)
        val nhPage = readyPage(fbNoHelper, start)
        tapNavigate(nhPage, "/wall-test/living?edit=1")
        awaitMain("no-helper edit opened fallback") { fbNoHelper.opens.any { it.background == Color.BLACK } }
        val fpNh = fbNoHelper.fallbackPage()
        val fpNhHost = fbNoHelper.fallbackOpen().host
        fpNhHost.onLocationChange("$living?edit=1")
        fpNhHost.onLocationChange(living)
        // Past both the old 2 s timer and the 10 s curtain cap: HA's page stays in front without a helper.
        after(11_000)
        assertFallback(nhPage, fpNh)
        nhPage.goBack()
        awaitMain("Back returns cleanly from no-helper edit") { vitroView(nhPage).visibility == View.VISIBLE }
        assertNative(nhPage, fpNh)
        assertEquals(start, host.locations.last())

        // If the helper connects after `?edit=1` was already stripped, `onEditConnected` asks `whenIdle` and hands back.
        tapNavigate(nhPage, "/wall-test/living?edit=1")
        awaitMain("second no-helper edit opened") { fpNh.loads.size == 2 }
        fpNhHost.onPageStart("$living?edit=1")
        fpNhHost.onLocationChange("$living?edit=1")
        fpNhHost.onLocationChange(living)
        after(11_000)
        assertFallback(nhPage, fpNh)
        val lateDoc = HelperDoc(fpNhHost, living)
        fpNhHost.onConnect(lateDoc)
        idle()
        assertTrue("late helper asked whenIdle", "whenIdle" in lateDoc.asked)
        lateDoc.says("frontendIdle")
        awaitMain("late helper frontendIdle handed back to native living") { vitroView(nhPage).visibility == View.VISIBLE }
        assertNative(nhPage, fpNh)
        assertEquals(living, host.locations.last())

        // 4. Late `auth/current_user` arriving after `?edit=1` already opened in fallback (warm-start / race)
        // confirms non-admin and immediately hands back to native `living` even before HA finishes loading.
        server.currentUser = JSONObject().put("id", "u-late").put("name", "Late Guest").put("is_admin", false)
        server.holdTypes += "auth/current_user"
        val fbLate = RecordingEngine(paints = false)
        val latePage = readyPage(fbLate, start)
        tapNavigate(latePage, "/wall-test/living?edit=1")
        awaitMain("late non-admin edit opened fallback") { fbLate.opens.any { it.background == Color.BLACK } }
        val fpLate = fbLate.fallbackPage()
        server.release("auth/current_user")
        awaitMain("late currentUser handed back non-admin edit") { vitroView(latePage).visibility == View.VISIBLE && host.locations.lastOrNull() == living }
        assertNative(latePage, fpLate)
    }

    @Test fun backAfterConversationAndMoreInfoOnHaDrawnViewReturnsToPlainView() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        val webView = "$base/wall-test/web-view"

        // 1. `B?conversation=1` on a view HA draws -> close Assist -> navigate to native `other` -> Back loads plain `B`, second Back -> `start`.
        tapNavigate(page, "/wall-test/web-view?conversation=1")
        awaitMain("web-view?conversation=1 opened in fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$webView?conversation=1"), fp.loads.toList())
        fpHost.onLocationChange(webView)
        settleHandoff()
        fpHost.onLocationChange(other)
        awaitMain("handed back to native other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        page.goBack()
        awaitMain("Back opened plain web-view") { fp.loads.size == 2 }
        assertEquals("Back must not reopen ?conversation=1", webView, fp.loads.last())
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals("second Back returns to start", start, host.locations.last())

        // 2. `B?more-info-entity-id=...` on a view HA draws -> close More Info -> navigate to native `other` -> Back loads plain `B` (not skipping `B`!), second Back -> `start`.
        tapNavigate(page, "/wall-test/web-view?more-info-entity-id=light.lounge_lamp&more-info-view=history")
        awaitMain("web-view?more-info opened in fallback") { fp.loads.size == 3 }
        assertEquals("$webView?more-info-entity-id=light.lounge_lamp&more-info-view=history", fp.loads.last())
        fpHost.onLocationChange(webView)
        settleHandoff()
        fpHost.onLocationChange(other)
        awaitMain("handed back to native other after more-info") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        page.goBack()
        awaitMain("Back opened plain web-view instead of skipping it") { fp.loads.size == 4 }
        assertEquals("Back must load plain web-view without more-info params", webView, fp.loads.last())
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals("second Back returns to start", start, host.locations.last())
    }

    @Test fun headerTabTapWhileTargetViewIsBuildingDropsPendingConversationAndMoreInfo() {
        // Hold entity snapshot so view builds wait (`holdFirstBuildForStatesMs = 1000`) before completing.
        server.holdEntitySnapshot = true
        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = page(engine(fb))
        page.load(start)
        val vv = vitroView(page)
        awaitMain("config arrived while states held") { vv.dashboard != null }

        // 1. Tap `/wall-test/living?conversation=1` while `living` is still waiting on states.
        tapNavigate(page, "/wall-test/living?conversation=1")
        assertEquals("Assist not fired before build", 0, assistRequests.size)

        // 2. User taps header tab `other` before `living` builds.
        assertTrue(vv.openViewAsTab("other"))
        idle()
        server.holdEntitySnapshot = false
        after(1_500)
        awaitMain("other built and ready") { vv.currentViewBuilt && host.locations.lastOrNull() == other }
        assertEquals("Assist must not fire on tab other", 0, assistRequests.size)

        // 3. A restart / sign-in change while on `other` must NOT move the dropped Assist onto `other`.
        page.restart()
        after(1_500)
        awaitMain("restarted on other") { host.locations.lastOrNull() == other && vv.currentViewBuilt }
        assertEquals("dropped Assist must not open on other after restart/sign-in", 0, assistRequests.size)

        // 4. Returning to `living` and triggering a reload/update must NOT fire the dropped Assist.
        assertTrue(vv.openViewAsTab("living"))
        idle()
        page.reload()
        after(1_500)
        awaitMain("living rebuilt") { vv.currentViewBuilt }
        assertEquals("dropped Assist must not fire later on living", 0, assistRequests.size)

        // 5. Same check for `?more-info-entity-id=...` dropped when switching tabs mid-load.
        server.holdEntitySnapshot = true
        val fb2 = RecordingEngine()
        val page2 = page(engine(fb2))
        page2.load(start)
        val vv2 = vitroView(page2)
        awaitMain("page2 config arrived") { vv2.dashboard != null }
        tapNavigate(page2, "/wall-test/living?more-info-entity-id=light.lounge_lamp")
        assertTrue(vv2.openViewAsTab("other"))
        idle()
        server.holdEntitySnapshot = false
        after(1_500)
        awaitMain("page2 other built") { vv2.currentViewBuilt && host.locations.lastOrNull() == other }
        assertNull("More Info must not open on tab other", vv2.openSheet)
        page2.restart()
        after(1_500)
        awaitMain("page2 restarted on other") { host.locations.lastOrNull() == other && vv2.currentViewBuilt }
        assertNull("dropped More Info must not open on other after restart/sign-in", vv2.openSheet)
    }

    @Test fun editModeSurvivesUnusedEntitiesAndStripRestore() {
        // 1A: Unused entities (`/wall-test/hass-unused-entities`, still edit mode per hui-root.ts:1082) ->
        // view tab or Back emits `living?edit=1`, `living` (strip), `living?edit=1` (restore).
        val fbA = RecordingEngine(paints = false)
        val pageA = readyPage(fbA, start)
        tapNavigate(pageA, "/wall-test/living?edit=1")
        awaitMain("1A fallback opened") { fbA.opens.any { it.background == Color.BLACK } }
        val fpA = fbA.fallbackPage()
        val fpAHost = fbA.fallbackOpen().host
        val docA = connectHelper(fpAHost, "$living?edit=1")
        fpAHost.onLocationChange("$living?edit=1")
        fpAHost.onLocationChange(living)
        fpAHost.onLocationChange("$living?edit=1")
        docA.says("ready")
        assertFallback(pageA, fpA)

        fpAHost.onLocationChange("$base/wall-test/hass-unused-entities")
        idle()
        after(3_000)
        assertFallback(pageA, fpA)
        fpAHost.onLocationChange("$living?edit=1")
        fpAHost.onLocationChange(living)
        idle()
        after(3_000)
        assertFallback(pageA, fpA)
        fpAHost.onLocationChange("$living?edit=1")
        idle()
        assertFallback(pageA, fpA)
        fpAHost.onLocationChange(living)
        docA.says("frontendIdle")
        awaitMain("1A handed back to living on Done") { vitroView(pageA).visibility == View.VISIBLE }
        assertNative(pageA, fpA)
        assertEquals(living, host.locations.last())
        pageA.goBack()
        idle()
        assertEquals("1A Back returns to start", start, host.locations.last())
    }

    @Test fun editModeSurvivesAwayToEnergyAndBackAndStaysInHaWithoutHelper() {
        // 1B: Away to Energy in sidebar and Back to `living?edit=1` -> HA repeats strip and restore;
        // leaving editor for a bare view Vitro draws still hands back, and without a helper a resumed edit stays in HA.
        val fbB = RecordingEngine(paints = false)
        val pageB = readyPage(fbB, start)
        tapNavigate(pageB, "/wall-test/living?edit=1")
        awaitMain("1B fallback opened") { fbB.opens.any { it.background == Color.BLACK } }
        val fpB = fbB.fallbackPage()
        val fpBHost = fbB.fallbackOpen().host
        val docB = connectHelper(fpBHost, "$living?edit=1")
        fpBHost.onLocationChange("$living?edit=1")
        fpBHost.onLocationChange(living)
        fpBHost.onLocationChange("$living?edit=1")
        docB.says("ready")
        assertFallback(pageB, fpB)

        fpBHost.onLocationChange("$base/todo")
        idle()
        assertFallback(pageB, fpB)
        fpBHost.onLocationChange("$living?edit=1")
        fpBHost.onLocationChange(living)
        idle()
        after(3_000)
        assertFallback(pageB, fpB)
        fpBHost.onLocationChange("$living?edit=1")
        idle()
        assertFallback(pageB, fpB)
        fpBHost.onLocationChange(living)
        docB.says("frontendIdle")
        awaitMain("1B handed back to living on Done") { vitroView(pageB).visibility == View.VISIBLE }
        assertNative(pageB, fpB)
        assertEquals(living, host.locations.last())

        // Leaving editor for Energy then a bare native view still hands back immediately.
        tapNavigate(pageB, "/wall-test/living?edit=1")
        idle()
        val docB2 = connectHelper(fpBHost, "$living?edit=1")
        fpBHost.onLocationChange("$living?edit=1")
        docB2.says("ready")
        fpBHost.onLocationChange("$base/todo")
        idle()
        fpBHost.onLocationChange(other)
        awaitMain("1B bare view after energy hands back") { vitroView(pageB).visibility == View.VISIBLE }
        assertNative(pageB, fpB)
        assertEquals(other, host.locations.last())

        // Without a helper, a resumed edit after Energy keeps HA's page even if `?edit=1` stays stripped (#3550),
        // and moving to another native dashboard still hands back cleanly.
        val fbNh = RecordingEngine(paints = false)
        val pageNh = readyPage(fbNh, start)
        tapNavigate(pageNh, "/wall-test/living?edit=1")
        awaitMain("1B no-helper opened") { fbNh.opens.any { it.background == Color.BLACK } }
        val fpNh = fbNh.fallbackPage()
        val fpNhHost = fbNh.fallbackOpen().host
        fpNhHost.onLocationChange("$living?edit=1")
        fpNhHost.onLocationChange("$base/todo")
        after(11_000)
        assertFallback(pageNh, fpNh)
        fpNhHost.onLocationChange("$living?edit=1")
        fpNhHost.onLocationChange(living)
        after(11_000)
        assertFallback(pageNh, fpNh)
        fpNhHost.onLocationChange("$base/dash-b/room")
        awaitMain("1B no-helper leaving to another dashboard hands back") { vitroView(pageNh).visibility == View.VISIBLE }
        assertNative(pageNh, fpNh)
        assertEquals("$base/dash-b/room", host.locations.last())
    }

    @Test fun editModeSurvivesDefaultPanelRedirectFromRoot() {
        // 1C: `/?edit=1` redirected by HA's default panel router (`hass-router-page.ts:136`) to `/wall-test?edit=1`.
        val fbC = RecordingEngine(paints = false)
        val pageC = readyPage(fbC, start)
        tapNavigate(pageC, "/?edit=1")
        awaitMain("1C fallback opened") { fbC.opens.any { it.background == Color.BLACK } }
        val fpC = fbC.fallbackPage()
        val fpCHost = fbC.fallbackOpen().host
        val docC = connectHelper(fpCHost, "$base/?edit=1")
        fpCHost.onLocationChange("$base/?edit=1")
        fpCHost.onLocationChange("$base/wall-test?edit=1")
        fpCHost.onLocationChange("$start?edit=1")
        docC.says("ready")
        fpCHost.onLocationChange(start)
        idle()
        after(3_000)
        assertFallback(pageC, fpC)
        fpCHost.onLocationChange("$start?edit=1")
        idle()
        assertFallback(pageC, fpC)
        fpCHost.onLocationChange(start)
        docC.says("frontendIdle")
        awaitMain("1C handed back to start on Done") { vitroView(pageC).visibility == View.VISIBLE }
        assertNative(pageC, fpC)
        assertEquals(start, host.locations.last())
    }

    /** A page on living, for edits in HA's page that end with Done while HA's answer to the read after it is held. */
    private inner class Edits {
        private val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)
        lateinit var fp: RecordingPage
        lateinit var fpHost: PageHost

        init {
            tapNavigate(page, "/wall-test/living")
            awaitMain("on living") { host.locations.lastOrNull() == living }
        }

        fun tap(action: HeaderAction) { vitroView(page).header.invokeAction(action); idle() }

        fun doneOn(view: String = living) {
            tap(HeaderAction.EDIT)
            fp = fb.fallbackPage()
            fpHost = fb.fallbackOpen().host
            val doc = connectHelper(fpHost, fp.loads.last())
            doc.says("ready")
            fpHost.onLocationChange("$base/wall-test/hass-unused-entities")
            fpHost.onLocationChange("$view?edit=1")
            idle()
            fpHost.onLocationChange(view)
            server.holdTypes += "lovelace/config"
            doc.says("frontendIdle")
            awaitMain("handed back on Done") { vitroView(page).visibility == View.VISIBLE }
            assertNative(page, fp)
        }

        /** HA answers the held read, with time for the answer to do whatever it does. */
        fun answer() {
            server.release("lovelace/config")
            repeat(20) { Thread.sleep(10); idle() }
            after(3_000)
        }
    }

    /** #4117: the pencil right after Done did nothing until HA had answered the read that Done asks for. */
    @Test fun everyHeaderActionOfHomeAssistantsWorksWhileTheEditedDashboardIsStillRead() {
        val inVitro = setOf(HeaderAction.SIDEBAR, HeaderAction.OVERFLOW, HeaderAction.REFRESH, HeaderAction.ASSIST, HeaderAction.WELCOME) // on Home only
        val edits = Edits()
        for (action in HeaderAction.entries - inVitro) {
            edits.doneOn()
            val loads = edits.fp.loads.size
            edits.tap(action)
            if (action in dev.glassworks.engine.vitro.ui.HeaderActions.adminOnly) {
                assertEquals("$action, queued, cannot open on a Lovelace dashboard", loads, edits.fp.loads.size)
                edits.answer()
                assertNative(edits.page, edits.fp)
                continue
            }
            assertEquals("$action opens HA's page", loads + 1, edits.fp.loads.size)
            assertEquals("$action", living, edits.fp.loads.last())
            val doc = connectHelper(edits.fpHost, living)
            doc.says("ready")
            assertEquals("$action is asked of it, once", 1, doc.asked.count { it == "headerAction" })
            assertFallback(edits.page, edits.fp)
            edits.answer()
            assertFallback(edits.page, edits.fp)
            assertEquals("$action: the answer opens nothing", loads + 1, edits.fp.loads.size)
            doc.says("headerClosed")
            awaitMain("$action closed: back to the native view") { vitroView(edits.page).visibility == View.VISIBLE }
            assertNative(edits.page, edits.fp)
            edits.answer()
        }
    }

    @Test fun aSecondEditAndDoneBeforeTheFirstAnswerKeepsTheHeaderWorking() {
        val edits = Edits()
        edits.doneOn()
        edits.doneOn(other)
        val loads = edits.fp.loads.size
        edits.tap(HeaderAction.EDIT)
        assertEquals(loads + 1, edits.fp.loads.size)
        assertEquals(other, edits.fp.loads.last())
        connectHelper(edits.fpHost, other).says("ready")
        edits.answer()
        assertFallback(edits.page, edits.fp)
    }

    @Test fun assistOpensWhileTheEditedDashboardIsStillRead() {
        val requests = ArrayList<Boolean>()
        host.assist = { requests.add(it) }
        val edits = Edits()
        edits.doneOn()
        edits.tap(HeaderAction.ASSIST)
        assertEquals(listOf(false), requests)
        edits.answer()
        assertNative(edits.page, edits.fp)
    }

    @Test fun thePencilAfterDoneOpensTheViewTheEditEndedOnNotTheOneStillOnScreen() {
        val edits = Edits()
        edits.doneOn(other)
        edits.tap(HeaderAction.EDIT)
        assertEquals(other, edits.fp.loads.last())
        connectHelper(edits.fpHost, other).says("ready")
        assertFallback(edits.page, edits.fp)
    }

    @Test fun aHeaderTapWhileAnotherDashboardIsReadStillOpensNothing() {
        val edits = Edits()
        edits.doneOn()
        edits.page.load("$base/dash-b/0")
        idle()
        val loads = edits.fp.loads.size
        edits.tap(HeaderAction.EDIT)
        assertEquals("the header on screen is the old dashboard's", loads, edits.fp.loads.size)
        assertNative(edits.page, edits.fp)
    }

    @Test fun withoutATapTheEditedDashboardArrivesAsBefore() {
        val edits = Edits()
        edits.doneOn(other)
        val loads = edits.fp.loads.size
        edits.answer()
        assertNative(edits.page, edits.fp)
        assertEquals(other, host.locations.last())
        assertEquals(loads, edits.fp.loads.size)
        edits.tap(HeaderAction.EDIT)
        assertEquals(other, edits.fp.loads.last())
    }

    @Test fun nativePencilEditSurvivesUnusedEntitiesAndAwayToEnergy() {
        // 1D: Native pencil (`HeaderAction.EDIT`) through unused entities (A) and away-to-Energy-and-back (B).
        val fbP = RecordingEngine(paints = false)
        val pageP = readyPage(fbP, start)
        tapNavigate(pageP, "/wall-test/living")
        awaitMain("1D on living") { host.locations.lastOrNull() == living }
        vitroView(pageP).header.invokeAction(HeaderAction.EDIT)
        idle()
        val fpP = fbP.fallbackPage()
        val fpPHost = fbP.fallbackOpen().host
        val docP1 = connectHelper(fpPHost, living)
        docP1.says("ready")
        fpPHost.onLocationChange("$living?edit=1")
        fpPHost.onLocationChange("$base/wall-test/hass-unused-entities")
        idle()
        fpPHost.onLocationChange("$living?edit=1")
        fpPHost.onLocationChange(living)
        idle()
        after(3_000)
        assertFallback(pageP, fpP)
        fpPHost.onLocationChange("$living?edit=1")
        idle()
        assertFallback(pageP, fpP)
        fpPHost.onLocationChange(living)
        docP1.says("frontendIdle")
        awaitMain("1D pencil+unused-entities handed back on Done") { vitroView(pageP).visibility == View.VISIBLE }
        assertNative(pageP, fpP)
        assertEquals(living, host.locations.last())

        // Pencil -> Energy -> Back to `living?edit=1` -> strip & restore -> Done.
        vitroView(pageP).header.invokeAction(HeaderAction.EDIT)
        idle()
        val docP2 = connectHelper(fpPHost, living)
        docP2.says("ready")
        fpPHost.onLocationChange("$living?edit=1")
        fpPHost.onLocationChange("$base/todo")
        idle()
        fpPHost.onLocationChange("$living?edit=1")
        fpPHost.onLocationChange(living)
        idle()
        after(3_000)
        assertFallback(pageP, fpP)
        fpPHost.onLocationChange("$living?edit=1")
        idle()
        assertFallback(pageP, fpP)
        fpPHost.onLocationChange(living)
        docP2.says("frontendIdle")
        awaitMain("1D pencil+energy handed back on Done") { vitroView(pageP).visibility == View.VISIBLE }
        assertNative(pageP, fpP)
        assertEquals(living, host.locations.last())
    }

    @Test fun signInRetryPreservesPendingQueryActionAfterViewCanonicalizationAndTabTapStillDropsIt() {
        // 1. `/wall-test?conversation=1` (no view path): onViewSelected canonicalizes currentUrl to `/wall-test/start`
        // before states arrive; a sign-in retry / restart must still deliver Assist on `start`.
        server.holdEntitySnapshot = true
        val fb1 = RecordingEngine()
        val assist1 = mutableListOf<Boolean>()
        host.assist = { assist1.add(it) }
        val page1 = page(engine(fb1))
        page1.load("$base/wall-test?conversation=1")
        awaitMain("canonicalized to /wall-test/start while states held") { host.locations.lastOrNull() == start }
        assertEquals("Assist waits for build", 0, assist1.size)
        page1.restart()
        server.holdEntitySnapshot = false
        after(1_500)
        awaitMain("Assist delivered after restart on canonicalized /wall-test/start") { assist1.size == 1 }
        assertEquals(start, host.locations.last())

        // 2. `/wall-test/0?more-info-entity-id=light.lounge_lamp` (view opened by index when view 0 has path `start`):
        // onViewSelected canonicalizes currentUrl to `/wall-test/start`; restart must still open More Info.
        server.holdEntitySnapshot = true
        val fb2 = RecordingEngine()
        val page2 = page(engine(fb2))
        page2.load("$base/wall-test/0?more-info-entity-id=light.lounge_lamp")
        awaitMain("index view canonicalized to /wall-test/start") { host.locations.lastOrNull() == start }
        assertNull("sheet waits for build", vitroView(page2).openSheet)
        page2.restart()
        server.holdEntitySnapshot = false
        after(1_500)
        awaitMain("More Info opened after restart on index view") { vitroView(page2).openSheet != null }
        assertEquals(start, host.locations.last())

        // 3. A real tab tap after canonicalization still drops the pending action.
        server.holdEntitySnapshot = true
        val fb3 = RecordingEngine()
        val assist3 = mutableListOf<Boolean>()
        host.assist = { assist3.add(it) }
        val page3 = page(engine(fb3))
        page3.load("$base/wall-test?conversation=1")
        awaitMain("page3 canonicalized to start") { host.locations.lastOrNull() == start }
        assertTrue(vitroView(page3).openViewAsTab("other"))
        idle()
        page3.restart()
        server.holdEntitySnapshot = false
        after(1_500)
        awaitMain("page3 built other") { host.locations.lastOrNull() == other && vitroView(page3).currentViewBuilt }
        assertEquals("real tab tap still drops pending Assist", 0, assist3.size)
    }

    @Test fun editModeStaysOpenAcrossWebViewTabAndDeletedWebViewAndStartingOnWebView() {
        val webView = "$base/wall-test/web-view"

        // 1a. Start editing native `living?edit=1`, switch to tab W (`web-view?edit=1`, a view HA draws on the same
        // dashboard), then delete W -> HA emits bare `/wall-test` while still editing -> must stay in HA editor.
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living?edit=1")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        val doc = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        fpHost.onLocationChange("$living?edit=1")
        doc.says("ready")
        assertFallback(page, fp)

        fpHost.onLocationChange("$webView?edit=1")
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange("$base/wall-test")
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$start?edit=1")
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange(start)
        doc.says("frontendIdle")
        awaitMain("handed back to start on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(start, host.locations.last())

        // 1b. Edit starts on W (`web-view`), HA's own pencil enters `web-view?edit=1`, user deletes W -> bare `/wall-test`
        // must wait for `frontendIdle`; Done on `other` hands back to `other` and Back returns to `web-view` (not skipping it).
        tapNavigate(page, "/wall-test/web-view")
        awaitMain("web-view opened in fallback") { fp.loads.lastOrNull() == webView }
        val doc2 = connectHelper(fpHost, webView)
        fpHost.onLocationChange(webView)
        doc2.says("ready")
        assertFallback(page, fp)

        fpHost.onLocationChange("$webView?edit=1")
        idle()
        fpHost.onLocationChange("$base/wall-test")
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$other?edit=1")
        idle()
        fpHost.onLocationChange(other)
        doc2.says("frontendIdle")
        awaitMain("handed back to other on Done") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        // web-view was the last page loaded before too, so only one more load says Back got there (#3711).
        val loads = fp.loads.size
        page.goBack()
        awaitMain("Back returns to web-view") { fp.loads.size > loads }
        assertEquals(webView, fp.loads.last())
        connectHelper(fpHost, webView).says("ready")
        assertFallback(page, fp)
    }

    /** Done reads the dashboard again. Back before HA answers keeps the native view up until then, never for good (#3711). */
    @Test fun backToWebViewTabWhileTheEditedDashboardIsStillReadEndsOnTheWebView() {
        val webView = "$base/wall-test/web-view"
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/web-view")
        awaitMain("web-view opened in fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        val doc = connectHelper(fpHost, webView)
        doc.says("ready")
        assertFallback(page, fp)
        fpHost.onLocationChange("$webView?edit=1")
        idle()
        fpHost.onLocationChange("$other?edit=1")
        idle()
        fpHost.onLocationChange(other)

        server.holdTypes += "lovelace/config"
        doc.says("frontendIdle")
        awaitMain("handed back to other on Done") { vitroView(page).visibility == View.VISIBLE }
        val loads = fp.loads.size
        page.goBack()
        after(3_000)
        assertNative(page, fp)
        assertEquals("nothing loads before HA answers", loads, fp.loads.size)

        server.release("lovelace/config")
        awaitMain("web-view opened once HA answered") { fp.loads.size > loads }
        assertEquals(webView, fp.loads.last())
        connectHelper(fpHost, webView).says("ready")
        assertFallback(page, fp)
        after(3_000)
        assertFallback(page, fp)
        assertEquals("opened once", loads + 1, fp.loads.size)
    }

    @Test fun pencilEditRemembersOriginViewWithoutDoublingAndLinkEditSkipsEditInBackHistory() {
        // 2a. Native `start` -> `living` -> Vitro's pencil -> switch to `other?edit=1` -> Done (`other` + frontendIdle):
        // Back must go to `living`, then `start`.
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living")
        awaitMain("on living") { host.locations.lastOrNull() == living }
        vitroView(page).header.invokeAction(HeaderAction.EDIT)
        idle()
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        val doc1 = connectHelper(fpHost, living)
        doc1.says("ready")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange("$other?edit=1")
        fpHost.onLocationChange(other)
        idle()
        after(3_000)
        assertFallback(page, fp)
        fpHost.onLocationChange("$other?edit=1")
        fpHost.onLocationChange(other)
        doc1.says("frontendIdle")
        awaitMain("handed back to other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())

        page.goBack()
        idle()
        assertEquals("Back from pencil -> other tab -> Done must go to living", living, host.locations.last())
        page.goBack()
        idle()
        assertEquals("second Back returns to start", start, host.locations.last())

        // 2b. Native `start` -> `living` -> pencil -> Unused entities -> `living?edit=1` -> Done on `living`:
        // Back goes directly to `start` (no doubled `living`).
        tapNavigate(page, "/wall-test/living")
        awaitMain("back on living") { host.locations.lastOrNull() == living }
        vitroView(page).header.invokeAction(HeaderAction.EDIT)
        idle()
        val doc2 = connectHelper(fpHost, living)
        doc2.says("ready")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange("$base/wall-test/hass-unused-entities")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange(living)
        doc2.says("frontendIdle")
        awaitMain("returned to living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())

        page.goBack()
        idle()
        assertEquals("Back from pencil -> Done on same view goes straight to start without doubling living", start, host.locations.last())
        assertFalse("no extra history entries left", page.canGoBack)

        // 2c. Link-opened edit (`start` -> `/wall-test/living?edit=1` -> switch to `other?edit=1` -> Done on `other`):
        // Back skips the edit visit and goes straight to `start`.
        tapNavigate(page, "/wall-test/living?edit=1")
        idle()
        val doc3 = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        fpHost.onLocationChange("$other?edit=1")
        doc3.says("ready")
        fpHost.onLocationChange(other)
        doc3.says("frontendIdle")
        awaitMain("link edit handed back to other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        idle()
        assertEquals("Back from link-opened edit skips edit and goes to start", start, host.locations.last())
        assertFalse("no edit entry left in history", page.canGoBack)
    }

    @Test fun editDoneOnNewlyCreatedViewOpensNewViewInsteadOfFirstView() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living?edit=1")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        val doc = connectHelper(fpHost, "$living?edit=1")
        fpHost.onLocationChange("$living?edit=1")
        doc.says("ready")

        // User adds a new view `patio` while editing, then taps Done on `/wall-test/patio`.
        val updated = JSONObject(WALL_DASHBOARD)
        updated.getJSONArray("views").put(
            JSONObject("""{"title":"Patio","path":"patio","cards":[{"type":"tile","entity":"light.lounge_lamp"}]}"""),
        )
        server.dashboardConfig = updated
        val patio = "$base/wall-test/patio"
        fpHost.onLocationChange("$patio?edit=1")
        fpHost.onLocationChange(patio)
        doc.says("frontendIdle")
        awaitMain("handed back to newly created patio view") {
            vitroView(page).visibility == View.VISIBLE && host.locations.lastOrNull() == patio &&
                vitroView(page).dashboard?.views?.getOrNull(vitroView(page).currentViewIndex)?.path == "patio"
        }
        assertNative(page, fp)
        assertEquals(patio, host.locations.last())
    }

    @Test fun emptyDashboardNonInfoMoreInfoQueryLinkOpensOriginalLinkInFrontend() {
        server.dashboards.put(JSONObject().put("url_path", "empty-dash").put("title", "Empty"))
        server.dashboardConfigs = server.dashboardConfigs + ("empty-dash" to JSONObject("""{"title":"Empty","views":[]}"""))

        val fb = RecordingEngine()
        val assistRequests = mutableListOf<Boolean>()
        host.assist = { assistRequests.add(it) }
        val page = readyPage(fb, start)
        val emptyDash = "$base/empty-dash"

        // 1. Non-info More Info tab on an empty dashboard (no ViewConfig): must hand the original link to HA's frontend.
        val historyLink = "$emptyDash?more-info-entity-id=light.lounge_lamp&more-info-view=history"
        tapNavigate(page, "/empty-dash?more-info-entity-id=light.lounge_lamp&more-info-view=history")
        awaitMain("empty dashboard More Info tab opened fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf(historyLink), fp.loads.toList())
        assertFallback(page, fp)

        // Closing the dialog in HA hands back to native empty-dash, and Back returns to start.
        fpHost.onLocationChange(historyLink)
        fpHost.onLocationChange(emptyDash)
        idle()
        fpHost.onLocationChange(historyLink)
        fpHost.onLocationChange(emptyDash)
        awaitMain("handed back to empty-dash") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(emptyDash, host.locations.last())
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())

        // 2. Combined `?conversation=1` + non-info tab on empty dashboard: forward both params to HA, no native Assist.
        val combined = "$emptyDash?conversation=1&more-info-entity-id=light.lounge_lamp&more-info-view=history"
        tapNavigate(page, "/empty-dash?conversation=1&more-info-entity-id=light.lounge_lamp&more-info-view=history")
        awaitMain("combined empty-dash link opened fallback") { fp.loads.size == 2 }
        assertEquals(combined, fp.loads.last())
        assertTrue("Assist must not open natively when empty dashboard hands off to HA", assistRequests.isEmpty())
    }

    @Test fun conversationWithScriptMoreInfoWaitsForScriptRoutingDecision() {
        server.initialEntities.put("script.with_fields", JSONObject("""{"s":"off","a":{"friendly_name":"With Fields"}}"""))
        server.initialEntities.put("script.plain", JSONObject("""{"s":"off","a":{"friendly_name":"Plain"}}"""))
        server.services = JSONObject(
            """{"script":{"with_fields":{"fields":{"msg":{"name":"Message"}}},"plain":{"fields":{}}}}""",
        )

        // 1. Script with fields + `?conversation=1`: Assist must NOT open while `get_services` is pending or after
        // HA handoff; HA's frontend must receive BOTH `conversation=1` and `more-info-entity-id=script.with_fields`.
        server.holdTypes += "get_services"
        val fb1 = RecordingEngine()
        val assist1 = mutableListOf<Boolean>()
        host.assist = { assist1.add(it) }
        val page1 = readyPage(fb1, start)
        tapNavigate(page1, "/wall-test/living?conversation=1&more-info-entity-id=script.with_fields")
        awaitMain("get_services requested for script.with_fields") { server.commands("get_services").isNotEmpty() }
        idle()
        assertTrue("Assist must wait until script routing decides", assist1.isEmpty())
        assertTrue("fallback waits until script routing decides", fb1.opens.none { it.background == Color.BLACK })

        server.release("get_services")
        awaitMain("script with fields handed off to fallback") { fb1.opens.any { it.background == Color.BLACK } }
        idle()
        assertTrue("Assist must not open in Vitro when script hands off to HA", assist1.isEmpty())
        assertEquals(
            listOf("$living?conversation=1&more-info-entity-id=script.with_fields"),
            fb1.fallbackPage().loads.toList(),
        )

        // 2. Script without fields + `?conversation=1`: Assist waits for `get_services`, then opens alongside native sheet.
        server.holdTypes += "get_services"
        val fb2 = RecordingEngine()
        val assist2 = mutableListOf<Boolean>()
        host.assist = { assist2.add(it) }
        val page2 = readyPage(fb2, start)
        val vv2 = vitroView(page2)
        val priorCount = server.commands("get_services").size
        tapNavigate(page2, "/wall-test/living?conversation=1&more-info-entity-id=script.plain")
        awaitMain("get_services requested for script.plain") { server.commands("get_services").size > priorCount }
        idle()
        assertTrue("Assist must wait while plain script lookup is pending", assist2.isEmpty())
        assertNull("sheet not open before get_services answers", vv2.openSheet)

        server.release("get_services")
        awaitMain("plain script opened native sheet and Assist") { vv2.openSheet != null && assist2.size == 1 }
        assertTrue("no fallback for plain script", fb2.opens.none { it.background == Color.BLACK })
        assertEquals(listOf(false), assist2)

        // 3. Switching header tab while `get_services` is in flight cancels the pending Assist.
        server.holdTypes += "get_services"
        val fb3 = RecordingEngine()
        val assist3 = mutableListOf<Boolean>()
        host.assist = { assist3.add(it) }
        val page3 = readyPage(fb3, start)
        val vv3 = vitroView(page3)
        val priorCount3 = server.commands("get_services").size
        tapNavigate(page3, "/wall-test/living?conversation=1&more-info-entity-id=script.plain")
        awaitMain("get_services requested before tab switch") { server.commands("get_services").size > priorCount3 }
        assertTrue(vv3.openViewAsTab("other"))
        idle()
        server.release("get_services")
        idle()
        assertTrue("Assist must not fire after user switched tabs", assist3.isEmpty())
    }

    private companion object {
        const val WALL_DASHBOARD = """{
            "title": "Wall",
            "views": [
                {"title": "Start", "path": "start", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Other", "path": "other", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Web View", "path": "web-view", "cards": [{"type": "map"}]}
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
