/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** A panel with no shard on pays nothing: one preferences read, no class loading, no thread, no other file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardHostTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val identity = DeviceIdentity(
        name = "panel", friendlyName = "Panel", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )
    private val services = ShardServices(app, { identity }, {}, {}, { _, _ -> }, {}, {})

    @Test fun `no shard on costs one preferences read and nothing else`() {
        var loaders = 0
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) { loaders++; error("no loader without a shard on") }
        val threads = Thread.getAllStackTraces().keys.map { it.name }.toSet()
        assertEquals(emptyList<ShardPane>(), host.panes(services))
        assertEquals("no loader, so no shard code loads", 0, loaders)
        assertFalse("no shard folder made", File(app.filesDir, ShardHost.ROOT).exists())
        val newThreads = Thread.getAllStackTraces().keys.map { it.name }.toSet() - threads
        assertEquals("no thread started", emptySet<String>(), newThreads.filter { "shard" in it.lowercase() }.toSet())
    }

    @Test fun `the runtime's host costs nothing to make, and one preferences file to ask at start`() {
        // The runtime makes it on first use (GlassworksRuntime.shardHost), for the device and the Shards pages alike.
        val opened = ArrayList<String>()
        val counting = object : android.content.ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                opened += name
                return super.getSharedPreferences(name, mode)
            }
        }
        val host = ShardHost(counting, AppBuild("1.2.0", 10200, debug = false)) { error("no loader without a shard on") }
        assertEquals("making it reads nothing", emptyList<String>(), opened)
        assertEquals(emptyList<ShardPane>(), host.panes(services))
        assertEquals("one preferences file, the store's, and not the sentinel's", listOf(ShardHost.STATE), opened)
    }

    @Test fun `removal clears settings and secrets and only deselects the removed screensaver`() {
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false))
        val prefs = dev.glassworks.KioskPrefs(app)
        prefs.screensaver = "photos"
        val files = listOf(ShardHost.prefsName("photos"), ShardHost.secretsName("photos"))
            .map { app.getSharedPreferences(it, 0) }
        files.forEach { it.edit().putBoolean("marker", true).commit() }
        host.store.remove("hello")
        assertEquals("photos", prefs.screensaver)
        files.forEach { assertEquals(true, it.getBoolean("marker", false)) }
        host.store.remove("photos")
        assertEquals("", prefs.screensaver)
        files.forEach { assertFalse(it.contains("marker")) }
    }

    @Test fun `a shard that's installed but off still loads nothing`() {
        var loaders = 0
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) { loaders++; error("no loader") }
        app.getSharedPreferences(ShardHost.STATE, 0).edit().putStringSet("installed", setOf("hello")).putString("hello.current", "1.0.0-x").commit()
        assertEquals(emptyList<ShardPane>(), host.panes(services))
        assertEquals(0, loaders)
    }
}
