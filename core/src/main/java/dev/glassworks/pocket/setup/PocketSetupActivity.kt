/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.OpenDecoders
import dev.glassworks.PanelLaunch
import dev.glassworks.RestartActivity
import dev.glassworks.VitroSentinel
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.PanelSignIn
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.TokenResult
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.dashboard.OutlineArt
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.NoHome
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.glassworksRuntime
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.Home
import dev.glassworks.pocket.HomeConnection
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.Homes
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.names
import dev.glassworks.pocket.setup.SetupStage.Pose
import dev.glassworks.setup.HomeSearch
import dev.glassworks.setup.SetupTimes
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.welcome.WelcomeScene
import dev.glassworks.welcome.WelcomeSeen
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.system.exitProcess

private val T = Catalog("pocket")

/**
 * From a fresh install to the dashboard (#1878, docs/design/pocket): "Welcome to Glassworks", how Glassworks is used, which
 * home, who you are and which dashboard opens. [MainActivity] opens it while [FirstRun] is open. With [ADD_HOME] it starts
 * at the home instead, for an app that's Glassworks Pocket already ([PocketActivity] opens it): the one way to add a home.
 *
 * Each step is kept as it's done ([SetupHome]), so leaving the app, or losing its process, goes on from there. That's also
 * so for one more home, once someone has signed in to it: the app's icon leads back here until it's opened, or let go. The
 * sign-in is Home Assistant's own page, as [dev.glassworks.page.PageAuth]'s is, but for the home picked here and not the open one.
 *
 * [PocketActivity] waits under it with its page while someone only looks around, and goes before the login page opens
 * ([PocketActivity.letGo]): the engine has one page, and a tap on the app's icon would end everything over that activity,
 * the login someone is in the middle of too. From there on it's made again for whichever home opens.
 */
class PocketSetupActivity : Activity() {
    private enum class Step { WELCOME, CHOOSE, LEAVE, FIND, ALREADY, SIGN, HELLO, PICK, LAUNCH }

    private val handler = Handler(Looper.getMainLooper())

    /** For what comes back from [work]. Never cleared: a sign-in that comes as this activity goes still has to end. */
    private val answers = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "pocket-setup").apply { isDaemon = true } }
    private val loginHttp = http(10_000)
    private val signIn = PanelSignIn.pocket(loginHttp)
    private lateinit var stage: SetupStage
    private lateinit var scenes: SetupScenes
    private lateinit var sheet: SignInSheet

    private var step = Step.CHOOSE
    private var adding = false
    private val me = Any()
    private var visible = false

    /** Someone was somewhere else since this was last seen. */
    private var left = false

    /** The dashboard's own activity is on its way: this one leaves once that covers it, or a black screen shows between them. */
    private var covered = false

    /** What waits for someone to look again ([whenSeen]). */
    private var waiting: (() -> Unit)? = null

    /** This activity only opened another one: nothing was made. */
    private var handedOver = false

    /** Counts the moments: an answer to an earlier one is dropped. */
    private var turn = 0

    private var search: HaDiscovery? = null
    private val homes = LinkedHashMap<String, HaDiscovery.Found>()

    /** Those of [homes] that someone can still add. */
    private val news get() = homes.values.filterNot(::have)

    /** What was picked, and how it was found, while [Step.ALREADY] asks about it. */
    private var twice: SetupHome? = null

    /** [Step.FIND]: a wall panel's own search, drawn as this screen's scenes. */
    private lateinit var finder: HomeSearch
    private lateinit var words: SearchScenes
    private lateinit var address: EditText

    /** The last address that was tried: there again if someone comes back to it. */
    private var typed = ""

    /** How often it has looked since someone came to [Step.FIND]. */
    private var looks = 0

    /** One answered just now, and another one may be about to ([settle]). */
    private var settling = false

    /** An address was typed with the cursor in its field, and maybe with the keyboard up: both are back if it has to be typed again. */
    private var typedIn = false
    private var typedWithKeys = false

    private var home: SetupHome? = null
    private var account: HomeAccount? = null
    private var pick: SetupScenes.Pick? = null
    private var page: Page? = null
    private var loginFailed = false

    /** Home Assistant sent the page back, and its code is being traded for a sign-in: the page under the sheet's word is empty. */
    private var finishing = false

    /** Where the login page of a home that's being added keeps its cookies ([Homes.newSpace]). */
    private var space: String? = null

    private val night get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val moves get() = Motion.animatorsOn(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Platform.guardAutofill(window)
        adding = intent?.getBooleanExtra(ADD_HOME, false) == true && PocketMode.on(this)
        if (!adding && !FirstRun.open(this)) { // an old entry in Recents: the app has long been told what it is
            handedOver = true
            startActivity(PanelLaunch.intent(this, if (PocketMode.on(this)) PocketActivity::class.java else MainActivity::class.java))
            finish()
            return
        }
        if (adding) {
            adder = me
            HaAuth.init(this)
        }
        Language.refresh()
        window.setFormat(PixelFormat.RGBA_8888) // its lights band on an RGB565 surface
        Platform.drawUnderBars(window)
        stage = SetupStage(this)
        scenes = SetupScenes(this, taps)
        address = scenes.addressField { finder.submit() }
        words = SearchScenes(this, redraw = { handler.removeCallbacks(redraw); handler.post(redraw) }, show = { scene, pose -> stage.show(scene, pose) })
        finder = HomeSearch(this, address, words).apply {
            onAddress = ::checkAddress
            onLookAgain = ::lookAgain
            onChangeWifi = ::openWifiSettings
            onPick = { h -> picked(null); useHome(SetupHome(h.url, HaDiscovery.SOURCE_MDNS, h.name)) }
            nothing = { T("pocket.setup.lost.sub") }
            noUse = ::whyNoUse
        }
        sheet = SignInSheet(this, night, close = ::closeSignIn, again = ::signInAgain)
        stage.sheet = sheet
        setContentView(stage)
        if (adding) startAdding(savedInstanceState.takeUnless { takeFresh() }) else start()
    }

    /** The first page of all, once for this install ([WelcomeSeen]): a wall panel's setup after it has none of its own then. */
    private fun start() {
        if (WelcomeSeen.due(this) { SetupHome.saved(this) != null }) go(Step.WELCOME) else begin()
    }

    private fun showWelcome() {
        val w = WelcomeScene(this, fitTitleWords = true)
        w.onStart = { if (step == Step.WELCOME) begin() }
        // Its glass gets ready beside the app's own start.
        @Suppress("DEPRECATION") val screen = android.util.DisplayMetrics().also(windowManager.defaultDisplay::getRealMetrics)
        w.warm(screen.widthPixels, screen.heightPixels)
        stage.welcome(w)
        WelcomeSeen.seen(this)
    }

    /** Where it was left, or the question. */
    private fun begin() {
        val kept = SetupHome.saved(this)
        home = kept
        if (kept?.source == HaDiscovery.SOURCE_MANUAL) typed = kept.url
        when {
            !FirstRun.pocketPicked(this) -> go(Step.CHOOSE)
            kept == null -> find()
            else -> goOn(kept)
        }
    }

    private fun goOn(kept: SetupHome) {
        if (kept.source == HaDiscovery.SOURCE_MANUAL) typed = kept.url else homes[kept.url] = HaDiscovery.Found(kept.name, kept.url)
        if (kept.auth != null) go(Step.HELLO) else { backToHomes(); go(Step.SIGN) }
    }

    /** With the home someone has signed in to, at the login page Android ended the app over ([saved]), or at the search. */
    private fun startAdding(saved: Bundle?) {
        val kept = SetupHome.unfinished(this)?.takeIf { it.id != declined }
            ?: saved?.getString(AT)?.let { SetupHome(it, saved.getString(AT_SOURCE).orEmpty(), saved.getString(AT_NAME).orEmpty(), plain = saved.getBoolean(AT_PLAIN)) }
        home = kept
        if (kept == null) find() else goOn(kept)
    }

    /** "Add a home" was tapped, and this was still there from another time: that's over. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (adding && takeFresh()) startOver()
    }

    private fun startOver() {
        home = null
        account = null
        pick = null
        typed = ""
        homes.clear()
        finder.forget()
        find()
    }

    /** Which login page is up, and nothing of a sign-in: that's on disk, with every home's. */
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        val at = home?.takeIf { adding && !handedOver && step == Step.SIGN } ?: return
        out.putString(AT, at.url)
        out.putString(AT_SOURCE, at.source)
        out.putString(AT_NAME, at.name)
        out.putBoolean(AT_PLAIN, at.plain)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        if (handedOver) return
        if (covered) return openPocket() // it was on its way, and this came back instead
        if (if (adding) !PocketMode.on(this) else !FirstRun.open(this)) { // made a wall panel over adb while this was in the background
            startActivity(PanelLaunch.intent(this, if (PocketMode.on(this)) PocketActivity::class.java else MainActivity::class.java))
            finish()
            return
        }
        stage.screen(true)
        // It has been opened, or removed, in the meantime: not this screen's any more.
        if (home?.id != null && SetupHome.unfinished(this)?.id != home?.id) startOver()
        if (step == Step.FIND) {
            if (left) finder.lookAnew() // back, on another Wi-Fi maybe
            draw()
        }
        if (step in SEARCHES) look() // unless a new look just began
        left = false
        waiting?.also { waiting = null }?.invoke()
    }

    override fun onStop() {
        super.onStop()
        visible = false
        left = true
        if (!handedOver) stage.screen(false)
        if (covered) finish()
        if (!handedOver) {
            settle(false) // the home is there already, and is shown to whoever comes back
            typedWithKeys = false
            if (step == Step.FIND && finder.checks) callOff() // its answer would go on to a login page nobody looks at
        }
        handler.removeCallbacks(redraw)
        stopLooking() // nobody is there to read what it finds
    }

    override fun onDestroy() {
        if (!handedOver) {
            turn++
            handler.removeCallbacksAndMessages(null)
            stopLooking()
            closePage()
            stage.dropWelcome()
            work.shutdown()
            if (isFinishing && adder === me) adder = null // one that Android only takes down for now comes back
        }
        super.onDestroy()
    }

    /**
     * Runs [block] now, or once someone looks again: Android lets no app open a screen from the background, and nobody
     * should miss the dashboard unfold.
     */
    private fun whenSeen(block: () -> Unit) { if (visible) block() else waiting = block }

    /** Back, one step. From the first, out of the app, which waits where it is. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = when (step) {
        Step.WELCOME, Step.CHOOSE -> { moveTaskToBack(true); Unit }
        Step.LEAVE -> go(Step.CHOOSE)
        Step.FIND -> when {
            finder.back() -> Unit
            finder.checks -> callOff()
            else -> toBeginning()
        }
        Step.ALREADY -> backToHomes(twice)
        Step.SIGN -> closeSignIn()
        Step.HELLO, Step.PICK -> backToHomes()
        Step.LAUNCH -> Unit
    }

    /** To where [from] was picked: among those on this Wi-Fi, or by its address. */
    private fun backToHomes(from: SetupHome? = home) {
        if (from?.source == HaDiscovery.SOURCE_MANUAL) finder.again(typed) else finder.rest()
        go(Step.FIND)
    }

    /** The address that's being asked isn't wanted any more: its answer comes too late. */
    private fun callOff() {
        turn++
        finder.callOff()
    }

    private fun toBeginning() {
        if (adding) {
            dropAdded()
            when {
                KioskPrefs(this).homeId == null -> moveTaskToBack(true) // nothing is behind this
                PocketActivity.waits -> { adder = null; finish() }
                else -> openPocket()
            }
            return
        }
        FirstRun.pickPocket(this, false)
        go(Step.CHOOSE)
    }

    /** To the search, from its start: a home that answered during the question is there at once. */
    private fun find() {
        looks = 0
        finder.rest()
        go(Step.FIND)
    }

    private fun go(to: Step) {
        step = to
        turn++
        waiting = null
        settle(false)
        typedIn = false
        if (to != Step.FIND) { words.gone(); hideKeyboard() }
        if (to != Step.SIGN) { sheet.close(); closePage() }
        Platform.darkNavigationButtons(window, dark = to == Step.SIGN && !night) // the sheet goes down under them
        if (to !in SEARCHES) stopLooking()
        when (to) {
            Step.WELCOME -> showWelcome()
            Step.CHOOSE -> stage.show(scenes.choose(phone = resources.configuration.smallestScreenWidthDp < TABLET_DP && !stage.square), Pose.CHOOSE)
            Step.LEAVE -> stage.show(scenes.leave(signedIn = home?.auth != null), Pose.CHOOSE)
            Step.FIND -> draw()
            Step.ALREADY -> stage.show(scenes.already(mine().filter { FrontendUrls.sameOrigin(it.base, twice?.url) }, KioskPrefs(this).homes?.all.orEmpty().names()), Pose.FOUND)
            Step.SIGN -> openSignIn()
            Step.HELLO -> hello()
            Step.PICK -> showPick(0)
            Step.LAUNCH -> Unit // launch() has it
        }
        if (visible && step in SEARCHES) look() // unless a new look just began
        stage.theme(if (to >= Step.HELLO) account?.look else null)
    }

    /** [block] in [ms], unless something else has come up by then. */
    private fun later(ms: Long, block: () -> Unit) {
        val asked = turn
        handler.postDelayed({ if (turn == asked && !isDestroyed) block() }, ms)
    }

    /** Runs [ask] off the main thread, and [then] with its answer, or [late] if something else has come up. */
    private fun <R> ask(ask: () -> R, late: (R) -> Unit = {}, then: (R) -> Unit) {
        val asked = turn
        work.execute {
            val answer = ask()
            answers.post { if (turn == asked && !isDestroyed) then(answer) else late(answer) }
        }
    }

    // ---- what someone taps

    private val taps = object : SetupScenes.Taps {
        override fun pocket() {
            FirstRun.pickPocket(this@PocketSetupActivity, true)
            home?.takeIf { it.auth != null }?.let(::goOn) ?: find() // back at the question once signed in: that still counts
        }

        /** Its own setup starts from the beginning ([FirstRun.wallPanel]): what someone did here doesn't go without a word. */
        override fun wallPanel() = if (home != null || address.text.isNotBlank()) go(Step.LEAVE) else beWallPanel()
        override fun wallPanelAnyway() = beWallPanel()
        override fun askAgain() = go(Step.HELLO)
        override fun openHome(id: String) = openInstead(id)
        override fun addAnyway() { twice?.let { useHome(it, anyway = true) } }
        override fun skipPreviews() = finishSetup(null)
        override fun open() = launch()
    }

    /** The panel's own setup, from its start. Only a process that made Pocket's engine meanwhile has to start again for it. */
    private fun beWallPanel() {
        FirstRun.wallPanel(this)
        if (engineMade) return restart(MainActivity::class.java)
        // In the panel's own task, which Android would slide in: its first picture is the same dark ground.
        startActivity(PanelLaunch.intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    // ---- the home

    /**
     * Listens for Home Assistant's own announcement on the network. It needs no permission from Android while the app
     * targets Android 16 or older; from 17 it takes ACCESS_LOCAL_NETWORK, asked for here
     * (developer.android.com/privacy-and-security/local-network-permission).
     */
    private fun look() {
        if (search != null) return
        search = HaDiscovery(this, http(4_000), found = { f ->
            handler.post {
                if (isDestroyed || search == null) return@post
                heard(f)
            }
        }) { _, _ -> }.also { it.start() }
    }

    private fun stopLooking() {
        search?.stop()
        search = null
    }

    /** A home answered, while someone reads the first question, watches the search, or is about to type. */
    private fun heard(f: HaDiscovery.Found) {
        val new = homes.put(f.url, f) == null && !have(f)
        if (step != Step.FIND) return
        if (!new || !words.seeking || finder.asks) return draw(news = new)
        if (!settling) settle(true)
    }

    /** A moment to see it happen, and for a second home to answer. Whoever asked for the address field meanwhile keeps it. */
    private val settled = Runnable { settling = false; draw(news = !finder.asks) }

    private fun settle(on: Boolean) {
        handler.removeCallbacks(settled)
        settling = on
        if (on) handler.postDelayed(settled, SECOND_HOME_MS)
    }

    private val redraw = Runnable { draw() }

    /** [Step.FIND] as it is now, and again as soon as that changes by itself. [news]: a home answered just now. */
    private fun draw(news: Boolean = false) {
        handler.removeCallbacks(redraw)
        if (step != Step.FIND) return
        if (finder.asks) settle(false)
        val found = if (settling) emptyList() else this.news
        words.draw {
            if (found.isNotEmpty()) return@draw finder.bindFound(found.singleOrNull()?.url.orEmpty(), found, news)
            finder.bind(null) // Android tells the network's name only to an app that may know where the phone is
            if (!adding && !finder.asks) words.last(T("pocket.setup.wall")) { toBeginning() }
        }
        if (!finder.canGoBack && address.hasFocus()) hideKeyboard()
        if (finder.canGoBack && typedIn) typeOn()
        if (!visible || found.isNotEmpty() || finder.asks) return
        val next = finder.next
        if (next == null) search?.findAgain() // it ends after a minute, and one that starts late is found all the same
        handler.postDelayed(redraw, next ?: LOOK_ON_MS)
    }

    /** The address didn't do, and its field is back: so are the cursor and the keyboard. */
    private fun typeOn() {
        typedIn = false
        if (!address.requestFocus() || !typedWithKeys) return
        address.post { if (address.hasFocus()) getSystemService(InputMethodManager::class.java)?.showSoftInput(address, 0) }
    }

    /** A look begins: the first goes on with what the question's one has heard, another one asks everybody anew. */
    private fun lookAgain() {
        if (looks++ > 0) { homes.clear(); stopLooking() }
        if (visible) look()
        search?.findAgain()
    }

    /** Why this look finds no home to add, whatever else it does. One that someone asked for is seen looking first. */
    private fun whyNoUse(looked: Long): String? = when {
        looks > 1 && looked < SetupTimes.FIND_NO_USE_MS -> null
        !onHomeNetwork() -> T("pocket.setup.lost.away")
        homes.isNotEmpty() && looked >= SetupTimes.FIND_NO_USE_MS -> T("pocket.setup.lost.known") // someone has them all
        else -> null
    }

    private fun openWifiSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }.onFailure { Toast.makeText(this, T("pocket.notDone"), Toast.LENGTH_LONG).show() }
    }

    /** At home as far as Android can say: on Wi-Fi, a cable or a VPN, not on the phone network alone. */
    private fun onHomeNetwork(): Boolean = runCatching {
        val cm = getSystemService(ConnectivityManager::class.java)
        // Any of them, not the one in use: a phone on Wi-Fi may still send its traffic the other way.
        @Suppress("DEPRECATION")
        cm.allNetworks.mapNotNull(cm::getNetworkCapabilities).any { caps ->
            listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET, NetworkCapabilities.TRANSPORT_VPN).any(caps::hasTransport)
        }
    }.getOrDefault(true)

    /** [text] was typed: [finder] hears what came of it. */
    private fun checkAddress(text: String) {
        typed = text
        typedIn = address.hasFocus()
        typedWithKeys = typedIn && stage.typing
        val candidates = TypedAddress.candidates(text)
        if (candidates.isEmpty()) return finder.answered(T("pocket.setup.address.wrong", "example" to example))
        look()
        val asked = ++turn
        search?.check(candidates) { url, why ->
            handler.post {
                if (turn != asked || isDestroyed) return@post
                finder.answered(when {
                    url != null -> null
                    why == NoHome.NAME && TypedAddress.localName(candidates.first()) && !Platform.resolvesLocalNames -> T("pocket.setup.address.noLocalNames", "example" to example)
                    else -> (why ?: NoHome.SILENT).text
                })
                if (url != null) useHome(SetupHome(url, HaDiscovery.SOURCE_MANUAL, plain = text.trim().startsWith("http://", ignoreCase = true)))
            }
        }
    }

    /** An address like the one to type: a name only where Android can look it up ([Platform.resolvesLocalNames]). */
    private val example get() = if (Platform.resolvesLocalNames) "homeassistant.local" else "192.168.1.20"

    private fun useHome(found: SetupHome, anyway: Boolean = false) {
        val before = home
        if (before?.auth != null && before.auth.isFor(found.url)) return go(Step.HELLO) // back from the dashboards, and still signed in
        if (!anyway && mine().any { FrontendUrls.sameOrigin(it.base, found.url) }) { // the same one, or another house's: only a person knows
            twice = found
            return go(Step.ALREADY)
        }
        account = null
        pick = null
        dropAdded()
        keep(found)
        go(Step.SIGN)
    }

    /** The homes the app had before this one. */
    private fun mine(): List<Home> = if (adding) KioskPrefs(this).homes?.all.orEmpty().filter { it.id != home?.id } else emptyList()

    /** One of [mine], as far as its address and its name say. */
    private fun have(f: HaDiscovery.Found) = mine().any { FrontendUrls.sameOrigin(it.base, f.url) && (f.name.isEmpty() || it.name.isNullOrBlank() || it.name == f.name) }

    /** Someone signed in to a home here and went back for another one, or for none. One that can't go now is asked about on the app's next start. */
    private fun dropAdded() {
        if (!adding) return
        home?.let { if (!SetupHome.drop(this, it)) declined = it.id }
        home = null
    }

    /** What's known so far. False when it couldn't be written. */
    private fun keep(next: SetupHome): Boolean {
        home = next
        return adding || SetupHome.save(this, next)
    }

    /** Ends a sign-in made here, [on] that network, that nobody will use, and that nothing has kept. On another one nobody is told, as its token would go there. */
    private fun giveUp(auth: StoredAuth, on: HomeNetwork?) {
        Thread({
            val net = HomeNetwork.now(this)
            if (net.any && (auth.haBase.startsWith("https://") || net == on)) {
                SetupHome.revoke(auth, HomeConnection(this, auth.haBase, net))
            }
        }, "setup-revoke").apply { isDaemon = true }.start()
    }

    // ---- who you are

    private fun openSignIn() {
        val at = home ?: return go(Step.FIND)
        if (adding) PocketActivity.letGo()
        stage.show(scenes.quiet(T("pocket.setup.signIn")), Pose.SIGN)
        sheet.open(at.url)
        // The browser takes the main thread for a moment as it starts: once the sheet is up.
        later(if (moves) SHEET_MS else 0) { loadLogin(at.url) }
    }

    private fun loadLogin(url: String) {
        loginFailed = false
        loginSeen = null
        finishing = false
        sheet.waiting()
        if (page == null) {
            engineMade = !adding
            if (adding) space = KioskPrefs(this).homes?.newSpace()
            page = glassworksRuntime.engine.open(this, loginHost, sheet.color).also { sheet.page(it.view) }
        }
        VitroSentinel.setupShown() // no dashboard on this start
        loginOn = HomeNetwork.now(this)
        page?.load(signIn.start(url))
        network.start()
    }

    /** The network the login page came up on, and its watch: on another one an http page there is somebody else's, and gets no password. */
    private var loginOn: HomeNetwork? = null
    private val network by lazy { HomeNetwork.Watch(this, now = ::leaveNetwork, changed = {}) }
    private fun stillOn(on: HomeNetwork?) = on != null && on == HomeNetwork.now(this)

    private fun leaveNetwork() {
        if (page == null || step != Step.SIGN || finishing || home?.url?.startsWith("http://") != true || !HomeNetwork.now(this).any || stillOn(loginOn)) return
        Log.i(TAG, "Pocket setup: not on the login page's network any more")
        closePage()
        loginProblem(T("pocket.setup.signIn.failed"))
    }

    private fun signInAgain() {
        val at = home ?: return
        closePage() // its process may be the one that went
        loadLogin(at.url)
    }

    private fun closeSignIn() {
        if (step != Step.SIGN) return
        backToHomes()
    }

    private fun closePage() {
        sheet.page(null)
        page?.close()
        page = null
        network.stop()
        if (space != null) KioskPrefs(this).homes?.endSpace()
        space = null
    }

    private fun loginProblem(text: String) {
        if (step != Step.SIGN) return
        finishing = false
        loginFailed = true
        sheet.failed(text)
    }

    /** Home Assistant sent the page back with a code: the app takes it, and the page never loads it. */
    private fun signedIn(url: String) {
        if (finishing) return // twice from the page: the first one has the code
        finishing = true
        sheet.finishing()
        val on = loginOn
        val base = home?.url
        ask({
            if (base == null || on == null || !on.any || !stillOn(on)) PanelSignIn.Outcome.Failed("another_network")
            else signIn.finish(url, HomeConnection(this, base, on))
        }, late = { (it as? PanelSignIn.Outcome.SignedIn)?.let { made -> giveUp(made.auth, on) } }) { outcome ->
            when (outcome) {
                is PanelSignIn.Outcome.Failed -> {
                    Log.w(TAG, "Pocket setup: the sign-in failed: ${outcome.reason}")
                    loginProblem(T("pocket.setup.signIn.failed"))
                }
                is PanelSignIn.Outcome.SignedIn -> {
                    val at = home ?: return@ask giveUp(outcome.auth, on)
                    val signed = at.with(auth = outcome.auth, on = on)
                    val kept = if (adding) SetupHome.add(this, signed, space) else signed.takeIf(::keep)
                    home = kept ?: at
                    if (kept == null) {
                        giveUp(outcome.auth, on)
                        return@ask loginProblem(T("pocket.setup.signIn.notStored"))
                    }
                    token = outcome.first.accessToken
                    go(Step.HELLO)
                }
            }
        }
    }

    /** The access token the sign-in came with, for the first thing asked with it. Only ever in memory. */
    private var token: String? = null

    private class Asked(val account: HomeAccount?, val signedOut: Boolean = false)

    private fun hello() {
        val at = home
        if (at?.auth == null) return go(Step.SIGN)
        account?.let { return greet(it) }
        stage.show(scenes.waiting(), Pose.HELLO)
        val first = token
        token = null
        val screen = HomeScreen.of(this)
        if (!SetupHome.mayAsk(this, at)) return stage.show(scenes.noAnswer(TypedAddress.shown(at.url)), Pose.HELLO) // out by now: whoever has that address here gets nothing
        ask({
            var signedOut = false
            // Asked again right before each goes: this may have waited its turn, and the phone gone somewhere else.
            val access = first ?: when (val r = SetupHome.refresh(this, loginHttp, at)) {
                is TokenResult.Ok -> r.accessToken
                is TokenResult.Error -> { signedOut = r.isRevoked; null }
                null -> null
            }
            val connection = SetupHome.connection(this, at)
            val account = if (access == null || connection == null) null else HomeAccount.ask(at.url, access, screen) { url -> connect(url, connection) }
            Asked(account, signedOut)
        }) { a ->
            when {
                // Whoever answers here now may be another house's: with other homes around, [PocketActivity] asks.
                a.signedOut && adding -> finishSetup(null)
                a.signedOut -> { keep(SetupHome(at.url, at.source, at.name, plain = at.plain)); go(Step.SIGN) }
                a.account == null -> stage.show(scenes.noAnswer(TypedAddress.shown(at.url)), Pose.HELLO)
                else -> { account = a.account; pick = null; greet(a.account) }
            }
        }
    }

    private fun greet(who: HomeAccount) {
        stage.theme(who.look)
        stage.show(scenes.hello(who, who.homeName.ifEmpty { home?.name.orEmpty() }.ifEmpty { T("pocket.setup.homeAssistant") }), Pose.HELLO)
        later(HELLO_MS) { if (who.dashboards.size > 1) go(Step.PICK) else whenSeen(::launch) }
    }

    // ---- the dashboard

    private fun showPick(at: Int) {
        val who = account ?: return go(Step.HELLO)
        if (!stage.isLaidOut) return
        val dp = resources.displayMetrics.density
        val room = stage.height - stage.safe.top - stage.safe.bottom
        val large = resources.configuration.fontScale.coerceAtLeast(1f)
        // What the words around it take, more with larger text. A low screen gets a smaller card and scrolls to the rest.
        val high = if (stage.beside) room - 60 * dp else (room - (70 + 215 * large) * dp).coerceIn(200 * dp, 460 * dp)
        val wide = (stage.width - stage.safe.left - stage.safe.right).toFloat()
        // Beside the words it has only the plates' half, and there as well the next one's edge says there are more.
        val own = if (stage.beside) wide - stage.wordsWidth else wide
        val cardW = minOf(high * maxOf(CARD, minOf(1.2f, wide / room)), own * 0.68f)
        pick = scenes.pick(who.dashboards, who.look, cardW.toInt(), high.toInt(), wide / dp, at, stage.beside)
        val made = pick!!
        stage.show(made.scene, Pose.PICK, beside = made.row.takeIf { stage.beside })
    }

    /** The chosen dashboard lies down as the last plate of the stack, and unfolds into the app. */
    private fun launch() {
        if (step == Step.LAUNCH) return
        val who = account ?: return finishSetup(null) // it never said which dashboards there are, and saving failed
        val i = pick?.row?.chosen?.coerceAtLeast(0) ?: 0
        val chosen = who.dashboards.getOrNull(i) ?: who.dashboards.first()
        val card = pick?.row?.takeIf { it.isAttachedToWindow }?.card(i)
        step = Step.LAUNCH
        turn++
        val art = OutlineArt(this, SetupScenes.titleOf(chosen), chosen.outline, who.look)
        if (!moves) return whenSeen { finishSetup(chosen.path, art) }
        val leaf = DashboardLeaf(this, art, stage.sky.lamp.colors)
        val spot = IntArray(2)
        val from = IntArray(2)
        card?.getLocationInWindow(spot)
        stage.getLocationInWindow(from)
        this.leaf = leaf
        stage.addView(leaf, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        stage.show(scenes.quiet(T("pocket.setup.opening", "name" to SetupScenes.titleOf(chosen))), Pose.LAUNCH)
        leaf.visibility = View.INVISIBLE
        leaf.onceLaidOut {
            val (cx, top, side) = stage.topPlate()
            val x = leaf.left.toFloat()
            val y = leaf.top.toFloat()
            val plate = leaf.asPlate(cx - x, top - y, side)
            val start = if (card != null) leaf.inCard(spot[0] - from[0] - x + card.page.left, spot[1] - from[1] - y + card.page.top, card.page.width(), card.page.height(), card.radius)
                else leaf.asPlate(cx - x, top - y - side * 1.6f, side)
            leaf.place = start
            leaf.visibility = View.VISIBLE
            if (card == null) { leaf.alpha = 0f; leaf.animate().alpha(1f).setDuration(300).start() }
            run(leaf, start, plate, 820f) {
                stage.pop()
                later(POP_MS) {
                    stage.clear()
                    leaf.arrive = 0f
                    run(leaf, plate, leaf.open(), 900f, arrives = true) { whenSeen { finishSetup(chosen.path, art) } }
                }
            }
        }
    }

    private var leaf: View? = null

    private fun run(leaf: DashboardLeaf, a: DashboardLeaf.Place, b: DashboardLeaf.Place, ms: Float, arrives: Boolean = false, end: () -> Unit) {
        stage.along(ms, {
            if (arrives) leaf.arrive = it
            leaf.place = a.to(b, PlateStack.IN_OUT.getInterpolation(it))
        }) { leaf.arrive = 1f; leaf.place = b; if (!isDestroyed) end() }
    }

    /** Everything is known: it's written down, and the home opens. On a first run the app is Glassworks Pocket from here on. */
    private fun finishSetup(dashboard: String?, art: OutlineArt? = null) {
        val at = home ?: return
        val done = at.with(name = account?.homeName.orEmpty().ifEmpty { at.name }, dashboard = dashboard)
        if (adding) PocketActivity.letGo()
        if (if (adding) SetupHome.open(this, done) else SetupHome.becomePocket(this, glassworksRuntime, done)) leaveFor(art) else notSaved()
    }

    /** Someone has a home at that address already, and that's the one they meant. */
    private fun openInstead(id: String) {
        PocketActivity.letGo()
        dropAdded()
        if (SetupHome.open(this, id)) leaveFor(null) else notSaved()
    }

    private fun notSaved() {
        Log.w(TAG, "Pocket setup: the home couldn't be saved")
        leaf?.let(stage::removeView)
        leaf = null
        if (step == Step.ALREADY) return Toast.makeText(this, T("pocket.notDone"), Toast.LENGTH_LONG).show()
        step = Step.PICK
        turn++
        stage.show(scenes.notSaved(), Pose.HELLO)
    }

    /** To the dashboard of the home that's open now, with [art] on the screen until it's there. */
    private fun leaveFor(art: OutlineArt?) {
        engineMade = false
        // Its address, new to the browser or not, is Pocket's to see to as it opens.
        if (PocketActivity.otherEngine(glassworksRuntime, KioskPrefs(this))) return restart(PocketActivity::class.java)
        curtain = art
        openPocket()
    }

    /** In this same task (the manifest). */
    private fun openPocket() {
        covered = true
        adder = null
        startActivity(Intent(this, PocketActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private fun restart(to: Class<out Activity>) = glassworksRuntime.engine.beforeRestart {
        if (OpenDecoders.leaving) return@beforeRestart
        VitroSentinel.restarting()
        RestartActivity.start(this, to)
        OpenDecoders.releaseThen {
            finishAffinity()
            exit()
        }
    }

    private fun hideKeyboard() {
        val at = currentFocus ?: return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(at.windowToken, 0)
        at.clearFocus()
    }

    override fun onConfigurationChanged(now: Configuration) {
        super.onConfigurationChanged(now)
        if (handedOver || step != Step.PICK) return
        // The cards are as large as the window lets them be.
        val at = pick?.row?.chosen ?: 0
        stage.onceLaidOut { if (step == Step.PICK) showPick(at) }
    }

    // ---- Home Assistant's login page

    /** Whether this login page may be seen: null until something has come up, then false while the address is asked about it. */
    private var loginSeen: Boolean? = null

    /**
     * A page came up, and the browser doesn't say what it is: a proxy's "502 Bad Gateway", or nothing at all, counts as one
     * too. So the address is asked as it was when it was found, without a word of anybody's sign-in. An HTTP answer that isn't
     * Home Assistant's ends here with why, and the way to try again. No answer, or one that broke off, says nothing of the page
     * that's there. On a thread of its own: a sign-in that's being finished doesn't wait for it.
     */
    private fun lookAtLogin() {
        val url = home?.url ?: return
        val of = page
        loginSeen = false
        fun goesOn() { if (page === of && loginSeen == false) { loginSeen = true; revealLogin() } }
        later(LOGIN_ASKED_MS) { goesOn() }
        Thread({
            var status = 0
            val why = NoHome.at(url, http(LOGIN_ANSWER_MS)) { status = it }
            answers.post {
                if (isDestroyed || page !== of || loginFailed || finishing) return@post
                if (why != null && status > 0) loginProblem(why.text) else goesOn()
            }
        }, "pocket-login-page").apply { isDaemon = true }.start()
    }

    /** Once it's the page itself: Vitro has a word of its own over one the browser still opens, with a way back that isn't this screen's. */
    private fun revealLogin() {
        if (step != Step.SIGN || loginFailed || finishing) return
        if (loginSeen == null) lookAtLogin()
        if (loginSeen != true) return
        if (page?.showsLoading == true) later(LOOK_AGAIN_MS) { revealLogin() } else sheet.reveal()
    }

    private val loginHost = object : PageHost {
        override fun redirect(url: String): String? {
            if (!signIn.isCallback(url, home?.url)) return null
            val asked = turn
            handler.post { if (turn == asked && !isDestroyed) signedIn(url) }
            return "about:blank"
        }

        override fun onPageStart(url: String) = Unit
        override fun onFirstPaint() = revealLogin()
        override fun onPageStop(success: Boolean) {
            if (success) later(PAINTED_MS) { revealLogin() }
            else if (!finishing) loginProblem(T("pocket.setup.signIn.noAnswer"))
        }

        /** A login may go through another site, a single sign-on's. The sheet says which one asks. */
        override fun onLocationChange(url: String?) { if (url != null && !finishing) sheet.at(url) }

        /** "Forgot password?" and the like: in the phone's own browser, so that it's plain this isn't the login any more. */
        override fun opensWindow(url: String): Boolean = (url.startsWith("https://") || url.startsWith("http://")) &&
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

        override fun onContentGone(killed: Boolean) { handler.post { if (!finishing) loginProblem(T("pocket.setup.signIn.noAnswer")) } }
        override fun onBlocked(reason: String) = sheet.reveal()

        /** A login page needs none of the phone's own things. */
        override fun trusts(url: String) = false
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun onConnect(port: PagePort) = Unit
        override fun onPortMessage(port: PagePort, message: JSONObject) = Unit
    }

    companion object {
        private const val TAG = "Glassworks"
        private const val ADD_HOME = "add_home"
        private const val AT = "at"
        private const val AT_SOURCE = "at_source"
        private const val AT_NAME = "at_name"
        private const val AT_PLAIN = "at_plain"

        /**
         * Someone is adding a home, or has signed in to one that was never opened, however long ago: the app's icon leads
         * there, not to the dashboard ([PocketActivity]). It ends with that home open, or gone.
         */
        internal fun addsHome(context: Context) = adder != null || SetupHome.unfinished(context).let { it != null && it.id != declined }

        /** The home that someone didn't want and that couldn't be removed: not offered again before the app's next start. */
        private var declined: String? = null

        /** "Add a home" was just tapped ([addAnother]). */
        private var fresh = false
        private fun takeFresh() = fresh.also { fresh = false }

        /** Someone wants one more home: from its beginning, whatever Android still has of an earlier time. */
        fun addAnother(context: Context) {
            fresh = true
            context.startActivity(addHome(context))
        }

        /** The [me] of the one that does: another may already be up as the last one's end comes. */
        private var adder: Any? = null

        /** For an app that's Glassworks Pocket already: at the home, or where someone was with it. */
        fun addHome(context: Context): Intent = Intent(context, PocketSetupActivity::class.java).putExtra(ADD_HOME, true)

        /** This process has made Pocket's engine, and isn't Pocket yet. */
        private var engineMade = false

        private var curtain: OutlineArt? = null

        /** The dashboard as the setup left it on the screen, for [PocketActivity] to keep there until its page has drawn. Once. */
        internal fun takeCurtain(context: Context): View? = curtain?.let { curtain = null; DashboardLeaf(context, it) }

        private val SEARCHES = setOf(Step.CHOOSE, Step.FIND)
        private const val TABLET_DP = 600

        /** Once one home has answered, how long the search waits for a second one. */
        private const val SECOND_HOME_MS = 500L

        /** With nothing found it goes on looking, and sees whether there's Wi-Fi by now, this often. */
        private const val LOOK_ON_MS = 5_000L
        private const val SHEET_MS = 680L
        private const val PAINTED_MS = 1_200L
        private const val LOOK_AGAIN_MS = 60L

        /** So long the address may take to answer for its login page, and so long the page waits for that. */
        private const val LOGIN_ANSWER_MS = 4_000
        private const val LOGIN_ASKED_MS = 1_000L
        private const val HELLO_MS = 2_300L
        private const val POP_MS = 420L

        /** A card's width by its height. */
        private const val CARD = 190f / 372f

        /** Home Assistant over the network, with this many ms to answer. Tests have one of their own. */
        internal var http: (Int) -> HttpPoster = { UrlConnectionPoster(timeoutMs = it) }
        internal var connect: (String, HomeConnection) -> HaSocket = { url, connection -> WsHaSocket.connect(url, connection) }

        /** Ends this process ([restart]); tests see it instead. */
        internal var exit: () -> Unit = { exitProcess(0) }
    }
}
