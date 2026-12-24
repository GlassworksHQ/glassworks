package dev.glassworks.raop

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.IdentityHashMap

/**
 * A plist date: seconds since 2001-01-01 00:00:00 UTC, Apple's reference date, as the binary format stores it.
 *
 * @property secondsSince2001 the time, in seconds from the reference date; negative before it.
 */
internal data class PlistDate(val secondsSince2001: Double) {
    /** The same time in milliseconds since the Unix epoch. */
    fun toEpochMillis(): Long = Math.round((secondsSince2001 + EPOCH_2001_SECONDS) * 1000.0)

    companion object {
        /** Seconds from 1970-01-01 to 2001-01-01, both UTC. */
        const val EPOCH_2001_SECONDS = 978_307_200.0

        /** The date at [millis] since the Unix epoch. */
        fun ofEpochMillis(millis: Long) = PlistDate(millis / 1000.0 - EPOCH_2001_SECONDS)
    }
}

/**
 * A plist UID, the reference number `NSKeyedArchiver` writes. Each one is its own object when written, as in
 * Python's `plistlib`, so two equal UIDs are written twice.
 *
 * @property value the reference number, 0 or more.
 */
internal class PlistUid(val value: Long) {
    init { require(value >= 0) { "a UID is never negative" } }
    override fun equals(other: Any?) = other is PlistUid && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = "PlistUid($value)"
}

/** A binary plist that's malformed, or one this reader refuses (too deep, too many objects, a cycle). */
internal class PlistException(message: String) : IOException(message)

/**
 * Apple's binary property list (`bplist00`), the format AirPlay 2 puts in `/info`, SETUP and most other bodies.
 *
 * Values map to Kotlin types: a dict is a `Map<String, Any>` in file order, an array a `List<Any>`, a string a
 * [String], an integer a [Long], a real a [Double], a boolean a [Boolean], data a [ByteArray], a date a [PlistDate]
 * and a UID a [PlistUid]. The format's null, sets and URLs, which Apple's own writers don't produce, are refused.
 *
 * Integers: the format's 1-, 2- and 4-byte forms are unsigned, the 8-byte form is signed, and the 16-byte form is a
 * signed 128-bit value that Apple and `plistlib` use for unsigned 64-bit values above [Long.MAX_VALUE]. Those read as
 * a [ULong], so they keep their value and write back the same; every other integer reads as a [Long], and one that
 * fits neither (beyond 64 bits, or below [Long.MIN_VALUE]) is refused. A UID reads only up to [Long.MAX_VALUE]:
 * `NSKeyedArchiver` writes 32-bit ones, so a larger one is refused rather than read as a [ULong].
 *
 * Written from the format as Apple's `CFBinaryPList.c` describes it. [encode] lays a file out the way Python's
 * `plistlib` does with `sort_keys=False`, byte for byte, so its tests compare against files `plistlib` made.
 */
internal object BinaryPlist {
    /** The deepest nesting [decode] follows. AirPlay's messages nest four or five levels. */
    const val MAX_DEPTH = 32

    /** The most values [decode] produces from one file, shared ones counted each time they're used. */
    const val MAX_VALUES = 100_000

    /**
     * The most data and string bytes [decode] copies out of one file, shared ones counted each time they're used:
     * four times the largest RTSP body. A small file can reference one large data object thousands of times.
     */
    const val MAX_BYTES = 4 * Rtsp.MAX_BODY

    private val MAGIC = "bplist00".toByteArray(Charsets.US_ASCII)
    private const val TRAILER = 32

    /** True when [bytes] starts with the binary plist header. */
    fun isBinaryPlist(bytes: ByteArray): Boolean =
        bytes.size >= MAGIC.size && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    /** Reads the top object of a binary plist. Throws [PlistException] for anything malformed or refused. */
    fun decode(bytes: ByteArray): Any {
        // The header, one object of at least a byte, an offset table of at least a byte, and the trailer.
        if (bytes.size < MAGIC.size + 2 + TRAILER || !isBinaryPlist(bytes)) throw PlistException("not a binary plist")
        val t = bytes.size - TRAILER
        val offsetSize = bytes[t + 6].toInt() and 0xFF
        val refSize = bytes[t + 7].toInt() and 0xFF
        if (offsetSize !in 1..8 || refSize !in 1..8) throw PlistException("bad offset or reference size")
        val count = uint(bytes, t + 8, 8)
        val top = uint(bytes, t + 16, 8)
        val table = uint(bytes, t + 24, 8)
        // Every object takes at least a byte before the table, so the count can't exceed the file size.
        if (count < 1 || count > t) throw PlistException("bad object count")
        if (top < 0 || top >= count) throw PlistException("bad top object")
        if (table < MAGIC.size + 1 || table > t || table + count * offsetSize > t) throw PlistException("bad offset table")
        val offsets = IntArray(count.toInt()) { i ->
            val o = uint(bytes, (table + i.toLong() * offsetSize).toInt(), offsetSize)
            if (o < MAGIC.size || o >= table) throw PlistException("object $i is outside the file")
            o.toInt()
        }
        return Reader(bytes, offsets, refSize, table.toInt()).read(top.toInt(), 0)
    }

    /**
     * Writes [value] as a binary plist. Takes the types [decode] returns, plus [Int], [Short], [Byte], [ULong] (above
     * [Long.MAX_VALUE] it takes the format's 16-byte form), [Float] (written as a double) and any [Map] with
     * [String] keys or [List]. Throws [IllegalArgumentException] for anything else.
     */
    fun encode(value: Any): ByteArray = Writer().write(value)

    /** An unsigned big-endian integer of [size] bytes at [pos]; -1 when it doesn't fit a [Long]'s positive range. */
    private fun uint(b: ByteArray, pos: Int, size: Int): Long {
        var v = 0L
        for (i in 0 until size) v = (v shl 8) or (b[pos + i].toLong() and 0xFF)
        return if (size == 8 && v < 0) -1 else v
    }

    private class Reader(val b: ByteArray, val offsets: IntArray, val refSize: Int, val end: Int) {
        /** The containers being read, to turn a cycle into an error instead of a stack overflow. */
        private val open = BooleanArray(offsets.size)
        private var values = 0
        private var bytes = 0L

        fun read(ref: Int, depth: Int): Any {
            if (depth > MAX_DEPTH) throw PlistException("nested too deep")
            if (++values > MAX_VALUES) throw PlistException("too many values")
            val p = offsets[ref]
            val marker = b[p].toInt() and 0xFF
            val low = marker and 0x0F
            return when (marker shr 4) {
                0x0 -> when (marker) {
                    0x08 -> false
                    0x09 -> true
                    else -> throw PlistException("unsupported marker 0x%02x".format(marker))
                }
                0x1 -> readInt(p + 1, low)
                0x2 -> when (low) {
                    2 -> java.lang.Float.intBitsToFloat(fixed(p + 1, 4).toInt()).toDouble()
                    3 -> java.lang.Double.longBitsToDouble(fixed(p + 1, 8))
                    else -> throw PlistException("bad real size")
                }
                0x3 -> if (low == 3) PlistDate(java.lang.Double.longBitsToDouble(fixed(p + 1, 8))) else throw PlistException("bad date")
                0x4 -> { val (n, at) = count(p, low, 1); copy(n); b.copyOfRange(at, at + n) }
                // Apple writes this form only for ASCII; Latin-1 reads anything else without failing.
                0x5 -> { val (n, at) = count(p, low, 1); copy(n); String(b, at, n, Charsets.ISO_8859_1) }
                0x6 -> { val (n, at) = count(p, low, 2); copy(n * 2); String(b, at, n * 2, Charsets.UTF_16BE) }
                // NSKeyedArchiver's UIDs are 32-bit; one past Long.MAX_VALUE is refused (see the class KDoc).
                0x8 -> {
                    if (low > 7) throw PlistException("UID too large")
                    PlistUid(fixed(p + 1, low + 1).also { if (it < 0) throw PlistException("UID too large") })
                }
                0xA -> container(ref) {
                    val (n, at) = count(p, low, refSize)
                    budget(n)
                    List(n) { read(ref(at + it * refSize), depth + 1) }
                }
                0xD -> container(ref) {
                    val (n, at) = count(p, low, refSize * 2)
                    budget(n * 2)
                    val map = LinkedHashMap<String, Any>(n * 2)
                    for (i in 0 until n) {
                        val key = read(ref(at + i * refSize), depth + 1) as? String ?: throw PlistException("a dict key isn't a string")
                        map[key] = read(ref(at + (n + i) * refSize), depth + 1)
                    }
                    map
                }
                else -> throw PlistException("unsupported marker 0x%02x".format(marker))
            }
        }

        /**
         * Refuses a container whose [n] children would pass [MAX_VALUES], before anything is allocated for them: a
         * small file can claim millions of one-byte references, and `List(n)` would allocate them all up front.
         */
        private fun budget(n: Int) {
            if (n > MAX_VALUES - values) throw PlistException("too many values")
        }

        /** Charges [n] bytes of data or string to [MAX_BYTES] before they're copied. */
        private fun copy(n: Int) {
            bytes += n
            if (bytes > MAX_BYTES) throw PlistException("too many bytes")
        }

        private inline fun <T> container(ref: Int, body: () -> T): T {
            if (open[ref]) throw PlistException("a container contains itself")
            open[ref] = true
            try { return body() } finally { open[ref] = false }
        }

        private fun ref(pos: Int): Int {
            val r = uint(b, pos, refSize)
            if (r < 0 || r >= offsets.size) throw PlistException("reference out of range")
            return r.toInt()
        }

        /** [size] big-endian bytes at [pos], checked against the end of the objects. */
        private fun fixed(pos: Int, size: Int): Long {
            if (pos + size > end) throw PlistException("object runs past the end")
            var v = 0L
            for (i in 0 until size) v = (v shl 8) or (b[pos + i].toLong() and 0xFF)
            return v
        }

        private fun readInt(pos: Int, low: Int): Any = when (low) {
            // 1, 2 and 4 bytes are unsigned, 8 are signed: what CFBinaryPList writes and reads.
            0, 1, 2, 3 -> fixed(pos, 1 shl low)
            // 16 bytes, signed 128-bit: Apple's form for unsigned 64-bit values above Long.MAX_VALUE, read as a ULong.
            4 -> {
                val high = fixed(pos, 8)
                val lowBits = fixed(pos + 8, 8)
                when {
                    high == 0L && lowBits < 0 -> lowBits.toULong()
                    high == 0L || (high == -1L && lowBits < 0) -> lowBits
                    else -> throw PlistException("integer wider than 64 bits")
                }
            }
            else -> throw PlistException("bad integer size")
        }

        /** An object's element count (its low nibble, or an integer after it) and where its payload starts. */
        private fun count(p: Int, low: Int, unit: Int): Pair<Int, Int> {
            var n: Long = low.toLong()
            var at = p + 1
            if (low == 0xF) {
                if (at >= end) throw PlistException("object runs past the end")
                val m = b[at].toInt() and 0xFF
                if (m shr 4 != 0x1 || (m and 0xF) > 3) throw PlistException("bad count")
                val size = 1 shl (m and 0xF)
                n = fixed(at + 1, size)
                at += 1 + size
            }
            // Checked before anything is allocated: a count can't claim more bytes than the file has. Divided, not
            // multiplied, so a huge count can't overflow past the check; what passes fits an Int, since end does.
            if (at > end || n < 0 || n > (end - at) / unit) throw PlistException("object runs past the end")
            return n.toInt() to at
        }
    }

    /** Lays a file out as Python's `plistlib` does: depth first, keys before values, equal scalars written once. */
    private class Writer {
        private val objects = ArrayList<Any>()
        private val scalars = HashMap<Any, Int>()
        private val identities = IdentityHashMap<Any, Int>()

        /** The containers [flatten] is inside, to tell a cycle from a container shared by two parents. */
        private val path = java.util.Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

        fun write(root: Any): ByteArray {
            flatten(root)
            val refSize = sizeFor(objects.size.toLong())
            val out = ByteArrayOutputStream()
            out.write(MAGIC)
            val offsets = LongArray(objects.size)
            for ((i, o) in objects.withIndex()) {
                offsets[i] = out.size().toLong()
                writeObject(out, o, refSize)
            }
            val table = out.size().toLong()
            val offsetSize = sizeFor(table)
            for (o in offsets) be(out, o, offsetSize)
            repeat(6) { out.write(0) } // five unused bytes, then the sort version
            out.write(offsetSize)
            out.write(refSize)
            be(out, objects.size.toLong(), 8)
            be(out, refOf(root).toLong(), 8)
            be(out, table, 8)
            return out.toByteArray()
        }

        private fun flatten(v: Any) {
            val key = scalarKey(v)
            if (key != null) {
                if (key in scalars) return
                scalars[key] = objects.size
            } else {
                // A container met again while still inside it is a cycle, which the format can't hold: decode
                // would refuse the file. One met again after it's done is shared, and is written once.
                if (v in path) throw IllegalArgumentException("a plist can't contain itself")
                if (v in identities) return
                identities[v] = objects.size
            }
            objects += v
            if (v !is Map<*, *> && v !is List<*>) return
            path += v
            when (v) {
                is Map<*, *> -> {
                    for (k in v.keys) flatten(k as? String ?: throw IllegalArgumentException("plist dict keys must be strings"))
                    for (x in v.values) flatten(x ?: throw IllegalArgumentException("plists have no null"))
                }
                is List<*> -> for (x in v) flatten(x ?: throw IllegalArgumentException("plists have no null"))
            }
            path -= v
        }

        /** What makes two scalars the same object, as `plistlib`'s `(type, value)`; null for containers and UIDs. */
        private fun scalarKey(v: Any): Any? = when (v) {
            is Boolean, is String, is PlistDate -> v
            is Long -> v
            is Int -> v.toLong()
            is Short -> v.toLong()
            is Byte -> v.toLong()
            is ULong -> if (v <= Long.MAX_VALUE.toULong()) v.toLong() else v
            is Double -> if (v == 0.0) 0.0 else v // 0.0 and -0.0 are one key, as in Python
            is Float -> if (v == 0f) 0.0 else v.toDouble()
            is ByteArray -> Bytes(v)
            is Map<*, *>, is List<*>, is PlistUid -> null
            else -> throw IllegalArgumentException("can't write ${v::class.java.name} to a plist")
        }

        private fun refOf(v: Any): Int = scalarKey(v)?.let { scalars.getValue(it) } ?: identities.getValue(v)

        private fun writeObject(out: ByteArrayOutputStream, v: Any, refSize: Int) {
            when (v) {
                false -> out.write(0x08)
                true -> out.write(0x09)
                is Long -> writeInt(out, v)
                is Int, is Short, is Byte -> writeInt(out, (v as Number).toLong())
                is ULong -> if (v <= Long.MAX_VALUE.toULong()) writeInt(out, v.toLong()) else {
                    out.write(0x14); be(out, 0, 8); be(out, v.toLong(), 8)
                }
                is Double -> { out.write(0x23); be(out, java.lang.Double.doubleToRawLongBits(v), 8) }
                is Float -> { out.write(0x23); be(out, java.lang.Double.doubleToRawLongBits(v.toDouble()), 8) }
                is PlistDate -> { out.write(0x33); be(out, java.lang.Double.doubleToRawLongBits(v.secondsSince2001), 8) }
                is ByteArray -> { writeSize(out, 0x40, v.size.toLong()); out.write(v) }
                is String -> if (v.all { it.code < 0x80 }) {
                    writeSize(out, 0x50, v.length.toLong()); out.write(v.toByteArray(Charsets.US_ASCII))
                } else {
                    writeSize(out, 0x60, v.length.toLong()); out.write(v.toByteArray(Charsets.UTF_16BE))
                }
                is PlistUid -> {
                    val n = sizeFor(v.value)
                    out.write(0x80 or (n - 1)); be(out, v.value, n)
                }
                is List<*> -> {
                    writeSize(out, 0xA0, v.size.toLong())
                    for (x in v) be(out, refOf(x!!).toLong(), refSize)
                }
                is Map<*, *> -> {
                    writeSize(out, 0xD0, v.size.toLong())
                    for (k in v.keys) be(out, refOf(k!!).toLong(), refSize)
                    for (x in v.values) be(out, refOf(x!!).toLong(), refSize)
                }
            }
        }

        private fun writeInt(out: ByteArrayOutputStream, v: Long) = when {
            v < 0 -> { out.write(0x13); be(out, v, 8) }
            v < 1L shl 8 -> { out.write(0x10); be(out, v, 1) }
            v < 1L shl 16 -> { out.write(0x11); be(out, v, 2) }
            v < 1L shl 32 -> { out.write(0x12); be(out, v, 4) }
            else -> { out.write(0x13); be(out, v, 8) }
        }

        private fun writeSize(out: ByteArrayOutputStream, marker: Int, n: Long) {
            if (n < 15) { out.write(marker or n.toInt()); return }
            out.write(marker or 0xF)
            writeInt(out, n)
        }
    }

    /** The bytes a count or offset needs: 1, 2, 4 or 8. */
    private fun sizeFor(n: Long): Int = when {
        n < 1L shl 8 -> 1
        n < 1L shl 16 -> 2
        n < 1L shl 32 -> 4
        else -> 8
    }

    private fun be(out: ByteArrayOutputStream, v: Long, size: Int) {
        for (i in size - 1 downTo 0) out.write((v ushr (8 * i)).toInt() and 0xFF)
    }

    /** A [ByteArray] compared by content, so equal data is written once, as `plistlib` does with `bytes`. */
    private class Bytes(val b: ByteArray) {
        override fun equals(other: Any?) = other is Bytes && other.b.contentEquals(b)
        override fun hashCode() = b.contentHashCode()
    }
}
