/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.media.MediaDataSource
import dev.glassworks.immich.ImmichVideo
import java.io.IOException

/**
 * A video's bytes for Android's player, read from Immich as it plays. The player never gets the address or the key, no
 * redirect is followed, nothing is written to the panel's storage, and a long video costs only the part that's played.
 *
 * It reads on from one open answer for as long as it can. The last [KEPT] blocks stay in memory, because a player goes
 * back and forth between a file's sound and its picture. Each jump beyond them opens the video again, at most [MAX_OPENS]
 * times, so a badly laid out file can't keep asking the server.
 */
internal class VideoBytes(private val from: (Long) -> ImmichVideo) : MediaDataSource() {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(KEPT * 2, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > KEPT
    }
    private var stream: ImmichVideo? = null

    /** The block [stream] is at the start of. */
    private var next = 0L
    private var opens = 0
    @Volatile private var length = -1L
    @Volatile private var closed = false

    /** Opens the video and reads its first block, off the main thread. Throws [IOException] when it can't. */
    @Synchronized fun open() {
        block(0)
    }

    override fun getSize(): Long = length

    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || length in 0..position) return -1
        val block = block(position / BLOCK)
        val start = (position % BLOCK).toInt()
        if (start >= block.size) return -1
        val n = minOf(size, block.size - start)
        System.arraycopy(block, start, buffer, offset, n)
        return n
    }

    /**
     * Fails the read that's running and every later one. It doesn't wait, so it may be called on any thread; [close],
     * which does, frees the connection.
     */
    fun cancel() {
        closed = true
    }

    /** Waits for a read that's running, then ends the download. Off the main thread. */
    override fun close() {
        closed = true
        synchronized(this) {
            blocks.clear()
            shut()
        }
    }

    private fun shut() {
        stream?.let { runCatching { it.close() } }
        stream = null
    }

    private fun block(index: Long): ByteArray {
        blocks[index]?.let { return it }
        // A little ahead: reading on is quicker than asking again.
        if (stream == null || index < next || index > next + AHEAD) {
            shut()
            check()
            if (++opens > MAX_OPENS) throw IOException("the video jumps about too much")
            stream = from(index * BLOCK).also { if (it.length >= 0) length = it.length }
            next = index
        }
        while (true) {
            val read = fill()
            blocks[next] = read
            if (next++ == index) return read
        }
    }

    /** The next block of [stream]: shorter at the end of the video, and empty after it. */
    private fun fill(): ByteArray {
        val body = (stream ?: throw IOException("not open")).body
        val block = ByteArray(BLOCK)
        var n = 0
        try {
            while (n < BLOCK) {
                check()
                val got = body.read(block, n, BLOCK - n)
                if (got < 0) break
                n += got
            }
        } catch (e: IOException) {
            // The next read opens it again from where it stopped.
            shut()
            throw e
        }
        if (n == BLOCK) return block
        // The connection ended before the video did.
        if (length >= 0 && next * BLOCK + n < length) {
            shut()
            throw IOException("the video stopped early")
        }
        return block.copyOf(n)
    }

    private fun check() {
        if (closed) throw IOException("closed")
    }

    companion object {
        const val BLOCK = 256 * 1024

        /** Blocks kept: 2 MB. */
        const val KEPT = 8

        /** Blocks read through to get further, instead of asking again. */
        const val AHEAD = 4
        const val MAX_OPENS = 24
    }
}
