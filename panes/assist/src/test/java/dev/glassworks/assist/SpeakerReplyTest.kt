/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.SpeakerReply.End
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The design's rules, one by one. The reply is 8 s long and was asked for at 0. */
class SpeakerReplyTest {
    private fun reply(stateBefore: String? = "idle", answersFirst: Boolean = false) =
        SpeakerReply(8_000, calledAt = 0, stateBefore, answersFirst) { "token" in it }

    @Test fun `quiet needs playing for the whole length and a second of silence`() {
        val r = reply()
        r.answered(true, 100)
        r.state("playing", 400)
        r.content("http://ha/token.mp3")
        assertEquals("still playing: 1 s and up to 5 s more", 14_400L to End.OVER, r.outlook())
        r.state("idle", 8_450)
        assertEquals(9_450L to End.QUIET, r.outlook())
    }

    @Test fun `every player's own word for stopped counts, an unavailable one doesn't`() {
        for (rest in listOf("idle", "off", "standby", "on", "paused")) {
            val r = reply().apply { state("playing", 0); state(rest, 8_000) }
            assertEquals(rest, End.QUIET, r.outlook().second)
        }
        for (gone in listOf("unavailable", "unknown")) {
            val r = reply().apply { state("playing", 0); state(gone, 8_000) }
            assertEquals(gone, End.OVER, r.outlook().second)
            val later = reply().apply { state("playing", 0); state("idle", 8_000); state(gone, 8_500) }
            assertEquals(gone, End.OVER, later.outlook().second)
        }
    }

    @Test fun `the answer alone never means quiet`() {
        val r = reply()
        r.answered(true, 200)
        assertEquals(9_200L to End.OVER, r.outlook())
    }

    @Test fun `an answer after the sound starts the clock again, as the player may only start now`() {
        val r = reply()
        r.answered(true, 9_000)
        assertEquals(18_000L to End.OVER, r.outlook())
    }

    @Test fun `playing later than the answer moves the clock`() {
        val r = reply()
        r.answered(true, 100)
        r.state("playing", 3_000)
        r.state("idle", 5_000)
        assertEquals("a stop halfway: not quiet, and over when it should be", 12_000L to End.OVER, r.outlook())
    }

    @Test fun `a player that says it is done a little early still counts, one that says so sooner doesn't`() {
        assertEquals(End.QUIET, reply().apply { state("playing", 0); state("idle", 7_750) }.outlook().second)
        assertEquals(End.OVER, reply().apply { state("playing", 0); state("idle", 7_749) }.outlook().second)
    }

    @Test fun `a player that plays much longer than the reply is played something else`() {
        assertEquals(End.QUIET, reply().apply { state("playing", 0); state("idle", 10_000) }.outlook().second)
        assertEquals(End.OVER, reply().apply { state("playing", 0); state("idle", 10_001) }.outlook().second)
    }

    @Test fun `playing again, a gap or something else on the player is not quiet`() {
        assertEquals("again", End.OVER, reply().apply { state("playing", 0); state("idle", 8_000); state("playing", 8_500); state("idle", 17_000) }.outlook().second)
        assertEquals("a gap", End.OVER, reply().apply { state("playing", 0); state("buffering", 3_000); state("playing", 4_000); state("idle", 9_000) }.outlook().second)
        assertEquals("music", End.OVER, reply().apply { state("playing", 0); content("spotify:track:1"); state("idle", 8_000) }.outlook().second)
    }

    @Test fun `buffering before the sound is fine`() {
        val r = reply().apply { state("buffering", 200); state("playing", 900); state("idle", 8_900) }
        assertEquals(9_900L to End.QUIET, r.outlook())
    }

    @Test fun `a player that went on for a while is over as soon as it stops, and not quiet`() {
        val r = reply().apply { state("playing", 0); state("idle", 11_000) }
        assertEquals(9_000L to End.OVER, r.outlook())
    }

    @Test fun `a full play from an unknown state rules out fallback but cannot prove quiet`() {
        for (initial in listOf("unknown", null)) {
            val r = reply(initial)
            r.state("playing", 5_500)
            r.state("idle", 13_500)
            assertEquals(14_500L to End.OVER, r.outlook())
        }
    }

    @Test fun `with music before, only the clock counts`() {
        val r = reply("playing")
        r.state("playing", 50)
        assertEquals("music is no sign that the reply started", 13_000L to End.SPEAK_HERE, r.outlook())
        r.answered(true, 300)
        r.state("idle", 8_300)
        assertEquals(9_300L to End.OVER, r.outlook())
    }

    @Test fun `no answer and no playing means the panel speaks, sooner where the player is known to answer first`() {
        assertEquals(13_000L to End.SPEAK_HERE, reply().outlook())
        assertEquals(8_000L to End.SPEAK_HERE, reply(answersFirst = true).outlook())
        assertEquals("playing ends the wait", End.OVER, reply().apply { state("playing", 1_000) }.outlook().second)
    }

    @Test fun `a failure makes the panel speak at once, also after a start`() {
        val r = reply().apply { state("playing", 500); answered(false, 900) }
        val (at, end) = r.outlook()
        assertEquals(End.SPEAK_HERE, end)
        assertTrue(at <= 900)
    }

    @Test fun `without a connection the reply isn't repeated, and nobody listens`() {
        assertEquals("before a sign of it", 9_000L to End.OVER, reply().apply { lost() }.outlook())
        val r = reply().apply { state("playing", 500); lost(); state("idle", 8_500); answered(false, 8_600) }
        assertEquals(9_500L to End.OVER, r.outlook())
        val back = reply().apply { state("playing", 500); state("idle", 8_500); lost() }
        assertEquals("the second of silence wasn't seen", 9_500L to End.OVER, back.outlook())
    }
}
