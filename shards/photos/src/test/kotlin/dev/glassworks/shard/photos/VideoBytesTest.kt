/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichClient
import dev.glassworks.immich.ImmichHttp
import dev.glassworks.immich.ImmichServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException

/** What the player reads of a video: the right bytes, few questions to the server, and an end to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoBytesTest {
    private val block = VideoBytes.BLOCK
    private val video = ByteArray(block * 20 + 1000) { (it / 7 + it / block).toByte() }
    private val asked = ArrayList<Long>()
    private var open = 0
    private var stopsAfter = Int.MAX_VALUE

    private val client = ImmichClient(ImmichServer.parse("https://photos.example.com")!!, "k3y") { r ->
        val from = r.headers["range"]!!.removePrefix("bytes=").removeSuffix("-").toLong()
        asked += from
        open++
        val rest = video.copyOfRange(from.toInt(), minOf(video.size.toLong(), from + stopsAfter).toInt())
        ImmichHttp.Response(206, mapOf("content-range" to "bytes $from-${video.size - 1}/${video.size}"), ByteArrayInputStream(rest)) { open-- }
    }
    private val bytes = VideoBytes { client.video("7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071", it) }

    private fun read(position: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        var n = 0
        while (n < size) {
            val got = bytes.readAt(position.toLong() + n, out, n, size - n)
            if (got < 0) break
            n += got
        }
        return out.copyOf(n)
    }

    @Test fun `played from start to end, it's one question and the same bytes`() {
        bytes.open()
        assertEquals("the size is known before the player asks", video.size.toLong(), bytes.size)
        assertArrayEquals(video, read(0, video.size))
        assertEquals("the end", -1, bytes.readAt(video.size.toLong(), ByteArray(10), 0, 10))
        assertEquals(listOf(0L), asked)
        bytes.close()
        assertEquals("nothing left open", 0, open)
    }

    @Test fun `back and forth between sound and picture stays in memory, a jump asks again`() {
        bytes.open()
        for (i in 0 until 6) {
            assertArrayEquals(video.copyOfRange(i * block, i * block + 50), read(i * block, 50))
            val sound = maxOf(0, i - 3) * block + 700
            assertArrayEquals(video.copyOfRange(sound, sound + 50), read(sound, 50))
        }
        assertEquals("no more than the first", listOf(0L), asked)
        // The index of a video that wasn't made for streaming is at its end.
        assertArrayEquals(video.copyOfRange(video.size - 300, video.size), read(video.size - 300, 300))
        assertEquals(listOf(0L, 20L * block), asked)
        assertEquals("one answer open at a time", 1, open)
        bytes.close()
    }

    @Test fun `a file that jumps about without end is given up`() {
        bytes.open()
        assertThrows(IOException::class.java) { repeat(50) { read(if (it % 2 == 0) 19 * block else (it % 9) * block, 10) } }
        assertTrue("${asked.size} questions", asked.size <= VideoBytes.MAX_OPENS)
        bytes.close()
        assertEquals(0, open)
    }

    @Test fun `a connection that ends early is an error, not the end of the video`() {
        stopsAfter = block + 10
        bytes.open()
        assertThrows(IOException::class.java) { read(block, block) }
        assertEquals("and it's let go", 0, open)
    }

    @Test fun `cancelled, nothing is read and nothing is asked`() {
        bytes.cancel()
        assertThrows(IOException::class.java) { bytes.open() }
        assertTrue(asked.isEmpty())
        val playing = VideoBytes { client.video("7a2d3b0f-4c9e-4d2f-8b88-2c3d4e5f6071", it) }
        playing.open()
        playing.cancel()
        assertThrows(IOException::class.java) { playing.readAt(5L * block, ByteArray(10), 0, 10) }
        playing.close()
        assertEquals(0, open)
    }
}
