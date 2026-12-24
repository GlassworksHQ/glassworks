/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import javax.imageio.ImageIO
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Device run 50709880352, b573. Original pixels at (1080, 240), and each reader's boxes relative to that crop. */
class PickerInkTest {
    private fun pixels(side: String): IntArray {
        val image = ImageIO.read(requireNotNull(javaClass.getResource("picker-$side.png")))
        return image.getRGB(0, 0, 180, 40, null, 0, 180)
    }

    private fun runs(web: Boolean): List<ParityGates.Run> {
        fun box(x: Int, y: Int, w: Int, h: Int) = JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)
        fun text(s: String, b: JSONObject) = JSONObject().put("slot", 0).put("text", s).put("visible", s)
            .put("size", 14).put("color", "#ff9b9b9b").put("box", b)
        val sheet = JSONObject().put("name", "sheet").put("box", box(-810, -168, 900, 648))
        val label = text("לא נבחרו יעדים", if (web) box(39, 5, 134, 30) else box(38, 8, 134, 26))
        val heading = text("ישויות", if (web) box(9, 9, 57, 30) else box(8, 12, 58, 26))
        val dump = JSONObject().put("regions", JSONArray().put(sheet)).put("texts", JSONArray().put(label).put(heading))
        fun px(b: JSONObject) = intArrayOf(b.getInt("x"), b.getInt("y"), b.getInt("w"), b.getInt("h"))
        return DeviceTextRuns.read(dump, 0, DeviceTextRuns.chromeRegions(dump, ::px), ::px)
    }

    private fun problems(actual: IntArray): List<String> {
        val web = runs(true)
        val vitro = runs(false)
        val pairs = ParityGates.matchTexts(web, vitro, emptyList())
        assertEquals(2, pairs.size)
        assertTrue(pairs.all { it.problems.isEmpty() })
        return ParityGates.rowProblems(pairs, pixels("web"), 180, 40, 0, actual, 180, 40, 0, 1.5f,
            webRuns = web, vitroRuns = vitro)
    }

    @Test fun thePickerHeadingDoesNotCountAsInkInTheLabelBehindIt() {
        assertEquals(emptyList<String>(), problems(pixels("vitro")))
    }

    @Test fun aPopoverFromTheRightLeavesTheOriginalLabelAndMeasuresOnlyItsVisibleLeftEnd() {
        fun rect(x: Int, width: Int) = JSONObject().put("x", x).put("y", 3).put("w", width).put("h", 12)
        val label = JSONObject().put("slot", 0).put("visible", "Sources").put("text", "Sources")
            .put("box", rect(10, 80)).put("weighBox", rect(12, 76))
        val dump = JSONObject().put("texts", JSONArray().put(label))
        fun read(x: Int, y: Int) = DeviceTextRuns.read(dump, 0,
            listOf(ParityGates.ChromeRegion("popover", intArrayOf(x, y, 100, 60)))) { b ->
            intArrayOf(b.getInt("x"), b.getInt("y"), b.getInt("w"), b.getInt("h"))
        }.single()
        val run = read(70, 0)
        assertEquals("Sources", run.visible)
        assertEquals(listOf(10, 3, 80, 12), run.box?.toList())
        assertEquals(listOf(12, 3, 58, 12), run.weighBox?.toList())
        // A corner still exposes two strips. A centered label belongs to the picker itself.
        assertEquals(76, read(70, 10).weighBox?.get(2))
        assertEquals(76, read(0, 0).weighBox?.get(2))
    }

    @Test fun movingTheVisiblePartOfTheLabelStillFails() {
        val actual = pixels("vitro")
        for (y in 39 downTo 4) actual.copyInto(actual, y * 180 + 90, (y - 4) * 180 + 90, (y - 3) * 180)
        assertTrue(problems(actual).single().contains("לא נבחרו יעדים"))
    }
}
