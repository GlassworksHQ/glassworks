/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import dev.glassworks.platform.AppBuild
import dev.glassworks.secrets.SecretStore
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardSigningKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** A shard's secrets: sealed in their own file, bound to their shard and key, failing closed, gone with the shard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardSecretsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val warnings = ArrayList<String>()
    private fun raw(id: String) = app.getSharedPreferences(ShardHost.secretsName(id), Context.MODE_PRIVATE)
    private fun secrets(id: String = "intercom", sealer: SecretStore = SecretStore { key }) = ShardSecrets(id, raw(id), sealer) { warnings += it }

    /** Everything stored for shard [id], the preferences file as it is on disk. */
    private fun onDisk(id: String): String {
        val f = File(File(app.applicationInfo.dataDir, "shared_prefs"), "${ShardHost.secretsName(id)}.xml")
        return if (f.exists()) f.readText() else ""
    }

    @Test fun `a secret is sealed in its own file and reads back`() {
        val s = secrets()
        assertTrue(s.put("account", "door-pass-1"))
        assertEquals("door-pass-1", s.get("account"))
        assertTrue(s.has("account"))
        val stored = raw("intercom").getString("account", null)!!
        assertTrue(SecretStore.isSealed(stored))
        assertFalse(stored.contains("door-pass-1"))
        assertFalse("never in the clear on disk", onDisk("intercom").contains("door-pass-1"))
        assertFalse("never in the shard's settings", app.getSharedPreferences(ShardHost.prefsName("intercom"), 0).all.values.any { "door-pass-1" in it.toString() })
    }

    @Test fun `a sealed value copied to another key or another shard doesn't open`() {
        val s = secrets()
        s.put("account", "door-pass-1")
        val sealed = raw("intercom").getString("account", null)!!
        raw("intercom").edit().putString("other", sealed).commit()
        assertNull(s.get("other"))
        raw("hello").edit().putString("account", sealed).commit()
        assertNull(secrets("hello").get("account"))
        // Lost values are removed, and the warning names the key, never the value.
        assertFalse(raw("intercom").contains("other"))
        assertTrue(warnings.isNotEmpty())
        assertFalse(warnings.any { "door-pass-1" in it })
    }

    @Test fun `with the key store out, nothing is stored and the old value stays`() {
        var reachable = true
        val s = secrets(sealer = SecretStore({ if (reachable) key else null }, { if (reachable) key else null }))
        assertTrue(s.put("account", "first"))
        reachable = false
        assertFalse(s.put("account", "second"))
        assertNull("can't be opened now", s.get("account"))
        reachable = true
        assertEquals("first", s.get("account"))
        assertFalse(onDisk("intercom").contains("second"))
    }

    @Test fun `a shard's secrets file is never another shard's settings file`() {
        // Shard ids are lowercase letters and digits only (ShardManifest): no id can make one name the other.
        for (id in listOf("intercom", "secrets", "secretsintercom", "intercomsecrets")) {
            for (other in listOf("intercom", "secrets", "secretsintercom", "intercomsecrets")) {
                assertFalse("$id / $other", ShardHost.secretsName(id) == ShardHost.prefsName(other))
            }
        }
    }

    @Test fun `a value that no longer opens reads as not set`() {
        val s = secrets()
        s.put("account", "door-pass-1")
        raw("intercom").edit().putString("account", raw("intercom").getString("account", null)!!.dropLast(4) + "AAAA").commit()
        assertFalse(s.has("account"))
        assertFalse(raw("intercom").contains("account"))
    }

    @Test fun `remove leaves nothing behind`() {
        val s = secrets()
        s.put("account", "door-pass-1")
        s.remove("account")
        assertNull(s.get("account"))
        assertFalse(s.has("account"))
        assertEquals(emptyMap<String, Any?>(), raw("intercom").all)
        s.remove("account") // removing one that isn't there does nothing
    }

    @Test fun `removing the shard deletes its secrets file, and a fresh install starts with none`() {
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = false))
        val work = Files.createTempDirectory("shard-secrets").toFile()
        fun gwp(version: String, signer: ShardSigningKey): File {
            val src = File(work, "src-$version").apply { mkdirs() }
            fun file(path: String, text: String) = File(src, path).apply { parentFile.mkdirs(); writeText(text) }
            val files = linkedMapOf(
                "classes.dex" to file("classes.dex", "dex\n035\u0000 intercom $version"),
                "icon.svg" to file("icon.svg", "<svg/>"),
                "words/en.json" to file("words/en.json", """{ "intercom.title": "Intercom" }"""),
            )
            val m = ShardManifest("intercom", "Intercom", version, "Example", "com.example.Intercom", 1, "1.2.0", 26, emptyList(), emptyList())
            return File(work, "intercom-$version.gwp").also { ShardPackageWriter.write(it, m, files, signer) }
        }
        host.store.install(gwp("1.0.0", ShardSigningKey.generate()).inputStream())
        assertTrue(secrets().put("account", "door-pass-1"))
        app.getSharedPreferences(ShardHost.prefsName("intercom"), 0).edit().putString("account", "door").commit()
        host.store.remove("intercom")
        assertEquals(emptyMap<String, Any?>(), raw("intercom").all)
        assertEquals("", onDisk("intercom"))
        assertEquals(emptyMap<String, Any?>(), app.getSharedPreferences(ShardHost.prefsName("intercom"), 0).all)

        // Secrets a panel kept from before (state lost, a reinstall under another key) don't reach a new install.
        assertTrue(secrets().put("account", "left-behind"))
        host.store.install(gwp("2.0.0", ShardSigningKey.generate()).inputStream())
        assertNull(secrets().get("account"))
        assertEquals(emptyMap<String, Any?>(), raw("intercom").all)
    }
}
