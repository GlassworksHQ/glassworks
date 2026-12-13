/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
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
 * End-to-end verification of dashboard header, overflow menu, and sidebar ChromeRegion checks through
 * [DeviceParityReportTest.report] (#2211): matching chrome passes, while a shifted header, a recoloured header,
 * or a missing sidebar must each fail the report.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceChromeReportTest {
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
        headerShiftPx: Int = 0,
        headerRecolor: Boolean = false,
        dropSidebar: Boolean = false,
        chromeFlag: Boolean = true,
    ) {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val bDir = File(dir, "b000").apply { mkdirs() }
        // Use compact viewport (960x480 CSS @ 1.5 = 1440x720 px) with docked 256 dp (384 px) sidebar + 56 dp (84 px) header.
        val d = 1.5
        val cssW = 960
        val cssH = 480
        val w = (cssW * d).toInt()
        val h = (cssH * d).toInt()
        val bg = 0xff111111.toInt()
        val headerColor = 0xff101e24.toInt()
        val wrongHeaderColor = 0xff6e1e1e.toInt()
        val sidebarColor = 0xff1c1c1c.toInt()

        val webPx = IntArray(w * h) { bg }
        paintRect(webPx, w, h, 0, 0, 384, h, sidebarColor)
        paintRect(webPx, w, h, 384, 0, w - 384, 84, headerColor)

        val vitPx = IntArray(w * h) { bg }
        if (!dropSidebar) paintRect(vitPx, w, h, 0, 0, 384, h, sidebarColor)
        paintRect(vitPx, w, h, 384, headerShiftPx, w - 384, 84, if (headerRecolor) wrongHeaderColor else headerColor)

        savePng(File(bDir, "web.png"), w, h, webPx)
        savePng(File(bDir, "vitro.png"), w, h, vitPx)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put("chrome-sidebar-docked-dark"))
            .put("viewport", "compact")
            .put("canvas", JSONObject().put("width", cssW).put("height", cssH).put("density", d))
            .put("sections", JSONArray())
        if (chromeFlag) batch.put("chrome", JSONObject().put("sidebar", "docked"))
        File(bDir, "batch.json").writeText(batch.toString())

        fun reg(name: String, x: Double, y: Double, rw: Double, rh: Double, color: Boolean) = JSONObject()
            .put("name", name)
            .put("box", JSONObject().put("x", x).put("y", y).put("w", rw).put("h", rh))
            .put("color", color)

        val webRegions = JSONArray()
            .put(reg("header", 256.0, 0.0, 704.0, 56.0, true))
            .put(reg("sidebar", 0.0, 0.0, 256.0, 480.0, true))
        val vitRegions = JSONArray()
            .put(reg("header", 384.0, headerShiftPx.toDouble(), (w - 384).toDouble(), 84.0, true))
        if (!dropSidebar) vitRegions.put(reg("sidebar", 0.0, 0.0, 384.0, h.toDouble(), true))

        val webJson = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", cssW).put("innerHeight", cssH)
                .put("slots", JSONArray().put(JSONObject().put("x", 0.0).put("y", 0.0).put("w", cssW.toDouble()).put("h", cssH.toDouble()).put("type", "chrome").put("section", -1)))
                .put("texts", JSONArray())
                .put("regions", webRegions))
        val vitJson = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("native", true)
                .put("slots", JSONArray().put(JSONObject().put("x", 0).put("y", 0).put("w", w).put("h", h).put("type", "VitroChrome").put("section", -1)))
                .put("texts", JSONArray())
                .put("regions", vitRegions))
        File(bDir, "web.json").writeText(webJson.toString())
        File(bDir, "vitro.json").writeText(vitJson.toString())
        File(dir, "run-0.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 100)).toString())

        val prevDir = System.getProperty("vitro.device.dir")
        val prevOut = System.getProperty("vitro.device.report")
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            DeviceParityReportTest().report()
            val reportJson = JSONObject(File(outDir, "report.json").readText())
            val cards = reportJson.getJSONArray("cards")
            assertTrue("expected chrome card in report.json, got ${cards.length()}", cards.length() == 1)
            val card = cards.getJSONObject(0)
            val key = "${card.getString("width")}/${card.getString("case")}"
            assertTrue("expected compact/chrome-sidebar-docked-dark key, got $key", key == "compact/chrome-sidebar-docked-dark")
            assertTrue("expected match verdict, got ${card.getString("verdict")}", card.getString("verdict") == "match")
        } finally {
            if (prevDir == null) System.clearProperty("vitro.device.dir") else System.setProperty("vitro.device.dir", prevDir)
            if (prevOut == null) System.clearProperty("vitro.device.report") else System.setProperty("vitro.device.report", prevOut)
        }
    }

    @Test
    fun matchingChromeScreenPassesReport() {
        runReport()
    }

    @Test
    fun shiftedHeaderRegionFailsReport() {
        try {
            runReport(headerShiftPx = 6)
            fail("shifted header region (+4 CSS px) must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome-pos / header failure, got: $msg", msg.contains("chrome pos") && msg.contains("header"))
        }
    }

    @Test
    fun recoloredHeaderRegionFailsReport() {
        try {
            runReport(headerRecolor = true)
            fail("recoloured header region must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome-color / header failure, got: $msg", msg.contains("chrome color") && msg.contains("header"))
        }
    }

    @Test
    fun missingSidebarRegionFailsReport() {
        try {
            runReport(dropSidebar = true)
            fail("missing sidebar region must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected missing sidebar failure, got: $msg", msg.contains("sidebar missing in Vitro"))
        }
    }
}
