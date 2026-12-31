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
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.GraphicsMode

/**
 * Links with a `#fragment` targeting a Bubble Card `card_type: pop-up` Vitro doesn't draw itself (#3456): hand off to Home Assistant's frontend
 * only when the target view has a pop-up whose `hash` matches the fragment (and Bubble Card is a dashboard resource),
 * stay in the fallback until the hash clears, keep the pop-up out of Back history once closed, and leave unmatched
 * fragments native.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PopUpLinkHandoffTest {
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
        server.resources = JSONArray().put(JSONObject().put("url", "/hacsfiles/Bubble-Card/bubble-card.js").put("type", "module"))
        server.dashboards = JSONArray()
            .put(JSONObject().put("url_path", "wall-test").put("title", "Wall"))
            .put(JSONObject().put("url_path", "dash-b").put("title", "Dash B"))
            .put(JSONObject().put("url_path", "dash-c").put("title", "Dash C"))
        server.dashboardConfig = JSONObject(WALL_DASHBOARD)
        server.dashboardConfigs = mapOf(
            "dash-b" to JSONObject(DASH_B),
            "dash-c" to JSONObject(DASH_C),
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
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        host.portMessages.clear()
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView
    private fun RecordingEngine.fallbackOpen() = opens.single { it.background == Color.BLACK }
    private fun RecordingEngine.fallbackPage() = pages[opens.indexOf(fallbackOpen())]

    private fun assertNative(page: Page, fp: RecordingPage? = null) {
        settleHandoff()
        assertEquals("native view visible", View.VISIBLE, vitroView(page).visibility)
        fp?.let { assertEquals("fallback hidden", View.GONE, it.view.visibility) }
    }

    private fun assertFallback(page: Page, fp: RecordingPage) {
        settleHandoff()
        assertEquals("native view hidden", View.GONE, vitroView(page).visibility)
        assertEquals("fallback visible", View.VISIBLE, fp.view.visibility)
    }

    private fun tapNavigate(page: Page, path: String, replace: Boolean = false) {
        val vv = vitroView(page)
        val ctx = vv.cardContext(ThemeResolver.resolve(vv.themeCatalog, true), vv.currentViewIndex)!!
        ctx.performAction(ActionConfig("navigate", navigationPath = path, replace = replace), null)
        idle()
    }

    /** The pop-up open over the native view, by a text in it; null when none is. */
    private fun openPopUp(page: Page): String? {
        idle()
        val sheet = vitroView(page).popUps.sheet?.takeUnless { it.dismissed } ?: return null
        fun texts(v: View): List<String> = if (v is android.widget.TextView) listOf(v.text.toString())
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()
        return texts(sheet).single { it.startsWith("In ") }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun markdownTapsKeepTheEncodedAddressAndReachTheNamedViewAndPopUp() = tapLinks(todo = false)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun todoTapsKeepTheEncodedAddressAndReachTheNamedViewAndPopUp() = tapLinks(todo = true)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun markdownOpensANativePopUpWithoutADashboardResource() {
        server.resources = JSONArray()
        tapLinks(todo = false)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun todoOpensANativePopUpWithoutADashboardResource() {
        server.resources = JSONArray()
        tapLinks(todo = true)
    }

    private fun tapLinks(todo: Boolean) {
        val links = "[Kitchen](/wall-test/küche) [Room](</wall-test/Upper floor>) " +
            "[Open](/wall-test/start#küche) [Local](#küche) [Web](</wall-test/Küche plan>)"
        val hash = if (todo) "#k%C3%BCche" else "#küche"
        server.initialEntities.put("todo.chores", JSONObject("""{"s":"1","a":{"supported_features":4}}"""))
        server.todoItems.put(JSONObject().put("uid", "a").put("summary", "Check").put("status", "needs_action").put("description", links))
        val card = if (todo) """{"type":"todo-list","entity":"todo.chores"}""" else """{"type":"markdown","content":"$links"}"""
        server.dashboardConfig = JSONObject("""{"views":[
            {"path":"start","cards":[$card,
                {"type":"custom:bubble-card","card_type":"pop-up","hash":"$hash","name":"Kitchen",
                    "cards":[{"type":"tile","entity":"light.lounge_lamp","name":"In the kitchen"}]}]},
            {"path":"küche","cards":[{"type":"tile","entity":"light.lounge_lamp"}]},
            {"path":"Upper floor","cards":[{"type":"tile","entity":"light.lounge_lamp"}]},
            {"path":"Küche plan","cards":[{"type":"map"}]}
        ]}""")
        val fb = RecordingEngine()
        val page = readyPage(fb)
        fun tap(word: String) {
            fun text() = ParityViews.all(page.view).filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.text.startsWith("Kitchen Room") && it.width > 0 && it.layout != null
            }
            awaitCondition("links visible after the previous view or sheet closed", tick = {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            }) { text() != null && vitroView(page).popUps.sheet == null }
            val v = text()!!
            v.tapMarkdownAt(v.text.toString().indexOf(word))
        }
        for ((index, link) in listOf("Kitchen" to "k%C3%BCche", "Room" to "Upper%20floor").withIndex()) {
            tap(link.first)
            assertEquals(link.first, "$base/wall-test/${link.second}", host.locations.last())
            assertEquals(link.first, index + 1, vitroView(page).currentViewIndex)
            page.goBack()
            awaitMain("back to start") { host.locations.last() == start }
        }
        for (label in listOf("Open", "Local")) {
            tap(label)
            assertEquals(label, "In the kitchen", openPopUp(page))
            assertEquals("$start#k%C3%BCche", host.locations.last())
            page.goBack()
            awaitMain("pop-up closed") { openPopUp(page) == null && host.locations.last() == start }
        }
        tap("Web")
        awaitMain("web view opened") { fb.opens.any { it.background == Color.BLACK } }
        assertEquals("$base/wall-test/K%C3%BCche%20plan", fb.fallbackPage().loads.single())
    }

    @Test fun popUpsVitroDrawsOpenOverTheNativeViewAndAddNoBackStep() {
        val own = "$base/wall-test/own"
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/own")
        awaitMain("on own") { host.locations.lastOrNull() == own }
        for ((hash, inside) in listOf("#bath" to "In the bath", "#hall" to "In the hall")) {
            assertEquals(null, openPopUp(page))
            tapNavigate(page, "/wall-test/own$hash")
            assertEquals(inside, openPopUp(page))
            assertEquals("$own$hash", host.locations.last())
            page.goBack()
            assertEquals(null, openPopUp(page))
            assertEquals("Back takes the hash off", own, host.locations.last())
        }
        // One link after another swaps them; the same one again closes it.
        tapNavigate(page, "/wall-test/own#bath")
        tapNavigate(page, "/wall-test/own#hall")
        assertEquals("In the hall", openPopUp(page))
        tapNavigate(page, "/wall-test/own#hall")
        assertEquals(null, openPopUp(page))
        assertEquals(own, host.locations.last())
        // A bare hash, as most dashboards write it, and a bare #, which closes what's open.
        tapNavigate(page, "#bath")
        assertEquals("In the bath", openPopUp(page))
        assertEquals("$own#bath", host.locations.last())
        tapNavigate(page, "#")
        assertEquals(null, openPopUp(page))
        page.goBack()
        awaitMain("back to the view before") { host.locations.last() == start }
        assertTrue("HA's frontend was never needed", fb.opens.none { it.background == Color.BLACK })
    }

    /** A card in the pop-up links to History or Activity: Vitro's own panel takes the page, and the pop-up lets go of it. */
    @Test fun aNativePanelOpenedFromAPopUpClosesIt() {
        val own = "$base/wall-test/own"
        // The panels open natively only beside a frontend that runs already: it has their saved filters.
        val fb = RecordingEngine().also { it.started = settings }
        val page = readyPage(fb, own)
        for (path in listOf("/logbook", "/history")) {
            tapNavigate(page, "/wall-test/own#bath")
            assertEquals("In the bath", openPopUp(page))
            tapNavigate(page, path)
            awaitMain("$path open") { dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(page)) }
            assertEquals(null, vitroView(page).popUps.sheet)
            vitroView(page).popUps.onAddress!!.invoke(own) // a close that comes late
            assertEquals("the panel's address stays", "$base$path", host.locations.last()!!.substringBefore('?'))
            assertTrue("and the panel", dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(page)))
            page.goBack()
            awaitMain("back on own") { host.locations.last() == own }
            assertEquals(null, openPopUp(page))
        }
    }

    @Test fun closingQuickBarReturnsToTheChipInsideItsPopUp() = searchOverPopUp(chip = true)

    @Test fun backFromAToolbarActionRestoresThePopUpToo() = searchOverPopUp(chip = false)

    private fun searchOverPopUp(chip: Boolean) {
        server.dashboardConfig = JSONObject("""{"views":[
            {"path":"start","cards":[{"type":"tile","entity":"light.lounge_lamp"}]},
            {"path":"living","cards":[{"type":"tile","entity":"light.lounge_lamp"},
                {"type":"custom:bubble-card","card_type":"pop-up","hash":"#kitchen","name":"Kitchen","cards":[
                    {"type":"custom:mushroom-chips-card","chips":[{"type":"quickbar"}]},
                    {"type":"tile","entity":"light.lounge_lamp","name":"In the kitchen"}]}]}
        ]}""")
        val fb = RecordingEngine()
        val page = readyPage(fb)
        tapNavigate(page, "/wall-test/living#kitchen")
        assertEquals("In the kitchen", openPopUp(page))
        val view = vitroView(page)
        if (chip) {
            val chips = ParityViews.all(view.popUps.sheet!!).filterIsInstance<MushroomChipsCardView>().single()
            assertTrue(chips.getChildAt(0).performClick())
        } else view.header.invokeAction(HeaderAction.SEARCH)
        idle()
        val web = fb.fallbackPage()
        assertEquals("no pop-up behind HA's dialog", listOf(living), web.loads)
        val ha = fb.fallbackOpen().host
        val port = object : PagePort {
            override val topLevel = true
            override val url = living
            override fun post(message: JSONObject) {
                if (message.has("seq")) ha.onPortMessage(this, JSONObject().put("type", "recorder").put("seq", message.getInt("seq")))
            }
        }
        ha.onLocationChange(living)
        ha.onConnect(port)
        ha.onPortMessage(port, JSONObject().put("type", "ready"))
        if (chip) ha.onPortMessage(port, JSONObject().put("type", "headerClosed")) else page.goBack()
        awaitMain("the native dashboard is back") { view.isShown }
        assertEquals("$living#kitchen", host.locations.last())
        assertNative(page, web)
        assertEquals("In the kitchen", openPopUp(page))
        page.goBack()
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals("no extra history entry from the handoff", start, host.locations.last())
    }

    @Test fun aPopUpVitroDrawsOpensWithItsViewAndStaysThroughAReload() {
        val own = "$base/wall-test/own"
        val fb = RecordingEngine()
        val page = readyPage(fb, "$own#bath")
        assertEquals("In the bath", openPopUp(page))
        assertEquals("$own#bath", host.locations.last())
        page.reload()
        awaitMain("ready again") { host.messages("ready").isNotEmpty() }
        assertEquals("In the bath", openPopUp(page))
        // From another view, and away again: closed, and no Back step brings it back.
        tapNavigate(page, "/wall-test/other")
        awaitMain("on other") { host.locations.last() == other }
        assertEquals(null, openPopUp(page))
        tapNavigate(page, "/wall-test/own#hall")
        awaitMain("on own") { host.locations.last() == "$own#hall" }
        assertEquals("In the hall", openPopUp(page))
        tapNavigate(page, "/wall-test/other")
        awaitMain("on other again") { host.locations.last() == other }
        page.goBack()
        awaitMain("back on own") { host.locations.last()!!.startsWith(own) }
        assertEquals(own, host.locations.last())
        assertEquals(null, openPopUp(page))
        assertTrue("HA's frontend was never needed", fb.opens.none { it.background == Color.BLACK })
    }

    @Test fun sameViewPopUpLinkOpensInFrontendAndCloseLeavesCleanBackHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living")
        awaitMain("on living") { host.locations.lastOrNull() == living }

        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$living#kitchen"), fp.loads.toList())
        assertFallback(page, fp)

        // HA's page reporting the pop-up URL stays in fallback (must not hand back while open).
        fpHost.onLocationChange("$living#kitchen")
        settleHandoff()
        assertFallback(page, fp)

        // Closing the pop-up in HA removes the hash -> hands back to native `living`.
        fpHost.onLocationChange(living)
        awaitMain("back to native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())

        // Back from `living` must go to `start` (neither reopening `#kitchen` nor repeating `living`).
        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals(start, host.locations.last())
        assertEquals(listOf("$living#kitchen"), fp.loads.toList())
    }

    @Test fun backWhileSameViewPopUpIsOpenReturnsToViewWithoutReopeningPopUp() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living")
        awaitMain("on living") { host.locations.lastOrNull() == living }

        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)
        assertTrue("Back available while pop-up is open", page.canGoBack)

        // Back closes the pop-up and returns to `living`.
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())

        // Second Back goes to `start`.
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())
    }

    @Test fun crossViewPopUpLinkOpensInFrontendAndHandlesCloseAndBack() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/other")
        awaitMain("on other") { host.locations.lastOrNull() == other }

        // Cross-view to `living#kitchen` (same dashboard).
        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$living#kitchen"), fp.loads.toList())
        assertFallback(page, fp)

        // Closing pop-up lands natively on `living`; Back then goes to `other`.
        fpHost.onLocationChange(living)
        awaitMain("back to native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals(other, host.locations.last())

        // Re-open cross-view pop-up and press Back while open -> returns directly to `other`.
        tapNavigate(page, "/wall-test/living#kitchen")
        settleHandoff()
        assertFallback(page, fp)
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
    }

    @Test fun crossDashboardPopUpLinkAndUnloadedDashboardNavigationDoNotBounce() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)

        // Cross-dashboard link to `/dash-b/room#lights` (dash-b not loaded yet).
        tapNavigate(page, "/dash-b/room#lights")
        awaitMain("dash-b pop-up opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$base/dash-b/room#lights"), fp.loads.toList())
        assertFallback(page, fp)

        // Reporting the pop-up URL again must not bounce back to Vitro.
        fpHost.onLocationChange("$base/dash-b/room#lights")
        settleHandoff()
        assertFallback(page, fp)
        assertEquals(1, fp.loads.size)

        // Inside HA, user moves to `/dash-c/room#lamp` whose config Vitro doesn't have yet:
        // hands back once so showConfig fetches dash-c, then opens dash-c/room#lamp once with no bounce.
        fpHost.onLocationChange("$base/dash-c/room#lamp")
        awaitMain("dash-c pop-up loaded") { fp.loads.lastOrNull() == "$base/dash-c/room#lamp" }
        assertFallback(page, fp)
        val loadsAfterDashC = fp.loads.size
        fpHost.onLocationChange("$base/dash-c/room#lamp")
        settleHandoff()
        assertFallback(page, fp)
        assertEquals("no bounce loop on dash-c", loadsAfterDashC, fp.loads.size)
    }

    @Test fun coldStartAndReloadOnPopUpUrlOpenInFrontend() {
        val fb = RecordingEngine()
        val page = page(engine(fb))
        page.load("$living#kitchen")
        awaitMain("cold start opened fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        assertEquals(listOf("$living#kitchen"), fp.loads.toList())
        assertFallback(page, fp)

        // Back from a cold-start pop-up closes it onto the bare native view.
        assertTrue("Back closes cold-start pop-up", page.canGoBack)
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())

        // Explicit load of `$living#kitchen` from native `living` opens the pop-up again;
        // calling `page.reload()` while on the pop-up returns to the native view cleanly.
        page.load("$living#kitchen")
        settleHandoff()
        assertFallback(page, fp)
        assertEquals(listOf("$living#kitchen", "$living#kitchen"), fp.loads.toList())
        page.reload()
        settleHandoff()
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
    }

    @Test fun hostNavigationAwayFromOpenPopUpKeepsPopUpOutOfBackHistory() {
        // Finding 2d: `living#kitchen` open, host navigates to `other`, Back -> `living` (never `living#kitchen`).
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living")
        awaitMain("on living") { host.locations.lastOrNull() == living }
        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        assertFallback(page, fp)

        page.load(other)
        settleHandoff()
        assertNative(page, fp)
        assertEquals(other, host.locations.last())

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals("Back from other goes to living, not living#kitchen", living, host.locations.last())
        assertEquals("pop-up was not reopened", listOf("$living#kitchen"), fp.loads.toList())
    }

    @Test fun fragmentPreservedWhenHaDrawsTargetViewAndHeaderTabTapDoesNotMatchStaleFragment() {
        // Finding 3: a view HA already draws (unsupported card) that also has a `#kitchen` pop-up keeps `#kitchen`.
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/web-popup#kitchen")
        awaitMain("web-popup opened in fallback") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertEquals(listOf("$base/wall-test/web-popup#kitchen"), fp.loads.toList())

        // Finding 2 (re-review): close pop-up on view HA draws, go to native `other`, Back loads plain `web-popup` (no `#kitchen`).
        fpHost.onLocationChange("$base/wall-test/web-popup")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(other)
        awaitMain("handed back to native other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())
        page.goBack()
        awaitMain("Back reopened plain web-popup in fallback") { fp.loads.size == 2 }
        assertEquals("Back must not reopen #kitchen on web-popup", "$base/wall-test/web-popup", fp.loads.last())
        page.goBack()
        settleHandoff()
        assertNative(page, fp)
        assertEquals("second Back returns to start", start, host.locations.last())

        // Finding 4: sitting on `other#kitchen` (unmatched fragment on `other`), tapping the header tab for `living`
        // (which has `#kitchen`) must open native `living`, NOT hand off `other#kitchen` to HA.
        page.load(other)
        settleHandoff()
        tapNavigate(page, "#kitchen")
        settleHandoff()
        assertNative(page, fp)
        assertEquals("$other#kitchen", host.locations.last())
        val loadsBeforeTab = fp.loads.size
        assertTrue(vitroView(page).openViewAsTab("living"))
        idle()
        settleHandoff()
        assertNative(page, fp)
        assertEquals("header tab opened native living", living, host.locations.last())
        assertEquals("header tab did not trigger fallback", loadsBeforeTab, fp.loads.size)
    }

    @Test fun navigationReplaceWithPopUpSkipsReplacedViewInBackHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/other")
        awaitMain("on other") { host.locations.lastOrNull() == other }

        tapNavigate(page, "/wall-test/living#kitchen", replace = true)
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertFallback(page, fp)

        // Close pop-up -> lands on `living`; Back skips `other` and returns to `start`.
        fpHost.onLocationChange(living)
        awaitMain("native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())
    }

    @Test fun unmatchedFragmentsAndViewsWithoutPopUpsStayNative() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        // View with no pop-ups: fragment stays native.
        tapNavigate(page, "/wall-test/other#section")
        settleHandoff()
        assertTrue("no fallback for view without pop-ups", fb.opens.none { it.background == Color.BLACK })
        assertEquals(View.VISIBLE, vitroView(page).visibility)

        // View WITH pop-up `#kitchen`, but link targets `#unknown` (different hash): stays native.
        tapNavigate(page, "/wall-test/living#unknown")
        settleHandoff()
        assertTrue("no fallback for unmatched fragment", fb.opens.none { it.background == Color.BLACK })
        assertEquals(View.VISIBLE, vitroView(page).visibility)

        // Same-view unmatched fragment stays native too.
        tapNavigate(page, "/wall-test/living#still-unknown")
        settleHandoff()
        assertTrue("no fallback for same-view unmatched fragment", fb.opens.none { it.background == Color.BLACK })
        assertEquals(View.VISIBLE, vitroView(page).visibility)
    }

    @Test fun fallbackHandsBackWhenFragmentDoesNotMatchAPopUpOnThatView() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertFallback(page, fp)

        // HA navigates to an unmatched fragment on `living`: hands back to Vitro natively.
        fpHost.onLocationChange("$living#not-a-popup")
        awaitMain("handed back to native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
    }

    @Test fun navigatingAwayFromPopUpInFrontendKeepsOriginViewInBackHistory() {
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        tapNavigate(page, "/wall-test/living")
        awaitMain("on living") { host.locations.lastOrNull() == living }

        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertFallback(page, fp)

        // Inside HA, user navigates from `living#kitchen` to `other`: hands back to `other`,
        // and Back goes to `living` (without reopening `#kitchen`), then to `start`.
        fpHost.onLocationChange(other)
        awaitMain("handed back to native other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())

        page.goBack()
        idle()
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals(start, host.locations.last())
    }

    @Test fun linkInsideCrossViewPopUpToThirdViewReturnsToPlainPopUpViewOnBack() {
        // From native A (`start`) open cross-view `B#kitchen` (`living#kitchen`, Vitro draws `living`),
        // tap a link inside the pop-up to native C (`other`) -> Back must go to plain `living`, then `start`.
        val fb = RecordingEngine()
        val page = readyPage(fb, start)

        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("fallback opened") { fb.opens.any { it.background == Color.BLACK } }
        val fp = fb.fallbackPage()
        val fpHost = fb.fallbackOpen().host
        assertFallback(page, fp)

        fpHost.onLocationChange(other)
        awaitMain("handed back to native other") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(other, host.locations.last())

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals("Back from C goes to plain B (living), not A", living, host.locations.last())
        assertEquals("pop-up was not reopened", listOf("$living#kitchen"), fp.loads.toList())

        page.goBack()
        idle()
        assertNative(page, fp)
        assertEquals("second Back goes to A (start)", start, host.locations.last())
        assertFalse("no extra history entries left", page.canGoBack)

        // Closing the pop-up directly from A -> B#kitchen -> B still goes straight to A on Back with no doubled B.
        tapNavigate(page, "/wall-test/living#kitchen")
        settleHandoff()
        assertFallback(page, fp)
        fpHost.onLocationChange(living)
        awaitMain("back to native living") { vitroView(page).visibility == View.VISIBLE }
        assertNative(page, fp)
        assertEquals(living, host.locations.last())
        page.goBack()
        idle()
        assertEquals("closing pop-up then Back goes to A without doubling B", start, host.locations.last())
        assertFalse("no doubled B in history", page.canGoBack)
    }

    @Test fun fragmentWithoutBubbleResourceDoesNotUsePopUpHandoffAndPreservesFragmentOnBubbleFallback() {
        server.resources = JSONArray()
        val fb = RecordingEngine()
        val page = readyPage(fb, start)
        // Without Bubble in resources, `living` (which contains a Bubble pop-up card) goes to HA via BubbleFallback
        // (for `extra_module_url` setups), NOT FrontendLinks.popUpReason(), and keeps `#kitchen` (Finding 3).
        val livingView = LovelaceParser.parseDashboard(JSONObject(WALL_DASHBOARD)).views[2]
        assertFalse(FrontendLinks.opensPopUp("$living#kitchen", livingView, IslandScripts.of(emptyList())))
        assertTrue("no native pop-up or known script to claim the link", vitroView(page).popUps.linkHashes(livingView).isEmpty())
        tapNavigate(page, "/wall-test/living#kitchen")
        awaitMain("BubbleFallback opened living#kitchen") { fb.opens.any { it.background == Color.BLACK } }
        assertEquals(listOf("$living#kitchen"), fb.fallbackPage().loads.toList())
    }

    @Test fun theFrontendOnlyGetsAPopUpWhoseNameMatchesTheBrowserHash() {
        server.dashboardConfig = JSONObject(WALL_DASHBOARD.replace("#kitchen", "#küche"))
        val fb = RecordingEngine()
        val page = readyPage(fb)
        tapNavigate(page, "/wall-test/living#k%C3%BCche")
        assertNative(page)
        assertFalse("Bubble compares the encoded browser hash verbatim", fb.opens.any { it.background == Color.BLACK })
        assertNull(vitroView(page).popUps.sheet)
    }

    @Test fun bubbleHashMatchingUsesTheBrowserSpellingAndWalksContainers() {
        val withBubble = IslandScripts.of(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")))
        val withoutBubble = IslandScripts.of(emptyList())

        fun viewOf(cardsJson: String, sections: Boolean = false): dev.glassworks.engine.vitro.model.ViewConfig {
            val body = if (sections) """{"type":"sections","sections":[{"cards":$cardsJson}]}""" else """{"cards":$cardsJson}"""
            return LovelaceParser.parseDashboard(JSONObject("""{"views":[$body]}""")).views.single()
        }

        // The frontend compares the browser hash verbatim. Only a native pop-up accepts both spellings.
        val edgeView = viewOf("""[
            {"type":"custom:bubble-card","card_type":"pop-up","hash":"#lights%20on"},
            {"type":"custom:bubble-card","card_type":"pop-up","hash":"#k\u00fcche"},
            {"type":"custom:bubble-card","card_type":"pop-up","hash":"#k%C3%BCche-enc"},
            {"type":"custom:bubble-card","card_type":"pop-up","hash":"missing-sharp"},
            {"type":"custom:bubble-card","card_type":"pop-up","hash":""},
            {"type":"custom:bubble-card","card_type":"pop-up","hash":null},
            {"type":"custom:bubble-card","card_type":"pop-up"},
            {"type":"custom:bubble-card","card_type":"button","hash":"#button-not-popup"}
        ]""")
        assertTrue(FrontendLinks.opensPopUp("$living#lights%20on", edgeView, withBubble))
        assertFalse("missing Bubble resource", FrontendLinks.opensPopUp("$living#lights%20on", edgeView, withoutBubble))
        assertFalse("case sensitive", FrontendLinks.opensPopUp("$living#Lights%20on", edgeView, withBubble))
        assertFalse("a literal config cannot match browser location.hash", FrontendLinks.opensPopUp("$living#k\u00fcche", edgeView, withBubble))
        assertFalse(FrontendLinks.opensPopUp("$living#k%c3%bcche", edgeView, withBubble))
        assertFalse("decode only once", FrontendLinks.opensPopUp("$living#k%25C3%25BCche", edgeView, withBubble))
        assertFalse("plus stays a plus", FrontendLinks.opensPopUp("$living#lights+on", edgeView, withBubble))
        assertTrue("browser-encoded config #k%C3%BCche-enc matches #küche-enc", FrontendLinks.opensPopUp("$living#k\u00fcche-enc", edgeView, withBubble))
        assertFalse("unprefixed config hash never matches", FrontendLinks.opensPopUp("$living#missing-sharp", edgeView, withBubble))
        assertFalse("bare # has empty location.hash", FrontendLinks.opensPopUp("$living#", edgeView, withBubble))
        assertFalse("no fragment", FrontendLinks.opensPopUp(living, edgeView, withBubble))
        assertFalse("non-pop-up bubble card", FrontendLinks.opensPopUp("$living#button-not-popup", edgeView, withBubble))

        // Walks nested containers and sections views.
        val popUp = """{"type":"custom:bubble-card","card_type":"pop-up","hash":"#nested"}"""
        val containers = listOf(
            """[{"type":"vertical-stack","cards":[$popUp]}]""",
            """[{"type":"horizontal-stack","cards":[$popUp]}]""",
            """[{"type":"grid","cards":[$popUp]}]""",
            """[{"type":"conditional","conditions":[],"card":$popUp}]""",
            """[{"type":"custom:mod-card","card":$popUp}]""",
            """[{"type":"custom:stack-in-card","cards":[$popUp]}]""",
            """[{"type":"custom:vertical-stack-in-card","cards":[$popUp]}]""",
            """[{"type":"custom:layout-card","cards":[$popUp]}]""",
        )
        for (c in containers) {
            assertTrue("container $c", FrontendLinks.opensPopUp("$living#nested", viewOf(c), withBubble))
        }
        assertTrue("sections view", FrontendLinks.opensPopUp("$living#nested", viewOf("""[{"type":"vertical-stack","cards":[$popUp]}]""", sections = true), withBubble))
    }

    private companion object {
        const val WALL_DASHBOARD = """{
            "title": "Wall",
            "views": [
                {"title": "Start", "path": "start", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Other", "path": "other", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                {"title": "Living", "path": "living", "cards": [
                    {"type": "tile", "entity": "light.lounge_lamp"},
                    {"type": "vertical-stack", "cards": [
                        {"type": "custom:bubble-card", "card_type": "pop-up", "popup_mode": "centered", "hash": "#kitchen", "name": "Kitchen"},
                        {"type": "tile", "entity": "light.lounge_lamp"}
                    ]}
                ]},
                {"title": "Own", "path": "own", "cards": [
                    {"type": "tile", "entity": "light.lounge_lamp"},
                    {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#bath", "name": "Bath", "cards": [
                        {"type": "tile", "entity": "light.lounge_lamp", "name": "In the bath"}
                    ]},
                    {"type": "vertical-stack", "cards": [
                        {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#hall", "name": "Hall"},
                        {"type": "tile", "entity": "light.lounge_lamp", "name": "In the hall"}
                    ]}
                ]},
                {"title": "Web PopUp", "path": "web-popup", "cards": [
                    {"type": "map"},
                    {"type": "vertical-stack", "cards": [
                        {"type": "custom:bubble-card", "card_type": "pop-up", "popup_mode": "centered", "hash": "#kitchen", "name": "Kitchen"},
                        {"type": "tile", "entity": "light.lounge_lamp"}
                    ]}
                ]}
            ]
        }"""

        const val DASH_B = """{
            "title": "Dash B",
            "views": [
                {"title": "Room", "path": "room", "cards": [
                    {"type": "custom:bubble-card", "card_type": "pop-up", "popup_mode": "centered", "hash": "#lights", "name": "Lights", "cards": [
                        {"type": "tile", "entity": "light.lounge_lamp"}
                    ]}
                ]}
            ]
        }"""

        const val DASH_C = """{
            "title": "Dash C",
            "views": [
                {"title": "Room", "path": "room", "cards": [
                    {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#lamp", "name": "Lamp"}
                ]}
            ]
        }"""
    }
}
