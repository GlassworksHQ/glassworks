/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.app.Application
import android.os.Looper
import android.widget.FrameLayout
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.AppManage
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomesMove
import dev.glassworks.pocket.setup.HaAuthForATest
import dev.glassworks.pocket.setup.SetupFlowApp
import dev.glassworks.relays.HomeAssistantReach
import dev.glassworks.relays.OfflineRelays
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.finishPageWrites
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A panel with its screen off, its Wi-Fi unchanged, and a Home Assistant that initially rejects even public GETs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelBanTest {
    private val app = RuntimeEnvironment.getApplication()
    private val clock = HaAuth.clock
    private lateinit var auth: HaAuthForATest
    private val network = HomeNetwork.read
    private var now = 1_000L
    private val forbidden = 403 to "Forbidden"
    private val manifest = 200 to """{"name":"Home Assistant"}"""
    private val success = 200 to """{"access_token":"back","expires_in":1800}"""
    @Volatile private var publicAnswer = forbidden
    @Volatile private var tokenAnswer = forbidden
    private var duringPost: (() -> Unit)? = null
    @Volatile private var posts = 0
    @Volatile private var gets = 0
    private val server = HttpServer(0, { request ->
        check(request.method == "GET" && request.target == "/manifest.json")
        check("authorization" !in request.headers && "cookie" !in request.headers && request.body.isEmpty())
        gets++
        val (status, body) = publicAnswer
        HttpResponse.text(status, body)
    }, InetAddress.getLoopbackAddress())
    private val base get() = "http://localhost:${server.localPort}"
    private lateinit var prefs: KioskPrefs
    private lateinit var relays: OfflineRelays

    @Before fun setUp() {
        AuthThread.renew()
        FakeAndroidKeyStore.install()
        server.start()
        prefs = KioskPrefs(app)
        prefs.setHaUrl(base, "manual")
        auth = HaAuthForATest(app)
        HaAuth.clock = { now }
        HaAuth.http = object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.endsWith("/auth/revoke")) return 200 to ""
                check(url == "$base/auth/token")
                posts++
                duringPost?.also { duringPost = null }?.invoke()
                return tokenAnswer
            }
            override fun get(url: String, maxBytes: Int): Pair<Int, String> = error("unexpected separate probe")
        }
        HaAuth.storeSignIn(StoredAuth(base, "$base/glassworks/", "panel"), "test", notify = false)
        relays = OfflineRelays(
            FrameLayout(app), { emptyList() }, { base }, { OfflineStatus() },
            observeManifest = HaAuth::panelManifest,
            clock = { now }, checks = { it.run() }, switching = { it.run() },
        )
    }

    @After fun tearDown() {
        relays.destroy()
        server.stop()
        HaAuth.clock = clock
        auth.end()
        HomeNetwork.read = network
        finishPageWrites()
        FakeAndroidKeyStore.uninstall()
    }

    private fun ask(force: Boolean = false): HaAuth.Access {
        val answers = LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(force) { answers.add(it) }
        return checkNotNull(answers.poll(10, TimeUnit.SECONDS))
    }

    private fun checkPanel(answer: Pair<Int, String>, after: Long = 60_000L) {
        now += after
        publicAnswer = answer
        val before = gets
        relays.tick(hasNetwork = true, screenOn = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("one public check", before + 1, gets)
    }

    /** The public check does not spend, postpone or replace the three scheduled attempts. */
    private fun exhaustSchedule(public: Pair<Int, String> = forbidden) {
        assertFalse((ask() as HaAuth.Access.Failed).signedOut)
        for ((i, wait) in HaAuth.AUTH_ERROR_WAITS_MS.withIndex()) {
            assertEquals(wait, HaAuth.nextRetryWaitMs())
            checkPanel(public, wait)
            assertFalse((ask() as HaAuth.Access.Failed).signedOut)
            assertEquals(i + 2, posts)
        }
        assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
    }

    @Test fun aForbiddenManifestNeverStopsTheScheduleOrRestartsItWhenExhausted() {
        exhaustSchedule()
        checkPanel(forbidden, TimeUnit.DAYS.toMillis(1))
        ask(force = true)
        assertEquals(4, posts)
        assertTrue(HaAuth.signedIn)
    }

    @Test fun aSleepingPanelRecoversAfterTheBanLiftsEvenWhenItMissedTheRestart() {
        exhaustSchedule()
        tokenAnswer = success
        checkPanel(manifest)
        assertEquals("back", (ask() as HaAuth.Access.Ok).accessToken)
        assertNull(HaAuth.accessDenied)
        checkPanel(manifest)
        ask()
        assertEquals("one refresh", 5, posts)
    }

    @Test fun aContinuouslyPublicManifestDoesNotUnlockAnotherTry() {
        checkPanel(forbidden) // before the denial
        exhaustSchedule(manifest)
        checkPanel(manifest, TimeUnit.DAYS.toMillis(1))
        ask()
        assertEquals(4, posts)
    }

    @Test fun onlyAnAuthenticLookingManifestAfterAForbiddenCheckCanTriggerTheRetry() {
        exhaustSchedule()
        tokenAnswer = success
        val oversized = 200 to manifest.second + " ".repeat(32 * 1024)
        for (answer in listOf(502 to "", 302 to "", 401 to "", 404 to "", 200 to "login", 200 to """{"name":"Portal"}""", oversized)) {
            checkPanel(answer)
            ask()
            assertEquals(4, posts)
        }
        checkPanel(manifest)
        assertTrue(ask() is HaAuth.Access.Ok)
        assertEquals(5, posts)
    }

    @Test fun aManifestInsideTheWakeGapCanRetryOnALaterCheck() {
        exhaustSchedule()
        HaAuth.lookAgain()
        ask(force = true)
        assertEquals(5, posts)
        tokenAnswer = success
        checkPanel(manifest, HaAuth.WAKE_RETRY_MIN_MS - 60_000L)
        ask()
        assertEquals("too soon", 5, posts)
        checkPanel(manifest)
        assertTrue(ask() is HaAuth.Access.Ok)
        assertEquals(6, posts)
    }

    @Test fun aFailedRecoveryLeavesTheThreeScheduledTriesIntact() {
        ask()
        checkPanel(forbidden)
        checkPanel(manifest)
        ask()
        assertEquals(2, posts)
        assertEquals(HaAuth.AUTH_ERROR_WAITS_MS.first() - 120_000L, HaAuth.nextRetryWaitMs())
        for (wait in HaAuth.AUTH_ERROR_WAITS_MS) {
            now += wait
            ask()
        }
        assertEquals(5, posts)
        assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
    }

    @Test fun wakeNetworkAndColdStartCanStillRetryAfterAFailedRecovery() {
        exhaustSchedule()
        checkPanel(manifest)
        assertFalse((ask() as HaAuth.Access.Failed).signedOut)
        assertEquals(5, posts)
        HaAuth.lookAgain()
        ask(force = true)
        assertEquals("wake shares the gap", 5, posts)
        now += HaAuth.WAKE_RETRY_MIN_MS
        HaAuth.lookAgain()
        ask(force = true)
        assertEquals(6, posts)
        now += HaAuth.WAKE_RETRY_MIN_MS
        HaAuth.onNetworkChanged()
        ask(force = true)
        assertEquals(7, posts)
        // Lose the in-memory cache and backoff, then open the same saved sign-in.
        tokenAnswer = success
        HaAuth.signInStored("reload")
        assertTrue(ask() is HaAuth.Access.Ok)
        assertNull(HaAuth.accessDenied)
        assertEquals(8, posts)
    }

    @Test fun aSecondPublicRecoveryWithinADayCannotRepeatTheRequest() {
        exhaustSchedule()
        tokenAnswer = 502 to ""
        checkPanel(manifest)
        ask()
        assertEquals(5, posts)
        val first = now
        checkPanel(forbidden, HaAuth.WAKE_RETRY_MIN_MS)
        checkPanel(manifest)
        ask()
        assertEquals(5, posts)
        tokenAnswer = success
        checkPanel(manifest, first + TimeUnit.DAYS.toMillis(1) - now)
        assertTrue(ask() is HaAuth.Access.Ok)
        assertEquals(6, posts)
    }

    @Test fun aLostAnswerDoesNotCauseAnotherTryWithoutANewPublic403() {
        exhaustSchedule()
        tokenAnswer = -1 to ""
        checkPanel(manifest)
        ask()
        assertEquals(5, posts)
        checkPanel(manifest, TimeUnit.DAYS.toMillis(2))
        assertFalse((ask(force = true) as HaAuth.Access.Failed).signedOut)
        assertEquals(5, posts)
    }

    @Test fun revokedAfterTryAgainReturnsToSignIn() {
        exhaustSchedule()
        tokenAnswer = 400 to """{"error":"invalid_grant"}"""
        assertTrue(HaAuth.retryNow())
        assertTrue((ask(force = true) as HaAuth.Access.Failed).signedOut)
        assertFalse(HaAuth.signedIn)
        assertNull(HaAuth.accessDenied)
    }

    @Test fun aRevokedSignInOnManifestRecoveryIsHandledLikeAWake() {
        exhaustSchedule()
        tokenAnswer = 400 to """{"error":"invalid_grant"}"""
        checkPanel(manifest)
        ask() // Drain the retry. A request queued before revocation sees sign_in_changed.
        assertTrue((ask() as HaAuth.Access.Failed).signedOut)
        assertEquals(5, posts)
        assertFalse(HaAuth.signedIn)
        assertNull(HaAuth.accessDenied)
    }

    private fun exhaust(error: Pair<Int, String>): HaAuth.Access.Failed {
        tokenAnswer = error
        var failure = ask(force = true) as HaAuth.Access.Failed
        for (wait in HaAuth.AUTH_ERROR_WAITS_MS) {
            assertNull("a transient proxy answer gets the existing waits first", failure.deniedReason)
            assertNull(HaAuth.accessDenied)
            now += wait
            failure = ask(force = true) as HaAuth.Access.Failed
        }
        assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
        return failure
    }

    @Test fun aProxy401NeedsAFreshPublic403AfterThePanelIsDenied() {
        checkPanel(forbidden)
        exhaust(401 to "proxy")
        tokenAnswer = success
        checkPanel(manifest)
        ask()
        assertEquals(4, posts)
        checkPanel(forbidden)
        checkPanel(manifest)
        assertTrue(ask() is HaAuth.Access.Ok)
        assertEquals(5, posts)
    }

    @Test fun everyExhaustedDashboardRefusalOffersTryAgainWithoutShowingProxyText() {
        shadowOf(Looper.getMainLooper()).idle()
        val events = mutableListOf<String?>()
        val listener: (String?) -> Unit = { events.add(it) }
        HaAuth.addDeniedListener(listener)
        try {
            for (error in listOf(401 to "<html>Proxy</html>", 400 to "bad request", 403 to """{"error":"proxy"}""")) {
                events.clear()
                val failure = exhaust(error)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("", failure.deniedReason)
                assertEquals("", HaAuth.accessDenied)
                assertEquals(listOf(""), events)
                assertFalse(failure.signedOut)
                assertTrue(HaAuth.retryNow())
                tokenAnswer = success
                assertTrue(ask(force = true) is HaAuth.Access.Ok)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf("", null), events)
            }
        } finally {
            HaAuth.removeDeniedListener(listener)
        }
    }

    @Test @Config(application = SetupFlowApp::class)
    fun manageReloadRetriesWithoutTouchAndLeavesOrdinaryReloadAlone() {
        val runtime = (app as SetupFlowApp).glassworks
        val tokens = HaTokenClient(HaAuth.http)
        val manage = AppManage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)
        var reloads = 0
        runtime.commandSink = { if (it.getBooleanExtra("reload", false)) reloads++ }
        exhaust(401 to "proxy")
        assertEquals(4, posts)
        duringPost = { manage.actions.reloadDashboard() } // already running
        manage.actions.reloadDashboard()
        assertFalse((ask() as HaAuth.Access.Failed).signedOut)
        assertEquals(5, posts)
        assertTrue(HaAuth.signedIn)
        tokenAnswer = success
        now += HaAuth.MANUAL_RETRY_GAP_MS
        manage.actions.reloadDashboard() // no longer wait for an explicit retry
        assertTrue(ask() is HaAuth.Access.Ok)
        assertNull(HaAuth.accessDenied)
        manage.actions.reloadDashboard()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, reloads)
        assertEquals(6, posts)
    }

    @Test fun aLateManifestCannotRetryAtAChangedAddress() {
        exhaustSchedule()
        val old = checkNotNull(HaAuth.panelManifest(base))
        prefs.setHaUrl("https://other.example", "manual")
        old(HomeAssistantReach.Answer.MANIFEST)
        assertFalse((ask() as HaAuth.Access.Failed).signedOut)
        assertEquals(4, posts)
    }

    @Test fun aManualTapTakesPriorityOverASimultaneousManifest() {
        exhaustSchedule()
        val answer = checkNotNull(HaAuth.panelManifest(base))
        assertTrue(HaAuth.retryNow())
        answer(HomeAssistantReach.Answer.MANIFEST)
        ask(force = true)
        assertEquals(5, posts)
    }

    /** Manage reloads a refused panel just as its address changes: nothing goes out, and the next try counts. */
    @Test fun aReloadGivenUpForAnotherAddressLeavesNoTryBehind() {
        exhaustSchedule()
        val thread = HaAuth::class.java.getDeclaredField("exec").apply { isAccessible = true }.get(HaAuth) as java.util.concurrent.ExecutorService
        val go = java.util.concurrent.CountDownLatch(1)
        thread.execute { go.await(10, TimeUnit.SECONDS) }
        assertTrue(HaAuth.reloadDeniedPanel())
        assertFalse("one is due", HaAuth.retryNow())
        prefs.setHaUrl("https://other.example", "manual")
        go.countDown()
        assertFalse((ask() as HaAuth.Access.Failed).signedOut)
        assertEquals(4, posts)
        assertTrue("it isn't any more", HaAuth.retryNow())
    }

    @Test fun aSuccessfulRefreshAndAnotherDenialOfTheSameSignInForgetTheOldCheck() {
        exhaustSchedule()
        val old = checkNotNull(HaAuth.panelManifest(base))
        tokenAnswer = success
        assertTrue(HaAuth.retryNow())
        assertTrue(ask(force = true) is HaAuth.Access.Ok)
        tokenAnswer = forbidden
        ask(force = true)
        old(HomeAssistantReach.Answer.MANIFEST)
        checkPanel(manifest)
        ask()
        assertEquals(6, posts)
        checkPanel(forbidden)
        checkPanel(manifest)
        ask()
        assertEquals(7, posts)
    }

    @Test fun aReplacementAtTheSameAddressGetsNeitherTheSignalNorALateRetry() {
        exhaustSchedule()
        val late = checkNotNull(HaAuth.panelManifest(base))
        HaAuth.storeSignIn(StoredAuth(base, "$base/glassworks/", "replacement"), "test", notify = false)
        ask(force = true)
        late(HomeAssistantReach.Answer.MANIFEST)
        checkPanel(manifest)
        ask()
        assertEquals(5, posts)
    }

    @Test fun aQueuedManifestRetryCannotUseAReplacementSignIn() {
        exhaustSchedule()
        val original = HaAuth.signInGeneration
        val busy = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val replies = LinkedBlockingQueue<HaAuth.Access>()
        // Keep the auth thread in a completed request's callback, with no refresh in flight.
        HaAuth.accessToken(false) {
            busy.countDown()
            resume.await(10, TimeUnit.SECONDS)
        }
        try {
            assertTrue(busy.await(10, TimeUnit.SECONDS))
            checkPanel(manifest)
            // This panel request runs after the manifest retry and reports which sign-in asked.
            HaAuth.accessToken(force = true, asked = null) { replies.add(it) }
            HaAuth.storeSignIn(StoredAuth(base, "$base/glassworks/", "replacement"), "test", notify = false)
        } finally {
            resume.countDown()
        }
        val reply = replies.poll(10, TimeUnit.SECONDS) as HaAuth.Access.Failed
        assertEquals("sign_in_changed", reply.reason)
        assertEquals(original, reply.signIn)
        assertFalse(reply.signedOut)
        assertEquals(4, posts)
    }

    @Test fun duplicateAnswersCannotRetryAgainAfterAnotherPlain403() {
        exhaustSchedule()
        val observed = checkNotNull(HaAuth.panelManifest(base))
        repeat(3) { observed(HomeAssistantReach.Answer.MANIFEST) }
        ask()
        assertEquals(5, posts)
        assertEquals(Long.MAX_VALUE, HaAuth.nextRetryWaitMs())
    }

    @Test fun aLateManifestCannotAskForEitherOfTwoHomesAtTheSameAddress() {
        exhaustSchedule()
        val late = checkNotNull(HaAuth.panelManifest(base))
        HomeNetwork.read = { HomeNetwork(any = true, local = true, look = "home", which = 1L) }
        assertTrue(HomesMove.toPocket(prefs))
        val homes = checkNotNull(prefs.homes)
        val first = checkNotNull(homes.current).id
        val second = checkNotNull(homes.add(base, "manual", signIn = StoredAuth(base, "$base/glassworks/", "second"))).id
        for (id in listOf(second, first)) {
            assertTrue(HaAuth.openHome(id))
            val before = posts
            assertFalse((ask(force = true) as HaAuth.Access.Failed).signedOut)
            assertEquals(before + 1, posts)
            late(HomeAssistantReach.Answer.MANIFEST)
            ask()
            assertEquals(before + 1, posts)
            assertNull(HaAuth.panelManifest(base))
            assertNotNull(homes.signIn(id))
        }
        assertTrue(HomesMove.toPanel(prefs))
        HaAuth.signInStored("back on the panel")
        ask()
        assertEquals(HaAuth.AUTH_ERROR_WAITS_MS.first(), HaAuth.nextRetryWaitMs())
    }
}
