/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.manage.ManageFixture
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.settingsOrder
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shards.RunningShard
import dev.glassworks.shards.ShardCatalog
import dev.glassworks.shards.ShardEntityList
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardServices
import dev.glassworks.ui.Mockup
import org.json.JSONArray
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The richer shard settings (#2491) as the panel and Manage draw them: a made-up Night light shard with an entity
 * list, one entity, a switch that shows two times of day, a color, a text list and a button that reports how it went,
 * drawn through Core's real ShardPane with a few made-up Home Assistant entities. Illustrative words. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ShardSettingsMockups*' -Ps1MockupDir=<dir> [-Ps1MockupLang=de]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShardSettingsMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val suffix get() = Mockup.lang ?: "en"

    @Before fun font() = Mockup.interFromSources()

    /** The panes [section] started, stopped after each test so their listeners don't outlive it. */
    private val started = ArrayList<ShardPane>()

    @org.junit.After fun stop() = started.forEach { it.stop() }

    private val rows = listOf(
        Setting.EntityPicker("lights", "Lights", "The lights it turns on", listOf("light"), multiple = true),
        Setting.EntityPicker("motion", "Motion sensor", "Turns the lights on when it sees someone", listOf("binary_sensor"), multiple = false),
        Setting.Switch("night_only", "Only at night", "", true, SettingEntity.NONE),
        Setting.ShownWhen("night_only", listOf("true"), listOf(
            Setting.TimeOfDay("from", "From", "", 22 * 60),
            Setting.TimeOfDay("until", "Until", "", 6 * 60 + 30),
        )),
        Setting.Color("color", "Color", "The lights' color while it's on", 0xFFB060),
        Setting.TextList("greetings", "Greetings", "Said on the panel when it turns on", listOf("Welcome home"), maxItems = 5),
        Setting.Button("test", "Try it", "Turns the lights on for 10 seconds", "Try"),
    )

    private fun section(rows: List<Setting> = this.rows): SettingsSection {
        val id = "nightlight"
        val prefs = app.getSharedPreferences(ShardHost.prefsName(id), Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("lights", JSONArray(listOf("light.hallway", "light.porch")).toString())
            .putString("motion", "binary_sensor.hallway_motion")
            .putString("greetings", JSONArray(listOf("Welcome home", "Mind the step")).toString())
            .commit()
        val secrets = ShardSecrets(id, app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE),
            dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } }))
        lateinit var context: ShardContext
        val shard = object : Shard {
            override fun start(context: ShardContext) { context.settings.show(rows) }
            override fun stop() {}
            override fun entities() = emptyList<dev.glassworks.esphome.ApiEntity>()
        }.let { s -> object : Shard by s { override fun start(c: ShardContext) { context = c; s.start(c) } } }
        val entities = ShardEntityList({
            listOf("light.hallway" to "Hallway", "light.porch" to "Porch", "light.kitchen" to "Kitchen",
                "binary_sensor.hallway_motion" to "Hallway motion", "binary_sensor.porch_motion" to "Porch motion")
        }, inBackground = { it.run() })
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "mockup", "Example", "Test", 0)
        val pane = ShardPane(
            RunningShard(id, shard, javaClass.classLoader!!, null, "Night light", listOf("network")),
            ShardCatalog(id, mapOf("en" to emptyMap())),
            prefs, Files.createTempDirectory("nightlight-mockup").toFile(), secrets,
            ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, entities = entities),
        )
        pane.start()
        Mockup.idle()
        context.settings.finished("test", "Both lights answered", ok = true)
        return pane.section()!!.also { started += pane }
    }

    @Test fun panel() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val hardware = ScreenHardware.of(AqaraS1Plus(), emptyList(), app)
        val nightlight = section()
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val core = CoreSettings(KioskPrefs(app), "1.2.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = hardware)
        o.show(KioskSettingsOverlay.Model(settingsOrder(core.sections(), emptyList()) + nightlight, "1.2.0", emptySet()))
        o.previewSection(nightlight.id)
        Mockup.idle()
        Mockup.save("shard-settings-panel-$suffix", o, h = 2100)
    }

    /** A port, as the MCP Server shard has one: its row, and the sheet a tap opens where it's typed. */
    private fun port(name: String, w: Int, h: Int) {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val shard = section(listOf(Setting.Number("port", "Port", "", 1024f, 65535f, 1f, "", 8100f, SettingEntity.NONE)))
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        val core = CoreSettings(KioskPrefs(app), "1.3.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = ScreenHardware.of(AqaraS1Plus(), emptyList(), app))
        o.show(KioskSettingsOverlay.Model(settingsOrder(core.sections(), emptyList()) + shard, "1.3.0", emptySet()))
        o.previewSection(shard.id)
        Mockup.idle()
        Mockup.save("port-$name", o, w, h)
        generateSequence(Mockup.label(o, "Port") as android.view.View) { it.parent as? android.view.View }.firstOrNull { it.hasOnClickListeners() }?.performClick()
        Mockup.idle()
        Mockup.save("port-$name-open", o, w, h)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun portSquare() = port("square", 480, 480)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun portTablet() = port("tablet", 1280, 800)

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        val nightlight = section()
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = f.status.sections + nightlight) }
        val b = f.Browser().also { it.signInWithHa() }
        File(out, "shard-settings-$suffix.html").writeBytes(b.get("/${nightlight.id}").body)
    }
}
