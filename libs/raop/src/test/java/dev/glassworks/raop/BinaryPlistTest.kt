package dev.glassworks.raop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer

/**
 * [BinaryPlist] against files Python's `plistlib` wrote (`src/test/resources/bplist/make-bplist-fixtures.py`): it reads
 * each one back to the values the script wrote, and writes those values to the same bytes. Then malformed files: it
 * refuses each one with a [PlistException] instead of looping, overflowing or allocating what the file claims.
 */
class BinaryPlistTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResourceAsStream("bplist/$name")!!.readBytes()

    private fun info(): Map<String, Any> = linkedMapOf(
        "name" to "Kitchen panel",
        "deviceID" to "02:11:22:33:44:55",
        "features" to 0x1C340405FCA00L,
        "statusFlags" to 4L,
        "protocolVersion" to "1.1",
        "keepAliveLowPower" to true,
        "keepAliveSendStatsAsBody" to false,
        "audioLatencies" to listOf(
            linkedMapOf("inputLatencyMicros" to 0L, "outputLatencyMicros" to 400000L, "type" to 100L),
            linkedMapOf("audioType" to "default", "inputLatencyMicros" to 0L, "outputLatencyMicros" to 400000L, "type" to 100L),
        ),
        "pk" to ByteArray(32) { it.toByte() },
        "initialVolume" to -20.5,
    )

    /** What types.bplist holds, as written: 2^64 - 1 is a [ULong], in the 16-byte form, and reads back as one. */
    private fun types(): List<Any> = listOf(
        0L, 1L, 255L, 256L, 65535L, 65536L, 4294967295L, 4294967296L, Long.MAX_VALUE, -1L, Long.MIN_VALUE, ULong.MAX_VALUE,
        0.5, -1.25e300,
        true, false,
        "",
        "short",
        "a string longer than fourteen characters",
        "Küche ☕",
        "🎵",
        ByteArray(0),
        ByteArray(300) { if (it < 256) it.toByte() else 0 },
        PlistDate.ofEpochMillis(java.time.Instant.parse("2026-12-05T12:00:00Z").toEpochMilli()),
        PlistDate.ofEpochMillis(java.time.Instant.parse("1999-12-31T23:59:59Z").toEpochMilli()),
        PlistUid(1),
        PlistUid(300),
        emptyList<Any>(),
        emptyMap<String, Any>(),
        linkedMapOf("nested" to linkedMapOf("deeper" to listOf(1L, listOf(2L, listOf(3L))))),
    )

    private fun wide(): Map<String, Any> = linkedMapOf(
        "numbers" to (1000L until 1300L).toList(),
        "blob" to ByteArray(70000) { (it % 251).toByte() },
    )

    private fun shared(): Map<String, Any> {
        val list = listOf("same", "same", 7L)
        return linkedMapOf("a" to list, "b" to list, "c" to listOf("same", 7L, 7.0))
    }

    @Test fun readsWhatPlistlibWrote() {
        assertPlistEquals(info(), BinaryPlist.decode(fixture("info.bplist")))
        assertPlistEquals(types(), BinaryPlist.decode(fixture("types.bplist")))
        assertPlistEquals(wide(), BinaryPlist.decode(fixture("wide.bplist")))
        assertPlistEquals(shared(), BinaryPlist.decode(fixture("shared.bplist")))
    }

    @Test fun writesWhatPlistlibWrites() {
        assertArrayEquals(fixture("info.bplist"), BinaryPlist.encode(info()))
        assertArrayEquals(fixture("types.bplist"), BinaryPlist.encode(types()))
        assertArrayEquals(fixture("wide.bplist"), BinaryPlist.encode(wide()))
        assertArrayEquals(fixture("shared.bplist"), BinaryPlist.encode(shared()))
    }

    @Test fun theWideFileUsesWideReferencesAndOffsets() {
        val b = fixture("wide.bplist")
        assertEquals(4, b[b.size - 26].toInt()) // offset size: the table starts past 65535
        assertEquals(2, b[b.size - 25].toInt()) // reference size: more than 255 objects
    }

    @Test fun roundTripsKotlinValues() {
        val v = linkedMapOf<String, Any>(
            "int" to 42, "short" to 7.toShort(), "byte" to 1.toByte(), "float" to 1.5f, "ulong" to 5uL,
            "list" to listOf("x", listOf<Any>()), "uid" to PlistUid(70000), "big" to 0x1_0000_0000_0000L,
        )
        val back = BinaryPlist.decode(BinaryPlist.encode(v))
        assertPlistEquals(
            linkedMapOf<String, Any>(
                "int" to 42L, "short" to 7L, "byte" to 1L, "float" to 1.5, "ulong" to 5L,
                "list" to listOf("x", listOf<Any>()), "uid" to PlistUid(70000), "big" to 0x1_0000_0000_0000L,
            ),
            back,
        )
        assertTrue(BinaryPlist.isBinaryPlist(BinaryPlist.encode(v)))
        assertFalse(BinaryPlist.isBinaryPlist("<?xml".toByteArray()))
    }

    @Test fun readsAFloat32Real() {
        // A one-object file: header, 0x22 and a big-endian float, a one-byte offset table, the trailer.
        val obj = byteArrayOf(0x22) + ByteBuffer.allocate(4).putFloat(2.5f).array()
        assertEquals(2.5, BinaryPlist.decode(file(obj, offsets = listOf(8))))
    }

    @Test fun refusesNullAndUnknownMarkers() {
        refuses(file(byteArrayOf(0x00), offsets = listOf(8)))
        refuses(file(byteArrayOf(0xC1.toByte(), 0x00), offsets = listOf(8))) // a set
        refuses(file(byteArrayOf(0x70), offsets = listOf(8)))
    }

    @Test fun refusesBrokenFrames() {
        val good = BinaryPlist.encode(info())
        refuses(ByteArray(0))
        refuses(good.copyOf(40))
        refuses("bplist01".toByteArray() + good.copyOfRange(8, good.size)) // another version
        refuses(good.copyOf(good.size - 1)) // the trailer cut short
        // The trailer's sizes, count, top object and table offset, each broken in turn.
        for ((at, value) in listOf(6 to 0, 6 to 9, 7 to 0, 7 to 9)) refuses(good.copyOf().also { it[it.size - 32 + at] = value.toByte() })
        refuses(trailer(good, count = 0))
        refuses(trailer(good, count = Long.MAX_VALUE))
        refuses(trailer(good, count = -1))
        refuses(trailer(good, top = 10_000))
        refuses(trailer(good, table = 3))
        refuses(trailer(good, table = good.size.toLong()))
        refuses(trailer(good, table = -1))
    }

    @Test fun refusesOffsetsAndReferencesOutOfRange() {
        // An array of one that refers to object 5 of 2.
        refuses(file(byteArrayOf(0xA1.toByte(), 5, 0x10, 1), offsets = listOf(8, 10)))
        // An offset pointing into the offset table.
        refuses(file(byteArrayOf(0x10, 1), offsets = listOf(10)))
        // An offset into the header.
        refuses(file(byteArrayOf(0x10, 1), offsets = listOf(2)))
    }

    @Test fun refusesCyclesInsteadOfOverflowingTheStack() {
        // An array that contains itself, and two dicts that contain each other.
        refuses(file(byteArrayOf(0xA1.toByte(), 0), offsets = listOf(8)))
        refuses(file(byteArrayOf(0xD1.toByte(), 2, 1, 0xD1.toByte(), 2, 0, 0x51, 'k'.code.toByte()), offsets = listOf(8, 11, 14)))
    }

    @Test fun refusesCountsLargerThanTheFile() {
        // Data, a string and an array claiming 2^31 - 1 elements in a file of a few bytes.
        for (marker in listOf(0x4F, 0x5F, 0x6F, 0xAF)) {
            refuses(file(byteArrayOf(marker.toByte(), 0x12, 0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), offsets = listOf(8)))
        }
        // An 8-byte count with the sign bit set.
        refuses(file(byteArrayOf(0x4F, 0x13, 0x80.toByte(), 0, 0, 0, 0, 0, 0, 0), offsets = listOf(8)))
        // A count whose own integer runs past the objects.
        refuses(file(byteArrayOf(0x4F, 0x13, 0x01), offsets = listOf(8)))
        // A 16-byte integer that needs more than 64 bits.
        refuses(file(byteArrayOf(0x14) + ByteArray(7) + byteArrayOf(1) + ByteArray(8), offsets = listOf(8)))
    }

    @Test fun unsignedValuesAboveLongMaxKeepTheirValue() {
        for (v in listOf(Long.MAX_VALUE.toULong() + 1uL, 0xDEAD_BEEF_0000_0001uL, ULong.MAX_VALUE)) {
            val file = BinaryPlist.encode(listOf(v))
            assertEquals(listOf(v), BinaryPlist.decode(file))
            assertArrayEquals(file, BinaryPlist.encode(BinaryPlist.decode(file)))
        }
        // The 16-byte form of a value that fits a Long reads as a Long: -1, and 5, both sign-extended to 128 bits.
        val minusOne = byteArrayOf(0x14) + ByteArray(16) { 0xFF.toByte() }
        assertEquals(-1L, BinaryPlist.decode(file(minusOne, offsets = listOf(8))))
        assertEquals(5L, BinaryPlist.decode(file(byteArrayOf(0x14) + ByteArray(15) + byteArrayOf(5), offsets = listOf(8))))
        // Below Long.MIN_VALUE: all ones on top, a clear sign bit below. Neither a Long nor a ULong.
        refuses(file(byteArrayOf(0x14) + ByteArray(8) { 0xFF.toByte() } + ByteArray(8), offsets = listOf(8)))
        // A UID past Long.MAX_VALUE is refused, not turned negative.
        refuses(file(byteArrayOf(0x87.toByte(), 0x80.toByte()) + ByteArray(7), offsets = listOf(8)))
    }

    @Test fun refusesCountsThatOverflowWhenMultiplied() {
        // An array whose 8-byte count times a 4-byte reference is 2^64: zero once it wraps, which slipped past the
        // bounds check as an empty array. A one-byte reference table can't need a 4-byte reference, so build it by hand.
        val objects = byteArrayOf(0xAF.toByte(), 0x13, 0x40, 0, 0, 0, 0, 0, 0, 0)
        val t = ByteBuffer.allocate(32).put(ByteArray(6)).put(1).put(4).putLong(1).putLong(0).putLong(8L + objects.size).array()
        refuses("bplist00".toByteArray() + objects + byteArrayOf(8) + t)
        // A UTF-16 string of 2^63 - 1 characters: times two it wraps to -2, which passed the check and then threw
        // StringIndexOutOfBoundsException instead of PlistException.
        refuses(file(byteArrayOf(0x6F, 0x13, 0x7F) + ByteArray(7) { 0xFF.toByte() }, offsets = listOf(8)))
    }

    @Test fun refusesAContainerLargerThanTheValueBudgetBeforeAllocatingIt() {
        // A shallow array and a dict claiming more than MAX_VALUES children. Their counts fit the file, so only the
        // value budget stops them, and it must do so on the count, before List(n) or the map is allocated and before
        // any child is read: every reference is out of range, so reading the first child would fail another way.
        for ((marker, perEntry) in listOf(0xAF to 1, 0xDF to 2)) {
            val n = BinaryPlist.MAX_VALUES + 1
            val objects = byteArrayOf(marker.toByte(), 0x12) + ByteBuffer.allocate(4).putInt(n).array() + ByteArray(n * perEntry) { 5 }
            val t = ByteBuffer.allocate(32).put(ByteArray(6)).put(4).put(1).putLong(1).putLong(0).putLong(8L + objects.size).array()
            val bytes = "bplist00".toByteArray() + objects + ByteBuffer.allocate(4).putInt(8).array() + t
            val e = try { BinaryPlist.decode(bytes); null } catch (e: PlistException) { e }
            assertEquals("too many values", e?.message)
        }
        // Exactly MAX_VALUES - 1 children (the array itself is the first value) still reads.
        assertEquals(BinaryPlist.MAX_VALUES - 1, (BinaryPlist.decode(BinaryPlist.encode(List(BinaryPlist.MAX_VALUES - 1) { 1L })) as List<*>).size)
    }

    @Test fun refusesAFileThatCopiesOneObjectTooManyTimes() {
        // One 64 KiB data object, and one 32 Ki-character string, each referenced by every element of an array: a file
        // of about 64 KiB that would copy hundreds of MiB, well inside MAX_VALUES. The byte budget stops each one.
        val data = ByteArray(64 * 1024) { it.toByte() }
        val copies = BinaryPlist.MAX_BYTES / data.size + 1
        for (big in listOf<Any>(data, "a".repeat(data.size), "☕".repeat(data.size / 2))) {
            val file = BinaryPlist.encode(List(copies) { big })
            assertTrue(file.size < data.size + copies * 2 + 100)
            val e = try { BinaryPlist.decode(file); null } catch (e: PlistException) { e }
            assertEquals("too many bytes", e?.message)
        }
        // Up to the budget, sharing still reads.
        val fits = BinaryPlist.decode(BinaryPlist.encode(List(copies - 1) { data })) as List<*>
        assertEquals(copies - 1, fits.size)
        assertArrayEquals(data, fits.last() as ByteArray)
    }

    @Test fun refusesToWriteACycle() {
        val list = ArrayList<Any>()
        list.add(list)
        try { BinaryPlist.encode(list); fail("wrote a list that contains itself") } catch (_: IllegalArgumentException) {}
        val a = LinkedHashMap<String, Any>()
        val b = linkedMapOf<String, Any>("a" to a)
        a["b"] = listOf(b)
        try { BinaryPlist.encode(a); fail("wrote two maps that contain each other") } catch (_: IllegalArgumentException) {}
        // A container shared by two parents isn't a cycle: written once, read twice.
        val shared = listOf(1L, 2L)
        assertEquals(listOf(listOf(shared, shared), shared), BinaryPlist.decode(BinaryPlist.encode(listOf(listOf(shared, shared), shared))))
    }

    @Test fun refusesDeepNesting() {
        var v: Any = listOf(1L)
        repeat(BinaryPlist.MAX_DEPTH + 1) { v = listOf(v) }
        refuses(BinaryPlist.encode(v))
    }

    @Test fun refusesAFileThatExpandsExponentially() {
        // Each level is one list used ten times by the next: 30 objects in the file, 10^10 values once read.
        var v: Any = listOf(1L)
        repeat(10) { val inner = v; v = List(10) { inner } }
        val file = BinaryPlist.encode(v)
        assertTrue(file.size < 500)
        refuses(file)
    }

    @Test fun refusesWhatItCantWrite() {
        for (bad in listOf<Any>(Any(), mapOf(1 to "x"), listOf(null), mapOf("k" to null))) {
            try { BinaryPlist.encode(bad); fail("wrote $bad") } catch (_: IllegalArgumentException) {}
        }
    }

    private fun refuses(b: ByteArray) {
        try { BinaryPlist.decode(b); fail("read a malformed plist") } catch (_: PlistException) {}
    }

    /** A file of [objects] (starting at offset 8) with a 1-byte offset table of [offsets], top object 0. */
    private fun file(objects: ByteArray, offsets: List<Int>): ByteArray {
        val table = 8 + objects.size
        val t = ByteBuffer.allocate(32).put(ByteArray(6)).put(1).put(1)
            .putLong(offsets.size.toLong()).putLong(0).putLong(table.toLong()).array()
        return "bplist00".toByteArray() + objects + ByteArray(offsets.size) { offsets[it].toByte() } + t
    }

    private fun trailer(good: ByteArray, count: Long? = null, top: Long? = null, table: Long? = null): ByteArray {
        val b = good.copyOf()
        val t = ByteBuffer.wrap(b, b.size - 24, 24)
        if (count != null) t.putLong(b.size - 24, count)
        if (top != null) t.putLong(b.size - 16, top)
        if (table != null) t.putLong(b.size - 8, table)
        return b
    }

    private fun assertPlistEquals(want: Any, got: Any, path: String = "") {
        when (want) {
            is Map<*, *> -> {
                assertTrue("$path is ${got::class.java}", got is Map<*, *>)
                got as Map<*, *>
                assertEquals("$path keys, in order", want.keys.toList(), got.keys.toList())
                for ((k, v) in want) assertPlistEquals(v!!, got[k]!!, "$path.$k")
            }
            is List<*> -> {
                assertTrue("$path is ${got::class.java}", got is List<*>)
                got as List<*>
                assertEquals("$path size", want.size, got.size)
                want.forEachIndexed { i, v -> assertPlistEquals(v!!, got[i]!!, "$path[$i]") }
            }
            is ByteArray -> assertArrayEquals(path, want, got as ByteArray)
            else -> assertEquals(path, want, got)
        }
    }
}
