/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.AreaPickCard
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasButton
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText

/**
 * A More Info screen's `moreInfoCleanAreas` (#1907, lib/batches.mjs): in Vitro's open sheet, the vacuum's "Cleaning ·
 * By area" once it shows, then, once every requested area's card is in, each area of [picks] (area ids) tapped in
 * order, found by its name in the area registry, as the web probe does in HA's dialog (lib/devicepage.mjs
 * `moreInfoDialog`). A case that picks none is loaded once the view shows its empty state too ([CleanAreasReady]).
 */
internal object CleanAreasStep {
    private const val TAG = "VitroDeviceParity"

    /**
     * Opens the view and picks [picks]; null when it did, else why not, and the screen isn't judged: its dialog shows
     * something other than the case. Each wait is [WAIT_MS] at most.
     */
    fun run(page: Page, id: String, picks: List<String>, onMain: (() -> Unit) -> Unit, main: (() -> Any?) -> Any?): String? {
        // The button shows once the vacuum's state is in, which may come after the sheet opens.
        var t0 = SystemClock.elapsedRealtime()
        var button: VacuumCleanAreasButton? = null
        while (button == null && SystemClock.elapsedRealtime() - t0 < WAIT_MS) {
            button = main { sheetViews(page).filterIsInstance<VacuumCleanAreasButton>().firstOrNull { it.isShown && it.isEnabled } } as VacuumCleanAreasButton?
            if (button == null) SystemClock.sleep(100)
        }
        val tap = button ?: return fail(id, "the vacuum's More Info showed no clean-areas button within $WAIT_MS ms")
        onMain { tap.performClick() }
        // Then every requested area's card (the registry entry's answer), all of them before any is tapped.
        t0 = SystemClock.elapsedRealtime()
        var cards: List<AreaPickCard>? = null
        while (cards == null && SystemClock.elapsedRealtime() - t0 < WAIT_MS) {
            @Suppress("UNCHECKED_CAST")
            cards = main {
                val views = sheetViews(page)
                val shown = views.filterIsInstance<AreaPickCard>().filter { it.isShown }
                val empty = HaText.ui("ui.dialogs.more_info_control.vacuum.no_areas_header")
                val emptyShown = views.any { it is TextView && it.isShown && it.isLaidOut && it.width > 0 && it.text.toString() == empty }
                CleanAreasReady.cards(picks, shown, { it.contentDescription }, { HaDisplay.areas[it]?.name }, emptyShown)
            } as List<AreaPickCard>?
            if (cards == null) SystemClock.sleep(100)
        }
        val found = cards ?: return fail(id, "the clean-areas view showed no card for each of ${picks.joinToString()} " +
            "(nor, picking none, its empty state) within $WAIT_MS ms")
        onMain { found.forEach { if (!it.isSelected) it.performClick() } }
        return null
    }

    private fun fail(id: String, why: String): String {
        Log.w(TAG, "$id: $why")
        return why
    }

    private const val WAIT_MS = 10_000L

    private fun sheetViews(page: Page): List<View> {
        val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return emptyList()
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(sheet)
    }
}
