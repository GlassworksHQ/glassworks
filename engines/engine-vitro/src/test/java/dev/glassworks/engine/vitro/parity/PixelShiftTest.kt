/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.imageio.ImageIO

/** [PixelShift]: one device px off is accepted, and nothing else is. Drawn cards first, then crops from real device runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PixelShiftTest {
    private val w = 240
    private val h = 108
    private val page = 0xff111111.toInt()
    private val blue = 0xff4478a8.toInt()

    /** A card at 1.5 px per CSS px with an icon (a frame, a stem and a dot) and a pill. */
    private fun card(
        card: Pair<Int, Int> = 0 to 0, icon: Pair<Int, Int> = 0 to 0, pill: Pair<Int, Int> = 0 to 0, tint: Int = blue,
        grow: Int = 0, dot: Boolean = true, letter: Boolean = false, cutRight: Int = 0, cutBottom: Int = 0, extra: Boolean = false,
        groove: Boolean = false,
    ): IntArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint().apply { isAntiAlias = false }
        fun rect(x: Int, y: Int, rw: Int, rh: Int, color: Int) { p.color = color; c.drawRect(x.toFloat(), y.toFloat(), (x + rw).toFloat(), (y + rh).toFloat(), p) }
        c.drawColor(page)
        rect(12 + card.first, 12 + card.second, 216, 84 + grow, 0xff444444.toInt())
        rect(13 + card.first, 13 + card.second, 214, 82 + grow, 0xff1c1c1c.toInt())
        rect(150 + pill.first, 40 + pill.second, 60, 28, 0xff888888.toInt())
        if (groove) { rect(150, 50, 60, 1, 0xffb8b8b8.toInt()); rect(150, 52, 60, 1, 0xff585858.toInt()) }
        c.save()
        c.clipRect(0, 0, 70 + icon.first - cutRight, 66 + icon.second - cutBottom)
        val (x, y) = 40 + icon.first to 36 + icon.second
        if (letter) {
            rect(x, y, 4, 30, tint); rect(x, y, 30, 4, tint); rect(x, y + 13, 24, 4, tint); rect(x, y + 26, 30, 4, tint)
        } else {
            rect(x, y, 30, 18, tint); rect(x + 3, y + 3, 24, 12, 0xff1c1c1c.toInt())
            rect(x + 13, y + 9, 4, 21, tint)
            if (dot) rect(x + 22, y + 22, 8, 8, tint)
        }
        c.restore()
        if (extra) rect(100, 50, 8, 8, tint)
        return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
    }

    private fun gates(web: IntArray, vitro: IntArray, w: Int, h: Int, leftOut: List<IntArray>): Pair<DeviceParityReportTest.Gates, PixelShift.Crop> {
        val sw = Math.round(w / 1.5f); val sh = Math.round(h / 1.5f)
        val a = Bitmap.createBitmap(web, w, h, Bitmap.Config.ARGB_8888); val b = Bitmap.createBitmap(vitro, w, h, Bitmap.Config.ARGB_8888)
        val pixel = ParityDiff.compare(a, b, sw, sh)
        val mask = ParityGates.boxMask(leftOut, sw, sh, w.toDouble() / sw, h.toDouble() / sh)
        val ink = ParityGates.inkShare(ParityDiff.downsample(a, sw, sh), ParityDiff.downsample(b, sw, sh), pixel.differs, sw, mask).share
        val ssim = ParityGates.worstSsim(web, vitro, w, h, 1.5f, leftOut).ssim
        return DeviceParityReportTest.Gates(pixel.tolerant, ink, pixel.region, ssim, null, null, null, null, emptyList(), 0.0) to
            PixelShift.Crop(web, vitro, w, h, 1.5f, emptyList(), leftOut, mask)
    }

    private fun undo(web: IntArray, vitro: IntArray, maxPx: Int = PixelShift.MAX_PX) =
        PixelShift.undo(web, vitro, w, h, 1.5f, BooleanArray(w * h), maxPx)

    private fun assertUndone(vitro: IntArray, vararg moves: String) {
        val r = requireNotNull(undo(card(), vitro)) { "no move found" }
        assertEquals(moves.toList().sorted(), r.moves.map { it.toString() }.distinct().sorted())
        assertTrue("something of the card is still off", r.vitro.contentEquals(card()))
    }

    /** What Vitro drew stays off HA's: nothing was undone, or not all of it. */
    private fun assertKept(why: String, vitro: IntArray, web: IntArray = card()) =
        assertTrue(why, undo(web, vitro)?.vitro?.contentEquals(web) != true)

    @Test
    fun aPartOnePixelOffIsPutBack() {
        assertUndone(card(icon = 0 to -1), "1 px up")
        assertUndone(card(icon = 0 to 1), "1 px down")
        assertUndone(card(icon = -1 to 0), "1 px left")
        assertUndone(card(icon = 1 to 0), "1 px right")
        // A filled shape's two edges, and a whole card with what's in it.
        assertUndone(card(pill = 0 to 1), "1 px down")
        assertUndone(card(card = 0 to -1, icon = 0 to -1, pill = 0 to -1), "1 px up")
        // Each part moves on its own.
        assertUndone(card(icon = 0 to 1, pill = 1 to 0), "1 px down", "1 px right")
    }

    @Test
    fun nothingButAOnePixelMoveIsPutBack() {
        assertKept("2 px down", card(icon = 0 to 2))
        assertKept("2 px left", card(icon = -2 to 0))
        assertKept("a pill 2 px down", card(pill = 0 to 2))
        assertKept("a missing dot", card(dot = false))
        assertKept("a missing dot on an icon 1 px off", card(icon = 0 to 1, dot = false))
        assertKept("an extra dot", card(extra = true))
        // A light and a dark hairline gain as much as they lose, and HA's plain pill is what's next to both.
        assertKept("two extra hairlines", card(groove = true))
        assertKept("another color", card(tint = 0xffa85a44.toInt()))
        assertKept("another color, 1 px off", card(icon = 0 to 1, tint = 0xffa85a44.toInt()))
        assertKept("a card 1 px taller", card(grow = 1))
        assertKept("a card 1 px shorter", card(grow = -1))
        for (cut in 1..4) {
            assertKept("an icon cut $cut px at its right", card(cutRight = cut))
            assertKept("an icon cut $cut px at its bottom", card(cutBottom = cut))
            assertKept("a letter cut $cut px at its right", card(letter = true, cutRight = cut), card(letter = true))
            assertKept("a letter 1 px down and cut $cut px at its bottom", card(icon = 0 to 1, letter = true, cutBottom = cut), card(letter = true))
        }
        assertKept("another icon", card(letter = true))
    }

    @Test
    fun whatDidNotOnlyMoveStaysInTheCrop() {
        val r = requireNotNull(undo(card(), card(icon = 0 to 1, extra = true)))
        assertTrue(r.vitro.contentEquals(card(extra = true)))
        assertNull("masked pixels aren't read", PixelShift.undo(card(), card(icon = 0 to 1), w, h, 1.5f, BooleanArray(w * h) { true }))
    }

    /** An icon 1 px off next to a pill 10 px off: the icon goes back, and the pill still fails the card. */
    @Test
    fun aCardThatStillFailsWithItsPartsBackIsntAccepted() {
        val vitro = card(icon = 0 to 1, pill = 0 to 10)
        assertNotNull(undo(card(), vitro))
        val (g, crop) = gates(card(), vitro, w, h, emptyList())
        assertNull(PixelShift.judge(g.copy(ink = 0.3, region = 0.0), crop))
    }

    @Test
    fun theSettingAtZeroIsStrict() {
        assertNull(undo(card(), card(icon = 0 to 1), maxPx = 0))
        val (g, crop) = gates(card(), card(icon = 0 to 1), w, h, emptyList())
        assertNull(PixelShift.judge(g.copy(ink = 0.2), crop, maxPx = 0))
        assertEquals("drawn 1 px down", PixelShift.judge(g.copy(ink = 0.2), crop).toString())
    }

    @Test
    fun onlyTheInkAndShapeGatesAreExcused() {
        val (g, crop) = gates(card(), card(icon = 0 to 1), w, h, emptyList())
        val ink = g.copy(ink = 0.2)
        assertNotNull(PixelShift.judge(ink, crop))
        assertNull("a card that passes isn't shifted", PixelShift.judge(g.copy(ink = 0.0, ssim = 1.0), crop))
        assertNull("size", PixelShift.judge(ink.copy(size = 3.0), crop))
        assertNull("weight", PixelShift.judge(ink.copy(weight = 0.2), crop))
        assertNull("width", PixelShift.judge(ink.copy(width = 0.1), crop))
        assertNull("color", PixelShift.judge(ink.copy(region = 0.2), crop))
        assertNull("overflow", PixelShift.judge(ink.copy(overflow = 2.0), crop))
        assertNull("text", PixelShift.judge(ink.copy(textProblems = listOf("not in Vitro: “On”")), crop))
    }

    @Test
    fun theCardsSizeAndItsTextLinesStayWhereTheyAre() {
        val slot = JSONObject().put("w", 324).put("h", 56.4)   // 486 x 84.6 device px
        assertTrue(PixelShift.sameSize(slot, 1.5, intArrayOf(0, 0, 486, 85)))
        assertTrue(PixelShift.sameSize(slot, 1.5, intArrayOf(0, 0, 486, 84)))
        assertTrue(!PixelShift.sameSize(slot, 1.5, intArrayOf(0, 0, 486, 86)))
        assertTrue(!PixelShift.sameSize(slot, 1.5, intArrayOf(0, 0, 485, 85)))
        fun texts(dx: Int, dy: Int, dw: Int = 0): Boolean {
            fun run(box: IntArray) = ParityGates.Run("Porch", "Porch", 1, box, 14.0, 400)
            val pair = ParityGates.TextPair(run(intArrayOf(110, 220, 60, 20)), run(intArrayOf(310 + dx, 420 + dy, 60 + dw, 20)), emptyList())
            return PixelShift.textsInPlace(listOf(pair), intArrayOf(100, 200, 486, 84), intArrayOf(300, 400, 486, 84))
        }
        assertTrue(texts(0, 0) && texts(0, 1) && texts(-1, 0))
        assertTrue("right-aligned, its box 2 px narrower", texts(2, 0, dw = -2))
        assertTrue(!texts(0, 2) && !texts(2, 0) && !texts(0, -2))
        // HA's line in three runs, Vitro's in one, 1 px up and then 2.
        fun split(dy: Int): Boolean {
            val line = ParityGates.Run("Open · 100%", "Open · 100%", 1, intArrayOf(310, 420 + dy, 106, 22), 12.0, 400)
            val runs = listOf("Open" to intArrayOf(110, 220, 44, 22), "·" to intArrayOf(159, 220, 5, 22), "100%" to intArrayOf(169, 220, 46, 22))
            return PixelShift.textsInPlace(runs.map { (t, b) -> ParityGates.TextPair(ParityGates.Run(t, t, 1, b, 12.0, 400), line, emptyList()) },
                intArrayOf(100, 200, 486, 84), intArrayOf(300, 400, 486, 84))
        }
        assertTrue(split(-1))
        assertTrue(!split(-2))
    }

    /** "Lights off" at 15 px per em with a grey picture over its end, at [dy]: [bold] draws it heavier. */
    private fun label(dy: Int, bold: Boolean = false): IntArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(0xff1c1c1c.toInt())
        c.drawText("Lights off", 40f, 50f + dy, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f; color = blue; isFakeBoldText = bold })
        c.drawRect(110f, 36f, 200f, 80f, Paint().apply { color = 0xff808080.toInt() })
        return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
    }

    /** The label's weight against HA's (a ratio − 1), with Vitro's line put back when it sits one px off. */
    private fun weight(vitro: IntArray, dy: Int): Pair<PixelShift.Move?, Double> {
        fun run(y: Int) = ParityGates.Run("Lights off", "Lights off", 1, intArrayOf(40, 26 + y, 116, 32), 17.3, 400, blue)
        val pair = ParityGates.TextPair(run(0), run(dy), emptyList())
        val slot = intArrayOf(0, 0, w, h)
        val web = label(0); val px = vitro.copyOf()
        val move = PixelShift.lineMove(pair, slot, slot)
        val back = if (move == null) pair else PixelShift.putBack(pair, move, web, w, h, slot, slot, px, w, h)
        val (a, b) = requireNotNull(ParityGates.pairedProfiles(back, web, w, h, px, w, h, 1.5f, listOf(back.web), listOf(requireNotNull(back.vitro))))
        return move to requireNotNull(b).weight / requireNotNull(a).weight - 1
    }

    @Test
    fun aLineOnePixelOffIsWeighedInItsPlaceAndABolderOneIsStillBolder() {
        val (move, same) = weight(label(1), 1)
        assertEquals("1 px down", move.toString())
        assertTrue("$same", Math.abs(same) <= ParityGates.MAX_WEIGHT)
        val (_, bolder) = weight(label(1, bold = true), 1)
        assertTrue("$bolder", bolder > 2 * ParityGates.MAX_WEIGHT)
        assertNull("in place: nothing to put back", weight(label(0, bold = true), 0).first)
        assertNull("2 px off", weight(label(2), 2).first)
    }

    @Test
    fun aWeightIsExcusedOnlyWhenItPassesWeighedAgain() {
        val (g, crop) = gates(label(0), label(0), w, h, emptyList())
        val heavy = g.copy(weight = 0.2)
        val down = listOf(PixelShift.Move(0, 1, intArrayOf(40, 26, 116, 32)))
        assertEquals("drawn 1 px down", PixelShift.judge(heavy, crop) { PixelShift.Accepted(g.copy(weight = 0.01), down) }.toString())
        assertNull("still heavier in its place", PixelShift.judge(heavy, crop) { PixelShift.Accepted(heavy, down) })
        assertNull("no line is one px off", PixelShift.judge(heavy, crop) { null })
        assertNull("strict", PixelShift.judge(heavy, crop, maxPx = 0) { PixelShift.Accepted(g, down) })
    }

    /** Crops from device runs, 12 px margin included, each with both sides' text boxes. */
    private fun real(name: String, vararg texts: IntArray): Pair<DeviceParityReportTest.Gates, PixelShift.Accepted?> {
        fun read(side: String) = ImageIO.read(requireNotNull(javaClass.getResource("shift-$name-$side.png")))
        val web = read("web"); val vitro = read("vitro")
        val (rw, rh) = web.width to web.height
        val (g, crop) = gates(web.getRGB(0, 0, rw, rh, null, 0, rw), vitro.getRGB(0, 0, rw, rh, null, 0, rw), rw, rh, texts.toList())
        assertTrue("$name passes the gates: it proves nothing", g.checks().isNotEmpty())
        return g to PixelShift.judge(g, crop)
    }

    /** #3492's run, screen b696: the icon 1 px high, which failed the ink gate at 19.1%. */
    @Test
    fun aRealIconOnePixelOffIsAccepted() {
        val (g, accepted) = real("button", intArrayOf(96, 31, 139, 26), intArrayOf(96, 60, 122, 22), intArrayOf(96, 30, 139, 26))
        assertEquals(setOf("ink"), g.checks())
        assertEquals("drawn 1 px up", accepted.toString())
    }

    /** Real differences that failed only the ink and shape gates: buttons in another order, and icons facing the other way. */
    @Test
    fun aRealDifferenceIsStillOne() {
        assertNull(real("cover", intArrayOf(109, 35, 45, 30), intArrayOf(111, 64, 42, 26), intArrayOf(101, 67, 5, 22), intArrayOf(60, 67, 35, 22), intArrayOf(109, 39, 45, 26), intArrayOf(61, 68, 93, 22)).second)
        assertNull(real("media", intArrayOf(98, 35, 55, 30), intArrayOf(119, 64, 34, 26), intArrayOf(98, 39, 56, 26), intArrayOf(119, 68, 35, 22)).second)
    }
}
