/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.CameraStreamBadge
import dev.glassworks.engine.vitro.cards.CameraTalkRow
import dev.glassworks.engine.vitro.cards.HaSpinner
import dev.glassworks.engine.vitro.data.HaText

/**
 * A More Info screen's `moreInfoCameraTalk` (#2880, lib/batches.mjs): Vitro's camera sheet is told the case's
 * microphone state on a WebRTC stream ([CameraTalkRow.probeMicrophone], [CameraTalkProbe]), as the web probe sends HA's
 * dialog its player's events (lib/devicepage.mjs `moreInfoDialog`). Once the stream plays (the sheet re-reads its
 * player on each change, which would undo an idle row's WebRTC), and again whenever the row stops showing it, until it
 * has shown it for [HOLD_MS]. No microphone, permission or Talk player. Giving up, it says what the camera's player
 * views show ([CameraSheetState]).
 */
internal object CameraTalkStep {
    private const val TAG = "VitroDeviceParity"
    private const val WAIT_MS = 15_000L
    private const val HOLD_MS = 1_000L

    /** Null once the row has held [talk], else why not, and the screen isn't judged. */
    fun run(page: Page, id: String, talk: String, main: (() -> Any?) -> Any?): String? {
        val t0 = SystemClock.elapsedRealtime()
        var heldSince = 0L
        while (SystemClock.elapsedRealtime() - t0 < WAIT_MS) {
            val shows = main {
                val views = sheetViews(page)
                // The badge's own state, not its words: 20261125.5's "Live" badge has no `stream_info_connecting`, and a
                // missing key read as "" took a connecting stream for a playing one.
                val playing = views.filterIsInstance<CameraStreamBadge>().any { it.isShown && it.live }
                val row = views.filterIsInstance<CameraTalkRow>().singleOrNull { it.isShown }
                when {
                    !playing || row == null -> false
                    shows(row, talk) -> true
                    else -> { row.probeMicrophone(CameraTalkProbe.state(talk), CameraTalkProbe.level(talk)); false }
                }
            } as Boolean
            val now = SystemClock.elapsedRealtime()
            if (!shows) heldSince = 0L else if (heldSince == 0L) heldSince = now else if (now - heldSince >= HOLD_MS) return null
            SystemClock.sleep(100)
        }
        // What the camera's player views show by then (CameraSheetState): which of no player, no surface, no first
        // frame, or frames the feed doesn't count, kept the stream from playing.
        val camera = main { CameraSheetState.describe(sheetViews(page)) } as String +
            "; " + CameraSheetState.decoders(CameraSheetState.avcDecoders())
        val why = "Vitro's camera sheet didn't hold the Talk row's `$talk` within $WAIT_MS ms ($camera)"
        Log.w(TAG, "$id: $why")
        return why
    }

    /** The row draws [talk] as HA's does: Start (enabled on WebRTC), Stop with the spinner, Stop with the meter. */
    fun shows(row: CameraTalkRow, talk: String): Boolean {
        val button = row.button
        val icon = (0 until button.childCount).map { button.getChildAt(it) }.firstOrNull { it.visibility == View.VISIBLE && it is HaSpinner }
        val label = HaText.ui("ui.dialogs.more_info_control.camera.${if (talk == "off") "start_talking" else "stop_talking"}")
        return button.contentDescription == label && button.isEnabled && (icon != null) == (talk == "connecting") &&
            row.waves.isShown == (talk == "on") && (talk != "on" || row.waves.alpha == CameraTalkProbe.LEVEL)
    }

    private fun sheetViews(page: Page): List<View> {
        val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return emptyList()
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(sheet)
    }
}
