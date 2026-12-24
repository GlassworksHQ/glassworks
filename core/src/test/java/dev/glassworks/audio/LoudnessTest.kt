/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The halo's loudness meter: dB-scaled RMS since the last take, from shorts or little-endian bytes. */
class LoudnessTest {
    @Test fun nothingFedSaysNothing() = assertNull(Loudness().take())

    @Test fun loudIsOneQuietIsZeroAndSilenceAfterIsZero() {
        val l = Loudness()
        l.feed(ShortArray(480) { if (it % 2 == 0) 20_000 else -20_000 }, 480)
        assertEquals(1f, l.take()!!, 0.001f)
        assertEquals("nothing since: silence", 0f, l.take()!!, 0.001f)
        l.feed(ShortArray(480) { if (it % 2 == 0) 50 else -50 }, 480)
        assertEquals("-56 dBFS is under the floor", 0f, l.take()!!, 0.001f)
    }

    @Test fun theMiddleOfTheScale() {
        // -30 dBFS: halfway between -48 and -12.
        val amp = (32768 * Math.pow(10.0, -30.0 / 20)).toInt().toShort()
        val l = Loudness()
        l.feed(ShortArray(1000) { if (it % 2 == 0) amp else (-amp).toShort() }, 1000)
        assertEquals(0.5f, l.take()!!, 0.01f)
    }

    @Test fun bytesAreReadWithoutMovingTheBuffer() {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4) { b.putShort(if (it % 2 == 0) 20_000 else -20_000) }
        b.flip()
        val l = Loudness()
        l.feed(b)
        assertEquals(0, b.position())
        assertEquals(1f, l.take()!!, 0.001f)
    }
}
