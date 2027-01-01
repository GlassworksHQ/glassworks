/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View.MeasureSpec

/**
 * A tile's row measures its lines ([column]) in rounds of two: with no width, to share out the room, then at the width they get. Its
 * card measures the row twice in a pass, at the same sizes, and Android measures it all again each time until it's laid out. That was
 * twelve text measures a tile, half of a sidebar toggle's slowest measure (#4784). The second round now takes the first one's answers.
 *
 * Only a whole round is left out. The measure with no width takes a line's cut back ([dev.glassworks.engine.vitro.ui.GeckoCutText]), so
 * the cut depends on both, but not on what came before them. Any doubt drops the answers: whatever happens to a line or the column
 * between two measures says so ([TileLabelColumn.untouched]). Only for [CutNameText]s of a set height: they say it, and their width is
 * all there is to measure.
 */
internal class LinesRound(private val column: TileLabelColumn) {
    private class Answer(val widthSpec: Int, val heightSpec: Int, val width: Int, val height: Int) {
        fun isFor(w: Int, h: Int) = w == widthSpec && h == heightSpec
    }

    private var loose: Answer? = null
    private var fitted: Answer? = null

    /** The last measure was the [loose] one and didn't run: the lines are as [fitted] left them. */
    private var owed = false

    fun measure(widthSpec: Int, heightSpec: Int) {
        val next = if (owed) fitted else loose
        if (column.untouched && fitted != null && next!!.isFor(widthSpec, heightSpec)) {
            owed = !owed
            return column.answer(next.width, next.height)
        }
        settle()
        run(widthSpec, heightSpec)
    }

    /** Runs the measure that was left out, as another one or the layout follows it. */
    fun settle() {
        val left = loose
        if (!owed || left == null) return
        owed = false
        run(left.widthSpec, left.heightSpec)
    }

    private fun run(widthSpec: Int, heightSpec: Int) {
        val follows = column.untouched && loose != null && fitted == null
        column.measureLines(widthSpec, heightSpec)
        column.untouched = true
        val now = Answer(widthSpec, heightSpec, column.measuredWidthAndState, column.measuredHeightAndState)
        val mode = MeasureSpec.getMode(widthSpec)
        fitted = if (follows && mode == MeasureSpec.EXACTLY && plain()) now else null
        if (fitted == null) loose = if (mode == MeasureSpec.UNSPECIFIED && plain()) now else null
    }

    private fun plain(): Boolean {
        for (i in 0 until column.childCount) {
            val line = column.getChildAt(i)
            if (line !is CutNameText || line.layoutParams.height < 0) return false
        }
        return true
    }
}
