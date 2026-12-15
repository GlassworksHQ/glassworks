/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * End-to-end verification of `view_config` cases expanded across `device_viewports` (`narrow/<case>`, #2227):
 * - Matching narrow whole-view screens are keyed under `narrow/<case>` alongside the default `view/<case>` unit.
 * - A dropped `wm size` (capture drawn at default 1080 wide instead of 720 narrow) fails loudly.
 * - A card color/shape regression on the narrow viewport fails the report.
 * Isolated from the repo's live `device-known.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceViewViewportReportTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun paintRect(px: IntArray, w: Int, h: Int, x: Int, y: Int, rw: Int, rh: Int, color: Int) {
        for (yy in y.coerceAtLeast(0) until (y + rh).coerceAtMost(h)) {
            for (xx in x.coerceAtLeast(0) until (x + rw).coerceAtMost(w)) {
                px[yy * w + xx] = color
            }
        }
    }

    private fun savePng(file: File, w: Int, h: Int, px: IntArray) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, w, 0, 0, w, h)
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    private fun runReport(
        caseId: String = "view-sidebar",
        viewport: String = "narrow",
        actualCssW: Int = 720,
        actualCssH: Int = 1280,
        recolorVitroCard: Boolean = false,
    ) {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply {
            writeText(JSONObject().put("_comment", "synthetic narrow view test known list").toString(1))
        }
        val bDir = File(dir, "b000").apply { mkdirs() }
        val d = 1.5
        val w = (actualCssW * d).toInt()
        val h = (actualCssH * d).toInt()
        val bg = 0xff111111.toInt()
        val cardColor = 0xff1c1c1c.toInt()
        val accent = 0xff03a9f4.toInt()
        val wrongAccent = 0xffe53935.toInt()

        val webPx = IntArray(w * h) { bg }
        paintRect(webPx, w, h, 18, 18, w - 36, 180, cardColor)
        paintRect(webPx, w, h, 42, 42, 60, 60, accent)

        val vitPx = IntArray(w * h) { bg }
        paintRect(vitPx, w, h, 18, 18, w - 36, 180, cardColor)
        paintRect(vitPx, w, h, 42, 42, 60, 60, if (recolorVitroCard) wrongAccent else accent)

        savePng(File(bDir, "web.png"), w, h, webPx)
        savePng(File(bDir, "vitro.png"), w, h, vitPx)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put(caseId))
            .put("viewport", viewport)
            .put("canvas", JSONObject().put("width", 720).put("height", 1280).put("density", d))
        File(bDir, "batch.json").writeText(batch.toString())

        val webSlots = JSONArray().put(JSONObject().put("x", 12.0).put("y", 12.0).put("w", actualCssW - 24.0).put("h", 120.0).put("type", "hui-tile-card").put("section", -1))
        val vitSlots = JSONArray().put(JSONObject().put("x", 18).put("y", 18).put("w", w - 36).put("h", 180).put("type", "TileCardView").put("section", -1))

        val webJson = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", actualCssW).put("innerHeight", actualCssH)
                .put("slots", webSlots).put("texts", JSONArray()).put("regions", JSONArray()))
        val vitJson = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("native", true)
                .put("slots", vitSlots).put("texts", JSONArray()).put("regions", JSONArray()))
        File(bDir, "web.json").writeText(webJson.toString())
        File(bDir, "vitro.json").writeText(vitJson.toString())
        File(dir, "run-0.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

        val props = listOf("vitro.device.dir", "vitro.device.report", "vitro.device.known", "vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected")
        val saved = props.associateWith { System.getProperty(it) }
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            System.setProperty("vitro.device.known", knownFile.absolutePath)
            System.clearProperty("vitro.device.updateKnown")
            System.clearProperty("vitro.device.pruneKnown")
            System.clearProperty("vitro.device.affected")
            DeviceParityReportTest().report()
            val reportJson = JSONObject(File(outDir, "report.json").readText())
            val card = reportJson.getJSONArray("cards").getJSONObject(0)
            assertEquals("$viewport/$caseId", "${card.getString("width")}/${card.getString("case")}")
            assertEquals("match", card.getString("verdict"))
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    @Test
    fun matchingNarrowViewPassesUnderViewportUnitKey() {
        runReport()
    }

    @Test
    fun droppedWmSizeOnNarrowViewFailsReport() {
        try {
            runReport(actualCssW = 1080, actualCssH = 720)
            fail("narrow view drawn at 1080x720 must fail viewport size check")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected viewport size error, got: $msg", msg.contains("narrow/view-sidebar") && msg.contains("1080"))
        }
    }

    @Test
    fun recoloredCardInNarrowViewFailsReport() {
        try {
            runReport(recolorVitroCard = true)
            fail("recoloured card in narrow view must fail report")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected region/ink failure on narrow/view-sidebar, got: $msg", msg.contains("narrow/view-sidebar"))
        }
    }
}
