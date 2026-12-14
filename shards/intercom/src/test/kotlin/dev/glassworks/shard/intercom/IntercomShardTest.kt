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
        override fun addresses(ips: List<String>): Int {
            sipLog += "addresses ${ips.joinToString()}"
            return if (bindFailures > 0) { bindFailures--; 98 } else 0
        }
        /** How many more times binding fails ("Address already in use"). */
        @Volatile var bindFailures = 0
        override fun sync() {}
        override fun playbackGain(gain: Float) { gains += gain }
        override fun register() = 0.also { sipLog += "register" }
        override fun refuse(id: String, clocksDisagree: Boolean) = 0.also { sipLog += "refuse $id ${if (clocksDisagree) "Clocks disagree" else "Forbidden"}" }
        override fun local(aor: String?) = 0.also { sipLog += "local $aor" }
        override fun dialPanel(uri: String, sign: (callId: String, fingerprint: String) -> String) = 0.also {
            sipLog += "dialPanel $uri"
            lastProof = sign("call-out", "sha-256 AA")
        }
        override fun answer(id: String, header: String) = 0.also { sipLog += "answer $id with a proof" }
        override fun localFingerprint(id: String) = "sha-256 BB"
        override fun message(uri: String, body: String) = 0.also { messages(uri, body) }
        /** Where the shard's SIP MESSAGEs go: nowhere, unless a test wires another panel to it. */
        var messages: (String, String) -> Unit = { _, _ -> }
        var lastPassword: String? = null
        var lastProof: String? = null
    }

    /** DNS-SD on this network, as a test sets it. */
    private inner class FakeNetworkPanels : NetworkPanels {
        var published: PeerRecord? = null
        var changed: ((List<PeerRecord>) -> Unit)? = null
        override fun start(me: PeerRecord, changed: (List<PeerRecord>) -> Unit) { published = me; this.changed = changed }
        override fun stop() {}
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
            override fun list() = if (haFails) throw java.io.IOException("Home Assistant didn't answer") else haPeers.map { dev.glassworks.shard.Peer(it) }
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
    /** This panel's key, and another panel's (Kitchen), as Home Assistant's peer entities would show it. */
    private val me = TestIdentity("a000000000000001")
    private val kitchen = TestIdentity("b000000000000002")
    private val kitchenRecord = PeerRecord(kitchen.id, "Kitchen", listOf("10.0.0.40"), 5060, kitchen.fingerprint)
    private val haPeers = CopyOnWriteArrayList<String>()
    /** Home Assistant can't be asked just now ([dev.glassworks.shard.PeerDirectory.list] throws). */
    @Volatile private var haFails = false
    private val networkPanels = FakeNetworkPanels()
    private var clock = System.currentTimeMillis()
    private val pairingUi = object : Pairing.Ui {
        override fun confirmThere(name: String, code: String) {}
        override fun askHere(name: String, code: String) {}
        override fun done(name: String?, outcome: Pairing.Outcome) {}
    }
    private fun intercom(net: NetworkWatch = network) = IntercomShard({ sip }, { net }, { ringer }, sdk = 34,
        makeCallStream = { CallStream(callStream, callStore) }, makeIdentity = { me }, makeNetworkPanels = { networkPanels },
        makePairingUi = { _, _ -> pairingUi }, nowMs = { clock })
    private val shard = intercom()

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
        // Calls with other panels still work: the status says that, not "not set up".
        assertTrue(sections.last().filterIsInstance<Setting.Note>().any { it.text.startsWith("intercom.status.panels_only") })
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
        // Other panels first, then the server's account.
        assertEquals(listOf("add_panel", "server", "account", "display_name"), items.mapNotNull {
            when (it) { is Setting.Text -> it.key; is Setting.SignIn -> it.key; else -> null }
        })
        assertTrue(items.filterIsInstance<Setting.Text>().filter { it.key != "add_panel" }.all { it.entity == SettingEntity.DISABLED_BY_DEFAULT })
        assertEquals("not an entity: it's a one-off", SettingEntity.NONE, items.filterIsInstance<Setting.Text>().first().entity)

        val entities = shard.entities()
        assertEquals(
            listOf("shard_intercom_call_state", "shard_intercom_last_caller", "shard_intercom_ring", "shard_intercom_call",
                "shard_intercom_answer", "shard_intercom_hang_up", "shard_intercom_peer"),
            entities.map { it.objectId },
        )
        // The peer record: on by default, a diagnostic, and this panel's id and key in it.
        val peer = entities.last()
        assertEquals(dev.glassworks.esphome.EntityCategory.DIAGNOSTIC, peer.category)
        assertFalse(peer.disabledByDefault)
        assertTrue(peer.shownState()!!.startsWith("intercom-peer/v1 ${me.id} Panel "))
        assertTrue(peer.shownState()!!.endsWith(" ${me.fingerprint}"))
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
        val s = intercom(offline)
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

    private fun handler(objectId: String): (ActionCall) -> String? {
        val action = shard.entities().single { it.objectId == objectId } as ApiAction
        val run = ApiAction::class.java.getDeclaredField("run").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") return run.get(action) as (ActionCall) -> String?
    }

    private fun call(target: String) {
        val action = shard.entities().single { it.objectId == "shard_intercom_call" } as ApiAction
        handler("shard_intercom_call")(ActionCall(action, mapOf("target" to target), false))
    }

    /** Ends the call out the fake just placed, so the next can start. */
    private fun endCallOut(id: String) {
        sip.listener(SipEvent.Outgoing(id, "sip:gw-panel@10.0.0.40:5060"))
        sip.listener(SipEvent.Closed(id, ""))
        Thread.sleep(200)
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > until) throw AssertionError("never: $what")
            Thread.sleep(20)
        }
    }

    @Test fun `for panels found through Home Assistant, a Call button and its name as a target take the same path`() {
        haPeers += kitchenRecord.format()
        haPeers += "intercom-peer/v1 ${me.id} Panel 10.0.0.30 5060 ${me.fingerprint}"
        shard.start(context)
        settle()
        // Its own agent for panels, beside the (absent) server account.
        assertTrue(sipLog.toString(), sipLog.any { it.startsWith("local \"Panel\" <sip:gw-panel@panel.invalid>") })
        waitFor("Kitchen in the settings") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        val button = sections.last().filterIsInstance<Setting.Button>().single()
        assertEquals("call_${kitchen.id.take(12)}", button.key)
        assertTrue("not this panel's own record", sections.last().none { it is Setting.Button && it.title == "Panel" })

        shard.onEvent(ShardEvent.ButtonPressed(button.key))
        waitFor("the Call button's call") { sipLog.last().startsWith("dialPanel") }
        assertEquals("dialPanel sip:gw-panel@10.0.0.40:5060", sipLog.last())
        val byButton = sip.lastProof!!
        endCallOut("o1")

        call("Kitchen")
        assertEquals("dialPanel sip:gw-panel@10.0.0.40:5060", sipLog.last())
        // Both proofs are this panel's, for Kitchen: the same code made them.
        for (proof in listOf(byButton, sip.lastProof!!)) {
            assertTrue(proof, proof.contains("id=${me.id}") || proof.contains(me.id))
            assertTrue(proof, proof.contains(kitchen.id))
        }
        endCallOut("o2")
        shard.stop()
    }

    @Test fun `a stranger's call is refused, a panel this one found rings`() {
        haPeers += kitchenRecord.format()
        shard.start(context)
        settle()
        waitFor("Kitchen found") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        val now = clock / 1000

        // A panel nobody knows, from a local address, with a proof of its own.
        val stranger = TestIdentity("c000000000000003")
        val strangerProof = CallSignature.header(stranger, me.id, "in1", now, "sha-256 CC")
        sip.listener(SipEvent.Incoming("in1", "sip:gw-panel@10.0.0.99", "Stranger", PanelCall("10.0.0.99", strangerProof, "sha-256 CC")))
        waitFor("the stranger refused") { sipLog.last().startsWith("refuse") }
        assertEquals("refuse in1 Forbidden", sipLog.last())
        assertTrue("it never rang", sent.isEmpty())

        // Kitchen, from its address, proving it.
        val proof = CallSignature.header(kitchen, me.id, "in2", now, "sha-256 DD")
        sip.listener(SipEvent.Incoming("in2", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", proof, "sha-256 DD")))
        waitFor("Kitchen rang") { sent.isNotEmpty() }
        assertEquals("Kitchen", shard.entities()[1].shownState())
        assertEquals("ringing", shard.entities().first().shownState())

        // Its proof again, for the same call id: a replay, refused.
        sip.listener(SipEvent.Closed("in2", ""))
        Thread.sleep(200)
        sip.listener(SipEvent.Incoming("in2", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", proof, "sha-256 DD")))
        waitFor("the replay refused") { sipLog.last() == "refuse in2 Forbidden" }

        // Kitchen's proof from another address: refused too.
        val moved = CallSignature.header(kitchen, me.id, "in3", now, "sha-256 EE")
        sip.listener(SipEvent.Incoming("in3", "sip:gw-panel@10.0.0.77", "Kitchen", PanelCall("10.0.0.77", moved, "sha-256 EE")))
        waitFor("the wrong address refused") { sipLog.last() == "refuse in3 Forbidden" }

        // Clocks five minutes apart: refused, and the caller hears why.
        val stale = CallSignature.header(kitchen, me.id, "in4", now - 300, "sha-256 FF")
        sip.listener(SipEvent.Incoming("in4", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", stale, "sha-256 FF")))
        waitFor("the stale proof refused") { sipLog.last().startsWith("refuse in4") }
        assertEquals("refuse in4 Clocks disagree", sipLog.last())
        shard.stop()
    }

    @Test fun `panels and a SIP server side by side`() {
        prefs.values["server"] = "192.0.2.10"
        prefs.values["account"] = "panel"
        secrets.values["account"] = "spike-panel"
        haPeers += kitchenRecord.format()
        shard.start(context)
        settle()
        assertTrue(sipLog.toString(), "account <sip:panel@192.0.2.10>;regint=60;answermode=manual password=true" in sipLog)
        assertTrue(sipLog.toString(), sipLog.any { it.startsWith("local ") })
        waitFor("Kitchen found") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        // A panel's name goes to the panel; anything else to the server.
        call("Kitchen")
        assertEquals("dialPanel sip:gw-panel@10.0.0.40:5060", sipLog.last())
        endCallOut("o1")
        call("101")
        assertEquals("dial sip:101@192.0.2.10", sipLog.last())
        shard.stop()
    }

    @Test fun `DNS-SD gets this panel's record, and a panel it finds there can be called`() {
        val local = FakeNetwork(first = listOf("10.0.0.30"))
        val s = intercom(local)
        s.start(context)
        settle()
        waitFor("published") { networkPanels.published?.addresses == listOf("10.0.0.30") }
        assertEquals(me.id, networkPanels.published!!.id)
        networkPanels.changed!!(listOf(kitchenRecord))
        waitFor("Kitchen from DNS-SD") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        // Gone from the network, gone from the list.
        networkPanels.changed!!(emptyList())
        waitFor("Kitchen gone") { sections.last().none { it is Setting.Button && it.title == "Kitchen" } }
        s.stop()
    }

    @Test fun `a paired panel can be removed, and then it can't call`() {
        prefs.values["paired_panels"] = org.json.JSONArray().put(org.json.JSONObject().put("id", kitchen.id).put("name", "Kitchen")
            .put("pk", Identity.b64(kitchen.publicKey)).put("addresses", org.json.JSONArray(listOf("10.0.0.40"))).put("port", 5060)).toString()
        shard.start(context)
        settle()
        waitFor("Kitchen paired") { sections.last().any { it is Setting.Button && it.key.startsWith("remove_") } }
        val remove = sections.last().filterIsInstance<Setting.Button>().single { it.key.startsWith("remove_") }
        shard.onEvent(ShardEvent.ButtonPressed(remove.key))
        waitFor("Kitchen removed") { sections.last().none { it is Setting.Button } }
        assertEquals("[]", prefs.values["paired_panels"])
        val proof = CallSignature.header(kitchen, me.id, "in1", clock / 1000, "sha-256 DD")
        sip.listener(SipEvent.Incoming("in1", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", proof, "sha-256 DD")))
        waitFor("refused once removed") { sipLog.last() == "refuse in1 Forbidden" }

        // Home Assistant still lists it: removed is removed until it's paired again.
        haPeers += kitchenRecord.format()
        clock += 11_000
        shard.onEvent(ShardEvent.HomeAssistantConnected(true))
        Thread.sleep(500)
        assertTrue(sections.last().none { it is Setting.Button && it.title == "Kitchen" })
        val again = CallSignature.header(kitchen, me.id, "in2", clock / 1000, "sha-256 DD")
        sip.listener(SipEvent.Incoming("in2", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", again, "sha-256 DD")))
        waitFor("still refused") { sipLog.last() == "refuse in2 Forbidden" }
        shard.stop()
    }

    @Test fun `a moment when Home Assistant can't be asked keeps the panels it vouched for`() {
        haPeers += kitchenRecord.format()
        shard.start(context)
        settle()
        waitFor("Kitchen found") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        haFails = true
        clock += 11_000
        shard.onEvent(ShardEvent.HomeAssistantConnected(true))
        Thread.sleep(500)
        assertTrue("still listed", sections.last().any { it is Setting.Button && it.title == "Kitchen" })
        // And still trusted: its call rings.
        val proof = CallSignature.header(kitchen, me.id, "in1", clock / 1000, "sha-256 DD")
        sip.listener(SipEvent.Incoming("in1", "sip:gw-panel@10.0.0.40", "Kitchen", PanelCall("10.0.0.40", proof, "sha-256 DD")))
        waitFor("Kitchen rang") { sent.isNotEmpty() }
        shard.stop()
    }

    @Test fun `Add a panel takes an address and empties the field, and Home Assistant isn't asked more than it should be`() {
        shard.start(context)
        settle()
        prefs.values["add_panel"] = "10.0.0.40"
        shard.onEvent(ShardEvent.SettingChanged("add_panel"))
        waitFor("the field emptied") { "add_panel" !in prefs.values }
        // Connecting again within seconds doesn't ask Home Assistant twice.
        haPeers += kitchenRecord.format()
        shard.onEvent(ShardEvent.HomeAssistantConnected(true))
        Thread.sleep(300)
        assertTrue(sections.last().none { it is Setting.Button && it.title == "Kitchen" })
        clock += 11_000
        shard.onEvent(ShardEvent.HomeAssistantConnected(true))
        waitFor("asked once it may") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        shard.stop()
    }

    @Test fun `a pairing request shows in the settings too, and Confirm there pairs both panels`() {
        shard.start(context)
        settle()
        // Kitchen adds this panel by hand: its messages arrive as SIP MESSAGEs, this panel's go back to it.
        val kitchenPinned = CopyOnWriteArrayList<PanelDirectory.Paired>()
        val kitchenUi = object : Pairing.Ui {
            override fun confirmThere(name: String, code: String) {}
            override fun askHere(name: String, code: String) {}
            override fun done(name: String?, outcome: Pairing.Outcome) {}
        }
        val kitchenPairing = Pairing(kitchen, { "Kitchen" }, 5060, { clock },
            send = { _, _, body -> sip.listener(SipEvent.Message("10.0.0.40", body)) }, ui = kitchenUi, pin = { kitchenPinned += it; true })
        sip.messages = { _, body -> synchronized(kitchenPairing) { kitchenPairing.received("10.0.0.30", body) } }
        synchronized(kitchenPairing) { kitchenPairing.start("10.0.0.30", 5060) }

        waitFor("Confirm in the settings") { sections.last().any { it is Setting.Button && it.key == "pair_confirm" } }
        assertTrue(sections.last().any { it is Setting.Note && it.text.startsWith("intercom.pair.here name=Kitchen") })
        shard.onEvent(ShardEvent.ButtonPressed("pair_confirm"))

        waitFor("Kitchen paired here") { sections.last().any { it is Setting.Button && it.key.startsWith("remove_") } }
        waitFor("this panel paired there") { kitchenPinned.isNotEmpty() }
        assertEquals(me.id, kitchenPinned.single().id)
        assertTrue("Confirm goes once answered", sections.last().none { it is Setting.Button && it.key == "pair_confirm" })
        assertTrue(sections.last().any { it is Setting.Note && it.text.startsWith("intercom.pair.paired name=Kitchen") })
        shard.stop()
    }

    @Test fun `binding that fails just after a start is tried again until it works`() {
        sip.bindFailures = 2
        shard.start(context)
        settle()
        // Once at the start, then 1 s and 2 s later.
        waitFor("bound on the third try") { sipLog.count { it == "addresses 192.0.2.30" } == 3 }
        Thread.sleep(1_500)
        assertEquals("and no more after it worked", 3, sipLog.count { it == "addresses 192.0.2.30" })
        shard.stop()
    }

    @Test fun `stopping drops a bind try still waiting`() {
        sip.bindFailures = 100
        shard.start(context)
        settle()
        waitFor("the first try failed") { sipLog.count { it.startsWith("addresses") } >= 1 }
        shard.stop()
        val tries = sipLog.count { it.startsWith("addresses") }
        Thread.sleep(2_500)
        assertEquals("no try after the stop", tries, sipLog.count { it.startsWith("addresses") })
    }

    @Test fun `after binding works, the next failure waits 1 s again`() {
        sip.bindFailures = 2
        shard.start(context)
        settle()
        // 1 and 2 s later: the third try works.
        waitFor("bound on the third try") { sipLog.count { it == "addresses 192.0.2.30" } == 3 }
        // The network changes and binding fails once more: tried again after 1 s, not 4.
        sip.bindFailures = 1
        val before = System.currentTimeMillis()
        network.changed!!(listOf("192.0.2.31"))
        waitFor("bound again") { sipLog.count { it == "addresses 192.0.2.31" } == 2 }
        assertTrue("about a second, not four", System.currentTimeMillis() - before < 3_000)
        shard.stop()
    }
}
