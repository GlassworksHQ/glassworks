/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import java.io.File
import java.io.InputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipFile

/**
 * Bytes of DEX instructions in the APK baseline's hot methods, as in Kiln's listedCode (#4769).
 * Two sequential passes over each compressed DEX: class data names the code offsets, which usually
 * precede it. Keep only indices and offsets, never a whole DEX or a copy on the panel's storage.
 * Only our own installed APK. Unknown layouts and truncated inputs fail the check.
 */
internal fun listedCode(apk: File, ready: () -> Boolean): Long = ZipFile(apk).use { zip ->
    val profile = requireNotNull(zip.getEntry("assets/dexopt/baseline.prof"))
    zip.getInputStream(profile).use { raw ->
        val header = Cursor(raw)
        require(header.text(8) == "pro\u0000010\u0000")
        val count = header.byte()
        header.skip(8) // uncompressed and compressed sizes
        InflaterInputStream(raw).buffered().use { data ->
            val input = Cursor(data)
            val parts = List(count) {
                val length = input.short()
                val classes = input.short()
                val hot = input.int()
                val checksum = input.int()
                val methods = input.int()
                require(methods in 0..65536 && hot in 0..methods * 4 && hot % 4 == 0)
                Part(input.text(length), classes, hot / 4, checksum, methods)
            }
            var bytes = 0L
            for (part in parts) {
                val hot = BooleanArray(part.methods)
                var method = 0
                repeat(part.hot) {
                    method += input.short()
                    require(input.short() == 0) // no inline caches in our baseline
                    hot[method] = true
                }
                input.skip(2 * part.classes + (part.methods * 2 + 7) / 8)
                if (part.hot > 0) bytes += part.codeBytes(zip, hot, ready)
            }
            require(data.read() == -1)
            bytes
        }
    }
}

private class Part(val name: String, val classes: Int, val hot: Int, val checksum: Int, val methods: Int) {
    fun codeBytes(zip: ZipFile, marked: BooleanArray, ready: () -> Boolean): Long {
        val entry = requireNotNull(zip.getEntry(name))
        val offsets = IntArray(hot)
        var size = 0
        check(ready())
        zip.getInputStream(entry).buffered().use { stream ->
            val dex = Cursor(stream)
            require(dex.text(4) == "dex\n")
            require(entry.crc.toInt() == checksum)
            dex.seek(0x58)
            require(dex.int() == methods)
            dex.seek(0x60)
            val classes = IntArray(dex.int().also { require(it in 0..65536) })
            dex.seek(dex.int())
            for (i in classes.indices) {
                dex.skip(24)
                classes[i] = dex.int()
                dex.skip(4)
            }
            classes.sort()
            for (offset in classes) {
                if (offset == 0) continue
                dex.seek(offset)
                val fields = dex.uleb() + dex.uleb()
                val direct = dex.uleb()
                val virtual = dex.uleb()
                repeat(fields * 2) { dex.uleb() }
                repeat(2) { group ->
                    var method = 0
                    repeat(if (group == 0) direct else virtual) {
                        method += dex.uleb()
                        dex.uleb() // access flags
                        val code = dex.uleb()
                        if (code != 0 && marked[method]) offsets[size++] = code
                    }
                }
            }
        }
        check(ready())
        offsets.sort(0, size)
        var bytes = 0L
        zip.getInputStream(entry).buffered().use { stream ->
            val dex = Cursor(stream)
            var units = 0
            for (i in 0 until size) {
                // R8 can share a code item across methods. Count it once per listed method.
                if (i == 0 || offsets[i] != offsets[i - 1]) {
                    dex.seek(offsets[i] + 12)
                    units = dex.int()
                    require(units >= 0 && offsets[i] + 16L + 2L * units <= entry.size)
                }
                bytes += units * 2L
            }
        }
        return bytes
    }
}

private class Cursor(private val stream: InputStream) {
    private var position = 0

    fun byte(): Int {
        val value = stream.read()
        require(value >= 0)
        position++
        return value
    }

    fun short() = byte() or (byte() shl 8)
    fun int() = short() or (short() shl 16)
    fun text(length: Int) = String(ByteArray(length) { byte().toByte() }, Charsets.UTF_8)

    fun seek(offset: Int) {
        require(offset >= position)
        while (position < offset) {
            val n = stream.skip((offset - position).toLong()).toInt()
            if (n == 0) byte() else position += n
        }
    }

    fun skip(count: Int) = seek(position + count)

    fun uleb(): Int {
        var result = 0
        for (shift in 0..28 step 7) {
            val b = byte()
            result = result or ((b and 127) shl shift)
            if (b < 128) return result
        }
        throw IllegalArgumentException()
    }
}
