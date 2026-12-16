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

/** When the device parity run captures a screen (DeviceParityRun's rule), on made-up polls. */
class ScreenReadinessTest {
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
            assertTrue(ScreenReadiness.dialogStillPending(true, 0, null, elapsed, 60_000, mjpegPending = true))
            assertFalse(ScreenReadiness.dialogStillPending(true, 0, null, elapsed, 60_000, mjpegPending = false))
        }
    }

    @Test
    fun aStreamRestartEitherSideOfTheScreenshotMakesTheCapturePending() {
        val ready = JSONObject().put("mjpegPending", false)
        val waiting = JSONObject().put("mjpegPending", true)
        assertTrue(ScreenReadiness.mjpegPending(waiting, ready))
        assertTrue(ScreenReadiness.mjpegPending(ready, waiting))
        assertFalse(ScreenReadiness.mjpegPending(ready, ready))
        assertFalse(ScreenReadiness.mjpegPending(JSONObject(), JSONObject()))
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
}
