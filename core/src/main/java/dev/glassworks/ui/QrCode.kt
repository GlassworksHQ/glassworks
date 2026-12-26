/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR codes as the setup screen, the Thread join screen and the radio's settings draw them: dark modules on white, no margin. */
object QrCode {
    private val DARK = Color.parseColor("#0a0b0f")

    /** The corner radius as a share of the side, capped at the quiet zone for dense codes. */
    data class Plate(val picture: Bitmap, val radius: Float)

    /**
     * [text] as a QR code that fills a white plate, about [size] px square: the white around it is part of it, and its three
     * corner marks are a little round. For setup's stack, whose plate cuts the picture's own corners.
     */
    fun plate(text: String, size: Int): Plate {
        val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        val n = m.width
        val q = kotlin.math.ceil(size / (n + 2 * AROUND)).toInt().coerceAtLeast(1)
        val edge = (AROUND * q).toInt()
        val b = Bitmap.createBitmap(n * q + 2 * edge, n * q + 2 * edge, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DARK }
        c.drawColor(Color.WHITE)
        // Anti-aliasing on the round marks can otherwise tint a pixel outside the code.
        c.clipRect(edge, edge, b.width - edge, b.height - edge)
        fun mark(i: Int, j: Int) = (i < 7 && j < 7) || (i > n - 8 && j < 7) || (i < 7 && j > n - 8)
        for (j in 0 until n) for (i in 0 until n) if (m[i, j] && !mark(i, j)) c.drawRect((edge + i * q).toFloat(), (edge + j * q).toFloat(), (edge + (i + 1) * q).toFloat(), (edge + (j + 1) * q).toFloat(), ink)
        for ((i, j) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) for ((k, round) in listOf(1.5f, .83f, .67f).withIndex()) {
            ink.color = if (k == 1) Color.WHITE else DARK
            val x = (edge + (i + k) * q).toFloat(); val y = (edge + (j + k) * q).toFloat(); val side = (7 - 2 * k) * q
            c.drawRoundRect(x, y, x + side, y + side, round * q, round * q, ink)
        }
        return Plate(b, minOf(.085f, edge.toFloat() / b.width))
    }

    /** The white around a [plate]'s code, in its dots. */
    private const val AROUND = 4f

    /** [text] as a QR code about [size] px square (error correction M). */
    fun bitmap(text: String, size: Int): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) {
            px[y * m.width + x] = if (m[x, y]) DARK else Color.WHITE
        }
        return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
    }
}
