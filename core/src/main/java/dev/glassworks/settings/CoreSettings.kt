package dev.glassworks.settings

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
import dev.glassworks.discovery.HaUrls
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The settings sections the app has itself, before and after the panes': Home Assistant & dashboard, Screen, Sound, Appearance, Log,
 * Security, Labs and About (#63). Network has nothing yet. Durations are picked, the
 * presence range is a slider: nothing on the Screen page is typed (#63 round 2). Values are read when the menu opens; each change
 * applies on its own. The ones Gecko reads at start (the dashboard's address, zoom, secure hosts) ask
 * for a restart, as their adb extras always did.
 */
class CoreSettings(
    private val prefs: KioskPrefs,
    private val version: String,
    /** The screen and sensor status line, on the Log page (diagnostics, not About's). */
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
    /** How Vitro draws the dashboard now, for Labs ([dev.glassworks.engine.Engine.drawing]); null while Vitro is off. */
    private val drawing: () -> dev.glassworks.engine.Drawing? = { null },
    /** The frame's Device section ([dev.glassworks.frame.Frame.deviceSection]); [deviceSettings] appends to it. */
    private val device: SettingsSection? = null,
    /** Title for the Device section when [device] is null and only [deviceSettings] is shown. */
    private val deviceTitle: String = "Device",
    /** Current screen brightness (0.01..1) for the manual Brightness slider. */
    private val brightnessLevel: () -> Float = { prefs.manualBrightness.takeIf { it > 0f } ?: 1f },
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
                    prefs.urlSetting = KioskPrefs.AUTO
                    done(null)
                } else {
                    val normalized = HaUrls.normalizeDashboardUrl(v)
                    if (normalized == null) done(HA_ADDRESS_ERROR)
                    else {
                        prefs.urlSetting = normalized
                        done(null)
                    }
                }
            },
            dashboard(),
            account()?.let { SettingsItem.Info(title = { ACCOUNT_TITLE }, detail = { account().orEmpty() }) },
            switch("Full screen", "Hide Home Assistant's header and sidebar", { prefs.hideHeader }) {
                prefs.hideHeader = it
                prefs.hideSidebar = it
                live.fullScreen()
            },
            text(
                "Zoom", "Auto", TextKind.DECIMAL, value = { if (prefs.zoom > 0f) number(prefs.zoom) else "" },
                shown = { v -> v.toFloatOrNull()?.let { "${number(it)}×" } ?: "Auto" }, restartsApp = true,
            ) { prefs.zoom = it.toFloatOrNull() ?: 0f },
            text(
                "Secure hosts", "Other addresses the dashboard loads over HTTP, like a camera", TextKind.ADDRESS,
                value = { prefs.extraSecureHosts }, restartsApp = true,
            ) { prefs.extraSecureHosts = it },
        )),
        SettingsPlace.SCREEN to SettingsSection(SCREEN, "Screen", listOfNotNull(wakeBlockedNote()) + presence() + listOfNotNull(
            idle(),
            if (hardware.blackSleepChoice) screenOff() else null,
            lock(),
        ) + brightness() + listOfNotNull(
            rotation(),
            // Night is Home Assistant's to decide (#473): the blueprint turns the screen off sooner and dims it.
            screenBlueprints,
        )),
        SettingsPlace.SOUND to SettingsSection(SOUND, SOUND_TITLE, volume?.let(::sound).orEmpty()),
        // The panel's own screens over the dashboard (#691): voice, timers, notifications and setup.
        SettingsPlace.APPEARANCE to SettingsSection(APPEARANCE, APPEARANCE_TITLE, listOf(
            SettingsItem.Group(THEME_TITLE, listOf(SettingsItem.Note { THEME_NOTE }, theme(), followHaDark())),
            SettingsItem.Group(CUSTOM_DARK_TITLE, listOf(SettingsItem.Note { CUSTOM_NOTE }) + customColours(dark = true)),
            SettingsItem.Group(CUSTOM_LIGHT_TITLE, customColours(dark = false)),
            assistLook(),
        )),
        SettingsPlace.LOG to SettingsSection("log", "Log", listOf(
            SettingsItem.Info(title = { "Screen and sensors" }, detail = status),
        )),
        // What needs someone at the panel (#33's drawing 07): the Manage page asks for the code the panel shows first.
        SettingsPlace.SECURITY to SettingsSection(SECURITY, "Security", listOfNotNull(
            setupOverNetwork(),
            if (prefs.lanSetupArmed) closeSetup() else null,
            live.factoryReset?.let(::factoryReset),
        )),
        // Experimental features, off until someone turns them on, the same on the panel and on the Manage page.
        SettingsPlace.LABS to SettingsSection(LABS, LABS_TITLE, listOfNotNull(
            SettingsItem.Note { LABS_NOTE },
            vitroTurnedOff(),
            vitro(),
        ) + VitroDrawingRows.items(drawing)),
        SettingsPlace.ABOUT to SettingsSection("about", "About", listOf(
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
            link != null -> SettingsSection(dev.glassworks.frame.GenericAndroid.DEVICE, deviceTitle, listOf(link))
            else -> null
        }
    }

    /**
     * The presence rows, as [hardware] has it (#471): the switch says what senses it, the range shows for a sensor
     * whose range can change, and a pane that could sense it but is off says so and opens its page. None without.
     */
    private fun presence(): List<SettingsItem> = when (val p = hardware.presence) {
        is ScreenHardware.Presence.Sensor -> listOfNotNull(
            wake(
                when {
                    p.ranged -> "Uses the presence sensor${range()}"
                    p.pane?.on == true -> "Uses the ${p.pane.title} pane and the proximity sensor"
                    else -> "Uses the proximity sensor"
                },
            ),
            if (p.ranged) rangeSlider() else null,
        )
        is ScreenHardware.Presence.Pane ->
            listOf(if (p.on) wake("Uses the ${p.title} pane") else SettingsItem.Link(WAKE_TITLE, "Turn on the ${p.title} pane to use it", section = p.id))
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

    private fun rangeSlider() = SettingsItem.Slider(
        "Presence range", value = { prefs.presenceRangeM }, min = 0f, max = RANGE_MAX_M, step = 0.1f,
        // 0 leaves the sensor's threshold as it is (Vi5300Presence.setRange): no distance to promise.
        shown = { v -> if (v <= 0f) "Sensor's current setting" else "Up to ${number(v)} m" },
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
    private fun sound(v: MasterVolume): List<SettingsItem> = listOf(
        SettingsItem.Note { SOUND_NOTE },
        SettingsItem.Slider(VOLUME_TITLE, { (v.level * 100).roundToInt().toFloat() }, 0f, 100f, 1f, { "${it.roundToInt()} %" }) { x, done ->
            v.set(x / 100f)
            done(null)
        },
        switch(MUTE_TITLE, MUTE_DETAIL, { v.muted }) { v.mute(it) },
    )

    /**
     * "Turn off when idle", the same on every frame: Home Assistant's `Screen mode` "always" (the default since #522, and
     * what the wake switch sets when off) reads as Never, and a time here puts the mode back to presence, as Home
     * Assistant's *Idle timeout* does, so the row says what the screen does.
     */
    private fun idle() = SettingsItem.Duration(
        "Turn off when idle", value = { if (prefs.screenMode == "always") 0 else prefs.idleOffSec }, choices = IDLE_CHOICES, shown = ::afterIdle,
    ) { v, done ->
        prefs.idleOffSec = v
        // Never leaves the mode as it is, so an "always" screen stays on.
        if (v > 0) prefs.screenMode = "presence" else live.screenAwake()
        done(null)
    }

    /**
     * "Screen off": how the screen sleeps, after the idle timeout or when Home Assistant turns it off. Android's display
     * off saves the most power, but some touch monitors can't wake Android from it with a tap (a NUC on a USB touch
     * monitor). A black screen keeps Android's display on, so the tap reaches the app and wakes it.
     */
    private fun screenOff() = SettingsItem.Choice(
        SCREEN_OFF_TITLE,
        value = { if (prefs.blackSleep) SCREEN_OFF_BLACK else SCREEN_OFF_DISPLAY },
        options = { listOf(SCREEN_OFF_DISPLAY to "Display off", SCREEN_OFF_BLACK to "Black screen") },
        cards = { id -> if (id == SCREEN_OFF_BLACK) SCREEN_OFF_BLACK_LINE else SCREEN_OFF_DISPLAY_LINE },
        // It depends on the screen (a touch monitor that can't wake Android): copying it to other panels would be a guess.
        perPanel = true,
    ) { v, done ->
        when (v) {
            SCREEN_OFF_DISPLAY -> prefs.blackSleep = false
            SCREEN_OFF_BLACK -> prefs.blackSleep = true
            else -> return@Choice done("Not a screen off: $v")
        }
        done(null)
    }

    /**
     * Brightness controls on the Screen page: Auto brightness switch on frames with a light sensor, and a manual
     * Brightness slider whenever auto brightness is off (or the device has no light sensor).
     */
    private fun brightness(): List<SettingsItem> = listOfNotNull(
        if (hardware.light) switch(AUTO_BRIGHTNESS_TITLE, "Follows the room's light", { prefs.autoBrightness }) {
            prefs.autoBrightness = it
            live.brightness()
        } else null,
        if (!hardware.light || !prefs.autoBrightness) SettingsItem.Slider(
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
        } else null,
    )

    /** Screen orientation override (#1420): per-panel so copying settings never rotates other rooms. */
    private fun rotation() = SettingsItem.Choice(
        ROTATION_TITLE,
        value = { prefs.screenRotation.effective(hardware.autoRotate).id },
        options = { ScreenRotation.options(hardware.autoRotate) },
        perPanel = true,
    ) { v, done ->
        val picked = ScreenRotation.parse(v)?.takeIf { it != ScreenRotation.AUTO || hardware.autoRotate }
            ?: return@Choice done("Not a rotation: $v")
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
        detail = {
            when {
                // A black screen never turns Android's display off, so nothing locks unless the power button does.
                hardware.blackSleepChoice && prefs.blackSleep -> LOCK_BLACK
                prefs.screenMode == "always" || prefs.idleOffSec <= 0 -> LOCK_ALWAYS_ON
                else -> LOCK_TURNS_OFF
            }
        },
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
     * "Allow setup over the network" (#34): pairing for the setup page at `/setup` is open until Home Assistant
     * adds the panel; after that this opens it for 30 minutes, as the Home Assistant button and Kiln over USB do.
     */
    private fun setupOverNetwork() = SettingsItem.Action(
        title = SETUP_OVER_NETWORK,
        detail = {
            val page = panelIp()?.let { "http://$it:${dev.glassworks.auth.OAuth.SIGNIN_PORT}${dev.glassworks.setup.LanSetup.PAGE}" }
            val where = page?.let { "Open $it on a computer on this network" }
            val until = prefs.lanSetupUntil
            when {
                !prefs.haSeen -> (where ?: "On a computer on this network, open the panel's setup page") + ". It pairs until Home Assistant adds the panel."
                now() < until -> "On until ${java.text.SimpleDateFormat("HH:mm", Locale.ENGLISH).format(java.util.Date(until))}." + (where?.let { " $it." } ?: "")
                else -> "Lets a computer on this network set the panel up, for 30 minutes."
            }
        },
        label = "Allow",
        needsCode = true,
    ) { done -> prefs.armLanSetup(); done(null) }

    /** "Close setup over the network": ends a re-arm before its 30 minutes, and any setup a computer started meanwhile. */
    private fun closeSetup() = SettingsItem.Action(
        title = CLOSE_SETUP,
        detail = { "Open until ${java.text.SimpleDateFormat("HH:mm", Locale.ENGLISH).format(java.util.Date(prefs.lanSetupUntil))}. Closing it ends setup on any computer that paired." },
        label = "Close",
        needsCode = true,
    ) { done ->
        prefs.closeLanSetup()
        live.closeSetup()
        done(null)
    }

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
    }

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
        "${b.substringAfter("://").substringBefore("/").substringBefore(":")} · found automatically"
    } ?: "Found automatically"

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
                ?: return@Choice done("Home Assistant isn't known yet.")
            prefs.urlSetting = url
            live.dashboard(url)
            done(null)
        }
    }

    /** " · up to 1.8 m", or nothing while the sensor keeps its own setting. */
    private fun range(): String = if (prefs.presenceRangeM > 0f) " · up to ${number(prefs.presenceRangeM)} m" else ""

    private fun text(
        title: String, hint: String, kind: TextKind, value: () -> String,
        shown: (String) -> String = { it }, restartsApp: Boolean = false, perPanel: Boolean = false, save: (String) -> Unit,
    ) = SettingsItem.Text(title, hint, kind, value, shown = shown, restartsApp = restartsApp, perPanel = perPanel, save = { v, done -> save(v.trim()); done(null) })

    /**
     * The theme picker (#691): one card per theme with its light and its dark orb; a tap on an orb picks that theme in
     * that variant. Glassworks, dark is the default, today's look.
     */
    private fun theme() = SettingsItem.Choice(
        THEME_TITLE,
        // A saved custom theme (#691's Custom themes) is one more card, and shows as picked when it is.
        value = { prefs.overlayPick.id },
        // Custom is always a card: Glassworks' colors until some are picked below. Home Assistant's is one once the
        // dashboard has shown its colors: one orb, light or dark as HA is.
        options = { Themes.options(custom(), prefs.haTheme) },
        swatch = { id ->
            val p = Themes.pick(id, custom(), prefs.haTheme)
            val ha = p.theme.id == Themes.HA
            val note = when { p.theme === Themes.GLASSWORKS -> "Default"; ha -> HA_THEME_NOTE; else -> "" }
            SettingsItem.Swatch(p.theme.name, note, p.dark, p.palette.a, p.palette.b, p.palette.ground, auto = ha)
        },
    ) { v, done ->
        // Custom picked before any color: its starting colors become the saved ones, so the pick holds.
        if (v.startsWith(Themes.CUSTOM + "/") && prefs.customTheme == null) prefs.customTheme = Themes.CUSTOM_START
        prefs.overlayTheme = v
        live.theme()
        done(null)
    }

    /** How a voice run shows (#691): the orb, or Spark's edge glow. Two cards on the Manage page, a choice on the panel. */
    private fun assistLook() = SettingsItem.Choice(
        ASSIST_TITLE,
        value = { prefs.assistLook },
        options = { listOf(KioskPrefs.ASSIST_ORB to "Orb", KioskPrefs.ASSIST_GLOW to "Edge glow") },
        cards = { id -> if (id == KioskPrefs.ASSIST_GLOW) ASSIST_GLOW_LINE else ASSIST_ORB_LINE },
    ) { v, done ->
        prefs.assistLook = v
        done(null)
    }

    /**
     * The picked theme turns light or dark with Home Assistant (#691): the variant follows the dashboard's dark mode, as
     * the kiosk extension reads it. The picker then rings the variant shown now.
     */
    private fun followHaDark() = switch(FOLLOW_HA_DARK, FOLLOW_HA_DARK_DETAIL, { prefs.followHaDark }) {
        prefs.followHaDark = it
        live.theme()
    }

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
                val c = Themes.colour(v) ?: return@Text done("Use a color like #38bdf8.")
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
        const val DASHBOARD_TITLE = "Home Assistant & dashboard"
        const val DASHBOARD_ROW_TITLE = "Dashboard"
        const val HA_ADDRESS_HINT = "Found automatically (e.g. http://homeassistant.local:8123)"
        const val HA_ADDRESS_ERROR = "Enter a Home Assistant address like http://homeassistant.local:8123 or 192.0.2.10:8123, or leave blank to find it automatically."
        /** The Screen page's id, and its blueprints' `pane` in the app's blueprint list (core/src/main/java/dev/glassworks/screen/page.json). */
        const val SCREEN = "screen"
        const val ACCOUNT_TITLE = "Dashboard sign-in"
        /** The Sound page's id: the master volume. */
        const val SOUND = "sound"
        const val SOUND_TITLE = "Sound"
        const val SOUND_NOTE = "Sets the volume of everything the panel plays: voice replies, timers, notifications, music, and the dashboard."
        const val VOLUME_TITLE = "Volume"
        const val MUTE_TITLE = "Mute"
        const val MUTE_DETAIL = "Critical notifications still play at full volume"
        /** The Appearance page's id (#691). */
        const val APPEARANCE = "appearance"
        const val APPEARANCE_TITLE = "Appearance"
        const val THEME_TITLE = "Theme"
        const val THEME_NOTE = "Applies to voice, timers, notifications, and setup. Your dashboard keeps its own theme."
        const val FOLLOW_HA_DARK = "Follow Home Assistant's dark mode"
        /** Under Home Assistant's theme card: where its colors come from. */
        const val HA_THEME_NOTE = "From your dashboard"
        const val FOLLOW_HA_DARK_DETAIL = "Automatically switch between light and dark when your dashboard does"
        const val CUSTOM_DARK_TITLE = "Custom theme, dark"
        const val CUSTOM_LIGHT_TITLE = "Custom theme, light"
        const val CUSTOM_NOTE = "Pick your own colors. Changing one switches to Custom, and text adjusts automatically to stay readable."
        const val CUSTOM_LIGHT_A = "Accent"
        const val CUSTOM_LIGHT_B = "Second accent"
        const val CUSTOM_GROUND = "Background"
        const val ASSIST_TITLE = "Assist"
        const val ASSIST_ORB_LINE = "A glass orb over a dimmed dashboard for voice runs and finished timers, with circular rings for running timers."
        const val ASSIST_GLOW_LINE = "Light runs along the screen's edge for voice and timers. The dashboard stays in view."
        const val WAKE_TITLE = "Wake when someone's near"
        const val AUTO_BRIGHTNESS_TITLE = "Auto brightness"
        const val BRIGHTNESS_TITLE = "Brightness"
        const val ROTATION_TITLE = "Rotation"
        const val SETUP_OVER_NETWORK = "Allow setup over the network"
        const val CLOSE_SETUP = "Close setup over the network"
        /** The Security page's id: a System page on both surfaces ([dev.glassworks.manage.SettingsNav.SYSTEM]). */
        const val SECURITY = "security"
        const val LOCK_TITLE = "Screen lock"
        const val LOCK_TURNS_OFF = "This panel has a screen lock, so turning the screen off locks the device. " +
            "Remove the lock in Android's settings, or keep the screen always on."
        const val LOCK_ALWAYS_ON = "This panel has a screen lock. If Home Assistant turns the screen off, someone will " +
            "need to unlock it. Remove the lock in Android's settings."
        const val LOCK_BLACK = "This panel has a screen lock. A black screen doesn't turn the display off, so it won't " +
            "lock, but the power button still will. Remove the lock in Android's settings."

        const val SCREEN_OFF_TITLE = "Screen off"
        /** *Screen off*'s options: Android's display off, or a black screen a tap wakes ([KioskPrefs.blackSleep]). */
        const val SCREEN_OFF_DISPLAY = "display"
        const val SCREEN_OFF_BLACK = "black"
        const val SCREEN_OFF_DISPLAY_LINE = "Turns the display off to save the most power. Some touch monitors can't " +
            "wake it with a tap."
        const val SCREEN_OFF_BLACK_LINE = "Leaves the display on and shows black, so a tap always wakes it. The " +
            "backlight may stay on."

        const val WAKE_BLOCKED_TITLE = "Screen can't wake itself"

        /** Why the screen stays dark and how to fix it, with the app's name as Android's settings list it. */
        fun wakeBlockedDetail(product: String): String = "This device won't let $product turn the screen on while its " +
            "notifications are off, so the screen won't wake when someone's near, or for Home Assistant, voice, or " +
            "notifications. To fix it, allow notifications in Android's settings: Apps → $product → Notifications."
        /** The Labs page's id: a System page on both surfaces, before About. */
        const val LABS = "labs"
        const val LABS_TITLE = "Labs"
        const val LABS_NOTE = "Experimental features that are still in the works. They may not handle every dashboard " +
            "yet, and they can change between updates."
        const val VITRO_TITLE = "Vitro renderer"
        const val VITRO_DETAIL = "Draws your dashboard with the panel's own views instead of a browser. Cards it can't " +
            "draw yet show in a small browser view."
        const val VITRO_OFF_TITLE = "Vitro was turned off"
        /** Labs' detail when two failed starts in a row turned Vitro off (dev.glassworks.VitroSentinel.STRIKES). */
        const val VITRO_OFF_DETAIL = "The app stopped twice in a row right after starting while Vitro drew the " +
            "dashboard, so the panel went back to the browser. Turn Vitro on to try it again."
        /** Labs' detail when crashes in Vitro a while after each start turned it off (dev.glassworks.VitroSentinel.LATE_STRIKES). */
        const val VITRO_OFF_LATE_DETAIL = "The app crashed in Vitro three times in a row, each within ten minutes of " +
            "starting, so the panel went back to the browser. Turn Vitro on to try it again."

        /** What Labs says about [off]: what turned Vitro off, then the reason VitroSentinel recorded for the last time. */
        fun vitroOffDetail(off: KioskPrefs.VitroTurnedOff): String =
            "${if (off.late) VITRO_OFF_LATE_DETAIL else VITRO_OFF_DETAIL} The last time: ${off.reason.trim().trimEnd('.')}."
        /** What the panel says once, at the first start after VitroSentinel turned Vitro off. */
        const val VITRO_OFF_NOTICE = "Vitro was turned off because the app kept stopping. Settings → Labs has the details."
        const val LICENCES_TITLE = "Open source licenses"
        const val LICENCES_DETAIL = "Third-party software included with Glassworks"
        /** About's ask for a star on GitHub: the same words as Kiln's and glassworks.dev's. */
        const val STAR_TITLE = "Enjoying Glassworks?"
        const val STAR_DETAIL = "Star it on GitHub to help others find it."
        const val STAR_ADDRESS = "github.com/GlassworksHQ/glassworks"

        /** The presence sensor's furthest (Home Assistant's `Presence range` number goes as far). */
        const val RANGE_MAX_M = 2.5f
        val IDLE_CHOICES = listOf(30, 60, 120, 300, 600, 1800, 0)

        /** "After 2 minutes", "After 45 s", "Never" (0). */
        fun afterIdle(sec: Int): String = when {
            sec <= 0 -> "Never"
            sec % 60 == 0 -> "After ${sec / 60} minute${if (sec == 60) "" else "s"}"
            else -> "After $sec s"
        }

        /** 1.25, 1.5, 2: no trailing zeros. */
        fun number(v: Float): String = String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
    }
}
