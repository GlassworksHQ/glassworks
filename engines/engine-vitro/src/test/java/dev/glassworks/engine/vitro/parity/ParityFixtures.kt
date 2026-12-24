/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/**
 * Fixture pictures made on request, byte for byte as the fake HA makes them (tools/vitro-parity/fakehome.py,
 * `oversized_fixture`), so the corpus doesn't carry them.
 */
internal object ParityFixtures {
    const val OVERSIZED_SUFFIX = ".oversized.png"

    /** Past Vitro's in-memory image cap (ImageBody.MAX_IMAGE_BYTES, 12 MiB): HA's img shows it as any other (#1783). */
    const val OVERSIZED_BYTES = 13 shl 20

    private val KIND = "vtPd".toByteArray(Charsets.US_ASCII)
    private val ZERO_CHUNK = ByteArray(64 shl 10)
    private val crcCache = ConcurrentHashMap<Int, Int>()

    /** Precomputed pieces of a padded PNG, streamed straight to an HTTP response without allocating 13 MiB. */
    class PaddedPng(
        private val png: ByteArray,
        private val iend: Int,
        private val padLen: Int,
        private val crc: Int,
        val size: Int,
    ) {
        fun writeTo(out: OutputStream) {
            out.write(png, 0, iend)
            out.write(beInt(padLen))
            out.write(KIND)
            var left = padLen
            while (left > 0) {
                val n = minOf(left, ZERO_CHUNK.size)
                out.write(ZERO_CHUNK, 0, n)
                left -= n
            }
            out.write(beInt(crc))
            out.write(png, iend, png.size - iend)
        }

        fun toByteArray(): ByteArray {
            val out = ByteArray(size)
            var pos = 0
            System.arraycopy(png, 0, out, pos, iend); pos += iend
            writeBeInt(out, pos, padLen); pos += 4
            System.arraycopy(KIND, 0, out, pos, 4); pos += 4
            // `out` is already zero-initialized: skip `padLen` zero bytes in O(1).
            pos += padLen
            writeBeInt(out, pos, crc); pos += 4
            System.arraycopy(png, iend, out, pos, png.size - iend)
            return out
        }
    }

    /** [rel]'s padded picture stream plan when it names `<name>.oversized.png` and `<name>.png` is in [dir], else null. */
    fun oversizedPlan(dir: File, rel: String): PaddedPng? {
        if (!rel.endsWith(OVERSIZED_SUFFIX)) return null
        val base = File(dir, rel.removeSuffix(OVERSIZED_SUFFIX) + ".png").canonicalFile
        if (!base.isFile || !base.toPath().startsWith(dir.canonicalFile.toPath())) return null
        return planPng(base.readBytes(), OVERSIZED_BYTES)
    }

    /** [rel]'s padded picture when it names `<name>.oversized.png` and `<name>.png` is a fixture in [dir], else null. */
    fun oversized(dir: File, rel: String): ByteArray? = oversizedPlan(dir, rel)?.toByteArray()

    /** [png] (ending in its IEND chunk) at [size] bytes: a `vtPd` chunk of zeros, which decoders skip, before the IEND. */
    fun padPng(png: ByteArray, size: Int): ByteArray = planPng(png, size).toByteArray()

    private fun planPng(png: ByteArray, size: Int): PaddedPng {
        val iend = png.size - 12
        require(iend >= 0 && String(png, iend + 4, 4, Charsets.US_ASCII) == "IEND") { "not a PNG ending in IEND" }
        val padLen = size - png.size - 12
        require(padLen >= 0) { "target size $size is smaller than PNG (${png.size}) + chunk overhead" }
        val crc = crcCache.computeIfAbsent(padLen) { len ->
            val c = CRC32()
            c.update(KIND)
            var left = len
            while (left > 0) {
                val n = minOf(left, ZERO_CHUNK.size)
                c.update(ZERO_CHUNK, 0, n)
                left -= n
            }
            c.value.toInt()
        }
        return PaddedPng(png, iend, padLen, crc, size)
    }

    private fun beInt(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun writeBeInt(dst: ByteArray, offset: Int, v: Int) {
        dst[offset] = (v ushr 24).toByte()
        dst[offset + 1] = (v ushr 16).toByte()
        dst[offset + 2] = (v ushr 8).toByte()
        dst[offset + 3] = v.toByte()
    }
}
