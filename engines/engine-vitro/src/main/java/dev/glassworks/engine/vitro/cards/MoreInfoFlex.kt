/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

/**
 * HA's `.controls` on a sheet taller than the dialog (more-info-control-style.ts, frontend 20261125.1, #1012). A new
 * More Info dialog fills the dialog's height (`more-info-content[full-height]`, the control's `:host { flex: 1 }`),
 * and its `.controls` (`flex: 1; justify-content: center`) takes what the state header over it and the rows under it
 * leave, its content centred there; the rows under it (a vacuum's fan speed, a climate's modes) end at the bottom.
 *
 * Vitro draws it with two [gap]s in the dialog's column, one over the controls and one under them, which share what
 * the column leaves equally, and the body filling the sheet ([MoreInfoHost.fillHeight]). Where nothing is left they
 * take no room: the centred dialog is as tall as its content (the tablet), and a compact panel's sheet is full (the
 * S1). The Mirror's tall bottom sheet is where they show.
 */
internal object MoreInfoFlex {
    /** Adds a [gap] to [column], at its end or at [index]. */
    fun addGap(column: LinearLayout, index: Int = -1): View = gap(column.context).also {
        column.addView(it, index, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    /** A zero-height view that takes its share of what its column leaves, and nothing while the column wraps. */
    fun gap(context: Context): View = Gap(context)

    /**
     * Adds [dialog], a column with [gap]s of its own, to [host]'s body, as tall as the body leaves it (its `:host`,
     * `flex: 1`), and lets the body fill the sheet.
     */
    fun mount(host: MoreInfoHost, dialog: LinearLayout) {
        host.body.addView(dialog, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        host.fillHeight()
    }

    /**
     * Zero tall unless its column hands it an exact height: a plain view would take all an `AT_MOST` offers, which a
     * column measuring its children under a fixed height (the filled body) hands it before the weights share out.
     */
    private class Gap(context: Context) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            setMeasuredDimension(0, if (exact) MeasureSpec.getSize(heightMeasureSpec) else 0)
        }
    }
}
