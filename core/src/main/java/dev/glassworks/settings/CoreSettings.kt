/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.keyed
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsItem.TextKind
import dev.glassworks.pane.SettingsPlace
import dev.glassworks.pane.SettingsSection
import dev.glassworks.screen.DimLevel
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenRotation
import dev.glassworks.theme.Themes
import dev.glassworks.KioskPrefs
import dev.glassworks.audio.MasterVolume
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaUrls
import dev.glassworks.discovery.HomeHost
import dev.glassworks.discovery.HomeMoves
import dev.glassworks.discovery.LeftHome
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The settings sections the app has itself, before and after the panes': Home Assistant & dashboard, Screen, Sound, Appearance,
 * Network (its Wi-Fi, #660), Security, Vitro details and About (#63). Durations are picked, the
 * presence range is a slider: nothing on the Screen page is typed (#63 round 2). Values are read when the menu opens; each change
 * applies on its own. The ones Gecko reads at start (the dashboard's address, zoom, secure hosts) ask
 * for a restart, as their adb extras always did.
 */
class CoreSettings(
    private val prefs: KioskPrefs,
    private val version: String,
    /** What the screen and its sensors read now, under the Screen page's settings: why it is on, or this bright. */
    private val status: () -> String,
    /** The device's own settings app, when it has one (the frame's systemSettings). */
    private val deviceSettings: SettingsItem.Link?,
    private val licences: SettingsItem.Link,
    /** What the running app does when a setting it follows live changes. */
    private val live: Live = Live(),
    /** What the device has for the Screen page: rows it can't back are left out ([ScreenHardware.of]). */
    private val hardware: ScreenHardware,
    /** The Screen page's Blueprints card (Panel night mode, #473), or null for none. */
    private val screenBlueprints: SettingsItem.Blueprints? = null,
    /** Who the dashboard is signed in as in Home Assistant ("Signed in as Alex"); null leaves the row out. */
    private val account: () -> String? = { null },
    /** The app's name, before [version] in About ([dev.glassworks.platform.AppBuild.product]). */
    private val product: String = dev.glassworks.platform.AppBuild.PRODUCT,
    /** The panel's address on the LAN ([dev.glassworks.platform.PanelAddress]), for the setup page's (null while it has none). */
    private val panelIp: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    /** The device has a PIN, pattern or password ([dev.glassworks.platform.ScreenLock]): the Screen page says what that means. */
    private val screenLock: () -> Boolean = { false },
    /**
     * The device won't let the app turn the screen on (#1930): its notifications are off on a device that needs them for
     * that ([dev.glassworks.frame.Frame.wakeNeedsNotifications]). The Screen page says so, and how to allow them.
     */
    private val wakeBlocked: () -> Boolean = { false },
    /** Its notifications are off where Android asks for them (13 and newer): the Screen page says where to allow them. */
    private val notificationsOff: () -> Boolean = { false },
    /** The master volume, for the Sound page; null leaves the page out. */
    private val volume: MasterVolume? = null,
    /** The Lovelace dashboards known for the panel's Home Assistant, for the Dashboard picker. */
    private val dashboards: () -> List<Dashboard> = { emptyList() },
    /** How Vitro draws the dashboard now, for the details page ([dev.glassworks.engine.Engine.drawing]); null while Vitro is off. */
    private val drawing: () -> dev.glassworks.engine.Drawing? = { null },
    /** The frame's Device section ([dev.glassworks.frame.Frame.deviceSection]); [deviceSettings] appends to it. */
    private val device: SettingsSection? = null,
    /** Title for the Device section when [device] is null and only [deviceSettings] is shown. */
    private val deviceTitle: String? = null,
    /** Current screen brightness (0.01..1) for the manual Brightness slider. */
    private val brightnessLevel: () -> Float = { prefs.manualBrightness.takeIf { it > 0f } ?: 1f },
    /** The room has set the brightness: until the light sensor's first reading, it's still Android's. */
    private val setByRoom: () -> Boolean = { true },
    private val screensavers: (() -> List<Pair<String, String>>)? = { emptyList() },
    /** The PIN in front of managing the panel; null leaves its row out. */
    private val pin: PinLock? = null,
    /** Why a Home Assistant address can't go with a set PIN ([PinLock.homeProblem]). */
    private val homeProblem: (String?) -> String? = { PinLock.homeProblem(it) },
    /** The Network page's rows ([WifiSettings.items]); without any the page is left out. */
    private val wifi: List<SettingsItem> = emptyList(),
    /** Home Assistant's discovery, for another one it found ([HaDiscovery.other]). */
    private val discovery: () -> HaDiscovery? = { null },
    /** The least light Dim can leave (0..1) where the screen turns off by its backlight alone; null where Dim itself goes down to black. */
    private val dimFloor: Float? = null,
    /** Dim's black is really dark ([dev.glassworks.platform.WindowBrightness.goesOff]). */
    private val backlightGoesOff: Boolean = false,
    /** Display name of the panel's own Home Assistant account while signed in with one; null otherwise. */
    private val panelAccountName: () -> String? = { null },
) {
    class Live(
        /** Full screen: the page hides or shows HA's header and sidebar. */
        val fullScreen: () -> Unit = {},
        /** The chosen dashboard changed to [url] (same origin): reload the dashboard in place without restarting. */
        val dashboard: (url: String) -> Unit = {},
        /** The presence sensor takes the new range: null, or why it couldn't. */
        val presenceRange: () -> String? = { null },
        /** Brightness follows the light sensor, or stops. */
        val brightness: () -> Unit = {},
        /** Auto brightness may go as high as [KioskPrefs.maxBrightness] now: one that follows the room does at once. */
        val maxBrightness: () -> Unit = {},
        /** Manual screen brightness set to [level] (0.01..1). */
        val manualBrightness: (level: Float) -> Unit = {},
        /** How dark Dim gets changed ([KioskPrefs.dimBrightness]): a dimmed screen follows at once. */
        val dimLevel: () -> Unit = {},
        /** Screen rotation changed ([KioskPrefs.screenRotation]): apply the new orientation live. */
        val rotation: () -> Unit = {},
        /** Wakes a sleeping screen when a setting asks for it to stay on ("always" / Never). */
        val screenAwake: () -> Unit = {},
        /** Ends the paired browsers of setup over the network and the setup hotspot (dev.glassworks.setup.LanSetup.close). */
        val closeSetup: () -> Unit = {},
        /** The overlays' theme changed ([KioskPrefs.overlayTheme]): they draw with it from now on. */
        val theme: () -> Unit = {},
        /** A factory reset ([FactoryReset.run]); null leaves the row out. */
        val factoryReset: ((done: (String?) -> Unit) -> Unit)? = null,
        /** Signs the panel out of its Home Assistant; null leaves only who it is. */
        val signOut: ((done: (String?) -> Unit) -> Unit)? = null,
        /** While that's under way: what the row says in place of who it is. */
        val signingOut: () -> String? = { null },
        /** After that: what Home Assistant didn't confirm, and somebody has to do there. Null for nothing, and once somebody signs in again. */
        val signInLeft: () -> String? = { null },
        /** The app becomes Glassworks Pocket; null leaves the row out. */
        val pocket: dev.glassworks.pocket.PocketMode.Offer? = null,
    )

    fun sections(): Map<SettingsPlace, SettingsSection> = mapOf(
        SettingsPlace.DASHBOARD to SettingsSection("dashboard", DASHBOARD_TITLE, listOfNotNull(
            SettingsItem.Text(
                "Home Assistant", HA_ADDRESS_HINT, TextKind.ADDRESS,
                value = { prefs.urlSetting.takeIf { !it.equals(KioskPrefs.AUTO, ignoreCase = true) }.orEmpty() },
                shown = { it.ifBlank { found() } }, restartsApp = true,
                // The panel's own connection: copying another panel's would sign this one's dashboard out (#466 panel run).
                perPanel = true,
                confirm = { raw ->
                    addressSetting(raw)?.let(prefs::baseOf)?.let { to ->
                        moves().asks(to)?.let { ends ->
                            SettingsItem.Confirm(settingsText("settings.dashboard.otherAsk", "host" to hostOf(to, beside = prefs.haBase)), otherDetail(to, ends), settingsText("settings.dashboard.otherSwitch"))
                        }
                    }
                },
            ) { raw, done -> addressSetting(raw)?.let { pinned(it, done) } ?: done(HA_ADDRESS_ERROR) },
            otherHome(),
            leftHome(),
            sameHome(),
            dashboard(),
            (live.signingOut() ?: account())?.let { signedIn() } ?: live.signInLeft()?.let { left -> SettingsItem.Info(title = { ACCOUNT_TITLE }, detail = { left }).keyed(ACCOUNT) },
            vitroTurnedOff(),
            vitro(),
            cardScripts(),
            SettingsItem.Link(VITRO_DETAILS_TITLE, "", section = VITRO_DETAILS),
            switch(settingsText("settings.dashboard.full"), settingsText("settings.dashboard.fullHint"), { prefs.hideHeader }) {
                prefs.hideHeader = it
                prefs.hideSidebar = it
                live.fullScreen()
            },
            SettingsItem.Text(
                settingsText("settings.dashboard.zoom"), settingsText("settings.dashboard.zoomHint"), TextKind.DECIMAL, value = { if (prefs.zoom > 0f) number(prefs.zoom) else "" },
                shown = { v -> v.toFloatOrNull()?.let { "${number(it)}×" } ?: settingsText("settings.dashboard.auto") }, restartsApp = true,
                problem = { v -> if (KioskPrefs.zoomFits(v.toFloatOrNull() ?: 0f)) null else SettingsChange.outOfRange(KioskPrefs.ZOOM.start, KioskPrefs.ZOOM.endInclusive) },
            ) { v, done -> prefs.zoom = v.toFloatOrNull() ?: 0f; done(null) },
            SettingsItem.Text(
                settingsText("settings.dashboard.hosts"), settingsText("settings.dashboard.hostsHint"), TextKind.ADDRESS,
                value = { prefs.extraSecureHosts }, restartsApp = true,
                problem = { v -> if (TrustedHosts.parse(v) == null) settingsText("settings.dashboard.hostsInvalid") else null },
                saves = { v -> TrustedHosts.parse(v).orEmpty().joinToString(", ") },
            ) { v, done -> prefs.extraSecureHosts = v; done(null) },
        ), opened = { discovery()?.findAgain() }), // another one may have come since the app's own look
        SettingsPlace.SCREEN to SettingsSection(SCREEN, settingsText("settings.screen.title"), screen()),
        SettingsPlace.SOUND to SettingsSection(SOUND, SOUND_TITLE, volume?.let(::sound).orEmpty()),
        // The panel's own screens over the dashboard (#691): voice, timers, notifications and setup.
        SettingsPlace.APPEARANCE to SettingsSection(APPEARANCE, APPEARANCE_TITLE, appearance()),
        // Wi-Fi after setup (#660): Manage re-checks HA admin status (or asks for a panel code on offline sessions).
        SettingsPlace.NETWORK to SettingsSection(NETWORK, NETWORK_TITLE, wifi),
        // Security actions (#33's drawing 07): Manage re-checks HA admin status (or asks for a panel code on offline sessions).
        SettingsPlace.SECURITY to SettingsSection(SECURITY, settingsText("settings.security.title"), pin?.let(::pinRows).orEmpty() + listOfNotNull(
            setupOverNetwork(),
            if (prefs.lanSetupArmed) closeSetup() else null,
            remoteControl(),
            live.factoryReset?.let(::factoryReset),
        )),
        // Keep the pane API's ordering slot. settingsOrder omits the page and its link when Vitro is off.
        SettingsPlace.LABS to SettingsSection(VITRO_DETAILS, VITRO_DETAILS_TITLE, VitroDrawingRows.items(drawing)),
        SettingsPlace.ABOUT to SettingsSection("about", settingsText("settings.about.title"), listOf(
            SettingsItem.Info(title = { "$product $version" }, detail = { "" }),
            licences,
            // A quiet ask for a star, in Kiln's words (Done after an install). The panel can't open a page, so it
            // shows the address; the Manage page's row links to it ([dev.glassworks.manage.ManagePages]).
            SettingsItem.Info(title = { STAR_TITLE }, detail = { "$STAR_DETAIL\n$STAR_ADDRESS" }),
        )),
    ) + listOfNotNull(deviceSection()?.let { SettingsPlace.DEVICE to it })

    /**
     * The Device page: the frame's own section ([device]), then [pocket] on an ordinary phone or tablet, and [deviceSettings]
     * ("Aqara settings" / "Android settings") on touch devices, since Android's settings app needs a finger on the panel's own screen.
     */
    private fun deviceSection(): SettingsSection? {
        val more = listOfNotNull(live.pocket?.let(::pocket), deviceSettings?.takeIf { hardware.touch })
        return when {
            more.isEmpty() -> device
            device != null -> SettingsSection(
                device.id, device.title, device.items + more, device.heading, device.master,
                device.status, device.unavailable, device.source, device.covers,
            )
            else -> SettingsSection(dev.glassworks.frame.GenericAndroid.DEVICE, deviceTitle ?: settingsText("settings.device.title"), more)
        }
    }

    /** The way back is in Pocket's own settings: "Use as a wall panel" ([dev.glassworks.pocket.PocketSettings]). */
    private fun pocket(to: dev.glassworks.pocket.PocketMode.Offer) = SettingsItem.Action(
        title = pocketText("pocket.use"),
        detail = { pocketText("pocket.setup.choose.pocket") },
        label = pocketText("pocket.wall.yes"),
        confirm = SettingsItem.Confirm(
            pocketText("pocket.use.ask"),
            listOfNotNull(
                if (prefs.haBase != null) pocketText("pocket.use.body") else pocketText("pocket.use.body.setup"),
                if (to.home) pocketText("pocket.use.home") else null,
                if (to.admin) pocketText("pocket.use.admin") else null,
            ).joinToString("\n\n"),
            pocketText("pocket.wall.yes"),
        ),
        run = to.use,
    )

    /** The Appearance page's rows, the themes over their lamps. */
    private fun appearance(): List<SettingsItem> {
        val theme = theme()
        // Following Home Assistant, light or dark is its answer once it has given one.
        return LampRows(LampThemes(theme, chosen = { prefs.overlayDark }) { prefs.followHaDark && prefs.haDark != null }, listOf(
            SettingsItem.Group(THEME_TITLE, listOf(SettingsItem.Note { THEME_NOTE }, theme, followHaDark())),
            SettingsItem.Group(CUSTOM_DARK_TITLE, listOf(SettingsItem.Note { CUSTOM_NOTE }) + customColours(dark = true)),
            SettingsItem.Group(CUSTOM_LIGHT_TITLE, customColours(dark = false)),
        ))
    }

    /** The Screen page's rows, its brightness over the lamp. */
    private fun screen(): List<SettingsItem> {
        val level = brightness()
        // While the panel follows the room, the number is what the room made it; set there, it's by hand again.
        val dial = LampDial(level, settingsText("settings.screen.byRoom"), showAlternate = { !byHand() && setByRoom() })
        val sleeps = sleepMode() != NONE
        val rows = listOfNotNull(wakeBlockedNote(), sleep(), if (sleeps) timeout() else null, if (sleepMode() == DIM) dimTo() else null) + presence(sleeps) + listOfNotNull(
            if (sleeps) returnToDashboard() else null, // the timeout is what returns
            lock(),
        ) + idleScreens() + listOfNotNull(
            if (hardware.light) autoBrightness() else null,
            if (hardware.light) maxAutoBrightness() else null,
            level.takeIf { byHand() },
            rotation(),
            SettingsItem.Info(title = { settingsText("settings.screen.now") }, detail = status),
            // Night is Home Assistant's to decide (#473): the blueprint turns the screen off sooner and dims it.
            screenBlueprints,
        )
        return LampRows(dial, rows)
    }

    /**
     * The presence rows, as [hardware] has it (#471): what senses someone near, while that wakes the screen ([sleeps]); the
     * range, for a sensor whose range can change; and a pane that could sense it but is off says so and opens its page.
     * None without.
     */
    private fun presence(sleeps: Boolean): List<SettingsItem> = when (val p = hardware.presence) {
        is ScreenHardware.Presence.Sensor -> listOfNotNull(
            wakes(
                sleeps,
                when {
                    p.ranged -> "" // its range is the next row
                    p.pane?.on == true -> settingsText("settings.screen.paneProximity", "pane" to p.pane.title)
                    else -> settingsText("settings.screen.proximity")
                },
            ),
            if (p.ranged) rangeSlider() else null,
        )
        is ScreenHardware.Presence.Pane ->
            listOfNotNull(if (p.on) wakes(sleeps, settingsText("settings.screen.pane", "title" to p.title)) else SettingsItem.Link(WAKE_TITLE, settingsText("settings.screen.enablePane", "title" to p.title), section = p.id))
        ScreenHardware.Presence.None -> emptyList()
    }

    /** What wakes the screen as someone comes close (#601). Which screens do is [sleep]'s to pick. */
    private fun wakes(sleeps: Boolean, detail: String) =
        if (!sleeps || !prefs.approachWakes || detail.isEmpty()) null else SettingsItem.Info(title = { WAKE_TITLE }, detail = { detail })

    /** Home Assistant's `Screen mode`, as the person sees it. A timeout of 0 there never puts the screen to sleep either. */
    private fun sleepMode() = when {
        prefs.screenMode == "always" || prefs.idleOffSec <= 0 -> NONE
        prefs.screenMode == "dim" -> DIM
        else -> OFF
    }

    /**
     * Sleep mode (#5399): what the screen does with nobody there. Off and Dim follow presence, so both wake as someone comes
     * close. It takes the place of the "Wake when someone's near" switch and of Never among the idle times, which both meant
     * None; [apiRows] keeps those for whoever still sets them.
     */
    private fun sleep(): SettingsItem {
        val options = listOf(OFF to settingsText("settings.sleep.off"), DIM to settingsText("settings.sleep.dim"), NONE to settingsText("settings.sleep.none"))
        fun line(id: String) = when (id) {
            OFF -> if (dimFloor != null) settingsText("settings.sleep.offBacklight") else settingsText("settings.sleep.offLine")
            DIM -> if (dimsToBlack()) settingsText("settings.sleep.blackLine") else settingsText("settings.sleep.dimLine")
            else -> settingsText("settings.sleep.noneLine")
        }
        fun confirm(id: String): SettingsItem.Confirm? {
            if (id != OFF) return null
            val action = settingsText("settings.sleep.off")
            return when {
                wakeBlocked() -> SettingsItem.Confirm(WAKE_BLOCKED_TITLE, wakeBlockedDetail(product), action)
                screenLock() -> SettingsItem.Confirm(LOCK_TITLE, LOCK_TURNS_OFF, action)
                !hardware.touch && !sensesApproach() -> SettingsItem.Confirm(WAKE_BLOCKED_TITLE, line(OFF), action)
                else -> null
            }
        }
        return SettingsItem.Choice(settingsText("settings.sleep.title"), value = ::sleepMode, options = { options }, cards = ::line, confirm = ::confirm) { id, done ->
            if (options.none { it.first == id }) return@Choice done(SettingsChange.PICK)
            if (id == NONE) {
                prefs.screenMode = "always"
                live.screenAwake()
            } else {
                if (prefs.idleOffSec <= 0) prefs.idleOffSec = IDLE_DEFAULT
                prefs.screenMode = if (id == DIM) "dim" else "presence"
                prefs.wakeOnApproach = true
            }
            done(null)
        }.keyed(SLEEP_KEY)
    }

    private fun dimsToBlack() = dimLevel.percent <= 0f

    private val dimLevel = DimLevel(prefs, dimFloor)

    /** How dark Dim gets: Home Assistant's *Dim to*, on the same scale ([DimLevel]). */
    private fun dimTo() = SettingsItem.Slider(
        settingsText("settings.sleep.dimTo"), value = { dimLevel.percent },
        min = dimLevel.min, max = DimLevel.MAX, step = DimLevel.STEP,
        shown = { v ->
            when {
                v > 0f -> "${v.roundToInt()} %"
                backlightGoesOff -> settingsText("settings.sleep.backlightOff")
                else -> settingsText("settings.sleep.black")
            }
        },
    ) { v, done ->
        dimLevel.percent = v
        live.dimLevel()
        done(null)
    }.keyed("dim_brightness")

    private fun saverChoices() = listOf("" to settingsText("settings.screen.none")) + screensavers?.invoke().orEmpty()

    /** The screensaver in use, or empty for none. */
    private fun saverPicked() = prefs.screensaver.takeIf { id -> saverChoices().any { it.first == id } }.orEmpty()

    /** There's a screensaver to pick, or one was. */
    private fun hasSavers() = screensavers != null && (screensavers.invoke().isNotEmpty() || prefs.screensaver.isNotEmpty())

    private fun idleScreens(): List<SettingsItem> {
        if (!hasSavers()) return emptyList()
        fun choices() = saverChoices()
        fun selected() = saverPicked()
        return listOfNotNull(
            SettingsItem.Choice(
                settingsText("settings.screen.saver"),
                value = ::selected,
                options = ::choices,
            ) { id, done ->
                if (choices().none { it.first == id }) return@Choice done(SettingsChange.PICK)
                prefs.screensaver = id
                done(null)
            }.keyed("screensaver"),
            if (selected().isEmpty()) null else saverAfter(),
            if (selected().isEmpty() || !sensesApproach()) null else approach(),
            if (selected().isEmpty() || !offBeforeSaver()) null else SettingsItem.Info(
                title = { settingsText("settings.screen.saverHidden") },
                detail = { settingsText("settings.screen.saverHiddenHint") },
                fixable = { true },
            ),
        ) + if (selected().isEmpty()) emptyList() else SaverViewRows(prefs, dashboards, drawing).items()
    }

    private fun saverAfter() = SettingsItem.Duration(
        settingsText("settings.screen.saverAfter"), value = { prefs.screensaverSec },
        choices = IDLE_CHOICES.filter { it > 0 }, shown = ::afterIdle,
    ) { v, done ->
        if (v <= 0 || v !in IDLE_CHOICES) return@Duration done(SettingsChange.PICK)
        prefs.screensaverSec = v
        done(null)
    }.keyed("screensaver_after")

    /** Whether someone walking up does anything to the screen here: what senses them is on, and the screen follows it. */
    private fun sensesApproach() = prefs.approachWakes && hardware.sensesPresence

    private fun approach(): SettingsItem {
        val options = listOf("dashboard" to settingsText("settings.screen.approachDashboard"), "saver" to settingsText("settings.screen.approachSaver"))
        return SettingsItem.Choice(
            settingsText("settings.screen.approach"), value = { if (prefs.approachPicked) "saver" else "dashboard" }, options = { options },
        ) { id, done ->
            if (options.none { it.first == id }) return@Choice done(SettingsChange.PICK)
            prefs.approachKeepsSaver = id == "saver"
            done(null)
        }.keyed("screensaver_approach")
    }

    /**
     * The screen turns off before the screensaver's delay is up, so it never shows (#2929): both count from the last
     * activity, and Home Assistant's *Idle timeout* stays the time the screen is off by (the Panel night mode blueprint
     * shortens it at night).
     */
    private fun offBeforeSaver() = (prefs.screenMode == "presence" || prefs.screenMode == "dim" && dimsToBlack()) && prefs.idleOffSec in 1..prefs.screensaverSec

    private fun rangeSlider() = SettingsItem.Slider(
        settingsText("settings.screen.range"), value = { prefs.presenceRangeM }, min = 0f, max = RANGE_MAX_M, step = RANGE_STEP,
        // 0 leaves the sensor's threshold as it is (Vi5300Presence.setRange): no distance to promise.
        shown = { v -> if (v <= 0f) settingsText("settings.screen.sensorDefault") else settingsText("settings.screen.upTo", "distance" to distance(v)) },
    ) { v, done ->
        val old = prefs.presenceRangeM
        prefs.presenceRangeM = v
        val why = live.presenceRange()
        if (why != null) prefs.presenceRangeM = old
        done(why)
    }

    /**
     * The master volume: everything the panel plays, whichever panes are on. Music Assistant's player volume (the Music
     * page) sits under it. The panel's switch is Home Assistant's *Speaker* mute.
     */
    private fun sound(v: MasterVolume): List<SettingsItem> {
        val level = SettingsItem.Slider(VOLUME_TITLE, { (v.level * 100).roundToInt().toFloat() }, 0f, 100f, 1f, { "${it.roundToInt()} %" }) { x, done ->
            v.set(x / 100f)
            done(null)
        }
        val dial = LampDial(level, settingsText("settings.sound.muted"), showAlternate = { v.muted }, lit = { !v.muted })
        return LampRows(dial, listOf(level, switch(MUTE_TITLE, MUTE_DETAIL, { v.muted }) { v.mute(it) }, SettingsItem.Note { SOUND_NOTE }))
    }

    /** When the screen turns off or dims: Home Assistant's *Idle timeout*. Never is [sleep]'s None. */
    private fun timeout() = SettingsItem.Duration(
        settingsText("settings.screen.timeout"), value = { prefs.idleOffSec }, choices = IDLE_CHOICES.filter { it > 0 }, shown = ::afterIdle,
    ) { v, done ->
        if (sleepMode() == NONE) return@Duration done(SettingsChange.CANT_NOW)
        prefs.idleOffSec = v
        done(null)
    }.keyed(IDLE_KEY)

    private fun returnToDashboard() = switch(RETURN_TO_DASHBOARD, settingsText("settings.screen.returnToDashboardHint"), { prefs.returnToDashboardOnIdle }) {
        prefs.returnToDashboardOnIdle = it
    }.keyed(RETURN_KEY)

    /**
     * The two rows [sleep] replaced and the ones the page hides while another is as it is, for the Manage API, backups and panels
     * on an older version. Always there: a copy or a restore shows its changes before it makes any. The old ones have the keys and
     * the values they had: Never and off still mean None, and a time or on takes the screen out of it; a screen that dims goes on
     * dimming. Brightness isn't among them: set, it takes the screen off Auto brightness, so a panel that follows the room has none.
     */
    fun apiRows(): List<SettingsItem> = listOfNotNull(
        SettingsItem.Duration(
            settingsText("settings.screen.timeout"), value = { if (prefs.screenMode == "always") 0 else prefs.idleOffSec }, choices = IDLE_CHOICES, shown = ::afterIdle,
            takes = IDLE_TAKES, // Home Assistant's Idle timeout, and the Panel night mode blueprint's 20 s
        ) { v, done ->
            prefs.idleOffSec = v
            // Never is None, for Home Assistant's Screen mode too.
            if (v > 0) follow() else stayOn()
            done(null)
        }.keyed(IDLE_KEY),
        if (!hardware.sensesPresence) null else switch(WAKE_TITLE, "", { prefs.approachWakes }) {
            // A panel from before the sleep mode sends on with Never too: after that it doesn't take the screen out of None again.
            if (it) { if (prefs.idleOffSec > 0) follow(); prefs.wakeOnApproach = true } else stayOn()
        }.keyed(WAKE_KEY),
        returnToDashboard(),
        dimTo(),
        if (hasSavers()) saverAfter() else null,
        if (hasSavers() && hardware.sensesPresence) approach() else null,
        if (hasSavers()) SaverViewRows(prefs, dashboards, drawing).all() else null,
    )

    private fun stayOn() { prefs.screenMode = "always"; live.screenAwake() }

    private fun follow() { if (prefs.screenMode != "dim") prefs.screenMode = "presence" }

    /** The brightness follows the light sensor, on frames that have one. */
    private fun autoBrightness() = switch(AUTO_BRIGHTNESS_TITLE, "", { prefs.autoBrightness }) {
        prefs.autoBrightness = it
        live.brightness()
    }

    /** The most Auto brightness makes of it: Home Assistant's *Max auto brightness*, on the same scale. */
    private fun maxAutoBrightness() = SettingsItem.Slider(
        MAX_AUTO_TITLE, value = { (prefs.maxBrightness * 100f).roundToInt().toFloat() },
        min = MAX_AUTO_MIN, max = 100f, step = MAX_AUTO_STEP, shown = { "${it.roundToInt()} %" },
        detail = settingsText("settings.screen.maxAutoHint"), visible = { prefs.autoBrightness },
    ) { v, done ->
        prefs.maxBrightness = v / 100f
        live.maxBrightness()
        done(null)
    }.keyed("max_brightness")

    /** Nothing but a person sets the brightness: there's no light sensor, or it isn't followed. */
    private fun byHand() = !hardware.light || !prefs.autoBrightness

    /** The brightness set by hand: a row while it is ([byHand]), and the number over the Screen page's lamp. */
    private fun brightness() = SettingsItem.Slider(
        BRIGHTNESS_TITLE,
        value = { (brightnessLevel() * 100f).roundToInt().coerceIn(1, 100).toFloat() },
        min = 1f, max = 100f, step = 1f,
        shown = { "${it.roundToInt()} %" },
    ) { x, done ->
        val level = (x / 100f).coerceIn(0.01f, 1f)
        prefs.manualBrightness = level
        prefs.autoBrightness = false
        live.manualBrightness(level)
        done(null)
    }

    /** Screen orientation override (#1420): per-panel so copying settings never rotates other rooms. */
    private fun rotation() = SettingsItem.Choice(
        ROTATION_TITLE,
        value = { prefs.screenRotation.effective(hardware.autoRotate).id },
        options = { ScreenRotation.available(hardware.autoRotate).map { rotation ->
            rotation.id to when (rotation) {
                ScreenRotation.DEFAULT -> settingsText("settings.rotation.default")
                ScreenRotation.AUTO -> settingsText("settings.rotation.auto")
                ScreenRotation.LANDSCAPE -> settingsText("settings.rotation.landscape")
                ScreenRotation.LANDSCAPE_FLIPPED -> settingsText("settings.rotation.landscapeFlipped")
                ScreenRotation.PORTRAIT -> settingsText("settings.rotation.portrait")
                ScreenRotation.PORTRAIT_FLIPPED -> settingsText("settings.rotation.portraitFlipped")
            }
        } },
        perPanel = true,
    ) { v, done ->
        val picked = ScreenRotation.parse(v)?.takeIf { it != ScreenRotation.AUTO || hardware.autoRotate }
            ?: return@Choice done(settingsText("settings.screen.invalidRotation", "v" to v))
        prefs.screenRotation = picked
        live.rotation()
        done(null)
    }

    /**
     * A screen lock (#522): when the screen turns off, Android locks the device and someone has to unlock it by hand. Amber,
     * with the two ways out; while the screen stays on by itself, only the one that's left. None without a lock.
     */
    private fun lock(): SettingsItem.Info? = if (!screenLock()) null else SettingsItem.Info(
        title = { LOCK_TITLE },
        detail = { if (sleepMode() != OFF) LOCK_ALWAYS_ON else LOCK_TURNS_OFF },
        fixable = { true },
    )

    /**
     * Notifications off on a device that won't let an app without them turn the screen on (#1930): amber, first on the
     * Screen page, since nothing below can wake it until they're allowed. None while they're on.
     */
    private fun wakeBlockedNote(): SettingsItem.Info? = when {
        wakeBlocked() -> SettingsItem.Info(
            title = { WAKE_BLOCKED_TITLE },
            detail = { wakeBlockedDetail(product) },
            fixable = { true },
        )
        // Nothing but the app's own notification is missing: no more than a word on the way back.
        notificationsOff() -> SettingsItem.Info(
            title = { settingsText("settings.screen.notificationsOff") },
            detail = { settingsText("settings.screen.notificationsOffDetail", "product" to product) },
        )
        else -> null
    }

    /**
     * The PIN ([PinLock]), and what it's for. Without touch there is no menu to open, so it only guards signing in to
     * Manage with the code the panel shows. Its save runs off the main thread: the hash is slow on purpose.
     */
    private fun pinRows(lock: PinLock): List<SettingsItem> = listOf(
        SettingsItem.SignIn(
            settingsText("settings.pin.title"), isSet = { lock.isSet }, askUser = false, digits = PinLock.LENGTH,
            shown = { if (it) settingsText("settings.edit.on") else settingsText("settings.status.off") },
        ) { v, done ->
            Thread({ done(if (v == null) lock.clear() else v.second?.let { lock.set(it) }) }, "gw-pin").start()
        },
        SettingsItem.Note {
            when {
                !lock.trustsHome() -> settingsText("settings.pin.moved")
                hardware.touch -> settingsText("settings.pin.hint")
                else -> settingsText("settings.pin.hintCode")
            }
        },
    )

    /**
     * Saves [setting] as the Home Assistant address, unless a PIN is set and [homeProblem] has something against it: Manage
     * takes no Home Assistant sign-in there then, and that is the way back for whoever forgets the PIN. What was looked at is
     * what the PIN counts for, whatever the panel finds next. Off the main thread, since looking takes a moment.
     */
    private fun pinned(setting: String, done: (String?) -> Unit) {
        if (pin?.isSet != true) {
            return done(saved(prefs.setUrlSetting(setting, moves().chosen(prefs.baseOf(setting)))))
        }
        Thread({
            val base = prefs.baseOf(setting)
            var problem = homeProblem(base)
            if (problem == null) {
                val leaves = moves().chosen(base)
                problem = saved(prefs.setUrlSetting(setting) { leaves(it); if (base != null) pin.homeEntry(base)(it) else pin.trustHome(null) })
            }
            done(problem)
        }, "gw-pin-home").start()
    }

    /** Who the dashboard is signed in as, and the way out. The menu is behind the settings PIN, if there is one, so this is too. */
    private fun signedIn(): SettingsItem {
        val out = live.signOut ?: return SettingsItem.Info(title = { ACCOUNT_TITLE }, detail = { account().orEmpty() })
        return SettingsItem.Action(
            title = ACCOUNT_TITLE,
            detail = { (live.signingOut() ?: account()).orEmpty() },
            label = settingsText("settings.dashboard.signOut"),
            confirm = SettingsItem.Confirm(
                settingsText("settings.dashboard.signOutAsk"),
                withPanelAccountNote(settingsText("settings.dashboard.signOutDetail")),
                settingsText("settings.dashboard.signOut"),
            ),
            run = out,
        ).keyed(ACCOUNT)
    }

    /** What's typed for Home Assistant's address as the setting for it, or null when it isn't one. */
    private fun addressSetting(raw: String): String? =
        raw.trim().let { if (it.isEmpty() || it.equals(KioskPrefs.AUTO, ignoreCase = true)) KioskPrefs.AUTO else HaUrls.normalizeDashboardUrl(it) }

    /** Null, or that it couldn't be saved. */
    private fun saved(ok: Boolean): String? = if (ok) null else settingsText("settings.pin.notSaved")

    private fun moves() = discovery()?.moves ?: HomeMoves(prefs)

    /** What switching to [to] means, and that [ends], if known to be another one, loses the panel. */
    private fun otherDetail(to: String, ends: LeftHome?) = listOfNotNull(
        settingsText("settings.dashboard.otherDetail", "current" to hostOf(prefs.haBase.orEmpty(), beside = to)),
        ends?.let { settingsText("settings.dashboard.otherEnds", "home" to it.name) },
    ).joinToString(" ")

    /** The panel has another address than the Home Assistant that added it, and only a person knows whether that's another one. */
    private fun leftHome(): SettingsItem? = prefs.leftHomeToAsk()?.let { left ->
        SettingsItem.Action(
            // At the same address both would have the same name there.
            title = if (left.here) settingsText("settings.dashboard.leftHere") else settingsText("settings.dashboard.left", "home" to left.label(prefs.haBase)),
            detail = { settingsText("settings.dashboard.leftHint") },
            label = settingsText("settings.dashboard.leftEnd"),
            confirm = SettingsItem.Confirm(
                if (left.here) settingsText("settings.dashboard.leftHereAsk") else settingsText("settings.dashboard.leftAsk", "home" to left.name),
                if (left.here) settingsText("settings.dashboard.leftHereDetail") else settingsText("settings.dashboard.leftDetail", "home" to left.name),
                settingsText("settings.dashboard.leftEnd"),
            ),
        ) { done -> done(saved(prefs.answerLeftHome(another = true))) }.keyed(LEFT_HOME)
    }

    /** The other answer to [leftHome]. */
    private fun sameHome(): SettingsItem? = prefs.leftHomeToAsk()?.let { left ->
        SettingsItem.Action(
            title = settingsText("settings.dashboard.leftSame"),
            detail = { if (left.here) settingsText("settings.dashboard.leftHereSame") else settingsText("settings.dashboard.leftSameHint") },
            label = settingsText("settings.dashboard.leftKeep"),
        ) { done -> done(saved(prefs.answerLeftHome(another = false))) }.keyed(SAME_HOME)
    }

    /**
     * Another Home Assistant on the network than the one the panel is signed in to. The panel never moves to it by itself:
     * this row asks. Only while the panel would use the address it found; a typed one is changed by typing another.
     */
    private fun otherHome(): SettingsItem? {
        val d = discovery() ?: return null
        val o = d.other?.takeIf { prefs.mayOffer(it.url) } ?: return null
        val host = hostOf(o.url, beside = prefs.haUrl)
        return SettingsItem.Action(
            title = settingsText("settings.dashboard.other"),
            detail = { if (o.name.isEmpty()) host else "${o.name} · $host" },
            label = settingsText("settings.dashboard.otherUse"),
            confirm = SettingsItem.Confirm(settingsText("settings.dashboard.otherAsk", "host" to host),
                otherDetail(o.url, moves().asks(o.url, o.service.id)), settingsText("settings.dashboard.otherSwitch")),
        ) { done ->
            // With a PIN, as [pinned]: only one its administrators can sign in through, which it then counts for.
            d.useOther(o, allowed = { url -> if (pin?.isSet == true) homeProblem(url) else null }, also = { url -> pin?.homeEntry(url) ?: {} },
                gone = { settingsText("settings.dashboard.otherGone") }, notSaved = { saved(false).orEmpty() }, done = done)
        }.keyed(OTHER_HOME)
    }

    private fun hostOf(url: String, beside: String? = null): String = HomeHost.of(url, beside)

    /**
     * "Allow setup over the network" (#34): pairing for the setup page at `/setup` is open until Home Assistant
     * adds the panel; after that this opens it for 30 minutes, as the Home Assistant button and Kiln over USB do.
     */
    private fun setupOverNetwork(): SettingsItem = if (!prefs.lanSetupOver) SettingsItem.Info(title = { SETUP_OVER_NETWORK }, detail = ::setupLine) else SettingsItem.Action(
        title = SETUP_OVER_NETWORK,
        detail = ::setupLine,
        label = settingsText("settings.security.allow"),
        needsCode = true,
    ) { done -> prefs.armLanSetupFully(); done(null) }

    private fun setupLine(): String {
        val page = panelIp()?.let { "http://$it:${dev.glassworks.auth.OAuth.SIGNIN_PORT}${dev.glassworks.setup.LanSetup.PAGE}" }
        val until = prefs.lanSetupUntil
        return when {
            !prefs.lanSetupOver -> if (page == null) settingsText("settings.security.first") else settingsText("settings.security.firstUrl", "url" to page)
            now() < until -> if (page == null) settingsText("settings.security.until", "time" to setupTime(until))
                else settingsText("settings.security.untilUrl", "time" to setupTime(until), "url" to page)
            else -> settingsText("settings.security.setupHint")
        }
    }

    private fun setupTime(ms: Long) = java.text.SimpleDateFormat("HH:mm", Locale.ENGLISH).format(java.util.Date(ms))

    /** "Close setup over the network": ends a re-arm before its 30 minutes, and any setup a computer started meanwhile. */
    private fun closeSetup() = SettingsItem.Action(
        title = CLOSE_SETUP,
        detail = { settingsText("settings.security.closeHint", "time" to setupTime(prefs.lanSetupUntil)) },
        label = settingsText("settings.security.close"),
        needsCode = true,
    ) { done ->
        prefs.closeLanSetup()
        live.closeSetup()
        done(null)
    }

    /**
     * Whether a Home Assistant administrator may control the panel from its Manage page ([dev.glassworks.manage.ManageRemote]).
     * Allowing it takes someone at the panel; turning it off doesn't.
     */
    private fun remoteControl() = if (prefs.remoteControl) SettingsItem.Action(
        title = REMOTE,
        detail = { settingsText("settings.security.remoteOn") },
        label = settingsText("settings.security.remoteStop"),
    ) { done -> prefs.remoteControl = false; done(null) } else SettingsItem.Action(
        title = REMOTE,
        detail = { settingsText("settings.security.remoteOff") },
        label = settingsText("settings.security.allow"),
        confirm = SettingsItem.Confirm(settingsText("settings.security.remoteAsk"), settingsText("settings.security.remoteDetail"), settingsText("settings.security.allow")),
        needsCode = true,
        needsHomeAssistant = true,
    ) { done -> prefs.remoteControl = true; done(null) }

    private fun withPanelAccountNote(detail: String): String = panelAccountName()?.let { name ->
        "$detail ${settingsText("settings.reset.confirm.panel_account", "name" to name)}"
    } ?: detail

    private fun factoryReset(reset: (done: (String?) -> Unit) -> Unit) = SettingsItem.Action(
        title = FactoryReset.TITLE,
        detail = { FactoryReset.DETAIL },
        label = FactoryReset.LABEL,
        confirm = SettingsItem.Confirm("${FactoryReset.TITLE}?", withPanelAccountNote(FactoryReset.CONFIRM_DETAIL), FactoryReset.CONFIRM_ACTION),
        needsCode = true,
        run = reset,
    )

    /**
     * Vitro, the native dashboard renderer: off by default. The app picks its engine once, when it starts (KioskApp,
     * GenericApp), so the change waits for a restart, as `--ez vitro` always did.
     */
    private fun vitro() = SettingsItem.Switch(VITRO_TITLE, VITRO_DETAIL, { prefs.vitroEnabled }, restartsApp = true) { v, done ->
        prefs.vitroEnabled = v
        done(null)
    }.keyed(VITRO_KEY)

    /** The JavaScript in cards, run by Vitro: offered by an app that has the engine for it, while Vitro draws. */
    private fun cardScripts(): SettingsItem? =
        if (!prefs.vitroEnabled || !prefs.cardScripts && runCatching(drawing).getOrNull()?.cardScripts != true) null
        else SettingsItem.Switch(settingsText("settings.labs.scripts"), settingsText("settings.labs.scriptsDetail"), { prefs.cardScripts }, restartsApp = true) { v, done ->
            prefs.cardScripts = v
            done(null)
        }.keyed(CARD_SCRIPTS_KEY)

    /**
     * Why Vitro is off when the app turned it off itself (VitroSentinel: two failed starts in a row, or three crashes in
     * Vitro within ten minutes of starting), with the reason it recorded, on the panel and on the Manage page alike.
     * Gone once Vitro is turned on again.
     */
    private fun vitroTurnedOff(): SettingsItem? = prefs.vitroTurnedOff?.let { off ->
        SettingsItem.Info(title = { VITRO_OFF_TITLE }, detail = { vitroOffDetail(off) }, fixable = { true })
    }

    /** Where the dashboard loads from when its address is automatic. */
    private fun found(): String = prefs.haBase?.let { b ->
        settingsText("settings.dashboard.foundHost", "host" to hostOf(b, beside = discovery()?.other?.url?.takeIf { prefs.wouldUse(it) }))
    } ?: settingsText("settings.dashboard.found")

    /**
     * Picks one of Home Assistant's Lovelace dashboards on the same host (reloads in place, no restart).
     * Shown once Home Assistant is known and either custom dashboards exist or a custom URL is saved.
     */
    private fun dashboard(): SettingsItem.Choice? {
        val base = prefs.settingBase ?: return null
        val initial = dashboards()
        val initialCurrent = DashboardOptions.currentOption(prefs.urlSetting, base, initial)
        if (initial.isEmpty() && initialCurrent != DashboardOptions.CUSTOM) return null
        return SettingsItem.Choice(
            DASHBOARD_ROW_TITLE,
            value = { DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, dashboards()) },
            options = {
                val list = dashboards()
                val cur = DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, list)
                DashboardOptions.pickerChoices(list, cur, settingsText("settings.dashboard.default"), settingsText("settings.dashboard.custom"))
            },
            perPanel = true,
        ) { option, done ->
            val list = dashboards()
            val cur = DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, list)
            if (option == DashboardOptions.CUSTOM || option == cur) return@Choice done(null)
            val url = DashboardOptions.urlFor(option, prefs.urlSetting, prefs.settingBase, prefs.haUrl, list)
                ?: return@Choice done(settingsText("settings.dashboard.unknown"))
            prefs.pickDashboard(url)
            live.dashboard(url)
            done(null)
        }
    }

    private fun distance(metres: Float) = number(metres).replace('.',
        java.text.DecimalFormatSymbols.getInstance(Locale.forLanguageTag(settingsText.language())).decimalSeparator)

    /**
     * The theme picker (#691): on the panel and on the Manage page a lamp per theme ([LampThemes]). Home Assistant is the default when nothing is saved.
     */
    private fun theme() = SettingsItem.Choice(
        THEME_TITLE,
        // A saved custom theme (#691's Custom themes) is one more lamp, and shows as picked when it is.
        value = { prefs.overlayPick.id },
        // Custom is always a lamp: Glassworks' colors until some are picked below. Home Assistant's is always one
        // too (neutral gray until the dashboard sends its colors): one lamp, light or dark as HA is.
        options = {
            val custom = custom()
            val ha = prefs.overlayHaTheme
            Themes.options(custom, ha).map { (id, _) ->
                val pick = Themes.pick(id, custom, ha)
                val name = themeName(pick.theme)
                id to when {
                    pick.theme.id == Themes.HA -> name
                    pick.dark -> settingsText("settings.appearance.darkName", "name" to name)
                    else -> settingsText("settings.appearance.lightName", "name" to name)
                }
            }
        },
        swatch = { id ->
            val p = Themes.pick(id, custom(), prefs.overlayHaTheme)
            val ha = p.theme.id == Themes.HA
            val note = if (ha) HA_THEME_NOTE else ""
            SettingsItem.Swatch(themeName(p.theme), note, p.dark, p.palette.a, p.palette.b, p.palette.ground, auto = ha)
        },
    ) { v, done ->
        // Custom picked before any color: its starting colors become the saved ones, so the pick holds.
        if (v.startsWith(Themes.CUSTOM + "/") && prefs.customTheme == null) prefs.customTheme = Themes.CUSTOM_START
        prefs.overlayTheme = v
        live.theme()
        done(null)
    }

    /**
     * The picked theme turns light or dark with Home Assistant (#691): the variant follows the dashboard's dark mode, as
     * the kiosk extension reads it. The picker then rings the variant shown now. Hidden while Home Assistant itself is picked.
     */
    private fun followHaDark() = SettingsItem.Switch(
        FOLLOW_HA_DARK, "", { prefs.followHaDark },
        shown = { prefs.overlayPick.theme.id != Themes.HA },
    ) { v, done ->
        prefs.followHaDark = v
        live.theme()
        done(null)
    }

    private fun themeName(theme: Themes.Theme) =
        if (theme.id == Themes.CUSTOM) settingsText("settings.appearance.custom") else theme.name

    /** The custom theme as saved, or the one it starts as. */
    private fun custom() = prefs.customTheme ?: Themes.CUSTOM_START

    /**
     * The custom theme's three colors in one variant (#691's Custom themes): its two lights and its ground. Changing
     * one saves the theme and picks Custom in that variant, so the change shows at once. Text on the overlays comes
     * from the ground's contrast ([Themes.Palette.ink]), so any ground stays readable.
     */
    private fun customColours(dark: Boolean): List<SettingsItem> {
        fun palette() = custom().let { if (dark) it.dark else it.light }
        fun row(title: String, ground: Boolean, get: (Themes.Palette) -> Int, with: (Themes.Palette, Int) -> Themes.Palette) =
            SettingsItem.Text(title, "#rrggbb", SettingsItem.TextKind.COLOR, value = { Themes.hex(get(palette())) },
                suggestions = { Themes.suggestions(ground) }) { v, done ->
                val c = Themes.colour(v) ?: return@Text done(settingsText("settings.appearance.invalid"))
                val t = custom()
                prefs.customTheme = if (dark) Themes.custom(with(t.dark, c), t.light) else Themes.custom(t.dark, with(t.light, c))
                prefs.overlayTheme = Themes.Pick(Themes.CUSTOM_START, dark).id
                live.theme()
                done(null)
            }
        return listOf(
            row(CUSTOM_LIGHT_A, ground = false, { it.a }) { p, c -> Themes.Palette(c, p.b, p.ground) },
            row(CUSTOM_LIGHT_B, ground = false, { it.b }) { p, c -> Themes.Palette(p.a, c, p.ground) },
            row(CUSTOM_GROUND, ground = true, { it.ground }) { p, c -> Themes.Palette(p.a, p.b, c) },
        )
    }

    private fun switch(title: String, detail: String, value: () -> Boolean, save: (Boolean) -> Unit) =
        SettingsItem.Switch(title, detail, value) { v, done -> save(v); done(null) }

    companion object {
        /** The dashboard's page: where Home Assistant is and how its dashboard shows. */
        val DASHBOARD_TITLE: String get() = settingsText("settings.dashboard.title")
        val DASHBOARD_ROW_TITLE: String get() = settingsText("settings.dashboard.picker")
        /** The key of the row for another Home Assistant ([otherHome]). */
        const val OTHER_HOME = "other_home"
        const val LEFT_HOME = "left_home"
        /** Who the panel is signed in as. */
        const val ACCOUNT = "account"
        const val SAME_HOME = "same_home"
        /** The rows that name a home, where it is, or who is signed in: the diagnostics leave that out. */
        val HOMES = setOf(ACCOUNT, OTHER_HOME, LEFT_HOME, SAME_HOME)
        val HA_ADDRESS_HINT: String get() = settingsText("settings.dashboard.addressHint")
        val HA_ADDRESS_ERROR: String get() = settingsText("settings.dashboard.invalid")
        /** The Screen page's id, and its blueprints' `pane` in the app's blueprint list (core/src/main/java/dev/glassworks/screen/page.json). */
        const val SCREEN = "screen"
        val ACCOUNT_TITLE: String get() = settingsText("settings.dashboard.account")
        val RETURN_TO_DASHBOARD: String get() = settingsText("settings.screen.returnToDashboard")
        /** The Sound page's id: the master volume. */
        const val SOUND = "sound"
        val SOUND_TITLE: String get() = settingsText("settings.sound.title")
        val SOUND_NOTE: String get() = settingsText("settings.sound.note")
        val VOLUME_TITLE: String get() = settingsText("settings.sound.volume")
        val MUTE_TITLE: String get() = settingsText("settings.sound.mute")
        val MUTE_DETAIL: String get() = settingsText("settings.sound.critical")
        /** The Network page's id and name (#660). */
        const val NETWORK = "network"
        val NETWORK_TITLE: String get() = settingsText("settings.wifi.network")
        /** The Appearance page's id (#691). */
        const val APPEARANCE = "appearance"
        val APPEARANCE_TITLE: String get() = settingsText("settings.appearance.title")
        val THEME_TITLE: String get() = settingsText("settings.appearance.theme")
        val THEME_NOTE: String get() = settingsText("settings.appearance.note")
        val FOLLOW_HA_DARK: String get() = settingsText("settings.appearance.follow")
        /** Under Home Assistant's theme card: where its colors come from. */
        val HA_THEME_NOTE: String get() = settingsText("settings.appearance.source")
        val CUSTOM_DARK_TITLE: String get() = settingsText("settings.appearance.dark")
        val CUSTOM_LIGHT_TITLE: String get() = settingsText("settings.appearance.light")
        val CUSTOM_NOTE: String get() = settingsText("settings.appearance.customHint")
        val CUSTOM_LIGHT_A: String get() = settingsText("settings.appearance.accent")
        val CUSTOM_LIGHT_B: String get() = settingsText("settings.appearance.second")
        val CUSTOM_GROUND: String get() = settingsText("settings.appearance.background")
        val WAKE_TITLE: String get() = settingsText("settings.screen.wake")
        val AUTO_BRIGHTNESS_TITLE: String get() = settingsText("settings.screen.auto")
        val MAX_AUTO_TITLE: String get() = settingsText("settings.screen.maxAuto")
        val BRIGHTNESS_TITLE: String get() = settingsText("settings.screen.brightness")
        val ROTATION_TITLE: String get() = settingsText("settings.screen.rotation")
        val SETUP_OVER_NETWORK: String get() = settingsText("settings.security.allowSetup")
        val REMOTE: String get() = settingsText("settings.security.remote")
        val CLOSE_SETUP: String get() = settingsText("settings.security.closeSetup")
        /** The Security page's id: a System page on both surfaces ([dev.glassworks.manage.SettingsNav.SYSTEM]). */
        const val SECURITY = "security"
        val LOCK_TITLE: String get() = settingsText("settings.screen.lock")
        val LOCK_TURNS_OFF: String get() = settingsText("settings.screen.locks")
        val LOCK_ALWAYS_ON: String get() = settingsText("settings.screen.locked")

        val WAKE_BLOCKED_TITLE: String get() = settingsText("settings.screen.wakeBlocked")

        /** Why the screen stays dark and how to fix it, with the app's name as Android's settings list it. */
        fun wakeBlockedDetail(product: String): String =
            settingsText("settings.screen.wakeBlockedDetail", "product" to product)
        internal const val VITRO_KEY = "Vitro renderer"
        internal const val CARD_SCRIPTS_KEY = "card_scripts"
        const val VITRO_DETAILS = "vitro"
        val VITRO_DETAILS_TITLE: String get() = settingsText("settings.labs.title")
        val VITRO_TITLE: String get() = settingsText("settings.labs.vitro")
        val VITRO_DETAIL: String get() = settingsText("settings.labs.detail")
        val VITRO_OFF_TITLE: String get() = settingsText("settings.labs.disabled")
        /** Shown when two failed starts in a row turned Vitro off (dev.glassworks.VitroSentinel.STRIKES). */
        val VITRO_OFF_DETAIL: String get() = settingsText("settings.labs.early")
        /** Shown when crashes in Vitro a while after each start turned it off (dev.glassworks.VitroSentinel.LATE_STRIKES). */
        val VITRO_OFF_LATE_DETAIL: String get() = settingsText("settings.labs.late")

        /** What turned Vitro off and the last reason VitroSentinel recorded. */
        fun vitroOffDetail(off: KioskPrefs.VitroTurnedOff): String =
            settingsText("settings.labs.reason", "detail" to if (off.late) VITRO_OFF_LATE_DETAIL else VITRO_OFF_DETAIL,
                "reason" to off.reason.trim().trimEnd('.'))
        /** What the panel says once, at the first start after VitroSentinel turned Vitro off. */
        val VITRO_OFF_NOTICE: String get() = settingsText("settings.labs.notice", "dashboard" to DASHBOARD_TITLE)
        val LICENCES_TITLE: String get() = settingsText("settings.about.licenses")

        /** About's ask for a star on GitHub: the same words as Kiln's and glassworks.dev's. */
        val STAR_TITLE: String get() = settingsText("settings.about.star")
        val STAR_DETAIL: String get() = settingsText("settings.about.starDetail")
        const val STAR_ADDRESS = "github.com/GlassworksHQ/glassworks"

        /** The presence sensor's furthest (Home Assistant's `Presence range` number goes as far). */
        const val RANGE_MAX_M = 2.5f
        const val RANGE_STEP = 0.1f
        /** The [sleep] choice's ids. */
        internal const val SLEEP_KEY = "sleep_mode"
        internal const val OFF = "off"
        private const val DIM = "dim"
        internal const val NONE = "none"
        /** The idle timeout until someone picks one ([KioskPrefs.idleOffSec]). */
        private const val IDLE_DEFAULT = 120
        /** API v1's names for these two, from their titles before Sleep mode. */
        internal const val IDLE_KEY = "Turn off when idle"
        internal const val WAKE_KEY = "Wake when someone's near"
        internal const val RETURN_KEY = "Return to dashboard when idle"

        val IDLE_CHOICES = listOf(30, 60, 120, 300, 600, 1800, 0)
        /** What Home Assistant's *Idle timeout* can be. */
        val IDLE_TAKES = 0..3600
        /** *Max auto brightness*, in percent, here and in Home Assistant. */
        const val MAX_AUTO_MIN = 5f
        const val MAX_AUTO_STEP = 5f

        /** The theme's copy key. Saving one of the custom colors picks the Custom theme, so what sets both sets it last. */
        internal const val THEME_KEY = "Theme/Theme"

        /** "After 2 minutes", "After 45 s", "Never" (0). */
        fun afterIdle(sec: Int): String = when {
            sec <= 0 -> settingsText("settings.screen.never")
            sec % 60 == 0 -> settingsText("settings.screen.minutes", "minutes" to sec / 60)
            else -> settingsText("settings.screen.seconds", "sec" to sec)
        }

        /** 1.25, 1.5, 2: no trailing zeros. */
        fun number(v: Float): String = String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
    }
}
