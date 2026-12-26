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
        for (text in listOf("http://192.0.2.10:8099/signin", "WIFI:T:WPA;S:Glassworks Setup;P:harbour42lights;;")) for (size in listOf(200, 342, 420)) {
            val code = QrCode.plate(text, size)
            assertTrue("about $size: ${code.width}", code.width in size..size * 5 / 4)
            // As the stack holds it up: 8.5 % round, on the night.
            val night = Bitmap.createBitmap(code.width + 80, code.width + 80, Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(night).apply {
                drawColor(0xFF0A0B0F.toInt())
                translate(40f, 40f)
                clipPath(android.graphics.Path().apply { val s = code.width.toFloat(); addRoundRect(0f, 0f, s, s, s * .085f, s * .085f, android.graphics.Path.Direction.CW) })
                drawBitmap(code, 0f, 0f, null)
            }
            assertEquals("$size", text, read(night))
            // The white around it is wide enough that the corners take none of the code.
            assertEquals(Color.WHITE, code.getPixel(code.width / 2, 4))
        }
    }
}
