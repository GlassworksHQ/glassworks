/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.glassworks.screen.ScreenReason
import dev.glassworks.ui.panelMessage
import dev.glassworks.ui.showVitroOffNotice
import dev.glassworks.manage.manageText
import dev.glassworks.assist.AssistLauncher
import dev.glassworks.engine.Page
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.PanelLanguage
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.TrustedPages
import dev.glassworks.engine.hideBars
import dev.glassworks.pane.applyFrom
import dev.glassworks.pane.intentExtras
import dev.glassworks.pane.runningRelayPanes
import dev.glassworks.page.PageAuth
import dev.glassworks.page.PageMessages
import dev.glassworks.platform.BuildCommit
import dev.glassworks.platform.NetworkUp
import dev.glassworks.platform.PermissionAnswer
import dev.glassworks.platform.Platform
import dev.glassworks.platform.HotspotAddress
import dev.glassworks.platform.HotspotFailure
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HomeMove
import dev.glassworks.discovery.HomeMoves
import dev.glassworks.discovery.NoHome
import dev.glassworks.setup.HotspotPermission
import dev.glassworks.setup.HotspotStep
import dev.glassworks.setup.LanSetup
import dev.glassworks.setup.SetupHotspot
import dev.glassworks.setup.SetupMove
import dev.glassworks.setup.WifiSettingsWay
import dev.glassworks.clarity.ClarityFrames
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.isPressOrMove
import dev.glassworks.engine.isTyped
import dev.glassworks.frame.Input
import dev.glassworks.frame.Orientation
import dev.glassworks.frame.openSystemSettings
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenRotation
import dev.glassworks.settings.CornerHint
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.PanelBlueprints
import dev.glassworks.settings.S1Settings
import dev.glassworks.settings.SettingsMenu
import dev.glassworks.settings.pocketText
import dev.glassworks.setup.LoadingBar
import dev.glassworks.relays.OfflineStatus
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.NetworksHere
import dev.glassworks.setup.WifiNetwork
import dev.glassworks.provisioning.ImprovDone
import dev.glassworks.setup.PageHold
import dev.glassworks.setup.OfflineText
import dev.glassworks.setup.holdingPanes
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.setup.PaneStepFacts
import dev.glassworks.setup.ApprovalStep
import dev.glassworks.setup.DashboardNotes
import dev.glassworks.setup.SetupChannelServer
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupInputs
import dev.glassworks.setup.SetupLamp
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.SetupSignals
import dev.glassworks.setup.SetupState
import dev.glassworks.setup.ShardsStep
import dev.glassworks.setup.PermissionTap
import dev.glassworks.setup.StartupPermissions
import dev.glassworks.setup.WifiStep
import dev.glassworks.welcome.WelcomeGlass
import dev.glassworks.welcome.WelcomeLevel
import dev.glassworks.welcome.WelcomeSeen
import dev.glassworks.welcome.WelcomeShow
import dev.glassworks.ui.SetupLight
import dev.glassworks.improv.improvBluetoothPermissions
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.provisioning.ImprovWifiStatus
import dev.glassworks.web.LocalRoute
import dev.glassworks.web.WebContexts
import org.json.JSONObject

private val T = Catalog("panel")

open class MainActivity : Activity(), dev.glassworks.engine.DialogInput, dev.glassworks.pane.AsksAndroid {

    /** The app's runtime, for its parts: the panes' layers over the dashboard ([AppParts.overlays]). */
    private val runtime get() = glassworksRuntime
    private lateinit var prefs: KioskPrefs
    private lateinit var loadingOverlay: LoadingOverlay
    /** The top edge's loading bar, for a page change over a page already shown ([LoadingBar]). */
    private lateinit var loadingBar: LoadingBar
    /** The old page's picture, held through a browser engine's page change ([PageHold]). */
    private lateinit var pageHold: PageHold
    private var settingsOverlay: KioskSettingsOverlay? = null
    private val settingsShowing: Boolean get() = settingsOverlay?.isShowing == true
    private fun hideSettings() { settingsOverlay?.takeIf { it.isShowing }?.hide() }
    /** The panes' layers over the dashboard, bottom first ([AppParts.overlays]). */
    private var overlays: List<PaneOverlay> = emptyList()
    private lateinit var threadJoinOverlay: dev.glassworks.setup.ThreadJoinOverlay
    private var setupOverlay: SetupOverlay? = null
    private val setupShowing get() = setupOverlay?.isShowing == true
    private var signingInToSetup = false
    private lateinit var wifiStatus: ImprovWifiStatus
    private var extensionLayer: PanelExtensions.Layer? = null
    private lateinit var root: android.widget.FrameLayout

    private val behind = dev.glassworks.screen.PageBehind({ page?.view }) { dispatchTouch(it) }
    private val cover = dev.glassworks.screen.PageCover { page?.setCovered(it) }

    /** Black over everything while the screen sleeps with its backlight off, and the touch that wakes it. */
    private val blackout by lazy {
        dev.glassworks.screen.BlackoutLayer(this, wake = { glassworks.screen.wake(ScreenReason.TOUCH) }, onBlack = { cover.black = it }) { behind.dark = it; page?.setDark(it) }
    }

    /** Black while the display is off, until the screensaver is there for who walks up ([dev.glassworks.screen.ScreenPolicy.onDarkPage]). */
    private val darkPage by lazy { dev.glassworks.screen.BlackoutLayer(this, wake = { glassworks.screen.wake(ScreenReason.TOUCH) }, onBlack = {}) {} }
    private val showDarkPage: (Boolean) -> Unit = { darkPage.show(it, root) }
    private val commandSink: (Intent) -> Unit = { applyIntent(it, fromNewIntent = true) }
    private var page: Page? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pendingAndroidPermission: ((Boolean) -> Unit)? = null
    private var currentUrl: String? = null

    /** Clarity's frame split while it opens a reference view (tools/perf, profile.sh); nothing outside a Clarity run. */
    private val clarityFrames = ClarityFrames({ window })

    /** The panes' definitions: their setup steps, settings sections and adb extras. */
    private val panes by lazy { glassworks.paneDefinitions(this) }
    /** The panes on setup's Panes step, each with its steps (only usable ones). */
    private val setupPanes by lazy { glassworks.panesStep(this).panes }
    private val paneSteps by lazy { setupPanes.flatMap { it.steps } }
    /** The device's own steps, after Panes (#422's Silent updates). */
    private val deviceSteps by lazy { glassworks.deviceSetupSteps(this) }

    /** "Sign in on this panel instead" was chosen: don't cover HA's login page again (this process). */
    private var usePanelLogin = false

    /** The setup screen hid for that login page: it comes back once that sign-in ends (#665). */
    private var setupHidForLogin = false

    /** The page's sign-in: its tokens, its `external_auth=1`, and Home Assistant's login page on the panel (#633). */
    private val pageAuth: PageAuth by lazy { PageAuth(prefs, pageAround) }
    private val pageMessages by lazy { PageMessages(this, prefs, pageAuth, pageAround) }

    /** Signed out on this panel (HA button / frontend logout) and not signed in again (this process). */
    private var signedOutHere = false

    /** Setup screen preview (`--ez show_setup true`, `--es setup_step …`): never changes state. */
    private var setupPreview = false
    private var setupPreviewStep: String? = null
    /** Someone opened Wi-Fi setup from Settings, past the PIN if set (this process only). */
    private var wifiSetupUnlocked = false
    /** When the unlocked Wi-Fi setup screen was last touched, on the clock that runs while asleep too. */
    private var wifiSetupTouchedAt = 0L
    private var offlineSince = 0L
    /** When Home Assistant last answered on the dashboard's connection, as of the last look; 0 if it never did. */
    private var homeAnsweredAt = 0L
    private var authUnavailableSince = 0L
    private var lastSetupReasons: List<String> = emptyList()
    private var lastSetupStep: String? = null
    /**
     * The setup screen was up when the app restarted itself, or when Android recreated this activity: it counts as up
     * until this activity shows it (#621's Mirror run).
     */
    private var setupCarried = false
    /**
     * The dashboard's address is new with the setup screen up, in this process or after the app's own restart for it: Sign
     * in holds until the page answers (SetupState).
     */
    private var movedInSetup = false

    /** When the dashboard moved in this process (elapsedRealtime): setup counts from here as from the app's start. */
    private var movedAt = 0L

    private var lastImprovInline = false

    /** Improv shows its Allow prompt in the setup screen's Wi-Fi step while that is visible. */
    private val improvHost = object : ImprovController.InlineHost {
        override fun showsImprovInline() = improvInline()
        override fun onImprovChanged() = refreshSetup()
        override fun onImprovIdentify() { setupOverlay?.flashImprov() }
        override fun homeAnswers() = SetupState.decide(setupInputs()).homeAnswers
    }

    /** Setup greets whoever signed in, once per sign-in: their name, and their Home Assistant's own light (#1878). */
    private var greeted = false

    private fun greetInSetup() {
        if (greeted) return
        greeted = true
        HaAuth.askGreeting { g ->
            handler.post { if (!isDestroyed) setupOverlay?.greet(g?.name, SetupLight.forHome(g?.primary, g?.accent, g?.accentChosen)) }
        }
    }

    private var deniedShown = false
    /** What its buttons go by: for a moment the account is allowed again and this screen has yet to hear of it. */
    private val stillDenied get() = deniedShown && !isDestroyed && HaAuth.accessDenied != null
    private var stopped = false
    /** In [onNewIntent]: the activity is paused, also the one in front. */
    private var takingIntent = false
    private var lastScreenOn = true
    private var deniedNetCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private val deniedRetry = Runnable { probeDenied() }
    private val switchIdle = Runnable { cancelAccountSwitch() }

    private val deniedListener: (String?) -> Unit = { reason ->
        if (!isDestroyed) {
            if (reason != null) showAccessDenied(reason) else clearAccessDenied()
        }
    }

    /** Home Assistant's login page is up over a kept sign-in ("Use another account"), until [endAccountSwitch]. */
    private fun beginAccountSwitch() {
        pageAuth.switchingAccount = true
        resetSwitchIdle()
    }

    /** Someone is at the login page: a touch, a key, or a letter from the keyboard ([typed]). */
    private fun resetSwitchIdle() {
        if (!pageAuth.switchingAccount) return
        handler.removeCallbacks(switchIdle)
        handler.postDelayed(switchIdle, SWITCH_IDLE_MS)
    }

    private fun endAccountSwitch() {
        pageAuth.switchingAccount = false
        handler.removeCallbacks(switchIdle)
    }

    /** Nobody finished it: the login page doesn't stay for the next person. */
    private fun cancelAccountSwitch() {
        if (pageAuth.switchingAccount) loadDashboard() // which ends it, and shows "Not allowed" while that's so
    }

    /** The denied screen is over, or something else comes over it: its tries end with it. */
    private fun leaveDenied() {
        deniedShown = false
        handler.removeCallbacks(deniedRetry)
        unwatchDeniedNetwork()
        if (::loadingOverlay.isInitialized) syncSetupScreenStay()
    }

    private fun scheduleDeniedRetry() {
        handler.removeCallbacks(deniedRetry)
        if (stopped) return // nobody is looking: [onResume] asks
        val wait = HaAuth.nextRetryWaitMs()
        if (wait < Long.MAX_VALUE) handler.postDelayed(deniedRetry, wait.coerceAtLeast(HaAuth.DENIED_PROBE_FLOOR_MS))
    }

    private fun showAccessDenied(reason: String) {
        if (pageAuth.switchingAccount || HaAuth.movedAway || glassworks.screen.testDashboard != null) return
        val wasDenied = deniedShown
        deniedShown = true
        offlineShown = false
        frontendLoading = false
        notDrawnAfterAll()
        handler.removeCallbacks(retryLoad)
        handler.removeCallbacks(hideLoading)
        handler.removeCallbacks(deniedRetry)
        dropHold(fade = false)
        // Drop both Vitro session and GeckoView content/socket so old dashboard states never stay visible (#4789).
        if (!wasDenied) {
            page?.onSignedOut()
            if (runtime.engine.drawing() == null) page?.restart()
        }
        showLoadingScreen(
            LoadingOverlay.State.Offline(
                HaAuth.deniedTitle(),
                HaAuth.deniedMessage(reason),
                HaAuth.deniedRetry(),
                HaAuth.deniedSwitchAccount(),
            ),
        )
        if (::loadingOverlay.isInitialized) syncSetupScreenStay()
        watchDeniedNetwork()
        scheduleDeniedRetry()
    }

    private fun clearAccessDenied() {
        val was = deniedShown || pageAuth.switchingAccount
        leaveDenied()
        endAccountSwitch()
        if (HaAuth.signInGeneration != pageAuth.signInNumber) return // another sign-in: [authListener] loads its dashboard
        if (was && HaAuth.signedIn && glassworks.screen.testDashboard == null) loadDashboard()
    }

    private fun probeDenied() {
        if (!deniedShown || isDestroyed) return
        handler.removeCallbacks(deniedRetry)
        HaAuth.accessToken(force = true) { access ->
            handler.post {
                if (isDestroyed || !deniedShown) return@post
                if (access is HaAuth.Access.Ok) clearAccessDenied()
                else if (HaAuth.accessDenied != null) scheduleDeniedRetry()
            }
        }
    }

    /** "Try again" on the denied screen and on the offline relay strip over it (#4789). */
    private fun retryDenied() {
        if (stillDenied && HaAuth.retryNow()) probeDenied()
    }

    /** Opens HA's login page without clearing the kept sign-in; asks for the settings PIN first when one is set (#4789). */
    private fun onSwitchAccount() {
        if (!stillDenied) return // allowed again, or a second tap: another login page would end the first one's
        if (glassworks.pinLock(this).isSet) {
            val menu = settings()
            menu.overview = settingsOverview()
            menu.unlock { if (stillDenied) startSwitchAccount() } // the account may be allowed again by now
            handler.removeCallbacks(settingsTick)
            handler.postDelayed(settingsTick, 500)
        } else startSwitchAccount()
    }

    private fun startSwitchAccount() {
        val login = pageAuth.loginPage() ?: return
        leaveDenied()
        offlineShown = false
        beginAccountSwitch()
        showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, dashboardHost()))
        page?.load(login)
    }

    private fun watchDeniedNetwork() {
        if (deniedNetCallback != null) return
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        // Ignore the immediate initial onAvailable callback for the already-active network (#4789).
        var seen: android.net.Network? = cm.activeNetwork
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                handler.post {
                    if (!deniedShown || isDestroyed) return@post
                    if (seen == network) return@post
                    seen = network
                    if (stopped) return@post // Wi-Fi comes and goes while the panel sleeps: [onResume] asks
                    HaAuth.onNetworkChanged()
                    probeDenied()
                }
            }

            override fun onLost(network: android.net.Network) {
                handler.post {
                    if (seen == network) seen = null
                }
            }
        }
        if (runCatching { Platform.registerDefaultNetworkCallback(cm, cb) }.isSuccess) deniedNetCallback = cb
    }

    private fun unwatchDeniedNetwork() {
        val cb = deniedNetCallback ?: return
        deniedNetCallback = null
        runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    private val authListener: (Boolean) -> Unit = { signedIn ->
        greeted = false
        leaveDenied()
        endAccountSwitch()
        dev.glassworks.auth.PanelAccountCoordinator.onSignInChanged(this)
        if (signedIn) dev.glassworks.auth.PanelAccountCoordinator.onFreshSetupSignIn(
            this, input, setupPreview = setupPreview, inSetupFlow = setupShowing || setupHidForLogin || usePanelLogin,
        )
        // The sign-in changed: the next page is another one's (the dashboard, or the sign-in page), shown in full.
        pageShown = false
        // A test's dashboard stays on screen: the page follows the sign-in once the test ends (onTestDashboard).
        val testing = glassworks.screen.testDashboard != null
        if (signedIn) {
            Log.i(TAG, "Signed in; loading the dashboard with external auth")
            pageAuth.redirectGuard.reset()
            usePanelLogin = false
            signedOutHere = false
            SetupPrefs(this).run { if (!signedInOnce) signedInOnce = true }
            if (setupPreview) closeSetupPreview()
            if (!testing) {
                page?.onSignInChanged()
                loadDashboard()
            }
        } else {
            Log.i(TAG, "Signed out; showing the sign-in screen")
            pageAuth.redirectGuard.reset()
            usePanelLogin = false
            signedOutHere = true
            if (!testing) {
                page?.onSignedOut()
                prefs.url.takeIf { it.isNotEmpty() }?.let { page?.load(it) }
            }
        }
        // The test's page and its web cards closed with the web context they were in: nothing on it can be shown again.
        if (testing && WebContexts.current(this, prefs.homeSpace) != testContext) {
            page?.onSignedOut()
            loadDashboard()
        }
        signingInToSetup = signedIn
        setupOverlay?.justSignedIn = signedIn
        try {
            refreshSetup()
        } finally {
            signingInToSetup = false
            setupOverlay?.justSignedIn = false
        }
    }

    private val setupSignalListener: () -> Unit = { refreshSetup() }
    private val setupWindow = Any()

    /**
     * "Join Home Assistant's Thread network" (auth/ThreadJoin), from the settings menu, the setup
     * screen or Home Assistant's button: the QR code shows whenever an administrator's sign-in is
     * needed; how it ends shows only if the overlay is already up.
     */
    private val threadJoinListener: (dev.glassworks.auth.ThreadJoin.State) -> Unit = { s ->
        handler.post { if (!isDestroyed) showThreadJoin(s) }
    }

    private fun showThreadJoin(s: dev.glassworks.auth.ThreadJoin.State) {
        val url = dev.glassworks.auth.ThreadJoin.url(dev.glassworks.platform.PanelAddress.now(this))
        when {
            s is dev.glassworks.auth.ThreadJoin.State.NeedsAdmin -> {
                hideSettings()
                threadJoinOverlay.render(s, url)
            }
            s is dev.glassworks.auth.ThreadJoin.State.Idle -> threadJoinOverlay.hide()
            // How it ended, also when the panel's own sign-in did it (no QR code was up).
            s is dev.glassworks.auth.ThreadJoin.State.Joined || s is dev.glassworks.auth.ThreadJoin.State.Failed -> {
                hideSettings()
                threadJoinOverlay.render(s, url)
            }
            threadJoinOverlay.isShowing -> threadJoinOverlay.render(s, url)
        }
    }

    private var setupWakeHeld = false

    private fun syncSetupScreenStay() {
        // #449: a frame with no presence sensor has nothing to wake it, so it stays on through setup and the
        // connecting screen. The S1's sensor wakes it as before. Setup, which covers the connecting screen, only until
        // Home Assistant has added the panel: a set-up panel that lost Wi-Fi sleeps on its idle timeout (#484).
        // On "Not allowed" the screen may sleep as well (#4789).
        val notReady = !presenceSensor && when {
            setupShowing -> setupOverlay?.needsHomeAssistant == true
            !loadingOverlay.isShowing || deniedShown -> false
            // The PIN hides the Wi-Fi step. After the same grace, follow its Home Assistant requirement (#484).
            offlineSince != 0L && SystemClock.elapsedRealtime() - offlineSince >= dev.glassworks.setup.SetupRules().offlineGraceMs && wifiSetupLocked() ->
                prefs.haBase == null || !(prefs.haSeen || SetupSignals.haSubscribed || prefs.apiEncryption || prefs.haSetupSkipped)
            else -> true
        }
        glassworks.screen.stayOn(ScreenReason.NOT_READY, notReady)
        // Without touch nothing on the panel can wake its screen during setup, and the person reads it from a
        // computer's steps: wake it if it was asleep/blacked out/dimmed and keep it on for as long as the setup screen is up.
        val noTouchSetup = input == Input.NONE && setupShowing && !setupPreview
        glassworks.screen.stayReadable(ScreenReason.SETUP_NO_TOUCH, noTouchSetup)
        // Someone past the PIN types on their phone, not here: the screen going off would lock Wi-Fi setup under them.
        glassworks.screen.stayOn(ScreenReason.SETUP_HOTSPOT, wifiSetupUnlocked && setupHotspotRuns())
        val wakeForSetup = noTouchSetup || (!presenceSensor && setupShowing && setupOverlay?.needsHomeAssistant == true && !setupPreview)
        if (wakeForSetup && !setupWakeHeld && (!glassworks.screen.screenOn || glassworks.screen.dimmed)) {
            glassworks.screen.wake(ScreenReason.SETUP_NO_TOUCH)
        }
        setupWakeHeld = wakeForSetup
    }

    private val setupTick = object : Runnable {
        override fun run() {
            checkWifiSetupIdle()
            SetupSignals.tick()
            refreshSetup()
            syncCornerHint()
            setupOverlay?.tick() // the panes' steps follow their state
            if (resumed) requestRuntimePermissions() // a pane turned on since (from Home Assistant) asks once
            refreshOffline()
            offlineRelays.tick(hasNetwork() || homeAnswers(), glassworks.screen.screenOn)
            syncSetupScreenStay()
            handler.postDelayed(this, SETUP_TICK_MS)
        }
    }

    /** The panel's own relays, or without any the time, on screen while Home Assistant is unreachable (#3524), but not while the panel is being set up. */
    private val offlineRelays by lazy {
        dev.glassworks.relays.OfflineRelays(root, { glassworks.panes.runningRelayPanes(panes) },
            homeAssistant = { prefs.haBase.takeIf { touchScreen && !setupPreview && setupOverlay?.settingUp != true && glassworks.screen.testDashboard == null } },
            observeManifest = { base -> if (deniedShown) HaAuth.panelManifest(base) else null },
            status = ::offlineStatus, overSetup = { setupShowing }, clockMayShow = ::nothingToDoOffline,
            trust = dev.glassworks.relays.ClockTrust({ prefs.clockSeenAt }, { prefs.clockSeenAt = it }),
            lamps = { dev.glassworks.ui.LampLight.of(prefs.ownTheme) }, openSettings = ::showSettings)
    }

    /** What the panel shows while Home Assistant is unreachable asks nothing of anyone: the time may cover it. */
    private fun nothingToDoOffline(): Boolean {
        if (setupShowing || deniedShown) return false
        return when (val s = loadingOverlay.state.takeIf { loadingOverlay.isShowing }) {
            is LoadingOverlay.State.Offline -> s.action == null
            is LoadingOverlay.State.Unreachable -> !s.other
            else -> true
        }
    }

    /** What the relays' screen says for the one under it, and that one's way on: they cover its text and its button. */
    private fun offlineStatus(): OfflineStatus {
        if (setupShowing) return OfflineStatus(action = OfflineStatus.Action(OfflineText.SETUP_ACTION, aside = true))
        if (deniedShown) return OfflineStatus(HaAuth.deniedTitle(), OfflineStatus.Action(HaAuth.deniedRetry(), run = ::retryDenied))
        val s = loadingOverlay.state.takeIf { loadingOverlay.isShowing }
            ?: return OfflineStatus(action = OfflineStatus.Action(T("panel.relays.dashboard"), aside = true))
        return when (s) {
            is LoadingOverlay.State.Unreachable ->
                OfflineStatus(action = OfflineStatus.Action(T("panel.relays.retry")) { handler.removeCallbacks(retryLoad); retryLoad.run() })
            is LoadingOverlay.State.Offline -> if (s.refused) OfflineStatus() else // no longer: it's on its way out
                OfflineStatus(s.title, s.action?.let { OfflineStatus.Action(it, run = ::openWifiSettings) })
            is LoadingOverlay.State.Connecting -> OfflineStatus()
        }
    }

    private val presenceSensor by lazy { glassworks.presence.ownSensor(this) }

    // Hidden settings gesture: 5 taps in the top-left corner within 3 s (SettingsMenu.CORNER_*).
    private var cornerTaps = 0
    private var firstCornerTapAt = 0L

    /** Teaches that gesture once, after setup, on a screen that takes a tap. It joins the window when first shown. */
    private val cornerHint by lazy { CornerHint(this).apply { onDismiss = ::cornerHintDone } }

    private val retryLoad = Runnable {
        Log.i(TAG, "Retrying dashboard load")
        loadDashboard()
    }

    /** The app is Glassworks Pocket, or a fresh install that may become it: this activity only opened that one ([onCreate]), and nothing of it was made. */
    private var handedOver = false

    /** [handedOver], and only here still until the other one has covered it ([onStop]). Input may still come until then. */
    private var leavesCovered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val lampDeadline = SystemClock.uptimeMillis() + 4_000L
        OpeningTime.mark("activity")
        super.onCreate(savedInstanceState)
        Platform.guardAutofill(window)
        prefs = KioskPrefs(this)
        if (FirstRun.opens(this, intent)) {
            // A fresh install that hasn't been told yet what it is: nothing of a panel is made before that.
            handedOver = true
            // In a task of its own (the manifest), which Android would slide in. Its first picture is this one's launch picture,
            // which stays until then: this draws nothing, and leaves once it's covered. Up to Android 13 the slide, or black,
            // would come with a finish() here.
            leavesCovered = true
            window.decorView.viewTreeObserver.addOnPreDrawListener { false }
            startActivity(Intent(this, PocketSetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            return
        }
        val front = PocketMode.activity(this, runtime)
        if (front != runtime.components.mainActivity) {
            // Its launcher entry is off once Pocket has started, so then only adb and the app itself start it: what adb asked goes along.
            handedOver = true
            startActivity(Intent(this, front).apply { intent?.takeIf(runtime.app::trustsExtras)?.extras?.let(::putExtras) })
            finish()
            return
        }
        PocketMode.syncEntries(this, runtime.app.pocket)
        input = glassworks.frame.input
        val restarted = prefs.takeSetupUpAtRestart()
        if (restarted) Log.i(TAG, "Setup screen: up again after the app's restart")
        // Recreated (a new language, `set_locale`): the first activity read the restart's mark, so it carries on here.
        // Only in the same process: one Android killed and restored later isn't the app's own restart.
        val recreated = savedInstanceState?.takeIf { it.getInt(STATE_PID) == android.os.Process.myPid() }
        setupCarried = restarted || recreated?.getBoolean(STATE_SETUP_UP) == true
        movedInSetup = restarted || recreated?.getBoolean(STATE_RESTARTED_IN_SETUP) == true
        movedAt = recreated?.getLong(STATE_MOVED_AT) ?: 0L
        glassworks.paneDefinitions(this) // first: a step's one-time check runs before discovery can save an HA URL
        HaAuth.init(this)
        // One asked of the activity before this one. Only an activity in front may start the app again: no permission dialog on the way.
        if (runtime.restarts.carriedOutBy(carryOutRestart)) permissions.hold()
        runtime.restarts.onUpdateFirst = ::sayUpdateFirst
        welcomeDue = WelcomeSeen.due(this) { HaAuth.signedIn || setUpBefore() }
        if (welcomeDue) permissions.explain()
        permissions.watch()
        startLanguage()
        intent?.let { screenExtras(it, runtime.app::trustsExtras) }
        applyIntent(intent, fromNewIntent = false)
        runtime.takePanelCommands { applyIntent(it, fromNewIntent = false, queued = true) }
        // The frame's orientation, or the user's Screen → Rotation override. The S1's manifest already asks for
        // landscape, so Default makes no change there.
        val orientation = glassworks.frame.orientation
        val rotation = prefs.screenRotation.effective(ScreenHardware.canAutoRotate(glassworks.frame, this))
        applyOrientation()

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 8 bits per channel: the dithered backdrop/voice glows would band again on an RGB565 surface.
        window.setFormat(PixelFormat.RGBA_8888)
        if (Platform.hasDisplayCutoutMode) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Bake the dithered backdrop now, before the first frame (the overlays fill this full-screen window, in the
        // effective orientation); until it is ready the loading screen draws 8-bit gradients.
        val real = android.graphics.Point().also { @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealSize(it) }
        val (long, short) = maxOf(real.x, real.y) to minOf(real.x, real.y)
        val (wide, high) = when (rotation) {
            ScreenRotation.LANDSCAPE, ScreenRotation.LANDSCAPE_FLIPPED -> long to short
            ScreenRotation.PORTRAIT, ScreenRotation.PORTRAIT_FLIPPED -> short to long
            ScreenRotation.AUTO -> real.x to real.y
            ScreenRotation.DEFAULT -> when (orientation) {
                Orientation.LANDSCAPE -> long to short
                Orientation.PORTRAIT, Orientation.PORTRAIT_FIXED -> short to long
                Orientation.ANY -> real.x to real.y
            }
        }
        val opening = lastNonConfigurationInstance as? SetupPrefs.Opening ?: SetupPrefs(this).takeOpening()
        // Bake in parallel with the font read and view construction, in the lamp the plate will use.
        val warmLamp = if (opening != null && screenLit()) SetupLamp(this).apply { warm(opening.light, wide, high) } else null
        if (opening != null) window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF0A0B0F.toInt()))
        // The baked frame only lines up in the screen's original orientation (skip landscape bootRest when an ANY-orientation panel starts in portrait).
        val bootRotation = when (orientation) {
            Orientation.PORTRAIT, Orientation.PORTRAIT_FIXED -> ScreenRotation.PORTRAIT
            else -> ScreenRotation.LANDSCAPE
        }
        val bootRest = glassworks.frame.bootRest.takeIf {
            (rotation == ScreenRotation.DEFAULT && (orientation != Orientation.ANY || real.x >= real.y)) ||
                rotation == bootRotation
        }
        loadingOverlay = LoadingOverlay(this, bootRest, glassworks.frame.bootScaleFloor).apply {
            onAction = ::openWifiSettings
            onRefusedRetry = ::retryDenied
            onSwitchAccount = this@MainActivity::onSwitchAccount
            covered = { setupShowing || settingsShowing || threadJoinOverlay.isShowing || offlineRelays.showing || screenTaken() != null || urgentShowing() }
        }
        loadingBar = LoadingBar(this)
        pageHold = PageHold(this)
        overlays = runtime.app.overlays(runtime, overlayHost)
        // The returning dashboard needs the setup decisions but no view. A welcome or a handoff
        // starts warming here, at the same point as before, so its first draw need not wait.
        val restoringWelcome = recreated?.getBoolean(STATE_WELCOMING) == true
        if (opening != null) setup(warmLamp)
        if ((restoringWelcome || welcomeDue) && !wifiSetupPinLocked()) {
            if (restoringWelcome) setup().welcome(still = true)
            else if (screenLit()) setup().warmWelcome(wide, high)
        }
        threadJoinOverlay = dev.glassworks.setup.ThreadJoinOverlay(this).apply {
            onClose = { HaAuth.threadJoin.disarm(); hide() }
        }
        // Improv-aware from the start: KioskService (which registers the provider) starts after this.
        wifiStatus = ImprovWifiStatus(this) { wifiSetupUnlocked }
        root = object : android.widget.FrameLayout(this) {
            override fun addChildrenForAccessibility(out: ArrayList<View>) {
                super.addChildrenForAccessibility(out)
                topLayer.keepReachable(out)
            }

            override fun addFocusables(views: ArrayList<View>?, direction: Int, focusableMode: Int) {
                super.addFocusables(views, direction, focusableMode)
                views?.let(topLayer::keepReachable)
            }

            override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
                val menu = settingsOverlay
                if (menu != null && menu.isOpaqueCover &&
                    menu.left <= 0 && menu.top <= 0 && menu.right >= width && menu.bottom >= height &&
                    child.z < menu.z
                ) {
                    return false
                }
                return super.drawChild(canvas, child, drawingTime)
            }
        }
        setContentView(root.apply {
            // startSession adds the page at index 0, under everything. The old page's picture goes right over it.
            addView(pageHold, android.widget.FrameLayout.LayoutParams(-1, -1))
            addView(loadingOverlay, android.widget.FrameLayout.LayoutParams(-1, -1)) // under the setup screen
            // Over the page, under every other layer: the top edge, the full width.
            val barHeight = (LoadingBar.HEIGHT_DP * resources.displayMetrics.density).toInt().coerceAtLeast(2)
            addView(loadingBar, android.widget.FrameLayout.LayoutParams(-1, barHeight, android.view.Gravity.TOP))
            // Focus lost only because the display went dark isn't something in front ([PanelCover]).
            // The offline screen's time is in front as well, for a shard, but a screensaver may cover it and what it covers.
            fun covered(windowFocus: Boolean, idle: Boolean = false) = PanelCover.covered(
                screenOn = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive,
                windowFocus = windowFocus,
                panelLayer = setupShowing || settingsShowing ||
                    threadJoinOverlay.isShowing || !(idle && offlineRelays.clockShowing) && (loadingOverlay.isShowing || offlineRelays.showing) ||
                    overlays.any { (it.view as? IdleInterruption)?.interruptsIdle == true },
            )
            extensionLayer = runtime.extensions?.attach(this, covered = { covered(this@MainActivity.hasWindowFocus()) }, idleCovered = {
                covered(PanelCover.focus(this@MainActivity.hasWindowFocus(), focusDue, glassworks.screen.arriving), idle = true)
            }, hideMenu = {
                // A shard's call can't ring under the menu: it closes, as it does for a notification.
                hideSettings()
            }, page = shardPage)
            setupOverlay?.let { addView(it, android.widget.FrameLayout.LayoutParams(-1, -1)) }
            // Z order (elevation): setup 20 dp > the panes' layers (the S1's: voice 16 dp, notifications 14 dp, timers 12 dp) > page.
            overlays.filterNot { it.aboveMenus }.forEach(::addOverlayAtStart)
            // settingsOverlay (24 dp) is built on first opening and inserted directly below threadJoinOverlay.
            addView(threadJoinOverlay, android.widget.FrameLayout.LayoutParams(-1, -1)) // 26 dp
            overlays.filter { it.aboveMenus }.forEach(::addOverlayAtStart) // never covered (the camera's dot, 30 dp)
        })
        // Show the one-time crash notice once the message has a panel to draw on.
        showVitroOffNotice(prefs)
        // The launch backdrop (res/drawable/launch_backdrop.xml) covers the cold start; once our own
        // views have drawn, a plain colour behind them costs the GPU nothing on every later frame.
        window.decorView.post { window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF0A0B0F.toInt())) }
        val deniedAtCreate = HaAuth.accessDenied.takeIf { glassworks.screen.testDashboard == null }
        if (deniedAtCreate == null) {
            val connecting = if (hasNetwork()) LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, dashboardHost())
                else LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false)
            if (opening == null) {
                showLoadingScreen(connecting)
                if (welcomeDue) loadingOverlay.hold()
            } else behindPlate = connecting
        }
        glassworks.setupShards(this)?.start() // what setup picked and couldn't finish or tell before the app restarted
        if (opening != null) {
            // A scene transition keeps Android's starting window away. Its default enter fade
            // would still hide the whole view hierarchy, including the page we are about to copy.
            window.enterTransition = null
            window.transitionBackgroundFadeDuration = 0
            Log.i(TAG, "Setup screen: opening the dashboard after the app's restart")
            openingAfterRestart = opening
            val model = setupModel(SetupState.decide(setupInputs()), SetupFlow.DONE, emptySet(), preview = false)
            setup().resume(model, opening.light, opening.shards, opening.name)
        }
        (lastNonConfigurationInstance as? SetupOverlay.Typed)?.takeIf { !wifiSetupLocked() }?.let { setup().again(it) }
        HaAuth.addListener(authListener)
        HaAuth.addDeniedListener(deniedListener)
        HaAuth.threadJoin.addListener(threadJoinListener)
        // Recreated while the QR code was up: show it again (posted, so a newer update still wins).
        (HaAuth.threadJoin.state as? dev.glassworks.auth.ThreadJoin.State.NeedsAdmin)?.let(threadJoinListener)
        SetupSignals.addListener(setupSignalListener)
        wifiStatus.observe { refreshSetup() }
        ImprovController.inlineHost = improvHost
        glassworks.screen.start(this)
        intent?.let(::applyScreenCommand)
        lastScreenOn = glassworks.screen.screenOn
        // A start in the dark gets no screen-off broadcast.
        setupOverlay?.screenChanged(glassworks.screen.screenOn)
        glassworks.screen.onKeepScreenOn = screenKeepOn
        glassworks.screen.onBrightness = screenBrightness
        glassworks.screen.onStateChanged = screenStateChanged
        glassworks.screen.onTestDashboard = screenTestDashboard
        glassworks.screen.onIdleTimeout = screenIdleTimeout
        glassworks.screen.onBlackout = screenBlackout
        glassworks.screen.onDarkPage = showDarkPage
        glassworks.commandSink = commandSink
        runtime.panelScreen.picture = pictureOfThis
        runtime.panelScreen.hands = remoteHands
        root.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                // Leave the handoff picture up while the lamp bakes. Never hold a ready page for it.
                if (openingAfterRestart != null && !pageShown && setupOverlay?.waitingForLamp == true && SystemClock.uptimeMillis() < lampDeadline) return false
                root.viewTreeObserver.removeOnPreDrawListener(this)
                OpeningTime.mark(if (openingAfterRestart != null) "plate" else "firstFrame")
                return true
            }
        })
        startSession()
        if (!deniedShown && !HaAuth.movedAway && glassworks.screen.testDashboard == null) HaAuth.accessDenied?.let(::showAccessDenied)
        intent?.let { i -> handler.post { applySetupPreview(i) } }
        handler.post(setupTick)
        // The app's upkeep on each start (the S1's direct-boot splash).
        Thread({ runtime.app.activityStarted(applicationContext) }, "glassworks-boot-splash").start()
        window.hideBars()
        // Service.onCreate shares this looper. Finish opening the engine before requesting a timed start.
        KioskService.start(this)
    }

    private fun startSession() {
        OpeningTime.mark("engine")
        val runs = glassworks.engine.started != null // another activity's, before this one: the address may have changed since
        val p = glassworks.engine.open(this, pageHost, BACKGROUND) // dark, not white, until the page paints
        OpeningTime.mark("opened")
        root.addView(p.view, 0, android.widget.FrameLayout.LayoutParams(-1, -1))
        page = p
        bottomCover?.let(p::setBottomCover)
        // An activity started over in the dark: the black came before this page.
        if (behind.dark) p.setDark(true)
        if (cover.covered) p.setCovered(true)
        behind.hide()
        if (runs) loadAtItsAddress() else loadDashboard()
    }

    // ---- dashboard, discovery, sign-in screen (docs/onboarding.md)

    /** The web context the test's dashboard was last loaded in. */
    private var testContext: String? = null

    /**
     * Loads the dashboard. Signed in with the QR code → with `external_auth=1` (the frontend then
     * gets tokens from the app); otherwise as before (the GeckoView's own login session). No URL
     * yet (setting "auto", HA not found) → the "Where is Home Assistant?" screen. [home]: the Home key's, a new start
     * ([dev.glassworks.engine.Page.loadHome]).
     */
    private fun loadDashboard(home: Boolean = false) {
        OpeningTime.mark("load")
        if (addressing) return
        endAccountSwitch()
        pageAuth.pageLoaded()
        if (!home) firstDashboardView = null
        awaitingDashboardView = false
        fun go(url: String) = if (home) page?.loadHome(url) else page?.load(url)
        glassworks.screen.testDashboard?.let { test ->
            if (deniedShown) {
                leaveDenied()
                showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, prefs.shownHost(test)))
            }
            Log.i(TAG, "Showing the test's dashboard (its hold); the saved dashboard and the sign-in stay as they are")
            dashboardLoadAt = SystemClock.elapsedRealtime()
            testContext = WebContexts.current(this, prefs.homeSpace)
            go(test)
            return
        }
        if (!HaAuth.movedAway) {
            HaAuth.accessDenied?.let { reason ->
                showAccessDenied(reason)
                return
            }
        } else if (deniedShown) leaveDenied()
        val url = prefs.url
        if (url.isEmpty()) {
            Log.i(TAG, "No dashboard URL yet (auto, Home Assistant not found)")
            refreshSetup()
            return
        }
        dev.glassworks.settings.AtStart.loads(prefs)
        val route = prefs.dashboardRoute
        if (!prefs.isAutoUrl && route != loggedRoute) {
            loggedRoute = route
            when (route) {
                is LocalRoute.ByAddress -> Log.i(TAG, "Dashboard through the discovered address: Android can't resolve .local before 12")
                is LocalRoute.NoAddressYet -> Log.i(TAG, "Dashboard as set: Android can't resolve .local before 12, and Home Assistant's address isn't known yet")
                is LocalRoute.KeptForCertificate -> Log.i(TAG, "Dashboard as set despite .local before Android 12: https, and its certificate is for the name")
                is LocalRoute.AsSet -> Unit
            }
        }
        dashboardLoadAt = SystemClock.elapsedRealtime()
        pageAuth.redirectGuard.onDashboardLoad()
        awaitingDashboardView = true
        loadedFrom = url
        go(pageAuth.externalize(url))
    }

    /** The dashboard this page's session last loaded: Back may lead to it, whatever is on screen by now. */
    private var loadedFrom: String? = null

    private var dashboardLoadAt = 0L
    private var awaitingDashboardView = false
    private var firstDashboardView: String? = null

    /** What the web engine should have now (KioskPrefs.engineStart): the legacy one a test's dashboard, while there is one. */
    private fun engineStartWanted(): List<String> =
        KioskPrefs.engineStart(prefs.secureHosts(), glassworks.screen.testDashboard.takeIf { runtime.engine.lockedDown } ?: prefs.url.ifEmpty { null })

    /**
     * A test's dashboard began or ended (ScreenPolicy.testDashboard). The legacy engine holds pages to the origin it
     * started with (#198), so a new origin restarts the app; otherwise the page loads it now.
     */
    private fun onTestDashboard() {
        if (glassworks.screen.testDashboard != null) ImprovController.testDashboardStarted()
        if (page == null || isFinishing || isDestroyed) return
        if (runtime.engine.lockedDown && !engineHasAddress) {
            restartProcess()
            return
        }
        loadDashboard()
        refreshSetup()
    }

    /** The last [KioskPrefs.dashboardRoute] [loadDashboard] logged: a line when it changes, not every retry. */
    private var loggedRoute: LocalRoute? = null

    // ---- notifications (#118): the overlay, a view full screen and the way back

    /** The part of the bottom edge a pane's control covers now: a page opened later hears it too. */
    private var bottomCover: android.graphics.Rect? = null

    /** What the panes' layers get from the activity. */
    private val overlayHost = object : OverlayHost {
        override val activity get() = this@MainActivity
        override fun openInPage(url: String?) {
            viewOpen = url != null
            makeRoom()
            if (url != null) this@MainActivity.openInPage(url) else backToDashboard()
        }
        override fun placePage(area: android.graphics.Rect?) {
            page?.view?.let { dev.glassworks.engine.PageCapture.place(it, area) }
            // The held picture is the page's own size and sits where the page does (a notification's half-screen view).
            dev.glassworks.engine.PageCapture.place(pageHold, area)
        }
        override fun coverBottom(area: android.graphics.Rect?) {
            bottomCover = area
            page?.setBottomCover(area)
        }
        override fun capturePage(done: (android.graphics.Bitmap?) -> Unit) = dev.glassworks.engine.PageCapture.capture(page, done)
        override fun openBlock(block: dev.glassworks.engine.ViewBlock, done: (View?, dev.glassworks.engine.ViewProblem?) -> Unit) =
            page?.openBlock(block, done)
        override fun hideMenu() {
            hideSettings()
            this@MainActivity.layersChanged() // for what comes onto the screen now
        }
        override fun layersChanged() = this@MainActivity.layersChanged()
        override fun userActivity() = glassworks.screen.userActivity()
        override fun openMoreInfo(entityId: String) {
            userActivity()
            hideMenu()
            page?.post(JSONObject().put("type", "moreInfo").put("entityId", entityId).put("base", prefs.haBase))
        }
        override fun post(block: () -> Unit) { handler.post(block) }
    }

    private var urgentCard = false
    private var viewOpen = false

    /** The video player and a finished timer are over the page and the shards' calls: they step aside. */
    private fun makeRoom() {
        overlays.forEach { it.makeRoom(card = urgentCard, view = viewOpen) }
        layersChanged()
    }

    /** A layer took the whole screen or gave it back: what is only for the open dashboard follows. Posted, as the layer may still be at it. */
    private fun layersChanged() {
        handler.removeCallbacks(dashboardSeen)
        handler.post(dashboardSeen)
    }

    /** Adds an eager overlay now, or gives an on-demand overlay its slot in [root] for when it first shows. */
    private fun addOverlayAtStart(overlay: PaneOverlay) {
        val existing = overlay.view
        if (existing != null) root.addView(existing, overlay.layoutParams)
        else overlay.attach { view, params -> addOverlayView(overlay, view, params) }
    }

    /** Inserts an on-demand overlay into [root] at its declared position among [overlays]. */
    private fun addOverlayView(overlay: PaneOverlay, view: android.view.View, params: android.widget.FrameLayout.LayoutParams) {
        if (isDestroyed || !::root.isInitialized || view.parent != null) return
        val group = overlays.filter { it.aboveMenus == overlay.aboveMenus }
        val pos = group.indexOf(overlay)
        val before = if (pos >= 0) group.drop(pos + 1).firstNotNullOfOrNull { o -> o.view?.takeIf { it.parent === root } } else null
        val index = when {
            before != null -> root.indexOfChild(before)
            !overlay.aboveMenus -> listOfNotNull(settingsOverlay, threadJoinOverlay)
                .firstOrNull { it.parent === root }
                ?.let(root::indexOfChild) ?: root.childCount
            else -> root.childCount
        }
        root.addView(view, index, params)
    }

    /** The dashboard, for what a shard may ask of it (#2489): its address, a view in place, a voice turn. */
    private val shardPage = object : PanelExtensions.Page {
        override val url: String? get() = currentUrl

        override fun show(url: String): Boolean {
            val p = page ?: return false
            if (!FrontendUrls.sameOrigin(currentUrl, url)) return false
            p.post(JSONObject().put("type", "navigate").put("url", url).put("replace", false))
            return true
        }

        override fun startVoice(): Boolean {
            if (!resumed) return false
            val assist = glassworks.runningPane("assist") as? AssistLauncher ?: return false
            return assist.openAssist(this@MainActivity, startListening = true, typeInstead = {})
        }

        override fun setCovered(covered: Boolean) {
            if (covered) root.hideKeyboard()
            behind.covered = covered
            cover.photos = covered
            layersChanged()
        }

        override fun setUrgent(showing: Boolean) {
            urgentCard = showing
            makeRoom()
        }

        override fun openBlock(block: dev.glassworks.engine.ViewBlock, done: (View?, dev.glassworks.engine.ViewProblem?) -> Unit) =
            page?.openBlock(block, done)
    }

    /** Where the page was before a notification opened a view full screen. */
    private var beforeNotificationPage: String? = null

    /** A notification's view, on the panel's own HA: in place when the frontend is already up, else loaded. */
    private fun openInPage(url: String) {
        awaitingDashboardView = false
        if (beforeNotificationPage == null) beforeNotificationPage = currentUrl ?: prefs.url // nothing loaded yet: a new activity
        Log.i(TAG, "Notification: opening a view")
        if (FrontendUrls.sameOrigin(currentUrl, url)) page?.post(navigate(url))
        else page?.load(pageAuth.externalize(url))
    }

    /** The view closed (timeout, Back now, clear_notification): back where the panel was. */
    private fun backToDashboard() {
        val back = beforeNotificationPage ?: return
        beforeNotificationPage = null
        if (FrontendUrls.sameOrigin(currentUrl, back)) page?.post(navigate(back))
        else loadDashboard()
    }

    /** In place, replacing the history entry: dashboard → view → dashboard leaves one entry, not three. */
    private fun navigate(url: String) = JSONObject().put("type", "navigate").put("url", url).put("replace", true)

    // ---- first-boot setup screen (docs/onboarding.md step 4; rules in setup/SetupState.kt)

    /** The last [HaAuth.movedAway] logged, so the 2 s setup tick logs each change once (#467). */
    private var movedLogged = false

    /** When this activity was made: the app's start where Android 6 can't say it (#198). */
    private val createdAt = SystemClock.elapsedRealtime()

    /** The setup screen, built when the welcome, a handoff or a real step first needs it. */
    private fun setup(warmLamp: SetupLamp? = null): SetupOverlay = setupOverlay ?:
        SetupOverlay(this, glassworks.frame, setupPanes, deviceSteps, glassworks.panesStep(this), glassworks.setupShards(this), warmLamp, input).apply {
            onApprovalStep = { SetupSignals.screen(setupWindow, it) }
            onUsePanel = ::onUsePanelLogin
            onManualUrl = ::onManualHaUrl
            onLookForHome = { if (!setupPreview) glassworks.discovery?.lookAgain() }
            onPickHome = ::onPickHome
            onChooseNetwork = { if (!setupPreview && !wifiSetupLocked()) glassworks.setupHotspot?.configured(); openWifiSettings() }
            mayTakeInput = { !settingsShowing && !threadJoinOverlay.isShowing && !offlineRelays.showing }
            mayChangeWifi = { setupPreview || !wifiSetupLocked().also { if (it) showSettings() } }
            onJoinNetwork = ::onJoinNetwork
            // Whoever chooses here needs the radio: the panel's own Wi-Fi doesn't open by itself under their fingers.
            onChoosingNetwork = { if (glassworks.setupHotspot?.view is SetupHotspot.View.Off) glassworks.setupHotspot?.cancel() }
            onTurnOnWifi = { if (wifiSetupLocked()) showSettings() else if (!dev.glassworks.platform.WifiRadio.ensureOn(this@MainActivity)) openWifiSettings() }
            onSkipHa = ::onSkipHaSetup
            onLeftHome = { another -> if (!prefs.answerLeftHome(another)) Log.w(TAG, "Setup: whose the panel is couldn't be saved"); refreshSetup() }
            mayUseAsApp = { FirstRun.mayStartOver(this@MainActivity) }
            onUseAsApp = ::startOverAsPocket
            onClosePreview = ::closeSetupPreview
            onClose = { closeWifiSetup() }
            onImprovAction = ::onImprovAction
            onHotspotAction = ::onHotspotAction
            onPanesDone = { if (!setupPreview) refreshSetup() }
            onStepDone = { refreshSetup() }
            onAccountCreate = { dev.glassworks.auth.PanelAccountCoordinator.createAccount(this@MainActivity) }
            onAccountRetryRevoke = { dev.glassworks.auth.PanelAccountCoordinator.retryRevoke(this@MainActivity) }
            onAccountDismiss = { dev.glassworks.auth.PanelAccountCoordinator.dismiss(this@MainActivity); refreshSetup() }
            page = ::dashboardState
            onLeaving = {
                behindPlate?.let(loadingOverlay::show)
                behindPlate = null
            }
            takePicture = { done -> dev.glassworks.engine.PageCapture.capture(this@MainActivity.page, done) }
            boot = { loadingOverlay.bootLook() }
            onWelcomed = { loadingOverlay.release() }
            justSignedIn = signingInToSetup
        }.also { screen ->
            setupOverlay = screen
            if (::root.isInitialized) {
                screen.screenChanged(glassworks.screen.screenOn)
                root.addView(screen, android.widget.FrameLayout.LayoutParams(-1, -1)) // it comes to the front each time it shows
            }
        }

    /** Someone asked in the menu how to add the panel to Home Assistant: setup shows that step until it's added, or they skip it. */
    private var addRequested = false

    private fun setupInputs(): SetupInputs {
        if (prefs.haHasIt) addRequested = false
        val w = wifiStatus.snapshot()
        val now = SystemClock.elapsedRealtime()
        if (w.online) offlineSince = 0L else if (offlineSince == 0L) offlineSince = now
        val read = prefs.authState()
        val authUnavail = read is dev.glassworks.auth.AuthRead.Unavailable
        if (!authUnavail) authUnavailableSince = 0L else if (authUnavailableSince == 0L) authUnavailableSince = now
        if (w.online && !w.ethernet && !prefs.wifiSeen) prefs.wifiSeen = true
        val panes = glassworks.panesStep(this)
        val steps = setupOverlay?.let { screen -> paneSteps.map(screen::paneFacts) }
            ?: setupPanes.flatMapIndexed { i, pane -> pane.steps.map { step ->
                PaneStepFacts(step.id, step.done(), step.reason, panes.wanted(i))
            } }
        val present = (read as? dev.glassworks.auth.AuthRead.Present)?.auth
        val haBase = prefs.haBase
        if (homeAnswers()) homeAnsweredAt = now
        val signedInNow = present?.isFor(haBase) == true
        val moved = present != null && !signedInNow
        if (moved != movedLogged) {
            movedLogged = moved
            Log.i(TAG, if (moved) "Home Assistant is at another address than the sign-in's: asking to sign in again, no token sent"
                else "The sign-in matches Home Assistant's address")
        }
        return SetupInputs(
            online = w.online,
            offlineForMs = if (w.online) 0L else now - offlineSince,
            homeAnsweredAgoMs = if (homeAnsweredAt == 0L) null else now - homeAnsweredAt,
            haKnown = haBase != null,
            haSeen = prefs.haSeen || SetupSignals.haSubscribed,
            apiKeySet = prefs.apiEncryption,
            haSkipped = prefs.haSetupSkipped,
            leftHome = asksAboutLeftHome(),
            addingBegan = setupAnswers.addingBegan,
            addRequested = addRequested,
            haHelloThisProcess = SetupSignals.haHello,
            uptimeMs = now - maxOf(Platform.processStartElapsedMs() ?: createdAt, movedAt),
            signedIn = signedInNow,
            signinMoved = moved,
            authUnavailableForMs = if (!authUnavail) 0L else now - authUnavailableSince,
            onAuthPage = FrontendUrls.isAuthorizePage(currentUrl, prefs.haBase),
            signedOut = signedOutHere,
            usePanelLogin = usePanelLogin,
            showing = (setupShowing && !setupPreview) || setupCarried,
            addressIsNew = movedInSetup,
            hidForPanelLogin = setupHidForLogin && !setupPreview,
            paneSteps = steps,
            ownSteps = deviceSteps.map { PaneStepFacts(it.id, it.done(), it.reason) },
            panesChosen = panes.chosen,
            dashboardLoaded = currentUrl.let { u -> u != null && FrontendUrls.sameOrigin(u, prefs.haBase) && !FrontendUrls.isAuthorizePage(u, prefs.haBase) },
            dashboardDrawn = drawnSinceMoved,
            improv = ImprovController.setupFacts,
            installer = ImprovController.installerWifi,
            input = input,
            // Read only where it counts (a frame without touch, offline): the S1 makes no extra Wi-Fi calls.
            joinExpected = !w.online && input == Input.NONE && OfflineText.expectsJoin(offlineFacts()),
            // The welcome doesn't wait for a network either, but never lifts the lock, as a panel that was never set up does.
            neverSetUp = neverSetUp() || (welcomeDue && !wifiSetupLocked()),
            wifiSetupLocked = wifiSetupLocked(),
            wifiSetupRequested = wifiSetupUnlocked && !w.online,
            accountPending = dev.glassworks.auth.PanelAccountCoordinator.isPending,
            accountNotice = dev.glassworks.auth.PanelAccountCoordinator.hasNotice,
        )
    }

    private val setupAnswers by lazy { SetupPrefs(this) }

    /** Set-up asks it where somebody can tap an answer, and not in front of a settings PIN: there the settings ask. */
    private fun asksAboutLeftHome() = input == Input.TOUCH && prefs.leftHomeToAsk()?.here == false && !glassworks.pinLock(this).isSet

    /**
     * This start is a setup's first: "Welcome to Glassworks" comes before its first step, unless this install has shown it,
     * here or before it asked whether it's a panel or a phone ([WelcomeSeen]).
     */
    private var welcomeDue = false

    private fun setUpBefore() = SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped)

    private fun welcome() {
        welcomeDue = false
        WelcomeSeen.seen(this)
        Log.i(TAG, "Setup screen: Welcome to Glassworks")
        setup().welcome()
    }

    // A settings PIN counts even if there's no Home Assistant address or setup answer left.
    private fun neverSetUp() = prefs.haBase == null && !wifiSetupPinLocked() && SetupState.neverSetUp(
        haKnown = false, haSeen = prefs.haSeen || SetupSignals.haSubscribed,
        apiKeySet = prefs.apiEncryption, haSkipped = prefs.haSetupSkipped, paneStepDone = paneSteps.any { it.done() },
        signedIn = HaAuth.signedIn,
    )

    /** Whether offline Wi-Fi setup stays behind the settings PIN on this panel. */
    private fun wifiSetupPinLocked(): Boolean = glassworks.pinLock(this).locksWifiSetup(input)

    /** Wi-Fi setup is behind the settings PIN now, and nobody past it has it open: it doesn't show, and nothing starts it. */
    private fun wifiSetupLocked(): Boolean = !wifiSetupUnlocked && wifiSetupPinLocked()

    /**
     * Holds the lock, whichever way it came to be locked: closed, the screen off, a PIN set just now, this activity made
     * again, or the network back. Nothing that Wi-Fi setup started stays on for the next person. Asked on every refresh,
     * so a join that fails after the lock ends here too.
     */
    private fun holdWifiSetupLock() {
        if (wifiSetupUnlocked && NetworkUp.now(this)) wifiSetupUnlocked = false
        if (!wifiSetupLocked()) return
        hotspotAsked = false
        if (setupHotspotRuns()) glassworks.setupHotspot?.cancel()
        ImprovController.lockSetup()
    }

    private fun setupHotspotRuns() = glassworks.setupHotspot?.let { it.isOn || it.view is SetupHotspot.View.Starting } == true

    /** Opens Wi-Fi setup from Settings → Network without Wi-Fi or Ethernet (already behind the settings PIN when one is set). */
    private fun openWifiSetup() {
        if (NetworkUp.now(this)) return
        wifiSetupUnlocked = true
        wifiSetupTouchedAt = SystemClock.elapsedRealtime()
        hideSettings()
        refreshSetup()
        if (setupShowing) {
            offlineRelays.stepAside()
            offlineRelays.tick(hasNetwork() || homeAnswers(), glassworks.screen.screenOn) // their button goes over setup now, not at the next tick
        }
    }

    /**
     * Closes and re-locks Wi-Fi setup opened from Settings: stops any hotspot or Bluetooth setup started from it. A join
     * under way goes on, as the panel may be about to be back online; if it fails, [holdWifiSetupLock] ends it.
     */
    private fun closeWifiSetup(instant: Boolean = false) {
        if (!wifiSetupUnlocked) return
        wifiSetupUnlocked = false
        hotspotAsked = false
        glassworks.setupHotspot?.cancel()
        if (ImprovController.active && !wifiJoinInFlight()) ImprovController.stop("setup-closed")
        if (setupShowing && !setupPreview) {
            if (instant) setupOverlay?.hideNow() else setupOverlay?.hide()
        }
        refreshSetup()
        refreshOffline()
    }

    /** A Wi-Fi join from the setup screen or Kiln is actively in flight right now. */
    private fun wifiJoinInFlight(): Boolean =
        ImprovController.installerWifi?.phase == dev.glassworks.setup.InstallerWifi.Phase.CONNECTING ||
            ImprovController.activeState == dev.glassworks.improv.ImprovState.PROVISIONING

    /** Close to re-lock a PIN or return to a working dashboard. Offline recovery without a PIN stays up. */
    private fun canLeaveWifiSetup(): Boolean = wifiSetupUnlocked && (wifiSetupPinLocked() || wifiStatus.dashboardOnline)

    /** Leave an idle setup screen unless someone is joining or using the hotspot or Bluetooth. */
    private fun checkWifiSetupIdle(instant: Boolean = false) {
        if (!canLeaveWifiSetup()) return
        // Its five minutes start when that ends, so there's time to read why a join failed.
        if (wifiJoinInFlight() || (ImprovController.active && !ImprovController.onlyListens) || setupHotspotRuns()) { wifiSetupTouchedAt = SystemClock.elapsedRealtime(); return }
        if (SystemClock.elapsedRealtime() - wifiSetupTouchedAt >= KioskSettingsOverlay.IDLE_MS) closeWifiSetup(instant)
    }

    /** Re-evaluates the setup screen; cheap, called on every relevant change and every 2 s. */
    private fun refreshSetup() {
        // A Wi-Fi change posted before onDestroy still arrives after it, and must not build a setup screen there.
        if (!::wifiStatus.isInitialized || isFinishing || isDestroyed) return
        holdWifiSetupLock()
        if (glassworks.screen.testDashboard != null && !setupPreview) {
            // The test's dashboard isn't the panel's Home Assistant: no setup step applies to it, and nothing covers it.
            if (setupShowing) setupOverlay?.hide()
            return
        }
        // Panes applying or refused: keep it up until Continue works (a pane's step can look done mid-way).
        // Panes holds while it applies or after a refusal, but never over a lost Wi-Fi: that step comes
        // first, and Panes again once the panel is back on.
        val d = SetupState.decide(setupInputs()).holdingPanes(setupOverlay?.holdsPanes == true)
        if (setupPreview) {
            val screen = setup()
            val forced = setupPreviewStep
            // A forced step: every step before it shows as done.
            val m = if (forced == null) setupModel(d, d.step, d.done, preview = true)
            // A forced step: every step before it shows as done, and so does any step that really is.
            else setupModel(d, forced, previewFlow().takeWhile { it != forced }.toSet() + d.done, preview = true)
            if (m.step == SetupFlow.DONE) {
                // A preview holds Done until it is closed (closeSetupPreview); nothing loads behind it.
                if (screen.model?.step != SetupFlow.DONE) screen.finish(m) {}
            } else {
                screen.render(m)
            }
            syncImprovInline()
            return
        }
        if (d.homeAnswers) ImprovController.homeAnswers() // else its own window would come over the dashboard
        // A PIN can be set from Manage while the welcome is up, even online.
        if (setupOverlay?.welcoming == true && wifiSetupLocked()) {
            setupOverlay?.hideNow()
            setupCarried = true
        }
        if (d.reasons != lastSetupReasons) {
            if (d.reasons.isNotEmpty()) Log.i(TAG, "Setup screen: ${d.reasons.joinToString()} (step ${d.step})")
            lastSetupReasons = d.reasons
        }
        // every step change, kept in the Manage log: what the screen showed when, across restarts
        val stepNow = "${d.step}${if (d.signinChecking) " (checking the sign-in)" else ""}"
        if (stepNow != lastSetupStep) {
            Log.i(TAG, "Setup step: $stepNow, ${if (d.show) "shown" else "hidden"}")
            lastSetupStep = stepNow
        }
        // The end of setup, after the restart it made: the sign-in it just had isn't asked about again while the page loads.
        if (openingAfterRestart != null && setupShowing && setupOverlay?.model?.step == SetupFlow.DONE && (!d.show || d.signinChecking)) {
            syncSetupScreenStay()
            return
        }
        openingAfterRestart = null
        // Up again (the screen's own latch takes over) or nothing left: the login page's pause is over.
        if (d.show || d.step == SetupFlow.DONE) setupHidForLogin = false
        val adding = !d.haDone && (setupAnswers.addingBegan || d.show && d.step == SetupFlow.HA)
        if (setupAnswers.addingBegan != adding) setupAnswers.addingBegan = adding
        if (d.haDone && HaAuth.signedIn && !setupPreview) {
            dev.glassworks.auth.PanelAccountCoordinator.onHaStepDone(this)
        }
        if (d.show) {
            VitroSentinel.setupShown() // no dashboard on this start: its end isn't a Vitro failure
            runtime.dashboardLoading = false
            glassworks.afterFirstFrame.reached("setup screen")
            if (welcomeDue && !wifiSetupLocked()) welcome()
            val screen = setup()
            screen.render(setupModel(d, d.step, d.done, preview = false))
            // The networks around the panel: whether it can list them is known only once they're asked for.
            if (networksHere.tick(screen.listsNetworks && !wifiSetupLocked())) screen.render(setupModel(d, d.step, d.done, preview = false))
            if (screen.asksForWifi && !wifiSetupLocked()) ImprovController.listen()
            // It looks for a minute at a time, and for as long as somebody waits for it here.
            if (screen.looksForHome) glassworks.discovery?.findAgain()
            if (HaAuth.signedIn) greetInSetup()
        } else if ((setupShowing || setupOverlay?.welcoming == true) && d.step == SetupFlow.WIFI && setupOverlay?.model?.step != SetupFlow.DONE) {
            // Offline behind the PIN: not done, only away, the welcome too. The steps left are up again once the network is back.
            // Its last plate, already on its way to the dashboard, goes on.
            setupOverlay?.hide()
            setupCarried = true
            refreshOffline()
        } else if (setupShowing && setupOverlay?.model?.step != SetupFlow.DONE) {
            Log.i(TAG, "Setup complete; loading the dashboard")
            if (touchScreen) prefs.armCornerHint() // shows once Done has faded and the dashboard is drawn
            glassworks.settleDeviceSteps(this)
            glassworks.setupHotspot?.cancel() // setup is over: its hotspot too (#197)
            hotspotAsked = false
            wifiSetupUnlocked = false
            val shards = glassworks.setupShards(this)
            // One restart for all of it: a shard that still downloads doesn't hold the dashboard up, nor is it worth a
            // restart of its own to come. The dashboard tells what became of it ([DashboardNotes]).
            val restart = glassworks.restartAfterSetup || (shards?.needsRestart == true && !shards.busy)
            setup().finish(restart = if (restart) ::restartIntoDashboard else null) { if (!restart) loadDashboardIfNeeded() }
        }
        // Too late for a welcome: set up without this screen, or before this start and behind the settings PIN.
        if (welcomeDue && (d.step == SetupFlow.DONE || wifiSetupLocked())) { welcomeDue = false; WelcomeSeen.seen(this); setupOverlay?.noWelcome(); loadingOverlay.release() }
        if (setupShowing || d.step == SetupFlow.DONE) setupCarried = false
        syncSetupScreenStay()
        syncImprovInline()
    }

    /** The panel's Home Assistant answers on the dashboard's own connection, whatever Android says of a network. */
    private fun homeAnswers() = FrontendUrls.sameOrigin(page?.homeAnswering, prefs.haBase)

    /** This process goes on with the end of setup, after the restart that end needed. */
    private var openingAfterRestart: SetupPrefs.Opening? = null
    /** The latest connecting screen to put up before setup leaves, if the page still needs cover. */
    private var behindPlate: LoadingOverlay.State.Connecting? = null
    private var restartingFromPlate = false

    /** Setup is over, and something it changed only a start applies: the next process opens the dashboard. */
    private fun restartIntoDashboard() {
        glassworks.restartAfterSetup = false // only now: setup may come back first (Wi-Fi went), and end again
        // A download it cuts off is taken up again by the next start ([ShardsInSetup.start]).
        SetupPrefs(this).markOpening(SetupLight.now, glassworks.setupShards(this)?.added ?: 0, setupOverlay?.opens)
        restartingFromPlate = true
        runtime.restarts.ask(soon = true)
    }

    /** How the dashboard under the setup screen is doing, for the plate that unfolds into it. */
    private fun dashboardState(): SetupOverlay.PageState = when {
        loadingOverlay.isShowing && (loadingOverlay.state is LoadingOverlay.State.Offline || loadingOverlay.state is LoadingOverlay.State.Unreachable) -> SetupOverlay.PageState.STUCK
        pageShown && !loadingOverlay.isShowing -> SetupOverlay.PageState.READY
        else -> SetupOverlay.PageState.LOADING
    }

    /**
     * While the setup screen is up, Improv lives in its Wi-Fi step and the overlay window stays
     * hidden, also while "Choose network" has Wi-Fi settings on top (the full-screen overlay would
     * cover the network list); the inline prompt is there again when the user comes back.
     */
    private fun improvInline(): Boolean =
        setupShowing && !isFinishing && !isDestroyed

    /** The setup screen appeared or went away: Improv's overlay hides or comes back accordingly. */
    private fun syncImprovInline() {
        val now = improvInline()
        if (now == lastImprovInline) return
        lastImprovInline = now
        ImprovController.refreshUi()
    }

    /** Every step a preview can show: all the panes' steps, as if every pane were on. */
    private fun previewFlow() = SetupFlow.ids(setupPanes.isNotEmpty(), paneSteps.map { it.id }, previewOwnSteps())

    /** The device's own steps, without the shards' where there is none to add ([SetupOverlay] leaves it out too). */
    private fun previewOwnSteps() = deviceSteps.map { it.id }.filter { it != ShardsStep.ID || glassworks.setupShards(this)?.offers?.isNotEmpty() == true }

    private fun setupModel(d: dev.glassworks.setup.SetupDecision, step: String, done: Set<String>, preview: Boolean) =
        SetupOverlay.Model(
            step = step,
            done = done,
            improv = d.improv,
            installer = ImprovController.installerWifi,
            wifi = wifiStatus.snapshot(),
            haUrl = prefs.haBase,
            haSource = if (prefs.isAutoUrl) prefs.haUrlSource else "",
            panelIp = dev.glassworks.platform.PanelAddress.now(this),
            signedIn = HaAuth.signedIn,
            signinMoved = !preview && HaAuth.movedAway,
            signinChosen = !preview && homeChosenSinceSignin(),
            preview = preview,
            networks = if (preview) null else networksHere.seen,
            androidWifi = wifiSettingsWay() == WifiSettingsWay.DEVICE,
            homes = glassworks.discovery?.homes.orEmpty(),
            // An address that somebody set, here, in Settings or in Kiln, is their answer too.
            homeMayChange = homeMayChange,
            homeChosen = prefs.haUrlChosen || prefs.haUrlSource == HaDiscovery.SOURCE_MANUAL || !prefs.isAutoUrl,
            hotspot = if (preview) null else hotspotCard(),
            haChecking = d.haChecking,
            signinChecking = d.signinChecking,
            phone = if (preview) null else SetupSignals.phone,
            signinCode = if (preview) "" else SetupSignals.code,
            signinTip = !preview && HaAuth.firstSignIn,
            adding = !preview && SetupSignals.invitation?.notice is dev.glassworks.auth.PanelApproval.Notice.Working,
            differentEntry = if (preview) null else SetupSignals.differentEntry(setupWindow),
            leftHome = if (!preview && asksAboutLeftHome()) prefs.leftHome else null,
            helped = SetupChannelServer.inUse,
            closable = !preview && step == SetupFlow.WIFI && !wifiJoinInFlight() && canLeaveWifiSetup(),
            account = if (preview) dev.glassworks.auth.PanelAccountCoordinator.UiState.Offer(false, null) else dev.glassworks.auth.PanelAccountCoordinator.state,
        )

    // ---- setup: the panel's own Wi-Fi (#197)

    /** The person asked for the setup hotspot on this screen: Android's permission comes into the card now. */
    private var hotspotAsked = false

    /** Android was asked for the hotspot's permission in this run: tells "not asked yet" from "won't ask again". */
    private var hotspotPermissionAsked = false

    private fun hotspotPermission(): HotspotPermission.Step =
        HotspotPermission.step(Platform, { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }, hotspotPermissionAsked) {
            shouldShowRequestPermissionRationale(it)
        }

    private fun hotspotCard(): HotspotStep.Card? {
        val h = glassworks.setupHotspot ?: return null
        val view = h.view
        val needsPermission = hotspotAsked ||
            (view as? SetupHotspot.View.Off)?.error == HotspotFailure.NO_PERMISSION
        val permission = if (needsPermission) hotspotPermission() else HotspotPermission.Step.Ready
        val url = HotspotAddress.now(this)?.let { "http://$it:${dev.glassworks.auth.OAuth.SIGNIN_PORT}${LanSetup.PAGE}" }
        return HotspotStep.card(view, permission, url, asked = hotspotAsked)
    }

    private fun onHotspotAction(a: HotspotStep.Action) {
        if (setupPreview) return // the preview never changes state
        val h = glassworks.setupHotspot ?: return
        if (a != HotspotStep.Action.STOP && wifiSetupLocked()) return showSettings()
        when (a) {
            HotspotStep.Action.OPEN, HotspotStep.Action.RETRY -> {
                hotspotAsked = true
                if (hotspotPermission() == HotspotPermission.Step.Ready) h.ask()
            }
            HotspotStep.Action.ALLOW -> (hotspotPermission() as? HotspotPermission.Step.Explain)?.let {
                hotspotPermissionAsked = true
                requestPermissions(HotspotPermission.request(it.permission), REQ_HOTSPOT)
            }
            HotspotStep.Action.STOP -> { hotspotAsked = false; h.cancel() }
            HotspotStep.Action.WIFI_SETTINGS -> openWifiSettings()
        }
        refreshSetup()
    }

    /** The networks around the panel, for the setup screen's own list. */
    private val networksHere by lazy {
        NetworksHere(
            can = { ImprovController.joinsHere },
            off = { dev.glassworks.platform.WifiRadio.switchedOff(this) },
            scan = { done -> ImprovController.scanFromInstaller { done(it.map(WifiNetwork::of)) } },
            clock = SystemClock::elapsedRealtime,
            onChange = { if (!isFinishing && !isDestroyed) refreshSetup() },
        )
    }

    /** A network picked on the setup screen. [password] goes to Android and nowhere else. */
    private fun onJoinNetwork(ssid: String, password: String) {
        if (setupPreview) return
        if (wifiSetupLocked()) return showSettings()
        if (!ImprovController.connectFromInstaller(ssid, password, ImprovDone.Via.PANEL)) Log.w(TAG, "Setup: the panel's Wi-Fi isn't ready yet")
        refreshSetup()
    }

    /** After setup: (re)load the dashboard unless it is already showing. */
    private fun loadDashboardIfNeeded() {
        val cur = currentUrl
        val onDashboard = cur != null && FrontendUrls.sameOrigin(cur, prefs.haBase) &&
            !FrontendUrls.isAuthorizePage(cur, prefs.haBase)
        // (just signed in: the auth listener already started the load)
        val justLoaded = SystemClock.elapsedRealtime() - dashboardLoadAt < 5_000
        if (!onDashboard && !justLoaded) loadDashboard()
    }

    /**
     * `--ez show_setup true [--es setup_step <id>]` (a core step, wifi|signin|ha|panes|done, a pane's step such as `radio`,
     * a device step such as `silent_updates`, or `welcome`: the scene before them), `--ez show_signin true` (= signin).
     */
    private fun applySetupPreview(intent: Intent) {
        val asked = intent.getStringExtra("setup_step")
        val step = SetupFlow.parse(asked, setupPanes.isNotEmpty(), paneSteps.map { it.id }, previewOwnSteps(), account = true)
        if (asked == WELCOME && intent.getBooleanExtra("welcome_measure", false)) {
            // What each level costs on this panel, in the log and out of sight (tools/perf/welcome.py). Changes nothing.
            WelcomeGlass(this).measure(WelcomeShow.Layout.about(root.width / dp(), root.height / dp()), root.width, root.height)
            return
        }
        if (asked == WELCOME && intent.getBooleanExtra("show_setup", true)) {
            setupOverlay?.hide() // from its start, also when it's up
            setup().welcome(only = WelcomeLevel.entries.firstOrNull { it.name == intent.getStringExtra("welcome_level") }, until = intent.getFloatExtra("welcome_until", Float.MAX_VALUE),
                untilGone = intent.getFloatExtra("welcome_gone", Float.MAX_VALUE))
            startSetupPreview(SetupFlow.WIFI)
            return
        }
        if (asked == MOVES && intent.getBooleanExtra("show_setup", true)) {
            // One of setup's moves, played once so that its frames can be counted (tools/perf/setup_moves.py). Changes nothing.
            if (!setupPreview) startSetupPreview(SetupFlow.SIGNIN)
            val can = intent.getStringExtra("moves_can")?.let { SetupMove.named(it) } ?: SetupMove.ALL
            if (!setup().measure(intent.getStringExtra("moves_play").orEmpty(), can, intent.getFloatExtra("moves_level", 1f), intent.getIntExtra("moves_ms", 1_700).toLong(), intent.getStringExtra("moves_layer"))) Log.e(TAG, "moves_play: no such move")
            return
        }
        if (asked != null && step == null) Log.e(TAG, "setup_step '$asked' is not a step: ${previewFlow()}")
        when {
            intent.getBooleanExtra("show_signin", false) -> startSetupPreview(SetupFlow.SIGNIN)
            intent.hasExtra("show_setup") && !intent.getBooleanExtra("show_setup", false) -> closeSetupPreview()
            intent.getBooleanExtra("show_setup", false) || step != null -> startSetupPreview(step)
        }
    }

    private fun dp() = resources.displayMetrics.density

    private fun startSetupPreview(step: String?) {
        Log.i(TAG, "Setup screen preview (step ${step ?: "live"})")
        setupPreview = true
        setupPreviewStep = step
        refreshSetup()
    }

    private fun closeSetupPreview() {
        if (!setupPreview) return
        setupPreview = false
        setupPreviewStep = null
        setupOverlay?.hide()
        refreshSetup() // shows the real screen again if the panel isn't set up
    }

    /**
     * The fallback when the page never says it's drawn: hide the connecting screen 15 s after the page
     * loaded, or up to 45 s when Home Assistant's frontend said it is still loading (a cold load on the
     * S1), so its white launch screen doesn't show early.
     */
    private val hideLoading: Runnable = object : Runnable {
        override fun run() {
            if (deniedShown) return
            val waited = SystemClock.uptimeMillis() - pageStoppedAt
            if (frontendLoading && waited < LAUNCH_FALLBACK_MS) handler.postDelayed(this, LAUNCH_FALLBACK_MS - waited)
            else {
                page?.post(JSONObject().put("type", "revealLaunch"))
                // Home Assistant's sign-in page is no page to keep, as in onPageReady.
                nowShown(!FrontendUrls.isAuthorizePage(currentUrl, prefs.haBase))
                hideConnecting(if (frontendLoading) "fallback 45 s, the frontend still loading" else "fallback 15 s, no word from the page")
            }
        }
    }

    /** When the current page started loading, for the log. */
    private var pageStartedAt = 0L

    /** A page from a server has started loading (not only a new session's `about:blank`). */
    private var webPageStarted = false

    /** Hides the connecting screen, and says why in the log (one line per reason, for panel runs). */
    private fun hideConnecting(reason: String) {
        if (deniedShown) return
        behindPlate = null
        glassworks.afterFirstFrame.reached("connecting screen hidden: $reason")
        hideLoadingBar(reason)
        dropHold(fade = true)
        if (openingAfterRestart != null) setupOverlay?.dashboardReady()
        if (!loadingOverlay.isShowing) return
        val since = if (pageStartedAt > 0) " (${SystemClock.uptimeMillis() - pageStartedAt} ms after the page started)" else ""
        Log.i(TAG, "Connecting screen hidden: $reason$since")
        loadingOverlay.hide()
    }

    /**
     * A page has been shown since the loading screen last covered the screen: a page that said it's drawn, or the
     * fallback showing it. A page change then keeps it on screen, with [loadingBar], instead of the full loading screen.
     * False at start, and again whenever the loading screen comes back ([showLoadingScreen]), the sign-in changes, or
     * the content process goes: then there is nothing worth keeping on screen.
     */
    private var pageShown = false

    /** The dashboard has been drawn at the address it has now: setup knows then that nobody has to sign in for it. */
    private var drawnSinceMoved = false

    /** The page on screen is one to keep, or (its sign-in page) isn't. */
    private fun nowShown(keep: Boolean) {
        runtime.dashboardLoading = false
        pageShown = keep
        if (keep && !drawnSinceMoved) { drawnSinceMoved = true; handler.post { refreshSetup() } }
    }

    /** The full loading screen in [s], over everything the page shows: the next page change shows it too. */
    private fun showLoadingScreen(s: LoadingOverlay.State) {
        runtime.dashboardLoading = true
        pageShown = false
        hideLoadingBar(null)
        // Keep the boot artwork out of the normal handoff. Failures and retries still update a visible screen.
        behindPlate = if (openingAfterRestart != null && setupShowing && !loadingOverlay.isShowing &&
            s is LoadingOverlay.State.Connecting) s else null
        if (behindPlate == null) loadingOverlay.show(s)
        dropHold(fade = false) // under the screen now
    }

    /** Which picture request is current: an answer to an older one is dropped. */
    private var holdAsked = 0
    /** A picture of the page is asked for and hasn't come yet. */
    private var holdWaiting = false
    /** A page change is holding (or asking for) a picture: from [holdPage] until the change ends ([dropHold]). */
    private var holdActive = false
    /** The page change the picture is for, for the connecting screen if it doesn't come. */
    private var holdUrl = ""

    /** No picture in time: this page change gets the connecting screen, never a blank page. */
    private val holdTimeout = Runnable {
        if (!holdWaiting) return@Runnable
        Log.i(TAG, "No picture of the page within $HOLD_CAPTURE_MS ms: connecting screen for this page change")
        showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, prefs.shownHost(holdUrl)))
    }

    /**
     * A browser engine's page change over a page on screen: the old page stays in view until the new document paints
     * its first screen, so a picture of it taken now ([dev.glassworks.engine.Page.capture]) holds it on screen until the
     * new page is ready. No picture within [HOLD_CAPTURE_MS] (or none at all) means the connecting screen instead.
     */
    private fun holdPage(url: String) {
        val p = page ?: return
        // A redirect of the change under way keeps its picture: a second one would be of the new document.
        if (holdActive) return
        // A change while the last one's picture fades out: that picture is of the page before the one now ready.
        pageHold.hide(fade = false)
        holdActive = true
        val asked = ++holdAsked
        holdWaiting = true
        holdUrl = url
        val since = SystemClock.uptimeMillis()
        handler.postDelayed(holdTimeout, HOLD_CAPTURE_MS)
        dev.glassworks.engine.PageCapture.capture(p) { b ->
            if (asked != holdAsked || !holdWaiting || isDestroyed) { b?.recycle(); return@capture }
            holdWaiting = false
            handler.removeCallbacks(holdTimeout)
            if (b == null) {
                Log.i(TAG, "No picture of the page: connecting screen for this page change")
                showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, prefs.shownHost(holdUrl)))
            } else {
                Log.i(TAG, "Page held on screen (picture in ${SystemClock.uptimeMillis() - since} ms)")
                pageHold.show(b)
            }
        }
    }

    /** The held picture goes (and any request for one is forgotten): faded into the ready page, or at once. */
    private fun dropHold(fade: Boolean) {
        holdAsked++
        holdWaiting = false
        holdActive = false
        handler.removeCallbacks(holdTimeout)
        pageHold.hide(fade)
    }

    /** [showLoadingBar] is waiting its [LOADING_BAR_DELAY_MS]. */
    private var loadingBarDue = false

    /** The loading bar, [LOADING_BAR_DELAY_MS] after a page change started: one ready by then shows nothing. */
    private val showLoadingBar = Runnable {
        // One sign of loading at a time: due until the page's own has gone, then shown if the page is still loading.
        if (page?.showsLoading == true && !isDestroyed && !loadingOverlay.isShowing) {
            if (loadingBar.isShowing) loadingBar.hide()
            return@Runnable waitWithLoadingBar()
        }
        loadingBarDue = false
        if (isDestroyed || loadingOverlay.isShowing) return@Runnable
        if (!loadingBar.isShowing) {
            Log.i(TAG, "Loading bar shown (${SystemClock.uptimeMillis() - pageStartedAt} ms after the page started)")
            loadingBar.show()
        }
        // The page's own sign can come up under it, before any page starts (Vitro opening one of Home Assistant's).
        lookAgainAtLoadingBar()
    }

    private fun waitWithLoadingBar() {
        loadingBarDue = true
        lookAgainAtLoadingBar()
    }

    private fun lookAgainAtLoadingBar() {
        handler.removeCallbacks(showLoadingBar)
        handler.postDelayed(showLoadingBar, LOADING_BAR_DELAY_MS)
    }

    private fun hideLoadingBar(reason: String?) {
        handler.removeCallbacks(showLoadingBar)
        loadingBarDue = false
        if (!loadingBar.isShowing) return
        if (reason != null) Log.i(TAG, "Loading bar hidden: $reason")
        loadingBar.hide()
    }

    /** Home Assistant's launch screen is up on this page (content.js "launch"), and no "ready" yet. */
    private var frontendLoading = false
    /** When the fallback was last armed (first paint or page stop). */
    private var pageStoppedAt = 0L

    /** The host the dashboard loads from, for the connecting screen ("" before one is known). */
    private fun dashboardHost(): String = prefs.shownHost(currentUrl ?: prefs.url)

    private fun hasNetwork(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        return cm.activeNetwork != null
    }

    /** The loading screen shows the no-network text (OfflineText) for a failed load. */
    private var offlineShown = false

    /** A failed load without a network: "Connecting to Wi-Fi…" while a join is underway or expected. */
    private fun showOffline() {
        val t = OfflineText.decide(
            offlineFacts(), ImprovController.BOOT_GRACE_MS, input, offlineHint(),
            locked = wifiSetupLocked(),
        )
        offlineShown = true
        showLoadingScreen(
            if (t.connecting) LoadingOverlay.State.Connecting(t.title, t.detail, host = false)
            else LoadingOverlay.State.Offline(t.title, t.detail, t.action),
        )
    }

    /** Where the way on is Bluetooth, and it didn't start: only this screen can say so, and what else there is. */
    private fun offlineHint(): String {
        val why = ImprovController.setupFacts.startError
        if (why == null || wifiSettingsWay() != WifiSettingsWay.SEND) return OfflineText.SETUP_HINT
        return OfflineText.noBluetooth(why, SettingsMenu.deviceSettingsTitle(glassworks.frame))
    }

    private fun wifiSettingsWay() = WifiSettingsWay.of(glassworks.frame.wifiSettingsForget, prefs.wifiSeen || prefs.haSeen, hasNetwork())

    /** Every setup tick while the no-network text is up: network back -> load now; else keep the text current. */
    private fun refreshOffline() {
        if (deniedShown || !offlineShown || (!loadingOverlay.isShowing && behindPlate == null)) return
        if (hasNetwork()) {
            offlineShown = false
            handler.removeCallbacks(retryLoad)
            loadDashboard()
        } else {
            showOffline()
        }
    }

    @Suppress("DEPRECATION")
    private fun offlineFacts(): OfflineText.Facts {
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val now = SystemClock.elapsedRealtime()
        // Android 10 lists saved networks only to a device owner (and needs location): an empty list from
        // anyone else means "can't tell", not "none".
        val saved = runCatching { wm?.configuredNetworks }.getOrNull()?.let { list ->
            when {
                list.isNotEmpty() -> true
                isDeviceOwner() -> false
                else -> null
            }
        }
        val supplicant = runCatching { wm?.connectionInfo?.supplicantState?.name }.getOrNull()
        val detailed = runCatching { cm?.getNetworkInfo(android.net.ConnectivityManager.TYPE_WIFI)?.detailedState?.name }.getOrNull()
        // A failed read is "can't tell", never "off" (#448: a Mirror with Wi-Fi on said "Wi-Fi is off").
        val wifiState = runCatching { wm?.wifiState }
        val wifiRead = wifiState.exceptionOrNull()?.toString() ?: "state ${wifiState.getOrNull()}"
        if (wifiRead != lastWifiRead) {
            lastWifiRead = wifiRead
            Log.i(TAG, "Offline: Wi-Fi $wifiRead")
        }
        return OfflineText.Facts(
            wifiEnabled = OfflineText.wifiEnabled(wifiState.getOrNull()),
            savedNetwork = saved,
            joining = OfflineText.joining(supplicant, detailed),
            wasOnlineBefore = prefs.wifiSeen || prefs.haSeen,
            offlineForMs = if (offlineSince == 0L) 0L else now - offlineSince,
        )
    }

    /** The last Wi-Fi read [offlineFacts] logged: a line when it changes, not every tick. */
    private var lastWifiRead: String? = null

    private fun isDeviceOwner(): Boolean = runCatching {
        getSystemService(android.app.admin.DevicePolicyManager::class.java)?.isDeviceOwnerApp(packageName) == true
    }.getOrDefault(false)

    private fun openWifiSettings() {
        if (wifiSetupLocked()) return showSettings()
        when (wifiSettingsWay()) {
            WifiSettingsWay.DEVICE -> {}
            WifiSettingsWay.MENU -> return showSettings()
            WifiSettingsWay.SEND -> {
                onImprovAction(WifiStep.Action.START)
                // Not started: the screen says so itself ([offlineHint]), and a toast that offers Bluetooth would be wrong.
                if (ImprovController.setupFacts.startError != null) return refreshOffline()
                return panelMessage(T("panel.wifi_settings_forget"))
            }
        }
        for (i in glassworks.frame.wifiSettingsIntents()) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open ${i.action}: $e")
            }
        }
        panelMessage(T("panel.no_wifi_settings"))
    }

    // ---- setup: Improv inline (Wi-Fi step)

    private fun onImprovAction(a: WifiStep.Action) {
        if (setupPreview) return // the preview never changes state
        if (a != WifiStep.Action.NOT_NOW && a != WifiStep.Action.STOP && wifiSetupLocked()) return showSettings()
        when (a) {
            WifiStep.Action.ALLOW -> ImprovController.authorize("button on the setup screen", byUser = true)
            WifiStep.Action.NOT_NOW -> ImprovController.refuse("dismissed on panel")
            WifiStep.Action.STOP -> ImprovController.refuse("stopped on panel")
            WifiStep.Action.START, WifiStep.Action.RETRY -> startImprovFromSetup()
        }
        refreshSetup()
    }

    /** Starts BLE Wi-Fi setup from a tap: asks Android 12+ for Nearby Devices first when missing. */
    private fun startImprovFromSetup() {
        val missing = improvBluetoothPermissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty() || !touchScreen) return ImprovController.startFromSetup()
        askAndroid(missing) { why ->
            // Where there's no such page, it starts all the same, and the screen says that Bluetooth didn't.
            if (!wifiSetupLocked() && (why == null || why == PermissionAnswer.NOT_SHOWN && !PermissionTap.openAppSettings(this))) ImprovController.startFromSetup()
            refreshSetup()
        }
    }

    private val taps by lazy { PermissionTap(this, REQ_TAP) }
    override fun askAndroid(permissions: List<String>, done: (PermissionAnswer?) -> Unit) = taps.ask(permissions, done)

    private fun onSkipHaSetup() {
        if (setupPreview) { closeSetupPreview(); return }
        Log.i(TAG, "Setup: adding to Home Assistant skipped")
        prefs.haSetupSkipped = true
        addRequested = false
        refreshSetup()
    }

    private fun onUsePanelLogin() {
        setupHidForLogin = setupShowing && !setupPreview
        if (setupPreview) closeSetupPreview()
        usePanelLogin = true
        setupOverlay?.hide()
        if (deniedShown || HaAuth.accessDenied != null) {
            leaveDenied()
            offlineShown = false
            pageAuth.loginPage()?.let { login ->
                if (!HaAuth.movedAway) beginAccountSwitch()
                showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, dashboardHost()))
                page?.load(login)
            }
        } else if (!HaAuth.signedIn) {
            // HA's login page for the panel's own sign-in, also when the page still has a session of its own: that session
            // isn't the panel's sign-in, and the next start would ask again (#633).
            pageAuth.loginPage()?.let { page?.load(it) }
        }
        refreshSetup()
    }

    private fun onManualHaUrl(raw: String) {
        val screen = setupOverlay ?: return
        if (setupPreview) return screen.manualResult(T("panel.find.preview"))
        val d = glassworks.discovery ?: return screen.manualResult(T("panel.find.starting"))
        d.type(raw) { how, url, why ->
            handler.post {
                if (isFinishing || isDestroyed) return@post
                screen.manualResult(when (how) {
                    HaDiscovery.Typed.FOUND -> null
                    HaDiscovery.Typed.NOT_SAVED -> T("panel.find.not_saved")
                    // A name in .local is only for an Android that can look it up.
                    HaDiscovery.Typed.NOT_THERE -> if (why == NoHome.NAME && dev.glassworks.pocket.setup.TypedAddress.run { candidates(raw).firstOrNull()?.let(::localName) == true } && !Platform.resolvesLocalNames) T("panel.find.no_local_names") else (why ?: NoHome.SILENT).text
                    HaDiscovery.Typed.NOT_ONE -> T("panel.find.not_one")
                })
                if (url != null) { insteadOfTheSetOne(url); onHaFound() }
            }
        }
    }

    /** Setup, before the first sign-in: another home than the address that was set. Whoever picked or typed it there means that one. */
    private fun insteadOfTheSetOne(url: String) {
        if (homeMayChange && !prefs.wouldUse(url)) prefs.setUrlSetting(KioskPrefs.AUTO, homeMoves().changed(prefs.baseOf(KioskPrefs.AUTO)))
    }

    /** Somebody chose or typed the address the panel has now, and it isn't known to be the sign-in's own Home Assistant at a new one. */
    private fun homeChosenSinceSignin(): Boolean {
        val typed = if (prefs.isAutoUrl) prefs.haUrlSource == HaDiscovery.SOURCE_MANUAL else prefs.dashboardRoute !is LocalRoute.ByAddress
        return if (typed) HaAuth.signedInBase?.let(homeMoves()::since) != HomeMove.SAME else prefs.haUrlChosen && prefs.wouldUse(prefs.haUrl)
    }

    private fun homeMoves() = glassworks.discovery?.moves ?: HomeMoves(prefs)

    /** An address that was set stays behind the settings PIN, if there is one. */
    private val homeMayChange: Boolean get() = prefs.isAutoUrl || !glassworks.pinLock(this).isSet

    /** [then] gets null once the panel uses [home], and its code leads there; else why not. */
    private fun onPickHome(home: HaDiscovery.Found, then: (String?) -> Unit) {
        if (setupPreview) return then(null)
        // Moments after a start nobody looks yet. The home there is to pick then is the one the panel has.
        val d = glassworks.discovery ?: run {
            val saved = if (prefs.isAutoUrl) home.url == prefs.haUrl && prefs.setHaUrl(home.url, prefs.haUrlSource, prefs.haUrlId, chosen = true) else prefs.wouldUse(home.url)
            refreshSetup()
            return then(if (saved) null else T("panel.find.not_saved"))
        }
        d.use(home) { saved ->
            if (!saved) Log.w(TAG, "Setup: the home that was picked couldn't be saved")
            // After [onHaFound], which the same step has posted.
            handler.post {
                if (isFinishing || isDestroyed) return@post
                val another = saved && !prefs.wouldUse(home.url)
                if (another) { insteadOfTheSetOne(home.url); onHaFound() }
                refreshSetup()
                then(if (saved) null else T("panel.find.not_saved"))
            }
        }
    }

    /** Discovery (or manual entry) found Home Assistant. */
    private fun onHaFound() {
        val loads = prefs.loadsFoundAddress && glassworks.screen.testDashboard == null
        Log.i(TAG, "Home Assistant found (load dashboard: $loads)")
        if (loads && !engineHasAddress) moved()
        refreshSetup()
        if (loads) loadAtItsAddress()
    }

    /**
     * The dashboard has another address than the engine: as after the restart this used to take, setup's next look goes by a
     * page that hasn't loaded yet, and nothing of the last Home Assistant's sign-in counts.
     */
    private fun moved() {
        movedAt = SystemClock.elapsedRealtime()
        drawnSinceMoved = false
        SetupSignals.otherHome()
        if (setupShowing && !setupPreview) movedInSetup = true
        usePanelLogin = false
        signedOutHere = false
        setupHidForLogin = false
    }

    /** The engine has the dashboard's address: its host among the secure contexts, and its origin (#198). */
    private val engineHasAddress: Boolean
        get() = glassworks.engine.started.let { engineStartWanted() == KioskPrefs.engineStart(it?.secureHosts.orEmpty(), it?.dashboard) }

    /** The engine is taking on a new address: the dashboard loads once it has ([loadAtItsAddress]), and not before. */
    private var addressing = false

    /**
     * Loads the dashboard, where its address may be a new one. Its host must be a secure context (the microphone), which
     * the browser can learn while it runs; the page waits for that. The legacy engine holds every page to the origin it
     * started with (#198), so the app restarts, and on a panel with Vitro it still does.
     */
    private fun loadAtItsAddress() {
        val engine = runtime.engine
        if (engineHasAddress && !engine.addressOpen) return loadDashboard()
        if (engine.lockedDown || engine.drawing() != null) return restartAfterWelcome()
        if (!engineHasAddress) moved()
        addressing = true
        engine.readdress(this) { taken ->
            addressing = false
            when {
                isFinishing || isDestroyed -> if (!taken) runtime.restarts.ask() // by the one that took this one's place, or the next
                taken -> { leaveOldAddress(); loadDashboard() }
                else -> restartAfterWelcome()
            }
        }
    }

    /** Not in the middle of the welcome, which is over in moments: then in the next scene's place. */
    private fun restartAfterWelcome() {
        if (setupOverlay?.afterWelcome(::restartProcess) != true) restartProcess()
    }

    /**
     * This session showed another address, on screen now or as its dashboard before that: a new session for the new one, so
     * Back doesn't lead to it. It's empty until the page comes, which may never answer: the connecting screen covers it, as
     * after a crash.
     */
    private fun leaveOldAddress() {
        val seen = listOfNotNull(loadedFrom, currentUrl?.takeIf { it.startsWith("http") })
        if (seen.all { FrontendUrls.sameOrigin(it, prefs.url) }) return
        loadedFrom = null
        notDrawnAfterAll()
        pageShown = false
        dropHold(fade = false)
        page?.restart()
    }

    // ---- intents (see app/README.md):
    //   --es url <url>          set + persist the dashboard URL
    //   --es mode pocket|panel  Glassworks Pocket (#1878, generic Android only) or the wall panel; restarts the process
    //   --es open <url>         navigate once, without persisting
    //   --ez test_hold true [--ei test_hold_s 1800] [--es test_dashboard http://127.0.0.1:<port>/… or a LAN IP]
    //                           a test's hold (ScreenPolicy.testHold), and its own dashboard while it lasts
    //   --ef zoom 1.25          CSS px ratio, 0.5 to 3 (0 = auto); restarts the process
    //   --es secure_hosts a,b   extra secure-context hosts; restarts the process
    //   --ez remote_debug true  Gecko remote debugging; restarts the process (ignored on the legacy engine, #29)
    //   --ez vitro true         Vitro, the native dashboard renderer (Home Assistant & dashboard); restarts the process, also on a
    //                           cold start when it changes the setting (the engine is picked when the runtime is made)
    //   --ez reload true        reload the page
    //   --ez restart true       restart the app process
    //   --es api_key <base64>   ESPHome API encryption key (32 bytes); --ez api_encryption true|false
    //   --ez show_setup true    preview the setup screen (--es setup_step wifi|ha|radio|signin|done); false closes it
    // (Wi-Fi, Home Assistant and radio from the web installer go over adb sockets instead:
    //  improv/ImprovSerialServer, setup/SetupChannelServer.)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (handedOver) { // tapped, or started by adb, meanwhile: that one counts
            setIntent(intent)
            return recreate()
        }
        screenExtras(intent, runtime.app::trustsExtras)
        takingIntent = true
        try { applyIntent(intent, fromNewIntent = true) } finally { takingIntent = false }
        if (intent.hasCategory(Intent.CATEGORY_HOME)) goHome()
    }

    private fun homeTarget(): String? {
        if (page == null || setupPreview || (setupShowing)) return null
        if (settingsShowing) return null
        return glassworks.screen.testDashboard ?: prefs.url.ifEmpty { null }
    }

    private fun startView(dashboard: String): String? = FrontendUrls.startView(page?.startOf(dashboard), firstDashboardView)

    private fun returnAfterIdle() {
        if (!prefs.returnToDashboardOnIdle || !pageShown || usePanelLogin || beforeNotificationPage != null || threadJoinOverlay.isShowing) return
        val dashboard = homeTarget() ?: return
        if (FrontendUrls.shouldReturnOnIdle(currentUrl, dashboard, startView(dashboard))) loadDashboard(home = true)
    }

    private fun goHome() {
        val dashboard = homeTarget() ?: return
        if (!pageAuth.switchingAccount && currentUrl?.let { FrontendUrls.onDashboard(it, dashboard, startView(dashboard)) } == true) return
        Log.i(TAG, "Home: back to the dashboard")
        loadDashboard(home = true)
    }

    /** Needs the power manager from screen.start(). A recreation mustn't replay an old off over a newer wake. */
    private fun applyScreenCommand(intent: Intent) {
        val command = intent.getStringExtra("screen") ?: return
        intent.removeExtra("screen")
        when (command) {
            "off" -> glassworks.screen.sleep(ScreenReason.INTENT)
            "on" -> glassworks.screen.wake(ScreenReason.INTENT)
        }
    }

    /** [queued]: a command of the app's own that waited for this activity. The one it was started with restarts nothing: it starts right now. */
    private fun applyIntent(intent: Intent?, fromNewIntent: Boolean, queued: Boolean = false) {
        intent ?: return
        var needsRestart = false
        var newUrl = false
        intent.getStringExtra("url")?.takeIf { it.isNotBlank() }?.let {
            prefs.setUrlSetting(it, homeMoves().changed(prefs.baseOf(it))) // a URL, or "auto"
            newUrl = fromNewIntent
        }
        intent.getStringExtra("mode")?.let { mode ->
            intent.removeExtra("mode")
            if (PocketMode.choose(this, runtime, pocket = mode == "pocket")) {
                // Posted: only an activity in front may start the app again, and a cold start isn't there yet. No
                // permission dialog on the way: it would take the front.
                permissions.hold()
                runtime.restarts.ask(soon = true, next = true)
                return
            }
        }
        if (fromNewIntent && intent.getStringExtra("ha_discovered") != null) onHaFound()
        if (intent.getBooleanExtra("open_settings", false)) {
            intent.removeExtra("open_settings")
            glassworks.frame.openSystemSettings(this)
        }
        // From the web installer: the panel's language (it recreates this activity if it changes).
        intent.getStringExtra("set_locale")?.let { tag ->
            intent.removeExtra("set_locale")
            SystemLocale.set(tag)
        }
        if (fromNewIntent) applySetupPreview(intent)
        if (intent.hasExtra("zoom")) {
            val zoom = intent.getFloatExtra("zoom", 0f)
            if (zoom == prefs.zoom) {
                // It's that already: several of the same can come while the app is on its way to restart for the first.
            } else if (KioskPrefs.zoomFits(zoom)) {
                prefs.zoom = zoom
                needsRestart = true
            } else {
                Log.w(TAG, "zoom not taken: $zoom isn't 0 or from ${KioskPrefs.ZOOM.start} to ${KioskPrefs.ZOOM.endInclusive}")
            }
        }
        // The app picks its engine when its runtime is made, before this runs even on a cold start: a change to Vitro
        // restarts then too, so the extra takes effect at once, as it did when Vitro read it at the first page.
        var engineChoiceChanged = false
        if (intent.hasExtra("vitro")) {
            val on = intent.getBooleanExtra("vitro", false)
            engineChoiceChanged = on != prefs.vitroEnabled
            prefs.vitroEnabled = on
            needsRestart = true
        }
        intent.getStringExtra("secure_hosts")?.let {
            prefs.extraSecureHosts = it
            needsRestart = true
        }
        if (intent.hasExtra("remote_debug")) {
            if (runtime.engine.lockedDown) {
                Log.i(TAG, "remote_debug ignored: the legacy engine is frozen and loads only Home Assistant, so it stays off")
            } else {
                prefs.setRemoteDebugging(intent.getBooleanExtra("remote_debug", false))
                needsRestart = true
            }
        }
        if (intent.hasExtra("hide_header") || intent.hasExtra("hide_sidebar")) {
            if (intent.hasExtra("hide_header")) prefs.hideHeader = intent.getBooleanExtra("hide_header", true)
            if (intent.hasExtra("hide_sidebar")) prefs.hideSidebar = intent.getBooleanExtra("hide_sidebar", true)
            pushConfig()
        }
        intent.getStringExtra("screen_mode")?.let { prefs.screenMode = it }
        intent.getStringExtra("screen_rotation")?.let { raw ->
            ScreenRotation.parse(raw)?.let { r ->
                prefs.screenRotation = r
                if (fromNewIntent) applyOrientation()
            }
        }
        if (intent.hasExtra("idle_off_sec")) prefs.idleOffSec = intent.getIntExtra("idle_off_sec", 120)
        if (intent.hasExtra("presence_range_m")) {
            prefs.presenceRangeM = intent.getFloatExtra("presence_range_m", 0f)
            glassworks.screen.applyPresenceRange()
        }
        // The panes' extras (their on/off, then their own settings): their definitions.
        if (panes.intentExtras().applyFrom(intent)) needsRestart = true
        applyApiKeyExtras(
            prefs, intent.getStringExtra("api_key"),
            if (intent.hasExtra("api_encryption")) intent.getBooleanExtra("api_encryption", false) else null,
        )?.let { Log.w(TAG, it) }
        if (intent.hasExtra("auto_brightness")) {
            prefs.autoBrightness = intent.getBooleanExtra("auto_brightness", true)
            glassworks.screen.refreshBrightness()
        }
        if (fromNewIntent) applyScreenCommand(intent)
        // Read before the hold takes it: applyTestHoldExtra removes the extra from the intent.
        val holdAsked = intent.getBooleanExtra(dev.glassworks.screen.ScreenPolicy.TEST_HOLD_EXTRA, false)
        glassworks.screen.applyTestHoldExtra(this, intent)
        if (holdAsked) {
            // Clarity reads which engine draws the page and the display setting it puts back after a Vitro run (perfrun.py).
            Log.i(TAG, "test hold engine: ${runtime.engine.name.ifEmpty { "unknown" }}; vitro setting ${if (prefs.vitroEnabled) "on" else "off"}")
        }
        if (intent.getBooleanExtra("remove_admin", false)) {
            intent.removeExtra("remove_admin") // not again when the activity is recreated: the admin may be back by then
            glassworks.screen.removeAdmin(this)
        }
        if (fromNewIntent && intent.getBooleanExtra(PanelLaunch.RESTART_SOON, false)) return runtime.restarts.ask(soon = true)
        // The kiosk settings menu: the notification, or `--ez kiosk_settings true` (also from a cold start).
        if (SettingsMenu.requested { k -> if (intent.hasExtra(k)) intent.getBooleanExtra(k, false) else null }) {
            intent.removeExtra(SettingsMenu.EXTRA)
            intent.removeExtra(SettingsMenu.LEGACY_EXTRA) // not again when the activity is recreated
            handler.post { if (!isFinishing && !isDestroyed && ::root.isInitialized) showSettings() }
        }
        if (engineChoiceChanged || (fromNewIntent || queued) && (needsRestart || intent.getBooleanExtra("restart", false))) {
            if (!queued) {
                restartProcess()
            } else {
                // Only an activity in front may start the app again: after this one is, with no permission dialog on the way.
                permissions.hold()
                runtime.restarts.ask(next = true)
            }
            return
        }
        if (newUrl) {
            loadAtItsAddress()
            if (prefs.url.isEmpty()) glassworks.discovery?.findAgain() // "auto", long after the start's own look
        }
        if (fromNewIntent && intent.getBooleanExtra("reload", false)) {
            pageAuth.redirectGuard.onDashboardLoad()
            page?.reload()
        }
        // One-off navigation that does NOT change the saved dashboard URL.
        if (fromNewIntent) intent.getStringExtra("open")?.takeIf { it.isNotBlank() }?.let(::openOnce)
    }

    /**
     * `--es open <url>`: a URL as it is, or a path on Home Assistant (`/history`, query and fragment kept) on the origin
     * the dashboard loads from: the test hold's while it has one, else the saved dashboard's as the panel reaches it
     * ([KioskPrefs.url]). The legacy engine's lockdown started with that same origin ([engineStartWanted]).
     */
    private fun openOnce(ref: String) {
        val base = glassworks.screen.testDashboard ?: prefs.url
        val url = FrontendUrls.resolve(ref, base)
        if (url == null) {
            Log.w(TAG, "open: not a URL, nor a path on a known Home Assistant; nothing opens")
            return
        }
        awaitingDashboardView = false
        page?.load(url)
    }

    private fun applyOrientation() {
        val autoRotate = ScreenHardware.canAutoRotate(glassworks.frame, this)
        val wanted = screenOrientation(glassworks.frame.orientation, prefs.screenRotation, autoRotate)
        if (requestedOrientation != wanted) requestedOrientation = wanted
    }

    // ---- immersive full screen

    /** Only for the activity that takes this one's place right away. What was typed goes into no saved state: Android keeps that outside the app. */
    @Deprecated("Deprecated in Java")
    override fun onRetainNonConfigurationInstance(): Any? = if (setupShowing) {
        openingAfterRestart ?: setupOverlay?.typed()
    } else null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (handedOver) return
        outState.putInt(STATE_PID, android.os.Process.myPid())
        // Wi-Fi setup opened past the PIN too: the next activity has it locked, and SetupState hides it there.
        outState.putBoolean(STATE_SETUP_UP, setupCarried || (setupShowing && !setupPreview))
        outState.putBoolean(STATE_RESTARTED_IN_SETUP, movedInSetup)
        outState.putBoolean(STATE_WELCOMING, setupOverlay?.welcoming == true && !setupPreview)
        outState.putLong(STATE_MOVED_AT, movedAt)
    }

    private val idlePrefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (resumed && (key == null || key.startsWith(KioskPrefs.SCREENSAVER))) extensionLayer?.bindIdle(prefs)
    }

    /** Resumed, and the window has yet to hear about the focus. */
    private var focusDue = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (handedOver) return
        focusDue = false
        if (hasFocus) window.hideBars() else extensionLayer?.dismiss()
    }

    override fun onResume() {
        super.onResume()
        if (handedOver) return
        val returning = stopped
        stopped = false
        resumed = true
        focusDue = !hasWindowFocus()
        // The menu left open before a sleep closes now, not at its next tick (a PIN locks it).
        settingsOverlay?.takeIf { it.isShowing }?.refresh()
        checkWifiSetupIdle(instant = true)
        extensionLayer?.let {
            prefs.registerListener(idlePrefs)
            it.bindIdle(prefs)
        }
        glassworks.screen.pageInFront()
        if (returning || !deniedShown) HaAuth.lookAgain()
        if (deniedShown) {
            if (returning) probeDenied() else scheduleDeniedRetry()
        }
        VitroSentinel.checkStable() // a start that slept past Vitro's crash window is a stable one
        window.hideBars()
        requestRuntimePermissions() // at start, and what was turned on while another screen was in front
        glassworks.updates?.recheckSilent() // back from Android's settings: Home Assistant's Silent updates follows (#666)
    }

    override fun onPause() {
        if (handedOver) return super.onPause()
        resumed = false
        glassworks.screen.darkenPage()
        extensionLayer?.let {
            prefs.unregisterListener(idlePrefs)
            it.pause()
        }
        super.onPause()
    }

    // ---- hidden settings gesture (doesn't consume the touch)

    private val screenPicture by lazy {
        dev.glassworks.manage.ScreenPicture(window, root, page = { page }, blackout = { blackout.cover() ?: darkPage.cover() }, private = ::ownPrivate)
    }

    /** What proves someone stands at the panel is on screen: its menu, setup, a QR code. Never in a picture of it. */
    private fun showsPrivate() = ownPrivate() || dev.glassworks.engine.ShowsPrivate.on(root)

    /** The panel's own screens for the person in front of it. */
    private fun ownPrivate() =
        // Home Assistant's login page, where someone types their name and password: setup's, or after a sign-out.
        (usePanelLogin && !HaAuth.signedIn) || pageAuth.switchingAccount || FrontendUrls.isAuthorizePage(currentUrl, prefs.haBase) ||
            // On screen, not only open: each of them fades out after it's closed, and shows all it had until then.
            setupOverlay?.isShown == true || settingsOverlay?.isShown == true || threadJoinOverlay.isShown

    /** The screen for the Manage page ([dev.glassworks.manage.PanelScreen]). */
    private val pictureOfThis: (Int, (dev.glassworks.manage.PanelScreen.Shot) -> Unit) -> Unit = { maxSide, done ->
        screenPicture.take(maxSide, asleep = !screenLit(), front = resumed, done = done)
    }

    /** A browser's touches ([dev.glassworks.manage.ManageRemote]), on this activity's layers. */
    private val remoteTouch by lazy { dev.glassworks.manage.RemoteTouch(root, refused = { refusesRemote() }) }

    private val remoteHands = object : dev.glassworks.manage.AppScreen.Hands {
        override fun release() = remoteTouch.release()

        override fun touch(gesture: dev.glassworks.manage.ManageRemote.Gesture, done: (String?) -> Unit) {
            // On the screensaver a touch only wakes, as a finger's does ([idleTouch]).
            if (extensionLayer?.screensaverShowing == true || glassworks.screen.dimmed) { glassworks.screen.userActivity(ScreenReason.REMOTE_CONTROL); return done(null) }
            if (refusesRemote() == null) glassworks.screen.userActivity(ScreenReason.REMOTE_CONTROL)
            remoteTouch.play(gesture, done)
        }

        override fun press(key: dev.glassworks.manage.PanelScreen.Key, done: (String?) -> Unit) {
            if (key == dev.glassworks.manage.PanelScreen.Key.WAKE) { glassworks.screen.wake(ScreenReason.REMOTE_CONTROL); return done(null) }
            if (key == dev.glassworks.manage.PanelScreen.Key.BACK && resumed && !hasWindowFocus() && !showsPrivate()) {
                // A list or a dialog of a card's own is in front, in a window no touch here reaches: Back closes it, as at the panel.
                return dev.glassworks.platform.AppWindows.back(window.decorView) { closed -> done(if (closed) null else manageText("manage.remote.covered")) }
            }
            refusesRemote(key)?.let { return done(it) }
            glassworks.screen.userActivity(ScreenReason.REMOTE_CONTROL)
            if (key == dev.glassworks.manage.PanelScreen.Key.BACK) onBackPressed() else goHome()
            done(null)
        }
    }

    /** Why a browser's touch or [key] does nothing now, or null: the panel's own screens are for the person in front of it. */
    private fun refusesRemote(key: dev.glassworks.manage.PanelScreen.Key? = null): String? = dev.glassworks.manage.RemoteView(
        inControl = runtime.panelScreen.inControl, ownPrivate = ownPrivate(), pagePrivate = dev.glassworks.engine.ShowsPrivate.on(root),
        lit = screenLit(), front = resumed && hasWindowFocus(),
    ).refuses(key)

    private fun screenLit() = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive && !glassworks.screen.blackout

    /** The keys held down that brought back the dashboard, each a device and its code: theirs until they're released. */
    private val wakeKeys = HashSet<Pair<Int, Int>>()

    /**
     * A key wakes a screen that is dimmed or sleeps with its backlight off, or one of a keyboard the page under the photos, and its repeats/release do nothing else
     * (ScreenPolicy.blackout). On a keyboard any other press counts as use, as a touch does (#4190); a panel's own buttons don't.
     * What would move about the page under the photos or press something there brings it back too, a remote's keys as well (#3985).
     */
    private fun wakesByKey(event: android.view.KeyEvent): Boolean {
        val down = event.action == android.view.KeyEvent.ACTION_DOWN
        val key = event.deviceId to event.keyCode
        if (glassworks.screen.blackout || glassworks.screen.dimmed) {
            if (down) {
                wakeKeys += key
                glassworks.screen.wake(ScreenReason.KEY)
            }
            return true
        }
        // Pressed anew, though its release never came here: a dialog back with the light can have taken it.
        if (down && event.repeatCount == 0) wakeKeys -= key
        if (key in wakeKeys) {
            if (event.action == android.view.KeyEvent.ACTION_UP || event.isCanceled) wakeKeys -= key
            return true
        }
        val photos = extensionLayer?.screensaverShowing == true
        if (!event.isTyped() && !(photos && event.isPressOrMove())) return false
        glassworks.screen.userActivity()
        if (photos) wakeKeys += key
        return photos
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (handedOver) return super.dispatchKeyEvent(event)
        if (wifiSetupUnlocked) wifiSetupTouchedAt = SystemClock.elapsedRealtime()
        if (wakesByKey(event)) return true
        if (topLayer.takesKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /** Every touch and key that gets as far as the page. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!handedOver) resetSwitchIdle()
    }

    /** What has the whole screen over the dashboard now: a pane's layer, the screensaver or a shard's. Null for nothing. */
    private fun screenTaken(): Any? =
        overlays.mapNotNull { o -> o.view?.takeIf { (it as? CoversScreen)?.coversScreen == true } }.maxByOrNull { it.z }
            ?: extensionLayer?.let { if (it.screensaverShowing) "screensaver" else if (it.coversScreen) "shard" else null }

    /** What has only a part of the screen and can't wait: a small call, a notification's card. */
    private fun urgentShowing() = extensionLayer?.urgentShowing == true || overlays.any { (it.view as? IdleInterruption)?.interruptsIdle == true }

    /** What can be read, have the focus and hear a key while a layer has the screen to itself. */
    private val topLayer by lazy { TopLayer(root, { overlays }, { extensionLayer }, ::openMenu) }

    private fun openMenu(): View? = listOfNotNull(
        setupOverlay?.takeIf { it.isShowing }, settingsOverlay?.takeIf { it.isShowing }, threadJoinOverlay.takeIf { it.isShowing },
    ).maxByOrNull { it.z }

    private val secondTap by lazy { SecondTap(this, ::screenTaken) }

    private val idleTouch = IdleTouch(
        screensaverShowing = { extensionLayer?.screensaverShowing == true },
        takesOverIdle = { x, y ->
            overlays.any { (it.view as? IdleInterruption)?.takesTouchOverIdle(x, y) == true } || extensionLayer?.takesTapOverIdle(x, y) == true
        },
        consume = { extensionLayer?.consume(it) == true },
    )

    /** [blackout] hears of every touch, whoever takes it: it waits for the end of the one that woke the panel. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (handedOver) return true // nothing here to touch, and nothing made that could hear of it
        // A browser's gesture doesn't come through here: this is a finger, and it wins. [behind] can end its touch while it's still down.
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                glassworks.screen.intercom.touched()
                remoteTouch.finger(down = true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> remoteTouch.finger(down = false)
        }
        return try { behind.touch(ev) { dispatchTouch(ev) } } finally { blackout.after(ev); darkPage.after(ev) }
    }

    /** This touch began on a dimmed screen: it brings the light back and does nothing else, as on a screen that is off. */
    private var touchUndims = false

    private fun dispatchTouch(ev: MotionEvent): Boolean {
        val second = secondTap.takes(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            touchUndims = glassworks.screen.dimmed
            if (touchUndims) glassworks.screen.wake(ScreenReason.TOUCH)
        }
        if (touchUndims) return true
        val route = idleTouch.route(ev)
        extensionLayer?.touched(ev, dashboard = route == IdleTouch.Route.NORMAL)
        if (route == IdleTouch.Route.WAKE) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) glassworks.screen.userActivity()
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (wifiSetupUnlocked) wifiSetupTouchedAt = SystemClock.elapsedRealtime()
            if (pageShown) awaitingDashboardView = false
            // Over the screensaver the screen stays on, but the idle count goes on: resetting it would dismiss the screensaver.
            if (route == IdleTouch.Route.OVER_IDLE) glassworks.screen.keepAwakeQuietly() else glassworks.screen.userActivity()
            val corner = SettingsMenu.CORNER_DP * resources.displayMetrics.density
            if (ev.x < corner && ev.y < corner) {
                val now = SystemClock.uptimeMillis()
                if (cornerTaps == 0 || now - firstCornerTapAt > SettingsMenu.CORNER_WINDOW_MS) {
                    cornerTaps = 0
                    firstCornerTapAt = now
                }
                cornerTaps++
                if (cornerHintAdded) cornerHint.tapped(cornerTaps)
                if (cornerTaps >= SettingsMenu.CORNER_TAPS) {
                    cornerTaps = 0
                    cornerHintDone() // the gesture is known now, whether or not the hint ever showed
                    showSettings()
                }
            } else {
                cornerTaps = 0
                if (cornerHintAdded) cornerHint.tapped(0)
            }
        }
        return second || super.dispatchTouchEvent(ev)
    }

    /** The touch in a dialog woke a screen that was dimmed, or slept with its backlight off, whose black lies under the dialog. */
    private var dialogTouchWoke = false

    /** As [dispatchTouchEvent] and [blackout] have it for the page. */
    override fun takesDialogTouch(ev: MotionEvent): Boolean {
        val down = ev.actionMasked == MotionEvent.ACTION_DOWN
        val woke = extensionLayer?.consume(ev.actionMasked) == true
        if (down) {
            glassworks.screen.intercom.touched()
            dialogTouchWoke = !woke && (glassworks.screen.blackout || glassworks.screen.dimmed)
            if (dialogTouchWoke) glassworks.screen.wake(ScreenReason.TOUCH) else glassworks.screen.userActivity()
        }
        return woke || dialogTouchWoke
    }

    override fun takesDialogKey(event: android.view.KeyEvent) = wakesByKey(event)
    override fun typed() {
        glassworks.screen.userActivity()
        resetSwitchIdle()
    }

    /**
     * The corner hint shows while it is armed (setup finished, never dismissed) and nothing covers the dashboard; it
     * steps aside while something does and comes back after. Every setup tick, so it follows those within 2 s, and at once
     * when a layer takes the whole screen ([layersChanged]).
     */
    private fun syncCornerHint() {
        // Setup's last plate has just opened into the dashboard: that has the screen to itself for a moment.
        val alone = CornerHint.waits(setupOverlay?.goneAt?.let { SystemClock.uptimeMillis() - it })
        handler.removeCallbacks(dashboardSeen)
        if (alone > 0L && !setupShowing) handler.postDelayed(dashboardSeen, alone)
        val taken = alone > 0L || setupShowing || loadingOverlay.isShowing || settingsShowing ||
            threadJoinOverlay.isShowing || offlineRelays.showing || glassworks.screen.testDashboard != null || screenTaken() != null
        val dialog = dialogOpen || webDialogOpen
        if (touchScreen) notes.sync(covered = taken || dialog || setupCarried || urgentShowing(), drawn = pageShown && !(usePanelLogin && !HaAuth.signedIn) && !FrontendUrls.isAuthorizePage(currentUrl, prefs.haBase))
        val armed = touchScreen && prefs.cornerHintArmed
        if (!armed && !cornerHintAdded) return
        val due = CornerHint.due(touch = touchScreen, armed = armed, covered = taken || notes.up || dialog) // the notes have the same place
        if (due && !cornerHintAdded) { root.addView(cornerHint, android.widget.FrameLayout.LayoutParams(-1, -1)); cornerHintAdded = true }
        if (due != cornerHint.isShowing) Log.i(TAG, "Corner hint: ${if (due) "shown" else "hidden"}")
        cornerHint.light = setupOverlay?.leftIn ?: SetupLight.BRAND
        cornerHint.show(due, softly = true)
    }

    private val dashboardSeen = Runnable { syncCornerHint() }

    private var cornerHintAdded = false

    /** The page has a dialog open: the corner hint and setup's notes lie over its name and its close button, and wait. */
    private var dialogOpen = false

    /** The same of Home Assistant's own page in a browser, until another page comes. */
    private var webDialogOpen = false
        set(v) { if (field != v) { field = v; syncCornerHint() } }

    private val notes by lazy {
        DashboardNotes(this, { root }, permissions, { glassworks.setupShards(this) }, glassworks.frame.wakeNeedsNotifications, ::restartProcess, ::syncCornerHint)
    }

    /**
     * Got it, or the gesture opened the menu: the hint goes for good. The menu opened another way (the notification)
     * only covers it for a while: the corner is still to be learned.
     */
    private fun cornerHintDone() {
        if (!touchScreen) return
        prefs.cornerHintDone()
        if (cornerHintAdded) cornerHint.show(false)
    }

    /** While the settings menu is open: its live views follow what they show (the radio's status, ...). */
    private val settingsTick = object : Runnable {
        override fun run() {
            val menu = settingsOverlay?.takeIf { it.isShowing } ?: return
            menu.refresh()
            handler.postDelayed(this, SETTINGS_TICK_MS)
        }
    }

    /** Built on first opening, in the slot directly below [threadJoinOverlay]. */
    private fun settings(): KioskSettingsOverlay = settingsOverlay ?: KioskSettingsOverlay(this).apply {
        onRestart = ::restartProcess
        changedSinceStart = { dev.glassworks.settings.AtStart.changed(prefs) }
        onAdd = { addRequested = true; refreshSetup() }
        lock = glassworks.pinLock(this@MainActivity)
        theme = { prefs.ownTheme }
        onShowingChanged = { showing ->
            if (showing) root.hideKeyboard()
            behind.settings = showing
            cover.settings = showing
            extensionLayer?.menuShowing(showing)
        }
    }.also { menu ->
        settingsOverlay = menu
        val before = root.indexOfChild(threadJoinOverlay)
        val lp = android.widget.FrameLayout.LayoutParams(-1, -1)
        if (before >= 0) root.addView(menu, before, lp) else root.addView(menu, lp)
    }

    /**
     * The kiosk settings menu (settings/KioskSettingsOverlay): 5 taps top-left, or the notification. The
     * core's sections and the panes', in the order every settings surface uses.
     */
    private fun showSettings() {
        if (!::root.isInitialized) return
        panelLanguage?.menuOpened()
        dev.glassworks.ui.Inter.warmSettings(applicationContext)
        // Warm the background blueprint check while the user reads Overview.
        blueprints.access()
        // Resolved once per opening: the model is made again on each refresh tick (#235 N4).
        deviceSettings = S1Settings.hasDeviceSettings(glassworks, this)
        toPocket = PocketMode.offer(this, ::useAsPocket)
        val menu = settings()
        menu.reload = ::settingsModel
        menu.overview = settingsOverview()
        menu.show(settingsModel())
        handler.removeCallbacks(settingsTick)
        handler.postDelayed(settingsTick, 500)
    }

    private fun settingsOverview() = HaAuth.manage?.let { m ->
        KioskSettingsOverlay.Overview(
            m::status, m.actions, m.log, m::onlyHere,
            address = { dev.glassworks.platform.PanelAddress.now(this)?.let { "$it:${dev.glassworks.auth.OAuth.SIGNIN_PORT}" } },
            statusFor = (m as? dev.glassworks.manage.AppManage)?.let { it::status },
        )
    }

    /**
     * The panel's language (docs/i18n.md): the Android one, read again here since a new one recreates the activity,
     * then the HA profile's, which [PanelLanguage] follows for the process. A change draws the open settings menu again
     * in it; the Manage page builds its sections at each request, so its next one is in it.
     */
    private fun startLanguage() {
        Language.refresh()
        Language.addListener(languageListener)
        if (panelLanguage != null) return
        panelLanguage = PanelLanguage(signedIn = { HaAuth.signedIn }, ask = HaAuth::askProfileLanguage, log = { Log.i(TAG, it) }).also { l ->
            // For the process, as the language: never removed.
            HaAuth.addListener(l::signedInChanged)
            l.start(glassworks.engine::watchLanguage)
        }
    }

    private val languageListener: () -> Unit = {
        handler.post {
            Log.i(TAG, "Language: ${Language.current}")
            extensionLayer?.languageChanged()
            settingsOverlay?.languageChanged()
            if (deniedShown) HaAuth.accessDenied?.let(::showAccessDenied)
        }
    }

    /** The frame has its own settings app, resolved when the menu opens ([showSettings]). */
    private var deviceSettings = false

    /** This may be Glassworks Pocket as well: looked up when the menu opens, too. */
    private var toPocket: PocketMode.Offer? = null

    /** "Use as Glassworks Pocket" was confirmed. */
    private fun useAsPocket(done: (String?) -> Unit) {
        if (!PocketMode.fromPanel(this, runtime)) return done(pocketText("pocket.notDone"))
        done(null)
        permissions.hold() // only an activity in front may start the app again
        runtime.restarts.ask(soon = true, next = true)
    }

    /** What the app starts with next. Starting over comes here, last of all: nothing is found or stored after it. */
    private fun nextStart(): Class<out Activity> {
        if (runtime.restarts.startsOver && FirstRun.mayStartOver(this)) PocketMode.startOver(this, runtime)
        return PocketMode.next(this, runtime)
    }

    /** Nothing is set up yet, so nobody has to confirm it. Asked again: a phone may have set the panel up meanwhile. */
    private fun startOverAsPocket() {
        if (setupPreview || permissions.asking) return
        if (!FirstRun.mayStartOver(this)) return refreshSetup()
        permissions.hold()
        runtime.restarts.ask(soon = true, startsOver = true, next = true)
    }

    // The settings tick rebuilds the model. Read the asset once, on first opening.
    private val settingsCommit by lazy { BuildCommit.read(this) }

    /** The menu's sections as they are now, the Manage page's too (#242): each pane's page reads its running pane (#212). */
    private fun settingsModel(): KioskSettingsOverlay.Model =
        S1Settings.model(glassworks, prefs, panes, deviceSettings, fullScreen = ::pushConfig, blueprints = { id -> blueprints.item(id, ::openBlueprintLink) },
            openWifiSetup = ::openWifiSetup, toPocket = toPocket, signedOut = ::hideSettings, context = this, commit = settingsCommit)

    /** The panes' Blueprints cards: the list, and what the panel's sign-in may do with them (checked off the main thread). */
    private val blueprintsLazy = lazy { PanelBlueprints.forPanel(this, glassworks, prefs) }
    private val blueprints by blueprintsLazy

    /**
     * A Blueprints card's button: Home Assistant's own page (its import dialog, filled in, or its blueprint
     * list) in the dashboard, in place, so Back comes back to the dashboard. The panel writes nothing to
     * Home Assistant; the person does, in Home Assistant's dialog.
     */
    private fun openBlueprintLink(url: String) {
        Log.i(TAG, "Blueprints: opening Home Assistant's page in the dashboard")
        if (FrontendUrls.sameOrigin(currentUrl, url)) page?.post(JSONObject().put("type", "navigate").put("url", url).put("replace", false))
        else page?.load(pageAuth.externalize(url))
    }

    /** Gecko prefs are read once per process, so restart the process to apply them, once nothing holds that back ([PendingRestart]). */
    private fun restartProcess() = runtime.restarts.ask()

    /** [PendingRestart]'s time has come, and this activity is the one that's there. */
    private val carryOutRestart: () -> Unit = {
        // The process dies without the engine shutting down: let it finish saving first (GeckoView's add-ons, #1890).
        // So does what the Manage page keeps in Home Assistant: nothing could end it once this process is gone.
        runtime.engine.beforeRestart { HaAuth.beforeRestart(::killAndRestart) }
    }

    /** A restart somebody may be waiting for stays away for minutes: they hear why, if this is what they look at. */
    private fun sayUpdateFirst() {
        if (resumed) android.widget.Toast.makeText(this, T("panel.restart.updateFirst"), android.widget.Toast.LENGTH_LONG).show()
    }

    /**
     * Has the app start again in a new process, then ends this one ([restartProcess]). On screen, [RestartActivity]
     * starts it: an alarm's start would be a background one, which Android 10+ allows only for the Home app or one
     * that may draw over other apps, so a generic app installed from the browser just closed (#1926). Off screen (a
     * restart from the Manage page with another app in front), that activity can't start either, so the alarm does,
     * where the app may.
     */
    private fun killAndRestart() {
        if (OpenDecoders.leaving || exitWhenCovered) return // asked again meanwhile
        VitroSentinel.restarting() // the app's own restart isn't a failed start: a start that stayed up clears its strikes
        // the setup screen comes back first in the new process, so the dashboard never shows in between
        prefs.markSetupUpAtRestart(setupShowing && !setupPreview && setupOverlay?.model?.step != SetupFlow.DONE)
        val main = nextStart()
        // Android pauses the activity in front before it hands it an intent, and resumes it after (#4995). Any other pause
        // stays with the alarm: something covers this one, and Android may refuse a start from there without a word.
        val inFront = resumed || (takingIntent && !stopped)
        val plate = if (restartingFromPlate && inFront && screenLit()) setupOverlay?.lastPlate() else null
        val onScreen = inFront && RestartActivity.start(this, main, restartingFromPlate, plate)
        Log.i(TAG, "restarting: ${if (onScreen) "reopened by RestartActivity" else "reopened by an alarm"}")
        // Let Android put the handoff window on screen before taking ours away. Its own bounded
        // wait still covers a process that never gets onStop.
        if (onScreen && restartingFromPlate) {
            exitWhenCovered = true
            // The plate covers the dashboard, so its videos can go meanwhile: RestartActivity gives all of this 3 s.
            OpenDecoders.releaseThen { if (stopped) endProcess() }
            handler.postDelayed(handoffLost, HANDOFF_LOST_MS)
            return
        }
        endProcess(atTheEnd = if (onScreen) ({}) else reopenByAlarm(main))
    }

    /**
     * Ends the process once its videos are gone, with [atTheEnd] as its last step. On screen, RestartActivity is on its way
     * already: the new process starts meanwhile, and it ends this one if this hangs.
     */
    private fun endProcess(atTheEnd: () -> Unit = {}) = OpenDecoders.releaseThen {
        atTheEnd()
        finishAffinity()
        RestartActivity.exit()
    }

    /**
     * An alarm opens [activity], where nothing of ours is on screen to do it. It's set by what this returns, as the process'
     * last step, so it can't come while this one still runs. Until then another one stands by, in case this process hangs or
     * crashes: RestartActivity, whose own process ends one that hangs before it opens the app. One takes the other's place.
     */
    private fun reopenByAlarm(activity: Class<out Activity>): () -> Unit {
        val alarms = getSystemService(ALARM_SERVICE) as AlarmManager
        fun setFor(inMs: Long, start: Intent) = PendingIntent.getActivity(
            this, 0, start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            Platform.backgroundStartOptions(),
        ).also { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + inMs, it) }
        val standby = setFor(5_000, RestartActivity.intent(this, activity, android.os.Process.myPid(), requestedOrientation))
        return {
            alarms.cancel(standby)
            setFor(600, PanelLaunch.intent(this, activity))
        }
    }

    private var exitWhenCovered = false

    /**
     * Still in front, long after RestartActivity would have ended this process: its window never came, or went again. The
     * restart goes on without it. Not by onResume, which Android also calls in a handoff that works, after an intent.
     */
    private val handoffLost = Runnable {
        if (!exitWhenCovered || stopped) return@Runnable
        Log.w(TAG, "restart: setup's last window was never covered, restarting without it")
        exitWhenCovered = false
        restartingFromPlate = false
        killAndRestart()
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        handler.removeCallbacks(deniedRetry)
        handler.removeCallbacks(handoffLost)
        if (exitWhenCovered) return endProcess()
        if (leavesCovered && !isChangingConfigurations) finish()
    }

    // ---- back: navigate back inside the page; never leave the kiosk

    /** The panes' layers Back can reach, the one on top first: none under the setup screen or the Thread join screen. */
    private fun backLayers(): List<PaneOverlay> {
        if (overlays.isEmpty()) return overlays // handed over at the start: nothing here was made
        val over = maxOf(if (setupShowing) setupOverlay?.z ?: 0f else 0f, if (threadJoinOverlay.isShowing) threadJoinOverlay.z else 0f)
        return overlays.asReversed().filter { (it.view?.z ?: 0f) >= over }.sortedByDescending { it.view?.z ?: 0f }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // The topmost layer only. Give pane layers and setup first refusal before the shard layer.
        if (settingsShowing && extensionLayer?.let { it.overMenu && it.back() } == true) return
        settingsOverlay?.takeIf { it.isShowing }?.let { it.back(); return }
        if (backLayers().any { it.back() }) return
        if (setupOverlay?.back() == true) return
        if (setupPreview) { closeSetupPreview(); return }
        if (::root.isInitialized && offlineRelays.back()) return // over Wi-Fi setup: back to it
        if (wifiSetupUnlocked && setupShowing) {
            if (!wifiJoinInFlight()) closeWifiSetup() // as its Close, which isn't there during a join
            return
        }
        if (setupShowing) return // no arrow, no way back: the page is under it
        if (pageAuth.switchingAccount && HaAuth.accessDenied != null) {
            cancelAccountSwitch()
            return
        }
        if (::root.isInitialized && !setupShowing && !threadJoinOverlay.isShowing && extensionLayer?.back() == true) return
        page?.goBack()
    }

    // ---- Android runtime permissions (mic/camera) for Gecko

    /**
     * What this activity's screen takes, read once as it's made: the setup screen may be built much later, and a keyboard
     * or a touchscreen plugged in meanwhile mustn't have it and the decisions about it disagree.
     */
    private var input = Input.TOUCH

    /** The screen takes a tap. */
    private val touchScreen get() = input == Input.TOUCH

    /** In front of the person: only then may Android's dialog show. */
    private var resumed = false

    /** What the panes and the app itself need of Android, and when it's asked for. */
    private val permissions by lazy {
        StartupPermissions(this, REQ_STARTUP, { touchScreen }, { glassworks.paneDefinitions(this) },
            own = { listOfNotNull(Platform.notificationPermission) + runtime.extensions?.permissions().orEmpty() })
    }

    /** In front, and not over setup. */
    private fun requestRuntimePermissions() {
        if (!setupShowing && !setupCarried && setupOverlay?.welcoming != true) permissions.askPlain()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // A new grant can add a foreground type (microphone on Android 14+): KioskService takes it on start.
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            KioskService.start(this)
            runtime.extensions?.permissionGranted()
        }
        if (requestCode == REQ_HOTSPOT) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED } && !wifiSetupLocked()) glassworks.setupHotspot?.ask()
            refreshSetup()
        }
        if (requestCode == REQ_TAP) {
            taps.result(permissions, grantResults)
            refreshSetup() // also an answer to the activity before this one
        }
        if (requestCode == REQ_STARTUP) this.permissions.result(permissions, grantResults)
        if (requestCode == REQ_GECKO) {
            val cb = pendingAndroidPermission
            pendingAndroidPermission = null
            cb?.invoke(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
        }
    }

    // ---- what the page reports (dev.glassworks.engine)

    private val pageHost = object : PageHost {
        override fun onTyped() = typed()
        override fun onDialog(open: Boolean) { dialogOpen = open; syncCornerHint() }
        private val assist get() = glassworks.runningPane("assist") as? AssistLauncher
        override val hasAssistPane: Boolean get() = assist != null
        override fun isAssistDevice(device: JSONObject): Boolean {
            val links = device.optJSONArray("connections") ?: return false
            val own = prefs.deviceMac.replace(":", "")
            if (own.length != 12) return false
            return (0 until links.length()).any {
                val link = links.optJSONArray(it)
                link?.optString(0) == "mac" && link.optString(1).replace(":", "").equals(own, ignoreCase = true)
            }
        }
        override fun onOwnDevice(name: String?, home: String) = prefs.heardNameInHome(name, home)

        override val assistMicMuted: Boolean
            get() = glassworks.paneFile(this@MainActivity, "assist").getBoolean(AssistLauncher.KEY_MIC_MUTED, false)

        override fun watchAssistMute(onMute: () -> Unit): () -> Unit {
            val prefs = glassworks.paneFile(this@MainActivity, "assist")
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == AssistLauncher.KEY_MIC_MUTED && assistMicMuted) onMute()
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            // SharedPreferences keeps a weak reference. The open page owns this subscription.
            return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }

        override fun closeAssistPrompt() { assist?.closeAssistPrompt() }

        override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
            if (!resumed || !glassworks.screen.screenOn || assistMicMuted) return super.acquireCameraMicrophone(ready)
            val pane = assist
            if (pane == null) {
                ready(AssistLauncher.canTalkWithoutPane(glassworks.paneDefinitions(this@MainActivity)))
                return {}
            }
            return AssistLauncher.acquireForCamera(
                acquire = { grant -> pane.acquireCameraMicrophone(revoked = { grant(false) }, ready = grant) },
                valid = { pane === assist && resumed && glassworks.screen.screenOn && !assistMicMuted },
                ready = ready,
            )
        }

        override fun openAssist(startListening: Boolean, typeInstead: () -> Unit): Boolean {
            if (!resumed) return false
            return assist?.openAssist(this@MainActivity, startListening, typeInstead) == true
        }

        // Home Assistant and the secure-context hosts, and a test's own dashboard's origin while it has one (#847).
        override fun trusts(url: String): Boolean =
            TrustedPages.trusts(url, HaAuth.signedInBase, prefs.secureHosts(), glassworks.screen.testDashboard)

        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) {
            val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) {
                answer(true)
            } else {
                pendingAndroidPermission?.invoke(false)
                pendingAndroidPermission = answer
                requestPermissions(missing.toTypedArray(), REQ_GECKO)
            }
        }

        // Not the end of the connecting screen: Home Assistant's first paint is its own white launch
        // screen. The page says when it's drawn ("ready", content.js); this only arms the fallback.
        override fun onFirstPaint() {
            OpeningTime.mark("paint")
            if (webPageStarted) glassworks.afterFirstFrame.reached("first paint")
            handler.post {
                if (deniedShown) return@post
                handler.removeCallbacks(hideLoading)
                pageStoppedAt = SystemClock.uptimeMillis()
                handler.postDelayed(hideLoading, READY_FALLBACK_MS)
            }
        }

        override fun onContentGone(killed: Boolean) {
            webDialogOpen = false
            notDrawnAfterAll()
            Log.e(TAG, "Content process ${if (killed) "killed" else "crashed"}; restarting session")
            handler.post {
                pageShown = false // a new session: the page is gone
                dropHold(fade = false)
                page?.restart()
                loadDashboard()
            }
        }

        override fun onBlocked(reason: String) {
            handler.post { stopWaiting("engine blocked") }
        }

        override fun onLocationChange(url: String?) {
            currentUrl = url
            extensionLayer?.locationChanged(url)
            clarityFrames.onLocation(url, glassworks.screen.testDashboard)
            // An unauthenticated HA frontend redirects to /auth/authorize: the setup screen covers it
            // with the QR code (unless the user asked for the panel's own login page).
            handler.post { refreshSetup() }
        }

        override fun redirect(url: String): String? = pageAuth.redirect(url)

        override fun onPageStart(url: String) {
            webDialogOpen = false
            if (deniedShown) return
            runtime.dashboardLoading = true
            notDrawnAfterAll()
            handler.removeCallbacks(retryLoad)
            handler.removeCallbacks(hideLoading)
            frontendLoading = false
            pageStartedAt = SystemClock.uptimeMillis()
            offlineShown = false
            // Not a new session's empty first page: its paint and stop aren't the dashboard's (afterFirstFrame).
            if (url.startsWith("http")) webPageStarted = true
            if (url.startsWith("http") && !(pageAuth.redirectGuard.loopBroken && FrontendUrls.isAuthorizePage(url, prefs.haBase))) {
                if (pageShown && !loadingOverlay.isShowing) {
                    // A page change over a page on screen: keep it, as a browser does, with the bar if it takes a moment.
                    // A browser's next document paints its own first screen before it's ready: hold a picture of this one.
                    if (page?.keepsPageThroughLoad == false) holdPage(url)
                    if (page?.showsLoading == true && loadingBar.isShowing) loadingBar.hide()
                    // A burst of starts keeps the first one's delay, and a bar already up stays up.
                    if (!loadingOverlay.isShowing && !loadingBar.isShowing && !loadingBarDue) {
                        waitWithLoadingBar()
                    }
                } else {
                    showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, prefs.shownHost(url)))
                }
            }
        }

        override fun onDashboardConnection(connected: Boolean) = offlineRelays.dashboardConnection(connected)

        override fun onPageStop(success: Boolean) {
            if (deniedShown) return
            if (webPageStarted) glassworks.afterFirstFrame.reached(if (success) "page loaded" else "page failed")
            if (success) {
                offlineRelays.pageLoaded()
                // In case the page never says it's ready (no web extension, a frontend that fails).
                handler.removeCallbacks(hideLoading)
                pageStoppedAt = SystemClock.uptimeMillis()
                handler.postDelayed(hideLoading, READY_FALLBACK_MS)
            } else {
                notDrawnAfterAll()
                if (hasNetwork()) {
                    offlineShown = false
                    showLoadingScreen(LoadingOverlay.State.Unreachable(dashboardHost(), SystemClock.elapsedRealtime() + RETRY_MS,
                        other = glassworks.discovery?.other?.let { prefs.mayOffer(it.url) } == true))
                    offlineRelays.pageFailed()
                    if (prefs.loadsFoundAddress) glassworks.discovery?.findAgain() // DHCP may have moved Home Assistant (#449)
                } else {
                    showOffline() // "Connecting to Wi-Fi…" after a reboot, the setup hint when there's nothing to wait for
                }
                // HA restarting / Wi-Fi not up yet after boot: keep retrying.
                handler.removeCallbacks(retryLoad)
                handler.postDelayed(retryLoad, RETRY_MS)
            }
        }

        // ---- page <-> app messaging (assets/extension/content.js)

        override fun onConnect(port: PagePort) = pageMessages.onConnect(port)

        override fun onPortMessage(port: PagePort, message: JSONObject) = pageMessages.onMessage(message, port)
    }

    /** What the page's sign-in and messages need from this activity ([PageAuth], [PageMessages]). */
    private val pageAround = object : PageAuth.Host, PageMessages.Host {
        override fun post(block: () -> Unit) { handler.post(block) }
        override val alive get() = !isDestroyed
        override fun stopWaiting(reason: String) = this@MainActivity.stopWaiting(reason)

        override fun signInFinishing(url: String) =
            showLoadingScreen(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, prefs.shownHost(url)))

        // The Sign-in step comes back over the new login page.
        override fun signInFailed(loginPage: String?) {
            // The switch ended meanwhile: "Not allowed" again in place of [signInFinishing]'s words, and no login page under it.
            if (deniedShown) return HaAuth.accessDenied?.let(::showAccessDenied) ?: Unit
            usePanelLogin = false
            if (pageAuth.switchingAccount) return if (loginPage != null) page?.load(loginPage) ?: Unit else cancelAccountSwitch()
            loginPage?.let { page?.load(it) }
            refreshSetup()
        }

        override fun state() = stateJson()
        override fun config() = configJson()
        override val keepsPageStorage get() = runtime.engine.keepsPageStorage

        override fun launching() {
            frontendLoading = true
            Log.i(TAG, "Home Assistant's launch screen is up: waiting for it to go")
        }

        override fun ready(why: String, settleMs: Long, signInPage: Boolean) = onPageReady(why, settleMs, signInPage)
        override fun dialog(open: Boolean) { webDialogOpen = open }
    }

    /** The page won't say that it's drawn: the connecting screen goes now, for [reason]. */
    private fun stopWaiting(reason: String) {
        if (deniedShown) return
        frontendLoading = false
        handler.removeCallbacks(hideLoading)
        hideConnecting(reason)
    }

    private fun configJson() = JSONObject()
        .put("hideHeader", prefs.hideHeader)
        .put("hideSidebar", prefs.hideSidebar)
        // content.js reads HA's localStorage only when asked: Vitro's islands need the copy, nothing else does.
        .put("pageStorage", runtime.engine.keepsPageStorage)
        .put("watchConnection", true) // the page says when its connection comes and goes ([Page.homeAnswering])

    private fun stateJson() = JSONObject()
        .put("presence", glassworks.screen.near)
        .put("proximityRaw", glassworks.screen.proximityRaw.let { if (it.isNaN()) JSONObject.NULL else it.toDouble() })
        .put("lux", glassworks.screen.lux.let { if (it.isNaN()) JSONObject.NULL else it.toDouble() })
        .put("screenOn", glassworks.screen.screenOn)
        .put("voice", glassworks.voiceState)

    private fun pushConfig() {
        page?.post(JSONObject().put("type", "config").put("config", configJson()))
    }

    private fun pushState() {
        page?.post(JSONObject().put("type", "state").put("state", stateJson()))
    }

    /** What [onPageReady] still has to do for the page that said so; gone with that page ([notDrawnAfterAll]). */
    private var pageDrawn: Runnable? = null

    /** The page that said it's drawn failed, went, or starts over before that ran: the screen for what comes next stays. */
    private fun notDrawnAfterAll() {
        pageDrawn?.let(handler::removeCallbacks)
        pageDrawn = null
    }

    /** The page is drawn ([PageMessages.Host.ready]): the connecting screen cross-fades into it, once its frame shows. */
    private fun onPageReady(why: String, settleMs: Long, signInPage: Boolean) {
        if (deniedShown) return
        OpeningTime.mark("ready")
        // Home Assistant's sign-in page is no page to keep: the dashboard after it gets the full loading screen.
        val shown = !signInPage
        if (awaitingDashboardView && shown) {
            awaitingDashboardView = false
            firstDashboardView = currentUrl
        }
        val drawn = Runnable {
            pageDrawn = null
            if (deniedShown) return@Runnable
            frontendLoading = false
            handler.removeCallbacks(hideLoading)
            nowShown(shown)
            OpeningTime.mark("settled")
            hideConnecting("ready, ${why.ifEmpty { "page" }}")
            // Vitro's dashboard is drawn, or a page it handed to the web engine: this start got going.
            VitroSentinel.pageDrawn()
        }
        notDrawnAfterAll()
        pageDrawn = drawn
        if (settleMs > 0L) handler.postDelayed(drawn, settleMs.coerceAtMost(SETTLE_MAX_MS)) else handler.post(drawn)
    }

    private val screenKeepOn: (Boolean) -> Unit = { on ->
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private val screenBrightness: (Float) -> Unit = { b ->
        window.attributes = window.attributes.apply {
            screenBrightness = if (b < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else b
        }
    }
    private val screenStateChanged: () -> Unit = {
        pushState()
        val wasScreenOn = lastScreenOn
        lastScreenOn = glassworks.screen.screenOn
        if (!wasScreenOn && lastScreenOn && deniedShown) {
            HaAuth.lookAgain()
            probeDenied()
        }
        if (!glassworks.screen.screenOn) {
            settingsOverlay?.screenOff()
            if (wifiSetupUnlocked && wifiSetupPinLocked()) closeWifiSetup(instant = true)
            cancelAccountSwitch()
        }
        setupOverlay?.screenChanged(glassworks.screen.screenOn)
        overlays.forEach { it.screenChanged() }
    }
    private val screenTestDashboard: (String?) -> Unit = { onTestDashboard() }
    private val screenIdleTimeout: () -> Unit = ::returnAfterIdle
    private val screenBlackout: (Boolean) -> Unit = { on -> if (on) root.hideKeyboard(); blackout.show(on, root) }

    override fun onDestroy() {
        SetupSignals.screen(setupWindow, ApprovalStep.END)
        if (handedOver) return super.onDestroy()
        HaAuth.removeListener(authListener)
        HaAuth.removeDeniedListener(deniedListener)
        endAccountSwitch()
        unwatchDeniedNetwork()
        permissions.unwatch()
        Language.removeListener(languageListener)
        extensionLayer?.detach()
        if (::root.isInitialized) offlineRelays.destroy()
        overlays.forEach { it.destroy() }
        HaAuth.threadJoin.removeListener(threadJoinListener)
        SetupSignals.removeListener(setupSignalListener)
        wifiStatus.observe(null)
        if (ImprovController.inlineHost === improvHost) {
            lastImprovInline = false
            ImprovController.inlineHost = null // the overlay takes over if Improv is still running
            // Its unlocked Wi-Fi setup goes with it: neither the overlay nor the next activity offers it without the PIN.
            if (wifiSetupUnlocked && wifiSetupPinLocked()) { wifiSetupUnlocked = false; holdWifiSetupLock() }
        }
        // Only clear screen callbacks and holds if a recreated activity hasn't already claimed them.
        if (glassworks.screen.onKeepScreenOn === screenKeepOn) glassworks.screen.onKeepScreenOn = null
        if (glassworks.screen.onBrightness === screenBrightness) glassworks.screen.onBrightness = null
        val ownsScreen = glassworks.screen.onStateChanged === screenStateChanged
        if (ownsScreen) glassworks.screen.onStateChanged = null
        if (glassworks.screen.onTestDashboard === screenTestDashboard) glassworks.screen.onTestDashboard = null
        if (glassworks.screen.onIdleTimeout === screenIdleTimeout) glassworks.screen.onIdleTimeout = null
        if (glassworks.screen.onBlackout === screenBlackout) glassworks.screen.onBlackout = null
        if (ownsScreen) {
            glassworks.screen.stayOn(ScreenReason.NOT_READY, false)
            glassworks.screen.stayReadable(ScreenReason.SETUP_NO_TOUCH, false)
            glassworks.screen.stayOn(ScreenReason.SETUP_HOTSPOT, false)
        }
        if (blueprintsLazy.isInitialized()) blueprintsLazy.value.close()
        // Only this activity's own: a recreated one may have given its already.
        if (glassworks.commandSink === commandSink) glassworks.commandSink = null
        runtime.restarts.leave(carryOutRestart)
        if (glassworks.screen.onDarkPage === showDarkPage) glassworks.screen.onDarkPage = null
        if (runtime.panelScreen.picture == pictureOfThis) runtime.panelScreen.picture = null
        if (runtime.panelScreen.hands === remoteHands) runtime.panelScreen.hands = null
        clarityFrames.release()
        handler.removeCallbacksAndMessages(null)
        // The page's session goes with this activity: a recreate (Kiln's set_locale, a font scale change) opens its own,
        // and a session left open would keep the destroyed activity and its view alive.
        page?.close()
        page = null
        super.onDestroy()
    }

    companion object {
        /** RestartActivity ends this process 3 s after its own start, which takes a slow panel a few seconds. */
        private const val HANDOFF_LOST_MS = 8_000L

        /** The process's [PanelLanguage], made by the first activity ([startLanguage]). Main thread. */
        private var panelLanguage: PanelLanguage? = null

        /**
         * Drops [intent]'s extras unless [trusted] (AppParts.trustsExtras), so an entry point other apps can use
         * changes no setting (#23). Returns whether it dropped any. Public for tests.
         */
        fun screenExtras(intent: Intent, trusted: (Intent) -> Boolean): Boolean {
            if (intent.extras == null || trusted(intent)) return false
            Log.w("Glassworks", "ignored the extras of a start through ${intent.component?.shortClassName}: settings change only through adb")
            intent.replaceExtras(null as Bundle?)
            return true
        }

        /**
         * The activity's requested orientation for a frame's ([dev.glassworks.frame.Frame.orientation]). Public for tests.
         * [Orientation.PORTRAIT_FIXED] is plain `PORTRAIT`: AOSP 6.0.1's `PhoneWindowManager` gives it the display's
         * portrait rotation whatever auto-rotate says (only a rotation lock on the other portrait overrides it). On a
         * landscape panel (the Mirror's 1920x1080) that is rotation 3, the Mirror's upright, unless the image sets
         * `config_reverseDefaultRotation`; then it is 1 and this would be `REVERSE_PORTRAIT` (#686, needs the Mirror's proof).
         */
        fun screenOrientation(orientation: Orientation): Int = when (orientation) {
            Orientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            Orientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            Orientation.ANY -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            Orientation.PORTRAIT_FIXED -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        /** The activity's requested orientation when [rotation] overrides the frame's [orientation]. Public for tests. */
        fun screenOrientation(orientation: Orientation, rotation: ScreenRotation, autoRotate: Boolean = true): Int =
            rotation.effective(autoRotate).activityOrientation ?: screenOrientation(orientation)

        /** Onboarding/dashboard background (#0a0b0f), also used to cover the page until first paint. */
        private const val BACKGROUND = 0xFF0A0B0F.toInt()
        private const val TAG = "Glassworks"
        private const val REQ_STARTUP = 1
        private const val REQ_GECKO = 2
        private const val REQ_HOTSPOT = 3
        private const val REQ_TAP = 4
        private const val RETRY_MS = 10_000L
        /** The most a page may ask for between its "ready" and its frame on the glass (content.js asks 150 ms). */
        private const val SETTLE_MAX_MS = 1_000L
        /** The connecting screen waits this long after the page loaded for the page to say it's drawn. Public for tests. */
        const val READY_FALLBACK_MS = 15_000L
        /** ... and this long while Home Assistant's frontend says it is still loading. Public for tests. */
        const val LAUNCH_FALLBACK_MS = 45_000L
        /**
         * A page change over a page on screen shows the loading bar only once it has taken this long, so a page ready
         * at once (Vitro's switch to another view of the dashboard on screen) shows nothing at all. Public for tests.
         */
        const val LOADING_BAR_DELAY_MS = 180L
        /** How long a browser engine's picture of the page may take before a page change gets the connecting screen. Public for tests. */
        const val HOLD_CAPTURE_MS = 100L
        private const val SETUP_TICK_MS = 2_000L

        private const val SETTINGS_TICK_MS = 2_000L
        /** Abandoned account switch returns to "Not allowed" after this long without touch or typing (#4789). */
        internal const val SWITCH_IDLE_MS = 3 * 60_000L
        /** `--es setup_step welcome`. */
        private const val WELCOME = "welcome"
        /** `--es setup_step moves`. */
        private const val MOVES = "moves"

        private const val STATE_SETUP_UP = "dev.glassworks.setup_up"
        private const val STATE_RESTARTED_IN_SETUP = "dev.glassworks.restarted_in_setup"
        private const val STATE_WELCOMING = "dev.glassworks.welcoming"
        private const val STATE_MOVED_AT = "dev.glassworks.moved_at"
        private const val STATE_PID = "dev.glassworks.pid"
    }
}
