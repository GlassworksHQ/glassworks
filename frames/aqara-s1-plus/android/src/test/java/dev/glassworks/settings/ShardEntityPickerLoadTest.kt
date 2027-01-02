/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Application
import android.content.Context
import android.view.View
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.manage.ManageFixture
import dev.glassworks.shard.Setting
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shards.RunningShard
import dev.glassworks.shards.ShardCatalog
import dev.glassworks.shards.ShardEntityList
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardPane
import dev.glassworks.shards.ShardSecrets
import dev.glassworks.shards.ShardServices
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.file.Files
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * An entity picker whose first read of Home Assistant's entities is slow (#2491, Codacy on #2558): both surfaces say it's
 * reading, then show the list once it's there, with no step from the owner but the page being read again. The panel's
 * menu reads an open page again every couple of seconds (KioskSettingsOverlay.refresh); Manage builds a page for each
 * request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardEntityPickerLoadTest {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()
    private val queued = ArrayList<Runnable>()
    private val slow = ShardEntityList({ listOf("light.porch" to "Porch", "light.hallway" to "Hallway") }, inBackground = { queued += it })

    private val pane by lazy {
        val id = "nightlight"
        val prefs = app.getSharedPreferences(ShardHost.prefsName(id), Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val secrets = ShardSecrets(id, app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE),
            dev.glassworks.secrets.SecretStore(javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().let { k -> { k } }))
        val shard = object : Shard {
            override fun start(context: ShardContext) {
                context.settings.show(listOf(Setting.EntityPicker("lights", "Lights", "", listOf("light"), multiple = true)))
            }
            override fun stop() {}
            override fun entities() = emptyList<dev.glassworks.esphome.ApiEntity>()
        }
        val identity = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
        ShardPane(
            RunningShard(id, shard, javaClass.classLoader!!, null, "Night light", emptyList()),
            ShardCatalog(id, mapOf("en" to emptyMap())), prefs, Files.createTempDirectory("picker").toFile(), secrets,
            ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {}, entities = slow),
        ).also { it.start(); shadowOf(android.os.Looper.getMainLooper()).idle() }
    }

    // A started pane listens for the language and the microphone: stopped, so nothing of it outlives the test.
    @After fun stop() = pane.stop()

    @Test fun `the shard showing a picker starts the read before any page opens`() {
        pane.section()
        assertEquals(1, queued.size)
    }

    @Test fun `on the panel, the open page gets the list once it's read`() {
        val menu = KioskSettingsOverlay(app)
        fun model() = KioskSettingsOverlay.Model(listOf(pane.section()!!), "1.2.0")
        fun shown(text: String) = ArrayList<View>().also { menu.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT) }.isNotEmpty()
        menu.reload = ::model
        menu.show(model())
        menu.previewSection(pane.section()!!.id)
        assertTrue(shown("Reading Home Assistant's entities…"))
        assertFalse(shown("Add an entity"))
        queued.toList().forEach { it.run() }
        menu.refresh()
        assertTrue("the add row appears with the page open", shown("Add an entity"))
        assertFalse(shown("Reading Home Assistant's entities…"))
    }

    @Test fun `on Manage, the next load of the page has the list`() {
        val f = ManageFixture()
        f.statusFn = { f.status.copy(sections = f.status.sections + pane.section()!!) }
        val b = f.Browser().also { it.signInWithHa() }
        val first = String(b.get("/${pane.section()!!.id}").body)
        assertTrue(first.contains("Reading Home Assistant&#39;s entities…") || first.contains("Reading Home Assistant's entities…"))
        queued.toList().forEach { it.run() }
        val next = String(b.get("/${pane.section()!!.id}").body)
        assertTrue(next.contains("Add an entity"))
        assertFalse(next.contains("Reading Home Assistant"))
    }
}
