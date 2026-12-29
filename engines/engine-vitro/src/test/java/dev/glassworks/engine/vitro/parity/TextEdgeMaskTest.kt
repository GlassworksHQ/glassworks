/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import javax.imageio.ImageIO
import kotlin.math.roundToInt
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

    private val fg = 0xffe1e1e1.toInt()
    private val bg = 0xff1c1c1c.toInt()

    private fun edges(a: IntArray, b: IntArray, color: Int = fg, label: String = "Humidity"): List<TextEdgeMask.Edge> {
        fun run(box: IntArray, text: String) = ParityGates.Run(text, text, 1, box, 14.0, 400, color)
        val pair = ParityGates.TextPair(run(a, "Humidity"), run(b, label), emptyList())
        return TextEdgeMask.matched(listOf(pair), intArrayOf(0, 0), intArrayOf(0, 0), 0)
    }

    private fun crop(side: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("glance-$side.png")))
        return image.getRGB(0, 0, w, 140, null, 0, w)
    }

    private fun ink(height: Int = 140, actual: IntArray = vitro, reverse: Boolean = false): ParityGates.Ink {
        fun bitmap(px: IntArray) = Bitmap.createBitmap(px, w, height, Bitmap.Config.ARGB_8888)
        val (a, b) = if (reverse) actual to web else web to actual
        val ref = bitmap(a)
        val candidate = bitmap(b)
        val sw = (w / 1.5).roundToInt()
        val sh = (height / 1.5).roundToInt()
        val diff = ParityDiff.compare(ref, candidate, sw, sh)
        val runs = if (reverse) edges(boxes[10], boxes[2]) else edges(boxes[2], boxes[10])
        val mask = TextEdgeMask.forInk(boxes, runs, a, b, w, height, sw, sh)
        return ParityGates.inkShare(ParityDiff.downsample(ref, sw, sh), ParityDiff.downsample(candidate, sw, sh), diff.differs, sw, mask)
    }

    @Test fun theLastStrokeOfHumidityBelongsToTextAtBothCropHeights() {
        for (height in listOf(139, 140)) {
            assertEquals("height $height", 0, ink(height).differ)
            assertEquals("other side at $height", 0, ink(height, reverse = true).differ)
        }
    }

    @Test fun aLabelShiftedEightPixelsStillFails() {
        val shifted = vitro.clone()
        for (y in 40 until 66) {
            val i = y * w + 355
            vitro.copyInto(shifted, i + 8, i, i + 84)
            shifted.fill(vitro[0], i, i + 8)
        }
        assertTrue(ink(actual = shifted).share > ParityGates.MAX_INK_SHARE)
    }

    @Test fun separateInkInTheSameSampleAsTheOverhangStillFails() {
        val extra = vitro.clone()
        for (y in 48..50) extra[y * w + 439] = 0xffffffff.toInt()
        assertTrue(ink(actual = extra).share > ParityGates.MAX_INK_SHARE)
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
        val box = intArrayOf(2, 1, 4, 3)
        val left = intArrayOf(2, 1, 3, 3)
        val right = intArrayOf(3, 1, 3, 3)
        val a = IntArray(40) { if (it in 18..19) fg else bg }
        val b = IntArray(40) { if (it in 17..18) fg else bg }
        fun mask(runs: List<TextEdgeMask.Edge>, web: IntArray = a, actual: IntArray = b) =
            TextEdgeMask.forInk(listOf(box), runs, web, actual, 8, 5, 8, 5)
        assertTrue(mask(edges(box, left))[17])
        assertTrue(mask(edges(box, right), a.reversedArray(), b.reversedArray())[22])
        assertTrue(!mask(emptyList())[17])
        assertTrue(!mask(edges(box, left, label = "Temperature"))[17])
        assertTrue(!mask(edges(box, left, color = 0xffff0000.toInt()))[17])
        assertTrue(!mask(edges(box, left), actual = b.clone().apply { this[18] = bg })[17])
    }

    // At 2x, columns 16 and 17 contribute only to sample 8. The next sample starts at 18.
    private fun smallInk(extra: Boolean = false, border: Boolean = false): ParityGates.Ink {
        val a = IntArray(24 * 12) { bg }
        val b = a.clone()
        val box = intArrayOf(4, 2, 12, 8)
        val other = intArrayOf(5, 2, 11, 8)
        for (y in if (border) 0..11 else 4..4) {
            val p = y * 24 + 16
            a.fill(fg, p - 2, p)
            b.fill(fg, p - 1, p + 1)
        }
        if (extra) b[5 * 24 + 17] = 0xffff0000.toInt()
        val mask = TextEdgeMask.forInk(listOf(box, other), edges(box, other), a, b, 24, 12, 12, 6)
        fun bitmap(px: IntArray) = Bitmap.createBitmap(px, 24, 12, Bitmap.Config.ARGB_8888)
        val ref = bitmap(a)
        val actual = bitmap(b)
        val diff = ParityDiff.compare(ref, actual, 12, 6)
        return ParityGates.inkShare(ParityDiff.downsample(ref, 12, 6), ParityDiff.downsample(actual, 12, 6), diff.differs, 12, mask)
    }

    @Test fun extraInkInOnlyTheOverhangSampleFails() {
        assertEquals(0, smallInk().differ)
        assertTrue(smallInk(extra = true).share > ParityGates.MAX_INK_SHARE)
    }

    @Test fun aBorderInTheTextColorCrossingTheRunIsStillInk() {
        val a = web.clone()
        val b = vitro.clone()
        for (y in 35..70) {
            val p = y * w + 438
            a.fill(fg, p - 2, p)
            b.fill(fg, p - 1, p + 1)
        }
        val sw = (w / 1.5).roundToInt()
        val sh = (140 / 1.5).roundToInt()
        val mask = TextEdgeMask.forInk(boxes, edges(boxes[2], boxes[10]), a, b, w, 140, sw, sh)
        assertTrue(!mask[33 * sw + 292])
        assertTrue(smallInk(border = true).share > ParityGates.MAX_INK_SHARE)
    }
}
