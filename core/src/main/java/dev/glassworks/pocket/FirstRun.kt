/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.Manifest
import android.content.ComponentName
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
import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.Input
import dev.glassworks.platform.Platform
import dev.glassworks.pocket.setup.SetupHome
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.SetupState

/**
 * Whether this install still has to ask "How will you use Glassworks?" (#1878): once, on a fresh install of an app that
 * can be Glassworks Pocket ([GlassworksApp.pocket]), opened by hand on an ordinary phone or tablet. Every other
 * start goes where it always went. It's looked at once per install and written down ([SetupPrefs.firstRun]), so a panel
 * never meets the question later, whatever changes on it. In doubt it isn't asked: a panel that stops for a question
 * nobody is there to answer is worse than a phone that has to find Pocket in the settings.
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

    /** Answered, or never to be asked. */
    private const val SETTLED = "settled"

    /** What decides it. Each is true for a reason not to ask, but the first two and the last. */
    internal class Facts(
        /** The app can be Glassworks Pocket: GitHub's and Google Play's build of the generic app, not the legacy one. */
        val offered: Boolean,
        /** It has a touchscreen, and it's no TV, watch or car. */
        val touch: Boolean,
        /** A device made for a wall, or one Glassworks has a frame for. */
        val recognized: Boolean,
        /** The app was updated since it was installed. */
        val updated: Boolean,
        /** The app has run on this device before, as any version. */
        val ranBefore: Boolean,
        /** Home Assistant is known, has added the panel, or someone signed in. */
        val setUp: Boolean,
        /** Kiln or another tool over adb set it up, or it already is the home screen or the device's admin. */
        val prepared: Boolean,
        /**
         * Pocket's launcher entry is on, which only picking Pocket does: someone cleared the app's storage on a phone that
         * was Pocket. Android keeps the entry through that. So the app's updates say nothing here: it was no panel.
         */
        val wasPocket: Boolean,
    )

    internal fun asks(f: Facts): Boolean =
        f.offered && f.touch && !f.recognized && (!f.updated || f.wasPocket) && !f.ranBefore && !f.setUp && !f.prepared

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
        val state = saved.firstRun
        if (state == SETTLED) return false
        val asks = if (state == null) asks(facts(context)) else !KioskPrefs(context).pocket && !prepared(context)
        when {
            !asks -> settle(context, saved)
            state == null -> { saved.firstRun = ASKING; Log.i(TAG, "First run: asking how Glassworks is used") }
        }
        return asks
    }

    /** Glassworks Pocket was picked ([picked]), or taken back. Nothing once it's settled: a screen left open doesn't undo that. */
    fun pickPocket(context: Context, picked: Boolean) {
        val saved = SetupPrefs(context)
        if (saved.firstRun != SETTLED) saved.firstRun = if (picked) POCKET else ASKING
    }

    /** Pocket was picked and its setup isn't done: it goes on where it was left. */
    fun pocketPicked(context: Context): Boolean = SetupPrefs(context).firstRun == POCKET

    /** Pocket's setup is done. */
    internal fun done(context: Context) { SetupPrefs(context).firstRun = SETTLED }

    /** It's a wall panel, and starts its own setup from the beginning: nothing of Pocket's stays. */
    fun wallPanel(context: Context) {
        if (!offered(context)) return
        val saved = SetupPrefs(context)
        if (saved.firstRun != SETTLED) settle(context, saved)
    }

    private fun settle(context: Context, saved: SetupPrefs) {
        // Only what Pocket's setup wrote: before the question was asked, or once the app is Pocket, it isn't its to remove.
        if (saved.firstRun != null && !KioskPrefs(context).pocket) SetupHome.forget(context)
        saved.firstRun = SETTLED
        // Its storage was cleared, and now it's a panel: the panel's own entry back, which is also how it's the home screen.
        parts(context)?.takeIf { !KioskPrefs(context).pocket && pocketEntryOn(context, it) }?.let { PocketMode.syncEntries(context, it) }
    }

    private fun parts(context: Context): PocketParts? = (context.applicationContext as? GlassworksApp)?.pocket

    private fun offered(context: Context) = parts(context) != null

    private fun pocketEntryOn(context: Context, parts: PocketParts): Boolean =
        context.packageManager.getComponentEnabledSetting(ComponentName(context.packageName, parts.pocketEntry)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    private fun facts(context: Context): Facts {
        val kiosk = KioskPrefs(context)
        val setup = SetupPrefs(context)
        return Facts(
            offered = true,
            touch = touch(context),
            recognized = recognized(),
            updated = updated(context),
            // The runtime's own marks: any start that got as far as the panes left them (GlassworksRuntime.migrateDeviceSteps).
            ranBefore = kiosk.deviceStepsMigrated || setup.thisDeviceMigrated || setup.dashboardMigrated,
            setUp = kiosk.hasAuth || SetupState.setUpBefore(kiosk.haBase != null, kiosk.haSeen, kiosk.apiEncryption, kiosk.haSetupSkipped),
            prepared = prepared(context),
            wasPocket = parts(context)?.let { pocketEntryOn(context, it) } == true,
        ).also {
            Log.i(TAG, "First run: touch=${it.touch} recognized=${it.recognized} updated=${it.updated} ranBefore=${it.ranBefore} setUp=${it.setUp} prepared=${it.prepared} wasPocket=${it.wasPocket}")
        }
    }

    private fun touch(context: Context): Boolean {
        val pm = context.packageManager
        if (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) || pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return false
        val kind = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (kind != Configuration.UI_MODE_TYPE_NORMAL && kind != Configuration.UI_MODE_TYPE_DESK) return false
        val input = context.getSystemService(InputManager::class.java) ?: return true
        return GenericAndroid.inputOf(input.inputDeviceIds) { input.getInputDevice(it)?.supportsSource(InputDevice.SOURCE_TOUCHSCREEN) == true } == Input.TOUCH
    }

    private fun recognized() = DeviceFrame.of(DeviceFrame::systemProperty) != null || Platform.model in GenericAndroid.KNOWN ||
        wallHardware(Platform.manufacturer, Build.BRAND.orEmpty(), Build.DEVICE.orEmpty(), Platform.model)

    /**
     * The wall panels with an app of their own, which someone may still put this one on: the Aqara S1 Plus, Shelly's Wall
     * Displays (brand Shelly) and Sonoff's NSPanel Pros (whose Android goes by the name of their board, px30_evb or PX30_Android11).
     */
    internal fun wallHardware(manufacturer: String, brand: String, device: String, model: String): Boolean =
        listOf(manufacturer, brand, model).any { v -> WALL_MAKERS.any { v.contains(it, ignoreCase = true) } } || device.startsWith("px30", ignoreCase = true)

    private val WALL_MAKERS = listOf("shelly", "sonoff", "nspanel", "aqara")

    /** True too when Android can't say. */
    @Suppress("DEPRECATION") // the flags overload that replaces it needs Android 13
    private fun updated(context: Context): Boolean = runCatching {
        // Someone else on the device may have had it first: then it is older than its install here.
        context.packageManager.getPackageInfo(context.packageName, 0).let { it.lastUpdateTime > it.firstInstallTime }
    }.getOrDefault(true)

    /**
     * Kiln grants WRITE_SECURE_SETTINGS before it first starts the app, and no hand can: Android has no screen for it.
     * It also makes the app a device admin, and the home screen where the frame wants that.
     */
    private fun prepared(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED ||
            GenericAndroid.adminActive(context) || Platform.isHomeApp(context)
}
