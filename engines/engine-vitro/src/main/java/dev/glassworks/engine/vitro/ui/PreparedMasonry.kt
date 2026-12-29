/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout

/** Keep the original column order while the idle scheduler consumes only simple steps. */
internal class PreparedMasonry(val columnsMatch: () -> Boolean) {
    private val gaps = ArrayList<MasonryGap>()
    private val deferred = ArrayList<Pair<Int, CardStep>>()
    private lateinit var build: UnfinishedBuild
    private var simpleCount = 0

    fun slot(context: Context) = MasonryGap(context).also { gaps += it }

    fun begin(unfinished: UnfinishedBuild) {
        build = unfinished
        val steps = build.steps.iterator()
        while (steps.hasNext()) {
            val step = steps.next()
            if (step.card.simpleToPrepare()) {
                simpleCount++
            } else {
                deferred += simpleCount to step
                steps.remove()
            }
        }
    }

    // A tap can come between any two slices, even before the first or after the last.
    fun resume(): UnfinishedBuild {
        val remaining = build.steps
        val done = simpleCount - remaining.size
        deferred.forEachIndexed { i, (before, step) ->
            remaining.add(i + (before - done).coerceAtLeast(0), step)
        }
        return build
    }

    fun hidePastGaps() {
        for (gap in gaps) gap.holdFollowing()
    }
}

/**
 * A GONE slot takes no space, just like a cold build. Keep already built cards below a gap
 * attached but hidden until their real top is known. Each gap owns only its immediate run.
 */
internal class MasonryGap(context: Context) : LinearLayout(context) {
    fun holdFollowing() {
        val column = parent as? CardColumn ?: return
        val next = column.indexOfChild(this) + 1
        while (next < column.childCount) {
            val child = column.getChildAt(next)
            if (child is MasonryGap) break
            column.removeViewAt(next)
            addView(child)
        }
    }

    fun restore(column: CardColumn, start: Int) {
        var at = start
        while (childCount > 0) {
            val child: View = getChildAt(0)
            removeViewAt(0)
            column.addView(child, at++)
        }
    }
}
