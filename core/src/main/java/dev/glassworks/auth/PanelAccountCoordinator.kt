/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Catalog
import dev.glassworks.pocket.PocketMode
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.SetupSignals
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private val T = Catalog("onboarding")

/**
 * Wall-panel-only coordinator bridging [PanelAccountWorkflow] with [HaAuth], [KioskPrefs],
 * [SetupPrefs], and setup UI ([SetupSignals]).
 *
 * Scope guards enforced here:
 * - Wall panels only (never Glassworks Pocket).
 * - Touch screens only (`Input.TOUCH`; never exposed on SetupChannel, Manage, ESPHome, or shards).
 * - Only within the same fresh setup sign-in, after the "Add this panel" step, at most once.
 * - Never offered for panels already set up (`usedAsPanel` or `dashboardAnswered`).
 */
object PanelAccountCoordinator {

    /** Immutable UI snapshot rendered by `SetupOverlay` / `PanelAccountScene`. */
    sealed interface UiState {
        data object Idle : UiState
        data class Offer(val adminOnlyDashboard: Boolean, val dashboardTitle: String?) : UiState
        data object Working : UiState
        data class Done(val displayName: String) : UiState
        data object FailedClean : UiState
        data class FailedLeftover(val displayName: String, val maybeOtherPanel: Boolean = false) : UiState
        data class SupersededLeftover(val displayName: String, val maybeOtherPanel: Boolean = false) : UiState
        data class RevokeUnconfirmed(
            val displayName: String,
            val switchConfirmed: Boolean = true,
            val busy: Boolean = false,
        ) : UiState
    }

    private val lock = Any()
    private val workflowLock = Any()
    private val placeGeneration = AtomicLong(0L)

    @Volatile var state: UiState = UiState.Idle
        private set

    /** True while `SetupFlow.ACCOUNT` should hold setup on screen (while signed in). */
    val isPending: Boolean get() = state !is UiState.Idle

    /** True when a leftover-user notice must show in setup even while nobody is signed in. */
    val hasNotice: Boolean get() = state is UiState.SupersededLeftover

    /** Fresh setup sign-in eligible for one offer after `SetupFlow.HA` finishes (in-memory, same sign-in only). */
    private var freshSignIn: Pair<StoredAuth, Long>? = null
    private var probedFor: StoredAuth? = null
    /** Token mark of the panel account created by this run, compared in [onSignInChanged] instead of using a flag. */
    private var createdTokenMark: String? = null
    /** Admin token marks whose durable revoke `HaAuth.finishSignOuts` proved in this process -> (displayName, newTokenMark). */
    private val confirmedRevokes = HashMap<String, Pair<String, String?>>()
    private var busy = false

    /** Replaceable in tests to inject a fake Home Assistant client. */
    @Volatile internal var clientFactory: () -> PanelAccountClient = {
        PanelAccountClient(
            http = object : HttpPoster {
                override fun postForm(url: String, body: String) = HaAuth.http.postForm(url, body)
                override fun get(url: String, maxBytes: Int) = HaAuth.http.get(url, maxBytes)
            },
            jsonHttp = PanelAccountClient.HttpClientJsonHttp(),
            connectWs = { url -> WsHaSocket.connect(url, connectTimeoutMs = 4_000, readTimeoutMs = 8_000) },
        )
    }

    /** Replaceable in tests to run background work synchronously or on a test executor. */
    @Volatile internal var background: (name: String, work: () -> Unit) -> Unit = { name, work ->
        Thread(work, name).apply { isDaemon = true }.start()
    }

    /** Replaceable in tests to skip real sleep waits. */
    @Volatile internal var delay: (Long) -> Unit = Thread::sleep

    /** Replaceable in tests; production reads localized `"Wall panel"`. */
    @Volatile internal var defaultNameProvider: () -> String = { T("onboarding.account.default_name") }

    /**
     * Records a fresh sign-in completed during first setup on a wall panel with touch.
     * Ignored in Pocket, on non-touch frames, during setup preview, outside setup, or on panels already set up.
     */
    fun onFreshSetupSignIn(context: Context, input: Input, setupPreview: Boolean, inSetupFlow: Boolean) {
        if (input != Input.TOUCH || setupPreview || !inSetupFlow) return
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val prefs = KioskPrefs(app)
        if (prefs.pocket || prefs.homes != null || prefs.usedAsPanel) return
        val setup = SetupPrefs(app)
        if (setup.dashboardAnswered) return
        val auth = HaAuth.stored ?: return
        val epoch = HaAuth.signInGeneration
        val mark = PanelAccountRecovery.tokenMark(auth.refreshToken)
        if (setup.panelAccountAnswered == mark) return
        synchronized(lock) {
            if (createdTokenMark == mark) return
            freshSignIn = auth to epoch
            probedFor = null
        }
    }

    /**
     * Called once `SetupFlow.HA` ("Add this panel") finishes. Probes `/auth/providers`,
     * `auth/current_user` (`is_admin`), and admin-only dashboard status once for the fresh sign-in.
     */
    fun onHaStepDone(context: Context) {
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val prefs = KioskPrefs(app)
        if (prefs.pocket || prefs.homes != null || prefs.signInEnded || prefs.usedAsPanel) return
        val setup = SetupPrefs(app)
        if (setup.dashboardAnswered) return
        val (auth, epoch) = synchronized(lock) {
            val fresh = freshSignIn ?: return
            if (state !is UiState.Idle || busy || probedFor == fresh.first) return
            if (HaAuth.stored != fresh.first || HaAuth.signInGeneration != fresh.second) {
                freshSignIn = null
                return
            }
            if (setup.panelAccountAnswered == PanelAccountRecovery.tokenMark(fresh.first.refreshToken)) {
                freshSignIn = null
                return
            }
            probedFor = fresh.first
            fresh
        }
        val urlSetting = prefs.urlSetting
        background("panel-account-probe") {
            val wf = workflow(app)
            val token = accessTokenBlocking(epoch, auth.haBase)
            val outcome = if (token != null) wf.probe(auth.haBase, token, urlSetting) else PanelAccountClient.ProbeResult.Failed("no_token")
            var changed = false
            synchronized(lock) {
                val stillSame = freshSignIn == (auth to epoch) && HaAuth.stored == auth && HaAuth.signInGeneration == epoch
                if (!stillSame || state !is UiState.Idle) return@synchronized
                val curPrefs = KioskPrefs(app)
                val curSetup = SetupPrefs(app)
                val authMark = PanelAccountRecovery.tokenMark(auth.refreshToken)
                val stillFirstSetup = !PocketMode.on(app) &&
                    !curPrefs.pocket && curPrefs.homes == null && !curPrefs.signInEnded &&
                    !curPrefs.usedAsPanel && !curSetup.dashboardAnswered &&
                    curSetup.panelAccountAnswered != authMark
                if (!stillFirstSetup) {
                    freshSignIn = null
                    return@synchronized
                }
                when (outcome) {
                    is PanelAccountClient.ProbeResult.Eligible -> {
                        state = UiState.Offer(outcome.adminOnlyDashboard, outcome.dashboardTitle)
                        changed = true
                    }
                    PanelAccountClient.ProbeResult.NotAdmin,
                    PanelAccountClient.ProbeResult.NoProvider -> {
                        markAnswered(app, authMark)
                        freshSignIn = null
                    }
                    is PanelAccountClient.ProbeResult.Failed -> {
                        freshSignIn = null
                    }
                }
            }
            if (changed) SetupSignals.changed()
        }
    }

    /** User tapped "Create an account" or "Try again" from a failure screen. Single-flight. */
    fun createAccount(context: Context) {
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val prefs = KioskPrefs(app)
        if (prefs.pocket || prefs.homes != null) return
        val (auth, epoch) = synchronized(lock) {
            if (busy) return
            val s = state
            if (s !is UiState.Offer && s !is UiState.FailedClean && s !is UiState.FailedLeftover) return
            val fresh = freshSignIn ?: if (s is UiState.FailedLeftover) {
                HaAuth.stored?.let { (it to HaAuth.signInGeneration).also { pair -> freshSignIn = pair } }
            } else {
                null
            } ?: return
            if (HaAuth.stored != fresh.first || HaAuth.signInGeneration != fresh.second) {
                freshSignIn = null
                state = UiState.Idle
                SetupSignals.changed()
                return
            }
            busy = true
            state = UiState.Working
            fresh
        }
        SetupSignals.changed()
        val attemptFresh = auth to epoch
        val adminMark = PanelAccountRecovery.tokenMark(auth.refreshToken)
        background("panel-account-create") {
            val outcome = workflow(app).createAccount(epoch, auth)
            synchronized(lock) {
                busy = false
                fun clearOwnFresh() { if (freshSignIn == attemptFresh) freshSignIn = null }
                val curMark = currentTokenMark()
                when (outcome) {
                    is PanelAccountWorkflow.Outcome.Done -> {
                        clearOwnFresh()
                        if (curMark == outcome.newTokenMark) {
                            createdTokenMark = outcome.newTokenMark
                            recordPanelAccountName(app, outcome.newTokenMark, outcome.displayName)
                            markAnswered(app, outcome.newTokenMark)
                            state = UiState.Done(outcome.displayName)
                        } else if (HaAuth.authState is AuthRead.Unavailable) {
                            createdTokenMark = outcome.newTokenMark
                            state = UiState.Done(outcome.displayName)
                        } else {
                            createdTokenMark = null
                            state = UiState.SupersededLeftover(outcome.displayName)
                        }
                    }
                    is PanelAccountWorkflow.Outcome.RevokeUnconfirmed -> {
                        clearOwnFresh()
                        if (curMark == outcome.newTokenMark) {
                            createdTokenMark = outcome.newTokenMark
                            recordPanelAccountName(app, outcome.newTokenMark, outcome.displayName)
                            state = UiState.RevokeUnconfirmed(outcome.displayName, switchConfirmed = true)
                        } else if (HaAuth.authState is AuthRead.Unavailable) {
                            createdTokenMark = outcome.newTokenMark
                            state = UiState.RevokeUnconfirmed(outcome.displayName, switchConfirmed = false)
                        } else {
                            createdTokenMark = null
                            state = UiState.SupersededLeftover(outcome.displayName)
                        }
                    }
                    PanelAccountWorkflow.Outcome.FailedClean -> {
                        createdTokenMark = null
                        if (curMark == adminMark) {
                            state = UiState.FailedClean
                        } else {
                            clearOwnFresh()
                            state = UiState.Idle
                        }
                    }
                    is PanelAccountWorkflow.Outcome.FailedLeftover -> {
                        createdTokenMark = null
                        val maybeOther = outcome.userId == null
                        if (curMark == adminMark) {
                            state = UiState.FailedLeftover(outcome.displayName, maybeOther)
                        } else {
                            clearOwnFresh()
                            state = UiState.SupersededLeftover(outcome.displayName, maybeOther)
                        }
                    }
                    is PanelAccountWorkflow.Outcome.SupersededLeftover -> {
                        createdTokenMark = null
                        clearOwnFresh()
                        state = UiState.SupersededLeftover(outcome.displayName, outcome.userId == null)
                    }
                    is PanelAccountWorkflow.Outcome.Superseded -> {
                        createdTokenMark = null
                        clearOwnFresh()
                        state = UiState.Idle
                    }
                }
            }
            SetupSignals.changed()
        }
    }

    /** User tapped "Try again" on `RevokeUnconfirmed`. Single-flight. */
    fun retryRevoke(context: Context) {
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val priorRecord = PanelAccountRecovery.decode(SetupPrefs(app).panelAccountPending)
        synchronized(lock) {
            if (busy || state !is UiState.RevokeUnconfirmed) return
            busy = true
            state = UiState.Working
        }
        SetupSignals.changed()
        background("panel-account-revoke") {
            val outcome = workflow(app).retryRevoke()
            synchronized(lock) {
                busy = false
                val curMark = currentTokenMark()
                val provedByBg = priorRecord?.let { confirmedRevokes[it.adminMark] }
                state = when {
                    outcome is PanelAccountWorkflow.Outcome.Done -> {
                        if (curMark == outcome.newTokenMark) {
                            createdTokenMark = outcome.newTokenMark
                            recordPanelAccountName(app, outcome.newTokenMark, outcome.displayName)
                            markAnswered(app, outcome.newTokenMark)
                            UiState.Done(outcome.displayName)
                        } else {
                            createdTokenMark = null
                            UiState.Idle
                        }
                    }
                    outcome is PanelAccountWorkflow.Outcome.Superseded && provedByBg != null && curMark != null && curMark == provedByBg.second -> {
                        createdTokenMark = curMark
                        recordPanelAccountName(app, curMark, provedByBg.first)
                        markAnswered(app, curMark)
                        UiState.Done(provedByBg.first)
                    }
                    outcome is PanelAccountWorkflow.Outcome.RevokeUnconfirmed -> {
                        if (curMark == outcome.newTokenMark) {
                            recordPanelAccountName(app, outcome.newTokenMark, outcome.displayName)
                            UiState.RevokeUnconfirmed(outcome.displayName, switchConfirmed = true)
                        } else if (HaAuth.authState is AuthRead.Unavailable || (curMark != null && curMark == priorRecord?.adminMark)) {
                            UiState.RevokeUnconfirmed(outcome.displayName, switchConfirmed = false)
                        } else {
                            createdTokenMark = null
                            UiState.Idle
                        }
                    }
                    outcome is PanelAccountWorkflow.Outcome.FailedClean -> {
                        createdTokenMark = null
                        val cur = HaAuth.stored
                        if (cur != null && curMark == priorRecord?.adminMark) {
                            freshSignIn = cur to HaAuth.signInGeneration
                            UiState.FailedClean
                        } else {
                            UiState.Idle
                        }
                    }
                    outcome is PanelAccountWorkflow.Outcome.FailedLeftover -> {
                        createdTokenMark = null
                        val cur = HaAuth.stored
                        val maybeOther = outcome.userId == null
                        if (cur != null && curMark == priorRecord?.adminMark) {
                            freshSignIn = cur to HaAuth.signInGeneration
                            UiState.FailedLeftover(outcome.displayName, maybeOther)
                        } else {
                            UiState.SupersededLeftover(outcome.displayName, maybeOther)
                        }
                    }
                    outcome is PanelAccountWorkflow.Outcome.SupersededLeftover -> {
                        createdTokenMark = null
                        UiState.SupersededLeftover(outcome.displayName, outcome.userId == null)
                    }
                    else -> {
                        createdTokenMark = null
                        UiState.Idle
                    }
                }
            }
            SetupSignals.changed()
        }
    }

    /**
     * Called by `HaAuth.finishSignOuts` (outside `homeLock`) once a `keepAsking` admin sign-in has
     * passed both revoke proofs (>= 5 s apart) and been removed from `ending_signins`. Clears the
     * matching recovery record and advances `"One thing is left to do"` to `Done`.
     */
    internal fun onAdminRevokeConfirmed(context: Context, revokedAdmin: StoredAuth) {
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val revokedMark = PanelAccountRecovery.tokenMark(revokedAdmin.refreshToken)
        var changed = false
        synchronized(workflowLock) {
            val sp = SetupPrefs(app)
            val record = PanelAccountRecovery.decode(sp.panelAccountPending)
            if (record == null || record.step != PanelAccountRecovery.Step.REVOKING_ADMIN || record.adminMark != revokedMark) {
                return
            }
            sp.panelAccountPending = null
            val curMark = currentTokenMark()
            val matchesNew = curMark != null && curMark == record.newTokenMark
            synchronized(lock) {
                confirmedRevokes[revokedMark] = record.displayName to record.newTokenMark
                if (matchesNew && curMark != null) {
                    recordPanelAccountName(app, curMark, record.displayName)
                    markAnswered(app, curMark)
                    if (state is UiState.RevokeUnconfirmed) {
                        createdTokenMark = curMark
                        state = UiState.Done(record.displayName)
                        changed = true
                    }
                } else if (HaAuth.authState is AuthRead.Unavailable && state is UiState.RevokeUnconfirmed) {
                    state = UiState.Done(record.displayName)
                    changed = true
                }
            }
        }
        if (changed) SetupSignals.changed()
    }

    /** User tapped "Use mine anyway (not recommended)" or "Continue" on `Done` / `RevokeUnconfirmed` / `SupersededLeftover`. */
    fun dismiss(context: Context) {
        val app = context.applicationContext
        val (dismissedState, dismissedMark, waited) = synchronized(lock) {
            val prev = state
            if (busy || prev is UiState.Idle || prev is UiState.Working) return
            val mark = when (prev) {
                is UiState.Offer, is UiState.FailedClean, is UiState.FailedLeftover -> {
                    val m = freshSignIn?.first?.let { PanelAccountRecovery.tokenMark(it.refreshToken) } ?: currentTokenMark()
                    freshSignIn = null
                    m
                }
                is UiState.Done, is UiState.RevokeUnconfirmed -> createdTokenMark ?: currentTokenMark()
                is UiState.SupersededLeftover -> null
            }
            createdTokenMark = null
            val holdNeutral = prev is UiState.RevokeUnconfirmed && !prev.switchConfirmed
            if (prev is UiState.RevokeUnconfirmed) {
                busy = true
                state = if (holdNeutral) prev.copy(busy = true) else UiState.Idle
            } else {
                state = UiState.Idle
            }
            Triple(prev, mark, holdNeutral)
        }
        val priorRecord = PanelAccountRecovery.decode(SetupPrefs(app).panelAccountPending)
        if (dismissedState is UiState.RevokeUnconfirmed) {
            SetupSignals.changed()
            background("panel-account-cleanup") {
                val res = try {
                    workflow(app).continueWithoutRevokeConfirm()
                } finally {
                    synchronized(lock) { busy = false }
                }
                var notify = waited
                synchronized(lock) {
                    val nowAuth = HaAuth.stored
                    val nowMark = nowAuth?.let { PanelAccountRecovery.tokenMark(it.refreshToken) }
                    val inSetup = setupStillOn(app)
                    when (res) {
                        PanelAccountWorkflow.RecoveryOutcome.CleanedUp -> {
                            if (inSetup && nowAuth != null && nowMark == priorRecord?.adminMark) {
                                freshSignIn = nowAuth to HaAuth.signInGeneration
                                state = UiState.FailedClean
                                notify = true
                            } else if (waited) {
                                state = UiState.Idle
                            }
                        }
                        is PanelAccountWorkflow.RecoveryOutcome.LeftoverUnconfirmed -> {
                            if (inSetup) {
                                val maybeOther = res.userId == null
                                state = if (nowAuth != null && nowMark == priorRecord?.adminMark) {
                                    freshSignIn = nowAuth to HaAuth.signInGeneration
                                    UiState.FailedLeftover(res.displayName, maybeOther)
                                } else {
                                    UiState.SupersededLeftover(res.displayName, maybeOther)
                                }
                                notify = true
                            } else if (waited) {
                                state = UiState.Idle
                            }
                        }
                        is PanelAccountWorkflow.RecoveryOutcome.SupersededLeftover -> {
                            if (inSetup) {
                                state = UiState.SupersededLeftover(res.displayName, res.userId == null)
                                notify = true
                            } else if (waited) {
                                state = UiState.Idle
                            }
                        }
                        is PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke -> {
                            if (waited) state = UiState.Idle
                        }
                        PanelAccountWorkflow.RecoveryOutcome.NothingPending -> {
                            if (waited) state = UiState.Idle
                            val markToAnswer = dismissedMark ?: nowMark?.takeIf { it == priorRecord?.newTokenMark }
                            if (markToAnswer != null) markAnswered(app, markToAnswer)
                        }
                    }
                }
                if (notify) SetupSignals.changed()
            }
            return
        }
        SetupPrefs(app).writePanelAccountPending(null)
        if (dismissedState !is UiState.SupersededLeftover && dismissedMark != null) {
            markAnswered(app, dismissedMark)
        }
        SetupSignals.changed()
    }

    /** Runs on `KioskService.onCreate()` (wall panel only) to recover any crashed create or pending revoke. */
    fun recoverOnStartup(context: Context) {
        val app = context.applicationContext
        if (PocketMode.on(app)) return
        val prefs = KioskPrefs(app)
        if (prefs.pocket || prefs.homes != null) return
        val sp = SetupPrefs(app)
        val priorAdminMark = PanelAccountRecovery.decode(sp.panelAccountPending)?.adminMark
        if (sp.panelAccountPending == null) return
        synchronized(lock) {
            if (busy) return
            busy = true
        }
        background("panel-account-recover") {
            val result = try {
                workflow(app).recoverOnStartup()
            } finally {
                synchronized(lock) { busy = false }
            }
            var changed = false
            synchronized(lock) {
                fun clearPriorFresh() {
                    val fm = freshSignIn?.first?.let { PanelAccountRecovery.tokenMark(it.refreshToken) }
                    if (fm != null && fm == priorAdminMark) freshSignIn = null
                }
                when (result) {
                    is PanelAccountWorkflow.RecoveryOutcome.PendingAdminRevoke -> {
                        val cur = currentTokenMark()
                        val expected = result.newTokenMark
                        when {
                            cur != null && expected != null && cur == expected -> {
                                createdTokenMark = cur
                                recordPanelAccountName(app, cur, result.displayName)
                                state = UiState.RevokeUnconfirmed(result.displayName, switchConfirmed = true)
                                changed = true
                            }
                            HaAuth.authState is AuthRead.Unavailable || (cur != null && cur == priorAdminMark) -> {
                                createdTokenMark = null
                                state = UiState.RevokeUnconfirmed(result.displayName, switchConfirmed = false)
                                changed = true
                            }
                            else -> {
                                createdTokenMark = null
                            }
                        }
                    }
                    is PanelAccountWorkflow.RecoveryOutcome.LeftoverUnconfirmed -> {
                        val cur = HaAuth.stored
                        val curMark = cur?.let { PanelAccountRecovery.tokenMark(it.refreshToken) }
                        val maybeOther = result.userId == null
                        if (HaAuth.authState is AuthRead.Unavailable || (curMark != null && curMark == priorAdminMark)) {
                            if (cur != null) freshSignIn = cur to HaAuth.signInGeneration
                            state = UiState.FailedLeftover(result.displayName, maybeOther)
                        } else {
                            clearPriorFresh()
                            createdTokenMark = null
                            state = UiState.SupersededLeftover(result.displayName, maybeOther)
                        }
                        changed = true
                    }
                    is PanelAccountWorkflow.RecoveryOutcome.SupersededLeftover -> {
                        clearPriorFresh()
                        createdTokenMark = null
                        state = UiState.SupersededLeftover(result.displayName, result.userId == null)
                        changed = true
                    }
                    PanelAccountWorkflow.RecoveryOutcome.CleanedUp,
                    PanelAccountWorkflow.RecoveryOutcome.NothingPending -> Unit
                }
            }
            if (changed) SetupSignals.changed()
        }
    }

    /** Called when `HaAuth` reports a sign-in or sign-out. Compares stored token mark instead of relying on flags. */
    fun onSignInChanged(context: Context) {
        val app = context.applicationContext
        val curMark = currentTokenMark()
        var clearRecovery = false
        val changed = synchronized(lock) {
            if (curMark != null && curMark == createdTokenMark) return
            if (busy) return
            val prev = state
            val hadFresh = freshSignIn != null
            freshSignIn = null
            probedFor = null
            createdTokenMark = null
            clearRecovery = true
            when (prev) {
                // Keep a leftover-user notice on screen across sign-out and sign-in until the person taps Continue.
                is UiState.SupersededLeftover -> hadFresh
                is UiState.FailedLeftover -> {
                    state = UiState.SupersededLeftover(prev.displayName, prev.maybeOtherPanel)
                    true
                }
                else -> {
                    val had = prev !is UiState.Idle || hadFresh
                    state = UiState.Idle
                    had
                }
            }
        }
        if (clearRecovery) {
            val sp = SetupPrefs(app)
            if (sp.panelAccountPending != null) {
                sp.panelAccountPending = null
            }
            HaAuth.wakeFinishSignOuts()
        }
        val sp = SetupPrefs(app)
        if (sp.panelAccountName != null && !hasPanelAccount(app)) sp.panelAccountName = null
        if (changed) SetupSignals.changed()
    }

    /** Called when `PanelDevice.followPlace()` ends the old Home Assistant's place. */
    fun onPlaceEnded(context: Context) {
        val app = context.applicationContext
        placeGeneration.incrementAndGet()
        synchronized(lock) {
            freshSignIn = null
            probedFor = null
            createdTokenMark = null
            confirmedRevokes.clear()
            if (state !is UiState.SupersededLeftover) state = UiState.Idle
        }
        SetupPrefs(app).run {
            panelAccountPending = null
            panelAccountName = null
        }
        SetupSignals.changed()
    }

    /** Called during factory reset (`S1Settings.clearSettings`). */
    fun onFactoryReset(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            freshSignIn = null
            probedFor = null
            createdTokenMark = null
            confirmedRevokes.clear()
            busy = false
            state = UiState.Idle
        }
        SetupPrefs(app).run {
            panelAccountPending = null
            panelAccountAnswered = null
            panelAccountName = null
        }
    }

    /** True if the wall panel is currently signed in with an account created by this screen. */
    fun hasPanelAccount(context: Context): Boolean = panelAccountDisplayName(context) != null

    /** Display name of the panel-created account currently signed in, or null if not one. */
    fun panelAccountDisplayName(context: Context): String? {
        val app = context.applicationContext
        if (PocketMode.on(app)) return null
        val auth = HaAuth.stored ?: return null
        val saved = SetupPrefs(app).panelAccountName ?: return null
        val mark = saved.substringBefore('|')
        val name = saved.substringAfter('|', "")
        return name.takeIf { it.isNotEmpty() && mark == PanelAccountRecovery.tokenMark(auth.refreshToken) }
    }

    internal fun resetForTests() {
        synchronized(lock) {
            state = UiState.Idle
            freshSignIn = null
            probedFor = null
            createdTokenMark = null
            confirmedRevokes.clear()
            busy = false
        }
    }

    private fun workflow(app: Context): PanelAccountWorkflow {
        val startPlaceGen = placeGeneration.get()
        val sp = SetupPrefs(app)
        val store = object : PanelAccountStore {
            override fun readRecovery(): PanelAccountRecovery? = PanelAccountRecovery.decode(sp.panelAccountPending)
            override fun writeRecovery(recovery: PanelAccountRecovery?): Boolean = sp.writePanelAccountPending(recovery?.encode())
            override fun readPendingAdminRevoke(adminMark: String, claim: Boolean): EndingRead = HaAuth.readPanelEnding(adminMark, claim = claim)
            override fun finishPendingAdminRevoke(auth: StoredAuth, confirmed: Boolean, keepClaimed: Boolean): Boolean =
                HaAuth.finishPanelEnding(auth, confirmed, keepClaimed)
            override fun wakeFinishSignOuts() = HaAuth.wakeFinishSignOuts()
        }
        val bridge = object : PanelAccountAuthBridge {
            override fun currentSignIn(): CurrentSignIn = when (val s = HaAuth.authState) {
                AuthRead.Unavailable -> CurrentSignIn.Unavailable
                AuthRead.Absent -> CurrentSignIn.Absent
                is AuthRead.Present -> {
                    if (s.auth.isFor(KioskPrefs(app).haBase)) CurrentSignIn.Present(s.auth, HaAuth.signInGeneration)
                    else CurrentSignIn.Absent
                }
            }
            override fun isMoved(haBase: String): Boolean {
                if (placeGeneration.get() != startPlaceGen) return true
                val prefs = KioskPrefs(app)
                return prefs.signInEnded || prefs.placeEnded || !FrontendUrls.sameOrigin(haBase, prefs.haBase)
            }
            override fun accessToken(expectedEpoch: Long, haBase: String): String? = accessTokenBlocking(expectedEpoch, haBase)
            override fun swapToPanelAccount(
                expectedEpoch: Long,
                oldAdmin: StoredAuth,
                newAuth: StoredAuth,
                first: TokenResult.Ok,
            ): PanelAccountAuthBridge.SwapResult {
                val mark = PanelAccountRecovery.tokenMark(newAuth.refreshToken)
                synchronized(lock) { createdTokenMark = mark }
                val res = HaAuth.swapPanelAccount(expectedEpoch, oldAdmin, newAuth, first)
                if (res != PanelAccountAuthBridge.SwapResult.Swapped) {
                    synchronized(lock) { if (createdTokenMark == mark) createdTokenMark = null }
                }
                return res
            }
        }
        return PanelAccountWorkflow(
            client = clientFactory(),
            store = store,
            authBridge = bridge,
            defaultDisplayName = defaultNameProvider,
            delay = delay,
            workLock = workflowLock,
        )
    }

    private fun accessTokenBlocking(expectedEpoch: Long, haBase: String): String? {
        if (HaAuth.signInGeneration != expectedEpoch) return null
        val latch = CountDownLatch(1)
        var token: String? = null
        HaAuth.accessToken(force = false) { a ->
            val ok = a as? HaAuth.Access.Ok
            if (ok != null && ok.signIn == expectedEpoch && FrontendUrls.sameOrigin(ok.base, haBase)) {
                token = ok.accessToken
            }
            latch.countDown()
        }
        return if (latch.await(10, TimeUnit.SECONDS)) token else null
    }

    private fun setupStillOn(app: Context): Boolean = !KioskPrefs(app).usedAsPanel && !SetupPrefs(app).dashboardAnswered

    private fun currentTokenMark(): String? = HaAuth.stored?.let { PanelAccountRecovery.tokenMark(it.refreshToken) }

    private fun recordPanelAccountName(app: Context, tokenMark: String, displayName: String) {
        SetupPrefs(app).panelAccountName = "$tokenMark|$displayName"
    }

    private fun markAnswered(app: Context, tokenMark: String) {
        SetupPrefs(app).panelAccountAnswered = tokenMark
    }
}
