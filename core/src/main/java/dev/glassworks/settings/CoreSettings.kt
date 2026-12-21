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
import dev.glassworks.discovery.HaUrls
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The settings sections the app has itself, before and after the panes': Home Assistant & dashboard, Screen, Sound, Appearance, Log,
 * Security, Vitro details and About (#63). Network has nothing yet. Durations are picked, the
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
    /** How Vitro draws the dashboard now, for the details page ([dev.glassworks.engine.Engine.drawing]); null while Vitro is off. */
    private val drawing: () -> dev.glassworks.engine.Drawing? = { null },
    /** The frame's Device section ([dev.glassworks.frame.Frame.deviceSection]); [deviceSettings] appends to it. */
    private val device: SettingsSection? = null,
    /** Title for the Device section when [device] is null and only [deviceSettings] is shown. */
    private val deviceTitle: String? = null,
    /** Current screen brightness (0.01..1) for the manual Brightness slider. */
    private val brightnessLevel: () -> Float = { prefs.manualBrightness.takeIf { it > 0f } ?: 1f },
    private val screensavers: (() -> List<Pair<String, String>>)? = { emptyList() },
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
            SettingsItem.SignIn(settingsText("settings.dashboard.token"), isSet = { dev.glassworks.auth.HaAuth.signedIn }, askUser = false) { pair, done ->
                val token = pair?.second
                when {
                    pair == null -> dev.glassworks.auth.HaAuth.signOut("settings") { done(null) }
                    token == null -> done(null)
                    else -> dev.glassworks.auth.HaAuth.signInWithToken(token) { r ->
                        done(when (r) {
                            dev.glassworks.auth.HaAuth.LongLived.Stored -> null
                            dev.glassworks.auth.HaAuth.LongLived.NoHa -> settingsText("settings.dashboard.tokenNoHa")
                            dev.glassworks.auth.HaAuth.LongLived.Refused -> settingsText("settings.dashboard.tokenRefused")
                            is dev.glassworks.auth.HaAuth.LongLived.NotStored -> r.message ?: settingsText("settings.dashboard.tokenRefused")
                        })
                    }
                }
            },
            SettingsItem.Note { settingsText("settings.dashboard.tokenHint") },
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
        SettingsPlace.SCREEN to SettingsSection(SCREEN, settingsText("settings.screen.title"), brightness() + listOfNotNull(rotation())),
        // Keep the pane API's ordering slot. settingsOrder omits the page and its link when Vitro is off.
        SettingsPlace.LABS to SettingsSection(VITRO_DETAILS, VITRO_DETAILS_TITLE, VitroDrawingRows.items(drawing)),
        SettingsPlace.ABOUT to SettingsSection("about", settingsText("settings.about.title"), listOf(
            SettingsItem.Info(title = { "$product $version" }, detail = { "" }),
            licences,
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

    /**
     * Brightness controls on the Screen page: Auto brightness switch on frames with a light sensor, and a manual
     * Brightness slider whenever auto brightness is off (or the device has no light sensor).
     */
    private fun brightness(): List<SettingsItem> = listOfNotNull(
        if (hardware.light) switch(AUTO_BRIGHTNESS_TITLE, settingsText("settings.screen.autoHint"), { prefs.autoBrightness }) {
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
        settingsText("settings.dashboard.foundHost", "host" to b.substringAfter("://").substringBefore("/").substringBefore(":"))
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

    private fun text(
        title: String, hint: String, kind: TextKind, value: () -> String,
        shown: (String) -> String = { it }, restartsApp: Boolean = false, perPanel: Boolean = false, save: (String) -> Unit,
    ) = SettingsItem.Text(title, hint, kind, value, shown = shown, restartsApp = restartsApp, perPanel = perPanel, save = { v, done -> save(v.trim()); done(null) })

    private fun switch(title: String, detail: String, value: () -> Boolean, save: (Boolean) -> Unit) =
        SettingsItem.Switch(title, detail, value) { v, done -> save(v); done(null) }

    companion object {
        /** The dashboard's page: where Home Assistant is and how its dashboard shows. */
        val DASHBOARD_TITLE: String get() = settingsText("settings.dashboard.title")
        val DASHBOARD_ROW_TITLE: String get() = settingsText("settings.dashboard.picker")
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
        /** The Appearance page's id (#691). */
        const val APPEARANCE = "appearance"
        val APPEARANCE_TITLE: String get() = settingsText("settings.appearance.title")
        val THEME_TITLE: String get() = settingsText("settings.appearance.theme")
        val THEME_NOTE: String get() = settingsText("settings.appearance.note")
        val FOLLOW_HA_DARK: String get() = settingsText("settings.appearance.follow")
        /** Under Home Assistant's theme card: where its colors come from. */
        val HA_THEME_NOTE: String get() = settingsText("settings.appearance.source")
        val FOLLOW_HA_DARK_DETAIL: String get() = settingsText("settings.appearance.followHint")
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
        val LICENCES_DETAIL: String get() = settingsText("settings.about.licensesHint")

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
