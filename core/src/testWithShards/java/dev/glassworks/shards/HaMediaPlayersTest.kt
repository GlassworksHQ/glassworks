/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Looper
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantActionResult
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaCommandResult
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Media players over ESPHome, with a Home Assistant that behaves as 2026.10 and 2026.12 do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaMediaPlayersTest {
    private val kitchen = "media_player.kitchen"

    /** Home Assistant's half: `manager.py`'s async_on_state_subscription, async_on_state_request and state events. */
    private class Ha(val saysNone: Boolean) : HomeAssistantLink {
        override var listener: HomeAssistantLink.Listener? = null
        var connected = true
        val states = HashMap<String, Map<String?, String>>()
        var followed: Set<HomeAssistantStateId> = emptySet()
        private val asked = HashSet<HomeAssistantStateId>()
        var checks = 0
        val calls = ArrayList<HomeAssistantAction>()
        var answer: ((HomeAssistantActionResult) -> Unit) -> Unit = { it(HomeAssistantActionResult(true, "")) }

        private fun tell(id: HomeAssistantStateId, value: String) { if (id in followed) listener!!.state(HomeAssistantState(id, value)) }
        private fun tellNow(id: HomeAssistantStateId) { states[id.entityId]?.get(id.attribute)?.let { tell(id, it) } }

        override fun follow(ids: Set<HomeAssistantStateId>) {
            followed = ids
            if (connected) ids.filter { asked.add(it) }.forEach(::tellNow)
        }

        /** While true, answers to a check wait for [answerNow]. */
        var slow = false
        private val waiting = ArrayList<HomeAssistantStateId>()

        override fun request(ids: List<HomeAssistantStateId>): Boolean {
            if (connected) { checks++; if (slow) waiting += ids else ids.forEach(::tellNow) }
            return connected
        }

        fun answerNow() { waiting.toList().also { waiting.clear() }.forEach(::tellNow) }

        override fun call(action: HomeAssistantAction, onResult: (HomeAssistantActionResult) -> Unit): Boolean {
            if (connected) { calls += action; answer(onResult) }
            return connected
        }

        fun set(entity: String, new: Map<String?, String>) {
            val old = states[entity].orEmpty()
            states[entity] = new
            if (!connected) return
            for (id in asked.filter { it.entityId == entity }) {
                val now = new[id.attribute]
                if (now == old[id.attribute]) continue
                if (now != null) tell(id, now) else if (saysNone) tell(id, "None")
            }
        }

        fun drop() { connected = false; asked.clear(); listener!!.available(false) }
        fun back() { connected = true; follow(followed); listener!!.available(true) }
    }

    private var wall = 1_798_124_645_000L // 2026-12-24T15:04:05Z
    private var elapsed = 1_000_000L
    private val fetched = ArrayList<String>()
    private lateinit var ha: Ha
    private lateinit var players: HaMediaPlayers

    private fun start(saysNone: Boolean = false): HaMediaPlayers.Host {
        ha = Ha(saysNone)
        players = HaMediaPlayers(ha, { picture, out, wanted -> fetched += picture; wanted().also { if (it) out.write(7) } }, elapsed = { elapsed }, wall = { wall })
        return players.Host { it() }
    }

    private fun pass(ms: Long = 500) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun <T> off(block: () -> T): T = Executors.newSingleThreadExecutor().run { submit(Callable(block)).get().also { shutdown() } }

    private val song = mapOf<String?, String>(
        null to "playing", "friendly_name" to "Kitchen speaker", "supported_features" to "16435", "media_title" to "Paper Lanterns",
        "media_artist" to "The Example Trio", "media_album_name" to "Window Seat", "media_content_type" to "music", "media_duration" to "214.5",
        "media_position" to "10", "media_position_updated_at" to "2026-12-24 15:04:05.000000+00:00",
        "entity_picture" to "/api/media_player_proxy/media_player.kitchen?token=made-up&cache=1",
    )

    @Test fun `a player's state and attributes become one state`() {
        val host = start()
        ha.set(kitchen, song)
        val heard = ArrayList<MediaPlayerState>()
        val player = host.follow(kitchen) { heard += it }
        assertEquals(MediaPlayback.UNAVAILABLE, player.state.playback)
        pass()
        val s = heard.single()
        assertEquals(MediaPlayback.PLAYING, s.playback)
        assertEquals(listOf("Kitchen speaker", "Paper Lanterns", "The Example Trio", "Window Seat", "music"), listOf(s.name, s.title, s.artist, s.album, s.contentType))
        assertEquals(214_500L, s.durationMs)
        assertEquals(MediaCommand.entries.toSet(), s.commands)
        assertTrue(s.canSeek)
        assertEquals(10_000L, s.positionMs(elapsed))
        assertEquals("it plays on by itself", 13_000L, s.positionMs(elapsed + 3_000))
        assertEquals("never past the end", 214_500L, s.positionMs(elapsed + 999_000))
        assertFalse("no address or token for the shard", s.artwork!!.contains("api"))
    }

    @Test fun `a song's artist doesn't stay for the radio, also from a Home Assistant that says nothing`() {
        for (saysNone in listOf(false, true)) {
            val host = start(saysNone)
            ha.set(kitchen, song)
            val player = host.follow(kitchen) {}
            pass()
            ha.set(kitchen, mapOf(null to "playing", "friendly_name" to "Kitchen speaker", "supported_features" to "16385", "media_title" to "Harbor FM"))
            pass()
            val s = player.state
            assertEquals("$saysNone", listOf("Harbor FM", null, null, null, null, null), listOf(s.title, s.artist, s.album, s.artwork, s.durationMs, s.positionMs(elapsed)))
            assertEquals(setOf(MediaCommand.PLAY, MediaCommand.PAUSE), s.commands)
            host.stop()
        }
    }

    @Test fun `a track change reaches the shard as one change, and asks once more, not forever`() {
        val host = start()
        ha.set(kitchen, song)
        val heard = ArrayList<MediaPlayerState>()
        host.follow(kitchen) { heard += it }
        pass()
        heard.clear()
        val checks = ha.checks
        ha.set(kitchen, song + mapOf("media_title" to "Second Song", "media_album_name" to "Doorways", "media_position" to "0"))
        pass(5_000)
        assertEquals(listOf("Second Song"), heard.map { it.title })
        assertEquals(checks + 1, ha.checks)
    }

    @Test fun `it knows where the song is with a panel clock that's wrong`() {
        for (skew in listOf(-90_000L, 0L, 90_000L)) {
            val host = start()
            wall = 1_798_124_645_000L + skew
            ha.set(kitchen, song)
            val player = host.follow(kitchen) {}
            pass()
            elapsed += 20_000; wall += 20_000
            ha.set(kitchen, song + mapOf("media_position" to "30", "media_position_updated_at" to "2026-12-24 15:04:25.000000+00:00"))
            pass()
            assertEquals("skew $skew", 30_000L, player.state.positionMs(elapsed))
            host.stop()
        }
    }

    @Test fun `setting the panel's clock doesn't move the song`() {
        for (step in listOf(3_600_000L, -3_600_000L)) {
            val host = start()
            wall = 1_798_124_645_000L - step // as after a start without a network
            ha.set(kitchen, song)
            val player = host.follow(kitchen) {}
            pass()
            ha.set(kitchen, song + mapOf("media_position" to "10.5"))
            pass()
            wall += step
            elapsed += 20_000; wall += 20_000
            ha.set(kitchen, song + mapOf("media_position" to "30", "media_position_updated_at" to "2026-12-24 15:04:25.000000+00:00"))
            pass()
            assertEquals("step $step", 30_000L, player.state.positionMs(elapsed))
            host.stop()
        }
    }

    @Test fun `a new state that comes before a check's answers takes nothing away`() {
        val host = start()
        ha.set(kitchen, song + mapOf(null to "buffering"))
        val heard = ArrayList<MediaPlayerState>()
        host.follow(kitchen) { heard += it }
        pass()
        heard.clear()
        ha.slow = true
        ha.set(kitchen, song + mapOf(null to "buffering", "media_title" to "Second Song"))
        pass(HaMediaPlayers.CHECK_MS)
        ha.set(kitchen, song + mapOf("media_title" to "Second Song"))
        pass(200)
        ha.answerNow()
        ha.slow = false
        pass(2_000)
        assertEquals(listOf("The Example Trio"), heard.map { it.artist }.distinct())
        assertEquals(MediaPlayback.PLAYING, heard.last().playback)
        val checks = ha.checks
        pass(10_000)
        assertEquals("and then it's quiet", checks, ha.checks)
    }

    @Test fun `what goes away while a check runs is noticed`() {
        val host = start()
        ha.set(kitchen, song)
        val player = host.follow(kitchen) {}
        pass()
        ha.slow = true
        ha.set(kitchen, song + mapOf("media_title" to "Second Song"))
        pass(HaMediaPlayers.CHECK_MS)
        ha.answerNow()
        ha.set(kitchen, mapOf(null to "paused", "friendly_name" to "Kitchen speaker", "media_title" to "Harbor FM"))
        ha.slow = false
        pass(2_000)
        assertEquals(listOf("Harbor FM", null, null), player.state.let { listOf(it.title, it.artist, it.artwork) })
    }

    @Test fun `a shard's mistake while it hears a result stays in the shard`() {
        start()
        var caught = 0
        val player = players.Host { try { it() } catch (_: IllegalStateException) { caught++ } }.follow(kitchen) {}
        player.send(MediaCommand.PLAY) { throw IllegalStateException("the shard's") }
        pass()
        assertEquals(1, caught)
    }

    @Test fun `a song found in the middle is placed by when Home Assistant last heard`() {
        val host = start()
        ha.set(kitchen, song)
        wall += 42_000
        val player = host.follow(kitchen) {}
        pass()
        assertEquals(52_000L, player.state.positionMs(elapsed))
        ha.set(kitchen, song + mapOf(null to "paused"))
        pass()
        assertEquals("a pause stands still", player.state.positionMs(elapsed), player.state.positionMs(elapsed + 60_000))
    }

    @Test fun `a short reconnect says nothing, a lost Home Assistant makes it unavailable, and it comes back`() {
        val host = start()
        ha.set(kitchen, song)
        val heard = ArrayList<MediaPlayback>()
        host.follow(kitchen) { heard += it.playback }
        pass()
        ha.drop(); pass(3_000); ha.back(); pass()
        assertEquals(listOf(MediaPlayback.PLAYING), heard)
        ha.drop(); pass(HaMediaPlayers.LOST_MS)
        assertEquals(MediaPlayback.UNAVAILABLE, heard.last())
        ha.back(); pass()
        assertEquals(MediaPlayback.PLAYING, heard.last())
    }

    @Test fun `a connection that drops in the middle of a check has its time to come back`() {
        val host = start()
        ha.set(kitchen, song)
        val heard = ArrayList<MediaPlayback>()
        host.follow(kitchen) { heard += it.playback }
        pass()
        ha.slow = true
        ha.set(kitchen, song + mapOf("media_title" to "Second Song"))
        pass(HaMediaPlayers.CHECK_MS)
        ha.drop()
        pass(HaMediaPlayers.LOST_MS - 1_000)
        ha.slow = false
        ha.back()
        pass()
        assertEquals(setOf(MediaPlayback.PLAYING), heard.toSet())
    }

    @Test fun `an entity that's gone is unavailable`() {
        val host = start()
        ha.set(kitchen, song)
        val player = host.follow(kitchen) {}
        pass()
        ha.drop(); ha.states.clear(); ha.back()
        pass(HaMediaPlayers.ANSWER_MS)
        assertEquals(MediaPlayback.UNAVAILABLE, player.state.playback)
        assertNull(player.state.title)
    }

    @Test fun `commands go to that player, and each result is told once`() {
        val host = start()
        val player = host.follow(kitchen) {}
        val results = ArrayList<MediaCommandResult>()
        player.send(MediaCommand.NEXT) { results += it }
        player.seek(61_500) { results += it }
        assertEquals(listOf("media_player.media_next_track", "media_player.media_seek"), ha.calls.map { it.action })
        assertEquals(mapOf("entity_id" to kitchen, "seek_position" to "61.5"), ha.calls.last().data)
        ha.answer = { it(HomeAssistantActionResult(false, "off")) }
        player.send(MediaCommand.PLAY) { results += it }
        pass(HaMediaPlayers.ACTION_MS)
        ha.answer = {} // the panel isn't allowed to perform actions
        player.send(MediaCommand.PLAY) { results += it }
        pass(HaMediaPlayers.ACTION_MS)
        ha.drop()
        player.send(MediaCommand.PLAY) { results += it }
        pass(0)
        assertEquals(listOf(MediaCommandResult.DONE, MediaCommandResult.DONE, MediaCommandResult.FAILED, MediaCommandResult.NO_ANSWER,
            MediaCommandResult.NOT_CONNECTED), results)
    }

    @Test fun `artwork is Home Assistant's own copy, only the current one, and only so often`() {
        val host = start()
        ha.set(kitchen, song + mapOf("entity_picture" to "https://images.example.com/a.jpg", "entity_picture_local" to "/api/local-a"))
        val player = host.follow(kitchen) {}
        pass()
        val first = player.state.artwork!!
        val out = ByteArrayOutputStream()
        assertTrue(off { player.copyArtwork(first, out) })
        assertEquals(1, out.size())
        ha.set(kitchen, song + mapOf("entity_picture_local" to "/api/local-b"))
        pass()
        assertNotEquals(first, player.state.artwork)
        assertFalse("the last song's", off { player.copyArtwork(first, out) })
        assertThrows(IllegalStateException::class.java) { player.copyArtwork(player.state.artwork!!, out) }
        val now = player.state.artwork!!
        off { repeat(30) { player.copyArtwork(now, out) } }
        assertEquals(HaMediaPlayers.MAX_PICTURES, fetched.size)
        assertEquals(setOf("/api/local-a", "/api/local-b"), fetched.toSet())
    }

    @Test fun `nothing is followed once every shard let go, and a second shard hears what's known`() {
        val a = start()
        val b = players.Host { it() }
        ha.set(kitchen, song)
        val first = a.follow(kitchen) {}
        pass()
        val heard = ArrayList<String?>()
        b.follow(kitchen) { heard += it.title }
        pass()
        assertEquals(listOf("Paper Lanterns"), heard)
        first.close()
        first.close()
        assertTrue(ha.followed.isNotEmpty())
        b.stop()
        assertEquals(emptySet<HomeAssistantStateId>(), ha.followed)
        ha.set(kitchen, mapOf(null to "paused"))
        pass()
        assertEquals("a stopped shard hears nothing", 1, heard.size)
        val again = a.follow(kitchen) {}
        pass()
        assertEquals("on a connection that follows it already", MediaPlayback.PAUSED, again.state.playback)
    }

    @Test fun `only media players, and eight at most`() {
        val host = start()
        assertThrows(IllegalArgumentException::class.java) { host.follow("lock.front_door") {} }
        repeat(HaMediaPlayers.MAX_FOLLOWED) { host.follow("media_player.p$it") {} }
        assertThrows(IllegalArgumentException::class.java) { host.follow(kitchen) {} }
    }

    @Test fun `Python's times are read, and nothing else is`() {
        val at = 1_798_124_645_000L
        assertEquals(at + 123, HaMediaState.time("2026-12-24 15:04:05.123456+00:00"))
        assertEquals(at, HaMediaState.time("2026-12-24 15:04:05+00:00"))
        assertEquals(at, HaMediaState.time("2026-12-24T16:04:05+01:00"))
        assertEquals(at, HaMediaState.time("2026-12-24T10:04:05-05:00"))
        for (bad in listOf(null, "", "now", "2026-12-24", "2026-12-24 15:04:05")) assertNull(bad, HaMediaState.time(bad))
        val prev = java.util.Locale.getDefault()
        try {
            for (tag in listOf("th-TH-u-ca-buddhist", "ja-JP-u-ca-japanese")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                assertEquals(tag, at + 123, HaMediaState.time("2026-12-24 15:04:05.123456+00:00"))
            }
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
