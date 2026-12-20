/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Restricts a single-face SFNT font's `cmap` table to the code points declared by CSS `unicode-range`.
 * Non-Unicode subtables are dropped so Android's font fallback chain cannot bypass the restriction.
 * Every other table stays byte-for-byte intact; only `cmap` and `head.checkSumAdjustment` are updated.
 */
object SfntUnicodeRange {
    /**
     * Returns a copy of [sfnt] whose `cmap` maps only code points inside [ranges], or [sfnt] unchanged when
     * [ranges] is empty or the input is not a supported single-face SFNT with a Unicode `cmap`.
     */
    fun restrict(sfnt: ByteArray, ranges: List<IntRange>): ByteArray {
        if (ranges.isEmpty() || sfnt.size < HEADER_SIZE) return sfnt
        val src = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        val flavor = src.getInt(0)
        if (flavor != FLAVOR_TTF && flavor != FLAVOR_OTTO && flavor != FLAVOR_TRUE) return sfnt
        val numTables = src.getShort(4).toInt() and 0xFFFF
        if (numTables !in 1..MAX_TABLES || HEADER_SIZE + numTables * ENTRY_SIZE > sfnt.size) return sfnt

        val tables = ArrayList<Table>(numTables)
        var cmapTable: Table? = null
        var headTable: Table? = null
        for (i in 0 until numTables) {
            val rec = HEADER_SIZE + i * ENTRY_SIZE
            val tag = src.getInt(rec)
            val checksum = src.getInt(rec + 4)
            val offset = src.getInt(rec + 8)
            val length = src.getInt(rec + 12)
            if (offset < 0 || length < 0 || offset.toLong() + length > sfnt.size) return sfnt
            val t = Table(tag, checksum, offset, length)
            tables += t
            if (tag == TAG_CMAP) cmapTable = t
            if (tag == TAG_HEAD) headTable = t
        }
        val cmap = cmapTable ?: return sfnt
        val head = headTable?.takeIf { it.length >= HEAD_MIN_LENGTH } ?: return sfnt

        val merged = mergeRanges(ranges)
        val kept = readUnicodeCmap(src, cmap.offset, cmap.offset + cmap.length, merged) ?: return sfnt
        val newCmap = buildCmap(kept)
        return rebuildSfnt(sfnt, flavor, tables, cmap, head, newCmap)
    }

    private class Table(val tag: Int, val checksum: Int, val offset: Int, val length: Int)

    private fun mergeRanges(ranges: List<IntRange>): List<IntRange> {
        val valid = ArrayList<IntRange>(ranges.size)
        for (r in ranges) {
            val lo = maxOf(0, r.first)
            val hi = minOf(MAX_UNICODE, r.last)
            if (lo <= hi) valid += lo..hi
        }
        if (valid.size <= 1) return valid
        valid.sortBy { it.first }
        val merged = ArrayList<IntRange>(valid.size)
        var curLo = valid[0].first
        var curHi = valid[0].last
        for (i in 1 until valid.size) {
            val r = valid[i]
            if (r.first <= curHi + 1) curHi = maxOf(curHi, r.last)
            else {
                merged += curLo..curHi
                curLo = r.first
                curHi = r.last
            }
        }
        merged += curLo..curHi
        return merged
    }

    private fun forEachInRanges(lo: Int, hi: Int, merged: List<IntRange>, action: (Int) -> Unit) {
        if (lo > hi || merged.isEmpty()) return
        for (r in merged) {
            if (r.last < lo) continue
            if (r.first > hi) break
            val start = maxOf(lo, r.first)
            val end = minOf(hi, r.last)
            for (cp in start..end) action(cp)
        }
    }

    private fun readUnicodeCmap(src: ByteBuffer, start: Int, end: Int, merged: List<IntRange>): Map<Int, Int>? {
        if (start + 4 > end) return null
        val numSubtables = src.getShort(start + 2).toInt() and 0xFFFF
        if (start + 4 + numSubtables * 8 > end) return null

        val basic = ArrayList<Int>()
        val full = ArrayList<Int>()
        for (i in 0 until numSubtables) {
            val rec = start + 4 + i * 8
            val platform = src.getShort(rec).toInt() and 0xFFFF
            val encoding = src.getShort(rec + 2).toInt() and 0xFFFF
            val relOff = src.getInt(rec + 4).toLong() and 0xFFFFFFFFL
            if (relOff > (end - start).toLong() - 2) continue
            val sub = start + relOff.toInt()
            val isUnicode = (platform == 0 && encoding != 5) ||
                (platform == 3 && (encoding == 1 || encoding == 10))
            if (!isUnicode) continue
            when (src.getShort(sub).toInt() and 0xFFFF) {
                0, 4, 6 -> basic += sub
                12 -> full += sub
            }
        }
        if (basic.isEmpty() && full.isEmpty()) return null

        val out = LinkedHashMap<Int, Int>()
        // Parse BMP subtables first so format 12 (full repertoire) always takes precedence when both exist.
        for (sub in basic) {
            when (src.getShort(sub).toInt() and 0xFFFF) {
                0 -> readFormat0(src, sub, end, merged, out)
                4 -> readFormat4(src, sub, end, merged, out)
                6 -> readFormat6(src, sub, end, merged, out)
            }
        }
        for (sub in full) readFormat12(src, sub, end, merged, out)
        return out
    }

    private fun readFormat0(src: ByteBuffer, sub: Int, cmapEnd: Int, merged: List<IntRange>, out: MutableMap<Int, Int>) {
        if (sub + 262 > cmapEnd) return
        forEachInRanges(0, 255, merged) { cp ->
            val gid = src.get(sub + 6 + cp).toInt() and 0xFF
            if (gid != 0) out[cp] = gid
        }
    }

    private fun readFormat6(src: ByteBuffer, sub: Int, cmapEnd: Int, merged: List<IntRange>, out: MutableMap<Int, Int>) {
        if (sub + 10 > cmapEnd) return
        val firstCode = src.getShort(sub + 6).toInt() and 0xFFFF
        val entryCount = src.getShort(sub + 8).toInt() and 0xFFFF
        if (sub + 10L + entryCount * 2L > cmapEnd) return
        val lastCode = firstCode + entryCount - 1
        forEachInRanges(firstCode, lastCode, merged) { cp ->
            val gid = src.getShort(sub + 10 + (cp - firstCode) * 2).toInt() and 0xFFFF
            if (gid != 0) out[cp] = gid
        }
    }

    private fun readFormat4(src: ByteBuffer, sub: Int, cmapEnd: Int, merged: List<IntRange>, out: MutableMap<Int, Int>) {
        if (sub + 16 > cmapEnd) return
        val length = src.getShort(sub + 2).toInt() and 0xFFFF
        val subEnd = minOf(cmapEnd, sub + length)
        val segCountX2 = src.getShort(sub + 6).toInt() and 0xFFFF
        if (segCountX2 == 0 || (segCountX2 and 1) != 0) return
        val segCount = segCountX2 / 2
        val endCodes = sub + 14
        val startCodes = endCodes + segCountX2 + 2
        val idDeltas = startCodes + segCountX2
        val idRangeOffsets = idDeltas + segCountX2
        if (idRangeOffsets + segCountX2 > subEnd) return

        for (i in 0 until segCount) {
            val segStart = src.getShort(startCodes + i * 2).toInt() and 0xFFFF
            val segEnd = src.getShort(endCodes + i * 2).toInt() and 0xFFFF
            if (segStart > segEnd || (segStart == 0xFFFF && segEnd == 0xFFFF)) continue
            val delta = src.getShort(idDeltas + i * 2).toInt()
            val roPos = idRangeOffsets + i * 2
            val ro = src.getShort(roPos).toInt() and 0xFFFF
            forEachInRanges(segStart, segEnd, merged) { cp ->
                val gid = if (ro == 0) {
                    (cp + delta) and 0xFFFF
                } else {
                    val idxPos = roPos + ro + (cp - segStart) * 2
                    if (idxPos < sub || idxPos + 2 > subEnd) return@forEachInRanges
                    val raw = src.getShort(idxPos).toInt() and 0xFFFF
                    if (raw == 0) 0 else (raw + delta) and 0xFFFF
                }
                if (gid != 0) out[cp] = gid
            }
        }
    }

    private fun readFormat12(src: ByteBuffer, sub: Int, cmapEnd: Int, merged: List<IntRange>, out: MutableMap<Int, Int>) {
        if (sub + 16 > cmapEnd) return
        val length = src.getInt(sub + 4).toLong() and 0xFFFFFFFFL
        val subEnd = minOf(cmapEnd.toLong(), sub.toLong() + length)
        val numGroups = src.getInt(sub + 12).toLong() and 0xFFFFFFFFL
        if (sub + 16L + numGroups * 12L > subEnd) return
        for (i in 0L until numGroups) {
            val g = (sub + 16L + i * 12L).toInt()
            val gStart = src.getInt(g).toLong() and 0xFFFFFFFFL
            val gEnd = src.getInt(g + 4).toLong() and 0xFFFFFFFFL
            val startGid = src.getInt(g + 8).toLong() and 0xFFFFFFFFL
            if (gStart > gEnd || gStart > MAX_UNICODE) continue
            val hi = minOf(gEnd, MAX_UNICODE.toLong()).toInt()
            forEachInRanges(gStart.toInt(), hi, merged) { cp ->
                val gid = startGid + (cp - gStart)
                if (gid in 1L..0xFFFFL) out[cp] = gid.toInt()
            }
        }
    }

    private fun buildCmap(kept: Map<Int, Int>): ByteArray {
        val sorted = kept.entries.sortedBy { it.key }
        val bmp = sorted.filter { it.key in 0..0xFFFE }
        val needsFull = sorted.any { it.key >= 0xFFFF }
        val format4 = buildFormat4(bmp)
        val useFormat12Only = format4 == null
        val format12 = if (needsFull || useFormat12Only) buildFormat12(sorted) else null

        val records = ArrayList<Triple<Int, Int, ByteArray>>(4)
        val headerSize: Int
        val cmapSize: Int
        if (useFormat12Only) {
            val f12 = format12!!
            headerSize = 4 + 2 * 8
            cmapSize = headerSize + f12.size
            records += Triple(0, 4, f12)
            records += Triple(3, 10, f12)
        } else if (format12 != null) {
            headerSize = 4 + 4 * 8
            cmapSize = headerSize + format4.size + format12.size
            records += Triple(0, 3, format4)
            records += Triple(0, 4, format12)
            records += Triple(3, 1, format4)
            records += Triple(3, 10, format12)
        } else {
            headerSize = 4 + 2 * 8
            cmapSize = headerSize + format4.size
            records += Triple(0, 3, format4)
            records += Triple(3, 1, format4)
        }

        val buf = ByteBuffer.allocate(cmapSize).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(0) // version
        buf.putShort(records.size.toShort())
        val offsets = HashMap<ByteArray, Int>(2)
        var cursor = headerSize
        for ((_, _, sub) in records) {
            if (sub !in offsets) {
                offsets[sub] = cursor
                buf.position(cursor)
                buf.put(sub)
                cursor += sub.size
            }
        }
        buf.position(4)
        for ((platform, encoding, sub) in records) {
            buf.putShort(platform.toShort())
            buf.putShort(encoding.toShort())
            buf.putInt(offsets.getValue(sub))
        }
        return buf.array()
    }

    private class Seg(val start: Int, val end: Int, val delta: Int, val glyphs: IntArray?)

    private fun buildFormat4(bmp: List<Map.Entry<Int, Int>>): ByteArray? {
        val segs = ArrayList<Seg>()
        var i = 0
        while (i < bmp.size) {
            val startCp = bmp[i].key
            var j = i + 1
            while (j < bmp.size && bmp[j].key == bmp[j - 1].key + 1) j++
            val baseDelta = (bmp[i].value - startCp) and 0xFFFF
            val constantDelta = (i until j).all { ((bmp[it].value - bmp[it].key) and 0xFFFF) == baseDelta }
            if (constantDelta) {
                segs += Seg(startCp, bmp[j - 1].key, baseDelta.toShort().toInt(), null)
            } else {
                val glyphs = IntArray(j - i) { bmp[i + it].value }
                segs += Seg(startCp, bmp[j - 1].key, 0, glyphs)
            }
            i = j
        }
        // Mandatory OpenType sentinel segment.
        segs += Seg(0xFFFF, 0xFFFF, 1, null)

        val segCount = segs.size
        val glyphCount = segs.sumOf { it.glyphs?.size ?: 0 }
        val total = 16 + 8 * segCount + 2 * glyphCount
        if (total > 0xFFFF) return null

        val maxPow2 = Integer.highestOneBit(segCount)
        val searchRange = 2 * maxPow2
        val entrySelector = Integer.numberOfTrailingZeros(maxPow2)
        val rangeShift = 2 * segCount - searchRange

        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(4) // format
        buf.putShort(total.toShort())
        buf.putShort(0) // language
        buf.putShort((segCount * 2).toShort())
        buf.putShort(searchRange.toShort())
        buf.putShort(entrySelector.toShort())
        buf.putShort(rangeShift.toShort())
        for (s in segs) buf.putShort(s.end.toShort())
        buf.putShort(0) // reservedPad
        for (s in segs) buf.putShort(s.start.toShort())
        for (s in segs) buf.putShort(s.delta.toShort())
        var gIdx = 0
        for ((idx, s) in segs.withIndex()) {
            if (s.glyphs == null) {
                buf.putShort(0)
            } else {
                val ro = (segCount - idx) * 2 + gIdx * 2
                if (ro > 0xFFFF) return null
                buf.putShort(ro.toShort())
                gIdx += s.glyphs.size
            }
        }
        for (s in segs) s.glyphs?.forEach { buf.putShort(it.toShort()) }
        return buf.array()
    }

    private fun buildFormat12(entries: List<Map.Entry<Int, Int>>): ByteArray {
        val groups = ArrayList<Triple<Int, Int, Int>>()
        var i = 0
        while (i < entries.size) {
            val startCp = entries[i].key
            val startGid = entries[i].value
            var j = i + 1
            while (j < entries.size &&
                entries[j].key == entries[j - 1].key + 1 &&
                entries[j].value == entries[j - 1].value + 1
            ) j++
            groups += Triple(startCp, entries[j - 1].key, startGid)
            i = j
        }
        val total = 16 + 12 * groups.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(12)
        buf.putShort(0) // reserved
        buf.putInt(total)
        buf.putInt(0) // language
        buf.putInt(groups.size)
        for ((startCp, endCp, startGid) in groups) {
            buf.putInt(startCp)
            buf.putInt(endCp)
            buf.putInt(startGid)
        }
        return buf.array()
    }

    private fun rebuildSfnt(
        sfnt: ByteArray,
        flavor: Int,
        tables: List<Table>,
        cmap: Table,
        head: Table,
        newCmap: ByteArray,
    ): ByteArray {
        val numTables = tables.size
        val dirEnd = HEADER_SIZE + numTables * ENTRY_SIZE
        var totalSize = dirEnd
        for (t in tables) {
            val len = if (t === cmap) newCmap.size else t.length
            totalSize += align4(len)
        }

        val out = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        val maxPow2 = Integer.highestOneBit(numTables)
        val searchRange = maxPow2 * 16
        buf.putInt(flavor)
        buf.putShort(numTables.toShort())
        buf.putShort(searchRange.toShort())
        buf.putShort(Integer.numberOfTrailingZeros(maxPow2).toShort())
        buf.putShort((numTables * 16 - searchRange).toShort())

        var dataOffset = dirEnd
        var outHeadOffset = 0
        for ((i, t) in tables.withIndex()) {
            val bytesLen: Int
            val checksum: Int
            if (t === cmap) {
                newCmap.copyInto(out, dataOffset)
                bytesLen = newCmap.size
                checksum = tableChecksum(out, dataOffset, bytesLen)
            } else {
                sfnt.copyInto(out, dataOffset, t.offset, t.offset + t.length)
                bytesLen = t.length
                if (t === head) {
                    outHeadOffset = dataOffset
                    // Zero head.checkSumAdjustment before computing both head's and the file's checksum.
                    buf.putInt(outHeadOffset + HEAD_CHECKSUM_ADJUST_OFFSET, 0)
                    checksum = tableChecksum(out, dataOffset, bytesLen)
                } else {
                    checksum = t.checksum
                }
            }
            val rec = HEADER_SIZE + i * ENTRY_SIZE
            buf.putInt(rec, t.tag)
            buf.putInt(rec + 4, checksum)
            buf.putInt(rec + 8, dataOffset)
            buf.putInt(rec + 12, bytesLen)
            dataOffset += align4(bytesLen)
        }

        val adjustment = CHECKSUM_MAGIC - tableChecksum(out, 0, out.size)
        buf.putInt(outHeadOffset + HEAD_CHECKSUM_ADJUST_OFFSET, adjustment)
        return out
    }

    private fun align4(n: Int): Int = (n + 3) and 3.inv()

    internal fun tableChecksum(bytes: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        val end = offset + length
        var p = offset
        while (p + 4 <= end) {
            sum += ((bytes[p].toInt() and 0xFF) shl 24) or
                ((bytes[p + 1].toInt() and 0xFF) shl 16) or
                ((bytes[p + 2].toInt() and 0xFF) shl 8) or
                (bytes[p + 3].toInt() and 0xFF)
            p += 4
        }
        val rem = end - p
        if (rem > 0) {
            var word = 0
            for (i in 0 until rem) word = word or ((bytes[p + i].toInt() and 0xFF) shl (24 - i * 8))
            sum += word
        }
        return sum
    }

    private const val HEADER_SIZE = 12
    private const val ENTRY_SIZE = 16
    private const val MAX_TABLES = 512
    private const val MAX_UNICODE = 0x10FFFF
    private const val HEAD_MIN_LENGTH = 54
    private const val HEAD_CHECKSUM_ADJUST_OFFSET = 8
    private const val CHECKSUM_MAGIC = 0xB1B0AFBA.toInt()
    private const val FLAVOR_TTF = 0x00010000
    private const val FLAVOR_OTTO = 0x4F54544F // 'OTTO'
    private const val FLAVOR_TRUE = 0x74727565 // 'true'
    private const val TAG_CMAP = 0x636D6170 // 'cmap'
    private const val TAG_HEAD = 0x68656164 // 'head'
}
