/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.widget.LinearLayout

/** Keep the original column order while the idle scheduler consumes only simple steps. */
internal class PreparedMasonry(
    private val columns: List<CardColumn>,
    val columnsMatch: () -> Boolean,
) {
    // Record how many simple steps precede each deferred one. Completed steps can be collected.
    private val deferred = ArrayList<Pair<Int, CardStep>>()
    private lateinit var build: UnfinishedBuild
    private var simpleCount = 0

    fun begin(unfinished: UnfinishedBuild) {
        build = unfinished
        val steps = build.steps
        repeat(steps.size) {
            val step = steps.removeFirst()
            if (step.card.simpleToPrepare()) {
                steps.addLast(step)
                simpleCount++
            } else {
                deferred += simpleCount to step
            }
        }
    }

    // A tap can come between any two slices, even before the first or after the last.
    fun resume(): UnfinishedBuild {
        val steps = build.steps
        val done = simpleCount - steps.size
        // Move the remaining simple steps to the back once, inserting deferred steps before each.
        var next = 0
        for (i in done..simpleCount) {
            while (next < deferred.size && deferred[next].first <= i) {
                steps.addLast(deferred[next++].second)
            }
            if (i < simpleCount) steps.addLast(steps.removeFirst())
        }
        return build
    }

    fun hidePastGaps() {
        for (column in columns) {
            var gap: MasonryGap? = null
            var index = 0
            while (index < column.childCount) {
                val child = column.getChildAt(index)
                if (gap != null && child !is MasonryGap) {
                    column.removeViewAt(index)
                    gap.addView(child)
                } else {
                    if (child is MasonryGap) gap = child
                    index++
                }
            }
        }
    }
}

/**
 * A GONE slot takes no space, just like a cold build. Keep the cards after it hidden until
 * their real top is known. Each gap owns only the run before the next gap in its column.
 */
internal class MasonryGap(context: Context) : LinearLayout(context) {
    fun restore(column: CardColumn, start: Int) {
        var at = start
        while (childCount > 0) {
            val child = getChildAt(0)
            removeViewAt(0)
            column.addView(child, at++)
        }
    }
}
