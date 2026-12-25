/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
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
import android.widget.FrameLayout
import android.widget.Toast
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.RestartActivity
import dev.glassworks.VitroSentinel
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.TrustedPages
import dev.glassworks.glassworksRuntime
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.page.PageAuth
import dev.glassworks.page.PageMessages
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.settings.CoreSettings
import dev.glassworks.setup.LoadingBar
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.OverlayLook
import org.json.JSONObject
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

    /** Someone can see the app: only then does it load anything. */
    private var visible = false

    /** The app isn't in Pocket mode: this activity only opened the wall panel's ([onCreate]). */
    private var handedOver = false

    private val auth by lazy { PageAuth(prefs, around) }
    private val messages by lazy { PageMessages(this, prefs, auth, around) }

    /** The sign-in changed: a new page, so that Back from the dashboard leaves the app and never reaches the login page. */
    private val authListener: (Boolean) -> Unit = { signedIn ->
        Log.i(TAG, "Pocket: ${if (signedIn) "signed in" else "signed out"}")
        auth.redirectGuard.reset()
        showConnecting(prefs.url)
        newPage()
        open()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PocketMode.on(this)) {
            // The settings were wiped, or a stale icon: the panel's entry back on, and the panel, or the question which it is.
            val asks = FirstRun.open(this)
            Log.i(TAG, "Pocket: not the app's mode, ${if (asks) "asking" else "opening the panel"}")
            handedOver = true
            if (!asks) runtime.app.pocket?.let { PocketMode.syncEntries(this, it) }
            startActivity(Intent(this, if (asks) PocketSetupActivity::class.java else runtime.components.mainActivity))
            finish()
            return
        }
        prefs = KioskPrefs(this)
        HaAuth.init(this)
        Language.refresh()
        if (prefs.takeVitroOffNotice()) Toast.makeText(this, CoreSettings.VITRO_OFF_NOTICE, Toast.LENGTH_LONG).show()
        // 8 bits per channel, as the panel's: gradients band on an RGB565 surface.
        window.setFormat(PixelFormat.RGBA_8888)
        loading = PocketLoading(this, page = { page?.view }, tryNow = ::tryNow)
        bar = LoadingBar(this)
        root = InsetFrame(this).apply { setBackgroundColor(BACKGROUND) }
        menu = PocketMenu(this)
        newPage()
        root.addView(menu, FrameLayout.LayoutParams(-1, -1))
        val barHeight = (LoadingBar.HEIGHT_DP * resources.displayMetrics.density).toInt().coerceAtLeast(2)
        root.addView(bar, FrameLayout.LayoutParams(-1, barHeight, Gravity.TOP))
        setContentView(root)
        addContentView(loading, FrameLayout.LayoutParams(-1, -1)) // over the whole screen, Android's bars too
        val picture = PocketSetupActivity.takeCurtain(this)
        loading.covered = picture != null
        loading.startFrom(this, splash = lastNonConfigurationInstance == null && picture == null)
        picture?.let { drawCurtain(it, barHeight) }
        showConnecting(prefs.url)
        HaAuth.addListener(authListener)
        // Android keeps the first start's intent: restored later, it has been applied and may be out of date.
        if (savedInstanceState != null || !applyIntent(intent)) open()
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
        val before = prefs.engineStart() to prefs.vitroEnabled
        if (url != null) {
            val old = prefs.urlSetting
            prefs.urlSetting = url
            if (prefs.haBase == null) { // "auto" with nothing found: Pocket has no screen to ask on
                Log.w(TAG, "Pocket: Home Assistant isn't known at that address yet; the dashboard stays")
                prefs.urlSetting = old
            }
        }
        prefs.vitroEnabled = vitro
        val engineChanged = before != prefs.engineStart() to prefs.vitroEnabled
        if ((panel && PocketMode.choose(this, runtime, pocket = false)) || engineChanged) {
            // Posted: only an activity in front may start the app again, and a cold start isn't there yet.
            handler.post(::restart)
            return true
        }
        if (url != null) open()
        return url != null
    }

    /** The app starts again in a new process, in its mode: the engine reads the mode and its settings once. */
    private fun restart() = runtime.engine.beforeRestart {
        VitroSentinel.restarting()
        RestartActivity.start(this, PocketMode.activity(this, runtime))
        finishAffinity()
        exit()
    }

    /** An empty page with no history, under everything else, in place of the one there was. */
    private fun newPage() {
        notDrawnAfterAll()
        menu.finish() // it's over the old page's sidebar
        pageGone = false
        page?.let { root.removeView(it.view); it.close() }
        page = runtime.engine.open(this, pageHost, BACKGROUND).also { root.addView(it.view, 0, FrameLayout.LayoutParams(-1, -1)) }
    }

    /**
     * The dashboard, or Home Assistant's login page while nobody is signed in to that Home Assistant, in a new page if the
     * last one's process is gone.
     */
    private fun open() {
        if (pageGone) newPage()
        val p = page ?: return
        handler.removeCallbacks(retry)
        failed = false
        val login = if (HaAuth.signedIn) null else auth.loginPage()
        if (login != null) {
            VitroSentinel.setupShown() // no dashboard on this start
            p.load(login)
            return
        }
        val url = prefs.url
        if (url.isEmpty()) {
            Log.w(TAG, "Pocket: no dashboard address")
            return
        }
        auth.redirectGuard.onDashboardLoad()
        p.load(auth.externalize(url))
    }

    /** At once, on a page of its own: the old one's connection may be waiting up to 10 s before its next try. */
    private fun tryNow() {
        newPage()
        open()
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (!handedOver && homeAssistantApp != (HomeAssistantApp.installed(this) != null)) {
            homeAssistantApp = !homeAssistantApp
            page?.post(JSONObject().put("type", "config").put("config", around.config())) // a sidebar beside the page draws its rows again
        }
        // Back in front with the last load failed, or the page gone: now, not at the end of a wait nobody saw.
        if (!handedOver && (failed || pageGone)) open()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        VitroSentinel.checkStable()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        visible = false
        tip?.goAway()
        handler.removeCallbacks(retry) // nobody is looking: no more tries until someone is
        if (!isChangingConfigurations) VitroSentinel.leftScreen()
    }

    override fun onDestroy() {
        if (!handedOver) {
            HaAuth.removeListener(authListener)
            handler.removeCallbacksAndMessages(null)
            page?.close()
            page = null
        }
        super.onDestroy()
    }

    /**
     * Back through the page, then out of the app, which stays warm behind the launcher: opening it again is instant.
     * Signed out there's only Home Assistant's login page: Vitro would go back from it to the dashboard, which nobody is
     * signed in to.
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (menu.back()) return
        val p = page
        if (HaAuth.signedIn && p?.canGoBack == true) p.goBack() else moveTaskToBack(true)
    }

    // ---- the app's own part of Home Assistant's sidebar

    /** Vitro draws them in its sidebar. In the browser, Home Assistant has a row of its own for the settings (`settingsScreen`). */
    private fun sidebarRows() = listOfNotNull(
        SidebarRow("settings", T("pocket.glassworks"), STACK) { openSettings(it) },
        if (homeAssistantApp) SidebarRow("app", T("pocket.haApp"), PHONE, leaves = true) { openHomeAssistantApp() } else null,
    )

    /** The Home Assistant app is on the phone, as this app last came to the front. */
    private var homeAssistantApp = false

    private fun openHomeAssistantApp() {
        if (!HomeAssistantApp.open(this, currentUrl)) Toast.makeText(this, T("pocket.haApp.failed"), Toast.LENGTH_LONG).show()
    }

    private fun openSettings(from: SidebarPlace?) {
        tip?.goAway()
        HaAuth.ensureDashboards()
        val now = PocketSettings.Now(
            home = prefs.shownHost(prefs.url),
            dashboard = { DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, it) },
            vitro = prefs.vitroEnabled,
            version = runtime.build.shown,
            homeAssistantApp = from == null && homeAssistantApp,
        )
        menu.open(PocketSettings(this, now, OverlayLook(prefs.haColors ?: NIGHT), settingsActions), from)
    }

    private val settingsActions = object : PocketSettings.Actions {
        override fun back() { menu.back() }

        override fun openWith(option: String) {
            val list = Dashboards.latest.orEmpty()
            prefs.urlSetting = DashboardOptions.urlFor(option, prefs.urlSetting, prefs.settingBase, prefs.haUrl, list) ?: return
            menu.dismiss()
            if (failed || pageGone) return open()
            auth.redirectGuard.onDashboardLoad()
            page?.loadHome(auth.externalize(prefs.url))
        }

        override fun drawWithVitro(on: Boolean) {
            prefs.vitroEnabled = on
            restart()
        }

        override fun openHomeAssistantApp() = this@PocketActivity.openHomeAssistantApp()
        override fun useAsWallPanel() { if (PocketMode.choose(this@PocketActivity, runtime, pocket = false)) restart() }
        override fun signOut() = HaAuth.signOut("pocket-settings")
    }

    /** Once ever, on the first dashboard Vitro draws with a menu button: with a wider screen the sidebar already shows. */
    private fun showTip() {
        if (prefs.pocketTipShown || tip != null || runtime.engine.drawing() == null) return
        if (resources.configuration.screenWidthDp > SIDEBAR_SHOWS_DP) return
        prefs.pocketTipShown = true
        addTip()
    }

    private fun addTip() {
        val dp = resources.displayMetrics.density
        val view = PocketTip(this) { tip?.let(root::removeView); tip = null }
        tip = view
        root.addView(view, root.indexOfChild(menu), FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = (HEADER_DP * dp).toInt()
            marginStart = (TIP_START_DP * dp).toInt()
        })
    }

    /** The tip did its job once someone reaches for the header it points at, and must not lie over the menu that opens. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && event.y < root.paddingTop + HEADER_DP * resources.displayMetrics.density) tip?.goAway()
        return super.dispatchTouchEvent(event)
    }

    // ---- the loading screen

    /** A page is on screen: a page change keeps it there, with [bar], and doesn't bring [loading] back. */
    private var pageShown = false

    /** The last load failed and [loading] says so. */
    private var failed = false

    /** When [retry] comes, in SystemClock.elapsedRealtime. */
    private var retryAt = 0L

    /** The page's process is gone, and nothing can load in it any more: the next [open] makes a new one. */
    private var pageGone = false

    /** Home Assistant's own launch screen is up on the page, and no "ready" yet. */
    private var frontendLoading = false
    private var loadedAt = 0L

    private val retry = Runnable { open() }
    private val showBar = Runnable { if (!loading.isShowing && page?.showsLoading != true) bar.show() }
    private var drawn: Runnable? = null

    /** The page never said that it's drawn: show it as it is, later while Home Assistant's frontend is still starting. */
    private val showAnyway: Runnable = object : Runnable {
        override fun run() {
            val left = MainActivity.LAUNCH_FALLBACK_MS - (SystemClock.uptimeMillis() - loadedAt)
            if (frontendLoading && left > 0) { handler.postDelayed(this, left); return }
            page?.post(JSONObject().put("type", "revealLaunch"))
            reveal("timeout", shown = !FrontendUrls.isAuthorizePage(currentUrl, prefs.haBase))
        }
    }
    private var currentUrl: String? = null

    private fun showConnecting(url: String) = cover { loading.connecting(prefs.shownHost(url)) }

    private fun cover(show: () -> Unit) {
        menu.finish()
        pageShown = false
        hideBar()
        show()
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
        frontendLoading = false
        failed = false // Vitro connects again by itself: the page is here, and a try still waiting would load it over
        handler.removeCallbacks(retry)
        handler.removeCallbacks(showAnyway)
        pageShown = shown
        hideBar()
        if (loading.isShowing) Log.i(TAG, "Pocket: page shown ($why)")
        loading.hide()
        liftCurtain()
    }

    /** Keeps [picture] over everything until [liftCurtain], with a bar over it that says a slow start is still one. */
    private fun drawCurtain(picture: View, barHeight: Int) {
        val slow = LoadingBar(this)
        curtain = InsetFrame(this).apply {
            setBackgroundColor(BACKGROUND)
            addView(picture, FrameLayout.LayoutParams(-1, -1))
            addView(slow, FrameLayout.LayoutParams(-1, barHeight, Gravity.TOP))
        }.also { addContentView(it, FrameLayout.LayoutParams(-1, -1)) }
        handler.postDelayed({ if (curtain != null) slow.show() }, CURTAIN_BAR_MS)
    }

    private fun liftCurtain() {
        val v = curtain ?: return
        curtain = null
        loading.covered = false
        v.animate().alpha(0f).setDuration(300).withEndAction { (v.parent as? ViewGroup)?.removeView(v) }.start()
    }

    /** The page that said it's drawn failed, went or starts over: what covers the next one stays. */
    private fun notDrawnAfterAll() {
        drawn?.let(handler::removeCallbacks)
        drawn = null
    }

    private fun hasNetwork() = getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    // ---- what the page reports

    private val pageHost = object : PageHost {
        override fun sidebarRows() = this@PocketActivity.sidebarRows()
        override fun trusts(url: String) = TrustedPages.trusts(url, HaAuth.signedInBase, prefs.secureHosts())
        override fun redirect(url: String): String? = auth.redirect(url)
        override fun onConnect(port: PagePort) = messages.onConnect(port)
        override fun onPortMessage(port: PagePort, message: JSONObject) = messages.onMessage(message, port)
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
            notDrawnAfterAll()
            handler.removeCallbacks(retry)
            handler.removeCallbacks(showAnyway)
            failed = false
            frontendLoading = false
            if (!url.startsWith("http")) return
            if (auth.redirectGuard.loopBroken && FrontendUrls.isAuthorizePage(url, prefs.haBase)) return
            if (pageShown && !loading.isShowing) {
                handler.removeCallbacks(showBar)
                handler.postDelayed(showBar, MainActivity.LOADING_BAR_DELAY_MS)
            } else {
                showConnecting(url)
            }
        }

        override fun onFirstPaint() = waitForPage()

        override fun onPageStop(success: Boolean) {
            if (success) return waitForPage()
            notDrawnAfterAll()
            handler.removeCallbacks(showAnyway)
            // Vitro also says it for each try of its own connection, seconds apart: the countdown goes on from where it is.
            val counting = failed && visible && SystemClock.elapsedRealtime() < retryAt
            failed = true
            if (counting) return
            Log.i(TAG, "Pocket: the page didn't load${if (hasNetwork()) "" else ", no network"}")
            liftCurtain()
            retryAt = SystemClock.elapsedRealtime() + RETRY_MS
            cover { loading.unreachable(prefs.shownHost(currentUrl ?: prefs.url), retryAt) }
            handler.removeCallbacks(retry)
            if (visible) handler.postDelayed(retry, RETRY_MS) // else as it comes back ([onStart])
        }

        override fun onContentGone(killed: Boolean) {
            notDrawnAfterAll()
            Log.w(TAG, "Pocket: the page's process ${if (killed) "was ended" else "crashed"}; starting it over")
            handler.post {
                pageGone = true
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
        /** Not over a load that failed or a page that's gone: there's nothing to show, and [open] still has to come. */
        override fun stopWaiting(reason: String) { if (!failed && !pageGone) reveal(reason, shown = false) }
        override fun signInFinishing(url: String) = showConnecting(url)
        override fun signInFailed(loginPage: String?) { loginPage?.let { page?.load(it) } }

        /** What a panel's sensors say: a phone in front of someone has nothing to add. */
        override fun state(): JSONObject = JSONObject().put("presence", true).put("proximityRaw", JSONObject.NULL)
            .put("lux", JSONObject.NULL).put("screenOn", true).put("voice", "off")

        override fun config(): JSONObject = JSONObject().put("hideHeader", false).put("hideSidebar", false).put("pageStorage", keepsPageStorage)
            .put("settingsScreen", true)
        override val keepsPageStorage get() = runtime.engine.keepsPageStorage
        override fun launching() { frontendLoading = true }
        override fun openSettings() = openSettings(null)

        override fun ready(why: String, settleMs: Long, signInPage: Boolean) {
            notDrawnAfterAll()
            val show = Runnable {
                drawn = null
                reveal("ready, ${why.ifEmpty { "page" }}", shown = !signInPage)
                VitroSentinel.pageDrawn()
                if (!signInPage) loading.afterwards { if (!isDestroyed) showTip() } // a tap meant for this screen would dismiss it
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
        private const val BACKGROUND = 0xFF0A0B0F.toInt()
        /** The settings' colors until the dashboard has said its own: the panel's own screens'. */
        private val NIGHT = Themes.Palette(Glass.SKY, Glass.VIOLET, Glass.BG)
        private const val MODE_PANEL = "panel"
        private const val REQ_PAGE = 1
        private const val RETRY_MS = 10_000L

        private const val CURTAIN_BAR_MS = 1_500L
        private const val SETTLE_MAX_MS = 1_000L

        /** Home Assistant's narrow layout, with a menu button and no sidebar beside the page, up to this width. */
        private const val SIDEBAR_SHOWS_DP = 870

        /** The tip hangs from Home Assistant's 56 dp header, its point under the menu button's middle. */
        private const val HEADER_DP = 52
        private const val TIP_START_DP = 4

        // The sidebar rows' icons, on a 24-unit grid: the stack of plates, and a phone.
        private const val STACK = "M12,2.5L21.5,7.8L12,13.1L2.5,7.8ZM2.5,11.2L12,16.5L21.5,11.2V13.4L12,18.7L2.5,13.4ZM2.5,15.6L12,20.9L21.5,15.6V17.8L12,23.1L2.5,17.8Z"
        private const val PHONE = "M8,2H16A2,2,0,0,1,18,4V20A2,2,0,0,1,16,22H8A2,2,0,0,1,6,20V4A2,2,0,0,1,8,2ZM8,5V18H16V5ZM10.5,19.5V20.5H13.5V19.5Z"

        /** Ends this process ([restart]); tests see it instead. */
        internal var exit: () -> Unit = { exitProcess(0) }
    }
}
