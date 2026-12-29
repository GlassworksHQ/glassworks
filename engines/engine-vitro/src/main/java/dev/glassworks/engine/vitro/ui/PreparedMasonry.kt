/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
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
        columns.forEach(CardColumn::hidePastGaps)
    }
}

/**
 * A GONE slot takes no space. Move cards between parents in the same window without ending
 * their subscriptions or closing a camera. The column takes them back before removing the slot.
 */
internal class MasonryGap(context: Context) : LinearLayout(context) {
    fun hold(child: View) {
        attachViewToParent(child, -1, child.layoutParams)
    }

    fun takeFirst(): View = getChildAt(0).also { detachViewFromParent(0) }
}
