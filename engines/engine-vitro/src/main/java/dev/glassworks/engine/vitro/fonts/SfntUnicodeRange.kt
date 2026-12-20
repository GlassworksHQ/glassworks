/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Restricts a single-face SFNT font's `cmap` table to the code points declared by CSS `unicode-range`.
 * Non-Unicode subtables are dropped so Android's font fallback chain cannot bypass the restriction.
 * Applicable format 14 Unicode variation sequences are preserved. Every table except `cmap` and
 * `head.checkSumAdjustment` stays byte-for-byte intact.
 *
 * All directory offsets, table lengths, group counts, and allocations are validated and bounded because
 * font bytes arrive over the network from a user's HA theme. Unsupported or malformed inputs return `null`
 * so callers fail safe instead of ignoring `unicode-range` or crashing.
 */
object SfntUnicodeRange {
    /**
     * Returns a copy of [sfnt] whose `cmap` maps only code points inside [ranges], [sfnt] itself when [ranges]
     * is empty, or `null` when [sfnt] is malformed, exceeds safety limits, or is unsupported (for example `ttcf`
     * collections or fonts without a supported Unicode `cmap` subtable).
     */
    fun restrict(sfnt: ByteArray, ranges: List<IntRange>): ByteArray? {
        if (ranges.isEmpty()) return sfnt
        if (ranges.size > CssFontFaces.MAX_UNICODE_RANGES) return null
        if (sfnt.size < HEADER_SIZE) return null
        val src = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        val flavor = src.getInt(0)
        if (flavor != FLAVOR_TTF && flavor != FLAVOR_OTTO && flavor != FLAVOR_TRUE) return null
        val numTables = src.getShort(4).toInt() and 0xFFFF
        val dirEnd = HEADER_SIZE + numTables * ENTRY_SIZE
        if (numTables !in 1..MAX_TABLES || dirEnd > sfnt.size) return null

        val tables = ArrayList<Table>(numTables)
        val seenTags = HashSet<Int>(numTables * 2)
        var cmapTable: Table? = null
        var headTable: Table? = null
        for (i in 0 until numTables) {
            val rec = HEADER_SIZE + i * ENTRY_SIZE
            val tag = src.getInt(rec)
            val checksum = src.getInt(rec + 4)
            val offset = src.getInt(rec + 8)
            val length = src.getInt(rec + 12)
            if (!seenTags.add(tag)) return null
            if (offset < dirEnd || length < 0 || offset.toLong() + length.toLong() > sfnt.size.toLong()) return null
            val t = Table(tag, checksum, offset, length)
            tables += t
            if (tag == TAG_CMAP) cmapTable = t
            if (tag == TAG_HEAD) headTable = t
        }
        val byOffset = tables.sortedBy { it.offset }
        for (i in 1 until byOffset.size) {
            val prev = byOffset[i - 1]
            if (prev.offset.toLong() + prev.length.toLong() > byOffset[i].offset.toLong()) return null
        }

        val cmap = cmapTable ?: return null
        val head = headTable?.takeIf { it.length >= HEAD_MIN_LENGTH } ?: return null
        val merged = mergeRanges(ranges)
        val flag = ChangeFlag()
        val parsed = readUnicodeCmap(src, cmap.offset, cmap.offset + cmap.length, merged, flag) ?: return null
        if (!flag.changed) return sfnt
        val newCmap = buildCmap(parsed.runs, parsed.varSelectors) ?: return null
        return rebuildSfnt(sfnt, flavor, tables, cmap, head, newCmap)
    }

    private class ChangeFlag(var changed: Boolean = false)

    private class Table(val tag: Int, val checksum: Int, val offset: Int, val length: Int)

    /** Inclusive code-point interval mapping `cp -> startGid + (cp - start)` without per-code-point expansion. */
    private class LinearRun(val start: Int, val end: Int, val startGid: Int) {
        fun gidAt(cp: Int): Int = startGid + (cp - start)
    }

    private class ParsedCmap(val runs: List<LinearRun>, val varSelectors: List<SfntCmapFormat14.VarSelector>)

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

    private fun inRanges(cp: Int, merged: List<IntRange>): Boolean {
        var lo = 0
        var hi = merged.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val r = merged[mid]
            when {
                cp < r.first -> hi = mid - 1
                cp > r.last -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    private fun coversAll(lo: Int, hi: Int, merged: List<IntRange>): Boolean {
        if (lo > hi) return true
        var a = 0
        var b = merged.size - 1
        while (a <= b) {
            val mid = (a + b) ushr 1
            val r = merged[mid]
            when {
                lo < r.first -> b = mid - 1
                lo > r.last -> a = mid + 1
                else -> return hi <= r.last
            }
        }
        return false
    }

    /** First index in sorted non-overlapping [merged] whose `last >= target`, or `merged.size`. */
    private fun lowerBoundRange(merged: List<IntRange>, target: Int): Int {
        var lo = 0
        var hi = merged.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (merged[mid].last < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** First index in sorted non-overlapping [runs] whose `end >= target`, or `runs.size`. */
    private fun lowerBoundRun(runs: List<LinearRun>, target: Int): Int {
        var lo = 0
        var hi = runs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (runs[mid].end < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun hasCodePoint(runs: List<LinearRun>, cp: Int): Boolean {
        var lo = 0
        var hi = runs.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val r = runs[mid]
            when {
                cp < r.start -> hi = mid - 1
                cp > r.end -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    private fun appendMerged(out: MutableList<LinearRun>, start: Int, end: Int, startGid: Int): Boolean {
        if (start > end) return true
        val last = out.lastOrNull()
        if (last != null && last.end + 1 == start && last.startGid + (last.end - last.start + 1) == startGid) {
            out[out.lastIndex] = LinearRun(last.start, end, last.startGid)
            return true
        }
        if (out.size >= MAX_RUNS) return false
        out += LinearRun(start, end, startGid)
        return true
    }

    private fun normalizeRuns(runs: List<LinearRun>): List<LinearRun>? {
        if (runs.isEmpty()) return emptyList()
        val sorted = runs.sortedBy { it.start }
        var acc: List<LinearRun> = emptyList()
        // Fast path when already strictly disjoint.
        var disjoint = true
        for (i in 1 until sorted.size) {
            if (sorted[i].start <= sorted[i - 1].end) { disjoint = false; break }
        }
        if (disjoint) {
            val out = ArrayList<LinearRun>(sorted.size)
            for (r in sorted) if (!appendMerged(out, r.start, r.end, r.startGid)) return null
            return out
        }
        for (r in sorted) {
            acc = overlayRuns(acc, listOf(r)) ?: return null
        }
        return acc
    }

    /** Sorted non-overlapping union where [incoming] overrides [existing] on overlapping code points. */
    private fun overlayRuns(existing: List<LinearRun>, incoming: List<LinearRun>): List<LinearRun>? {
        if (existing.isEmpty()) return incoming
        if (incoming.isEmpty()) return existing
        val out = ArrayList<LinearRun>(minOf(MAX_RUNS, existing.size + incoming.size))
        var i = 0
        var j = 0
        var curStart = existing[0].start
        var curEnd = existing[0].end
        var curGid = existing[0].startGid
        while (i < existing.size && j < incoming.size) {
            val inc = incoming[j]
            if (curEnd < inc.start) {
                if (!appendMerged(out, curStart, curEnd, curGid)) return null
                i++
                if (i < existing.size) {
                    curStart = existing[i].start; curEnd = existing[i].end; curGid = existing[i].startGid
                }
            } else if (curStart > inc.end) {
                if (!appendMerged(out, inc.start, inc.end, inc.startGid)) return null
                j++
            } else {
                if (curStart < inc.start && !appendMerged(out, curStart, inc.start - 1, curGid)) return null
                if (!appendMerged(out, inc.start, inc.end, inc.startGid)) return null
                j++
                if (curEnd > inc.end) {
                    curGid += (inc.end + 1 - curStart)
                    curStart = inc.end + 1
                } else {
                    i++
                    while (i < existing.size && existing[i].end <= inc.end) i++
                    if (i < existing.size) {
                        val e = existing[i]
                        if (e.start <= inc.end) {
                            curStart = inc.end + 1; curGid = e.gidAt(curStart); curEnd = e.end
                        } else {
                            curStart = e.start; curEnd = e.end; curGid = e.startGid
                        }
                    }
                }
            }
        }
        if (i < existing.size) {
            if (!appendMerged(out, curStart, curEnd, curGid)) return null
            i++
            while (i < existing.size) {
                val e = existing[i++]
                if (!appendMerged(out, e.start, e.end, e.startGid)) return null
            }
        }
        while (j < incoming.size) {
            val inc = incoming[j++]
            if (!appendMerged(out, inc.start, inc.end, inc.startGid)) return null
        }
        return out
    }

    private fun intersectLinear(
        start: Int,
        end: Int,
        startGid: Long,
        merged: List<IntRange>,
        out: MutableList<LinearRun>,
        flag: ChangeFlag,
    ): Boolean {
        if (start > end) return true
        // Adjust past any leading gid == 0 (.notdef), which is not a real mapping.
        var effStart = start
        var effGid = startGid
        if (effGid < 1L) {
            val skip = 1L - effGid
            if (effStart.toLong() + skip > end.toLong()) return true
            effStart += skip.toInt()
            effGid = 1L
        }
        if (effGid > 0xFFFFL) return true
        val effEnd = minOf(end.toLong(), effStart.toLong() + (0xFFFFL - effGid)).toInt()
        if (!coversAll(effStart, effEnd, merged)) flag.changed = true
        if (merged.isEmpty()) return true
        var idx = lowerBoundRange(merged, effStart)
        while (idx < merged.size) {
            val r = merged[idx++]
            if (r.first > effEnd) break
            val ns = maxOf(effStart, r.first)
            val ne = minOf(effEnd, r.last)
            val gid = effGid + (ns - effStart).toLong()
            if (!appendMerged(out, ns, ne, gid.toInt())) return false
        }
        return true
    }

    private fun readUnicodeCmap(
        src: ByteBuffer,
        start: Int,
        end: Int,
        merged: List<IntRange>,
        flag: ChangeFlag,
    ): ParsedCmap? {
        if (start + 4 > end) return null
        val numSubtables = src.getShort(start + 2).toInt() and 0xFFFF
        if (numSubtables !in 1..MAX_SUBTABLES || start + 4L + numSubtables * 8L > end.toLong()) return null

        val basic = LinkedHashSet<Int>()
        val full = LinkedHashSet<Int>()
        val vs = LinkedHashSet<Int>()
        for (i in 0 until numSubtables) {
            val rec = start + 4 + i * 8
            val platform = src.getShort(rec).toInt() and 0xFFFF
            val encoding = src.getShort(rec + 2).toInt() and 0xFFFF
            val relOff = src.getInt(rec + 4).toLong() and 0xFFFFFFFFL
            if (relOff > (end - start).toLong() - 2L) return null
            val sub = start + relOff.toInt()
            val format = src.getShort(sub).toInt() and 0xFFFF
            if (platform == 0 && encoding == 5 && format == 14) {
                vs += sub
                continue
            }
            val isUnicode = (platform == 0 && encoding != 5) ||
                (platform == 3 && (encoding == 1 || encoding == 10))
            if (!isUnicode) {
                flag.changed = true
                continue
            }
            when (format) {
                0, 4, 6 -> basic += sub
                12 -> full += sub
                else -> flag.changed = true
            }
        }
        if (basic.isEmpty() && full.isEmpty()) return null

        var runs: List<LinearRun> = emptyList()
        for (sub in basic) {
            val subRuns = when (src.getShort(sub).toInt() and 0xFFFF) {
                0 -> readFormat0(src, sub, end, merged, flag)
                4 -> readFormat4(src, sub, end, merged, flag)
                6 -> readFormat6(src, sub, end, merged, flag)
                else -> null
            } ?: return null
            runs = overlayRuns(runs, subRuns) ?: return null
        }
        // Parse format 12 last so full-repertoire mappings take precedence over BMP subtables.
        for (sub in full) {
            val subRuns = readFormat12(src, sub, end, merged, flag) ?: return null
            runs = overlayRuns(runs, subRuns) ?: return null
        }

        val varSelectors = if (vs.isEmpty()) emptyList() else {
            val deduped = LinkedHashMap<Int, SfntCmapFormat14.VarSelector>()
            for (sub in vs) {
                val parsed = SfntCmapFormat14.read(
                    src = src,
                    sub = sub,
                    cmapEnd = end,
                    merged = merged,
                    lowerBoundRange = { lo -> lowerBoundRange(merged, lo) },
                    coversAll = { lo, hi -> coversAll(lo, hi, merged) },
                    inRanges = { cp -> inRanges(cp, merged) },
                    hasBase = { cp -> hasCodePoint(runs, cp) },
                    baseIntervals = { a, b, emit ->
                        var ri = lowerBoundRun(runs, a)
                        while (ri < runs.size) {
                            val br = runs[ri++]
                            if (br.start > b) break
                            emit(maxOf(a, br.start), minOf(b, br.end))
                        }
                    },
                    onChanged = { flag.changed = true },
                ) ?: return null
                for (sel in parsed) {
                    if (sel.selector in deduped) flag.changed = true
                    deduped[sel.selector] = sel
                }
            }
            if (vs.size > 1) flag.changed = true
            deduped.values.sortedBy { it.selector }
        }
        return ParsedCmap(runs, varSelectors)
    }

    private fun readFormat0(
        src: ByteBuffer,
        sub: Int,
        cmapEnd: Int,
        merged: List<IntRange>,
        flag: ChangeFlag,
    ): List<LinearRun>? {
        if (sub + 262 > cmapEnd) return null
        val out = ArrayList<LinearRun>()
        for (cp in 0..255) {
            val gid = src.get(sub + 6 + cp).toInt() and 0xFF
            if (gid == 0) continue
            if (inRanges(cp, merged)) {
                if (!appendMerged(out, cp, cp, gid)) return null
            } else flag.changed = true
        }
        return out
    }

    private fun readFormat6(
        src: ByteBuffer,
        sub: Int,
        cmapEnd: Int,
        merged: List<IntRange>,
        flag: ChangeFlag,
    ): List<LinearRun>? {
        if (sub + 10 > cmapEnd) return null
        val firstCode = src.getShort(sub + 6).toInt() and 0xFFFF
        val entryCount = src.getShort(sub + 8).toInt() and 0xFFFF
        if (sub + 10L + entryCount * 2L > cmapEnd.toLong()) return null
        val out = ArrayList<LinearRun>()
        for (i in 0 until entryCount) {
            val cp = firstCode + i
            val gid = src.getShort(sub + 10 + i * 2).toInt() and 0xFFFF
            if (gid == 0) continue
            if (inRanges(cp, merged)) {
                if (!appendMerged(out, cp, cp, gid)) return null
            } else flag.changed = true
        }
        return out
    }

    private fun readFormat4(
        src: ByteBuffer,
        sub: Int,
        cmapEnd: Int,
        merged: List<IntRange>,
        flag: ChangeFlag,
    ): List<LinearRun>? {
        if (sub + 16 > cmapEnd) return null
        // Tolerate a wrapped 16-bit format 4 length by bounding reads to the cmap table end.
        val declaredLen = src.getShort(sub + 2).toInt() and 0xFFFF
        val subEnd = if (declaredLen >= 16 && sub.toLong() + declaredLen <= cmapEnd.toLong()) {
            sub + declaredLen
        } else {
            cmapEnd
        }
        val segCountX2 = src.getShort(sub + 6).toInt() and 0xFFFF
        if (segCountX2 == 0 || (segCountX2 and 1) != 0) return null
        val segCount = segCountX2 / 2
        if (segCount > MAX_FORMAT4_SEGMENTS) return null
        val endCodes = sub + 14
        val startCodes = endCodes + segCountX2 + 2
        val idDeltas = startCodes + segCountX2
        val idRangeOffsets = idDeltas + segCountX2
        if (idRangeOffsets + segCountX2 > subEnd) return null

        val out = ArrayList<LinearRun>()
        var prevEnd = -1
        var seenSentinel = false
        for (i in 0 until segCount) {
            val segStart = src.getShort(startCodes + i * 2).toInt() and 0xFFFF
            val segEnd = src.getShort(endCodes + i * 2).toInt() and 0xFFFF
            if (seenSentinel || segStart > segEnd || segStart <= prevEnd) return null
            prevEnd = segEnd
            if (segStart == 0xFFFF && segEnd == 0xFFFF) {
                seenSentinel = true
                continue
            }
            val delta = src.getShort(idDeltas + i * 2).toInt()
            val roPos = idRangeOffsets + i * 2
            val ro = src.getShort(roPos).toInt() and 0xFFFF
            if (ro == 0) {
                val rawStart = (segStart + delta) and 0xFFFF
                val stepsBeforeWrap = 0x10000 - rawStart
                val wrapAt = segStart + stepsBeforeWrap
                val firstEnd = minOf(segEnd, wrapAt - 1)
                if (!intersectLinear(segStart, firstEnd, rawStart.toLong(), merged, out, flag)) return null
                if (wrapAt < segEnd) {
                    if (!intersectLinear(wrapAt + 1, segEnd, 1L, merged, out, flag)) return null
                }
            } else {
                for (cp in segStart..segEnd) {
                    val idxPos = roPos.toLong() + ro.toLong() + (cp - segStart) * 2L
                    if (idxPos < sub || idxPos + 2L > subEnd.toLong()) return null
                    val raw = src.getShort(idxPos.toInt()).toInt() and 0xFFFF
                    val gid = if (raw == 0) 0 else (raw + delta) and 0xFFFF
                    if (gid == 0) continue
                    if (inRanges(cp, merged)) {
                        if (!appendMerged(out, cp, cp, gid)) return null
                    } else flag.changed = true
                }
            }
        }
        return normalizeRuns(out)
    }

    private fun readFormat12(
        src: ByteBuffer,
        sub: Int,
        cmapEnd: Int,
        merged: List<IntRange>,
        flag: ChangeFlag,
    ): List<LinearRun>? {
        if (sub + 16 > cmapEnd) return null
        val length = src.getInt(sub + 4).toLong() and 0xFFFFFFFFL
        if (length < 16L || sub.toLong() + length > cmapEnd.toLong()) return null
        val subEnd = sub + length.toInt()
        val numGroups = src.getInt(sub + 12).toLong() and 0xFFFFFFFFL
        if (numGroups > MAX_FORMAT12_GROUPS || sub + 16L + numGroups * 12L > subEnd.toLong()) return null

        val out = ArrayList<LinearRun>()
        var prevEnd = -1L
        for (i in 0L until numGroups) {
            val g = (sub + 16L + i * 12L).toInt()
            val gStart = src.getInt(g).toLong() and 0xFFFFFFFFL
            val gEnd = src.getInt(g + 4).toLong() and 0xFFFFFFFFL
            val startGid = src.getInt(g + 8).toLong() and 0xFFFFFFFFL
            if (gStart > gEnd || gStart <= prevEnd || gStart > MAX_UNICODE || gEnd > MAX_UNICODE) return null
            prevEnd = gEnd
            if (!intersectLinear(gStart.toInt(), gEnd.toInt(), startGid, merged, out, flag)) return null
        }
        return normalizeRuns(out)
    }

    private fun buildCmap(runs: List<LinearRun>, varSelectors: List<SfntCmapFormat14.VarSelector>): ByteArray? {
        val bmp = ArrayList<LinearRun>(runs.size)
        var needsFull = false
        for (r in runs) {
            if (r.start <= 0xFFFE) bmp += LinearRun(r.start, minOf(r.end, 0xFFFE), r.startGid)
            if (r.end >= 0xFFFF) needsFull = true
        }
        val format4 = buildFormat4(bmp)
        val useFormat12Only = format4 == null
        val format12 = if (needsFull || useFormat12Only) buildFormat12(runs) else null
        val format14 = if (varSelectors.isEmpty()) null else SfntCmapFormat14.build(varSelectors, MAX_OUTPUT_BYTES) ?: return null

        val records = ArrayList<Triple<Int, Int, ByteArray>>(5)
        if (useFormat12Only) {
            val f12 = format12!!
            records += Triple(0, 4, f12)
            records += Triple(3, 10, f12)
        } else {
            records += Triple(0, 3, format4)
            if (format12 != null) records += Triple(0, 4, format12)
            records += Triple(3, 1, format4)
            if (format12 != null) records += Triple(3, 10, format12)
        }
        if (format14 != null) records += Triple(0, 5, format14)

        val headerSize = 4L + records.size * 8L
        val uniqueSubs = LinkedHashSet<ByteArray>(3).apply { records.forEach { add(it.third) } }
        var cmapSize = headerSize
        for (sub in uniqueSubs) {
            if (sub.size.toLong() > MAX_OUTPUT_BYTES - cmapSize) return null
            cmapSize += sub.size.toLong()
        }
        if (cmapSize > MAX_OUTPUT_BYTES) return null

        val buf = ByteBuffer.allocate(cmapSize.toInt()).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(0)
        buf.putShort(records.size.toShort())
        val offsets = HashMap<ByteArray, Int>(4)
        var cursor = headerSize.toInt()
        for (sub in uniqueSubs) {
            offsets[sub] = cursor
            buf.position(cursor)
            buf.put(sub)
            cursor += sub.size
        }
        // Sort encoding records by (platformID, encodingID) per OpenType spec.
        records.sortWith(compareBy({ it.first }, { it.second }))
        buf.position(4)
        for ((platform, encoding, sub) in records) {
            buf.putShort(platform.toShort())
            buf.putShort(encoding.toShort())
            buf.putInt(offsets.getValue(sub))
        }
        return buf.array()
    }

    private fun buildFormat4(bmp: List<LinearRun>): ByteArray? {
        val segCount = bmp.size + 1
        val total = 16L + 8L * segCount
        if (total > 0xFFFFL) return null
        val maxPow2 = Integer.highestOneBit(segCount)
        val searchRange = 2 * maxPow2
        val buf = ByteBuffer.allocate(total.toInt()).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(4)
        buf.putShort(total.toShort())
        buf.putShort(0)
        buf.putShort((segCount * 2).toShort())
        buf.putShort(searchRange.toShort())
        buf.putShort(Integer.numberOfTrailingZeros(maxPow2).toShort())
        buf.putShort((2 * segCount - searchRange).toShort())
        for (r in bmp) buf.putShort(r.end.toShort())
        buf.putShort(0xFFFF.toShort())
        buf.putShort(0) // reservedPad
        for (r in bmp) buf.putShort(r.start.toShort())
        buf.putShort(0xFFFF.toShort())
        for (r in bmp) buf.putShort((r.startGid - r.start).toShort())
        buf.putShort(1) // sentinel idDelta
        repeat(segCount) { buf.putShort(0) } // idRangeOffset = 0
        return buf.array()
    }

    private fun buildFormat12(runs: List<LinearRun>): ByteArray {
        val total = 16 + 12 * runs.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(12)
        buf.putShort(0)
        buf.putInt(total)
        buf.putInt(0)
        buf.putInt(runs.size)
        for (r in runs) {
            buf.putInt(r.start)
            buf.putInt(r.end)
            buf.putInt(r.startGid)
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
    ): ByteArray? {
        val numTables = tables.size
        val dirEnd = HEADER_SIZE + numTables * ENTRY_SIZE
        var totalSize = dirEnd.toLong()
        for (t in tables) {
            val len = if (t === cmap) newCmap.size.toLong() else t.length.toLong()
            val padded = align4Long(len)
            if (padded > MAX_OUTPUT_BYTES - totalSize) return null
            totalSize += padded
        }

        val out = ByteArray(totalSize.toInt())
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        val maxPow2 = Integer.highestOneBit(numTables)
        val searchRange = maxPow2 * 16
        buf.putInt(flavor)
        buf.putShort(numTables.toShort())
        buf.putShort(searchRange.toShort())
        buf.putShort(Integer.numberOfTrailingZeros(maxPow2).toShort())
        buf.putShort((numTables * 16 - searchRange).toShort())

        var dataOffset = dirEnd
        var outHeadOffset = -1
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
            dataOffset += align4Long(bytesLen.toLong()).toInt()
        }
        if (outHeadOffset < 0) return null
        val adjustment = CHECKSUM_MAGIC - tableChecksum(out, 0, out.size)
        buf.putInt(outHeadOffset + HEAD_CHECKSUM_ADJUST_OFFSET, adjustment)
        return out
    }

    private fun align4Long(n: Long): Long = (n + 3L) and 3L.inv()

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
    private const val MAX_SUBTABLES = 64
    private const val MAX_FORMAT4_SEGMENTS = 8192
    private const val MAX_FORMAT12_GROUPS = 65536L
    private const val MAX_RUNS = 65536
    private const val MAX_OUTPUT_BYTES = 16L * 1024L * 1024L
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
