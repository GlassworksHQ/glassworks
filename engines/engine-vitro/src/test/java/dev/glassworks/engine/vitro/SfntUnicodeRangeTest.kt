/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.fonts.SfntUnicodeRange
import dev.glassworks.testing.RepoFiles
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // Tags remain sorted ascending, 4-byte aligned, non-overlapping.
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
        // Only Unicode cmap subtables remain (platform 0 or platform 3 encoding 1/10).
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

    @Test
    fun emptyRangesAndCollectionsReturnInputUnchanged() {
        assertSame(interBytes, SfntUnicodeRange.restrict(interBytes, emptyList()))
        val ttcf = byteArrayOf('t'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'f'.code.toByte()) + ByteArray(16)
        assertSame(ttcf, SfntUnicodeRange.restrict(ttcf, listOf(0..0xFF)))
    }

    @Test
    fun restrictsInterToGreekOnlyAndPreservesOtherTablesAndGlyphIds() {
        val originalMap = readMappedCodePoints(interBytes)
        assertTrue('A'.code in originalMap)
        assertTrue('Ω'.code in originalMap)
        assertTrue('Ж'.code in originalMap)

        val restricted = SfntUnicodeRange.restrict(interBytes, listOf(0x0370..0x03FF))
        assertValidSfnt(restricted)

        val newMap = readMappedCodePoints(restricted)
        assertFalse('A'.code in newMap)
        assertFalse('Ж'.code in newMap)
        assertEquals(originalMap['Ω'.code], newMap['Ω'.code])
        assertTrue(newMap.keys.all { it in 0x0370..0x03FF })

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
        val restricted = SfntUnicodeRange.restrict(pacificoBytes, listOf(0x10000..0x10010))
        assertValidSfnt(restricted)
        assertTrue(readMappedCodePoints(restricted).isEmpty())
    }

    @Test
    fun mergesOverlappingAndAdjacentRangesAndDropsNonUnicodeSubtables() {
        val restricted = SfntUnicodeRange.restrict(
            pacificoBytes,
            listOf(0x0041..0x0045, 0x0043..0x0048, 0x0049..0x004A),
        )
        assertValidSfnt(restricted)
        val mapped = readMappedCodePoints(restricted)
        assertTrue(mapped.isNotEmpty())
        assertTrue(mapped.keys.all { it in 0x0041..0x004A })
        assertEquals(readMappedCodePoints(pacificoBytes)['A'.code], mapped['A'.code])
    }

    @Test
    fun syntheticFormat12CmapPreservesSupplementaryPlaneCodePoints() {
        val sfnt = buildSyntheticSfntWithFormat12(
            mapOf(0x0041 to 3, 0x03A9 to 4, 0x1F600 to 5, 0x1F601 to 6),
        )
        val restricted = SfntUnicodeRange.restrict(sfnt, listOf(0x0370..0x03FF, 0x1F600..0x1F600))
        assertValidSfnt(restricted)
        assertEquals(mapOf(0x03A9 to 4, 0x1F600 to 5), readMappedCodePoints(restricted))
    }

    private fun buildSyntheticSfntWithFormat12(entries: Map<Int, Int>): ByteArray {
        val sorted = entries.entries.sortedBy { it.key }
        val f12Len = 16 + sorted.size * 12
        val cmap = ByteBuffer.allocate(4 + 8 + f12Len).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(0); putShort(1)
            putShort(3); putShort(10); putInt(12)
            putShort(12); putShort(0); putInt(f12Len); putInt(0); putInt(sorted.size)
            for ((cp, gid) in sorted) {
                putInt(cp); putInt(cp); putInt(gid)
            }
        }.array()
        val head = ByteArray(54)
        val tables = listOf("cmap" to cmap, "head" to head).sortedBy { it.first }
        val dirEnd = 12 + tables.size * 16
        val total = dirEnd + tables.sumOf { (it.second.size + 3) and 3.inv() }
        val out = ByteArray(total)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(0x00010000); buf.putShort(2); buf.putShort(32); buf.putShort(1); buf.putShort(0)
        var off = dirEnd
        for ((i, pair) in tables.withIndex()) {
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
}
