/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Parses, filters, and serializes OpenType `cmap` format 14 (Unicode variation sequences). */
internal object SfntCmapFormat14 {
    class NonDefaultUvs(val codePoint: Int, val glyphId: Int)
    class VarSelector(val selector: Int, val defaults: List<IntRange>, val nonDefaults: List<NonDefaultUvs>)

    fun read(
        src: ByteBuffer,
        sub: Int,
        cmapEnd: Int,
        merged: List<IntRange>,
        lowerBoundRange: (Int) -> Int,
        coversAll: (Int, Int) -> Boolean,
        inRanges: (Int) -> Boolean,
        hasBase: (Int) -> Boolean,
        baseIntervals: (Int, Int, (Int, Int) -> Unit) -> Unit,
        onChanged: () -> Unit,
    ): List<VarSelector>? {
        if (sub + 10 > cmapEnd) return null
        val length = src.getInt(sub + 2).toLong() and 0xFFFFFFFFL
        if (length < 10L || sub.toLong() + length > cmapEnd.toLong()) return null
        val subEnd = sub + length.toInt()
        val count = src.getInt(sub + 6).toLong() and 0xFFFFFFFFL
        if (count > MAX_VAR_SELECTORS || sub + 10L + count * 11L > subEnd.toLong()) return null

        var entriesSeen = 0L
        var piecesEmitted = 0L
        var prevSelector = -1
        val out = ArrayList<VarSelector>()
        for (i in 0L until count) {
            val rec = (sub + 10L + i * 11L).toInt()
            val selector = readUint24(src, rec)
            val defOff = src.getInt(rec + 3).toLong() and 0xFFFFFFFFL
            val nonDefOff = src.getInt(rec + 7).toLong() and 0xFFFFFFFFL
            if (selector > MAX_UNICODE || selector <= prevSelector) return null
            prevSelector = selector

            val defaults = ArrayList<IntRange>()
            if (defOff != 0L) {
                val p = sub.toLong() + defOff
                if (p + 4L > subEnd.toLong()) return null
                val numRanges = src.getInt(p.toInt()).toLong() and 0xFFFFFFFFL
                entriesSeen += numRanges
                if (entriesSeen > MAX_UVS_ENTRIES || p + 4L + numRanges * 4L > subEnd.toLong()) return null
                var prevHi = -1
                for (r in 0L until numRanges) {
                    val rp = (p + 4L + r * 4L).toInt()
                    val lo = readUint24(src, rp)
                    val add = src.get(rp + 3).toInt() and 0xFF
                    val hi = lo + add
                    if (hi > MAX_UNICODE || lo <= prevHi) return null
                    prevHi = hi
                    if (!coversAll(lo, hi)) onChanged()
                    var mi = lowerBoundRange(lo)
                    while (mi < merged.size) {
                        val mr = merged[mi++]
                        if (mr.first > hi) break
                        val a = maxOf(lo, mr.first)
                        val b = minOf(hi, mr.last)
                        var overflow = false
                        baseIntervals(a, b) { bs, be ->
                            if (overflow) return@baseIntervals
                            var s = bs
                            while (s <= be) {
                                if (++piecesEmitted > MAX_OUTPUT_PIECES) {
                                    overflow = true
                                    return@baseIntervals
                                }
                                val chunkEnd = minOf(be, s + 255)
                                defaults += s..chunkEnd
                                s = chunkEnd + 1
                            }
                        }
                        if (overflow) return null
                    }
                }
            }

            val nonDefaults = ArrayList<NonDefaultUvs>()
            if (nonDefOff != 0L) {
                val p = sub.toLong() + nonDefOff
                if (p + 4L > subEnd.toLong()) return null
                val numMappings = src.getInt(p.toInt()).toLong() and 0xFFFFFFFFL
                entriesSeen += numMappings
                if (entriesSeen > MAX_UVS_ENTRIES || p + 4L + numMappings * 5L > subEnd.toLong()) return null
                var prevCp = -1
                for (m in 0L until numMappings) {
                    val mp = (p + 4L + m * 5L).toInt()
                    val cp = readUint24(src, mp)
                    val gid = src.getShort(mp + 3).toInt() and 0xFFFF
                    if (cp > MAX_UNICODE || cp <= prevCp) return null
                    prevCp = cp
                    if (gid != 0 && inRanges(cp) && hasBase(cp)) {
                        if (++piecesEmitted > MAX_OUTPUT_PIECES) return null
                        nonDefaults += NonDefaultUvs(cp, gid)
                    } else if (gid != 0) onChanged()
                }
            }
            if (defaults.isNotEmpty() || nonDefaults.isNotEmpty()) {
                out += VarSelector(selector, defaults, nonDefaults)
            } else {
                onChanged()
            }
        }
        return out
    }

    /** Returns null when the serialized subtable would exceed [maxBytes] (checked before allocating). */
    fun build(selectors: List<VarSelector>, maxBytes: Long): ByteArray? {
        var total = 10L + selectors.size.toLong() * 11L
        if (total > maxBytes) return null
        val headerSize = total.toInt()
        for (vs in selectors) {
            if (vs.defaults.isNotEmpty()) {
                val add = 4L + vs.defaults.size.toLong() * 4L
                if (add > maxBytes - total) return null
                total += add
            }
            if (vs.nonDefaults.isNotEmpty()) {
                val add = 4L + vs.nonDefaults.size.toLong() * 5L
                if (add > maxBytes - total) return null
                total += add
            }
        }
        val buf = ByteBuffer.allocate(total.toInt()).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(14)
        buf.putInt(total.toInt())
        buf.putInt(selectors.size)
        var cursor = headerSize
        for ((idx, vs) in selectors.withIndex()) {
            val defOff = if (vs.defaults.isEmpty()) 0 else cursor.also {
                buf.position(cursor)
                buf.putInt(vs.defaults.size)
                for (r in vs.defaults) {
                    putUint24(buf, r.first)
                    buf.put((r.last - r.first).toByte())
                }
                cursor = buf.position()
            }
            val nonDefOff = if (vs.nonDefaults.isEmpty()) 0 else cursor.also {
                buf.position(cursor)
                buf.putInt(vs.nonDefaults.size)
                for (m in vs.nonDefaults) {
                    putUint24(buf, m.codePoint)
                    buf.putShort(m.glyphId.toShort())
                }
                cursor = buf.position()
            }
            buf.position(10 + idx * 11)
            putUint24(buf, vs.selector)
            buf.putInt(defOff)
            buf.putInt(nonDefOff)
        }
        return buf.array()
    }

    private fun readUint24(buf: ByteBuffer, pos: Int): Int =
        ((buf.get(pos).toInt() and 0xFF) shl 16) or
            ((buf.get(pos + 1).toInt() and 0xFF) shl 8) or
            (buf.get(pos + 2).toInt() and 0xFF)

    private fun putUint24(buf: ByteBuffer, value: Int) {
        buf.put((value ushr 16).toByte())
        buf.put((value ushr 8).toByte())
        buf.put(value.toByte())
    }

    private const val MAX_VAR_SELECTORS = 256L
    private const val MAX_UVS_ENTRIES = 65536L
    internal const val MAX_OUTPUT_PIECES = 65536L
    private const val MAX_UNICODE = 0x10FFFF
}
