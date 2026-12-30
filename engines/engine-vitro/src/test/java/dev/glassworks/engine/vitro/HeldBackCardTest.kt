/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A card that isn't drawn yet ([HaGridLayout.holdBack]) isn't there for TalkBack or a keyboard either. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class HeldBackCardTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val grid = HaGridLayout(activity, 1, 0, 0, stretch = false)

    private fun card(): Pair<FrameLayout, View> {
        val button = View(activity).apply {
            isFocusable = true
            contentDescription = "Button"
        }
        val card = FrameLayout(activity).apply {
            isFocusable = true
            addView(button, FrameLayout.LayoutParams(40, 40))
        }
        grid.addView(card, HaGridLayout.LayoutParams(1))
        return card to button
    }

    private fun show() {
        activity.setContentView(grid, FrameLayout.LayoutParams(400, 400))
        grid.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        grid.layout(0, 0, 400, 400)
    }

    private fun focusables() = grid.getFocusables(View.FOCUS_FORWARD).toSet()

    @Test fun neitherFocusNorTalkBackGetsToAHeldCard() {
        val (first, firstButton) = card()
        val (second, secondButton) = card()
        show()
        assertEquals(setOf(first, firstButton, second, secondButton), focusables() - grid)
        assertTrue(second.isImportantForAccessibility || secondButton.isImportantForAccessibility)
        grid.holdBack(second, true)
        assertEquals(setOf(first, firstButton), focusables() - grid)
        assertFalse(second.isImportantForAccessibility || secondButton.isImportantForAccessibility)
        assertTrue(firstButton.isImportantForAccessibility)
        assertFalse("the page's first focus doesn't land in there", grid.requestFocus() && (second.hasFocus() || secondButton.hasFocus()))
        grid.holdBack(second, false)
        assertEquals(setOf(first, firstButton, second, secondButton), focusables() - grid)
        assertTrue(secondButton.isImportantForAccessibility)
    }

    @Test fun aCardGetsBackWhatItHad() {
        val modes = listOf(
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, View.IMPORTANT_FOR_ACCESSIBILITY_YES,
            View.IMPORTANT_FOR_ACCESSIBILITY_NO, View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
        )
        val cards = modes.map { mode -> card().first.also { it.importantForAccessibility = mode } }
        show()
        // Twice each: held and let go again, once more than asked for.
        repeat(2) { cards.forEach { grid.holdBack(it, true) } }
        assertTrue(cards.all { it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
        repeat(2) { cards.forEach { grid.holdBack(it, false) } }
        assertEquals(modes, cards.map { it.importantForAccessibility })
    }

    @Test fun aCardThatLeavesOrChoosesAnotherKeepsItsOwn() {
        val (gone, _) = card()
        val (own, _) = card()
        show()
        grid.holdBack(gone, true)
        grid.holdBack(own, true)
        grid.removeView(gone)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, gone.importantForAccessibility)
        own.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        grid.holdBack(own, false)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, own.importantForAccessibility)
    }
}
