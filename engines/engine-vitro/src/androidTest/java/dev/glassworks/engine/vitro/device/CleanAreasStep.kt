/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.AreaPickCard
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasButton
import dev.glassworks.engine.vitro.data.HaDisplay

/**
 * A More Info screen's `moreInfoCleanAreas` (#1907, lib/batches.mjs): in Vitro's open sheet, the vacuum's "Cleaning ·
 * By area", then, once its areas are in (10 s at most), each area of [picks] (area ids) tapped in order, found by its
 * name in the area registry, as the web probe does in HA's dialog (lib/devicepage.mjs `moreInfoDialog`).
 */
internal object CleanAreasStep {
    private const val TAG = "VitroDeviceParity"

    fun run(page: Page, id: String, picks: List<String>, onMain: (() -> Unit) -> Unit, cards: () -> Int) {
        onMain {
            val button = sheetViews(page).filterIsInstance<VacuumCleanAreasButton>().firstOrNull { it.isShown }
            if (button == null) Log.w(TAG, "$id: the vacuum's More Info has no clean-areas button") else button.performClick()
        }
        val t0 = SystemClock.elapsedRealtime()
        while (cards() == 0 && SystemClock.elapsedRealtime() - t0 < 10_000) SystemClock.sleep(100)
        onMain {
            for (area in picks) {
                val name = HaDisplay.areas[area]?.name
                val card = sheetViews(page).filterIsInstance<AreaPickCard>().firstOrNull { it.isShown && it.contentDescription == name }
                if (card == null) Log.w(TAG, "$id: the clean-areas view has no area $area") else card.performClick()
            }
        }
    }

    /** The area cards the open sheet shows. Main thread. */
    fun shownCards(page: Page): Int = sheetViews(page).count { it is AreaPickCard && it.isShown }

    private fun sheetViews(page: Page): List<View> {
        val sheet = VitroDump.vitroView(page.view)?.openSheet ?: return emptyList()
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(sheet)
    }
}
