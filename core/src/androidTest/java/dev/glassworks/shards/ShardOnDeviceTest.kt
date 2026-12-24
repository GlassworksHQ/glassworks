/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.esphome.ApiServer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.platform.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket

/**
 * The hello shard on a real Android, end to end (#940, step 3): installed through the store, loaded by its own
 * DexClassLoader under the filtering parent, started, its entity listed by an ESPHome client as Home Assistant would
 * list it, and its greeting drawn when the entity is pressed. The package is the SDK 0.1.0 preview fixture.
 * CI runs it at API 26, 29 and 34 (core-emulators.yml); shards are Android 8+.
 */
@RunWith(AndroidJUnit4::class)
class ShardOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val identity = DeviceIdentity(
        name = "shard-test", friendlyName = "Shard test", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )

    @Test fun helloShardLoadsRunsAndShowsItsEntity() {
        assumeTrue("shards run on Android 8 and later", Platform.apiLevel >= 26)
        val host = ShardHost(app, AppBuild("1.2.0", 10200, debug = true))
        val store = host.store
        store.remove("hello")
        try {
            val installed = instrumentation.context.assets.open(FIXTURE).use { store.install(it) }
            assertEquals("1.0.0", installed.manifest.version)
            store.setEnabled("hello", true)

            var rebuilds = 0
            val services = ShardServices(app, { identity }, {}, { rebuilds++ }, { _, _ -> }, {}, {})
            lateinit var layer: FrameLayout
            instrumentation.runOnMainSync {
                Language.setProfile("en")
                layer = FrameLayout(app)
                services.overlays.attach(layer, { false }, {})
            }
            val panes = host.panes(services)
            assertEquals("the hello shard loads", 1, panes.size)
            val pane = panes.single()
            // Its code is its own: a class loader of its own, whose parent shows it only the SDK.
            assertTrue(pane.classLoader is dalvik.system.DexClassLoader)
            assertTrue(pane.classLoader.parent is ShardParentLoader)

            pane.start()
            val entities = pane.entities()
            assertTrue(entities.map { it.objectId }.toString(), entities.any { it.objectId == "shard_hello_wave" })

            val server = ApiServer(0, { identity }, entities, null, InetAddress.getLoopbackAddress())
            server.start()
            try {
                Client(server.localPort).use { client ->
                    // Home Assistant's view: the device lists the shard's button.
                    client.send(Msg.LIST_ENTITIES_REQUEST)
                    val listed = ArrayList<Pair<Int, ProtoMessage>>()
                    while (true) {
                        val (type, msg) = client.read()
                        if (type == Msg.LIST_ENTITIES_DONE) break
                        listed += type to msg
                    }
                    val button = listed.single { (type, m) -> type == Msg.LIST_ENTITIES_BUTTON && m.string(1) == "shard_hello_wave" }.second
                    // Edit the real setting, then press Wave over the wire. No log or stub can stand in for the view.
                    val section = requireNotNull(pane.section())
                    val greeting = SettingsChange.find(section, "greeting") as SettingsItem.Text
                    assertEquals("Greeting", greeting.title)
                    assertTrue(entities.any { it.objectId == "shard_hello_greeting" && it.disabledByDefault })
                    greeting.save("Welcome") { assertEquals(null, it) }
                    client.send(Msg.BUTTON_COMMAND, ProtoWriter().fixed32(1, button.fixed32(2), true))
                    assertTrue("the shard's greeting appears", waitForText(layer, "Welcome"))
                    instrumentation.runOnMainSync {
                        assertTrue("Core labels the overlay", contains(layer, "Hello"))
                        Language.setProfile("de")
                        val translated = SettingsChange.find(requireNotNull(pane.section()), "greeting") as SettingsItem.Text
                        assertEquals("Gruß", translated.title)
                        assertEquals("Welcome", translated.value())
                    }
                }
            } finally {
                server.stop()
                pane.stop()
                instrumentation.runOnMainSync { assertEquals(0, layer.childCount) }
            }
        } finally {
            Language.reset()
            store.remove("hello")
        }
    }

    private fun contains(view: View, text: String): Boolean = when (view) {
        is TextView -> view.text.toString() == text
        is ViewGroup -> (0 until view.childCount).any { contains(view.getChildAt(it), text) }
        else -> false
    }

    private fun waitForText(layer: ViewGroup, text: String): Boolean {
        repeat(50) {
            var visible = false
            instrumentation.runOnMainSync { visible = contains(layer, text) }
            if (visible) return true
            Thread.sleep(100)
        }
        return false
    }

    /** A plaintext ESPHome client, standing in for Home Assistant. */
    private class Client(port: Int) : AutoCloseable {
        // Plaintext on purpose: ESPHome's unencrypted protocol, to a test server that listens on loopback only.
        private val socket = Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 10_000 } // nosemgrep
        private val out = socket.getOutputStream()
        private val inp = DataInputStream(socket.getInputStream())

        init {
            send(Msg.HELLO_REQUEST, ProtoWriter().string(1, "shard-test").uint32(2, 1).uint32(3, 10))
            while (read().first != Msg.HELLO_RESPONSE) Unit
        }

        fun send(type: Int, w: ProtoWriter = ProtoWriter()) {
            val p = w.toByteArray()
            val o = ByteArrayOutputStream()
            o.write(0); varint(o, p.size); varint(o, type); o.write(p)
            out.write(o.toByteArray()); out.flush()
        }

        fun read(): Pair<Int, ProtoMessage> {
            check(inp.read() == 0) { "not plaintext" }
            val len = readVarint()
            val type = readVarint()
            return type to ProtoMessage(ByteArray(len).also { inp.readFully(it) })
        }

        private fun varint(o: ByteArrayOutputStream, v: Int) {
            var x = v
            while (x >= 0x80) { o.write((x and 0x7F) or 0x80); x = x ushr 7 }
            o.write(x)
        }

        private fun readVarint(): Int {
            var v = 0
            var shift = 0
            while (true) {
                val b = inp.readUnsignedByte()
                v = v or ((b and 0x7F) shl shift)
                if (b < 0x80) return v
                shift += 7
            }
        }

        override fun close() = socket.close()
    }

    private companion object {
        const val FIXTURE = "hello-1.0.0-sdk-0.1.0.gwp"
    }
}
