/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionTest {
    private val kitchen = "media_player.kitchen"
    private val office = "media_player.office"
    private val session = Session(listOf(kitchen, office))
    private var now = 0L

    private fun playing(title: String? = "Paper Lanterns", type: String? = "music") = MediaPlayerState(MediaPlayback.PLAYING, title = title, contentType = type)
    private val paused = MediaPlayerState(MediaPlayback.PAUSED, title = "Paper Lanterns")
    private val idle = MediaPlayerState(MediaPlayback.IDLE)

    private fun at(ms: Long, id: String, state: MediaPlayerState, auto: Boolean = true): String? {
        now = ms
        session.heard(id, state, now)
        return session.decide(auto, now)
    }

    private fun later(ms: Long, auto: Boolean = true): String? { now = ms; return session.decide(auto, now) }

    @Test fun `it shows when music starts and goes when it stops, but not between two tracks`() {
        assertNull(later(0))
        assertEquals(kitchen, at(0, kitchen, playing()))
        assertEquals("a gap between tracks", kitchen, at(10_000, kitchen, idle))
        assertEquals(10_000 + Session.STOPPED_MS, session.nextAt())
        assertEquals(kitchen, at(12_000, kitchen, playing("Second Song")))
        assertNull(session.nextAt())
        at(20_000, kitchen, idle)
        assertNull(later(20_000 + Session.STOPPED_MS))
        assertNull(session.nextAt())
    }

    @Test fun `a pause keeps it a minute`() {
        at(0, kitchen, playing())
        assertEquals(kitchen, at(1_000, kitchen, paused))
        assertEquals(kitchen, later(1_000 + Session.PAUSED_MS - 1))
        assertNull(later(1_000 + Session.PAUSED_MS))
        assertEquals("playing on is music starting", kitchen, at(500_000, kitchen, playing()))
    }

    @Test fun `news during a pause doesn't make it longer, and stopping after it makes it short`() {
        at(0, kitchen, playing())
        at(1_000, kitchen, paused)
        at(50_000, kitchen, paused)
        assertNull(later(1_000 + Session.PAUSED_MS))
        at(100_000, kitchen, playing())
        at(101_000, kitchen, paused)
        at(110_000, kitchen, idle)
        assertNull(later(110_000 + Session.STOPPED_MS))
    }

    @Test fun `closed stays closed for that music, and the next one shows`() {
        at(0, kitchen, playing())
        session.dismiss()
        assertNull(at(1_000, kitchen, playing("Second Song")))
        assertNull("a short pause isn't an end", at(2_000, kitchen, paused))
        assertNull(at(3_000, kitchen, playing("Second Song")))
        at(10_000, kitchen, idle)
        assertEquals(kitchen, at(20_000, kitchen, playing()))
    }

    @Test fun `asked for, it shows with automatic opening off, and after it was closed`() {
        assertNull(at(0, kitchen, playing(), auto = false))
        session.ask()
        assertEquals(kitchen, later(1, auto = false))
        session.dismiss()
        assertNull(later(2))
        session.ask()
        assertEquals(kitchen, later(3))
        at(10_000, kitchen, idle)
        later(20_000)
        session.ask()
        assertNull("nothing plays", later(20_001))
    }

    @Test fun `the one on screen stays while it plays, and a paused one makes way`() {
        at(0, kitchen, playing())
        assertEquals(kitchen, at(1_000, office, playing()))
        assertEquals("the kitchen paused", office, at(2_000, kitchen, paused))
        assertEquals(office, at(3_000, kitchen, playing()))
        at(4_000, office, idle)
        assertEquals("back to what still plays", kitchen, later(4_000 + Session.STOPPED_MS))
        session.dismiss()
        assertEquals("closing one doesn't close another's", office, at(20_000, office, playing()))
    }

    @Test fun `one that stopped without a song to name keeps a screen but never gets one`() {
        at(0, kitchen, playing())
        at(1_000, office, playing())
        at(2_000, office, MediaPlayerState(MediaPlayback.UNAVAILABLE))
        assertEquals("the kitchen's last moment", kitchen, at(2_500, kitchen, idle))
        session.dismiss()
        assertNull("nothing to show of the office's", later(2_600))
        assertEquals("until it plays", office, at(3_000, office, playing()))
    }

    @Test fun `announcements, videos and players that weren't chosen don't open it`() {
        assertNull(at(0, kitchen, playing(title = null)))
        assertNull(at(0, kitchen, playing(title = " ")))
        for (type in listOf("movie", "tvshow", "video")) assertNull(type, at(0, kitchen, playing(type = type)))
        assertNull(at(0, "media_player.other", playing()))
        assertEquals("a radio station may not say what it is", kitchen, at(0, kitchen, playing(type = null)))
    }
}
