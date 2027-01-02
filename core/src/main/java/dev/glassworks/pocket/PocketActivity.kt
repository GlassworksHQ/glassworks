/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.LayerDrawable
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.Toast
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.OpenDecoders
import dev.glassworks.PanelLaunch
import dev.glassworks.RestartActivity
import dev.glassworks.VitroSentinel
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.AuthRead
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.discovery.HaService
import dev.glassworks.engine.CssPx
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageCapture
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.TrustedPages
import dev.glassworks.glassworksRuntime
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.BuildCommit
import dev.glassworks.platform.Platform
import dev.glassworks.i18n.Language
import dev.glassworks.page.PageAuth
import dev.glassworks.page.PageMessages
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.settings.CoreSettings
import dev.glassworks.setup.LoadingBar
import dev.glassworks.setup.PageHold
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.OverlayLook
import org.json.JSONObject
import java.lang.ref.WeakReference
import kotlin.system.exitProcess

private val T = Catalog("pocket")

/**
 * Glassworks Pocket's one screen (#1878): the Home Assistant dashboard in an ordinary Android app ([PocketMode]). It
 * shares the page, its sign-in ([PageAuth]) and its messages ([PageMessages]) with the wall panel's [MainActivity] and
 * nothing else. The screen policy, panes, shards, setup and the settings corner are a wall panel's.
 *
 * Home Assistant's own header and sidebar always show: with no kiosk around them, they're how someone gets around. The
 * sidebar also holds this app's settings ([PocketSettings]) and the way to the Home Assistant app ([HomeAssistantApp]).
 */
class PocketActivity : Activity() {

    private val runtime get() = glassworksRuntime
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: KioskPrefs
    private lateinit var root: FrameLayout
    private lateinit var loading: PocketLoading
    private lateinit var bar: LoadingBar
    private lateinit var menu: PocketMenu
    private var tip: PocketTip? = null
    private var page: Page? = null
    private var resumed = false

    /** The dashboard's outline, still there from the setup that just opened it, until its page has drawn. */
    private var curtain: View? = null
    private val barHeight get() = (LoadingBar.HEIGHT_DP * resources.displayMetrics.density).toInt().coerceAtLeast(2)
    private var pendingPicture: Runnable? = null
    private var held: View? = null

    /** Someone can see the app: only then does it load anything. */
    private var visible = false

    /** The app isn't in Pocket mode: this activity only opened the wall panel's ([onCreate]). */
    private var handedOver = false

    private val picker by lazy { HomePicker(this) }
    private val auth: PageAuth by lazy { PageAuth(prefs, around) }
    private val messages by lazy { PageMessages(this, prefs, auth, around) }

    /** The app's own updates; null in the Google Play build, which Play updates. */
    private val updates by lazy { PocketUpdatingFactory.of(this, runtime) }

    /** The sign-in changed: a new page, so that Back from the dashboard leaves the app and never reaches the login page. */
    private val authListener: (Boolean) -> Unit = { signedIn ->
        Log.i(TAG, "Pocket: ${if (signedIn) "signed in" else "signed out"}")
        val left = HaAuth.takeLeftHome() && !signedIn
        // Someone is done with that home: on to another one, if there is one to go to.
        val next = if (left) prefs.homes?.run { current?.let { signedInBeside(it.id) } } else null
        changeHome { next?.let { HaAuth.openHome(it.id) } }
    }

    /**
     * Closes the page, lets [change] pick another home, and opens the one that is open then, as this app starts: a page of
     * its own, or a new process if this one's engine isn't the home's.
     */
    private fun changeHome(change: () -> Unit) {
        dropHold()
        addressing = null // whatever waited to open goes with the last home
        arrived = null
        closedInUse = false
        swipe.stop()
        // Nothing the loading screen says of the last home is about the next one.
        deniedShown = false
        endAccountSwitch()
        handler.removeCallbacks(deniedRetry)
        failed = false
        unreached = false
        retryAt = 0
        currentUrl = null
        left = null
        asksHere = false
        loading.startOver()
        closeFinder()
        tip?.goAway()
        word?.goAway()
        closePage()
        val before = prefs.homes?.current?.id
        change()
        // Left without a sign-in, a home that was only just added goes again, whichever way someone left.
        if (before != null && before != prefs.homeId && prefs.homes?.get(before)?.used == false) HaAuth.removeHome(before)
        auth.redirectGuard.reset()
        showConnecting(prefs.url)
        if (otherEngine(runtime, prefs)) return restart()
        withItsAddresses { newPage(); open() }
    }

    /** The dashboard that's about to open needs an address the browser doesn't have as a safe one ([KioskPrefs.engineHosts]). */
    private fun lacksAddress(): Boolean {
        val homes = prefs.homes ?: return false
        val home = homes.current ?: return false
        val base = prefs.haBase ?: return false
        return HaAuth.signedIn && base.startsWith("http://") && HomeReach.allowed(this, homes, home, base) &&
            runtime.engine.started?.secureHosts?.containsAll(prefs.secureHosts() + home.host) == false
    }

    /**
     * [then] once the browser has the addresses of the homes there are now, one that was just added too, and none that went.
     * It learns them while it runs. Where it can't, the app starts again if the page needs them, in a new process.
     */
    private fun withItsAddresses(then: () -> Unit) {
        val turn = Any().also { addressing = it }
        val engine = runtime.engine
        // An unconfirmed update may already have added a host. Even an HTTPS dashboard must
        // wait for the browser to drop an old HTTP exception, or start with a fresh runtime.
        val mayRemoveHosts = if (engine.addressOpen) true else {
            val before = engine.started?.secureHosts?.toSet() ?: return then()
            val after = prefs.engineHosts().toSet()
            if (before == after) return then()
            !after.containsAll(before)
        }
        engine.readdress(this) { taken ->
            if (addressing !== turn || isDestroyed) return@readdress // another home since
            if (!taken && (mayRemoveHosts || lacksAddress())) {
                handler.post { if (addressing === turn && !isDestroyed) restart() }
            } else then()
        }
    }
    private var addressing: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Platform.guardAutofill(window)
        if (!PocketMode.on(this)) {
            // The settings were wiped, or a stale icon: the panel, or the question which it is.
            val asks = FirstRun.open(this)
            Log.i(TAG, "Pocket: not the app's mode, ${if (asks) "asking" else "opening the panel"}")
            handedOver = true
            startActivity(PanelLaunch.intent(this, if (asks) PocketSetupActivity::class.java else runtime.components.mainActivity))
            finish()
            return
        }
        PocketMode.syncEntries(this, runtime.app.pocket)
        if (PocketSetupActivity.addsHome(this)) { // someone went away from there, and comes back by the app's icon
            handedOver = true
            startActivity(PocketSetupActivity.addHome(this))
            finish()
            return
        }
        prefs = KioskPrefs(this)
        HaAuth.init(this)
        Language.refresh()
        if (prefs.takeVitroOffNotice()) Toast.makeText(this, CoreSettings.VITRO_OFF_NOTICE, Toast.LENGTH_LONG).show()
        // 8 bits per channel, as the panel's: gradients band on an RGB565 surface.
        window.setFormat(PixelFormat.RGBA_8888)
        val there = if (savedInstanceState == null) near()?.takeIf { it.open && prefs.homes?.movedOn != HomeNetwork.now(this).which }?.home?.also(::goTo) else null
        loading = PocketLoading(this, page = { page?.view }, tryNow = ::tryNow, leave = ::leaveHome, atHome = { askedAbout?.let(::imHome) }, slow = ::showWayOut, over = { finderFrame })
        bar = LoadingBar(this)
        root = InsetFrame(this).apply { setBackgroundColor(BACKGROUND) }
        menu = PocketMenu(this, ::cssPx, ::resumeLostCheck)
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        root.addView(backToQuestion, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (QUESTION_BOTTOM_DP * resources.displayMetrics.density).toInt() })
        root.addView(bar, FrameLayout.LayoutParams(-1, barHeight, Gravity.TOP))
        setContentView(root)
        addContentView(loading, FrameLayout.LayoutParams(-1, -1)) // over the whole screen, Android's bars too
        window.decorView.accessibilityDelegate = explored
        val picture = PocketSetupActivity.takeCurtain(this)
        loading.covered = picture != null
        loading.startFrom(this, splash = lastNonConfigurationInstance == null && picture == null)
        picture?.let { drawCurtain(it) }
        showConnecting(prefs.url)
        if (there != null && otherEngine(runtime, prefs)) { handedOver = true; handler.post(::restart); return } // the home that's near is drawn by the other engine
        up = WeakReference(this)
        newPage()
        HaAuth.addListener(authListener)
        HaAuth.addRefusedListener(refusedListener)
        HaAuth.addDeniedListener(deniedListener)
        Homes.addListener(homesChanged)
        HaAuth.addAskedListener(homesChanged)
        HaAuth.mayBeHere = ::mayBeHere
        left = updates?.takePage(prefs.homeId) // it was updated from there
        network.start() // as long as there's a page, also behind other apps
        // Android keeps the first start's intent: restored later, it has been applied and may be out of date.
        if (savedInstanceState != null || !applyIntent(intent)) withItsAddresses(::open) // a home may have come or gone since the browser started
    }

    /** Says to the next one, made for another language or font size, that no splash comes before it. */
    override fun onRetainNonConfigurationInstance(): Any = javaClass

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!handedOver) applyIntent(intent)
    }

    /**
     * adb's settings, which [MainActivity] passes on: `--es url`, `--ez vitro`, and `--es mode panel` for the wall panel
     * again. Only from the app itself: any app can start the launcher entry, and its extras are dropped as the panel's
     * are. True when the page has been told what to load, or the app restarts.
     */
    private fun applyIntent(intent: Intent?): Boolean {
        intent ?: return false
        MainActivity.screenExtras(intent) { it.component?.className == javaClass.name }
        val url = intent.getStringExtra("url")?.takeIf { it.isNotBlank() }
        val panel = intent.getStringExtra("mode") == MODE_PANEL
        val vitro = intent.getBooleanExtra("vitro", prefs.vitroEnabled)
        for (extra in listOf("url", "mode", "vitro")) intent.removeExtra(extra) // not again when the activity is recreated
        val vitroBefore = prefs.vitroEnabled
        val before = prefs.engineStart()
        if (url != null) {
            val old = prefs.urlSetting
            prefs.urlSetting = url
            if (prefs.haBase == null) { // "auto" with nothing found: Pocket has no screen to ask on
                Log.w(TAG, "Pocket: Home Assistant isn't known at that address yet; the dashboard stays")
                prefs.urlSetting = old
            }
        }
        prefs.vitroEnabled = vitro
        val engineChanged = vitro != vitroBefore
        if ((panel && PocketMode.choose(this, runtime, pocket = false)) || engineChanged) {
            // Posted: only an activity in front may start the app again, and a cold start isn't there yet.
            handler.post(::restart)
            return true
        }
        if (url != null) {
            left = null
            val moved = before != prefs.engineStart()
            withItsAddresses {
                if (moved) { showConnecting(prefs.url); newPage() } // no way back to the old address, and nobody sees the empty page
                open()
            }
        }
        return url != null
    }

    /** The app starts again in a new process, in its mode: the engine reads the mode and its settings once. */
    private fun restart() = runtime.engine.beforeRestart {
        if (OpenDecoders.leaving) return@beforeRestart
        VitroSentinel.restarting()
        RestartActivity.start(this, PocketMode.activity(this, runtime))
        OpenDecoders.releaseThen {
            finishAffinity()
            exit()
        }
    }

    /** An empty page with no history, under everything else, in place of the one there was. */
    private fun newPage() {
        notDrawnAfterAll()
        closePage()
        deadLink = false
        loaded = false
        auth.pageOpened()
        page = runtime.engine.open(this, PageOfItsHome(pageHost).also { thisPage = it }, BACKGROUND).also { root.addView(it.view, 0, FrameLayout.LayoutParams(-1, -1)) }
    }

    private fun closePage() {
        stopChecks()
        disconnectedAt = null
        checkAfter = RECHECK_MS
        menu.finish() // it's over the old page's sidebar
        outings.over()
        pageGone = false
        page?.let { root.removeView(it.view); it.close() }
        page = null
        thisPage?.closed = true
    }

    private var deniedShown = false
    /** What its buttons go by: for a moment the account is allowed again and this screen has yet to hear of it. */
    private val stillDenied get() = deniedShown && !isDestroyed && HaAuth.accessDenied != null
    private var stopped = false
    private val deniedRetry = Runnable { probeDenied() }
    private val switchIdle = Runnable { cancelAccountSwitch() }
    private var switchScreenOff: BroadcastReceiver? = null

    private val deniedListener: (String?) -> Unit = { reason ->
        if (!isDestroyed) {
            if (reason != null) showAccessDenied(reason) else clearAccessDenied()
        }
    }

    /** Home Assistant's login page is up over a kept sign-in ("Use another account"), until [endAccountSwitch]. */
    private fun beginAccountSwitch() {
        auth.switchingAccount = true
        resetSwitchIdle()
        if (switchScreenOff == null) {
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_SCREEN_OFF) cancelAccountSwitch()
                }
            }
            runCatching { registerReceiver(r, IntentFilter(Intent.ACTION_SCREEN_OFF)) }
                .onSuccess { switchScreenOff = r }
        }
    }

    private fun resetSwitchIdle() {
        if (!auth.switchingAccount) return
        handler.removeCallbacks(switchIdle)
        handler.postDelayed(switchIdle, MainActivity.SWITCH_IDLE_MS)
    }

    private fun endAccountSwitch() {
        auth.switchingAccount = false
        handler.removeCallbacks(switchIdle)
        switchScreenOff?.let { r ->
            switchScreenOff = null
            runCatching { unregisterReceiver(r) }
        }
    }

    /** Nobody finished it: the login page doesn't stay for the next person. */
    private fun cancelAccountSwitch() {
        if (!auth.switchingAccount) return
        endAccountSwitch()
        HaAuth.accessDenied?.let(::showAccessDenied) ?: allowedAgain()
    }

    /** The dashboard, on a page of its own: no way back from it to a login page, or on to a new address nobody signed in at. */
    private fun allowedAgain() {
        if (!HaAuth.signedIn) return
        unreached = false
        loading.startOver()
        showConnecting(prefs.url)
        if (!pageGone) newPage()
        open()
    }

    private fun scheduleDeniedRetry() {
        handler.removeCallbacks(deniedRetry)
        if (stopped) return // nobody is looking: [onStart] asks
        val wait = HaAuth.nextRetryWaitMs()
        if (wait < Long.MAX_VALUE) handler.postDelayed(deniedRetry, wait.coerceAtLeast(HaAuth.DENIED_PROBE_FLOOR_MS))
    }

    private fun showAccessDenied(reason: String) {
        dropHold()
        if (auth.switchingAccount) return
        val wasDenied = deniedShown
        deniedShown = true
        failed = false
        unreached = true
        addsThere = false
        asksHere = false
        pageShown = false
        frontendLoading = false
        notDrawnAfterAll()
        handler.removeCallbacks(retry)
        handler.removeCallbacks(showAnyway)
        handler.removeCallbacks(askWhere)
        handler.removeCallbacks(deniedRetry)
        hideBar()
        liftCurtain()
        menu.finish()
        // Drop both Vitro session and GeckoView page/socket so old states cannot stay visible (#4789).
        if (!wasDenied || page != null) {
            page?.onSignedOut()
            closePage()
            pageGone = true
        }
        loading.stuck(
            words = HaAuth.deniedTitle(),
            why = HaAuth.deniedMessage(reason),
            act = HaAuth.deniedRetry(),
            on = HomeNetwork.now(this).which,
            secondAct = HaAuth.deniedSwitchAccount(),
            secondThen = ::switchAccount,
        ) {
            if (stillDenied && HaAuth.retryNow()) probeDenied()
        }
        showWayOut()
        scheduleDeniedRetry()
    }

    private fun clearAccessDenied() {
        val was = deniedShown || auth.switchingAccount
        deniedShown = false
        endAccountSwitch()
        handler.removeCallbacks(deniedRetry)
        if (was && HaAuth.signInGeneration == auth.signInNumber) allowedAgain() // else another sign-in: [authListener] opens its dashboard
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

    /** Opens HA's login page without clearing the kept sign-in; only a successful new sign-in replaces it (#4789). */
    private fun switchAccount() {
        if (!stillDenied) return // allowed again, or a second tap: another login page would end the first one's
        dropHold()
        if (auth.loginBase == null) return
        deniedShown = false
        handler.removeCallbacks(deniedRetry)
        handler.removeCallbacks(retry)
        failed = false
        unreached = false
        loading.startOver()
        // Before the login page's address: a new page forgets the network the last one came up on ([PageAuth.pageOpened]).
        if (pageGone || page == null) newPage()
        val login = auth.loginPage() ?: return
        beginAccountSwitch()
        showConnecting(login)
        loaded = true
        openedAt = prefs.haBase
        openedFor = prefs.homes?.current?.base
        page?.load(login)
    }

    /**
     * The dashboard, or Home Assistant's login page while nobody is signed in to that Home Assistant, in a new page if the
     * last one's process is gone. As long as no page was there since, it's the one someone had in front of them ([left]).
     */
    private fun open() {
        handler.removeCallbacks(retry)
        stopChecks()
        failed = false
        if (!stopped && !signsInElsewhere && HaAuth.signedIn && !HaAuth.homeRefused && HaAuth.accessDenied == null &&
            withHome { homes, home -> picker.opening(homes, home, ::openWinner) } == true
        ) return
        openSelected()
    }

    /** The manifest winner may need a different HTTP exception than the initial selection. */
    private fun openWinner() {
        withHome { homes, home -> HomeReach.settle(this, homes, home) }
        withItsAddresses(::openSelected)
    }

    private fun openSelected() {
        failed = false
        endAccountSwitch()
        val state = HaAuth.authState
        if (state is AuthRead.Unavailable) {
            // Keystore is temporarily unreadable: keep the sign-in, don't open login, and retry shortly.
            failed = true
            handler.postDelayed(retry, 5_000L)
            return
        }
        val isSignedIn = (state as? AuthRead.Present)?.auth?.isFor(prefs.haBase) == true
        if ((!isSignedIn || !signsInElsewhere) && noWay()) return // a sign-in at a new address goes on
        HaAuth.accessDenied?.let { reason ->
            showAccessDenied(reason)
            return
        }
        if (pageGone) newPage()
        val p = page ?: return
        loaded = true
        openedAt = prefs.haBase
        openedFor = prefs.homes?.current?.base
        val login = if (isSignedIn && auth.loginBase == prefs.haBase) null else auth.loginPage()
        if (login != null) {
            dropHold()
            VitroSentinel.setupShown() // no dashboard on this start
            p.load(login)
            return
        }
        val url = left?.let { was -> prefs.haBase?.let { Homes.moved(was, it) } } ?: prefs.url
        if (url.isEmpty()) {
            Log.w(TAG, "Pocket: no dashboard address")
            if (visible) addHome() // else as someone looks ([onStart])
            return
        }
        auth.redirectGuard.onDashboardLoad()
        if (deadLink) p.loadInstead(auth.externalize(url)) else p.load(auth.externalize(url))
        deadLink = false
    }

    // ---- at which of its addresses the home is reached ([HomeReach])

    private val network by lazy { HomeNetwork.Watch(this, now = ::leaveNetwork, changed = ::networkChanged) }

    /** [page] was told to load something. */
    private var loaded = false

    /** The address [page] is at, and got its tokens for, and the one the home went by then ([Home.base]). */
    private var openedAt: String? = null
    private var openedFor: String? = null

    /**
     * The page is at an alternate address, and that's none of its own any more: Home Assistant named another one, or
     * someone changed it. The page gets no token there now. A home that goes by another one itself opens anew ([changeHome]).
     */
    private val leftBehind get() = loaded && !pageGone && addressGone

    /** As [leftBehind], also once that page is gone, until one opens somewhere else. */
    private val addressGone get() = withHome { homes, home -> home.base == openedFor && openedAt?.let { !HomeReach.isIts(homes, home, it) } == true } == true

    /** Home Assistant named another address than the page's, and it isn't known yet whether the same one answers there. A wrong one is dropped. */
    private val awaitsAddress get() = addressGone && prefs.homes?.current?.alternatives?.any { !it.address.checked && it.address.source == HomeFacts.SOURCE } == true

    private inline fun <R> withHome(ask: (Homes, Home) -> R): R? = prefs.homes?.let { homes -> homes.current?.takeIf { it.base != null }?.let { ask(homes, it) } }

    /** Looks where the open home is reached now. True when it isn't, and then the loading screen says why. */
    private fun noWay(): Boolean = withHome { homes, home ->
        val way = HomeReach.settle(this, homes, home)
        if (way is HomeReach.Way.At) return@withHome false
        Log.i(TAG, "Pocket: ${if (way == HomeReach.Way.Portal) "this Wi-Fi wants a sign-in" else "not a network of this home's, and it has no address for outside"}")
        handler.removeCallbacks(showAnyway)
        liftCurtain() // the setup's picture would hide this for good
        asksHere = false
        if (loaded) newPage() // the old one would go on asking for a token
        pageShown = false
        unreached = true // which leaves the way to the other homes
        currentUrl = null
        hideBar()
        val net = HomeNetwork.now(this)
        val name = home.title
        val why = if (!net.vpn && home.routes.any { HomeReach.needsVpn(home, it.url) }) T("pocket.reach.vpnOff") else T("pocket.reach.out.why")
        val confirm = HomeReach.canConfirm(home, net)
        val viaVpn = net.vpn && !home.vpnHome &&
            HomeReach.way(home.copy(vpnHome = true), homes.reach(home), HomeReach.seen(home, net)) is HomeReach.Way.At
        when {
            way == HomeReach.Way.Portal -> loading.stuck(T("pocket.reach.portal"), T("pocket.reach.portal.why"), T("pocket.loading.tryNow"), net.which, ::tryNow)
            confirm -> loading.stuck(T("pocket.reach.new", "home" to name), T("pocket.reach.new.why"), T("pocket.reach.here"), net.which) { imHome(net) }
            viaVpn -> loading.stuck(T("pocket.reach.out", "home" to name), why, T("pocket.reach.vpn"), net.which) { if (HaAuth.vpnLeadsHome()) openThere() else toast(T("pocket.notDone")) }
            else -> loading.stuck(T("pocket.reach.out", "home" to name), why, T("pocket.reach.add"), net.which, ::showAddresses)
        }
        addsThere = way != HomeReach.Way.Portal && !confirm && !viaVpn
        showWayOut()
        true
    } == true

    /** The stuck screen's own button leads to the addresses: with one home there's no other way to offer beside it. */
    private var addsThere = false

    /** Someone says so of [on], the network they were asked about: that word is good for no other. */
    private fun imHome(on: HomeNetwork) = when {
        !HaAuth.imHome(on) -> if (HaAuth.stillOn(on)) toast(T("pocket.notDone")) else networkChanged()
        failed || pageGone || !pageShown || withHome { homes, home -> HomeReach.stale(this, homes, home) } == true -> {
            if (failed) HomeReach.retry()
            openThere()
        }
        else -> HaAuth.lookAround() // the address at home still has to prove itself
    }

    /** Whether this may be the home, on a Wi-Fi the app doesn't know: once for each, and small, for someone who has a page that works. */
    private fun mayBeHere(home: String, on: HomeNetwork): Boolean {
        if (home != prefs.homeId || !visible || !pageShown || loading.isShowing || finderFrame != null) return false
        if (near() != null) return false // the phone is at another one, as far as that says
        say(T("pocket.reach.ask", "home" to prefs.homes?.get(home)?.title.orEmpty()), T("pocket.reach.yes") to { imHome(on) })
        askedAbout = on
        return true
    }

    /** The network that [word] or [asksHere] is about: the question goes with it. */
    private var askedAbout: HomeNetwork? = null
    private var word: HomeWord? = null

    private fun say(words: String, act: Pair<String, () -> Unit>? = null) {
        word?.let { (it.parent as? ViewGroup)?.removeView(it) }
        lateinit var view: HomeWord
        view = HomeWord(this, words, act) { (view.parent as? ViewGroup)?.removeView(view); if (word === view) word = null }
        word = view
        val at = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (WORD_BOTTOM_DP * resources.displayMetrics.density).toInt() }
        // The loading screen is over all of the window, Android's bars too: it goes over that one, clear of those.
        if (loading.isShowing) (loading.parent as ViewGroup).addView(view, at.apply { bottomMargin += root.paddingBottom }) else root.addView(view, root.indexOfChild(menu), at)
    }

    /** The home at the address it's reached at now: a page of its own, where the last one was. */
    private fun openThere(prepared: Boolean = false) {
        noteReader()
        left = shownPage() ?: left // until a page is there again
        asksHere = false
        failed = false
        unreached = false
        retryAt = 0
        currentUrl = null
        loading.startOver()
        withHome { homes, home -> HomeReach.settle(this, homes, home) }
        swipe.stop() // the page goes
        showConnecting(prefs.url)
        handler.removeCallbacks(retry) // a page that waits takes its place
        closePage()
        loaded = false
        withItsAddresses {
            newPage()
            if (prepared) openSelected() else open()
        }
    }

    /** The page of the open home that someone has in front of them: at the address it was opened at, which may not be the home's any more. */
    private fun shownPage(): String? = openedAt.let { base -> currentUrl?.takeIf { pageShown && HaAuth.signedIn && FrontendUrls.sameOrigin(it, base) && !FrontendUrls.isAuthorizePage(it, base) } }

    /** What someone had in front of them as [leaveNetwork] closed it. */
    private var left: String? = null

    /**
     * The phone left the network that the page's address is for, also in the background: the page closes at once. It has a
     * token of its own, for its connection, its pictures and its cameras, and would go on sending it to that address, which
     * is somebody else's here. Where to go on is [networkChanged]'s, or [onStart]'s, once the new network has settled.
     */
    private fun leaveNetwork() {
        seen(leaving = false)
        if (listening?.on.let { it != null && it != HomeNetwork.now(this).which }) stopListening()
        if (askedAbout?.let(HaAuth::stillOn) == false) { askedAbout = null; word?.goAway(); if (asksHere) { asksHere = false; if (failed) sayUnreachable(); showWayOut() } }
        if (page == null || !HomeNetwork.now(this).any) return
        if (if (signsInElsewhere) !auth.lostLogin else withHome { homes, home -> HomeReach.noLonger(this, homes, home) || !HaAuth.signedIn && home.networks.isEmpty() && auth.lostLogin } != true) return
        Log.i(TAG, "Pocket: not on the network of the page's address any more")
        closeForNow()
    }

    /** The login page at a new address is up ([signInThere]). The address in use has nothing to do with it. */
    private val signsInElsewhere get() = !pageGone && auth.loginBase != prefs.haBase

    /** The page closes, and what opens in its place is found out once the app is in front and on a network. */
    private fun closeForNow() {
        dropHold()
        left = shownPage() ?: left
        if (touched) closedInUse = true
        noteReader()
        swipe.stop()
        handler.removeCallbacks(retry)
        handler.removeCallbacks(showAnyway)
        notDrawnAfterAll()
        failed = false
        showConnecting(prefs.url)
        closePage()
        pageGone = true
        // The app did that, and nobody else: the way back to the address at home is as open as for someone who just came.
        touched = false
        usedAt = null
        frontSince = SystemClock.elapsedRealtime()
    }

    /** The page goes: someone was at it, or read it for longer than a moment, and the way to another home isn't open then ([mayMove]). */
    private fun noteReader() { closedInUse = closedInUse || pageShown && !loading.isShowing && !untouched }

    /**
     * The phone is on another network, or someone changed the home's addresses. A page that's still good stays: it only goes
     * on at the home's other address once the app comes to the front ([onStart]), or where it can't stay.
     */
    private fun networkChanged() {
        HaAuth.onNetworkChanged()
        if (!visible) return
        if (deniedShown) {
            if (offer()) return
            if (noWay()) return
            // In place of what [noWay] said while the phone was away: the probe may have to wait.
            HaAuth.accessDenied?.let(::showAccessDenied)
            probeDenied()
            return
        }
        leaveNetwork() // Android may not have said so yet
        addresses?.changed() // it asks about the Wi-Fi
        if (HomeNetwork.now(this).which != listenedOn) listen()
        if (signsInElsewhere || offer()) return
        val stale = withHome { homes, home ->
            HomeReach.stale(this, homes, home) && (failed || loading.isShowing || untouched || !HomeReach.stillGood(this, homes, home))
        } == true
        if (leftBehind || stale || pageGone) reopenOrCheck()
        else if (loading.isStuck && HomeNetwork.now(this).any) open() // what it says and offers is about the network
        else if (pageShown) {
            HaAuth.lookAround()
            // The socket may have dropped with no active network, so no check could start then.
            resumeLostCheck()
        }
    }

    // The connection can drop without Android switching networks. Let a brief interruption
    // recover in place before looking elsewhere. A healthy fallback can move back on resume.
    private var disconnectedAt: Long? = null
    private val disconnected get() = disconnectedAt != null
    private var checkAfter = RECHECK_MS
    private val checkRoute = Runnable { considerReplacement() }

    private fun stopChecks() {
        cancelPicture()
        handler.removeCallbacks(checkRoute)
        picker.cancel()
    }

    private fun canReplace(lost: Boolean, reordered: Boolean): Boolean =
        visible && pageShown && !pageGone && !failed && !deniedShown && !signsInElsewhere && !auth.switchingAccount &&
            !HaAuth.homeRefused && HaAuth.accessDenied == null && HaAuth.signedIn && disconnected == lost &&
            (currentUrl == null || shownPage() != null) && addresses == null && finder == null &&
            !menu.isOpen && (lost || reordered || !touched)

    private fun checkLater(delay: Long = checkAfter) {
        handler.removeCallbacks(checkRoute)
        if (visible && pageShown && withHome { homes, h ->
            val net = HomeNetwork.now(this)
            net.active != null && (disconnected && h.routes.size > 1 ||
                HomeReach.way(h, homes.reach(h), HomeReach.seen(h, net)).let { it is HomeReach.Way.At && it.url != openedAt })
        } == true) handler.postDelayed(checkRoute, delay)
    }

    /** Time spent in Settings, the home picker or a brief pause counts toward the grace period. */
    private fun resumeLostCheck() {
        val since = disconnectedAt ?: return
        checkLater((since + LOST_GRACE_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    /** When the current address is still safe, avoid closing its page for a better address that might be down. */
    private fun considerReplacement(reordered: Boolean = false) {
        val url = openedAt ?: return
        val lost = disconnected
        val lastTouch = usedAt
        if (lost && !resumed || !canReplace(lost, reordered)) return
        if (picker.busy || pendingPicture != null) {
            if (lost) checkLater(LOST_GRACE_MS)
            return
        }
        withHome { homes, home ->
            picker.beside(homes, home, url, lost, { canReplace(lost, reordered) && openedAt == url && (lost || usedAt == lastTouch) }) { move ->
                if (move != null) replace(move) else {
                    checkLater()
                    checkAfter = (checkAfter * 2).coerceAtMost(MAX_RECHECK_MS)
                }
            }
        }
    }

    private fun reopenOrCheck(reordered: Boolean = false) {
        val live = pageShown && !pageGone && !failed && withHome { homes, h ->
            val net = HomeNetwork.now(this)
            net.active != null && openedAt?.let { HomeReach.allowed(this, homes, h, it) } == true
        } == true
        if (live) considerReplacement(reordered) else openThere()
    }

    /** Nobody has done anything since the app came to the front, a moment ago. */
    private val untouched get() = !touched && SystemClock.elapsedRealtime() - frontSince < UNTOUCHED_MS
    private var asksHere = false
    private var touched = false

    /** When someone last did something here, also with a keyboard, a D-pad or TalkBack, in SystemClock.elapsedRealtime. */
    private var usedAt: Long? = null
    private val usingIt get() = usedAt?.let { SystemClock.elapsedRealtime() - it < USING_MS } == true

    /** The app took a page from someone who was using it, since they came to the app ([noteReader]). */
    private var closedInUse = false

    private fun used() {
        touched = true
        usedAt = SystemClock.elapsedRealtime()
        resetSwitchIdle()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        used()
    }

    /** TalkBack taps and moves on without a touch or a key: the window only hears of it by what its views say. */
    private val explored = object : View.AccessibilityDelegate() {
        override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED || event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) used()
            return super.onRequestSendAccessibilityEvent(host, child, event)
        }
    }
    private var frontSince = 0L

    /**
     * Nobody answers at the address for outside: the internet may be down at home. Nothing goes out at home before someone
     * says that they're there. The tries go on behind the question.
     */
    private val askWhere = Runnable {
        if (!visible || !failed || withHome { homes, home -> HomeReach.mayBeHome(this, homes, home) } != true) return@Runnable
        asksHere = true
        askedAbout = HomeNetwork.now(this)
        sayUnreachable()
        showWayOut()
    }

    private fun sayUnreachable() = loading.unreachable(prefs.shownHome(currentUrl ?: prefs.url), retryAt, if (asksHere) prefs.homes?.current?.let { T("pocket.reach.unsure", "home" to it.title) } else null)

    // ---- the home the phone is at ([HomeNear])

    /** Another home than the open one, if the phone is there ([HomeNear.here]) and nobody chose the open one there. */
    private fun near(): HomeNear.Here? {
        val homes = prefs.homes?.takeIf { it.all.size > 1 } ?: return null
        val net = HomeNetwork.now(this)
        val now = System.currentTimeMillis()
        homes.picked?.let { p ->
            if (!HomeNear.holds(p, net, now)) homes.pick(null)
            else { if (net.local && net.look == p.look && net.which != p.which) homes.pick(p.copy(which = net.which, seen = now)); return null }
        }
        return HomeNear.here(homes.signedIn, homes.current, net, announced.second.takeIf { announced.first == net.which }.orEmpty(), homes::reach)
    }

    /** The network at the last look. */
    private var lastOn: HomeNetwork? = null

    /** The phone was on the network where someone chose the open home until now, and leaves it: [HomeNear.holds] goes by that. Only then: each save has the homes looked at again ([homesChanged]). */
    private fun seen(leaving: Boolean) {
        val net = HomeNetwork.now(this)
        val before = lastOn
        lastOn = net
        val picked = prefs.homes?.picked ?: return
        if (picked.look != null && picked.look == before?.look && (leaving || net.which != before.which)) prefs.homes?.pick(picked.copy(which = before.which, seen = System.currentTimeMillis()))
    }

    private fun goTo(home: Home) {
        prefs.homes?.moved(HomeNetwork.now(this).which)
        if (HaAuth.openHome(home.id)) arrived = T("pocket.near.opened", "home" to home.title)
    }

    /** What to say once the page of the home that opened by itself is there. */
    private var arrived: String? = null

    /** Someone chose the home [id]. If it can't be opened, the one that stays open is nobody's choice. */
    private fun choose(id: String) { if (HaAuth.openHome(id)) prefs.homes?.let { HomeNear.chosen(this, it) } }

    /**
     * Whether the app may go to another home by itself: once for each time the phone comes somewhere, and never away from
     * someone. With a page there, only for someone who just came and hasn't done anything. Over the loading screen until
     * someone uses that: they wait for this home, or are about to do something about it. A page that the app closed under
     * someone goes on at the home's other address, if there's one to go on at: then they're still at it. One that Home
     * Assistant just named has to prove itself first ([HomeAddress.checked]), and they wait for that.
     */
    private fun mayMove(net: HomeNetwork): Boolean = when {
        finderFrame != null || signsInElsewhere || menu.isOpen || prefs.homes?.movedOn == net.which -> false
        closedInUse && !failed && (awaitsAddress || withHome { homes, home -> HomeReach.look(this, homes, home) is HomeReach.Way.At } == true) -> false
        failed || loading.isShowing -> !usingIt
        else -> untouched
    }

    /**
     * The phone is at another home. It opens if it may ([mayMove]). Else it's only offered, once for each time the phone comes
     * there. One that's only known by a look has as long as the app listens to be heard ([HomeNear.Here.open]). True when that
     * home opens now.
     */
    private fun offer(): Boolean {
        if (finderFrame != null || signsInElsewhere) return false // someone is at the homes already
        val (home, opens) = near() ?: run { offering?.goAway(); offering = null; return false } // the open one was heard here too, say
        val net = HomeNetwork.now(this)
        if (opens && mayMove(net)) {
            changeHome { goTo(home) }
            return true
        }
        if (!opens && listening != null) return false
        val here = home.id to net.which
        if (offered == here) return false
        offered = here
        say(T("pocket.near.offer", "home" to home.title), T("pocket.near.open") to { changeHome { choose(home.id) } })
        offering = word
        askedAbout = net // it goes when the phone does
        return false
    }

    private var offered: Pair<String, Long>? = null
    private var offering: HomeWord? = null

    /** One time of listening, [on] that connection. What an earlier one still has on its way counts for nothing, nor what was heard on another network. */
    private class Listening(val on: Long) { var stop: () -> Unit = {} }
    private var listening: Listening? = null
    private val stopListening = Runnable { stopListening(); if (visible) offer() } // nothing more will be heard
    private var listenedOn: Long? = null
    private var listenedAt = 0L

    /** Listens for a while to which Home Assistants are announced here: as someone comes to the app ([came]) or the phone to a network, and then once a minute at most. */
    private fun listen(came: Boolean = false) {
        val net = HomeNetwork.now(this)
        val now = SystemClock.elapsedRealtime()
        if (!came && net.which == listenedOn && now - listenedAt < HomeNear.AGAIN_LISTENS_MS) return
        stopListening()
        if (prefs.homeId == null || !net.local) return
        listenedOn = net.which
        listenedAt = now
        val turn = Listening(net.which).also { listening = it }
        turn.stop = HomeNear.listen(this) { if (listening === turn && HomeNetwork.now(this).which == turn.on) heard(it, turn.on) }
        handler.postDelayed(stopListening, HomeNear.LISTENS_MS)
    }

    private fun stopListening() {
        handler.removeCallbacks(stopListening)
        listening?.stop?.invoke()
        listening = null
    }

    /** The homes whose Home Assistants were announced on a connection, and [gathered] those with the ones that just came. */
    private var announced: Pair<Long, Set<String>> = 0L to emptySet()
    private var gathered = announced

    /** A moment after the last new one: they count all at once, so that it doesn't matter which was first. */
    private val weigh = Runnable {
        announced = gathered
        if (visible) offer()
    }

    private fun heard(service: HaService, on: Long) {
        val homes = prefs.homes ?: return
        val id = service.id ?: return
        val now = HomeNetwork.now(this)
        // Every home with that address, before any of them opens: at the open one's house another's address is this one's too.
        for (home in homes.all) {
            val net = HomeReach.seen(home, now)
            val open = home.id == prefs.homeId
            val local = HomeReach.localAddresses(home).firstOrNull { service.isAt(it) } ?: continue
            when {
                // The home's own, or someone who says the same: that opens no way for its sign-in ([HomeReach]).
                id in home.ids || net.stranger -> Unit
                // Another house's, with the same address.
                home.ids.isNotEmpty() -> { HomeReach.anotherHere(homes, home, net); if (open) { leaveNetwork(); networkChanged() } }
                open && pageShown && HomeReach.sure(home, net, if (local == home.base) homes.reach(home) else local) -> homes.change(home.id) { it.copy(haId = id) }
                else -> Unit
            }
        }
        val home = HomeNear.announced(homes.signedIn, service) ?: return
        if (gathered.first != on) gathered = on to emptySet()
        if (home.id in gathered.second) return
        gathered = on to gathered.second + home.id
        handler.removeCallbacks(weigh)
        handler.postDelayed(weigh, HomeNear.GATHERS_MS)
    }

    /** At once, on a page of its own: the old one's connection may be waiting up to 10 s before its next try. */
    private fun tryNow() {
        HomeReach.retry()
        HaAuth.lookAgain() // a refused home too
        withItsAddresses { newPage(); open() } // not ahead of an address the browser is still taking on
    }

    override fun onStart() {
        super.onStart()
        val returning = stopped
        stopped = false
        if (returning) {
            checkAfter = RECHECK_MS
            // A failed pass stopped with the app. Reconsider every address before deciding whether its page can stay.
            if (!handedOver && failed) HomeReach.retry()
        }
        visible = true
        frontSince = SystemClock.elapsedRealtime()
        touched = false
        usedAt = null
        closedInUse = false
        if (!handedOver) { listen(came = true); lastOn = HomeNetwork.now(this) }
        if (!handedOver && homeAssistantApp != (HomeAssistantApp.installed(this) != null)) {
            homeAssistantApp = !homeAssistantApp
            drawSidebar()
        }
        if (!handedOver && prefs.url.isEmpty()) return addHome()
        if (!handedOver && HaAuth.homeRefused) {
            if (finder == null) findHome(HomeFinder.Why.REFUSED) // still not answered
            // Maybe in the right house by now. Home Assistant's own page gives up on a refused token, so a new one asks.
            HaAuth.lookAgain()
            newPage()
            open()
            return
        }
        if (!handedOver && offer()) return
        if (!handedOver && deniedShown) {
            if (returning) {
                HaAuth.lookAgain()
                probeDenied()
            } else {
                scheduleDeniedRetry()
            }
            return
        }
        if (!handedOver) leaveNetwork() // Android may not have said so in the background
        // No network to be seen, and the page may only be used on one: Android held the app back, or the phone is on none. Which
        // one comes says whether the page may go on, and not the other way round.
        if (!handedOver && page != null && !HomeNetwork.now(this).any && !signsInElsewhere && withHome { _, home -> HomeReach.atHome(home) } == true) { closeForNow(); return openThere() }
        // Home by now, or out: the page goes on where the home is reached best.
        if (!handedOver && !signsInElsewhere && (leftBehind || withHome { homes, home -> HomeReach.stale(this, homes, home) } == true)) return reopenOrCheck()
        if (!handedOver && pageGone && left != null) return openThere()
        // Back in front with the last load failed, or the page gone: now, not at the end of a wait nobody saw.
        if (!handedOver && (failed || pageGone)) open() else if (!handedOver && pageShown) {
            HaAuth.lookAround()
            if (returning && !disconnected) checkLater(0)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!handedOver) {
            updates?.resumed(updateFront)
            VitroSentinel.checkStable()
        }
        resumeLostCheck() // a pause can cancel a capture without stopping the activity
    }

    override fun onPause() {
        resumed = false
        if (!handedOver) updates?.paused(updateFront)
        dropHold()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        visible = false
        if (!handedOver) { stopListening(); seen(leaving = true) }
        word?.goAway()
        tip?.goAway()
        if (!handedOver) swipe.stop()
        if (picker.busy && !pageShown) failed = true // resume the interrupted selection on return
        stopChecks()
        handler.removeCallbacks(retry) // nobody is looking: no more tries until someone is
        handler.removeCallbacks(deniedRetry)
        if (!isChangingConfigurations) VitroSentinel.leftScreen()
    }

    override fun onDestroy() {
        if (!handedOver) { updates?.paused(updateFront); end() } else handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun end() {
        dropHold()
        stopChecks()
        stopListening()
        outings.over()
        addressing = null
        if (up?.get() === this) up = null
        HaAuth.removeListener(authListener)
        HaAuth.removeRefusedListener(refusedListener)
        HaAuth.removeDeniedListener(deniedListener)
        endAccountSwitch()
        Homes.removeListener(homesChanged)
        HaAuth.removeAskedListener(homesChanged)
        HaAuth.mayBeHere = null
        network.stop()
        handler.removeCallbacksAndMessages(null)
        hush?.end()
        hush = null
        thisPage?.closed = true
        page?.close()
        page = null
    }

    /**
     * Back through the page, then out of the app, which stays warm behind the launcher: opening it again is instant.
     * Signed out there's only Home Assistant's login page: Vitro would go back from it to the dashboard, which nobody is
     * signed in to.
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finder?.let {
            // The sign-in works again: there's nothing left to ask, however far someone went on from the question.
            if (it.why == HomeFinder.Why.REFUSED && !HaAuth.homeRefused) return closeFinder()
            if (it.back()) return
            // Behind it is only the login page someone came back from.
            if (it.why != HomeFinder.Why.LOGIN) return closeFinder()
            moveTaskToBack(true)
            return
        }
        addresses?.let {
            if (it.back()) return
            closeFinder()
            if (it.reordered && withHome { homes, h -> HomeReach.stale(this, homes, h) } == true) reopenOrCheck(reordered = true)
            else networkChanged() // there may be a way now
            return
        }
        if (menu.back() || leaveLogin()) return
        if (auth.switchingAccount && HaAuth.accessDenied != null) {
            cancelAccountSwitch()
            return
        }
        if (HaAuth.signedIn && auth.loginBase != prefs.haBase) return changeHome {} // nobody signed in there: back to the home as it is
        if (!loading.isShowing && outings.back()) return
        val p = page
        if (HaAuth.signedIn && p?.canGoBack == true) p.goBack() else moveTaskToBack(true)
    }

    // ---- the app's own part of Home Assistant's sidebar

    /** Vitro draws them in its sidebar. In the browser, Home Assistant has a row of its own for the settings (`settingsScreen`). */
    private fun sidebarRows() = listOfNotNull(
        updates?.news?.let { SidebarRow("update", "", UPDATE, live = it) { place -> updates?.tapped { openSettings(place) } } },
        SidebarRow("settings", T("pocket.glassworks"), STACK) { openSettings(it) },
        if (homeAssistantApp) SidebarRow("app", T("pocket.haApp"), PHONE, leaves = true) { openHomeAssistantApp() } else null,
    )

    /** The Home Assistant app is on the phone, as this app last came to the front. */
    private var homeAssistantApp = false

    /** A sidebar that's on screen draws the app's rows again. */
    private fun drawSidebar() { page?.post(JSONObject().put("type", "config").put("config", around.config())) }

    private fun openHomeAssistantApp() {
        if (!HomeAssistantApp.open(this, currentUrl)) Toast.makeText(this, T("pocket.haApp.failed"), Toast.LENGTH_LONG).show()
    }

    private val updateFront: PocketUpdating.Front = object : PocketUpdating.Front {
        override fun start(intent: Intent) = resumed && runCatching { startActivity(intent) }.isSuccess
        override fun page() = prefs.homeId?.let { id -> shownPage()?.let { id to it } }
        override fun settings() { if (!menu.isOpen && finderFrame == null && pageShown) openSettings(null) }
        override fun rows() = drawSidebar()
    }

    private fun openSettings(from: SidebarPlace?) {
        tip?.goAway()
        HaAuth.ensureDashboards()
        HaAuth.ensureHomeName()
        val now = PocketSettings.Now(
            // The key store may be out, and the homes with it.
            home = { prefs.homes?.current ?: Home("", address = HomeAddress(prefs.haBase.orEmpty(), "")) },
            homes = { prefs.homes?.all.orEmpty() },
            dashboard = { DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, it) },
            vitro = prefs.vitroEnabled,
            version = BuildCommit.aboutVersion(runtime.build, BuildCommit.read(this)),
            homeAssistantApp = from == null && homeAssistantApp,
            anotherOpens = prefs.homes?.run { current?.let { signedInBeside(it.id) } } != null,
            updates = updates,
        )
        menu.open(PocketSettings(this, now, settingsLook(), settingsActions), from)
    }

    /** The dashboard's own colors, as the settings have them and what opens from them. */
    private fun settingsLook() = OverlayLook(prefs.haColors?.let { Themes.haPalette(it, prefs.haAccentChosen) } ?: NIGHT)

    private val settingsActions = object : PocketSettings.Actions {
        override fun back() { menu.back() }

        override fun openWith(option: String) {
            val list = Dashboards.latest.orEmpty()
            prefs.urlSetting = DashboardOptions.urlFor(option, prefs.urlSetting, prefs.settingBase, prefs.haUrl, list) ?: return
            menu.dismiss()
            left = null
            if (failed || pageGone) return open()
            auth.redirectGuard.onDashboardLoad()
            page?.loadHome(auth.externalize(prefs.url))
        }

        override fun drawWithVitro(on: Boolean) {
            prefs.vitroEnabled = on
            restart()
        }

        override fun openHomeAssistantApp() = this@PocketActivity.openHomeAssistantApp()
        override fun useAsWallPanel() {
            if (PocketMode.choose(this@PocketActivity, runtime, pocket = false)) return restart()
            toast(if (PanelAddress.needsHome(this@PocketActivity)) T("pocket.wall.notHome") else T("pocket.notDone"))
        }
        override fun signOut() = HaAuth.signOut("pocket-settings")
        override fun openHome(id: String) = changeHome { choose(id) }
        override fun addHome() = this@PocketActivity.addHome()
        override fun addresses() = showAddresses(settingsLook())
        override fun removeHome() = changeHome { if (prefs.homeId?.let(HaAuth::removeHome) == false) toast(T("pocket.homes.notRemoved")) }
    }

    // ---- several homes ([Homes])

    private var finder: HomeFinder? = null

    /** [finder] over the whole window, the loading screen too, and clear of Android's bars and the keyboard. */
    private var finderFrame: InsetFrame? = null
    private var hush: Hush? = null

    /** Whoever answers at the open home's address refused its sign-in: which house is this? Or it works again. */
    private val refusedListener: (Boolean) -> Unit = { refused ->
        if (refused) dropHold()
        if (refused && finder == null) findHome(HomeFinder.Why.REFUSED) else if (!refused && finder?.asking == true) closeFinder()
        showWayOut()
    }

    /** Over this activity, which stays as it is until someone has picked a home there ([letGo]). */
    private fun addHome() = PocketSetupActivity.addAnother(this)

    /** [HomeFinder] over everything: the way to another home where the side menu can't be. */
    private fun findHome(why: HomeFinder.Why) {
        swipe.stop()
        closeFinder()
        menu.finish()
        val homes = prefs.homes
        val look = OverlayLook(NIGHT)
        val view = HomeFinder(this, look, why, homes?.current, homes?.all.orEmpty(), addresses = loading.isStuck || asksHere, object : HomeFinder.Actions {
            override fun open(id: String) = changeHome { choose(id) }
            override fun signInAgain() = HaAuth.signInAgain { toast(T("pocket.notDone")) } // its login page comes as it's signed out
            override fun close() = closeFinder()
            override fun back() { @Suppress("DEPRECATION") onBackPressed() }
            override fun add() = addHome()
            override fun addresses() = showAddresses()
        })
        finder = view
        showOver(view, look)
    }

    /** [view] over everything ([finderFrame]), until [closeFinder]. */
    private fun showOver(view: View, look: OverlayLook) {
        // Android's bars lie over the frame from Android 15, and their signs are light here: under them it stays dark.
        val frame = InsetFrame(this).apply { setBackgroundColor(if (look.light) BACKGROUND else look.colors.bg); addView(view, FrameLayout.LayoutParams(-1, -1)) }
        finderFrame = frame
        addContentView(frame, FrameLayout.LayoutParams(-1, -1))
        frame.requestApplyInsets()
        hush = Hush.behind(frame)
        showWayOut()
    }

    /** The open home's [HomeAddresses], in the same place as [finder]. */
    private var addresses: HomeAddresses? = null
    private val homesChanged: () -> Unit = {
        addresses?.changed()
        if (visible && addresses == null) networkChanged() // an address the page is at may be out of use
    }

    /** The open home's Home Assistant is somewhere else now, at [url]: its login page there. The home stays as it is until someone signs in. */
    private fun signInThere(previous: HomeRoute?, route: HomeRoute) {
        dropHold()
        val url = route.url
        addressing = null // a page that still waits for the browser to know its address mustn't come over this one, which needs none
        closeFinder()
        if (deniedShown) {
            deniedShown = false
            handler.removeCallbacks(deniedRetry)
            unreached = false
            loading.startOver()
        }
        newPage()
        failed = false
        handler.removeCallbacks(retry)
        val login = auth.loginPageAt(url, route.where, route.address.plain, previous?.url)
        if (HaAuth.accessDenied != null) beginAccountSwitch()
        showConnecting(url)
        loaded = true
        openedAt = url
        openedFor = null
        page?.load(login)
    }

    private fun showAddresses(look: OverlayLook = OverlayLook(NIGHT)) {
        val id = prefs.homeId ?: return
        if (pageShown) stopChecks() // the order and eligible addresses can change while this is open
        swipe.stop()
        closeFinder()
        menu.finish()
        HaAuth.askAgain(id) // someone may have just set one there
        val view = HomeAddresses(this, look, { prefs.homes?.get(id) }, object : HomeAddresses.Actions {
            override fun check(where: Where, urls: List<String>, done: (HaAuth.Checked) -> Unit) = HaAuth.checkAddress(id, where, urls, done)
            override fun signInThere(previous: HomeRoute?, route: HomeRoute) = this@PocketActivity.signInThere(previous, route)
            override fun heard() = HaAuth.heardFrom(id)
            override fun inUse(): String? {
                val url = openedAt?.takeIf { pageShown && !failed && !pageGone && prefs.homeId == id } ?: return null
                val homes = prefs.homes ?: return null
                val h = homes.get(id) ?: return null
                return if (url == homes.reach(h)) h.base else url
            }

            override fun set(previous: HomeRoute?, route: HomeRoute): Boolean {
                val home = prefs.homes?.get(id) ?: return false
                if (previous != null && previous !in home.routes) return false
                if (previous?.url == home.base) {
                    changeHome { if (!HaAuth.moveHome(id, route.url, plain = route.address.plain)) toast(T("pocket.homes.notSaved")) }
                    return true
                }
                if (!save { it.replaceRoute(previous, route) }) return false
                HomeReach.retry()
                if (previous != null && previous.url != route.url) leaveNetwork()
                HaAuth.addressKept(id, route.url)
                return true
            }

            override fun shift(route: HomeRoute, by: Int) {
                if (save { it.shift(route.url, by) }) HomeReach.retry()
            }

            override fun forget(route: HomeRoute) {
                val h = prefs.homes?.get(id) ?: return
                if (route !in h.routes) return
                if (route.url == h.base) {
                    val next = h.routes.firstOrNull(h::canUseAlternate) ?: return
                    changeHome {
                        if (!HaAuth.moveHome(id, next.url, where = next.where, plain = next.address.plain, promote = true)) toast(T("pocket.homes.notSaved"))
                    }
                } else if (save {
                    val remaining = it.replaceRoute(route, null)
                    if (route.address.source == HomeFacts.SOURCE) remaining.copy(hiddenSuggestions = it.hiddenSuggestions + route.where)
                    else remaining
                }) {
                    HomeReach.retry()
                    leaveNetwork()
                    HaAuth.askAgain(id)
                }
            }

            override fun restoreSuggestions() {
                if (save { it.copy(hiddenSuggestions = emptySet()) }) HaAuth.askAgain(id)
            }

            override fun mayBeHere() = HomeNetwork.now(this@PocketActivity).takeIf { net ->
                prefs.homes?.get(id)?.let { h ->
                    h.routes.any { it.where == Where.AT_HOME && it.url.startsWith("http://") } && HomeReach.canConfirm(h, net)
                } == true
            }
            override fun here(on: HomeNetwork): Boolean {
                if (!HaAuth.stillOn(on)) return false
                closeFinder()
                imHome(on)
                return true
            }
            override fun vpn(home: Boolean) {
                save { it.copy(vpnHome = home) }
                leaveNetwork() // off: a page that's only here for that goes at once
            }
            override fun back() { @Suppress("DEPRECATION") onBackPressed() }
            private fun save(edit: (Home) -> Home): Boolean {
                val saved = prefs.homes?.change(id, edit) == true
                if (!saved) toast(T("pocket.homes.notSaved"))
                return saved
            }
        })
        addresses = view
        showOver(view, look)
    }

    private fun closeFinder() {
        val wasOpen = finderFrame != null
        hush?.end()
        hush = null
        finderFrame?.let { (it.parent as? ViewGroup)?.removeView(it) }
        finderFrame = null
        finder = null
        addresses = null
        showWayOut()
        if (wasOpen) resumeLostCheck()
    }

    /** Three fingers to the next home, or the one before. Not under the settings or [finder], which have ways of their own. */
    private val swipe by lazy {
        HomeSwipe(root.parent as ViewGroup, listOf(root, loading), beside = { step ->
            val all = prefs.homes?.all.orEmpty()
            val here = all.indexOfFirst { it.id == prefs.homeId }
            if (all.size < 2 || here < 0 || finderFrame != null || menu.isOpen) null
            else all[(here + step).mod(all.size)].let { it to all.names().getValue(it.id) }
        }, open = { changeHome { choose(it.id) } }, all = { findHome(if (HaAuth.homeRefused) HomeFinder.Why.REFUSED else HomeFinder.Why.OTHERS) })
    }

    private fun toast(words: String) = Toast.makeText(this, words, Toast.LENGTH_LONG).show()

    /**
     * Back from a login page: to the last home that's signed in, or to [HomeFinder], where nobody is signed in anywhere. A
     * home nobody ever signed in to is gone again ([changeHome]). False with someone signed in.
     */
    private fun leaveLogin(): Boolean {
        val state = HaAuth.authState
        if (state is AuthRead.Unavailable || (state as? AuthRead.Present)?.auth?.isFor(prefs.haBase) == true) return false
        val homes = prefs.homes ?: return false
        val here = homes.current ?: return false
        val next = homes.signedInBeside(here.id)
        when {
            next != null -> changeHome { HaAuth.openHome(next.id) }
            here.used -> findHome(HomeFinder.Why.LOGIN)
            else -> {
                changeHome { HaAuth.removeHome(here.id) }
                if (prefs.homeId != null) findHome(HomeFinder.Why.LOGIN) // with none left it's there already ([open])
            }
        }
        return true
    }

    /** The other way than waiting, on the loading screen ([PocketLoading.elsewhere]): the side menu isn't there then. */
    private fun leaveHome() = when {
        HaAuth.homeRefused -> findHome(HomeFinder.Why.REFUSED)
        prefs.homes?.all.orEmpty().size > 1 -> findHome(HomeFinder.Why.OTHERS)
        loading.isStuck -> showAddresses()
        else -> addHome()
    }

    /** Over Home Assistant's own page once it gave up on a refused sign-in: back to the question where this is. */
    private val backToQuestion by lazy {
        val ui = Glass(this)
        ui.ghost("").apply {
            visibility = View.GONE
            // Its own ground under the glass: that page may be white.
            background = LayerDrawable(arrayOf(ui.surface(999f, BACKGROUND, Color.TRANSPARENT), background))
            setOnClickListener { leaveHome() }
        }
    }

    /** With other homes the way out doesn't wait for the page to fail, which takes long where nothing answers at all. */
    private fun showWayOut() {
        val several = prefs.homes?.all.orEmpty().size > 1
        val refused = HaAuth.homeRefused
        val words = when {
            refused && several -> T("pocket.homes.which")
            refused -> T("pocket.homes.notHere")
            several -> T("pocket.homes.others")
            loading.isStuck -> T("pocket.addresses.title")
            else -> T("pocket.homes.otherAddress")
        }
        loading.asks(if (asksHere && finderFrame == null) T("pocket.reach.here") else null)
        val same = loading.isStuck && addsThere && !several && !refused
        loading.elsewhere(if (same) "" else words, offered = finderFrame == null && !same && (refused || unreached || several && loading.saysWhy))
        backToQuestion.text = words
        backToQuestion.visibility = if (finderFrame == null && refused && !loading.isShowing) View.VISIBLE else View.GONE
    }

    /** Once ever, on the first dashboard Vitro draws with a menu button: with a wider screen the sidebar already shows. */
    private fun showTip() {
        if (prefs.pocketTipShown || tip != null || runtime.engine.drawing() == null) return
        if ((root.width - root.paddingLeft - root.paddingRight) / cssPx() > SIDEBAR_SHOWS_PX) return
        prefs.pocketTipShown = true
        addTip()
    }

    /** Device px in one of the dashboard's: where its header, its menu button and its sidebar are. */
    private fun cssPx() = CssPx.scale(resources.displayMetrics.density, prefs.zoom)

    private fun addTip() {
        val px = cssPx()
        val view = PocketTip(this) { tip?.let(root::removeView); tip = null }
        tip = view
        root.addView(view, root.indexOfChild(menu), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = (HEADER_PX * px).toInt()
            marginStart = (TIP_START_PX * px).toInt()
        })
    }

    /** The tip did its job once someone reaches for the header it points at, and must not lie over the menu that opens. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        used()
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < root.paddingTop + HEADER_PX * cssPx()) tip?.goAway()
        val own = !handedOver && swipe.onTouch(event) {
            tip?.goAway()
            root.hideKeyboard() // it would stay up over the other home, or the list
            val over = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(over)
            over.recycle()
        }
        return own || super.dispatchTouchEvent(event)
    }

    // ---- the loading screen

    /** A page is on screen: a page change keeps it there, with [bar], and doesn't bring [loading] back. */
    private var pageShown = false

    /** The last load failed and [loading] says so. */
    private var failed = false

    /** The open home has failed to load, and nothing was on screen since: each new try starts without [failed]. */
    private var unreached = false

    /** When [retry] comes, in SystemClock.elapsedRealtime. */
    private var retryAt = 0L

    /** The page's process is gone, and nothing can load in it any more: the next [open] makes a new one. */
    private var pageGone = false

    /** Home Assistant's own launch screen is up on the page, and no "ready" yet. */
    private var frontendLoading = false
    private var loadedAt = 0L

    private val retry = Runnable {
        HomeReach.retry()
        // A new pass may start on a different origin. Give that address its own page.
        if (!signsInElsewhere && withHome { homes, home -> HomeReach.stale(this, homes, home) } == true) openThere()
        else open()
    }
    private val showBar = Runnable { if (!loading.isShowing && page?.showsLoading != true) bar.show() }
    private var drawn: Runnable? = null

    /** The page never said that it's drawn: show it as it is, later while Home Assistant's frontend is still starting. */
    private val showAnyway: Runnable = object : Runnable {
        override fun run() {
            if (deniedShown) return
            val left = MainActivity.LAUNCH_FALLBACK_MS - (SystemClock.uptimeMillis() - loadedAt)
            if (frontendLoading && left > 0) { handler.postDelayed(this, left); return }
            page?.post(JSONObject().put("type", "revealLaunch"))
            reveal("timeout", shown = !FrontendUrls.isAuthorizePage(currentUrl, auth.loginBase))
        }
    }
    private var currentUrl: String? = null

    private fun showConnecting(url: String) = cover { loading.connecting(prefs.shownHome(url)) }

    private fun cover(show: () -> Unit) {
        menu.finish()
        pageShown = false
        hideBar()
        show()
        showWayOut()
    }

    private fun hideBar() {
        handler.removeCallbacks(showBar)
        bar.hide()
    }

    private fun waitForPage() {
        loadedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(showAnyway)
        handler.postDelayed(showAnyway, MainActivity.READY_FALLBACK_MS)
    }

    /** The page is on screen. [shown]: one to keep there through the next page change, so not a login page. */
    private fun reveal(why: String, shown: Boolean) {
        if (deniedShown) return
        frontendLoading = false
        unreached = false
        asksHere = false
        if (shown) {
            left = null
            if (!disconnected) withHome { homes, home -> HomeReach.connected(homes, home, HomeNetwork.now(this), openedAt) }
        }
        failed = false // Vitro connects again by itself: the page is here, and a try still waiting would load it over
        handler.removeCallbacks(retry)
        handler.removeCallbacks(showAnyway)
        pageShown = shown
        checkLater(if (disconnected) LOST_GRACE_MS else checkAfter)
        addresses?.changed()
        hideBar()
        if (loading.isShowing) Log.i(TAG, "Pocket: page shown ($why)")
        loading.hide()
        liftCurtain()
        showWayOut()
    }

    /** Keep this home's last frame over a short reload. Never wait for a picture when the page has to close. */
    private fun replace(move: HomePicker.Replacement) {
        val source = shownPage()
        fun canHold() = source != null && source == shownPage() && !loading.isShowing && curtain == null &&
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
        fun proceed(frame: Bitmap?) {
            if (!resumed || !move.select()) {
                frame?.recycle()
                checkLater()
                return
            }
            if (frame != null) {
                if (canHold()) {
                    loading.covered = true
                    drawCurtain(PageHold(this).apply { show(frame) })
                    val picture = curtain
                    held = picture
                    handler.postDelayed({ if (curtain === picture) liftCurtain() }, PocketLoading.SLOW_MS)
                } else frame.recycle()
            }
            checkAfter = RECHECK_MS
            openThere(prepared = true)
        }
        if (!resumed || !canHold()) return proceed(null)
        val timeout = Runnable { pendingPicture = null; proceed(null) }
        pendingPicture = timeout
        handler.postDelayed(timeout, MainActivity.HOLD_CAPTURE_MS)
        PageCapture.capture(page) { frame ->
            if (pendingPicture !== timeout) frame?.recycle() else {
                cancelPicture()
                proceed(frame)
            }
        }
    }

    private fun cancelPicture() {
        pendingPicture?.let(handler::removeCallbacks)
        pendingPicture = null
    }

    /** Also remove a fading frame immediately on pause, account change or loss of access. */
    private fun dropHold() {
        cancelPicture()
        val v = held ?: return
        held = null
        if (curtain === v) {
            curtain = null
            loading.covered = false
        }
        v.animate().cancel()
        (v.parent as? ViewGroup)?.removeView(v)
    }

    /** Keeps [picture] over everything until [liftCurtain], with a bar over it that says a slow start is still one. */
    private fun drawCurtain(picture: View) {
        val slow = LoadingBar(this)
        curtain = InsetFrame(this).apply {
            setBackgroundColor(BACKGROUND)
            addView(picture, FrameLayout.LayoutParams(-1, -1))
            addView(slow, FrameLayout.LayoutParams(-1, barHeight, Gravity.TOP))
        }.also { addContentView(it, FrameLayout.LayoutParams(-1, -1)) }
        val cover = curtain
        handler.postDelayed({ if (curtain === cover) slow.show() }, CURTAIN_BAR_MS)
    }

    private fun liftCurtain() {
        val v = curtain ?: return
        curtain = null
        loading.covered = false
        v.animate().alpha(0f).setDuration(300).withEndAction {
            if (held === v) held = null
            (v.parent as? ViewGroup)?.removeView(v)
        }.start()
    }

    /** The page that said it's drawn failed, went or starts over: what covers the next one stays. */
    private fun notDrawnAfterAll() {
        drawn?.let(handler::removeCallbacks)
        drawn = null
    }

    private fun hasNetwork() = getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    // ---- what the page reports

    /**
     * One page's way to [pageHost], until it's [closed]. A page is one home's ([PageAuth.home]): what a closed one still had
     * to say or ask must not count for the home that's open by then.
     */
    private class PageOfItsHome(private val host: PageHost) : PageHost by host {
        var closed = false
        override val openDirections: ((Double, Double) -> Boolean)?
            get() = if (closed) null else host.openDirections?.let { open ->
                { lat, lon -> !closed && open(lat, lon) }
            }
        override fun redirect(url: String) = if (closed) null else host.redirect(url)
        override fun trusts(url: String) = !closed && host.trusts(url)
        override fun onPageStart(url: String) { if (!closed) host.onPageStart(url) }
        override fun onPageStop(success: Boolean) { if (!closed) host.onPageStop(success) }
        override fun onDashboardConnection(connected: Boolean) { if (!closed) host.onDashboardConnection(connected) }
        override fun onFirstPaint() { if (!closed) host.onFirstPaint() }
        override fun onLocationChange(url: String?) { if (!closed) host.onLocationChange(url) }
        override fun onContentGone(killed: Boolean) { if (!closed) host.onContentGone(killed) }
        override fun onBlocked(reason: String) { if (!closed) host.onBlocked(reason) }
        override val onUnavailable get() = host.onUnavailable?.let { tell -> { what: PageHost.Unavailable -> if (!closed) tell(what) } }
        override fun onFullScreen(leave: (() -> Unit)?) { if (!closed) host.onFullScreen(leave) }
        override fun onConnect(port: PagePort) { if (!closed) host.onConnect(port) }
        override fun onPortMessage(port: PagePort, message: JSONObject) { if (!closed) host.onPortMessage(port, message) }
    }

    private var thisPage: PageOfItsHome? = null
    private val outings = PageOutings({ if (visible) toast(it) }, ::reopenPage)

    /** What was asked for last is a link that failed: what opens next takes its place ([Page.loadInstead]). */
    private var deadLink = false

    /** The page a failed link was on, again: at the address it has, unless the home is reached at another one by now. */
    private fun reopenPage() {
        if (HaAuth.homeRefused) return // someone is asked where this is
        deadLink = true
        if (withHome { homes, home -> HomeReach.stale(this, homes, home) } == true && visible) return openThere()
        left = shownPage() ?: left
        stopChecks()
        showConnecting(prefs.url)
        if (visible) openSelected() else failed = true // nobody is looking: as it comes back ([onStart])
    }

    /** [url] is no address of the open home's, and no part of a sign-in: a link someone followed. */
    private fun leadsOut(url: String) = url.startsWith("http") && HaAuth.signedIn && !signsInElsewhere && !auth.switchingAccount &&
        !HaAuth.homeRefused && HaAuth.accessDenied == null && !FrontendUrls.sameOrigin(url, openedAt) && withHome { homes, home -> !homes.owns(home, url) } == true

    private fun canOpenDirections(): Boolean {
        if (!resumed || handedOver || isFinishing) return false
        val lock = getSystemService(android.app.KeyguardManager::class.java) ?: return false
        return !lock.isKeyguardLocked && !lock.isDeviceLocked
    }

    private val pageHost = object : PageHost {
        override fun sidebarRows() = this@PocketActivity.sidebarRows()
        private val launchDirections = { lat: Double, lon: Double ->
            canOpenDirections() && openPocketDirections(lat, lon, ::startActivity)
        }
        override val openDirections get() = launchDirections.takeIf { canOpenDirections() }
        override fun trusts(url: String) = TrustedPages.trusts(url, HaAuth.signedInBase, prefs.secureHosts())
        override fun redirect(url: String): String? = auth.redirect(url)
        override fun onTyped() = resetSwitchIdle()
        override fun onConnect(port: PagePort) = messages.onConnect(port)
        override fun onPortMessage(port: PagePort, message: JSONObject) {
            if (message.optString("type") != "dashboardConnection") return messages.onMessage(message, port)
            if (!port.topLevel || !FrontendUrls.sameOrigin(port.url, openedAt)) return
            onDashboardConnection(message.opt("connected") as? Boolean ?: return)
        }
        override fun onLocationChange(url: String?) { currentUrl = url }

        /** Nothing else in the app records in Pocket, so a camera's talk button has the microphone to itself. */
        override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
            ready(resumed)
            return {}
        }

        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) {
            val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) return answer(true)
            permissionAnswer?.invoke(false)
            permissionAnswer = answer
            requestPermissions(missing.toTypedArray(), REQ_PAGE)
        }

        override fun onPageStart(url: String) {
            if (deniedShown) return
            notDrawnAfterAll()
            handler.removeCallbacks(retry)
            handler.removeCallbacks(showAnyway)
            failed = false
            frontendLoading = false
            outings.started(over = pageShown && !loading.isShowing, out = leadsOut(url))
            if (!url.startsWith("http")) return
            if (held != null && (!FrontendUrls.sameOrigin(url, openedAt) || FrontendUrls.isAuthorizePage(url, openedAt))) dropHold()
            if (auth.redirectGuard.loopBroken && FrontendUrls.isAuthorizePage(url, auth.loginBase)) return
            if (pageShown && !loading.isShowing) {
                handler.removeCallbacks(showBar)
                handler.postDelayed(showBar, MainActivity.LOADING_BAR_DELAY_MS)
            } else {
                showConnecting(url)
            }
        }

        override fun onDashboardConnection(connected: Boolean) {
            if (disconnected == !connected) return
            disconnectedAt = if (connected) null else SystemClock.elapsedRealtime()
            checkAfter = RECHECK_MS
            if (!pageShown) return
            stopChecks()
            if (connected) withHome { homes, home ->
                HomeReach.connected(homes, home, HomeNetwork.now(this@PocketActivity), openedAt)
            }
            checkLater(if (connected) RECHECK_MS else LOST_GRACE_MS)
        }

        override fun onFirstPaint() { if (!deniedShown) waitForPage() }

        override fun onPageStop(success: Boolean) {
            if (deniedShown) return
            val failedLink = outings.stopped(success)
            if (success) return waitForPage()
            notDrawnAfterAll()
            handler.removeCallbacks(showAnyway)
            if (failedLink) return hideBar()
            if (loading.isStuck) return // it's been said, and someone is asked
            if (!signsInElsewhere && !auth.switchingAccount && !HaAuth.homeRefused && HaAuth.accessDenied == null &&
                withHome { homes, home -> HomeReach.silent(this@PocketActivity, homes, home) } == true
            ) {
                Log.i(TAG, "Pocket: nobody answers there, trying the next address")
                val failedPage = thisPage
                if (visible) handler.post { if (visible && thisPage === failedPage) openThere() } else failed = true
                return
            }
            // Vitro also says it for each try of its own connection, seconds apart: the countdown goes on from where it is.
            val counting = failed && visible && SystemClock.elapsedRealtime() < retryAt
            failed = true
            unreached = true
            showWayOut()
            if (counting) return
            Log.i(TAG, "Pocket: the page didn't load${if (hasNetwork()) "" else ", no network"}")
            liftCurtain()
            retryAt = SystemClock.elapsedRealtime() + RETRY_MS
            cover(::sayUnreachable)
            handler.removeCallbacks(askWhere)
            if (visible && withHome { homes, home -> HomeReach.mayBeHome(this@PocketActivity, homes, home) } == true) listen() // it may have missed it
            handler.postDelayed(askWhere, ASKS_AFTER_MS)
            handler.removeCallbacks(retry)
            if (visible) handler.postDelayed(retry, RETRY_MS) // else as it comes back ([onStart])
        }

        override val onUnavailable = outings::unavailable
        override fun onFullScreen(leave: (() -> Unit)?) = outings.fullScreen(leave)

        override fun onContentGone(killed: Boolean) {
            notDrawnAfterAll()
            outings.over()
            Log.w(TAG, "Pocket: the page's process ${if (killed) "was ended" else "crashed"}; starting it over")
            handler.post {
                pageGone = true
                noteReader()
                handler.removeCallbacks(showAnyway) // it's about the page that went
                showConnecting(prefs.url)
                if (visible) open() // in the background, Android would only end it again: as it comes back
            }
        }

        override fun onBlocked(reason: String) { handler.post { reveal("blocked", shown = false) } }
    }

    private val around = object : PageAuth.Host, PageMessages.Host {
        override fun post(block: () -> Unit) { handler.post(block) }
        override val alive get() = !isDestroyed
        /** Not over a load that failed, a page that's gone, or the denied screen: there's nothing to show, and [open] still has to come. */
        override fun stopWaiting(reason: String) { if (!deniedShown && !failed && !pageGone) reveal(reason, shown = false) }
        override fun signInFinishing(url: String) = showConnecting(url)
        override fun signInFailed(loginPage: String?) {
            if (deniedShown) return HaAuth.accessDenied?.let(::showAccessDenied) ?: Unit // the switch ended meanwhile: in place of [signInFinishing]'s words
            if (loginPage != null) page?.load(loginPage)
            else if (!pageGone && auth.lostLogin) {
                closeForNow()
                networkChanged()
            }
        }

        /** What a panel's sensors say: a phone in front of someone has nothing to add. */
        override fun state(): JSONObject = JSONObject().put("presence", true).put("proximityRaw", JSONObject.NULL)
            .put("lux", JSONObject.NULL).put("screenOn", true).put("voice", "off")

        override fun config(): JSONObject = JSONObject().put("hideHeader", false).put("hideSidebar", false).put("pageStorage", keepsPageStorage)
            .put("settingsScreen", true).put("watchConnection", true)
        override val keepsPageStorage get() = runtime.engine.keepsPageStorage
        override fun launching() { frontendLoading = true }
        override fun openSettings() = openSettings(null)

        override fun ready(why: String, settleMs: Long, signInPage: Boolean) {
            if (deniedShown) return
            notDrawnAfterAll()
            val show = Runnable {
                drawn = null
                if (deniedShown) return@Runnable
                reveal("ready, ${why.ifEmpty { "page" }}", shown = !signInPage)
                VitroSentinel.pageDrawn()
                if (!signInPage) loading.afterwards { if (!isDestroyed) showTip() } // a tap meant for this screen would dismiss it
                if (!signInPage) arrived?.let { arrived = null; loading.afterwards { if (!isDestroyed) say(it) } }
                if (!signInPage) { HaAuth.ensureHomeName(); HaAuth.lookAround(); updates?.shown() } // where else it answers, for the day someone is out, and whether this is home
            }
            drawn = show
            handler.postDelayed(show, settleMs.coerceIn(0L, SETTLE_MAX_MS))
        }
    }

    // ---- Android's permissions, only when a page needs one (the microphone for Assist, say)

    private var permissionAnswer: ((Boolean) -> Unit)? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PAGE) return
        val answer = permissionAnswer
        permissionAnswer = null
        answer?.invoke(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
    }

    companion object {
        private const val TAG = "Glassworks"
        internal const val BACKGROUND = 0xFF0A0B0F.toInt()
        private const val LOST_GRACE_MS = 1_500L
        private const val RECHECK_MS = HomePicker.RECHECK_MS
        private const val MAX_RECHECK_MS = 30 * RECHECK_MS

        /** The settings' colors until the dashboard has said its own: the panel's own screens'. */
        private val NIGHT = Themes.Palette(Glass.SKY, Glass.VIOLET, Glass.BG)
        private const val MODE_PANEL = "panel"
        private const val REQ_PAGE = 1
        private const val RETRY_MS = 10_000L

        private const val CURTAIN_BAR_MS = 1_500L
        private const val SETTLE_MAX_MS = 1_000L
        private const val UNTOUCHED_MS = 5_000L

        /** After this long without anything, nobody is at the loading screen. */
        private const val USING_MS = 10_000L

        /** [say], over what Home Assistant has at the bottom. */
        private const val WORD_BOTTOM_DP = 28
        private const val ASKS_AFTER_MS = 3_000L

        /** Home Assistant's narrow layout, with a menu button and no sidebar beside the page, up to this width. */
        private const val SIDEBAR_SHOWS_PX = 870

        /** The tip hangs from Home Assistant's 56 px header, its point under the menu button's middle. */
        private const val HEADER_PX = 52
        private const val TIP_START_PX = 4

        /** [backToQuestion], clear of what Home Assistant has at the bottom of that page. */
        private const val QUESTION_BOTTOM_DP = 112

        /** The home that's open is drawn by the other engine. Not for a login page, which either one shows: once someone is signed in. */
        internal fun otherEngine(runtime: GlassworksRuntime, prefs: KioskPrefs): Boolean =
            prefs.homes?.current != null && HaAuth.signedIn && runtime.engine.started != null && // no page yet: the next one is the engine's first
                (runtime.engine.drawing() != null) != prefs.vitroEnabled

        /** The one that's up, or waits under the setup while a home is added. */
        private var up: WeakReference<PocketActivity>? = null

        /** One waits under the setup, with its page as someone left it. */
        internal val waits get() = up?.get()?.isFinishing == false

        /** The setup is about to open a page, or another home: this one's page closes, and it goes. */
        internal fun letGo() {
            val a = up?.get() ?: return
            a.end()
            a.handedOver = true // nothing of it is left to end or to come back to
            a.finish()
        }

        // The sidebar rows' icons, on a 24-unit grid: the stack of plates, an arrow down to a line, and a phone.
        private const val STACK = "M12,2.5L21.5,7.8L12,13.1L2.5,7.8ZM2.5,11.2L12,16.5L21.5,11.2V13.4L12,18.7L2.5,13.4ZM2.5,15.6L12,20.9L21.5,15.6V17.8L12,23.1L2.5,17.8Z"
        private const val UPDATE = "M12,3L12,3A1,1,0,0,1,13,4V12.6L16.3,9.3L17.7,10.7L12,16.4L6.3,10.7L7.7,9.3L11,12.6V4A1,1,0,0,1,12,3ZM5,18H19V20H5Z"
        private const val PHONE = "M8,2H16A2,2,0,0,1,18,4V20A2,2,0,0,1,16,22H8A2,2,0,0,1,6,20V4A2,2,0,0,1,8,2ZM8,5V18H16V5ZM10.5,19.5V20.5H13.5V19.5Z"

        /** Ends this process ([restart]); tests see it instead. */
        internal var exit: () -> Unit = { exitProcess(0) }
    }
}
