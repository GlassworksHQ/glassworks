/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.platform.AppBuild
import dev.glassworks.shard.ShardSdk
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardSigningKey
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
        // InstalledShards makes it on first use, for the device and the Shards pages alike.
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

    @Test fun onlyShardsPausedForAnUnknownEndComeBackOnceEvenWhenAllAreOff() {
        val ids = setOf("unknown", "manual", "java", "native", "anr")
        app.getSharedPreferences(ShardHost.STATE, 0).edit().putStringSet("installed", ids).commit()
        val reasons = app.getSharedPreferences(ShardHost.SENTINEL, 0)
        reasons.edit().putString("paused", "start").putString("off.unknown", "start")
            .putString("off.java", "crash").putString("off.native", "native_crash").putString("off.anr", "anr").commit()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        try {
            fun start(): ShardHost = ShardHost(app, AppBuild("1.3.0", 10300, debug = false)).also { it.panes(services) }
            val host = start()
            assertEquals(setOf("unknown"), host.store.enabledIds())
            assertEquals(null, host.offBecause("unknown"))
            assertEquals("crash", host.offBecause("java"))
            assertEquals(null, host.paused)
            // If the shard really did crash twice, the next pause must stick.
            host.turnOff("unknown")
            reasons.edit().putString("off.unknown", "start").commit()
            assertEquals(emptySet<String>(), start().store.enabledIds())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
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

    @Test fun `a shard for a newer SDK, there since before a downgrade, isn't loaded`() {
        fun start(apiVersion: Int): Set<String> {
            val dir = File(app.filesDir, "${ShardHost.ROOT}/hello/1.0.0-x").apply { mkdirs() }
            File(dir, ShardPackage.MANIFEST).writeText(
                ShardManifest("hello", "Hello", "1.0.0", "Example", "com.example.Hello", apiVersion, 26, emptyList(), emptyList()).toJson(),
            )
            app.getSharedPreferences(ShardHost.STATE, 0).edit().putStringSet("installed", setOf("hello")).putString("hello.current", "1.0.0-x")
                .putBoolean("hello.enabled", true).putString("hello.key", ShardSigningKey.generate().publicKey.toString()).commit()
            val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false))
            assertEquals("it has no code to load", emptyList<ShardPane>(), host.panes(services))
            assertEquals("still on, for when Glassworks is updated", setOf("hello"), host.store.enabledIds())
            return host.loaded
        }
        val crashes = Thread.getDefaultUncaughtExceptionHandler()
        try {
            assertEquals("this SDK's is tried", setOf("hello"), start(ShardSdk.API_VERSION))
            assertEquals(emptySet<String>(), start(ShardSdk.API_VERSION + 1))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(crashes)
        }
    }

    @Test fun `a shard that's installed but off still loads nothing`() {
        var loaders = 0
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) { loaders++; error("no loader") }
        app.getSharedPreferences(ShardHost.STATE, 0).edit().putStringSet("installed", setOf("hello")).putString("hello.current", "1.0.0-x").commit()
        assertEquals(emptyList<ShardPane>(), host.panes(services))
        assertEquals(0, loaders)
    }
}
