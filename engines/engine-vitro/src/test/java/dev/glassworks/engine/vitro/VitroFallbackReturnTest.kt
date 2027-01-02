/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.nativePanel as overlayPanel
import dev.glassworks.engine.vitro.panels.RecorderPanelView
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.HeaderActions
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.engine.vitro.ui.shelf
import dev.glassworks.i18n.Language
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/**
 * The way back from a page Vitro doesn't draw (`/todo`, `/todo`, `/config/...`), which the fallback engine shows:
 * Back, Reload dashboard and Home Assistant's own moves to a dashboard return to the native view, and nothing of either
 * side shows over the other.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroFallbackReturnTest {
    private val VitroView.nativePanel get() = overlayPanel as? RecorderPanelView
    /** Its clients never go to the network for HA's frontend files ([NoHaFrontendFetch]). */
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:org.junit.Rule val clockMoves = ClockMoves()

    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private val wall = "$base/wall-test/wall"
    /**
     * A dashboard HA's frontend draws, not Vitro: one made from a strategy Vitro doesn't generate (Areas). Until #1855
     * these tests used Overview with no saved config and no dashboard called `lovelace`, which HA's frontend sends to
     * its Home panel; Vitro draws that panel now, so Overview is no longer HA's frontend's ([overview]).
     */
    private val webDash = "$base/web-test"

    /** Overview: no saved config and no dashboard called `lovelace` in [setUp], so HA's Home panel (`/home`). */
    private val overview = "$base/lovelace"
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = living)

    private val lifecycle = Robolectric.buildActivity(Activity::class.java)
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = lifecycle.setup().get()
        server.missingDashboards = setOf("lovelace")
        server.dashboards = org.json.JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "web-test").put("title", "Web"))
        server.dashboardConfigs = mapOf("web-test" to JSONObject("""{"strategy": {"type": "areas"}}"""))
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
        dev.glassworks.engine.vitro.data.HaText.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    /** To where the veil has only just begun to come up. Not a set time: each frame of anything else that moves (a toast) takes 15 ms of it. */
    private fun veilComesUp(page: Page) {
        repeat(40) {
            if ((page.view as ViewGroup).run { (0 until childCount).any { getChildAt(it) is HandoffVeil } }) return
            after(HandoffCurtain.FRAME_MS)
        }
        throw AssertionError("no veil came up")
    }
    /** To where the veil hides the native view whole. */
    private fun solidVeil() = after(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun engine(fb: RecordingEngine, cfg: EngineSettings = settings, testDashboard: String? = null) = VitroEngine(
        fallback = fb, settings = { cfg }, enabled = { true }, testDashboard = { testDashboard },
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
    ).also { engines += it }

    private fun page(e: VitroEngine): Page = e.open(activity, host, Color.BLACK).also {
        opened += it
        activity.setContentView(it.view)
        idle()
    }

    private fun readyPage(fb: RecordingEngine, url: String = living, testDashboard: String? = null): Page = page(engine(fb, testDashboard = testDashboard)).also {
        it.load(url)
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** The fallback page: the one opened with the page's background (islands open transparent). */
    private fun RecordingEngine.fallbackOpen() = opens.single { it.background == Color.BLACK }
    private fun RecordingEngine.fallbackPage() = pages[opens.indexOf(fallbackOpen())]
    private fun RecordingEngine.islandPages() = pages.filterIndexed { i, _ -> opens[i].background == Color.TRANSPARENT }

    private fun assertNative(page: Page, fp: RecordingPage) {
        settleHandoff()
        assertEquals("the native view is in front", View.VISIBLE, vitroView(page).visibility)
        assertEquals("the fallback page is gone", View.GONE, fp.view.visibility)
    }

    /** HA's frontend has the page: once it paints (the fake's right away), the native view that covered it goes (#1892). */
    private fun assertFallback(page: Page, fp: RecordingPage) {
        settleHandoff()
        assertEquals("the native view is gone", View.GONE, vitroView(page).visibility)
        assertEquals("the fallback page is in front", View.VISIBLE, fp.view.visibility)
    }

    private fun ask(page: Page, config: String = """{"action":"assist"}""") {
        val view = vitroView(page)
        val ctx = view.cardContext(ThemeResolver.resolve(view.themeCatalog, true), view.currentViewIndex)!!
        val card = LovelaceParser.parseCard(JSONObject().put("type", "shortcut").put("tap_action", JSONObject(config)))
        assertTrue(ShortcutCardView(ctx, card).performClick())
        idle()
    }

    private fun tapHeaderAssist(fb: RecordingEngine, narrow: Boolean): Page {
        host.trust = { samePage(it, living) }
        server.haConfig.put("components", org.json.JSONArray().put("conversation"))
        val page = readyPage(fb)
        val view = vitroView(page)
        view.hideHeader = false
        val width = ((if (narrow) 324 else 960) * view.dp).roundToInt()
        val exact = View.MeasureSpec.EXACTLY
        view.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(480, exact))
        view.layout(0, 0, width, 480)
        fun button(name: String) = ParityViews.all(view.header).single { it.isShown && it.contentDescription == name }
        if (narrow) {
            assertTrue(button("Open dashboard menu").performClick())
            val label = ParityViews.all(view).filterIsInstance<TextView>().single { it.isShown && it.text == "Assist" }
            assertTrue((label.parent as View).performClick())
        } else {
            assertTrue(button("Assist").performClick())
        }
        idle()
        assertFalse(view.header.menu.open)
        return page
    }

    @Test fun headerAssistInOverflowUsesThePaneWithoutListeningOrLeavingTheView() {
        val fb = RecordingEngine()
        val requests = mutableListOf<Boolean>()
        host.assist = { requests.add(it) }
        val page = tapHeaderAssist(fb, narrow = true)
        assertEquals(listOf(false), requests)
        assertTrue(fb.pages.isEmpty())
        assertFalse(page.canGoBack)
        assertEquals(living, host.locations.last())
    }

    @Test fun headerAssistOnWideScreensOpensOnlyTheLastUsedDialogWithoutAPane() {
        val fb = RecordingEngine()
        val page = tapHeaderAssist(fb, narrow = false)
        assertTrue(fb.pages.single().loads.single().contains("glassworks_assist=1"))
        verifyAssistOptions(fb, "last_used")
        assertTrue(page.canGoBack)
        page.goBack()
        assertTrue(fb.pages.single().closed)
        assertFalse(page.canGoBack)
        assertEquals(living, host.locations.last())
    }

    @Test fun assistUsesTheRunningPaneWithoutOpeningABrowser() {
        host.trust = { it == living }
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val requests = mutableListOf<Boolean>()
        host.assist = { requests.add(it) }
        ask(page)
        ask(page, """{"action":"assist","start_listening":true}""")
        assertEquals(listOf(false, true), requests)
        assertTrue(fb.pages.isEmpty())
    }

    @Test @Config(sdk = [23, 34])
    fun mutedHeaderTapShowsOneTranslatedMessageAndStartsNeitherRoute() {
        Language.setProfile("de")
        try {
            val fb = RecordingEngine()
            host.assistMicMuted = true
            host.assist = { error("Muted before asking the pane") }
            val root = tapHeaderAssist(fb, narrow = false).view as ViewGroup
            fun messages() = (0 until root.childCount).map(root::getChildAt).filterIsInstance<TextView>()
            assertEquals("Mikrofon stummgeschaltet", messages().single().text.toString())
            assertTrue(fb.pages.isEmpty())
            assertEquals(0, org.robolectric.shadows.ShadowToast.shownToastCount())
            after(2300)
            assertTrue(messages().isEmpty())
        } finally {
            Language.reset()
        }
    }

    @Test fun assistMuteAppliesBeforeEitherRouteAndBeforeTheBrowserConnects() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        host.assistMicMuted = true
        host.assist = { error("Muted before asking the pane") }
        ask(page, """{"action":"assist","start_listening":true}""")
        val named = """{"action":"assist","pipeline_id":"other","start_listening":true}"""
        ask(page, named)
        assertTrue(fb.pages.isEmpty())
        host.assistMicMuted = false
        ask(page, named)
        val overlay = fb.opens.single().host
        val address = fb.pages.single().loads.single()
        host.assistMicMuted = true
        assertFalse(overlay.trusts(address))
        overlay.onConnect(object : PagePort {
            override val url = address
            override val topLevel = true
            override fun post(message: JSONObject) = error("No automatic start after mute")
        })
        assertTrue(fb.pages.single().closed)
    }

    @Test fun assistMuteClosesAnAlreadyTrustedSessionAndReleasesItsListener() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        ask(page, """{"action":"assist","start_listening":true}""")
        val overlay = fb.opens.single().host
        val address = fb.pages.single().loads.single()
        overlay.onConnect(object : PagePort {
            override val url = address
            override val topLevel = true
            override fun post(message: JSONObject) {}
        })
        assertTrue(overlay.trusts(address))
        host.assistMicMuted = true
        assertTrue("Stop an already granted microphone", fb.pages.single().closed)
        assertFalse(overlay.trusts(address))
        assertTrue(host.muteWatchers.isEmpty())
        host.assistMicMuted = false
        ask(page)
        assertEquals(1, host.muteWatchers.size)
        page.goBack()
        assertTrue(host.muteWatchers.isEmpty())
    }

    private fun satellite(selected: String) {
        host.hasAssistPane = true
        server.deviceRegistry = org.json.JSONArray("""[{"id":"another"},{"id":"panel"}]""")
        server.assistDevices = org.json.JSONArray("""[
            {"device_id":"another","pipeline_entity":"select.other"},
            {"device_id":"panel","pipeline_entity":"select.pipeline"}
        ]""")
        server.assistPipelines = JSONObject("""{
            "preferred_pipeline":"home","pipelines":[{"id":"office","name":"Office"},{"id":"home","name":"Home"}]
        }""")
        server.initialEntities.put("select.pipeline", JSONObject().put("s", selected).put("a", JSONObject()))
    }

    @Test fun assistUsesTheSelectedPipelineNameOnThisPanelOnly() {
        val fb = RecordingEngine()
        host.trust = { true }
        satellite("Office")
        val page = readyPage(fb)
        var calls = 0
        host.assist = { calls++; true }
        ask(page, """{"action":"assist","pipeline_id":"office","start_listening":true}""")
        awaitMain("resolved the satellite") { calls > 0 || fb.pages.isNotEmpty() }
        assertEquals(1, calls)
        ask(page, """{"action":"assist","pipeline_id":"preferred","start_listening":true}""")
        awaitMain("other pipeline goes to HA") { calls > 1 || fb.pages.isNotEmpty() }
        assertEquals(1, calls)
        assertEquals(1, fb.pages.size)
    }

    @Test fun assistStartsTheMatchingSatelliteImmediately() {
        val fb = RecordingEngine()
        host.trust = { true }
        satellite("preferred")
        val page = readyPage(fb)
        val requests = mutableListOf<Boolean>()
        host.assist = { requests.add(it) }
        ask(page, """{"action":"assist","pipeline_id":"preferred","start_listening":true}""")
        awaitMain("preferred") { requests.isNotEmpty() || fb.pages.isNotEmpty() }
        ask(page, """{"action":"assist","pipeline_id":"home","start_listening":true}""")
        awaitMain("named preferred") { requests.size == 2 || fb.pages.isNotEmpty() }
        assertEquals(listOf(true, true), requests)
        assertTrue(fb.pages.isEmpty())
    }

    @Test fun assistWithAnUnreadyPanePreservesTheListeningRequestForHomeAssistant() {
        val fb = RecordingEngine()
        host.trust = { true }
        host.hasAssistPane = true
        val page = readyPage(fb)
        val requests = mutableListOf<Boolean>()
        host.assist = { requests += it; false }
        ask(page, """{"action":"assist","start_listening":true}""")
        assertEquals(listOf(true), requests)
        verifyAssistOptions(fb, "last_used", listen = true)
    }

    @Test fun assistDeclinedWhileBusyOpensOnlyOneDialogWithTheMicrophoneIdle() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        host.assist = { listen ->
            assertTrue(listen)
            host.typeInstead!!()
            true
        }
        ask(page, """{"action":"assist","start_listening":true}""")
        verifyAssistOptions(fb, "last_used")
    }

    @Test fun assistTypeInsteadOpensTheLastUsedPipelineWithoutListening() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        host.assist = { true }
        ask(page)
        host.typeInstead!!()
        verifyAssistOptions(fb, "last_used")
    }

    @Test fun assistPinsTheRequestedPipelineUntilTheDeferredStart() {
        val fb = RecordingEngine()
        host.trust = { true }
        satellite("preferred")
        val page = readyPage(fb)
        val requests = mutableListOf<Boolean>()
        host.assist = { requests.add(it) }
        ask(page, """{"action":"assist","pipeline_id":"home"}""")
        awaitMain("deferred explicit pipeline") { requests.isNotEmpty() || fb.pages.isNotEmpty() }
        assertTrue("A prompt cannot pin the satellite selection", requests.isEmpty())
        server.initialEntities.put("select.pipeline", JSONObject().put("s", "Office").put("a", JSONObject()))
        verifyAssistOptions(fb, "home")
    }

    private fun verifyAssistOptions(fb: RecordingEngine, pipeline: String, listen: Boolean = false) {
        val address = fb.pages.single().loads.single()
        val sent = mutableListOf<JSONObject>()
        fb.opens.single().host.onConnect(object : PagePort {
            override val url = address
            override val topLevel = true
            override fun post(message: JSONObject) { sent += message }
        })
        val options = sent.single { it.optString("type") == "assist" }
        assertEquals(listen, options.getBoolean("start_listening"))
        assertEquals(pipeline, options.getString("pipeline_id"))
    }

    @Test fun assistClosesWhenHiddenAndIgnoresStalePromptCallbacks() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        ask(page)
        page.setActive(false)
        assertTrue(fb.pages.single().closed)
        ask(page)
        assertEquals(1, fb.pages.size)
        page.setActive(true)
        host.assist = { true }
        ask(page)
        val stale = host.typeInstead!!
        page.load(wall) // The new view opens an island for its custom card.
        val pagesAfterNavigation = fb.pages.size
        stale()
        assertEquals(pagesAfterNavigation, fb.pages.size)
    }

    @Test fun assistBackCancelsAnUnansweredPipelineLookup() {
        val fb = RecordingEngine()
        host.trust = { true }
        satellite("preferred")
        server.holdAssistDevices = true
        val page = readyPage(fb)
        host.assist = { error("No activation after Back") }
        ask(page, """{"action":"assist","pipeline_id":"preferred","start_listening":true}""")
        assertTrue(page.canGoBack)
        page.goBack()
        shadowOf(Looper.getMainLooper()).idleFor(5, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(fb.pages.isEmpty())
    }

    @Test fun assistClosesOnActivityPause() {
        val fb = RecordingEngine()
        host.trust = { true }
        val page = readyPage(fb)
        ask(page)
        lifecycle.pause()
        assertTrue(fb.pages.single().closed)
    }

    @Test fun assistNeverStartsFromAnUntrustedPage() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        host.trust = { false }
        var called = false
        host.assist = { called = true; true }
        ask(page, """{"action":"assist","start_listening":true}""")
        assertFalse(called)
        assertTrue(fb.pages.isEmpty())
    }

    @Test fun assistWithoutAPaneClosesOnlyTheDialogOnBack() {
        host.trust = { true }
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        val view = vitroView(page)
        ask(page)
        val dialog = fb.pages.single()
        assertTrue("under Vitro's own view while it loads", dialog.view.z < view.z)
        assertEquals(listOf("$living?conversation=1&glassworks_assist=1"), dialog.loads.toList())
        val overlay = fb.opens.single().host
        // As GeckoView tells of a new view: its blank page, then ours, whose script connects before it has loaded.
        overlay.onPageStart("about:blank")
        overlay.onPageStop(true)
        overlay.onPageStart(dialog.loads.single())
        overlay.onPageStop(true)
        assertTrue("still no dialog on it", dialog.view.z < view.z)
        val port = object : PagePort {
            override val url = dialog.loads.single()
            override val topLevel = true
            override fun post(message: JSONObject) = Unit
        }
        overlay.onConnect(port)
        overlay.onPortMessage(port, JSONObject().put("type", "assistOpened"))
        assertTrue("Above HandoffCurtain", dialog.view.z > view.z)
        assertEquals(View.VISIBLE, view.visibility)
        // hui-root removes the parameter before it opens the dialog.
        fb.opens.single().host.onLocationChange(living)
        idle()
        assertFalse(dialog.closed)
        page.goBack()
        assertTrue(dialog.closed)
        assertNull(dialog.view.parent)
        assertTrue(vitroView(page) === view)
    }

    private fun theVeilSays(title: String, tap: (VitroView) -> Unit) {
        host.trust = { true }
        val page = readyPage(RecordingEngine(paints = false))
        tap(vitroView(page))
        veilComesUp(page)
        val veil = (page.view as ViewGroup).let { g -> (0 until g.childCount).map(g::getChildAt) }.filterIsInstance<HandoffVeil>().single()
        assertEquals("Opening $title", veil.label.text.toString())
    }

    @Test fun theVeilNamesNotificationsWhenTheSidebarOpensThem() =
        theVeilSays(HeaderAction.NOTIFICATIONS.label) { it.sidebar.frontendAction(HeaderAction.NOTIFICATIONS) }

    @Test fun theVeilNamesSearchWhenTheHeaderOpensIt() =
        theVeilSays(HaText.ui("ui.common.search")) { it.header.invokeAction(HeaderAction.SEARCH) }

    /** The first browser view after a start says it's at `about:blank` once the tap has been sent there: HA went nowhere. */
    @Test fun theFirstNotificationsAfterAStartOpenThoughTheBrowserBeginsEmpty() {
        host.trust = { true }
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        vitroView(page).sidebar.frontendAction(HeaderAction.NOTIFICATIONS)
        awaitMain("HA's page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        for (url in listOf("about:blank", fp.loads.single())) {
            ha.onPageStart(url)
            ha.onLocationChange(url)
            idle()
        }
        val asked = ArrayList<String>()
        headerPage(ha, fp.loads.single()) { asked += it.getString("key") }
        assertEquals(listOf(HeaderAction.NOTIFICATIONS.key), asked)
        assertFallback(page, fp)
        // Once HA's page has been there, an empty one does end the visit, and the dashboard's address is a return again.
        ha.onLocationChange("about:blank")
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun assistForANamedPipelineUsesOnlyTheTemporaryPageAndIgnoresLateMessages() {
        val fb = RecordingEngine(paints = false)
        host.trust = { true }
        host.assist = { error("the pane uses the panel's configured pipeline") }
        val page = readyPage(fb)
        ask(page, """{"action":"assist","pipeline_id":"preferred","start_listening":true}""")
        val overlay = fb.opens.single().host
        val sent = mutableListOf<JSONObject>()
        fun portFor(address: String, top: Boolean = true) = object : PagePort {
            override val url = address
            override val topLevel = top
            override fun post(message: JSONObject) { sent += message }
        }
        val url = fb.pages.single().loads.single()
        overlay.onConnect(portFor(url, false))
        overlay.onConnect(portFor("https://example.org/"))
        assertTrue(sent.isEmpty())
        val port = portFor(url)
        overlay.onConnect(port)
        val options = sent.single { it.optString("type") == "assist" }
        assertEquals("preferred", options.getString("pipeline_id"))
        assertTrue(options.getBoolean("start_listening"))
        assertTrue(page.canGoBack)
        val shown = fb.pages.single().view
        overlay.onPageStop(true)
        assertTrue("a page that can speak says when its dialog shows", shown.z < vitroView(page).z)
        overlay.onPortMessage(port, JSONObject().put("type", "assistOpened"))
        assertTrue(shown.z > vitroView(page).z)
        val closed = JSONObject().put("type", "assistClosed")
        overlay.onPortMessage(port, closed)
        assertTrue(fb.pages.single().closed)
        host.assist = { false }
        vitroView(page).openAssist()
        overlay.onPortMessage(port, closed)
        assertEquals(2, fb.pages.size)
        val reopened = fb.pages.last()
        assertFalse(reopened.closed)
        page.load(wall)
        assertTrue(reopened.closed)
        assertNull(reopened.view.parent)
    }

    // ---- Back ----

    @Test fun backLeavesTheFieldSomebodyTypesInFirst() {
        val page = readyPage(RecordingEngine())
        val field = dev.glassworks.engine.TypingField(activity)
        vitroView(page).addView(field, 100, 40)
        idle()
        assertTrue(field.requestFocus())
        page.goBack()
        assertFalse(field.isFocused)
    }

    @Test fun backGoesThroughTheFallbackPagesOwnHistoryThenToTheNativeViewItCameFrom() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(wall)
        idle()
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)

        // Home Assistant's page moved on within itself (/todo → /config/energy): Back goes back there first.
        fp.canGoBack = true
        page.goBack()
        assertEquals(1, fp.backs)
        assertFallback(page, fp)

        // With nothing of its own left, Back returns to the view the page came from.
        fp.canGoBack = false
        page.goBack()
        idle()
        assertEquals("not the fallback's own back", 1, fp.backs)
        assertNative(page, fp)
        assertEquals(1, vitroView(page).currentViewIndex)
        assertEquals(wall, host.locations.last())

        // And Back again goes on through Vitro's history.
        page.goBack()
        idle()
        assertEquals(0, vitroView(page).currentViewIndex)
    }

    /** Pocket opens the dashboard again after a link that failed. Back from there only failed at the link again, each time. */
    @Test fun aLinkThatFailedIsNoStepBack() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        page.load(wall)
        idle()
        val link = "https://missing.example.com/help"
        page.load(link)
        idle()
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.run { onPageStart(link); onPageStop(false) }
        assertEquals(false, host.pageStops.last())

        page.loadInstead("$wall?external_auth=1")
        idle()
        assertNative(page, fp)
        assertEquals(1, vitroView(page).currentViewIndex)
        page.goBack()
        idle()
        assertEquals("the view before it", 0, vitroView(page).currentViewIndex)
        assertEquals("the link isn't asked for again", listOf(link), fp.loads.toList())
        assertFalse("and then there's nothing left", page.canGoBack)
    }

    @Test fun aFileInsteadOfAPageIsSaidAndTheDashboardComesBack() {
        val told = mutableListOf<PageHost.Unavailable>()
        host.unavailable = told
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        val file = "https://files.example.com/manual.pdf"
        page.load(file)
        idle()
        fb.fallbackOpen().host.run { onPageStart(file); onUnavailable!!(PageHost.Unavailable.DOWNLOAD); onPageStop(true) }
        idle()
        assertEquals(listOf(PageHost.Unavailable.DOWNLOAD), told)
        assertNative(page, fb.fallbackPage())
        assertFalse(page.canGoBack)
    }

    @Test fun whatAShownPageAsksForReachesTheAppAndThePageStays() {
        val told = mutableListOf<PageHost.Unavailable>()
        host.unavailable = told
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        val ask = fb.fallbackOpen().host
        PageHost.Unavailable.values().forEach { ask.onUnavailable!!(it) }
        assertEquals(PageHost.Unavailable.values().toList(), told)
        assertFallback(page, fp)

        var left = 0
        ask.onFullScreen { left++ }
        host.leaveFullScreen!!()
        assertEquals(1, left)
        page.goBack()
        idle()
        assertNative(page, fp)
        ask.onFullScreen(null)
        assertNull("over, also once the page is gone", host.leaveFullScreen)
        ask.onFullScreen { left++ }
        ask.onUnavailable!!(PageHost.Unavailable.UPLOAD)
        assertNull("nobody sees that page", host.leaveFullScreen)
        assertEquals(2, told.size)
    }

    /** With no delegate of its own the browser does what it did. */
    @Test fun aPanelHearsOfNoFiles() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        idle()
        assertNull(fb.fallbackOpen().host.onUnavailable)
    }

    @Test fun backFromAFallbackPageThePanelStartedOnGoesToTheDashboard() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertTrue("nothing native yet", server.connectUrls.isEmpty())

        page.goBack()
        awaitMain("the dashboard the panel is set to") { host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())

        // The page it started on isn't a step back: Back again stays on the dashboard.
        assertFalse(page.canGoBack)
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(listOf("$base/todo"), fp.loads.toList())
    }

    // ---- Through a page change (the core's held picture, #1159) ----

    private fun capture(page: Page): android.graphics.Bitmap? {
        var got: android.graphics.Bitmap? = null
        var answered = false
        page.capture { got = it; answered = true }
        idle()
        assertTrue("capture answers", answered)
        return got
    }

    /**
     * The native dashboard stays drawn through a page change, so the core holds no picture of it. Handing a page to HA's
     * frontend, it stays on screen over the fallback until that page paints (#1892), so the core holds none then either
     * and never shows its connecting screen. A picture asked for meanwhile is the native view on screen (#1905): never
     * the fallback's empty session. Then the fallback is a browser: the core holds a picture of its pages.
     */
    @Test fun theNativeViewKeepsThePageThroughALoadAndTheFallbackOnlyOnceItHasPainted() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        assertTrue("native: the page stays by itself", page.keepsPageThroughLoad)
        page.load(wall)
        idle()
        assertTrue("a view switch too", page.keepsPageThroughLoad)

        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertEquals("the native view covers the page while it loads", View.VISIBLE, vitroView(page).visibility)
        assertEquals(View.VISIBLE, fp.view.visibility)
        assertTrue("so the page stays through the load", page.keepsPageThroughLoad)
        fp.picture = android.graphics.Bitmap.createBitmap(4, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val left = capture(page)
        assertNotNull("nothing painted in its new session yet: the native view covering it", left)
        assertNotSame("never the fallback's empty session", fp.picture, left)
        assertTrue("the page has a size here", page.view.width > 0)
        assertEquals("the page's own size", page.view.width, left!!.width)
        assertEquals(page.view.height, left.height)
        fb.fallbackOpen().host.run { onFirstPaint(); readyPage(fb.fallbackPage().loads.last()) }
        idle()
        assertFallback(page, fp)
        assertFalse("the fallback is a browser", page.keepsPageThroughLoad)
        fb.fallbackOpen().host.onTyped()
        assertEquals("somebody types in it (#4190)", 1, host.typed)
        assertEquals("painted: its picture", fp.picture, capture(page))

        // Back on the native view, it keeps the page itself again.
        page.load(living)
        awaitMain("native again") { vitroView(page).visibility == View.VISIBLE }
        assertTrue(page.keepsPageThroughLoad)
    }

    /**
     * The hand-off reads as a step, not a restart (#1892): the native view stays over HA's page while it loads, with the
     * veil after 150 ms, and fades out once the page paints. The way back fades the native view in over HA's page, which
     * goes only once it's in. Never a blank frame either way.
     */
    @Test fun aSlowHandOffKeepsTheNativeViewUnderTheVeilAndTheWayBackFadesItIn() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        val vv = vitroView(page)
        val container = page.view as ViewGroup
        fun veil() = (0 until container.childCount).map { container.getChildAt(it) }.filterIsInstance<HandoffVeil>().singleOrNull()
        assertEquals("the native view stays over the loading page", View.VISIBLE, vv.visibility)
        assertTrue("drawn over it", vv.translationZ > fp.view.translationZ)
        assertNull("no veil yet", veil())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(HandoffCurtain.VEIL_DELAY_MS + 50))
        assertEquals("Opening page", veil()?.label?.text?.toString())
        assertTrue(page.keepsPageThroughLoad)

        fb.fallbackOpen().host.run { onFirstPaint(); readyPage(fb.fallbackPage().loads.last()) }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(HandoffCurtain.FADE_MS + 50))
        assertFallback(page, fp)
        assertNull("the veil went with it", veil())

        page.goBack()
        idle()
        assertEquals("the native view is back, fading in", View.VISIBLE, vv.visibility)
        assertEquals("over HA's page, still there", View.VISIBLE, fp.view.visibility)
        fp.picture = android.graphics.Bitmap.createBitmap(4, 2, android.graphics.Bitmap.Config.ARGB_8888)
        assertNull("mid-fade, HA's page shows through the native view and no drawing has it: no picture", capture(page))
        val restarts = fp.restarts
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(HandoffCurtain.FADE_MS + 50))
        assertNative(page, fp)
        assertEquals(1f, vv.alpha)
        assertTrue("settled: the native view's picture", capture(page).let { it != null && it !== fp.picture })
        assertEquals("HA's page starts over once it's covered", restarts + 1, fp.restarts)
    }

    /** A load that stopped before its page painted isn't a page on screen: only a failed one uncovers it. */
    @Test fun aPageStopBeforeThePaintKeepsTheNativeViewOverItAndAFailedOneUncoversIt() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        fpHost.onPageStart("$base/todo")
        fpHost.onPageStop(true)
        settleHandoff()
        assertTrue("still covering its unpainted page", page.keepsPageThroughLoad)
        assertEquals("the veil isn't solid yet", View.VISIBLE, vitroView(page).visibility)
        fpHost.onPageStop(false)
        settleHandoff()
        assertFallback(page, fp)
    }

    /**
     * Under the solid veil the dashboard stops: it isn't drawn, its cards wait with their updates and its islands stop, so
     * HA's page has the panel's CPU and GPU to itself. Cancel and Back show it at once, with the states as they are then.
     */
    @Test fun theDashboardRestsUnderTheVeilAndComesBackCurrent() {
        val fb = RecordingEngine(surfaces = true, paints = false)
        val page = readyPage(fb)
        val view = vitroView(page)
        val temp = "sensor.kitchen_temp"
        fun texts() = ParityViews.all(view).flatMap(::drawnWords)
        fun temperature(value: String) {
            server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject("""{"c": {"$temp": {"+": {"s": "$value"}}}}"""))
            awaitMain("$value in the store") { view.store.get(temp)?.state == value }
            after(500)
        }
        fun shows(value: String) = texts().any { value in it }
        assertTrue("on the dashboard", shows("21.5"))

        for ((n, leave) in listOf<(HandoffVeil) -> Unit>({ it.cancel.performClick() }, { page.goBack() }).withIndex()) {
            val before = if (n == 0) "21.5" else "30.5"
            page.load("$base/todo")
            solidVeil()
            assertEquals("not drawn", View.INVISIBLE, view.visibility)
            assertFalse("at rest", view.dashboardShown)
            assertTrue("still the native side's", page.keepsPageThroughLoad)
            after(HandoffCurtain.CANCEL_AFTER_MS)
            val now = if (n == 0) "30.5" else "40.5"
            temperature(now)
            assertTrue("its cards wait", shows(before) && !shows(now))

            val container = page.view as ViewGroup
            leave((0 until container.childCount).map { container.getChildAt(it) }.filterIsInstance<HandoffVeil>().single())
            idle()
            assertEquals("back at once", View.VISIBLE, view.visibility)
            assertEquals(1f, view.alpha)
            assertTrue(view.dashboardShown)
            assertTrue("as things are now: ${texts()}", shows(now) && !shows(before))
            assertNative(page, fb.fallbackPage())
        }

        page.load("$base/todo")
        solidVeil()
        assertFalse(view.dashboardShown)
        fb.fallbackOpen().host.run { onFirstPaint(); readyPage(fb.fallbackPage().loads.last()) }
        idle()
        assertEquals("the reveal fades the veil, not the dashboard", View.INVISIBLE, view.visibility)
        assertFallback(page, fb.fallbackPage())
        temperature("50.5")
        page.goBack()
        assertNative(page, fb.fallbackPage())
        assertTrue("and Back from HA's page too: ${texts()}", shows("50.5"))
    }

    /**
     * The islands' surfaces can't fade with the native view: they go as the veil hides it, or as it starts to fade out over
     * HA's page, and show again only once it has faded back in.
     */
    @Test fun islandSurfacesGoUnderTheVeilOrAsTheFadeStartsAndComeBackOnceTheReturnIsIn() {
        val fb = RecordingEngine(surfaces = true, paints = false)
        val page = readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        val surface = (fb.islandPages().single().view as ViewGroup).getChildAt(0) as SurfaceView
        // A toast moves meanwhile: it comes up a second from now, in the second pass.
        vitroView(page).setConnectionBanner("Connection lost. Reconnecting…")
        // Ready while the veil still comes up, then ready under the solid one.
        for (solid in listOf(false, true)) {
            page.load("$base/todo")
            veilComesUp(page)
            assertEquals("the veil comes up: the island still shows on the native view", View.VISIBLE, surface.visibility)
            if (solid) {
                solidVeil()
                assertEquals("under the solid veil: stopped", View.INVISIBLE, surface.visibility)
            }
            fb.fallbackOpen().host.run { onFirstPaint(); readyPage(fb.fallbackPage().loads.last()) }
            idle()
            assertEquals("the native view, fading out unless the veil hid it", if (solid) View.INVISIBLE else View.VISIBLE, vitroView(page).visibility)
            assertEquals("its island already gone", View.INVISIBLE, surface.visibility)
            val fp = fb.fallbackPage()
            assertFallback(page, fp)

            page.goBack()
            idle()
            assertEquals("fading in over HA's page: the island waits", View.INVISIBLE, surface.visibility)
            assertNative(page, fp)
            assertEquals(View.VISIBLE, surface.visibility)
        }
        // Cancelled under the solid veil: nothing fades, so it shows with the native view.
        page.load("$base/todo")
        solidVeil()
        assertEquals(View.INVISIBLE, surface.visibility)
        page.goBack()
        idle()
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        assertEquals("with its island", View.VISIBLE, surface.visibility)
    }

    /** Another page while the native view fades out: the veil covers again, whole, and its islands stay stopped until Back. */
    @Test fun anotherPageDuringTheFadeCoversAgainAndBackBringsTheIslands() {
        val fb = RecordingEngine(surfaces = true, paints = false)
        val page = readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        val surface = (fb.islandPages().single().view as ViewGroup).getChildAt(0) as SurfaceView
        for (solid in listOf(false, true)) {
            page.load("$base/todo")
            if (solid) solidVeil() else veilComesUp(page)
            fb.fallbackOpen().host.run { onFirstPaint(); readyPage(fb.fallbackPage().loads.last()) }
            idle()
            assertEquals("fading out: the island's surface gone", View.INVISIBLE, surface.visibility)
            page.load("$base/logbook?area_id=kitchen")
            idle()
            assertTrue("covering again", page.keepsPageThroughLoad)
            assertEquals("under the whole veil", View.INVISIBLE, vitroView(page).visibility)
            assertEquals("its island stopped", View.INVISIBLE, surface.visibility)
            page.goBack()
            assertNative(page, fb.fallbackPage())
            assertEquals("and back with it", View.VISIBLE, surface.visibility)
        }
    }

    @Test fun calendarUsesTheListedPanelAndBackRestoresTheDashboard() {
        server.otherPanels = mapOf("calendar" to "calendar")
        server.initialEntities.put("calendar.home", JSONObject("""{"s":"off","a":{"friendly_name":"Home"}}"""))
        server.initialEntities.put("calendar.guest", JSONObject("""{"s":"off","a":{"friendly_name":"Guest"}}"""))
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"calendar.home","pl":"local_calendar"}]}""")
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val owner = vitroView(page)
        page.load("$base/calendar")
        awaitMain("calendar events") {
            server.commands("calendar/event/subscribe").map { it.optString("entity_id") }.toSet() == setOf("calendar.home", "calendar.guest")
        }
        assertEquals("calendar", owner.overlayPanel?.sidebarPath)
        assertTrue(fb.opens.none { it.background == Color.BLACK })
        assertEquals("$base/calendar", host.locations.last())
        page.goBack()
        idle()
        assertNull(owner.overlayPanel)
        assertEquals(living, host.locations.last())
        owner.session!!.openCalendarPage()
        idle()
        assertNull(owner.overlayPanel)
        assertTrue(fb.opens.any { it.background == Color.BLACK })
    }

    @Test fun anUnlistedCalendarPanelStaysInHomeAssistant() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        page.load("$base/calendar")
        idle()
        assertNull(vitroView(page).overlayPanel)
        assertTrue(fb.opens.any { it.background == Color.BLACK })
        assertTrue(server.commands("calendar/event/subscribe").isEmpty())
    }

    @Test fun theTodoPanelUsesTheExistingSessionAndBackRestoresDashboardFocus() {
        server.otherPanels = mapOf("todo" to "todo")
        server.initialEntities.put("todo.chores", JSONObject("""{"s":"1","a":{"friendly_name":"Chores","supported_features":127}}"""))
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"todo.chores","pl":"local_todo"}]}""")
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val owner = vitroView(page)
        val panelUrl = "$base/todo?entity_id=todo.chores"
        page.load(panelUrl)
        awaitMain("to-do items") { server.commands("todo/item/subscribe").isNotEmpty() }
        assertEquals("todo", owner.overlayPanel?.sidebarPath)
        assertEquals(1, server.commands("todo/item/subscribe").size)
        assertTrue(fb.opens.none { it.background == Color.BLACK })
        assertEquals(panelUrl, host.locations.last())
        assertTrue(owner.insetViews.all { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
        page.goBack()
        idle()
        assertNull(owner.overlayPanel)
        assertEquals(living, host.locations.last())
        assertTrue(owner.insetViews.none { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
    }

    /** #1736: the media page is Vitro's for the player whose card it was opened from, folder by folder, and nobody else's. */
    @Test fun aMediaCardsPlayerIsBrowsedInPlaceAndBackGoesFolderByFolder() {
        val player = "media_player.lounge"
        fun folder(id: String, title: String, child: String) = JSONObject("""{"title":"$title","media_class":"directory","media_content_type":"dir",
            "media_content_id":"$id","can_play":false,"can_expand":true,"children_media_class":"album","children":[
            {"title":"$child","media_class":"album","media_content_type":"dir","media_content_id":"$child","can_play":false,"can_expand":true}]}""")
        server.otherPanels = mapOf("media-browser" to "media-browser", "todo" to "todo")
        server.initialEntities.put(player, JSONObject("""{"s":"idle","a":{"friendly_name":"Lounge","supported_features":147456}}"""))
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replaceFirst("""{"type": "tile", "entity": "light.lounge_lamp"}""", """{"type": "media-control", "entity": "$player"}"""))
        server.mediaFolders = mapOf("" to folder("", "Lounge", "a/b,c"), "a/b,c" to folder("a/b,c", "Inside", "deeper"))
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val owner = vitroView(page)
        val root = "$base/media-browser/$player"
        page.load(root)
        idle()
        assertNull("a link to it is Home Assistant's", owner.overlayPanel)
        assertTrue(server.commands("media_player/browse_media").isEmpty())
        page.load(living)
        idle()
        ParityViews.all(owner).first { it.contentDescription == "Browse media" }.performClick()
        awaitMain("the first folder") { owner.overlayPanel?.isLoading == false }
        val panel = owner.overlayPanel
        assertEquals("media-browser", panel?.sidebarPath)
        assertEquals(root, host.locations.last())
        ParityViews.all(panel!!).first { it.isShown && it.contentDescription == "a/b,c" }.performClick()
        awaitMain("the second folder") { owner.overlayPanel?.isLoading == false && server.commands("media_player/browse_media").size == 2 }
        assertEquals("$root/dir%2Ca%2Fb%2Cc", host.locations.last())
        org.junit.Assert.assertSame("the same page moves on", panel, owner.overlayPanel)
        val asked = server.commands("media_player/browse_media")
        assertFalse(asked[0].has("media_content_id"))
        assertEquals("a/b,c", asked[1].getString("media_content_id"))
        assertEquals("dir", asked[1].getString("media_content_type"))
        page.goBack()
        idle()
        assertEquals(root, host.locations.last())
        org.junit.Assert.assertSame(panel, owner.overlayPanel)
        assertEquals("the folder it came from is still there", 2, server.commands("media_player/browse_media").size)
        page.goBack()
        idle()
        assertNull(owner.overlayPanel)
        assertEquals(living, host.locations.last())
        assertTrue(server.commands("call_service").isEmpty())
        // Another player's page is still Home Assistant's.
        page.load("$base/media-browser/media_player.other")
        idle()
        assertNull(owner.overlayPanel)
    }

    /** #5512: a browsed player stays native while Back can still reach a folder (even after opening a dashboard from the sidebar), and is forgotten once none remain. */
    @Test fun aBrowsedMediaPlayerStaysForSidebarBackAndIsForgottenOnceNoFolderRemainsInHistory() {
        val player = "media_player.lounge"
        fun folder(id: String, title: String, child: String) = JSONObject("""{"title":"$title","media_class":"directory","media_content_type":"dir",
            "media_content_id":"$id","can_play":false,"can_expand":true,"children_media_class":"album","children":[
            {"title":"$child","media_class":"album","media_content_type":"dir","media_content_id":"$child","can_play":false,"can_expand":true}]}""")
        server.otherPanels = mapOf("media-browser" to "media-browser")
        server.dashboards = org.json.JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "other-dash").put("title", "Other"))
        server.panelTitles = mapOf("wall-test" to "Wall", "other-dash" to "Other")
        server.dashboardConfigs = server.dashboardConfigs + ("other-dash" to JSONObject(FakeHaServer.DASHBOARD_JSON))
        server.initialEntities.put(player, JSONObject("""{"s":"idle","a":{"friendly_name":"Lounge","supported_features":147456}}"""))
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replaceFirst("""{"type": "tile", "entity": "light.lounge_lamp"}""", """{"type": "media-control", "entity": "$player"}"""))
        server.mediaFolders = mapOf("" to folder("", "Lounge", "inside"), "inside" to folder("inside", "Inside", "deeper"))
        val fb = RecordingEngine()
        val page = warmPage(fb)
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":false,"hideSidebar":false}}"""))
        val owner = vitroView(page)
        val root = "$base/media-browser/$player"
        val sub = "$root/dir%2Cinside"

        // Browse from the media card into a subfolder.
        ParityViews.all(owner).first { it.contentDescription == "Browse media" }.performClick()
        awaitMain("the first folder") { owner.overlayPanel?.isLoading == false }
        ParityViews.all(owner.overlayPanel!!).first { it.isShown && it.contentDescription == "inside" }.performClick()
        awaitMain("the subfolder") { owner.overlayPanel?.isLoading == false && server.commands("media_player/browse_media").size == 2 }
        assertEquals(sub, host.locations.last())

        // Open another dashboard from the sidebar: media panel closes, but folders remain in Back history.
        owner.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1280, 800)
        awaitMain("sidebar dashboard row") { all(owner.sidebar).any { it.tag == "other-dash" } }
        all(owner.sidebar).first { it.tag == "other-dash" }.performClick()
        awaitMain("other dashboard shown") { owner.overlayPanel == null && host.locations.lastOrNull()?.startsWith("$base/other-dash") == true }
        assertTrue("sidebar dashboard stayed native", fb.pages.isEmpty())

        // Back from that dashboard returns to the subfolder natively in Vitro (not Home Assistant's page).
        page.goBack()
        awaitMain("back to subfolder natively") { owner.overlayPanel?.isLoading == false }
        assertEquals("media-browser", owner.overlayPanel?.sidebarPath)
        assertEquals(sub, host.locations.last())
        assertTrue("Back to folder stayed native", fb.pages.isEmpty())

        // Back through the root folder and off to the starting dashboard: no folders remain in history.
        page.goBack()
        idle()
        assertEquals(root, host.locations.last())
        assertEquals("media-browser", owner.overlayPanel?.sidebarPath)
        page.goBack()
        idle()
        assertNull(owner.overlayPanel)
        assertEquals(living, host.locations.last())

        // A later plain link to the same player now opens in Home Assistant's page, not Vitro.
        page.load(root)
        idle()
        assertNull("plain link after leaving all folders must not reopen Vitro's media page", owner.overlayPanel)
        assertFallback(page, fb.fallbackPage())
        assertEquals(root, fb.fallbackPage().loads.last())
    }

    /** NativePanels.closeUnlessItMoves compares origin too: `/media-browser/<same player>` on another host closes the native panel. */
    @Test fun openingTheSameMediaPlayerOnAnotherOriginClosesTheNativeMediaPanel() {
        val player = "media_player.lounge"
        server.otherPanels = mapOf("media-browser" to "media-browser")
        server.initialEntities.put(player, JSONObject("""{"s":"idle","a":{"friendly_name":"Lounge","supported_features":147456}}"""))
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replaceFirst("""{"type": "tile", "entity": "light.lounge_lamp"}""", """{"type": "media-control", "entity": "$player"}"""))
        server.mediaFolders = mapOf("" to JSONObject("""{"title":"Lounge","media_class":"directory","media_content_type":"dir","media_content_id":"",
            "can_play":false,"can_expand":true,"children_media_class":"album","children":[]}"""))
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val owner = vitroView(page)
        val root = "$base/media-browser/$player"
        val foreign = "http://192.0.2.99:8123/media-browser/$player"

        ParityViews.all(owner).first { it.contentDescription == "Browse media" }.performClick()
        awaitMain("native media panel open") { owner.overlayPanel?.isLoading == false }
        assertEquals("media-browser", owner.overlayPanel?.sidebarPath)

        page.load(foreign)
        idle()
        assertNull("native media panel must close when navigating to another origin", owner.overlayPanel)
        assertFallback(page, fb.fallbackPage())
        assertEquals(foreign, fb.fallbackPage().loads.last())

        // Back from the foreign page still returns to our panel's own media folder natively.
        page.goBack()
        awaitMain("back returns to our origin's native media panel") { owner.overlayPanel?.isLoading == false }
        assertEquals(root, host.locations.last())
    }

    /** One `play_media` for a tap, on the connection of that moment: a refusal isn't tried again, and a tap without one isn't kept. */
    @Test fun aSongIsSentOnceAndNeverKeptForTheNextConnection() {
        val player = "media_player.lounge"
        server.otherPanels = mapOf("media-browser" to "media-browser")
        server.initialEntities.put(player, JSONObject("""{"s":"idle","a":{"friendly_name":"Lounge","supported_features":147968}}"""))
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replaceFirst("""{"type": "tile", "entity": "light.lounge_lamp"}""", """{"type": "media-control", "entity": "$player"}"""))
        server.mediaFolders = mapOf("" to JSONObject("""{"title":"Lounge","media_class":"directory","media_content_type":"dir","media_content_id":"",
            "can_play":false,"can_expand":true,"children_media_class":"track","children":[
            {"title":"Song","media_class":"track","media_content_type":"song","media_content_id":"song/1","can_play":true,"can_expand":false}]}"""))
        val fb = RecordingEngine()
        val owner = vitroView(warmPage(fb))
        ParityViews.all(owner).first { it.contentDescription == "Browse media" }.performClick()
        awaitMain("the folder") { owner.overlayPanel?.isLoading == false }
        fun tap() = ParityViews.all(owner.overlayPanel!!).first { it.isShown && it.contentDescription == "Song" }.performClick()
        fun calls() = server.commands("call_service")
        server.callServiceError = JSONObject().put("code", "home_assistant_error").put("message", "The speaker is off.")
        tap()
        awaitMain("the call") { calls().size == 1 }
        assertEquals("play_media", calls()[0].getString("service"))
        val data = calls()[0].getJSONObject("service_data")
        assertEquals(setOf("entity_id", "media_content_id", "media_content_type"), data.keys().asSequence().toSet())
        assertEquals(listOf(player, "song/1", "song"), listOf("entity_id", "media_content_id", "media_content_type").map(data::getString))
        awaitMain("the refusal") { ParityViews.all(owner.overlayPanel!!).any { it.isShown && it is dev.glassworks.engine.vitro.panels.PickedPlayer } }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val lost = owner.session!!
        server.refuseConnections = true
        server.dropConnection()
        awaitMain("the lost connection") { !lost.haConnected() }
        tap()
        idle()
        server.refuseConnections = false
        awaitMain("the next connection") { owner.session!!.haConnected() }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertEquals("the tap without a connection is gone, the refused one too", 1, calls().size)
        assertTrue("still this page", fb.opens.isEmpty() || owner.overlayPanel != null)
    }

    /** A tap that opens Home Assistant's page, and another folder tapped before that page is there or gone back to after it. */
    @Test fun aMediaFolderIsStillVitrosAfterATapOpenedHomeAssistants() {
        val player = "media_player.lounge"
        fun folder(id: String, child: String) = JSONObject("""{"title":"$id","media_class":"directory","media_content_type":"dir",
            "media_content_id":"$id","can_play":false,"can_expand":true,"children_media_class":"album","children":[
            {"title":"$child","media_class":"album","media_content_type":"dir","media_content_id":"$child","can_play":false,"can_expand":true},
            {"title":"Song","media_class":"track","media_content_type":"song","media_content_id":"song","can_play":true,"can_expand":false}]}""")
        server.otherPanels = mapOf("media-browser" to "media-browser")
        server.initialEntities.put(player, JSONObject("""{"s":"idle","a":{"friendly_name":"Lounge","supported_features":147456}}"""))
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replaceFirst("""{"type": "tile", "entity": "light.lounge_lamp"}""", """{"type": "media-control", "entity": "$player"}"""))
        server.mediaFolders = mapOf("" to folder("Lounge", "inside"), "inside" to folder("inside", "deeper"))
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val owner = vitroView(page)
        val root = "$base/media-browser/$player"
        fun tap(name: String) = ParityViews.all(owner.overlayPanel!!).first { it.isShown && it.contentDescription == name }.performClick()
        fun pick() = ParityViews.all(owner.overlayPanel!!).filterIsInstance<dev.glassworks.engine.vitro.panels.PickedPlayer>().first().performClick()
        ParityViews.all(owner).first { it.contentDescription == "Browse media" }.performClick()
        awaitMain("the first folder") { owner.overlayPanel?.isLoading == false }
        pick()
        assertEquals(root, fb.pages.single().loads.last())
        tap("inside")
        awaitMain("the folder tapped while Home Assistant's page was opening") { owner.overlayPanel?.isLoading == false }
        assertEquals("$root/dir%2Cinside", host.locations.last())
        assertTrue(ParityViews.all(owner.overlayPanel!!).any { it.isShown && it.contentDescription == "deeper" })
        pick()
        idle()
        page.goBack()
        awaitMain("the folder above, not the dashboard") { owner.overlayPanel?.isLoading == false }
        assertEquals(root, host.locations.last())
        assertTrue(server.commands("call_service").isEmpty())
    }

    @Test fun anUnlistedTodoPanelStaysInHomeAssistant() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        page.load("$base/todo")
        idle()
        assertNull(vitroView(page).overlayPanel)
        assertTrue(fb.opens.any { it.background == Color.BLACK })
        assertTrue(server.commands("todo/item/subscribe").isEmpty())
    }

    /**
     * HA's History panel (#1736): on a narrow panel (HA's 870 px breakpoint, where its sources pane is closed) with
     * entity targets, Vitro draws it over the native view, and Back returns to the view it came from. The narrow
     * panel's Sources chip opens HA's frontend once the range loads. A device target also opens the frontend.
     */
    @Test fun theHistoryPanelIsNativeWhereVitroDrawsItAndBackReturns() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val history = "$base/history?entity_id=sensor.living_room_temperature&start_date=2026-11-11T16%3A00%3A00.000Z&end_date=2026-11-12T16%3A00%3A00.000Z"
        page.load(history)
        idle()
        val vv = vitroView(page)
        val panel = vv.nativePanel
        assertNotNull("drawn natively", panel)
        assertTrue("no fallback page for it", fb.opens.none { it.background == Color.BLACK })
        assertEquals(history, host.locations.last())
        assertEquals(listOf("sensor.living_room_temperature"), panel!!.shown.entityIds)

        // Previous: the range moves back by its length here, the page's location replaced with the panel's new URL.
        // Idling the main looper doesn't wait for the socket. Hold the new range's statistics so the
        // disabled chip and its eventual handoff are exercised regardless of how quickly HA replies.
        val statistics = "recorder/statistics_during_period"
        server.holdTypes += statistics
        all(panel).single { it.contentDescription == "Previous" }.performClick()
        idle()
        val moved = "$base/history?entity_id=sensor.living_room_temperature&start_date=2026-11-10T16%3A00%3A00.000Z&end_date=2026-11-11T16%3A00%3A00.000Z"
        assertEquals(moved, host.locations.last())
        assertNotNull("still native", vv.nativePanel)

        // The Sources chip: HA's sources sheet, in HA's frontend at the panel's URL.
        val chip = all(panel).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "Sources: 1" }.parent as View
        assertFalse("Sources disabled while the new range loads", chip.isEnabled)
        chip.performClick()
        idle()
        assertTrue("no handoff while loading", fb.opens.none { it.background == Color.BLACK })
        server.release(statistics)
        awaitMain("Sources enabled after the history and statistics arrive") { chip.isEnabled }
        chip.performClick()
        idle()
        assertEquals(listOf("$base/history?entity_id=sensor.living_room_temperature&start_date=2026-11-10T16%3A00%3A00.000Z&end_date=2026-11-11T16%3A00%3A00.000Z"),
            fb.fallbackPage().loads.toList())
        settleHandoff()
        // HA's page painted over it: the panel stopped and went, its history no longer followed under the page.
        assertNull("HA's page took it", vv.nativePanel)

        page.goBack()
        idle()
        page.load(history)
        idle()
        assertNotNull(vv.nativePanel)

        page.goBack()
        idle()
        assertNull("Back closes it", vv.nativePanel)
        assertEquals(living, host.locations.last())

        // A device target: HA's frontend.
        page.load("$base/history?device_id=d1")
        idle()
        assertNull(vv.nativePanel)
        assertEquals("$base/history?device_id=d1", fb.fallbackPage().loads.last())
    }

    private fun settleDashboard() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))

    @Test fun dashboardLoadsNeverStartGeckoOrRetryFailedReads() {
        val fb = RecordingEngine().apply { recorderResponse = { it(null) } }
        val page = readyPage(fb)
        repeat(3) { page.load(living); settleDashboard() }
        assertTrue(fb.recorderReads.isEmpty())
        assertNull(fb.started)
        page.load("$base/history")
        idle()
        assertTrue("a cold visit goes directly to HA", fb.recorderReads.isEmpty())
        assertEquals("$base/history", fb.fallbackPage().loads.single())
        page.load(living)
        settleDashboard()
        page.load("$base/logbook")
        idle()
        assertEquals("HA started Gecko, so try one read", 1, fb.recorderReads.size)
        repeat(3) { page.load(living); settleDashboard() }
        assertEquals("dashboard loads do not retry", 1, fb.recorderReads.size)
        fb.recorderResponse = { it(JSONObject()) }
        page.load("$base/logbook")
        idle()
        assertEquals(2, fb.recorderReads.size)
        assertNotNull(vitroView(page).nativePanel)
    }

    @Test fun anIslandDashboardNeverCompetesWithRecorderReads() {
        val fb = RecordingEngine(surfaces = true)
        readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        settleDashboard()
        assertTrue(fb.recorderReads.isEmpty())
    }

    @Test fun theLastReadFromHaSeedsTheNextVisitWithoutAnotherSession() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/history")
        idle()
        val ha = fb.fallbackOpen().host
        var picked = "light.before"
        val reads = mutableListOf<String>()
        var connected: PagePort? = null
        fun connect(address: String, top: Boolean) {
            val port = object : PagePort {
                override val url = address
                override val topLevel = top
                override fun post(message: JSONObject) {
                    if (message.optString("type") != "readRecorder") return
                    assertEquals("read before Gecko loses its surface", View.VISIBLE, fb.fallbackPage().view.visibility)
                    reads += address
                    val data = JSONObject().put("historyPickedValue", """{"entity_id":"$picked"}""").put("other", "ignored")
                    ha.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")).put("json", data.toString()))
                }
            }
            connected = port
            ha.onConnect(port)
        }
        connect("$base/history", false)
        connect("http://192.0.2.20/history", true)
        assertTrue(reads.isEmpty())
        connect("$base/history", true)
        assertEquals(listOf("$base/history"), reads)
        // The existing helper reports storage changes. Use only the signal and ask for the four keys.
        val signal = JSONObject().put("type", "pageStorage")
        ha.onPortMessage(connected!!, signal)
        assertEquals("refresh from the connected document", 2, reads.size)
        picked = "light.after"
        page.load(living)
        settleHandoff()
        assertEquals("a final read before closing", 3, reads.size)
        page.load("$base/history")
        idle()
        assertEquals(listOf("light.after"), vitroView(page).nativePanel!!.shown.entityIds)
        assertTrue(fb.recorderReads.isEmpty())
    }

    @Test fun contentLossDuringTheFinalReadHidesAndRestartsTheFallbackOnce() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/history")
        idle()
        val ha = fb.fallbackOpen().host
        val fp = fb.fallbackPage()
        val before = fp.restarts
        var reads = 0
        ha.onConnect(object : PagePort {
            override val url = "$base/history"
            override val topLevel = true
            override fun post(message: JSONObject) {
                if (message.optString("type") == "readRecorder" && ++reads == 2) ha.onContentGone(killed = true)
            }
        })
        page.load(living)
        settleDashboard()
        assertEquals(2, reads)
        assertEquals(View.GONE, fp.view.visibility)
        assertEquals(before + 1, fp.restarts)
    }

    @Test fun missingFinalReplyInvalidatesTheLiveSnapshotAndLateDataCannotWin() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/history")
        idle()
        val ha = fb.fallbackOpen().host
        var seq = 0
        fun answer(port: PagePort) {
            val stale = JSONObject().put("historyPickedValue", """{"entity_id":"light.stale"}""")
            ha.onPortMessage(port, JSONObject().put("type", "recorder").put("seq", seq).put("json", stale.toString()))
        }
        val port = object : PagePort {
            override val url = "$base/history"
            override val topLevel = true
            override fun post(message: JSONObject) {
                val first = seq == 0
                seq = message.getInt("seq")
                if (first) answer(this)
            }
        }
        ha.onConnect(port)
        assertTrue(seq > 0)
        page.load(living)
        settleDashboard()
        answer(port)
        page.load("$base/history")
        idle()
        assertTrue(vitroView(page).nativePanel!!.shown.entityIds.isEmpty())
        assertEquals(1, fb.recorderReads.size)
    }

    private fun warmPage(fb: RecordingEngine, testDashboard: String? = null) =
        readyPage(fb.apply { started = settings }, testDashboard = testDashboard)

    @Test fun recorderWaitsForOneFilteredQueryAndReusesTheSameOrigin() {
        var answer: ((JSONObject?) -> Unit)? = null
        val fb = RecordingEngine().apply { recorderResponse = { answer = it } }
        val page = warmPage(fb)
        page.load("$base/logbook")
        idle()
        assertEquals(1, fb.recorderReads.size)
        assertNull(vitroView(page).nativePanel)
        assertTrue(server.commands("logbook/event_stream").isEmpty())
        answer!!(JSONObject()
            .put("logbookPickedValue", """{"entity_id":["light.kitchen","sensor.hall"]}""")
            .put("logbookSourceFilters", """{"types":["light"]}""")
            .put("historyPickedValue", """{"entity_id":"sensor.hall"}""")
            .put("historySourceFilters", """{"types":["sensor"]}"""))
        awaitMain("filtered Activity") { server.commands("logbook/event_stream").isNotEmpty() }
        assertEquals("""["light.kitchen"]""", server.commands("logbook/event_stream").single().getJSONArray("entity_ids").toString())
        page.load("$base/history")
        awaitMain("saved history") { server.commands("history/stream").isNotEmpty() }
        assertEquals("""["sensor.hall"]""", server.commands("history/stream").single().getJSONArray("entity_ids").toString())
        assertEquals(1, fb.recorderReads.size)
    }

    @Test fun recorderNoMatchNeverBroadensToTheWholeHome() {
        val fb = RecordingEngine().apply {
            recorderResponse = { it(JSONObject()
                .put("logbookPickedValue", """{"entity_id":["light.kitchen"]}""")
                .put("logbookSourceFilters", """{"types":["sensor"]}""")) }
        }
        val page = warmPage(fb)
        page.load("$base/logbook")
        idle()
        assertEquals(listOf("light.kitchen"), vitroView(page).nativePanel!!.shown.entityIds)
        assertTrue(server.commands("logbook/event_stream").isEmpty())
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun recorderRejectsAChildFrameAtTheExactUrl() {
        val fb = RecordingEngine().apply { recorderTopLevel = false }
        val page = warmPage(fb)
        page.load("$base/history")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertTrue(fb.recorderReads.isEmpty())
        assertEquals("$base/history", fb.fallbackPage().loads.single())
    }

    @Test fun recorderStoredAreaUsesTheOriginalUrlInHa() {
        val fb = RecordingEngine().apply {
            recorderResponse = { it(JSONObject().put("historyPickedValue", """{"area_id":"kitchen"}""")) }
        }
        val page = warmPage(fb)
        page.load("$base/history?back=1")
        idle()
        assertEquals("$base/history?back=1", fb.fallbackPage().loads.single())
        assertTrue(server.commands("history/stream").isEmpty())
    }

    @Test fun recorderReadAfterBackCannotMountOverAnotherView() {
        var answer: ((JSONObject?) -> Unit)? = null
        val fb = RecordingEngine().apply { recorderResponse = { answer = it } }
        val page = warmPage(fb)
        page.load("$base/logbook")
        idle()
        page.goBack()
        answer!!(JSONObject())
        idle()
        assertNull(vitroView(page).nativePanel)
        assertTrue(server.commands("logbook/event_stream").isEmpty())
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun recorderRejectsAnotherOriginBeforeReadingAndLetsHaLoadItsDefaults() {
        val fb = RecordingEngine().apply { recorderSender = { it.replace("192.0.2.10", "192.0.2.20") } }
        val page = warmPage(fb)
        page.load("$base/logbook")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue(fb.recorderReads.isEmpty())
        assertNull(vitroView(page).nativePanel)
        assertEquals("$base/logbook", fb.fallbackPage().loads.single())
    }

    @Test fun aStorageFailureHandsOffTheOriginalUrlWithoutAQuery() {
        val fb = RecordingEngine().apply { recorderResponse = { it(null) } }
        val page = warmPage(fb)
        val url = "$base/history?entity_id=light.kitchen&back=1"
        page.load(url)
        idle()
        assertNull(vitroView(page).nativePanel)
        assertEquals(url, fb.fallbackPage().loads.single())
        assertTrue(server.commands("history/stream").isEmpty())
    }

    @Test fun recorderTimeoutNeverStartsAnUnfilteredQueryOrReplacesHaLater() {
        var answer: ((JSONObject?) -> Unit)? = null
        val fb = RecordingEngine().apply { recorderResponse = { answer = it } }
        val page = warmPage(fb)
        val url = "$base/logbook"
        page.load(url)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertEquals("one visible handoff by the deadline", 1, fb.opens.count { it.background == Color.BLACK })
        assertEquals(url, fb.fallbackPage().loads.single())
        answer!!(JSONObject())
        idle()
        assertNull(vitroView(page).nativePanel)
        assertTrue(server.commands("logbook/event_stream").isEmpty())
    }

    @Test fun invalidStoredJsonAndUnrelatedKeysLeaveThePanelAtItsDefaults() {
        val fb = RecordingEngine().apply {
            recorderResponse = { it(JSONObject().put("historyPickedValue", "[").put("historySourceFilters", "}")
                .put("unrelated", """{"entity_id":"light.kitchen"}""")) }
        }
        val page = warmPage(fb)
        page.load("$base/history")
        idle()
        assertTrue(vitroView(page).nativePanel!!.shown.targets.isEmpty())
        assertTrue(server.commands("history/stream").isEmpty())
        assertEquals(1, fb.recorderReads.size)
    }

    @Test fun backFromAllActivityReturnsToTheDashboardThatOpenedIt() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val activity = "$base/logbook?back=1"
        page.load(activity)
        idle()
        val view = vitroView(page)
        assertTrue(view.nativePanel?.shown?.isLogbook == true)
        assertEquals(activity, host.locations.last())
        assertTrue(fb.opens.none { it.background == Color.BLACK })

        page.goBack()
        idle()
        assertNull(view.nativePanel)
        assertEquals(living, host.locations.last())
    }

    @Test fun aDashboardRefreshCannotReclaimTheRouteWhileRecorderStorageIsPending() {
        var answer: ((JSONObject?) -> Unit)? = null
        val fb = RecordingEngine().apply { recorderResponse = { answer = it } }
        val page = warmPage(fb)
        val view = vitroView(page)
        val history = "$base/history?back=1"
        page.load(history)
        val before = host.locations.size
        view.setDashboard(view.dashboard!!, "living")
        idle()
        assertEquals("the dashboard no longer owns the route", before, host.locations.size)
        answer!!(JSONObject())
        idle()
        assertNotNull(view.nativePanel)
        assertEquals(history, host.locations.last())
        page.goBack()
        idle()
        assertNull(view.nativePanel)
        assertEquals(living, host.locations.last())
    }

    @Test fun theDashboardUnderTheHistoryPanelReportsNoLocationWhenItsConfigChanges() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val history = "$base/history?entity_id=sensor.living_room_temperature"
        page.load(history)
        idle()
        assertNotNull(vitroView(page).nativePanel)
        // HA's dashboard config changes while the panel owns the page: the dashboard under it gives up the route.
        val asked = server.commands("lovelace/config").size
        server.dashboardConfig = JSONObject(server.dashboardConfig.toString()).put("title", "Changed")
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))
        // Whatever the client fetches for it lands (a second at most) and builds nothing that claims the page.
        val until = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < until && server.commands("lovelace/config").size == asked) { idle(); Thread.sleep(20) }
        repeat(10) { idle(); Thread.sleep(20) }
        assertEquals(history, host.locations.last())
        assertNotNull(vitroView(page).nativePanel)
        // Back: the dashboard again, its route its own.
        page.goBack()
        awaitMain("living") { host.locations.last() == living }
    }

    @Test fun anotherAllowedHasHistoryIsItsFrontendsNotReadThroughThisOnesSession() {
        // Two Home Assistants are the panel's (its own, and a test hold's): the page's client is on the first.
        val other = "http://192.0.2.20:8123"
        val fb = RecordingEngine()
        val page = warmPage(fb, testDashboard = "$other/lovelace/0")
        val url = "$other/history?entity_id=sensor.living_room_temperature"
        page.load(url)
        idle()
        assertNull("not drawn with this HA's session", vitroView(page).nativePanel)
        assertEquals(url, fb.fallbackPage().loads.last())
    }

    @Test fun returningFromTheFrontendReadsAnyChangedFiltersBeforeReopening() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        val picked = "$base/history?entity_id=sensor.living_room_temperature"
        val other = "$base/history?entity_id=sensor.outside_temperature"
        page.load("$base/history")
        idle()
        page.load(living)
        idle()
        fb.recorderResponse = { it(JSONObject().put("historyPickedValue", """{"entity_id":"sensor.living_room_temperature"}""")) }
        page.load("$base/todo")
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        fb.fallbackOpen().host.onLocationChange("$picked&start_date=2026-11-11T16%3A00%3A00.000Z&end_date=2026-11-12T16%3A00%3A00.000Z")
        idle()
        page.load(living)
        awaitMain("native") { host.messages("ready").isNotEmpty() }

        page.load(picked)
        idle()
        assertNotNull(vitroView(page).nativePanel)
        assertEquals(2, fb.recorderReads.size)
        page.load(other)
        idle()
        assertNotNull(vitroView(page).nativePanel)
    }

    @Config(qualifiers = "w1280dp-h800dp")
    @Test fun theHistoryPanelIsNativeBesideItsSourcesPaneWhereWide() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        page.load("$base/history?entity_id=sensor.living_room_temperature")
        idle()
        val panel = vitroView(page).nativePanel
        assertNotNull("drawn natively", panel)
        assertTrue("its sources pane beside the results", panel!!.paneShown)
        assertTrue("no fallback page for it", fb.opens.none { it.background == Color.BLACK })
    }

    @Config(qualifiers = "w870dp-h800dp")
    @Test fun atHasBreakpointThePanelIsNarrow() {
        val page = warmPage(RecordingEngine())
        page.load("$base/history?entity_id=sensor.living_room_temperature")
        idle()
        val panel = vitroView(page).nativePanel ?: throw AssertionError("drawn natively")
        assertFalse("870 px is HA's narrow layout: no pane", panel.paneShown)
    }

    @Config(qualifiers = "w871dp-h800dp")
    @Test fun aPixelPastHasBreakpointThePanelIsWide() {
        val page = warmPage(RecordingEngine())
        page.load("$base/history?entity_id=sensor.living_room_temperature")
        idle()
        val panel = vitroView(page).nativePanel ?: throw AssertionError("drawn natively")
        assertTrue("871 px: the pane beside the results", panel.paneShown)
    }

    @Config(qualifiers = "w1280dp-h800dp")
    @Test fun removingATargetStaysNativeOnceTheStoredFiltersAreKnown() {
        val fb = RecordingEngine()
        val page = warmPage(fb)
        page.load("$base/history")
        idle()
        page.load(living)
        idle()
        // Visiting this selection in HA used to force the rest of the flow to its frontend.
        page.load("$base/todo")
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        fb.fallbackOpen().host.onLocationChange("$base/history?entity_id=sensor.living_room_temperature")
        idle()
        page.load(living)
        awaitMain("native") { vitroView(page).dashboard != null }
        // Two targets it never showed: native, beside the pane.
        page.load("$base/history?entity_id=sensor.living_room_temperature%2Csensor.outside_temperature")
        idle()
        val panel = vitroView(page).nativePanel ?: throw AssertionError("drawn natively")
        // The second's remove button leaves the living room alone.
        val remove = dev.glassworks.engine.vitro.data.HaText.ui("ui.common.remove")
        fun removes() = all(panel).filter { it.contentDescription?.toString() == remove }
        // HA disables the pane while the history loads: once it has.
        awaitMain("loaded") { removes().size == 2 && removes()[1].isEnabled }
        val saved = """{"entity_id":["sensor.living_room_temperature"]}"""
        fb.recorderResponse = { it(JSONObject().put("historyPickedValue", saved)) }
        removes()[1].performClick()
        idle()
        assertEquals(saved, fb.recorderWrites.single().getJSONObject("patch").getString("historyPickedValue"))
        assertEquals(listOf("sensor.living_room_temperature"), vitroView(page).nativePanel!!.shown.entityIds)
        assertTrue(host.locations.last().orEmpty().startsWith("$base/history?entity_id=sensor.living_room_temperature&start_date="))
        assertEquals(2, fb.recorderReads.size)
    }

    // ---- Paths the app is asked to open ----

    /**
     * The Mirror (Android 6, legacy engine): `--es open /history` reached the fallback as the bare path, and its lockdown
     * refused it as "a URL without a network origin". A path goes on Home Assistant's origin before the fallback gets
     * it, its query and fragment kept, on the first load (the configured dashboard's origin) and on a later one.
     */
    @Test fun aPathTheAppIsAskedToOpenReachesTheFallbackAsAUrlOnHomeAssistant() {
        val fb = RecordingEngine(lockedDown = true)
        val page = page(engine(fb))
        page.load("/todo?entity_id=light.kitchen#top")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertEquals(listOf("$base/todo?entity_id=light.kitchen#top"), fp.loads.toList())

        page.goBack()
        awaitMain("the dashboard") { host.messages("ready").isNotEmpty() }
        page.load("/logbook?area_id=kitchen")
        idle()
        page.load("config/dashboard")
        idle()
        assertEquals(listOf("$base/todo?entity_id=light.kitchen#top", "$base/logbook?area_id=kitchen", "$base/config/dashboard"), fp.loads.toList())
        assertTrue("every load has Home Assistant's origin", fp.loads.all { it.startsWith("$base/") })

        // A dashboard path draws natively, on Home Assistant's origin.
        page.load("/wall-test/wall")
        idle()
        assertNative(page, fp)
        assertEquals("$base/wall-test/wall", host.locations.last())
    }

    @Test fun aPathOnANonDefaultPortOrADefaultOneGoesOnTheOriginAsThePanelWritesIt() {
        for ((dashboard, expected) in listOf(
            "http://192.0.2.10:80/lovelace/0" to "http://192.0.2.10/todo",
            "https://192.0.2.10:443/lovelace/0" to "https://192.0.2.10/todo",
            "https://192.0.2.10:8443/lovelace/0" to "https://192.0.2.10:8443/todo",
            // A host java.net.URI reads none from (an underscore): the origin as Android's Uri reads it.
            "http://home_assistant:8123/lovelace/0" to "http://home_assistant:8123/todo",
        )) {
            val fb = RecordingEngine(lockedDown = true)
            val page = page(engine(fb, settings.copy(dashboard = dashboard)))
            page.load("/todo")
            idle()
            assertEquals(dashboard, listOf(expected), fb.fallbackPage().loads.toList())
        }
    }

    @Test fun aPathWithNoHomeAssistantToGoOnLoadsNothing() {
        val fb = RecordingEngine(lockedDown = true)
        val page = page(engine(fb, settings.copy(dashboard = null)))
        page.load("/todo")
        idle()
        assertTrue("no fallback page for it", fb.opens.none { it.background == Color.BLACK })
    }

    /** A card's `navigate` to a page Vitro doesn't draw: the fallback gets it on HA's origin, query and fragment kept. */
    @Test fun aCardsNavigateToANonDashboardPathReachesTheFallbackAsAUrl() {
        val fb = RecordingEngine(lockedDown = true)
        val page = readyPage(fb)
        val ctx = vitroView(page).cardContext(testTheme(), viewIndex = 0)!!
        ctx.navigate("/todo?hours_to_show=24#graph")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertEquals(listOf("$base/todo?hours_to_show=24#graph"), fp.loads.toList())
        // A scheme-relative path names a host: it goes nowhere.
        ctx.navigate("//192.0.2.30/todo")
        idle()
        assertEquals(1, fp.loads.size)
    }

    @Test fun eachPageVitroSendsTheFallbackStartsWithNoHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/calendar")
        val fp = fb.fallbackPage()
        assertEquals("a new page is empty already", 0, fp.restarts)

        // Back to the native view: Home Assistant's frontend doesn't keep running behind it.
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(1, fp.restarts)

        // The next visit uses that empty page as it is.
        page.load("$base/todo")
        assertFallback(page, fp)
        assertEquals(1, fp.restarts)
        // A second page Vitro sends while one shows starts over too.
        page.load("$base/logbook?area_id=kitchen")
        assertEquals(2, fp.restarts)
        assertEquals(listOf("$base/calendar", "$base/todo", "$base/logbook?area_id=kitchen"), fp.loads.toList())
        assertEquals("one fallback page for all of them", 1, fb.opens.count { it.background == Color.BLACK })

        // Back from it goes to the native view, not through the pages HA's frontend drew on the way (one of them can
        // be a route HA's router replaced with its Home panel: backFromFallbackPagesGoesToThePanelsDashboard).
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(listOf("$base/calendar", "$base/todo", "$base/logbook?area_id=kitchen"), fp.loads.toList())
    }

    @Test fun aMoreInfoOpenBeforeTheFallbackClosesAndDoesNotTakeTheFirstBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val vv = vitroView(page)
        vv.openMoreInfo("light.lounge_lamp")
        idle()
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        assertFalse("closed, not waiting to show over the dashboard again", vv.closeMoreInfo())

        page.goBack()
        idle()
        assertNative(page, fp)
    }

    /** An app that leaves when the page has nowhere to go back to (Glassworks Pocket, #1878) must not leave over a dialog. */
    @Test fun aMoreInfoOnTheFirstViewIsSomewhereToGoBackFrom() {
        val page = readyPage(RecordingEngine())
        assertFalse(page.canGoBack)
        vitroView(page).openMoreInfo("light.lounge_lamp")
        idle()
        assertTrue("Back closes it", page.canGoBack)
        page.goBack()
        idle()
        assertEquals(null, vitroView(page).openSheet)
        assertFalse(page.canGoBack)
    }

    // ---- Home Assistant's own More Info dialog ----

    @Config(sdk = [30])
    @Test fun theFallbackReleasesItsSurfaceAndWaitsForTheNewSizeWhenReopened() {
        val fb = RecordingEngine(surfaces = true, sized = false)
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        val surface = (fp.view as ViewGroup).getChildAt(0) as SurfaceView
        fun sized() {
            val holder = shadowOf(surface).fakeSurfaceHolder
            holder.callbacks.toList().forEach { it.surfaceChanged(holder, 1, 1080, 1920) }
            idle()
        }
        sized()
        assertEquals(1, fp.loads.size)
        page.goBack()
        idle()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(View.INVISIBLE, surface.visibility)

        vitroView(page).openMoreInfo("person.alex")
        idle()
        assertEquals(View.VISIBLE, surface.visibility)
        assertEquals(1, fp.loads.size)
        sized()
        assertEquals(2, fp.loads.size)
    }

    @Test fun homeAssistantsPageWaitsForTheFallbacksSurfaceToHaveASize() {
        // #2884: HA's frontend opens a deep link's dialog as it boots, and in a window it measures at 0×0 that's a
        // full-window bottom sheet. The first hand-off creates the fallback's view in the same pass that loads the page.
        val fb = RecordingEngine(surfaces = true, sized = false)
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        assertEquals("not before Gecko's window has its size", emptyList<String>(), fp.loads.toList())

        val holder = shadowOf((fp.view as ViewGroup).getChildAt(0) as SurfaceView).fakeSurfaceHolder
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, 1, 1080, 1920) }
        idle()
        assertEquals(listOf("$living?more-info-entity-id=person.alex"), fp.loads.toList())
    }

    @Test fun aPageHomeAssistantHadntShownIsNotLoadedOnceTheDashboardIsBack() {
        // #2884 review: back to the native view before HA's page had its surface, a late surface would load it behind
        // the dashboard, and the next page HA's frontend shows would start with it in its history.
        val fb = RecordingEngine(surfaces = true, sized = false)
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        page.goBack()
        idle()
        // A late surface right after the hand-back. HA's page never painted, so nothing fades and its view is hidden at once.
        val holder = shadowOf((fp.view as ViewGroup).getChildAt(0) as SurfaceView).fakeSurfaceHolder
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, 1, 1080, 1920) }
        settleHandoff()
        assertNative(page, fp)
        assertEquals(emptyList<String>(), fp.loads.toList())
    }

    @Test fun aPageStillWaitingWhenTheCurtainGivesUpIsNotLoadedDuringTheFadeBack() {
        // #2884 review: a surface slower than the curtain's cap shows HA's page unpainted (HandoffCurtain.CAP_MS). Going
        // back then fades the native view in over it, still shown, and a late surface would load the page left behind.
        val fb = RecordingEngine(surfaces = true, sized = false)
        val page = readyPage(fb)
        // Animations on, so the curtain fades (AnimatorScale).
        android.provider.Settings.Global.putFloat(page.view.context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        vitroView(page).openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(HandoffCurtain.CAP_MS + 2 * HandoffCurtain.FADE_MS))
        page.goBack()
        idle()
        assertTrue("HA's page is under the native view's fade back", fp.view.isShown)

        val holder = shadowOf((fp.view as ViewGroup).getChildAt(0) as SurfaceView).fakeSurfaceHolder
        holder.callbacks.toList().forEach { it.surfaceChanged(holder, 1, 1080, 1920) }
        idle()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(emptyList<String>(), fp.loads.toList())
    }

    @Test fun aDialogTheSheetDoesntDrawOpensInHomeAssistantsFrontendAndClosingItComesBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val vv = vitroView(page)
        // A person's dialog (its map) is HA's own: its frontend shows the view with it open.
        vv.openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertEquals(listOf("$living?more-info-entity-id=person.alex"), fp.loads.toList())
        assertEquals("no sheet of Vitro's", null, vv.openSheet)

        // A fresh GeckoSession reports its initial document before loading the deep link.
        val fpHost = fb.fallbackOpen().host
        fpHost.onLocationChange("about:blank")
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex")
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex")
        idle()
        assertFallback(page, fp)

        // HA 20261125.1 more-info-mixin.ts removes the parameters while showDialog imports the dialog.
        fpHost.onLocationChange(living)
        fpHost.onLocationChange(living)
        idle()
        assertFallback(page, fp)
        fpHost.onLocationChange("$living?more-info-entity-id=person.alex&more-info-view=info")
        idle()
        assertFallback(page, fp)

        // The dialog closes (HA drops the parameter): the native view again, with no step back to the dialog.
        fpHost.onLocationChange(living)
        idle()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        assertFalse("Back doesn't open the dialog again", page.canGoBack)
    }

    @Test fun restoringAHistoryDialogCanReportTheSameDialogUrlTwice() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val vv = vitroView(page)
        assertTrue(vv.moreInfoInFrontend("light.lounge_lamp", "history", "Activity entry"))
        val fp = fb.fallbackPage()
        val location = fb.fallbackOpen().host
        val dialog = "$living?more-info-entity-id=light.lounge_lamp&more-info-view=history"
        assertEquals(dialog, fp.loads.single())
        location.onLocationChange(dialog)
        location.onLocationChange(living)
        settleDashboard()
        assertFallback(page, fp)
        location.onLocationChange(dialog)
        // No deferred return from the intermediate URL can take over the open dialog.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(1))
        assertFallback(page, fp)
        location.onLocationChange(living)
        idle()
        assertNative(page, fp)
        assertFalse(page.canGoBack)
    }

    @Test fun onlyTheRestoredDialogQueryConfirmsMoreInfoHasOpened() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val location = fb.fallbackOpen().host
        location.onLocationChange(fp.loads.single())
        location.onLocationChange("$living?historyBack=1")
        idle()
        assertFallback(page, fp)
        location.onLocationChange(living)
        idle()
        assertFallback(page, fp)
        location.onLocationChange("${fp.loads.single()}&more-info-view=info")
        location.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun aSlowDialogImportOutlivesTheDocumentLoadAndTheIdleCheck() {
        val fb = RecordingEngine(paints = false)
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val target = fp.loads.single()
        ha.onPageStart(target)
        ha.onFirstPaint()
        ha.onPortMessage(QuietDocument(target), JSONObject().put("type", "ready")) // its document is still loading
        ha.onLocationChange(target)
        ha.onLocationChange(living)
        val clock = shadowOf(Looper.getMainLooper())
        clock.idleFor(java.time.Duration.ofSeconds(70))
        assertFallback(page, fp)
        // make-dialog-manager.ts pushes the dialog history entry before awaiting its import.
        fp.canGoBack = true
        ha.onPageStop(true)
        clock.idleFor(java.time.Duration.ofSeconds(19))
        assertFallback(page, fp)
        ha.onLocationChange("$target&more-info-view=info")
        fp.canGoBack = false
        clock.idleFor(java.time.Duration.ofMinutes(2))
        assertFallback(page, fp)
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun coalescedHistoryDialogReturnsOnTheCurrentTopDocumentsClose() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        assertTrue(vitroView(page).moreInfoInFrontend("light.lounge_lamp", "history", "Activity entry"))
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val target = fp.loads.single()
        val commands = mutableListOf<String>()
        var visit = 0
        fun document(address: String, top: Boolean = true) = object : PagePort {
            override val topLevel = top
            override val url = address
            override fun post(message: JSONObject) {
                commands.add(message.getString("type"))
                if (message.has("visit")) visit = message.getInt("visit")
                // The production helper answers the final recorder read before the web surface is hidden.
                if (message.optString("type") == "readRecorder") {
                    ha.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")).put("json", "{}"))
                }
            }
        }
        ha.onLocationChange(target)
        val frame = document(target, false)
        val other = document("$base/todo")
        val doc = document(target.replace("?", "/?"))
        ha.onConnect(frame)
        ha.onConnect(other)
        ha.onConnect(document(target.replace("light.lounge_lamp", "light.other")))
        ha.onConnect(document(target.replace("history", "info")))
        ha.onConnect(doc)
        // Gecko coalesced the temporary bare location. History restores the identical query.
        ha.onLocationChange(target)
        ha.onLocationChange(living)
        val close = JSONObject().put("type", "moreInfoClosed").put("visit", visit).put("to", JSONObject.NULL)
        ha.onPortMessage(frame, close)
        ha.onPortMessage(other, close)
        ha.onPortMessage(doc, JSONObject().put("type", "ready"))
        idle()
        assertFallback(page, fp)
        ha.onPortMessage(doc, close)
        idle()
        assertNative(page, fp)
        assertFalse(page.canGoBack)
        assertEquals(1, commands.count { it == "watchMoreInfo" })
    }

    /** A dialog of Home Assistant's own page is said as Vitro's are, and goes with that page whatever it was doing. */
    @Test fun aDialogOnHomeAssistantsPageIsSaidAndGoesWithThePage() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val said = ArrayList<Boolean>()
        vitroView(page).cover.onDialog = { said += it }
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val doc = QuietDocument("$base/todo")
        fun dialog(open: Boolean, from: PagePort = doc) = ha.onPortMessage(from, JSONObject().put("type", "dialog").put("open", open))
        ha.onConnect(doc)
        ha.onPortMessage(doc, JSONObject().put("type", "ready"))
        assertFallback(page, fp)
        dialog(true, QuietDocument("http://198.51.100.7/"))
        assertEquals("another site's page says nothing here", emptyList<Boolean>(), said)
        dialog(true)
        dialog(false)
        dialog(true)
        assertEquals(listOf(true, false, true), said)
        ha.onPageStart("$base/config/dashboard")
        assertEquals("another page has none", listOf(true, false, true, false), said)
        dialog(true)
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals("nor has the dashboard it went back to", listOf(true, false, true, false, true, false), said)
        dialog(true)
        assertEquals("a late word from behind it", 6, said.size)
    }

    @Test fun leavingAnOpeningDialogForAnotherFrontendPagePreservesThatPageOnBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).header.hideSidebar = false // without it, the dashboard comes back (#4302)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        ha.onLocationChange(fp.loads.single())
        ha.onLocationChange(living)
        ha.onLocationChange("$base/todo")
        idle()
        assertFallback(page, fp)
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
        assertTrue(page.canGoBack)
        page.goBack()
        idle()
        assertFallback(page, fp)
        assertEquals("$base/todo", fp.loads.last())
    }

    @Test fun nullLocationAfterTheBareViewKeepsTheIdleRecovery() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        ha.onLocationChange(fp.loads.single())
        ha.onLocationChange(living)
        ha.onLocationChange(null)
        idle()
        assertFallback(page, fp)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(65))
        assertNative(page, fp)
        assertFalse(page.canGoBack)
    }

    @Test fun blankDocumentAfterTheBareViewEndsTheDialogVisit() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        ha.onLocationChange(fp.loads.single())
        ha.onLocationChange(living)
        ha.onLocationChange("about:blank")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(2))
        assertFallback(page, fp)
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun historyWithAnExtraSlashStillWaitsForTheDialog() =
        checkHistorySpelling { it.replace("?", "/?") }

    @Test fun historyWithAnEscapedSpaceStillWaitsForTheDialog() =
        checkHistorySpelling { it.replace("+", "%20") }

    private fun checkHistorySpelling(rewrite: (String) -> String) {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        assertTrue(vitroView(page).moreInfoInFrontend("light.lounge lamp", "history", "Activity entry"))
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val original = fp.loads.single()
        val initial = rewrite(original)
        assertTrue(original != initial)
        ha.onLocationChange(initial)
        ha.onLocationChange(living)
        idle()
        assertFallback(page, fp)
        ha.onLocationChange(original)
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun aFailedDialogImportWithHistoryReturnsNinetySecondsAfterTheFirstStrip() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val clock = shadowOf(Looper.getMainLooper())
        ha.onLocationChange(fp.loads.single())
        clock.idleFor(java.time.Duration.ofSeconds(10))
        ha.onLocationChange(living)
        // HA pushes an entry even when importing the dialog fails. A repeated location
        // must neither confirm the dialog nor restart the recovery budget.
        fp.canGoBack = true
        clock.idleFor(java.time.Duration.ofSeconds(65))
        ha.onLocationChange(living)
        clock.idleFor(java.time.Duration.ofSeconds(24))
        assertFallback(page, fp)
        clock.idleFor(java.time.Duration.ofSeconds(1))
        assertNative(page, fp)
        assertFalse(page.canGoBack)
    }

    @Test fun oneBackPopsTheEmptyDialogEntryAndReturnsToTheNativeView() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(wall)
        idle()
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        ha.onLocationChange(fp.loads.single())
        ha.onLocationChange(wall)
        idle()
        fp.canGoBack = true
        assertTrue(page.canGoBack)
        page.goBack()
        idle()
        assertEquals(1, fp.backs)
        assertNative(page, fp)
        assertEquals(wall, host.locations.last())
        page.goBack()
        idle()
        assertEquals(living, host.locations.last())
    }

    @Test fun backWithinAShownDialogStillUsesTheFrontendsHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val target = fp.loads.single()
        ha.onLocationChange(target)
        ha.onLocationChange(living)
        ha.onLocationChange("$target&more-info-view=info")
        idle() // up, not still loading: Back is HA's page's own
        fp.canGoBack = true
        page.goBack()
        idle()
        assertEquals(1, fp.backs)
        assertFallback(page, fp)
        ha.onLocationChange(living)
        idle()
        assertNative(page, fp)
    }

    @Test fun aDialogThatNeverOpensDoesNotStrandTheDashboardInTheFrontend() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val location = fb.fallbackOpen().host
        location.onLocationChange(fp.loads.single())
        location.onLocationChange(living)
        settleDashboard()
        assertFallback(page, fp)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(1))
        assertNative(page, fp)
        assertFalse(page.canGoBack)
    }

    @Test fun navigatingElsewhereWhileMoreInfoOpensCancelsTheReturn() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        val fp = fb.fallbackPage()
        val location = fb.fallbackOpen().host
        location.onLocationChange(fp.loads.single())
        location.onLocationChange(living)
        idle()
        assertFallback(page, fp)
        location.onLocationChange(wall)
        idle()
        assertNative(page, fp)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(1))
        assertEquals(wall, host.locations.last())
    }

    @Test fun backFromHomeAssistantsDialogReturnsToTheViewItOpenedOver() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(wall)
        idle()
        vitroView(page).openMoreInfo("valve.main")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(1, vitroView(page).currentViewIndex)
        assertEquals(wall, host.locations.last())
    }

    @Test fun aDisposedPageClosesItsSheet() {
        // The activity goes: the sheet is dismissed, and a script-fields lookup still out answers into nothing
        // (closeMoreInfo moves its request on; EntityRowControlsTest covers that half).
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val vv = vitroView(page)
        vv.openMoreInfo("sensor.outdoor_temperature")
        idle()
        assertNotNull(vv.openSheet)
        page.close()
        idle()
        assertEquals("no sheet left on a disposed page", null, vv.openSheet)
    }

    @Test fun aDialogTheSheetDrawsStaysNative() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val vv = vitroView(page)
        vv.openMoreInfo("sensor.outdoor_temperature")
        idle()
        assertNotNull(vv.openSheet)
        assertTrue("no fallback page", fb.opens.none { it.background == Color.BLACK })
    }

    // ---- Reload dashboard ----

    @Test fun reloadDashboardOnAFallbackPageReturnsToTheNativeView() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(wall)
        idle()
        page.load("$base/todo")
        val fp = fb.fallbackPage()

        page.reload()
        idle()
        assertEquals("the HA page isn't reloaded", 0, fp.reloads)
        assertNative(page, fp)
        assertEquals("the view the page last showed", 1, vitroView(page).currentViewIndex)
        assertEquals(wall, host.locations.last())

        // The page it left isn't in the history, nor the dashboard twice: Back goes to the view before.
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(0, vitroView(page).currentViewIndex)
        assertEquals(listOf("$base/todo"), fp.loads.toList())
    }

    @Test fun reloadDashboardFromAPageThePanelStartedOnGoesToTheDashboardItIsSetTo() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        page.reload()
        awaitMain("native dashboard") { host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
        assertEquals(0, fp.reloads)
    }

    @Test fun aDashboardHomeAssistantsFrontendDrawsIsNoReturnTarget() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(webDash)
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)

        // Reload goes to the dashboard last on screen, not to the one HA's frontend draws.
        page.reload()
        idle()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        assertEquals(listOf(webDash), fp.loads.toList())
    }

    @Test fun startedOnADashboardHomeAssistantsFrontendDrawsBackGoesToTheDashboardThePanelIsSetTo() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load(webDash)
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        page.goBack()
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    @Test fun setToADashboardHomeAssistantsFrontendDrawsReloadReloadsHomeAssistantsPage() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = webDash)))
        page.load(webDash)
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        page.reload()
        idle()
        assertEquals("nothing native to go to", 1, fp.reloads)
        assertFallback(page, fp)
    }

    @Test fun aDashboardGivenViewsLaterIsAReturnTargetAgain() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = webDash)))
        page.load(webDash)
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        // Someone takes control of it in HA: the next load draws it natively.
        server.dashboardConfigs = emptyMap()
        page.load(webDash)
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        assertFallback(page, fp)

        page.reload()
        idle()
        assertEquals("back to it, not a reload of HA's page", 0, fp.reloads)
        assertNative(page, fp)
    }

    @Test fun withNoDashboardToGoToReloadReloadsTheFallbackPage() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = null)))
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        page.reload()
        assertEquals(1, fp.reloads)
        assertFallback(page, fp)
    }

    @Test fun reloadOnTheNativeViewStillFetchesTheDashboardAgain() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        page.goBack()
        idle()
        page.reload()
        awaitMain("refetch") { server.commands("lovelace/config").size == 2 }
        assertEquals(0, fb.fallbackPage().reloads)
    }

    // ---- Home Assistant's frontend moving to a dashboard ----

    @Test fun aSidebarTapToADashboardVitroDrawsHandsThePageBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fpHost = fb.fallbackOpen().host
        assertNotSame("the fallback reports through Vitro", host, fpHost)
        val fp = fb.fallbackPage()

        // Its own pages are the host's to know about.
        fpHost.onLocationChange("$base/todo")
        fpHost.onLocationChange("$base/config/energy")
        assertEquals("$base/config/energy", host.locations.last())
        assertFallback(page, fp)

        // HA's sidebar (pushState) to the dashboard's other view, with the app's external_auth flag on it.
        val readies = host.messages("ready").size
        fpHost.onLocationChange("$wall?external_auth=1")
        idle()
        assertNative(page, fp)
        assertEquals(1, vitroView(page).currentViewIndex)
        assertTrue("ready again", host.messages("ready").size > readies)
        assertEquals("no fallback page for it", listOf("$base/todo"), fp.loads.toList())

        // Back from there returns to the HA page it came from.
        page.goBack()
        idle()
        assertFallback(page, fp)
        assertEquals("$base/todo", fp.loads.last())
    }

    @Test fun pagesVitroDoesNotDrawStayOnTheFallback() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fpHost = fb.fallbackOpen().host
        val fp = fb.fallbackPage()
        listOf(
            "https://example.com/lovelace/0", // another origin
            "$living?edit=1", // HA's edit mode
            "$living?more-info-entity-id=script.greet", // HA's More Info dialog over a view (a script's fields)
            "$base/?auth_callback=1&code=abc", // a sign-in coming back
            "about:blank",
        ).forEach { fpHost.onLocationChange(it); idle() }
        assertFallback(page, fp)
        assertEquals(1, fp.loads.size)
    }

    @Test fun aNewerLocationCancelsAQueuedHandBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fpHost = fb.fallbackOpen().host
        val fp = fb.fallbackPage()
        // HA's frontend passes through the dashboard on its way to edit mode, before the hand-back runs.
        fpHost.onLocationChange(wall)
        fpHost.onLocationChange("$wall?edit=1")
        idle()
        assertFallback(page, fp)
        assertEquals("$wall?edit=1", host.locations.last())
    }

    @Test fun aDashboardHomeAssistantsFrontendDrawsIsNotHandedBackInALoop() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load(webDash)
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        // Its frontend reports the dashboard it loaded: a strategy Vitro doesn't draw, so it stays HA's.
        fb.fallbackOpen().host.onLocationChange(webDash)
        idle()
        assertFallback(page, fp)
        assertEquals(listOf(webDash), fp.loads.toList())
        assertEquals(webDash, host.locations.last())

        // Another dashboard from its sidebar is Vitro's.
        fb.fallbackOpen().host.onLocationChange(living)
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
    }

    /**
     * HA's sidebar to Overview, which HA's frontend sends straight on to its Home panel (`_redirectToHome`). Until #1855
     * Overview was [aDashboardHomeAssistantsFrontendDrawsIsNotHandedBackInALoop]'s dashboard; Vitro draws it now, as
     * the Home panel. HA's `/home` report, when it comes before the hand-back runs, keeps HA's page
     * ([homeAssistantsHomePanelStaysInTheFallback]). Either way nothing goes back and forth.
     */
    @Test fun overviewFromHomeAssistantsPageOnItsWayToTheHomePanelIsNoLoop() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        fpHost.onLocationChange(overview)
        fpHost.onLocationChange("$base/home")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals(listOf("$base/todo"), fp.loads.toList())
        assertEquals(0, overviewRequests())
        // Overview alone (the redirect not reported yet): handed back, and Vitro sends it to the Home panel itself.
        val readies = host.messages("ready").size
        fpHost.onLocationChange(overview)
        awaitMain("the Home panel") { host.messages("ready").size > readies }
        assertNative(page, fp)
        assertEquals("$base/home/overview", host.locations.last())
        // HA's own redirect, reported late, finds the fallback behind the native view: nothing loads.
        fpHost.onLocationChange("$base/home")
        idle()
        assertNative(page, fp)
        // Back returns to HA's page it came from; Overview, replaced by the Home panel as in HA, is no step.
        page.goBack()
        idle()
        assertFallback(page, fp)
        assertEquals(listOf("$base/todo", "$base/todo"), fp.loads.toList())
    }

    // ---- Overview with no config: HA's Home panel, drawn by Vitro (#1855) ----

    /**
     * A panel set to Overview, which has no config and no `lovelace` dashboard, from a cold start: HA's Home panel,
     * natively, at `/home` with the query, as HA's frontend replaces the route. Back has nowhere to go, and Home draws
     * it again: neither goes back and forth between Overview and `/home`.
     */
    @Test fun overviewWithNoConfigIsTheHomePanelNativelyAndBackAndHomeDoNotLoop() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = overview)))
        page.load("$overview/0?external_auth=1")
        awaitMain("the Home panel") { host.messages("ready").isNotEmpty() }
        assertTrue("never HA's page", fb.opens.none { it.background == Color.BLACK })
        // HA's route for it, query kept, then its view's own (`/home/overview`), as HA's `hui-root` reports it.
        assertTrue(host.locations.toString(), "$base/home?external_auth=1" in host.locations)
        assertTrue("never Overview again", host.locations.dropWhile { it != "$base/home?external_auth=1" }.none { "/lovelace" in it.orEmpty() })
        assertEquals("$base/home/overview", host.locations.last())
        assertEquals("overview", vitroView(page).let { it.dashboard!!.views[it.currentViewIndex].path })
        assertEquals(1, overviewRequests())
        assertFalse("Overview is no step back", page.canGoBack)
        page.goBack()
        idle()
        assertEquals("$base/home/overview", host.locations.last())

        val readies = host.messages("ready").size
        page.loadHome(overview)
        awaitMain("the Home panel again") { host.messages("ready").size > readies }
        assertEquals("$base/home/overview", host.locations.last())
        assertFalse(page.canGoBack)
        assertTrue("never HA's page", fb.opens.none { it.background == Color.BLACK })
    }

    /** From the Home panel Overview became, a page HA's frontend shows: Back is the Home panel again, natively. */
    @Test fun backFromAPageOpenedOverTheHomePanelReturnsToItNatively() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = overview)))
        page.load(overview)
        awaitMain("the Home panel") { host.messages("ready").isNotEmpty() }
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        val readies = host.messages("ready").size
        val asked = overviewRequests()
        page.goBack()
        awaitMain("the Home panel") { host.messages("ready").size > readies }
        assertNative(page, fp)
        assertEquals("$base/home/overview", host.locations.last())
        assertEquals("straight back to it, not through Overview", asked, overviewRequests())
    }

    /** HA's panels the Home panel's summaries open: their own strategies, no Lovelace dashboards. */
    private val summaryPanels = mapOf("light" to "light", "climate" to "climate", "security" to "security", "maintenance" to "maintenance", "energy" to "energy")

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The Home panel's summary tile for [key] (`light`), as drawn on screen (a view kept off screen has its own). */
    private fun summaryTiles(page: Page, key: String) = all(vitroView(page))
        .filterIsInstance<dev.glassworks.engine.vitro.cards.HomeSummaryCardView>()
        .filter { v -> v.isShown && v.javaClass.getDeclaredField("summary").also { it.isAccessible = true }.get(v) == key }

    private fun summaryTile(page: Page, key: String): View = summaryTiles(page, key)
        .also { assertTrue("the $key summary is on screen", it.isNotEmpty()) }
        .first()

    /** The Home panel, natively, its Light summary on screen, with HA's [panels] ([summaryPanels]). */
    private fun homePanel(fb: RecordingEngine, panels: Map<String, String> = summaryPanels): Page {
        server.otherPanels = panels
        val page = page(engine(fb, settings.copy(dashboard = overview)))
        page.load(overview)
        awaitMain("the Home panel") { host.messages("ready").isNotEmpty() }
        assertEquals("$base/home/overview", host.locations.last())
        return page
    }

    private fun openLounge(fb: RecordingEngine, admin: Boolean = false, extra: String? = null): Page {
        if (!admin) server.currentUser = wallUser
        val registry = JSONObject("""{"entities":[{"ei":"light.lounge_lamp","ai":"lounge"}],"entity_categories":{}}""")
        if (extra != null) {
            server.initialEntities.put(extra, JSONObject("""{"s":"06:45:00","a":{}}"""))
            registry.getJSONArray("entities").put(JSONObject().put("ei", extra).put("ai", "lounge"))
        }
        server.entityRegistryDisplay = registry
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.cards.AreaCardView>().single { it.isShown }.performClick()
        awaitMain("Lounge") { host.locations.last() == "$base/home/areas-lounge" || fb.opens.isNotEmpty() }
        return page
    }

    @Test fun homeAreaTileOpensNativelyAndBackReturnsToTheOverview() {
        val fb = RecordingEngine()
        val page = openLounge(fb)
        assertTrue("the member's area stays native", fb.opens.isEmpty())
        val area = vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }
        assertTrue(area.subview)
        assertEquals("Lounge", area.title)
        assertEquals("light.lounge_lamp", area.sections.single().cards.last().raw.getString("entity"))
        all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }.performClick()
        awaitMain("Home again") { host.locations.last() == "$base/home/overview" }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun homeAreaWithATimeTileStaysNative() {
        val fb = RecordingEngine()
        val page = openLounge(fb, extra = "time.bin_time")
        val room = vitroView(page).dashboard!!.views.single { it.path == "areas-lounge" }
        assertTrue(room.sections.flatMap { it.cards }.any { it.raw.opt("entity") == "time.bin_time" })
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun homeAreaWithAnUnsupportedTileOpensTheWholeRoomInHA() {
        val fb = RecordingEngine()
        val page = openLounge(fb, extra = "infrared.bin_remote")
        val room = vitroView(page).dashboard!!.views.single { it.path == "areas-lounge" }
        assertFalse(room.strategy)
        val entities = room.sections.flatMap { it.cards }.mapNotNull { it.raw.opt("entity") }
        assertTrue(entities.containsAll(listOf("light.lounge_lamp", "infrared.bin_remote")))
        awaitMain("the whole room in HA") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals(listOf("$base/home/areas-lounge"), fb.fallbackPage().loads.toList())
        assertEquals(View.GONE, vitroView(page).visibility)
    }

    @Test fun homeAreaPowerButtonCallsTheLightServiceWithoutEditingRegistries() {
        val fb = RecordingEngine()
        val page = openLounge(fb)
        all(vitroView(page)).single { it.isShown && it.contentDescription?.toString() == "On, turn off all lights in Lounge" }.performClick()
        awaitMain("the area power command") { server.commands("call_service").isNotEmpty() }
        val call = server.commands("call_service").single()
        assertEquals("light", call.getString("domain"))
        assertEquals("turn_off", call.getString("service"))
        assertEquals("lounge", call.getJSONObject("target").getString("area_id"))
        val registryCommands = server.received.map { it.optString("type") }.filter { "_registry/" in it }
        assertEquals(emptyList<String>(), registryCommands.filterNot { it.substringAfterLast('/') in setOf("list", "list_for_display") })
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun homeAreaDisappearingReturnsToHomeEvenWhenAnotherAreaTakesItsIndex() {
        val fb = RecordingEngine()
        val page = openLounge(fb)
        assertTrue("the area opens natively", fb.opens.isEmpty())
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"den","name":"Den"}]""")
        server.pushEvent(server.eventSubscriptionId("area_registry_updated")!!, JSONObject().put("event_type", "area_registry_updated"))
        awaitMain("Home after removal") { host.locations.last() == "$base/home/overview" }
        assertEquals("overview", vitroView(page).let { it.dashboard!!.views[it.currentViewIndex].path })
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun homeAreaAdminsKeepHAsInPlaceAreaEditor() {
        val fb = RecordingEngine()
        val page = openLounge(fb, admin = true)
        assertTrue("admin starts in native Lounge", fb.opens.isEmpty())
        val native = vitroView(page)
        awaitMain("room drawn") { native.currentViewOnScreen }
        val generations = server.commands("get_states").size
        assertFalse(native.dashboard!!.views[native.currentViewIndex].strategy)
        native.header.invokeAction(dev.glassworks.engine.vitro.ui.HeaderAction.EDIT_AREA)
        awaitMain("HA's area editor is available") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals(listOf("$base/home/areas-lounge"), fb.fallbackPage().loads.toList())
        server.areaRegistry = org.json.JSONArray("""[{"area_id":"lounge","name":"Reading room"}]""")
        page.goBack()
        awaitMain("renamed room on return") {
            native.isShown && native.dashboard?.views?.getOrNull(native.currentViewIndex)?.title == "Reading room"
        }
        assertEquals("$base/home/areas-lounge", host.locations.last())
        assertEquals(generations + 1, server.commands("get_states").size)
        assertEquals(1, server.commands("auth/current_user").size)
        assertEquals(1, fb.fallbackPage().loads.size)
    }

    /**
     * The Home panel's Light summary (`/light?historyBack=1`) opens HA's Lights panel, which Vitro draws itself (#1893):
     * its one view, generated from HA's `light` strategy, under the panel's header (a subview's toolbar, titled
     * "Lights"). No page of HA's opens. Back, the toolbar's arrow as the host's key, is the Home panel again.
     */
    @Test fun theHomePanelsLightSummaryOpensTheLightsPanelNativelyAndBackReturns() {
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val readies = host.messages("ready").size
        summaryTile(page, "light").performClick()
        awaitMain("the Lights panel") { host.messages("ready").size > readies }
        assertTrue("no page of HA's opens", fb.opens.isEmpty())
        assertEquals("$base/light?historyBack=1", host.locations.last())
        val view = vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }
        assertTrue("the panel's header is a subview's toolbar", view.subview)
        assertEquals("sections", view.type)
        assertTrue("the lounge lamp's tile", view.sections.flatMap { it.cards }.any { it.type == "tile" && it.raw.optString("entity") == "light.lounge_lamp" })
        assertTrue(page.canGoBack)

        val back = host.messages("ready").size
        page.goBack()
        awaitMain("the Home panel") { host.messages("ready").size > back }
        assertEquals("$base/home/overview", host.locations.last())
        assertEquals("overview", vitroView(page).let { it.dashboard!!.views[it.currentViewIndex].path })
        assertTrue("still no page of HA's", fb.opens.isEmpty())
    }

    private fun otherDevicesHome(fb: RecordingEngine): Page {
        server.initialEntities = JSONObject("""{"sensor.temperature":{"s":"23","a":{"friendly_name":"Desk Temperature"}}}""")
        server.entityRegistryDisplay = JSONObject("""{"entities":[{"ei":"sensor.temperature","di":"desk","en":"Temperature","pl":"demo"}],"entity_categories":{}}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","name":"Desk"}]""")
        return homePanel(fb, summaryPanels + ("home" to "home"))
    }

    @Test fun theOtherDevicesSubviewStaysNativeForMembersAndBackReturnsHome() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = otherDevicesHome(fb)
        fun current() = vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }
        page.load("$base/home/other-devices")
        awaitMain("Other devices") { current().path == "other-devices" || fb.opens.isNotEmpty() }
        assertTrue("a member stays native", fb.opens.isEmpty())
        assertTrue(current().subview)
        assertEquals("entities", current().sections.single().cards.last().type)
        all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }.performClick()
        awaitMain("back on Home") { current().path == "overview" }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    /** "Assign area" is HA's own device dialog, over its Other devices page. The list is read again when it closes. */
    @Test fun anAdminAssignsADeviceInHomeAssistantsDialogAndComesBackToTheShorterList() {
        val fb = RecordingEngine()
        val page = otherDevicesHome(fb)
        page.load("$base/home/other-devices")
        val view = vitroView(page)
        fun current() = view.dashboard?.views?.getOrNull(view.currentViewIndex)
        awaitMain("Other devices") { current()?.path == "other-devices" && view.currentViewOnScreen || fb.opens.isNotEmpty() }
        assertTrue("an administrator's is native", fb.opens.isEmpty())
        val assign = all(view).single { it.isShown && it.isClickable && it.contentDescription?.toString() == "Assign area" }
        val generations = server.commands("get_states").size
        assign.performClick()
        awaitMain("HA's page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals(listOf("$base/home/other-devices"), fp.loads.toList())
        val asked = ArrayList<String>()
        val haHost = fb.fallbackOpen().host
        val doc = headerPage(haHost, "$base/home/other-devices") { asked += it.getString("key") + " " + it.getString("device") }
        assertEquals("asked once, for this device", listOf("ui.panel.lovelace.strategy.home-other-devices.assign_area desk"), asked)
        server.deviceRegistry = org.json.JSONArray("""[{"id":"desk","name":"Desk","area_id":"lounge"}]""")
        haHost.onPortMessage(doc, JSONObject().put("type", "headerClosed"))
        awaitMain("nothing left to assign") { view.isShown && current()?.path == "other-devices" && current()?.cards?.singleOrNull()?.type == "empty-state" }
        assertNative(page, fp)
        assertEquals("$base/home/other-devices", host.locations.last())
        assertEquals("one generation more", generations + 1, server.commands("get_states").size)
        assertTrue("Vitro writes nothing itself", server.received.none { it.optString("type") == "config/device_registry/update" })
    }

    /** The role is read once per connection. A member gets the list without the buttons, and an old tap opens nothing. */
    @Test fun otherDevicesFollowsARoleThatChangesWhileItIsOpen() {
        val fb = RecordingEngine()
        val page = otherDevicesHome(fb)
        page.load("$base/home/other-devices")
        val view = vitroView(page)
        fun heading() = view.dashboard?.views?.getOrNull(view.currentViewIndex)?.takeIf { it.path == "other-devices" }?.sections?.singleOrNull()?.cards?.first()?.raw
        fun buttons() = heading()?.getJSONArray("badges")?.length()
        awaitMain("the administrator's list") { buttons() == 1 }
        for (admin in listOf(false, true)) {
            server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", admin)
            server.dropConnection()
            awaitMain("the list for admin $admin") { buttons() == (if (admin) 1 else 0) }
            assertEquals(if (admin) "navigate" else "none", heading()!!.getJSONObject("tap_action").getString("action"))
            if (!admin) {
                view.header.assignArea("desk")
                idle()
            }
            assertTrue(fb.opens.isEmpty())
        }
    }

    @Test fun theMediaPlayersSummaryOpensANativeSubviewAndItsBackArrowReturnsHome() {
        server.initialEntities = JSONObject("""{"media_player.radio":{"s":"idle","a":{"friendly_name":"Radio"}}}""")
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "media_players").performClick()
        fun current() = vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }
        awaitMain("the Media players view") { current().path == "media-players" || fb.opens.isNotEmpty() }
        assertTrue("the subview stays native", fb.opens.isEmpty())
        assertEquals("$base/home/media-players", host.locations.last())
        assertTrue(current().subview)
        assertEquals("media-control", current().sections.single().cards.last().type)
        val arrow = all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }
        arrow.performClick()
        awaitMain("back on Home") { current().path == "overview" }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    /** The Lights panel's own back arrow (HA's `goBack()`) goes Back the same way: to the Home panel, natively. */
    @Test fun theLightsPanelsBackArrowReturnsToTheHomePanel() {
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val readies = host.messages("ready").size
        summaryTile(page, "light").performClick()
        awaitMain("the Lights panel") { host.messages("ready").size > readies }
        val arrow = all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }
        val back = host.messages("ready").size
        arrow.performClick()
        awaitMain("the Home panel") { host.messages("ready").size > back }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    /**
     * CodeRabbit on #1900: the Lights panel's header keeps its 12 px padding on a narrow screen when a theme change
     * rebuilds it after the page went on to HA's own page (the route then names no dashboard, the drawn one still Lights).
     */
    @Test fun theLightsPanelsHeaderKeepsItsPaddingWhenRebuiltAfterThePageLeftIt() {
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val readies = host.messages("ready").size
        summaryTile(page, "light").performClick()
        awaitMain("the Lights panel") { host.messages("ready").size > readies }
        page.load("$base/todo")
        awaitMain("HA's to-do page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val vv = vitroView(page)
        // Light, then dark: whichever it was, one of them is a change, which builds the views again.
        vv.setUserTheme(null, false)
        idle()
        vv.setUserTheme(null, true)
        idle()
        val bars = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .filter { it.icon == "mdi:arrow-left" }.map { it.parent as View }
        assertTrue("the Lights panel's header is still built", bars.isNotEmpty())
        val dp = activity.resources.displayMetrics.density
        assertTrue("narrow: ${activity.resources.configuration.screenWidthDp} dp", activity.resources.configuration.screenWidthDp <= 870)
        bars.forEach { assertEquals("ha-top-app-bar-fixed's 12 px, not hui-root's narrow 4", (12 * dp).roundToInt(), it.paddingLeft) }
    }

    /** A Lights panel HA doesn't list for this user (`get_panels`) is HA's page to answer, as before Vitro drew it. */
    @Test fun aLightsPanelHomeAssistantDoesntListIsHomeAssistantsPage() {
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels - "light")
        page.load("$base/light?historyBack=1")
        awaitMain("HA's page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertFallback(page, fb.fallbackPage())
        assertEquals(listOf("$base/light?historyBack=1"), fb.fallbackPage().loads.toList())
    }

    /**
     * HA's Climate panel (`/climate?historyBack=1`, the Home panel's Climate summary) is drawn natively too (#1893): its
     * one view, from HA's `climate` strategy, under the panel's header. Back is the Home panel again.
     */
    @Test fun theClimatePanelIsDrawnNativelyAndBackReturnsToTheHomePanel() {
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val readies = host.messages("ready").size
        page.load("$base/climate?historyBack=1")
        awaitMain("the Climate panel") { host.messages("ready").size > readies }
        assertTrue("no page of HA's opens", fb.opens.isEmpty())
        assertEquals("$base/climate?historyBack=1", host.locations.last())
        val view = vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }
        assertTrue("the panel's header is a subview's toolbar", view.subview)
        assertEquals("sections", view.type)
        val back = host.messages("ready").size
        page.goBack()
        awaitMain("the Home panel") { host.messages("ready").size > back }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue("still no page of HA's", fb.opens.isEmpty())
    }

    /** A Climate panel HA doesn't list for this user, or one opened without `historyBack`, is HA's page to answer. */
    @Test fun aClimatePanelHomeAssistantDoesntListOrOpenedWithoutItsArrowIsHomeAssistantsPage() {
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels - "climate")
        page.load("$base/climate?historyBack=1")
        awaitMain("HA's page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertFallback(page, fb.fallbackPage())
        assertEquals(listOf("$base/climate?historyBack=1"), fb.fallbackPage().loads.toList())
        page.load("$base/climate")
        awaitMain("HA's page again") { fb.fallbackPage().loads.size > 1 }
        assertEquals("$base/climate", fb.fallbackPage().loads.last())
    }

    /** HA's Security panel is drawn natively too (#1893). */
    @Test fun theSecurityPanelIsDrawnNativelyAndItsBackArrowReturns() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = securityPage(fb)
        assertTrue("no page of HA's opens", fb.opens.isEmpty())
        assertEquals("$base/security?historyBack=1", host.locations.last())
        assertTrue(vitroView(page).let { it.dashboard!!.views[it.currentViewIndex] }.subview)
        val back = host.messages("ready").size
        all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }.performClick()
        awaitMain("the previous dashboard") { host.messages("ready").size > back }
        assertEquals(living, host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    /** HA's page at [url] with the helper in it, whose header [asked] hears. It answers the app's last read before it goes. */
    private fun headerPage(ha: dev.glassworks.engine.PageHost, url: String, asked: (JSONObject) -> Unit) = object : PagePort {
        override val url = url
        override val topLevel = true
        override fun post(message: JSONObject) {
            if (message.optString("type") == "headerAction") asked(message)
            if (message.has("seq")) ha.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")))
        }
    }.also { doc ->
        ha.onConnect(doc)
        repeat(2) { ha.onPortMessage(doc, JSONObject().put("type", "ready")) }
        idle()
    }

    private fun securityPage(fb: RecordingEngine): Page {
        server.otherPanels = summaryPanels
        server.initialEntities.put("lock.front", JSONObject("""{"s":"locked","a":{"friendly_name":"Front door"}}"""))
            .put("lock.back", JSONObject("""{"s":"locked","a":{"friendly_name":"Back door"}}"""))
        server.systemData["security"] = JSONObject("""{"favorite_entities":["lock.front"]}""")
        val page = readyPage(fb)
        val readies = host.messages("ready").size
        page.load("$base/security?historyBack=1")
        awaitMain("the Security panel") { host.messages("ready").size > readies || fb.opens.isNotEmpty() }
        return page
    }

    /** Security's pencil, or null while its header has none. */
    private fun pencil(page: Page): View? {
        val bar = all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
        vitroView(page).run {
            measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            layout(0, 0, 480, 480)
        }
        return all(bar).singleOrNull { it is dev.glassworks.engine.vitro.ui.MdiIconView && it.icon == "mdi:pencil" }
    }

    private fun firstSecurityEntity(page: Page) = vitroView(page).dashboard!!.views.single().sections.first().cards[1].raw.optString("entity")

    /** Full screen, as a panel is set up by default: HA's Security page keeps its header and its pencil there. */
    @Test fun anAdminEditsSecurityInHomeAssistantsDialogAndComesBackToTheNewSettings() {
        val fb = RecordingEngine()
        val page = securityPage(fb)
        assertTrue("an administrator's page is native", fb.opens.isEmpty())
        assertTrue(vitroView(page).hideHeader)
        val pencil = pencil(page)!!
        assertEquals("Edit", pencil.contentDescription)
        assertEquals("lock.front", firstSecurityEntity(page))
        pencil.performClick()
        awaitMain("HA's Security page") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals("at the same address", listOf("$base/security?historyBack=1"), fp.loads.toList())
        val asked = ArrayList<String>()
        val haHost = fb.fallbackOpen().host
        val doc = headerPage(haHost, "$base/security?historyBack=1") { asked += it.getString("key") }
        assertEquals("HA's pencil is pressed once", listOf("ui.common.edit"), asked)
        assertFallback(page, fp)
        server.systemData["security"] = JSONObject("""{"favorite_entities":["lock.back"]}""")
        haHost.onPortMessage(doc, JSONObject().put("type", "headerClosed"))
        awaitMain("the page with its new favorite") { vitroView(page).isShown && firstSecurityEntity(page) == "lock.back" }
        assertNative(page, fp)
        assertEquals("$base/security?historyBack=1", host.locations.last())
        assertEquals("nothing went wrong, nothing is said", emptyList<String>(), vitroView(page).toastMessages)
        assertEquals("Vitro writes nothing itself", 0, server.commands("frontend/set_system_data").size)
        assertEquals(0, server.commands("call_service").size)
    }

    /** Home Assistant's editor doesn't show that a change wasn't saved (`duration: 0`). Its words come along, and Vitro shows them. */
    @Test fun aChangeHomeAssistantCouldNotSaveIsSaidOnTheWayBack() {
        val fb = RecordingEngine()
        val page = securityPage(fb)
        pencil(page)!!.performClick()
        awaitMain("HA's Security") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val haHost = fb.fallbackOpen().host
        val doc = headerPage(haHost, "$base/security?historyBack=1") {}
        haHost.onPortMessage(doc, JSONObject().put("type", "headerClosed").put("message", "Failed to save: made up"))
        awaitMain("back on Vitro's page") { vitroView(page).isShown }
        assertEquals(listOf("Failed to save: made up"), vitroView(page).toastMessages)
    }

    /** The role is read once per connection, so a switch comes with a reconnect. The page stays as it is around the pencil. */
    @Test fun theSecurityPencilFollowsTheRoleWithoutDrawingThePageAgain() {
        val fb = RecordingEngine()
        val page = securityPage(fb)
        val view = vitroView(page)
        val built = view.viewCache[view.currentViewIndex]
        assertTrue(pencil(page) != null)
        fun reconnectAs(admin: Boolean) {
            server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", admin)
            val reads = server.commands("frontend/get_system_data").size
            server.dropConnection()
            awaitMain("generated on the new connection") { server.commands("frontend/get_system_data").size > reads && view.session?.haUser?.invoke()?.optBoolean("is_admin") == admin }
            awaitMain("the pencil follows") { (pencil(page) != null) == admin }
        }
        reconnectAs(false)
        view.header.invokeAction(HeaderAction.EDIT_PANEL)
        idle()
        assertTrue("a tap left over from before opens nothing", fb.opens.isEmpty())
        reconnectAs(true)
        Thread.sleep(150)
        idle()
        assertTrue("the same page", built === view.viewCache[view.currentViewIndex])
        assertTrue(fb.opens.isEmpty())
    }

    private fun welcome(page: Page) = all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.HomeWelcomeBanner>().filter { it.isShown }

    /** Home's welcome: the dialog and what closing it saves are Home Assistant's own. */
    @Test fun learnMoreOpensHomeAssistantsWelcomeAndComesBackToHomeWithoutIt() {
        server.systemData.remove("core")
        server.haConfig.put("state", "RUNNING")
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        awaitMain("the welcome") { welcome(page).size == 1 }
        welcome(page).single().button.performClick()
        awaitMain("HA's Home") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals(listOf("$base/home/overview"), fp.loads.toList())
        val asked = ArrayList<String>()
        val haHost = fb.fallbackOpen().host
        val doc = headerPage(haHost, "$base/home/overview") { asked += it.getString("key") }
        assertEquals(listOf("ui.panel.home.banner.learn_more"), asked)
        assertFallback(page, fp)
        server.systemData["home"] = JSONObject().put("welcome_banner_dismissed", true)
        haHost.onPortMessage(doc, JSONObject().put("type", "headerClosed"))
        awaitMain("Home again") { vitroView(page).isShown && vitroView(page).currentViewOnScreen }
        repeat(20) { Thread.sleep(10); idle() }
        assertNative(page, fp)
        assertTrue(welcome(page).isEmpty())
        assertEquals("Vitro writes nothing itself", 0, server.commands("frontend/set_system_data").size)
    }

    @Test fun aHomeWithItsOldOverviewHasNoWelcome() {
        server.systemData.remove("core")
        server.haConfig.put("state", "RUNNING")
        server.yamlPanels = setOf("lovelace")
        val fb = RecordingEngine()
        val page = readyPage(fb)
        server.otherPanels = summaryPanels + ("home" to "home")
        server.pushPanelsUpdated()
        page.load("$base/home/overview")
        awaitMain("Home") { host.locations.last() == "$base/home/overview" && vitroView(page).drawnDashboard() == "home" && vitroView(page).currentViewOnScreen }
        repeat(20) { Thread.sleep(10); idle() }
        assertTrue(welcome(page).isEmpty())
        assertEquals("nothing asked for it", 0, server.commands("frontend/get_system_data").count { it.optString("key") == "core" })
    }

    /** Lights, Climate and Maintenance on 2027.1, each with one device in the lounge. */
    private fun january(version: String = "2027.1.0") {
        server.haVersion = version
        server.haConfig.put("version", version)
        server.otherPanels = summaryPanels
        server.initialEntities.put("light.lounge_lamp", JSONObject("""{"s":"on","a":{}}""")).put("climate.lounge", JSONObject("""{"s":"heat","a":{}}"""))
            .put("sensor.remote", JSONObject("""{"s":"83","a":{"device_class":"battery"}}"""))
    }

    private val hideable = mapOf("light" to "light.lounge_lamp", "climate" to "climate.lounge", "maintenance" to "sensor.remote")
    /** The panel with [entity] is drawn and has it. The dashboard before it can have the same entity. */
    private fun shows(page: Page, entity: String) = vitroView(page).run {
        drawnDashboard() == hideable.entries.single { it.value == entity }.key && dashboard?.source?.contains("\"$entity\"") == true
    }

    @Test fun anAdminHidesADeviceInHomeAssistantsEditorAndComesBackWithoutIt() {
        january()
        val fb = RecordingEngine()
        val page = readyPage(fb)
        for ((panel, entity) in hideable) {
            val url = "$base/$panel?historyBack=1"
            page.load(url)
            awaitMain("native $panel") { host.locations.last() == url && shows(page, entity) && vitroView(page).currentViewOnScreen }
            val before = vitroView(page).viewCache[vitroView(page).currentViewIndex]
            pencil(page)!!.performClick()
            awaitMain("HA's $panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.lastOrNull() == url }
            val fp = fb.fallbackPage()
            val haHost = fb.fallbackOpen().host
            val asked = ArrayList<String>()
            val doc = headerPage(haHost, url) { asked += it.getString("key") }
            assertEquals("$panel: pressed once", listOf("ui.common.edit"), asked)
            assertFallback(page, fp)
            server.systemData[panel] = JSONObject().put("hidden", org.json.JSONArray().put(entity))
            haHost.onPortMessage(doc, JSONObject().put("type", "headerClosed"))
            awaitMain("$panel without it") { vitroView(page).isShown && !shows(page, entity) && vitroView(page).currentViewOnScreen }
            assertNative(page, fp)
            assertTrue("$panel rebuilt after editor return", vitroView(page).viewCache[vitroView(page).currentViewIndex] !== before)
            assertTrue("no stale shelved $panel", vitroView(page).shelf.held?.key?.dashboardPath != panel)
            assertEquals(url, host.locations.last())
        }
        assertEquals("Vitro writes nothing itself", 0, server.commands("frontend/set_system_data").size)
    }

    /** HA's page tells everyone that it couldn't load them. Vitro hands over only an administrator, who can do something about it. */
    @Test fun anAdminsPanelWhoseSettingsAreRefusedIsHomeAssistantsPage() {
        january()
        server.refuseSystemDataFeeds = hideable.keys
        val fb = RecordingEngine()
        val page = readyPage(fb)
        for (panel in hideable.keys) {
            page.load("$base/$panel?historyBack=1")
            awaitMain("HA's $panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.lastOrNull() == "$base/$panel?historyBack=1" }
            assertFallback(page, fb.fallbackPage())
        }
    }

    @Test fun aRefusalWaitsForTheRoleAndAMemberKeepsEveryDevice() {
        january()
        server.currentUser = wallUser
        server.refuseSystemDataFeeds = hideable.keys
        server.holdTypes += "auth/current_user"
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = "$base/climate")))
        page.load("$base/climate")
        awaitMain("asked who this is") { server.commands("auth/current_user").isNotEmpty() && server.commands("get_panels").isNotEmpty() }
        repeat(20) { Thread.sleep(10); idle() }
        assertTrue("nothing is decided yet", vitroView(page).dashboard == null && fb.opens.isEmpty())
        server.release("auth/current_user")
        awaitMain("the member's page") { shows(page, "climate.lounge") }
        assertTrue(fb.opens.isEmpty())
        assertNull(pencil(page))
    }

    @Test fun aPencilLeftOverFromBeforeOpensNothingForAMemberOrOnAnotherPage() {
        january()
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val view = vitroView(page)
        view.header.invokeAction(HeaderAction.EDIT_PANEL)
        idle()
        assertTrue("not on a Lovelace dashboard", fb.opens.isEmpty())
        page.load("$base/climate")
        awaitMain("native Climate") { shows(page, "climate.lounge") && view.currentViewOnScreen }
        assertTrue(pencil(page) != null)
        val built = view.viewCache[view.currentViewIndex]
        server.currentUser = wallUser
        server.dropConnection()
        awaitMain("a member now") { view.session?.haUser?.invoke()?.optBoolean("is_admin") == false && pencil(page) == null }
        view.header.invokeAction(HeaderAction.EDIT_PANEL)
        repeat(20) { Thread.sleep(10); idle() }
        assertTrue(fb.opens.isEmpty())
        assertTrue("the same page", built === view.viewCache[view.currentViewIndex])
    }

    @Test fun before2027ARefusedFeedIsNeverAskedForAndThePanelsHaveNoPencil() {
        january("2026.12.2")
        server.refuseSystemDataFeeds = hideable.keys
        val fb = RecordingEngine()
        val page = readyPage(fb)
        for ((panel, entity) in hideable) {
            page.load("$base/$panel")
            awaitMain("native $panel") { shows(page, entity) && vitroView(page).currentViewOnScreen }
            assertNull(panel, pencil(page))
        }
        assertTrue(fb.opens.isEmpty())
        assertTrue(server.commands("frontend/subscribe_system_data").none { it.optString("key") in hideable.keys })
    }

    @Test fun theMaintenancePanelsBackArrowReturnsToHome() {
        server.initialEntities.put("sensor.remote", JSONObject("""{"s":"83","a":{"device_class":"battery","unit_of_measurement":"%"}}"""))
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val before = host.messages("ready").size
        summaryTile(page, "maintenance").performClick()
        awaitMain("native Maintenance panel") { host.messages("ready").size > before }
        assertTrue(fb.opens.isEmpty())
        assertEquals("$base/maintenance?historyBack=1&backPath=/home", host.locations.last())
        val back = host.messages("ready").size
        all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>()
            .single { it.isShown && it.contentDescription?.toString() == "Back" }.performClick()
        awaitMain("back to Home") { host.messages("ready").size > back }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    private fun gridMeter() {
        server.haConfig.put("version", "2026.12.2").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.import"}],"device_consumption":[]}""")
    }

    @Test fun solarOnlyOpensElectricityAndReturnsHome() = singleMeterFromHome("solar", "electricity")

    @Test fun gasOnlyOpensGasAndReturnsHome() = singleMeterFromHome("gas", "gas")

    @Test fun waterOnlyOpensWaterAndReturnsHome() = singleMeterFromHome("water", "water")

    private fun singleMeterFromHome(source: String, tab: String) {
        server.haConfig.put("version", "2026.12.2").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"$source","stat_energy_from":"sensor.meter"}],"device_consumption":[]}""")
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        // HA only builds Today's energy for grid import. A link from Home can still use the same route.
        assertTrue("no grid import tile", summaryTiles(page, "energy").isEmpty())
        view.cardContext(testTheme(), viewIndex = 0)!!.navigate("/energy?historyBack=1&backPath=/home")
        awaitMain("only $tab opens") { view.dashboard?.views?.singleOrNull()?.path == tab }
        assertEquals("$base/energy/$tab?historyBack=1&backPath=/home", host.locations.last())
        assertEquals("Back", view.header.navigationView?.contentDescription)
        view.header.navigationView!!.performClick()
        awaitMain("Back from $tab returns to Home") { host.locations.last() == "$base/home/overview" }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun todaysEnergyOpensElectricityWithAnArrowEvenInFullScreen() {
        gridMeter()
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        view.hideHeader = true
        summaryTile(page, "energy").performClick()
        awaitMain("the native Electricity view") { view.dashboard?.views?.singleOrNull()?.path == "electricity" }
        assertEquals("$base/energy/electricity?historyBack=1&backPath=/home", host.locations.last())
        assertTrue(view.header.isShown)
        assertEquals("Back", view.header.navigationView?.contentDescription)
        assertTrue(page.canGoBack)
        assertTrue(server.commands("lovelace/config").none { it.opt("url_path") == "energy" })
        view.header.navigationView!!.performClick()
        awaitMain("Home again") { host.locations.last() == "$base/home/overview" }
        assertFalse(view.header.isShown)
        assertTrue(fb.opens.isEmpty())
    }

    @Test
    @Config(qualifiers = "w400dp-h800dp-mdpi")
    fun energyFillsTheSameColumnAsTheWindowGrowsAndShrinks() {
        gridMeter()
        server.otherPanels = summaryPanels
        val page = readyPage(RecordingEngine(), "$base/energy?historyBack=1")
        val frame = all(vitroView(page)).filterIsInstance<dev.glassworks.engine.vitro.ui.SectionsViewLayout>().single()
        for (width in listOf(400, 600, 360)) {
            frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals("the same column at $width dp with an 8 dp gap on each side", width - 16, frame.content.measuredWidth)
        }
    }

    @Test
    @Config(qualifiers = "w600dp-h800dp-mdpi")
    fun energyTabsKeepTheDateAndComparisonAcrossNowAndBack() {
        gridMeter()
        server.energyPrefs!!.getJSONArray("energy_sources").getJSONObject(0).put("stat_rate", "sensor.power")
        server.initialEntities.put("sensor.import", JSONObject("""{"s":"10","a":{"unit_of_measurement":"kWh","device_class":"energy"}}"""))
        server.initialEntities.put("sensor.power", JSONObject("""{"s":"400","a":{"unit_of_measurement":"W","device_class":"power"}}"""))
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        fun location(tab: String) = "$base/energy/$tab?historyBack=1&backPath=/home"
        fun pickerText() = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.EnergyDateSelectionCardView>()
            .single { it.isShown }.let { p -> all(p).filterIsInstance<TextView>().first { it.isShown && it.text.isNotEmpty() }.text.toString() }
        fun compareShown() = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.EnergyCompareCardView>()
            .any { it.isShown }
        summaryTile(page, "energy").performClick()
        awaitMain("Summary first") { host.locations.last() == location("overview") }
        awaitCondition("Summary picker ready", tick = { after(50) }) {
            all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.EnergyDateSelectionCardView>()
                .any { p -> p.isShown && all(p).any { it.isShown && it.contentDescription?.toString() == "Previous" } }
        }
        val initialLabel = pickerText()
        all(view).first { it.isShown && it.contentDescription?.toString() == "Previous" }.performClick()
        idle()
        val pickedLabel = pickerText()
        assertTrue("Previous moved the picker from $initialLabel", pickedLabel != initialLabel)
        all(view).first { it.isShown && it.contentDescription?.toString() == "Overflow menu" }.performClick()
        idle()
        val popup = shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).latestPopupWindow.contentView
        all(popup).first { it.isShown && it.contentDescription?.toString() == "Compare data" }.performClick()
        awaitMain("Summary compare banner shown") { compareShown() }
        val dated = view.session!!.energyCollection("energy_dashboard")
        val pickedStart = dated.start
        view.openViewAsTab("electricity")
        awaitMain("the dated tab") { host.locations.last() == location("electricity") }
        awaitMain("Electricity shows the same picked date and comparison") {
            pickerText() == pickedLabel && compareShown()
        }
        view.openViewAsTab("now")
        awaitMain("the live tab") { host.locations.last() == location("now") }
        after(6_000)
        assertFalse(dated.isActive)
        assertTrue(view.session!!.energyCollection("energy_dashboard_now").isActive)
        page.goBack()
        awaitMain("Back selects Electricity") { host.locations.last() == location("electricity") }
        awaitMain("Electricity still shows the picked date and comparison after returning from Now") {
            pickerText() == pickedLabel && compareShown()
        }
        val back = view.session!!.energyCollection("energy_dashboard")
        assertTrue(back.isActive)
        assertEquals(pickedStart, back.start)
        assertEquals(dev.glassworks.engine.vitro.energy.CompareMode.PREVIOUS, back.compare)
        view.header.navigationView!!.performClick()
        awaitMain("the arrow returns to Home") { host.locations.last() == "$base/home/overview" }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun nowReplacesTheOldPowerSubscriptionAtTheRuntimeLimit() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val prefs = server.energyPrefs!!
        val grid = prefs.getJSONArray("energy_sources").getJSONObject(0)
        grid.put("stat_rate", "sensor.power_a")
        val devices = prefs.getJSONArray("device_consumption")
        repeat(127) { i ->
            devices.put(JSONObject().put("stat_consumption", "sensor.meter_$i").put("stat_rate", "sensor.rate_$i"))
        }
        fun power(watts: Int) = JSONObject("""{"s":"$watts","a":{"unit_of_measurement":"W","device_class":"power"}}""")
        server.initialEntities.put("sensor.power_a", power(400)).put("sensor.power_b", power(900))
        val fb = RecordingEngine()
        val view = vitroView(readyPage(fb, "$base/energy/now?historyBack=1&backPath=/home"))
        fun hasPower(watts: Int) = all(view).filterIsInstance<TextView>().any {
            it.isShown && it.text.toString().replace('\u00A0', ' ').replace('\u202F', ' ') == "$watts W"
        }
        fun subscribed() = server.commands("subscribe_entities").flatMap { command ->
            val ids = command.getJSONArray("entity_ids")
            (0 until ids.length()).map(ids::getString)
        }.toSet()
        awaitCondition("Now follows all 256 sensors", tick = { after(50) }) { hasPower(400) && subscribed().size == 256 }
        grid.put("stat_rate", "sensor.power_b")
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("Now follows the replacement sensor", tick = { after(50) }) {
            "sensor.power_b" in subscribed() && hasPower(900)
        }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun numericEnergyPathOpensSummaryAndUpdatedPrefsRefreshNowWithoutRebuild() {
        gridMeter()
        server.energyPrefs!!.getJSONArray("energy_sources").getJSONObject(0).put("stat_rate", "sensor.power_a")
        server.energyPrefs!!.getJSONArray("energy_sources").put(JSONObject("""{"type":"battery","stat_energy_from":"sensor.bat_out","stat_energy_to":"sensor.bat_in","stat_soc":"sensor.charge"}"""))
        server.initialEntities.put("sensor.import", JSONObject("""{"s":"10","a":{"unit_of_measurement":"kWh","device_class":"energy"}}"""))
        server.initialEntities.put("sensor.bat_out", JSONObject("""{"s":"5","a":{"unit_of_measurement":"kWh","device_class":"energy"}}"""))
        server.initialEntities.put("sensor.bat_in", JSONObject("""{"s":"5","a":{"unit_of_measurement":"kWh","device_class":"energy"}}"""))
        server.initialEntities.put("sensor.power_a", JSONObject("""{"s":"400","a":{"unit_of_measurement":"W","device_class":"power"}}"""))
        server.initialEntities.put("sensor.power_b", JSONObject("""{"s":"900","a":{"unit_of_measurement":"W","device_class":"power"}}"""))
        server.initialEntities.put("sensor.charge", JSONObject("""{"s":"72","a":{"unit_of_measurement":"%","device_class":"battery"}}"""))
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/1?historyBack=1&backPath=/home")
        val view = vitroView(page)
        assertEquals("$base/energy/overview?historyBack=1&backPath=/home", host.locations.last())
        assertEquals("overview", view.dashboard!!.views[view.currentViewIndex].path)
        view.openViewAsTab("now")
        awaitMain("Now tab shown") { host.locations.last() == "$base/energy/now?historyBack=1&backPath=/home" }
        fun visibleTexts() = all(view).filterIsInstance<TextView>().filter { it.isShown }
            .map { it.text.toString().replace('\u00A0', ' ').replace('\u202F', ' ') }
        awaitCondition("power-total and charge badge rendered", tick = { after(50) }) { "400 W" in visibleTexts() && "72%" in visibleTexts() }
        val chargeView = all(view).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "72%" }
        // Hide Now by switching to Electricity: charge updates must not redraw the hidden badge.
        view.openViewAsTab("electricity")
        awaitMain("Electricity shown") { host.locations.last() == "$base/energy/electricity?historyBack=1&backPath=/home" }
        assertFalse(chargeView.isShown)
        server.pushEvent(server.lastId("subscribe_entities")!!, JSONObject("""{"c":{"sensor.charge":{"+":{"s":"85"}}}}"""))
        after(300)
        assertEquals("hidden charge badge stopped listening", "72%", chargeView.text.toString())
        // Returning to Now catches up to the latest charge immediately.
        view.openViewAsTab("now")
        awaitMain("charge badge caught up on return") { "85%" in visibleTexts() }
        // Replacing the power sensor keeps the generated dashboard JSON identical, yet pushes new prefs to Now.
        val powerBadge = all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.EnergyBadge>().single { it.isShown }
        server.energyPrefs!!.getJSONArray("energy_sources").getJSONObject(0).put("stat_rate", "sensor.power_b")
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitCondition("power-total updated to replacement sensor", tick = { after(50) }) { "900 W" in visibleTexts() }
        assertTrue("view tree was not rebuilt for identical dashboard JSON", powerBadge === all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.EnergyBadge>().single { it.isShown })
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun coldEnergyKeepsTheConnectingScreenUntilConfigArrives() {
        gridMeter()
        server.otherPanels = summaryPanels
        server.holdTypes += "get_config"
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$base/energy?historyBack=1")
        awaitMain("the cold start is waiting for HA") { server.commands("get_panels").isNotEmpty() }
        val view = vitroView(page)
        assertTrue(view.statusShowing)
        assertTrue(fb.opens.isEmpty())
        server.release("get_config")
        awaitMain("Electricity is ready") { host.messages("ready").isNotEmpty() }
        assertEquals("electricity", view.dashboard!!.views.single().path)
        assertFalse(view.statusShowing)
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun energyBackOnColdEntryUsesTheDecodedPath() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy?historyBack&backPath=%2Fhome")
        assertEquals("$base/energy/electricity?historyBack&backPath=%2Fhome", host.locations.last())
        assertTrue(page.canGoBack)
        page.goBack()
        awaitMain("Home from cold entry") { host.locations.last() == "$base/home/overview" }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun energyArrowResolvesRelativeBackPathsFromTheSelectedView() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy?historyBack=1&backPath=home")
        assertEquals("$base/energy/electricity?historyBack=1&backPath=home", host.locations.last())
        vitroView(page).header.navigationView!!.performClick()
        awaitMain("the bare Energy panel from the relative path") { host.locations.last() == "$base/energy/electricity" }
        assertTrue("the relative path stays on the native Energy panel", fb.opens.isEmpty())
        assertFalse("the bare route switches to the menu toggle", vitroView(page).header.hasBackArrow)
        assertEquals("never resolved against /energy to reach /home", 0, overviewRequests())
    }

    @Test fun energyArrowOpensTheDefaultPanelForAnExternalBackPath() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/unknown?historyBack=1&backPath=%2F%2Fexample.org")
        val view = vitroView(page)
        assertEquals("$base/energy/electricity?historyBack=1&backPath=%2F%2Fexample.org", host.locations.last())
        view.header.navigationView!!.performClick()
        // HA's root, which leads to the user's default panel: Home here, drawn by Vitro.
        awaitMain("the default panel") { host.locations.last() == "$base/home/overview" }
        assertTrue("no page of HA's frontend", fb.opens.isEmpty())
        assertEquals(0, overviewRequests())
    }

    @Test fun energyEditOpensTheElectricitySettingsAndBackReturnsToTheSameView() {
        gridMeter()
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        val url = "$base/energy/electricity?historyBack=1&backPath=/home"
        val page = readyPage(fb, url)
        val view = vitroView(page)
        view.hideHeader = false
        view.header.invokeAction(dev.glassworks.engine.vitro.ui.HeaderAction.EDIT)
        awaitMain("the Energy editor") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals("$base/config/energy/electricity?historyBack=1", fp.loads.single())
        assertFallback(page, fp)
        page.goBack()
        awaitMain("Electricity again") { host.locations.last() == url && view.visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals("electricity", view.dashboard!!.views.single().path)
    }

    @Test fun energyEditOpensGasAndWaterSettingsForThoseTabs() {
        gridMeter()
        server.otherPanels = summaryPanels
        server.energyPrefs = JSONObject("""{
            "energy_sources":[
                {"type":"gas","stat_energy_from":"sensor.gas_meter"},
                {"type":"water","stat_energy_from":"sensor.water_meter"}
            ],
            "device_consumption":[],"device_consumption_gas":[],"device_consumption_water":[]
        }""")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/gas?historyBack=1&backPath=/home")
        val view = vitroView(page)
        view.hideHeader = false
        view.header.invokeAction(dev.glassworks.engine.vitro.ui.HeaderAction.EDIT)
        awaitMain("Gas editor") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals("$base/config/energy/gas?historyBack=1", fp.loads.last())
        page.goBack()
        awaitMain("Gas again") { host.locations.last() == "$base/energy/gas?historyBack=1&backPath=/home" && view.visibility == View.VISIBLE }
        view.openViewAsTab("water")
        awaitMain("Water shown") { host.locations.last() == "$base/energy/water?historyBack=1&backPath=/home" }
        view.header.invokeAction(dev.glassworks.engine.vitro.ui.HeaderAction.EDIT)
        awaitMain("Water editor") { fp.loads.last() == "$base/config/energy/water?historyBack=1" }
        page.goBack()
        awaitMain("Water again") { host.locations.last() == "$base/energy/water?historyBack=1&backPath=/home" && view.visibility == View.VISIBLE }
        view.openViewAsTab("overview")
        awaitMain("Summary shown") { host.locations.last() == "$base/energy/overview?historyBack=1&backPath=/home" }
        view.header.invokeAction(dev.glassworks.engine.vitro.ui.HeaderAction.EDIT)
        awaitMain("Summary editor falls back to electricity") { fp.loads.last() == "$base/config/energy/electricity?historyBack=1" }
    }

    @Test fun aRefusedEnergyReloadLeavesNoNativeViewToReturnTo() {
        gridMeter()
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        val url = "$base/energy/electricity?historyBack=1&backPath=/home"
        val page = readyPage(fb, url)
        assertEquals("electricity", vitroView(page).dashboard!!.views.single().path)
        server.energyPrefs = null
        page.reload()
        awaitMain("HA takes over the refused read") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange(url)
        after(1_000)
        assertFallback(page, fp)
        assertEquals(listOf(url), fp.loads.toList())
        assertTrue(server.commands("lovelace/config").none { it.opt("url_path") == "energy" })
    }

    /** Handed over because Home Assistant ran without it: Reload asks again, and only while it's listed. */
    @Test fun reloadBringsEnergyBackOnceItIsSetUp() {
        gridMeter()
        server.haConfig.put("components", org.json.JSONArray())
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        val url = "$base/energy"
        val page = page(engine(fb, settings.copy(dashboard = url)))
        page.load(url)
        awaitMain("Home Assistant's page without Energy") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        page.reload()
        awaitMain("still without Energy") { fp.loads.size + fp.reloads > 1 }
        assertFallback(page, fp)

        server.haConfig.put("components", org.json.JSONArray().put("energy"))
        val read = server.commands("get_config").size
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("the config with Energy") { server.commands("get_config").size > read }
        after(500)
        page.reload()
        awaitMain("Vitro's Energy page") { vitroView(page).dashboard?.views?.firstOrNull()?.path == "electricity" && host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
    }

    @Test fun januaryEnergyOpensAHomeWithHeatAndItsHeatTabFromALink() {
        server.haConfig.put("version", "2027.1.0b0").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = januaryWithHeat()
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        // Signing in to a server forgets the words of the last one.
        januaryWords()
        summaryTile(page, "energy").performClick()
        awaitMain("Summary") { host.locations.last() == "$base/energy/overview?historyBack=1&backPath=/home" }
        assertEquals(listOf("overview", "electricity", "gas", "water", "heat", "now"), view.dashboard!!.views.map { it.path })
        view.openViewAsTab("heat")
        awaitMain("Heat") { host.locations.last() == "$base/energy/heat?historyBack=1&backPath=/home" }
        view.header.navigationView!!.performClick()
        awaitMain("Home again") { host.locations.last() == "$base/home/overview" }
        page.load("$base/energy/heat")
        awaitMain("a link to the tab") { view.dashboard?.views?.getOrNull(view.currentViewIndex)?.path == "heat" }
        view.header.invokeAction(HeaderAction.EDIT)
        awaitMain("heat's own settings") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals("$base/config/energy/heat?historyBack=1", fb.fallbackPage().loads.last())
    }

    @Test fun januaryEnergyWithASourceVitroDoesNotKnowOpensInHomeAssistant() {
        server.haConfig.put("version", "2027.1.0b0").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = januaryWithAnUnknownSource()
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        page(engine(fb)).load("$base/energy/heat")
        awaitMain("the whole panel in HA") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals("$base/energy/heat", fb.fallbackPage().loads.last())
    }

    @Test fun januaryEnergyRechecksTheOpenViewWhenTheFirstSettingsArrive() {
        server.haConfig.put("version", "2027.1.0b0").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = januaryWithAnUnknownSource()
        server.dashboardConfig = JSONObject("""{"views":[{"path":"living","cards":[{"type":"energy-sources-table"}]}]}""")
        val fb = RecordingEngine()
        page(engine(fb)).load(living)
        awaitMain("the open table cannot read the settings") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals(living, fb.fallbackPage().loads.last())
    }

    /** Home Assistant 2026.12 with a grid meter, and three views: a table of the energy, none of it, and a table again. */
    private fun decemberEnergy() {
        gridMeter()
        server.haVersion = "2026.12.2"
        server.dashboardConfig = JSONObject("""{"views":[
            {"path":"living","cards":[{"type":"energy-sources-table"}]},
            {"path":"plain","cards":[{"type":"markdown","content":"Hello"}]},
            {"path":"meters","cards":[{"type":"energy-sources-table"}]}
        ]}""")
    }

    /** Home Assistant restarts as 2027.1 with the same meter. Its config comes last, after the settings were asked for. */
    private fun updateToJanuary(page: Page, settings: JSONObject? = null, restarted: () -> Unit = {}) {
        // A read still on its way on the old connection never gets January's settings: Home Assistant restarts in between.
        server.holdTypes += "energy/get_prefs"
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", "2027.1.0")
        server.energyPrefs = settings ?: JSONObject("""{
            "sources":[{"resource":"electricity","type":"meter","stat_energy_from":"sensor.import"}],"devices":[],"fixed_costs":[],
            "energy_sources":[{"type":"grid","stat_energy_from":"sensor.import"}],"device_consumption":[],
            "device_consumption_gas":[],"device_consumption_water":[],"device_consumption_heat":[]
        }""")
        val asked = server.commands("get_config").size
        server.holdTypes += "get_config"
        server.dropConnection()
        server.awaitReconnect("back after the update", tick = { after(50) }) { server.commands("get_config").size > asked }
        server.release("energy/get_prefs")
        after(500)
        restarted()
        server.release("get_config")
        awaitMain("January's config") { vitroView(page).session!!.haConfig().optString("version") == "2027.1.0" }
        after(1_000)
    }

    @Test fun anEnergyViewOpenedAfterAnUpdateToJanuaryStaysNative() {
        decemberEnergy()
        val fb = RecordingEngine()
        val page = readyPage(fb)
        awaitMain("December's settings") { server.commands("energy/get_prefs").isNotEmpty() }
        page.load("$base/wall-test/plain")
        after(6_000)
        updateToJanuary(page)
        val read = server.commands("energy/get_prefs").size
        page.load("$base/wall-test/meters")
        after(1_000)
        assertTrue("December's settings say nothing about January", fb.opens.isEmpty())
        awaitMain("January's settings") { server.commands("energy/get_prefs").size > read }
        after(1_000)
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun anEnergyViewOpenDuringAnUpdateToJanuaryStaysNative() {
        decemberEnergy()
        val fb = RecordingEngine()
        val page = readyPage(fb)
        awaitMain("December's settings") { server.commands("energy/get_prefs").isNotEmpty() }
        after(500)
        updateToJanuary(page)
        assertTrue(fb.opens.isEmpty())
        assertNull("electricity alone needs nothing from Home Assistant's page", vitroView(page).session!!.energyResources)
    }

    @Test fun theEnergyPanelOpenDuringAnUpdateToJanuaryStaysNative() {
        decemberEnergy()
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        view.cardContext(testTheme(), viewIndex = 0)!!.navigate("/energy")
        awaitMain("the Energy panel") { view.dashboard?.views?.firstOrNull()?.path == "electricity" }
        after(500)
        updateToJanuary(page)
        assertTrue(fb.opens.isEmpty())
        assertEquals("electricity", view.dashboard?.views?.firstOrNull()?.path)
    }

    /**
     * The Energy panel stays open on [tab] while Home Assistant is updated, with a day picked and compared. Its settings then have
     * no water any more, and heat. The panel ends on [then], with everything else as it was.
     */
    private fun updateWithThePanelOpenOn(tab: String, then: String) {
        gridMeter()
        server.haVersion = "2026.12.2"
        val meters = server.energyPrefs!!.getJSONArray("energy_sources")
        for (type in listOf("gas", "water")) meters.put(JSONObject().put("type", type).put("stat_energy_from", "sensor.$type"))
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/$tab?historyBack=1&backPath=/home")
        val view = vitroView(page)
        assertEquals(listOf("overview", "electricity", "gas", "water"), view.dashboard!!.views.map { it.path })
        januaryWords()
        after(500)
        val dated = view.session!!.energyCollection("energy_dashboard")
        val day = 86_400_000L
        val picked = dated.start - 3 * day to dated.start - 2 * day - 1
        dated.setPeriod(picked.first, picked.second)
        dated.setCompare(dev.glassworks.engine.vitro.energy.CompareMode.PREVIOUS)
        dated.refresh()
        after(500)
        updateToJanuary(page, JSONObject("""{"devices":[{"resource":"gas","stat_consumption":"sensor.stove"}],"fixed_costs":[],"sources":[
            {"resource":"electricity","type":"meter","stat_energy_from":"sensor.import"},{"resource":"gas","type":"meter","stat_energy_from":"sensor.gas"},
            {"resource":"heat","type":"meter","stat_energy_from":"sensor.heat"}]}"""))
        awaitMain("January's tabs") { view.dashboard!!.views.map { it.path } == listOf("overview", "electricity", "gas", "heat") }
        after(1_000)
        assertEquals(then, view.dashboard!!.views[view.currentViewIndex].path)
        assertEquals("$base/energy/$then?historyBack=1&backPath=/home", host.locations.last())
        assertTrue("nothing went to Home Assistant's page", fb.opens.isEmpty())
        val now = view.session!!.energyCollection("energy_dashboard")
        assertTrue(now.isActive)
        assertEquals("the picked day", picked, now.start to now.end)
        assertEquals(dev.glassworks.engine.vitro.energy.CompareMode.PREVIOUS, now.compare)
        // A tab that's only built now shows the banner with its own first data.
        awaitCondition("the comparison's banner", tick = { after(50) }) { all(view).any { it is dev.glassworks.engine.vitro.cards.EnergyCompareCardView && it.isShown } }
        assertNotNull("read as January's", now.prefs?.resourceDevices)
        view.header.navigationView!!.performClick()
        awaitMain("the arrow still returns to Home") { host.locations.last() == "$base/home/overview" }
    }

    @Test fun theOpenEnergyTabStaysWithItsDayWhenHomeAssistantIsUpdatedToJanuary() = updateWithThePanelOpenOn("gas", then = "gas")

    @Test fun anOpenEnergyTabThatIsGoneAfterTheUpdateToJanuaryGivesWayToTheFirst() = updateWithThePanelOpenOn("water", then = "overview")

    /** Home Assistant's files can't be read yet after the update: the panel stays as it was, and gets its Heat tab with the words. */
    @Test fun anOpenEnergyPanelStaysWhileJanuarysWordsAreMissing() {
        gridMeter()
        server.haVersion = "2026.12.2"
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/electricity?historyBack=1&backPath=/home")
        val view = vitroView(page)
        after(500)
        updateToJanuary(page, januaryWithHeat())
        after(2_000)
        assertTrue("nothing went to Home Assistant's page", fb.opens.isEmpty())
        assertFalse("no connecting screen", view.statusShowing)
        assertEquals(listOf("electricity"), view.dashboard!!.views.map { it.path })
        januaryWords()
        server.pushEvent(server.eventSubscriptionId("entity_registry_updated")!!, JSONObject().put("event_type", "entity_registry_updated"))
        awaitMain("the Heat tab") { "heat" in view.dashboard!!.views.map { it.path } }
        assertEquals("electricity", view.dashboard!!.views[view.currentViewIndex].path)
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun goingBackToDecemberWithTheHeatTabOpenGivesWayToTheFirstTab() {
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", "2027.1.0").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = januaryWithHeat()
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        januaryWords()
        page.load("$base/energy/heat?historyBack=1&backPath=/home")
        awaitMain("the Heat tab") { view.dashboard?.views?.getOrNull(view.currentViewIndex)?.path == "heat" }
        after(500)
        server.holdTypes += "energy/get_prefs"
        server.haVersion = "2026.12.4"
        server.haConfig.put("version", "2026.12.4")
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid"},{"type":"gas","stat_energy_from":"sensor.gas"}],"device_consumption":[]}""")
        val asked = server.commands("get_config").size
        server.dropConnection()
        server.awaitReconnect("back as December", tick = { after(50) }) { server.commands("get_config").size > asked }
        server.release("energy/get_prefs")
        awaitMain("December's tabs") { view.dashboard!!.views.map { it.path } == listOf("overview", "electricity", "gas") }
        after(1_000)
        assertEquals("$base/energy/overview?historyBack=1&backPath=/home", host.locations.last())
        assertTrue(fb.opens.isEmpty())
        assertNull(view.session!!.energyCollection("energy_dashboard").prefs?.resourceDevices)
    }

    /** 2027.1's Home names what its summaries leave out, which December's cards don't take: that's Vitro's own config, not one of theirs. */
    @Test fun homeStaysNativeWhenHomeAssistantGoesBackToDecember() {
        january()
        server.systemData["security"] = JSONObject().put("alert_entities", org.json.JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke")))
        server.initialEntities.put("binary_sensor.smoke", JSONObject("""{"s":"on","a":{"device_class":"smoke"}}"""))
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        fun january() = "hide_empty" in view.dashboard!!.views[view.currentViewIndex].raw.toString().substringAfter("\"alerts\"", "").take(400)
        awaitMain("January's alerts summary") { january() }
        after(500)
        server.haVersion = "2026.12.4"
        server.haConfig.put("version", "2026.12.4")
        val asked = server.commands("get_config").size
        server.dropConnection()
        server.awaitReconnect("back as December", tick = { after(50) }) { server.commands("get_config").size > asked }
        awaitMain("December's config") { view.session!!.haConfig().optString("version") == "2026.12.4" }
        after(2_000)
        assertTrue("nothing went to Home Assistant's page", fb.opens.isEmpty())
        assertEquals("$base/home/overview", host.locations.last())
        awaitMain("December's Home") { !january() }
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun theSignInSaysTheNewReleaseBeforeTheConfigDoes() {
        decemberEnergy()
        val page = readyPage(RecordingEngine())
        updateToJanuary(page, restarted = { assertEquals("2027.1.0", vitroView(page).session!!.haConfig().optString("version")) })
    }

    @Test fun aSidebarRowBelowAViewStaysSelectedAfterTheNavigation() {
        server.haConfig.put("version", "2027.1.0")
        server.otherPanels = mapOf("wall-test/living" to "lovelace", "wall-test/living/logs" to "lovelace")
        server.panelTitles = mapOf("wall-test" to "Wall", "wall-test/living" to "Living", "wall-test/living/logs" to "Logs")
        val page = readyPage(RecordingEngine())
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":false,"hideSidebar":false}}"""))
        val view = vitroView(page)
        fun selected(): List<Any?> {
            idle()
            view.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1280, 800)
            return all(view.sidebar).filter { it.tag is String && it.isSelected }.map { it.tag }
        }
        awaitMain("the rows") { selected() == listOf("wall-test/living") }
        page.load("$base/wall-test/living/logs")
        assertEquals(listOf("wall-test/living/logs"), selected())
        assertEquals("$base/wall-test/living/logs", host.locations.last())
        page.load(living)
        assertEquals(listOf("wall-test/living"), selected())
        page.load(wall)
        assertEquals(listOf("wall-test"), selected())
    }

    @Test fun januaryEnergyOnlyHandsTheDashboardViewWithTheIncompleteTotalToHa() {
        server.haConfig.put("version", "2027.1.0b0").put("components", org.json.JSONArray().put("energy"))
        server.energyPrefs = januaryWithAnUnknownSource()
        server.dashboardConfig = JSONObject("""{"views":[
            {"path":"living","cards":[{"type":"energy-date-selection"}]},
            {"path":"meters","cards":[{"type":"vertical-stack","cards":[{"type":"energy-sources-table"}]}]}
        ]}""")
        val fb = RecordingEngine()
        val page = readyPage(fb)
        awaitMain("the date picker reads the settings") { server.commands("energy/get_prefs").isNotEmpty() }
        assertTrue(fb.opens.isEmpty())
        page.load("$base/wall-test/meters")
        awaitMain("the table cannot read the settings") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        assertEquals("$base/wall-test/meters", fb.fallbackPage().loads.last())
    }

    @Test fun energySetupAndItsFirstTabRedirectStayInHomeAssistant() {
        gridMeter()
        server.energyPrefs = JSONObject("""{"energy_sources":[],"device_consumption":[]}""")
        val fb = RecordingEngine()
        val page = homePanel(fb)
        page.load("/energy?historyBack=1&backPath=/home")
        awaitMain("HA runs setup") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        fb.fallbackOpen().host.onLocationChange("$base/energy/setup?historyBack=1&backPath=/home")
        after(1_000)
        assertFallback(page, fb.fallbackPage())
        assertEquals(1, fb.fallbackPage().loads.size)
    }

    /** Home Assistant refuses the Security panel's settings: an administrator gets its own page, which says so. */
    private fun unreadableSecurity() { server.failSystemDataKeys = setOf("security") }

    /** Opened from Home or the sidebar, Home Assistant's Security page keeps its query. */
    @Test fun remainingWebSummaryPanelsKeepTheirQueryAndReturnToHome() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        val paths = listOf("/security?historyBack=1", "/security")
        for (path in paths) {
            val loads = fb.opens.size.let { if (it == 0) 0 else fb.fallbackPage().loads.size }
            page.load(path)
            awaitMain("$path in HA's frontend") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.size > loads }
            assertEquals("$base$path", fb.fallbackPage().loads.last())
            assertFallback(page, fb.fallbackPage())
            val readies = host.messages("ready").size
            page.goBack()
            awaitMain("the Home panel after $path") { host.messages("ready").size > readies }
            assertNative(page, fb.fallbackPage())
            assertEquals("$base/home/overview", host.locations.last())
        }
        assertEquals("the Home panel throughout", "overview", vitroView(page).dashboard!!.views.first().path)
    }

    /**
     * HA's own back arrow on its Security panel (`goBack()`): the fallback's fresh page has no history, so HA navigates to
     * `/` and its router to the Home panel. Vitro takes that as Back, to the Home panel natively.
     */
    @Test fun homeAssistantsBackArrowOnTheSecurityPanelReturnsToTheHomePanelNatively() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "security").performClick()
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/security?historyBack=1")
        idle()
        assertFallback(page, fp)
        // HA's page going to a view of the Home panel (an area) is no way back: it stays HA's page.
        fb.fallbackOpen().host.onLocationChange("$base/home/areas-lounge?historyBack=1")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals("$base/home/areas-lounge?historyBack=1", host.locations.last())
        // HA's arrow there goes back within HA's page (it has history now), to the Security panel: still HA's page.
        fb.fallbackOpen().host.onLocationChange("$base/security?historyBack=1")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        val readies = host.messages("ready").size
        fb.fallbackOpen().host.onLocationChange("$base/home")
        awaitMain("the Home panel") { host.messages("ready").size > readies }
        assertNative(page, fp)
        assertEquals("$base/home/overview", host.locations.last())
        assertEquals("HA's page isn't opened again", listOf("$base/security?historyBack=1"), fp.loads.toList())
        assertFalse("the Security panel is no step back", page.canGoBack)
    }

    /**
     * The same arrow when the user's default panel isn't `home` (`getDefaultPanelUrlPath`: their own or the system's
     * `default_panel`): HA sends `/` to that dashboard, here one Vitro draws. Still Back, to the Home panel the Light
     * panel came from, not that dashboard; and the Security panel is no step back after it.
     */
    @Test fun homeAssistantsBackArrowReturnsToTheHomePanelWhateverTheDefaultPanel() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "security").performClick()
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        val readies = host.messages("ready").size
        val asked = server.commands("lovelace/config").count { it.optString("url_path") == "wall-test" }
        fb.fallbackOpen().host.onLocationChange("$base/")
        fb.fallbackOpen().host.onLocationChange("$base/wall-test")
        awaitMain("the Home panel") { host.messages("ready").size > readies }
        Thread.sleep(150)
        idle()
        assertNative(page, fp)
        assertEquals("$base/home/overview", host.locations.last())
        assertEquals("overview", vitroView(page).let { it.dashboard!!.views[it.currentViewIndex].path })
        assertEquals("the default dashboard isn't opened", asked, server.commands("lovelace/config").count { it.optString("url_path") == "wall-test" })
        assertFalse("the Security panel is no step back", page.canGoBack)
    }

    /** Once HA's page has moved on from the page Vitro opened (an area), going to a dashboard is HA's own move, not its arrow. */
    @Test fun homeAssistantsOwnMoveAfterLeavingTheSecurityPanelIsNoBack() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "security").performClick()
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home/areas-lounge?historyBack=1")
        fb.fallbackOpen().host.onLocationChange("$base/home")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals("$base/home", host.locations.last())
    }

    /** A dashboard root with HA's More Info dialog over it is HA's page open on something, not where its arrow lands. */
    @Test fun aDialogOverADashboardRootIsNoBack() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "security").performClick()
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home?more-info-entity-id=light.lounge_lamp")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals("$base/home?more-info-entity-id=light.lounge_lamp", host.locations.last())
    }

    /**
     * HA's arrow queues Back, but HA's page moves on (a page that isn't a root) before it runs: the newer location wins,
     * and Back is dropped. HA's router finishing the arrow's own move (`/`, then the default panel) doesn't drop it.
     */
    @Test fun aLocationAfterTheArrowBeforeItsBackRunsDropsTheBack() {
        unreadableSecurity()
        val fb = RecordingEngine()
        val page = homePanel(fb)
        summaryTile(page, "security").performClick()
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home")
        fb.fallbackOpen().host.onLocationChange("$base/config/dashboard")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals("$base/config/dashboard", host.locations.last())
        assertEquals("HA's page isn't reopened", listOf("$base/security?historyBack=1"), fp.loads.toList())
    }

    /** Started on `/security?historyBack=1` with nothing Vitro drew before it: HA's arrow is HA's to follow, in its page. */
    @Test fun homeAssistantsBackArrowWithNothingToGoBackToStaysHomeAssistants() {
        unreadableSecurity()
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = "$base/security?historyBack=1")))
        page.load("$base/security?historyBack=1")
        awaitMain("HA's Security panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals("$base/home", host.locations.last())
    }

    /** An unlisted strategy panel (not in HA's get_panels for this user) stays in HA's frontend without looping. */
    @Test fun anUnlistedLightPanelStaysOnHomeAssistantsPageWithoutLooping() {
        server.otherPanels = summaryPanels - "light"
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = "$base/light")))
        page.load("$base/light")
        awaitMain("HA's Light panel") { fb.opens.any { it.background == Color.BLACK } && fb.fallbackPage().loads.isNotEmpty() }
        assertFallback(page, fb.fallbackPage())
        assertEquals(listOf("$base/light"), fb.fallbackPage().loads.toList())
        assertTrue("never a view of its own", vitroView(page).dashboard == null)
        fb.fallbackOpen().host.onLocationChange("$base/light")
        Thread.sleep(150)
        idle()
        assertFallback(page, fb.fallbackPage())
        assertEquals(listOf("$base/light"), fb.fallbackPage().loads.toList())
        assertTrue("never a view of its own", vitroView(page).dashboard == null)
    }

    @Test fun bareEnergyDeepLinksToHiddenOrMissingTabsLandOnFirstTabAndGoBackCleanly() {
        gridMeter()
        server.energyPrefs = JSONObject("""{
            "energy_sources":[
                {"type":"grid","stat_energy_from":"sensor.import"},
                {"type":"gas","stat_energy_from":"sensor.gas_meter"},
                {"type":"water","stat_energy_from":"sensor.water_meter"}
            ],
            "device_consumption":[],"device_consumption_gas":[],"device_consumption_water":[]
        }""")
        server.systemData["energy"] = JSONObject("""{
            "hidden_cards":["gas.energy-gas-graph","gas.energy-sources-table","gas.gas-sankey"]
        }""")
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)

        // Hidden tab deep link from Home lands on the first visible tab and Back returns to Home in one press.
        page.load("$base/energy/gas")
        awaitMain("hidden gas tab falls back to overview") { host.locations.last() == "$base/energy/overview" }
        assertEquals(listOf("overview", "electricity", "water"), view.dashboard!!.views.map { it.path })
        assertFalse(view.header.hasBackArrow)
        page.goBack()
        awaitMain("single Back returns to Home") { host.locations.last() == "$base/home/overview" }

        // Missing tab deep link from Water falls back to overview; Back walks Water -> Home without /energy/missing.
        page.load("$base/energy/water")
        awaitMain("Water deep link") { host.locations.last() == "$base/energy/water" }
        page.load("$base/energy/missing")
        awaitMain("missing tab falls back to overview") { host.locations.last() == "$base/energy/overview" }
        // Opening a missing tab while already on overview leaves no duplicate Back step.
        page.load("$base/energy/still-missing")
        idle()
        assertEquals("$base/energy/overview", host.locations.last())
        page.goBack()
        awaitMain("Back returns to Water") { host.locations.last() == "$base/energy/water" }
        page.goBack()
        awaitMain("Back returns to Home") { host.locations.last() == "$base/home/overview" }

        // Hidden tab with ?historyBack preserves query and its Back arrow returns to Home.
        page.load("$base/energy/gas?historyBack=1&backPath=/home")
        awaitMain("hidden tab keeps historyBack query") { host.locations.last() == "$base/energy/overview?historyBack=1&backPath=/home" }
        assertTrue(view.header.hasBackArrow)
        view.header.navigationView!!.performClick()
        awaitMain("arrow returns to Home") { host.locations.last() == "$base/home/overview" }
        assertTrue(fb.opens.isEmpty())

        // Cold bare missing-tab deep link has no Back target.
        val cold = page(engine(RecordingEngine()))
        cold.load("$base/energy/missing")
        awaitMain("cold bare missing tab lands on overview") { vitroView(cold).dashboard != null && host.locations.last() == "$base/energy/overview" }
        assertFalse(vitroView(cold).header.hasBackArrow)
        assertFalse(cold.canGoBack)
    }

    @Test fun bareEnergyAdminEditAndNonAdminMenus() {
        gridMeter()
        server.haConfig.put("components", org.json.JSONArray().put("energy").put("conversation"))
        server.otherPanels = summaryPanels
        server.energyPrefs = JSONObject("""{
            "energy_sources":[
                {"type":"gas","stat_energy_from":"sensor.gas_meter"},
                {"type":"water","stat_energy_from":"sensor.water_meter"}
            ],
            "device_consumption":[],"device_consumption_gas":[],"device_consumption_water":[]
        }""")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy/gas")
        val view = vitroView(page)
        view.hideHeader = false
        idle()
        assertTrue(view.header.isEnergyPanel)
        assertFalse(view.header.hasBackArrow)
        assertTrue("generated Energy skips lovelace/info", server.commands("lovelace/info").isEmpty())
        val adminActions = HeaderActions.forView(view, narrow = false)
        assertEquals(
            listOf(
                HeaderAction.ADD,
                HeaderAction.SEARCH,
                HeaderAction.ASSIST,
                HeaderAction.EDIT,
            ),
            adminActions.buttons,
        )
        assertTrue(adminActions.overflow.isEmpty())
        view.header.invokeAction(HeaderAction.EDIT)
        awaitMain("Gas editor from bare Energy") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals("$base/config/energy/gas?historyBack=1", fp.loads.last())
        // HA's Back arrow in /config/energy/gas?historyBack=1 returns to bare /energy/gas natively.
        fb.fallbackOpen().host.onLocationChange("$base/")
        awaitMain("returned to bare Gas tab") { host.locations.last() == "$base/energy/gas" && view.visibility == View.VISIBLE }

        // Non-admin gets the same native tabs without Add or Edit.
        server.currentUser = wallUser
        val memberPage = page(engine(RecordingEngine()))
        memberPage.load("$base/energy/gas")
        val memberView = vitroView(memberPage)
        awaitMain("member Energy loaded") { memberView.dashboard != null }
        memberView.hideHeader = false
        idle()
        assertEquals(listOf("overview", "gas", "water"), memberView.dashboard!!.views.map { it.path })
        val memberActions = HeaderActions.forView(memberView, narrow = false)
        assertEquals(
            listOf(
                HeaderAction.SEARCH,
                HeaderAction.ASSIST,
            ),
            memberActions.buttons,
        )
        assertTrue(memberActions.overflow.isEmpty())
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-mdpi")
    fun bareEnergyDockedSidebarHidesMenuToggleAndNarrowDrawerShowsIt() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        dev.glassworks.web.HaPageStorage.of(activity).put(base, JSONObject().put("dockedSidebar", "\"docked\"").toString())
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/energy")
        val view = vitroView(page)
        view.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
        fun layout(width: Int, height: Int) {
            val exact = View.MeasureSpec.EXACTLY
            view.measure(View.MeasureSpec.makeMeasureSpec(width, exact), View.MeasureSpec.makeMeasureSpec(height, exact))
            view.layout(0, 0, width, height)
        }
        layout(1080, 720)
        assertTrue("wide bare Energy docks the sidebar", view.sidebar.docked)
        assertTrue(view.header.dockedSidebarRendered)
        assertEquals("docked sidebar hides the menu button", View.GONE, view.header.navigationView?.visibility)

        // Switching to ?historyBack keeps the Back arrow visible even with the sidebar docked.
        page.load("$base/energy?historyBack=1&backPath=/home")
        awaitMain("historyBack Energy") { host.locations.last() == "$base/energy/electricity?historyBack=1&backPath=/home" }
        layout(1080, 720)
        assertEquals(View.VISIBLE, view.header.navigationView?.visibility)
        assertEquals("Back", view.header.navigationView?.contentDescription)

        // Narrow width shows the menu button and opens the modal drawer; Back closes the drawer first.
        page.load("$base/energy")
        awaitMain("bare Energy again") { host.locations.last() == "$base/energy/electricity" }
        layout(480, 800)
        assertFalse(view.sidebar.docked)
        assertEquals(View.VISIBLE, view.header.navigationView?.visibility)
        (view.header.navigationView as ViewGroup).getChildAt(0).performClick()
        layout(480, 800)
        assertTrue(view.sidebar.open)
        page.goBack()
        assertFalse("first Back closes the drawer", view.sidebar.open)
        assertEquals("$base/energy/electricity", host.locations.last())
    }

    /** Bare /light, /climate, /maintenance, /security (member), and /energy (2026.12) open natively with their menu toggle. */
    @Test fun bareStrategyPanelsOpenNativelyWithSidebarToggleAndKeepUrls() {
        gridMeter()
        server.currentUser = wallUser
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels + ("home" to "home"))
        val view = vitroView(page)
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":false,"hideSidebar":false}}"""))
        idle()
        for (panel in listOf("light", "climate", "maintenance", "security")) {
            val readies = host.messages("ready").size
            page.load("/$panel")
            awaitMain("native /$panel") { host.messages("ready").size > readies }
            assertEquals("$base/$panel", host.locations.last())
            val bar = all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
            assertEquals(View.GONE, bar.backButton.visibility)
            assertEquals(View.VISIBLE, bar.sidebarToggle?.visibility)
            assertTrue("can return to previous page", page.canGoBack)
        }
        val energyReady = host.messages("ready").size
        page.load("/energy/electricity?foo=bar")
        awaitMain("native /energy/electricity?foo=bar") { host.messages("ready").size > energyReady }
        assertEquals("$base/energy/electricity?foo=bar", host.locations.last())
        assertFalse(view.header.hasBackArrow)
        assertTrue(view.header.navigationView is dev.glassworks.engine.vitro.ui.SidebarToggle)
        page.load("/energy/unknown?foo=baz")
        awaitMain("unknown energy tab keeps search") { host.locations.last() == "$base/energy/electricity?foo=baz" }
        assertFalse(view.header.hasBackArrow)
        assertTrue(fb.opens.isEmpty())
    }

    /** Switching between bare and ?historyBack=1 updates the toolbar navigation in place for single-view and Energy panels. */
    @Test fun strategyPanelsSwitchBetweenBareAndHistoryBackInPlace() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/light")
        val view = vitroView(page)
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":false,"hideSidebar":false}}"""))
        idle()
        assertFalse("cold bare /light has no back target", page.canGoBack)
        val bar = all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
        assertEquals(View.GONE, bar.backButton.visibility)
        assertEquals(View.VISIBLE, bar.sidebarToggle?.visibility)

        page.load("$base/light?historyBack=1")
        awaitMain("light switches to back arrow") { host.locations.last() == "$base/light?historyBack=1" }
        assertEquals(View.VISIBLE, bar.backButton.visibility)
        assertEquals(View.GONE, bar.sidebarToggle?.visibility)
        assertTrue(page.canGoBack)
        bar.backButton.performClick()
        awaitMain("back arrow returns to bare /light") { host.locations.last() == "$base/light" }
        assertEquals(View.GONE, bar.backButton.visibility)
        assertEquals(View.VISIBLE, bar.sidebarToggle?.visibility)
        assertFalse(page.canGoBack)

        val energyReady = host.messages("ready").size
        page.load("$base/energy")
        awaitMain("bare /energy") { host.messages("ready").size > energyReady }
        assertEquals("$base/energy/electricity", host.locations.last())
        assertFalse(view.header.hasBackArrow)
        assertTrue(view.header.navigationView is dev.glassworks.engine.vitro.ui.SidebarToggle)

        page.load("$base/energy?historyBack=1&backPath=/home")
        awaitMain("energy with historyBack") { host.locations.last() == "$base/energy/electricity?historyBack=1&backPath=/home" }
        assertTrue(view.header.hasBackArrow)
        assertEquals("Back", view.header.navigationView?.contentDescription)

        page.load("$base/energy")
        awaitMain("back to bare energy") { host.locations.last() == "$base/energy/electricity" }
        assertFalse(view.header.hasBackArrow)
        assertTrue(view.header.navigationView is dev.glassworks.engine.vitro.ui.SidebarToggle)
        assertTrue(fb.opens.isEmpty())
    }

    /** Full kiosk (header & sidebar hidden): title only on cold start, Back arrow when opened from another page (#1001, #4870). */
    @Test fun kioskHidesSidebarToggleOnBareStrategyPanelsAndKeepsBackArrow() {
        gridMeter()
        server.otherPanels = summaryPanels + ("home" to "home")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/light")
        val view = vitroView(page)
        // Cold start in full kiosk (default hideHeader = true, hideSidebar = true): no history -> title only.
        val bar = all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
        assertEquals(View.GONE, bar.backButton.visibility)
        assertEquals(View.GONE, bar.sidebarToggle?.visibility)

        // Turning chrome on without changing the URL reveals the menu toggle immediately.
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":false,"hideSidebar":false}}"""))
        idle()
        assertEquals(View.VISIBLE, bar.sidebarToggle?.visibility)
        page.post(JSONObject("""{"type":"config","config":{"hideHeader":true,"hideSidebar":true}}"""))
        idle()
        assertEquals(View.GONE, bar.sidebarToggle?.visibility)

        // Cold start bare /energy in full kiosk keeps its header with no dead menu button (and no actions).
        val energyCold = host.messages("ready").size
        page.loadHome("$base/energy")
        awaitMain("kiosk cold bare energy") { host.messages("ready").size > energyCold }
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 720)
        assertTrue("bare Energy keeps its header in kiosk", view.header.isShown)
        assertEquals("no dead menu button on cold start", View.GONE, view.header.navigationView?.visibility)

        // Opened from another page in full kiosk: both bare /light and bare /energy show a Back arrow returning via pageBack.
        val homeReady = host.messages("ready").size
        page.loadHome("$base/home")
        awaitMain("Home panel") { host.messages("ready").size > homeReady }

        val lightFromHome = host.messages("ready").size
        page.load("$base/light")
        awaitMain("bare /light from Home") { host.messages("ready").size > lightFromHome }
        val lightBar = all(view).filterIsInstance<dev.glassworks.engine.vitro.ui.SubviewToolbar>().single { it.isShown }
        assertEquals("way out in full kiosk", View.VISIBLE, lightBar.backButton.visibility)
        assertEquals(View.GONE, lightBar.sidebarToggle?.visibility)
        val backFromLight = host.messages("ready").size
        lightBar.backButton.performClick()
        awaitMain("Back arrow returns from bare /light to Home") { host.messages("ready").size > backFromLight }
        assertEquals("$base/home/overview", host.locations.last())

        val energyFromHome = host.messages("ready").size
        page.load("$base/energy")
        awaitMain("bare /energy from Home") { host.messages("ready").size > energyFromHome }
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 720)
        assertTrue(view.header.isShown)
        assertEquals(View.VISIBLE, view.header.navigationView?.visibility)
        assertEquals("Back", view.header.navigationView?.contentDescription)
        val backFromEnergy = host.messages("ready").size
        view.header.navigationView!!.performClick()
        awaitMain("Back arrow returns from bare /energy to Home") { host.messages("ready").size > backFromEnergy }
        assertEquals("$base/home/overview", host.locations.last())
        assertTrue(fb.opens.isEmpty())
    }

    /** Reconnecting while Home Assistant is still starting (light not yet listed) keeps an open native panel and waits for panels. */
    @Test fun reconnectingWhileHomeAssistantStartsKeepsOpenLightPanelNative() {
        server.otherPanels = summaryPanels
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/light")
        val view = vitroView(page)
        assertEquals("$base/light", host.locations.last())
        assertTrue(fb.opens.isEmpty())

        // Home Assistant restarts and reconnects while still starting without listing `light` yet.
        server.haConfig.put("state", "NOT_RUNNING")
        server.otherPanels = emptyMap()
        val before = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("reconnected while starting", tick = { after(50) }) { server.connectUrls.size > before }
        repeat(10) { Thread.sleep(20); after(50) }
        assertTrue("stays native while HA is starting", fb.opens.isEmpty())
        assertEquals(View.VISIBLE, view.visibility)

        // Home Assistant finishes starting and lists `light` again.
        server.otherPanels = summaryPanels
        server.haConfig.put("state", "RUNNING")
        server.pushPanelsUpdated()
        server.eventSubscriptionId("core_config_updated")?.let {
            server.pushEvent(it, JSONObject().put("event_type", "core_config_updated"))
        }
        repeat(10) { Thread.sleep(20); after(50) }
        assertTrue("never handed off to HA", fb.opens.isEmpty())
        assertEquals("$base/light", host.locations.last())
    }

    /** What's on the page meanwhile says what Home Assistant says of it, as its own page does. */
    @Test fun aLampUnavailableWhileHomeAssistantStartsSaysSoOnTheOpenLightsPage() {
        fun lamp(state: String) = JSONObject().put("light.lounge_lamp", JSONObject().put("s", state).put("a", JSONObject().put("friendly_name", "Lounge lamp")))
        server.otherPanels = summaryPanels
        server.initialEntities = lamp("on")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/light")
        val view = vitroView(page)
        fun tiles() = all(view).filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().filter { it.isShown }
        fun words() = all(view).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }
        awaitMain("the lamp") { tiles().size == 1 }
        server.haConfig.put("state", "NOT_RUNNING")
        server.initialEntities = lamp("unavailable")
        val before = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("back while it starts", tick = { after(50) }) { server.connectUrls.size > before }
        awaitMain("unavailable: ${words()}") { after(50); words().any { "navailable" in it } }
        val tile = tiles().single()
        server.initialEntities = lamp("off")
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        repeat(10) { Thread.sleep(20); after(50) }
        assertTrue("the same page, not a new one", tiles().single() === tile)
        assertTrue(fb.opens.isEmpty())
    }

    @Test fun emptyLightsIsReadyForThePanelAndHeaderReaders() {
        server.initialEntities = JSONObject()
        server.otherPanels = mapOf("light" to "light")
        val page = readyPage(RecordingEngine(), "$base/light")
        val view = vitroView(page)
        val exact = View.MeasureSpec.EXACTLY
        view.measure(View.MeasureSpec.makeMeasureSpec(1080, exact), View.MeasureSpec.makeMeasureSpec(1920, exact))
        view.layout(0, 0, 1080, 1920)
        assertTrue(dev.glassworks.engine.vitro.device.VitroDump.slots(view).isEmpty())
        for (chrome in listOf(false, true)) {
            val dump = dev.glassworks.engine.vitro.device.VitroDump.dump(view, view.dp, panel = true, chrome = chrome)
            assertEquals("chrome=$chrome", 0, dump.getInt(if (chrome) "chromePending" else "panelPending"))
        }
    }

    /** Guard for existing behavior. Older Energy and unlisted panels stay in Home Assistant without looping. */
    @Test fun olderReleaseEnergyAndUnlistedBareStrategyPanelsStayInHomeAssistant() {
        gridMeter()
        server.haConfig.put("version", "2026.11.3")
        server.otherPanels = summaryPanels - "climate" - "energy"
        val fb = RecordingEngine()
        val page = homePanel(fb, summaryPanels - "climate")
        for (path in listOf("/energy", "/climate")) {
            val loads = fb.opens.size.let { if (it == 0) 0 else fb.fallbackPage().loads.size }
            page.load(path)
            awaitMain("$path stays in HA") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.size > loads }
            assertEquals("$base$path", fb.fallbackPage().loads.last())
            assertFallback(page, fb.fallbackPage())
            fb.fallbackOpen().host.onLocationChange("$base$path")
            after(200)
            assertFallback(page, fb.fallbackPage())
            val readies = host.messages("ready").size
            page.goBack()
            awaitMain("back to Home from $path") { host.messages("ready").size > readies }
            assertNative(page, fb.fallbackPage())
        }
    }

    /**
     * #1858 review: a panel set to Overview (no config, no `lovelace` dashboard) while Home Assistant is in recovery mode:
     * the Home panel's view is HA's frontend's. Overview is that page, so Back has nowhere to go; pressing it fetches
     * nothing (it fetched Overview, went to the Home panel and opened the same page again, every time). Home still works.
     */
    @Test fun overviewSentToAHomePanelHomeAssistantsFrontendDrawsIsNoBackTarget() {
        server.haConfig = JSONObject(server.haConfig.toString()).put("recovery_mode", true)
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = overview)))
        page.load(overview)
        awaitMain("the Home panel in HA's frontend") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertTrue(fp.loads.toString(), fp.loads.all { it.startsWith("$base/home") })
        assertFalse("Overview is the page on screen", page.canGoBack)
        val asked = overviewRequests()
        val loads = fp.loads.size
        page.goBack()
        Thread.sleep(200)
        idle()
        assertEquals("Back fetches nothing", asked, overviewRequests())
        assertEquals("and opens nothing", loads, fp.loads.size)
        page.loadHome(overview)
        awaitMain("Home fetches Overview") { overviewRequests() > asked }
    }

    /**
     * The same, for a view rather than a page: a panel set to a dashboard whose first view HA's frontend draws (a map).
     * Back to the dashboard would open that view in HA's frontend again, so it's no Back target (#1858 review).
     */
    @Test fun theDashboardWhoseFirstViewIsOnScreenInHomeAssistantsFrontendIsNoBackTarget() {
        server.dashboardConfig = JSONObject("""{"views": [{"title": "Map", "path": "map", "cards": [{"type": "map", "entities": ["light.lounge_lamp"]}]},
            {"title": "Living", "path": "living", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""")
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = "$base/wall-test")))
        page.load("$base/wall-test")
        awaitMain("its first view in HA's frontend") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertEquals(listOf("$base/wall-test/map"), fp.loads.toList())
        assertFalse("the dashboard is the view on screen", page.canGoBack)
        val asked = server.commands("lovelace/config").size
        page.goBack()
        Thread.sleep(200)
        idle()
        assertEquals("Back fetches nothing", asked, server.commands("lovelace/config").size)
        assertEquals("and opens nothing", 1, fp.loads.size)
    }

    /** Any other dashboard with no saved config is HA's default view, which Vitro draws: no Home panel for it. */
    @Test fun anotherDashboardWithNoConfigIsHomeAssistantsDefaultViewNatively() {
        server.missingDashboards = setOf("lovelace", "wall-test")
        val fb = RecordingEngine()
        val page = readyPage(fb, "$base/wall-test")
        assertTrue("never HA's page", fb.opens.none { it.background == Color.BLACK })
        assertEquals("sections", vitroView(page).dashboard!!.views.single().type)
        assertEquals("not the Home panel", 0, server.commands("frontend/get_system_data").size)
    }

    // ---- HA's Home panel and Back to the panel's dashboard (the lululemon Mirror, 2026-11-28) ----

    /** `lovelace/config` requests for the default dashboard (no `url_path`): Overview's. */
    private fun overviewRequests() = server.received.count { it.optString("type") == "lovelace/config" && !it.has("url_path") }

    /**
     * HA's router replaces a route the user has no panel for (or any, before its panels arrive) with its default panel,
     * `/home?<query>` in 2026.11: HA's Home panel, not Overview. Vitro draws that panel itself since #1855, but this
     * stays HA's page: HA's page reports where it went, not whether it replaced the route. Handed back, the page HA's
     * router replaced would be a step in Vitro's history, and Back would open it, HA's router send it to `/home`, and
     * the hand-back bring it back again: a loop. Vitro neither asks for Overview's config nor hands the page back; Back
     * goes to the panel's dashboard, natively, and stays there.
     */
    @Test fun homeAssistantsHomePanelStaysInTheFallback() {
        val fb = RecordingEngine(lockedDown = true)
        val page = readyPage(fb)
        page.load("$base/config/dashboard")
        idle()
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home?external_auth=1")
        Thread.sleep(150)
        idle()
        assertFallback(page, fp)
        assertEquals(listOf("$base/config/dashboard"), fp.loads.toList())
        assertEquals(0, overviewRequests())
        assertEquals("$base/home?external_auth=1", host.locations.last())
        val readies = host.messages("ready").size
        page.goBack()
        awaitMain("the panel's dashboard") { host.messages("ready").size > readies }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        assertEquals("HA's page isn't opened again", listOf("$base/config/dashboard"), fp.loads.toList())
        assertFalse(page.canGoBack)
    }

    /**
     * The Mirror's steps: `open /config/dashboard` (HA's router sent it to `/home`), `open /history`, Back. Back goes to
     * the panel's dashboard, not HA's Home panel, Overview or the page before.
     */
    @Test fun backFromFallbackPagesGoesToThePanelsDashboard() {
        val fb = RecordingEngine(lockedDown = true)
        val page = readyPage(fb)
        page.load("/config/dashboard")
        idle()
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home?external_auth=1")
        idle()
        page.load("/todo")
        idle()
        assertFallback(page, fp)
        assertEquals(listOf("$base/config/dashboard", "$base/todo"), fp.loads.toList())

        val before = host.messages("ready").size
        page.goBack()
        awaitMain("the panel's dashboard") { host.messages("ready").size > before }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        assertEquals("HA's pages are no steps back", listOf("$base/config/dashboard", "$base/todo"), fp.loads.toList())
        assertEquals(0, overviewRequests())
        assertFalse(page.canGoBack)
    }

    /** Fallback pages in a row are one step: Back from the last returns to the view before them, the native one. */
    @Test fun backSkipsTheFallbackPagesBetweenItAndTheViewBefore() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load(wall)
        idle()
        page.load("$base/logbook?area_id=kitchen")
        idle()
        page.load(webDash)
        awaitMain("no config in the fallback") { fb.fallbackPage().loads.size == 2 }
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(1, vitroView(page).currentViewIndex)
        assertEquals(wall, host.locations.last())
        assertEquals(3, fp.loads.size)
    }

    /**
     * A panel set to a dashboard HA has no config for (an auto-generated one): HA's frontend draws it, and Back from
     * another page still goes there, never stranding the panel on that page. On it, Back has nowhere else to go.
     */
    @Test fun backReturnsToAConfiguredDashboardHomeAssistantsFrontendDraws() {
        val configured = "$webDash/0"
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = configured)))
        page.load(configured)
        awaitMain("the dashboard in the fallback") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.isNotEmpty() }
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertEquals(listOf(configured, "$base/todo"), fp.loads.toList())

        assertTrue(page.canGoBack)
        page.goBack()
        awaitMain("back on the dashboard") { fp.loads.size == 3 }
        assertEquals(configured, fp.loads.last())
        assertFallback(page, fp)
        assertFalse("nowhere else to go", page.canGoBack)
    }

    @Test fun idleReturnFromANativeViewOpensTheFirstViewAndClearsBackHistory() {
        val dashboard = "$base/wall-test"
        val page = readyPage(RecordingEngine(), dashboard)
        val first = host.locations.last()
        assertEquals(living, first)
        page.load(wall)
        awaitMain("the second view") { host.locations.last() == wall }
        assertTrue(FrontendUrls.shouldReturnOnIdle(host.locations.last(), dashboard, first))

        page.loadHome("$dashboard?external_auth=1")
        awaitMain("the starting view") { host.locations.last() == living }
        assertEquals(0, vitroView(page).currentViewIndex)
        assertFalse(FrontendUrls.shouldReturnOnIdle(host.locations.last(), dashboard, first))
        assertFalse(page.canGoBack)
    }

    /**
     * Home (the core's loadHome) is a new start: Back on the dashboard after it doesn't reopen the page Home left, nor
     * the one HA's router sent to its Home panel before it (#1006 review).
     */
    @Test fun homeThenBackStaysOnTheDashboard() {
        val fb = RecordingEngine(lockedDown = true)
        val page = readyPage(fb)
        page.load("/config/dashboard")
        idle()
        val fp = fb.fallbackPage()
        fb.fallbackOpen().host.onLocationChange("$base/home?external_auth=1")
        idle()
        page.load("/todo")
        idle()

        val before = host.messages("ready").size
        page.loadHome("$living?external_auth=1")
        awaitMain("the dashboard") { host.messages("ready").size > before }
        assertNative(page, fp)
        assertFalse("Home is a new start", page.canGoBack)
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(listOf("$base/config/dashboard", "$base/todo"), fp.loads.toList())
    }

    /**
     * A dashboard on a host java.net.URI reads none from (`home_assistant`): HA's frontend draws it. On it, Back has
     * nowhere to go and loads nothing (it reloaded the dashboard on every press); from another page, Back returns to it.
     */
    @Test fun backOnADashboardVitroCantReachLoadsNothingAndReturnsToItFromElsewhere() {
        val dash = "http://home_assistant:8123/dashboard-wall/0"
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = dash)))
        page.load(dash)
        idle()
        val fp = fb.fallbackPage()
        assertEquals(listOf(dash), fp.loads.toList())
        assertFalse(page.canGoBack)
        page.goBack()
        idle()
        assertEquals("no reload", listOf(dash), fp.loads.toList())

        page.load("/todo")
        idle()
        assertEquals("http://home_assistant:8123/todo", fp.loads.last())
        assertTrue(page.canGoBack)
        page.goBack()
        idle()
        assertEquals(dash, fp.loads.last())
        assertFalse("canGoBack agrees with goBack", page.canGoBack)
        page.goBack()
        idle()
        assertEquals(3, fp.loads.size)
    }

    // ---- Admin-only dashboards (#887) ----

    private val wallUser = org.json.JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")

    /**
     * A user who isn't an administrator opening an admin-only dashboard (a link, a navigate action, Manage's URL): HA's
     * frontend has no panel for it. With neither Home nor a configured Overview, give the browser the root
     * so it can route to the user's default without requesting an inaccessible URL.
     */
    @Test fun anAdminOnlyDashboardGoesToHomeAssistantsFrontendForAUserWhoIsntAnAdministrator() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = readyPage(fb)
        val before = host.messages("ready").size
        page.load("$base/admin-only/secret")
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertEquals(listOf("$base/"), fp.loads.toList())
        // Nothing of it was drawn: the native view still holds the dashboard before it.
        assertEquals(listOf("Living", "Wall"), vitroView(page).dashboard!!.views.map { it.title })
        assertEquals(before, host.messages("ready").size)

        // HA's frontend went to the user's default panel, a dashboard Vitro draws: the page is native again.
        fb.fallbackOpen().host.onLocationChange(living)
        awaitMain("native") { host.messages("ready").size > before }
        assertNative(page, fp)

        // Reload and Back never return to the refused dashboard.
        page.load("$base/todo")
        idle()
        page.reload()
        idle()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    @Test fun restartingAfterARefusedLinkOpensTheRootAndNeverAsksForTheLinkAgain() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = page(engine(fb))
        val refused = "$base/admin-only/secret"
        page.load(refused)
        awaitMain("the root") { fb.opens.isNotEmpty() && fb.fallbackPage().loads.contains("$base/") }
        val before = host.pageStarts.size
        page.restart()
        awaitMain("restarted") { host.pageStarts.size > before }
        assertFalse(host.pageStarts.drop(before).contains(refused))
    }

    /** HA makes the dashboard on screen admin only (`frontend/update_panel`): it goes, on the same connection. */
    @Test fun aDashboardMadeAdminOnlyWhileOnScreenGoesToHomeAssistantsFrontend() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = readyPage(fb)
        awaitMain("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        awaitMain("fallback") { after(500); fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertEquals(listOf("$base/"), fp.loads.toList())
        assertEquals("no reconnect", 1, server.connectUrls.size)
    }

    /** Revoked while HA's frontend showed another page: Back to the dashboard from Vitro's cache is refused too. */
    @Test fun aDashboardRevokedWhileTheFallbackShowedIsRefusedOnTheWayBack() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = readyPage(fb)
        awaitMain("panels_updated subscribed") { server.eventSubscriptionId("panels_updated") != null }
        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        awaitMain("panels asked again") { server.commands("get_panels").size == 2 }
        // Back: the native view in Vitro's cache, then refused, and HA's frontend takes the root.
        page.goBack()
        awaitMain("handed to HA's frontend") { after(500); fp.loads.contains("$base/") }
        assertFallback(page, fp)
        assertEquals(listOf("$base/todo", "$base/"), fp.loads.toList())
    }

    @Test fun startedOnAnAdminOnlyDashboardAUserWhoIsntAnAdministratorGetsHomeAssistantsPage() {
        server.currentUser = wallUser
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = "$base/admin-only")))
        page.load("$base/admin-only")
        awaitMain("fallback") { fb.opens.isNotEmpty() }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertTrue("nothing native drawn", vitroView(page).dashboard == null)
        assertTrue("no ready from Vitro", host.messages("ready").isEmpty())
    }

    @Test fun anAdministratorGetsTheAdminOnlyDashboardNatively() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$base/admin-only")
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        assertTrue("never the fallback", fb.opens.none { it.background == Color.BLACK })
        assertNotNull(vitroView(page).dashboard)
    }

    /** The panel's Dashboard select lists what HA's frontend lists for the user, as the web engine reports it. */
    @Test fun theDashboardListLeavesOutAdminOnlyDashboardsForAUserWhoIsntAnAdministrator() {
        server.currentUser = wallUser
        readyPage(RecordingEngine())
        awaitMain("dashboards") { host.messages("dashboards").isNotEmpty() }
        val list = org.json.JSONArray(host.messages("dashboards").single().getString("json"))
        assertEquals("no admin-only", listOf("wall-test", "web-test"), (0 until list.length()).map { list.getJSONObject(it).getString("url_path") })
    }

    // ---- No half-native states ----

    @Test fun aContentProcessLostBehindTheNativeViewRestartsOnlyTheHiddenPage() {
        // A5: the native dashboard doesn't run in Gecko. A content process lost while the fallback page hides behind it
        // restarts that page alone, not the activity's page (which would close the native connection and draw again).
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        page.goBack()
        idle()
        assertNative(page, fp)
        val restarts = fp.restarts
        val connections = server.connectUrls.size
        fpHost.onContentGone(killed = true)
        idle()
        assertTrue("the activity isn't told: ${host.contentGone}", host.contentGone.isEmpty())
        assertEquals("the hidden page starts over", restarts + 1, fp.restarts)
        assertNative(page, fp)
        Thread.sleep(200)
        idle()
        assertEquals("the native dashboard keeps its connection", connections, server.connectUrls.size)

        // In front, it's the page the user sees: the activity is told, as for any page.
        page.load("$base/todo")
        idle()
        assertFallback(page, fp)
        fpHost.onContentGone(killed = false)
        assertEquals(listOf(false), host.contentGone.toList())
    }

    @Test fun aDashboardWhoseConfigFailsToReadIsVitrosAgainOnReload() {
        // A12: an error other than config_not_found is asked again; once the retries are spent HA's frontend shows its
        // error, but only for now: Reload dashboard (or the next connection) gives it back to Vitro.
        server.configError = "private_dashboard"
        org.robolectric.shadows.ShadowLog.clear()
        val fb = RecordingEngine()
        val e = engine(fb).also { it.configRetryMs = longArrayOf(20, 20) }
        val page = page(e)
        page.load(living)
        awaitMain("fallback") { fb.opens.isNotEmpty() && fb.fallbackPage().view.visibility == View.VISIBLE }
        val fp = fb.fallbackPage()
        assertEquals("the first ask and two retries", 3, server.commands("lovelace/config").size)
        val warning = org.robolectric.shadows.ShadowLog.getLogsForTag("Glassworks.Vitro")
            .single { "didn't give the dashboard config" in it.msg }
        assertEquals("Home Assistant didn't give the dashboard config for …: other", warning.msg)
        // HA's frontend says where it is: no hand-back to a dashboard whose config just failed.
        fb.fallbackOpen().host.onLocationChange(living)
        idle()
        assertFallback(page, fp)

        server.configError = null
        page.reload()
        awaitMain("native") { host.messages("ready").isNotEmpty() }
        assertNative(page, fp)
        assertEquals("not a reload of HA's page", 0, fp.reloads)
    }

    @Test fun aPageSentToTheFallbackRightAfterAHiddenLossStartsOverFirst() {
        // The posted restart hasn't run yet when a page goes to the fallback: it restarts before it loads.
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        page.goBack()
        idle()
        val restarts = fp.restarts
        val loads = fp.loads.size
        fpHost.onContentGone(killed = true)
        page.load("$base/todo") // before the main looper runs the posted restart
        assertEquals("restarted before the load", restarts + 1, fp.restarts)
        assertEquals(loads + 1, fp.loads.size)
        idle()
        assertEquals("and not again once it shows", restarts + 1, fp.restarts)
        assertTrue(host.contentGone.isEmpty())
    }

    @Test fun aDashboardWhoseConfigFailedIsVitrosAgainOnTheNextConnection() {
        server.configError = "error"
        val fb = RecordingEngine()
        val e = engine(fb).also { it.configRetryMs = longArrayOf(20, 20) }
        val page = page(e)
        page.load(living)
        awaitMain("fallback") { fb.opens.isNotEmpty() && fb.fallbackPage().view.visibility == View.VISIBLE }
        val fp = fb.fallbackPage()
        val ha = fb.fallbackOpen().host
        val asked = ArrayList<String>()
        val doc = object : PagePort {
            override val url = living
            override val topLevel = true
            override fun post(message: JSONObject) { asked += message.optString("type") }
        }
        ha.onConnect(doc)
        server.configError = null
        server.dropConnection()
        server.awaitReconnect("the page is asked whether it can go", tick = { idle() }) { "whenIdle" in asked }
        assertFallback(page, fp) // its YAML editor or a dialog may be open: the address doesn't say (#3454)
        assertTrue(host.messages("ready").isEmpty())
        ha.onPortMessage(doc, JSONObject().put("type", "frontendIdle"))
        server.awaitReconnect("native again", tick = { idle() }) { host.messages("ready").isNotEmpty() }
        settleHandoff()
        assertNative(page, fp)
    }

    @Test fun aFailedDashboardIsntRetriedOverWhereTheUserWentInHomeAssistantsPage() {
        server.configError = "error"
        val fb = RecordingEngine()
        val e = engine(fb).also { it.configRetryMs = longArrayOf(20, 20) }
        val page = page(e)
        page.load(living)
        awaitMain("fallback") { fb.opens.isNotEmpty() && fb.fallbackPage().view.visibility == View.VISIBLE }
        val fp = fb.fallbackPage()
        // In HA's page, the user goes on to the energy dashboard.
        fb.fallbackOpen().host.onLocationChange("$base/todo")
        server.configError = null
        val connections = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("reconnected", tick = { idle() }) {
            server.connectUrls.size > connections && server.received.count { it.optString("type") == "auth" } > connections
        }
        repeat(10) { Thread.sleep(20); idle() }
        assertFallback(page, fp)
        assertTrue("no ready: the energy page stays", host.messages("ready").isEmpty())
    }

    @Test fun aFailedDashboardOpenInHomeAssistantsEditorIsntReloadedOnReconnect() {
        server.configError = "error"
        val fb = RecordingEngine()
        val e = engine(fb).also { it.configRetryMs = longArrayOf(20, 20) }
        val page = page(e)
        page.load(living)
        awaitMain("fallback") { fb.opens.isNotEmpty() && fb.fallbackPage().view.visibility == View.VISIBLE }
        val fp = fb.fallbackPage()
        // In HA's page, the user opens the failed dashboard's editor: a reload would drop their unsaved edits.
        fb.fallbackOpen().host.onLocationChange("$living?edit=1")
        val loads = fp.loads.size
        server.configError = null
        val connections = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("reconnected", tick = { idle() }) {
            server.connectUrls.size > connections && server.received.count { it.optString("type") == "auth" } > connections
        }
        repeat(10) { Thread.sleep(20); idle() }
        assertFallback(page, fp)
        assertEquals("the editor's page isn't loaded again", loads, fp.loads.size)
        assertTrue("no ready: the editor stays", host.messages("ready").isEmpty())
    }

    @Test fun backFromADialogThenASidebarTapToItsViewKeepsTheWayBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        vitroView(page).openMoreInfo("person.alex")
        idle()
        val fp = fb.fallbackPage()
        page.goBack()
        idle()
        assertNative(page, fp)
        // Later: another HA page, then HA's sidebar back to the view the dialog once opened over.
        page.load("$base/todo")
        idle()
        val fpHost = fb.fallbackOpen().host
        fpHost.onLocationChange("$base/todo")
        fpHost.onLocationChange(living)
        idle()
        assertNative(page, fp)
        assertTrue("Back goes to the energy page, not lost as a closed dialog's", page.canGoBack)
        page.goBack()
        idle()
        assertFallback(page, fp)
        assertEquals("$base/todo", fp.loads.last())
    }

    @Test fun aFallbackPageBehindTheNativeViewReportsNothing() {
        val fb = RecordingEngine()
        val page = readyPage(fb)
        page.load("$base/todo")
        val fpHost = fb.fallbackOpen().host
        // In front, its page reports as any page does.
        fpHost.onPageStart("$base/todo")
        assertEquals("$base/todo", host.pageStarts.last())
        page.goBack()
        idle()

        val starts = host.pageStarts.size
        val stops = host.pageStops.size
        val paints = host.firstPaints.get()
        val locations = host.locations.size
        val messages = host.portMessages.size
        fpHost.onPageStart("$base/todo")
        fpHost.onPageStop(false)
        fpHost.onFirstPaint()
        fpHost.onLocationChange("$base/todo")
        fpHost.onLocationChange(wall) // behind the native view: no hand-back either
        val port = object : PagePort {
            override val url: String? = "$base/todo"
            override val topLevel = true
            override fun post(message: JSONObject) {}
        }
        fpHost.onPortMessage(port, JSONObject().put("type", "ready"))
        idle()
        assertEquals("no loading screen", starts, host.pageStarts.size)
        assertEquals("no offline screen", stops, host.pageStops.size)
        assertEquals(paints, host.firstPaints.get())
        assertEquals(locations, host.locations.size)
        assertEquals(messages, host.portMessages.size)
        assertEquals(0, vitroView(page).currentViewIndex)

        // Loads (the panel's sign-in) and ports still go through.
        host.redirectTo = { "about:blank" }
        assertEquals("about:blank", fpHost.redirect("$base/?code=abc"))
        fpHost.onConnect(port)
        assertTrue(port in host.ports)
    }

    @Test fun islandsStayHiddenBehindTheFallbackEvenWhenRebuiltAndComeBackAfter() {
        val fb = RecordingEngine(surfaces = true)
        val page = readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        fun surfaceOf(p: RecordingPage) = (p.view as ViewGroup).getChildAt(0) as SurfaceView
        val island = fb.islandPages().single()
        val first = surfaceOf(island)

        page.load("$base/todo")
        idle()
        val fp = fb.fallbackPage()
        assertEquals(View.INVISIBLE, first.visibility)

        // A theme change rebuilds the view behind the fallback: the island keeps its page, and it stays hidden.
        vitroView(page).setUserTheme("night", true)
        idle()
        assertEquals("the same page", listOf(island), fb.islandPages())
        assertEquals("not drawn over HA's page", View.INVISIBLE, first.visibility)
        assertEquals(View.VISIBLE, fp.view.visibility)

        // The island's content process dies behind the fallback: its card opens a new page, hidden too.
        fb.opens[fb.pages.indexOf(island)].host.onContentGone(killed = true)
        awaitMain("a rebuilt island") { fb.islandPages().size > 1 }
        val rebuilt = surfaceOf(fb.islandPages().last())
        assertEquals("not drawn over HA's page", View.INVISIBLE, rebuilt.visibility)
        assertEquals(View.VISIBLE, fp.view.visibility)

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(View.VISIBLE, rebuilt.visibility)
    }

    @Test fun anIslandKeptThroughARebuildBehindTheFallbackComesBackWithTheDashboard() {
        val fb = RecordingEngine(surfaces = true)
        val page = readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        val island = fb.islandPages().single()
        val surface = (island.view as ViewGroup).getChildAt(0) as SurfaceView

        page.load("$base/todo")
        val fp = fb.fallbackPage()
        vitroView(page).setUserTheme("night", true)
        idle()
        assertEquals(View.INVISIBLE, surface.visibility)
        assertFalse("and it doesn't run", island.active)

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals("its surface shows with the dashboard", View.VISIBLE, surface.visibility)
        assertTrue(island.active)
    }

    /**
     * #1913 review (Codacy): the dashboard's picture for a hand-off is drawn with `View.draw`, which leaves an island's
     * GeckoView surface out. A dashboard showing an island would be held as a picture with blank holes where its
     * islands are, so it isn't held at all: the core shows its connecting screen, as it did before #1905, rather than a
     * dashboard with cards missing.
     */
    @Test fun aDashboardShowingAnIslandIsNotHeldAsAPictureWithHolesWhereItsIslandsAre() {
        val fb = RecordingEngine(surfaces = true)
        val page = readyPage(fb, wall)
        awaitMain("an island") { fb.islandPages().isNotEmpty() }
        val surface = (fb.islandPages().single().view as ViewGroup).getChildAt(0) as SurfaceView
        assertTrue("its surface is on screen", surface.isShown)
        assertTrue("the page has a size here", page.view.width > 0)

        page.load("$base/todo")
        idle()
        assertFallback(page, fb.fallbackPage())
        assertEquals("no picture with blank holes", null, capture(page))
    }

    @Test fun pageCanGoBackSaysWhetherBackHasSomewhereToGo() {
        val fb = RecordingEngine()
        val page = page(engine(fb, settings.copy(dashboard = null)))
        assertFalse(page.canGoBack)
        page.load("$base/todo")
        val fp = fb.fallbackPage()
        assertFalse("no history and no dashboard", page.canGoBack)
        fp.canGoBack = true
        assertTrue(page.canGoBack)
    }
}
