/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import java.security.SecureRandom
import java.util.Base64

/**
 * Pure-JVM state machine for creating a dedicated non-administrator Home Assistant user for a wall
 * panel during setup, signing in as that user, verifying it, waiting for Home Assistant storage to
 * flush, storing it atomically, and proving the administrator's sign-in ended (`400 invalid_grant`).
 *
 * Invariants:
 * - Fixed non-admin group (`system-users`), verified strictly (`groupIds == listOf("system-users")`)
 *   on create read-back and via `auth/current_user` (`id == userId && !isAdmin && !isOwner`).
 * - Ephemeral random password (`CharArray`), used once in `/auth/login_flow`, zeroed in `finally`,
 *   never stored, logged, shown, or returned.
 * - Random username suffix (`wall_panel_<6 alnum>`) so concurrent panels never collide on login names;
 *   display name stays localized `"Wall panel"` (numbered if taken).
 * - At most ONE `/auth/login_flow` attempt per `createAccount` call (no internal login retries).
 * - Cleanup NEVER deletes any user id present before this run (`knownUserIds`), and NEVER calls
 *   `config/auth_provider/homeassistant/delete` unless this run sent `createLogin` and it succeeded
 *   or lost its reply.
 * - After the swap, the administrator's sign-in is an ordinary `EndingSignIn` and is NEVER restored.
 *   `Outcome.Done` is returned only after BOTH `invalid_grant` proofs (separated by [REVOKE_SETTLE_MS])
 *   succeed, the stored sign-in is still the account this run created, and the ending entry is wiped.
 */
class PanelAccountWorkflow(
    private val client: PanelAccountClient,
    private val store: PanelAccountStore,
    private val authBridge: PanelAccountAuthBridge,
    private val defaultDisplayName: () -> String = { FALLBACK_DISPLAY_NAME },
    private val passwordGenerator: () -> CharArray = ::generateRandomPassword,
    private val usernameSuffixGenerator: () -> String = ::generateUsernameSuffix,
    private val delay: (Long) -> Unit = Thread::sleep,
    private val log: (String) -> Unit = AuthLog::i,
    private val preSwapSettleMs: Long = PRE_SWAP_SETTLE_MS,
    private val loginHashSettleMs: Long = LOGIN_HASH_SETTLE_MS,
    private val revokeSettleMs: Long = REVOKE_SETTLE_MS,
    private val workLock: Any = Any(),
) {
    sealed interface Outcome {
        /** New account is active, both `invalid_grant` proofs passed, and old admin sign-in is wiped. */
        data class Done(val displayName: String, val userId: String, val newTokenMark: String) : Outcome
        /** New account is active, but old admin revoke was not durably confirmed; stays claimed in `ending_signins`. */
        data class RevokeUnconfirmed(val displayName: String, val userId: String, val newTokenMark: String) : Outcome
        /** Failed before switching, and either nothing was created or cleanup deletion was confirmed. */
        data object FailedClean : Outcome
        /** Failed before switching, and cleanup could not be confirmed; screen must name [displayName]. */
        data class FailedLeftover(val displayName: String, val userId: String?) : Outcome
        /** Another sign-in, sign-out, or home move superseded this run; any created user on this home was cleaned up. */
        data class Superseded(val leftoverUserId: String? = null) : Outcome
        /** Superseded or moved after creating a user whose cleanup was not confirmed; screen must name [displayName]. */
        data class SupersededLeftover(val displayName: String, val userId: String?) : Outcome
    }

    sealed interface RecoveryOutcome {
        data object NothingPending : RecoveryOutcome
        data object CleanedUp : RecoveryOutcome
        data class LeftoverUnconfirmed(val displayName: String, val userId: String?) : RecoveryOutcome
        data class SupersededLeftover(val displayName: String, val userId: String?) : RecoveryOutcome
        data class PendingAdminRevoke(val displayName: String, val userId: String?, val newTokenMark: String?) : RecoveryOutcome
    }

    /** Checks whether the signed-in user is an admin, HA has `"homeassistant"`, and if the dashboard is admin-only. */
    fun probe(haBase: String, accessToken: String, urlSetting: String = "auto"): PanelAccountClient.ProbeResult =
        client.probe(haBase, accessToken, urlSetting)

    /**
     * Runs the full transactional creation, login, verification, 5 s settle + new-token refresh,
     * atomic swap, and 5 s double-proof admin revoke. Single-flight under [workLock].
     */
    fun createAccount(expectedEpoch: Long, oldAdmin: StoredAuth): Outcome = synchronized(workLock) {
        val haBase = OAuth.trimBase(oldAdmin.haBase)
        val adminMark = PanelAccountRecovery.tokenMark(oldAdmin.refreshToken)

        // Handle any prior recovery record: discard a REVOKING_ADMIN record only when it belongs to
        // a different sign-in; if it belongs to this same admin (e.g. a pre-swap crash or store failure),
        // clean up the leftover user before starting a fresh attempt.
        store.readRecovery()?.let { prior ->
            if (prior.step == PanelAccountRecovery.Step.REVOKING_ADMIN && prior.adminMark != adminMark) {
                store.writeRecovery(null)
                store.wakeFinishSignOuts()
            } else {
                val cleaned = cleanPriorBeforeRetry(prior, expectedEpoch, haBase, adminMark)
                if (!cleaned) return@synchronized Outcome.FailedLeftover(prior.displayName, prior.userId)
            }
        }

        if (isSuperseded(expectedEpoch, oldAdmin)) return@synchronized Outcome.Superseded()

        val providerId = when (val p = client.checkProviders(haBase)) {
            is PanelAccountClient.ProvidersResult.HasHomeAssistant -> p.providerId
            PanelAccountClient.ProvidersResult.NoHomeAssistant -> return@synchronized Outcome.FailedClean
            is PanelAccountClient.ProvidersResult.Error -> return@synchronized Outcome.FailedClean
        }

        val adminToken = authBridge.accessToken(expectedEpoch, haBase)
            ?: return@synchronized if (isSuperseded(expectedEpoch, oldAdmin)) Outcome.Superseded() else Outcome.FailedClean

        val usersBefore = client.listUsers(haBase, adminToken)
            ?: return@synchronized Outcome.FailedClean
        val knownIds = usersBefore.map { it.id }.toSet()
        val baseDisplay = defaultDisplayName().trim().ifEmpty { FALLBACK_DISPLAY_NAME }
        val displayName = pickFreeDisplayName(baseDisplay, usersBefore)
        val username = pickRandomUsername(usersBefore)

        val password = passwordGenerator()
        try {
            if (isSuperseded(expectedEpoch, oldAdmin)) return@synchronized Outcome.Superseded()

            // Step A: Create non-admin user in system-users.
            val preCreate = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.CREATING_USER,
                haBase = haBase,
                adminMark = adminMark,
                displayName = displayName,
                username = username,
                userId = null,
                knownUserIds = knownIds,
                loginOwned = false,
            )
            if (!store.writeRecovery(preCreate)) {
                log("panel account recovery record could not be saved; aborting before createUser")
                return@synchronized Outcome.FailedClean
            }

            val createdUser = when (val c = client.createUser(haBase, adminToken, displayName)) {
                is PanelAccountClient.CreateUserResult.Created -> c.user
                is PanelAccountClient.CreateUserResult.NotSent -> {
                    log("panel account createUser not sent: ${c.reason}")
                    store.writeRecovery(null)
                    return@synchronized Outcome.FailedClean
                }
                is PanelAccountClient.CreateUserResult.Refused -> {
                    log("panel account createUser refused: ${c.code}")
                    store.writeRecovery(null)
                    return@synchronized Outcome.FailedClean
                }
                is PanelAccountClient.CreateUserResult.AnswerLost -> {
                    log("panel account createUser answer lost: ${c.reason}")
                    if (loginHashSettleMs > 0L) delay(loginHashSettleMs)
                    val cleaned = cleanupLostCreate(haBase, adminToken, preCreate)
                    if (cleaned) {
                        store.writeRecovery(null)
                        return@synchronized Outcome.FailedClean
                    }
                    return@synchronized Outcome.FailedLeftover(displayName, null)
                }
            }

            // Strict read-back: must be exclusively in system-users, never admin/owner, never a pre-existing id.
            if (createdUser.id in knownIds) {
                log("panel account createUser returned existing user id")
                store.writeRecovery(null)
                return@synchronized Outcome.FailedLeftover(displayName, createdUser.id)
            }
            if (createdUser.isAdmin || createdUser.isOwner || createdUser.groupIds != listOf(PanelAccountClient.GROUP_USERS)) {
                log("panel account createUser returned unexpected groups")
                val cleaned = deleteUserAndConfirm(haBase, adminToken, createdUser.id, username = null, knownUserIds = knownIds)
                if (cleaned) {
                    store.writeRecovery(null)
                    return@synchronized Outcome.FailedClean
                }
                return@synchronized Outcome.FailedLeftover(displayName, createdUser.id)
            }

            val userId = createdUser.id

            // Step B: Attach local login (random username, ephemeral password).
            // Write loginOwned=true before sending so a power cut right after HA writes the login
            // cleans up an orphan on restart; clear loginOwned if HA did not receive or refused it.
            val preLogin = preCreate.copy(
                step = PanelAccountRecovery.Step.CREATING_LOGIN,
                userId = userId,
                loginOwned = true,
            )
            if (!store.writeRecovery(preLogin)) {
                log("panel account pre-login recovery record could not be saved; rolling back user")
                val cleaned = deleteUserAndConfirm(haBase, adminToken, userId, username = null, knownUserIds = knownIds)
                if (cleaned) {
                    store.writeRecovery(null)
                    return@synchronized Outcome.FailedClean
                }
                return@synchronized Outcome.FailedLeftover(displayName, userId)
            }

            when (val l = client.createLogin(haBase, adminToken, userId, username, password)) {
                PanelAccountClient.CreateLoginResult.Created -> Unit
                is PanelAccountClient.CreateLoginResult.NotSent -> {
                    log("panel account createLogin not sent: ${l.reason}")
                    store.writeRecovery(preLogin.copy(loginOwned = false))
                    val cleaned = deleteUserAndConfirm(haBase, adminToken, userId, username = null, knownUserIds = knownIds)
                    if (cleaned) {
                        store.writeRecovery(null)
                        return@synchronized Outcome.FailedClean
                    }
                    return@synchronized Outcome.FailedLeftover(displayName, userId)
                }
                is PanelAccountClient.CreateLoginResult.Refused -> {
                    log("panel account createLogin refused: ${l.code}")
                    store.writeRecovery(preLogin.copy(loginOwned = false))
                    val cleaned = deleteUserAndConfirm(haBase, adminToken, userId, username = null, knownUserIds = knownIds)
                    if (cleaned) {
                        store.writeRecovery(null)
                        return@synchronized Outcome.FailedClean
                    }
                    return@synchronized Outcome.FailedLeftover(displayName, userId)
                }
                is PanelAccountClient.CreateLoginResult.AnswerLost -> {
                    // HA hashes the password for ~200 ms before writing the login: delete now, wait 2 s, delete login again.
                    log("panel account createLogin answer lost: ${l.reason}")
                    val firstClean = deleteUserAndConfirm(haBase, adminToken, userId, username = username, knownUserIds = knownIds)
                    if (loginHashSettleMs > 0L) delay(loginHashSettleMs)
                    val secondDel = client.deleteLogin(haBase, adminToken, username)
                    val secondCredOk = secondDel is PanelAccountClient.DeleteResult.Deleted ||
                        secondDel is PanelAccountClient.DeleteResult.NotFound
                    val userStillGone = client.listUsers(haBase, adminToken)?.none { it.id == userId } == true
                    if (firstClean && secondCredOk && userStillGone) {
                        store.writeRecovery(null)
                        return@synchronized Outcome.FailedClean
                    }
                    return@synchronized Outcome.FailedLeftover(displayName, userId)
                }
            }

            // Step C: Sign in ONCE via /auth/login_flow (PKCE S256). No internal retries.
            store.writeRecovery(preLogin.copy(step = PanelAccountRecovery.Step.SIGNING_IN, loginOwned = true))
            val login = client.loginWithPassword(haBase, oldAdmin.clientId, providerId, username, password)
            PanelAccountClient.zero(password)

            val (newAuth, firstToken) = when (login) {
                is PanelAccountClient.LoginResult.Ok -> login.auth to login.first
                is PanelAccountClient.LoginResult.Failed -> {
                    log("panel account login failed: ${login.reason}")
                    return@synchronized rollbackCreated(haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds)
                }
            }

            // Step D: Verify new account via auth/current_user is our created user and not admin/owner.
            when (val verify = client.verifyNewUser(haBase, firstToken.accessToken, userId)) {
                is PanelAccountClient.VerifyResult.Verified -> Unit
                is PanelAccountClient.VerifyResult.UnexpectedUser -> {
                    log("panel account verify rejected: admin=${verify.isAdmin}, owner=${verify.isOwner}")
                    client.revokeBestEffort(newAuth)
                    val actualId = verify.actualUserId?.takeIf { it != userId }
                    if (actualId != null && actualId in knownIds) {
                        // Never delete a pre-existing user: clean up only what this run created and report leftover.
                        val token = authBridge.accessToken(expectedEpoch, haBase) ?: adminToken
                        deleteUserAndConfirm(haBase, token, userId, username = username, knownUserIds = knownIds)
                        store.writeRecovery(null)
                        return@synchronized Outcome.FailedLeftover(displayName, actualId)
                    }
                    return@synchronized rollbackCreated(
                        haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds,
                        extraUserId = actualId,
                    )
                }
                is PanelAccountClient.VerifyResult.Failed -> {
                    log("panel account verify failed: ${verify.reason}")
                    client.revokeBestEffort(newAuth)
                    return@synchronized rollbackCreated(haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds)
                }
            }

            // Step E: Wait 5 s for HA to flush the new user + token to disk, then refresh the new token ONCE more.
            if (preSwapSettleMs > 0L) delay(preSwapSettleMs)
            if (isSuperseded(expectedEpoch, oldAdmin)) {
                return@synchronized handleSupersededWithUser(haBase, adminToken, newAuth, userId, username, displayName, knownIds)
            }
            val confirmedToken = when (val refreshed = client.refreshToken(newAuth)) {
                is TokenResult.Ok -> refreshed
                is TokenResult.Error -> {
                    log("panel account post-settle refresh failed: ${refreshed.code}")
                    client.revokeBestEffort(newAuth)
                    return@synchronized rollbackCreated(haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds)
                }
            }
            if (isSuperseded(expectedEpoch, oldAdmin)) {
                return@synchronized handleSupersededWithUser(haBase, adminToken, newAuth, userId, username, displayName, knownIds)
            }

            // Step F: Persist REVOKING_ADMIN with newTokenMark BEFORE swap so a crash right after swap
            // resumes at PendingAdminRevoke (and a crash right before swap still sees oldAdmin and cleans up).
            val newMark = PanelAccountRecovery.tokenMark(newAuth.refreshToken)
            val revRecord = PanelAccountRecovery(
                step = PanelAccountRecovery.Step.REVOKING_ADMIN,
                haBase = haBase,
                adminMark = adminMark,
                displayName = displayName,
                username = username,
                userId = userId,
                knownUserIds = knownIds,
                loginOwned = true,
                newTokenMark = newMark,
            )
            if (!store.writeRecovery(revRecord)) {
                log("panel account pre-swap recovery record could not be saved; rolling back before swap")
                client.revokeBestEffort(newAuth)
                return@synchronized rollbackCreated(haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds)
            }

            when (authBridge.swapToPanelAccount(expectedEpoch, oldAdmin, newAuth, confirmedToken)) {
                PanelAccountAuthBridge.SwapResult.Swapped -> Unit
                PanelAccountAuthBridge.SwapResult.StoreFailed -> {
                    log("panel account store failed; keeping admin sign-in")
                    client.revokeBestEffort(newAuth)
                    return@synchronized rollbackCreated(haBase, expectedEpoch, adminToken, userId, username, displayName, knownIds)
                }
                PanelAccountAuthBridge.SwapResult.Moved -> {
                    log("panel moved before account swap; aborting without touching either home")
                    store.writeRecovery(null)
                    return@synchronized Outcome.SupersededLeftover(displayName, userId)
                }
                PanelAccountAuthBridge.SwapResult.SignInChanged -> {
                    return@synchronized handleSupersededWithUser(haBase, adminToken, newAuth, userId, username, displayName, knownIds)
                }
            }

            // Step G: Revoke oldAdmin, wait 5 s, prove gone a second time, then wipe.
            return@synchronized proveAndFinishAdminRevokeLocked(oldAdmin, revRecord)
        } finally {
            PanelAccountClient.zero(password)
        }
    }

    /**
     * Retries revoking the sealed old admin sign-in (from `RevokeUnconfirmed` or after restart).
     * Never restores the old admin sign-in and never returns `Done` unless this run proves both checks.
     */
    fun retryRevoke(): Outcome = synchronized(workLock) {
        val record = store.readRecovery()
        if (record == null || record.step != PanelAccountRecovery.Step.REVOKING_ADMIN) {
            return@synchronized Outcome.Superseded()
        }
        if (authBridge.isMoved(record.haBase)) {
            store.writeRecovery(null)
            store.wakeFinishSignOuts()
            return@synchronized Outcome.Superseded(record.userId)
        }
        val newMark = record.newTokenMark.orEmpty()
        when (val current = authBridge.currentSignIn()) {
            CurrentSignIn.Unavailable -> return@synchronized Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
            CurrentSignIn.Absent -> {
                store.writeRecovery(null)
                store.wakeFinishSignOuts()
                return@synchronized Outcome.Superseded()
            }
            is CurrentSignIn.Present -> {
                if (!FrontendUrls.sameOrigin(current.auth.haBase, record.haBase)) {
                    store.writeRecovery(null)
                    store.wakeFinishSignOuts()
                    return@synchronized Outcome.Superseded()
                }
                val curMark = PanelAccountRecovery.tokenMark(current.auth.refreshToken)
                when {
                    newMark.isNotEmpty() && curMark == newMark -> Unit
                    curMark == record.adminMark -> {
                        // Crash occurred before swap committed, then Keystore was down at startup: clean up now.
                        val adminToken = authBridge.accessToken(current.epoch, record.haBase)
                            ?: return@synchronized Outcome.FailedLeftover(record.displayName, record.userId)
                        val cleaned = cleanupRecord(record, adminToken)
                        return@synchronized if (cleaned) {
                            store.writeRecovery(null)
                            Outcome.FailedClean
                        } else {
                            Outcome.FailedLeftover(record.displayName, record.userId)
                        }
                    }
                    else -> {
                        store.writeRecovery(null)
                        store.wakeFinishSignOuts()
                        return@synchronized Outcome.Superseded()
                    }
                }
            }
        }
        when (val pending = store.readPendingAdminRevoke(record.adminMark, claim = true)) {
            // A missing or unreadable ending entry never proves HA revoked the admin sign-in.
            EndingRead.Unavailable,
            EndingRead.Absent -> Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
            is EndingRead.Present -> proveAndFinishAdminRevokeLocked(pending.auth, record)
        }
    }

    /**
     * User tapped Continue on `RevokeUnconfirmed`: clears setup's recovery record once the active
     * sign-in is known (cleaning up if a pre-swap crash left the admin sign-in active), keeps the
     * record while Keystore is unavailable, and wakes `HaAuth.finishSignOuts` with a fresh retry budget.
     */
    fun continueWithoutRevokeConfirm(): RecoveryOutcome = synchronized(workLock) {
        val record = store.readRecovery()
        if (record != null && record.step == PanelAccountRecovery.Step.REVOKING_ADMIN && !authBridge.isMoved(record.haBase)) {
            when (val current = authBridge.currentSignIn()) {
                CurrentSignIn.Unavailable -> {
                    // Keep the recovery record until Keystore can confirm whether the swap committed.
                    store.wakeFinishSignOuts()
                    return@synchronized RecoveryOutcome.PendingAdminRevoke(record.displayName, record.userId, record.newTokenMark)
                }
                is CurrentSignIn.Present -> {
                    if (FrontendUrls.sameOrigin(current.auth.haBase, record.haBase) &&
                        PanelAccountRecovery.tokenMark(current.auth.refreshToken) == record.adminMark
                    ) {
                        val adminToken = authBridge.accessToken(current.epoch, record.haBase)
                        val cleaned = adminToken != null && cleanupRecord(record, adminToken)
                        if (cleaned) {
                            store.writeRecovery(null)
                            store.wakeFinishSignOuts()
                            return@synchronized RecoveryOutcome.CleanedUp
                        }
                        store.wakeFinishSignOuts()
                        return@synchronized RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
                    }
                }
                CurrentSignIn.Absent -> Unit
            }
        }
        store.writeRecovery(null)
        store.wakeFinishSignOuts()
        RecoveryOutcome.NothingPending
    }

    /**
     * Startup recovery after an app crash or panel power cut.
     * - `REVOKING_ADMIN`: resumes `PendingAdminRevoke` (and claims the ending entry) whenever the new
     *   sign-in is active or Keystore is unavailable; cleans up if the crash occurred just before swap.
     * - Earlier steps: cleans up with the still-stored admin sign-in, keeps the record on Keystore outage,
     *   or reports `SupersededLeftover` if moved or signed in as someone else.
     */
    fun recoverOnStartup(): RecoveryOutcome = synchronized(workLock) {
        val record = store.readRecovery() ?: return@synchronized RecoveryOutcome.NothingPending

        if (authBridge.isMoved(record.haBase)) {
            store.writeRecovery(null)
            store.wakeFinishSignOuts()
            return@synchronized if (record.step == PanelAccountRecovery.Step.REVOKING_ADMIN) {
                RecoveryOutcome.NothingPending
            } else {
                RecoveryOutcome.SupersededLeftover(record.displayName, record.userId)
            }
        }

        val current = authBridge.currentSignIn()
        if (record.step == PanelAccountRecovery.Step.REVOKING_ADMIN) {
            return@synchronized when (current) {
                CurrentSignIn.Unavailable -> RecoveryOutcome.PendingAdminRevoke(record.displayName, record.userId, record.newTokenMark)
                CurrentSignIn.Absent -> {
                    store.writeRecovery(null)
                    store.wakeFinishSignOuts()
                    RecoveryOutcome.NothingPending
                }
                is CurrentSignIn.Present -> {
                    val curMark = PanelAccountRecovery.tokenMark(current.auth.refreshToken)
                    when {
                        !FrontendUrls.sameOrigin(current.auth.haBase, record.haBase) -> {
                            store.writeRecovery(null)
                            store.wakeFinishSignOuts()
                            RecoveryOutcome.NothingPending
                        }
                        curMark == record.newTokenMark -> {
                            // Swap committed: show "One thing is left to do", leaving finishSignOuts free to retry after restart.
                            RecoveryOutcome.PendingAdminRevoke(record.displayName, record.userId, record.newTokenMark)
                        }
                        curMark == record.adminMark -> {
                            // Crash occurred right before swapToPanelAccount committed: clean up created user.
                            val adminToken = authBridge.accessToken(current.epoch, record.haBase)
                                ?: return@synchronized RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
                            val cleaned = cleanupRecord(record, adminToken)
                            if (cleaned) {
                                store.writeRecovery(null)
                                RecoveryOutcome.CleanedUp
                            } else {
                                RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
                            }
                        }
                        else -> {
                            store.writeRecovery(null)
                            store.wakeFinishSignOuts()
                            RecoveryOutcome.NothingPending
                        }
                    }
                }
            }
        }

        return@synchronized when (current) {
            CurrentSignIn.Unavailable -> RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
            CurrentSignIn.Absent -> {
                store.writeRecovery(null)
                RecoveryOutcome.SupersededLeftover(record.displayName, record.userId)
            }
            is CurrentSignIn.Present -> {
                if (!FrontendUrls.sameOrigin(current.auth.haBase, record.haBase) ||
                    PanelAccountRecovery.tokenMark(current.auth.refreshToken) != record.adminMark
                ) {
                    store.writeRecovery(null)
                    RecoveryOutcome.SupersededLeftover(record.displayName, record.userId)
                } else {
                    val adminToken = authBridge.accessToken(current.epoch, record.haBase)
                        ?: return@synchronized RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
                    val cleaned = cleanupRecord(record, adminToken)
                    if (cleaned) {
                        store.writeRecovery(null)
                        RecoveryOutcome.CleanedUp
                    } else {
                        RecoveryOutcome.LeftoverUnconfirmed(record.displayName, record.userId)
                    }
                }
            }
        }
    }

    // ---- Internal steps ----

    private enum class TokenMatch { Matches, Different, Unavailable }

    private fun matchTokenState(expectedMark: String?): TokenMatch {
        if (expectedMark.isNullOrEmpty()) return TokenMatch.Different
        return when (val cur = authBridge.currentSignIn()) {
            CurrentSignIn.Unavailable -> TokenMatch.Unavailable
            CurrentSignIn.Absent -> TokenMatch.Different
            is CurrentSignIn.Present ->
                if (PanelAccountRecovery.tokenMark(cur.auth.refreshToken) == expectedMark) TokenMatch.Matches
                else TokenMatch.Different
        }
    }

    private fun proveAndFinishAdminRevokeLocked(oldAdmin: StoredAuth, record: PanelAccountRecovery): Outcome {
        val newMark = record.newTokenMark.orEmpty()
        if (authBridge.isMoved(oldAdmin.haBase)) {
            store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = false)
            store.writeRecovery(null)
            return Outcome.Superseded(record.userId)
        }
        val first = client.revokeAndProveGone(oldAdmin)
        if (first !is PanelAccountClient.RevokeProof.ConfirmedInvalidGrant) {
            val reason = (first as PanelAccountClient.RevokeProof.NotConfirmed).reason
            log("panel account admin revoke not confirmed: $reason")
            return when (matchTokenState(newMark)) {
                TokenMatch.Matches, TokenMatch.Unavailable -> {
                    store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = true)
                    Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
                }
                TokenMatch.Different -> {
                    store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = false)
                    store.writeRecovery(null)
                    Outcome.SupersededLeftover(record.displayName, record.userId)
                }
            }
        }

        // Wait 5 s (monotonic delay) and confirm invalid_grant a second time before removing the ending entry.
        if (revokeSettleMs > 0L) delay(revokeSettleMs)
        if (authBridge.isMoved(oldAdmin.haBase)) {
            store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = false)
            store.writeRecovery(null)
            return Outcome.Superseded(record.userId)
        }
        val second = client.checkStillRevoked(oldAdmin)
        if (second != PanelAccountClient.ProofCheck.StillInvalidGrant) {
            log("panel account admin revoke second check not confirmed: $second")
            return when (matchTokenState(newMark)) {
                TokenMatch.Matches, TokenMatch.Unavailable -> {
                    store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = true)
                    Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
                }
                TokenMatch.Different -> {
                    store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = false)
                    store.writeRecovery(null)
                    Outcome.SupersededLeftover(record.displayName, record.userId)
                }
            }
        }

        return when (matchTokenState(newMark)) {
            TokenMatch.Unavailable -> {
                store.finishPendingAdminRevoke(oldAdmin, confirmed = false, keepClaimed = true)
                Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
            }
            TokenMatch.Different -> {
                store.finishPendingAdminRevoke(oldAdmin, confirmed = true)
                store.writeRecovery(null)
                Outcome.SupersededLeftover(record.displayName, record.userId)
            }
            TokenMatch.Matches -> {
                val removed = store.finishPendingAdminRevoke(oldAdmin, confirmed = true)
                if (!removed) {
                    log("panel account ending entry could not be wiped (keystore unavailable)")
                    Outcome.RevokeUnconfirmed(record.displayName, record.userId.orEmpty(), newMark)
                } else {
                    store.writeRecovery(null)
                    Outcome.Done(record.displayName, record.userId.orEmpty(), newMark)
                }
            }
        }
    }

    private fun handleSupersededWithUser(
        haBase: String,
        cachedAdminToken: String,
        newAuth: StoredAuth,
        userId: String,
        username: String,
        displayName: String,
        knownIds: Set<String>,
    ): Outcome {
        if (authBridge.isMoved(haBase)) {
            log("panel moved after creating user; aborting without touching either home")
            store.writeRecovery(null)
            return Outcome.SupersededLeftover(displayName, userId)
        }
        log("sign-in changed before swap; cleaning up created user on same home")
        client.revokeBestEffort(newAuth)
        val cleaned = deleteUserAndConfirm(haBase, cachedAdminToken, userId, username = username, knownUserIds = knownIds)
        store.writeRecovery(null)
        return if (cleaned) Outcome.Superseded(null) else Outcome.SupersededLeftover(displayName, userId)
    }

    private fun rollbackCreated(
        haBase: String,
        expectedEpoch: Long,
        cachedAdminToken: String,
        userId: String,
        username: String,
        displayName: String,
        knownIds: Set<String>,
        extraUserId: String? = null,
    ): Outcome {
        if (authBridge.isMoved(haBase)) {
            store.writeRecovery(null)
            return Outcome.SupersededLeftover(displayName, userId)
        }
        val adminToken = authBridge.accessToken(expectedEpoch, haBase) ?: cachedAdminToken
        var extraClean = true
        if (extraUserId != null) {
            extraClean = deleteUserAndConfirm(haBase, adminToken, extraUserId, username = null, knownUserIds = knownIds)
        }
        val mainClean = deleteUserAndConfirm(haBase, adminToken, userId, username = username, knownUserIds = knownIds)
        return if (mainClean && extraClean) {
            store.writeRecovery(null)
            Outcome.FailedClean
        } else {
            Outcome.FailedLeftover(displayName, extraUserId?.takeIf { !extraClean } ?: userId)
        }
    }

    private fun cleanPriorBeforeRetry(
        prior: PanelAccountRecovery,
        expectedEpoch: Long,
        haBase: String,
        adminMark: String,
    ): Boolean {
        if (!FrontendUrls.sameOrigin(prior.haBase, haBase) || prior.adminMark != adminMark) {
            store.writeRecovery(null)
            return true
        }
        val adminToken = authBridge.accessToken(expectedEpoch, haBase) ?: return false
        val cleaned = cleanupRecord(prior, adminToken)
        if (cleaned) store.writeRecovery(null)
        return cleaned
    }

    private fun cleanupRecord(record: PanelAccountRecovery, adminToken: String): Boolean {
        val id = record.userId
        return if (id != null) {
            deleteUserAndConfirm(
                record.haBase,
                adminToken,
                id,
                username = if (record.loginOwned || record.step == PanelAccountRecovery.Step.SIGNING_IN) record.username else null,
                knownUserIds = record.knownUserIds,
            )
        } else {
            cleanupLostCreate(record.haBase, adminToken, record)
        }
    }

    /**
     * When `config/auth/create`'s reply was lost, reconnects and checks `config/auth/list` against
     * `knownUserIds` for any brand-new user with matching display name, exact `system-users` group, and no login.
     * - 0 matches -> confirmed clean (nothing was created).
     * - 1+ matches -> never deletes a user matched only by name (another panel could have created it);
     *   returns false so the screen names the user to check.
     */
    private fun cleanupLostCreate(haBase: String, adminToken: String, record: PanelAccountRecovery): Boolean {
        val now = client.listUsers(haBase, adminToken) ?: return false
        val candidates = now.filter { u ->
            u.id !in record.knownUserIds &&
                u.name == record.displayName &&
                u.groupIds == listOf(PanelAccountClient.GROUP_USERS) &&
                !u.isAdmin && !u.isOwner &&
                u.credentialsCount == 0 && u.username == null
        }
        return candidates.isEmpty()
    }

    /**
     * Deletes [userId] (never if in [knownUserIds]) and, ONLY when [username] != null, also calls
     * `config/auth_provider/homeassistant/delete`, then confirms via `config/auth/list` that [userId] is absent.
     */
    private fun deleteUserAndConfirm(
        haBase: String,
        adminToken: String,
        userId: String,
        username: String?,
        knownUserIds: Set<String>,
    ): Boolean {
        if (userId in knownUserIds) return false
        val userDel = client.deleteUser(haBase, adminToken, userId)
        val userOk = userDel is PanelAccountClient.DeleteResult.Deleted || userDel is PanelAccountClient.DeleteResult.NotFound
        val credOk = if (username != null) {
            val credDel = client.deleteLogin(haBase, adminToken, username)
            credDel is PanelAccountClient.DeleteResult.Deleted || credDel is PanelAccountClient.DeleteResult.NotFound
        } else {
            true
        }
        if (!userOk || !credOk) return false
        val remaining = client.listUsers(haBase, adminToken) ?: return false
        return remaining.none { it.id == userId }
    }

    private fun pickRandomUsername(existing: List<PanelAccountClient.UserRecord>): String {
        val used = existing.mapNotNull { it.username?.trim()?.lowercase() }.toHashSet()
        repeat(8) {
            val candidate = "${BASE_USERNAME}_${usernameSuffixGenerator()}"
            if (candidate !in used) return candidate
        }
        return "${BASE_USERNAME}_${usernameSuffixGenerator()}"
    }

    private fun isSuperseded(expectedEpoch: Long, oldAdmin: StoredAuth): Boolean {
        if (authBridge.isMoved(oldAdmin.haBase)) return true
        val cur = authBridge.currentSignIn() as? CurrentSignIn.Present ?: return true
        return cur.epoch != expectedEpoch || cur.auth.refreshToken != oldAdmin.refreshToken
    }

    companion object {
        /** Wait 5 s after verify before re-refresh and swap so HA flushes the new user & token even on slow storage. */
        const val PRE_SWAP_SETTLE_MS = 5_000L
        /** Wait ~2 s after a lost user/login create reply before cleanup so HA finishes hashing/writing. */
        const val LOGIN_HASH_SETTLE_MS = 2_000L
        /** Wait 5 s between first and second `400 invalid_grant` proofs before wiping the ending sign-in. */
        const val REVOKE_SETTLE_MS = 5_000L
        private const val BASE_USERNAME = "wall_panel"
        private const val SUFFIX_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"
        private const val SUFFIX_LENGTH = 6
        private val FALLBACK_DISPLAY_NAME = BASE_USERNAME.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
        private val random = SecureRandom()

        /** Picks a free display name (`"Wall panel"`, `"Wall panel 2"`, …) not colliding with existing users. */
        internal fun pickFreeDisplayName(baseDisplay: String, existing: List<PanelAccountClient.UserRecord>): String {
            val usedNames = existing.map { it.name.trim().lowercase() }.toHashSet()
            var n = 1
            while (true) {
                val display = if (n == 1) baseDisplay else "$baseDisplay $n"
                if (display.lowercase() !in usedNames) return display
                n++
            }
        }

        /** Generates a 6-character lowercase alphanumeric suffix for usernames (`wall_panel_<suffix>`). */
        fun generateUsernameSuffix(): String {
            val chars = CharArray(SUFFIX_LENGTH) { SUFFIX_CHARS[random.nextInt(SUFFIX_CHARS.length)] }
            return String(chars)
        }

        /** Generates a 32-byte random base64url password directly into a `CharArray` (43 chars). */
        fun generateRandomPassword(): CharArray {
            val bytes = ByteArray(32)
            random.nextBytes(bytes)
            val encoded = Base64.getUrlEncoder().withoutPadding().encode(bytes)
            bytes.fill(0)
            return CharArray(encoded.size) { encoded[it].toInt().toChar() }.also { encoded.fill(0) }
        }
    }
}
