package dev.glassworks.settings

import android.app.Application
import android.view.ViewGroup
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.PanelActions
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.Tile
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The menu's states a fixture of its own shows best, on the S1, a square panel, a tablet and a phone: new in the house, offline, a
 * typed value, an entity list. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SettingsHuntMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsHuntMockups(private val size: String, private val qualifiers: String, private val w: Int, private val h: Int) {
    @get:Rule val light = LightInPlace()
    companion object {
        @JvmStatic @Parameters(name = "{0}") fun sizes(): List<Array<Any>> = listOf(
            arrayOf("s1", "w960dp-h480dp-land-hdpi", 1440, 720), arrayOf("square", "w480dp-h480dp-mdpi", 480, 480),
            arrayOf("tablet", "w1280dp-h800dp-land-mdpi", 1280, 800), arrayOf("phone", "w360dp-h780dp-port-xhdpi", 720, 1560),
        )
    }

    private object Nothing : PanelActions {
        override fun reloadDashboard(): String? = null
        override fun restartApp(): String? = null
        override val canReboot = false
        override fun reboot(): String? = null
        override fun checkForUpdates(): String? = null
    }

    @Before fun theScreen() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        RuntimeEnvironment.setQualifiers(qualifiers)
        Mockup.interFromSources()
    }

    private fun open(connected: Boolean = false, seen: Boolean = false, skipped: Boolean = false, model: (android.content.Context) -> KioskSettingsOverlay.Model): KioskSettingsOverlay {
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a)
        o.onAdd = {}
        o.overview = KioskSettingsOverlay.Overview({
            PanelStatus("Glassworks Panel", "S1 Plus", "1.3", 11_000_000L, null, listOf(
                AppManage.haTile("http://homeassistant.local:8123", connected, seen, signInMissing = false, skipped = skipped),
                Tile("Wi-Fi", "Example Wi-Fi", "−52 dBm · 192.0.2.40", Tile.Tone.OK), AppManage.engineTile("Vitro 0.0.1 (experimental)"),
                Tile("Memory", "1.1 of 2 GB", "Free 0.9 GB", null),
            ), emptyList(), emptyList(), emptyList())
        }, Nothing)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        o.show(model(a))
        Mockup.idle()
        return o
    }

    private fun menu(wifi: List<SettingsItem> = emptyList()) = open { a ->
        KioskPrefs(a).apply { screenMode = "presence"; haSeen = false }
        MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)), wifi = wifi, panelIp = { "192.0.2.10" })
    }

    private fun shot(name: String, o: KioskSettingsOverlay) { Mockup.idle(); Mockup.save("hunt-$size-$name", o, w, h) }

    @Test fun aNewPanel() {
        val o = menu()
        shot("list", o)
        o.previewSection("overview"); shot("overview", o)
        o.previewSection("security"); shot("security", o)
        o.previewSection("screen"); shot("screen", o)
    }

    /** The Overview as Home Assistant has the panel: not added, skipped in setup, and added. */
    @Test fun inHomeAssistant() {
        for ((name, home) in listOf("not-added" to Triple(false, false, false), "skipped" to Triple(false, false, true), "added" to Triple(true, true, false))) {
            val (connected, seen, skipped) = home
            val o = open(connected, seen, skipped) { a -> MenuFixture.model(a, radioDefinition(a, FixedReadout(null, running = true)), panelIp = { "192.0.2.10" }) }
            shot("overview-$name-list", o)
            o.previewSection("overview"); shot("overview-$name", o)
        }
    }

    @Test fun offline() {
        val o = menu(listOfNotNull(
            SettingsItem.Action("Set up Wi-Fi", { "Open Wi-Fi setup to connect this panel to a network." }, "Open") { d -> d(null) },
        ).let { WifiSettings.withSignal(it, { false }, { false }) { null } })
        o.previewSection("network"); shot("offline", o)
    }

    @Test fun typed() {
        val o = menu()
        o.previewSection("dashboard"); shot("dashboard", o)
        o.previewEdit("Zoom"); shot("zoom", o)
        o.back()
        o.previewEdit("Trusted HTTP addresses", "<camera>"); Mockup.label(o.previewSheet()!!, "Save").performClick(); shot("hosts", o)
    }

    @Test fun entities() {
        val o = open {
            KioskSettingsOverlay.Model(listOf(SettingsSection("test", "Example shard", listOf(SettingsItem.Choice("Lamp", { "light.hall" },
                { listOf("" to "None", "light.hall" to "Ceiling light", "light.kitchen" to "Ceiling light", "light.desk" to "Desk lamp") }, group = { it.substringBefore('.') }) { _, d -> d(null) }))), "1.3")
        }
        o.previewSection("test"); o.previewEdit("Lamp"); shot("entities", o)
    }

    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(1.3f)
        val o = menu()
        o.previewSection("overview"); shot("overview-large", o)
    }
}
