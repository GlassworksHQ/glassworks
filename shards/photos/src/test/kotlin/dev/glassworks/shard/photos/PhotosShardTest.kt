/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.immich.ImmichHttp
import dev.glassworks.shard.Claim
import dev.glassworks.shard.MediaPhotos
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.ScreensaverHost
import dev.glassworks.shard.SecretStore
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.Words
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/**
 * The shard's Immich connection on the main looper: an answer for an address changed since is dropped, and a failed
 * connection is tried again at 1, 2, 4 … minutes up to a quarter hour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotosShardTest {
    /** The connection thread, run by hand: each connection waits here until the test lets it go. */
    private class Worker : AbstractExecutorService() {
        val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue += command }
        fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
        override fun shutdown() { queue.clear() }
        override fun shutdownNow(): MutableList<Runnable> = ArrayList<Runnable>(queue).also { queue.clear() }
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private val worker = Worker()
    private val main = shadowOf(Looper.getMainLooper())

    /** Albums by host; a host missing here answers 503, which reads as no Immich there. */
    private val albums = HashMap<String, String>()
    private var calls = 0L
    private val immich = ImmichSource(
        http = { server -> ImmichHttp { r ->
            val path = r.url.removePrefix(server.api)
            val name = albums[server.host]
            when {
                name == null -> ImmichHttp.Response(503, emptyMap(), ByteArrayInputStream(ByteArray(0)))
                path == "/server/version" -> json("""{"major":3,"minor":4,"patch":2}""")
                path == "/albums" -> json("""[{"id":"9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f","albumName":"$name","assetCount":1}]""")
                else -> json("{}")
            }
        } },
        resolve = { emptyList() },
        // Each call ten minutes on, so pacing never waits.
        now = { (++calls) * 600_000L },
        sleep = {},
    )

    private fun json(s: String) = ImmichHttp.Response(200, emptyMap(), ByteArrayInputStream(s.toByteArray()))

    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("photos-test", Context.MODE_PRIVATE)
    private val secrets = object : SecretStore {
        val values = HashMap<String, String>()
        override fun get(key: String) = values[key]
        override fun put(key: String, value: String) = true.also { values[key] = value }
        override fun remove(key: String) { values.remove(key) }
    }
    private val sections = ArrayList<List<Setting>>()
    private val claim = object : Claim {
        override var isHeld = false
        override fun take() = true.also { isHeld = true }
        override fun release() { isHeld = false }
    }
    private val context = object : ShardContext {
        override val apiVersion = 1
        override val id = "photos"
        override val context: Context = RuntimeEnvironment.getApplication()
        override val prefs: SharedPreferences = this@PhotosShardTest.prefs
        override val files: File = RuntimeEnvironment.getApplication().cacheDir
        override val secrets: SecretStore = this@PhotosShardTest.secrets
        override val words = object : Words {
            override val language = "en"
            override fun invoke(key: String, vararg args: Pair<String, Any?>) = key
        }
        override val device = DeviceIdentity("panel", "Panel", "02:00:00:00:00:01", "2026.10.2", "test", "Example", "Test", 0)
        override val speaker: Claim = claim
        override val microphone: Claim = claim
        override val volume = object : PanelVolume {
            override val level = 0.5f
            override fun set(level: Float) {}
            override fun step(up: Boolean) {}
        }
        override val overlays = object : OverlayHost {
            override fun show(view: View, options: OverlayOptions): Overlay = error("no overlay in this test")
            override fun showText(title: String, message: String, options: OverlayOptions): Overlay = error("no overlay in this test")
        }
        override val screensaver = object : ScreensaverHost {
            override fun register(create: (Context, MediaPhotos) -> View, onHidden: () -> Unit) {}
        }
        override val settings = object : SettingsHost {
            override fun show(items: List<Setting>) { sections += items }
        }
        override fun entitiesChanged() {}
        override fun publishStates() {}
        override fun sendEvent(entity: EventEntity, type: String) {}
    }

    private val shard = PhotosShard(immich) { worker }

    private fun albumNames() = sections.flatMap { rows ->
        rows.filterIsInstance<Setting.Choice>().filter { it.key == PhotoKeys.IMMICH_ALBUM }.flatMap { c -> c.options.map { it.label } }
    }

    private fun lastNotes() = sections.last().filterIsInstance<Setting.Note>().map { it.text }

    private fun set(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
        shard.onEvent(ShardEvent.SettingChanged(key))
        main.idle()
    }

    /** Lets the waiting connections answer, and the main thread take their answers. */
    private fun answer() {
        worker.runAll()
        main.idle()
    }

    /** Moves the main thread's clock on by [minutes]: how many connections that started. */
    private fun after(minutes: Long): Int {
        main.idleFor(Duration.ofMinutes(minutes))
        return worker.queue.size.also { answer() }
    }

    private fun startImmich(host: String = "photos.example.com") {
        prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.IMMICH).putString(PhotoKeys.IMMICH_URL, "https://$host").commit()
        secrets.values[PhotoKeys.IMMICH_KEY] = "k3y"
        shard.start(context)
        main.idle()
    }

    @After fun stop() = shard.stop()

    @Test fun `an answer for an address changed since never reaches the settings`() {
        albums["old.example.com"] = "Old"
        albums["new.example.com"] = "New"
        startImmich("old.example.com")
        assertEquals("the first connection waits", 1, worker.queue.size)
        set(PhotoKeys.IMMICH_URL, "https://new.example.com")
        assertEquals(2, worker.queue.size)
        answer()
        assertFalse(albumNames().toString(), "Old" in albumNames())
        assertTrue(albumNames().toString(), "New" in albumNames())
        assertTrue(lastNotes().contains("photos.connected"))
    }

    @Test fun `a failed connection is tried again at 1, 2, 4 and 8 minutes, then every 15`() {
        startImmich()
        answer()
        assertTrue(lastNotes().toString(), lastNotes().any { it.startsWith("photos.err") })
        // Just short of each wait, nothing; at it, one connection, which fails again.
        for (wait in listOf(1L, 2L, 4L, 8L, 15L, 15L)) {
            main.idleFor(Duration.ofMinutes(wait).minusSeconds(1))
            assertEquals("not before $wait min", 0, worker.queue.size)
            main.idleFor(Duration.ofSeconds(1))
            assertEquals("at $wait min", 1, worker.queue.size)
            answer()
        }
    }

    @Test fun `a connection that works again resets the wait`() {
        startImmich()
        answer()
        assertEquals(1, after(1))
        assertEquals(1, after(2))
        albums["photos.example.com"] = "Trips"
        assertEquals(1, after(4))
        assertTrue(lastNotes().contains("photos.connected"))
        // Connected: the next look is a quarter hour on. It fails, and the wait starts again from a minute.
        albums.remove("photos.example.com")
        assertEquals(0, after(14))
        assertEquals(1, after(1))
        assertEquals(1, after(1))
    }

    @Test fun `a settings change resets the wait`() {
        startImmich()
        answer()
        assertEquals(1, after(1))
        assertEquals(1, after(2))
        // The next wait would be four minutes; a new key connects now, and its failure waits one minute again.
        secrets.values[PhotoKeys.IMMICH_KEY] = "n3w"
        shard.onEvent(ShardEvent.SettingChanged(PhotoKeys.IMMICH_KEY))
        main.idle()
        assertEquals(1, worker.queue.size)
        answer()
        assertEquals(1, after(1))
    }

    @Test fun `switching to home assistant stops the retries`() {
        startImmich()
        answer()
        assertEquals(1, after(1))
        set(PhotoKeys.SOURCE, PhotoKeys.HA)
        assertEquals(0, after(60))
    }
}
