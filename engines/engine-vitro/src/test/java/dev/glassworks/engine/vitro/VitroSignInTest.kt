/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * The page and the panel's sign-in ([VitroSignIn], [dev.glassworks.engine.vitro.data.HaWsTransport]'s token handling):
 * a token refresh that fails for a moment after Home Assistant refused the cached token is waited out, never handed to
 * the sign-in (the panel is still signed in, so its sign-in screen never shows and nothing would load the page again);
 * a refresh that finds the panel signed out still hands off; a hand-off while still signed in tries again after a wait;
 * and a new sign-in for the dashboard on screen connects again as that sign-in, rather than running on as the old user.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroSignInTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:Rule val lockOrder = LockOrderChecks()

    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private val authorize = "$base/auth/authorize"
    private var settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = living)
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private var page: Page? = null
    private var engine: VitroEngine? = null

    /** What the provider hands out: the plain (cached) answer, and a forced refresh's. */
    @Volatile private var cached: HaToken = HaToken.Ok(FakeHaServer.TOKEN)
    @Volatile private var refreshed: HaToken = HaToken.Ok(FakeHaServer.TOKEN)
    private val forcedCalls = AtomicInteger(0)

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun tearDown() {
        runCatching { engine?.islandServer?.stop() }
        page?.let { p -> runCatching { client(p)?.close() } }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, timeoutMs: Long = 10_000, cond: () -> Boolean) =
        awaitCondition(message, timeoutMs = timeoutMs, tick = { idle() }, cond = cond)

    /** Real time for the socket's threads, with the main thread kept running. */
    private fun runFor(ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) { idle(); Thread.sleep(50) }
    }

    private fun client(p: Page): HaDashboardClient? =
        p.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(p) as HaDashboardClient?

    private fun vitroView(p: Page): VitroView = (p.view as ViewGroup).getChildAt(0) as VitroView

    private fun auths() = server.commands("auth").map { it.optString("access_token") }

    /** Connections that got as far as following the entities: each one HA accepted. */
    private fun started() = server.commands("subscribe_entities").size

    private fun readyPage(keepAliveMs: Long? = null): Page {
        val e = VitroEngine(
            fallback = fallback, settings = { settings },
            tokenProvider = { force, done -> if (force) { forcedCalls.incrementAndGet(); done(refreshed) } else done(cached) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engine = it }
        keepAliveMs?.let { e.keepAliveMs = it }
        val p = e.open(activity, host, Color.BLACK).also { page = it; idle() }
        p.load(living)
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        return p
    }

    // ---- A rejected token, and a refresh that fails ----

    @Test fun aRefreshThatFailsForAMomentAfterARejectedTokenReconnectsAfterABackoff() {
        val p = readyPage()
        val connects = server.connectUrls.size
        val before = started()
        // The cached token has expired at HA (an HA restart, a clock that stepped back), and the one forced refresh
        // fails on a network blip or a slow HA; the next one works.
        server.acceptedTokens = setOf("fresh-token")
        refreshed = HaToken.Transient("timeout")
        server.dropConnection()
        awaitMain("the failed refresh") { forcedCalls.get() >= 1 }
        refreshed = HaToken.Ok("fresh-token")
        awaitMain("connected again with the fresh token") { auths().lastOrNull() == "fresh-token" && started() > before }
        assertFalse("no hand-off to the sign-in: ${host.locations}", host.locations.contains(authorize))
        assertNotNull("the page keeps a client", client(p))
        assertTrue("a reconnect, after the drop: ${server.describe()}", server.connectUrls.size > connects)
        // The refused token isn't sent again: the retry refreshes first.
        assertEquals("the expired token went once, after the drop: ${auths()}", 1, auths().drop(1).count { it == FakeHaServer.TOKEN })
    }

    @Test fun aSignInHandOffWhileHistoryShowsClosesTheOldUsersHistory() {
        fallback.started = settings // Start with a native History panel on a warm runtime.
        val p = readyPage()
        p.load("$base/history?entity_id=light.lounge_lamp")
        idle()
        assertTrue(dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(p)))
        // The sign-in is gone: HA asks for one, and the client that read the panel's history ends with it.
        server.acceptedTokens = setOf("fresh-token")
        refreshed = HaToken.SignedOut("invalid_grant")
        cached = HaToken.SignedOut("not signed in")
        server.dropConnection()
        awaitMain("sign-in hand-off") { host.locations.contains(authorize) }
        assertNull(client(p))
        assertFalse("no panel left on the old sign-in", dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(p)))
    }

    @Test fun aRefreshThatFindsThePanelSignedOutStillHandsOff() {
        val p = readyPage()
        server.acceptedTokens = setOf("fresh-token")
        // HA refused the refresh token (invalid_grant): the core deleted the sign-in, and says so from now on.
        refreshed = HaToken.SignedOut("invalid_grant")
        cached = HaToken.SignedOut("not signed in")
        server.dropConnection()
        awaitMain("sign-in hand-off") { host.locations.contains(authorize) }
        val connects = server.connectUrls.size
        assertNull("the page has no client after the hand-off", client(p))
        // Signed out: the core's sign-in screen loads the page once the panel is signed in again. No retry meanwhile.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(VitroSignIn.MAX_RETRY_MS * 2))
        runFor(500)
        assertEquals("no reconnect while signed out", connects, server.connectUrls.size)
        assertNull(client(p))
    }

    @Test fun aHandOffWhileStillSignedInConnectsAgainAfterAWait() {
        val p = readyPage()
        // HA refuses even a freshly refreshed token (as the probe's: HA's own view of the sign-in, not the panel's).
        server.acceptedTokens = emptySet()
        refreshed = HaToken.Ok("fresh-token")
        server.dropConnection()
        awaitMain("sign-in hand-off") { host.locations.contains(authorize) }
        val connects = server.connectUrls.size
        val before = started()
        // The panel is still signed in, so its sign-in screen never shows: the page tries again itself, not at once.
        runFor(300)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(VitroSignIn.FIRST_RETRY_MS - 1_000))
        runFor(300)
        assertEquals("no retry before the wait", connects, server.connectUrls.size)
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "fresh-token")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
        awaitMain("connected again") { client(p) != null && started() > before }
        assertTrue(server.connectUrls.size > connects)
    }

    // ---- A new sign-in ----

    @Test fun aNewSignInForTheSameDashboardConnectsAgainAsTheNewUser() {
        signInAsMember(emptyList())
    }

    @Test fun aNewSignInRefusesTheOldDashboardWhenConfigComesFirst() {
        signInAsMember(listOf("lovelace/config", "get_panels", "auth/current_user"))
    }

    @Test fun aNewSignInRefusesTheOldDashboardWhenAccessComesFirst() {
        signInAsMember(listOf("auth/current_user", "get_panels", "lovelace/config"))
    }

    private fun signInAsMember(order: List<String>) {
        server.panelRequireAdmin["wall-test"] = true
        val fb = fallback
        val p = readyPage()
        server.holdTypes.addAll(order)
        val connects = server.connectUrls.size
        assertEquals(listOf(FakeHaServer.TOKEN), auths())
        // The panel is signed in again from Manage, as another Home Assistant user who isn't an administrator. The core
        // stores the new sign-in, caches its token, and loads the same dashboard again.
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "kid-token")
        server.currentUser = JSONObject("""{"id": "kid-user", "name": "Kid", "is_owner": false, "is_admin": false}""")
        cached = HaToken.Ok("kid-token", signIn = 1)
        refreshed = HaToken.Ok("kid-token", signIn = 1)
        p.load(living)
        awaitMain("connected again as the new sign-in") { auths().lastOrNull() == "kid-token" }
        assertTrue("a new connection: ${server.describe()}", server.connectUrls.size > connects)
        awaitMain("the new sign-in's requests") { order.all { server.commands(it).size >= 2 } }
        assertNull(vitroView(p).dashboard)
        assertEquals(0, vitroView(p).contentHost.childCount)
        order.forEach(server::release)
        awaitMain("the admin-only dashboard goes to HA's frontend") { fb.pages.any { it.loads.isNotEmpty() } }
        // Only HA's root can route to the new user's default. The old address can return a bare 404.
        assertEquals(listOf("$base/"), fb.pages.flatMap { it.loads })
        assertEquals("kid-user", client(p)?.currentUser?.optString("id"))
    }

    @Test fun aNewSignInDropsTheOldUsersStatesAndViewsBeforeItConnects() {
        val p = readyPage()
        val store = p.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(p) as EntityStore
        assertNotNull("the old user's states", store["light.lounge_lamp"])
        assertNotNull("the old user's dashboard", vitroView(p).dashboard)
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "hall", "name": "Hall"}]"""))
        // The new sign-in's connection can't reach HA yet: nothing of the new user arrives meanwhile, so whatever the
        // page still holds is the old user's.
        server.refuseConnections = true
        cached = HaToken.Ok("kid-token", signIn = 1)
        p.load(living)
        idle()
        assertNotNull("a new client, connecting as the new sign-in", client(p))
        assertNull("no state of the old user's stays", store["light.lounge_lamp"])
        assertNull("no view built from them stays", vitroView(p).dashboard)
        assertFalse("no area card says an area is missing before the new sign-in's areas are in", HaDisplay.areasIn)
        assertTrue("the old user's areas go", HaDisplay.areas.isEmpty())
    }

    /** A question still open belongs to the Home Assistant it was asked for: its OK could unlock the next one's door. */
    private fun openQuestionsGoWhen(keepAliveMs: Long? = null, change: (Page) -> Unit) {
        val p = readyPage(keepAliveMs = keepAliveMs)
        val sent = ArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { d, s, _, _ -> sent += "$d.$s" },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        try {
            ctx.performAction(ActionConfig.parse(JSONObject("""{"action": "toggle", "confirmation": {"text": "Sure?"}}""")), "switch.kettle")
            HaCodeDialog.ask(ctx, "text", "Unlock", "Unlock") { sent += "lock.unlock $it" }
            idle()
            val question = HaConfirmDialog.lastShown!!
            val code = HaCodeDialog.lastShown!!
            val ok = HaConfirmDialog.lastView!!.confirmButton
            assertTrue(question.isShowing && code.isShowing)
            change(p)
            idle()
            assertFalse("the confirmation went", question.isShowing)
            assertFalse("the code dialog went", code.isShowing)
            ok.performClick()
            idle()
            assertEquals(emptyList<String>(), sent)
        } finally {
            HaConfirmDialog.forget()
            HaCodeDialog.closeFor(activity)
            HaCodeDialog.lastView = null
        }
    }

    @Test fun aNewSignInClosesTheLastOnesQuestions() = openQuestionsGoWhen { p ->
        server.refuseConnections = true
        cached = HaToken.Ok("kid-token", signIn = 1)
        p.load(living)
    }

    @Test fun signOutWithAsyncTokenProviderClearsImmediatelyAndDoesNotReuseViewsOnLoad() {
        val authExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        val holdSignOut = java.util.concurrent.CountDownLatch(1)
        val signOutAsked = java.util.concurrent.CountDownLatch(1)
        var blockAsync = false
        try {
            val e = VitroEngine(
                fallback = fallback, settings = { settings },
                tokenProvider = { force, done ->
                    authExec.execute {
                        if (blockAsync) {
                            signOutAsked.countDown()
                            holdSignOut.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        if (force) { forcedCalls.incrementAndGet(); done(refreshed) } else done(cached)
                    }
                },
                socketFactory = server::connect,
                testDashboard = { null },
            ).also { engine = it }
            val p = e.open(activity, host, Color.BLACK).also { page = it; idle() }
            p.load(living)
            awaitMain("first ready") { host.messages("ready").isNotEmpty() }
            val vv = vitroView(p)
            val store = p.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(p) as EntityStore
            assertNotNull(vv.dashboard)
            assertTrue(vv.contentHost.childCount > 0)
            assertNotNull(store["light.lounge_lamp"])
            val readiesBefore = host.messages("ready").size
            // Production authListener(false) calls page.onSignedOut() then page.load(prefs.url) while token lookup is async.
            cached = HaToken.SignedOut("not signed in")
            refreshed = HaToken.SignedOut("not signed in")
            blockAsync = true
            p.onSignedOut()
            assertNull("client retired immediately on sign-out", client(p))
            assertNull("shown dashboard cleared before async token answers", vv.dashboard)
            assertEquals("all views dropped immediately", 0, vv.contentHost.childCount)
            assertNull("entity store cleared immediately", store["light.lounge_lamp"])
            p.load(living)
            idle()
            assertTrue("new client asked async provider", signOutAsked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertNull("load while signed out must not reuse old views", vv.dashboard)
            assertEquals("same-dashboard shortcut did not fire", readiesBefore, host.messages("ready").size)
            holdSignOut.countDown()
            awaitMain("async SignedOut hands off to /auth/authorize") { host.locations.lastOrNull() == authorize && client(p) == null }
            // Signing back in connects a fresh client and loads the dashboard again.
            blockAsync = false
            server.acceptedTokens = setOf(FakeHaServer.TOKEN, "new-token")
            cached = HaToken.Ok("new-token", signIn = 2)
            refreshed = HaToken.Ok("new-token", signIn = 2)
            p.load(living)
            awaitMain("signed back in") { host.messages("ready").size > readiesBefore && vv.dashboard != null }
            assertEquals("new-token", auths().last())
        } finally {
            holdSignOut.countDown()
            authExec.shutdownNow()
        }
    }

    @Test fun signOutWhileSocketIsConnectedIsCaughtByPeriodicTokenCheck() {
        val p = readyPage(keepAliveMs = 100)
        val vv = vitroView(p)
        val store = p.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(p) as EntityStore
        assertNotNull(vv.dashboard)
        // A transient Keystore outage must NOT disconnect a running panel.
        cached = HaToken.Transient("keystore_unavailable")
        refreshed = HaToken.Transient("keystore_unavailable")
        runFor(350)
        assertNotNull("transient outage keeps client connected", client(p))
        assertNotNull("transient outage keeps dashboard on screen", vv.dashboard)
        assertFalse("transient outage never hands off to sign-in", host.locations.contains(authorize))
        // A real sign-out does retire the client and clear views.
        cached = HaToken.SignedOut("not signed in")
        refreshed = HaToken.SignedOut("not signed in")
        awaitMain("periodic check retires signed-out client") { client(p) == null }
        assertNull(vv.dashboard)
        assertEquals(0, vv.contentHost.childCount)
        assertNull(store["light.lounge_lamp"])
        assertEquals(authorize, host.locations.last())
    }

    @Test fun signOutWhileSocketIsConnectedClosesOpenQuestions() = openQuestionsGoWhen(keepAliveMs = 100) { p ->
        cached = HaToken.SignedOut("not signed in")
        refreshed = HaToken.SignedOut("not signed in")
        awaitMain("periodic sign-out retires client") { client(p) == null }
    }

    @Test fun signOutAndNewUserClearBackHistory() {
        server.dashboardConfig = JSONObject(
            """{"title":"Test Home","views":[
              {"title":"Living","path":"living","type":"sections","sections":[{"type":"grid","cards":[{"type":"tile","entity":"light.lounge_lamp"}]}]},
              {"title":"Kitchen","path":"kitchen","type":"sections","sections":[{"type":"grid","cards":[{"type":"tile","entity":"sensor.kitchen_temp"}]}]}
            ]}""",
        )
        val kitchen = "$base/wall-test/kitchen"
        val p = readyPage(keepAliveMs = 100)
        p.load(kitchen)
        idle()
        assertTrue("history has previous view before sign-out", p.canGoBack)
        p.onSignedOut()
        assertFalse("back history cleared on sign-out", p.canGoBack)
        val loadsBefore = host.locations.size
        p.goBack()
        idle()
        assertEquals("goBack after sign-out does not reload old view", loadsBefore, host.locations.size)

        // New user (signInChanged) also clears back history.
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "other-token")
        p.load(living)
        awaitMain("reloaded living") { vitroView(p).dashboard != null }
        p.load(kitchen)
        idle()
        assertTrue("history has previous view before new user", p.canGoBack)
        cached = HaToken.Ok("other-token", signIn = 7)
        refreshed = HaToken.Ok("other-token", signIn = 7)
        awaitMain("new user connected") { auths().lastOrNull() == "other-token" }
        assertFalse("back history cleared on new user", p.canGoBack)
    }

    @Test fun signOutWhileFallbackOrAssistIsOpenClosesThem() {
        val p = readyPage(keepAliveMs = 100)
        // 1. HA's own fallback page open when sign-out arrives via onSignedOut().
        p.load("$base/config/dashboard")
        idle()
        val fbPage = fallback.pages.last()
        assertFalse("fallback page is open", fbPage.closed)
        p.onSignedOut()
        idle()
        assertTrue("fallback page closed on sign-out", fbPage.closed)
        assertNull(client(p))
        assertNull(vitroView(p).dashboard)

        // 2. Assist open when periodic sign-out arrives.
        host.trust = { true }
        p.load(living)
        awaitMain("reloaded for assist") { vitroView(p).dashboard != null }
        val beforeAssist = fallback.pages.size
        vitroView(p).openAssist()
        idle()
        assertEquals("assist opened a new page", beforeAssist + 1, fallback.pages.size)
        val assistPage = fallback.pages.last()
        assertFalse("assist page is open", assistPage.closed)
        cached = HaToken.SignedOut("not signed in")
        refreshed = HaToken.SignedOut("not signed in")
        awaitMain("periodic sign-out closes assist") { client(p) == null && assistPage.closed }
        assertEquals(authorize, host.locations.last())
    }

    @Test fun anotherHomeAssistantClosesTheLastOnesQuestions() = openQuestionsGoWhen { p ->
        server.refuseConnections = true
        val other = "http://192.0.2.20:8123/wall-test/living"
        settings = settings.copy(dashboard = other)
        p.load(other)
    }

    @Test fun aNewSignInIsFollowedWithoutALoadOnTheNextTokenCheck() {
        val p = readyPage(keepAliveMs = 100)
        val connects = server.connectUrls.size
        val before = started()
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "other-token")
        cached = HaToken.Ok("other-token", signIn = 7)
        awaitMain("connected again as the new sign-in") { auths().lastOrNull() == "other-token" && started() > before }
        assertNotNull(client(p))
        assertTrue(server.connectUrls.size > connects)
    }

    @Test fun aNewSignInWhileHistoryShowsDropsTheOldUsersHistory() {
        fallback.started = settings // Start with a native History panel on a warm runtime.
        val p = readyPage(keepAliveMs = 100)
        val history = "$base/history?entity_id=light.lounge_lamp"
        p.load(history)
        idle()
        assertTrue("the native History panel, on the old sign-in", dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(p)))
        // Another user signs in: the next token check sees it.
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "other-token")
        cached = HaToken.Ok("other-token", signIn = 7)
        awaitMain("the old user's panel goes") { !dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(p)) }
        // Its page again, in HA's frontend with the new sign-in; nothing of the old client draws it.
        awaitMain("HA's frontend has the History page") { fallback.pages.any { history in it.loads } }
        runFor(300)
        assertFalse("not reopened on a client of the old sign-in", dev.glassworks.engine.vitro.panels.NativePanels.isOpen(vitroView(p)))
    }

    @Test fun aRefreshedTokenOfTheSameSignInKeepsTheConnection() {
        val p = readyPage(keepAliveMs = 100)
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "refreshed-token")
        cached = HaToken.Ok("refreshed-token")
        p.load(living)
        runFor(1_000)
        assertEquals("no reconnect for a refresh: ${server.describe()}", 1, server.connectUrls.size)
        assertEquals(listOf(FakeHaServer.TOKEN), auths())
    }

    // ---- Taps with no connection ----

    @Test fun aTapWithNoClientIsRefusedAndSaysSo() {
        val p = readyPage()
        cached = HaToken.SignedOut("not signed in")
        refreshed = HaToken.SignedOut("not signed in")
        server.dropConnection()
        awaitMain("sign-in hand-off") { host.locations.contains(authorize) }
        assertNull(client(p))
        val session = vitroView(p).session!!
        var answered: Boolean? = null
        session.callServiceThen("light", "toggle", JSONObject().put("entity_id", "light.lounge_lamp"), null) { answered = it }
        assertEquals("an optimistic write rolls back", false, answered)
        // The plain hook (a card's own optimistic switch): HA's toast says the call went nowhere, as a client says it.
        session.callService("light", "turn_on", JSONObject().put("entity_id", "light.lounge_lamp"), null)
        idle()
        assertTrue("the toast: ${vitroView(p).toastMessages}", vitroView(p).toastMessages.any { it.contains("light/turn_on") })
    }

    @Test fun onlyAnExplicitLockRefusalRestoresTheSwitchBeforeAnotherSnapshot() {
        val lock = "lock.front_door"
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replace("light.lounge_lamp", lock))
        server.initialEntities = JSONObject(FakeHaServer.ENTITIES_JSON)
            .put(lock, JSONObject("""{"s":"locked","a":{"friendly_name":"Front door"}}"""))
        val view = vitroView(readyPage())
        val store = view.session!!.store
        awaitMain("lock snapshot") { store[lock]?.state == "locked" }
        view.openMoreInfo(lock)
        idle()
        fun findSwitch(group: ViewGroup): HaControlSwitchView? {
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child is HaControlSwitchView) return child
                if (child is ViewGroup) findSwitch(child)?.let { return it }
            }
            return null
        }
        fun toggle() = checkNotNull(findSwitch(view.openSheet!!))
        server.callServiceError = JSONObject().put("code", "disconnected")
        toggle().performClick()
        awaitMain("lost reply reported") { view.toastMessages.any { it.contains("lock/unlock") } }
        assertEquals("Lock", toggle().contentDescription)
        store.resetSnapshot()
        store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(lock, server.initialEntities.get(lock))), snapshotScope = setOf(lock))
        assertTrue(store.markSnapshot(setOf(lock)))
        idle()
        assertEquals("Unlock", toggle().contentDescription)
        server.callServiceError = JSONObject().put("code", "home_assistant_error")
        toggle().performClick()
        awaitMain("explicit refusal rolls back") { toggle().contentDescription == "Unlock" }
    }

    // ---- The core's answer ----

    @Test fun theCoresAnswerMapsToTheThreeStates() {
        val ok = HaToken.of(dev.glassworks.auth.HaAuth.Access.Ok("made-up", 1800, signIn = 3)) as HaToken.Ok
        assertEquals("made-up", ok.token)
        assertEquals(3L, ok.signIn)
        assertFalse("never logged", ok.toString().contains("made-up"))
        // A sign-in the core deleted (HA answered `invalid_grant`), or none at all: the sign-in.
        assertEquals(HaToken.SignedOut("invalid_grant", signIn = 3L), HaToken.of(dev.glassworks.auth.HaAuth.Access.Failed("invalid_grant", signedOut = true, signIn = 3L)))
        // Anything else (a timeout, no network, a 5xx) may pass: tried again.
        assertEquals(HaToken.Transient("network", signIn = 3L), HaToken.of(dev.glassworks.auth.HaAuth.Access.Failed("network", signedOut = false, signIn = 3L)))
    }

    @Test fun activityRecreationAfterUserChangeNeverReplaysUserAsPostAsUserB() {
        val inFlight = java.util.concurrent.CountDownLatch(1)
        val releaseA = java.util.concurrent.CountDownLatch(1)
        val seenAuths = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val backend = dev.glassworks.web.HttpServer(0, { req ->
            if (req.path.startsWith("/api/services/")) seenAuths += req.headers["authorization"]
            if (req.headers["authorization"] == "Bearer token-A") {
                inFlight.countDown()
                releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)
                dev.glassworks.web.HttpResponse.text(401, "401: Unauthorized")
            } else {
                dev.glassworks.web.HttpResponse.text(200, """{"ok":true}""")
            }
        }, java.net.InetAddress.getLoopbackAddress()).also { it.start() }
        try {
            val haBase = "http://127.0.0.1:${backend.localPort}"
            val haDash = "$haBase/wall-test/living"
            val haSettings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 1f, remoteDebugging = false, dashboard = haDash)
            var signInGen = 1L
            var curTok: HaToken = HaToken.Ok("token-A", signIn = 1L)
            server.acceptedTokens = setOf("token-A", "token-B", "token-B-fresh")
            val e = VitroEngine(
                fallback = fallback, settings = { haSettings },
                tokenProvider = { _, done -> done(curTok) },
                socketFactory = server::connect,
                testDashboard = { null },
                signedInBase = { haBase },
                signInNumber = { signInGen },
            ).also { engine = it }
            val p1 = e.open(activity, host, Color.BLACK).also { page = it; idle() }
            p1.load(haDash)
            awaitMain("page 1 ready as user A") { host.messages("ready").isNotEmpty() }

            val islandOrigin = e.islandOrigin(activity)
            val postUrl = "$islandOrigin${e.islandServer.capPath}/api/services/lock/unlock"
            val postReply = java.util.concurrent.CompletableFuture<Int>()
            Thread {
                val conn = java.net.URL(postUrl).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write("""{"entity_id":"lock.front"}""".toByteArray()) }
                postReply.complete(conn.responseCode)
                conn.disconnect()
            }.start()
            assertTrue("user A POST reached HA", inFlight.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Sign out A, sign in as B with a new process-wide sign-in number, and recreate the Activity (new VitroPage).
            signInGen = 2L
            p1.onSignedOut()
            signInGen = 3L
            curTok = HaToken.Ok("token-B", signIn = 3L)
            val activity2 = Robolectric.buildActivity(Activity::class.java).setup().get()
            val readyBefore = host.messages("ready").size
            val p2 = e.open(activity2, host, Color.BLACK).also { page = it; idle() }
            p2.load(haDash)
            awaitMain("recreated page 2 ready as user B") { host.messages("ready").size > readyBefore }

            releaseA.countDown()
            assertEquals("user A POST gets 401 instead of replaying as B", 401, postReply.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("user B token was never sent for A's POST", listOf("Bearer token-A"), seenAuths.toList())

            // Same sign-in across activity recreation (ordinary token renewal for user B) still retries once.
            seenAuths.clear()
            curTok = HaToken.Ok("token-A", signIn = 3L)
            val activity3 = Robolectric.buildActivity(Activity::class.java).setup().get()
            val readyBefore3 = host.messages("ready").size
            val p3 = e.open(activity3, host, Color.BLACK).also { page = it; idle() }
            p3.load(haDash)
            awaitMain("recreated page 3 ready on same sign-in 3") { host.messages("ready").size > readyBefore3 }
            curTok = HaToken.Ok("token-B-fresh", signIn = 3L)
            val conn2 = java.net.URL(postUrl).openConnection() as java.net.HttpURLConnection
            conn2.requestMethod = "POST"
            conn2.doOutput = true
            conn2.outputStream.use { it.write("""{"entity_id":"light.lamp"}""".toByteArray()) }
            assertEquals("same sign-in retries after 401", 200, conn2.responseCode)
            conn2.disconnect()
            assertEquals(listOf("Bearer token-A", "Bearer token-B-fresh"), seenAuths.toList())
        } finally {
            releaseA.countDown()
            backend.stop()
        }
    }

    @Test fun delayedSignedOutCannotClosePanelLoginPageOrNewSignIn() {
        val authExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        val holdLookup = java.util.concurrent.CountDownLatch(1)
        val lookupStarted = java.util.concurrent.CountDownLatch(1)
        var signInGen = 1L
        var holdNext = false
        try {
            val e = VitroEngine(
                fallback = fallback, settings = { settings },
                tokenProvider = { force, done ->
                    authExec.execute {
                        if (holdNext) {
                            lookupStarted.countDown()
                            holdLookup.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        }
                        done(if (force) refreshed else cached)
                    }
                },
                socketFactory = server::connect,
                testDashboard = { null },
                signInNumber = { signInGen },
            ).also { engine = it }
            val p = e.open(activity, host, Color.BLACK).also { page = it; idle() }
            cached = HaToken.Ok(FakeHaServer.TOKEN, signIn = 1L)
            refreshed = cached
            p.load(living)
            awaitMain("first ready") { host.messages("ready").isNotEmpty() }

            // Sign out, post-sign-out load starts an async lookup, then user opens panel login (/auth/authorize).
            signInGen = 2L
            cached = HaToken.SignedOut("not signed in", signIn = 2L)
            refreshed = cached
            holdNext = true
            p.onSignedOut()
            p.load(living)
            idle()
            assertTrue("post-sign-out lookup started", lookupStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val loginUrl = "$base/auth/authorize?client_id=http%3A%2F%2F192.0.2.20%3A8099%2F"
            p.load(loginUrl)
            idle()
            val loginFallback = fallback.pages.last()
            assertTrue("panel login opened in fallback", loginFallback.loads.contains(loginUrl))
            assertFalse("panel login is open", loginFallback.closed)

            // Release the held SignedOut answer: it must NOT close the login page the user just opened.
            holdLookup.countDown()
            runFor(250)
            assertFalse("delayed SignedOut must not close panel login page", loginFallback.closed)

            // Also verify a stale SignedOut carrying an old sign-in number cannot close user B's new session.
            holdNext = false
            signInGen = 3L
            server.acceptedTokens = setOf(FakeHaServer.TOKEN, "token-B")
            cached = HaToken.Ok("token-B", signIn = 3L)
            refreshed = cached
            val readyBefore = host.messages("ready").size
            p.onSignInChanged()
            p.load(living)
            awaitMain("user B ready") { host.messages("ready").size > readyBefore }
            // Periodic check delivers a stale SignedOut with old signIn=2 while signInGen is 3.
            cached = HaToken.SignedOut("not signed in", signIn = 2L)
            refreshed = cached
            client(p)!!.refreshToken(force = false) {}
            runFor(250)
            assertNotNull("stale SignedOut with old signIn must not close user B's dashboard", vitroView(p).dashboard)
            assertNotNull("user B's client stays alive", client(p))
        } finally {
            holdLookup.countDown()
            authExec.shutdownNow()
        }
    }

    @Test fun signOutDismissesOpenToasts() {
        val p = readyPage()
        val vv = vitroView(p)
        vv.showToast(dev.glassworks.engine.vitro.ui.HaToast("Failed to perform action", durationMs = 10_000L))
        idle()
        assertEquals(listOf("Failed to perform action"), vv.toastMessages)
        p.onSignedOut()
        idle()
        assertTrue("open toasts must be dismissed on sign-out: ${vv.toastMessages}", vv.toastMessages.isEmpty())
    }

    @Test fun readingHaAuthSignInGenerationDoesNotBlockOnHomeLock() {
        val homeLock = dev.glassworks.auth.HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }.get(dev.glassworks.auth.HaAuth)!!
        val holding = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            synchronized(homeLock) {
                holding.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
        }.apply { start() }
        try {
            assertTrue(holding.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val readDone = java.util.concurrent.CountDownLatch(1)
            val reader = Thread {
                dev.glassworks.auth.HaAuth.signInGeneration
                readDone.countDown()
            }.apply { start() }
            assertTrue("HaAuth.signInGeneration must be readable while homeLock is held", readDone.await(2, java.util.concurrent.TimeUnit.SECONDS))
            reader.join(2_000)
        } finally {
            release.countDown()
            holder.join(2_000)
        }
    }

    /**
     * A client that stays connected is given a new access token about every 30 minutes (its keep-alive asks for one
     * every 30 s): what it holds on to, in case Home Assistant refuses it, is the last few, not every one since it
     * signed in.
     */
    @Test fun aLongConnectionHoldsOnToTheLastFewTokensOnly() {
        val client = VitroSignIn.Refused().Client()
        var n = 0
        val tokens = client.wrap { _, done -> done(HaToken.Ok("token-${++n}")) }
        repeat(500) { tokens(false) {} }
        assertTrue("${client.handedCount} tokens held", client.handedCount in 1..8)
    }

    @Test fun signInChangedClosesCodeDialogViaSingleTeardownPath() {
        val p = readyPage(keepAliveMs = 100)
        val vv = vitroView(p)
        val ctx = dev.glassworks.engine.vitro.ui.VitroCardContext(
            vv.session!!,
            dev.glassworks.engine.vitro.ui.CardScope(activity, dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true), dev.glassworks.engine.vitro.ui.ViewBuildTag(emptyList())),
        )
        dev.glassworks.engine.vitro.cards.HaCodeDialog.ask(ctx, codeFormat = "number", title = "Unlock") {}
        idle()
        assertTrue("code dialog is open", dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown?.isShowing == true)

        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "other-token")
        cached = HaToken.Ok("other-token", signIn = 7)
        awaitMain("reconnected as new sign-in") { auths().lastOrNull() == "other-token" }
        assertFalse("code dialog must be closed by signInChanged teardown", dev.glassworks.engine.vitro.cards.HaCodeDialog.lastShown?.isShowing == true)
    }

    @Test fun clientTokensRejectsWrongClientSignInBeforeIsCurrent() {
        val p = readyPage()
        val vv = vitroView(p)
        val warm = WarmStart(
            cache = null, origin = base, firstPath = "wall-test", view = vv,
            current = { false }, client = { null }, post = { it() }, viewPath = { null },
            follow = { _, _ -> }, show = { _, _ -> }, currentSignIn = { 2L },
        )
        var delivered: HaToken? = null
        val wrapped = VitroSignIn.clientTokens(
            origin = base,
            provider = { _, done -> done(HaToken.Ok("tok-B", signIn = 2L)) },
            tokenAllowed = { true },
            onWithheld = {},
            onMovedAway = {},
            isCurrent = { false },
            signInNumber = { 2L },
            clientSignIn = 1L,
            warm = warm,
            onValid = { _, _ -> },
            onClearSession = {},
            onSignInChanged = {},
            onSignedOut = {},
        )
        wrapped(false) { delivered = it }
        assertTrue("wrong clientSignIn must be rejected even when !isCurrent(): $delivered", delivered is HaToken.Transient)
    }

    @Test fun accessDeniedStopsRetriesDropsSessionAndIgnoresStaleSignInNumber() {
        // 1. HaToken.of maps Access.Failed with deniedReason to HaToken.Denied.
        val token = HaToken.of(dev.glassworks.auth.HaAuth.Access.Failed("access_denied", signedOut = false, signIn = 5L, deniedReason = "User is not active"))
        assertEquals(HaToken.Denied("User is not active", 5L), token)

        // 2. VitroSignIn.afterHandoff does NOT schedule retries on HaToken.Denied.
        val signIn = VitroSignIn(android.os.Handler(android.os.Looper.getMainLooper()))
        var retried = 0
        signIn.afterHandoff({ _, done -> done(HaToken.Denied("User is not active", 5L)) }) { retried++ }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(10))
        assertEquals("VitroSignIn must not schedule retries while denied", 0, retried)

        // 3. clientTokens invokes onDenied (not onSignedOut) for current sign-in, and drops stale Denied.
        val p = readyPage()
        val vv = vitroView(p)
        val warm = WarmStart(
            cache = null, origin = base, firstPath = "wall-test", view = vv,
            current = { true }, client = { null }, post = { it() }, viewPath = { null },
            follow = { _, _ -> }, show = { _, _ -> }, currentSignIn = { 5L },
        )
        var signedOutCalls = 0
        var deniedCalls = 0
        var cleared = 0
        val staleWrapped = VitroSignIn.clientTokens(
            origin = base,
            provider = { _, done -> done(HaToken.Denied("User is not active", signIn = 4L)) },
            tokenAllowed = { true }, onWithheld = {}, onMovedAway = {}, isCurrent = { true },
            signInNumber = { 5L }, clientSignIn = 5L, warm = warm,
            onValid = { _, _ -> }, onClearSession = { cleared++ }, onSignInChanged = {},
            onSignedOut = { signedOutCalls++ }, onDenied = { deniedCalls++ },
        )
        var staleResult: HaToken? = null
        staleWrapped(false) { staleResult = it }
        assertTrue("stale Denied must become Transient: $staleResult", staleResult is HaToken.Transient)
        assertEquals(0, deniedCalls)
        assertEquals(0, cleared)

        val currentWrapped = VitroSignIn.clientTokens(
            origin = base,
            provider = { _, done -> done(HaToken.Denied("User is not active", signIn = 5L)) },
            tokenAllowed = { true }, onWithheld = {}, onMovedAway = {}, isCurrent = { true },
            signInNumber = { 5L }, clientSignIn = 5L, warm = warm,
            onValid = { _, _ -> }, onClearSession = { cleared++ }, onSignInChanged = {},
            onSignedOut = { signedOutCalls++ }, onDenied = { deniedCalls++ },
        )
        var currentResult: HaToken? = null
        currentWrapped(false) { currentResult = it }
        assertTrue("current Denied passes through: $currentResult", currentResult is HaToken.Denied)
        assertEquals(0, signedOutCalls)
        assertEquals(1, deniedCalls)
        assertEquals(1, cleared)
    }
}
