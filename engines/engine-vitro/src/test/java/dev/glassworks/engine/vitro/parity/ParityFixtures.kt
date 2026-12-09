/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.io.File
import java.util.zip.CRC32

/**
 * Fixture pictures made on request, byte for byte as the fake HA makes them (tools/vitro-parity/fakehome.py,
 * `oversized_fixture`), so the corpus doesn't carry them.
 */
internal object ParityFixtures {
    const val OVERSIZED_SUFFIX = ".oversized.png"

    /** Past Vitro's in-memory image cap (VitroCardContext.MAX_IMAGE_BYTES, 12 MiB): HA's img shows it as any other (#1783). */
    const val OVERSIZED_BYTES = 13 shl 20

    /** [rel]'s padded picture when it names `<name>.oversized.png` and `<name>.png` is a fixture in [dir], else null. */
    fun oversized(dir: File, rel: String): ByteArray? {
        if (!rel.endsWith(OVERSIZED_SUFFIX)) return null
        val base = File(dir, rel.removeSuffix(OVERSIZED_SUFFIX) + ".png").canonicalFile
        if (!base.isFile || !base.toPath().startsWith(dir.canonicalFile.toPath())) return null
        return padPng(base.readBytes(), OVERSIZED_BYTES)
    }

    /** [png] (ending in its IEND chunk) at [size] bytes: a `vtPd` chunk of zeros, which decoders skip, before the IEND. */
    fun padPng(png: ByteArray, size: Int): ByteArray {
        val iend = png.size - 12
        require(String(png, iend + 4, 4, Charsets.US_ASCII) == "IEND") { "not a PNG ending in IEND" }
        val pad = ByteArray(size - png.size - 12)
        val kind = "vtPd".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(kind); update(pad) }.value.toInt()
        fun int(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
        return png.copyOfRange(0, iend) + int(pad.size) + kind + pad + int(crc) + png.copyOfRange(iend, png.size)
    }
}
