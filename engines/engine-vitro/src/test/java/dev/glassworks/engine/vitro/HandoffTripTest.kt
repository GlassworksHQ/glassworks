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
import android.widget.ScrollView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration

/**
 * The trip to HA's frontend and back on a whole page (#3454): what ends the wait, what a page left behind can still say,
 * and a dashboard that comes back by itself once Vitro can draw it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffTripTest {
    @get:org.junit.Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private var configured = living
    private lateinit var activity: Activity
    private val server = FakeHaServer()
    private val host = RecordingHost()
    private val fb = RecordingEngine(paints = false)
    private lateinit var engine: VitroEngine
    private lateinit var page: Page

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        server.dashboards = JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "web-test").put("title", "Web"))
        server.dashboardConfigs = mapOf("web-test" to JSONObject("""{"strategy": {"type": "areas"}}"""))
        engine = VitroEngine(
            fallback = fb, settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = configured) },
            enabled = { true }, tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
        )
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        page.load(living)
        awaitCondition("ready", tick = { idle() }) { host.messages("ready").isNotEmpty() }
    }

    @After fun tearDown() {
        runCatching { engine.islandServer.stop() }
        runCatching {
            val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
            (f.get(page) as? HaDashboardClient)?.close()
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private val native get() = (page.view as ViewGroup).getChildAt(0) as VitroView
    private val opened get() = fb.opens.single { it.background == Color.BLACK }
    private val frontend: PageHost get() = opened.host
    private val fp get() = fb.pages[fb.opens.indexOf(opened)]

    /** A document of HA's page, with the helper in it. */
    private inner class Document(override val url: String, override val topLevel: Boolean = true) : PagePort {
        // The recorder's reads, which a page left behind answers before it goes.
        val asked = ArrayList<String>()
        override fun post(message: JSONObject) {
            asked += message.optString("type")
            if (message.has("seq")) frontend.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")))
        }
        fun says(type: String) { frontend.onPortMessage(this, JSONObject().put("type", type)); idle() }
    }

    /** HA's page at [url] starts, and its helper connects. */
    private fun document(url: String, topLevel: Boolean = true) = Document(url, topLevel).also {
        if (topLevel) frontend.onPageStart(url)
        frontend.onConnect(it)
        idle()
    }

    /** A dashboard someone turned into one Vitro draws. */
    private val cards = JSONObject("""{"views": [{"title": "Home", "path": "home", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""")

    private fun edited(path: String?) {
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated").put("data", JSONObject().put("url_path", path ?: JSONObject.NULL)))
        // The server answers on its own threads, in real time.
        repeat(20) { Thread.sleep(20); after(50) }
    }

    /** HA's page is on the strategy dashboard, up and idle. */
    private fun strategyInHomeAssistant(): Document {
        open("$base/web-test/home")
        awaitCondition("left to HA", tick = { idle() }) { fb.opens.any { it.background == Color.BLACK } && native.visibility == View.VISIBLE }
        return document("$base/web-test/home").also { it.says("ready"); uncovered("a strategy") }
    }

    /** Vitro asks HA's page whether it can go, and takes the page back only once it says so. */
    private fun cameBack(doc: Document) {
        awaitCondition("the page is asked", tick = { after(50) }) { "whenIdle" in doc.asked }
        after(2_000)
        uncovered("not before the page says nothing is open")
        doc.says("frontendIdle")
        awaitCondition("back by itself", tick = { after(50) }) { native.visibility == View.VISIBLE && fp.view.visibility == View.GONE }
    }

    private fun open(url: String) { page.load(url); idle() }
    private fun veil() = (page.view as ViewGroup).run { (0 until childCount).map(::getChildAt).filterIsInstance<HandoffVeil>().singleOrNull() }
    /** The native side has the panel: the dashboard, or the veil once it's solid, with the dashboard not drawn under it. */
    private fun covered(why: String) { settleHandoff(); assertEquals(why, if (veil()?.alpha == 1f) View.INVISIBLE else View.VISIBLE, native.visibility) }
    private fun uncovered(why: String) { settleHandoff(); assertEquals(why, View.GONE, native.visibility); assertEquals(why, View.VISIBLE, fp.view.visibility) }

    @Test fun theNativeViewStaysUntilHomeAssistantsPageIsReadyNotJustPainted() {
        open("$base/todo")
        val doc = document("$base/todo")
        doc.says("launch")
        frontend.onFirstPaint() // HA's launch screen, with its own "Loading..."
        frontend.onPageStop(true)
        covered("HA's own launch screen isn't its page")
        after(12_000)
        covered("a slow start, still going")
        doc.says("ready")
        uncovered("ready")
    }

    @Test fun aPageThatSaysNothingIsUncoveredAfterTenSecondsAndASlowStartAfterFortyFive() {
        open("$base/todo")
        frontend.onFirstPaint()
        after(9_000)
        covered("no word yet")
        after(1_500)
        uncovered("no helper on this page")

        page.goBack(); settleHandoff()
        open("$base/todo")
        document("$base/todo").says("launch")
        after(43_000)
        covered("HA said it is loading")
        after(3_000)
        uncovered("45 s")
    }

    @Test fun aStartHomeAssistantCantFinishShowsItsOwnMessage() {
        open("$base/todo")
        val doc = document("$base/todo")
        doc.says("launch")
        doc.says("startFailed")
        uncovered("its error")
    }

    @Test fun onlyTheTopDocumentOfThisTripEndsTheWait() {
        open("$base/todo")
        document("$base/todo", topLevel = false).says("ready")
        covered("a frame's word")
        val left = document("$base/todo")
        page.goBack()
        settleHandoff()
        covered("cancelled")

        // The page left behind says it's ready while the next one loads.
        open("$base/todo")
        left.says("ready")
        left.says("startFailed")
        covered("the cancelled page's word")
        page.goBack()
        settleHandoff()
        open("$base/todo")
        left.says("ready")
        covered("the first visit's word, on the same page")
        page.goBack()
        settleHandoff()
        open("$base/todo")
        // Its connection can come late too.
        Document("$base/todo").also { frontend.onConnect(it) }.says("ready")
        covered("a late connection of the cancelled page")
        document("$base/todo").says("ready")
        uncovered("this trip's")
    }

    /**
     * The first page after an app update loads twice: Gecko put the app's new helper in place while it loaded, and the
     * engine loads it again with that one (GeckoEngine's `replacing` keeps the first load's end to itself).
     */
    @Test fun aPageLoadedAgainForItsHelperStaysCoveredUntilTheSecondLoadIsReady() {
        open("$base/todo")
        after(300)
        // The old helper got as far as this before it was stopped, or there was none at all.
        for (old in listOf(document("$base/todo"), null)) {
            if (old == null) frontend.onPageStart("$base/todo")
            frontend.onFirstPaint()
            covered("HA without the app's helper: its \"Unable to connect\" isn't shown")
            after(500)
            val again = document("$base/todo")
            old?.says("ready")
            covered("the old helper's last word")
            again.says("launch")
            after(12_000)
            covered("its own launch, as long as it needs")
            assertEquals("the same trip: one veil, and its Cancel", View.VISIBLE, veil()!!.cancel.visibility)
            again.says("ready")
            uncovered("ready")
            page.goBack()
            settleHandoff()
            open("$base/todo")
            after(300)
        }
    }

    private fun ready(doc: Document, settleMs: Long = 150) {
        frontend.onPortMessage(doc, JSONObject().put("type", "ready").put("settleMs", settleMs))
        idle()
    }

    @Test fun theOldHelpersReadyBetweenReloadAndReconnectCannotUncoverTheNewPage() {
        val url = "$base/todo"
        open(url)
        val old = document(url)
        frontend.onPageStart(url)
        ready(old)
        after(200)
        covered("the old helper's paint margin passed before the new helper connected")

        val next = Document(url)
        frontend.onConnect(next)
        next.says("launch")
        covered("the new page is still starting")
        ready(next)
        after(150)
        uncovered("the new page's own ready")
    }

    /** `ready` leaves its frame 150 ms to reach the glass. A page that reloads itself in that time isn't shown half loaded. */
    @Test fun aPageThatReloadsRightAfterItsReadyStaysCovered() {
        for (starts in listOf(true, false)) {
            open("$base/todo")
            after(1_000)
            ready(document("$base/todo"))
            after(100)
            // The reload is seen as its load starts, or only once its helper connects.
            val again = Document("$base/todo")
            if (starts) { frontend.onPageStart("$base/todo"); after(3_000) }
            frontend.onConnect(again)
            covered("the reloaded page isn't there yet")
            again.says("launch")
            after(5_000)
            covered("nor while it starts")
            ready(again)
            after(140)
            assertTrue("its own frame isn't there yet", page.keepsPageThroughLoad)
            after(20)
            uncovered("ready")
            page.goBack()
            settleHandoff()
        }
        // A page can't ask for longer than a second.
        open("$base/todo")
        after(1_000)
        ready(document("$base/todo"), settleMs = 600_000)
        after(1_000)
        uncovered("at most a second")
    }

    @Test fun aHelperThatConnectsBeforeThisTripsPageStartsIsTheLastVisits() {
        // The same page again: the address doesn't tell the two visits apart, only that this one hasn't started yet.
        open("$base/todo")
        frontend.onPageStart("$base/todo")
        page.goBack()
        settleHandoff()
        open("$base/todo")
        val late = Document("$base/todo").also { frontend.onConnect(it) }
        late.says("ready")
        late.says("startFailed")
        covered("the first visit's helper, connected late")
        frontend.onPageStart("$base/todo")
        late.says("ready")
        covered("nor once this visit's page has started")
        document("$base/todo").says("ready")
        uncovered("this visit's")
    }

    @Test fun backWhileItLoadsCancelsAndNothingOpensLaterByItself() {
        open("$base/todo")
        val doc = document("$base/todo")
        doc.says("launch")
        fp.canGoBack = true // HA's page has a step of its own already: Back cancels all the same
        page.goBack()
        idle()
        assertEquals("no step inside HA's page", 0, fp.backs)
        assertEquals("the page goes", View.GONE, fp.view.visibility)
        val locations = host.locations.size
        frontend.onFirstPaint()
        frontend.onLocationChange("$base/todo")
        frontend.onPageStop(true)
        doc.says("ready")
        after(60_000)
        covered("still the dashboard a minute later")
        assertEquals(View.GONE, fp.view.visibility)
        assertFalse("and nothing says HA's page is up", host.locations.drop(locations).any { it?.contains("/energy") == true })
    }

    @Test fun aDashboardComesBackByItselfOnceAnEditMakesItOneVitroDraws() {
        val doc = strategyInHomeAssistant()

        edited("web-test")
        uncovered("still a strategy")
        server.dashboardConfigs = mapOf("web-test" to cards)
        edited("wall-test")
        uncovered("another dashboard's edit")
        // Saved with the editor open: it stays until the editor closes.
        frontend.onLocationChange("$base/web-test/home?edit=1")
        edited("web-test")
        uncovered("the editor is open")
        frontend.onLocationChange("$base/web-test/home")
        cameBack(doc)
        awaitCondition("the edited dashboard", tick = { idle() }) { native.dashboard?.views?.singleOrNull()?.title == "Home" }
        assertTrue(page.canGoBack)
    }

    /** Three pages of one dashboard, each a clock: [frontendPages] use an unknown style so Home Assistant owns them. */
    private fun clocks(frontendPages: List<String>) = JSONObject().put("views", JSONArray(listOf("start", "a", "b").map { p ->
        JSONObject().put("title", p).put("path", p).put("cards", JSONArray().put(JSONObject().put("type", "clock").put("clock_style", if (p in frontendPages) "sundial" else "digital")))
    }))

    /** HA's page is on page a of the clocks, up, with [frontendPages] ones; then someone saves it with [then] ones. */
    private fun clocksSavedMeanwhile(frontendPages: List<String>, then: List<String>): Document {
        server.dashboards = JSONArray(server.dashboards.toString()).put(JSONObject().put("url_path", "clocks-test").put("title", "Clocks"))
        server.dashboardConfigs = server.dashboardConfigs + ("clocks-test" to clocks(frontendPages))
        open("$base/clocks-test/start")
        awaitCondition("drawn", tick = { idle() }) { native.dashboard?.views?.size == 3 }
        open("$base/clocks-test/a")
        awaitCondition("left to HA", tick = { idle() }) { fb.opens.any { it.background == Color.BLACK } }
        val doc = document("$base/clocks-test/a").also { it.says("ready"); uncovered("an unsupported clock") }
        server.dashboardConfigs = server.dashboardConfigs + ("clocks-test" to clocks(then))
        edited("clocks-test")
        uncovered("page a is still Home Assistant's")
        return doc
    }

    @Test fun anEditIsKeptForThePagesGoneToNext() {
        // Page b was Vitro's. Now it isn't: its page stays where it is.
        clocksSavedMeanwhile(listOf("a"), then = listOf("a", "b"))
        val loads = fp.loads.size
        frontend.onLocationChange("$base/clocks-test/b")
        repeat(20) { Thread.sleep(20); after(100) }
        uncovered("page b is Home Assistant's since the edit")
        assertEquals("not handed back and forth", loads, fp.loads.size)
    }

    @Test fun aPageAnEditMadeVitrosIsTakenAsItIsNow() {
        val doc = clocksSavedMeanwhile(listOf("a", "b"), then = listOf("a"))
        assertFalse("nothing to ask on page a", "whenIdle" in doc.asked)
        val loads = fp.loads.size
        frontend.onLocationChange("$base/clocks-test/b")
        cameBack(doc)
        repeat(20) { Thread.sleep(20); after(100) }
        covered("and it stays")
        assertEquals("not opened in Home Assistant's page again", loads, fp.loads.size)
        assertEquals("the edited one", "digital", native.dashboard!!.views[2].raw.getJSONArray("cards").getJSONObject(0).getString("clock_style"))
        // The next edit, with Vitro's own view up, is read as ever.
        server.dashboardConfigs = server.dashboardConfigs + ("clocks-test" to clocks(listOf("a", "b")))
        edited("clocks-test")
        awaitCondition("Home Assistant's again", tick = { after(50) }) { fp.loads.size > loads }
    }

    @Test fun theKeyboardGoesWithHomeAssistantsPage() {
        val keyboard = activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        open("$base/todo")
        document("$base/todo").says("ready")
        uncovered("ready")
        keyboard.showSoftInput(fp.view, 0)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        page.goBack()
        settleHandoff()
        covered("back")
        assertFalse("no text field is left for it", shadowOf(keyboard).isSoftInputVisible)
        // Going to a page leaves it alone: Home Assistant's search opens it there.
        keyboard.showSoftInput(native, 0)
        open("$base/todo")
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test fun anEditorOrDialogTheAddressDoesntShowIsNeverInterrupted() {
        // Take control saves, then opens the editor; the YAML editor of a strategy dashboard never says so in the address.
        val doc = strategyInHomeAssistant()
        server.dashboardConfigs = mapOf("web-test" to cards)
        edited("web-test")
        after(10_000)
        uncovered("the page hasn't said nothing is open")
        document("$base/web-test/home", topLevel = false).says("frontendIdle")
        after(500)
        uncovered("a frame's word")
        // It moves on to another tab while it's open, then closes it.
        frontend.onLocationChange("$base/web-test/home?edit=1")
        doc.says("frontendIdle")
        after(500)
        uncovered("the address says it's open")
        frontend.onLocationChange("$base/web-test/home")
        doc.asked.clear()
        edited("web-test")
        cameBack(doc)
    }

    @Test fun thePencilsVisitIsNeverInterrupted() {
        native.header.invokeAction(HeaderAction.EDIT)
        idle()
        val doc = document(living)
        doc.says("ready")
        uncovered("HA's editor, asked for from the native header")
        val config = JSONObject(FakeHaServer.DASHBOARD_JSON).put("title", "Edited")
        server.dashboardConfigs = server.dashboardConfigs + ("wall-test" to config)
        edited("wall-test")
        after(5_000)
        doc.says("frontendIdle")
        after(500)
        uncovered("the user is editing it")
        assertFalse("whenIdle" in doc.asked)
    }

    @Test fun anEditThatCouldntBeReadIsLookedAtAgain() {
        val doc = strategyInHomeAssistant()
        server.dashboardConfigs = mapOf("web-test" to cards)
        server.configError = "home_assistant_error"
        edited("web-test")
        after(2_000)
        uncovered("the read failed")
        assertFalse("whenIdle" in doc.asked)
        server.configError = null
        frontend.onLocationChange("$base/web-test/home")
        cameBack(doc)
    }

    @Test fun anEditMadeWhileTheConnectionWasDownIsSeenOnceItIsBack() {
        val doc = strategyInHomeAssistant()
        server.dashboardConfigs = mapOf("web-test" to cards)
        val before = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("reconnected", tick = { after(500) }) { server.connectUrls.size > before }
        cameBack(doc)
    }

    /** HA's page shows [url] because what Vitro reads for it failed ([fail]), then the connection comes back and it doesn't. */
    private fun failedThenReconnected(url: String, open: String = url, fail: (Boolean) -> Unit): Document {
        // Home and HA's panels are no dashboards HA stores: asked for the config of one, it has none.
        server.missingDashboards += listOf("home") + server.otherPanels.keys
        fail(true)
        open(url)
        awaitCondition("$url left to HA", tick = { after(500) }) { fb.opens.any { it.background == Color.BLACK } && fp.loads.lastOrNull() == url }
        val doc = document(url).also { it.says("ready") }
        uncovered("its data can't be read")
        fail(false)
        if (open != url) { frontend.onLocationChange(open); idle() }
        val before = server.commands("get_panels").size
        server.dropConnection()
        server.awaitReconnect("asked for panels again", tick = { after(50) }) { server.commands("get_panels").size > before }
        idle()
        return doc
    }

    private fun vitroHasIt(url: String) =
        awaitCondition("$url again", tick = { after(50) }) { native.visibility == View.VISIBLE && fp.view.visibility == View.GONE }

    @Test fun homeComesBackOnTheNextConnectionAfterItsReadFailed() {
        val doc = failedThenReconnected("$base/home") { server.failAreaRegistry = it }
        awaitCondition("the page is asked", tick = { after(50) }) { "whenIdle" in doc.asked }
        doc.says("frontendIdle")
        vitroHasIt("Home")
    }

    @Test fun homeStillComesBackWhenItsPageMovesOrLoadsAgainBeforeItCanGo() {
        val doc = failedThenReconnected("$base/home") { server.failAreaRegistry = it }
        doc.says("ready")
        frontend.onLocationChange("$base/home/0")
        repeat(20) { Thread.sleep(20); after(500) }
        uncovered("the page hasn't said nothing is open")
        doc.says("frontendIdle")
        vitroHasIt("Home")
    }

    @Test fun homeStillComesBackWithMoreInfoOpenAsTheConnectionReturns() {
        val doc = failedThenReconnected("$base/home", open = "$base/home?more-info-entity-id=light.lounge_lamp") { server.failAreaRegistry = it }
        doc.says("frontendIdle")
        repeat(10) { Thread.sleep(20); after(50) }
        uncovered("the dialog is open")
        frontend.onLocationChange("$base/home")
        repeat(10) { Thread.sleep(20); after(50) }
        doc.says("frontendIdle")
        vitroHasIt("Home")
    }

    @Test fun lightsClimateSecurityAndMaintenanceComeBackTheSameWay() {
        // An administrator's Security panel has a pencil, and is HA's to draw.
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.otherPanels = mapOf("light" to "light", "climate" to "climate", "security" to "security", "maintenance" to "maintenance")
        server.pushPanelsUpdated()
        awaitCondition("the panels", tick = { after(50) }) { native.sidebar.panels().any { it.path == "climate" } }
        for (panel in server.otherPanels.keys) {
            val url = "$base/$panel?historyBack=1"
            val doc = failedThenReconnected(url) { server.failStates = it }
            doc.says("ready")
            awaitCondition("$panel listed again", tick = { after(50) }) { "whenIdle" in doc.asked }
            uncovered("$panel: the page hasn't said nothing is open")
            doc.says("frontendIdle")
            vitroHasIt(panel)
            page.goBack(); settleHandoff()
        }
    }

    @Test fun anUnlistedPanelStaysHomeAssistants() = checkUnlistedLight()

    private fun listLight() {
        server.otherPanels = mapOf("light" to "light")
        server.pushPanelsUpdated()
        awaitCondition("Light listed", tick = { after(50) }) { native.sidebar.panels().any { it.path == "light" } }
    }

    @Test fun aPanelListedOnTheOldConnectionWaitsForTheNewList() {
        listLight()
        checkUnlistedLight()
    }

    @Test fun aLostThenRefusedListKeepsThePageUntilLightIsConfirmedAgain() {
        listLight()
        val doc = failedThenReconnected("$base/light") {
            server.failStates = it
            server.holdPanels = !it
        }
        server.failPanels = true
        server.dropConnection()
        awaitCondition("list refused", tick = { after(50) }) { native.sidebar.panels().isEmpty() }
        doc.says("frontendIdle")
        uncovered("the list never arrived")
        assertFalse("no idle request", "whenIdle" in doc.asked)
        assertEquals(1, fp.loads.size)
        server.releasePanels()
        server.failPanels = false
        server.dropConnection()
        cameBack(doc)
    }

    private fun checkUnlistedLight() {
        val doc = failedThenReconnected("$base/light?historyBack=1", open = "$base/light") { failing ->
            server.failStates = failing
            if (!failing) {
                server.holdPanels = true
                server.missingDashboards -= "light"
                server.otherPanels = mapOf("climate" to "climate")
            }
        }
        doc.says("ready")
        doc.says("frontendIdle")
        uncovered("waiting for the new panel list")
        server.releasePanels()
        awaitCondition("new list without Light", tick = { after(50) }) { native.sidebar.panels().any { it.path == "climate" } }
        doc.says("frontendIdle")
        uncovered("Light unlisted")
        assertEquals(1, fp.loads.size)
        assertFalse("no idle request", "whenIdle" in doc.asked)
        assertFalse("no config for Light", server.commands("lovelace/config").any { it.optString("url_path") == "light" })
    }

    @Test fun anAdminSecurityPanelStaysHomeAssistantsAcrossReconnect() {
        // An administrator's bare `/security` needs HA's editor (`ADMIN_EDITS`): kept for the session, never reloaded on reconnect.
        server.otherPanels = mapOf("security" to "security")
        server.pushPanelsUpdated()
        awaitCondition("the panel", tick = { after(50) }) { native.sidebar.panels().any { it.path == "security" } }
        fun reads() = server.commands("frontend/get_system_data").count { it.optString("key") == "security" }
        val initial = reads()
        open("$base/security")
        awaitCondition("HA's Security panel", tick = { after(50) }) { fb.opens.any { it.background == Color.BLACK } && fp.loads.lastOrNull() == "$base/security" }
        val doc = document("$base/security").also { it.says("ready") }
        uncovered("admin edits")
        assertEquals("tried the generated Security panel before handing off", initial + 1, reads())
        val before = server.connectUrls.size
        server.dropConnection()
        server.awaitReconnect("reconnected", tick = { after(50) }) { server.connectUrls.size > before }
        doc.says("frontendIdle")
        repeat(20) { Thread.sleep(20); after(50) }
        uncovered("still HA's Security panel")
        assertEquals("the editor stays in HA without generating Security again", initial + 1, reads())
        assertEquals("never reloaded on reconnect", 1, fp.loads.size)
    }

    @Test fun aLightPanelOpenedWhileHomeAssistantStartsUsesHaThenReturnsOnPanelsUpdated() =
        startingPanel("light", "$base/light")

    @Test fun electricityComesBackWhenListedWithItsQueryIntact() =
        startingPanel("energy", "$base/energy/electricity?historyBack=1&backPath=%2Fhome")

    @Test fun gasIsRetriedAfterReconnectAtTheSameTabAndQuery() =
        startingPanel("energy", "$base/energy/gas?historyBack=1&backPath=%2Fhome", reconnect = true)

    private fun startingPanel(panel: String, url: String, reconnect: Boolean = false) {
        fun notifyConfig() {
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
            server.pushPanelsUpdated()
        }
        server.haConfig.put("state", "NOT_RUNNING").put("version", "2026.12.2").put("components", JSONArray().put("energy"))
        server.otherPanels = emptyMap()
        notifyConfig()
        repeat(10) { Thread.sleep(20); after(50) }
        open(url)
        awaitCondition("HA's page while starting", tick = { after(50) }) { fb.opens.any { it.background == Color.BLACK } && fp.loads.lastOrNull() == url }
        val doc = document(url).also { it.says("ready") }
        uncovered("starting")
        val source = if (reconnect) """{"type":"gas","stat_energy_from":"sensor.gas"}"""
            else """{"type":"grid","stat_energy_from":"sensor.import"}"""
        server.energyPrefs = JSONObject("""{"energy_sources":[$source],"device_consumption":[]}""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf(panel to panel)
        if (reconnect) {
            val before = server.connectUrls.size
            server.dropConnection()
            server.awaitReconnect("reconnected", tick = { after(50) }) { server.connectUrls.size > before }
            // Gas is still HA's to draw: its page, up all along, isn't loaded again.
            awaitCondition("Energy read", tick = { after(50) }) { server.answered.contains("energy/get_prefs") }
            repeat(10) { Thread.sleep(20); after(500) }
            doc.says("frontendIdle")
            uncovered("gas")
            assertFalse("whenIdle" in doc.asked)
            assertEquals(listOf(url), fp.loads.toList())
            assertEquals(url, host.locations.last())
            return
        }
        // Home Assistant is slow right after its start: its page stays up until Vitro has the panel to show (#5149).
        val slow = if (panel == "energy") "energy/get_prefs" else "config/floor_registry/list"
        server.holdTypes += slow
        val before = server.commands(slow).size
        notifyConfig()
        awaitCondition("$panel read", tick = { after(50) }) { server.commands(slow).size > before }
        doc.says("frontendIdle")
        repeat(10) { Thread.sleep(20); after(500) }
        uncovered("$panel isn't read yet")
        assertFalse("whenIdle" in doc.asked)
        server.release(slow)
        awaitCondition("asked once $panel is read", tick = { after(50) }) { "whenIdle" in doc.asked }
        if (panel == "energy") {
            frontend.onLocationChange("$base/energy/setup")
            repeat(10) { Thread.sleep(20); after(500) }
            uncovered("HA navigated to its wizard before the page was idle")
            frontend.onLocationChange(url)
        }
        doc.says("frontendIdle")
        // Never the dashboard before it.
        assertEquals("on screen with its own view", if (panel == "energy") listOf("electricity") else listOf(null), native.dashboard?.views?.map { it.path })
        vitroHasIt(panel)
        assertEquals(url, host.locations.last())
    }

    @Test fun aSecondFailureDoesntSendThePageBackAndForth() {
        // Fails on the next connection too, then no more.
        val doc = failedThenReconnected("$base/home") { server.failAreaRegistry = true }
        repeat(20) { Thread.sleep(20); after(500) }
        doc.says("frontendIdle")
        repeat(20) { Thread.sleep(20); after(500) }
        uncovered("it stays until the next connection")
        assertFalse("whenIdle" in doc.asked)
        assertEquals("never loaded again", 1, fp.loads.count { it == "$base/home" })
        server.failAreaRegistry = false
        server.dropConnection()
        cameBack(doc)
    }

    @Test fun anotherWebsiteIsNoDashboardOfThisHomeAssistant() {
        // Its path reads like one of this Home Assistant's dashboards.
        open("https://example.com/web-test/home")
        val doc = document("https://example.com/web-test/home").also { it.says("ready") }
        uncovered("a website")
        val loads = fp.loads.size
        server.dashboardConfigs = mapOf("web-test" to cards)
        edited("web-test")
        doc.says("frontendIdle")
        uncovered("the dashboard's edit isn't this page's")
        assertFalse("whenIdle" in doc.asked)
        assertEquals("the page isn't loaded again", loads, fp.loads.size)
        assertEquals(0, fp.reloads)
    }

    @Test fun anEditSeenWhileTheNativeViewIsUpOpensNativelyNextTime() {
        strategyInHomeAssistant()
        page.goBack(); settleHandoff()
        covered("back on the dashboard")
        val loads = fp.loads.size
        server.dashboardConfigs = mapOf("web-test" to cards)
        edited("web-test")
        covered("nothing moves")
        open("$base/web-test/home")
        awaitCondition("drawn natively", tick = { after(50) }) { native.dashboard?.views?.singleOrNull()?.title == "Home" }
        covered("no trip to HA")
        assertEquals(loads, fp.loads.size)
    }

    @Test fun aServersRedirectIsStillThisTripsPage() {
        // GeckoView says where a redirect went only as the page's location: no second onPageStart.
        open("$base/todo")
        frontend.onPageStart("$base/todo")
        frontend.onLocationChange("https://www.example.com/todo")
        val doc = Document("https://www.example.com/todo").also { frontend.onConnect(it) }
        doc.says("launch")
        covered("loading")
        doc.says("ready")
        uncovered("the page it led to")
        // What a page left behind says of where it is doesn't make it the next trip's.
        page.goBack(); settleHandoff()
        open("$base/todo")
        frontend.onLocationChange("https://www.example.com/todo")
        Document("https://www.example.com/todo").also { frontend.onConnect(it) }.says("ready")
        covered("reported before this trip's page began")
        frontend.onPageStart("$base/todo")
        frontend.onLocationChange("https://www.example.com/todo")
        doc.says("ready")
        covered("a page known to be left behind")
    }

    @Test fun onlyThisTripsLoadCanFail() {
        open("$base/todo")
        frontend.onPageStop(false)
        covered("the load before it, ended")
        frontend.onPageStart("$base/todo")
        frontend.onPageStop(false)
        uncovered("its own error")
    }

    @Test fun theEnginesWordsForAPageItWontOpenAreSeenAtOnce() {
        // Its lockdown refuses the address, or isn't up yet: it says so over the page, which hasn't begun to load.
        open("$base/todo")
        covered("on its way")
        frontend.onBlocked("The lockdown hasn't started. Waiting for it")
        uncovered("the words over the page")
        assertEquals("the activity's loading screen goes too", 1, host.blocked.size)
        // It was only a wait: the page opens by itself, in sight, and the trip is as done as any.
        frontend.onPageStart("$base/todo")
        val doc = document("$base/todo").also { it.says("launch") }
        uncovered("HA's own launch screen")
        doc.says("ready")
        uncovered("HA's page")
        page.goBack(); settleHandoff()
        covered("and back")
        // Out of sight, it has nothing to say over the native dashboard.
        frontend.onBlocked("The lockdown hasn't started. Waiting for it")
        covered("still the native dashboard")
        assertEquals(1, host.blocked.size)
        open("$base/todo")
        covered("the next trip is covered as ever")
    }

    @Test fun withNowhereToGoBackToThereIsNoCancelAndBackShowsHomeAssistantsPage() {
        // The panel is set to a dashboard HA draws: no native dashboard was ever on screen.
        page.close()
        configured = "$base/web-test/home"
        page = engine.open(activity, host, Color.BLACK)
        activity.setContentView(page.view)
        page.load(configured)
        awaitCondition("left to HA", tick = { idle() }) { fb.pages.lastOrNull()?.loads?.isNotEmpty() == true }
        fun shown() = fb.pages.last()
        fun host() = fb.opens.last().host
        fun ready(url: String) { host().onPageStart(url); val d = Document(url); host().onConnect(d); host().onPortMessage(d, JSONObject().put("type", "ready")); settleHandoff() }
        ready(configured)
        assertEquals(View.GONE, native.visibility)
        open("$base/todo")
        ready("$base/todo")
        page.loadHome(configured)
        awaitCondition("home again", tick = { idle() }) { shown().loads.last() == configured }
        assertEquals("the native view covers it", View.VISIBLE, native.visibility)
        after(HandoffCurtain.CANCEL_AFTER_MS + 500)
        val veil = veil()!!
        assertEquals("nowhere to cancel to", View.INVISIBLE, veil.cancel.visibility)
        page.goBack(); settleHandoff()
        assertEquals("Back shows HA's page", View.GONE, native.visibility)
        assertEquals(View.VISIBLE, shown().view.visibility)
    }

    @Test fun anotherTabOfTheSameDashboardAndLeavingTheEditorComeBack() {
        // HA's page went to the dashboard for its editor; its own tabs and "Done" wait for the page to confirm
        // editing ended (`frontendIdle`, not HA's strip-and-restore), then return to the view Vitro draws.
        for ((from, to) in listOf("$living?edit=1" to living, "$living?edit=1" to "$base/wall-test/wall")) {
            open("$base/todo")
            val doc = document("$base/todo").also { it.says("ready") }
            uncovered("energy")
            frontend.onLocationChange(from)
            idle()
            uncovered("the editor is open")
            frontend.onLocationChange(to)
            idle()
            uncovered("bare URL waits for frontendIdle in case HA is stripping and restoring ?edit=1")
            assertTrue("the page is asked", "whenIdle" in doc.asked)
            doc.says("frontendIdle")
            settleHandoff()
            assertEquals(to, View.VISIBLE, native.visibility)
            assertEquals(to, View.GONE, fp.view.visibility)
            assertEquals(to, page.let { host.locations.last() })
        }
    }

    @Test fun theDashboardComesBackWhereItWasScrolledTo() {
        // A short window, so the view scrolls, through every layout of the trip.
        page.view.layoutParams = page.view.layoutParams.apply { width = 320; height = 120 }
        // A panel is in touch mode, where no view takes the focus by itself (and is scrolled to) as the dashboard shows.
        native.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        idle()
        val scroll = generateSequence(listOf<View>(native)) { l -> l.flatMap { v -> (v as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty() }.ifEmpty { null } }
            .flatten().filterIsInstance<ScrollView>().first { it.isShown && it.canScrollVertically(1) }
        scroll.scrollTo(0, 40)
        assertEquals(40, scroll.scrollY)
        open("$base/todo")
        document("$base/todo").says("ready")
        uncovered("energy")
        page.goBack()
        settleHandoff(); idle()
        assertTrue(scroll.isShown)
        assertEquals(40, scroll.scrollY)
    }

    @Test fun theVeilSaysWhatIsOpening() {
        server.otherPanels = mapOf("map" to "map")
        server.panelTitles = mapOf("map" to "map", "web-test" to "Upstairs")
        server.pushPanelsUpdated()
        awaitCondition("the new panels", tick = { after(50) }) { native.sidebar.panels().any { it.path == "map" } }
        HaText.install("de", mapOf("panel.map" to "Karte", "panel.config" to "Einstellungen"))
        try {
            for ((url, name) in listOf("$base/map" to "Karte", "$base/config/areas" to "Einstellungen", "$base/web-test/home" to "Upstairs", "https://example.com/map" to null)) {
                open(url)
                awaitCondition("the veil for $url", tick = { after(50) }) { veil() != null }
                val veil = veil()!!
                assertEquals(url, if (name == null) "Opening page" else "Opening $name", veil.label.text.toString())
                page.goBack()
                settleHandoff()
            }
        } finally {
            HaText.reset()
        }
        val dialog = FrontendVisit(null, dev.glassworks.engine.vitro.compat.WebFallback.Decision("a dialog"), dialog = "more-info-entity-id=light.lounge_lamp&more-info-view=info")
        assertEquals("Lounge Lamp", dialog.title(native))
    }

    @Test fun eachTripIsTimedInTheLogWithoutSayingWhere() {
        open("$base/todo")
        val doc = document("$base/todo")
        after(400)
        frontend.onFirstPaint()
        after(1_000)
        doc.says("ready")
        settleHandoff()
        page.goBack()
        settleHandoff()
        val lines = ShadowLog.getLogs().map { it.msg.orEmpty() }.filter { "revealed" in it }
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue(lines[0], Regex("""Hand-off: first paint 4\d\d ms, ready 14\d\d ms, revealed 1[67]\d\d ms""").containsMatchIn(lines[0]))
        assertTrue(lines[1], Regex("""Return: revealed [23]\d\d ms""").containsMatchIn(lines[1]))
        assertFalse(lines.toString(), lines.any { "energy" in it || "192.0.2.10" in it })
    }
}
