package dev.glassworks.shellyxl.relay

import android.app.Application
import android.content.Context
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.shellyxl.relay.InputEvent.Companion.DOWN
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F11
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F12
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F2
import dev.glassworks.shellyxl.relay.InputEvent.Companion.KEY_F3
import dev.glassworks.shellyxl.relay.InputEvent.Companion.UP
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** An input node the test pushes events into. */
    private class FakeInput : InputEventSource {
        var onEvent: ((InputEvent) -> Unit)? = null
        override fun start(onEvent: (InputEvent) -> Unit) { this.onEvent = onEvent }
        override fun stop() { onEvent = null }
        fun push(e: InputEvent) = onEvent?.invoke(e)
    }

    private var published = 0
    private val sent = CopyOnWriteArrayList<Pair<String, String>>()

    private val ctx = PaneContext(
        RuntimeEnvironment.getApplication(), { error("no prefs") },
        DeviceIdentity(
            name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
            compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
        ),
        publishStates = { published++ }, emit = {}, entitiesChanged = {},
        sendEvent = { e, type -> sent += e.objectId to type },
        build = AppBuild("1.0.0", 10000, debug = false),
    )

    private fun node(text: String) = File(Files.createTempDirectory("strelay").toFile(), "relay1").apply { writeText(text) }
    private fun key(ms: Long, code: Int, value: Int) = InputEvent(ms * 1000, InputEvent.EV_KEY, code, value)

    @Test fun startingAndStoppingNeverWritesTheRelay() {
        for (state in listOf("0\n", "1\n")) {
            val relay = CountingRelay(node(state))
            val p = RelayPane(ctx, relay, FakeInput(), FakeInput(), poll = null)
            p.start(); p.stop(); p.start(); p.refresh(); p.stop()
            assertEquals("no write for a relay that was $state", 0, relay.writes)
            assertEquals(state, relay.file.readText())
            assertEquals(state == "0\n", p.relayOn)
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
        val p = RelayPane(ctx, relay, null, null, poll = null)
        p.start()
        val before = published
        relay.file.writeText("0\n")
        p.refresh()
        assertEquals(true, p.relayOn)
        assertEquals(before + 1, published)
        p.refresh()
        assertEquals("nothing new, nothing published", before + 1, published)
        assertEquals(0, relay.writes)
    }

    @Test fun theWallSwitchIsABinarySensor() {
        val sw = FakeInput()
        val p = RelayPane(ctx, CountingRelay(node("1\n")), sw, null, poll = null)
        p.start()
        assertNull(p.switchClosed)
        assertNull("unknown until it changes", p.switchEntity.shownState())
        sw.push(key(1, KEY_F11, DOWN)); sw.push(key(2, KEY_F11, UP))
        assertEquals(true, p.switchClosed)
        sw.push(key(3, KEY_F12, DOWN))
        assertEquals(false, p.switchClosed)
        p.stop()
        assertNull("a stopped pane hears nothing", sw.onEvent)
    }

    @Test fun theButtonsFirePressAndLongPress() {
        val buttons = FakeInput()
        val p = RelayPane(ctx, CountingRelay(node("1\n")), null, buttons, poll = null)
        p.start()
        buttons.push(key(1000, KEY_F2, DOWN)); buttons.push(key(1100, KEY_F2, UP))
        buttons.push(key(2000, KEY_F3, DOWN)); buttons.push(key(3500, KEY_F3, UP))
        assertEquals(listOf("button_2" to "press", "button_3" to "long_press"), sent.toList())
        assertEquals("Button 3: long press", p.lastPress)
    }

    @Test fun theEntitiesAreNumberedAndEverydayControls() {
        val p = RelayPane(ctx, CountingRelay(node("1\n")), null, null, poll = null)
        val e = p.entities()
        assertEquals(RelayPane.OBJECT_IDS, e.map { it.objectId })
        assertEquals(listOf("relay_1", "switch_input_1", "button_1", "button_2", "button_3", "button_4"), RelayPane.OBJECT_IDS)
        assertTrue(e[0] is SwitchEntity)
        assertTrue(e[1] is BinarySensorEntity)
        assertTrue(e.drop(2).all { it is EventEntity && it.eventTypes == listOf("press", "long_press") })
        assertTrue(e.all { it.category == EntityCategory.NONE && !it.disabledByDefault })
    }

    @Test fun thePaneSwitchIsOffByDefaultAndAConfigEntityHomeAssistantStartsDisabled() {
        val file = RuntimeEnvironment.getApplication().getSharedPreferences("relay-test", Context.MODE_PRIVATE)
        file.edit().clear().commit()
        val d = RelayDefinition(file)
        assertEquals("relay", d.id)
        assertEquals(setOf(dev.glassworks.frame.Capability.RELAY), d.requires)
        assertFalse(d.switch.on)
        val entity = d.switch.entity()
        assertEquals("relay_pane", entity.objectId)
        assertEquals(EntityCategory.CONFIG, entity.category)
        assertTrue(entity.disabledByDefault)
        d.switch.on = true
        assertTrue(file.getBoolean(RelayDefinition.KEY_ENABLED, false))
        d.switch.on = false
        assertFalse(d.switch.on)
        assertTrue("no page while the pane doesn't run", d.settings(null).isEmpty())
    }

    @Test fun thePageSaysWhatTheRelayAndSwitchAre() {
        val file = RuntimeEnvironment.getApplication().getSharedPreferences("relay-test", Context.MODE_PRIVATE)
        val p = RelayPane(ctx, CountingRelay(node("0\n")), FakeInput(), null, poll = null)
        p.start()
        val items = RelayDefinition(file).settings(p).single().items.map { it as SettingsItem.Info }
        assertEquals(listOf("Relay" to "On", "Wall switch" to "Not changed since the pane started", "Buttons" to "Home Assistant gets each press as an event"),
            items.map { it.title() to it.detail() })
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
}
