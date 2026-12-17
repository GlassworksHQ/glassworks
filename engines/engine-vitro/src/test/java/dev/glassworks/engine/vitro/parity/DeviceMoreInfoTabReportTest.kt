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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * End-to-end verification of `more_info_tab: "history"` reporting through [DeviceParityReportTest.report] (#2226):
 * - Matching switched History/Activity dialog screens pass (`match`).
 * - Two unswitched Controls sheets (missing `tab: "history"` on one or both sides) must fail as `"couldn't be compared"`,
 *   never silently match.
 * - Missing slots on one or both sides fail loudly naming the history tab.
 * - Shifted header or recoloured region fails the chrome gate as usual.
 * Isolated from the repo's live `device-known.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceMoreInfoTabReportTest {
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
        caseId: String = "more-info-light-history-tab-dark",
        webTab: String? = "history",
        vitroTab: String? = "history",
        dropWebSlot: Boolean = false,
        dropVitroSlot: Boolean = false,
        dropWebChart: Boolean = false,
        dropVitroChart: Boolean = false,
        webHistoryEmpty: Boolean = false,
        vitroHistoryEmpty: Boolean = false,
        webReady: Boolean = true,
        vitroReady: Boolean = true,
        webDialogError: String? = null,
        vitroDialogError: String? = null,
        handoff: Boolean = false,
        vitroHeaderShiftY: Int = 0,
        knownJson: String? = null,
        webMode: String = "dialog",
        vitroMode: String = "dialog",
        webMounts: JSONArray? = null,
        vitroMounts: JSONArray? = null,
        webVideos: JSONArray? = null,
        vitroVideos: JSONArray? = null,
    ): JSONObject {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply {
            writeText(knownJson ?: JSONObject().put("_comment", "synthetic more-info-tab test known list").toString(1))
        }
        val bDir = File(dir, "b000").apply { mkdirs() }
        val d = 1.5
        val cssW = 1080
        val cssH = 720
        val w = (cssW * d).toInt()
        val h = (cssH * d).toInt()
        val bg = 0xff111111.toInt()
        val surface = 0xff1c1c1c.toInt()
        val headerBar = 0xff222222.toInt()

        val sxCss = 250.0; val syCss = 40.0; val swCss = 580.0; val shCss = 520.0
        val sx = (sxCss * d).toInt(); val sy = (syCss * d).toInt(); val sw = (swCss * d).toInt(); val sh = (shCss * d).toInt()
        val hh = (68 * d).toInt()

        val webPx = IntArray(w * h) { bg }
        paintRect(webPx, w, h, sx, sy, sw, sh, surface)
        paintRect(webPx, w, h, sx, sy, sw, hh, headerBar)
        val vitPx = IntArray(w * h) { bg }
        paintRect(vitPx, w, h, sx, sy, sw, sh, surface)
        paintRect(vitPx, w, h, sx, sy + vitroHeaderShiftY, sw, hh, headerBar)

        savePng(File(bDir, "web.png"), w, h, webPx)
        savePng(File(bDir, "vitro.png"), w, h, vitPx)

        val batch = JSONObject()
            .put("id", "b000")
            .put("cases", JSONArray().put(caseId))
            .put("more_info", "light.kitchen_ceiling")
            .apply { if (handoff) put("more_info_handoff", true) else put("more_info_tab", "history") }
            .put("canvas", JSONObject().put("width", cssW).put("height", cssH).put("density", d))
        File(bDir, "batch.json").writeText(batch.toString())

        val webSlots = JSONArray()
        val webRegs = JSONArray()
        if (!dropWebSlot) {
            webSlots.put(JSONObject().put("x", sxCss).put("y", syCss).put("w", swCss).put("h", shCss)
                .put("type", "ha-more-info-dialog").put("mode", webMode).put("section", -1)
                .apply {
                    if (webTab != null) put("tab", webTab)
                    if (webHistoryEmpty) put("historyEmpty", true)
                })
            webRegs.put(JSONObject().put("name", "header").put("box", JSONObject().put("x", sxCss).put("y", syCss).put("w", swCss).put("h", 68.0)).put("color", false))
        }
        val vitSlots = JSONArray()
        val vitRegs = JSONArray()
        if (!dropVitroSlot) {
            vitSlots.put(JSONObject().put("x", sx).put("y", sy).put("w", sw).put("h", sh)
                .put("type", "MoreInfoSheet").put("mode", vitroMode).put("section", -1)
                .apply {
                    if (vitroTab != null) put("tab", vitroTab)
                    if (vitroHistoryEmpty) put("historyEmpty", true)
                })
            vitRegs.put(JSONObject().put("name", "header").put("box", JSONObject().put("x", sx).put("y", sy + vitroHeaderShiftY).put("w", sw).put("h", hh)).put("color", false))
        }

        val webCharts = JSONArray().apply {
            if (!dropWebSlot && !dropWebChart) {
                put(JSONObject().put("section", -1).put("x", sxCss + 24).put("y", syCss + 120).put("w", 532.0).put("h", 60.0).put("bw", 798).put("bh", 90))
            }
        }
        val vitCharts = JSONArray().apply {
            if (!dropVitroSlot && !dropVitroChart) {
                put(JSONObject().put("section", -1).put("x", sx + 36).put("y", sy + 180).put("w", 798).put("h", 90))
            }
        }
        val webJson = JSONObject()
            .put("batch", "b000").put("engine", "web").put("ready", webReady).put("stable", true).put("ms", 100)
            .apply { webDialogError?.let { put("dialogError", it) } }
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("dpr", d).put("viewX", 0).put("viewY", 0).put("innerWidth", cssW).put("innerHeight", cssH)
                .put("slots", webSlots).put("texts", JSONArray()).put("regions", webRegs).put("charts", webCharts)
                .apply { webMounts?.let { put("dialogMounts", it) }; webVideos?.let { put("videos", it) } })
        val vitJson = JSONObject()
            .put("batch", "b000").put("engine", "vitro").put("ready", vitroReady).put("stable", true).put("framed", true).put("ms", 100)
            .apply { vitroDialogError?.let { put("dialogError", it) } }
            .put("screen", JSONObject().put("w", w).put("h", h).put("density", d))
            .put("dump", JSONObject()
                .put("native", true)
                .put("slots", vitSlots).put("texts", JSONArray()).put("regions", vitRegs).put("charts", vitCharts)
                .apply { vitroMounts?.let { put("dialogMounts", it) }; vitroVideos?.let { put("videos", it) } })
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
            assertEquals("dialog/$caseId", "${card.getString("width")}/${card.getString("case")}")
            assertEquals("match", card.getString("verdict"))
            return card
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    private fun assertReportFails(why: String, block: () -> Unit): String {
        val err = runCatching(block).exceptionOrNull()
        assertTrue(why, err is AssertionError)
        return err!!.message.orEmpty()
    }

    @Test
    fun matchingHistoryTabDialogPassesReport() {
        runReport()
    }

    @Test
    fun unswitchedControlsOnBothSidesFailsReport() {
        val msg = assertReportFails("two identical unswitched Controls dialogs must never pass a more_info_tab=history case") {
            runReport(webTab = null, vitroTab = null)
        }
        assertTrue("expected history tab error naming web and Vitro, got: $msg",
            msg.contains("More Info history tab didn't open on web and Vitro"))
    }

    @Test
    fun unswitchedControlsInVitroFailsReport() {
        val msg = assertReportFails("Vitro staying on Controls must fail a more_info_tab=history case") {
            runReport(webTab = "history", vitroTab = null)
        }
        assertTrue("expected history tab error naming Vitro, got: $msg",
            msg.contains("More Info history tab didn't open on Vitro"))
    }

    @Test
    fun missingHistoryTabSlotOnBothSidesFailsReport() {
        val msg = assertReportFails("neither side opening the history tab must fail the report") {
            runReport(dropWebSlot = true, dropVitroSlot = true)
        }
        assertTrue("expected neither side opened the More Info history tab, got: $msg",
            msg.contains("neither side opened the More Info history tab"))
    }

    @Test
    fun shiftedHistoryTabHeaderFailsReport() {
        val msg = assertReportFails("shifted header on history tab must fail chrome-pos") {
            runReport(vitroHeaderShiftY = 9)
        }
        assertTrue("expected chrome pos header failure, got: $msg", msg.contains("chrome pos") && msg.contains("header"))
    }

    @Test
    fun webSwitchMissFailsAsErrorEvenWithKnownEntry() {
        val knownWithHeader = """{"dialog/more-info-light-history-tab-dark": {"region": "#2338", "shape": "#2338"}}"""
        // Dropping the web History switch (one-sided slot) must be an error, never excused by device-known.json.
        val switchMsg = assertReportFails("web switch miss must fail as an error even with a seeded known entry") {
            runReport(dropWebSlot = true, knownJson = knownWithHeader)
        }
        assertTrue("expected web history tab missing error, got: $switchMsg", switchMsg.contains("HA's didn't open"))
    }

    @Test
    fun unloadedWebHistoryChartFailsAsErrorEvenWithKnownEntry() {
        val knownWithHeader = """{"dialog/more-info-light-history-tab-dark": {"region": "#2338", "shape": "#2338"}}"""
        val webChartMsg = assertReportFails("unloaded web history chart must fail as an error") {
            runReport(dropWebChart = true, knownJson = knownWithHeader)
        }
        assertTrue("expected web history chart error, got: $webChartMsg", webChartMsg.contains("chart") && webChartMsg.contains("web"))
    }

    @Test
    fun unloadedVitroHistoryChartFailsAsErrorEvenWithKnownEntry() {
        val knownWithHeader = """{"dialog/more-info-light-history-tab-dark": {"region": "#2338", "shape": "#2338"}}"""
        val vitroChartMsg = assertReportFails("unloaded Vitro history chart must fail as an error") {
            runReport(dropVitroChart = true, knownJson = knownWithHeader)
        }
        assertTrue("expected Vitro history chart error, got: $vitroChartMsg", vitroChartMsg.contains("chart") && vitroChartMsg.contains("Vitro"))
    }

    @Test
    fun dialogErrorIsReportedBeforeGenericReadinessFailure() {
        val webErr = assertReportFails("missing web dialog must fail with specific dialogError") {
            runReport(dropWebSlot = true, webReady = false, webDialogError = "HA's More Info dialog never opened")
        }
        assertTrue("expected specific missing-dialog error, got: $webErr", webErr.contains("HA's More Info dialog never opened"))
        assertTrue("must not hide specific cause behind generic readiness failure: $webErr", !webErr.contains("never became ready"))

        val vitroErr = assertReportFails("failed Vitro switch must fail with specific dialogError") {
            runReport(dropVitroSlot = true, vitroReady = false, vitroDialogError = "Vitro couldn't switch to the History tab")
        }
        assertTrue("expected specific switch error, got: $vitroErr", vitroErr.contains("Vitro couldn't switch to the History tab"))
        assertTrue("must not hide specific cause behind generic readiness failure: $vitroErr", !vitroErr.contains("never became ready"))
    }

    @Test
    fun missingHandoffReportsTheSpecificCauseBeforeTheReadinessFailure() {
        for (reason in listOf("Vitro didn't hand More Info to Home Assistant",
            "Home Assistant's More Info dialog never appeared in the hand-off")) {
            val error = assertReportFails(reason) {
                runReport(handoff = true, webTab = null, dropVitroSlot = true, vitroReady = false, vitroDialogError = reason)
            }
            assertTrue(error, reason in error)
            assertTrue(error, "never became ready" !in error)
        }
    }

    @Test
    fun settledEmptyHistoryPassesWithoutChartCanvas() {
        runReport(dropWebChart = true, dropVitroChart = true, webHistoryEmpty = true, vitroHistoryEmpty = true)
    }
    private fun mount(at: Int, w: Int, h: Int, sheetQuery: Boolean, mode: String) =
        JSONObject().put("at", at).put("w", w).put("h", h).put("sheetQuery", sheetQuery).put("mode", mode)

    private fun notes(card: JSONObject) = card.getJSONArray("notes").let { a -> (0 until a.length()).map(a::getString) }

    /**
     * #2884: CI's hand-off once drew HA's More Info as a bottom-sheet on the dialog canvas where the web drew a dialog.
     * When the sides' modes differ, the row says what each page's dialog saw as it connected (the parity extension's
     * `dialogMounts`). A note only: the verdict is the gates' (runReport asserts `match` on these identical pixels).
     */
    @Test
    fun aModeMismatchPrintsEachSidesDialogConnectsAndLeavesTheVerdictAsItIs() {
        val card = runReport(
            handoff = true, vitroMode = "bottom-sheet",
            webMounts = JSONArray().put(mount(5737, 1080, 5400, false, "dialog")),
            vitroMounts = JSONArray().put(mount(312, 1080, 400, true, "bottom-sheet")).put(mount(4100, 1080, 5400, false, "bottom-sheet")),
        )
        assertEquals(
            listOf(
                "More Info's mode differs (diagnostic only): the web's dialog, Vitro's bottom-sheet. ha-more-info-dialog " +
                    "connects (ms after navigation, CSS window, HA's bottom-sheet query, mode): web 5737 ms 1080x5400 " +
                    "query no dialog; Vitro 312 ms 1080x400 query yes bottom-sheet, 4100 ms 1080x5400 query no bottom-sheet",
            ),
            notes(card).filter { it.startsWith("More Info's mode") },
        )
    }

    @Test
    fun aModeMismatchWithNoConnectNotedSaysSo() {
        val card = runReport(handoff = true, webMode = "bottom-sheet", webMounts = JSONArray())
        assertEquals(
            listOf(
                "More Info's mode differs (diagnostic only): the web's bottom-sheet, Vitro's dialog. ha-more-info-dialog " +
                    "connects (ms after navigation, CSS window, HA's bottom-sheet query, mode): web none noted; Vitro none noted",
            ),
            notes(card).filter { it.startsWith("More Info's mode") },
        )
    }

    @Test
    fun theSameModeOnBothSidesPrintsNoConnects() {
        val card = runReport(
            handoff = true,
            webMounts = JSONArray().put(mount(5737, 1080, 5400, false, "dialog")),
            vitroMounts = JSONArray().put(mount(559, 1080, 5400, false, "dialog")),
        )
        assertEquals(emptyList<String>(), notes(card).filter { it.startsWith("More Info's mode") })
    }
    private fun video(paused: Boolean, held: Boolean, refused: Boolean = false, controls: Boolean = true, readyState: Int = 4) =
        JSONObject().put("player", "ha-hls-player").put("paused", paused).put("readyState", readyState)
            .put("controls", controls).put("held", held).put("refused", refused)

    /** [video] with the probe's note of GeckoView's no-controls play button (#2884): refused plays, and when. */
    private fun noted(playButton: Boolean, blocks: Int, blockedAt: Long?, playAt: Long?) =
        video(paused = true, held = true, controls = false).put("playButton", playButton).put("blocks", blocks)
            .put("blockedAt", blockedAt ?: JSONObject.NULL).put("playAt", playAt ?: JSONObject.NULL)

    /**
     * #2884, b235 on #2921's run: each side's camera video paused by the capture with no controls, yet only the hand-off
     * drew GeckoView's play button. Its no-controls widget shows the button on a refused play and hides it on the next
     * play: the probe's `playButton` says which, and sides whose buttons differ print each side's refusals.
     */
    @Test
    fun videosThatDifferOnlyInThePlayButtonPrintEachSidesRefusals() {
        val card = runReport(
            handoff = true,
            webVideos = JSONArray().put(noted(playButton = false, blocks = 0, blockedAt = null, playAt = 5100)),
            vitroVideos = JSONArray().put(noted(playButton = true, blocks = 1, blockedAt = 3901, playAt = 3800)),
        )
        assertEquals(
            listOf(
                "A camera video differs at capture (diagnostic only; player, paused, readyState, controls, held by the probe, " +
                    "play refused): web ha-hls-player paused 4 no controls held not refused, no play button (0 plays refused, " +
                    "the last at - ms; the last play at 5100 ms); Vitro ha-hls-player paused 4 no controls held not refused, " +
                    "GeckoView's play button (1 play refused, the last at 3901 ms; the last play at 3800 ms)",
            ),
            notes(card).filter { it.startsWith("A camera video") },
        )
    }

    @Test
    fun theSamePlayButtonOnBothSidesPrintsNothing() {
        val card = runReport(
            handoff = true,
            webVideos = JSONArray().put(noted(playButton = true, blocks = 2, blockedAt = 6000, playAt = 5100)),
            vitroVideos = JSONArray().put(noted(playButton = true, blocks = 1, blockedAt = 3901, playAt = null)),
        )
        assertEquals(emptyList<String>(), notes(card).filter { it.startsWith("A camera video") })
    }

    /**
     * #2884: GeckoView's play button over a paused camera video showed on one side of b235 and not the other. When the
     * sides' videos differ in what draws (paused, controls), the row says each side's state at capture. A note only:
     * runReport asserts `match` on these identical pixels.
     */
    @Test
    fun videosThatDifferAtCapturePrintEachSidesState() {
        val card = runReport(
            handoff = true,
            webVideos = JSONArray().put(video(paused = false, held = false)),
            vitroVideos = JSONArray().put(video(paused = true, held = false, refused = true)).put(video(paused = true, held = true, controls = false, readyState = 2)),
        )
        assertEquals(
            listOf(
                "A camera video differs at capture (diagnostic only; player, paused, readyState, controls, held by the probe, " +
                    "play refused): web ha-hls-player playing 4 controls not held not refused; Vitro ha-hls-player paused 4 " +
                    "controls not held refused, ha-hls-player paused 2 no controls held not refused",
            ),
            notes(card).filter { it.startsWith("A camera video") },
        )
    }

    @Test
    fun videosThatDrawTheSameOnBothSidesPrintNothing() {
        // Held on one side and paused by the page on the other: both paused with controls, so both draw GeckoView's button.
        val card = runReport(
            handoff = true,
            webVideos = JSONArray().put(video(paused = true, held = true)),
            vitroVideos = JSONArray().put(video(paused = true, held = false)),
        )
        assertEquals(emptyList<String>(), notes(card).filter { it.startsWith("A camera video") })
    }
    @Test
    fun aVitroSheetWithNoVideoListPrintsNothing() {
        // Vitro's own More Info sheet draws its camera natively: its dump has no `videos`, so there's nothing to set beside HA's.
        val card = runReport(webVideos = JSONArray().put(video(paused = false, held = false)))
        assertEquals(emptyList<String>(), notes(card).filter { it.startsWith("A camera video") })
    }
    @Test
    fun videosThatDifferOnlyInTheirControlsPrintEachSidesState() {
        // Both paused: the one with controls draws GeckoView's play button, the other doesn't.
        val card = runReport(
            handoff = true,
            webVideos = JSONArray().put(video(paused = true, held = true, controls = false)),
            vitroVideos = JSONArray().put(video(paused = true, held = false)),
        )
        assertEquals(
            listOf(
                "A camera video differs at capture (diagnostic only; player, paused, readyState, controls, held by the probe, " +
                    "play refused): web ha-hls-player paused 4 no controls held not refused; Vitro ha-hls-player paused 4 " +
                    "controls not held not refused",
            ),
            notes(card).filter { it.startsWith("A camera video") },
        )
    }
}
