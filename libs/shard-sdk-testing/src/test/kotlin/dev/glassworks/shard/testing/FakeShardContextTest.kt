/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import android.view.View
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** The fakes behave as the panel does, and record what a shard did. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FakeShardContextTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    /** A shard that touches every host. */
    private class Busy : Shard {
        lateinit var ctx: ShardContext
        val events = ArrayList<ShardEvent>()
        var hidden = 0
        lateinit var ring: EventEntity
        override fun start(context: ShardContext) {
            ctx = context
            ring = EventEntity(context.objectId("ring"), "Ring", eventTypes = listOf("pressed"))
            context.settings.show(listOf(Setting.Switch("chime", context.words("busy.chime"), "", true, SettingEntity.NONE)))
            context.screensaver.register(object : Screensaver {
                override fun create(context: Context, media: HomeAssistantMedia): View = View(context)
                override fun onHidden() { hidden++ }
            })
        }
        override fun stop() {
            ctx.speaker.release()
            ctx.microphone.release()
        }
        override fun entities(): List<ApiEntity> = listOf(ring, ButtonEntity(ctx.objectId("wave"), "Wave") {})
        override fun onEvent(event: ShardEvent) { events += event }
    }

    @Test fun `a shard's settings, entities and events are recorded`() {
        val context = FakeShardContext(app, id = "busy")
        context.words.messages["busy.chime"] = "Chime"
        context.runShard(Busy()) { shard ->
            assertEquals("Chime", (context.settings.current.single() as Setting.Switch).title)
            assertEquals(listOf("shard_busy_ring", "shard_busy_wave"), shard.entities().map { it.objectId })
            context.sendEvent(shard.ring, "pressed")
            context.entitiesChanged()
            assertEquals(listOf("shard_busy_ring" to "pressed"), context.sentEvents)
            assertEquals(1, context.entitiesChangedCount)
        }
    }

    @Test fun `the speaker is given while something else holds it, as on a panel`() {
        val context = FakeShardContext(app)
        val shard = Busy()
        context.runShard(shard) {
            context.claimHeld(shard, Claim.Kind.SPEAKER, true)
            assertEquals("ClaimHeld(SPEAKER, true)", shard.events.last().toString())
            assertTrue(shard.ctx.speaker.take())
            shard.ctx.speaker.release()
        }
    }

    @Test fun `events reach the shard, and the context follows them`() {
        val context = FakeShardContext(app)
        val shard = Busy()
        context.runShard(shard) {
            context.languageChanged(shard, "de")
            context.settingChanged(shard, "chime", false)
            context.claimHeld(shard, Claim.Kind.MICROPHONE, true)
            context.volumeChanged(shard, 0.3f)
            context.homeAssistantConnected(shard)
            assertEquals("de", context.words.language)
            assertFalse(context.prefs.getBoolean("chime", true))
            assertFalse("another holds it", shard.ctx.microphone.take())
            assertEquals(0.3f, context.volume.level)
            assertEquals(
                listOf("LanguageChanged(de)", "SettingChanged(chime)", "ClaimHeld(MICROPHONE, true)", "VolumeGain(1.0, level 0.3)",
                    "HomeAssistantConnected(true)"),
                shard.events.map { it.toString() },
            )
        }
    }

    @Test fun `the status line keeps each change, as the panel would show it`() {
        val status = FakeShardContext(app).status
        status.show("Connected\nto 2 panels", dev.glassworks.shard.ShardStatus.State.OK)
        status.show("x".repeat(100), dev.glassworks.shard.ShardStatus.State.PROBLEM)
        status.clear()
        assertEquals(listOf("OK: Connected to 2 panels", "PROBLEM: " + "x".repeat(79) + "…", null), status.history.map { it?.toString() })
        assertNull(status.current)
    }

    @Test fun `the screensaver shows with the given media and hides once`() {
        val context = FakeShardContext(app)
        val shard = Busy()
        context.runShard(shard) {
            val media = FakeHomeAssistantMedia().apply { add("", "Beach", byteArrayOf(1, 2, 3)) }
            context.screensaver.show(app, media)
            val image = media.list("").single()
            val out = ByteArrayOutputStream()
            assertTrue(media.copy(image.id, out))
            assertEquals(3, out.size())
            assertEquals(listOf("list ", "copy ${image.id}"), media.calls)
        }
        assertEquals("hidden by runShard before the stop", 1, shard.hidden)
    }

    @Test fun `runShard fails a shard that keeps a claim or an overlay`() {
        val keeper = object : Shard {
            override fun start(context: ShardContext) {
                context.speaker.take()
                context.overlays.showText("Hi", "There", OverlayOptions(timeoutMs = 5_000))
            }
            override fun stop() {}
        }
        try {
            FakeShardContext(app).runShard(keeper)
            fail("it kept them")
        } catch (e: AssertionError) {
            assertEquals("after stop, the shard still held the speaker, an overlay (Hi)", e.message)
        }
    }

    @Test fun `a new overlay replaces the last, which hears onDismissed once`() {
        val context = FakeShardContext(app)
        var dismissed = 0
        val first = context.overlays.showText("One", "", OverlayOptions(timeoutMs = 1_000) { dismissed++ })
        context.overlays.showText("Two", "", OverlayOptions(timeoutMs = 1_000))
        assertFalse(first.isShowing)
        first.dismiss()
        assertEquals(1, dismissed)
        assertEquals("Two", context.overlays.current?.title)
    }

    @Test fun `secrets, claims and volume act as the panel's do`() {
        val context = FakeShardContext(app)
        assertTrue(context.secrets.put("key", "s3cret"))
        context.secrets.canSeal = false
        assertFalse(context.secrets.put("key", "other"))
        assertEquals("s3cret", context.secrets.get("key"))
        context.speaker.available = false
        assertFalse(context.speaker.take())
        context.volume.stepUp()
        context.volume.stepDown()
        context.volume.set(2f)
        assertEquals(listOf("up", "down", "set 2.0"), context.volume.changes)
        assertEquals(1f, context.volume.level)
        assertNull(context.prefs.getString("missing", null))
        assertTrue(context.theme.buttonHeightPx > 0)
    }

    @Test fun `peers list what other panels publish, and fail while Home Assistant can't be asked`() {
        val context = FakeShardContext(app, id = "intercom")
        assertEquals("intercom-peer/", context.peers.prefix)
        context.peers.values += "intercom-peer/v1 kitchen"
        assertEquals(listOf("intercom-peer/v1 kitchen"), context.peers.list().map { it.value })
        context.peers.reachable = false
        try {
            context.peers.list()
            fail("Home Assistant is out")
        } catch (_: java.io.IOException) {
        }
        assertEquals(2, context.peers.asks)
    }

    @Test fun `a settings button press reaches the shard only for a button the section shows`() {
        val context = FakeShardContext(app)
        val shard = object : Shard {
            val pressed = ArrayList<String>()
            override fun start(context: ShardContext) {
                context.settings.show(listOf(Setting.Button("pair", "Pair a panel", "", "Pair")))
            }
            override fun stop() {}
            override fun onEvent(event: ShardEvent) { if (event is ShardEvent.ButtonPressed) pressed += event.key }
        }
        context.runShard(shard) {
            context.pressSettingsButton(shard, "pair")
            try {
                context.pressSettingsButton(shard, "unpair")
                fail("no such button")
            } catch (e: AssertionError) {
                assertEquals("no settings button \"unpair\" in the section showing now", e.message)
            }
        }
        assertEquals(listOf("pair"), shard.pressed)
    }

    @Test fun `runShard stops a half-started shard and one whose screensaver fails to hide, keeping the first failure`() {
        var stops = 0
        val halfStarted = object : Shard {
            override fun start(context: ShardContext) {
                context.speaker.take()
                throw IllegalStateException("half started")
            }
            override fun stop() { stops++ }
        }
        val context = FakeShardContext(app)
        try {
            context.runShard(halfStarted)
            fail("its start threw")
        } catch (e: IllegalStateException) {
            assertEquals("half started", e.message)
        }
        assertEquals(1, stops)

        val badHide = object : Shard {
            override fun start(context: ShardContext) {
                context.screensaver.register(object : Screensaver {
                    override fun create(context: Context, media: HomeAssistantMedia): View = View(context)
                    override fun onHidden() = throw IllegalStateException("hide")
                })
            }
            override fun stop() {
                stops++
                throw IllegalStateException("stop")
            }
        }
        try {
            val other = FakeShardContext(app)
            other.runShard(badHide) {
                other.screensaver.show(app, FakeHomeAssistantMedia())
                throw IllegalStateException("test")
            }
            fail("the test threw")
        } catch (e: IllegalStateException) {
            assertEquals("test", e.message)
            assertEquals(listOf("hide", "stop"), e.suppressed.map { it.message })
        }
        assertEquals(2, stops)
    }

    @Test fun `a claim taken and released on another thread reads the same here`() {
        val claim = FakeShardContext(app).speaker
        val other = Thread { assertTrue(claim.take()) }
        other.start()
        other.join()
        assertTrue(claim.isHeld)
        assertEquals(1, claim.takes)
        Thread { claim.release() }.apply { start(); join() }
        assertFalse(claim.isHeld)
    }

    @Test fun `a new media listing replaces the last, so its images can no longer be copied`() {
        val media = FakeHomeAssistantMedia().apply {
            add("trips", "Beach", byteArrayOf(1))
            add("pets", "Cat", byteArrayOf(2))
        }
        val beach = media.list("trips").single()
        assertTrue(media.copy(beach.id, ByteArrayOutputStream()))
        media.list("pets")
        assertFalse("from an earlier listing", media.copy(beach.id, ByteArrayOutputStream()))
        media.reachable = false
        media.list("trips")
        media.reachable = true
        assertFalse("an unreachable listing lists nothing", media.copy(beach.id, ByteArrayOutputStream()))
    }

    @Test fun `preferences hear only changed keys, and the last put or remove for a key wins`() {
        val prefs = FakePreferences()
        val heard = ArrayList<String?>()
        prefs.registerOnSharedPreferenceChangeListener { _, key -> heard += key }
        prefs.edit().putString("a", "1").commit()
        prefs.edit().putString("a", "1").remove("missing").commit()
        assertEquals("an unchanged write and a missing key's removal are silent", listOf<String?>("a"), heard)
        prefs.edit().putString("b", "2").remove("b").commit()
        assertFalse("put, then remove", prefs.contains("b"))
        prefs.edit().remove("a").putString("a", "3").commit()
        assertEquals("remove, then put", "3", prefs.getString("a", null))
        assertEquals(listOf<String?>("a", "a"), heard)
    }

    @Test fun `assets read a folder with the panel's path rules`() {
        val root = java.nio.file.Files.createTempDirectory("assets").toFile()
        java.io.File(root, "images").mkdirs()
        java.io.File(root, "images/wave.png").writeBytes(byteArrayOf(1, 2, 3))
        java.io.File(root, "notes.txt").writeText("hi")
        java.io.File(root, ".hidden").writeText("no")
        val assets = FakeShardContext(app, assets = FakeShardAssets(root)).assets
        assertEquals(listOf("images", "notes.txt"), assets.list(""))
        assertEquals(listOf("wave.png"), assets.list("images"))
        assertEquals(emptyList<String>(), assets.list("nothing"))
        assertEquals(emptyList<String>(), assets.list("../"))
        assertEquals(listOf<Byte>(1, 2, 3), assets.open("images/wave.png").use { it.readBytes() }.toList())
        for (refused in listOf("missing.png", "../notes.txt", "/notes.txt", ".hidden", "images", "images\\wave.png")) {
            try {
                assets.open(refused).close()
                fail("$refused opened")
            } catch (expected: java.io.FileNotFoundException) {
            }
        }
        assertEquals("images/wave.png", assets.opened.first())
    }

    @Test fun `assets never follow a link, at any depth`() {
        val outside = java.nio.file.Files.createTempDirectory("outside").toFile()
        java.io.File(outside, "deep").mkdirs()
        java.io.File(outside, "deep/secret.txt").writeText("not yours")
        val root = java.nio.file.Files.createTempDirectory("assets").toFile()
        java.io.File(root, "a").mkdirs()
        val made = runCatching { java.nio.file.Files.createSymbolicLink(java.io.File(root, "a/up").toPath(), outside.toPath()) }.isSuccess
        org.junit.Assume.assumeTrue("this file system has no links", made)
        val assets = FakeShardAssets(root)
        assertEquals(emptyList<String>(), assets.list("a"))
        assertEquals(emptyList<String>(), assets.list("a/up"))
        assertEquals(emptyList<String>(), assets.list("a/up/deep"))
        for (path in listOf("a/up/deep/secret.txt", "a/up/deep")) {
            try {
                assets.open(path).close()
                fail("$path opened")
            } catch (expected: java.io.FileNotFoundException) {
            }
        }
    }

    @Test fun `assets default to the module's own folder`() {
        assertEquals(java.io.File("src/main/shard/assets"), FakeShardContext(app).assets.root)
    }

    @Test fun `a list setting is saved as the panel saves it, and a button's progress is recorded`() {
        val context = FakeShardContext(app)
        val shard = object : Shard {
            val heard = ArrayList<String>()
            override fun start(context: ShardContext) {}
            override fun stop() {}
            override fun entities(): List<ApiEntity> = emptyList()
            override fun onEvent(event: ShardEvent) { if (event is ShardEvent.SettingChanged) heard += event.key }
        }
        context.settingChanged(shard, "lights", listOf("light.porch", "say \"hi\""))
        assertEquals(listOf("light.porch", "say \"hi\""), Setting.list(context.prefs, "lights"))
        assertEquals(listOf("lights"), shard.heard)
        context.settings.progress("test", 0.5f)
        assertEquals(0.5f, context.settings.lines.getValue("test").fraction)
        context.settings.finished("test", "Done", ok = false)
        val line = context.settings.lines.getValue("test")
        assertEquals("Done", line.result)
        assertFalse(line.ok)
        assertNull(line.fraction)
    }
}
