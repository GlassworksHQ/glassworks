package dev.glassworks.settings

import android.app.Application
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.RuntimeEnvironment
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.PanePrefs
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.ui.Mockup
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * Mock-ups of the settings menu, one per section (the Radio section's states are in RadioMockups),
 * rendered at the panel's 1440x720 px. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SettingsMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsMockups {
    @get:Rule val light = LightInPlace()

    @Before fun interFromSources() = Mockup.interFromSources()

    private val off = RadioFollowUp.Facts(
        RadioMode.OFF, "ok Off: Aqara radio services stopped, radio idle", HelperFacts(true, 4), ZigbeeStack.AQARA,
        null, null, "http://homeassistant.local:8123", "192.0.2.10",
    )

    private val coordinator = off.copy(mode = RadioMode.ZIGBEE_TCP, status = "ok Zigbee coordinator (TCP): listening on :6638 for Home Assistant (192.0.2.20)")

    private fun menu(
        radioRunning: Boolean, deviceSettings: Boolean = true, facts: RadioFollowUp.Facts = off,
        extra: List<dev.glassworks.pane.PaneDefinition> = emptyList(), panelIp: String? = null,
        volume: dev.glassworks.audio.MasterVolume = MenuFixture.volume(),
        dashboards: List<dev.glassworks.dashboard.Dashboard> = listOf(
            dev.glassworks.dashboard.Dashboard("tablet", "Tablet"),
            dev.glassworks.dashboard.Dashboard("energy", "Energy"),
        ),
        drawing: dev.glassworks.engine.Drawing? = null,
    ): KioskSettingsOverlay {
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val app = RuntimeEnvironment.getApplication()
        KioskPrefs(app).apply { urlSetting = "http://homeassistant.local:8123/lovelace/panel"; zoom = 1.25f; presenceRangeM = 1.8f; screenMode = "presence" }
        val radio = radioDefinition(app, FixedReadout(if (radioRunning) facts else null, running = radioRunning))
        val panes = listOf(
            MenuFixture.cardOnly("voice", "Voice", "Assist and timers"),
            MenuFixture.cardOnly("sendspin", "Music", "A Sendspin speaker"),
            dev.glassworks.notifications.NotificationsDefinition(
                PanePrefs(app).paneFile("notifications"), dev.glassworks.notifications.NotificationsHub(), { "aqara-s1-plus-a1b2c3" }, now = { 0L },
            ),
            radio,
        ) + MenuFixture.switchOnly(app) + extra
        o.show(MenuFixture.model(app, radio, deviceSettings, status = "screen on · presence near · voice=idle", panes = panes, panelIp = { panelIp }, volume = volume, dashboards = { dashboards }, drawing = drawing))
        Mockup.idle()
        return o
    }

    /**
     * Made up: a pane that can't run now for a reason found while it runs (the radio without its root helper), to
     * show how the menu says so. A pane the frame lacks the hardware for isn't shown at all (#23).
     */
    private val cantRun = object : dev.glassworks.pane.PaneDefinition {
        override val id = "example"
        override fun settings() = listOf(dev.glassworks.pane.SettingsSection(
            "example", "Example pane", listOf(dev.glassworks.pane.SettingsItem.Note { "An example pane's settings." }),
            master = dev.glassworks.pane.SettingsItem.Switch("Example pane", "", { false }) { _, d -> d(null) },
            unavailable = { "its helper isn't installed" },
        ))
    }

    /** The menu on the section [id], after [then]. */
    private fun shot(name: String, o: KioskSettingsOverlay, id: String, then: (KioskSettingsOverlay) -> Unit = {}) {
        o.previewSection(id)
        then(o)
        Mockup.idle()
        Mockup.layout(o)
        Mockup.save(name, o)
    }

    private fun bounds(o: KioskSettingsOverlay, v: android.view.View) = android.graphics.Rect().also { r ->
        v.getDrawingRect(r)
        o.offsetDescendantRectToMyCoords(v, r)
    }

    /**
     * #2825: a question (no text field) sits in the middle of the screen; a sheet with a text field sits 40 dp from
     * the top, clear of the keyboard. At [w] by [h] px; [name] also writes both as mock-ups when asked.
     */
    private fun sheetPlacement(w: Int, h: Int, name: String? = null) {
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val ask = menu(radioRunning = true, facts = coordinator)
        ask.previewSection("radio")
        ask.previewConfirm("radio")
        Mockup.idle()
        Mockup.layout(ask, w, h)
        val question = ask.previewSheet()!!
        val q = bounds(ask, question)
        val room = bounds(ask, question.parent as android.view.View)
        org.junit.Assert.assertTrue("a question in the middle: $q in $room", kotlin.math.abs(q.centerY() - room.centerY()) <= 2)
        org.junit.Assert.assertTrue("inside the screen: $q in $room", room.contains(q))
        if (name != null && Mockup.dir != null) Mockup.save("$name-question", ask, w, h)

        val edit = menu(radioRunning = true)
        edit.previewSection("dashboard")
        edit.previewEdit("Home Assistant")
        Mockup.idle()
        Mockup.layout(edit, w, h)
        val field = edit.previewSheet()!!
        val f = bounds(edit, field)
        org.junit.Assert.assertEquals("a text field's sheet near the top", bounds(edit, field.parent as android.view.View).top + Math.round(40 * dp), f.top)
        if (name != null && Mockup.dir != null) Mockup.save("$name-text-field", edit, w, h)
    }

    @Test
    fun questionsSitInTheMiddleAndTextFieldsNearTheTop() = sheetPlacement(Mockup.W, Mockup.H, "settings-14c-sheet-landscape")

    /** The NSPanel Pro 120's portrait screen: 750×1334 at 240 dpi, 500 dp wide. */
    @Test
    @Config(qualifiers = "w500dp-h889dp-port-hdpi")
    fun questionsSitInTheMiddleOnAPortraitPanel() = sheetPlacement(750, 1334, "settings-14d-sheet-portrait")

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun portraitFit() = actionsFit()

    @Test @Config(qualifiers = Mockup.LANDSCAPE)
    fun landscapeFit() = actionsFit()

    private fun actionsFit() {
        val o = menu(radioRunning = true, facts = coordinator, panelIp = "192.0.2.10")
        o.previewSection(CoreSettings.SOUND)
        Mockup.assertFits("sound", o)
        o.previewSection(CoreSettings.SECURITY)
        Mockup.assertFits("security", o)
        o.previewSection(CoreSettings.SECURITY)
        o.previewRestart()
        Mockup.assertFits("restart", o)
        o.previewSection("radio")
        o.previewConfirm("radio")
        Mockup.assertFits("radio-confirm", o)
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)

        shot("settings-01-dashboard", menu(radioRunning = true), "dashboard")
        // The Security page (#33): "Allow setup over the network" (#34) and the factory reset, as when Home Assistant has the panel.
        KioskPrefs(RuntimeEnvironment.getApplication()).haSeen = true
        shot("settings-01b-security", menu(radioRunning = true, panelIp = "192.0.2.10"), CoreSettings.SECURITY)
        // Allow was pressed: Close shows until the 30 minutes end.
        KioskPrefs(RuntimeEnvironment.getApplication()).armLanSetup()
        shot("settings-01c-security-setup-allowed", menu(radioRunning = true, panelIp = "192.0.2.10"), CoreSettings.SECURITY)
        KioskPrefs(RuntimeEnvironment.getApplication()).apply { closeLanSetup(); haSeen = false }
        shot("settings-02-radio", menu(radioRunning = true), "radio")
        shot("settings-03-screen", menu(radioRunning = true), "screen")
        // The master volume: everything the panel plays, at 60 %, then muted.
        shot("settings-03a-sound", menu(radioRunning = true), CoreSettings.SOUND)
        shot("settings-03a2-sound-muted", menu(radioRunning = true, volume = MenuFixture.volume(muted = true)), CoreSettings.SOUND)
        // #691: the Appearance page, Glassworks dark (the default), then Dusk light picked.
        shot("settings-03b-appearance", menu(radioRunning = true), CoreSettings.APPEARANCE)
        KioskPrefs(RuntimeEnvironment.getApplication()).overlayTheme = "dusk/light"
        shot("settings-03c-appearance-dusk-light", menu(radioRunning = true), CoreSettings.APPEARANCE)
        // Following Home Assistant's dark mode, with the dashboard dark: Dusk's dark orb is ringed.
        KioskPrefs(RuntimeEnvironment.getApplication()).apply { followHaDark = true; haDark = true }
        shot("settings-03d-appearance-follow-ha", menu(radioRunning = true), CoreSettings.APPEARANCE)
        KioskPrefs(RuntimeEnvironment.getApplication()).apply { followHaDark = false; haDark = null }
        // Home Assistant's own theme (its default colors, dark), picked: one orb with a half sun, half moon.
        KioskPrefs(RuntimeEnvironment.getApplication()).apply {
            haColors = dev.glassworks.theme.Themes.Palette(0xff03a9f4.toInt(), 0xffff9800.toInt(), 0xff111111.toInt())
            overlayTheme = dev.glassworks.theme.Themes.HA_PICK
        }
        shot("settings-03e-appearance-ha", menu(radioRunning = true), CoreSettings.APPEARANCE)
        KioskPrefs(RuntimeEnvironment.getApplication()).apply { haColors = null }
        KioskPrefs(RuntimeEnvironment.getApplication()).overlayTheme = "glassworks/dark"
        shot("settings-04-about", menu(radioRunning = true), "about")
        shot("settings-05-radio-service-not-running", menu(radioRunning = false), "radio")
        shot("settings-06-screen-no-device-settings", menu(radioRunning = true, deviceSettings = false), "screen")
        shot("settings-07-edit-a-value", menu(radioRunning = true), "dashboard") { it.previewEdit("Home Assistant") }
        shot("settings-08-restart-needed", menu(radioRunning = true), "dashboard") { it.previewRestart() }
        shot("settings-09-voice", menu(radioRunning = true), "voice")
        shot("settings-11-idle-picker", menu(radioRunning = true), "screen") { it.previewEdit("Idle timeout") }
        shot("settings-13-radio-on", menu(radioRunning = true, facts = coordinator), "radio")
        shot("settings-14-radio-off-asks", menu(radioRunning = true, facts = coordinator), "radio") { it.previewConfirm("radio") }
        shot("settings-15-pane-cant-run", menu(radioRunning = true, extra = listOf(cantRun)), "example")
        shot("settings-17-rail-panes-open", menu(radioRunning = true), "voice") // the Panes group open: six panes, Log and About below them (the rail scrolls)
        // #67: the panes that had no on/off: the switch at the top right, and #163's "no settings yet" page.
        shot("settings-18-wall-base", menu(radioRunning = true), "wall-base")
        shot("settings-19-time-zone", menu(radioRunning = true), "time-zone")
        shot("settings-20-diagnostics", menu(radioRunning = true), "diagnostics")
        // Notifications at their default, as on a panel that never touched the switch (on since 2026-11-20).
        shot("settings-21-notifications", menu(radioRunning = true), "notifications")
        KioskPrefs(RuntimeEnvironment.getApplication()).vitroEnabled = true
        shot("settings-22b-vitro-restart", menu(radioRunning = true), "dashboard") { it.previewRestart() }
        KioskPrefs(RuntimeEnvironment.getApplication()).vitroEnabled = false
        // The app turned Vitro off after it crashed twice at startup.
        KioskPrefs(RuntimeEnvironment.getApplication()).turnVitroOffAfterCrashes("ClassCastException in WeatherCardView.showMetric", 0L)
        shot("settings-22c-vitro-turned-off", menu(radioRunning = true), "dashboard")
        KioskPrefs(RuntimeEnvironment.getApplication()).run { vitroEnabled = true; vitroEnabled = false } // its record goes
        // Turned off after three crashes in Vitro, each within ten minutes of a start (a card's timer that throws).
        KioskPrefs(RuntimeEnvironment.getApplication()).turnVitroOffAfterLateCrashes("ClassCastException in WeatherCardView.showMetric", 0L)
        shot("settings-22c2-vitro-turned-off-late", menu(radioRunning = true), "dashboard")
        KioskPrefs(RuntimeEnvironment.getApplication()).run { vitroEnabled = true; vitroEnabled = false }
        KioskPrefs(RuntimeEnvironment.getApplication()).vitroEnabled = true
        shot("settings-22d-vitro-enabled", menu(radioRunning = true, drawing = VitroDrawingMockup.drawing), "dashboard")
        shot("settings-22d-vitro-drawing", menu(radioRunning = true, drawing = VitroDrawingMockup.drawing), CoreSettings.VITRO_DETAILS)
        shot("settings-22e-vitro-drawing-scrolled", menu(radioRunning = true, drawing = VitroDrawingMockup.drawing), CoreSettings.VITRO_DETAILS) { o ->
            Mockup.layout(o)
            o.previewScrollTo(Mockup.label(o, VitroDrawingMockup.drawing.views.last().name), alignBottom = true)
        }
        KioskPrefs(RuntimeEnvironment.getApplication()).vitroEnabled = false
        shot("settings-16-screen-scrolled", menu(radioRunning = true), "screen") { o ->
            Mockup.layout(o)
            o.previewScrollTo(Mockup.label(o, CoreSettings.AUTO_BRIGHTNESS_TITLE), alignBottom = true)
        }
    }

    /** Vitro details on a 480x480 square panel (NSPanel Pro), scrolled to "Each view" (#998). */
    @Test
    @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun vitroDrawingSquare() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        KioskPrefs(RuntimeEnvironment.getApplication()).vitroEnabled = true
        val o = menu(radioRunning = true, drawing = VitroDrawingMockup.drawing)
        o.previewSection(CoreSettings.VITRO_DETAILS)
        Mockup.idle()
        Mockup.layout(o, 480, 480)
        o.previewScrollTo(Mockup.label(o, VitroDrawingMockup.drawing.views.last().name), alignBottom = true)
        Mockup.save("settings-22f-vitro-drawing-square", o, 480, 480)
    }
}
