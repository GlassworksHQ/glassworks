/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.ScreenReadiness.ready
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** HA's dark dialog surface around the stream's box (#1c1c1c). */
private val DIALOG = 0xFF1C1C1C.toInt()

/** When the device parity run captures a screen (DeviceParityRun's rule), on made-up polls. */
class ScreenReadinessTest {
    @Test
    fun aPictureCanRegisterAtTheFirstLayoutAfterTheBuild() {
        var requests = 0
        var frames = 0
        fun ready(built: Boolean) = ScreenReadiness.picturesReady(built, 1_960, 60_000, { requests }) {
            if (++frames == 1) requests = 11
            true
        }
        assertFalse("zero before layout, eleven after it", ready(true))
        assertEquals(1, frames)
        assertFalse("still decoding", ready(true))
        assertEquals("no frame needed while busy", 1, frames)
        requests = 0
        assertFalse("the slots can precede the end of the build", ready(false))
        assertEquals(1, frames)
        assertTrue("a single quiet frame is enough", ready(true))
        assertEquals(2, frames)
    }

    @Test
    fun picturesNeedAFrameOnlyWithinTheExistingWaitBudget() {
        assertFalse(ScreenReadiness.picturesReady(true, 1_000, 60_000, { 0 }) { false })
        assertTrue(ScreenReadiness.picturesReady(true, 1_000, 60_000, { 0 }) { true })
        assertTrue(ScreenReadiness.picturesReady(true, 30_000, 60_000, { 1 }) { error("no time for another frame") })
    }

    @Test
    fun theCodeInputMustHaveFocusBeforeAndAfterTheScreenshot() {
        val pending = JSONObject().put("codeFocusPending", true)
        val focused = JSONObject().put("codeFocusPending", false)
        assertTrue(ScreenReadiness.codeFocusPending(pending, focused))
        assertTrue(ScreenReadiness.codeFocusPending(focused, pending))
        assertFalse(ScreenReadiness.codeFocusPending(focused, focused))
        assertFalse(ScreenReadiness.codeFocusPending(null, JSONObject()))
    }

    @Test
    fun statisticsTicksCanMoveWithoutChangingTheSlotOrGrid() {
        // #1333, b551 section 0. Compare the two snapshots without prescribing either position.
        fun sample(x: Double, grid: Double = 25.48828125) = JSONObject("""
            {"slots":[{"x":45,"y":36,"w":1008,"h":583}],
             "charts":[{"section":0,"axis":{"gridLeftCss":$grid,"tickXCss":[$x,$x,$x,$x,$x,$x]}}]}
        """)
        fun changed(before: JSONObject, after: JSONObject): Boolean {
            ScreenReadiness.recordAxisChange(before, after)
            return after.optBoolean("statisticsAxisChanged")
        }
        val nightly = sample(17.48828125)
        val shifted = sample(25.48828125)
        assertTrue("tick positions changed", changed(nightly, sample(25.48828125)))
        assertTrue("the grid moved", changed(nightly, sample(17.48828125, grid = 26.0)))
        assertFalse(changed(nightly, sample(17.48828125)))
        assertFalse(changed(shifted, sample(25.48828125)))
        assertFalse(changed(JSONObject(), JSONObject()))
    }

    @Test
    fun aCameraWithNoDecodedFrameNeverSettlesOnTheSpinnerOrLateSlotFallback() {
        for (elapsed in listOf(15_500L, 45_000L, 60_000L)) {
            assertTrue(ScreenReadiness.dialogStillPending(true, 0, null, elapsed, 60_000, cameraPending = true))
            assertFalse(ScreenReadiness.dialogStillPending(true, 0, null, elapsed, 60_000, cameraPending = false))
        }
    }

    @Test
    fun aCameraTimeoutNamesTheConditionOnThePendingSideOfTheScreenshot() {
        val ready = JSONObject().put("cameraPending", false)
        val poster = JSONObject().put("cameraPending", true).put("cameraWait", "waiting for a presented frame")
        val controls = JSONObject().put("cameraPending", true).put("cameraWait", "controls still visible")
        assertEquals("waiting for a presented frame", ScreenReadiness.cameraWait(poster, ready))
        assertEquals("controls still visible", ScreenReadiness.cameraWait(poster, controls))
        assertEquals("controls still visible", ScreenReadiness.cameraWait(null, controls))
        assertTrue(ScreenReadiness.cameraWait(ready, ready).contains("never painted"))
    }

    @Test
    fun aStreamRestartEitherSideOfTheScreenshotMakesTheCapturePending() {
        val ready = JSONObject().put("cameraPending", false)
        val waiting = JSONObject().put("cameraPending", true)
        assertTrue(ScreenReadiness.cameraPending(waiting, ready))
        assertTrue(ScreenReadiness.cameraPending(ready, waiting))
        assertFalse(ScreenReadiness.cameraPending(ready, ready))
        assertFalse(ScreenReadiness.cameraPending(JSONObject(), JSONObject()))
    }

    /**
     * A screenshot, [w] x [h] of HA's dialog surface, with [paint] drawing the stream's box: what
     * [ScreenReadiness.streamPending] reads (x, y, w, h -> that rect's pixels, row by row).
     */
    private class Shot(val w: Int, val h: Int, box: IntArray, paint: (Int, Int) -> Int) {
        val px = IntArray(w * h) { DIALOG }.also { a ->
            for (y in box[1] until box[1] + box[3]) for (x in box[0] until box[0] + box[2]) {
                if (x in 0 until w && y in 0 until h) a[y * w + x] = paint(x - box[0], y - box[1])
            }
        }
        val read: (Int, Int, Int, Int) -> IntArray = { x, y, rw, rh -> IntArray(rw * rh) { i -> px[(y + i / rw) * w + x + i % rw] } }
    }

    /** The web probe's dump of the CI miss (run 49950614251, narrow/more-info-camera-still): frame decoded, box in CSS px. */
    private fun decoded(box: String = """{"x":0,"y":116,"w":720,"h":405}""") =
        JSONObject("""{"cameraPending":false,"dpr":1.5,"viewX":0,"viewY":0,"cameraBox":$box}""")

    @Test
    fun aDecodedFrameGeckoViewNeverPaintedKeepsTheCapturePending() {
        // CI's web.png: the dialog's header, then the stream's box one solid black fill, then the dialog's surface.
        val box = intArrayOf(0, 174, 1080, 608)
        val black = Shot(1080, 1920, box) { _, _ -> 0xFF000000.toInt() }
        assertTrue(
            "decoded in the DOM, black on the screen",
            ScreenReadiness.streamPending(decoded(), decoded(), cssPage = true, width = black.w, height = black.h, pixels = black.read),
        )
        // The fixture's still drawn there (a dusk sky over a driveway: no two rows alike): the capture shows the stream.
        val still = Shot(1080, 1920, box) { x, y -> 0xFF000000.toInt() or ((40 + y / 6) shl 16) or ((50 + y / 8) shl 8) or (90 + x / 20) }
        assertFalse(ScreenReadiness.streamPending(decoded(), decoded(), cssPage = true, width = still.w, height = still.h, pixels = still.read))
        // Not decoded either side of the screenshot: pending whatever the screen shows, as before.
        val waiting = JSONObject().put("cameraPending", true)
        assertTrue(ScreenReadiness.streamPending(waiting, decoded(), cssPage = true, width = still.w, height = still.h, pixels = still.read))
        // METIS's emulator at 10893a3, narrow and compact: decoded, and the image laid out at no size inside the
        // dialog's black box. Nothing of the frame is on the screen, whatever the pixels there are.
        val unlaid = decoded("""{"x":0,"y":116,"w":0,"h":0}""")
        assertTrue(
            "decoded, laid out at no size",
            ScreenReadiness.streamPending(unlaid, unlaid, cssPage = true, width = still.w, height = still.h, pixels = still.read),
        )
        // No stream on the page (no box): the pixels aren't judged.
        val none = JSONObject().put("cameraPending", false)
        assertFalse(ScreenReadiness.streamPending(none, none, cssPage = true, width = black.w, height = black.h, pixels = black.read))
    }

    @Test
    fun theStreamsBoxIsPlacedOnTheScreenAsTheSlotsAre() {
        // The web probe's CSS px, at the page view's place on the screen, by its device pixel ratio.
        val web = decoded().put("viewX", 10).put("viewY", 48)
        assertEquals(listOf(10, 222, 1080, 608), ScreenReadiness.streamBox(web, cssPage = true)?.toList())
        // Vitro's hand-off tab: HandoffProbe.toScreenPixels already made it screen px.
        assertEquals(listOf(0, 116, 720, 405), ScreenReadiness.streamBox(decoded(), cssPage = false)?.toList())
        assertEquals(null, ScreenReadiness.streamBox(JSONObject(), cssPage = true))
        assertEquals(null, ScreenReadiness.streamBox(null, cssPage = true))
    }

    @Test
    fun onlyOneFlatFillIsUnpaintedNotADarkFrame() {
        val box = intArrayOf(100, 200, 640, 360)
        fun unpainted(paint: (Int, Int) -> Int) = Shot(1080, 1920, box, paint).let { ScreenReadiness.streamUnpainted(it.w, it.h, box, it.read) }
        // One fill of any color: what an unpainted box shows is whatever is under it.
        assertTrue(unpainted { _, _ -> 0xFF000000.toInt() })
        assertTrue(unpainted { _, _ -> DIALOG })
        // Within the tolerance of one fill (compression noise of a flat color) is still one fill.
        assertTrue(unpainted { x, y -> 0xFF000000.toInt() or (((x + y) % 3) shl 8) })
        // A dark frame with anything in it (a lamp, a gradient, a lit window) is a frame.
        assertFalse(unpainted { x, y -> if (x in 300..320 && y in 40..60) 0xFF505040.toInt() else 0xFF060606.toInt() })
        assertFalse(unpainted { _, y -> 0xFF000000.toInt() or (y / 8 * 0x010101) })
        // The box's own edge (antialiased against the dialog) isn't judged: 2 px in.
        assertTrue(unpainted { x, y -> if (x < 2 || y < 2 || x >= 638 || y >= 358) 0xFF808080.toInt() else 0xFF000000.toInt() })
        // Laid out at no size: nothing of the frame is drawn anywhere, so it is unpainted.
        assertTrue(ScreenReadiness.streamUnpainted(1080, 1920, intArrayOf(0, 174, 0, 0)) { _, _, _, _ -> error("nothing to read") })
        assertTrue(ScreenReadiness.streamUnpainted(1080, 1920, intArrayOf(0, 174, 1080, 0)) { _, _, _, _ -> error("nothing to read") })
        // Off the screen, or too small to tell: not judged.
        val off = intArrayOf(0, 1925, 1080, 608)
        Shot(1080, 1920, off) { _, _ -> 0xFF000000.toInt() }.let { assertFalse(ScreenReadiness.streamUnpainted(it.w, it.h, off, it.read)) }
        val tiny = intArrayOf(10, 10, 6, 6)
        Shot(1080, 1920, tiny) { _, _ -> 0xFF000000.toInt() }.let { assertFalse(ScreenReadiness.streamUnpainted(it.w, it.h, tiny, it.read)) }
        assertFalse(ScreenReadiness.streamUnpainted(1080, 1920, null) { _, _, _, _ -> error("no box, no read") })
    }

    @Test
    fun aScreenWithItsSlotsIsReadyAtOnce() {
        assertTrue(ready(slots = 3, expect = 3, waitedMs = 500, loaded = false, otherSlots = null))
        assertFalse(ready(slots = 2, expect = 3, waitedMs = 5_000, loaded = true, otherSlots = null))
        // Short of the count, whatever there is after 15 s: a card one side doesn't draw is a finding.
        assertTrue(ready(slots = 2, expect = 3, waitedMs = 15_500, loaded = true, otherSlots = null))
        // A whole view's case has no count: after 15 s.
        assertFalse(ready(slots = 5, expect = -1, waitedMs = 10_000, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 5, expect = -1, waitedMs = 15_500, loaded = false, otherSlots = null))
        // Unless something knows how many: exactly that many, on a page that has loaded, held for two seconds.
        assertTrue(ScreenReadiness.allThere(slots = 5, known = 5, heldMs = 2_000, loaded = true))
        assertFalse(ScreenReadiness.allThere(slots = 5, known = 5, heldMs = 1_500, loaded = true))
        assertFalse(ScreenReadiness.allThere(slots = 5, known = 5, heldMs = 9_000, loaded = false))
        // A reference out of date, either way, or none.
        assertFalse(ScreenReadiness.allThere(slots = 6, known = 5, heldMs = 9_000, loaded = true))
        assertFalse(ScreenReadiness.allThere(slots = 4, known = 5, heldMs = 9_000, loaded = true))
        assertFalse(ScreenReadiness.allThere(slots = 0, known = 0, heldMs = 9_000, loaded = true))
    }

    @Test
    fun aLoadingPageWithNoSlotsIsNeverReady() {
        // The reported case: HA answers probes but hasn't made a slot yet. Before, 15 s was enough to capture it empty.
        for (waited in listOf(500L, 15_500L, 59_500L)) {
            assertFalse(ready(slots = 0, expect = 3, waitedMs = waited, loaded = false, otherSlots = null))
            assertFalse(ready(slots = 0, expect = -1, waitedMs = waited, loaded = false, otherSlots = null))
            // Vitro's side after a web capture with slots: still not.
            assertFalse(ready(slots = 0, expect = 3, waitedMs = waited, loaded = false, otherSlots = 3))
        }
    }

    @Test
    fun noSlotsIsReadyOnceLoadedOrWhenTheOtherSideIsEmptyToo() {
        // Loaded with no card shown: a finding, after the 15 s a view gets to lay its cards out.
        assertFalse(ready(slots = 0, expect = 3, waitedMs = 10_000, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 3, waitedMs = 15_500, loaded = true, otherSlots = null))
        // The web's capture was empty too: the same screen on both sides.
        assertTrue(ready(slots = 0, expect = 3, waitedMs = 15_500, loaded = false, otherSlots = 0))
        assertTrue(ready(slots = 0, expect = -1, waitedMs = 15_500, loaded = false, otherSlots = 0))
    }

    @Test
    fun aBatchHaDrawsNothingForIsReadyOnceLoadedOrAfterFiveSeconds() {
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 500, loaded = true, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 500, loaded = false, otherSlots = 0))
        assertFalse(ready(slots = 0, expect = 0, waitedMs = 500, loaded = false, otherSlots = null))
        assertTrue(ready(slots = 0, expect = 0, waitedMs = 5_500, loaded = false, otherSlots = null))
        // A slot there anyway: ready, and the report says the web draws a card HA's reference doesn't.
        assertTrue(ready(slots = 1, expect = 0, waitedMs = 500, loaded = false, otherSlots = null))
    }

    @Test
    fun aLoadingHistoryTabHoldsReadinessPastLateAndHalfBudget() {
        // Without dialogPending >= 1, a loaded dashboard with 0 dialog slots would pass ScreenReadiness.ready at 15.5 s
        // and capture the still-loading History dialog prematurely (#2226).
        assertTrue(ready(slots = 0, expect = 1, waitedMs = 15_500, loaded = true, otherSlots = null))
        assertTrue(
            "History tab with dialogPending=1 must hold past LATE_MS (15 s)",
            ScreenReadiness.dialogStillPending(dialogOpen = true, dialogPending = 1, moreInfoTab = "history", waitedMs = 15_500, timeoutMs = 60_000),
        )
        assertTrue(
            "History tab with dialogPending=1 must also hold past half-budget (30 s) so a never-loading chart times out",
            ScreenReadiness.dialogStillPending(dialogOpen = true, dialogPending = 1, moreInfoTab = "history", waitedMs = 45_000, timeoutMs = 60_000),
        )
        // Once the chart renders at 20 s, dialogPending drops to 0 and readiness completes.
        assertFalse(ScreenReadiness.dialogStillPending(dialogOpen = true, dialogPending = 0, moreInfoTab = "history", waitedMs = 20_000, timeoutMs = 60_000))
        assertTrue(ready(slots = 1, expect = 1, waitedMs = 20_000, loaded = true, otherSlots = null))
        // A regular More Info dialog (no moreInfoTab) still yields at half the budget.
        assertTrue(ScreenReadiness.dialogStillPending(dialogOpen = true, dialogPending = 1, moreInfoTab = null, waitedMs = 15_500, timeoutMs = 60_000))
        assertFalse(ScreenReadiness.dialogStillPending(dialogOpen = true, dialogPending = 1, moreInfoTab = null, waitedMs = 35_000, timeoutMs = 60_000))
    }

    @Test
    fun missingDialogOrFailedSwitchAbortsEarlyInsteadOfBurningBudget() {
        // Regular More Info dialogs (moreInfoTab == null) NEVER take the abort path.
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = null, slots = 0, dialogPresent = false, dialogPending = 0, dialogOpenElapsedMs = 45_000, dialogSwitchExhausted = true),
        )
        // Missing dialog stays waiting past 10 s and 29 s from hass-more-info, aborting only at >= 30 s (DIALOG_MISSING_MS).
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = false, dialogPending = 0, dialogOpenElapsedMs = 10_000, dialogSwitchExhausted = false),
        )
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = false, dialogPending = 0, dialogOpenElapsedMs = 29_999, dialogSwitchExhausted = false),
        )
        assertEquals(
            "HA's More Info dialog never opened",
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = false, dialogPending = 0, dialogOpenElapsedMs = 30_000, dialogSwitchExhausted = false),
        )
        // Cold emulator: dialog ready at 7 s, first History click didn't stick, retry due at 12 s -> dialogPending = 1,
        // dialogSwitchExhausted = false -> MUST NOT abort at 10 s or 12 s.
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = true, dialogPending = 1, dialogOpenElapsedMs = 10_000, dialogSwitchExhausted = false),
        )
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = true, dialogPending = 0, dialogOpenElapsedMs = 12_000, dialogSwitchExhausted = false),
        )
        // Once History switch retries are exhausted (dialogPending = 0, dialogSwitchExhausted = true): abort immediately.
        assertEquals(
            "HA couldn't switch to the History tab",
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = true, dialogPending = 0, dialogOpenElapsedMs = 22_000, dialogSwitchExhausted = true),
        )
        // While History tab is mounted and loading (dialogPending == 1): NEVER abort early (waits past 45 s).
        assertEquals(
            null,
            ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "history", slots = 0, dialogPresent = true, dialogPending = 1, dialogOpenElapsedMs = 45_000, dialogSwitchExhausted = false),
        )
    }

    /** What an entity's details lack is said by its name (devicepage.mjs, `__gwDetails.waits`). */
    @Test
    fun aViewThatIsMissingAPartSaysWhich() {
        fun reason(problem: String?) = ScreenReadiness.dialogAbortReason("web", dialogOpen = true, moreInfoTab = "details-yaml", slots = 0,
            dialogPresent = true, dialogPending = 0, dialogOpenElapsedMs = 11_000, dialogSwitchExhausted = true, problem = problem)
        assertEquals("HA couldn't switch to the Details-yaml tab: the editor has no \"undo\"", reason("the editor has no \"undo\""))
        assertEquals("HA couldn't switch to the Details-yaml tab", reason(null))
    }
}
