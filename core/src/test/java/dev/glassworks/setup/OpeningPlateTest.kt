/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpeningPlateTest {
    private fun picture(w: Int, h: Int, draw: (Canvas) -> Unit): Pair<Int, Int> {
        val bytes = requireNotNull(OpeningPlate.encode(w, h, draw))
        assertTrue(bytes.size <= 192 * 1024)
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        assertTrue(info.outWidth > 0 && info.outHeight > 0)
        return info.outWidth to info.outHeight
    }

    @Test fun thePanelKeepsEveryPixelButALargeDisplayFitsInFourMiB() {
        assertEquals(1440 to 720, picture(1440, 720) { it.drawColor(0xff222244.toInt()) })
        assertEquals(1024 to 1024, picture(2048, 2048) {})
    }

    @Test fun aFailedAllocationRetriesWithFewerPixels() {
        var draws = 0
        val size = picture(1440, 720) { if (++draws == 1) throw OutOfMemoryError() }
        assertEquals(2, draws)
        assertTrue(size.first < 1440)
    }

    @Test fun noisyPicturesLoseQualityBeforeTheyLosePixels() {
        val random = Random(42)
        val noise = Bitmap.createBitmap(IntArray(1440 * 720) { random.nextInt() or 0xff000000.toInt() },
            1440, 720, Bitmap.Config.ARGB_8888)
        try {
            // At high quality even the small crop exceeds the extra's budget.
            assertEquals(640 to 400, picture(640, 400) { it.drawBitmap(noise, 0f, 0f, null) })
            assertTrue(picture(1440, 720) { it.drawBitmap(noise, 0f, 0f, null) }.first < 1440)
        } finally {
            noise.recycle()
        }
    }
}
