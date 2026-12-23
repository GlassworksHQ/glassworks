/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.fonts.CssFontFaces
import dev.glassworks.engine.vitro.fonts.SfntUnicodeRange
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for SFNT `cmap` restriction used by CSS `unicode-range` (#2628). */
class SfntUnicodeRangeTest {
    private val interBytes = File(RepoFiles.root, "core/src/main/res/font/inter.ttf").readBytes()
    private val pacificoBytes = File(
        RepoFiles.root,
        "engines/engine-vitro/src/test/parity/fixtures/fonts/pacifico.ttf",
    ).readBytes()

    private class TableInfo(val tag: String, val checksum: Int, val offset: Int, val length: Int)

    private fun readTables(sfnt: ByteArray): List<TableInfo> {
        val buf = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        val count = buf.getShort(4).toInt() and 0xFFFF
        return (0 until count).map { i ->
            val rec = 12 + i * 16
            val tag = String(sfnt, rec, 4, Charsets.US_ASCII)
            TableInfo(tag, buf.getInt(rec + 4), buf.getInt(rec + 8), buf.getInt(rec + 12))
        }
    }

    private fun assertValidSfnt(sfnt: ByteArray) {
        val buf = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0xB1B0AFBA.toInt(), SfntUnicodeRange.tableChecksum(sfnt, 0, sfnt.size))
        val tables = readTables(sfnt)
        assertEquals(tables.map { it.tag }.sorted(), tables.map { it.tag })
        val byOffset = tables.sortedBy { it.offset }
        for (i in byOffset.indices) {
            val t = byOffset[i]
            assertEquals("offset aligned for ${t.tag}", 0, t.offset and 3)
            if (i + 1 < byOffset.size) {
                assertTrue("overlap after ${t.tag}", t.offset + t.length <= byOffset[i + 1].offset)
            }
            val expectedChecksum = if (t.tag == "head") {
                val headCopy = sfnt.copyOfRange(t.offset, t.offset + t.length)
                ByteBuffer.wrap(headCopy).order(ByteOrder.BIG_ENDIAN).putInt(8, 0)
                SfntUnicodeRange.tableChecksum(headCopy, 0, headCopy.size)
            } else {
                SfntUnicodeRange.tableChecksum(sfnt, t.offset, t.length)
            }
            assertEquals("checksum for ${t.tag}", expectedChecksum, t.checksum)
        }
        val cmap = tables.single { it.tag == "cmap" }
        val subCount = buf.getShort(cmap.offset + 2).toInt() and 0xFFFF
        for (i in 0 until subCount) {
            val rec = cmap.offset + 4 + i * 8
            val platform = buf.getShort(rec).toInt() and 0xFFFF
            val encoding = buf.getShort(rec + 2).toInt() and 0xFFFF
            assertTrue(
                "unexpected cmap subtable ($platform, $encoding)",
                platform == 0 || (platform == 3 && (encoding == 1 || encoding == 10)),
            )
        }
    }

    private fun readMappedCodePoints(sfnt: ByteArray): Map<Int, Int> {
        val buf = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        val cmap = readTables(sfnt).single { it.tag == "cmap" }
        val subCount = buf.getShort(cmap.offset + 2).toInt() and 0xFFFF
        val out = LinkedHashMap<Int, Int>()
        for (i in 0 until subCount) {
            val rec = cmap.offset + 4 + i * 8
            val platform = buf.getShort(rec).toInt() and 0xFFFF
            val encoding = buf.getShort(rec + 2).toInt() and 0xFFFF
            if (platform != 3 || (encoding != 1 && encoding != 10)) continue
            val sub = cmap.offset + buf.getInt(rec + 4)
            when (buf.getShort(sub).toInt() and 0xFFFF) {
                4 -> {
                    val segCountX2 = buf.getShort(sub + 6).toInt() and 0xFFFF
                    val segCount = segCountX2 / 2
                    val endCodes = sub + 14
                    val startCodes = endCodes + segCountX2 + 2
                    val idDeltas = startCodes + segCountX2
                    val idRangeOffsets = idDeltas + segCountX2
                    for (s in 0 until segCount) {
                        val st = buf.getShort(startCodes + s * 2).toInt() and 0xFFFF
                        val en = buf.getShort(endCodes + s * 2).toInt() and 0xFFFF
                        if (st == 0xFFFF && en == 0xFFFF) continue
                        val delta = buf.getShort(idDeltas + s * 2).toInt()
                        val roPos = idRangeOffsets + s * 2
                        val ro = buf.getShort(roPos).toInt() and 0xFFFF
                        for (cp in st..en) {
                            val gid = if (ro == 0) {
                                (cp + delta) and 0xFFFF
                            } else {
                                val raw = buf.getShort(roPos + ro + (cp - st) * 2).toInt() and 0xFFFF
                                if (raw == 0) 0 else (raw + delta) and 0xFFFF
                            }
                            if (gid != 0) out[cp] = gid
                        }
                    }
                }
                12 -> {
                    val numGroups = buf.getInt(sub + 12)
                    for (g in 0 until numGroups) {
                        val p = sub + 16 + g * 12
                        val st = buf.getInt(p)
                        val en = buf.getInt(p + 4)
                        val startGid = buf.getInt(p + 8)
                        for (cp in st..en) out[cp] = startGid + (cp - st)
                    }
                }
            }
        }
        return out
    }

    private fun readUint24(buf: ByteBuffer, pos: Int): Int =
        ((buf.get(pos).toInt() and 0xFF) shl 16) or
            ((buf.get(pos + 1).toInt() and 0xFF) shl 8) or
            (buf.get(pos + 2).toInt() and 0xFF)

    private fun putUint24(buf: ByteBuffer, v: Int) {
        buf.put((v ushr 16).toByte())
        buf.put((v ushr 8).toByte())
        buf.put(v.toByte())
    }

    private fun packSfnt(tables: List<Pair<String, ByteArray>>): ByteArray {
        val sorted = tables.sortedBy { it.first }
        val dirEnd = 12 + sorted.size * 16
        val total = dirEnd + sorted.sumOf { (it.second.size + 3) and 3.inv() }
        val out = ByteArray(total)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        val maxPow2 = Integer.highestOneBit(sorted.size)
        val searchRange = maxPow2 * 16
        buf.putInt(0x00010000)
        buf.putShort(sorted.size.toShort())
        buf.putShort(searchRange.toShort())
        buf.putShort(Integer.numberOfTrailingZeros(maxPow2).toShort())
        buf.putShort((sorted.size * 16 - searchRange).toShort())
        var off = dirEnd
        for ((i, pair) in sorted.withIndex()) {
            val (tag, data) = pair
            data.copyInto(out, off)
            val rec = 12 + i * 16
            tag.toByteArray(Charsets.US_ASCII).copyInto(out, rec)
            buf.putInt(rec + 4, SfntUnicodeRange.tableChecksum(out, off, data.size))
            buf.putInt(rec + 8, off)
            buf.putInt(rec + 12, data.size)
            off += (data.size + 3) and 3.inv()
        }
        return out
    }

    private fun format12Subtable(groups: List<Triple<Int, Int, Int>>, numGroupsOverride: Int? = null): ByteArray {
        val len = 16 + groups.size * 12
        return ByteBuffer.allocate(len).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(12); putShort(0); putInt(len); putInt(0); putInt(numGroupsOverride ?: groups.size)
            for ((st, en, gid) in groups) { putInt(st); putInt(en); putInt(gid) }
        }.array()
    }

    private fun singleCmapSfnt(platform: Int, encoding: Int, subtable: ByteArray): ByteArray {
        val cmap = ByteBuffer.allocate(4 + 8 + subtable.size).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(1)
            putShort(platform.toShort()); putShort(encoding.toShort()); putInt(12)
            put(subtable)
        }.array()
        return packSfnt(listOf("cmap" to cmap, "head" to ByteArray(54)))
    }

    @Test
    fun emptyRangesReturnsInputUnchangedAndCollectionsFailSafe() {
        assertSame(interBytes, SfntUnicodeRange.restrict(interBytes, emptyList()))
        val ttcf = byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte()) + ByteArray(64)
        assertNull(SfntUnicodeRange.restrict(ttcf, listOf(0..0xFF)))
    }

    @Test
    fun malformedDirectoriesAndUnsupportedCmapsFailSafe() {
        // Overlapping tables: make head point inside cmap.
        val valid = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x0041, 0x0041, 3))))
        val overlapping = valid.copyOf()
        val ob = ByteBuffer.wrap(overlapping).order(ByteOrder.BIG_ENDIAN)
        val cmapOff = ob.getInt(12 + 8)
        ob.putInt(12 + 16 + 8, cmapOff)
        assertNull(SfntUnicodeRange.restrict(overlapping, listOf(0..0xFF)))

        // Duplicate tags.
        val dupTag = valid.copyOf()
        "cmap".toByteArray(Charsets.US_ASCII).copyInto(dupTag, 12 + 16)
        assertNull(SfntUnicodeRange.restrict(dupTag, listOf(0..0xFF)))

        // Table offset past EOF.
        val pastEof = valid.copyOf()
        ByteBuffer.wrap(pastEof).order(ByteOrder.BIG_ENDIAN).putInt(12 + 8, pastEof.size + 4)
        assertNull(SfntUnicodeRange.restrict(pastEof, listOf(0..0xFF)))

        // Huge format 12 numGroups.
        val hugeGroups = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x41, 0x41, 3)), numGroupsOverride = 0x7FFFFFFF))
        assertNull(SfntUnicodeRange.restrict(hugeGroups, listOf(0..0xFF)))

        // startCharCode > endCharCode in format 12.
        val inverted = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x0050, 0x0041, 3))))
        assertNull(SfntUnicodeRange.restrict(inverted, listOf(0..0xFF)))

        // Unsupported cmap format (only Mac Roman format 0, no Unicode subtable).
        val macOnly = ByteArray(262).also { it[1] = 0; it[6 + 0x41] = 3 }
        assertNull(SfntUnicodeRange.restrict(singleCmapSfnt(1, 0, macOnly), listOf(0..0xFF)))

        // Unsupported Unicode cmap format (format 2).
        val fmt2 = ByteArray(16).also { it[1] = 2 }
        assertNull(SfntUnicodeRange.restrict(singleCmapSfnt(3, 1, fmt2), listOf(0..0xFF)))

        // Symbol (3, 0) only cmap fails safe instead of ignoring unicode-range.
        val symbol = ByteArray(24).also { it[1] = 4; it[3] = 24; it[7] = 2 }
        assertNull(SfntUnicodeRange.restrict(singleCmapSfnt(3, 0, symbol), listOf(0..0xFF)))

        // Overlapping / unsorted format 12 groups fail safe.
        val f12Overlap = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x41, 0x45, 3), Triple(0x44, 0x48, 8))))
        assertNull(SfntUnicodeRange.restrict(f12Overlap, listOf(0..0xFF)))

        // Overlapping / unsorted format 4 segments fail safe.
        val f4Overlap = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(4); putShort(32); putShort(0); putShort(4); putShort(4); putShort(1); putShort(0)
            putShort(0x45); putShort(0x46); putShort(0) // endCodes (overlapping 0x44..0x45)
            putShort(0x41); putShort(0x44)              // startCodes
            putShort(1); putShort(1)                    // idDeltas
            putShort(0); putShort(0)                    // idRangeOffsets
        }.array()
        assertNull(SfntUnicodeRange.restrict(singleCmapSfnt(3, 1, f4Overlap), listOf(0..0xFF)))
    }

    @Test
    fun alreadySubsettedFontReturnsOriginalArrayAndWrappedFormat4LengthIsBounded() {
        val subset = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x41, 0x43, 3))))
        assertSame(subset, SfntUnicodeRange.restrict(subset, listOf(0x0000..0x00FF)))

        // Format 4 with wrapped 16-bit length (0) still parses safely bounded to cmapEnd.
        val f4Wrapped = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(4); putShort(0); putShort(0); putShort(4); putShort(4); putShort(1); putShort(0)
            putShort(0x43); putShort(0xFFFF.toShort()); putShort(0)
            putShort(0x41); putShort(0xFFFF.toShort())
            putShort((3 - 0x41).toShort()); putShort(1)
            putShort(0); putShort(0)
        }.array()
        val wrappedSfnt = singleCmapSfnt(3, 1, f4Wrapped)
        val restricted = SfntUnicodeRange.restrict(wrappedSfnt, listOf(0x41..0x42))!!
        assertValidSfnt(restricted)
        assertEquals(mapOf(0x41 to 3, 0x42 to 4), readMappedCodePoints(restricted))
    }

    @Test
    fun hugeFullUnicodeFormat12RunRestrictsWithoutExpandingEveryCodePoint() {
        // Maps 65,535 consecutive code points in one format 12 group without per-cp allocation.
        val sfnt = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x00000, 0x0FFFE, 1))))
        val restricted = SfntUnicodeRange.restrict(sfnt, listOf(0x00000..0x01000))
        assertNotNull(restricted)
        assertTrue(restricted !== sfnt)
        assertValidSfnt(restricted!!)
        val buf = ByteBuffer.wrap(restricted).order(ByteOrder.BIG_ENDIAN)
        val cmap = readTables(restricted).single { it.tag == "cmap" }
        assertTrue("restricted huge run must stay compact", cmap.length < 256)
        assertTrue(buf.getShort(cmap.offset + 2).toInt() >= 2)
    }

    @Test
    fun restrictsInterToGreekOnlyAndPreservesOtherTablesAndGlyphIds() {
        val originalMap = readMappedCodePoints(interBytes)
        assertTrue('A'.code in originalMap)
        assertTrue('Ω'.code in originalMap)
        assertTrue('Ж'.code in originalMap)

        val restricted = SfntUnicodeRange.restrict(interBytes, listOf(0x0370..0x03FF))!!
        assertValidSfnt(restricted)

        val newMap = readMappedCodePoints(restricted)
        assertEquals(originalMap.filterKeys { it in 0x0370..0x03FF }, newMap)

        val origTables = readTables(interBytes).associateBy { it.tag }
        val newTables = readTables(restricted).associateBy { it.tag }
        assertEquals(origTables.keys, newTables.keys)
        for ((tag, orig) in origTables) {
            if (tag == "cmap" || tag == "head") continue
            val nw = newTables.getValue(tag)
            assertArrayEquals(
                "table $tag must stay byte-for-byte identical",
                interBytes.copyOfRange(orig.offset, orig.offset + orig.length),
                restricted.copyOfRange(nw.offset, nw.offset + nw.length),
            )
        }
    }

    @Test
    fun emptyIntersectionProducesValidSentinelCmap() {
        val restricted = SfntUnicodeRange.restrict(pacificoBytes, listOf(0x10000..0x10010))!!
        assertValidSfnt(restricted)
        assertTrue(readMappedCodePoints(restricted).isEmpty())
    }

    @Test
    fun mergesOverlappingAndAdjacentRangesAndDropsNonUnicodeSubtables() {
        val restricted = SfntUnicodeRange.restrict(
            pacificoBytes,
            listOf(0x0041..0x0045, 0x0043..0x0048, 0x0049..0x004A),
        )!!
        assertValidSfnt(restricted)
        val mapped = readMappedCodePoints(restricted)
        assertTrue(mapped.isNotEmpty())
        assertTrue(mapped.keys.all { it in 0x0041..0x004A })
        assertEquals(readMappedCodePoints(pacificoBytes)['A'.code], mapped['A'.code])
    }

    @Test
    fun preservesFormat14VariationSequencesForKeptCodePoints() {
        val f12 = format12Subtable(listOf(Triple(0x4E00, 0x4E05, 10), Triple(0x9999, 0x9999, 20)))
        val vs = 0xFE01
        val defOff = 10 + 11
        val nonDefOff = defOff + 4 + 4
        val f14Len = nonDefOff + 4 + 2 * 5
        val f14 = ByteBuffer.allocate(f14Len).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(14); putInt(f14Len); putInt(1)
            putUint24(this, vs); putInt(defOff); putInt(nonDefOff)
            // Default UVS: U+4E00..U+4E05 (additionalCount = 5)
            putInt(1); putUint24(this, 0x4E00); put(5)
            // Non-default UVS: U+4E02 -> gid 77, U+9999 -> gid 88
            putInt(2)
            putUint24(this, 0x4E02); putShort(77)
            putUint24(this, 0x9999); putShort(88)
        }.array()
        val f12Off = 4 + 2 * 8
        val f14Off = f12Off + f12.size
        val cmap = ByteBuffer.allocate(f14Off + f14.size).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(2)
            putShort(0); putShort(5); putInt(f14Off)
            putShort(3); putShort(10); putInt(f12Off)
            put(f12); put(f14)
        }.array()
        val sfnt = packSfnt(listOf("cmap" to cmap, "head" to ByteArray(54)))

        val restricted = SfntUnicodeRange.restrict(sfnt, listOf(0x4E02..0x4E03))!!
        assertValidSfnt(restricted)
        assertEquals(mapOf(0x4E02 to 12, 0x4E03 to 13), readMappedCodePoints(restricted))

        val buf = ByteBuffer.wrap(restricted).order(ByteOrder.BIG_ENDIAN)
        val outCmap = readTables(restricted).single { it.tag == "cmap" }
        val subCount = buf.getShort(outCmap.offset + 2).toInt() and 0xFFFF
        var outF14 = -1
        for (i in 0 until subCount) {
            val rec = outCmap.offset + 4 + i * 8
            if ((buf.getShort(rec).toInt() and 0xFFFF) == 0 && (buf.getShort(rec + 2).toInt() and 0xFFFF) == 5) {
                outF14 = outCmap.offset + buf.getInt(rec + 4)
            }
        }
        assertTrue("expected format 14 subtable to be preserved", outF14 >= 0)
        assertEquals(14, buf.getShort(outF14).toInt() and 0xFFFF)
        assertEquals(1, buf.getInt(outF14 + 6))
        assertEquals(vs, readUint24(buf, outF14 + 10))
        val outDef = outF14 + buf.getInt(outF14 + 13)
        assertEquals(1, buf.getInt(outDef))
        assertEquals(0x4E02, readUint24(buf, outDef + 4))
        assertEquals(1, buf.get(outDef + 7).toInt() and 0xFF) // U+4E02..U+4E03
        val outNonDef = outF14 + buf.getInt(outF14 + 17)
        assertEquals(1, buf.getInt(outNonDef))
        assertEquals(0x4E02, readUint24(buf, outNonDef + 4))
        assertEquals(77, buf.getShort(outNonDef + 7).toInt() and 0xFFFF)
    }

    @Test
    fun syntheticFormat12CmapPreservesSupplementaryPlaneCodePoints() {
        val sfnt = singleCmapSfnt(
            3,
            10,
            format12Subtable(listOf(Triple(0x0041, 0x0041, 3), Triple(0x03A9, 0x03A9, 4), Triple(0x1F600, 0x1F601, 5))),
        )
        val restricted = SfntUnicodeRange.restrict(sfnt, listOf(0x0370..0x03FF, 0x1F600..0x1F600))!!
        assertValidSfnt(restricted)
        assertEquals(mapOf(0x03A9 to 4, 0x1F600 to 5), readMappedCodePoints(restricted))
    }

    @Test
    fun hostileFormat14ExpansionTripsPieceCapFast() {
        val groups = (0 until 65536).map { Triple(it * 2, it * 2, 1) }
        val f12 = format12Subtable(groups)
        val selCount = 256
        val rangesPerSel = 256
        val defTableSize = 4 + rangesPerSel * 4
        val headerSize = 10 + selCount * 11
        val f14Len = headerSize + defTableSize
        val f14 = ByteBuffer.allocate(f14Len).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(14); putInt(f14Len); putInt(selCount)
            for (s in 0 until selCount) {
                putUint24(this, 0xE0100 + s)
                putInt(headerSize) // share one default UVS table covering U+0000..U+FFFF
                putInt(0)
            }
            putInt(rangesPerSel)
            for (r in 0 until rangesPerSel) {
                putUint24(this, r * 256)
                put(255.toByte())
            }
        }.array()
        val f12Off = 4 + 2 * 8
        val f14Off = f12Off + f12.size
        val cmap = ByteBuffer.allocate(f14Off + f14.size).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(2)
            putShort(0); putShort(5); putInt(f14Off)
            putShort(3); putShort(10); putInt(f12Off)
            put(f12); put(f14)
        }.array()
        val sfnt = packSfnt(listOf("cmap" to cmap, "head" to ByteArray(54)))

        val startNs = System.nanoTime()
        assertNull("hostile format 14 expansion must trip cap", SfntUnicodeRange.restrict(sfnt, listOf(0..0x1FFFF)))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("hostile format 14 check took ${elapsedMs}ms", elapsedMs < 5000L)
    }

    @Test
    fun duplicateFormat14SelectorsAcrossSubtablesDeduplicate() {
        val f12 = format12Subtable(listOf(Triple(0x4E02, 0x4E02, 12)))
        fun f14With(gid: Int): ByteArray {
            val nonDefOff = 10 + 11
            val len = nonDefOff + 4 + 5
            return ByteBuffer.allocate(len).order(ByteOrder.BIG_ENDIAN).apply {
                putShort(14); putInt(len); putInt(1)
                putUint24(this, 0xFE01); putInt(0); putInt(nonDefOff)
                putInt(1); putUint24(this, 0x4E02); putShort(gid.toShort())
            }.array()
        }
        val f14a = f14With(77)
        val f14b = f14With(99)
        val f12Off = 4 + 3 * 8
        val f14aOff = f12Off + f12.size
        val f14bOff = f14aOff + f14a.size
        val cmap = ByteBuffer.allocate(f14bOff + f14b.size).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(3)
            putShort(0); putShort(5); putInt(f14aOff)
            putShort(0); putShort(5); putInt(f14bOff)
            putShort(3); putShort(10); putInt(f12Off)
            put(f12); put(f14a); put(f14b)
        }.array()
        val sfnt = packSfnt(listOf("cmap" to cmap, "head" to ByteArray(54)))

        val restricted = SfntUnicodeRange.restrict(sfnt, listOf(0x4E02..0x4E02))!!
        assertValidSfnt(restricted)
        val buf = ByteBuffer.wrap(restricted).order(ByteOrder.BIG_ENDIAN)
        val outCmap = readTables(restricted).single { it.tag == "cmap" }
        val subCount = buf.getShort(outCmap.offset + 2).toInt() and 0xFFFF
        var outF14 = -1
        for (i in 0 until subCount) {
            val rec = outCmap.offset + 4 + i * 8
            if ((buf.getShort(rec).toInt() and 0xFFFF) == 0 && (buf.getShort(rec + 2).toInt() and 0xFFFF) == 5) {
                outF14 = outCmap.offset + buf.getInt(rec + 4)
            }
        }
        assertEquals(1, buf.getInt(outF14 + 6))
        val outNonDef = outF14 + buf.getInt(outF14 + 17)
        assertEquals(99, buf.getShort(outNonDef + 7).toInt() and 0xFFFF)
    }

    @Test
    fun excessiveUnicodeRangesAndMalformedHeaderFieldsFailSafe() {
        val valid = singleCmapSfnt(3, 10, format12Subtable(listOf(Triple(0x41, 0x41, 3))))
        val tooMany = (0..CssFontFaces.MAX_UNICODE_RANGES).map { it..it }
        assertNull(SfntUnicodeRange.restrict(valid, tooMany))

        val cssRanges = (0..1500).joinToString(",") { "U+${it.toString(16)}" }
        val sheet = CssFontFaces.parse("@font-face{font-family:X;src:url(x.ttf);unicode-range:$cssRanges}", "http://homeassistant.local/f.css")
        assertEquals(CssFontFaces.MAX_UNICODE_RANGES + 1, sheet.faces.single().unicodeRanges.size)

        // numTables = 0
        val zeroTables = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).apply { putInt(0x00010000); putShort(0) }.array()
        assertNull(SfntUnicodeRange.restrict(zeroTables, listOf(0..0xFF)))

        // Negative table offset
        val negOffset = valid.copyOf()
        ByteBuffer.wrap(negOffset).order(ByteOrder.BIG_ENDIAN).putInt(12 + 8, -4)
        assertNull(SfntUnicodeRange.restrict(negOffset, listOf(0..0xFF)))

        // Out-of-bounds format 4 idRangeOffset
        val badRo = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(4); putShort(32); putShort(0); putShort(4); putShort(4); putShort(1); putShort(0)
            putShort(0x43); putShort(0xFFFF.toShort()); putShort(0)
            putShort(0x41); putShort(0xFFFF.toShort())
            putShort(0); putShort(1)
            putShort(0x1000); putShort(0)
        }.array()
        assertNull(SfntUnicodeRange.restrict(singleCmapSfnt(3, 1, badRo), listOf(0x41..0x43)))
    }
}
