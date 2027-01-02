/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio

import dev.glassworks.s1.radio.RadioHelper
import android.content.Context
import dev.glassworks.platform.AppBuild
import android.app.Application
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.PanelEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HaThreadClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.ThreadFetch
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.radio.ui.RadioFollowUp
import java.net.InetAddress
import org.json.JSONObject
import org.junit.Assert.assertFalse

/** A panel with a v4 root helper; `setprop` is stored, nothing runs. Documentation addresses only (RFC 5737). */
private class HelperProps : SysProps {
    val props = HashMap<String, String>().apply {
        this[RadioHelper.PROP_SVC_STATE] = "running"
        this[RadioHelper.PROP_VERSION] = RadioReports.BUNDLE_VERSION.toString()
    }
    override fun get(name: String) = props[name] ?: ""
    override fun set(name: String, value: String) { props[name] = value }
    override fun sleep(ms: Long) {}
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadioPaneTest {
    @get:Rule val tmp = TemporaryFolder()

    private val app = RuntimeEnvironment.getApplication()
    private val running = RunningRadio()
    private val props = HelperProps()
    private val allow = MemoryAllowStore()
    private var stored: String? = "thread_router"
    private var published = 0
    /** The controller's onChange: what makes the app publish its states to Home Assistant. */
    private var changed = 0
    /** 2026-11-15 14:40 UTC. */
    private var now = 1_794_753_600_000L

    private val pane by lazy {
        val ctx = PaneContext(
            app, { app.getSharedPreferences("radio-test", Context.MODE_PRIVATE) },
            DeviceIdentity(
                name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
            ),
            publishStates = { published++ }, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val controller = RadioController(
            s1Agent(props), load = { stored }, store = { stored = it }, inline = true, log = {},
            filesDir = tmp.root, allow = allow, clock = { now }, onChange = { changed++ },
        )
        RadioPane(ctx, running, panelIp = { null }, agent = s1Agent(props), radio = controller)
    }

    private fun entity(objectId: String): ApiEntity = pane.entities().first { it.objectId == objectId }

    private fun command(objectId: String, value: String) =
        entity(objectId).command(ProtoMessage(ProtoWriter().string(2, value).toByteArray()))

    @After fun tearDown() = pane.stop()

    @Test fun onlyAnAuthenticatedHomeAssistantSetsWhoMayReachTheRadio() {
        pane.onEvent(PanelEvent.HomeAssistantSubscribed(InetAddress.getByName("192.0.2.10"), authenticated = false))
        assertNull(allow.haV4)

        pane.onEvent(PanelEvent.HomeAssistantSubscribed(InetAddress.getByName("192.0.2.11"), authenticated = true))
        assertEquals("192.0.2.11", allow.haV4)
        assertEquals("192.0.2.11", props.get(RadioHelper.PROP_ALLOW))
    }

    /** The panel's place, which a move ends: the address goes in the same step. */
    private var place = 0
    private fun subscribed(address: String, answered: () -> Unit = {}): PanelEvent {
        val then = place
        return PanelEvent.HomeAssistantSubscribed(InetAddress.getByName(address), authenticated = true) { (place == then).also { answered() } }
    }
    private fun moves() { place++; allow.haV4 = null }

    @Test fun whoeverHadThePanelBeforeIsNotKeptAfterAMove() {
        // Its subscription was on its way to the radio's thread when the panel moved.
        pane.onEvent(subscribed("192.0.2.10"))
        val late = subscribed("192.0.2.10")
        moves()
        pane.onEvent(late)
        pane.onEvent(PanelEvent.HomeLeft)
        assertNull(allow.haV4)
        assertEquals("", props.get(RadioHelper.PROP_ALLOW))
        // The next one is, and an old one that comes even later doesn't take its place.
        pane.onEvent(subscribed("192.0.2.20"))
        pane.onEvent(late)
        pane.onEvent(PanelEvent.HomeLeft)
        assertEquals("192.0.2.20", allow.haV4)
        assertEquals("192.0.2.20", props.get(RadioHelper.PROP_ALLOW))
    }

    @Test fun aMoveWhileTheAddressIsSavedForgetsItToo() {
        var moved = false
        // The radio hears that the address still counts, and the panel moves before it's saved.
        pane.onEvent(subscribed("192.0.2.10") { if (!moved) { moved = true; moves() } })
        pane.onEvent(PanelEvent.HomeLeft)
        assertNull(allow.haV4)
        assertEquals("", props.get(RadioHelper.PROP_ALLOW))
    }

    @Test fun aSetupRequestThatWasGivenUpIsNoSuccess() {
        // Time's up, and the worker gets its turn before that is written down: nothing was sent.
        val d = RadioDefinition(RadioPrefs(app.getSharedPreferences("radio-given-up", Context.MODE_PRIVATE)), { false }, readout(), RunningRadio())
        val a = d.Attempt(RadioMode.ZIGBEE_TCP)
        assertTrue(a.wanted.giveUp())
        a.start()
        val end = System.nanoTime() + 5_000_000_000L
        while (!a.over()) { assertTrue(System.nanoTime() < end); Thread.sleep(10) }
        assertEquals(dev.glassworks.radio.ui.RadioSetupScreen.DIDNT_ANSWER, a.problem)
    }

    /** Of a panel whose radio doesn't run: nothing may be asked of it here. */
    private fun readout() = object : RadioReadout {
        override fun controller(): RadioController? = null
        override fun mode() = RadioMode.OFF
        override fun facts() = null
        override fun haBase(): String? = null
        override fun panelIp(): String? = null
    }

    @Test fun everyControlThatChangesTheRadioNeedsTheKey() {
        // A panel with no key yet talks plaintext to anyone on the LAN (#847): only the sensors stay open.
        val controls = listOf(
            "radio_mode", "radio_allowed_clients", "zigbee_stack", "radio_firmware_image", "radio_firmware_flash",
            "zigbee_router_join", "zigbee_router_leave", "thread_leave", "thread_join_ha", "thread_dataset",
        )
        assertEquals(controls.map { it to true }, controls.map { it to entity(it).authOnly })
        val open = pane.entities().filter { !it.authOnly }.map { it.objectId }
        assertEquals(listOf("radio_status", "radio_connected", "radio_helper", "radio_firmware", "thread_join"), open)
    }

    @Test fun theRadioModeSelectGoesToTheController() {
        assertEquals(RadioMode.THREAD_ROUTER, pane.radio.mode)

        command("radio_mode", RadioMode.OFF.label)

        assertEquals(RadioMode.OFF, pane.radio.mode)
        assertEquals("off", stored)
    }

    @Test fun allowedClientsGoToTheControllerAndArePublished() {
        command("radio_allowed_clients", "198.51.100.23")

        assertEquals("198.51.100.23", pane.radio.allowedClients())
        assertEquals("198.51.100.23", allow.explicit)
        assertEquals(1, published)
    }

    /** The coordinator, Home Assistant last seen at 192.0.2.20, the panel's clock in UTC. */
    private fun connectedNow(peer: String?, mode: String = "zigbee_tcp"): String {
        stored = mode
        allow.haV4 = "192.0.2.20"
        peer?.let { props.props[RadioHelper.PROP_PEER] = it }
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try { return pane.radio.connectedNow() } finally { java.util.TimeZone.setDefault(zone) }
    }

    @Test fun connectedNowNamesHomeAssistantAndSaysSinceWhen() {
        // 2026-11-15 14:32:10 UTC
        assertEquals("Home Assistant · 192.0.2.20 · since 14:32", connectedNow("192.0.2.20 1794753130"))
    }

    @Test fun connectedNowShowsAnotherClientByItsAddressAndTheDayWhenNotToday() {
        // 2026-11-14 09:05 UTC, an IPv6 client as the helper writes it
        assertEquals("2001:db8::20 · since 14 Nov 09:05", connectedNow("2001:db8:0:0:0:0:0:20 1794647100"))
        assertEquals("The panel itself · 127.0.0.1 · since 14 Nov 09:05", connectedNow("127.0.0.1 1794647100"))
    }

    @Test fun connectedNowSaysNobodyAndWhenItDoesNotKnow() {
        assertEquals("Nobody", connectedNow("none"))
        props.props.remove(RadioHelper.PROP_PEER)
        assertEquals("a helper from before #217", "Not known (the root helper doesn't report it yet)", connectedNow(null))
        assertEquals("Not known (the root helper doesn't report it yet)", connectedNow("192.0.2.20 soon"))
    }

    @Test fun onlyTheCoordinatorHasAClient() {
        assertEquals("Only the Zigbee coordinator takes a client", connectedNow("192.0.2.20 1794753130", mode = "thread_router"))
    }

    @Test fun homeAssistantGetsOnlyWhatARefreshSaw() {
        // CodeRabbit on #391: a publish between refreshes must not send a client the change check never saw,
        // or its leaving would never be published.
        connectedNow("none")
        pane.radio.refresh()
        val sensor = entity("radio_connected")
        assertEquals("Nobody", sensor.shownState())
        props.props[RadioHelper.PROP_PEER] = "198.51.100.7 1794753130"
        assertEquals("a publish before the refresh still says Nobody", "Nobody", sensor.shownState())
        pane.radio.refresh()
        assertTrue(sensor.shownState().orEmpty(), sensor.shownState().orEmpty().startsWith("198.51.100.7 · since "))
        val before = changed
        props.props[RadioHelper.PROP_PEER] = "none"
        pane.radio.refresh()
        assertEquals("its leaving is published", before + 1, changed)
        assertEquals("Nobody", sensor.shownState())
    }

    @Test fun aNewClientIsPublishedToHomeAssistantOnTheNextRefresh() {
        connectedNow("none")
        pane.radio.refresh()
        val before = changed
        props.props[RadioHelper.PROP_PEER] = "198.51.100.7 1794753130"
        pane.radio.refresh()
        assertEquals(before + 1, changed)
        pane.radio.refresh()
        assertEquals("nothing new, nothing published", before + 1, changed)
    }

    @Test fun whileItRunsTheAppReachesTheControllerAndThreadJoinDeliversToIt() {
        pane.start()
        assertSame(pane.radio, running.controller)
        assertNotNull(HaAuth.threadJoin.deliver)

        val before = published
        HaAuth.threadJoin.arm()
        HaAuth.threadJoin.disarm()
        assertEquals("a Thread join change is published", before + 2, published)

        pane.stop()
        assertNull(running.controller)
        assertNull(HaAuth.threadJoin.deliver)
    }

    @Test fun stopLeavesAThreadJoinDeliveryItDidNotSet() {
        val other: (ThreadFetch.Ok) -> String? = { null }
        HaAuth.threadJoin.deliver = other
        try {
            pane.stop()
            assertSame(other, HaAuth.threadJoin.deliver)
        } finally {
            HaAuth.threadJoin.deliver = null
        }
    }

    /** As setup and Kiln have it: the join they begin, over this pane's radio. The network work runs when the test says so. */
    private val queued = ArrayList<Runnable>()
    private val join = ThreadJoin(
        client = HaThreadClient { object : HaSocket {
            private val inbox = ArrayDeque(listOf("""{"type":"auth_required"}"""))
            override fun send(text: String) {
                val m = JSONObject(text)
                val id = m.optInt("id")
                inbox += when (m.getString("type")) {
                    "auth" -> """{"type":"auth_ok"}"""
                    "thread/list_datasets" -> """{"id":$id,"type":"result","success":true,"result":{"datasets":[{"dataset_id":"B","network_name":"Example-Thread","channel":15,"preferred":true}]}}"""
                    else -> """{"id":$id,"type":"result","success":true,"result":{"tlv":"$TLV"}}"""
                }
            }
            override fun receive(): String? = inbox.removeFirstOrNull()
            override fun close() {}
        } },
        tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = error("no token calls")
            override fun get(url: String, maxBytes: Int) = error("no GET")
        }),
        haBase = { "http://homeassistant.local:8123" }, panelToken = { done -> done("PANEL-TOKEN") }, exec = { queued += it },
    )

    private fun definition() = RadioDefinition(RadioPrefs(app.getSharedPreferences("radio-test", Context.MODE_PRIVATE)), { false }, object : RadioReadout {
        override fun controller() = pane.radio
        override fun mode() = pane.radio.mode
        override fun facts() = RadioFollowUp.Facts(pane.radio.mode, "ok thread_router: ready to join", HelperFacts(true, 4),
            ZigbeeStack.AQARA, pane.radio.threadStored(), null, haBase(), panelIp())
        override fun haBase() = "http://homeassistant.local:8123"
        override fun panelIp() = "192.0.2.10"
    }, running, threadJoin = { join }, signedIn = { true })

    private val dataset get() = java.io.File(tmp.root, RadioHelper.DATASET_FILE)

    /** Setup, where somebody picked "Join the network you have": the radio is ready, and Home Assistant hasn't answered yet. */
    private fun automaticJoin(): RadioDefinition {
        props.props[RadioHelper.PROP_THREAD_STORED] = "no"
        props.props[RadioHelper.PROP_MODE] = RadioMode.THREAD_ROUTER.id
        props.props[RadioHelper.PROP_STATUS] = "ok thread_router: ready to join: waiting for a Thread dataset"
        pane.start()
        join.deliver = HaAuth.threadJoin.deliver
        val d = definition()
        val card = object : SetupCard, SetupHost {
            lateinit var go: () -> Unit
            override val preview = false
            override fun redraw() {}
            override fun next() = error("the follow-up stays")
            override fun title(text: String) {}
            override fun body(text: String?) {}
            override fun status(text: String?, tone: SetupCard.Tone) {}
            override fun qr(url: String?) {}
            override fun content(view: android.view.View?) {}
            override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) { go = onClick }
            override fun secondary(text: String?, onClick: () -> Unit) {}
            override fun tightButtons() {}
        }
        val screen = d.step.screen(app, card)
        screen.bind(card, true)
        card.go()
        val until = System.nanoTime() + 10_000_000_000L
        while (!d.followUpOpen && System.nanoTime() < until) {
            Thread.sleep(10)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
        }
        assertTrue(d.followUpOpen)
        screen.bind(card, false)
        assertEquals(1, queued.size)
        return d
    }

    @Test fun aNetworkStoredDuringAnAutomaticJoinIsLeftAlone() {
        val d = automaticJoin()
        props.props[RadioHelper.PROP_THREAD_STORED] = "yes"
        pane.radio.refresh()
        assertEquals(true, pane.radio.threadStored())
        queued.single().run()
        assertFalse("the late answer must not be handed to the helper", dataset.exists())
        assertTrue(join.state is ThreadJoin.State.Idle)
        queued.clear()
        d.run(RadioFollowUp.Request.Act(RadioFollowUp.Action.THREAD_JOIN_HA), "settings", {}, {})
        queued.single().run()
        assertTrue("an explicit join is still allowed", dataset.exists())
    }

    @Test fun aDatasetEnteredDuringAnAutomaticJoinIsLeftAloneBeforeTheHelperTakesIt() {
        val d = automaticJoin()
        assertNull(d.setDataset(OTHER_TLV))
        pane.radio.refresh()
        assertEquals("the helper hasn't said anything yet", false, pane.radio.threadStored())
        queued.single().run()
        assertEquals(OTHER_TLV, dataset.readText())
        assertTrue(join.state is ThreadJoin.State.Idle)
        // The helper doesn't take it: it's still what somebody entered.
        now += 10 * 60_000L
        pane.radio.refresh()
        assertEquals(RadioController.ThreadHandOff.NOT_TAKEN, pane.radio.threadHandOff())
        assertFalse(running.joinWanted!!())
        queued.clear()
        d.run(RadioFollowUp.Request.Act(RadioFollowUp.Action.THREAD_JOIN_HA), "settings", {}, {})
        queued.single().run()
        assertEquals("an explicit join is still allowed", TLV, dataset.readText())
    }

    @Test fun aJoinThatIsStillWantedReachesTheRadio() {
        pane.start()
        join.deliver = HaAuth.threadJoin.deliver
        assertNull(definition().joinThread())
        queued.forEach(Runnable::run)
        assertEquals(TLV, dataset.readText())
        assertTrue(join.state is ThreadJoin.State.Joined)
    }

    /** Home Assistant takes a while to answer. A mode that somebody picked meanwhile stays, and so does the network the radio has. */
    @Test fun aLateAnswerUndoesNoNewerChoice() {
        pane.start()
        join.deliver = HaAuth.threadJoin.deliver
        val d = definition()
        for ((who, picks) in listOf<Pair<String, () -> Unit>>(
            "here or in Kiln" to { d.run(RadioFollowUp.Request.Mode(RadioMode.OFF), "test", {}, {}) },
            "in Home Assistant" to { command("radio_mode", RadioMode.OFF.label); Unit },
            "and back again" to { d.run(RadioFollowUp.Request.Mode(RadioMode.OFF), "test", {}, {}); command("radio_mode", RadioMode.THREAD_ROUTER.label); Unit },
        )) {
            command("radio_mode", RadioMode.THREAD_ROUTER.label)
            assertNull(d.joinThread())
            picks()
            val mode = pane.radio.mode
            queued.forEach(Runnable::run)
            queued.clear()
            assertFalse(who, dataset.exists())
            assertEquals(who, mode, pane.radio.mode)
            assertTrue("$who, and nothing failed: ${join.state}", join.state is ThreadJoin.State.Idle)
        }
    }

    /** Home Assistant's own button takes the radio to Thread router from any mode, whatever setup asked for before. */
    @Test fun homeAssistantsButtonJoinsFromAnyMode() {
        pane.start()
        running.joinWanted = { false }
        entity("thread_join_ha").command(ProtoMessage(ByteArray(0)))
        assertNull(running.joinWanted)
        command("radio_mode", RadioMode.OFF.label)
        assertNull(HaAuth.threadJoin.deliver!!(ThreadFetch.Ok(TLV, "Example-Thread", 15)))
        assertEquals(RadioMode.THREAD_ROUTER, pane.radio.mode)
    }

    private companion object {
        /** A made-up dataset: a channel and a timestamp, no keys. */
        const val TLV = "0e080000000000010000000300000f"
        const val OTHER_TLV = "0e080000000000020000000300000b"
    }
}
