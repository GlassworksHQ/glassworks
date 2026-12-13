/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.view.View
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.MediaPhotos
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.ScreensaverHost
import dev.glassworks.shard.SecretStore
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The shard over fakes: the account it registers, the network changes it hands on, its settings, entities and actions. */
class IntercomShardTest {
    private val sipLog = CopyOnWriteArrayList<String>()
    private val gains = CopyOnWriteArrayList<Float>()

    private inner class FakeSip : Sip {
        override var listener: (SipEvent) -> Unit = {}
        override fun start(config: String) = 0.also { sipLog += "start" }
        override fun stop() { sipLog += "stop" }
        override fun account(aor: String?, password: String?) = 0.also { sipLog += "account $aor password=${password != null}" ; lastPassword = password }
        override fun dial(uri: String) = 0.also { sipLog += "dial $uri" }
        override fun answer(id: String) = 0
        override fun decline(id: String) = 0
        override fun hangUp(id: String) = 0
        override fun mute(id: String, muted: Boolean) = 0
        override fun addresses(ips: List<String>) = 0.also { sipLog += "addresses ${ips.joinToString()}" }
        override fun sync() {}
        override fun playbackGain(gain: Float) { gains += gain }
        override fun register() = 0.also { sipLog += "register" }
        var lastPassword: String? = null
    }

    private inner class FakeNetwork(private val first: List<String> = listOf("192.0.2.30")) : NetworkWatch {
        var changed: ((List<String>) -> Unit)? = null
        var validated: (() -> Unit)? = null
        var stopped = false
        override fun start(changed: (List<String>) -> Unit, validated: () -> Unit) {
            this.changed = changed; this.validated = validated; changed(first)
        }
        override fun stop() { stopped = true }
    }

    private class Prefs : SharedPreferences {
        val values = HashMap<String, Any?>()
        override fun getAll(): Map<String, *> = values.toMap()
        override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
        override fun getStringSet(key: String, defValues: Set<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun getBoolean(key: String, defValue: Boolean) = defValue
        override fun contains(key: String) = key in values
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = apply { values[key] = value }
            override fun putStringSet(key: String, values: Set<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = this
            override fun remove(key: String) = apply { values.remove(key) }
            override fun clear() = apply { values.clear() }
            override fun commit() = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private val prefs = Prefs()
    private val secrets = object : SecretStore {
        val values = HashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) = true.also { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    private var sections = CopyOnWriteArrayList<List<Setting>>()
    private val sent = CopyOnWriteArrayList<String>()
    private val claim = object : Claim {
        override var isHeld = false
        override fun take() = true.also { isHeld = true }
        override fun release() { isHeld = false }
    }
    private val context = object : ShardContext {
        override val apiVersion = 1
        override val id = "intercom"
        override val context: Context = ContextWrapper(null)
        override val prefs: SharedPreferences = this@IntercomShardTest.prefs
        override val files = File("build/tmp/intercom-test")
        override val secrets: SecretStore = this@IntercomShardTest.secrets
        override val words = object : Words {
            override val language = "en"
            override fun invoke(key: String, vararg args: Pair<String, Any?>) = key + args.joinToString("") { " ${it.first}=${it.second}" }
        }
        override val device = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
        override val speaker: Claim = claim
        override val microphone: Claim = claim
        override val peers = object : dev.glassworks.shard.PeerDirectory {
            override val prefix = "intercom-peer/"
            override fun list() = emptyList<dev.glassworks.shard.Peer>()
        }
        override val volume = object : PanelVolume {
            override var level = 0.5f
            override fun set(level: Float) { this.level = level }
            override fun step(up: Boolean) {}
        }
        override val overlays = object : OverlayHost {
            override fun show(view: View, options: OverlayOptions): Overlay = error("no overlay in this test")
            override fun showText(title: String, message: String, options: OverlayOptions): Overlay = error("no overlay in this test")
        }
        override val screensaver = object : ScreensaverHost {
            override fun register(create: (Context, MediaPhotos) -> android.view.View, onHidden: () -> Unit) {}
        }
        override val settings = object : SettingsHost {
            override fun show(items: List<Setting>) { sections += items }
        }
        override fun entitiesChanged() {}
        override fun publishStates() {}
        override fun sendEvent(entity: EventEntity, type: String) { sent += "${entity.objectId} $type" }
    }

    private val sip = FakeSip()
    private val network = FakeNetwork()
    private val ringer = object : Ringer { override fun start() {} ; override fun stop() {} }
    private class FakeStream(override val max: Int = 5, override var index: Int = 1) : CallStream.Stream
    private class FakeStore(override var raisedFrom: Int = -1) : CallStream.Store
    private val callStream = FakeStream()
    private val callStore = FakeStore()
    private val shard = IntercomShard({ sip }, { network }, { ringer }, sdk = 34, makeCallStream = { CallStream(callStream, callStore) })

    private fun settle() {
        // The shard's own thread runs its work in order: wait for what's queued there.
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            Thread.sleep(20)
            if (sipLog.isNotEmpty() && sipLog.last().startsWith("account")) break
        }
        Thread.sleep(100)
    }

    @Test fun `it registers the account with the password alone, and again when the settings change`() {
        prefs.values["server"] = "192.0.2.10"
        prefs.values["account"] = "panel"
        secrets.values["account"] = "spike-panel"
        shard.start(context)
        settle()
        assertEquals("start", sipLog.first())
        // The account, and the panel's addresses as the network watch first gives them (which register it again).
        assertTrue(sipLog.toString(), "account <sip:panel@192.0.2.10>;regint=60;answermode=manual password=true" in sipLog)
        assertTrue(sipLog.toString(), "addresses 192.0.2.30" in sipLog)
        assertEquals("spike-panel", sip.lastPassword)
        assertFalse("never in the account line", sipLog.any { "spike-panel" in it })

        sipLog.clear()
        prefs.values["display_name"] = "Hall"
        shard.onEvent(ShardEvent.SettingChanged("display_name"))
        settle()
        assertEquals("account \"Hall\" <sip:panel@192.0.2.10>;regint=60;answermode=manual password=true", sipLog.last())

        // Without a server there's no account, and the settings say so.
        sipLog.clear()
        prefs.values.remove("server")
        shard.onEvent(ShardEvent.SettingChanged("server"))
        settle()
        assertEquals("account null password=false", sipLog.last())
        assertTrue(sections.last().filterIsInstance<Setting.Note>().first().text.startsWith("intercom.status.not_set_up"))
        shard.stop()
        assertTrue(network.stopped)
        assertEquals("stop", sipLog.last())
    }

    @Test fun `each network change reaches baresip, which registers again from the new addresses`() {
        shard.start(context)
        settle()
        sipLog.clear()
        network.changed!!(listOf("192.0.2.31", "2001:db8::31"))
        Thread.sleep(200)
        assertEquals(listOf("addresses 192.0.2.31, 2001:db8::31"), sipLog)
        network.changed!!(emptyList())
        Thread.sleep(200)
        assertEquals("addresses ", sipLog.last())
        shard.stop()
    }

    @Test fun `the settings, the entities and the actions`() {
        shard.start(context)
        settle()
        val items = sections.last()
        assertEquals(listOf("server", "account", "display_name"), items.mapNotNull {
            when (it) { is Setting.Text -> it.key; is Setting.SignIn -> it.key; else -> null }
        })
        assertTrue(items.filterIsInstance<Setting.Text>().all { it.entity == SettingEntity.DISABLED_BY_DEFAULT })

        val entities = shard.entities()
        assertEquals(
            listOf("shard_intercom_call_state", "shard_intercom_last_caller", "shard_intercom_ring", "shard_intercom_call", "shard_intercom_answer", "shard_intercom_hang_up"),
            entities.map { it.objectId },
        )
        assertEquals("idle", entities.first().shownState())
        assertNull(entities[1].shownState())

        // Home Assistant calls an extension on the account's server.
        prefs.values["server"] = "192.0.2.10"
        val call = entities.single { it.objectId == "shard_intercom_call" } as ApiAction
        val run = ApiAction::class.java.getDeclaredField("run").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val handler = run.get(call) as (ActionCall) -> String?
        handler(ActionCall(call, mapOf("target" to "101"), false))
        assertEquals("dial sip:101@192.0.2.10", sipLog.last())
        assertEquals("calling", entities.first().shownState())

        // An incoming call fires the ring event and names the caller.
        sip.listener(SipEvent.Incoming("c9", "sip:gate@192.0.2.12", null))
        Thread.sleep(200)
        assertEquals(listOf("shard_intercom_ring ring"), sent)
        assertEquals("gate", entities[1].shownState())
        shard.stop()
    }

    @Test fun `the call's volume follows the panel's, the call stream goes to full for a call and always comes back`() {
        // The app died mid-call last time: the call stream is still at full, and the mark says where it was.
        callStream.index = 5
        callStore.raisedFrom = 2
        shard.start(context)
        settle()
        assertEquals("the start put it back", 2, callStream.index)
        assertEquals(-1, callStore.raisedFrom)
        assertEquals("the panel's level, squared, before any call", 0.25f, gains.last(), 0.0001f)

        // The overlay is the shard's own; this test has none, so the call's audio comes through the agent's events.
        sip.listener(SipEvent.Incoming("c1", "sip:door@192.0.2.10", "Front door"))
        Thread.sleep(200)
        sip.listener(SipEvent.Established("c1"))
        Thread.sleep(200)
        assertEquals("full while the call is on", 5, callStream.index)
        shard.onEvent(ShardEvent.VolumeGain(1f, level = 0.8f))
        assertEquals("mid-call", 0.64f, gains.last(), 0.0001f)
        shard.onEvent(ShardEvent.VolumeGain(1f, level = 0f))
        assertEquals("muted is silence", 0f, gains.last(), 0f)

        sip.listener(SipEvent.Closed("c1", "Rejected by user"))
        Thread.sleep(200)
        assertEquals("back when the call's audio closed", 2, callStream.index)

        // A stop mid-call puts it back too.
        sip.listener(SipEvent.Incoming("c2", "sip:door@192.0.2.10", null))
        Thread.sleep(200)
        sip.listener(SipEvent.Established("c2"))
        Thread.sleep(200)
        assertEquals(5, callStream.index)
        shard.stop()
        assertEquals(2, callStream.index)
        assertEquals(-1, callStore.raisedFrom)
    }

    @Test fun `a panel that booted before its Wi-Fi registers once when it comes up with the same address`() {
        val offline = FakeNetwork(first = emptyList())
        val s = IntercomShard({ sip }, { offline }, { ringer }, sdk = 34, makeCallStream = { CallStream(callStream, callStore) })
        prefs.values["server"] = "192.0.2.10"
        prefs.values["account"] = "panel"
        secrets.values["account"] = "spike-panel"
        s.start(context)
        settle()
        // baresip had no transport yet: the registrar never heard from the panel.
        sip.listener(SipEvent.RegisterFailed("Protocol not supported [93]"))
        Thread.sleep(200)
        sipLog.clear()
        // Wi-Fi comes up with the address baresip already knew, then Android validates it.
        offline.changed!!(listOf("192.0.2.30"))
        offline.validated!!()
        offline.changed!!(listOf("192.0.2.30"))
        Thread.sleep(300)
        assertEquals("one REGISTER", 1, sipLog.count { it == "register" })
        // Registered now: the next time the network comes back, nothing is sent.
        sip.listener(SipEvent.Registered("200 OK"))
        Thread.sleep(200)
        offline.changed!!(emptyList())
        offline.changed!!(listOf("192.0.2.30"))
        Thread.sleep(300)
        assertEquals(1, sipLog.count { it == "register" })
        s.stop()
    }
}
