/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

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

    /** How long a whole view has to show exactly its known count of cards before that counts as all of them ([allThere]). */
    const val KNOWN_HOLD_MS = 2_000L

    /**
     * Whether a whole view (`expect` -1), of which nothing says how many cards it draws, shows all of them before
     * [LATE_MS]: its page has loaded, and it has held exactly [known] slots for [KNOWN_HOLD_MS] ([heldMs]). [known]: for
     * HA's page, the slots of the committed reference; for Vitro, the ones HA's page drew on this screen; 0: not known.
     * More or fewer than that waits [LATE_MS] as before, so a reference that is out of date costs time, never a card.
     */
    fun allThere(slots: Int, known: Int, heldMs: Long, loaded: Boolean): Boolean =
        known > 0 && slots == known && loaded && heldMs >= KNOWN_HOLD_MS

    /**
     * SizedPicture can first ask for an image in onLayoutChange. Even with every slot present, zero before
     * the build's first layout says nothing about that request. Check again after a committed frame, within
     * the same half-budget as other picture loads (#5032, entities-picture-header-oversized).
     */
    fun picturesReady(built: Boolean, waitedMs: Long, timeoutMs: Long, pending: () -> Int, frame: () -> Boolean): Boolean =
        waitedMs >= timeoutMs / 2 || (built && pending() == 0 && frame() && pending() == 0)

    /** What to do with a poll of the screen ([poll]): capture it, ask again, or leave it to HA's frontend. */
    enum class Poll { CAPTURE, WAIT, FRONTEND }

    /** After this, a screen Vitro handed to HA's frontend is left to it: no Vitro view will come. */
    const val FRONTEND_MS = 8_000L

    /**
     * [ready] for the screen [dump] describes, unless HA's frontend has it (`native` false, [HandoffScreen]): that one is
     * never a native screen without cards, however still it holds, but one for the driver to find the card in that did
     * it ([Poll.FRONTEND], after [FRONTEND_MS] rather than the whole budget). And while Vitro's native view covers HA's
     * page (`covered`), neither: the screen shows the curtain, not the page a hand-off case captures.
     */
    fun poll(dump: JSONObject, expect: Int, waitedMs: Long, loaded: Boolean, otherSlots: Int?): Poll = when {
        dump.optBoolean("covered") -> Poll.WAIT
        !dump.optBoolean("native", true) -> if (waitedMs > FRONTEND_MS) Poll.FRONTEND else Poll.WAIT
        ready(dump.optJSONArray("slots")?.length() ?: 0, expect, waitedMs, loaded, otherSlots) -> Poll.CAPTURE
        else -> Poll.WAIT
    }

    /** Whether the curtain was up on either side of a screenshot ([HandoffScreen.covered]): then it may be on it too. */
    fun covered(before: JSONObject?, after: JSONObject?): Boolean =
        before?.optBoolean("covered") == true || after?.optBoolean("covered") == true

    /**
     * Whether a More Info dialog probe is still loading and must hold readiness: while [dialogPending] > 0, a normal
     * dialog waits up to half the screen budget ([waitedMs] < [timeoutMs] / 2), whereas a requested tab (e.g. History,
     * [moreInfoTab] != null) never settles early so an unloaded tab times out as not-ready instead of capturing the
     * loading placeholder at [LATE_MS] (#2226). A fixture's camera frame is also required, even without a spinner.
     */
    fun dialogStillPending(
        dialogOpen: Boolean,
        dialogPending: Int,
        moreInfoTab: String?,
        waitedMs: Long,
        timeoutMs: Long,
        cameraPending: Boolean = false,
    ): Boolean = dialogOpen && (cameraPending || (dialogPending > 0 && (moreInfoTab != null || waitedMs < timeoutMs / 2)))

    /**
     * How long one count of HA's page's pending flags ([webFlagsPending]) may hold before it is what the page keeps: a
     * card's code the fake doesn't serve stays undefined for good.
     */
    const val FLAGS_KEPT_MS = 3_000L

    /**
     * Whether HA's page still waits on the web probe's pending [flags] (lib/devicepage.mjs: icons, Lit updates,
     * undefined elements, charts, card-mod, formats, media measures, masonry, graphs): any above 0, up to half the
     * screen's budget ([waitedMs] < [timeoutMs] / 2), and only while the counts have held for under [FLAGS_KEPT_MS]
     * ([heldMs]). Counts that hold longer are what the page keeps.
     */
    fun webFlagsPending(flags: List<Int>, heldMs: Long, waitedMs: Long, timeoutMs: Long): Boolean =
        waitedMs < timeoutMs / 2 && flags.any { it > 0 } && heldMs < FLAGS_KEPT_MS

    /**
     * Whether HA's page still waits on a mini-media-player's artwork ([mediaArtPending]: lib/devicepage.mjs's count of
     * cards whose art hasn't been fetched, decoded, colored, drawn or faded in yet, #2939): up to half the screen's
     * budget, like a picture Vitro still loads, however long the count has held. Not one of [webFlagsPending]'s flags:
     * a slow screen's fetch, and `artwork: material`'s 4 s fade-in, hold one count for longer than [FLAGS_KEPT_MS],
     * and the page then has its art to draw, not a state it keeps (CI's b558 captured four islands without it).
     */
    fun mediaArtStillPending(mediaArtPending: Int, waitedMs: Long, timeoutMs: Long): Boolean =
        mediaArtPending > 0 && waitedMs < timeoutMs / 2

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

    /** A code field must be ready on both sides of the screenshot, even after the spinner budget expires. */
    fun codeFocusPending(before: JSONObject?, after: JSONObject?): Boolean =
        before?.optBoolean("codeFocusPending") == true || after?.optBoolean("codeFocusPending") == true

    /** A screenshot can only show the stream if its frame and player were ready around the capture. */
    fun cameraPending(before: JSONObject?, after: JSONObject?): Boolean =
        before?.optBoolean("cameraPending") == true || after?.optBoolean("cameraPending") == true

    /** A later ready poll cannot explain why the screenshot was rejected. Keep the pending side's reason. */
    fun cameraWait(before: JSONObject?, after: JSONObject?): String {
        val waiting = after?.takeIf { it.optBoolean("cameraPending") } ?: before?.takeIf { it.optBoolean("cameraPending") }
        return waiting?.optString("cameraWait", "waiting for the camera frame")
            ?: "decoded frame never painted (the stream box stayed one flat fill)"
    }

    /** How far a pixel may stray from the box's first one, red, green and blue summed, and still be one fill (as DeviceParityRun's `flat`). */
    const val FLAT_TOLERANCE = 24

    /** How far in from each edge of the stream's box its pixels are read: its edge can be antialiased against the dialog. */
    private const val EDGE_PX = 2

    /** A box with less than this, px each way, on the screen isn't judged: too little of it to tell a fill from a frame. */
    private const val MIN_SIDE_PX = 8

    /**
     * The camera stream's box on the screen, px, from a dump with `cameraBox` (lib/devicepage.mjs: the stream image or video's
     * box). [cssPage]: the web probe's dump, CSS px in the page, placed by `dpr` at the page view's `viewX`/`viewY`, as
     * the slots are. Otherwise already screen px (Vitro's hand-off tab: HandoffProbe.toScreenPixels). Null without one.
     */
    fun streamBox(dump: JSONObject?, cssPage: Boolean): IntArray? {
        val b = dump?.optJSONObject("cameraBox") ?: return null
        if (!cssPage) return intArrayOf(b.getInt("x"), b.getInt("y"), b.getInt("w"), b.getInt("h"))
        val dpr = dump.optDouble("dpr", 1.0)
        return intArrayOf(
            (b.getDouble("x") * dpr).roundToInt() + dump.optInt("viewX"), (b.getDouble("y") * dpr).roundToInt() + dump.optInt("viewY"),
            (b.getDouble("w") * dpr).roundToInt(), (b.getDouble("h") * dpr).roundToInt(),
        )
    }

    /**
     * Whether the stream's [box] (screen px) on a [width] x [height] screenshot is still one flat fill: every pixel
     * [EDGE_PX] in from its edges within [FLAT_TOLERANCE] of the first. [pixels] reads a rect (x, y, w, h) of the
     * screenshot, row by row. A box laid out at no size is unpainted: nothing of the frame is drawn anywhere (GeckoView,
     * METIS at 10893a3: decoded, and HA's player not yet showing the image, inside the dialog's black box). A box off
     * the screen, or with too little of it on (under [MIN_SIDE_PX]), isn't judged.
     *
     * Why a dark real camera can't trip it: the device run only ever draws the fake HA's cameras, whose HLS frames and every MJPEG
     * part show the case's fixture still (tools/vitro-parity/fakehome.py `camera_still`), and test_fakehome checks that
     * no still a case's camera can show is one fill by this rule (`test_no_cameras_still_is_one_flat_fill`; the
     * harness's own, `fixture_images.camera`, is a dusk sky over a driveway). A dark frame with anything in it (a
     * lamp, a lit window, a gradient) isn't one fill either. A
     * still that was one would end its screen as not ready, naming why, within the screen's budget: never a wait
     * without end, nor a capture passed as matching.
     */
    fun streamUnpainted(width: Int, height: Int, box: IntArray?, pixels: (Int, Int, Int, Int) -> IntArray): Boolean {
        if (box == null) return false
        if (box[2] <= 0 || box[3] <= 0) return true
        val x0 = (box[0] + EDGE_PX).coerceAtLeast(0)
        val y0 = (box[1] + EDGE_PX).coerceAtLeast(0)
        val x1 = (box[0] + box[2] - EDGE_PX).coerceAtMost(width)
        val y1 = (box[1] + box[3] - EDGE_PX).coerceAtMost(height)
        if (x1 - x0 < MIN_SIDE_PX || y1 - y0 < MIN_SIDE_PX) return false
        val px = pixels(x0, y0, x1 - x0, y1 - y0)
        val first = px[0]
        return px.all { p ->
            abs(red(p) - red(first)) + abs(green(p) - green(first)) + abs(blue(p) - blue(first)) <= FLAT_TOLERANCE
        }
    }

    /**
     * Whether a capture can't show the camera stream: its frame not decoded either side of the screenshot
     * ([cameraPending]), or decoded and its box on the screenshot still one fill ([streamUnpainted]). Decoded is not
     * painted: CI's narrow/more-info-camera-still (run 49950614251) had GeckoView hold a decoded frame (naturalWidth,
     * no `loading`, the player's src) and draw its box black on every screenshot the run took, which then passed as
     * settled and failed the compare. [cssPage], [width], [height] and [pixels] as [streamBox] and [streamUnpainted],
     * for the dump taken after the screenshot.
     */
    fun streamPending(
        before: JSONObject?, after: JSONObject?, cssPage: Boolean, width: Int, height: Int,
        pixels: (Int, Int, Int, Int) -> IntArray,
    ): Boolean = cameraPending(before, after) || streamUnpainted(width, height, streamBox(after, cssPage), pixels)

    private fun red(c: Int) = (c shr 16) and 0xFF
    private fun green(c: Int) = (c shr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF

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
        /** What was missing, where the page can say it (an entity's details, [dialogSwitchExhausted]). */
        problem: String? = null,
    ): String? {
        if (!dialogOpen || moreInfoTab == null || slots > 0 || dialogPending > 0) return null
        val tabName = moreInfoTab.replaceFirstChar { it.uppercaseChar() }
        if (!dialogPresent) {
            return if (dialogOpenElapsedMs >= DIALOG_MISSING_MS) {
                if (engine == "web") "HA's More Info dialog never opened" else "Vitro's More Info sheet never opened"
            } else null
        }
        return if (dialogSwitchExhausted) {
            (if (engine == "web") "HA couldn't switch to the $tabName tab" else "Vitro couldn't switch to the $tabName tab") + problem?.let { ": $it" }.orEmpty()
        } else null
    }
}
