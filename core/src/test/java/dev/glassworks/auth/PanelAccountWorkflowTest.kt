/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Pure-JVM tests for [PanelAccountWorkflow] against [FakeHaAccountServer]: happy path,
 * random username suffixes, strict group read-back, settle/re-refresh, double-proof revoke,
 * Keystore 3-state reads, supersession cleanup/leftover, IP-ban limits, and crash recovery.
 */
class PanelAccountWorkflowTest {

    private class MemoryStore : PanelAccountStore {
        var record: PanelAccountRecovery? = null
        val endings = LinkedHashMap<String, StoredAuth>()
        val claimed = HashSet<String>()
        var keystoreUnavailable = false
        var failFinishRemove = false
        var failWrite = false
        var wakeCalls = 0
        val writtenRecords = mutableListOf<PanelAccountRecovery?>()

        override fun readRecovery(): PanelAccountRecovery? = record
        override fun writeRecovery(recovery: PanelAccountRecovery?): Boolean {
            if (failWrite && recovery != null) return false
            record = recovery
            writtenRecords += recovery
            return true
        }

        override fun readPendingAdminRevoke(adminMark: String, claim: Boolean): EndingRead {
            if (keystoreUnavailable) return EndingRead.Unavailable
            val found = endings[adminMark] ?: return EndingRead.Absent
            if (claim) claimed += found.refreshToken
            return EndingRead.Present(found)
        }

        override fun finishPendingAdminRevoke(auth: StoredAuth, confirmed: Boolean, keepClaimed: Boolean): Boolean {
            if (confirmed) {
                if (keystoreUnavailable || failFinishRemove) return false
                endings.remove(PanelAccountRecovery.tokenMark(auth.refreshToken))
                claimed -= auth.refreshToken
                return true
            }
            if (keepClaimed) {
                claimed += auth.refreshToken
            } else {
                claimed -= auth.refreshToken
                wakeCalls++
            }
            return true
        }

        override fun wakeFinishSignOuts() {
            claimed.clear()
            wakeCalls++
        }
    }

    private class MemoryAuthBridge(
        private val ha: FakeHaAccountServer,
        private val store: MemoryStore,
    ) : PanelAccountAuthBridge {
        var current: StoredAuth? = ha.adminAuth
        var currentUnavailable = false
        var epoch: Long = 1L
        var movedBase: String = ha.base
        var swapFailsWithKeystore = false
        var onBeforeSwap: (() -> Unit)? = null
        var swapCalls = 0

        override fun currentSignIn(): CurrentSignIn = when {
            currentUnavailable -> CurrentSignIn.Unavailable
            current == null -> CurrentSignIn.Absent
            else -> CurrentSignIn.Present(current!!, epoch)
        }
        override fun isMoved(haBase: String): Boolean = !FrontendUrls.sameOrigin(haBase, movedBase)
        override fun accessToken(expectedEpoch: Long, haBase: String): String? {
            if (currentUnavailable || epoch != expectedEpoch || isMoved(haBase)) return null
            val auth = current ?: return null
            return ha.activeAccessTokenFor(auth.refreshToken)
        }

        override fun swapToPanelAccount(
            expectedEpoch: Long,
            oldAdmin: StoredAuth,
            newAuth: StoredAuth,
            first: TokenResult.Ok,
        ): PanelAccountAuthBridge.SwapResult {
            swapCalls++
            onBeforeSwap?.invoke()
            if (isMoved(oldAdmin.haBase)) return PanelAccountAuthBridge.SwapResult.Moved
            if (currentUnavailable) return PanelAccountAuthBridge.SwapResult.StoreFailed
            if (epoch != expectedEpoch || current?.refreshToken != oldAdmin.refreshToken) {
                return PanelAccountAuthBridge.SwapResult.SignInChanged
            }
            if (swapFailsWithKeystore) return PanelAccountAuthBridge.SwapResult.StoreFailed
            store.endings[PanelAccountRecovery.tokenMark(oldAdmin.refreshToken)] = oldAdmin
            store.claimed += oldAdmin.refreshToken
            current = newAuth
            epoch++
            return PanelAccountAuthBridge.SwapResult.Swapped
        }
    }

    private fun fixture(
        ha: FakeHaAccountServer = FakeHaAccountServer(),
        store: MemoryStore = MemoryStore(),
        bridge: MemoryAuthBridge = MemoryAuthBridge(ha, store),
        delays: MutableList<Long> = mutableListOf(),
        logs: MutableList<String> = mutableListOf(),
        passwords: MutableList<CharArray> = mutableListOf(),
        suffix: () -> String = PanelAccountWorkflow::generateUsernameSuffix,
    ): Triple<PanelAccountWorkflow, MemoryStore, MemoryAuthBridge> {
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = { "Wall panel" },
            passwordGenerator = { PanelAccountWorkflow.generateRandomPassword().also { passwords += it } },
            usernameSuffixGenerator = suffix,
            delay = { ms -> delays += ms },
            log = { logs += it },
        )
        return Triple(wf, store, bridge)
    }

    @Test
    fun happyPathCreatesSignsInVerifiesWaitsProvesTwiceAndWipesEndingBeforeDone() {
        val ha = FakeHaAccountServer()
        val delays = mutableListOf<Long>()
        val logs = mutableListOf<String>()
        val passwords = mutableListOf<CharArray>()
        val (wf, store, bridge) = fixture(ha, delays = delays, logs = logs, passwords = passwords)

        val probe = wf.probe(ha.base, ha.adminAccessToken)
        assertTrue("eligible admin with homeassistant provider: $probe", probe is PanelAccountClient.ProbeResult.Eligible)
        assertFalse((probe as PanelAccountClient.ProbeResult.Eligible).adminOnlyDashboard)

        val outcome = wf.createAccount(expectedEpoch = 1L, oldAdmin = ha.adminAuth)
        val created = ha.createdUsers().single()
        val newMark = PanelAccountRecovery.tokenMark(bridge.current!!.refreshToken)
        assertEquals(PanelAccountWorkflow.Outcome.Done("Wall panel", created.id, newMark), outcome)

        // Display name is "Wall panel"; username has a 6-char random suffix
        assertEquals("Wall panel", created.name)
        assertEquals(listOf(PanelAccountClient.GROUP_USERS), created.groupIds)
        assertFalse(created.isAdmin)
        assertFalse(created.isOwner)
        val uname = ha.createdCredentials().single().username
        assertTrue("username has random 6-char suffix: $uname", Regex("^wall_panel_[a-z0-9]{6}$").matches(uname))

        // Waited 3 s before swap and 5 s between first and second invalid_grant proofs
        assertEquals(listOf(PanelAccountWorkflow.PRE_SWAP_SETTLE_MS, PanelAccountWorkflow.REVOKE_SETTLE_MS), delays)

        // By the time Done is returned, old admin is revoked AND already removed from ending_signins
        assertNotEquals(ha.adminAuth.refreshToken, bridge.current!!.refreshToken)
        assertTrue("old admin revoked", ha.isRevoked(ha.adminAuth.refreshToken))
        assertFalse("new account not revoked", ha.isRevoked(bridge.current!!.refreshToken))
        assertTrue("ending_signins already empty before Done", store.endings.isEmpty())
        assertNull("recovery record cleared before Done", store.record)

        // Recovery records written before mutating calls and never held passwords
        val steps = store.writtenRecords.map { it?.step }
        assertTrue("ordered persistence: $steps", steps.containsAll(listOf(
            PanelAccountRecovery.Step.CREATING_USER,
            PanelAccountRecovery.Step.CREATING_LOGIN,
            PanelAccountRecovery.Step.SIGNING_IN,
            PanelAccountRecovery.Step.REVOKING_ADMIN,
            null,
        )))

        // Password was zeroed in finally and never logged or stored
        val pw = passwords.single()
        assertTrue("password zeroed in finally", pw.all { it == '\u0000' })
        val credPassword = ha.createdCredentials().single().password
        assertTrue("high-entropy password", credPassword.length >= 32)
        assertTrue("password never logged", logs.none { credPassword in it })
        assertTrue("password never in recovery", store.writtenRecords.filterNotNull().none { credPassword in it.encode() })
    }

    @Test
    fun doneIsOnlyReturnedAfterSecondProofWipesSealedAdmin() {
        val ha = FakeHaAccountServer()
        var adminRefreshes = 0
        ha.onRefresh = { token, defaultRefresh ->
            if (token == ha.adminAuth.refreshToken) {
                adminRefreshes++
                // First proof returns 400 invalid_grant, second proof after 5 s returns 503 (HA restarting)
                if (adminRefreshes == 2) 503 to "restarting" else defaultRefresh()
            } else {
                defaultRefresh()
            }
        }
        val (wf, store, _) = fixture(ha)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("second proof failure returns RevokeUnconfirmed, never Done: $outcome", outcome is PanelAccountWorkflow.Outcome.RevokeUnconfirmed)
        assertTrue("old admin remains in ending_signins", store.endings.containsKey(PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken)))
        assertTrue("old admin stays claimed while unconfirmed screen is up", ha.adminAuth.refreshToken in store.claimed)
        assertEquals(PanelAccountRecovery.Step.REVOKING_ADMIN, store.record?.step)

        // Retry succeeds once HA answers invalid_grant on both checks -> wipes ending entry BEFORE Done
        ha.onRefresh = null
        val retry = wf.retryRevoke()
        assertTrue(retry is PanelAccountWorkflow.Outcome.Done)
        assertTrue("ending_signins empty when Done returns", store.endings.isEmpty())
        assertTrue("claim released on Done", store.claimed.isEmpty())
        assertNull(store.record)
    }

    @Test
    fun newTokenRefreshedAfterSettleBeforeSwapAndFailureKeepsAdmin() {
        val ha = FakeHaAccountServer()
        ha.onRefresh = { token, defaultRefresh ->
            if (token != ha.adminAuth.refreshToken) 400 to """{"error":"invalid_grant"}""" else defaultRefresh()
        }
        val (wf, store, bridge) = fixture(ha)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertEquals("swap never executed when post-settle refresh failed", 0, bridge.swapCalls)
        assertEquals("admin sign-in kept", ha.adminAuth, bridge.current)
        assertTrue("created user cleaned up", ha.createdUsers().isEmpty())
        assertTrue("created login cleaned up", ha.createdCredentials().isEmpty())
        assertTrue("no ending sign-in written", store.endings.isEmpty())
    }

    @Test
    fun secondAdminSignInAfterUnconfirmedRevokeDoesNotReturnFalseDone() {
        val ha = FakeHaAccountServer()
        val adminB = ha.addUser(id = "admin-2", name = "Blake", groupIds = listOf("system-admin"), username = "blake")
        val (adminBAuth, _) = ha.issueTokens(adminB.id)

        // A's revoke was left unconfirmed
        ha.onRevoke = { _, _ -> 200 to "" }
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        val (wf, _, _) = fixture(ha, store, bridge)
        val first = wf.createAccount(1L, ha.adminAuth)
        assertTrue(first is PanelAccountWorkflow.Outcome.RevokeUnconfirmed)

        // Now B signs in as an administrator and taps Create an account (while A's stale record exists)
        ha.onRevoke = null
        bridge.current = adminBAuth
        bridge.epoch = 10L
        val second = wf.createAccount(10L, adminBAuth)
        assertTrue("creates a real account for B: $second", second is PanelAccountWorkflow.Outcome.Done)
        assertNotEquals("B's admin token is no longer active", adminBAuth.refreshToken, bridge.current!!.refreshToken)
        assertTrue("B's admin token was revoked", ha.isRevoked(adminBAuth.refreshToken))
        assertEquals("second panel user was created", 2, ha.createdUsers().count { it.groupIds == listOf("system-users") })
    }

    @Test
    fun concurrentSignInDuringRevokeProofDoesNotReturnDone() {
        val ha = FakeHaAccountServer()
        val otherAdmin = ha.addUser(id = "admin-other", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(otherAdmin.id)
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        var delayCalls = 0
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = { "Wall panel" },
            delay = { _ ->
                // Another sign-in lands during the 5 s revoke confirmation wait (2nd delay)
                if (++delayCalls == 2) {
                    bridge.current = otherAuth
                    bridge.epoch = 99L
                }
            },
        )

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("never returns Done and names the user left in HA: $outcome", outcome is PanelAccountWorkflow.Outcome.SupersededLeftover)
        assertEquals("Wall panel", (outcome as PanelAccountWorkflow.Outcome.SupersededLeftover).displayName)
        assertEquals("newer sign-in stays active", otherAuth, bridge.current)
        assertNull("recovery cleared", store.record)
    }

    @Test
    fun supersessionDuringSettleRevokesOldAdminAndNamesLeftover() {
        // Matching real HA: signing in as B revokes A's token immediately -> cleanup gets 401 -> SupersededLeftover names the created user
        val ha = FakeHaAccountServer()
        val otherUser = ha.addUser(id = "other-1", name = "Sam", groupIds = listOf("system-admin"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(otherUser.id)
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        var delayCalls = 0
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = { "Wall panel" },
            delay = { _ ->
                if (++delayCalls == 1) {
                    // Simulate HaAuth.onSignedIn revoking A's replaced sign-in when B signs in
                    ha.refreshTokens[ha.adminAuth.refreshToken]?.revoked = true
                    ha.accessTokens.entries.removeIf { it.value.refreshToken == ha.adminAuth.refreshToken }
                    bridge.current = otherAuth
                    bridge.epoch = 5L
                }
            },
        )

        val out = wf.createAccount(1L, ha.adminAuth)
        assertTrue("revoked admin token causes SupersededLeftover naming the created user: $out", out is PanelAccountWorkflow.Outcome.SupersededLeftover)
        assertEquals("Wall panel", (out as PanelAccountWorkflow.Outcome.SupersededLeftover).displayName)
        assertEquals("swap never executed", 0, bridge.swapCalls)
        assertEquals("newer sign-in stays active", otherAuth, bridge.current)
        assertNull(store.record)
    }

    @Test
    fun loginCreateNotSentDoesNotDeleteLoginByUsernameAndUsernamesHaveRandomSuffix() {
        val ha = FakeHaAccountServer()
        // Another user already has a login; simulate WS connect failure right before createLogin is sent
        ha.credentials["wall_panel_abc123"] = FakeHaAccountServer.Credential("other-panel", "wall_panel_abc123", "other-pw")
        var wsConnects = 0
        var deleteLoginCalled = false
        ha.onConnectWs = {
            wsConnects++
            // 1 = listUsers, 2 = createUser, 3 = createLogin (fail before sending!)
            if (wsConnects == 3) throw IOException("connection refused")
        }
        ha.onDeleteCredentials = { _, _ ->
            deleteLoginCalled = true
            FakeHaAccountServer.WsOutcome.Result(null)
        }
        val (wf, store, bridge) = fixture(ha, suffix = { "abc123" })

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertFalse("deleteLogin NEVER called when createLogin was NotSent", deleteLoginCalled)
        assertNotNull("someone else's login untouched", ha.credentials["wall_panel_abc123"])
        assertTrue("created user deleted cleanly", ha.createdUsers().isEmpty())
        assertEquals(ha.adminAuth, bridge.current)
        assertNull(store.record)
    }

    @Test
    fun cleanupNeverDeletesPreExistingUserReturnedByCurrentUser() {
        val ha = FakeHaAccountServer()
        val preExisting = ha.addUser(id = "pre-admin-1", name = "Existing Admin", groupIds = listOf("system-admin"), username = "existing")
        ha.onCurrentUser = {
            JSONObject()
                .put("id", preExisting.id)
                .put("name", preExisting.name)
                .put("is_owner", false)
                .put("is_admin", true)
                .put("credentials", org.json.JSONArray())
                .put("mfa_modules", org.json.JSONArray())
        }
        val (wf, _, bridge) = fixture(ha)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertEquals(PanelAccountWorkflow.Outcome.FailedLeftover("Wall panel", preExisting.id), outcome)
        assertNotNull("pre-existing user MUST NOT be deleted", ha.users[preExisting.id])
        assertTrue("our newly created user was deleted", ha.createdUsers().none { it.name == "Wall panel" })
        assertEquals("admin sign-in kept", ha.adminAuth, bridge.current)
    }

    @Test
    fun unexpectedAdminCreatedDuringLoginIsDeletedByCleanup() {
        val ha = FakeHaAccountServer()
        // Simulate HA auto-creating a brand-new admin user DURING login (not pre-existing before listUsers)
        ha.onCurrentUser = {
            val autoAdmin = ha.users["auto-admin-99"] ?: ha.addUser(id = "auto-admin-99", name = "Orphan Admin", groupIds = listOf("system-admin"))
            JSONObject()
                .put("id", autoAdmin.id)
                .put("name", autoAdmin.name)
                .put("is_owner", false)
                .put("is_admin", true)
                .put("credentials", org.json.JSONArray())
                .put("mfa_modules", org.json.JSONArray())
        }
        val (wf, store, bridge) = fixture(ha)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertNull("newly auto-created admin deleted", ha.users["auto-admin-99"])
        assertTrue("our created user deleted", ha.createdUsers().isEmpty())
        assertTrue("our created login deleted", ha.createdCredentials().isEmpty())
        assertEquals(ha.adminAuth, bridge.current)
        assertNull(store.record)
    }

    @Test
    fun extraGroupAlongsideSystemUsersIsRejectedAndCleanedUp() {
        val ha = FakeHaAccountServer()
        ha.onCreateUser = { name, _, _ ->
            val u = ha.addUser(name = name, groupIds = listOf("system-users", "extra-group"))
            FakeHaAccountServer.WsOutcome.Result(JSONObject().put("user", ha.userJson(u)))
        }
        val (wf, store, bridge) = fixture(ha)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertTrue("user with extra group deleted", ha.createdUsers().isEmpty())
        assertEquals(ha.adminAuth, bridge.current)
        assertNull(store.record)
    }

    @Test
    fun keystoreUnavailableDuringRecoveryRetryAndFinalWipeNeverClaimsDone() {
        val ha = FakeHaAccountServer()
        val panelUser = ha.addUser(id = "panel-1", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_123456")
        val (panelAuth, _) = ha.issueTokens(panelUser.id)
        val newMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken)
        val store = MemoryStore().apply {
            keystoreUnavailable = true
            endings[PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken)] = ha.adminAuth
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_123456",
                userId = panelUser.id,
                newTokenMark = newMark,
            )
        }
        val bridge = MemoryAuthBridge(ha, store).apply { current = panelAuth; epoch = 2L }
        val (wf, _, _) = fixture(ha, store, bridge)

        // Startup recovery keeps record while Keystore is down
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke("Wall panel", panelUser.id, newMark), wf.recoverOnStartup())
        assertNotNull("recovery record NOT dropped during Keystore outage", store.record)

        // retryRevoke returns RevokeUnconfirmed (never Done) while Keystore is down
        assertEquals(PanelAccountWorkflow.Outcome.RevokeUnconfirmed("Wall panel", panelUser.id, newMark), wf.retryRevoke())

        // Even if Keystore reads fine but fails during final wipe of ending_signins -> RevokeUnconfirmed (never Done)
        store.keystoreUnavailable = false
        store.failFinishRemove = true
        assertEquals(PanelAccountWorkflow.Outcome.RevokeUnconfirmed("Wall panel", panelUser.id, newMark), wf.retryRevoke())
        assertNotNull("recovery kept when ending_signins wipe failed", store.record)
    }

    @Test
    fun continueOnUnconfirmedRevokeKeepsEndingSignInAndWakesFinishSignOuts() {
        val ha = FakeHaAccountServer()
        ha.onRevoke = { _, _ -> 200 to "" }
        val (wf, store, _) = fixture(ha)

        assertTrue(wf.createAccount(1L, ha.adminAuth) is PanelAccountWorkflow.Outcome.RevokeUnconfirmed)
        val wakesBefore = store.wakeCalls
        wf.continueWithoutRevokeConfirm()

        assertNull("recovery record cleared on Continue", store.record)
        assertTrue("ordinary EndingSignIn KEPT for finishSignOuts", store.endings.containsKey(PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken)))
        assertEquals("finishSignOuts woken", wakesBefore + 1, store.wakeCalls)
    }

    @Test
    fun nonAdminUserAndMissingProviderAreNotOffered() {
        val ha = FakeHaAccountServer()
        val normal = ha.addUser(name = "Guest", groupIds = listOf("system-users"))
        val (_, guestAccess) = ha.issueTokens(normal.id)
        val (wf, _, _) = fixture(ha)

        assertEquals(PanelAccountClient.ProbeResult.NotAdmin, wf.probe(ha.base, guestAccess))

        ha.providers.clear()
        ha.providers += JSONObject().put("type", "trusted_networks").put("name", "Trusted").put("id", JSONObject.NULL)
        assertEquals(PanelAccountClient.ProbeResult.NoProvider, wf.probe(ha.base, ha.adminAccessToken))
        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertTrue("no user created without homeassistant provider", ha.createdUsers().none { it.name == "Wall panel" })
    }

    @Test
    fun takenDisplayNamePicksNextFreeNumber() {
        val ha = FakeHaAccountServer()
        ha.addUser(name = "Wall panel", username = "someone")
        ha.addUser(name = "Wall panel 2", username = "someone2")
        val (wf, _, _) = fixture(ha)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue(outcome is PanelAccountWorkflow.Outcome.Done)
        assertEquals("Wall panel 3", (outcome as PanelAccountWorkflow.Outcome.Done).displayName)
    }

    @Test
    fun loginCreateRefusedDeletesUserOnlyAndConfirmsClean() {
        val ha = FakeHaAccountServer()
        var deleteLoginCalled = false
        ha.onCreateCredentials = { _, _, _, _ -> FakeHaAccountServer.WsOutcome.Error("unknown_error", "provider disabled") }
        ha.onDeleteCredentials = { _, _ -> deleteLoginCalled = true; FakeHaAccountServer.WsOutcome.Result(null) }
        val (wf, store, bridge) = fixture(ha)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertFalse("deleteLogin not called after refused createLogin", deleteLoginCalled)
        assertTrue(ha.createdUsers().isEmpty())
        assertEquals(ha.adminAuth, bridge.current)
        assertNull(store.record)
    }

    @Test
    fun lostCreateUserAnswerWaitsBeforeListingAndNamesLateUserWithoutDeleting() {
        val ha = FakeHaAccountServer()
        var pendingName: String? = null
        ha.onCreateUser = { name, _, _ ->
            pendingName = name
            FakeHaAccountServer.WsOutcome.DropConnection
        }
        val delays = mutableListOf<Long>()
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = { "Wall panel" },
            delay = { ms ->
                delays += ms
                if (ms == PanelAccountWorkflow.LOGIN_HASH_SETTLE_MS && pendingName != null) {
                    ha.addUser(name = pendingName!!, groupIds = listOf("system-users"))
                    pendingName = null
                }
            },
        )

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("waited before listing users after lost createUser reply", PanelAccountWorkflow.LOGIN_HASH_SETTLE_MS in delays)
        assertEquals(PanelAccountWorkflow.Outcome.FailedLeftover("Wall panel", null), outcome)
        assertEquals("user matched only by name is never deleted", 1, ha.createdUsers().size)
        assertNotNull("recovery record kept for unconfirmed leftover", store.record)
    }

    @Test
    fun lostCreateAnswerAmbiguousNamesLeftoverUserWithoutDeletingBlindly() {
        val ha = FakeHaAccountServer()
        ha.onCreateUser = { name, groupIds, create ->
            create()
            ha.addUser(name = name, groupIds = groupIds)
            FakeHaAccountServer.WsOutcome.DropConnection
        }
        val (wf, _, _) = fixture(ha)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("ambiguous diff reports FailedLeftover", outcome is PanelAccountWorkflow.Outcome.FailedLeftover)
        assertEquals(2, ha.createdUsers().size)
    }

    @Test
    fun lostLoginCreateAnswerWaitsForPasswordHashAndDeletesLateOrphanLogin() {
        val ha = FakeHaAccountServer()
        var lateLoginPending = false
        var deleteLoginCalls = 0
        ha.onCreateCredentials = { _, _, _, _ ->
            lateLoginPending = true
            FakeHaAccountServer.WsOutcome.DropConnection
        }
        ha.onDeleteCredentials = { _, delete ->
            deleteLoginCalls++
            if (delete()) FakeHaAccountServer.WsOutcome.Result(null)
            else FakeHaAccountServer.WsOutcome.Error("home_assistant_error", "User not found")
        }
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        val delays = mutableListOf<Long>()
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = { "Wall panel" },
            usernameSuffixGenerator = { "xyz789" },
            delay = { ms ->
                delays += ms
                if (ms == PanelAccountWorkflow.LOGIN_HASH_SETTLE_MS && lateLoginPending) {
                    ha.credentials["wall_panel_xyz789"] = FakeHaAccountServer.Credential("late-uid", "wall_panel_xyz789", "hashed")
                    lateLoginPending = false
                }
            },
        )

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertTrue("waited LOGIN_HASH_SETTLE_MS before second login delete", PanelAccountWorkflow.LOGIN_HASH_SETTLE_MS in delays)
        assertEquals("deleteLogin called twice", 2, deleteLoginCalls)
        assertTrue("late orphan login removed", ha.createdCredentials().isEmpty())
        assertTrue("user deleted", ha.createdUsers().isEmpty())
        assertNull(store.record)
    }

    @Test
    fun loginFlowAndTokenExchangeFailuresDeleteUserAndKeepAdmin() {
        val haA = FakeHaAccountServer()
        haA.onLoginFlowSubmit = { flowId, _ ->
            200 to JSONObject()
                .put("type", "form").put("flow_id", flowId).put("step_id", "init")
                .put("errors", JSONObject().put("base", "invalid_auth")).toString()
        }
        val (wfA, storeA, bridgeA) = fixture(haA)
        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wfA.createAccount(1L, haA.adminAuth))
        assertEquals("aborted login flow deleted", 1, haA.deletedFlows.size)
        assertTrue(haA.createdUsers().isEmpty())
        assertEquals(haA.adminAuth, bridgeA.current)
        assertNull(storeA.record)

        val haB = FakeHaAccountServer()
        haB.onTokenExchange = { 500 to """{"error":"server_error"}""" }
        val (wfB, storeB, bridgeB) = fixture(haB)
        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wfB.createAccount(1L, haB.adminAuth))
        assertTrue(haB.createdUsers().isEmpty())
        assertEquals(haB.adminAuth, bridgeB.current)
        assertNull(storeB.record)
    }

    @Test
    fun keystoreOutageDuringStoreKeepsAdminAndCleansUp() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store).apply { swapFailsWithKeystore = true }
        val (wf, _, _) = fixture(ha, store, bridge)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertEquals(ha.adminAuth, bridge.current)
        assertFalse(ha.isRevoked(ha.adminAuth.refreshToken))
        assertTrue(ha.createdUsers().isEmpty())
        assertTrue(store.endings.isEmpty())
    }

    @Test
    fun crashMidCreateAndDuringRevokeRecoverOnStartup() {
        val ha = FakeHaAccountServer()
        val leftover = ha.addUser(id = "half-1", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_111111")
        val store = MemoryStore().apply {
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.SIGNING_IN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_111111",
                userId = leftover.id,
                knownUserIds = setOf(ha.adminUser.id),
                loginOwned = true,
            )
        }
        val (wf, _, _) = fixture(ha, store)
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.CleanedUp, wf.recoverOnStartup())
        assertTrue(ha.createdUsers().isEmpty())
        assertTrue(ha.createdCredentials().isEmpty())
        assertNull(store.record)

        // Crash during REVOKING_ADMIN resumes as PendingAdminRevoke and retries cleanly
        val panelUser = ha.addUser(id = "panel-1", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_222222")
        val (panelAuth, _) = ha.issueTokens(panelUser.id)
        val newMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken)
        store.endings[PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken)] = ha.adminAuth
        store.record = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_222222",
            userId = panelUser.id,
            newTokenMark = newMark,
        )
        val bridge2 = MemoryAuthBridge(ha, store).apply { current = panelAuth; epoch = 2L }
        val (wf2, _, _) = fixture(ha, store, bridge2)
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke("Wall panel", panelUser.id, newMark), wf2.recoverOnStartup())
        assertEquals(PanelAccountWorkflow.Outcome.Done("Wall panel", panelUser.id, newMark), wf2.retryRevoke())
        assertTrue(store.endings.isEmpty())
        assertNull(store.record)
    }

    @Test
    fun concurrentSignInAbortsSwapCleansUpUserAndNeverOverwrites() {
        val ha = FakeHaAccountServer()
        val otherUser = ha.addUser(id = "other-2", name = "Sam", groupIds = listOf("system-users"), username = "sam")
        val (otherAuth, _) = ha.issueTokens(otherUser.id)
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        bridge.onBeforeSwap = {
            bridge.current = otherAuth
            bridge.epoch = 2L
        }
        val (wf, _, _) = fixture(ha, store, bridge)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertEquals(PanelAccountWorkflow.Outcome.Superseded(null), outcome)
        assertEquals("newer sign-in untouched", otherAuth, bridge.current)
        assertTrue("created user cleaned up", ha.createdUsers().none { it.name == "Wall panel" })
        assertTrue("created login cleaned up", ha.createdCredentials().none { it.username.startsWith("wall_panel_") })
        assertTrue("old admin not sealed", store.endings.isEmpty())
        assertNull("recovery record cleared", store.record)
    }

    @Test
    fun moveToAnotherHomeCancelsNamesLeftoverAndNeverSendsOldTokenThere() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        bridge.onBeforeSwap = { bridge.movedBase = "http://192.0.2.99:8123" }
        val (wf, _, _) = fixture(ha, store, bridge)

        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("names leftover user created before move: $outcome", outcome is PanelAccountWorkflow.Outcome.SupersededLeftover)
        assertEquals("Wall panel", (outcome as PanelAccountWorkflow.Outcome.SupersededLeftover).displayName)
        assertTrue(store.endings.isEmpty())
        assertNull(store.record)
        assertTrue("no request ever sent to new home", ha.httpCalls.none { "192.0.2.99" in it })
    }

    @Test
    fun missingEndingEntryOnRetryAndRestartNeverClaimsDone() {
        val ha = FakeHaAccountServer()
        val panelUser = ha.addUser(id = "panel-1", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_abc123")
        val (panelAuth, _) = ha.issueTokens(panelUser.id)
        val newMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken)
        // Ending entry is missing (e.g. dropped earlier); admin token is still alive in HA
        val store = MemoryStore().apply {
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_abc123",
                userId = panelUser.id,
                newTokenMark = newMark,
            )
        }
        val bridge = MemoryAuthBridge(ha, store).apply { current = panelAuth; epoch = 2L }
        val (wf, _, _) = fixture(ha, store, bridge)

        // Startup recovery NEVER drops the warning silently when ending entry is missing
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke("Wall panel", panelUser.id, newMark), wf.recoverOnStartup())
        assertNotNull("recovery record kept when ending entry is absent", store.record)

        // Try again NEVER claims Done without running both proofs
        assertEquals(PanelAccountWorkflow.Outcome.RevokeUnconfirmed("Wall panel", panelUser.id, newMark), wf.retryRevoke())
        assertFalse("admin token still active in HA", ha.isRevoked(ha.adminAuth.refreshToken))
    }

    @Test
    fun keystoreUnavailableOnCurrentSignInKeepsRecoveryRecordForBothRevokeAndHalfMadeUser() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore().apply {
            keystoreUnavailable = true
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.SIGNING_IN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_aaa111",
                userId = "half-1",
                knownUserIds = setOf(ha.adminUser.id),
                loginOwned = true,
            )
        }
        val bridge = MemoryAuthBridge(ha, store).apply { currentUnavailable = true }
        val (wf, _, _) = fixture(ha, store, bridge)

        // Half-made user record is NOT dropped when currentSignIn is Unavailable
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.LeftoverUnconfirmed("Wall panel", "half-1"), wf.recoverOnStartup())
        assertNotNull("half-made recovery record kept during Keystore outage", store.record)

        // REVOKING_ADMIN record is NOT dropped either
        store.record = store.record!!.copy(step = PanelAccountRecovery.Step.REVOKING_ADMIN, newTokenMark = "new-mark")
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke("Wall panel", "half-1", "new-mark"), wf.recoverOnStartup())
        assertNotNull("revoke recovery record kept during Keystore outage", store.record)
        assertEquals(PanelAccountWorkflow.Outcome.RevokeUnconfirmed("Wall panel", "half-1", "new-mark"), wf.retryRevoke())
    }

    @Test
    fun moveOrDifferentSignInAfterCrashReportsSupersededLeftover() {
        val ha = FakeHaAccountServer()
        val other = ha.addUser(id = "other-u", name = "Other", groupIds = listOf("system-admin"), username = "other")
        val (otherAuth, _) = ha.issueTokens(other.id)
        val store = MemoryStore().apply {
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.SIGNING_IN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_bbb222",
                userId = "half-2",
                knownUserIds = setOf(ha.adminUser.id),
                loginOwned = true,
            )
        }
        val bridge = MemoryAuthBridge(ha, store).apply { current = otherAuth; epoch = 5L }
        val (wf, _, _) = fixture(ha, store, bridge)

        assertEquals(PanelAccountWorkflow.RecoveryOutcome.SupersededLeftover("Wall panel", "half-2"), wf.recoverOnStartup())
        assertNull(store.record)

        // Move after crash also names the leftover without contacting either host
        store.record = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.CREATING_LOGIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_ccc333",
            userId = "half-3",
            knownUserIds = setOf(ha.adminUser.id),
        )
        bridge.movedBase = "http://192.0.2.99:8123"
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.SupersededLeftover("Wall panel", "half-3"), wf.recoverOnStartup())
        assertNull(store.record)
    }

    @Test
    fun crashImmediatelyBeforeSwapCleansUpUsingPreSwapRevokingRecord() {
        val ha = FakeHaAccountServer()
        val created = ha.addUser(id = "pre-swap-u", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_ddd444")
        val store = MemoryStore().apply {
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_ddd444",
                userId = created.id,
                knownUserIds = setOf(ha.adminUser.id),
                loginOwned = true,
                newTokenMark = "new-mark-never-stored",
            )
        }
        // Admin is still active (crash happened right before swapToPanelAccount committed)
        val bridge = MemoryAuthBridge(ha, store).apply { current = ha.adminAuth; epoch = 1L }
        val (wf, _, _) = fixture(ha, store, bridge)

        assertEquals(PanelAccountWorkflow.RecoveryOutcome.CleanedUp, wf.recoverOnStartup())
        assertTrue("created user cleaned up", ha.createdUsers().isEmpty())
        assertTrue("created login cleaned up", ha.createdCredentials().isEmpty())
        assertNull(store.record)
    }

    @Test
    fun wsExceptionsCatchNetworkTlsJsonBadAddressAndPropagateCancelOrInterrupt() {
        val ha = FakeHaAccountServer()

        // TLS, DNS, and bad-address connect failures map to ProbeResult.Failed (never Eligible/success)
        for (ex in listOf(
            javax.net.ssl.SSLHandshakeException("cert mismatch"),
            java.net.UnknownHostException("no-such-host.local"),
            IllegalArgumentException("bad ws uri"),
            java.security.GeneralSecurityException("trust store error"),
        )) {
            val c = PanelAccountClient(http = ha.httpPoster, jsonHttp = ha.jsonHttp, connectWs = { throw ex })
            val res = c.probe(ha.base, ha.adminAccessToken)
            assertTrue("${ex.javaClass.simpleName} must return ProbeResult.Failed: $res", res is PanelAccountClient.ProbeResult.Failed)
        }

        // JSONException inside WS frame handling maps cleanly to AnswerLost (never crashes)
        ha.onCreateUser = { _, _, _ -> throw org.json.JSONException("malformed frame") }
        val (wf, _, _) = fixture(ha)
        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))

        // CancellationException and InterruptedException MUST propagate out instead of being swallowed
        for (ex in listOf(
            java.util.concurrent.CancellationException("cancelled"),
            InterruptedException("interrupted"),
        )) {
            val c = PanelAccountClient(http = ha.httpPoster, jsonHttp = ha.jsonHttp, connectWs = { throw ex })
            val caught = assertThrows("${ex.javaClass.simpleName} must propagate", ex.javaClass) {
                c.probe(ha.base, ha.adminAccessToken)
            }
            assertSame("${ex.javaClass.simpleName} must propagate", ex, caught)
        }
    }

    @Test
    fun retryAfterPreSwapRevokingFailureCleansUpPriorUserInsteadOfDroppingRecord() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store).apply { swapFailsWithKeystore = true }
        // Cleanup also fails on the first attempt, leaving the pre-swap REVOKING_ADMIN record on disk
        ha.onDeleteUser = { _, _ -> FakeHaAccountServer.WsOutcome.DropConnection }
        val (wf, _, _) = fixture(ha, store, bridge)

        val first = wf.createAccount(1L, ha.adminAuth)
        assertTrue("first attempt reports leftover Wall panel: $first", first is PanelAccountWorkflow.Outcome.FailedLeftover)
        val firstUserId = (first as PanelAccountWorkflow.Outcome.FailedLeftover).userId!!
        assertEquals(PanelAccountRecovery.Step.REVOKING_ADMIN, store.record?.step)

        // Now Keystore and HA recover, and the same admin taps Try again: prior user MUST be cleaned up first
        bridge.swapFailsWithKeystore = false
        ha.onDeleteUser = null
        val second = wf.createAccount(1L, ha.adminAuth)
        assertTrue("second attempt succeeds cleanly: $second", second is PanelAccountWorkflow.Outcome.Done)
        assertNull("first leftover user was cleaned up instead of orphaned", ha.users[firstUserId])
        assertEquals("only one panel user exists, named Wall panel", listOf("Wall panel"), ha.createdUsers().map { it.name })
    }

    @Test
    fun adminOnlyDashboardWarningDetectedForExplicitAndDefaultDashboards() {
        val ha = FakeHaAccountServer()
        ha.panels["admin-board"] = FakeHaAccountServer.Panel("admin-board", "Admin Board", requireAdmin = true)
        ha.panels["family-board"] = FakeHaAccountServer.Panel("family-board", "Family", requireAdmin = false)
        val (wf, _, _) = fixture(ha)

        val explicitAdmin = wf.probe(ha.base, ha.adminAccessToken, "${ha.base}/admin-board") as PanelAccountClient.ProbeResult.Eligible
        assertTrue(explicitAdmin.adminOnlyDashboard)
        assertEquals("Admin Board", explicitAdmin.dashboardTitle)

        val explicitPublic = wf.probe(ha.base, ha.adminAccessToken, "${ha.base}/family-board") as PanelAccountClient.ProbeResult.Eligible
        assertFalse(explicitPublic.adminOnlyDashboard)

        ha.userDefaultPanel = "admin-board"
        assertTrue((wf.probe(ha.base, ha.adminAccessToken, "auto") as PanelAccountClient.ProbeResult.Eligible).adminOnlyDashboard)

        ha.userDefaultPanel = null
        ha.systemDefaultPanel = "admin-board"
        assertTrue((wf.probe(ha.base, ha.adminAccessToken, "auto") as PanelAccountClient.ProbeResult.Eligible).adminOnlyDashboard)
    }

    @Test
    fun ipBanBudgetAtMostOneLoginFlowAndBoundedProofsPerTap() {
        // Failed login flow -> exactly 1 login_flow start + 1 submit (no internal retry)
        val haA = FakeHaAccountServer()
        haA.onLoginFlowSubmit = { flowId, _ ->
            200 to JSONObject()
                .put("type", "form").put("flow_id", flowId).put("step_id", "init")
                .put("errors", JSONObject().put("base", "invalid_auth")).toString()
        }
        val (wfA, _, _) = fixture(haA)
        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wfA.createAccount(1L, haA.adminAuth))
        assertEquals(1, haA.httpCalls.count { it == "POST_JSON ${haA.base}/auth/login_flow" })
        assertEquals(1, haA.httpCalls.count { it.startsWith("POST_JSON ${haA.base}/auth/login_flow/") })

        // Unconfirmed revoke -> exactly 1 admin refresh proof on Create tap and 1 on Retry tap (no 2nd proof when 1st fails)
        val haB = FakeHaAccountServer()
        var adminRefreshProofs = 0
        haB.onRevoke = { _, _ -> 200 to "" }
        haB.onRefresh = { token, defaultRefresh ->
            if (token == haB.adminAuth.refreshToken) adminRefreshProofs++
            defaultRefresh()
        }
        val (wfB, _, _) = fixture(haB)
        assertTrue(wfB.createAccount(1L, haB.adminAuth) is PanelAccountWorkflow.Outcome.RevokeUnconfirmed)
        assertEquals("1 admin proof when first proof fails", 1, adminRefreshProofs)
        assertTrue(wfB.retryRevoke() is PanelAccountWorkflow.Outcome.RevokeUnconfirmed)
        assertEquals("1 admin proof per retry tap when first proof fails", 2, adminRefreshProofs)
    }

    @Test
    fun crashAfterLoginBeforeUserFlushedCleansUpOrphanedLogin() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        val (wf, _, _) = fixture(ha, store, bridge)

        // Simulate power cut right after createLogin wrote the credential before HA flushed the user
        class PowerCut : Error()
        var writtenRecord: PanelAccountRecovery? = null
        var createdUsername: String? = null
        ha.onCreateCredentials = { userId, username, _, create ->
            create()
            writtenRecord = store.record
            createdUsername = username
            ha.users.remove(userId) // HA lost the unflushed user on power cut while credential persisted
            throw PowerCut()
        }
        try {
            wf.createAccount(1L, ha.adminAuth)
        } catch (_: PowerCut) {
            // Process died before createLogin could return or run in-process cleanup.
        }

        assertNotNull("recovery record persisted before createLogin", writtenRecord)
        assertEquals(PanelAccountRecovery.Step.CREATING_LOGIN, writtenRecord!!.step)
        assertTrue("loginOwned persisted true before sending createLogin", writtenRecord!!.loginOwned)
        assertTrue("orphaned login exists in HA", createdUsername!! in ha.credentials)

        // Next start recovers and deletes the orphaned login too
        ha.onCreateCredentials = null
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.CleanedUp, wf.recoverOnStartup())
        assertFalse("orphaned login deleted on startup recovery", createdUsername!! in ha.credentials)
        assertNull("recovery record cleared", store.record)
    }

    @Test
    fun refusedLoginResetsLoginOwnedSoRecoveryNeverDeletesExistingLogin() {
        val ha = FakeHaAccountServer()
        val otherUser = ha.addUser(id = "existing-2", name = "Other", groupIds = listOf("system-users"), username = "wall_panel_taken1")
        val store = MemoryStore()
        val bridge = MemoryAuthBridge(ha, store)
        val wf = PanelAccountWorkflow(
            client = ha.client(),
            store = store,
            authBridge = bridge,
            usernameSuffixGenerator = { "taken1" },
            delay = { _ -> },
        )
        // Force cleanup to fail right after HA refuses createLogin, leaving the recovery record on disk
        ha.onDeleteUser = { _, _ -> FakeHaAccountServer.WsOutcome.DropConnection }
        val outcome = wf.createAccount(1L, ha.adminAuth)
        assertTrue("reports leftover user: $outcome", outcome is PanelAccountWorkflow.Outcome.FailedLeftover)
        assertEquals("loginOwned reset to false after HA refused createLogin", false, store.record?.loginOwned)

        // Later startup recovery cleans up only our half-made user, NEVER deleting the other user's login
        ha.onDeleteUser = null
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.CleanedUp, wf.recoverOnStartup())
        assertTrue("other user's login untouched", "wall_panel_taken1" in ha.credentials)
        assertNotNull("other user untouched", ha.users[otherUser.id])
    }

    @Test
    fun probeRetriesDashboardLookupOnceAndFailsIfStillUnavailable() {
        val ha = FakeHaAccountServer()
        ha.panels["admin-board"] = FakeHaAccountServer.Panel("admin-board", "Admin Board", requireAdmin = true)
        var calls = 0
        ha.onGetPanels = { defaultPanels ->
            if (++calls == 1) FakeHaAccountServer.WsOutcome.DropConnection
            else FakeHaAccountServer.WsOutcome.Result(defaultPanels())
        }
        val (wf, _, _) = fixture(ha)

        // First lookup drops -> retried once and succeeds with adminOnlyDashboard = true
        val retried = wf.probe(ha.base, ha.adminAccessToken, "${ha.base}/admin-board")
        assertEquals(PanelAccountClient.ProbeResult.Eligible(true, "Admin Board"), retried)
        assertEquals("get_panels tried twice", 2, calls)

        // Drops on both attempts -> Failed, NEVER Eligible(false, null)
        ha.onGetPanels = { FakeHaAccountServer.WsOutcome.DropConnection }
        val failed = wf.probe(ha.base, ha.adminAccessToken, "${ha.base}/admin-board")
        assertTrue("double failure treats probe as unanswered: $failed", failed is PanelAccountClient.ProbeResult.Failed)
    }

    @Test
    fun preSwapCrashThenKeystoreUnavailableReconcilesAdminAndCleansUpWhenKeystoreReturns() {
        val ha = FakeHaAccountServer()
        val created = ha.addUser(id = "pre-swap-u", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_preswp")
        val (panelAuth, _) = ha.issueTokens(created.id)
        val store = MemoryStore().apply {
            record = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = ha.base,
                adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
                displayName = "Wall panel",
                username = "wall_panel_preswp",
                userId = created.id,
                knownUserIds = setOf(ha.adminUser.id),
                newTokenMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken),
                loginOwned = true,
            )
        }
        // Crash occurred BEFORE swap, so stored sign-in is still old admin, and Keystore is down at startup
        val bridge = MemoryAuthBridge(ha, store).apply {
            current = ha.adminAuth
            currentUnavailable = true
        }
        val (wf, _, _) = fixture(ha, store, bridge)

        // While Keystore is unavailable, continueWithoutRevokeConfirm MUST keep the recovery record
        val keep = wf.continueWithoutRevokeConfirm()
        assertEquals(
            PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke("Wall panel", created.id, PanelAccountRecovery.tokenMark(panelAuth.refreshToken)),
            keep,
        )
        assertNotNull("recovery record kept while Keystore cannot read active sign-in", store.record)

        // Keystore recovers: active sign-in is the admin's -> retryRevoke cleans up created user + login instead of dropping record
        bridge.currentUnavailable = false
        val outcome = wf.retryRevoke()
        assertEquals("pre-swap crash reconciled via cleanup", PanelAccountWorkflow.Outcome.FailedClean, outcome)
        assertNull("created user cleaned up", ha.users[created.id])
        assertFalse("created login cleaned up", "wall_panel_preswp" in ha.credentials)
        assertNull("recovery record cleared after cleanup", store.record)

        // Same reconciliation when Continue is tapped after Keystore recovers with the admin sign-in active
        val created2 = ha.addUser(id = "pre-swap-u2", name = "Wall panel", groupIds = listOf("system-users"), username = "wall_panel_presw2")
        store.record = PanelAccountRecovery(
            step = PanelAccountRecovery.Step.REVOKING_ADMIN,
            haBase = ha.base,
            adminMark = PanelAccountRecovery.tokenMark(ha.adminAuth.refreshToken),
            displayName = "Wall panel",
            username = "wall_panel_presw2",
            userId = created2.id,
            knownUserIds = setOf(ha.adminUser.id),
            newTokenMark = PanelAccountRecovery.tokenMark(panelAuth.refreshToken),
            loginOwned = true,
        )
        assertEquals(PanelAccountWorkflow.RecoveryOutcome.CleanedUp, wf.continueWithoutRevokeConfirm())
        assertNull("Continue also cleans up pre-swap user once admin sign-in is known", ha.users[created2.id])
        assertFalse("Continue cleans up pre-swap login", "wall_panel_presw2" in ha.credentials)
        assertNull("recovery record cleared", store.record)
    }

    @Test
    fun writeRecoveryFailureAbortsBeforeCreatingAnythingInHa() {
        val ha = FakeHaAccountServer()
        val store = MemoryStore().apply { failWrite = true }
        val bridge = MemoryAuthBridge(ha, store)
        val (wf, _, _) = fixture(ha, store, bridge)

        assertEquals(PanelAccountWorkflow.Outcome.FailedClean, wf.createAccount(1L, ha.adminAuth))
        assertTrue("no user created in HA when recovery record cannot be saved", ha.createdUsers().isEmpty())
        assertFalse("config/auth/create never sent", "config/auth/create" in ha.wsCalls)
        assertEquals(ha.adminAuth, bridge.current)
    }
}
