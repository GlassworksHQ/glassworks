/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

/**
 * Multi-slot view parity reporting (#1687): each card of a `view_config` case is judged by its own box, ink, SSIM and
 * size, and the view's saved comparison image and notes must show the worst card (never blindly slot 0 when a later
 * card fails).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceViewPerCardTest {
    private fun savePng(file: File, w: Int, h: Int, draw: (Canvas) -> Unit) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp))
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    @Test
    fun multiSlotViewSavesWorstCardsImageAndNamesFailingSlots() {
        val runDir = Files.createTempDirectory("vitro-view-per-card").toFile()
        val reportDir = Files.createTempDirectory("vitro-view-per-card-report").toFile()
        try {
            val batchDir = File(runDir, "b000").apply { mkdirs() }
            val bg = Color.rgb(0x11, 0x11, 0x11)
            val cardBg = Color.rgb(0x1c, 0x1c, 0x1c)
            val blue = Color.rgb(0x44, 0x73, 0x9e)
            // 2-slot view at density 1.0:
            //   slot 0 (hui-heading-card): identical on both sides
            //   slot 1 (hui-area-card): blue icon shifted 14 px down in Vitro -> fails ink and shape
            val w = 300; val h = 300
            savePng(File(batchDir, "web.png"), w, h) { c ->
                c.drawColor(bg)
                val p = Paint().apply { color = cardBg }
                c.drawRect(20f, 20f, 220f, 60f, p)
                c.drawRect(20f, 90f, 220f, 210f, p)
                p.color = blue
                c.drawRect(100f, 110f, 140f, 150f, p)
            }
            savePng(File(batchDir, "vitro.png"), w, h) { c ->
                c.drawColor(bg)
                val p = Paint().apply { color = cardBg }
                c.drawRect(20f, 20f, 220f, 60f, p)
                c.drawRect(20f, 90f, 220f, 210f, p)
                p.color = blue
                c.drawRect(100f, 126f, 140f, 166f, p)
            }
            val slots = JSONArray()
                .put(JSONObject().put("x", 20).put("y", 20).put("w", 200).put("h", 40).put("type", "hui-heading-card").put("section", 0))
                .put(JSONObject().put("x", 20).put("y", 90).put("w", 200).put("h", 120).put("type", "hui-area-card").put("section", 1))
            val dump = JSONObject().put("dpr", 1.0).put("viewX", 0).put("viewY", 0).put("slots", slots).put("texts", JSONArray())
            val screen = JSONObject().put("density", 1.0)
            File(batchDir, "web.json").writeText(JSONObject().put("ready", true).put("stable", true).put("screen", screen).put("dump", dump).toString())
            File(batchDir, "vitro.json").writeText(JSONObject().put("ready", true).put("stable", true).put("framed", true).put("screen", screen).put("dump", dump).toString())
            File(batchDir, "batch.json").writeText(JSONObject().put("cases", JSONArray().put("home-overview-single-floor")).toString())
            File(runDir, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

            val prevDir = System.getProperty("vitro.device.dir")
            val prevRep = System.getProperty("vitro.device.report")
            try {
                System.setProperty("vitro.device.dir", runDir.path)
                System.setProperty("vitro.device.report", reportDir.path)
                runCatching { DeviceParityReportTest().report() }
            } finally {
                if (prevDir == null) System.clearProperty("vitro.device.dir") else System.setProperty("vitro.device.dir", prevDir)
                if (prevRep == null) System.clearProperty("vitro.device.report") else System.setProperty("vitro.device.report", prevRep)
            }

            val report = JSONObject(File(reportDir, "report.json").readText())
            val card = report.getJSONArray("cards").getJSONObject(0)
            val notes = card.getJSONArray("notes").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertTrue("expected failing slot attribution naming slot 2 and hui-area-card, got $notes",
                notes.any { "slot 2/2" in it && "hui-area-card" in it })
            // The saved comparison image must be slot 1 (120 px tall + 2*8 px margin + header), NOT slot 0 (40 px tall + margin + header)!
            val img = BitmapFactory.decodeFile(File(reportDir, card.getString("image")).path)
            assertTrue("expected worst slot's taller comparison strip (>= 140 px), got ${img.height} px (slot 0 was saved instead)", img.height >= 140)
            // And the diff panel (right third) must contain red diff pixels from slot 1, not slot 0's 0.0% diff!
            var redPixels = 0
            for (y in 0 until img.height) for (x in (img.width * 2 / 3) until img.width) {
                val px = img.getPixel(x, y)
                if (Color.red(px) > 180 && Color.green(px) < 80 && Color.blue(px) < 80) redPixels++
            }
            assertTrue("expected red diff pixels from failing slot 1 in saved image, got $redPixels", redPixels > 50)
            assertEquals("regression", card.getString("verdict"))
        } finally {
            runDir.deleteRecursively()
            reportDir.deleteRecursively()
        }
    }

    @Test
    fun nullSlotTypeFallsBackToVitroTypeAndNeverPrintsLiteralNull() {
        fun runWithTypes(webType: Any?, vitroType: Any?): List<String> {
            val runDir = Files.createTempDirectory("vitro-null-slot-type").toFile()
            val reportDir = Files.createTempDirectory("vitro-null-slot-type-report").toFile()
            try {
                val batchDir = File(runDir, "b000").apply { mkdirs() }
                val bg = Color.rgb(0x11, 0x11, 0x11)
                val cardBg = Color.rgb(0x1c, 0x1c, 0x1c)
                val blue = Color.rgb(0x44, 0x73, 0x9e)
                savePng(File(batchDir, "web.png"), 300, 300) { c ->
                    c.drawColor(bg)
                    val p = Paint().apply { color = cardBg }
                    c.drawRect(20f, 20f, 220f, 60f, p)
                    c.drawRect(20f, 90f, 220f, 210f, p)
                    p.color = blue
                    c.drawRect(100f, 110f, 140f, 150f, p)
                }
                savePng(File(batchDir, "vitro.png"), 300, 300) { c ->
                    c.drawColor(bg)
                    val p = Paint().apply { color = cardBg }
                    c.drawRect(20f, 20f, 220f, 60f, p)
                    c.drawRect(20f, 90f, 220f, 210f, p)
                    p.color = blue
                    c.drawRect(100f, 126f, 140f, 166f, p)
                }
                fun slotsJson(slot1Type: Any?): JSONArray = JSONArray()
                    .put(JSONObject().put("x", 20).put("y", 20).put("w", 200).put("h", 40).put("type", "hui-heading-card").put("section", 0))
                    .put(JSONObject().put("x", 20).put("y", 90).put("w", 200).put("h", 120).put("type", slot1Type ?: JSONObject.NULL).put("section", 1))
                val screen = JSONObject().put("density", 1.0)
                val webDump = JSONObject().put("dpr", 1.0).put("viewX", 0).put("viewY", 0).put("slots", slotsJson(webType)).put("texts", JSONArray())
                val vitroDump = JSONObject().put("dpr", 1.0).put("viewX", 0).put("viewY", 0).put("slots", slotsJson(vitroType)).put("texts", JSONArray())
                File(batchDir, "web.json").writeText(JSONObject().put("ready", true).put("stable", true).put("screen", screen).put("dump", webDump).toString())
                File(batchDir, "vitro.json").writeText(JSONObject().put("ready", true).put("stable", true).put("framed", true).put("screen", screen).put("dump", vitroDump).toString())
                File(batchDir, "batch.json").writeText(JSONObject().put("cases", JSONArray().put("home-overview-single-floor")).toString())
                File(runDir, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

                val prevDir = System.getProperty("vitro.device.dir")
                val prevRep = System.getProperty("vitro.device.report")
                try {
                    System.setProperty("vitro.device.dir", runDir.path)
                    System.setProperty("vitro.device.report", reportDir.path)
                    runCatching { DeviceParityReportTest().report() }
                } finally {
                    if (prevDir == null) System.clearProperty("vitro.device.dir") else System.setProperty("vitro.device.dir", prevDir)
                    if (prevRep == null) System.clearProperty("vitro.device.report") else System.setProperty("vitro.device.report", prevRep)
                }
                val card = JSONObject(File(reportDir, "report.json").readText()).getJSONArray("cards").getJSONObject(0)
                return card.getJSONArray("notes").let { a -> (0 until a.length()).map { a.getString(it) } }
            } finally {
                runDir.deleteRecursively()
                reportDir.deleteRecursively()
            }
        }

        val fallbackNotes = runWithTypes(null, "AreaCardView")
        assertTrue("expected null web type to fall back to AreaCardView, got $fallbackNotes",
            fallbackNotes.any { "slot 2/2" in it && "AreaCardView" in it })
        assertFalse("must never print literal 'null' for JSON null type, got $fallbackNotes",
            fallbackNotes.any { "(null)" in it || " null" in it })

        val bothNullNotes = runWithTypes(null, null)
        assertTrue("expected failing slot 2/2 note when both types are null, got $bothNullNotes",
            bothNullNotes.any { "slot 2/2" in it })
        assertFalse("must never print literal 'null' when both types are JSON null, got $bothNullNotes",
            bothNullNotes.any { "(null)" in it || " null" in it })
    }
}
