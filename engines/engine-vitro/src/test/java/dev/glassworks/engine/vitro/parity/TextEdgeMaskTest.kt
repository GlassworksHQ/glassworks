/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Run 50827253902, b753 slot 12, w672. Unscaled device crops from (33, 1930), including the 12 px margin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextEdgeMaskTest {
    private val w = 1032
    private val web = crop("web")
    private val vitro = crop("vitro")
    private val boxes = listOf(
        intArrayOf(128, 40, 56, 26), intArrayOf(122, 73, 68, 26), intArrayOf(354, 40, 84, 26), intArrayOf(377, 73, 39, 26),
        intArrayOf(613, 40, 47, 26), intArrayOf(598, 73, 75, 26), intArrayOf(840, 40, 72, 26), intArrayOf(857, 73, 39, 26),
        intArrayOf(128, 40, 57, 26), intArrayOf(123, 74, 67, 26), intArrayOf(355, 40, 83, 26), intArrayOf(377, 74, 39, 26),
        intArrayOf(613, 40, 47, 26), intArrayOf(599, 74, 75, 26), intArrayOf(840, 40, 73, 26), intArrayOf(857, 74, 39, 26),
    )

    private fun crop(side: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("glance-$side.png")))
        return image.getRGB(0, 0, w, 140, null, 0, w)
    }

    private fun ink(height: Int = 140, a: IntArray = web, b: IntArray = vitro): ParityGates.Ink {
        fun bitmap(px: IntArray) = Bitmap.createBitmap(px, w, height, Bitmap.Config.ARGB_8888)
        val ref = bitmap(a)
        val actual = bitmap(b)
        val sw = 688
        val sh = 93
        val diff = ParityDiff.compare(ref, actual, sw, sh)
        val mask = TextEdgeMask.forInk(boxes, emptyList(), a, b, w, height, sw, sh)
        return ParityGates.inkShare(ParityDiff.downsample(ref, sw, sh), ParityDiff.downsample(actual, sw, sh), diff.differs, mask)
    }

    @Test fun theLastStrokeOfHumidityBelongsToTextAtBothCropHeights() {
        for (height in listOf(139, 140)) {
            assertEquals("height $height", 0, ink(height).differ)
            assertEquals("other side at $height", 0, ink(height, vitro, web).differ)
        }
    }

    @Test fun aLabelShiftedEightPixelsStillFails() {
        val shifted = vitro.clone()
        for (y in 40 until 66) {
            val i = y * w + 355
            vitro.copyInto(shifted, i + 8, i, i + 84)
            shifted.fill(vitro[0], i, i + 8)
        }
        assertTrue(ink(b = shifted).share > ParityGates.MAX_INK_SHARE)
    }

    @Test fun separateInkInTheSameSampleAsTheOverhangStillFails() {
        val extra = vitro.clone()
        for (y in 48..50) extra[y * w + 439] = 0xffffffff.toInt()
        assertTrue(ink(b = extra).share > ParityGates.MAX_INK_SHARE)
    }

    @Test fun cuttingOffTheLastGlyphStillFailsTheWidthGate() {
        val cut = vitro.clone()
        for (y in 40 until 66) cut.fill(vitro[0], y * w + 425, y * w + 439)
        fun width(px: IntArray, box: IntArray) = requireNotNull(ParityGates.inkProfile(px, w, 140, box)).width
        val want = width(web, boxes[2])
        val got = width(cut, boxes[10])
        assertTrue(got >= 6 * 1.5 && want - got > ParityGates.MIN_WIDTH_SLACK_CSS * 1.5)
        assertTrue(1 - got.toDouble() / want > ParityGates.MAX_WIDTH)
    }

    @Test fun onlyTheMatchingStrokeCanCrossEitherTextEdge() {
        val bg = 0xff1c1c1c.toInt()
        val fg = 0xffe1e1e1.toInt()
        val box = listOf(intArrayOf(2, 0, 4, 1))
        val a = intArrayOf(bg, bg, fg, fg, bg, bg, bg, bg)
        val b = intArrayOf(bg, fg, fg, bg, bg, bg, bg, bg)
        fun mask(text: Boolean, web: IntArray, actual: IntArray) =
            TextEdgeMask.forInk(if (text) box else emptyList(), if (text) emptyList() else box, web, actual, 8, 1, 8, 1)
        assertTrue(mask(true, a, b)[1])
        assertTrue(mask(true, a.reversedArray(), b.reversedArray())[6])
        assertTrue(!mask(false, a, b)[1])
        assertTrue(!mask(true, a, b.clone().apply { this[2] = bg })[1])
    }

    @Test fun aBorderInTheTextColorCrossingTheRunIsStillInk() {
        val a = web.clone()
        val b = vitro.clone()
        for (y in 35..70) {
            val p = y * w + 438
            a.fill(0xffe1e1e1.toInt(), p - 2, p)
            b.fill(0xffe1e1e1.toInt(), p - 1, p + 1)
        }
        val mask = TextEdgeMask.forInk(boxes, emptyList(), a, b, w, 140, 688, 93)
        assertTrue(!mask[33 * 688 + 292])
    }
}
