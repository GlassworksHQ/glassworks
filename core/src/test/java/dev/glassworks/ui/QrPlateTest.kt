/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The code on setup's plate can be read by a phone, with the plate's round corners and the dark around it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrPlateTest {
    private fun read(b: Bitmap): String {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px)))).text
    }

    @Test fun aPhoneReadsItOnItsPlate() {
        val page = "http://192.0.2.10:8099/signin"
        for (text in listOf(page, "WIFI:T:WPA;S:Glassworks Setup;P:harbour42lights;;", page + "?next=" + "a".repeat(110))) for (size in listOf(200, 342, 420)) {
            val plate = QrCode.plate(text, size)
            val code = plate.picture
            val modules = com.google.zxing.qrcode.encoder.Encoder.encode(text, com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M).matrix.width
            assertTrue("about $size: ${code.width}", code.width in size until size + modules + 8)
            val night = Bitmap.createBitmap(code.width + 80, code.width + 80, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(night).apply {
                drawColor(0xFF0A0B0F.toInt())
                translate(40f, 40f)
                clipPath(android.graphics.Path().apply { val s = code.width.toFloat(); addRoundRect(0f, 0f, s, s, s * plate.radius, s * plate.radius, android.graphics.Path.Direction.CW) })
                drawBitmap(code, 0f, 0f, null)
            }
            assertEquals("$size", text, read(night))
            assertEquals("four white modules on each side", 0, code.width % (modules + 8))
            val edge = 4 * (code.width / (modules + 8))
            for (y in 0 until code.height) for (x in 0 until code.width) {
                if (x < edge || y < edge || x >= code.width - edge || y >= code.height - edge) assertEquals(Color.WHITE, code.getPixel(x, y))
            }
            assertTrue("the radius fits the border", code.width * plate.radius <= edge + .001f)
        }
    }
}
