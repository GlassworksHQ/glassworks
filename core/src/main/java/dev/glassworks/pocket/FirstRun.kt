/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.util.Log
import android.view.InputDevice
import dev.glassworks.GlassworksApp
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Input
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.setup.SetupHome
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.SetupState

/**
 * Whether this install still has to ask "How will you use Glassworks?" (#1878): once, in an app that can be Glassworks
 * Pocket ([GlassworksApp.pocket]), opened by hand on an ordinary phone or tablet that nobody has set up yet, also after an
 * update or an earlier start (#5530). Every other start goes where it always went. The answer is written down
 * ([SetupPrefs.firstRun]), and so is that a panel needs none, so it never meets the question later, whatever changes on it.
 * In doubt it isn't asked: a panel that stops for a question nobody is there to answer is worse than a phone that has to
 * find Pocket in the settings ([offers]).
 *
 * Until it's answered nothing of a wall panel runs, not even after a restart of the device. Main thread, but for the
 * receivers' and the service's own.
 */
object FirstRun {
    private const val TAG = "Glassworks"

    /** Nobody has answered yet. */
    private const val ASKING = "asking"

    /** Glassworks Pocket was picked, and its setup isn't done. */
    private const val POCKET = "pocket"

    /**
     * Answered, or never to be asked. 1.3.0-beta.1 wrote "settled" instead, also for every phone that was only updated or had
     * run before, so that one says nothing: it's looked at again.
     */
    private const val TOLD = "told"

    /** What decides it. The first two are reasons to ask, the others not to. */
    internal class Facts(
        /** The app can be Glassworks Pocket: GitHub's and Google Play's build of the generic app, not the legacy one. */
        val offered: Boolean,
        /** It has a touchscreen, and it's no TV, watch or car. */
        val touch: Boolean,
        /** A device made for a wall. */
        val wall: Boolean,
        /** A tablet Glassworks has a frame for ([GenericAndroid.KNOWN]): mostly a panel, but it's carried around too. */
        val known: Boolean,
        /** Kiln or another tool over adb set it up, or it already is the home screen or the device's admin. */
        val prepared: Boolean,
        /** Someone set the panel up, or began to, or it has shown a dashboard ([setUp]). */
        val setUp: Boolean,
    ) {
        /** A phone or tablet, which may be either. */
        val either get() = offered && touch && !wall
    }

    internal fun asks(f: Facts): Boolean = f.either && !f.known && !f.prepared && !f.setUp

    /**
     * The wall panel's settings have "Use as Glassworks Pocket": also once it's set up, on one that Kiln prepared or that is
     * the home screen, and on a tablet with a frame. Someone has to open the settings and confirm it there, so no panel stops at it.
     */
    fun offers(context: Context): Boolean = offered(context) && facts(context).either

    /**
     * The wall panel's activity was started with [intent]: true when the question, or Pocket's setup, comes up instead.
     * Only the launcher's entry may lead there. Whoever starts [MainActivity] by its name is adb, Kiln or the app itself,
     * and means the panel.
     */
    fun opens(activity: MainActivity, intent: Intent?): Boolean {
        if (!offered(activity)) return false
        if (intent?.component?.className == activity.javaClass.name) {
            wallPanel(activity)
            return false
        }
        return open(activity)
    }

    /** The question, or Pocket's setup, is still open. */
    fun open(context: Context): Boolean {
        if (!offered(context)) return false
        val saved = SetupPrefs(context)
        if (saved.firstRun == TOLD) return false
        val kiosk = KioskPrefs(context)
        val asked = asked(saved)
        val asks = !kiosk.pocket && when (saved.firstRun) {
            POCKET -> true // someone picked it by hand, maybe in the settings of a panel that Kiln prepared
            ASKING -> !(prepared(context) || known()) || SetupHome.saved(context) != null // back from Pocket's setup, whose home doesn't go unasked
            else -> asks(facts(context).also(::log))
        }
        when {
            !asks -> settle(context, saved)
            !asked -> {
                saved.firstRun = ASKING
                Log.i(TAG, "First run: asking how Glassworks is used")
            }
        }
        return asks
    }

    /** The question has come up, and what's stored since is Pocket's setup's. */
    private fun asked(saved: SetupPrefs) = saved.firstRun == ASKING || saved.firstRun == POCKET

    /** Glassworks Pocket was picked ([picked]), or taken back. Nothing once it's settled: a screen left open doesn't undo that. */
    fun pickPocket(context: Context, picked: Boolean) {
        val saved = SetupPrefs(context)
        if (saved.firstRun == TOLD) return
        // Pocket's setup asks which home, and from here on takes the one that's stored for the answer.
        if (picked && onlyFound(context)) KioskPrefs(context).setHaUrl("", "")
        saved.firstRun = if (picked) POCKET else ASKING
    }

    /**
     * The address that's stored is one the app found on the network by itself, before the question: nobody typed or picked
     * it, or signed in there. It says nothing of what someone wants, and a wall panel keeps it.
     */
    internal fun onlyFound(context: Context): Boolean =
        SetupPrefs(context).firstRun != POCKET && KioskPrefs(context).let { found(it) && !it.hasAuth }

    private fun found(kiosk: KioskPrefs) = kiosk.isAutoUrl && kiosk.haUrlSource == HaDiscovery.SOURCE_MDNS && !kiosk.haUrlChosen

    /**
     * "Wall panel" may have been the wrong answer: setup has "Use as an app instead", for as long as nobody has signed in, or
     * ever had a dashboard here. Not on one that Kiln prepared or that is the home screen: that's a panel.
     */
    fun mayStartOver(context: Context): Boolean {
        if (!offered(context) || !facts(context).let { it.either && !it.prepared }) return false
        val kiosk = KioskPrefs(context)
        return !kiosk.hasAuth && !SetupPrefs(context).signedInOnce && !showedDashboard(kiosk) && !kiosk.lanSetupOver && !kiosk.apiEncryption
    }

    /**
     * Pocket was picked on a wall panel, with no Home Assistant to go there with ([PocketMode.fromPanel]) or nobody signed in to
     * it ([PocketMode.startOver]): its setup comes up next. As [pickPocket], for one that was settled. An address nobody typed or
     * picked goes, however the panel came by it: on the network, or from Home Assistant itself over ESPHome.
     */
    internal fun startPocket(context: Context) {
        val kiosk = KioskPrefs(context)
        if (kiosk.isAutoUrl && !kiosk.haUrlChosen && kiosk.haUrlSource in listOf(HaDiscovery.SOURCE_MDNS, HaDiscovery.SOURCE_ESPHOME)) kiosk.setHaUrl("", "")
        SetupPrefs(context).firstRun = POCKET
    }

    /** Pocket was picked and its setup isn't done: it goes on where it was left. */
    fun pocketPicked(context: Context): Boolean = SetupPrefs(context).firstRun == POCKET

    /** Pocket's setup is done, or the mode was picked elsewhere ([PocketMode.choose]). */
    internal fun done(context: Context) { SetupPrefs(context).firstRun = TOLD }

    /** It's a wall panel, and starts its own setup from the beginning: nothing of Pocket's stays. */
    fun wallPanel(context: Context) {
        if (!offered(context)) return
        val saved = SetupPrefs(context)
        if (saved.firstRun != TOLD) settle(context, saved)
    }

    private fun settle(context: Context, saved: SetupPrefs) {
        // Only what Pocket's setup wrote: before the question was asked, or once the app is Pocket, it isn't its to remove.
        if (asked(saved) && !KioskPrefs(context).pocket) {
            saved.explainsPermissions = true // a panel's first setup comes next
            if (!onlyFound(context)) SetupHome.forget(context)
        }
        saved.firstRun = TOLD
    }

    private fun parts(context: Context): PocketParts? = (context.applicationContext as? GlassworksApp)?.pocket

    private fun offered(context: Context) = parts(context) != null

    private fun facts(context: Context) =
        Facts(offered = true, touch = touch(context), wall = wall(), known = known(), prepared = prepared(context), setUp = setUp(KioskPrefs(context)) || onManage(context))

    private fun log(f: Facts) { Log.i(TAG, "First run: touch=${f.touch} wall=${f.wall} known=${f.known} prepared=${f.prepared} setUp=${f.setUp}") }

    /**
     * Any trace of someone at the panel's setup, or of Home Assistant having added it. A panel finds Home Assistant on the
     * network by itself, within seconds of its first start: that address alone is nobody's doing.
     */
    private fun setUp(kiosk: KioskPrefs): Boolean =
        // [KioskPrefs.lanSetupOver]: Home Assistant has added it, or it has a PIN.
        kiosk.hasAuth || showedDashboard(kiosk) || kiosk.usedAsPanel || SetupState.setUpBefore(kiosk.haBase != null && !found(kiosk), kiosk.lanSetupOver, kiosk.apiEncryption, kiosk.haSetupSkipped)

    /** Somebody has signed in to the panel's Manage page, with the code on its screen. */
    private fun onManage(context: Context) = java.io.File(context.filesDir, dev.glassworks.manage.SESSIONS_FILE).exists()

    /**
     * Home Assistant's page has been up here, signed in. Someone may have done that in the page itself, or their network is
     * a trusted one, and then such a panel may have an address it found and nothing else. The page tells the app its
     * colors and its dashboards once it's connected, which the login page never is, and they have been kept since long
     * before 1.2.0.
     */
    private fun showedDashboard(kiosk: KioskPrefs): Boolean =
        kiosk.haColors != null || kiosk.haDark != null || !DashboardOptions.parse(kiosk.dashboardsJson).isNullOrEmpty()

    private fun touch(context: Context): Boolean {
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) || pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return false
        val kind = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (kind != Configuration.UI_MODE_TYPE_NORMAL && kind != Configuration.UI_MODE_TYPE_DESK) return false
        val input = context.getSystemService(InputManager::class.java) ?: return true
        return GenericAndroid.inputOf(input.inputDeviceIds) { input.getInputDevice(it)?.supportsSource(InputDevice.SOURCE_TOUCHSCREEN) == true } == Input.TOUCH
    }

    private fun known() = Platform.model in GenericAndroid.KNOWN

    private fun wall() = DeviceFrame.of(DeviceFrame::systemProperty) != null ||
        wallHardware(Platform.manufacturer, Build.BRAND.orEmpty(), Build.DEVICE.orEmpty(), Platform.model)

    /**
     * The wall panels with an app of their own, which someone may still put this one on: the Aqara S1 Plus, Shelly's Wall
     * Displays (brand Shelly) and Sonoff's NSPanel Pros (whose Android goes by the name of their board, px30_evb or PX30_Android11).
     */
    internal fun wallHardware(manufacturer: String, brand: String, device: String, model: String): Boolean =
        listOf(manufacturer, brand, model).any { v -> WALL_MAKERS.any { v.contains(it, ignoreCase = true) } } || device.startsWith("px30", ignoreCase = true)

    private val WALL_MAKERS = listOf("shelly", "sonoff", "nspanel", "aqara")

    /**
     * Kiln grants WRITE_SECURE_SETTINGS before it first starts the app, and no hand can: Android has no screen for it.
     * It also makes the app a device admin, and the home screen where the frame wants that.
     */
    private fun prepared(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED ||
            GenericAndroid.adminActive(context) || Platform.isHomeApp(context)
}
