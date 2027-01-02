/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.platform.Platform
import android.content.ComponentName
import dev.glassworks.improv.*
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.OAuth
import dev.glassworks.frame.Input
import dev.glassworks.glassworks
import dev.glassworks.screen.ScreenReason
import dev.glassworks.setup.ImprovFacts
import dev.glassworks.setup.InstallerWifi
import dev.glassworks.setup.SetupState
import dev.glassworks.setup.WifiStep
import dev.glassworks.setup.WifiWords
import java.lang.ref.WeakReference

private val T = Catalog("provisioning")

/**
 * Improv Wi-Fi via BLE provisioning mode (see docs/onboarding.md, step 6).
 *
 * Runs only for a limited window ([WINDOW_MS]):
 *  - automatically when the panel has had no network [BOOT_GRACE_MS] after KioskService started
 *    (boot), unless `improv_auto` is off, a test's dashboard is up (ScreenPolicy.testDashboard, #5003) or Home
 *    Assistant answers on the dashboard all the same ([InlineHost.homeAnswers]);
 *  - on demand: `--ez improv true` (ImprovActivity / KioskService intent) or the ESPHome button.
 * Starts in AUTHORIZATION_REQUIRED; tapping "Allow" on the on-screen card (or, optionally, a
 * proximity approach) authorizes for 2 minutes. On a screen that takes no tap it starts authorized for 5 minutes
 * instead, but only while the panel has no network, and an approach opens that window again ([ImprovSelfAuth], #611).
 *
 * Where "Allow" is shown: while the setup screen is up ([inlineHost] says so), Improv is part of its
 * Wi-Fi step ([setupFacts] → setup/WifiStep) and the [ImprovOverlay] window stays hidden. Otherwise
 * (started later on demand, from the intent or HA's button) the overlay is shown as before.
 *
 * It also runs Wi-Fi joins sent from the computer over Improv Serial ([connectFromInstaller],
 * [ImprovSerialServer]) on the same [WifiProvisioner], so the two never fight over the Wi-Fi
 * configuration.
 *
 * Main thread only.
 */
@SuppressLint("StaticFieldLeak")
object ImprovController {
    // Keep the library's BLE logs under the tag the docs use (`adb logcat -s Glassworks.Improv`).
    init { ImprovBleServer.logTag = "Glassworks.Improv"; WifiProvisioner.logTag = "Glassworks.Improv" }

    private const val TAG = "Glassworks.Improv"
    /** How long after a join's result a process restart still waits (the result must get out first). */
    private const val SETTLE_MS = 8_000L
    const val WINDOW_MS = 10 * 60_000L
    const val BOOT_GRACE_MS = 30_000L
    /** Keep advertising PROVISIONED this long so clients see it (ESPHome STOP_ADVERTISING_DELAY). */
    const val STOP_DELAY_MS = 10_000L
    /** The log's name for [ImprovSelfAuth]'s authorization. */
    private const val NO_TOUCH_WINDOW = "no-touch window (5 min)"
    private const val WINDOW_EXPIRED = "window expired"
    /** The log's name for a start from the setup screen, which [lockSetup] goes by. */
    private const val SETUP_SCREEN = "setup screen"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private lateinit var prefs: KioskPrefs
    private lateinit var wifi: WifiProvisioner
    private lateinit var overlay: ImprovOverlay
    private var ble: ImprovBleServer? = null
    private var session: ImprovSession? = null
    private var initialized = false

    /** Improv's state while it is running (advertising), else null. For the setup screen. */
    val activeState: ImprovState? get() = if (ble != null) session?.state else null
    /** SSID being joined while provisioning ("" if none). */
    val joiningSsid: String get() = connectingSsid

    /** The setup screen, while it can show Improv inline. Main thread. */
    interface InlineHost {
        /** True while Improv is shown inline (the setup screen is up and visible): no overlay then. */
        fun showsImprovInline(): Boolean
        /** Improv (or an installer Wi-Fi join) changed; re-read [setupFacts] / [installerWifi]. */
        fun onImprovChanged()
        /** Identify was requested over BLE while shown inline. */
        fun onImprovIdentify() {}
        /** The panel needs no Wi-Fi setup: Home Assistant answers on the dashboard, though Android reports no network. */
        fun homeAnswers(): Boolean = false
    }

    var inlineHost: InlineHost? = null
        set(v) { field = v; if (initialized) refreshOverlay() }

    /** Improv as the setup screen's Wi-Fi step sees it (pure data, see setup/WifiStep). */
    val setupFacts: ImprovFacts
        get() {
            val s = session
            // A start that failed without the adapter's own reason is said in the panel's words, when shown.
            if (!initialized || s == null) return ImprovFacts(startError = startError?.let(::startWords) ?: if (didntStart) T("provisioning.improv.didnt_start") else null, bluetoothOff = bluetoothOff, expired = expired)
            return ImprovFacts(
                running = true,
                byItself = onlyByItself,
                advertising = advertising,
                clients = clients.size,
                state = s.state,
                authLeftMs = if (s.state == ImprovState.AUTHORIZED) s.authorizedUntil - SystemClock.elapsedRealtime() else 0L,
                ssid = connectingSsid,
                progress = progress,
                failure = failure,
                failureRestored = failureRestored,
                needsApproval = !wifi.legacyApiAllowed,
            )
        }

    /** The last Wi-Fi join sent from the computer (web installer), null if none in this process. */
    var installerWifi: InstallerWifi? = null
        private set

    private var windowEndsAt = 0L
    private var auto = false
    private var reason = ""
    private var connectingSsid = ""
    private var progress: String? = null
    private var failure: String? = null
    /** The network the last failed join went back to, if it did: said apart from [failure], in the panel's words. */
    private var failureRestored: String? = null
    private var provisionedUrl: String? = null
    private var lastNear = false
    private var resumed: WeakReference<Activity>? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var advertising = false
    private val clients = HashSet<String>()
    /** Why the last start failed / advertising stopped by itself; cleared by the next start. */
    private var startError: String? = null

    /** Bluetooth is off and the app can't turn it on: the one reason the person can do something about. */
    private var bluetoothOff = false

    /** The adapter's own reason is English, and mostly for the log: in another language the screen only says it didn't start, or that Bluetooth is off. */
    private fun startWords(reason: String): String = when {
        bluetoothOff -> T("provisioning.improv.bluetooth_off")
        Language.current == "en" -> reason
        else -> T("provisioning.improv.didnt_start")
    }
    /** The last start failed with no reason of the adapter's: the setup screen says "Bluetooth didn't start". */
    private var didntStart = false
    /** The last Bluetooth setup window closed on its timeout (cleared on next start or explicit stop). */
    private var expired = false
    /** The Wi-Fi attempt in flight belongs to the installer (progress goes there), not to Improv. */
    private var installerJoining = false

    /** How the Wi-Fi was last sent since the session started: the done card follows it (#460). */
    private val joinPath = ImprovDone.JoinPath()

    /** Until when a finished join's result may still be on its way to the installer or HA (ms, elapsedRealtime). */
    @Volatile private var settleUntil = 0L

    /**
     * A Wi-Fi join (from the installer or over Bluetooth) is in flight, or its result was sent moments
     * ago. MainActivity must not restart the process then: joining Wi-Fi is exactly when Home Assistant
     * gets discovered, and a restart would cut the Improv connection before the result arrives.
     */
    val busy: Boolean
        get() = installerJoining || settingsJoining || session?.state == ImprovState.PROVISIONING ||
            SystemClock.elapsedRealtime() < settleUntil
    /** A Wi-Fi change from the settings (#660) is joining or going back: as [installerJoining], no restart then. */
    private var settingsJoining = false

    /** Counts settings joins and ways back: only the latest one's answer clears [settingsJoining]. */
    private var settingsSeq = 0

    /** Installer requests in this process; an outcome only updates [installerWifi] if it's the latest. */
    private var installerSeq = 0
    private var notifying = false

    /** One-line status for logs / diagnostics. */
    @Volatile var status: String = "off"
        private set

    val active: Boolean get() = session?.started == true

    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        app = ctx.applicationContext
        prefs = KioskPrefs(app)
        wifi = WifiProvisioner(app, main, ComponentName(app, app.glassworks.components.admin)).also {
            it.onProgress = { p ->
                val inst = installerWifi
                if (installerJoining && inst != null) installerWifi = inst.copy(detail = p) else progress = p
                refreshOverlay()
            }
        }
        overlay = ImprovOverlay(app).also { it.fallbackActivity = { resumed?.get() } }
        (app as? Application)?.registerActivityLifecycleCallbacks(activityTracker)
        app.glassworks.screen.addListener(proximityListener)

        val probe = ImprovBleServer(app, main, bleListener)
        ble = probe
        Log.i(TAG, "BLE peripheral support: ${probe.capabilityReport()}")
        Log.i(TAG, "Wi-Fi provisioning: ${wifi.status()} sdk=${Platform.apiLevel}")
        if (prefs.improvAuto) main.postDelayed(bootCheck, BOOT_GRACE_MS)
    }

    fun shutdown() {
        if (!initialized) return
        stop("service destroyed")
        // Its change is picked up from what it saved at the next start, which would run beside this join.
        if (settingsJoining) wifi.cancel()
        main.removeCallbacks(bootCheck)
        app.glassworks.screen.removeListener(proximityListener)
        (app as? Application)?.unregisterActivityLifecycleCallbacks(activityTracker)
        initialized = false
    }

    /**
     * Intent extras (adb: `am start -n sh.edm.s1kiosk/.improv.ImprovActivity --ez improv true`):
     *   --ez improv true|false            start / stop provisioning mode
     *   --ez improv_auto true|false       auto-start when there's no network after boot (default true)
     *   --ez improv_proximity_auth true   also authorize on a proximity approach (default: on without touch)
     *   --ez release_device_owner true    clearDeviceOwnerApp() (escape hatch)
     */
    fun handleIntent(i: Intent?) {
        i ?: return
        if (!initialized) return
        if (i.hasExtra("improv_auto")) prefs.improvAuto = i.getBooleanExtra("improv_auto", true)
        if (i.hasExtra("improv_proximity_auth")) prefs.improvProximityAuth = i.getBooleanExtra("improv_proximity_auth", false)
        if (i.getBooleanExtra("release_device_owner", false)) releaseDeviceOwner()
        if (i.hasExtra("improv")) {
            if (i.getBooleanExtra("improv", false)) startOnDemand("intent") else stop("intent")
        }
    }

    fun startOnDemand(why: String) = start(why, isAuto = false)

    private val listening = ImprovListening()

    /** It listens without anybody having asked for it ([listen]): the screen neither wakes nor stays on until a phone comes. */
    private var quiet = false

    /** It only listens, and nobody has allowed anything here: that keeps no Wi-Fi setup open, a phone that just connects included. */
    val onlyListens: Boolean get() = quiet && session?.state == ImprovState.AUTHORIZATION_REQUIRED

    /** Setup asks for Wi-Fi: a phone nearby may send it from now on. Called at every refresh of the setup screen. */
    fun listen() {
        if (!initialized || !listening.due(input, prefs.improvAuto, hasNetwork(), active, SystemClock.elapsedRealtime())) return
        start("setup", isAuto = true, quietly = true)
    }

    /** "Not now" or "Stop" on the setup screen. */
    fun refuse(why: String) {
        listening.refused(SystemClock.elapsedRealtime())
        stop(why)
    }

    /** Started by a tap on the setup screen. */
    fun startFromSetup() = startOnDemand(SETUP_SCREEN)

    /**
     * Wi-Fi setup is behind the settings PIN: ends a session that the setup screen started, or that started by itself.
     * One that Home Assistant or adb started goes on, and so do a join under way (this is called again when it ends) and
     * the word that it worked.
     */
    fun lockSetup() {
        val state = session?.state ?: return
        if (!auto && reason != SETUP_SCREEN) return
        if (state == ImprovState.AUTHORIZATION_REQUIRED || state == ImprovState.AUTHORIZED) stop("setup-closed")
    }

    /** Whether a person, Home Assistant or adb asked for the session, at its start or while it ran. */
    private var asked = false

    /** The session only started by itself, and no join is under way. */
    private val onlyByItself: Boolean
        get() = !asked && session?.state.let { it == ImprovState.AUTHORIZATION_REQUIRED || it == ImprovState.AUTHORIZED }

    /** A test's dashboard is up from now on (#5003): a session that only started by itself ends, but not a join under way. */
    fun testDashboardStarted() { if (onlyByItself) stop("test-dashboard") }

    /** Home Assistant answers on the dashboard, with no network that Android knows: the same. */
    fun homeAnswers() { if (onlyByItself) stop("home-assistant-answers") }

    fun start(why: String, isAuto: Boolean, quietly: Boolean = false) {
        if (!initialized) return
        if (isAuto && app.glassworks.screen.testDashboard != null) {
            Log.i(TAG, "a test's dashboard is up: Improv doesn't start by itself ($why)")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val selfAuth = ImprovSelfAuth.atStart(input, hasNetwork())
        if (active) {
            asked = asked || !isAuto
            quiet = quiet && quietly
            windowEndsAt = now + WINDOW_MS
            Log.i(TAG, "already running; window extended ($why)")
            if (selfAuth && session?.state == ImprovState.AUTHORIZATION_REQUIRED) authorize(NO_TOUCH_WINDOW)
            refreshOverlay()
            return
        }
        val server = ble ?: ImprovBleServer(app, main, bleListener).also { ble = it }
        val s = ImprovSelfAuth.session(effects, input)
        session = s
        asked = !isAuto
        quiet = quietly
        reason = why; auto = isAuto; failure = null; failureRestored = null; progress = null; provisionedUrl = null; connectingSsid = ""; joinPath.sessionStarted()
        startError = null; didntStart = false; bluetoothOff = false; expired = false; advertising = false; clients.clear()
        windowEndsAt = now + WINDOW_MS
        s.start(requireAuthorization = !selfAuth, now = now)
        if (!server.start(s.state, s.capabilities)) {
            session = null
            overlay.hide()
            status = "failed to start"
            // The setup screen says it in the panel's words ([setupFacts]); the log stays English.
            if (startError == null) didntStart = true
            listening.failed(now)
            Log.w(TAG, "Improv didn't start: ${startError ?: "Bluetooth didn't start"} ($why)")
            notifyHost()
            return
        }
        wifi.requestScan()
        if (isAuto) watchNetwork()
        status = "starting ($why)"
        Log.i(TAG, "Improv started: $why; window ${WINDOW_MS / 60000} min; ${wifi.status()}")
        if (selfAuth) Log.i(TAG, "authorized by $NO_TOUCH_WINDOW")
        if (!quiet) app.glassworks.screen.wake(ScreenReason.IMPROV)
        refreshOverlay()
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun stop(why: String) {
        val s = session ?: return
        Log.i(TAG, "Improv stopped: $why (state=${s.state})")
        if (s.state == ImprovState.PROVISIONING && !installerJoining) wifi.cancel()
        s.stop()
        session = null
        asked = false
        ble?.stop()
        unwatchNetwork()
        main.removeCallbacks(tick)
        main.removeCallbacks(delayedStop)
        overlay.hide()
        advertising = false
        clients.clear()
        expired = (why == WINDOW_EXPIRED)
        status = "off ($why)"
        notifyHost()
    }

    fun authorize(source: String, byUser: Boolean = false) {
        val s = session ?: return
        if (byUser) asked = true
        Log.i(TAG, "authorized by $source")
        failure = null
        failureRestored = null
        s.authorize(SystemClock.elapsedRealtime())
    }

    /**
     * Joins [ssid] with the Wi-Fi details sent from the computer (the web installer, over Improv
     * Serial: [ImprovSerialServer]), on the same [WifiProvisioner] as Improv via BLE (it turns Wi-Fi
     * on first if it is off). Progress shows in the setup screen's Wi-Fi step through
     * [installerWifi]; [done] gets the outcome (main thread), also when a newer request superseded
     * this one. [psk] is never logged. Returns false if the controller isn't up yet (KioskService
     * not created).
     */
    fun connectFromInstaller(
        ssid: String,
        psk: String,
        /** Where it came from: Kiln over USB, the panel's setup page, or its own screen. The done card says so. */
        via: ImprovDone.Via,
        hidden: Boolean? = null,
        done: ((WifiProvisioner.Outcome) -> Unit)? = null,
    ): Boolean {
        if (!initialized) return false
        if (session?.state == ImprovState.PROVISIONING) {
            // The installer wins; Improv's attempt reports "superseded" and asks for the details again.
            Log.i(TAG, "installer Wi-Fi supersedes the Improv attempt")
        }
        val seq = ++installerSeq
        Log.i(TAG, "installer Wi-Fi: joining the chosen network")
        installerWifi = InstallerWifi(ssid, InstallerWifi.Phase.CONNECTING, via = via)
        installerJoining = true
        joinPath.sent(via, ssid)
        app.glassworks.screen.wake(ScreenReason.INSTALLER_WIFI)
        app.glassworks.setupHotspot?.configured() // off first: on most devices the radio can't join while it runs (#197)
        refreshOverlay()
        join(ssid, psk, hidden) { outcome -> onInstallerOutcome(seq, ssid, via, outcome); done?.invoke(outcome) }
        return true
    }

    /** Counts [join]s: only the latest one's end is the settings' Wi-Fi change's to hear. */
    private var joinSeq = 0

    /**
     * A join from Bluetooth, Kiln or the setup page. It is newer than a Wi-Fi change from the settings that is under way,
     * so the change is told before it starts and how it ended ([dev.glassworks.net.WifiChange.otherJoinStarted]): the
     * change must not take the panel off this network. [done] on the main thread.
     */
    private fun join(ssid: String, psk: String, hidden: Boolean? = null, done: (WifiProvisioner.Outcome) -> Unit) {
        val seq = ++joinSeq
        app.glassworks.wifiChange?.otherJoinStarted(ssid)
        wifi.connect(ssid, psk, hidden) { o ->
            main.post {
                done(o)
                if (seq == joinSeq) app.glassworks.wifiChange?.otherJoinEnded(o is WifiProvisioner.Outcome.Connected)
            }
        }
    }

    // ---- Wi-Fi changes from the settings (#660), on the same provisioner as every other join

    /** The provisioner, once the controller is up: the settings' Wi-Fi change reads and joins through it. */
    val provisioner: WifiProvisioner? get() = if (initialized) wifi else null

    /**
     * Joins [ssid] for a Wi-Fi change from the settings ([dev.glassworks.net.WifiChange]), on the same provisioner as
     * Bluetooth and the installer: a newer join from either supersedes this one, and this one supersedes theirs. The
     * setup screen's Wi-Fi step doesn't show it. [psk] is never logged. False if the controller isn't up yet.
     */
    fun joinFromSettings(ssid: String, psk: String, done: (WifiProvisioner.Outcome) -> Unit): Boolean {
        if (!initialized) return false
        Log.i(TAG, "settings Wi-Fi change: joining the chosen network")
        val seq = ++settingsSeq
        settingsJoining = true
        wifi.connect(ssid, psk) { o -> main.post { settingsDone(seq); done(o) } }
        return true
    }

    /** [WifiProvisioner.useSaved] for a Wi-Fi change from the settings; false if the controller isn't up yet. */
    fun useSavedFromSettings(to: WifiProvisioner.OnNetwork, done: (WifiProvisioner.Outcome) -> Unit): Boolean {
        if (!initialized) return false
        val seq = ++settingsSeq
        settingsJoining = true
        wifi.useSaved(to) { o -> main.post { settingsDone(seq); done(o) } }
        return true
    }

    /** [WifiProvisioner.goBack] for a Wi-Fi change from the settings; false if the controller isn't up yet. */
    fun goBackFromSettings(to: WifiProvisioner.OnNetwork, before: WifiProvisioner.Before, done: (WifiProvisioner.Outcome) -> Unit): Boolean {
        if (!initialized) return false
        val seq = ++settingsSeq
        settingsJoining = true
        wifi.goBack(to, before) { o -> main.post { settingsDone(seq); done(o) } }
        return true
    }

    /** A settings join or way back answered: busy ends only with the latest one's answer, a superseded one's changes nothing. */
    private fun settingsDone(seq: Int) {
        if (seq != settingsSeq) return
        settingsJoining = false
        settleUntil = SystemClock.elapsedRealtime() + SETTLE_MS
    }

    /**
     * A fresh Wi-Fi scan for the installer (turns Wi-Fi on if it is off); [done] on the main thread
     * with what WifiManager reports. False if the controller isn't up yet.
     */
    fun scanFromInstaller(done: (List<ScannedNetwork>) -> Unit): Boolean {
        if (!initialized) return false
        wifi.scanFresh(ImprovSerialServer.SCAN_TIMEOUT_MS, done)
        return true
    }

    /** Whether [joinsHere] has asked for the scan once: a device owner gets the permission for it that way. */
    private var askedToScan = false

    /**
     * Somebody can pick a network on the panel's own screen and type its password: the app may join it without Android
     * asking anybody, and may read what a scan finds. Elsewhere Android's own Wi-Fi page does it.
     */
    val joinsHere: Boolean
        get() {
            if (!initialized || !wifi.legacyApiAllowed) return false
            if (!wifi.hasLocationAccess && !askedToScan) { askedToScan = true; wifi.scan() }
            return wifi.hasLocationAccess
        }

    private fun onInstallerOutcome(seq: Int, ssid: String, via: ImprovDone.Via, o: WifiProvisioner.Outcome) {
        settleUntil = SystemClock.elapsedRealtime() + SETTLE_MS
        val result = when (o) {
            is WifiProvisioner.Outcome.Connected -> {
                Log.i(TAG, "installer Wi-Fi: connected to the chosen network")
                InstallerWifi(ssid, InstallerWifi.Phase.CONNECTED, o.ip, via = via)
            }
            is WifiProvisioner.Outcome.Failed -> {
                Log.i(TAG, "installer Wi-Fi: joining the chosen network failed: $o")
                InstallerWifi(ssid, InstallerWifi.Phase.FAILED, o.reason, o.restored, via)
            }
        }
        if (seq != installerSeq) return // superseded by a newer request: that one is on screen
        if (o is WifiProvisioner.Outcome.Connected) joinPath.joined() else joinPath.failed(via)
        installerJoining = false
        installerWifi = result
        refreshOverlay()
    }

    /** The host's visibility changed: show or hide the overlay accordingly. */
    fun refreshUi() {
        if (initialized) refreshOverlay()
    }

    private fun notifyHost() {
        if (notifying) return
        notifying = true
        try { inlineHost?.onImprovChanged() } catch (t: Throwable) { Log.w(TAG, "setup screen update failed", t) }
        finally { notifying = false }
    }

    private fun inline(): Boolean = runCatching { inlineHost?.showsImprovInline() == true }.getOrDefault(false)

    private fun releaseDeviceOwner() {
        val dpm = app.getSystemService(DevicePolicyManager::class.java) ?: return
        if (!dpm.isDeviceOwnerApp(app.packageName)) {
            Log.i(TAG, "release_device_owner: not device owner; nothing to do")
            return
        }
        try {
            @Suppress("DEPRECATION")
            dpm.clearDeviceOwnerApp(app.packageName)
            Log.i(TAG, "release_device_owner: cleared; deviceOwner=${dpm.isDeviceOwnerApp(app.packageName)}. " +
                "The device admin is removed too: re-run `dpm set-active-admin .../.AdminReceiver` for lockNow.")
        } catch (e: Exception) {
            Log.e(TAG, "clearDeviceOwnerApp failed", e)
        }
    }

    // ---- session effects

    private val effects = object : ImprovSession.Effects {
        override fun publishState(state: ImprovState) {
            Log.i(TAG, "state -> $state")
            if (state == ImprovState.PROVISIONED) settleUntil = SystemClock.elapsedRealtime() + SETTLE_MS
            ble?.setState(state)
            status = "${state.name.lowercase()} ($reason)"
            if (state == ImprovState.PROVISIONED) {
                main.removeCallbacks(delayedStop)
                main.postDelayed(delayedStop, STOP_DELAY_MS)
            }
            refreshOverlay()
        }

        override fun publishError(error: ImprovError) {
            if (error != ImprovError.NONE) Log.w(TAG, "error -> $error")
            ble?.setError(error)
        }

        override fun sendResult(packet: ByteArray) {
            Log.i(TAG, "RPC result ${packet.size} bytes: cmd=${packet[0]}")
            ble?.sendResult(packet)
        }

        override fun identify() {
            Log.i(TAG, "identify")
            app.glassworks.screen.wake(ScreenReason.IMPROV_IDENTIFY)
            if (inline()) {
                inlineHost?.onImprovIdentify()
            } else {
                if (!overlay.isShown) refreshOverlay()
                overlay.flash()
            }
            beep(3)
        }

        override fun startWifi(ssid: String, password: String) {
            connectingSsid = ssid
            joinPath.sent(ImprovDone.Via.BLUETOOTH, ssid)
            failure = null
            failureRestored = null
            progress = null
            installerJoining = false
            app.glassworks.setupHotspot?.configured()
            refreshOverlay()
            join(ssid, password) { outcome -> onWifiOutcome(outcome) }
        }

        override fun scanNetworks(): List<ScannedNetwork> = wifi.scan()

        override fun deviceInfo(): List<String> = app.glassworks.let { ImprovIdentity.ble(it.frame, it.build) }

        override fun maxResultSize(): Int = ble?.maxNotify()?.coerceAtMost(Improv.MAX_PACKET) ?: Improv.MAX_PACKET
    }

    private fun onWifiOutcome(o: WifiProvisioner.Outcome) {
        val s = session ?: return
        val now = SystemClock.elapsedRealtime()
        when (o) {
            is WifiProvisioner.Outcome.Connected -> {
                provisionedUrl = o.ip?.let { "http://$it:${OAuth.SIGNIN_PORT}/" }
                Log.i(TAG, "connected to the chosen network via ${o.method}; ip=${o.ip}; redirect=$provisionedUrl")
                joinPath.joined()
                s.onWifiResult(true, provisionedUrl, now)
            }
            is WifiProvisioner.Outcome.Failed -> {
                failure = o.reason
                failureRestored = o.restored
                joinPath.failed(ImprovDone.Via.BLUETOOTH)
                Log.w(TAG, "connect failed: $o")
                s.onWifiResult(false, null, now)
                windowEndsAt = maxOf(windowEndsAt, now + 2 * 60_000L)
            }
        }
        refreshOverlay()
    }

    // ---- BLE events

    private val bleListener = object : ImprovBleServer.Listener {
        override fun onRpcWrite(chunk: ByteArray) {
            session?.onRpcWrite(chunk, SystemClock.elapsedRealtime())
        }

        override fun onClientConnected(address: String) {
            Log.i(TAG, "client connected: $address")
            if (session != null) clients += address
            if (session != null && quiet) app.glassworks.screen.wake(ScreenReason.IMPROV) // now it has something to ask
            refreshOverlay()
        }

        override fun onClientDisconnected(address: String) {
            Log.i(TAG, "client disconnected: $address")
            clients -= address
            session?.onDisconnect()
            refreshOverlay()
        }

        override fun onBluetoothOff() { bluetoothOff = true }

        override fun onAdvertising(ok: Boolean, detail: String) {
            if (ok) {
                Log.i(TAG, "advertising: $detail")
                status = "${session?.state?.name?.lowercase()} ($reason), advertising"
                if (session != null) advertising = true
                refreshOverlay()
            } else {
                Log.e(TAG, "advertising failed: $detail")
                status = "advertising failed: $detail"
                startError = detail
                listening.failed(SystemClock.elapsedRealtime())
                if (session != null) stop("advertising failed") else notifyHost()
            }
        }
    }

    // ---- timers

    private val tick = object : Runnable {
        override fun run() {
            val s = session ?: return
            val now = SystemClock.elapsedRealtime()
            s.tick(now)
            if (now >= windowEndsAt && s.state != ImprovState.PROVISIONING && s.state != ImprovState.PROVISIONED) {
                stop(WINDOW_EXPIRED)
                return
            }
            val idle = quiet && clients.isEmpty() && s.state == ImprovState.AUTHORIZATION_REQUIRED
            if ((overlay.isShown || inline()) && s.state != ImprovState.PROVISIONED && !idle) app.glassworks.screen.userActivity()
            if (s.state == ImprovState.AUTHORIZED) refreshOverlay() // countdown
            main.postDelayed(this, 1000)
        }
    }

    private val delayedStop = Runnable { stop("provisioned") }

    private val bootCheck = Runnable {
        if (!hasNetwork() && prefs.improvAuto) {
            if (app.glassworks.pinLock(app).locksWifiSetup(input)) {
                Log.i(TAG, "no network ${BOOT_GRACE_MS / 1000}s after start, but a settings PIN is set: not starting Improv automatically")
                return@Runnable
            }
            if (runCatching { inlineHost?.homeAnswers() == true }.getOrDefault(false)) {
                Log.i(TAG, "no network ${BOOT_GRACE_MS / 1000}s after start, but Home Assistant answers on the dashboard: not starting Improv")
                return@Runnable
            }
            Log.i(TAG, "no network ${BOOT_GRACE_MS / 1000}s after start: starting Improv")
            start("no network after boot", isAuto = true, quietly = active && quiet) // one that only listens goes on doing that
        } else {
            Log.i(TAG, "network present after boot; Improv not needed")
        }
    }

    private fun hasNetwork(): Boolean = runCatching {
        app.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    }.getOrDefault(false)

    /** Auto mode: if a network shows up by other means, report PROVISIONED and stop (like ESPHome). */
    private fun watchNetwork() {
        if (netCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    val s = session ?: return@post
                    if (s.state == ImprovState.AUTHORIZATION_REQUIRED || s.state == ImprovState.AUTHORIZED) {
                        Log.i(TAG, "network appeared externally; ending provisioning")
                        s.onProvisionedExternally()
                    }
                }
            }
        }
        runCatching { Platform.registerDefaultNetworkCallback(app.getSystemService(ConnectivityManager::class.java), cb) }
            .onSuccess { netCallback = cb }
    }

    private fun unwatchNetwork() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching { app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
    }

    // ---- physical authorization alternatives

    private val proximityListener: () -> Unit = {
        val n = app.glassworks.screen.near
        val was = lastNear
        lastNear = n // first: a start wakes the screen, which calls this again
        if (n && !was) onApproach()
    }

    /**
     * Someone walked up (the screen's presence went near). Where approach authorization is on, it authorizes a waiting
     * session. Without touch it also starts Improv again once its window has closed, still only while offline
     * ([ImprovSelfAuth.onApproach]), and the session's 10 minutes last at least as long as the authorization.
     */
    private fun onApproach() {
        val proximityAuth = ImprovSelfAuth.proximityAuth(input, prefs.improvProximityAuthChosen)
        if (!ImprovSelfAuth.onApproach(input, hasNetwork(), proximityAuth)) return
        val s = session
        when {
            s?.state == ImprovState.AUTHORIZATION_REQUIRED -> {
                authorize(if (input == Input.NONE) "approach, $NO_TOUCH_WINDOW" else "proximity")
                if (input == Input.NONE) windowEndsAt = maxOf(windowEndsAt, s.authorizedUntil)
            }
            s == null && input == Input.NONE && prefs.improvAuto -> start("approach with no network", isAuto = true)
        }
    }

    /** Whether the screen takes a tap: without one nobody can press Allow ([ImprovSelfAuth]). */
    private val input: Input get() = app.glassworks.frame.input

    private val activityTracker = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { resumed = WeakReference(a) }
        override fun onActivityPaused(a: Activity) { if (resumed?.get() === a) resumed = null }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    private fun beep(times: Int) {
        val tg = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull() ?: return
        for (k in 0 until times) main.postDelayed({ runCatching { tg.startTone(ToneGenerator.TONE_PROP_BEEP, 150) } }, k * 400L)
        main.postDelayed({ tg.release() }, times * 400L + 300)
    }

    // ---- overlay

    private fun refreshOverlay() {
        notifyHost() // first: it may bring up the setup screen (offline + Improv running)
        val s = session ?: return overlay.hide()
        if (inline()) return overlay.hide()
        val m = when (s.state) {
            // Without touch nothing here can allow it while online (ImprovSelfAuth): no buttons, and the way that works.
            ImprovState.AUTHORIZATION_REQUIRED -> if (input == Input.NONE) ImprovOverlay.Model(
                label = T("provisioning.improv.label"),
                title = T("provisioning.improv.no_touch.title"),
                body = T("provisioning.improv.no_touch.body"),
            ) else ImprovOverlay.Model(
                label = T("provisioning.improv.label"),
                title = T("provisioning.improv.ask.title"),
                body = if (auto) T("provisioning.improv.ask.body_offline") else T("provisioning.improv.ask.body"),
                primary = T("provisioning.improv.allow") to { authorize("button", byUser = true) },
                secondary = T("provisioning.improv.not_now") to { stop("dismissed on panel") },
            )
            ImprovState.AUTHORIZED -> {
                val left = ((s.authorizedUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999) / 1000
                val fail = failure
                ImprovOverlay.Model(
                    label = T("provisioning.improv.allowed_for", "time" to String.format(Language.locale, "%d:%02d", left / 60, left % 60)),
                    title = if (fail != null) T("provisioning.improv.failed", "network" to connectingSsid) else T("provisioning.improv.ready"),
                    body = if (fail != null) WifiStep.failureText(fail, failureRestored)
                        else if (!wifi.legacyApiAllowed) T("provisioning.improv.ready.body_approve") else T("provisioning.improv.ready.body"),
                    secondary = (T("provisioning.improv.stop") to { stop("stopped on panel") }).takeIf { input == Input.TOUCH },
                    accent = if (fail != null) ImprovOverlay.ROSE else ImprovOverlay.SKY,
                )
            }
            ImprovState.PROVISIONING -> ImprovOverlay.Model(
                label = T("provisioning.improv.label.connecting"),
                title = T("provisioning.improv.connecting", "network" to connectingSsid),
                body = progress?.let(WifiWords::progress) ?: T("provisioning.improv.connecting.body"),
                accent = ImprovOverlay.AMBER,
                busy = true,
            )
            ImprovState.PROVISIONED -> {
                // Phones nearby still hear it for [STOP_DELAY_MS].
                if (!joinPath.showsCard(setUp = SetupState.setUpBefore(prefs.haBase != null, prefs.haSeen, prefs.apiEncryption, prefs.haSetupSkipped))) return overlay.hide()
                val c = joinPath.card(provisionedUrl)
                ImprovOverlay.Model(
                    label = c.label, title = c.title, body = c.body,
                    primary = (T("provisioning.improv.done") to { overlay.hide() }).takeIf { input == Input.TOUCH },
                    accent = ImprovOverlay.GREEN,
                    mark = c.mark,
                )
            }
        }
        overlay.show(m)
    }
}
