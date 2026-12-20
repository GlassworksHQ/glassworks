/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import org.junit.Assert.assertEquals
import org.junit.Test

/** Android's call stream goes to full for a call and always comes back, after a crash too. */
class CallStreamTest {
    private class Stream(override val max: Int = 5, override var index: Int = 1) : CallStream.Stream
    private class Store(override var raisedFrom: Int = -1) : CallStream.Store

    private val stream = Stream()
    private val store = Store()

    @Test fun `a call raises it to full and its end puts it back`() {
        val s = CallStream(stream, store)
        s.raise()
        assertEquals(5, stream.index)
        assertEquals("what to come back to, kept before it moved", 1, store.raisedFrom)
        s.restore()
        assertEquals(1, stream.index)
        assertEquals(-1, store.raisedFrom)
        s.restore()
        assertEquals("a second restore changes nothing", 1, stream.index)
    }

    @Test fun `after a crash mid-call the next start puts it back`() {
        CallStream(stream, store).raise()
        // The app dies here: nothing restores. The next start's CallStream finds the mark.
        CallStream(stream, store).restore()
        assertEquals(1, stream.index)
        assertEquals(-1, store.raisedFrom)
    }

    @Test fun `a raise over a mark keeps the person's own level, not the one a crash left`() {
        store.raisedFrom = 2
        stream.index = 5
        val s = CallStream(stream, store)
        s.raise()
        s.restore()
        assertEquals(2, stream.index)
    }

    @Test fun `a stream it can't read is left alone`() {
        val none = Stream(max = 0, index = 0)
        CallStream(none, store).raise()
        assertEquals(-1, store.raisedFrom)
    }
}
