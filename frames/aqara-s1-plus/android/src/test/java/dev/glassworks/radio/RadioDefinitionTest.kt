package dev.glassworks.radio

import dev.glassworks.s1.radio.AqaraRadio
import dev.glassworks.s1.radio.RadioHelper
import dev.glassworks.s1.frame.S1Agent
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.KioskPrefs
import dev.glassworks.s1.PanePrefs
import dev.glassworks.radio.ui.RadioFollowUp

/** Init without a root helper unless asked: `ctl.start/stop` flip init.svc.*, `ctl.restart` is recorded, other props are stored. */
internal class TestInit(helper: Boolean = false) : SysProps {
    val props = HashMap<String, String>()
    val restarts = ArrayList<String>()
    var statusOnRestart: String? = null

    init {
        for (s in AqaraRadio.ALL) props["init.svc.$s"] = "running" // stock boot state
        if (helper) {
            props[RadioHelper.PROP_SVC_STATE] = "running"
            props[RadioHelper.PROP_VERSION] = "4"
        }
    }

    override fun get(name: String) = props[name] ?: ""
    override fun set(name: String, value: String) {
        when (name) {
            "ctl.start" -> props["init.svc.$value"] = "running"
            "ctl.stop" -> props["init.svc.$value"] = "stopped"
            "ctl.restart" -> {
                restarts += value
                if (value == RadioHelper.SERVICE) statusOnRestart?.let { props[RadioHelper.PROP_STATUS] = it }
            }
            else -> props[name] = value
        }
    }
    override fun sleep(ms: Long) {}
}

/** The app's readout over a controller the test owns. */
internal class TestReadout(var controller: RadioController?, private val prefs: KioskPrefs) : RadioReadout {
    override fun controller() = controller
    override fun mode() = controller?.mode ?: RadioMode.parse(PanePrefs(org.robolectric.RuntimeEnvironment.getApplication()).radio.mode)
    override fun facts(): RadioFollowUp.Facts? = null
    override fun haBase() = prefs.haBase
    override fun panelIp() = "192.0.2.10"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadioDefinitionTest {

    @get:Rule val tmp = TemporaryFolder()

    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = KioskPrefs(app)
    private val panePrefs get() = PanePrefs(app)

    private fun controller(init: SysProps = TestInit()) = RadioController(
        S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root,
    )

    private fun definition(c: RadioController? = null) = radioDefinition(app, TestReadout(c, prefs))

    @Test
    fun aFreshPanelGetsTheStep() {
        val d = definition()
        assertFalse(d.step.done())
        assertEquals("radio mode not chosen", d.step.reason)
        assertEquals("Radio", d.step.title) // its row under Panes
        // Its card on the Panes step only says on or off; the mode is its own sub-step.
        assertFalse(d.setupChoice.on())
    }

    @Test
    fun onLeavesTheModeToTheRadiosOwnStep() {
        val d = definition(controller())
        assertNull(d.setupChoice.apply(true))
        assertFalse(d.step.done()) // the radio's sub-step under Panes still asks
    }

    @Test
    fun theFollowUpHoldsTheStepUntilContinue() {
        val d = definition()
        panePrefs.radio.mode = RadioMode.THREAD.id // the mode is applied...
        d.followUpOpen = true // ...and setup shows what to do next
        assertFalse(d.step.done())
        d.followUpOpen = false
        assertTrue(d.step.done())
    }

    @Test
    fun continueWithTheModeInEffectAnswersTheStep() {
        val d = definition(controller())
        assertFalse(d.step.done())
        assertNull(d.setupChoice.apply(false)) // Off, as it is: nothing to ask the radio
        assertTrue(d.step.done())
    }

    @Test
    fun offOnARadioInAnErrorAsksTheRadioAgain() {
        // F10: the mode is already Off, but Aqara's services wouldn't stop. Off on the Panes step must
        // not take the shortcut ("already Off") but ask the radio again, and say what it answered.
        val stuck = object : SysProps by TestInit() {
            override fun set(name: String, value: String) {} // ctl.stop does nothing: the services keep running
        }
        panePrefs.radio.mode = RadioMode.OFF.id
        val c = controller(stuck).also { it.start() }
        assertTrue(c.statusText(), c.statusText().startsWith("error"))
        val d = definition(c)
        val answer = d.setupChoice.apply(false)
        assertEquals("Try restarting the panel. The radio services didn't stop.", answer)
    }

    @Test
    fun settingsSwitchAsksBeforeOffAndOnShowsTheRoles() {
        // #63 round 2: the radio's on/off at the top right of its page.
        panePrefs.radio.mode = RadioMode.ZIGBEE_TCP.id
        val d = definition()
        val master = d.settings().single().master!!
        assertTrue(master.value())
        assertEquals("Turn the radio off?", master.confirm(false)!!.title)
        panePrefs.radio.mode = RadioMode.OFF.id
        assertNull(master.confirm(false)) // already off: nothing to ask
        assertFalse(master.value())
        var answer: String? = "unanswered"
        master.save(true) { answer = it }
        assertNull(answer)
        assertTrue(d.choosing) // on, with no role yet: the roles show, the radio stays off
        assertTrue(master.value())
    }

    @Test
    fun offWhileARoleIsStillQueuedWins() {
        // CodeRabbit on #163: the role request runs on the radio thread and sets the mode only then. Off in
        // that window read "already off", sent nothing, and the queued role started the radio after it.
        val base = TestInit(helper = true)
        val gate = java.util.concurrent.CountDownLatch(1)
        val hold = java.util.concurrent.atomic.AtomicBoolean(false)
        val props = object : SysProps by base {
            override fun get(name: String): String { if (hold.get()) gate.await(5, java.util.concurrent.TimeUnit.SECONDS); return base.get(name) }
        }
        panePrefs.radio.mode = RadioMode.OFF.id
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        val d = radioDefinition(app, TestReadout(c, prefs))
        hold.set(true) // the radio thread stalls on its next property read
        c.request(RadioMode.ZIGBEE_TCP.label, "test") // the role, queued
        assertEquals(RadioMode.OFF, c.mode) // not applied yet
        assertTrue(c.requestPending)
        val master = d.settings().single().master!!
        master.save(false) {} // Off, in that window
        hold.set(false)
        gate.countDown()
        val until = System.currentTimeMillis() + 10_000
        while ((c.requestPending || c.mode != RadioMode.OFF) && System.currentTimeMillis() < until) Thread.sleep(20)
        assertFalse(c.requestPending)
        assertEquals(RadioMode.OFF, c.mode) // Off ran after the role
    }

    @Test
    fun cantRunReadsOnlyTheRadiosCachedFacts() {
        // CodeRabbit on #163: the menu asks on the main thread; helperInstalled() may spawn getprop.
        val base = TestInit(helper = false)
        var reads = 0
        val props = object : SysProps by base { override fun get(name: String): String { reads++; return base.get(name) } }
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root)
        val d = radioDefinition(app, TestReadout(c, prefs))
        val section = d.settings().single()
        reads = 0
        assertEquals(null, section.unavailable()) // before the radio's first refresh: not known, not "can't run"
        assertEquals(0, reads)
        c.refresh()
        reads = 0
        assertEquals(RadioDefinition.NO_HELPER, section.unavailable())
        assertEquals(0, reads) // no property read on the caller's thread
    }

    @Test
    fun aRouterHostThatFailedIsAProblemInTheNav() {
        // CodeRabbit on #163: the helper says ok while its router host fails; the card said Error, the nav green.
        fun status(mode: RadioMode, text: String) = radioDefinition(app, FixedReadout(
            RadioFollowUp.Facts(mode, text, HelperFacts(true, 4), ZigbeeStack.AQARA, null, null, "http://homeassistant.local:8123", "192.0.2.10"),
        )).settings().single().status()?.kind
        // #243: the chip says Problem or Running, as on the Manage page; Off is the switch's.
        assertEquals(dev.glassworks.pane.PaneState.Kind.PROBLEM, status(RadioMode.ZIGBEE_ROUTER, "ok Zigbee router (repeater): router host error: no answer"))
        assertEquals(dev.glassworks.pane.PaneState.Kind.RUNNING, status(RadioMode.ZIGBEE_TCP, "ok Zigbee coordinator (TCP): listening on :6638"))
        assertEquals(dev.glassworks.pane.PaneState.Kind.RUNNING, status(RadioMode.ZIGBEE_TCP, "applying Zigbee coordinator (TCP)…"))
        assertEquals(null, status(RadioMode.OFF, "ok Off: Aqara radio services stopped"))
    }

    @Test
    fun theRadiosLineOnTheOverviewSaysItsRoleOnce() {
        // 2026-11-15: the Overview read "Thread router (repeater) · ok Thread router (repeater): not on a Thread network yet".
        val line = radioDefinition(app, FixedReadout(
            RadioFollowUp.Facts(RadioMode.THREAD_ROUTER, "ok Thread router (repeater): not on a Thread network yet", HelperFacts(true, 4),
                ZigbeeStack.AQARA, null, null, "http://homeassistant.local:8123", "192.0.2.10"),
        )).settings().single().status()?.detail
        assertEquals("Thread repeater · not on a Thread network yet", line)
    }

    @Test
    fun whoIsConnectedTheRadiosFirmwareAndHelperAreOnItsPage() {
        // #212, and #217: "Connected now" from the root helper's live peer.
        val pane = object : dev.glassworks.pane.Pane {
            override val id = "radio"
            override fun entities() = listOf(
                dev.glassworks.esphome.TextSensorEntity("radio_connected", "Radio connected client", get = { "Home Assistant · 192.0.2.20 · since 14:32" }),
                dev.glassworks.esphome.TextSensorEntity("radio_firmware", "Radio firmware", get = { "EmberZNet 7.4.4 · EZSP v13" }),
                dev.glassworks.esphome.TextSensorEntity("radio_helper", "Radio helper", get = { "v4 · root side ready" }),
            )
        }
        val d = radioDefinition(app, FixedReadout(null, running = false))
        val block = d.settings(pane).single().items.last() as dev.glassworks.pane.SettingsItem.Group
        assertEquals("The radio", block.title)
        assertEquals(listOf("Connected now" to "Home Assistant · 192.0.2.20 · since 14:32", "Firmware" to "EmberZNet 7.4.4 · EZSP v13", "Radio helper" to "v4 · root side ready"),
            block.items.map { (it as dev.glassworks.pane.SettingsItem.Info).let { i -> i.title() to i.detail() } })
        assertEquals("no pane, no block", d.settings().single().items.size, d.settings(null).single().items.size)
    }

    @Test
    fun connectedNowOnThePageIsReadAfreshNotFromHomeAssistantsSensor() {
        // The sensor lags up to 15 s (the radio's refresh); the page reads the controller each time it draws.
        var live = "Nobody"
        val pane = object : dev.glassworks.pane.Pane {
            override val id = "radio"
            override fun entities() = listOf(dev.glassworks.esphome.TextSensorEntity("radio_connected", "Radio connected client", get = { "Home Assistant · 192.0.2.20 · since 14:32" }))
        }
        val readout = object : RadioReadout by FixedReadout(null, running = false) {
            override fun connectedNow() = live
        }
        val row = (radioDefinition(app, readout).settings(pane).single().items.last() as dev.glassworks.pane.SettingsItem.Group).items.single() as dev.glassworks.pane.SettingsItem.Info
        assertEquals("Nobody", row.detail())
        live = "198.51.100.7 · since 14:40"
        assertEquals("198.51.100.7 · since 14:40", row.detail())
    }

    @Test
    fun aRequestThatNeverQueuedIsntPending() {
        // Verifier bd94c950: after stop() the radio thread refuses work; the count must not leak.
        val c = RadioController(S1Agent(TestInit()), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        c.stop()
        runCatching { c.request(RadioMode.OFF.label, "test") }
        assertFalse(c.requestPending)
    }

    @Test
    fun aPanelSetUpBeforeTheStepNeverSeesIt() {
        prefs.urlSetting = "http://homeassistant.local:8123/" // a saved dashboard URL is a trace of setup
        assertTrue(definition().step.done())
    }

    @Test
    fun theOneTimeCheckRunsOnce() {
        definition()
        prefs.urlSetting = "http://homeassistant.local:8123/" // set up after the first start: still asks
        assertFalse(definition().step.done())
    }

    @Test
    fun aModeChosenInHomeAssistantAnswersIt() {
        val d = definition()
        panePrefs.radio.mode = RadioMode.THREAD.id
        assertTrue(d.step.done())
        assertTrue(d.setupChoice.on())
    }

    @Test
    fun setModeOverTheChannelAnswersTheStep() {
        val c = controller().also { it.start() }
        val d = definition(c)
        assertEquals("Unknown radio mode 'nonsense'.", d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"nonsense"}""")))
        // No root helper: only Off works, and a refusal doesn't answer the step.
        val refused = d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"zigbee_tcp"}"""))
        assertTrue(refused, refused!!.contains("root helper"))
        assertFalse(d.step.done())
        assertNull(d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"off"}""")))
        assertTrue(d.step.done())
    }

    @Test
    fun keepingTheModeAnswersTheStepWithoutARestart() {
        val init = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = RadioMode.OFF.id
            props[RadioHelper.PROP_STATUS] = "ok off: Aqara radio services stopped, radio idle"
        }
        val c = controller(init).also { it.start() }
        init.restarts.clear()
        val d = definition(c)
        assertFalse(d.step.channelState()!!.getBoolean("answered"))
        assertNull(d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"off"}""")))
        assertTrue("Kiln's keep Off answers the panel's radio step", d.step.done())
        assertTrue(d.step.channelState()!!.getBoolean("answered"))
        assertEquals("the radio helper isn't restarted", emptyList<String>(), init.restarts)
    }

    @Test
    fun keepingAModeThatFailedAsksTheRadioAgain() {
        val init = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = RadioMode.OFF.id
            props[RadioHelper.PROP_STATUS] = "error off: cpcd did not stop"
        }
        val c = controller(init).also { it.start() }
        init.restarts.clear()
        val d = definition(c)
        d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"off"}"""))
        assertEquals("a failed mode is a retry, not a keep", listOf(RadioHelper.SERVICE), init.restarts)
    }

    @Test
    fun tryAgainWaitsForTheAgentsAnswerInsteadOfReadingTheOldError() {
        // The agent looks at a request a moment later. Setup and Kiln got its old error for an answer, while the radio was starting.
        val start = System.currentTimeMillis()
        val old = "error thread: cpcd socket missing"
        for ((answer, said) in listOf("ok thread: otbr-agent running" to null, "error thread: otbr-agent exited" to "error Thread border router: otbr-agent exited", old to "error Thread border router: cpcd socket missing")) {
            val init = TestInit(helper = true).apply {
                props[RadioHelper.PROP_MODE] = RadioMode.THREAD.id
                props[RadioHelper.PROP_STATUS] = old
            }
            panePrefs.radio.mode = RadioMode.THREAD.id
            // Ten times as fast, so that the one without an answer doesn't take its nine seconds.
            val c = RadioController(
                S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root,
                clock = { start + (System.currentTimeMillis() - start) * 10 },
            ).also { it.start() }
            val d = definition(c)
            val agent = Thread { Thread.sleep(300); init.props[RadioHelper.PROP_STATUS] = answer }.apply { start() }
            assertEquals(said, d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"thread"}""")))
            agent.join()
        }
    }

    @Test
    fun aWaitThatEndsOverTheOldErrorIsNoStart() {
        // The agent's words are read late (a slow getprop): the ten seconds are over while "applying" still covers the old error.
        for ((answer, said) in listOf(null to "error Thread border router: cpcd socket missing", "applying thread: waiting for otbr-agent" to null)) {
            val init = TestInit(helper = true).apply {
                props[RadioHelper.PROP_MODE] = RadioMode.THREAD.id
                props[RadioHelper.PROP_STATUS] = "error thread: cpcd socket missing"
            }
            panePrefs.radio.mode = RadioMode.THREAD.id
            val c = RadioController(
                S1Agent(init), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.root,
                clock = { 1_000_000L }, // never nine seconds later
            ).also { it.start() }
            val d = definition(c)
            val later = Thread {
                Thread.sleep(300)
                answer?.let { init.props[RadioHelper.PROP_STATUS] = it }
                Thread.sleep(700)
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
            }.apply { start() }
            assertEquals(said, d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"thread"}""")))
            later.join()
            assertTrue(c.statusText(), c.statusText().startsWith("applying Thread border router"))
        }
    }

    @Test
    fun anotherPressBeforeTheAgentAnsweredIsSentAsBefore() {
        val init = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = RadioMode.THREAD.id
            props[RadioHelper.PROP_STATUS] = "error thread: cpcd socket missing"
        }
        panePrefs.radio.mode = RadioMode.THREAD.id
        val c = controller(init).also { it.start() }
        init.restarts.clear()
        c.request(RadioMode.THREAD.label)
        assertTrue(c.statusText(), c.statusText().startsWith("applying"))
        val answers = Thread { Thread.sleep(300); init.props[RadioHelper.PROP_STATUS] = "ok thread: otbr-agent running" }.apply { start() }
        assertNull(definition(c).step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"thread"}""")))
        answers.join()
        assertEquals("on its way isn't kept: the old error still asks again", 2, init.restarts.size)
    }

    @Test
    fun keepingAModeWhileAnotherIsQueuedGoesAfterIt() {
        // Off over the channel while a role is still queued with the mode still Off: the shortcut would
        // answer "kept" and the role would start the radio after it.
        val base = TestInit(helper = true)
        val gate = java.util.concurrent.CountDownLatch(1)
        val hold = java.util.concurrent.atomic.AtomicBoolean(false)
        val props = object : SysProps by base {
            override fun get(name: String): String { if (hold.get()) gate.await(5, java.util.concurrent.TimeUnit.SECONDS); return base.get(name) }
        }
        panePrefs.radio.mode = RadioMode.OFF.id
        val c = RadioController(S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = {}, filesDir = tmp.root)
        val d = radioDefinition(app, TestReadout(c, prefs))
        hold.set(true)
        c.request(RadioMode.ZIGBEE_TCP.label, "test")
        assertEquals(RadioMode.OFF, c.mode)
        assertTrue(c.requestPending)
        val off = Thread { d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"off"}""")) }.apply { start() }
        Thread.sleep(200)
        hold.set(false)
        gate.countDown()
        off.join(20_000)
        val until = System.currentTimeMillis() + 10_000
        while ((c.requestPending || c.mode != RadioMode.OFF) && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("Off ran after the queued role", RadioMode.OFF, c.mode)
    }

    /** A radio that can be busy with something else, and what it was asked to become. */
    private inner class Slow {
        val base = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = RadioMode.ZIGBEE_TCP.id
            props[RadioHelper.PROP_STATUS] = "ok zigbee_tcp: running"
        }
        fun busyUntil(gate: java.util.concurrent.CountDownLatch) = c.afterPending { gate.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        val changes = java.util.concurrent.CopyOnWriteArrayList<String>()
        val c = RadioController(S1Agent(base), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = false, log = { if (it.startsWith("mode ")) changes += it }, filesDir = tmp.root)
        val d = radioDefinition(app, TestReadout(c, prefs)).apply { acceptMs = 300 }
        fun settled() { val end = System.nanoTime() + 10_000_000_000L; while (c.requestPending) { assertTrue(System.nanoTime() < end); Thread.sleep(10) } }
        fun starts() = base.restarts.count { it == RadioHelper.SERVICE }
    }

    /** "It didn't answer": that one is given up. Another Continue asks once more, and the radio changes once. */
    @Test
    fun aSecondContinueWaitsForTheFirstOne() {
        panePrefs.radio.mode = RadioMode.OFF.id
        val s = Slow()
        val gate = java.util.concurrent.CountDownLatch(1)
        s.busyUntil(gate)
        assertEquals("Try again in a moment. The radio didn't answer in time.", s.d.setFromSetup(RadioMode.ZIGBEE_TCP))
        s.d.acceptMs = 10_000
        var second: String? = "not yet"
        val t = Thread { second = s.d.setFromSetup(RadioMode.ZIGBEE_TCP) }.apply { start() }
        Thread.sleep(200)
        gate.countDown()
        t.join(20_000)
        assertNull(second)
        s.settled()
        assertEquals("once: ${s.changes}", 1, s.starts())
        // Back and forth with nothing changed: it stays as it is.
        s.d.stepDone = false
        assertNull(s.d.setFromSetup(RadioMode.ZIGBEE_TCP))
        s.settled()
        assertTrue("answered", s.d.stepDone)
        assertEquals("nothing is started again", 1, s.starts())
    }

    /** What somebody was told didn't work never happens later, by itself. */
    @Test
    fun whatTimedOutChangesNothingLater() {
        panePrefs.radio.mode = RadioMode.OFF.id
        val s = Slow()
        val gate = java.util.concurrent.CountDownLatch(1)
        s.busyUntil(gate)
        assertEquals("Try again in a moment. The radio didn't answer in time.", s.d.setFromSetup(RadioMode.ZIGBEE_TCP))
        assertEquals("nor for this one", "Try again in a moment. The radio didn't answer in time.", s.d.setFromSetup(RadioMode.OFF))
        gate.countDown()
        s.settled()
        assertEquals("nothing changes by itself later", emptyList<String>(), s.changes)
        assertEquals(RadioMode.OFF, s.c.mode)
        s.d.acceptMs = 10_000
        assertNull(s.d.setFromSetup(RadioMode.ZIGBEE_TCP))
        assertEquals(1, s.changes.size)
    }

    @Test
    fun withoutTheServiceTheChannelSaysSo() {
        val d = definition()
        assertEquals(
            "The radio controller isn't running yet; try again in a moment.",
            d.step.ops.getValue("set_mode").run(org.json.JSONObject("""{"mode":"off"}""")),
        )
        val s = d.step.channelState()!!
        assertEquals("off", s.getString("mode"))
        assertEquals("The radio controller isn't running yet", s.getString("status"))
        assertFalse(s.getBoolean("helper"))
        assertFalse(s.has("allowed"))
    }

    @Test
    fun aDatasetTheRadioTookIsNoError() {
        // The settings menu's dataset field: null means the radio took it. It used to show
        // "The kiosk service isn't running yet" after a dataset was stored.
        val d = definition(controller())
        assertNull(d.setDataset(DATASET))
        assertEquals("Glassworks is still starting up. Try again in a moment.", definition().setDataset(DATASET))
        assertTrue(definition(controller()).setDataset("not hex")!!.isNotEmpty())
    }

    @Test
    fun settingsWithAndWithoutTheController() {
        val running = definition(controller()).settings().single()
        assertEquals("radio", running.id)
        assertTrue(running.items.first() is dev.glassworks.pane.SettingsItem.Native)
        val stopped = definition().settings().single()
        assertTrue(stopped.items.none { it is dev.glassworks.pane.SettingsItem.Native })
    }

    private companion object {
        /** Hex the radio accepts: an active timestamp TLV only, no network key or other values. */
        const val DATASET = "0e080000000000010000"
    }
}
