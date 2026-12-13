/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.content.Context
import android.view.View
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.PanelEvent
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File
import java.nio.file.Files

/** A running shard as the device runs it: guarded calls, checked entities, the speaker claim, events mapped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardPaneTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val emitted = ArrayList<PanelEvent>()
    private val startedIds = ArrayList<String>()
    private var rebuilds = 0
    private val sent = ArrayList<Pair<String, String>>()
    private val identity = DeviceIdentity(
        name = "panel", friendlyName = "Panel", macAddress = "02:00:00:00:00:01", esphomeVersion = "2026.10.2",
        compilationTime = "test", manufacturer = "Example", model = "Test", voiceFeatures = 0,
    )
    private val services = ShardServices(
        app, { identity }, publishStates = {}, entitiesChanged = { rebuilds++ },
        sendEvent = { e, t -> sent += e.objectId to t }, emit = { emitted += it }, started = { startedIds += it },
    )

    // Language is the process's: another test may have left a profile language, and setting the same one again fires no
    // change. Back to Android's before each test, and after.
    @Before fun resetFirst() = Language.reset()

    @After fun reset() = Language.reset()

    /** A shard whose every step the test chooses. */
    private open class TestShard : Shard {
        lateinit var ctx: ShardContext
        val events = ArrayList<ShardEvent>()
        var entityList: List<ApiEntity> = emptyList()
        var stopped = 0
        override fun start(context: ShardContext) { ctx = context; entityList = listOf(ButtonEntity(context.objectId("wave"), "Wave") {}) }
        override fun stop() { stopped++ }
        override fun entities() = entityList
        override fun onEvent(event: ShardEvent) { events += event }
    }

    private fun pane(shard: Shard, id: String = "hello"): ShardPane {
        val files = Files.createTempDirectory("shard-data").toFile()
        val words = ShardCatalog(id, mapOf("en" to mapOf("hello.title" to "Hello"), "de" to mapOf("hello.title" to "Hallo")))
        return ShardPane(
            ShardLoader.Loaded(id, shard, javaClass.classLoader!!, null), words,
            app.getSharedPreferences("shard_$id", Context.MODE_PRIVATE), File(files, "data"), services,
        )
    }

    @Test fun `it starts, its entities join, and the store hears it started`() {
        val s = TestShard()
        val p = pane(s)
        assertEquals("shard_hello", p.id)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        p.start()
        assertEquals(listOf("shard_hello_wave"), p.entities().map { it.objectId })
        assertEquals(listOf("hello"), startedIds)
        assertEquals("Hello", s.ctx.words("hello.title"))
        assertEquals(identity, s.ctx.device)
        assertTrue(s.ctx.files.isDirectory)
        p.stop()
        assertEquals(1, s.stopped)
    }

    @Test fun `a start that throws doesn't count, and the panel carries on`() {
        val p = pane(object : TestShard() { override fun start(context: ShardContext) = throw IllegalStateException("broken") })
        p.start()
        assertEquals(emptyList<String>(), startedIds)
        assertEquals(emptyList<ApiEntity>(), p.entities())
    }

    @Test fun `a start that takes the speaker and then throws lets go of it, and its stop runs`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                ctx = context
                context.speaker.take()
                throw IllegalStateException("half started")
            }
        }
        val p = pane(s)
        p.start()
        assertEquals(1, s.stopped)
        assertFalse(s.ctx.speaker.isHeld)
        assertEquals(listOf(PanelEvent.SpeakerClaimed(true, "shard:hello"), PanelEvent.SpeakerClaimed(false, "shard:hello")), emitted)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        assertEquals(emptyList<String>(), startedIds)
    }

    @Test fun `what the panel said before the start reaches the shard right after it`() {
        val s = TestShard()
        val p = pane(s)
        p.onEvent(PanelEvent.SpeakerClaimed(true, "")) // voice speaking
        p.onEvent(PanelEvent.VolumeGain(0.4f))
        assertEquals("not running yet", emptyList<ShardEvent>(), s.events)
        p.start()
        assertTrue((s.events[0] as ShardEvent.SpeakerHeld).held)
        assertEquals(0.4f, (s.events[1] as ShardEvent.VolumeGain).gain)
    }

    @Test fun `a setting whose entity changes, with the same id, lists the entities again`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(Setting.Switch("chime", "Chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
            }
        }
        val p = pane(s)
        p.start()
        s.ctx.settings.show(listOf(Setting.Switch("chime", "Doorbell chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
        assertEquals(1, rebuilds)
        assertEquals("Doorbell chime", p.entities().single { it.objectId == "shard_hello_chime" }.name)
        // The same definition again: nothing to tell Home Assistant.
        s.ctx.settings.show(listOf(Setting.Switch("chime", "Doorbell chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
        assertEquals(1, rebuilds)
    }

    @Test fun `a throwing callback is logged and skipped`() {
        val p = pane(object : TestShard() {
            override fun onEvent(event: ShardEvent) = throw IllegalStateException("boom")
            override fun stop() = throw IllegalStateException("boom")
        })
        p.start()
        p.onEvent(PanelEvent.VolumeGain(0.5f))
        p.stop()
    }

    @Test fun `entities outside its namespace refuse the shard, alone`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) { ctx = context; entityList = listOf(ButtonEntity("restart", "Restart") {}) }
        }
        val p = pane(s)
        p.start()
        assertNotNull(p.refusal)
        assertEquals(emptyList<ApiEntity>(), p.entities())
        assertEquals("stopped when refused", 1, s.stopped)
    }

    @Test fun `the speaker claim is the panel's, and others' claims reach the shard as SpeakerHeld`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        assertTrue(s.ctx.speaker.take())
        assertTrue(s.ctx.speaker.isHeld)
        assertEquals(PanelEvent.SpeakerClaimed(true, "shard:hello"), emitted.single())
        // Its own claim, coming back through the device, isn't news to it.
        p.onEvent(PanelEvent.SpeakerClaimed(true, "shard:hello"))
        assertEquals(emptyList<ShardEvent>(), s.events)
        p.onEvent(PanelEvent.SpeakerClaimed(true, "")) // voice
        p.onEvent(PanelEvent.SpeakerClaimed(true, "video"))
        p.onEvent(PanelEvent.SpeakerClaimed(false, ""))
        p.onEvent(PanelEvent.SpeakerClaimed(false, "video"))
        assertEquals(listOf(true, false), s.events.map { (it as ShardEvent.SpeakerHeld).held })
        // Stopping lets go.
        p.stop()
        assertEquals(PanelEvent.SpeakerClaimed(false, "shard:hello"), emitted.last())
    }

    @Test fun `panel events arrive as the SDK's own`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        p.onEvent(PanelEvent.VolumeGain(0.25f))
        p.onEvent(PanelEvent.HomeAssistantSubscribed(null, authenticated = true))
        p.onEvent(PanelEvent.TimerFinished("tea")) // not for shards
        assertEquals(0.25f, (s.events[0] as ShardEvent.VolumeGain).gain)
        assertTrue((s.events[1] as ShardEvent.HomeAssistantConnected).authenticated)
        assertEquals(2, s.events.size)
        // Language tells its listeners only when it moves from a language it has worked out: as on a panel, where the
        // shell has read it long before.
        assertEquals("en", Language.current)
        Language.setProfile("de")
        assertEquals("de", (s.events.last() as ShardEvent.LanguageChanged).language)
        assertEquals("Hallo", s.ctx.words("hello.title"))
    }

    @Test fun `a CONFIG setting becomes an entity, and Home Assistant's change reaches the shard`() {
        val s = object : TestShard() {
            override fun start(context: ShardContext) {
                super.start(context)
                context.settings.show(listOf(Setting.Switch("chime", "Chime", "", true, SettingEntity.DISABLED_BY_DEFAULT)))
            }
        }
        val p = pane(s)
        p.start()
        assertEquals(listOf("shard_hello_wave", "shard_hello_chime"), p.entities().map { it.objectId })
        // Changing the section's entities while running rebuilds the device's list.
        s.ctx.settings.show(emptyList())
        assertEquals(listOf("shard_hello_wave"), p.entities().map { it.objectId })
        assertEquals(1, rebuilds)
    }

    @Test fun `the microphone is refused until step 5, and overlays are logged and dismissed`() {
        val s = TestShard()
        val p = pane(s)
        p.start()
        assertFalse(s.ctx.microphone.take())
        var dismissed = false
        val o = s.ctx.overlays.show(View(app), wakeScreen = true) { dismissed = true }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dismissed)
        assertFalse(o.isShowing)
    }

    @Test fun `events go only to the shard's own event entities`() {
        val s = object : TestShard() {
            lateinit var ring: EventEntity
            override fun start(context: ShardContext) {
                ctx = context
                ring = EventEntity(context.objectId("ring"), "Ring", eventTypes = listOf("pressed"))
                entityList = listOf(ring)
            }
        }
        val p = pane(s)
        p.start()
        s.ctx.sendEvent(s.ring, "pressed")
        s.ctx.sendEvent(EventEntity("shard_other_ring", "Ring", eventTypes = listOf("pressed")), "pressed")
        assertEquals(listOf("shard_hello_ring" to "pressed"), sent)
    }
}
