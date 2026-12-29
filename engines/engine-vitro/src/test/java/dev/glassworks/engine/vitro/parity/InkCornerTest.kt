/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Run 52396354697, b408 slot 2 at 1x. Grays of the 8 x 12 px around the arrow beside Den. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InkCornerTest {
    private fun gray(v: Int) = 0xff000000.toInt() or (v * 0x010101)

    private val web = intArrayOf(
        250, 250, 250, 250, 250, 250, 250, 250,
        250, 250, 210, 250, 250, 250, 250, 250,
        250, 206, 102, 180, 250, 250, 250, 250,
        250, 247, 153, 101, 184, 250, 250, 250,
        250, 250, 242, 150, 102, 182, 249, 250,
        250, 250, 250, 240, 150, 100, 182, 250,
        250, 250, 250, 249, 154,  94, 171, 250,
        250, 250, 250, 155,  95, 164, 249, 250,
        250, 250, 160,  96, 164, 248, 250, 250,
        250, 204,  96, 166, 247, 250, 250, 250,
        250, 248, 201, 246, 250, 250, 250, 250,
        250, 250, 248, 250, 250, 250, 250, 250,
    ).map { gray(it) }.toIntArray()
    private val vitro = intArrayOf(
        250, 250, 250, 250, 250, 250, 250, 250,
        250, 250, 174, 249, 250, 250, 250, 250,
        250, 175,  97, 174, 250, 250, 250, 250,
        250, 247, 169,  98, 175, 250, 250, 250,
        250, 250, 246, 168,  99, 176, 249, 250,
        250, 250, 250, 245, 167,  99, 177, 250,
        250, 250, 250, 250, 172,  94, 171, 250,
        250, 250, 250, 173,  95, 171, 249, 250,
        250, 250, 173,  96, 170, 249, 250, 250,
        250, 174,  96, 169, 247, 250, 250, 250,
        250, 247, 169, 246, 250, 250, 250, 250,
        250, 250, 246, 250, 250, 250, 250, 250,
    ).map { gray(it) }.toIntArray()

    private fun compare(a: IntArray, b: IntArray, mask: BooleanArray? = null): ParityGates.Ink {
        fun bitmap(p: IntArray) = Bitmap.createBitmap(p, 8, 12, Bitmap.Config.ARGB_8888)
        val pixel = ParityDiff.compare(bitmap(a), bitmap(b), 8, 12)
        return ParityGates.inkShare(a, b, pixel.differs, 8, mask)
    }

    @Test
    fun sameArrowWithDifferentCoverageAtBothEnds() {
        for ((a, b) in listOf(web to vitro, vitro to web)) {
            assertEquals(ParityGates.Ink(0.0, 26, 0), compare(a, b))
            assertEquals(ParityGates.Ink(0.0, 26, 0), compare(a.map { it xor 0xffffff }.toIntArray(), b.map { it xor 0xffffff }.toIntArray()))
        }
    }

    @Test
    fun missingAndHeavierArrowsStillFail() {
        val absent = IntArray(web.size) { gray(250) }
        val heavy = vitro.map { if (it == gray(250)) it else gray(94) }.toIntArray()
        assertEquals(1.0, compare(web, absent).share, 0.0)
        assertTrue(compare(web, heavy).share > ParityGates.MAX_INK_SHARE)
    }

    @Test
    fun aSmallChangeAtBothEdgesKeepsTheSameTip() {
        // Each edge changes by 30, but the means including the shared core differ by only 20.
        fun tip(edge: Int) = web.clone().apply { this[18] = gray(100); this[10] = gray(edge); this[17] = gray(edge) }
        assertEquals(0, compare(tip(180), tip(150)).differ)
        assertEquals(0, compare(tip(150), tip(180)).differ)
    }

    @Test
    fun aHeavierTipOrADifferentColorStillCounts() {
        // These two pixels are still intermediate shades, but the corner as a whole got darker.
        val heavier = vitro.clone().apply { this[10] = gray(130); this[17] = gray(130) }
        val colored = vitro.clone().apply { this[10] = 0xffacacff.toInt(); this[17] = this[10] }
        assertEquals(2, compare(web, heavier).differ)
        assertEquals(2, compare(web, colored).differ)
    }

    @Test
    fun bothEdgePixelsNeedTheSameExposedCornerAndStroke() {
        // The two top edge samples flank (2,2). Neither a covered corner nor a masked or recolored
        // stroke is evidence of matching antialiasing.
        val mask = BooleanArray(web.size).apply { this[18] = true }
        assertTrue(compare(web, vitro, mask).differ >= 2)
        assertTrue(compare(web, vitro.clone().apply { this[9] = gray(94) }).differ >= 2)
        assertTrue(compare(web, vitro.clone().apply { this[18] = 0xff00cc00.toInt() }).differ >= 2)
    }
}
