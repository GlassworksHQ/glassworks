/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The chime player's gain on a device whose volume is fixed: each sound reads the master gain as it opens, so a
 * critical alert raised just before it plays at full, with no wait for the device thread to pass the change on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TtsPlayerGainTest {

    private fun TtsPlayer.playOnce() {
        val done = CountDownLatch(1)
        begin(16_000, 2, 1)
        write(ByteArray(320))
        end { done.countDown() }
        assertTrue("played", done.await(5, TimeUnit.SECONDS))
    }

    @Test fun eachSoundOpensAtTheGainOfNow() {
        var master = 0f // muted
        val p = TtsPlayer { master }
        try {
            p.playOnce()
            assertEquals(0f, p.openedAt, 0f)
            master = 1f // a critical alert raised it; nothing told the player
            p.playOnce()
            assertEquals(1f, p.openedAt, 0f)
        } finally { p.release() }
    }

    /** #5424: another panel goes quiet when this one is heard, so never say so of a sound nobody hears. */
    @Test fun aSoundIsHeardOnceAndNeverWithTheVolumeOff() {
        var audible = true
        val heard = java.util.concurrent.atomic.AtomicInteger()
        val p = TtsPlayer({ audible })
        fun play(bytes: Int) {
            val done = CountDownLatch(1)
            p.begin(16_000, 2, 1)
            p.heard { heard.incrementAndGet() }
            p.write(ByteArray(bytes))
            p.end { done.countDown() }
            assertTrue("played", done.await(5, TimeUnit.SECONDS))
        }
        try {
            play(320)
            assertEquals("a short one, at its end", 1, heard.get())
            play(32_000)
            assertEquals("a long one, once", 2, heard.get())
            audible = false
            play(32_000)
            assertEquals("nobody hears it", 2, heard.get())
            audible = true
            p.playOnce()
            assertEquals("a sound nobody asked about", 2, heard.get())
        } finally { p.release() }
    }

    @Test fun aGainThatFailsToReadPlaysAtFull() {
        val p = TtsPlayer { error("no volume") }
        try {
            p.playOnce()
            assertEquals(1f, p.openedAt, 0f)
        } finally { p.release() }
    }
}
