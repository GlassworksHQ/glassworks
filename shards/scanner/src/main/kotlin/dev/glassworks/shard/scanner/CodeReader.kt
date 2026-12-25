/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.scanner

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import dev.glassworks.shard.CameraFrame

/** A code someone held up: what it says, and which kind it is. */
internal class Code(val text: String, val kind: Kind) {
    enum class Kind { PRODUCT, QR, OTHER }
}

/** The brightness of one camera frame, turned upright: [width] × [height] bytes. */
internal class Picture(val width: Int, val height: Int, val luma: ByteArray) {
    companion object {
        /** Copies [frame]'s first plane, which is only there during the call, without its padding and the right way up. */
        fun of(frame: CameraFrame): Picture {
            val plane = frame.planes[0]
            val from = plane.buffer
            val w = frame.width
            val h = frame.height
            val row = ByteArray(plane.rowStride)
            val quarter = (frame.rotationDegrees / 90).mod(4)
            val outW = if (quarter % 2 == 0) w else h
            val outH = if (quarter % 2 == 0) h else w
            val out = ByteArray(w * h)
            for (y in 0 until h) {
                from.position(y * plane.rowStride)
                // The last row may stop at its last pixel.
                from.get(row, 0, minOf(plane.rowStride, from.remaining()))
                if (quarter == 0 && plane.pixelStride == 1) { System.arraycopy(row, 0, out, y * w, w); continue }
                for (x in 0 until w) {
                    val at = when (quarter) {
                        0 -> y * outW + x
                        1 -> x * outW + (outW - 1 - y)
                        2 -> (outH - 1 - y) * outW + (outW - 1 - x)
                        else -> (outH - 1 - x) * outW + y
                    }
                    out[at] = row[x * plane.pixelStride]
                }
            }
            return Picture(outW, outH, out)
        }
    }
}

/** Finds a code in a picture. One thread at a time. */
internal class CodeReader {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to PRODUCT + BarcodeFormat.QR_CODE + OTHER, DecodeHintType.TRY_HARDER to true, DecodeHintType.ALSO_INVERTED to true))
    }

    fun read(picture: Picture): Code? {
        val source = PlanarYUVLuminanceSource(picture.luma, picture.width, picture.height, 0, 0, picture.width, picture.height, false)
        return try {
            val found = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
            Code(found.text, when (found.barcodeFormat) { in PRODUCT -> Code.Kind.PRODUCT; BarcodeFormat.QR_CODE -> Code.Kind.QR; else -> Code.Kind.OTHER })
        } catch (_: NotFoundException) {
            null
        } finally {
            reader.reset()
        }
    }

    private companion object {
        val PRODUCT = listOf(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E)
        // Not ITF: it reads one in the stripes of a shirt.
        val OTHER = listOf(BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.DATA_MATRIX)
    }
}
