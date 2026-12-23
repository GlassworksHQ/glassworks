/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A More Info case over its own view (#3056: `more_info` with a `view_config` and no card) is one comparison in the
 * device report: its dialog, HA's against Vitro's sheet. The screen's view (an empty one, for the right-to-left cases)
 * is no card of the case's: the report pairs the dialog slot and nothing else, also when the screen lists sections.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceMoreInfoOverViewReportTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val caseId = "more-info-climate-rtl-select"

    private fun savePng(file: File, w: Int, h: Int, px: IntArray) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, w, 0, 0, w, h)
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    /** The report's rows for one More Info screen over an empty view; [sections]: the screen lists card sections too. */
    private fun report(sections: Boolean, labels: List<IntArray> = emptyList()): JSONArray {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply { writeText(JSONObject().put("_comment", "synthetic").toString()) }
        val bDir = File(dir, "b000").apply { mkdirs() }
        val d = 1.5
        val cssW = 1080; val cssH = 720
        val w = (cssW * d).toInt(); val h = (cssH * d).toInt()
        val sxCss = 250.0; val syCss = 40.0; val swCss = 580.0; val shCss = 520.0
        val sx = (sxCss * d).toInt(); val sy = (syCss * d).toInt(); val sw = (swCss * d).toInt(); val sh = (shCss * d).toInt()
        val px = IntArray(w * h) { 0xff111111.toInt() }
        for (y in sy until sy + sh) for (x in sx until sx + sw) px[y * w + x] = 0xff1c1c1c.toInt()
        for (y in sy until sy + (68 * d).toInt()) for (x in sx until sx + sw) px[y * w + x] = 0xff222222.toInt()
        val x = sx + 45
        fun labelTop(index: Int) = sy + 150 + index * 60
        for ((index, crop) in labels.withIndex()) {
            for (i in crop.indices) px[(labelTop(index) + i / 50) * w + x + i % 50] = crop[i]
        }
        fun texts(scale: Double) = JSONArray().apply {
            for (index in labels.indices) {
                val box = JSONObject().put("x", x / scale).put("y", labelTop(index) / scale)
                    .put("w", 50 / scale).put("h", 20 / scale)
                put(JSONObject().put("slot", 0).put("text", "Label $index").put("visible", "Label $index")
                    .put("color", "#ffffffff").put("box", box).put("size", 14))
            }
        }
        savePng(File(bDir, "web.png"), w, h, px)
        savePng(File(bDir, "vitro.png"), w, h, px)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put(caseId))
            .put("more_info", "climate.salon")
            .put("view", JSONObject().put("type", "sections").put("sections", JSONArray()).put("title", "b000").put("path", "b000"))
            .put("canvas", JSONObject().put("width", cssW).put("height", cssH).put("density", d))
            .apply {
                if (sections) put("sections", JSONArray().apply { for ((i, width) in listOf(672, 324, 498, 150).withIndex()) put(JSONObject().put("case", caseId).put("width", width).put("i", i)) })
            }
        File(bDir, "batch.json").writeText(batch.toString())

        fun header(x: Number, y: Number, ww: Number, hh: Number) = JSONArray().put(JSONObject().put("name", "header")
            .put("box", JSONObject().put("x", x).put("y", y).put("w", ww).put("h", hh)).put("color", false))
        val web = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", cssW).put("innerHeight", cssH)
                .put("slots", JSONArray().put(JSONObject().put("x", sxCss).put("y", syCss).put("w", swCss).put("h", shCss)
                    .put("type", "ha-more-info-dialog").put("mode", "dialog").put("section", -1)))
                .put("texts", texts(d)).put("regions", header(sxCss, syCss, swCss, 68.0)))
        val vitro = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("native", true)
                .put("slots", JSONArray().put(JSONObject().put("x", sx).put("y", sy).put("w", sw).put("h", sh)
                    .put("type", "MoreInfoSheet").put("mode", "dialog").put("section", -1)))
                .put("texts", texts(1.0)).put("regions", header(sx, sy, sw, (68 * d).toInt())))
        File(bDir, "web.json").writeText(web.toString())
        File(bDir, "vitro.json").writeText(vitro.toString())
        File(dir, "run-0.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

        val props = listOf("vitro.device.dir", "vitro.device.report", "vitro.device.known", "vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected")
        val saved = props.associateWith { System.getProperty(it) }
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            System.setProperty("vitro.device.known", knownFile.absolutePath)
            listOf("vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected").forEach(System::clearProperty)
            DeviceParityReportTest().report()
            return JSONObject(File(outDir, "report.json").readText()).getJSONArray("cards")
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    @Test
    fun onlyAnEntirelyUnjudgedDialogLosesItsWeightAndWidthMeasurements() {
        // Two background shades with too little contrast to identify a stroke.
        val ambiguous = IntArray(1000) { if (it < 500) 0xff1c1c1c.toInt() else 0xff161616.toInt() }
        fun gates(vararg labels: IntArray) = report(false, labels.toList()).getJSONObject(0).getJSONObject("device")
        val alone = gates(ambiguous)
        assertEquals(true, alone.getBoolean("unmeasured"))
        assertEquals(true, alone.isNull("weight"))
        assertEquals(true, alone.isNull("width"))
        val mixed = gates(ambiguous, stemCrop(45))
        assertEquals(false, mixed.getBoolean("unmeasured"))
        assertEquals("Label 1", mixed.getString("weightText"))
        assertEquals("Label 1", mixed.getString("widthText"))
    }

    private fun assertOneDialogRow(cards: JSONArray) {
        assertEquals(cards.toString(), 1, cards.length())
        val card = cards.getJSONObject(0)
        assertEquals("dialog/$caseId", "${card.getString("width")}/${card.getString("case")}")
        assertEquals(card.toString(), "match", card.getString("verdict"))
    }

    @Test
    fun aMoreInfoScreenOverAnEmptyViewIsItsDialogAlone() = assertOneDialogRow(report(sections = false))

    @Test
    fun theDialogIsPairedAloneEvenWhereTheScreenListsSections() = assertOneDialogRow(report(sections = true))
}
