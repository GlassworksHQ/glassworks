/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.os.Looper
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.immich.ImmichHttp
import dev.glassworks.shard.Setting
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.testing.FakeShardContext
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
    /** What Immich was asked. */
    private val asked = ArrayList<String>()
    /** Runs in the middle of each request. */
    @Volatile private var during: () -> Unit = {}
    private val immich = ImmichSource(
        http = { server -> ImmichHttp { r ->
            val path = r.url.removePrefix(server.api)
            val name = albums[server.host]
            synchronized(asked) { asked += path }
            during()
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

    // The panel, faked: shard-sdk-testing's context records the settings sections the shard shows.
    private val context = FakeShardContext(RuntimeEnvironment.getApplication(), id = "photos")
    private val prefs = context.prefs
    private val secrets = context.secrets
    private val sections get() = context.settings.sections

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

    @Test fun `the status line says where the photos come from, and how Immich's connection is going`() {
        val ha = FakeShardContext(RuntimeEnvironment.getApplication(), id = "photos")
        PhotosShard(immich) { worker }.also { it.start(ha); main.idle(); it.stop() }
        assertEquals("OK: photos.statusHa", ha.status.history.first().toString())

        albums["photos.example.com"] = "Trips"
        startImmich()
        assertEquals("WORKING: photos.connecting", context.status.current.toString())
        answer()
        assertEquals("no album yet", "PROBLEM: photos.chooseAlbum", context.status.current.toString())
        set(PhotoKeys.IMMICH_ALBUM, "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f")
        assertTrue(context.status.current.toString(), context.status.current.toString().startsWith("OK: photos.connected"))
        set(PhotoKeys.IMMICH_URL, "https://nowhere.example.com")
        answer()
        assertTrue(context.status.current.toString(), context.status.current.toString().startsWith("PROBLEM: photos.err"))
    }

    @Test fun `night mode is a switch in home assistant with an english name, whatever the panel's language`() {
        shard.start(context)
        main.idle()
        val night = shard.entities().single() as SwitchEntity
        assertEquals("shard_photos_night", night.objectId)
        assertEquals("Screensaver night mode", night.name)
        assertEquals(EntityCategory.CONFIG, night.category)
        assertFalse("enabled in Home Assistant", night.disabledByDefault)
        assertEquals("Off", night.shownState())
        prefs.edit().putBoolean(PhotoKeys.NIGHT, true).commit()
        assertEquals("the panel's setting shows", "On", night.shownState())
        // Home Assistant turns it off: a switch command is the entity's key and the state, which is false when left out.
        val told = context.publishStatesCount
        night.command(ProtoMessage(ByteArray(0)))
        main.idle()
        assertFalse(prefs.getBoolean(PhotoKeys.NIGHT, true))
        assertEquals("Off", night.shownState())
        assertTrue("and Home Assistant hears it", context.publishStatesCount > told)
    }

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
        assertTrue(lastNotes().toString(), lastNotes().any { it.startsWith("photos.connected") })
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
        assertTrue(lastNotes().toString(), lastNotes().any { it.startsWith("photos.connected") })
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

    @Test fun `its button looks for new albums at once, and only with immich`() {
        albums["photos.example.com"] = "Trips"
        startImmich()
        answer()
        albums["photos.example.com"] = "Summer"
        shard.onEvent(ShardEvent.ButtonPressed(PhotoKeys.REFRESH))
        main.idle()
        assertEquals(1, worker.queue.size)
        answer()
        assertTrue(albumNames().toString(), "Summer" in albumNames())
        assertEquals("the next look by itself is a quarter hour on, once", 0, after(14))
        assertEquals(1, after(1))
        set(PhotoKeys.SOURCE, PhotoKeys.HA)
        shard.onEvent(ShardEvent.ButtonPressed(PhotoKeys.REFRESH))
        main.idle()
        assertEquals(0, worker.queue.size)
    }

    /** The source is held through requests and, when they're paced, through a minute's wait. */
    @Test fun `the button never keeps the main thread waiting for a request that's running`() {
        albums["photos.example.com"] = "Trips"
        startImmich()
        answer()
        val inside = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        during = { inside.countDown(); go.await(5, TimeUnit.SECONDS) }
        val slide = Thread { immich.photo("https://photos.example.com", "k3y", "9d3e7b51-2c4a-4f6e-8b1d-0a1b2c3d4e5f", context.files, 0) { _, _ -> null } }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val from = System.nanoTime()
        shard.onEvent(ShardEvent.ButtonPressed(PhotoKeys.REFRESH))
        main.idle()
        assertTrue("it waited", System.nanoTime() - from < 1_500_000_000)
        during = {}
        go.countDown()
        slide.join(5_000)
    }

    @Test fun `many taps and changes make one connection, for what's set now`() {
        albums["photos.example.com"] = "Trips"
        startImmich()
        answer()
        asked.clear()
        repeat(5) { shard.onEvent(ShardEvent.ButtonPressed(PhotoKeys.REFRESH)) }
        main.idle()
        assertEquals("one waits", 1, worker.queue.size)
        answer()
        assertEquals("one connection", 1, asked.count { it == "/server/version" })
        asked.clear()
        for (host in listOf("a", "b", "photos")) set(PhotoKeys.IMMICH_URL, "https://$host.example.com")
        assertEquals(3, worker.queue.size)
        answer()
        assertEquals("only the last is asked", 1, asked.count { it == "/server/version" })
    }

    @Test fun `switching to home assistant stops the retries`() {
        startImmich()
        answer()
        assertEquals(1, after(1))
        set(PhotoKeys.SOURCE, PhotoKeys.HA)
        assertEquals(0, after(60))
    }
}
