/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.ui.pageRtl
import java.util.IdentityHashMap

/** HA's chart legend is a centered, wrapping list. The host refs already give us the
 * center and first row. Read item boundaries and advances, never the native item's placement. */
internal class LegendPositions(private val touch: Boolean) {
    private class Entry(val check: TextCheck, val box: CssRect, val label: ReflowPositions.Label)
    private val groups = mutableMapOf<ChartLegendView, MutableList<Entry>>()

    fun record(render: VitroRender, run: VitroText, start: Int, last: Int, check: TextCheck, box: CssRect) {
        val parent = run.view.parent as? ViewGroup ?: return
        val item = parent.parent as? ViewGroup ?: return
        // The name and optional value are direct children of an entry. The chip has a pill inside its item.
        val chip = item !is ChartLegendView
        val legend = if (item is ChartLegendView) item else item.parent as? ChartLegendView ?: return
        val child = if (chip) item else parent
        val (left, right) = render.horizontalBounds(run, start, last + 1) ?: return
        // ha-chart-base.ts: 2 px sides, 18 px toggle and 4 px before the name. The value has its own
        // 4 px margin. ha-assist-chip adds 8 px sides, a 4 px gap and the 18 px chevron at the end.
        val before = when {
            chip -> 10.0
            parent.indexOfChild(run.view) == 1 -> if (touch) 33.0 else 24.0
            else -> 4.0
        }
        val after = when {
            chip -> 32.0
            !touch && parent.indexOfChild(run.view) == parent.childCount - 1 -> 2.0
            else -> 0.0
        }
        val label = ReflowPositions.Label(
            legend.indexOfChild(child), box.x + (check.dx ?: return), (check.haMid ?: return) + (check.dy ?: return),
            right - left, before, after, chip,
        )
        groups.getOrPut(legend) { mutableListOf() } += Entry(check, box, label)
    }

    fun judge(measure: ParityMeasure): ParityMeasure {
        if (groups.isEmpty()) return measure
        val offsets = IdentityHashMap<TextCheck, Double>()
        for ((legend, entries) in groups) {
            if (entries.none { it.check in measure.reflow }) continue
            val rtl = pageRtl(legend)
            val y = entries.first().check.haMid ?: continue
            val firstRow = entries.takeWhile { it.box.y + it.box.h / 2 <= y + POSITION_LIMIT }
            val start = firstRow.first()
            val end = firstRow.last()
            val center = if (rtl) (start.box.right + start.label.before + end.box.x - end.label.after) / 2
                else (start.box.x - start.label.before + end.box.right + end.label.after) / 2
            val width = legend.width / legend.resources.displayMetrics.density.toDouble()
            val deltas = ReflowPositions.offsets(entries.map { it.label }, center, y, width, rtl, touch)
            entries.forEachIndexed { i, entry -> if (entry.check in measure.reflow) offsets[entry.check] = deltas[i] }
        }
        return measure.copy(texts = measure.texts.map { t -> offsets[t]?.let { t.copy(reflowDelta = it) } ?: t })
    }
}
