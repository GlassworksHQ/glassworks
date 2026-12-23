/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.CardSpill
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two rows of features that spill share what's round them: one that fits again doesn't cut the other (#3583). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardSpillTest {
    @Test fun whatTwoViewsSpillPastClipsAgainWithTheLastOfThem() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val rows = listOf(View(activity), View(activity))
        val column = FrameLayout(activity).apply { clipToPadding = false; rows.forEach(::addView) }
        activity.setContentView(FrameLayout(activity).apply { addView(column) })
        for ((first, last) in listOf(0 to 1, 1 to 0)) {
            val spills = rows.map(::CardSpill)
            spills.forEach { it.spill() }
            assertFalse(column.clipChildren)
            spills[first].unspill()
            assertFalse("the other still spills", column.clipChildren)
            spills[first].unspill()
            assertFalse("twice changes nothing", column.clipChildren)
            spills[last].unspill()
            assertTrue(column.clipChildren)
            assertFalse("as it was", column.clipToPadding)
        }
    }
}
