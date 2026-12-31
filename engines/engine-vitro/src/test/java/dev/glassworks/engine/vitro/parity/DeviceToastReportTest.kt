/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * End-to-end verification of `HaToast` / `HaToastHost` device parity dumps and reporting (#2213):
 * - [VitroDump.dump] with `toast = true` emits the active toast as slot 0 (`HaToast`), its `toast` color-checked
 *   region, and its message/action text runs once settled at full opacity (and 0 slots when hidden or mid-fade).
 * - [DeviceParityReportTest.report] passes matching toasts and fails loudly when the toast is shifted on screen,
 *   recoloured, missing in Vitro, or missing on both sides. Isolated from the repo's live `device-known.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceToastReportTest {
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

    private fun layoutVitro(widthPx: Int = 1080, heightPx: Int = 600): Pair<FrameLayout, VitroView> {
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = FrameLayout(act)
        val vv = VitroView(act, dev.glassworks.engine.vitro.data.EntityStore(), android.graphics.Color.BLACK)
        host.addView(vv, FrameLayout.LayoutParams(widthPx, heightPx))
        act.setContentView(host, ViewGroup.LayoutParams(widthPx, heightPx))
        host.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, widthPx, heightPx)
        return host to vv
    }

    private fun relayout(host: FrameLayout, widthPx: Int = 1080, heightPx: Int = 600) {
        host.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, widthPx, heightPx)
    }

    @Test
    fun vitroDumpEmitsToastSlotRegionAndTextsWhenSettled() {
        val (host, vv) = layoutVitro()
        // Before any toast is shown, toast=true must emit 0 slots (never fall back to dashboard cards).
        val before = VitroDump.dump(host, density = 1f, toast = true)
        assertEquals(0, before.getJSONArray("slots").length())
        assertEquals(0, before.getJSONArray("regions").length())

        vv.showToast(
            HaToast(
                message = "Dashboard changes saved",
                action = HaToast.Action("Undo") {},
                durationMs = -1L,
                dismissable = true,
            ),
        )
        relayout(host)
        val tv = vv.toastsHost.activeToastView!!
        // Mid-fade (alpha 0.5) must not emit yet so captures never race the 150 ms entrance animation.
        tv.alpha = 0.5f
        assertEquals(null, VitroDump.activeReadyToast(host))
        val midFade = VitroDump.dump(host, density = 1f, toast = true)
        assertEquals(0, midFade.getJSONArray("slots").length())

        tv.animate().cancel()
        tv.alpha = 1f
        tv.translationY = 0f
        relayout(host)
        assertEquals(tv, VitroDump.activeReadyToast(host))

        val dump = VitroDump.dump(host, density = 1f, toast = true)
        val slots = dump.getJSONArray("slots")
        assertEquals(1, slots.length())
        val slot = slots.getJSONObject(0)
        assertEquals("HaToast", slot.getString("type"))
        assertEquals(-1, slot.getInt("section"))
        assertTrue("toast width should be >= 350 px, got ${slot.getInt("w")}", slot.getInt("w") >= 350)
        assertTrue("toast height should be >= 48 px, got ${slot.getInt("h")}", slot.getInt("h") >= 48)

        val regions = dump.getJSONArray("regions")
        assertEquals(1, regions.length())
        assertEquals("toast", regions.getJSONObject(0).getString("name"))
        assertTrue(regions.getJSONObject(0).getBoolean("color"))

        val visibleTexts = (0 until dump.getJSONArray("texts").length())
            .map { dump.getJSONArray("texts").getJSONObject(it).getString("visible") }
        assertTrue("expected message text in $visibleTexts", visibleTexts.contains("Dashboard changes saved"))
        assertTrue("expected action text in $visibleTexts", visibleTexts.contains("Undo"))
    }

    @Test
    fun vitroDumpEmitsWrappedMultiLineToast() {
        val (host, vv) = layoutVitro(widthPx = 360, heightPx = 600)
        val msg = "Failed to perform the action climate.set_temperature. Entity climate.living_room is currently unavailable and did not respond before the timeout."
        vv.showToast(HaToast(message = msg, durationMs = -1L, dismissable = true))
        val tv = vv.toastsHost.activeToastView!!
        tv.animate().cancel()
        tv.alpha = 1f
        tv.translationY = 0f
        relayout(host, widthPx = 360, heightPx = 600)

        val dump = VitroDump.dump(host, density = 1f, toast = true)
        assertEquals(1, dump.getJSONArray("slots").length())
        val texts = dump.getJSONArray("texts")
        assertEquals(1, texts.length())
        assertEquals(msg, texts.getJSONObject(0).getString("visible"))
        assertTrue("expected wrapped lines > 1, got ${texts.getJSONObject(0).getInt("lines")}", texts.getJSONObject(0).getInt("lines") > 1)
    }

    private fun runReport(
        caseId: String = "toast-single-dark",
        viewport: String = "wide",
        vitroShiftY: Int = 0,
        vitroRecolor: Boolean = false,
        fill: Int = 0xff202020.toInt(),
        vitroFill: Int = fill,
        dropVitroToast: Boolean = false,
        dropWebToast: Boolean = false,
        knownJson: String? = null,
        /** Which overlay the screen holds: a `toast`, or a `popup` (a Bubble pop-up, #3362), whose color no region checks. */
        overlay: String = "toast",
        crashing: Boolean = false,
    ) {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply {
            writeText(knownJson ?: JSONObject().put("_comment", "synthetic toast test known list").toString(1))
        }
        val bDir = File(dir, "b000").apply { mkdirs() }
        val d = 1.5
        val cssW = 1080
        val cssH = 600
        val w = (cssW * d).toInt()
        val h = (cssH * d).toInt()
        val bg = 0xff111111.toInt()
        val wrongBg = 0xff7a1c1c.toInt()

        val txCss = 365.0
        val tyCss = 536.0
        val twCss = 350.0
        val thCss = 48.0
        val tx = (txCss * d).toInt()
        val ty = (tyCss * d).toInt()
        val tw = (twCss * d).toInt()
        val th = (thCss * d).toInt()

        val webPx = IntArray(w * h) { bg }
        if (!dropWebToast) paintRect(webPx, w, h, tx, ty, tw, th, fill)
        val vitPx = IntArray(w * h) { bg }
        if (!dropVitroToast) paintRect(vitPx, w, h, tx, ty + vitroShiftY, tw, th, if (vitroRecolor) wrongBg else vitroFill)

        savePng(File(bDir, "web.png"), w, h, webPx)
        savePng(File(bDir, "vitro.png"), w, h, vitPx)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put(caseId))
            .put("viewport", viewport)
            .put("canvas", JSONObject().put("width", cssW).put("height", cssH).put("density", d))
            .put(overlay, if (overlay == "popup") "#kitchen" else JSONObject().put("message", "Automation reloaded").put("dismissable", false))
        File(bDir, "batch.json").writeText(batch.toString())

        val webSlots = JSONArray()
        val webRegs = JSONArray()
        if (!dropWebToast) {
            webSlots.put(JSONObject().put("x", txCss).put("y", tyCss).put("w", twCss).put("h", thCss).put("type", "ha-toast").put("section", -1))
            webRegs.put(JSONObject().put("name", overlay).put("box", JSONObject().put("x", txCss).put("y", tyCss).put("w", twCss).put("h", thCss)).put("color", overlay == "toast"))
        }
        val vitSlots = JSONArray()
        val vitRegs = JSONArray()
        if (!dropVitroToast) {
            vitSlots.put(JSONObject().put("x", tx).put("y", ty + vitroShiftY).put("w", tw).put("h", th).put("type", "HaToast").put("section", -1))
            vitRegs.put(JSONObject().put("name", overlay).put("box", JSONObject().put("x", tx).put("y", ty + vitroShiftY).put("w", tw).put("h", th)).put("color", overlay == "toast"))
        }

        val webJson = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", true).put("stable", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", cssW).put("innerHeight", cssH)
                .put("slots", webSlots).put("texts", JSONArray()).put("regions", webRegs))
        val vitJson = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", true).put("stable", true).put("framed", true).put("ms", 100)
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("native", true)
                .put("slots", vitSlots).put("texts", JSONArray()).put("regions", vitRegs))
        File(bDir, "web.json").writeText(webJson.toString())
        File(bDir, "vitro.json").writeText(vitJson.toString())
        val drawn = JSONObject().put("b000", 100)
        if (crashing) {
            // Before the good screen, with two cards, and a dump that can't be read.
            val crashDir = File(dir, "a000").apply { mkdirs() }
            for (side in listOf("web", "vitro")) File(bDir, "$side.png").copyTo(File(crashDir, "$side.png"))
            val sections = JSONArray().put(JSONObject().put("case", "tile-one").put("width", 324)).put(JSONObject().put("case", "tile-two").put("width", 672))
            File(crashDir, "batch.json").writeText(JSONObject().put("id", "a000").put("cases", JSONArray().put("tile-one").put("tile-two")).put("sections", sections).toString())
            File(crashDir, "web.json").writeText(JSONObject(webJson.toString()).put("dump", JSONObject()).toString())
            File(crashDir, "vitro.json").writeText(vitJson.toString())
            drawn.put("a000", 100)
        }
        File(dir, "run-0.json").writeText(JSONObject().put("screenMs", drawn).toString())

        val props = listOf("vitro.device.dir", "vitro.device.report", "vitro.device.known", "vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected")
        val saved = props.associateWith { System.getProperty(it) }
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            System.setProperty("vitro.device.known", knownFile.absolutePath)
            System.clearProperty("vitro.device.updateKnown")
            System.clearProperty("vitro.device.pruneKnown")
            System.clearProperty("vitro.device.affected")
            if (crashing) {
                val failure = assertThrows(AssertionError::class.java) { DeviceParityReportTest().report() }.message.orEmpty()
                assertTrue(failure, "2 card(s)" in failure && "w324/tile-one: comparing its screen, a000, crashed" in failure && "w672/tile-two" in failure)
                val cards = JSONObject(File(outDir, "report.json").readText()).getJSONArray("cards").let { a -> (0 until a.length()).map(a::getJSONObject) }
                assertEquals("no card is missing", setOf("tile-one", "tile-two", caseId), cards.map { it.getString("case") }.toSet())
                assertEquals("the other screen is judged all the same", "match", cards.single { it.getString("case") == caseId }.getString("verdict"))
                return
            }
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
    fun matchingToastScreenPassesReport() {
        runReport()
    }

    /** A screen the comparison throws on fails the run, and hides neither its own cards nor another screen's. */
    @Test
    fun aCrashingScreenHidesNothing() {
        runReport(crashing = true)
    }

    @Test
    fun shiftedToastFailsReport() {
        try {
            runReport(vitroShiftY = 12)
            fail("toast shifted +8 CSS px on screen must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome pos / toast failure, got: $msg", msg.contains("chrome pos") && msg.contains("toast"))
        }
    }

    @Test
    fun aLargeFlatFillReportsItsAreaAndBothColors() {
        val message = failure { runReport(overlay = "popup", fill = 0xff111111.toInt(), vitroFill = 0xff1c1c1c.toInt()) }
        assertTrue(message, "CSS px²" in message && "#111111" in message && "#1c1c1c" in message)
        // At the capped weight, five gray levels score 0.0379 and seven score 0.0530.
        runReport(overlay = "popup", fill = -1, vitroFill = 0xfffafafa.toInt())
        val light = failure { runReport(overlay = "popup", fill = -1, vitroFill = 0xfff8f8f8.toInt()) }
        assertTrue(light, "#ffffff" in light && "#f8f8f8" in light)
    }

    @Test
    fun recoloredToastFailsReport() {
        try {
            runReport(vitroRecolor = true)
            fail("recoloured toast surface must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected chrome color / toast failure, got: $msg", msg.contains("chrome color") && msg.contains("toast"))
        }
    }

    @Test
    fun missingToastInVitroFailsReport() {
        try {
            runReport(dropVitroToast = true)
            fail("missing toast in Vitro must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected Vitro toast missing finding, got: $msg", msg.contains("Vitro's toast didn't show"))
        }
    }

    @Test
    fun missingToastOnBothSidesFailsReport() {
        try {
            runReport(dropWebToast = true, dropVitroToast = true)
            fail("neither side showing the toast must fail DeviceParityReportTest.report()")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected neither side showed the toast error, got: $msg", msg.contains("neither side showed the toast"))
        }
    }

    @Test
    fun oneSidedToastStillFailsAsErrorEvenWithKnownInkEntry() {
        val knownWithInk = """{"narrow/toast-action-dark": {"ink": "#2337"}}"""
        try {
            runReport(
                caseId = "toast-action-dark",
                viewport = "narrow",
                dropVitroToast = true,
                knownJson = knownWithInk,
            )
            fail("one-sided missing Vitro toast must fail as error even when device-known.json names an ink issue")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected Vitro toast missing error, got: $msg", msg.contains("Vitro's toast didn't show"))
        }
        try {
            runReport(
                caseId = "toast-action-dark",
                viewport = "narrow",
                dropWebToast = true,
                knownJson = knownWithInk,
            )
            fail("one-sided missing web toast must fail as error even when device-known.json names an ink issue")
        } catch (e: AssertionError) {
            val msg = e.message.orEmpty()
            assertTrue("expected HA toast missing error, got: $msg", msg.contains("HA's toast didn't show"))
        }
    }

    private fun failure(run: () -> Unit) = assertThrows(AssertionError::class.java) { run() }.message.orEmpty()

    /** A pop-up opened over the view (`popup`, #3362) is the screen's one slot, judged as a toast is. */
    @Test
    fun aPopUpScreenIsJudgedAsItsOneSlot() {
        runReport(overlay = "popup")
        val shifted = failure { runReport(overlay = "popup", vitroShiftY = 12) }
        assertTrue(shifted, "chrome pos" in shifted && "popup" in shifted)
        assertTrue("region color" in failure { runReport(overlay = "popup", vitroRecolor = true) })
        assertTrue("HA shows a pop-up and Vitro's pop-up didn't show" in failure { runReport(overlay = "popup", dropVitroToast = true) })
        assertTrue("Vitro shows a pop-up where HA's pop-up didn't show" in failure { runReport(overlay = "popup", dropWebToast = true) })
        assertTrue("neither side showed the pop-up" in failure { runReport(overlay = "popup", dropWebToast = true, dropVitroToast = true) })
    }

    /** With no pop-up open, a pop-up screen's dump has no slot, and never the cards of the view under it. */
    @Test
    fun aPopUpDumpHoldsNothingOfTheViewUnderIt() {
        val (host, _) = layoutVitro()
        val dump = VitroDump.dump(host, density = 1f, popup = true)
        assertEquals(0, dump.getJSONArray("slots").length())
        assertEquals(0, dump.getJSONArray("texts").length())
    }
}
