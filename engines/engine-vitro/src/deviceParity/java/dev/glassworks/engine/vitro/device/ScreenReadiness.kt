/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject

/**
 * When the device parity run (DeviceParityRun, src/androidTest) captures a screen: its rule, apart so a unit test on
 * the computer checks it too (src/deviceParity is in both source sets).
 */
object ScreenReadiness {
    /** After this, a screen with slots is captured as it is, even short of the batch's count. */
    const val LATE_MS = 15_000L

    /** After this, an empty screen of a batch HA's reference draws nothing for is captured as it is. */
    const val EMPTY_MS = 5_000L

    /** Window from `openMoreInfo` for Vitro's More Info History tab switch loop (#2226). */
    const val DIALOG_OPEN_MS = 10_000L

    /** Generous window from `hass-more-info` before concluding a More Info dialog never opened (#2226). */
    const val DIALOG_MISSING_MS = 30_000L

    /**
     * Whether a screen is ready to capture: [slots] card slots on it [waitedMs] after it opened, [expect] the slots
     * HA's reference draws for the batch (-1: a whole view's case, no count), [loaded] whether the page has finished
     * loading (HA's view drawn on the web, Vitro's page ready), [otherSlots] the slots the other engine's capture of
     * the same batch had (null: not drawn yet, or not ready).
     *
     * - Slots: as many as [expect], or whatever there are after [LATE_MS]. A card one side doesn't draw (HA's
     *   Configuration error card, which Vitro doesn't) is a finding for the report, not a capture that failed.
     * - No slots: a page still loading shows none either, and captured, it would report every card as differing. Ready
     *   only once the page has loaded, or when the other engine's capture is empty too, and then after [LATE_MS] as
     *   with slots (a view lays its cards out after it draws). When HA's reference draws nothing ([expect] 0), an empty
     *   capture can't report a card as differing: ready once loaded, or after [EMPTY_MS].
     *
     * Not ready by the batch's budget: the report says the side never became ready, an error rather than a difference.
     */
    fun ready(slots: Int, expect: Int, waitedMs: Long, loaded: Boolean, otherSlots: Int?): Boolean {
        if (slots > 0) return (expect >= 0 && slots >= expect) || waitedMs > LATE_MS
        val settled = loaded || otherSlots == 0
        if (expect == 0) return settled || waitedMs > EMPTY_MS
        return settled && waitedMs > LATE_MS
    }

    /**
     * Whether a More Info dialog probe is still loading and must hold readiness: while [dialogPending] > 0, a normal
     * dialog waits up to half the screen budget ([waitedMs] < [timeoutMs] / 2), whereas a requested tab (e.g. History,
     * [moreInfoTab] != null) never settles early so an unloaded tab times out as not-ready instead of capturing the
     * loading placeholder at [LATE_MS] (#2226). A fixture's MJPEG frame is also required, even without a spinner.
     */
    fun dialogStillPending(
        dialogOpen: Boolean,
        dialogPending: Int,
        moreInfoTab: String?,
        waitedMs: Long,
        timeoutMs: Long,
        mjpegPending: Boolean = false,
    ): Boolean = dialogOpen && (mjpegPending || (dialogPending > 0 && (moreInfoTab != null || waitedMs < timeoutMs / 2)))

    /** Diagnostics only (#1333). A statistics scene can change within a frame with identical slot bounds. */
    fun recordAxisChange(before: JSONObject?, after: JSONObject?) {
        if (before != null && after != null && axes(before) != axes(after)) {
            after.put("statisticsAxisChanged", true)
        }
    }

    private data class Axis(val section: Int, val gridLeft: Double?, val ticks: List<Double>)

    private fun axes(dump: JSONObject): List<Axis> {
        val charts = dump.optJSONArray("charts") ?: return emptyList()
        return (0 until charts.length()).mapNotNull { i ->
            val chart = charts.getJSONObject(i)
            val axis = chart.optJSONObject("axis") ?: return@mapNotNull null
            val ticks = axis.getJSONArray("tickXCss")
            Axis(
                chart.getInt("section"), axis.optDouble("gridLeftCss").takeIf { it.isFinite() },
                List(ticks.length()) { ticks.getDouble(it) },
            )
        }
    }

    /** A screenshot can only show the stream if the frame was ready around the capture. */
    fun mjpegPending(before: JSONObject?, after: JSONObject?): Boolean =
        before?.optBoolean("mjpegPending") == true || after?.optBoolean("mjpegPending") == true

    fun streamBox(dump: JSONObject?, cssPage: Boolean): IntArray? = null

    fun streamUnpainted(width: Int, height: Int, box: IntArray?, pixels: (Int, Int, Int, Int) -> IntArray): Boolean = false

    fun streamPending(
        before: JSONObject?, after: JSONObject?, cssPage: Boolean, width: Int, height: Int,
        pixels: (Int, Int, Int, Int) -> IntArray,
    ): Boolean = mjpegPending(before, after)

    /**
     * Specific abort reason when a requested More Info tab's dialog never opened (absent for >= [DIALOG_MISSING_MS]
     * from `hass-more-info`) or its History switch exhausted its retries ([dialogSwitchExhausted]). Never fires while
     * [dialogPending] > 0 (switch retry or chart load in progress) or for regular Controls dialogs ([moreInfoTab] == null)
     * (#2226).
     */
    fun dialogAbortReason(
        engine: String,
        dialogOpen: Boolean,
        moreInfoTab: String?,
        slots: Int,
        dialogPresent: Boolean,
        dialogPending: Int,
        dialogOpenElapsedMs: Long,
        dialogSwitchExhausted: Boolean,
    ): String? {
        if (!dialogOpen || moreInfoTab == null || slots > 0 || dialogPending > 0) return null
        val tabName = moreInfoTab.replaceFirstChar { it.uppercaseChar() }
        if (!dialogPresent) {
            return if (dialogOpenElapsedMs >= DIALOG_MISSING_MS) {
                if (engine == "web") "HA's More Info dialog never opened" else "Vitro's More Info sheet never opened"
            } else null
        }
        return if (dialogSwitchExhausted) {
            if (engine == "web") "HA couldn't switch to the $tabName tab" else "Vitro couldn't switch to the $tabName tab"
        } else null
    }
}
