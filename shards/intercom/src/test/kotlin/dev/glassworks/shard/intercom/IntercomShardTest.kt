/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.ContextWrapper
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.testing.FakeShardContext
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
        override fun dial(uri: String, camera: Boolean) = 0.also { sipLog += "dial $uri${if (camera) " with camera" else ""}" }
        override fun answer(id: String, camera: Boolean) = 0.also { sipLog += "answer $id${if (camera) " with camera" else ""}" }
        override fun camera(id: String, on: Boolean) = 0.also { sipLog += "camera $id $on" }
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
        override fun dialPanel(uri: String, camera: Boolean, sign: (callId: String, fingerprint: String) -> String) = 0.also {
            // The proof first: a test waits for the line in the log, and then reads it.
            lastProof = sign("call-out", "sha-256 AA")
            sipLog += "dialPanel $uri"
        }
        override fun answer(id: String, header: String, camera: Boolean) = 0.also { sipLog += "answer $id with a proof" }
        override fun localFingerprint(id: String) = "sha-256 BB"
        override fun message(uri: String, body: String) = 0.also { messages(uri, body) }
        /** Where the shard's SIP MESSAGEs go: nowhere, unless a test wires another panel to it. */
        var messages: (String, String) -> Unit = { _, _ -> }
        var lastPassword: String? = null
        @Volatile var lastProof: String? = null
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

    // The panel, faked: shard-sdk-testing's FakeShardContext, kept in step with the SDK. The names below are the ones
    // this test has always used.
    private val context = FakeShardContext(ContextWrapper(null), id = "intercom", files = File("build/tmp/intercom-test")).apply {
        // The panel's name, as these tests expect it in peer records and SIP identities.
        device = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
    }
    private val prefs = context.prefs
    private val secrets = context.secrets
    private val sections get() = context.settings.sections
    private val sent get() = context.sentEvents.map { (objectId, type) -> "$objectId $type" }
    /** Home Assistant's peer entities: what [dev.glassworks.shard.PeerDirectory.list] answers. */
    private val haPeers get() = context.peers.values

    private val sip = FakeSip()
    private val network = FakeNetwork()
    private val ringing = java.util.Collections.synchronizedList(ArrayList<String>())
    private val ringer = object : Ringer {
        override fun start() { ringing += "ring" }
        override fun stop() { ringing += "off" }
        override fun volume() { ringing += "volume" }
    }
    private var ringSound: RingSound? = null
    private val ringStream = FakeStream(max = 7, index = 6)
    private val ringStore = FakeStore()
    private val downloads = java.util.Collections.synchronizedList(ArrayList<String>())
    private class FakeStream(override val max: Int = 5, override var index: Int = 1) : CallStream.Stream
    private class FakeStore(override var raisedFrom: Int = -1) : CallStream.Store
    private val callStream = FakeStream()
    private val callStore = FakeStore()
    /** This panel's key, and another panel's (Kitchen), as Home Assistant's peer entities would show it. */
    private val me = TestIdentity("a000000000000001")
    private val kitchen = TestIdentity("b000000000000002")
    private val kitchenRecord = PeerRecord(kitchen.id, "Kitchen", listOf("10.0.0.40"), 5060, kitchen.fingerprint)
    private val networkPanels = FakeNetworkPanels()
    @Volatile private var clock = System.currentTimeMillis()
    private val pairingUi = object : Pairing.Ui {
        override fun confirmThere(name: String, code: String) {}
        override fun askHere(name: String, code: String) {}
        override fun done(name: String?, outcome: Pairing.Outcome) {}
    }
    private var hasCamera = false
    private fun intercom(net: NetworkWatch = network, expireEveryS: Long = 5, replyMs: Long = Pairing.REPLY_MS + 100) = IntercomShard({ sip }, { net }, { _, sound -> ringSound = sound; ringer }, sdk = 34,
        makeCallStream = { CallStream(callStream, callStore) }, makeIdentity = { me }, makeNetworkPanels = { networkPanels },
        makePairingUi = { _, _, _ -> pairingUi }, nowMs = { clock }, elapsedMs = { clock }, expireEveryS = expireEveryS, replyMs = replyMs, hasCamera = { hasCamera },
        makeRing = { c, changed ->
            val own = OwnSound(c.prefs, c.files, changed, { true }) { u -> downloads += u.toString(); throw java.io.IOException("no network here") }
            RingSettings(c.prefs, { c.words }, ringStream, CallStream(ringStream, ringStore), own) { listOf(RingSettings.Tone("Kuma", "content://a/1")) }
        })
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
        // And the same line on the Shards page (#2492), as fine, not as a problem.
        assertEquals("OK: intercom.status.panels_only", context.status.current.toString())
        assertTrue(context.status.history.toString(), context.status.history.any { it.toString().startsWith("WORKING: intercom.status.registering") || it.toString().startsWith("OK: intercom.status.registered") })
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
        assertEquals(listOf("add_panel", "server", "account", "display_name", "action_caller", "action_label"), items.mapNotNull {
            when (it) { is Setting.Text -> it.key; is Setting.SignIn -> it.key; else -> null }
        })
        assertEquals(listOf("server", "display_name"), items.filterIsInstance<Setting.Text>().filter {
            it.entity == SettingEntity.DISABLED_BY_DEFAULT
        }.map { it.key })
        assertEquals(listOf("add_panel", "action_caller", "action_label"), items.filterIsInstance<Setting.Text>().filter {
            it.entity == SettingEntity.NONE
        }.map { it.key })
        val whenShown = items.filterIsInstance<Setting.Choice>().single { it.key == "action_when" }
        assertEquals(SettingEntity.NONE, whenShown.entity)
        assertEquals("both", whenShown.default)
        assertEquals(listOf("both", "ringing", "in_call"), whenShown.options.map { it.value })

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

    @Test fun `the call action is opt in and separate from the ring event and incoming commands`() {
        shard.start(context)
        settle()
        val id = "shard_intercom_call_action"
        assertFalse(shard.entities().any { it.objectId == id })
        val changed = context.entitiesChangedCount
        prefs.values["action_caller"] = "8001"
        shard.onEvent(ShardEvent.SettingChanged("action_caller"))
        assertEquals(changed + 1, context.entitiesChangedCount)
        val event = shard.entities().single { it.objectId == id } as dev.glassworks.esphome.EventEntity
        assertEquals(listOf("press"), event.eventTypes)
        sip.listener(SipEvent.Incoming("door", "sip:8001@192.0.2.10", "Gate"))
        sip.listener(SipEvent.Established("door"))
        sip.listener(SipEvent.Closed("door", ""))
        prefs.values.remove("action_caller")
        shard.onEvent(ShardEvent.SettingChanged("action_caller"))
        assertEquals(changed + 2, context.entitiesChangedCount)
        assertFalse(shard.entities().any { it.objectId == id })
        shard.stop()
        assertEquals(listOf("shard_intercom_ring ring"), sent)
    }

    @Test fun `the camera is off for calls until its switch is on, and only a panel with one has the switch`() {
        prefs.values["server"] = "192.0.2.10"
        shard.start(context)
        settle()
        fun switch() = sections.last().filterIsInstance<Setting.Switch>().singleOrNull()
        assertNull(switch())
        hasCamera = true
        shard.onEvent(ShardEvent.LanguageChanged("en"))
        assertEquals("camera", switch()!!.key)
        assertFalse("off until the owner says so", switch()!!.default)
        assertEquals("never Home Assistant's to turn on", SettingEntity.NONE, switch()!!.entity)
        assertEquals("intercom.camera.detail", switch()!!.detail)
        context.camera.available = false
        shard.onEvent(ShardEvent.LanguageChanged("en"))
        assertEquals("intercom.camera.unavailable", switch()!!.detail)

        context.camera.available = true
        call("101")
        assertEquals("dial sip:101@192.0.2.10", sipLog.last())
        endCallOut("c1")
        prefs.values["camera"] = true
        call("101")
        assertEquals("dial sip:101@192.0.2.10 with camera", sipLog.last())
        assertFalse("not opened for a call nobody has answered", context.camera.isHeld)
        shard.stop()
    }

    @Test fun `Home Assistant's answer shows nobody, and the switch and the privacy switch each stop the camera`() {
        prefs.values["camera"] = true
        hasCamera = true
        shard.start(context)
        settle()
        val both = Media(receiving = true, sending = true, canSend = true, maxPixels = 921_600)
        val answer = shard.entities().single { it.objectId == "shard_intercom_answer" } as ApiAction
        sip.listener(SipEvent.Incoming("c1", "sip:door@192.0.2.10", null, media = both.copy(sending = false)))
        Thread.sleep(200)
        handler("shard_intercom_answer")(ActionCall(answer, emptyMap(), false))
        assertEquals("answer c1", sipLog.last())
        sip.listener(SipEvent.Established("c1", media = both.copy(sending = false)))
        Thread.sleep(200)
        assertFalse(context.camera.isHeld)
        sip.listener(SipEvent.Closed("c1", ""))
        Thread.sleep(200)

        fun callOut(id: String) {
            prefs.values["server"] = "192.0.2.10"
            call("101")
            sip.listener(SipEvent.Outgoing(id, "sip:101@192.0.2.10"))
            sip.listener(SipEvent.Established(id, media = both))
            waitFor("the camera on $id") { context.camera.analyzer != null }
        }
        callOut("c2")
        prefs.values["camera"] = false
        shard.onEvent(ShardEvent.SettingChanged("camera"))
        waitFor("the camera let go") { !context.camera.isHeld }
        waitFor("c2 told") { "camera c2 false" in sipLog }
        sip.listener(SipEvent.Closed("c2", ""))
        Thread.sleep(200)

        prefs.values["camera"] = true
        callOut("c3")
        shard.onEvent(ShardEvent.ClaimHeld(Claim.Kind.CAMERA, true))
        waitFor("the camera let go") { !context.camera.isHeld }
        waitFor("c3 told") { "camera c3 false" in sipLog }
        sip.listener(SipEvent.Closed("c3", ""))
        Thread.sleep(200)

        // The shard stops mid-call: the camera goes with it.
        callOut("c4")
        shard.stop()
        assertFalse(context.camera.isHeld)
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

    @Test fun `the ring's settings reach the ringer, the address its download, and Play rings without a call`() {
        // The app died while it rang last time: Android's ring stream is still at full.
        ringStream.index = 7
        ringStore.raisedFrom = 3
        prefs.values["ringtone"] = "title:Kuma"
        shard.start(context)
        settle()
        assertEquals("the start put it back", 3, ringStream.index)
        waitFor("the panel's ringtones") { sections.last().any { s -> s is Setting.Choice && s.options.any { it.value == "title:Kuma" } } }
        assertEquals("content://a/1", ringSound!!.chosen)

        shard.onEvent(ShardEvent.SettingChanged("ring_volume"))
        waitFor("the volume") { "volume" in ringing }
        prefs.values["ringtone_address"] = "http://192.0.2.5/ring.mp3"
        shard.onEvent(ShardEvent.SettingChanged("ringtone_address"))
        waitFor("the download") { downloads.toList() == listOf("http://192.0.2.5/ring.mp3") }
        waitFor("why it failed, in the settings") {
            sections.last().filterIsInstance<Setting.ShownWhen>().any { w -> w.settings.any { it is Setting.Note && "problem.download" in it.text } }
        }

        ringing.clear()
        shard.onEvent(ShardEvent.ButtonPressed("ring_try"))
        waitFor("the ring") { ringing.toList() == listOf("ring") }
        assertTrue("over the panel's other audio", context.speaker.isHeld)
        assertTrue("nobody rang", sent.isEmpty())
        shard.stop()
        assertEquals(listOf("ring", "off"), ringing.toList())
        assertFalse(context.speaker.isHeld)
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
        val button = sections.last().filterIsInstance<Setting.Button>().single { it.key != "ring_try" }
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
        fun button(key: String) = sections.last().filterIsInstance<Setting.Button>().singleOrNull { it.key.startsWith(key) }
        val rest = { sections.last().dropWhile { it !is Setting.Text } }
        val below = rest()
        val at = sections.last().indexOf(remove)
        shard.onEvent(ShardEvent.ButtonPressed(remove.key.replace("remove_", "forget_")))
        shard.onEvent(ShardEvent.ButtonPressed(remove.key))
        waitFor("the question") { button("forget_") != null }
        // The second of two quick taps lands on Keep, which stands there now, and does neither.
        assertEquals("intercom.panels.keep", button("remove_")!!.label)
        assertEquals("where Remove was", at, sections.last().indexOf(button("remove_")!!))
        shard.onEvent(ShardEvent.ButtonPressed(remove.key))
        shard.onEvent(ShardEvent.ButtonPressed(button("forget_")!!.key))
        Thread.sleep(200)
        // However long it takes, the question is still there.
        clock += 3_600_000
        shard.onEvent(ShardEvent.LanguageChanged("en"))
        Thread.sleep(200)
        assertTrue("nothing removed yet", "b000000000000002" in prefs.values["paired_panels"].toString())
        assertTrue(button("forget_") != null)
        shard.onEvent(ShardEvent.ButtonPressed(remove.key))
        waitFor("kept") { button("forget_") == null }
        assertEquals("intercom.panels.remove", button("remove_")!!.label)
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed(remove.key))
        waitFor("the question again") { button("forget_") != null }
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed(button("forget_")!!.key))
        waitFor("Kitchen removed") { button("call_") == null && button("remove_") == null }
        assertEquals("it says so until it's read", "intercom.ok", button("forget_")!!.label)
        assertEquals(below.map { it.javaClass }, rest().map { it.javaClass })
        // The same double tap again, and then the OK.
        shard.onEvent(ShardEvent.ButtonPressed(button("forget_")!!.key))
        Thread.sleep(200)
        assertTrue(button("forget_") != null)
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed(button("forget_")!!.key))
        waitFor("read") { button("forget_") == null }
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
        context.peers.reachable = false // Home Assistant can't be asked just now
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

    private fun note(text: String) = sections.last().any { it is Setting.Note && text in it.text }
    private fun hasButton(key: String) = sections.last().any { it is Setting.Button && it.key == key }
    private fun add(address: String) {
        prefs.values["add_panel"] = address
        shard.onEvent(ShardEvent.SettingChanged("add_panel"))
    }

    @Test fun `what's wrong with an added address is said under its field, at once, and never only on a card`() {
        shard.start(context)
        settle()
        add("not-an-ip")
        waitFor("why not") { note("intercom.panels.add_invalid") }
        val field = sections.last().indexOfFirst { it is Setting.Text && it.key == "add_panel" }
        assertTrue("right under it", (sections.last()[field + 1] as Setting.Note).text.startsWith("intercom.panels.add_invalid"))
        assertFalse(hasButton("pair_cancel"))

        add("10.0.0.99")
        waitFor("that it's trying") { note("intercom.pair.contacting(address=10.0.0.99)") && hasButton("pair_cancel") }
        // A wrong word meanwhile takes neither the line nor Cancel away.
        add("nope")
        waitFor("both") { note("intercom.panels.add_invalid") && note("intercom.pair.contacting") && hasButton("pair_cancel") }
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed("pair_cancel"))
        waitFor("stopped") { note("intercom.pair.cancelled") }
        // The second of two quick taps: its row is still there, as an OK that waits.
        shard.onEvent(ShardEvent.ButtonPressed("pair_cancel"))
        Thread.sleep(200)
        assertEquals("intercom.ok", button("pair_cancel").label)
        assertTrue(note("intercom.pair.cancelled"))
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed("pair_cancel"))
        waitFor("put away") { !hasButton("pair_cancel") && !note("intercom.pair.cancelled") }
        assertTrue("no card under the settings", context.overlays.shown.isEmpty())
        shard.stop()
    }

    private fun button(key: String) = sections.last().filterIsInstance<Setting.Button>().single { it.key == key }

    @Test fun `nobody at an address is said when its time is up, and Cancel's row stays where it is`() {
        // Without the look every few seconds: it's the timer of its own that has to say it.
        val s = intercom(expireEveryS = 3_600, replyMs = 700)
        s.start(context)
        settle()
        prefs.values["add_panel"] = "10.0.0.98"
        s.onEvent(ShardEvent.SettingChanged("add_panel"))
        waitFor("that it's trying") { hasButton("pair_cancel") }
        clock += Pairing.REPLY_MS + 1
        val at = sections.last().indexOf(button("pair_cancel"))
        waitFor("nobody there") { note("intercom.pair.no_answer(address=10.0.0.98)") }
        assertEquals("the same row, which only puts it away now", at, sections.last().indexOf(button("pair_cancel")))
        assertEquals("intercom.ok", button("pair_cancel").label)
        // A tap meant for Cancel, as that came: it's still there to read.
        s.onEvent(ShardEvent.ButtonPressed("pair_cancel"))
        Thread.sleep(200)
        assertTrue(note("intercom.pair.no_answer"))
        s.stop()
    }

    @Test fun `a question nobody answered keeps both its places when its time is up`() {
        shard.start(context)
        settle()
        val kitchenPairing = Pairing(kitchen, { "Kitchen" }, 5060, { clock },
            send = { _, _, body -> sip.listener(SipEvent.Message("10.0.0.40", body)); 0 }, ui = pairingUi, pin = { true })
        sip.messages = { _, body -> synchronized(kitchenPairing) { kitchenPairing.received("10.0.0.30", body) } }
        synchronized(kitchenPairing) { kitchenPairing.start("10.0.0.30", 5060) }
        waitFor("the question") { hasButton("pair_confirm") && hasButton("pair_decline") }
        val before = sections.last()
        val second = before.indexOfFirst { it is Setting.Button && it.key == "pair_decline" }
        clock += Pairing.EXPIRES_MS + 1
        waitFor("its time is up") { note("intercom.pair.expired") }
        val after = sections.last()
        assertEquals("intercom.ok", (after[second - 1] as Setting.Button).label)
        assertEquals("a line that does nothing", "intercom.pair.start_again", (after[second] as Setting.Note).text)
        assertEquals("nothing below moved", before.drop(second + 1).map { it.javaClass }, after.drop(second + 1).map { it.javaClass })
        shard.stop()
    }

    @Test fun `no row of a pairing that's over makes way for one that does something`() {
        hasCamera = true
        shard.start(context)
        settle()
        add("10.0.0.99")
        waitFor("that it's trying") { hasButton("pair_cancel") }
        val items = sections.last()
        val next = items[items.indexOfFirst { it is Setting.Button && it.key == "pair_cancel" } + 1]
        assertTrue("a line that does nothing: $next", next is Setting.Note)
        val camera = items.indexOfFirst { it is Setting.Switch && it.key == "camera" }
        assertTrue("the camera's switch isn't near", camera > items.indexOfFirst { it is Setting.Button && it.key == "ring_try" })
        shard.stop()
    }

    @Test fun `a Call that just moved under the finger isn't placed`() {
        val hall = TestIdentity("c000000000000003")
        haPeers += kitchenRecord.format()
        haPeers += PeerRecord(hall.id, "Attic", listOf("10.0.0.41"), 5060, hall.fingerprint).format()
        shard.start(context)
        settle()
        waitFor("both") { sections.last().count { it is Setting.Button && it.key.startsWith("call_") } == 2 }
        val kitchenCall = "call_${kitchen.id.take(12)}"
        // Attic goes, and Kitchen's row comes up into its place.
        haPeers.removeAt(1)
        clock += 11_000
        shard.onEvent(ShardEvent.HomeAssistantConnected(true))
        waitFor("one") { sections.last().count { it is Setting.Button && it.key.startsWith("call_") } == 1 }
        shard.onEvent(ShardEvent.ButtonPressed(kitchenCall))
        waitFor("what happened") { context.settings.lines[kitchenCall]?.result == "intercom.panels.moved" }
        Thread.sleep(200)
        assertTrue(sipLog.none { it.startsWith("dialPanel") })
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed(kitchenCall))
        waitFor("the call") { sipLog.any { it.startsWith("dialPanel") } }
        shard.stop()
    }

    @Test fun `a call that can't start says so on the row that was tapped`() {
        haPeers += kitchenRecord.format()
        shard.start(context)
        settle()
        waitFor("Kitchen found") { sections.last().any { it is Setting.Button && it.title == "Kitchen" } }
        context.microphone.available = false
        val key = "call_${kitchen.id.take(12)}"
        shard.onEvent(ShardEvent.ButtonPressed(key))
        waitFor("why, on its row") { context.settings.lines[key]?.result?.startsWith("intercom.problem.microphone_busy") == true }
        assertFalse(context.settings.lines[key]!!.ok)
        shard.stop()
    }

    @Test fun `the ring's button says Stop while it plays, and a busy speaker says so there`() {
        shard.start(context)
        settle()
        fun label() = sections.last().filterIsInstance<Setting.Button>().single { it.key == "ring_try" }.label
        assertEquals("intercom.ring.play", label())
        shard.onEvent(ShardEvent.ButtonPressed("ring_try"))
        waitFor("Stop") { label() == "intercom.ring.stop" }
        shard.onEvent(ShardEvent.ButtonPressed("ring_try"))
        waitFor("Play again") { label() == "intercom.ring.play" }
        context.speaker.available = false
        shard.onEvent(ShardEvent.ButtonPressed("ring_try"))
        waitFor("busy") { context.settings.lines["ring_try"]?.ok == false }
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
            send = { _, _, body -> sip.listener(SipEvent.Message("10.0.0.40", body)); 0 }, ui = kitchenUi, pin = { kitchenPinned += it; true })
        sip.messages = { _, body -> synchronized(kitchenPairing) { kitchenPairing.received("10.0.0.30", body) } }
        synchronized(kitchenPairing) { kitchenPairing.start("10.0.0.30", 5060) }

        waitFor("Confirm in the settings") { sections.last().any { it is Setting.Button && it.key == "pair_confirm" } }
        assertTrue(sections.last().any { it is Setting.Note && it.text.startsWith("intercom.pair.here(name=Kitchen") })
        // A tap meant for what was there before it isn't a yes.
        shard.onEvent(ShardEvent.ButtonPressed("pair_confirm"))
        Thread.sleep(200)
        assertTrue(kitchenPinned.isEmpty())
        clock += 1_000
        shard.onEvent(ShardEvent.ButtonPressed("pair_confirm"))

        waitFor("Kitchen paired here") { sections.last().any { it is Setting.Button && it.key.startsWith("remove_") } }
        waitFor("this panel paired there") { kitchenPinned.isNotEmpty() }
        assertEquals(me.id, kitchenPinned.single().id)
        assertEquals("Confirm's row only puts the line away once it's answered", "intercom.ok", button("pair_confirm").label)
        assertFalse(hasButton("pair_decline"))
        assertTrue(sections.last().any { it is Setting.Note && it.text.startsWith("intercom.pair.paired(name=Kitchen") })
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

    @Test fun `structured diagnostics distinguish missing offer, zero packets, display failure and first frame without credentials`() {
        prefs.edit().putString("server", "192.0.2.10").putString("account", "panel-door").apply()
        secrets.put("account", "super-secret-sip-password")
        shard.start(context)
        settle()

        // 1. SIP registration reported without exposing credentials.
        sip.listener(SipEvent.Registered("200 OK"))
        waitFor("registered diagnostics") { context.diagnostics.current?.fields?.get("sip_registration") == "registered" }
        val regSnap = context.diagnostics.current!!
        assertFalse(regSnap.fields.values.any { "super-secret-sip-password" in it })

        // 2. Call with audio and NO video offer.
        sip.listener(SipEvent.Incoming("call-no-offer", "sip:door@192.0.2.10", "Front Gate", media = Media.NONE))
        waitFor("ringing") { context.diagnostics.current?.fields?.get("call_state") == "ringing" }
        sip.listener(SipEvent.Established("call-no-offer", media = Media.NONE))
        waitFor("missing offer diagnosis") { context.diagnostics.current?.fields?.get("video_diagnosis") == "no_video_offer" }
        val noOffer = context.diagnostics.current!!
        assertEquals("false", noOffer.fields["video_offered"])
        assertEquals("true", noOffer.fields["audio_established"])
        assertFalse("caller name is not leaked into diagnostics", noOffer.fields.values.any { "Front Gate" in it })
        sip.listener(SipEvent.Closed("call-no-offer", "Normal"))
        waitFor("retained after hang-up") { context.diagnostics.current?.fields?.get("call_scope") == "last" }
        assertEquals("no_video_offer", context.diagnostics.current!!.fields["video_diagnosis"])

        // 3. Call with video offer, 0 packets received.
        val recvVideo = Media(receiving = true, sending = false, canSend = false, maxPixels = 640 * 480)
        sip.listener(SipEvent.Incoming("call-no-pkts", "sip:door@192.0.2.10", "Door", media = recvVideo))
        sip.listener(SipEvent.Established("call-no-pkts", media = recvVideo))
        waitFor("no packets diagnosis") { context.diagnostics.current?.fields?.get("video_diagnosis") == "no_packets_received" }
        assertEquals("true", context.diagnostics.current!!.fields["video_offered"])
        assertEquals("0", context.diagnostics.current!!.fields["video_packets_received"])
        assertEquals(dev.glassworks.shard.ShardStatus.State.PROBLEM, context.diagnostics.current!!.state)

        // 4. Packets arrive, then fail to display (packets dropped / no surface or no rendered frame).
        sip.listener(SipEvent.VideoStats("call-no-pkts", packetsReceived = 35, packetsDropped = 35))
        waitFor("packets received recorded") { context.diagnostics.current?.fields?.get("video_packets_received") == "35" }
        assertEquals("35", context.diagnostics.current!!.fields["video_packets_dropped"])
        assertEquals("false", context.diagnostics.current!!.fields["video_first_frame_displayed"])
        assertTrue(context.diagnostics.current!!.fields["video_diagnosis"] in setOf("surface_not_attached", "packets_dropped", "display_failed"))

        // 5. Decoder configures and displays first frame -> diagnosis becomes "displayed".
        sip.listener(SipEvent.VideoSize("call-no-pkts", 1280, 720))
        sip.listener(SipEvent.VideoFrameDisplayed("call-no-pkts"))
        waitFor("first frame displayed") { context.diagnostics.current?.fields?.get("video_diagnosis") == "displayed" }
        val okSnap = context.diagnostics.current!!
        assertEquals("true", okSnap.fields["video_first_frame_displayed"])
        assertEquals("1280", okSnap.fields["video_width"])
        assertEquals("720", okSnap.fields["video_height"])
        assertEquals(dev.glassworks.shard.ShardStatus.State.OK, okSnap.state)

        sip.listener(SipEvent.Closed("call-no-pkts", "Normal"))
        shard.stop()
    }
}
