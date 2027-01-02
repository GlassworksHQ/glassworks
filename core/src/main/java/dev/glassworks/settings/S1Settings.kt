/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.glassworks.PanelLaunch
import dev.glassworks.screen.ScreenReason
import dev.glassworks.ui.panelMessage
import dev.glassworks.dock.DockRow
import dev.glassworks.frame.friendlyName
import dev.glassworks.frame.openSystemSettings
import dev.glassworks.frame.systemSettings
import dev.glassworks.pane.HaLink
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.paneSections
import dev.glassworks.pane.settingsOrder
import dev.glassworks.pane.withHaLink
import dev.glassworks.platform.BuildCommit
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.Glassworks
import dev.glassworks.KioskPrefs
import dev.glassworks.Licences
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.AppManage
import dev.glassworks.setup.SetupPrefs

private val authText = Catalog("auth")

/**
 * The panel's settings: the one model the menu ([KioskSettingsOverlay]) and the Manage page both draw
 * and change (#242). The core's sections and the panes', in the order every settings surface uses. Made
 * again each time it's read, so it has the values and the running panes of now.
 *
 * [fullScreen]: what the running dashboard does when Full screen changes (the menu pushes the page's
 * config itself; the Manage page asks the activity).
 */
object S1Settings {

    fun model(
        runtime: Glassworks, prefs: KioskPrefs, panes: List<PaneDefinition>,
        /** The frame has its own settings app ([dev.glassworks.frame.Frame.systemSettings]): resolved by the caller, it costs a lookup. */
        deviceSettings: Boolean,
        fullScreen: () -> Unit,
        /** The app's version as the menu and About show it ("0.4.3 · test build abc1234" on a test build). */
        version: String = runtime.build.shown,
        /** A pane's Blueprints card by its id ([PanelBlueprints.item]), or null for none. */
        blueprints: (String) -> SettingsItem.Blueprints? = { null },
        /** Opens the Wi-Fi setup screen from the panel's Network page while offline; null on the Manage page. */
        openWifiSetup: (() -> Unit)? = null,
        /** Makes the app Glassworks Pocket, where it may be; null on the Manage page: Pocket is for whoever holds the device. */
        toPocket: dev.glassworks.pocket.PocketMode.Offer? = null,
        /** The panel was signed out here, and nothing is left to say: the menu goes, and its sign-in is what shows. Main thread; null on the Manage page. */
        signedOut: (() -> Unit)? = null,
        /** The device: the frame's Device page and the Screen page's hardware ([ScreenHardware.of]) read it. */
        context: Context,
        /** Manage shows the commit in a separate row. */
        commit: String = "",
    ): KioskSettingsOverlay.Model {
        val frame = runtime.frame
        val hardware = ScreenHardware.of(frame, panes, context)
        // The frame's own page; a frame whose page fails keeps the rest.
        val device = runCatching { frame.deviceSection(context, runtime::runningPane) }.onFailure { Log.w(TAG, "the device page failed", it) }.getOrNull()
            ?.let { DockRow.withRow(it, runtime::docked) }
        val core = CoreSettings(
            prefs, BuildCommit.aboutVersion(runtime.build, commit, version),
            status = { runtime.screen.status(hardware) },
            deviceSettings = if (!deviceSettings) null else SettingsItem.Link(SettingsMenu.deviceSettingsTitle(frame), SettingsMenu.deviceSettingsDetail(frame)) { c ->
                if (!frame.openSystemSettings(c)) (c as? Activity)?.panelMessage(settingsText("settings.device.unavailable"))
            },
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") { c -> (c as? Activity)?.let(Licences::show) },
            live = CoreSettings.Live(
                fullScreen = fullScreen,
                dashboard = { url ->
                    val i = Intent().putExtra("url", url)
                    if (Looper.myLooper() == Looper.getMainLooper()) runtime.commandSink?.invoke(i)
                    else Handler(Looper.getMainLooper()).post { runtime.commandSink?.invoke(i) }
                },
                presenceRange = { runtime.screen.applyPresenceRange() },
                brightness = {
                    val apply = { runtime.screen.refreshBrightness() }
                    if (Looper.myLooper() == Looper.getMainLooper()) apply() else Handler(Looper.getMainLooper()).post(apply)
                },
                maxBrightness = {
                    val apply = { runtime.screen.refreshBrightness(immediate = true) }
                    if (Looper.myLooper() == Looper.getMainLooper()) apply() else Handler(Looper.getMainLooper()).post(apply)
                },
                manualBrightness = { level ->
                    val apply = { runtime.screen.setManualBrightness(level) }
                    if (Looper.myLooper() == Looper.getMainLooper()) apply() else Handler(Looper.getMainLooper()).post(apply)
                },
                dimLevel = {
                    val apply = { runtime.screen.refreshDim() }
                    if (Looper.myLooper() == Looper.getMainLooper()) apply() else Handler(Looper.getMainLooper()).post(apply)
                },
                rotation = {
                    val i = Intent().putExtra("screen_rotation", prefs.screenRotation.id)
                    if (Looper.myLooper() == Looper.getMainLooper()) runtime.commandSink?.invoke(i)
                    else Handler(Looper.getMainLooper()).post { runtime.commandSink?.invoke(i) }
                },
                screenAwake = {
                    val wake = { if (!runtime.screen.screenOn || runtime.screen.dimmed) runtime.screen.wake(ScreenReason.SETTINGS) }
                    if (Looper.myLooper() == Looper.getMainLooper()) wake() else Handler(Looper.getMainLooper()).post(wake)
                },
                closeSetup = { runtime.lanSetup?.close() },
                // Pocket has its own, for each of its homes.
                signOut = if (prefs.homes != null) null else { done -> signOut(signedOut, done) },
                signingOut = { if (signingOut > 0) dev.glassworks.manage.manageText("manage.panels.signingOut") else null },
                signInLeft = { if (signInLeftAt == HaAuth.signIns || HaAuth.signOutUnfinished) authText("auth.sign_out.left") else null },
                factoryReset = { done -> factoryReset(runtime, prefs, context).run(done) },
                pocket = toPocket,
            ),
            hardware = hardware,
            dimFloor = runtime.screen.visibleFloor,
            backlightGoesOff = dev.glassworks.platform.WindowBrightness.goesOff(context),
            screensavers = runtime.extensions?.let { it::screensavers },
            screenBlueprints = blueprints(CoreSettings.SCREEN),
            account = runtime.dashboardAccount::shown,
            panelAccountName = { dev.glassworks.auth.PanelAccountCoordinator.panelAccountDisplayName(context) },
            product = runtime.build.product,
            screenLock = { dev.glassworks.platform.ScreenLock.secure(context) },
            wakeBlocked = { frame.wakeNeedsNotifications && !dev.glassworks.platform.Platform.notificationsAllowed(context) },
            notificationsOff = { frame.input == dev.glassworks.frame.Input.TOUCH && dev.glassworks.platform.Platform.notificationPermission != null && !dev.glassworks.platform.Platform.notificationsAllowed(context) },
            panelIp = { dev.glassworks.platform.PanelAddress.now(context) },
            volume = runtime.volume(context),
            dashboards = { Dashboards.latest ?: DashboardOptions.parse(prefs.dashboardsJson).orEmpty() },
            drawing = { runtime.engine.drawing() },
            device = device,
            deviceTitle = frameName(runtime),
            pin = runtime.pinLock(context),
            brightnessLevel = {
                // While it follows the room, what the room made it: a level saved by hand stays saved, but isn't the screen's.
                runtime.screen.brightness.takeIf { prefs.autoBrightness && it >= 0f } ?: runtime.screen.currentBrightness(prefs.manualBrightness)
            },
            setByRoom = { runtime.screen.brightness >= 0f },
            wifi = { dev.glassworks.platform.NetworkUp.now(context) }.let { connected ->
                val hasWifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) != null
                WifiSettings.withSignal(WifiSettings.items(runtime.wifiChange, connected, openWifiSetup.takeIf { hasWifi }), connected,
                    wired = { NetworkLamp.wired(context) }, link = { runCatching { dev.glassworks.platform.WifiLink.of(context) }.getOrNull() })
            },
            discovery = runtime::discovery,
        )
        // One pane's failure leaves the others' pages.
        val sections = panes.flatMap { d ->
            runCatching { paneSections(listOf(d), blueprints, runtime::runningPane) }.onFailure { Log.w(TAG, "${d.id}'s settings failed", it) }.getOrDefault(emptyList())
        }
        // The installed shards (#940): read when the page is, never at start.
        val shards = runCatching { runtime.extensions?.page(context) { restartLater(runtime, context) } ?: shardsNotice() }
            .onFailure { Log.w(TAG, "the Shards page failed", it) }.getOrNull()
        // Include running shards before settingsOrder prunes links to missing sections.
        val shardSections = runtime.extensions?.let { SaverRow.with(it.settings(), it.screensavers(), prefs.screensaver) }.orEmpty()
        val ordered = settingsOrder(core.sections() + listOfNotNull(shards?.let { SettingsPlace.SHARDS to it }), sections + shardSections)
        val ha = withHaLink(ordered) { HaLink.of(connected = runtime.homeAssistantConnected(), added = prefs.haHasIt) }
        return KioskSettingsOverlay.Model(ha, version, sections.map { it.id }.toSet(), frameName(runtime), mapOf(CoreSettings.SCREEN to core.apiRows()))
    }

    /** A sign-out from a settings page that Home Assistant didn't confirm, by [HaAuth.signIns]: until somebody signs in or the app restarts. */
    @Volatile private var signInLeftAt = -1

    /** How many of them Home Assistant hasn't answered yet. */
    private val signingOut get() = signingOuts.get()
    private val signingOuts = java.util.concurrent.atomic.AtomicInteger()

    /**
     * As Home Assistant's *Sign out* button on the panel's device. What's left to do in Home Assistant stays on the page, in this row's
     * place; on the panel it's said at once as well, for a screen reader, and the menu stays open for it.
     */
    private fun signOut(signedOut: (() -> Unit)?, done: (String?) -> Unit) {
        var left = false
        if (HaAuth.signedInBase != null) signInLeftAt = -1 // somebody is signed in, by whatever way: what was left was the last one's
        signingOuts.incrementAndGet()
        val before = HaAuth.signIns
        HaAuth.signOut("panel-settings", leftThere = { left = true }) { ok ->
            if (ok && left) signInLeftAt = HaAuth.signIns
            signingOuts.decrementAndGet() // after that: the row has one or the other to say
            val toDo = ok && (signInLeftAt == HaAuth.signIns || HaAuth.signOutUnfinished) // also from the press before this one
            done(if (!ok) authText("auth.store.cant_remove").takeIf { HaAuth.signIns == before } /* else somebody has signed in since */ else if (toDo && signedOut != null) authText("auth.sign_out.left") else null)
            if (ok && !toDo && signedOut != null) Handler(Looper.getMainLooper()).post(signedOut)
        }
    }

    /** The factory reset's steps on this app: HaAuth's sign-out, the core's settings files, the Manage page's browsers. */
    private fun factoryReset(runtime: Glassworks, prefs: KioskPrefs, context: Context): FactoryReset {
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        return FactoryReset(
            signOut = { done -> HaAuth.init(app); HaAuth.signOut("factory reset", done = done) },
            // A sign-in started before the reset doesn't finish after it, nor after the restart (they are saved, StateStore).
            // Shards too, with their files and settings (#940): a reset panel runs only what it shipped with.
            clearSettings = { clearSettings(prefs, app, runtime.discovery?.moves?.holder()) && runtime.extensions?.clear(app) != false },
            signOutBrowsers = { HaAuth.manage?.signOutAll() },
            restart = { restartLater(runtime, app, soon = true) },
            onMain = { main.post(it) },
            log = { Log.i(TAG, it) },
            inBackground = { Thread(it, "factory-reset").start() },
        )
    }

    /** The app restarts after the answer has gone out (AppManage.ACTION_DELAY_MS). [soon]: not after a download ([dev.glassworks.PendingRestart.ask]). */
    internal fun restartLater(runtime: Glassworks, context: Context, soon: Boolean = false) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { PanelLaunch.restart(app, runtime, soon) }.onFailure { Log.w(TAG, "can't restart the app", it) }
        }, AppManage.ACTION_DELAY_MS)
    }

    /**
     * The factory reset's settings step: `kiosk.xml` but what it keeps, setup's answers, sign-ins started before the
     * reset, and what the app keeps from Home Assistant's pages for Vitro ([HaPageData]), on or off now.
     */
    fun clearSettings(prefs: KioskPrefs, context: Context, holder: dev.glassworks.discovery.LeftHome? = null): Boolean {
        val app = context.applicationContext
        HaAuth.forgetSignOuts()
        dev.glassworks.auth.PanelAccountCoordinator.onFactoryReset(app)
        return (if (holder != null) prefs.resetSettings(holder) else prefs.resetSettings()) && SetupPrefs(app).reset() && HaAuth.forgetPendingSignIns(app) &&
            dev.glassworks.web.HaPageData.forget(app) && ResetFiles.clear(app)
    }

    /** The frame's name in words: "S1 Plus", or the device's ("Google Pixel Tablet"). */
    fun frameName(runtime: Glassworks): String = runtime.frame.shortName ?: runtime.frame.friendlyName()

    /** Whether [context]'s frame has its own settings app, for [model]. */
    fun hasDeviceSettings(runtime: Glassworks, context: Context): Boolean = runtime.frame.systemSettings(context) != null

    private const val TAG = "Glassworks.Settings"
}
