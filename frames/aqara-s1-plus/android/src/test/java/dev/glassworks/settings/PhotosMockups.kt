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
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardServices
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Mockup
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import dev.glassworks.ui.LightInPlace

/**
 * The Photos shard's settings (#940) as the panel and Manage draw them, for each source: Home Assistant, no photos, and Immich
 * before a connection, connected with its albums, over plain HTTP, and with a refused key. The rows are those of the
 * shard's `photoSettings` (shards/photos, pinned there by PhotoSettingsTest), built here from the shard's own words
 * files, and drawn through Core's real ShardPane. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*PhotosMockups*' -Ps1MockupDir=<dir> [-Ps1MockupLang=de]
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotosMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    @get:Rule val data = TemporaryFolder()
    private val suffix get() = Mockup.lang ?: "en"

    @Before fun font() = Mockup.interFromSources()

    /** The states the screenshots show. */
    private enum class State { HA, NONE, IMMICH_NOT_SET, IMMICH_CONNECTED, IMMICH_PLAIN_HTTP, IMMICH_BAD_KEY }

    /** The shard's rows for [state], as its photoSettings makes them. */
    private fun rows(w: dev.glassworks.shard.Words, state: State): List<Setting> {
        val rows = ArrayList<Setting>()
        val immich = state != State.HA && state != State.NONE
        rows += Setting.Choice("source", w("photos.source"), "", listOf(Setting.Option("ha", w("photos.ha")), Setting.Option("immich", w("photos.immich")), Setting.Option("none", w("photos.none"))), "ha", SettingEntity.NONE)
        val night = listOf(Setting.Switch("night", w("photos.night"), w("photos.nightHint"), false, SettingEntity.NONE),
            Setting.Switch("night_auto", w("photos.nightAuto"), w("photos.nightAutoHint"), false, SettingEntity.NONE))
        if (state == State.NONE) return rows + Setting.Note(w("photos.noneHint")) + night
        if (immich) {
            rows += Setting.Text("immich_url", w("photos.immichUrl"), w("photos.immichUrlHint"), "", SettingEntity.NONE)
            rows += Setting.Password("immich_key", w("photos.immichKey"))
            rows += Setting.Note(w("photos.immichKeyHint", "permissions" to "album.read, asset.read, asset.view"))
            when (state) {
                State.IMMICH_NOT_SET -> rows += Setting.Note(w("photos.connectFirst"))
                State.IMMICH_BAD_KEY -> rows += Setting.Note(w("photos.errKey"))
                else -> {
                    rows += Setting.Note(w("photos.connected", "version" to "3.4.2"))
                    if (state == State.IMMICH_PLAIN_HTTP) rows += Setting.Note(w("photos.plainHttp"))
                    rows += Setting.Choice("immich_album", w("photos.album"), "", listOf(Setting.Option("", w("photos.chooseAlbum")),
                        Setting.Option("9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", "Coast 2026"), Setting.Option("1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d", "Family")), "", SettingEntity.NONE)
                }
            }
        } else {
            rows += Setting.Text("folder", w("photos.folder"), "", "", SettingEntity.NONE)
            rows += Setting.Note(w("photos.hint"))
        }
        rows += Setting.Number("interval", w("photos.interval"), "", 10f, 600f, 10f, "s", 60f, SettingEntity.NONE)
        if (state != State.HA) rows += Setting.Switch("videos", w("photos.videos"), w("photos.videosHint"), false, SettingEntity.NONE)
        rows += Setting.Switch("clock", w("photos.clock"), "", true, SettingEntity.NONE)
        rows += night
        return rows
    }

    /** Core's ShardPane for Photos, with its real words, showing [state]'s rows; its prefs and secrets set to match. */
    private fun withSection(state: State, show: (SettingsSection) -> Unit) {
        val id = "photos"
        val prefs = app.getSharedPreferences(ShardHost.prefsName(id), Context.MODE_PRIVATE)
        prefs.edit().clear().putString("source", when (state) { State.HA -> "ha"; State.NONE -> "none"; else -> "immich" }).apply {
            when (state) {
                State.HA -> putString("folder", "Trips")
                State.NONE, State.IMMICH_NOT_SET -> {}
                State.IMMICH_PLAIN_HTTP -> putString("immich_url", "http://immich.local:2283").putString("immich_album", "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f")
                else -> putString("immich_url", "https://photos.example.com").putString("immich_album", "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f")
            }
        }.commit()
        val sealedKey = state != State.HA && state != State.NONE && state != State.IMMICH_NOT_SET
        val secrets = ShardSecrets(id, app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE), dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } }))
        if (sealedKey) secrets.put("immich_key", "made-up-key") else secrets.removed("immich_key")
        val shard = object : Shard {
            override fun start(context: ShardContext) { context.settings.show(rows(context.words, state)) }
            override fun stop() {}
            override fun entities() = emptyList<dev.glassworks.esphome.ApiEntity>()
        }
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "mockup", "Example", "Test", 0)
        val pane = ShardPane(
            RunningShard(id, shard, javaClass.classLoader!!, null, "Photos", listOf("network")),
            ShardCatalog.load(id, RepoFiles.file("shards/photos/src/main/shard/words")),
            prefs, data.newFolder(), secrets,
            ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}),
        )
        try {
            pane.start()
            Mockup.idle()
            show(pane.section()!!)
        } finally {
            pane.stop()
        }
    }

    @Test fun panel() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val hardware = ScreenHardware.of(AqaraS1Plus(), emptyList(), app)
        for (state in State.entries) withSection(state) { photos ->
            val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
            val core = CoreSettings(KioskPrefs(app), "1.2.0", status = { "" }, deviceSettings = null,
                licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, hardware = hardware)
            o.show(KioskSettingsOverlay.Model(settingsOrder(core.sections(), emptyList()) + photos, "1.2.0", emptySet()))
            o.previewSection(photos.id)
            Mockup.idle()
            Mockup.save("photos-panel-${state.name.lowercase()}-$suffix", o, h = 1100)
        }
    }

    @Test fun manage() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        val out = File(Mockup.dir!!, "manage").apply { mkdirs() }
        for (state in State.entries) withSection(state) { photos ->
            val f = ManageFixture()
            f.statusFn = { f.status.copy(sections = f.status.sections + photos) }
            val b = f.Browser().also { it.signInWithHa() }
            File(out, "photos-${state.name.lowercase()}-$suffix.html").writeBytes(b.get("/${photos.id}").body)
        }
    }
}
