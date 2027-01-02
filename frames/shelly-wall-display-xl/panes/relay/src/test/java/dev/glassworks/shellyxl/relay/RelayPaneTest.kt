package dev.glassworks.shellyxl.relay

import android.app.Application
import android.content.Context
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelSignals
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.shellyxl.relay.InputEvent.Companion.DOWN
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F1
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F11
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F12
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F2
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F3
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F4
import dev.glassworks.shellyxl.relay.InputEvent.Companion.UP
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RelayPaneTest {
    /** A relay node in a temp file, counting writes, the way [SysfsRelayDriver] sees the real one. */
    private class CountingRelay(val file: File) : RelayDriver {
        private val real = SysfsRelayDriver(file)
        var writes = 0
        override fun read() = real.read()
        override fun write(on: Boolean): Boolean { writes++; return real.write(on) }
    }

    /** A bezel LED node in a temp file, counting writes, the way [SysfsLedDriver] sees the real one. */
    private class CountingLed(val file: File) : LedDriver {
        private val real = SysfsLedDriver(file)
        var writes = 0
        override fun read() = real.read()
        override fun write(on: Boolean): Boolean { writes++; return real.write(on) }
    }

    /** An input node the test pushes events into. */
    private class FakeInput : InputEventSource {
        var onEvent: ((InputEvent) -> Unit)? = null
        override fun start(onEvent: (InputEvent) -> Unit) { this.onEvent = onEvent }
        override fun stop() { onEvent = null }
        fun push(e: InputEvent) = onEvent?.invoke(e)
    }

    private var relisted = 0
    private var published = 0
    private val sent = CopyOnWriteArrayList<Pair<String, String>>()

    private val ctx = PaneContext(
        RuntimeEnvironment.getApplication(), { RuntimeEnvironment.getApplication().getSharedPreferences("relay-names-test", Context.MODE_PRIVATE) },
        DeviceIdentity(
            name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
            compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
        ),
        publishStates = { published++ }, emit = {}, entitiesChanged = { relisted++ },
        sendEvent = { e, type -> sent += e.objectId to type },
        build = AppBuild("1.0.0", 10000, debug = false),
    )

    private fun node(text: String) = File(Files.createTempDirectory("strelay").toFile(), "relay1").apply { writeText(text) }
    private fun leds(vararg texts: String = arrayOf("0\n", "0\n", "0\n", "0\n")): List<CountingLed> {
        val dir = Files.createTempDirectory("leds").toFile()
        return texts.mapIndexed { i, t -> CountingLed(File(dir, "gpio${147 + i}").apply { writeText(t) }) }
    }
    private fun key(ms: Long, code: Int, value: Int) = InputEvent(ms * 1000, InputEvent.EV_KEY, code, value)

    private val one = listOf("relay_1", "switch_input_1", "wall_switch_link", "relay_1_name")
    private val both = listOf("relay_1", "relay_2", "switch_input_1", "wall_switch_link", "relay_1_name", "relay_2_name")

    /** A Shelly i-series pane: two active-low test nodes, no bezel buttons, and a base that says [report]. */
    private inner class BaseRig(first: String = "1", second: String = "1", var report: String?) {
        val relay1 = CountingRelay(node(first))
        val relay2 = CountingRelay(node(second))
        val input = FakeInput()
        var asked = 0
        private val file = RuntimeEnvironment.getApplication().getSharedPreferences("wall-base", Context.MODE_PRIVATE)
        val def = RelayDefinition(file, relay1, hasButtons = false, relay2 = relay2)
        val pane = RelayPane(ctx, relay1, input, null, null, config = def.prefs, buttonCount = 0, relay2 = relay2, baseReport = { asked++; report })

        val ids get() = pane.entities().map { it.objectId }
        val numbers get() = pane.localRelays.map { it.number }
        private val items get() = def.settings(pane).single().items
        val row get() = items.filterIsInstance<SettingsItem.Info>().single { it.title() == "Wall base" }.detail()
        val note get() = items.filterIsInstance<SettingsItem.Note>().singleOrNull()?.text()
        val titles get() = items.map(SettingsChange::titleOf)
        val covers get() = def.settings(pane).single().covers
        val writes get() = relay1.writes + relay2.writes
    }

    @Test fun eachBaseListsOnlyTheRelaysItHas() {
        val unplugged = "If you change the wall base, restart the panel."
        for ((report, ids, name, note) in listOf(
            listOf("166", one, "One output", null),
            listOf("300", both, "Two outputs", null),
            listOf("400", listOf("switch_input_1"), "Dimmer", "Glassworks can't control the dimmer yet."),
            listOf("3300", listOf("switch_input_1"), "None", unplugged),
            listOf("", both, "Not detected", "Both relays stay available. $unplugged"),
            listOf("garbage", both, "Not detected", "Both relays stay available. $unplugged"),
        )) {
            val rig = BaseRig(report = report as String)
            assertEquals("$report: before it starts", ids, rig.ids)
            rig.pane.start()
            assertEquals("$report: entities", ids, rig.ids)
            assertEquals("$report: lamps", rig.ids.mapNotNull { Regex("relay_(\\d)").matchEntire(it)?.groupValues?.get(1)?.toInt() }, rig.numbers)
            assertEquals("$report: the row", name, rig.row)
            assertEquals("$report: under it", note, rig.note)
            assertEquals("$report: the page covers them", rig.ids.toSet(), rig.covers)
            assertEquals("$report: one switch each", rig.numbers.map { "Relay $it" }, rig.titles.filter { Regex("Relay \\d").matches(it) })
            assertEquals("$report: linked only to a relay", "relay_1" in rig.ids, "Link wall switch to relay" in rig.titles)
            rig.pane.stop()
            assertEquals("$report: nothing switched", 0, rig.writes)
        }
        assertEquals("known from the start, so never listed again", 0, relisted)
    }

    @Test fun theBaseIsReadNotChosen() {
        val rig = BaseRig(report = "166")
        val page = rig.def.settings(rig.pane).single()
        assertTrue(page.items.none { it is SettingsItem.Choice || it is SettingsItem.Action })
        assertNull("nothing to post", SettingsChange.find(page, "wall-base"))
        // What a build from before this had saved.
        RuntimeEnvironment.getApplication().getSharedPreferences("wall-base", Context.MODE_PRIVATE).edit().putString("wall_base", "2").commit()
        assertEquals(one, BaseRig(report = "166").ids)
    }

    @Test fun aRelayTheBaseLacksIgnoresEveryCommand() {
        for (report in listOf("166", "400", "3300")) {
            val rig = BaseRig(report = report)
            rig.pane.start()
            rig.pane.setRelay2(true)
            if (report != "166") {
                rig.pane.setRelay(true)
                rig.pane.toggleRelay()
                val before = published
                rig.input.push(key(1_000, KEY_F11, DOWN))
                assertNotNull("the wall switch still reports", rig.pane.switchClosed)
                assertEquals(before + 1, published)
                assertNull(rig.pane.relayOn)
            }
            assertEquals(report, 0, rig.writes)
            assertNull(rig.pane.relay2On)
            rig.pane.stop()
        }
    }

    @Test fun aRelayThatIsOnKeepsItsControlUntilItIsOff() {
        // "0" is on for these test nodes, "?" can't be read.
        for (live in listOf("0", "?")) {
            relisted = 0
            val rig = BaseRig(second = live, report = "166")
            rig.pane.start()
            rig.pane.refresh()
            assertEquals(both, rig.ids)
            assertEquals("One output", rig.row)
            assertEquals("A relay that's on or can't be read keeps its control until it's off.", rig.note)
            assertEquals(0, relisted)
            assertEquals("nothing switches it off by itself", 0, rig.writes)
            if (live == "0") rig.pane.setRelay2(false) else rig.relay2.file.writeText("1")
            rig.pane.refresh()
            assertEquals(one, rig.ids)
            assertNull(rig.note)
            assertEquals("Home Assistant hears it once", 1, relisted)
            // Whatever the node says now, a control that went doesn't come back while the panel runs.
            rig.relay2.file.writeText("0")
            rig.pane.refresh()
            assertEquals(one, rig.ids)
            assertEquals(1, relisted)
            rig.pane.stop()
        }
        val none = BaseRig(first = "0", report = "3300")
        assertEquals("only the one that is on", listOf(1), none.numbers)
        none.pane.setRelay(false)
        none.pane.refresh()
        assertEquals(listOf("switch_input_1"), none.ids)
    }

    @Test fun aLateAnswerFromTheFrameAgentIsTakenAndThenNoLongerAskedFor() {
        val rig = BaseRig(report = null)
        rig.pane.start()
        assertEquals("both until it's known", both, rig.ids)
        rig.report = "166"
        rig.pane.refresh()
        assertEquals(one, rig.ids)
        assertEquals(1, relisted)
        val asked = rig.asked
        repeat(5) { rig.pane.refresh() }
        assertEquals(asked, rig.asked)

        val silent = BaseRig(report = null)
        silent.pane.start()
        repeat(200) { silent.pane.refresh() }
        assertEquals("it stops asking", 25, silent.asked)
        assertEquals(both, silent.ids)
        assertEquals("Not detected", silent.row)
    }

    @Test fun aLateAnswerLeavesARelayThatIsOnItsControl() {
        // "0" is on for these test nodes, "?" can't be read.
        for (live in listOf("0", "?")) {
            relisted = 0
            val rig = BaseRig(second = live, report = null)
            rig.pane.start()
            rig.report = "166"
            rig.pane.refresh()
            assertEquals("One output", rig.row)
            assertEquals("A relay that's on or can't be read keeps its control until it's off.", rig.note)
            assertEquals(both, rig.ids)
            assertEquals(listOf(1, 2), rig.numbers)
            assertEquals("the same list as before", 0, relisted)
            assertEquals(0, rig.writes)
            rig.relay2.file.writeText("1")
            rig.pane.refresh()
            assertEquals(one, rig.ids)
            assertEquals(listOf(1), rig.numbers)
            assertEquals(1, relisted)
            assertEquals(0, rig.writes)
            rig.pane.stop()
        }
    }

    @Test fun namesStayWithTheirRelay() {
        BaseRig(report = "300").pane.names[2] = "Porch"
        assertEquals(one, BaseRig(report = "166").ids)
        assertEquals("Porch", BaseRig(report = "300").pane.localRelays.last().name())
    }

    @Test fun startingAndStoppingNeverWritesTheRelayOrLeds() {
        for (state in listOf("0\n", "1\n")) {
            val relay = CountingRelay(node(state))
            val ledDrivers = leds("1\n", "0\n", "0\n", "1\n")
            val cfg = MemoryRelayConfig(switchLinked = true, modes = listOf(ButtonMode.RELAY, ButtonMode.SWITCH, ButtonMode.BUTTON, ButtonMode.RELAY))
            val p = RelayPane(ctx, relay, FakeInput(), FakeInput(), poll = null, leds = ledDrivers, config = cfg)
            p.start(); p.stop(); p.start(); p.refresh(); p.stop()
            assertEquals("no write for a relay that was $state", 0, relay.writes)
            assertTrue("no LED writes on start/stop", ledDrivers.all { it.writes == 0 })
            assertEquals(state, relay.file.readText())
            assertEquals(state == "0\n", p.relayOn)
            assertEquals(true, p.ledOn(1))
            assertEquals(false, p.ledOn(2))
        }
    }

    @Test fun homeAssistantsCommandWritesTheInvertedValue() {
        val relay = CountingRelay(node("1\n"))
        val p = RelayPane(ctx, relay, null, null, poll = null)
        p.start()
        assertEquals(false, p.relayOn)
        p.setRelay(true)
        assertEquals("0", relay.file.readText())
        assertEquals(true, p.relayOn)
        assertEquals("On", p.relayEntity.shownState())
        p.setRelay(false)
        assertEquals("1", relay.file.readText())
        assertEquals(false, p.relayOn)
        assertEquals(2, relay.writes)
        assertTrue(published >= 2)
    }

    @Test fun aChangeFromElsewhereIsPickedUpByTheNextRead() {
        val relay = CountingRelay(node("1\n"))
        val ledDrivers = leds()
        val p = RelayPane(ctx, relay, null, null, poll = null, leds = ledDrivers)
        p.start()
        val before = published
        relay.file.writeText("0\n")
        ledDrivers[2].file.writeText("1\n")
        p.refresh()
        assertEquals(true, p.relayOn)
        assertEquals(true, p.ledOn(3))
        assertEquals(before + 1, published)
        p.refresh()
        assertEquals("nothing new, nothing published", before + 1, published)
        assertEquals(0, relay.writes)
        assertTrue(ledDrivers.all { it.writes == 0 })
    }

    @Test fun theWallSwitchTogglesTheRelayWhenLinkedAndOnlyReportsWhenDetached() {
        val sw = FakeInput()
        val relay = CountingRelay(node("1\n"))
        val cfg = MemoryRelayConfig(switchLinked = true)
        val p = RelayPane(ctx, relay, sw, null, poll = null, config = cfg)
        p.start()
        assertNull(p.switchClosed)
        assertNull("unknown until it changes", p.switchEntity.shownState())
        sw.push(key(1, KEY_F11, DOWN)); sw.push(key(2, KEY_F11, UP))
        assertEquals(true, p.switchClosed)
        assertEquals("linked: wall switch turned relay on", true, p.relayOn)
        assertEquals(1, relay.writes)

        cfg.switchLinked = false
        sw.push(key(3, KEY_F12, DOWN))
        assertEquals(false, p.switchClosed)
        assertEquals("detached: relay stayed on", true, p.relayOn)
        assertEquals(1, relay.writes)
        p.stop()
        assertNull("a stopped pane hears nothing", sw.onEvent)
    }

    @Test fun buttonModesControlLocalLedAndRelayBehaviorWithoutDroppingEvents() {
        val buttons = FakeInput()
        val relay = CountingRelay(node("1\n"))
        val ledDrivers = leds("0\n", "0\n", "0\n", "0\n")
        val cfg = MemoryRelayConfig(
            switchLinked = true,
            modes = listOf(ButtonMode.RELAY, ButtonMode.SWITCH, ButtonMode.BUTTON, ButtonMode.BUTTON),
        )
        val p = RelayPane(ctx, relay, null, buttons, poll = null, leds = ledDrivers, config = cfg)
        p.start()

        // Button 3 (Button mode): event only, LED and relay untouched
        buttons.push(key(1000, KEY_F3, DOWN)); buttons.push(key(1100, KEY_F3, UP))
        assertEquals(false, p.ledOn(3))
        assertEquals(false, p.relayOn)
        assertEquals(0, ledDrivers[2].writes)

        // Button 2 (Switch mode): short press toggles its LED locally; long press does not
        buttons.push(key(2000, KEY_F2, DOWN)); buttons.push(key(2100, KEY_F2, UP))
        assertEquals(true, p.ledOn(2))
        assertEquals("1", ledDrivers[1].file.readText())
        buttons.push(key(3000, KEY_F2, DOWN)); buttons.push(key(4500, KEY_F2, UP))
        assertEquals("long press does not toggle LED", true, p.ledOn(2))
        assertEquals("Button 2: long press", p.lastPress)

        // Button 1 (Relay mode): short press toggles relay AND mirrors relay onto Button 1 LED
        buttons.push(key(5000, KEY_F1, DOWN)); buttons.push(key(5100, KEY_F1, UP))
        assertEquals(true, p.relayOn)
        assertEquals(true, p.ledOn(1))

        // HA turning relay off also turns Button 1 LED off, leaving Button 2's switch LED on
        p.setRelay(false)
        assertEquals(false, p.relayOn)
        assertEquals(false, p.ledOn(1))
        assertEquals(true, p.ledOn(2))

        // Switching Button 4 to Relay mode syncs its LED to current relay state
        p.setRelay(true)
        p.setButtonMode(4, ButtonMode.RELAY)
        assertEquals(true, p.ledOn(4))

        // Long press on a Relay-mode button does not toggle the relay
        buttons.push(key(6000, KEY_F4, DOWN)); buttons.push(key(7200, KEY_F4, UP))
        assertEquals(true, p.relayOn)

        assertEquals(
            listOf("button_3" to "press", "button_2" to "press", "button_2" to "long_press", "button_1" to "press", "button_4" to "long_press"),
            sent.toList(),
        )
    }

    @Test fun theEntitiesAreNumberedAndConfigEntitiesRequireAuth() {
        val p = RelayPane(ctx, CountingRelay(node("1\n")), null, null, poll = null, leds = leds())
        val e = p.entities()
        assertEquals(RelayPane.OBJECT_IDS, e.map { it.objectId })
        assertEquals(
            listOf(
                "relay_1", "switch_input_1",
                "button_1", "button_2", "button_3", "button_4",
                "button_1_led", "button_2_led", "button_3_led", "button_4_led",
                "wall_switch_link",
                "button_1_mode", "button_2_mode", "button_3_mode", "button_4_mode",
                "relay_1_name",
            ),
            RelayPane.OBJECT_IDS,
        )
        assertTrue(e[0] is SwitchEntity)
        assertTrue(e[1] is BinarySensorEntity)
        assertTrue(e.subList(2, 6).all { it is EventEntity && it.eventTypes == listOf("press", "long_press") })
        assertTrue(e.subList(6, 10).all { it is SwitchEntity && it.category == EntityCategory.NONE })
        assertTrue(e[10] is SwitchEntity && e[10].category == EntityCategory.CONFIG && e[10].authOnly)
        assertTrue(e.subList(11, 15).all { it is SelectEntity && it.category == EntityCategory.CONFIG && it.authOnly })
    }

    @Test fun thePaneSwitchIsOnByDefaultAndAConfigEntityHomeAssistantStartsDisabled() {
        val file = RuntimeEnvironment.getApplication().getSharedPreferences("relay-test", Context.MODE_PRIVATE)
        file.edit().clear().commit()
        val d = RelayDefinition(file)
        assertEquals("relay", d.id)
        assertEquals(setOf(dev.glassworks.frame.Capability.RELAY), d.requires)
        assertTrue(d.switch.on)
        assertTrue("wall switch linked by default", d.prefs.switchLinked)
        assertEquals(ButtonMode.BUTTON, d.prefs.buttonMode(1))
        val entity = d.switch.entity()
        assertEquals("relay_pane", entity.objectId)
        assertEquals(EntityCategory.CONFIG, entity.category)
        assertTrue(entity.disabledByDefault)
        d.switch.on = false
        assertFalse(file.getBoolean(RelayDefinition.KEY_ENABLED, true))
        d.switch.on = true
        assertTrue(d.switch.on)
        assertTrue("no page while the pane doesn't run", d.settings(null).isEmpty())
    }

    /** The settings page's toggle switches on a thread of its own. */
    private fun SettingsItem.Switch.switchTo(on: Boolean) {
        val done = CountDownLatch(1)
        save(on) { why -> assertNull(why); done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    @Test fun thePageShowsStatusWallSwitchLinkAndFourButtonModes() {
        val file = RuntimeEnvironment.getApplication().getSharedPreferences("relay-page-test", Context.MODE_PRIVATE)
        file.edit().clear().commit()
        val d = RelayDefinition(file)
        val ledDrivers = leds()
        val p = RelayPane(ctx, CountingRelay(node("0\n")), FakeInput(), null, poll = null, leds = ledDrivers, config = d.prefs)
        p.start()
        val items = d.settings(p).single().items
        val infos = items.filterIsInstance<SettingsItem.Info>()
        assertEquals(
            listOf("Wall switch" to "Not changed since the pane started", "Buttons" to "Home Assistant gets each press as an event"),
            infos.map { it.title() to it.detail() },
        )
        assertTrue(items.none { it is SettingsItem.Choice })
        val (relay, sw) = items.filterIsInstance<SettingsItem.Switch>()
        assertTrue(relay.value())
        assertTrue("copying another panel's settings never switches this one's relay", relay.perPanel)
        relay.switchTo(false)
        assertEquals("the page's toggle switches the relay", false, p.relayOn)
        p.localRelays.single().set(true)
        assertEquals("and so does the on-screen one (#3524)", true, p.relayOn)
        assertTrue(relay.value())
        assertTrue(sw.value())
        sw.save(false) {}
        assertFalse(d.prefs.switchLinked)

        val (named, group) = items.filterIsInstance<SettingsItem.Group>()
        assertEquals("Relay names" to "Bezel buttons", named.title to group.title)
        val choices = group.items.map { it as SettingsItem.Choice }
        assertEquals(4, choices.size)
        choices[0].save(ButtonMode.RELAY.id) {}
        assertEquals(ButtonMode.RELAY, d.prefs.buttonMode(1))
        assertEquals("LED synced to relay on", true, p.ledOn(1))
    }

    /** The reader on a synthetic node: the bytes of 24-byte records, read in odd-sized chunks. */
    @Test fun theReaderDeliversARawStream() {
        val bytes = ByteArrayOutputStream().apply {
            for (e in listOf(key(1, KEY_F11, DOWN), InputEvent(1, InputEvent.EV_SYN, 0, 0), key(2, KEY_F12, DOWN))) write(InputEventDecoder.encode(e, 24))
        }.toByteArray()
        val got = CopyOnWriteArrayList<InputEvent>()
        val done = CountDownLatch(3)
        var opens = 0
        val reader = LinuxInputReader("test", { "/dev/input/event5" }, recordSize = 24, retryMs = 60_000, open = {
            if (opens++ > 0) throw IOException("gone")
            object : ByteArrayInputStream(bytes) {
                override fun read(b: ByteArray): Int = super.read(b, 0, minOf(b.size, 7))
            }
        })
        reader.start { got += it; done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        reader.stop()
        assertEquals(listOf(KEY_F11, 0, KEY_F12), got.map { it.code })
    }

    @Test fun aStoppedReaderNeverDeliversIntoANewStart() {
        val firstOpening = CountDownLatch(1)
        val allowFirstOpen = CountDownLatch(1)
        val secondDelivered = CountDownLatch(1)
        val staleEvents = CopyOnWriteArrayList<InputEvent>()
        val freshEvents = CopyOnWriteArrayList<InputEvent>()
        val staleBytes = InputEventDecoder.encode(key(1, KEY_F11, DOWN), 24)
        val freshBytes = InputEventDecoder.encode(key(2, KEY_F12, DOWN), 24)
        val opens = java.util.concurrent.atomic.AtomicInteger(0)
        val reader = LinuxInputReader("test", { "/dev/input/event5" }, recordSize = 24, retryMs = 60_000, open = {
            when (opens.getAndIncrement()) {
                0 -> {
                    firstOpening.countDown()
                    allowFirstOpen.await(5, TimeUnit.SECONDS)
                    ByteArrayInputStream(staleBytes)
                }
                1 -> ByteArrayInputStream(freshBytes)
                else -> throw IOException("gone")
            }
        })
        reader.start { staleEvents += it }
        assertTrue(firstOpening.await(5, TimeUnit.SECONDS))
        reader.stop()
        reader.start { freshEvents += it; secondDelivered.countDown() }
        allowFirstOpen.countDown()
        assertTrue(secondDelivered.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        reader.stop()
        assertTrue("stopped run must not emit after restart", staleEvents.isEmpty())
        assertEquals(listOf(KEY_F12), freshEvents.map { it.code })
    }

    @Test fun refreshDoesNotOverwriteAConcurrentSetRelay() {
        val readEntered = CountDownLatch(1)
        val finishRead = CountDownLatch(1)
        var hwState = false
        val driver = object : RelayDriver {
            override fun read(): Boolean {
                readEntered.countDown()
                check(finishRead.await(15, TimeUnit.SECONDS)) { "refresh was never released" }
                return hwState
            }
            override fun write(on: Boolean): Boolean {
                hwState = on
                return true
            }
        }
        val p = RelayPane(ctx, driver, FakeInput(), null, poll = null, leds = leds())
        val refresh = FutureTask { p.refresh() }
        val write = FutureTask { p.setRelay(true) }
        val writer = Thread(write)
        Thread(refresh).start()
        try {
            assertTrue(readEntered.await(5, TimeUnit.SECONDS))
            writer.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (writer.state != Thread.State.BLOCKED) {
                assertTrue("writer did not reach RelayPane lock", writer.isAlive && System.nanoTime() < deadline)
                Thread.sleep(1)
            }
        } finally {
            finishRead.countDown()
        }
        refresh.get(5, TimeUnit.SECONDS)
        write.get(5, TimeUnit.SECONDS)
        assertEquals("write must win over concurrent refresh", true, p.relayOn)
        assertEquals(true, hwState)
    }

    @Test fun dualRelayBaseReadsAndWritesBothRelaysIndependently() {
        val dir = Files.createTempDirectory("strelay-dual").toFile()
        val f1 = File(dir, "relay1").apply { writeText("0\n") }
        val f2 = File(dir, "relay2").apply { writeText("1\n") }
        var writes1 = 0
        var writes2 = 0
        val d1 = object : RelayDriver {
            private val real = SysfsRelayDriver(f1, SysfsRelayDriver.ACTIVE_HIGH_ON, SysfsRelayDriver.ACTIVE_HIGH_OFF)
            override fun read() = real.read()
            override fun write(on: Boolean): Boolean { writes1++; return real.write(on) }
        }
        val d2 = object : RelayDriver {
            private val real = SysfsRelayDriver(f2, SysfsRelayDriver.ACTIVE_HIGH_ON, SysfsRelayDriver.ACTIVE_HIGH_OFF)
            override fun read() = real.read()
            override fun write(on: Boolean): Boolean { writes2++; return real.write(on) }
        }
        val file = RuntimeEnvironment.getApplication().getSharedPreferences("relay-dual-test", Context.MODE_PRIVATE)
        file.edit().clear().commit()
        val def = RelayDefinition(file, relay = d1, hasButtons = false, relay2 = d2)
        val p = RelayPane(ctx, d1, FakeInput(), null, poll = null, leds = emptyList(), config = def.prefs, buttonCount = 0, relay2 = d2)

        assertEquals(
            listOf(RelayPane.RELAY_1, RelayPane.RELAY_2, RelayPane.SWITCH_INPUT_1, RelayPane.WALL_SWITCH_LINK, "relay_1_name", "relay_2_name"),
            p.entities().map { it.objectId },
        )
        assertEquals("Relay 1", p.relayEntity.name)
        assertEquals("Relay 2", p.relay2Entity!!.name)

        // Start/stop/refresh are strictly read-only on both relays.
        p.start(); p.refresh(); p.stop()
        assertEquals(0, writes1)
        assertEquals(0, writes2)
        assertEquals(false, p.relayOn)
        assertEquals(true, p.relay2On)

        // Settings page has a toggle for Relay 1 and Relay 2 and covers relay_2.
        val section = def.settings(p).single()
        val infos = section.items.filterIsInstance<SettingsItem.Info>()
        assertEquals(
            listOf("Wall base" to "Not detected", "Wall switch" to "Not changed since the pane started"),
            infos.map { it.title() to it.detail() },
        )
        val rows = section.items.filterIsInstance<SettingsItem.Switch>().take(2)
        assertEquals(listOf("Relay 1" to false, "Relay 2" to true), rows.map { it.title to it.value() })
        assertEquals("the on-screen toggles too (#3524)", listOf(1 to false, 2 to true), p.localRelays.map { it.number to it.on() })
        assertEquals(
            setOf(RelayPane.RELAY_1, RelayPane.RELAY_2, RelayPane.SWITCH_INPUT_1, RelayPane.WALL_SWITCH_LINK, "relay_1_name", "relay_2_name"),
            section.covers,
        )
        p.names[2] = "Hall"
        assertEquals("the names the outage screen shows", listOf(null, "Hall"), p.localRelays.map { it.name() })
        assertEquals(listOf("", "Hall"), def.settings(p).single().items.filterIsInstance<SettingsItem.Switch>().take(2).map { it.detail })
        p.names[2] = ""

        // Writing relay 2 changes only relay 2; writing relay 1 changes only relay 1.
        p.localRelays[1].set(false)
        assertEquals("0", f2.readText())
        assertEquals(false, p.relay2On)
        assertEquals(false, p.relayOn)
        assertEquals(0, writes1)
        assertEquals(1, writes2)

        assertTrue(rows.all { it.perPanel })
        rows[0].switchTo(true)
        assertEquals("1", f1.readText())
        assertEquals(true, p.relayOn)
        assertEquals(false, p.relay2On)
        assertEquals(1, writes1)
        assertEquals(1, writes2)

        // External change on relay 2 is picked up by refresh without writing.
        val before = published
        f2.writeText("1\n")
        p.refresh()
        assertEquals(true, p.relay2On)
        assertEquals(before + 1, published)
        assertEquals(1, writes2)
    }

    /** A pane with its nodes, for the outage tests (#3524). */
    private inner class Bench(link: Boolean = true, vararg modes: ButtonMode, led1: String = "0\n") {
        val relay = CountingRelay(node("1\n"))
        val led = leds(led1, "0\n", "0\n", "0\n")
        val buttons = FakeInput()
        val cfg = MemoryRelayConfig(link, List(4) { modes.getOrElse(it) { ButtonMode.BUTTON } })
        val p = RelayPane(ctx, relay, FakeInput(), buttons, poll = null, leds = led, config = cfg).apply { start() }
        private var ms = 0L
        fun press(code: Int = KEY_F1, holdMs: Long = 100) { buttons.push(key(ms, code, DOWN)); buttons.push(key(ms + holdMs, code, UP)); ms += 5_000 }
        fun lit(n: Int) = led[n - 1].read()
    }

    @Test fun theTopButtonSwitchesTheRelayWhileHomeAssistantIsAway() {
        for (mode in listOf(ButtonMode.BUTTON, ButtonMode.SWITCH)) {
            sent.clear()
            val b = Bench(true, mode, led1 = "1\n")
            b.p.homeAssistantAway(false)
            assertEquals("nothing is written while it is there", 0, b.led[0].writes)
            b.p.homeAssistantAway(true)
            assertEquals("$mode: the LED shows the relay, off", false, b.lit(1))
            assertEquals("the relay isn't touched", 0, b.relay.writes)
            b.press()
            assertEquals(true, b.p.relayOn)
            assertEquals(true, b.lit(1))
            b.press()
            assertEquals(false, b.p.relayOn)
            assertEquals(false, b.lit(1))
            assertTrue("no press is left to arrive late", sent.isEmpty())
            b.p.refresh(syncRelayLeds = true)
            assertEquals("Home Assistant sees the LED's own state throughout", true, b.p.ledOn(1))
            assertEquals("the saved mode stays", mode, b.cfg.buttonMode(1))
            b.p.homeAssistantAway(false)
            assertEquals("the LED goes back", true, b.lit(1))
            b.press()
            assertEquals("and so does the button", false, b.p.relayOn)
            assertEquals(listOf("button_1" to "press"), sent.toList())
        }
    }

    @Test fun onlyTheTopButtonsShortPressStandsIn() {
        val b = Bench()
        b.p.homeAssistantAway(true)
        b.press(KEY_F2)
        b.press(KEY_F1, holdMs = 1_000)
        assertEquals(0, b.relay.writes)
        assertEquals(listOf("button_2" to "press", "button_1" to "long_press"), sent.toList())
    }

    @Test fun theTopButtonKeepsItsModeWithAnotherRelayButtonOrAnUnlinkedWallSwitch() {
        for (b in listOf(Bench(true, ButtonMode.SWITCH, ButtonMode.RELAY), Bench(false, ButtonMode.SWITCH))) {
            b.p.homeAssistantAway(true)
            assertEquals(0, b.led[0].writes)
            b.press()
            assertEquals(0, b.relay.writes)
            assertEquals("Switch mode as ever", true, b.lit(1))
        }
    }

    @Test fun aSettingChangedDuringTheOutageCounts() {
        val b = Bench(true, ButtonMode.SWITCH, led1 = "1\n")
        b.p.homeAssistantAway(true)
        b.cfg.switchLinked = false; b.p.onConfigChanged()
        assertEquals("given back", true, b.lit(1))
        b.cfg.switchLinked = true; b.p.onConfigChanged()
        assertEquals(false, b.lit(1))
        b.p.setButtonMode(1, ButtonMode.RELAY)
        b.press()
        assertEquals("its own mode now", true, b.p.relayOn)
        assertEquals(listOf("button_1" to "press"), sent.toList())
        assertEquals(true, b.p.ledOn(1))
    }

    @Test fun theLedFollowsARelaySwitchedElsewhereAndAnLedCommandWaits() {
        val b = Bench()
        b.p.homeAssistantAway(true)
        b.p.localRelays.single().set(true) // the on-screen toggle
        assertEquals(true, b.lit(1))
        b.relay.file.writeText("1\n")
        b.p.refresh(syncRelayLeds = true)
        assertEquals(false, b.lit(1))
        b.p.setLed(1, true) // Home Assistant's connection is back before the panel noticed
        assertEquals(false, b.lit(1))
        assertEquals(true, b.p.ledOn(1))
        b.p.homeAssistantAway(false)
        assertEquals(true, b.lit(1))
    }

    @Test fun stoppingDuringTheOutageGivesTheLedBack() {
        val b = Bench(true, ButtonMode.SWITCH, led1 = "1\n")
        b.p.homeAssistantAway(true)
        assertEquals(false, b.lit(1))
        b.p.stop()
        assertEquals(true, b.lit(1))
        b.p.homeAssistantAway(true) // on its way while the pane stopped
        b.p.start()
        assertEquals("an old outage doesn't count", true, b.lit(1))
        b.press()
        assertEquals(0, b.relay.writes)
        b.p.toggleLed(1) // as it was: Switch mode turned it off
        b.p.homeAssistantAway(true) // still away, says the next tick
        assertEquals(false, b.lit(1))
        b.p.homeAssistantAway(false)
        assertEquals(true, b.lit(1))
        assertEquals(0, b.relay.writes)
    }

    /** An LED whose reads and writes can fail. */
    private class FlakyLed(var lit: Boolean) : LedDriver {
        var readable = true
        var writable = true
        override fun read() = lit.takeIf { readable }
        override fun write(on: Boolean): Boolean { if (writable) lit = on; return writable }
    }

    @Test fun theLedIsLeftAloneUntilItsOwnStateIsKnown() {
        val led = FlakyLed(lit = true).apply { readable = false }
        val p = RelayPane(ctx, CountingRelay(node("1\n")), null, null, poll = null, leds = listOf(led)).apply { start() }
        p.homeAssistantAway(true)
        assertEquals("nothing to go back to yet", true, led.lit)
        led.readable = true
        p.refresh(syncRelayLeds = true)
        assertEquals("now it shows the relay, off", false, led.lit)
        assertEquals(true, p.ledOn(1))
        p.homeAssistantAway(false)
        assertEquals(true, led.lit)
    }

    @Test fun theBorrowedLedCatchesUpAfterAFailedReadOrWrite() {
        var state: Boolean? = null
        val relay = object : RelayDriver {
            override fun read() = state
            override fun write(on: Boolean): Boolean { state = on; return true }
        }
        val led = FlakyLed(lit = false)
        val p = RelayPane(ctx, relay, null, null, poll = null, leds = listOf(led)).apply { start() }
        p.homeAssistantAway(true)
        state = true
        p.refresh(syncRelayLeds = true)
        assertEquals("the relay's first reading", true, led.lit)
        led.writable = false
        p.setRelay(false)
        assertEquals(true, led.lit)
        led.writable = true
        p.refresh(syncRelayLeds = true)
        assertEquals("the relay didn't change since, the LED did", false, led.lit)
    }

    @Test fun aPressNeverSwitchesTheRelayAfterTheButtonIsGivenBack() {
        val b = Bench()
        b.p.homeAssistantAway(true)
        var writes = -1
        // The wall switch is unlinked while the press is being handled.
        PanelSignals.listen(object : PanelSignals.Listener {
            override fun key(key: String, type: String) { b.cfg.switchLinked = false; b.p.onConfigChanged(); writes = b.relay.writes }
            override fun playersChanged() {}
        }, setOf(PanelSignals.Kind.KEYS))
        try { b.press() } finally { PanelSignals.listen(null, emptySet()) }
        assertEquals("nothing is switched from then on", writes, b.relay.writes)
        b.press()
        assertEquals(writes, b.relay.writes)
        assertEquals("the next press is Home Assistant's again", listOf("button_1" to "press"), sent.toList())
    }
}
