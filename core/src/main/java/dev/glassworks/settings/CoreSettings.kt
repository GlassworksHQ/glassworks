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
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenRotation
import dev.glassworks.theme.Themes
import dev.glassworks.KioskPrefs
import dev.glassworks.audio.MasterVolume
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaUrls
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
    private val screensavers: (() -> List<Pair<String, String>>)? = { emptyList() },
    /** The PIN in front of managing the panel; null leaves its row out. */
    private val pin: PinLock? = null,
    /** Why a Home Assistant address can't go with a set PIN ([PinLock.homeProblem]). */
    private val homeProblem: (String?) -> String? = { PinLock.homeProblem(it) },
    /** The Network page's rows ([WifiSettings.items]); without any the page is left out. */
    private val wifi: List<SettingsItem> = emptyList(),
    /** Home Assistant's discovery, for another one it found ([HaDiscovery.other]). */
    private val discovery: () -> HaDiscovery? = { null },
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
        /** Manual screen brightness set to [level] (0.01..1). */
        val manualBrightness: (level: Float) -> Unit = {},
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
    )

    fun sections(): Map<SettingsPlace, SettingsSection> = mapOf(
        SettingsPlace.DASHBOARD to SettingsSection("dashboard", DASHBOARD_TITLE, listOfNotNull(
            SettingsItem.Text(
                "Home Assistant", HA_ADDRESS_HINT, TextKind.ADDRESS,
                value = { prefs.urlSetting.takeIf { !it.equals(KioskPrefs.AUTO, ignoreCase = true) }.orEmpty() },
                shown = { it.ifBlank { found() } }, restartsApp = true,
                // The panel's own connection: copying another panel's would sign this one's dashboard out (#466 panel run).
                perPanel = true,
            ) { raw, done ->
                val v = raw.trim()
                if (v.isEmpty() || v.equals(KioskPrefs.AUTO, ignoreCase = true)) {
                    pinned(KioskPrefs.AUTO, done)
                } else {
                    val normalized = HaUrls.normalizeDashboardUrl(v)
                    if (normalized == null) done(HA_ADDRESS_ERROR)
                    else pinned(normalized, done)
                }
            },
            otherHome(),
            dashboard(),
            account()?.let { SettingsItem.Info(title = { ACCOUNT_TITLE }, detail = { account().orEmpty() }) },
            vitroTurnedOff(),
            vitro(),
            SettingsItem.Link(VITRO_DETAILS_TITLE, "", section = VITRO_DETAILS),
            switch(settingsText("settings.dashboard.full"), settingsText("settings.dashboard.fullHint"), { prefs.hideHeader }) {
                prefs.hideHeader = it
                prefs.hideSidebar = it
                live.fullScreen()
            },
            text(
                settingsText("settings.dashboard.zoom"), settingsText("settings.dashboard.auto"), TextKind.DECIMAL, value = { if (prefs.zoom > 0f) number(prefs.zoom) else "" },
                shown = { v -> v.toFloatOrNull()?.let { "${number(it)}×" } ?: settingsText("settings.dashboard.auto") }, restartsApp = true,
            ) { prefs.zoom = it.toFloatOrNull() ?: 0f },
            text(
                settingsText("settings.dashboard.hosts"), settingsText("settings.dashboard.hostsHint"), TextKind.ADDRESS,
                value = { prefs.extraSecureHosts }, restartsApp = true,
            ) { prefs.extraSecureHosts = it },
        )),
        SettingsPlace.SCREEN to SettingsSection(SCREEN, settingsText("settings.screen.title"), screen()),
        SettingsPlace.SOUND to SettingsSection(SOUND, SOUND_TITLE, volume?.let(::sound).orEmpty()),
        // The panel's own screens over the dashboard (#691): voice, timers, notifications and setup.
        SettingsPlace.APPEARANCE to SettingsSection(APPEARANCE, APPEARANCE_TITLE, appearance()),
        // Wi-Fi after setup (#660): the Manage page asks for the panel's code before a change.
        SettingsPlace.NETWORK to SettingsSection(NETWORK, NETWORK_TITLE, wifi),
        // What needs someone at the panel (#33's drawing 07): the Manage page asks for the code the panel shows first.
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
     * The Device page: the frame's own section ([device]) with [deviceSettings] ("Aqara settings" / "Android settings")
     * appended on touch devices, since Android's settings app needs a finger on the panel's own screen.
     */
    private fun deviceSection(): SettingsSection? {
        val link = deviceSettings?.takeIf { hardware.touch }
        return when {
            device != null && link != null -> SettingsSection(
                device.id, device.title, device.items + link, device.heading, device.master,
                device.status, device.unavailable, device.source, device.covers,
            )
            device != null -> device
            link != null -> SettingsSection(dev.glassworks.frame.GenericAndroid.DEVICE, deviceTitle ?: settingsText("settings.device.title"), listOf(link))
            else -> null
        }
    }

    /** The Appearance page's rows, the themes over their lamps. */
    private fun appearance(): List<SettingsItem> {
        val theme = theme()
        // Following Home Assistant, light or dark is its answer once it has given one.
        return LampRows(LampThemes(theme, chosen = { prefs.overlayDark }) { prefs.followHaDark && prefs.haDark != null }, listOf(
            SettingsItem.Group(THEME_TITLE, listOf(SettingsItem.Note { THEME_NOTE }, theme, followHaDark())),
            assistLook(),
            SettingsItem.Group(CUSTOM_DARK_TITLE, listOf(SettingsItem.Note { CUSTOM_NOTE }) + customColours(dark = true)),
            SettingsItem.Group(CUSTOM_LIGHT_TITLE, customColours(dark = false)),
        ))
    }

    /** The Screen page's rows, its brightness over the lamp. */
    private fun screen(): List<SettingsItem> {
        val level = brightness()
        // While the panel follows the room, the number is what the room made it; set there, it's by hand again.
        val dial = LampDial(level, label = { if (byHand()) BRIGHTNESS_TITLE else settingsText("settings.screen.byRoom") })
        val rows = listOfNotNull(wakeBlockedNote()) + presence() + listOfNotNull(
            idle(),
            switch(RETURN_TO_DASHBOARD, settingsText("settings.screen.returnToDashboardHint"), { prefs.returnToDashboardOnIdle }) {
                prefs.returnToDashboardOnIdle = it
            },
            lock(),
        ) + idleScreens() + listOfNotNull(
            if (hardware.light) autoBrightness() else null,
            level.takeIf { byHand() },
        ) + brightnessRange() + listOfNotNull(
            rotation(),
            SettingsItem.Info(title = { settingsText("settings.screen.now") }, detail = status),
            // Night is Home Assistant's to decide (#473): the blueprint turns the screen off sooner and dims it.
            screenBlueprints,
        )
        return LampRows(dial, rows)
    }

    /**
     * The presence rows, as [hardware] has it (#471): the switch says what senses it, the range shows for a sensor
     * whose range can change, and a pane that could sense it but is off says so and opens its page. None without.
     */
    private fun presence(): List<SettingsItem> = when (val p = hardware.presence) {
        is ScreenHardware.Presence.Sensor -> listOfNotNull(
            wake(
                when {
                    p.ranged -> "" // its range is the next row
                    p.pane?.on == true -> settingsText("settings.screen.paneProximity", "pane" to p.pane.title)
                    else -> settingsText("settings.screen.proximity")
                },
            ),
            if (p.ranged) rangeSlider() else null,
        )
        is ScreenHardware.Presence.Pane ->
            listOf(if (p.on) wake(settingsText("settings.screen.pane", "title" to p.title)) else SettingsItem.Link(WAKE_TITLE, settingsText("settings.screen.enablePane", "title" to p.title), section = p.id))
        ScreenHardware.Presence.None -> emptyList()
    }

    // 0.4.3's "Screen follows presence" (#63's design names it this): on, the screen wakes when
    // someone comes close and goes off when idle; off, it stays on. On means both: the screen mode
    // (HA's `Screen mode` select) and waking on approach (`wake_on_approach`, no other control). It reads what
    // ScreenPolicy wakes on (#601), on the panel and on the Manage page.
    private fun wake(detail: String) = switch(WAKE_TITLE, detail, { prefs.approachWakes }) {
        prefs.screenMode = if (it) "presence" else "always"
        if (it) prefs.wakeOnApproach = true else live.screenAwake()
    }

    private fun idleScreens(): List<SettingsItem> {
        if (screensavers == null) return emptyList()
        if (screensavers().isEmpty() && prefs.screensaver.isEmpty()) return emptyList()
        fun choices() = listOf("" to settingsText("settings.screen.none")) + screensavers()
        fun selected() = prefs.screensaver.takeIf { id -> choices().any { it.first == id } }.orEmpty()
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
            if (selected().isEmpty()) null else SettingsItem.Duration(
                settingsText("settings.screen.saverAfter"), value = { prefs.screensaverSec },
                choices = IDLE_CHOICES.filter { it > 0 }, shown = ::afterIdle,
            ) { v, done ->
                if (selected().isEmpty()) return@Duration done(SettingsChange.CANT_NOW)
                if (v <= 0 || v !in IDLE_CHOICES) return@Duration done(SettingsChange.PICK)
                prefs.screensaverSec = v
                done(null)
            }.keyed("screensaver_after"),
            if (selected().isEmpty() || !sensesApproach()) null else approach(),
            if (selected().isEmpty() || !offBeforeSaver()) null else SettingsItem.Info(
                title = { settingsText("settings.screen.saverHidden") },
                detail = { settingsText("settings.screen.saverHiddenHint") },
                fixable = { true },
            ),
        ) + if (selected().isEmpty()) emptyList() else SaverViewRows(prefs, dashboards, drawing).items()
    }

    /** Whether someone walking up does anything to the screen here: what senses them is on, and the screen follows it. */
    private fun sensesApproach() = prefs.approachWakes && hardware.sensesPresence

    private fun approach(): SettingsItem {
        val options = listOf("dashboard" to settingsText("settings.screen.approachDashboard"), "saver" to settingsText("settings.screen.approachSaver"))
        return SettingsItem.Choice(
            settingsText("settings.screen.approach"), value = { if (prefs.approachKeepsSaver) "saver" else "dashboard" }, options = { options },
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
    private fun offBeforeSaver() = prefs.screenMode != "always" && prefs.idleOffSec in 1..prefs.screensaverSec

    private fun rangeSlider() = SettingsItem.Slider(
        settingsText("settings.screen.range"), value = { prefs.presenceRangeM }, min = 0f, max = RANGE_MAX_M, step = 0.1f,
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
        val dial = LampDial(level, label = { if (v.muted) settingsText("settings.sound.muted") else VOLUME_TITLE }, lit = { !v.muted })
        return LampRows(dial, listOf(level, switch(MUTE_TITLE, MUTE_DETAIL, { v.muted }) { v.mute(it) }, SettingsItem.Note { SOUND_NOTE }))
    }

    /**
     * "Turn off when idle", the same on every frame: Home Assistant's `Screen mode` "always" (the default since #522, and
     * what the wake switch sets when off) reads as Never, and a time here puts the mode back to presence, as Home
     * Assistant's *Idle timeout* does, so the row says what the screen does.
     */
    private fun idle() = SettingsItem.Duration(
        settingsText("settings.screen.idle"), value = { if (prefs.screenMode == "always") 0 else prefs.idleOffSec }, choices = IDLE_CHOICES, shown = ::afterIdle,
    ) { v, done ->
        prefs.idleOffSec = v
        // Never leaves the mode as it is, so an "always" screen stays on.
        if (v > 0) prefs.screenMode = "presence" else live.screenAwake()
        done(null)
    }

    /** The brightness follows the light sensor, on frames that have one. */
    private fun autoBrightness() = switch(AUTO_BRIGHTNESS_TITLE, "", { prefs.autoBrightness }) {
        prefs.autoBrightness = it
        live.brightness()
    }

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

    private fun brightnessRange(): List<SettingsItem> {
        if (!hardware.backlightOff || !byHand()) return emptyList()
        val toggle = switch(
            settingsText("settings.screen.customRange"), settingsText("settings.screen.customRangeHint"), { prefs.customBrightnessRange },
        ) {
            prefs.useBrightnessRange(it, hardware.light, brightnessLevel)
            live.brightness()
        }.keyed("custom_brightness_range")
        if (!prefs.customBrightnessRange) return listOf(toggle)
        return listOf(
            toggle,
            brightnessLimit(settingsText("settings.screen.minManual"), { prefs.minManualBrightness }, 1f, 99f) { prefs.minManualBrightness = it }
                .keyed("min_manual_brightness"),
            brightnessLimit(settingsText("settings.screen.maxManual"), { prefs.maxManualBrightness }, 2f, 100f) { prefs.maxManualBrightness = it }
                .keyed("max_manual_brightness"),
        )
    }

    private fun brightnessLimit(title: String, value: () -> Int, min: Float, max: Float, save: (Int) -> Unit) =
        SettingsItem.Slider(
            title, value = { value().toFloat() }, min = min, max = max, step = 1f, shown = { "${it.roundToInt()} %" },
        ) { x, done ->
            save(x.roundToInt())
            live.brightness()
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
        detail = { if (prefs.screenMode == "always" || prefs.idleOffSec <= 0) LOCK_ALWAYS_ON else LOCK_TURNS_OFF },
        fixable = { true },
    )

    /**
     * Notifications off on a device that won't let an app without them turn the screen on (#1930): amber, first on the
     * Screen page, since nothing below can wake it until they're allowed. None while they're on.
     */
    private fun wakeBlockedNote(): SettingsItem.Info? = if (!wakeBlocked()) null else SettingsItem.Info(
        title = { WAKE_BLOCKED_TITLE },
        detail = { wakeBlockedDetail(product) },
        fixable = { true },
    )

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
            prefs.urlSetting = setting
            return done(null)
        }
        Thread({
            val base = prefs.baseOf(setting)
            val problem = homeProblem(base)
            if (problem == null) {
                prefs.urlSetting = setting
                pin.trustHome(base)
            }
            done(problem)
        }, "gw-pin-home").start()
    }

    /**
     * Another Home Assistant on the network than the one the panel is signed in to. The panel never moves to it by itself:
     * this row asks. Only while the panel would use the address it found; a typed one is changed by typing another.
     */
    private fun otherHome(): SettingsItem? {
        val d = discovery() ?: return null
        val o = d.other?.takeIf { prefs.wouldUse(it.url) } ?: return null
        val host = hostOf(o.url, beside = prefs.haUrl)
        return SettingsItem.Action(
            title = settingsText("settings.dashboard.other"),
            detail = { if (o.name.isEmpty()) host else "${o.name} · $host" },
            label = settingsText("settings.dashboard.otherUse"),
            confirm = SettingsItem.Confirm(settingsText("settings.dashboard.otherAsk", "host" to host),
                settingsText("settings.dashboard.otherDetail", "current" to hostOf(prefs.haUrl, beside = o.url)), settingsText("settings.dashboard.otherSwitch")),
        ) { done ->
            // With a PIN, as [pinned]: only one its administrators can sign in through, which it then counts for.
            d.useOther(o, allowed = { url -> if (pin?.isSet == true) homeProblem(url) else null }, also = { url -> pin?.homeEntry(url) ?: {} },
                gone = { settingsText("settings.dashboard.otherGone") }, done = done)
        }.keyed(OTHER_HOME)
    }

    /** [url]'s host, with its port when that isn't Home Assistant's usual one, or when it is what tells it from [beside]. */
    private fun hostOf(url: String, beside: String? = null): String {
        fun split(u: String): Pair<String, String> {
            val a = u.substringAfter("://").substringBefore('/')
            val host = if (a.startsWith("[")) a.substringBefore(']') + "]" else a.substringBefore(':')
            return host to a.removePrefix(host).removePrefix(":").ifEmpty { if (u.startsWith("https:")) "443" else "80" }
        }
        val (host, port) = split(url)
        val written = url.substringAfter("://").removePrefix(host).startsWith(":")
        return if (written && port != "${HaUrls.DEFAULT_PORT}" || beside != null && split(beside).first == host) "$host:$port" else host
    }

    /**
     * "Allow setup over the network" (#34): pairing for the setup page at `/setup` is open until Home Assistant
     * adds the panel; after that this opens it for 30 minutes, as the Home Assistant button and Kiln over USB do.
     */
    private fun setupOverNetwork() = SettingsItem.Action(
        title = SETUP_OVER_NETWORK,
        detail = {
            val page = panelIp()?.let { "http://$it:${dev.glassworks.auth.OAuth.SIGNIN_PORT}${dev.glassworks.setup.LanSetup.PAGE}" }
            val until = prefs.lanSetupUntil
            when {
                !prefs.lanSetupOver -> if (page == null) settingsText("settings.security.first")
                    else settingsText("settings.security.firstUrl", "url" to page)
                now() < until -> if (page == null) settingsText("settings.security.until", "time" to setupTime(until))
                    else settingsText("settings.security.untilUrl", "time" to setupTime(until), "url" to page)
                else -> settingsText("settings.security.setupHint")
            }
        },
        label = settingsText("settings.security.allow"),
        needsCode = true,
    ) { done -> prefs.armLanSetupFully(); done(null) }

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

    private fun factoryReset(reset: (done: (String?) -> Unit) -> Unit) = SettingsItem.Action(
        title = FactoryReset.TITLE,
        detail = { FactoryReset.DETAIL },
        label = FactoryReset.LABEL,
        confirm = SettingsItem.Confirm("${FactoryReset.TITLE}?", FactoryReset.CONFIRM_DETAIL, FactoryReset.CONFIRM_ACTION),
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
                DashboardOptions.pickerOptions(list, cur).map { it to it }
            },
            perPanel = true,
        ) { option, done ->
            val list = dashboards()
            val cur = DashboardOptions.currentOption(prefs.urlSetting, prefs.settingBase, list)
            if (option == DashboardOptions.CUSTOM || option == cur) return@Choice done(null)
            val url = DashboardOptions.urlFor(option, prefs.urlSetting, prefs.settingBase, prefs.haUrl, list)
                ?: return@Choice done(settingsText("settings.dashboard.unknown"))
            prefs.urlSetting = url
            live.dashboard(url)
            done(null)
        }
    }

    private fun distance(metres: Float) = number(metres).replace('.',
        java.text.DecimalFormatSymbols.getInstance(Locale.forLanguageTag(settingsText.language())).decimalSeparator)

    private fun text(
        title: String, hint: String, kind: TextKind, value: () -> String,
        shown: (String) -> String = { it }, restartsApp: Boolean = false, perPanel: Boolean = false, save: (String) -> Unit,
    ) = SettingsItem.Text(title, hint, kind, value, shown = shown, restartsApp = restartsApp, perPanel = perPanel, save = { v, done -> save(v.trim()); done(null) })

    /**
     * The theme picker (#691): on the panel and on the Manage page a lamp per theme ([LampThemes]). Glassworks, dark is the default.
     */
    private fun theme() = SettingsItem.Choice(
        THEME_TITLE,
        // A saved custom theme (#691's Custom themes) is one more lamp, and shows as picked when it is.
        value = { prefs.overlayPick.id },
        // Custom is always a lamp: Glassworks' colors until some are picked below. Home Assistant's is one once the
        // dashboard has shown its colors: one orb, light or dark as HA is.
        options = {
            val custom = custom()
            val ha = prefs.haTheme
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
            val p = Themes.pick(id, custom(), prefs.haTheme)
            val ha = p.theme.id == Themes.HA
            val note = when { p.theme === Themes.GLASSWORKS -> settingsText("settings.appearance.default"); ha -> HA_THEME_NOTE; else -> "" }
            SettingsItem.Swatch(themeName(p.theme), note, p.dark, p.palette.a, p.palette.b, p.palette.ground, auto = ha)
        },
    ) { v, done ->
        // Custom picked before any color: its starting colors become the saved ones, so the pick holds.
        if (v.startsWith(Themes.CUSTOM + "/") && prefs.customTheme == null) prefs.customTheme = Themes.CUSTOM_START
        prefs.overlayTheme = v
        live.theme()
        done(null)
    }

    /** How a voice run shows (#691): the orb, or Spark's edge glow. Both on its row, on the panel and on the Manage page. */
    private fun assistLook() = SettingsItem.Choice(
        ASSIST_TITLE,
        value = { prefs.assistLook },
        options = { listOf(KioskPrefs.ASSIST_ORB to settingsText("settings.appearance.orb"), KioskPrefs.ASSIST_GLOW to settingsText("settings.appearance.glow")) },
        cards = { id -> if (id == KioskPrefs.ASSIST_GLOW) ASSIST_GLOW_LINE else ASSIST_ORB_LINE },
    ) { v, done ->
        prefs.assistLook = v
        done(null)
    }

    /**
     * The picked theme turns light or dark with Home Assistant (#691): the variant follows the dashboard's dark mode, as
     * the kiosk extension reads it. The picker then rings the variant shown now.
     */
    private fun followHaDark() = switch(FOLLOW_HA_DARK, "", { prefs.followHaDark }) {
        prefs.followHaDark = it
        live.theme()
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
        /** The key of the row for another Home Assistant ([otherHome]): the diagnostics leave its address out. */
        const val OTHER_HOME = "other_home"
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
        val ASSIST_TITLE: String get() = settingsText("settings.appearance.assist")
        val ASSIST_ORB_LINE: String get() = settingsText("settings.appearance.orbHint")
        val ASSIST_GLOW_LINE: String get() = settingsText("settings.appearance.glowHint")
        val WAKE_TITLE: String get() = settingsText("settings.screen.wake")
        val AUTO_BRIGHTNESS_TITLE: String get() = settingsText("settings.screen.auto")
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
        val IDLE_CHOICES = listOf(30, 60, 120, 300, 600, 1800, 0)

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
