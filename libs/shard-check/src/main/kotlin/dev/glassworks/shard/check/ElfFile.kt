/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a native library says about itself: its processor, how its segments are aligned, and the functions it calls. */
internal class ElfFile(bytes: ByteArray) {
    /** The ABI folder it belongs in, or null for a processor Android doesn't have. */
    val abi: String?

    /** The smallest alignment of its loaded segments, in bytes. Android with 16 KB pages needs 16384. */
    val pageAlignment: Long

    /** The functions and variables it takes from other libraries: `socket`, `AAudioStreamBuilder_openStream`. */
    val imports: Set<String>

    private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val wide: Boolean

    init {
        try {
            if (bytes.size < 52 || b.getInt(0) != MAGIC || bytes[5].toInt() != 1) throw IOException("not a native library")
            wide = bytes[4].toInt() == 2
            abi = MACHINES[b.getShort(18).toInt()]
            pageAlignment = segments().minOrNull() ?: 0
            imports = undefined()
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("a native library that points outside itself", e)
        }
    }

    private fun word(at: Int): Long = if (wide) b.getLong(at) else b.getInt(at).toLong() and 0xFFFFFFFFL
    private fun offset(v: Long): Int = if (v in 0..Int.MAX_VALUE.toLong()) v.toInt() else throw IOException("a native library that points outside itself")
    private fun half(at: Int) = b.getShort(at).toInt() and 0xFFFF

    private fun segments(): List<Long> {
        val from = offset(word(if (wide) 32 else 28))
        val size = half(if (wide) 54 else 42)
        return List(half(if (wide) 56 else 44)) { from + it * size }
            .filter { b.getInt(it) == PT_LOAD }.map { word(it + if (wide) 48 else 28) }
    }

    /** The dynamic symbols without a section of their own. */
    private fun undefined(): Set<String> {
        val from = offset(word(if (wide) 40 else 32))
        val size = half(if (wide) 58 else 46)
        val headers = List(half(if (wide) 60 else 48)) { from + it * size }
        fun at(section: Int) = offset(word(section + if (wide) 24 else 16))
        fun length(section: Int) = offset(word(section + if (wide) 32 else 20))
        val table = headers.firstOrNull { b.getInt(it + 4) == SHT_DYNSYM } ?: return emptySet()
        val names = at(headers[b.getInt(table + if (wide) 40 else 24)])
        val row = if (wide) 24 else 16
        val out = HashSet<String>()
        var left = MAX_NAMES
        for (n in 1 until length(table) / row) {
            val symbol = at(table) + n * row
            if (half(symbol + if (wide) 6 else 14) != 0) continue
            var end = names + b.getInt(symbol)
            val start = end
            while (b.get(end).toInt() != 0) end++
            left -= end - start + 1
            if (left < 0) throw IOException("a native library with too many names")
            out += String(b.array(), start, end - start, Charsets.UTF_8)
        }
        return out
    }

    private companion object {
        const val MAGIC = 0x464C457F
        const val PT_LOAD = 1
        const val SHT_DYNSYM = 11

        /** Characters in all. A linker lets names share an ending, so they can come to more than the file. */
        const val MAX_NAMES = 1 shl 26
        val MACHINES = mapOf(40 to "armeabi-v7a", 183 to "arm64-v8a", 3 to "x86", 62 to "x86_64")
    }
}
