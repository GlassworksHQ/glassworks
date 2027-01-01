/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.ViewFooterLayout
import dev.glassworks.engine.vitro.ui.ViewHeaderLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

/**
 * End-to-end tests for Sections view header parity (#2259): verifies that [VitroDump] emits a shown [ViewHeaderLayout]
 * header card as slot 0 (section -1) plus a `view-header` chrome region, and that [DeviceParityReportTest] fails a
 * shifted, recolored, or missing header card on `route-view-header`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceViewHeaderReportTest {

    private fun buildSectionsTree(showHeaderCard: Boolean, headerVisible: Boolean = true): VitroView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val vv = VitroView(activity, EntityStore(), 0xFF111111.toInt())
        val heading = if (showHeaderCard) {
            FrameLayout(activity).apply {
                addView(TextView(activity).apply {
                    text = "Good evening"
                    visibility = if (headerVisible) View.VISIBLE else View.GONE
                })
            }
        } else null
        val header = ViewHeaderLayout(
            activity, heading = heading, badges = null,
            center = false, row = false, badgesTop = false,
            gapV = 16, gapH = 8, headingMax = 700,
        )
        val sectionGrid = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false).apply {
            addView(FrameLayout(activity).apply {
                addView(TextView(activity).apply { text = "Hallway light" })
            })
        }
        val sectionsContainer = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false).apply {
            addView(sectionGrid)
        }
        val layout = SectionsViewLayout(activity, colGap = 16f, rowGap = 24f, columnMaxPx = 500f, content = sectionsContainer, header = header, sidebar = null)
        vv.addView(layout)
        activity.setContentView(vv)
        val wSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        vv.measure(wSpec, hSpec)
        vv.layout(0, 0, 600, 400)
        return vv
    }

    @Test
    fun vitroDumpEmitsViewHeaderCardAsFirstSlotAndChromeRegion() {
        val vv = buildSectionsTree(showHeaderCard = true, headerVisible = true)

        val slots = VitroDump.slots(vv)
        assertEquals("expected header slot + 1 section card slot", 2, slots.size)
        assertEquals("header slot must have section -1 before section 0", -1, slots[0].second)
        assertEquals(0, slots[1].second)

        val dump = VitroDump.dump(vv, density = 1f)
        assertEquals(2, dump.getJSONArray("slots").length())
        assertEquals(-1, dump.getJSONArray("slots").getJSONObject(0).getInt("section"))
        val regs = dump.getJSONArray("regions")
        val vh = (0 until regs.length()).map { regs.getJSONObject(it) }.firstOrNull { it.getString("name") == "view-header" }
        assertTrue("VitroDump must emit view-header chrome region", vh != null)
        assertTrue("view-header chrome region must enable color check", vh!!.getBoolean("color"))
    }

    @Test
    fun vitroDumpSkipsHiddenOrAbsentViewHeaderCard() {
        for (vv in listOf(
            buildSectionsTree(showHeaderCard = false),
            buildSectionsTree(showHeaderCard = true, headerVisible = false),
        )) {
            val slots = VitroDump.slots(vv)
            assertEquals("only the section card slot should be emitted", 1, slots.size)
            assertEquals(0, slots[0].second)
            val dump = VitroDump.dump(vv, density = 1f)
            val regs = dump.getJSONArray("regions")
            val hasVh = (0 until regs.length()).any { regs.getJSONObject(it).getString("name") == "view-header" }
            assertFalse("hidden/absent header card must not emit view-header region", hasVh)
        }
    }

    private fun runSyntheticHeaderReport(
        vitroHeaderRect: IntArray?,
        vitroHeaderColor: Int,
        includeVitroHeaderSlot: Boolean = true,
        includeVitroHeaderRegion: Boolean = true,
    ): JSONObject {
        val tmp = Files.createTempDirectory("vitro-view-header-report").toFile()
        val bDir = File(tmp, "b000").apply { mkdirs() }
        val w = 360; val h = 240; val d = 1f
        val bg = 0xff111111.toInt()
        val okHeaderColor = 0xff1c1c1c.toInt()
        val tileColor = 0xff222222.toInt()
        val webHeader = intArrayOf(24, 24, 240, 48)
        val tileRect = intArrayOf(24, 96, 240, 56)

        fun draw(path: File, header: IntArray?, headerColor: Int) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(bg)
            if (header != null) {
                val p = Paint().apply { color = headerColor; style = Paint.Style.FILL }
                c.drawRect(header[0].toFloat(), header[1].toFloat(), (header[0] + header[2]).toFloat(), (header[1] + header[3]).toFloat(), p)
            }
            val tp = Paint().apply { color = tileColor; style = Paint.Style.FILL }
            c.drawRect(tileRect[0].toFloat(), tileRect[1].toFloat(), (tileRect[0] + tileRect[2]).toFloat(), (tileRect[1] + tileRect[3]).toFloat(), tp)
            path.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        draw(File(bDir, "web.png"), webHeader, okHeaderColor)
        draw(File(bDir, "vitro.png"), vitroHeaderRect, vitroHeaderColor)

        fun boxJson(r: IntArray) = JSONObject().put("x", r[0]).put("y", r[1]).put("w", r[2]).put("h", r[3])
        fun slotJson(r: IntArray, type: String, sec: Int) = boxJson(r).put("type", type).put("section", sec).put("island", false).put("islandIds", JSONArray())
        fun regJson(r: IntArray) = JSONObject().put("name", "view-header").put("box", boxJson(r)).put("color", true)

        val webSlots = JSONArray().put(slotJson(webHeader, "hui-markdown-card", -1)).put(slotJson(tileRect, "hui-tile-card", 0))
        val vitroSlots = JSONArray().apply {
            if (includeVitroHeaderSlot && vitroHeaderRect != null) put(slotJson(vitroHeaderRect, "FrameLayout", -1))
            put(slotJson(tileRect, "TileCardView", 0))
        }
        val webRegs = JSONArray().put(regJson(webHeader))
        val vitroRegs = JSONArray().apply {
            if (includeVitroHeaderRegion && vitroHeaderRect != null) put(regJson(vitroHeaderRect))
        }

        File(bDir, "batch.json").writeText(JSONObject().put("id", "b000").put("cases", JSONArray().put("route-view-header")).toString())
        File(bDir, "web.json").writeText(JSONObject()
            .put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("dpr", d).put("slots", webSlots).put("texts", JSONArray()).put("regions", webRegs)).toString())
        File(bDir, "vitro.json").writeText(JSONObject()
            .put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject().put("slots", vitroSlots).put("texts", JSONArray()).put("described", JSONArray()).put("regions", vitroRegs)).toString())
        return readReport(tmp)
    }

    private fun readReport(tmp: File): JSONObject {
        val out = File(tmp, "report").apply { mkdirs() }
        File(tmp, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().put("b000", 200)).toString())
        val knownFile = File(tmp, "device-known.json").apply { writeText("{}") }

        val prevDir = System.getProperty("vitro.device.dir")
        val prevOut = System.getProperty("vitro.device.report")
        val prevKnown = System.getProperty("vitro.device.known")
        try {
            System.setProperty("vitro.device.dir", tmp.path)
            System.setProperty("vitro.device.report", out.path)
            System.setProperty("vitro.device.known", knownFile.path)
            try {
                DeviceParityReportTest().report()
            } catch (_: AssertionError) {
                // Report writes report.json before asserting zero regressions.
            }
            return JSONObject(File(out, "report.json").readText())
        } finally {
            if (prevDir == null) System.clearProperty("vitro.device.dir") else System.setProperty("vitro.device.dir", prevDir)
            if (prevOut == null) System.clearProperty("vitro.device.report") else System.setProperty("vitro.device.report", prevOut)
            if (prevKnown == null) System.clearProperty("vitro.device.known") else System.setProperty("vitro.device.known", prevKnown)
            tmp.deleteRecursively()
        }
    }

    /** A tile ending at y=88 under a footer. The tile crop ends at 96, partway through the footer. */
    private fun overlappingFooter(visible: String = "71%", omitIcon: Boolean = false): JSONObject {
        val tmp = Files.createTempDirectory("vitro-footer-text").toFile()
        val dir = File(tmp, "b000").apply { mkdirs() }
        File(dir, "batch.json").writeText("""{"id":"b000","cases":["view-sections-footer-scroll"]}""")
        fun box(x: Int, y: Int, w: Int, h: Int) = JSONObject().put("x", x).put("y", y).put("w", w).put("h", h)
        fun draw(web: Boolean, name: String, edge: IntArray) {
            val screen = JSONObject().put("w", 240).put("h", 144).put("density", 1)
            val footer = box(80, 48, 144, 56)
            val slots = JSONArray().put(box(16, 32, 192, 56).put("section", 0).put("type", "tile"))
                .put(JSONObject(footer.toString()).put("section", -1).put("type", "tile"))
            val region = JSONObject().put("name", "view-footer").put("box", footer).put("color", true)
            val label = if (web) "71%" else visible
            val text = JSONObject().put("slot", 1).put("text", label).put("visible", label).put("box", box(108, 78, 24, 15))
            val dump = JSONObject().put("slots", slots).put("regions", JSONArray().put(region)).put("texts", JSONArray().put(text))
            File(dir, "$name.json").writeText(JSONObject().put("screen", screen).put("dump", dump).put("ready", true)
                .put("stable", true).put("framed", true).put("ms", 100).toString())
            val bmp = Bitmap.createBitmap(240, 144, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(0xff1c1c1c.toInt())
            val paint = Paint().apply { color = 0xffc0c0c0.toInt() }
            if (web || !omitIcon) canvas.drawRect(36f, 48f, 56f, 68f, paint)
            for (x in listOf(108, 114, 120)) canvas.drawRect(x.toFloat(), 81f, x + 3f, 90f, paint)
            for ((i, gray) in edge.withIndex()) bmp.setPixel(128 + i % 3, 81 + i / 3, 0xff000000.toInt() or (gray * 0x010101))
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        // Rightmost three columns of the % in run 52396354697, b1629, starting at (316, 427).
        draw(true, "web", intArrayOf(
            136, 29, 28, 152, 29, 28, 47, 28, 28, 28, 28, 28, 183, 170, 51,
            46, 137, 136, 29, 122, 145, 177, 193, 79, 57, 40, 28, 28, 28, 28,
        ))
        draw(false, "vitro", intArrayOf(
            28, 28, 28, 120, 60, 28, 184, 33, 28, 84, 28, 28, 28, 28, 28,
            178, 179, 82, 94, 87, 177, 76, 68, 184, 189, 187, 117, 47, 50, 29,
        ))
        return readReport(tmp).getJSONArray("results").getJSONObject(0)
    }

    @Test
    fun theTileUnderAFooterDoesNotJudgeItsLettersAsShapes() {
        val report = overlappingFooter()
        assertEquals(report.toString(), "match", report.getString("status"))
    }

    @Test
    fun theFooterStillAnswersForItsTextAndTheTileForItsIcon() {
        assertTrue(overlappingFooter("99%").getJSONArray("checks").toString().contains("text"))
        assertTrue(overlappingFooter(omitIcon = true).getJSONArray("checks").toString().contains("shape"))
    }

    @Test
    fun reportPassesMatchingHeaderAndFailsShiftedRecoloredOrMissingHeader() {
        val okHeader = intArrayOf(24, 24, 240, 48)
        val okColor = 0xff1c1c1c.toInt()

        val matchReport = runSyntheticHeaderReport(okHeader, okColor)
        assertEquals("match", matchReport.getJSONArray("results").getJSONObject(0).getString("status"))

        // Mutant 1: shifted header card (+8 px right) must fail chrome-pos.
        val shiftedReport = runSyntheticHeaderReport(intArrayOf(32, 24, 240, 48), okColor)
        val shiftedRow = shiftedReport.getJSONArray("results").getJSONObject(0)
        assertEquals("regression", shiftedRow.getString("status"))
        assertTrue("shifted header must fail chrome-pos: $shiftedRow", shiftedRow.getJSONArray("reasons").toString().contains("view-header"))

        // Mutant 2: recolored header card must fail chrome-color.
        val recoloredReport = runSyntheticHeaderReport(okHeader, 0xff552266.toInt())
        val recoloredRow = recoloredReport.getJSONArray("results").getJSONObject(0)
        assertEquals("regression", recoloredRow.getString("status"))
        assertTrue("recolored header must fail chrome-color: $recoloredRow", recoloredRow.getJSONArray("reasons").toString().contains("chrome color"))

        // Mutant 3: missing header card in Vitro must fail cards + chrome-pos.
        val missingReport = runSyntheticHeaderReport(null, okColor, includeVitroHeaderSlot = false, includeVitroHeaderRegion = false)
        val missingRow = missingReport.getJSONArray("results").getJSONObject(0)
        assertEquals("regression", missingRow.getString("status"))
        assertTrue("missing header must fail slot count or view-header missing: $missingRow",
            missingRow.getJSONArray("reasons").toString().contains("view-header missing in Vitro"))
    }

    private fun buildSectionsTreeWithFooter(showFooter: Boolean, footerVisible: Boolean = true): VitroView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val vv = VitroView(activity, EntityStore(), 0xFF111111.toInt())
        val sectionGrid = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false).apply {
            addView(FrameLayout(activity).apply {
                addView(TextView(activity).apply { text = "Hallway light" })
            })
        }
        val sectionsContainer = HaGridLayout(activity, columns = 1, colGap = 0, rowGap = 0, stretch = false).apply {
            addView(sectionGrid)
        }
        val footer = if (showFooter) {
            val card = FrameLayout(activity).apply {
                visibility = if (footerVisible) View.VISIBLE else View.GONE
                addView(TextView(activity).apply { text = "Quick light" })
            }
            ViewFooterLayout(activity, card = card, maxWidthPx = 480, padV = 8, fitHeightPx = 56, viewportHeightPx = { 400 })
        } else null
        val layout = SectionsViewLayout(activity, colGap = 16f, rowGap = 24f, columnMaxPx = 500f, content = sectionsContainer, header = null, sidebar = null, footer = footer)
        vv.addView(layout)
        activity.setContentView(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 600, 400)
        return vv
    }

    @Test
    fun vitroDumpAndParityViewsEmitViewFooterAsLastSlotAndChromeRegion() {
        val vv = buildSectionsTreeWithFooter(showFooter = true, footerVisible = true)

        val slots = VitroDump.slots(vv)
        assertEquals("expected section card slot + footer slot", 2, slots.size)
        assertEquals(0, slots[0].second)
        assertEquals("footer slot must have section -1 after section cards", -1, slots[1].second)

        val hostSlots = ParityViews.cardSlots(vv)
        assertEquals("host ParityViews.cardSlots must include footer slot", 2, hostSlots.size)

        val dump = VitroDump.dump(vv, density = 1f)
        assertEquals(2, dump.getJSONArray("slots").length())
        assertEquals(-1, dump.getJSONArray("slots").getJSONObject(1).getInt("section"))
        val regs = dump.getJSONArray("regions")
        val vf = (0 until regs.length()).map { regs.getJSONObject(it) }.firstOrNull { it.getString("name") == "view-footer" }
        assertTrue("VitroDump must emit view-footer chrome region", vf != null)
        assertTrue("view-footer chrome region must enable color check", vf!!.getBoolean("color"))
    }

    @Test
    fun vitroDumpSkipsHiddenOrAbsentViewFooter() {
        for (vv in listOf(
            buildSectionsTreeWithFooter(showFooter = false),
            buildSectionsTreeWithFooter(showFooter = true, footerVisible = false),
        )) {
            val slots = VitroDump.slots(vv)
            assertEquals("only the section card slot should be emitted", 1, slots.size)
            assertEquals(1, ParityViews.cardSlots(vv).size)
            val regs = VitroDump.dump(vv, density = 1f).getJSONArray("regions")
            val hasVf = (0 until regs.length()).any { regs.getJSONObject(it).getString("name") == "view-footer" }
            assertFalse("hidden/absent footer must not emit view-footer region", hasVf)
        }
    }

    @Test
    fun parityGatesChecksAbsoluteScreenPositionForViewFooter() {
        val box = intArrayOf(60, 312, 240, 56)
        val shiftedBox = intArrayOf(60, 320, 240, 56)
        val px = IntArray(400 * 400) { 0xff1c1c1c.toInt() }
        val webReg = listOf(ParityGates.ChromeRegion("view-footer", box, checkColor = true))
        val shiftedReg = listOf(ParityGates.ChromeRegion("view-footer", shiftedBox, checkColor = true))
        // Even if slot 0 and view-footer shifted together by 8 px, screenPos must catch the absolute shift.
        val res = ParityGates.compareChromeRegions(webReg, shiftedReg, box, shiftedBox, px, 400, 400, px, 400, 400, 1f)
        assertEquals("view-footer", res.posName)
        assertTrue("absolute shift must be reported (>= 8 px), got ${res.maxPos}", res.maxPos >= 8.0)
    }
}
