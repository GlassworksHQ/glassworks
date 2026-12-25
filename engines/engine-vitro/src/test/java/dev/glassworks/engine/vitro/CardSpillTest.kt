/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.CardSpill
import org.junit.Assert.assertEquals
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

    /** A container that takes a card out and puts the same one back (layout-card's columns): nothing in it is measured again. */
    @Test fun aViewThatComesBackSpillsAgainWhereItIsNow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = View(activity)
        val card = FrameLayout(activity).apply { addView(row) }
        val (first, second) = List(2) { FrameLayout(activity) }
        activity.setContentView(FrameLayout(activity).apply { addView(first); addView(second) })
        fun clips() = listOf(card, first, second).map { it.clipChildren && it.clipToPadding }
        val spill = CardSpill(row)
        first.addView(card)
        spill.spill()
        assertEquals(listOf(false, false, true), clips())
        first.removeView(card)
        assertEquals("out of the window it holds nothing", listOf(true, true, true), clips())
        second.addView(card)
        assertEquals(listOf(false, true, false), clips())
        // It fits by then: it stays that way, here and the next time.
        spill.unspill()
        assertEquals(listOf(true, true, true), clips())
        second.removeView(card)
        first.addView(card)
        assertEquals(listOf(true, true, true), clips())
        // Measured before it's in the window, it knew only its card.
        first.removeView(card)
        spill.spill()
        first.addView(card)
        assertEquals(listOf(false, false, true), clips())
    }
}
