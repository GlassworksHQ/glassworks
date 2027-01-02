/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.discovery.HomeMoves
import dev.glassworks.frame.Input
import dev.glassworks.manage.HaUser
import dev.glassworks.manage.WhoIs
import dev.glassworks.secrets.SecretStore
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.testing.AuthThread
import dev.glassworks.testing.FakeAndroidKeyStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Integration tests for [PanelAccountCoordinator] with real [HaAuth], [KioskPrefs], [SetupPrefs],
 * [FakeAndroidKeyStore], and [HomeMoves].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PanelAccountIntegrationTest {
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var prefs: KioskPrefs
    private lateinit var ha: FakeHaAccountServer
    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private val prefsField = HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }
    private val inHandField = HaAuth::class.java.getDeclaredField("inHand").apply { isAccessible = true }
    private val keepProvedAtField = HaAuth::class.java.getDeclaredField("keepProvedAt").apply { isAccessible = true }
    private val movedLoggedField = HaAuth::class.java.getDeclaredField("movedLogged").apply { isAccessible = true }
    private val homeLockField = HaAuth::class.java.getDeclaredField("homeLock").apply { isAccessible = true }
    private lateinit var realHttp: HttpPoster

    private fun inHandEmpty(): Boolean = synchronized(homeLockField.get(HaAuth)) { (inHandField.get(HaAuth) as Set<*>).isEmpty() }
    private fun keepProvedEmpty(): Boolean = synchronized(homeLockField.get(HaAuth)) { (keepProvedAtField.get(HaAuth) as Map<*, *>).isEmpty() }
    private fun hasMovedLogged(token: String): Boolean = synchronized(homeLockField.get(HaAuth)) { token in (movedLoggedField.get(HaAuth) as Set<*>) }
    private fun until(what: String, timeoutMs: Long = 5_000L, met: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!met() && System.nanoTime() < end) Thread.sleep(5)
        assertTrue(what, met())
    }

    @Before
    fun setUp() {
        AuthThread.renew()
        FakeAndroidKeyStore.install()
        for (f in listOf("kiosk", "auth", "setup")) {
            app.getSharedPreferences(f, Context.MODE_PRIVATE).edit().clear().commit()
        }
        realHttp = httpField.get(HaAuth) as HttpPoster
        HaAuth.init(app)
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        ha = FakeHaAccountServer()
        httpField.set(HaAuth, ha.httpPoster)
        HaAuth.dashboardClient = { _, _ -> emptyList() }
        HaAuth.personClient = { _, _ -> WhoIs.Known(HaUser("Alex", isAdmin = true, id = ha.adminUser.id)) }
        prefs.setHaUrl(ha.base, "mdns", "ha-uuid-1")

        PanelAccountCoordinator.resetForTests()
        PanelAccountCoordinator.clientFactory = { ha.client() }
        PanelAccountCoordinator.background = { _, work -> work() }
        PanelAccountCoordinator.delay = { _ -> }
        PanelAccountCoordinator.defaultNameProvider = { "Wall panel" }
    }

    @After
    fun tearDown() {
        FakeAndroidKeyStore.down = false
        PanelAccountCoordinator.resetForTests()
        httpField.set(HaAuth, realHttp)
        HaAuth.dashboardClient = null
        HaAuth.personClient = null
        runCatching { HaAuth.forgetSignOuts() }
        runCatching { prefs.auth = null }
        FakeAndroidKeyStore.uninstall()
    }

    private fun freshSignInAsAdmin(auth: StoredAuth = ha.adminAuth) {
        HaAuth.storeSignIn(auth, "test")
        PanelAccountCoordinator.onSignInChanged(app)
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
    }

    /** All settings files. While Android saves one, it swaps it with its backup: then they are all read again. */
    private fun prefsOnDisk(): String {
        val dir = File(app.dataDir, "shared_prefs")
        repeat(100) {
            try {
                return dir.listFiles().orEmpty().joinToString("\n") { it.readText() }
            } catch (_: FileNotFoundException) {
                Thread.sleep(20)
            }
        }
        throw AssertionError("The settings files never stood still")
    }

    @Test
    fun endToEndSwapProvesTwiceWipesEndingSignInAndNeverStoresPasswordOnDisk() {
        val signInsBefore = HaAuth.signIns
        freshSignInAsAdmin()
        val afterAdminSignIn = HaAuth.signIns
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Offer(false, "Home"), PanelAccountCoordinator.state)

        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.Done("Wall panel"), PanelAccountCoordinator.state)
        assertEquals("swap increments signIns once", afterAdminSignIn + 1, HaAuth.signIns)
        assertTrue(afterAdminSignIn >= signInsBefore)

        // Panel holds the new non-admin refresh token, old admin is revoked AND already wiped from ending_signins
        val current = prefs.auth!!
        assertNotEquals(ha.adminAuth.refreshToken, current.refreshToken)
        assertTrue("old admin revoked", ha.isRevoked(ha.adminAuth.refreshToken))
        assertTrue("ending_signins already empty before Done", prefs.endingSignIns().orEmpty().isEmpty())
        assertNull(SetupPrefs(app).panelAccountPending)
        assertTrue(PanelAccountCoordinator.hasPanelAccount(app))
        assertEquals("Wall panel", PanelAccountCoordinator.panelAccountDisplayName(app))

        // Password and raw refresh tokens NEVER appear in plaintext on disk
        val credPassword = ha.createdCredentials().single().password
        val allXml = prefsOnDisk()
        assertFalse("password never on disk", credPassword in allXml)
        assertFalse("old admin token never plaintext", ha.adminAuth.refreshToken in allXml)
        assertFalse("new refresh token never plaintext", current.refreshToken in allXml)

        // A delayed sign-in notification for our own swap does NOT dismiss Done
        PanelAccountCoordinator.onSignInChanged(app)
        assertEquals(PanelAccountCoordinator.UiState.Done("Wall panel"), PanelAccountCoordinator.state)

        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertFalse(PanelAccountCoordinator.isPending)
    }

    @Test
    fun revokedPanelAccountAfterUnconfirmedAdminRevokeSignsOutInsteadOfRestoringAdmin() {
        ha.onRevoke = { _, _ -> 200 to "" }
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)
        assertEquals(listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })

        // Later someone deletes the panel's user in HA (the documented undo path) -> new token returns 400 invalid_grant
        val panelAuth = prefs.auth!!
        ha.refreshTokens.remove(panelAuth.refreshToken)
        var adminRefreshSent = false
        ha.onRefresh = { token, defaultRefresh ->
            if (token == ha.adminAuth.refreshToken) adminRefreshSent = true
            defaultRefresh()
        }

        val latch = CountDownLatch(1)
        var access: HaAuth.Access? = null
        HaAuth.accessToken(force = true) { access = it; latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS))

        // Panel signs out cleanly; NEVER sends or restores the admin refresh token
        val failed = access as? HaAuth.Access.Failed
        assertNotNull(failed)
        assertTrue("panel signed out normally", failed!!.signedOut)
        assertNull("no sign-in restored", prefs.auth)
        assertFalse("admin refresh token NEVER sent or reused", adminRefreshSent)
    }

    @Test
    fun unconfirmedRevokeSealsOrdinaryEndingSignInAndContinuesViaFinishSignOuts() {
        val realClock = HaAuth.clock
        var now = 2_000_000L
        HaAuth.clock = { now }
        try {
            var blockRevoke = true
            ha.onRevoke = { _, defaultRevoke -> if (blockRevoke) 200 to "" else defaultRevoke() }

            freshSignInAsAdmin()
            PanelAccountCoordinator.onHaStepDone(app)
            PanelAccountCoordinator.createAccount(app)
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // Sealed in auth.xml inside ending_signins, NEVER plaintext
            val authXml = prefsOnDisk()
            assertTrue("ending_signins sealed", "name=\"ending_signins\">${SecretStore.MARK}" in authXml)
            assertFalse("admin token not plaintext", ha.adminAuth.refreshToken in authXml)
            assertEquals(listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })

            // While "One thing is left to do" is up, finishSignOuts must NOT touch or drop the claimed admin entry
            val finishAtField = HaAuth::class.java.getDeclaredField("finishAt").apply { isAccessible = true }
            val finishTriesField = HaAuth::class.java.getDeclaredField("finishTries").apply { isAccessible = true }
            finishTriesField.setInt(HaAuth, 10)
            repeat(12) {
                finishAtField.setLong(HaAuth, 0L)
                HaAuth.finishSignOuts()
            }
            assertEquals("claimed entry never dropped by finishSignOuts while screen is up", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })

            // Simulate app restart: startup recovery restores RevokeUnconfirmed, preserves account name,
            // and leaves finishSignOuts free to end the admin sign-in even if nobody taps.
            SetupPrefs(app).panelAccountName = null
            HaAuth.wakeFinishSignOuts() // simulates process restart clearing in-memory panelClaimed
            PanelAccountCoordinator.resetForTests()
            PanelAccountCoordinator.recoverOnStartup(app)
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)
            assertEquals("panelAccountName restored by recovery", "Wall panel", PanelAccountCoordinator.panelAccountDisplayName(app))

            // After restart: first proof alone must NOT settle a keepAsking entry (even when background is slowed down)
            blockRevoke = false
            ha.onRefresh = { _, defaultRefresh ->
                Thread.sleep(25)
                defaultRefresh()
            }
            HaAuth.finishSignOuts()
            until("1st proof revoked old admin and finished") {
                ha.isRevoked(ha.adminAuth.refreshToken) && !keepProvedEmpty() && inHandEmpty()
            }
            assertEquals("entry stays until second proof >= 5 s later", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
            assertEquals("screen stays RevokeUnconfirmed before second proof", PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // Simulate HA losing power within 1 s and reviving the admin token: second check fails and starts over
            ha.refreshTokens[ha.adminAuth.refreshToken]?.revoked = false
            now += 5_000L
            HaAuth.finishSignOuts()
            until("revived admin check reset 1st proof") { keepProvedEmpty() && inHandEmpty() }
            assertEquals("revived admin entry NOT settled", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // Next try revokes + proves first time again, then >= 5 s later proves second time -> settles and advances screen to Done
            now += 30_000L
            HaAuth.finishSignOuts()
            until("re-revoke 1st proof finished") { ha.isRevoked(ha.adminAuth.refreshToken) && !keepProvedEmpty() && inHandEmpty() }
            assertEquals("still waiting for second proof after re-revoke", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
            now += 5_000L
            HaAuth.finishSignOuts()
            until("2nd proof settled ending_signins, cleared recovery record, and advanced screen to Done") {
                prefs.endingSignIns().orEmpty().isEmpty() &&
                    SetupPrefs(app).panelAccountPending == null &&
                    PanelAccountCoordinator.state == PanelAccountCoordinator.UiState.Done("Wall panel") &&
                    inHandEmpty()
            }

            // A subsequent restart does NOT show RevokeUnconfirmed again
            PanelAccountCoordinator.resetForTests()
            PanelAccountCoordinator.recoverOnStartup(app)
            assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        } finally {
            HaAuth.clock = realClock
        }
    }

    @Test
    fun secondAdminSignInAfterUnconfirmedRevokeClearsStaleRecordAndCreatesOwnAccount() {
        val adminB = ha.addUser(id = "admin-b", name = "Blake", groupIds = listOf("system-admin"), username = "blake")
        val (adminBAuth, _) = ha.issueTokens(adminB.id)

        // A's revoke stays unconfirmed
        ha.onRevoke = { _, _ -> 200 to "" }
        freshSignInAsAdmin(ha.adminAuth)
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

        // B signs in as admin during setup -> stale recovery cleared, B gets offered and creates a real non-admin account
        ha.onRevoke = null
        freshSignInAsAdmin(adminBAuth)
        assertNull("stale recovery cleared when another admin signed in", SetupPrefs(app).panelAccountPending)
        PanelAccountCoordinator.onHaStepDone(app)
        assertTrue(PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Offer)

        PanelAccountCoordinator.createAccount(app)
        assertTrue("Done with B's new panel account", PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Done)
        assertNotEquals("B's admin token is NOT active", adminBAuth.refreshToken, prefs.auth!!.refreshToken)
        assertTrue("B's admin token revoked", ha.isRevoked(adminBAuth.refreshToken))
    }

    @Test
    fun keystoreOutageDuringSwapKeepsAdminSignInAndCleansUpNewUser() {
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        assertTrue(PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Offer)

        // Cache admin token before Keystore goes down
        val cachedLatch = CountDownLatch(1)
        var cached = false
        HaAuth.accessToken(force = false) { cached = it is HaAuth.Access.Ok; cachedLatch.countDown() }
        assertTrue(cachedLatch.await(5, TimeUnit.SECONDS))
        assertTrue(cached)

        PanelAccountCoordinator.clientFactory = {
            PanelAccountClient(
                http = ha.httpPoster,
                jsonHttp = ha.jsonHttp,
                connectWs = { url ->
                    val ws = ha.connectWs(url)
                    if (ha.createdCredentials().isNotEmpty()) FakeAndroidKeyStore.down = true
                    ws
                },
            )
        }

        PanelAccountCoordinator.createAccount(app)
        FakeAndroidKeyStore.down = false
        assertEquals(PanelAccountCoordinator.UiState.FailedClean, PanelAccountCoordinator.state)
        assertEquals("admin sign-in preserved", ha.adminAuth, prefs.auth)
        assertFalse("admin token not revoked", ha.isRevoked(ha.adminAuth.refreshToken))
        assertTrue("created user cleaned up", ha.createdUsers().isEmpty())
    }

    @Test
    fun homeMoveCancelsOfferAndWipesEndingWithoutSendingTokenToNewHome() {
        ha.onRevoke = { _, _ -> 200 to "" }
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)
        assertTrue(prefs.endingSignIns().orEmpty().isNotEmpty())

        prefs.apiEncryption = true
        val moves = HomeMoves(prefs)
        prefs.setUrlSetting("http://192.0.2.99:8123", moves.changed("http://192.0.2.99:8123"))
        assertTrue(prefs.answerLeftHome(another = true))
        HaAuth.forgetSignOuts()
        PanelAccountCoordinator.onPlaceEnded(app)

        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertTrue("ending_signins wiped on home move", prefs.endingSignIns().orEmpty().isEmpty())
        assertNull(SetupPrefs(app).panelAccountPending)
        assertTrue("no token sent to new home", ha.httpCalls.none { "192.0.2.99" in it })
    }

    @Test
    fun existingPanelGuardsBlockOfferUsingRealPrefs() {
        HaAuth.storeSignIn(ha.adminAuth, "test")

        // 1. Already used as a wall panel (prefs.usedAsPanel = true)
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().putBoolean("corner_hint_done", true).commit()
        assertTrue(prefs.usedAsPanel)
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().remove("corner_hint_done").commit()
        assertFalse(prefs.usedAsPanel)

        // 2. Dashboard step already answered (setup.dashboardAnswered = true)
        SetupPrefs(app).dashboardAnswered = true
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        SetupPrefs(app).dashboardAnswered = false

        // 3. Outside setup flow (inSetupFlow = false)
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = false)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        // 4. Setup preview (setupPreview = true)
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = true, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        // 5. Non-touch frame
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.NONE, setupPreview = false, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        // 6. Glassworks Pocket
        app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().putBoolean("pocket", true).commit()
        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
    }

    @Test
    fun offeredAtMostOncePerSignIn() {
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        assertTrue(PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Offer)

        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
    }

    @Test
    fun supersessionWithUnconfirmedCleanupShowsSupersededLeftoverState() {
        val other = ha.addUser(id = "other-admin", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(other.id)
        var delayCalls = 0
        PanelAccountCoordinator.delay = { _ ->
            if (++delayCalls == 1) {
                // Real HA revokes the replaced sign-in when another user signs in
                ha.refreshTokens[ha.adminAuth.refreshToken]?.revoked = true
                ha.accessTokens.entries.removeIf { it.value.refreshToken == ha.adminAuth.refreshToken }
                HaAuth.storeSignIn(otherAuth, "other-user")
                PanelAccountCoordinator.onSignInChanged(app)
            }
        }

        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)

        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)
        assertTrue(PanelAccountCoordinator.hasNotice)
        assertEquals("newer sign-in remains active", otherAuth, prefs.auth)
        // A later sign-in change does NOT wipe the leftover notice before Continue is tapped
        PanelAccountCoordinator.onSignInChanged(app)
        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)
        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertFalse(PanelAccountCoordinator.hasNotice)
    }

    @Test
    fun signOutDuringSettleShowsSupersededLeftoverWhileSignedOutAndAcrossNextSignIn() {
        val other = ha.addUser(id = "next-user", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(other.id)
        var delayCalls = 0
        PanelAccountCoordinator.delay = { _ ->
            if (++delayCalls == 1) {
                // Someone signs out during the 5 s settle (revoking the cached admin token too)
                val latch = CountDownLatch(1)
                HaAuth.signOut("ha-button") { latch.countDown() }
                assertTrue(latch.await(5, TimeUnit.SECONDS))
                ha.accessTokens.entries.removeIf { it.value.refreshToken == ha.adminAuth.refreshToken }
                PanelAccountCoordinator.onSignInChanged(app)
            }
        }

        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)

        // Even while signed out, SupersededLeftover is active and hasNotice is true so setup shows it
        assertNull(prefs.auth)
        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)
        assertTrue("hasNotice true while signed out", PanelAccountCoordinator.hasNotice)

        // Next sign-in does NOT erase the leftover notice before the person taps Continue
        HaAuth.storeSignIn(otherAuth, "next-signin")
        PanelAccountCoordinator.onSignInChanged(app)
        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)

        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
    }

    @Test
    fun signInChangedBeforeRollbackNeverShowsPanelStillUsesYours() {
        val other = ha.addUser(id = "other-2", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(other.id)
        // Login fails while another sign-in lands and cleanup fails -> SupersededLeftover (never FailedLeftover!)
        ha.onLoginFlowSubmit = { flowId, _ ->
            HaAuth.storeSignIn(otherAuth, "other-signin")
            ha.refreshTokens[ha.adminAuth.refreshToken]?.revoked = true
            ha.accessTokens.entries.removeIf { it.value.refreshToken == ha.adminAuth.refreshToken }
            PanelAccountCoordinator.onSignInChanged(app)
            200 to """{"type":"form","flow_id":"$flowId","step_id":"init","errors":{"base":"invalid_auth"}}"""
        }

        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)

        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)
    }

    @Test
    fun realKeystoreOutageDuringRecoveryAndRetryKeepsRecordAndNeverClaimsDone() {
        ha.onRevoke = { _, _ -> 200 to "" }
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

        // Simulate cold restart with Android Keystore unavailable (fresh KioskPrefs has no cached open secret)
        PanelAccountCoordinator.resetForTests()
        FakeAndroidKeyStore.down = true
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        assertEquals(AuthRead.Unavailable, HaAuth.authState)
        PanelAccountCoordinator.recoverOnStartup(app)
        assertNotNull("recovery record NOT dropped during real Keystore outage", SetupPrefs(app).panelAccountPending)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)

        // Tapping Try again during real Keystore outage NEVER returns Done and stays neutral
        PanelAccountCoordinator.retryRevoke(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)
        assertNotNull("recovery record still present", SetupPrefs(app).panelAccountPending)
        FakeAndroidKeyStore.down = false
    }

    @Test
    fun placeEndedDuringWaitBlocksTokensEvenAtSameAddress() {
        var delayCalls = 0
        var callsAfterPlaceEnded = -1
        PanelAccountCoordinator.delay = { _ ->
            if (++delayCalls == 1) {
                // Simulate PanelDevice.followPlace() having already cleared placeEnded while another HA sits at the same IP
                prefs.placeEnded = false
                PanelAccountCoordinator.onPlaceEnded(app)
                callsAfterPlaceEnded = ha.httpCalls.size
            }
        }

        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)

        assertEquals("no HTTP calls sent after onPlaceEnded even at same address", callsAfterPlaceEnded, ha.httpCalls.size)
        assertEquals(PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel"), PanelAccountCoordinator.state)
    }

    @Test
    fun tryAgainWorksAfterStartupKeystoreOutageOnHalfMadeUser() {
        val halfMade = ha.addUser(id = "half-outage", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_outage")
        HaAuth.storeSignIn(ha.adminAuth, "test")
        SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.SIGNING_IN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_outage",
            userId = halfMade.id,
            knownUserIds = setOf(ha.adminUser.id),
            loginOwned = true,
        ).encode()

        // Cold startup while Keystore is down (fresh KioskPrefs has no cached open secret) -> FailedLeftover with empty freshSignIn
        FakeAndroidKeyStore.down = true
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        assertEquals(AuthRead.Unavailable, HaAuth.authState)
        PanelAccountCoordinator.recoverOnStartup(app)
        assertEquals(PanelAccountCoordinator.UiState.FailedLeftover("Wall panel"), PanelAccountCoordinator.state)

        // Keystore returns; tapping Try again takes stored sign-in, cleans up half-made user, and finishes
        FakeAndroidKeyStore.down = false
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.Done("Wall panel"), PanelAccountCoordinator.state)
        assertNull("half-made user cleaned up on retry", ha.users[halfMade.id])
    }

    @Test
    fun adminEndingSignInSurvivesOutageLongerThanFiveMinutesAndRevokesWhenHaReturns() {
        val realClock = HaAuth.clock
        var now = 1_000_000L
        HaAuth.clock = { now }
        try {
            var haReachable = false
            var revokeAttempts = 0
            ha.onRevoke = { _, defaultRevoke ->
                revokeAttempts++
                if (haReachable) defaultRevoke() else -1 to ""
            }

            freshSignInAsAdmin()
            PanelAccountCoordinator.onHaStepDone(app)
            PanelAccountCoordinator.createAccount(app)
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // User taps Continue (or restarts) while Home Assistant is down for > 5 minutes
            PanelAccountCoordinator.dismiss(app)
            assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
            assertEquals(listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
            assertTrue("admin ending entry marked keepAsking", prefs.endingSignIns()!!.single().keepAsking)

            // 10 unanswered tries at 30 s intervals (5+ minutes): entry MUST NOT be dropped
            val beforeLoop = revokeAttempts
            repeat(10) { i ->
                HaAuth.finishSignOuts()
                until("fast try ${i + 1} completed") { revokeAttempts == beforeLoop + i + 1 && inHandEmpty() }
                now += 30_000L
            }
            assertEquals("10 fast tries ran", beforeLoop + 10, revokeAttempts)
            assertEquals("admin ending entry still kept after 10 unanswered tries", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })

            // Within the 10-minute slow backoff window, finishSignOuts does not fire again yet
            now += 60_000L
            HaAuth.finishSignOuts()
            until("inHand idle during slow backoff") { inHandEmpty() }
            assertEquals("no extra request before 10 min slow interval", beforeLoop + 10, revokeAttempts)

            // 10+ minutes later, Home Assistant is back -> 1st proof revokes & waits 5 s, 2nd proof settles
            haReachable = true
            now += 10 * 60_000L
            HaAuth.finishSignOuts()
            until("1st proof after long outage completed") { ha.isRevoked(ha.adminAuth.refreshToken) && !keepProvedEmpty() && inHandEmpty() }
            assertEquals("still held until 2nd proof >= 5 s later", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })

            now += 5_000L
            HaAuth.finishSignOuts()
            until("ending_signins cleared once 2nd proof confirmed") { prefs.endingSignIns().orEmpty().isEmpty() && inHandEmpty() }
        } finally {
            HaAuth.clock = realClock
        }
    }

    @Test
    fun mixedEndingSignInsDropOrdinaryAfterTenTriesKeepAdminAndTrimOrdinaryFirst() {
        // 1. Trimming to 5 drops oldest ordinary entries before any keepAsking entry
        val admin = StoredAuth(ha.base, ha.clientId, "tok-admin-keep")
        val ord = (1..6).map { StoredAuth(ha.base, ha.clientId, "tok-ord-$it") }
        val trimmed = EndingSignIn.read(
            EndingSignIn.write(listOf(EndingSignIn(admin, "ha-uuid-1", keepAsking = true)) + ord.map { EndingSignIn(it, "ha-uuid-1") }),
        )
        assertEquals(5, trimmed.size)
        assertEquals(listOf("tok-admin-keep", "tok-ord-3", "tok-ord-4", "tok-ord-5", "tok-ord-6"), trimmed.map { it.auth.refreshToken })
        assertTrue(trimmed.first().keepAsking)

        // 2. Mixed list in finishSignOuts: ordinary entry drops after 10 unanswered tries while admin entry stays and settles on 2 proofs
        val realClock = HaAuth.clock
        var now = 3_000_000L
        HaAuth.clock = { now }
        try {
            var reachable = false
            ha.onRevoke = { _, defaultRevoke -> if (reachable) defaultRevoke() else -1 to "" }
            val otherUser = ha.addUser(id = "u-ord", name = "Jordan", groupIds = listOf("system-users"), username = "jordan")
            val (ordAuth, _) = ha.issueTokens(otherUser.id)

            freshSignInAsAdmin()
            PanelAccountCoordinator.onHaStepDone(app)
            PanelAccountCoordinator.createAccount(app)
            PanelAccountCoordinator.dismiss(app)

            // Put an ordinary ending sign-in alongside the admin keepAsking entry
            val mixed = listOf(EndingSignIn(ordAuth, "ha-uuid-1", keepAsking = false)) + prefs.endingSignIns().orEmpty()
            app.getSharedPreferences("auth", Context.MODE_PRIVATE).edit()
                .putString("ending_signins", EndingSignIn.write(mixed)).commit()
            prefs = KioskPrefs(app)
            prefsField.set(HaAuth, prefs)
            assertEquals(2, prefs.endingSignIns()!!.size)

            repeat(10) { i ->
                HaAuth.finishSignOuts()
                until("mixed try ${i + 1} finished") { inHandEmpty() }
                now += 30_000L
            }
            until("ordinary entry dropped after 10 tries, admin kept") {
                prefs.endingSignIns().orEmpty().map { it.auth } == listOf(ha.adminAuth)
            }

            reachable = true
            now += 10 * 60_000L
            HaAuth.finishSignOuts()
            until("admin waiting for 2nd proof") { ha.isRevoked(ha.adminAuth.refreshToken) && !keepProvedEmpty() && inHandEmpty() }
            assertEquals("waiting for 2nd proof", listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
            now += 5_000L
            HaAuth.finishSignOuts()
            until("admin entry settled after 2nd proof") { prefs.endingSignIns().orEmpty().isEmpty() && inHandEmpty() }
        } finally {
            HaAuth.clock = realClock
        }
    }

    @Test
    fun unexplainedMissingEndingEntryNeverCountsAsDoneAndChangedAddressLogsOnce() {
        val realClock = HaAuth.clock
        var now = 4_000_000L
        HaAuth.clock = { now }
        try {
            ha.onRevoke = { _, _ -> 200 to "" }
            freshSignInAsAdmin()
            PanelAccountCoordinator.onHaStepDone(app)
            PanelAccountCoordinator.createAccount(app)
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // Delete ending_signins without finishSignOuts proving it -> Try again MUST stay RevokeUnconfirmed
            assertTrue(prefs.forgetEnding { true })
            PanelAccountCoordinator.retryRevoke(app)
            assertEquals("unexplained missing entry never counts as Done", PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel"), PanelAccountCoordinator.state)

            // Separate check: changed address logs notRevoked only once across repeated slow retries
            PanelAccountCoordinator.dismiss(app)
            HaAuth.forgetSignOuts()
            app.getSharedPreferences("auth", Context.MODE_PRIVATE).edit()
                .putString("ending_signins", EndingSignIn.write(listOf(EndingSignIn(ha.adminAuth, "ha-uuid-1", keepAsking = true)))).commit()
            prefs = KioskPrefs(app)
            prefsField.set(HaAuth, prefs)
            prefs.setHaUrl("http://192.0.2.77:8123", "manual", "ha-uuid-1")

            val finishAtField = HaAuth::class.java.getDeclaredField("finishAt").apply { isAccessible = true }
            finishAtField.setLong(HaAuth, 0L)
            repeat(3) { i ->
                HaAuth.finishSignOuts()
                until("changed-address pass ${i + 1} finished") { hasMovedLogged(ha.adminAuth.refreshToken) && inHandEmpty() }
                now += 10 * 60_000L
            }
            assertTrue("address change recorded so notRevoked logs only once", hasMovedLogged(ha.adminAuth.refreshToken))
            assertTrue("no revoke sent to changed address", ha.httpCalls.none { "192.0.2.77" in it })
        } finally {
            HaAuth.clock = realClock
        }
    }

    @Test
    fun accountSwitchDoesNotFireDuplicateRevokeReplacedAndSkipsEndingEntries() {
        var revokeCalls = 0
        ha.onRevoke = { token, defaultRevoke ->
            if (token == ha.adminAuth.refreshToken) revokeCalls++
            defaultRevoke()
        }

        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.Done("Wall panel"), PanelAccountCoordinator.state)

        // Flush HaAuth's auth thread to verify swapPanelAccount queued no duplicate revokeReplaced
        val latch = CountDownLatch(1)
        HaAuth.accessToken(force = false) { latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertEquals("account switch sends exactly one admin revoke (no revokeReplaced)", 1, revokeCalls)

        // Even while an admin keepAsking entry is still unconfirmed in ending_signins, revokeReplaced skips it
        revokeCalls = 0
        ha.onRevoke = { token, _ ->
            if (token == ha.adminAuth.refreshToken) revokeCalls++
            200 to ""
        }
        val otherUser = ha.addUser(id = "u-next", name = "Casey", groupIds = listOf("system-users"), username = "casey")
        val (nextAuth, _) = ha.issueTokens(otherUser.id)
        app.getSharedPreferences("auth", Context.MODE_PRIVATE).edit()
            .putString("ending_signins", EndingSignIn.write(listOf(EndingSignIn(ha.adminAuth, "ha-uuid-1", keepAsking = true)))).commit()
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)

        val authChangeClass = HaAuth::class.java.declaredClasses.single { it.simpleName == "AuthChange" }
        val ctor = authChangeClass.declaredConstructors.single { it.parameterCount == 13 }.apply { isAccessible = true }
        val fakeChange = ctor.newInstance(ha.adminAuth, nextAuth, 2L, ha.adminAuth.refreshToken, true, false, false, true, true, false, false, false, "ha-uuid-1")
        val revokeReplaced = HaAuth::class.java.getDeclaredMethod("revokeReplaced", authChangeClass, StoredAuth::class.java, String::class.java).apply { isAccessible = true }
        revokeReplaced.invoke(HaAuth, fakeChange, nextAuth, ha.base)

        val latch2 = CountDownLatch(1)
        HaAuth.accessToken(force = false) { latch2.countDown() }
        assertTrue(latch2.await(5, TimeUnit.SECONDS))
        assertEquals("revokeReplaced skips an admin token already tracked in ending_signins", 0, revokeCalls)
    }

    @Test
    fun probeFinishingAfterDashboardAnsweredOrUsedAsPanelDoesNotPublishOffer() {
        // 1. dashboardAnswered flips while probe is in flight
        freshSignInAsAdmin()
        ha.onGetPanels = { defaultPanels ->
            SetupPrefs(app).dashboardAnswered = true
            FakeHaAccountServer.WsOutcome.Result(defaultPanels())
        }
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals("finished setup never reopens account offer", PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        // 2. usedAsPanel flips while probe is in flight
        SetupPrefs(app).dashboardAnswered = false
        ha.onGetPanels = null
        freshSignInAsAdmin()
        ha.onGetPanels = { defaultPanels ->
            app.getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().putBoolean("corner_hint_done", true).commit()
            FakeHaAccountServer.WsOutcome.Result(defaultPanels())
        }
        PanelAccountCoordinator.onHaStepDone(app)
        assertEquals("used panel never shows late account offer", PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
    }

    @Test
    fun supersededAttemptAndDismissKeepNewerFreshSignIn() {
        val adminB = ha.addUser(id = "admin-b2", name = "Morgan", groupIds = listOf("system-admin"), username = "morgan")
        val (adminBAuth, _) = ha.issueTokens(adminB.id)

        // Admin A starts createAccount; while busy (right before createUser), Admin B signs in and records freshSignIn
        freshSignInAsAdmin(ha.adminAuth)
        PanelAccountCoordinator.onHaStepDone(app)
        ha.onListUsers = { defaultList ->
            HaAuth.storeSignIn(adminBAuth, "test")
            PanelAccountCoordinator.onSignInChanged(app) // ignored while busy
            PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
            FakeHaAccountServer.WsOutcome.Result(defaultList())
        }
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)

        // Admin B's freshSignIn MUST still be preserved so onHaStepDone offers the account screen for Admin B
        ha.onListUsers = null
        PanelAccountCoordinator.onHaStepDone(app)
        assertTrue("Admin B still offered after A superseded: ${PanelAccountCoordinator.state}", PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Offer)

        // Same when dismissing a SupersededLeftover notice after Admin B signed in (fresh tokens since Part 1 revoked A's)
        val (adminA2Auth, _) = ha.issueTokens(ha.adminUser.id)
        val (adminB2Auth, _) = ha.issueTokens(adminB.id)
        PanelAccountCoordinator.resetForTests()
        freshSignInAsAdmin(adminA2Auth)
        PanelAccountCoordinator.onHaStepDone(app)
        ha.onCreateUser = { _, _, create ->
            val u = create()
            HaAuth.storeSignIn(adminB2Auth, "test")
            PanelAccountCoordinator.onSignInChanged(app)
            PanelAccountCoordinator.onFreshSetupSignIn(app, Input.TOUCH, setupPreview = false, inSetupFlow = true)
            FakeHaAccountServer.WsOutcome.Result(org.json.JSONObject().put("user", ha.userJson(u)))
        }
        ha.onDeleteUser = { _, _ -> FakeHaAccountServer.WsOutcome.DropConnection }
        PanelAccountCoordinator.createAccount(app)
        assertTrue(PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.SupersededLeftover)
        PanelAccountCoordinator.dismiss(app)

        ha.onCreateUser = null
        ha.onDeleteUser = null
        PanelAccountCoordinator.onHaStepDone(app)
        assertTrue("Admin B still offered after dismissing SupersededLeftover: ${PanelAccountCoordinator.state}", PanelAccountCoordinator.state is PanelAccountCoordinator.UiState.Offer)
    }

    @Test
    fun startupPendingAdminRevokeDoesNotRecordNameWhenSignInChanged() {
        val panelUser = ha.addUser(id = "p-race", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_race1")
        val (panelAuth, _) = ha.issueTokens(panelUser.id)
        val otherUser = ha.addUser(id = "other-race", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(otherUser.id)

        HaAuth.storeSignIn(panelAuth, "test", notify = false)
        SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_race1",
            userId = panelUser.id,
            newTokenMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken),
        ).encode()

        // Simulate another sign-in landing right as workflow.recoverOnStartup() finishes reading panelAuth
        val testThread = Thread.currentThread()
        var armed = false
        var switched = false
        val origPrefs = prefs
        val switchingCtx = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val base = super.getSharedPreferences(name, mode)
                if (name != "auth") return base
                return object : android.content.SharedPreferences by base {
                    override fun getString(key: String?, defValue: String?): String? {
                        val v = base.getString(key, defValue)
                        if (armed && !switched && Thread.currentThread() === testThread && key == "client_id" && v != null) {
                            switched = true
                            // Next read in PanelAccountCoordinator after workflow returns PendingAdminRevoke sees otherAuth
                            HaAuth.storeSignIn(otherAuth, "test", notify = false)
                        }
                        return v
                    }
                }
            }
        }
        prefsField.set(HaAuth, KioskPrefs(switchingCtx))
        armed = true
        try {
            PanelAccountCoordinator.recoverOnStartup(app)
            assertTrue("interceptor triggered during workflow read", switched)
            assertEquals("must not show RevokeUnconfirmed for another user's sign-in", PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
            assertFalse("must not record panelAccountName for another user", PanelAccountCoordinator.hasPanelAccount(app))
        } finally {
            prefsField.set(HaAuth, origPrefs)
        }
    }

    @Test
    fun forgetEndingRestoresInMemoryValueWhenDiskCommitFails() {
        val ending = EndingSignIn(ha.adminAuth, "ha-uuid-1", keepAsking = true)
        app.getSharedPreferences("auth", Context.MODE_PRIVATE).edit()
            .putString("ending_signins", EndingSignIn.write(listOf(ending))).commit()
        val realAuth = app.getSharedPreferences("auth", Context.MODE_PRIVATE)
        var failCommit = false
        val flakyCtx = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                if (name != "auth") return super.getSharedPreferences(name, mode)
                return object : android.content.SharedPreferences by realAuth {
                    override fun edit(): android.content.SharedPreferences.Editor {
                        val e = realAuth.edit()
                        return object : android.content.SharedPreferences.Editor by e {
                            override fun remove(key: String?): android.content.SharedPreferences.Editor { e.remove(key); return this }
                            override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor { e.putString(key, value); return this }
                            override fun commit(): Boolean {
                                // Android SharedPreferencesImpl publishes edits in memory even when disk write returns false
                                e.commit()
                                return !failCommit
                            }
                        }
                    }
                }
            }
        }
        val flakyPrefs = KioskPrefs(flakyCtx)
        assertEquals(listOf(ha.adminAuth), flakyPrefs.endingSignIns().orEmpty().map { it.auth })

        failCommit = true
        assertFalse("failed disk commit returns false", flakyPrefs.forgetEnding { it == ha.adminAuth })
        failCommit = false
        assertEquals("previous sealed ending restored in memory after failed commit", listOf(ha.adminAuth), flakyPrefs.endingSignIns().orEmpty().map { it.auth })
    }

    @Test
    fun writePanelAccountPendingRestoresPreviousValueInMemoryWhenCommitFails() {
        val realSetup = app.getSharedPreferences("setup", Context.MODE_PRIVATE)
        var failCommit = false
        val flakyCtx = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                if (name != "setup") return super.getSharedPreferences(name, mode)
                return object : android.content.SharedPreferences by realSetup {
                    override fun edit(): android.content.SharedPreferences.Editor {
                        val e = realSetup.edit()
                        return object : android.content.SharedPreferences.Editor by e {
                            override fun remove(key: String?): android.content.SharedPreferences.Editor { e.remove(key); return this }
                            override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor { e.putString(key, value); return this }
                            override fun commit(): Boolean {
                                // Android SharedPreferencesImpl publishes edits in memory even when disk flush fails
                                e.commit()
                                return !failCommit
                            }
                        }
                    }
                }
            }
        }
        val sp = SetupPrefs(flakyCtx)

        // Prior null stays null when write fails
        failCommit = true
        assertFalse("failed commit returns false", sp.writePanelAccountPending("first-record"))
        failCommit = false
        assertNull("null restored in memory after failed first write", sp.panelAccountPending)

        // Prior value stays intact when overwrite or clear fails
        assertTrue(sp.writePanelAccountPending("prev-record"))
        failCommit = true
        assertFalse(sp.writePanelAccountPending("next-record"))
        failCommit = false
        assertEquals("previous record restored in memory after failed overwrite", "prev-record", sp.panelAccountPending)

        failCommit = true
        assertFalse(sp.writePanelAccountPending(null))
        failCommit = false
        assertEquals("previous record restored in memory after failed clear", "prev-record", sp.panelAccountPending)
    }

    @Test
    fun continueOnPreSwapRevokeUnconfirmedCleansUpAndShowsFailedClean() {
        val panelUser = ha.addUser(id = "p-preswap", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_pre1")
        HaAuth.storeSignIn(ha.adminAuth, "test", notify = false)
        SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_pre1",
            userId = panelUser.id,
            knownUserIds = setOf(ha.adminUser.id),
            loginOwned = true,
            newTokenMark = "unused-new-mark",
        ).encode()

        // Cold startup while Keystore is down -> RevokeUnconfirmed(switchConfirmed = false)
        FakeAndroidKeyStore.down = true
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        PanelAccountCoordinator.recoverOnStartup(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)

        // Keystore returns; user taps Continue -> cleans up half-made user and shows FailedClean (not silent Idle)
        FakeAndroidKeyStore.down = false
        PanelAccountCoordinator.dismiss(app)
        assertNull("half-made user cleaned up on Continue", ha.users[panelUser.id])
        assertNull("recovery record cleared after cleanup", SetupPrefs(app).panelAccountPending)
        assertEquals("Continue after pre-swap cleanup shows FailedClean", PanelAccountCoordinator.UiState.FailedClean, PanelAccountCoordinator.state)
        assertNull("admin sign-in not marked answered while FailedClean is shown", SetupPrefs(app).panelAccountAnswered)

        // User can tap Try again from FailedClean and finish creating the account
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.Done("Wall panel"), PanelAccountCoordinator.state)
    }

    @Test
    fun continueOnRevokeUnconfirmedAlwaysRunsCleanupOffMainThreadEvenWhenKeystoreReturnsBetweenReads() {
        val panelUser = ha.addUser(id = "p-bgclean", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_bg1")
        HaAuth.storeSignIn(ha.adminAuth, "test", notify = false)
        SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_bg1",
            userId = panelUser.id,
            knownUserIds = setOf(ha.adminUser.id),
            loginOwned = true,
            newTokenMark = "unused-new-mark",
        ).encode()

        FakeAndroidKeyStore.down = true
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        PanelAccountCoordinator.recoverOnStartup(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)

        val callerThread = Thread.currentThread()
        val deleteThread = java.util.concurrent.atomic.AtomicReference<Thread?>()
        val doneLatch = CountDownLatch(1)
        ha.onDeleteUser = { _, del ->
            deleteThread.set(Thread.currentThread())
            if (del()) FakeHaAccountServer.WsOutcome.Result(null) else FakeHaAccountServer.WsOutcome.Error("not_found", "User not found")
        }

        // Flip Keystore back on right after dismiss's initial caller-thread auth read, before workflow runs
        PanelAccountCoordinator.background = { name, work ->
            Thread({
                try {
                    FakeAndroidKeyStore.down = false
                    work()
                } finally {
                    doneLatch.countDown()
                }
            }, name).apply { isDaemon = true }.start()
        }
        // Also flip Keystore on if authState is queried a second time on caller thread (reproduces old else-branch race)
        val origPrefs = prefs
        var authReadsOnCaller = 0
        val flippingCtx = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val base = super.getSharedPreferences(name, mode)
                if (name != "auth") return base
                return object : android.content.SharedPreferences by base {
                    override fun getString(key: String?, defValue: String?): String? {
                        if (Thread.currentThread() === callerThread && key == "refresh_token" && ++authReadsOnCaller >= 3) {
                            FakeAndroidKeyStore.down = false
                        }
                        return base.getString(key, defValue)
                    }
                }
            }
        }
        prefsField.set(HaAuth, KioskPrefs(flippingCtx))
        try {
            PanelAccountCoordinator.dismiss(app)
            assertTrue("background cleanup thread ran", doneLatch.await(5, TimeUnit.SECONDS))
            assertNotNull("deleteUser was called", deleteThread.get())
            assertTrue("cleanup must not run on caller/main thread", deleteThread.get() !== callerThread)
            assertEquals("panel-account-cleanup", deleteThread.get()?.name)
            assertEquals(PanelAccountCoordinator.UiState.FailedClean, PanelAccountCoordinator.state)
        } finally {
            prefsField.set(HaAuth, origPrefs)
            FakeAndroidKeyStore.down = false
        }
    }

    @Test
    fun lostCreateReplyMatchingUserSetsMaybeOtherPanelTrueWhileCreatedUserLeavesItFalse() {
        // Case 1: createUser answer lost while a user with matching display name appears -> found by name only -> maybeOtherPanel = true
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        ha.onCreateUser = { _, _, create ->
            create()
            FakeHaAccountServer.WsOutcome.DropConnection
        }
        PanelAccountCoordinator.createAccount(app)
        assertEquals(
            PanelAccountCoordinator.UiState.FailedLeftover("Wall panel", maybeOtherPanel = true),
            PanelAccountCoordinator.state,
        )

        // Signing out / switching sign-in carries maybeOtherPanel = true into SupersededLeftover
        val other = ha.addUser(id = "other-uncertain", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(other.id)
        HaAuth.storeSignIn(otherAuth, "test", notify = false)
        PanelAccountCoordinator.onSignInChanged(app)
        assertEquals(
            PanelAccountCoordinator.UiState.SupersededLeftover("Wall panel", maybeOtherPanel = true),
            PanelAccountCoordinator.state,
        )

        // Case 2: this panel really created the user (received its id), then createLogin + rollback delete fail -> maybeOtherPanel = false
        PanelAccountCoordinator.dismiss(app)
        PanelAccountCoordinator.resetForTests()
        val (admin2Auth, _) = ha.issueTokens(ha.adminUser.id)
        freshSignInAsAdmin(admin2Auth)
        ha.onCreateUser = null
        ha.onCreateCredentials = { _, _, _, _ -> FakeHaAccountServer.WsOutcome.Error("unknown_error", "refused") }
        ha.onDeleteUser = { _, _ -> FakeHaAccountServer.WsOutcome.DropConnection }
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(
            PanelAccountCoordinator.UiState.FailedLeftover("Wall panel 2", maybeOtherPanel = false),
            PanelAccountCoordinator.state,
        )
    }

    @Test
    fun startupRevokeUnconfirmedWithAdminStillActiveUsesUnconfirmedSwitch() {
        val panelUser = ha.addUser(id = "p-admin-active", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_act1")
        HaAuth.storeSignIn(ha.adminAuth, "test", notify = false)
        SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_act1",
            userId = panelUser.id,
            knownUserIds = setOf(ha.adminUser.id),
            loginOwned = true,
            newTokenMark = "unused-new-mark",
        ).encode()

        // Keystore is down when workflow.recoverOnStartup() checks currentSignIn(), then comes back (showing adminAuth)
        // right when PanelAccountCoordinator reads currentTokenMark() to pick UiState.
        FakeAndroidKeyStore.down = true
        val origPrefs = prefs
        val testThread = Thread.currentThread()
        var refreshReads = 0
        val recoveringCtx = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                val base = super.getSharedPreferences(name, mode)
                if (name != "auth") return base
                return object : android.content.SharedPreferences by base {
                    override fun getString(key: String?, defValue: String?): String? {
                        if (Thread.currentThread() === testThread && key == "refresh_token" && ++refreshReads >= 2) {
                            FakeAndroidKeyStore.down = false
                        }
                        return base.getString(key, defValue)
                    }
                }
            }
        }
        prefsField.set(HaAuth, KioskPrefs(recoveringCtx))
        try {
            PanelAccountCoordinator.recoverOnStartup(app)
            assertEquals(
                PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false),
                PanelAccountCoordinator.state,
            )
        } finally {
            prefsField.set(HaAuth, origPrefs)
            FakeAndroidKeyStore.down = false
        }
    }

    @Test
    fun continueOnConfirmedRevokeUnconfirmedAdvancesImmediatelyWhileFinishingInBackground() {
        ha.onRevoke = { _, _ -> 200 to "" }
        freshSignInAsAdmin()
        PanelAccountCoordinator.onHaStepDone(app)
        PanelAccountCoordinator.createAccount(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = true), PanelAccountCoordinator.state)
        val panelMark = PanelAccountRecovery.tokenMark(HaAuth.stored!!.refreshToken)

        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val bgThread = java.util.concurrent.atomic.AtomicReference<Thread?>()
        PanelAccountCoordinator.background = { name, work ->
            Thread({
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                    bgThread.set(Thread.currentThread())
                    work()
                } finally {
                    finished.countDown()
                }
            }, name).apply { isDaemon = true }.start()
        }

        PanelAccountCoordinator.dismiss(app)
        // Confirmed switch advances setup at once (Idle, never Working) before background completes
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertFalse("setup moves on immediately", PanelAccountCoordinator.isPending)

        release.countDown()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals("panel-account-cleanup", bgThread.get()?.name)
        assertEquals("stays Idle after background cleanup", PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertNull("recovery record cleared in background", SetupPrefs(app).panelAccountPending)
        assertEquals("panel account marked answered", panelMark, SetupPrefs(app).panelAccountAnswered)
        assertEquals(listOf(ha.adminAuth), prefs.endingSignIns().orEmpty().map { it.auth })
    }

    @Test
    fun continueOnUnconfirmedRevokeWaitsWithNeutralBusyStateAndNeverPullsOutAfterSetupEnds() {
        fun setupPreSwapKeystoreOutage(userId: String, username: String) {
            PanelAccountCoordinator.resetForTests()
            SetupPrefs(app).dashboardAnswered = false
            ha.addUser(id = userId, name = "Wall panel", groupIds = listOf("system-users"), username = username)
            HaAuth.storeSignIn(ha.adminAuth, "test", notify = false)
            SetupPrefs(app).panelAccountPending = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = username,
                userId = userId,
                knownUserIds = setOf(ha.adminUser.id),
                loginOwned = true,
                newTokenMark = "unused-new-mark",
            ).encode()
            FakeAndroidKeyStore.down = true
            prefs = KioskPrefs(app)
            prefsField.set(HaAuth, prefs)
            PanelAccountCoordinator.background = { _, work -> work() }
            PanelAccountCoordinator.recoverOnStartup(app)
            assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)
        }

        // Part 1: While setup is still on, Continue holds neutral busy state (never Working), then shows FailedClean
        setupPreSwapKeystoreOutage("p-neutral-1", "wall_panel_neu1")
        FakeAndroidKeyStore.down = false
        val release1 = CountDownLatch(1)
        val done1 = CountDownLatch(1)
        PanelAccountCoordinator.background = { name, work ->
            Thread({
                try {
                    assertTrue(release1.await(5, TimeUnit.SECONDS))
                    work()
                } finally {
                    done1.countDown()
                }
            }, name).apply { isDaemon = true }.start()
        }
        PanelAccountCoordinator.dismiss(app)
        assertEquals(
            "holds same neutral screen with busy=true instead of Working",
            PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false, busy = true),
            PanelAccountCoordinator.state,
        )
        release1.countDown()
        assertTrue(done1.await(5, TimeUnit.SECONDS))
        assertEquals(PanelAccountCoordinator.UiState.FailedClean, PanelAccountCoordinator.state)
        assertNull("half-made user cleaned up", ha.users["p-neutral-1"])

        // Part 2: If setup finishes before background cleanup returns, it does NOT pull the user back into setup
        setupPreSwapKeystoreOutage("p-neutral-2", "wall_panel_neu2")
        FakeAndroidKeyStore.down = false
        val release2 = CountDownLatch(1)
        val done2 = CountDownLatch(1)
        PanelAccountCoordinator.background = { name, work ->
            Thread({
                try {
                    assertTrue(release2.await(5, TimeUnit.SECONDS))
                    work()
                } finally {
                    done2.countDown()
                }
            }, name).apply { isDaemon = true }.start()
        }
        PanelAccountCoordinator.dismiss(app)
        assertEquals(
            PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false, busy = true),
            PanelAccountCoordinator.state,
        )
        SetupPrefs(app).dashboardAnswered = true
        release2.countDown()
        assertTrue(done2.await(5, TimeUnit.SECONDS))
        assertEquals("never pulls back into setup after setup finished", PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertNull("half-made user still cleaned up", ha.users["p-neutral-2"])
    }

    @Test
    fun doubleDismissAfterKeystoreOutageContinueKeepsRecoveryRecord() {
        val panelUser = ha.addUser(id = "p-dbltap", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_dbl1")
        HaAuth.storeSignIn(ha.adminAuth, "test", notify = false)
        val encoded = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_dbl1",
            userId = panelUser.id,
            knownUserIds = setOf(ha.adminUser.id),
            loginOwned = true,
            newTokenMark = "unused-new-mark",
        ).encode()
        SetupPrefs(app).panelAccountPending = encoded

        // Startup while Keystore is down -> RevokeUnconfirmed(switchConfirmed = false)
        FakeAndroidKeyStore.down = true
        prefs = KioskPrefs(app)
        prefsField.set(HaAuth, prefs)
        PanelAccountCoordinator.recoverOnStartup(app)
        assertEquals(PanelAccountCoordinator.UiState.RevokeUnconfirmed("Wall panel", switchConfirmed = false), PanelAccountCoordinator.state)

        // First Continue while Keystore is still down: keeps recovery record and moves to Idle
        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertEquals("recovery record preserved after first Continue during outage", encoded, SetupPrefs(app).panelAccountPending)

        // Second (double-tap) Continue while already Idle: returns immediately without clearing recovery record
        PanelAccountCoordinator.dismiss(app)
        assertEquals(PanelAccountCoordinator.UiState.Idle, PanelAccountCoordinator.state)
        assertEquals("double-tap Continue must not clear recovery record", encoded, SetupPrefs(app).panelAccountPending)
        FakeAndroidKeyStore.down = false
    }
}
