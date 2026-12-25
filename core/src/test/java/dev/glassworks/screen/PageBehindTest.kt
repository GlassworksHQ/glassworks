/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Application
import android.view.MotionEvent
import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What becomes of a finger and of TalkBack's tree as something covers the page (#3985). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class PageBehindTest {
    private val page = View(RuntimeEnvironment.getApplication()).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES }
    private val got = ArrayList<Int>()
    private var shown: View? = page
    private val behind = PageBehind({ shown }) { got += it.actionMasked }

    private fun touch(vararg actions: Int, during: () -> Unit = {}) = actions.forEach { a ->
        val ev = MotionEvent.obtain(0, 0, a, 5f, 5f, 0)
        behind.touch(ev) { got += a; during(); true }
        ev.recycle()
    }
    private fun gets(what: String, vararg actions: Int, act: () -> Unit) {
        got.clear()
        act()
        assertEquals(what, actions.toList(), got)
    }

    @Test fun aFingerAlreadyDownIsLetGoOnceAndLiftsToNothing() {
        for ((what, cover) in listOf<Pair<String, (Boolean) -> Unit>>("photos" to { behind.covered = it }, "black" to { behind.dark = it })) {
            gets(what, ACTION_DOWN, ACTION_MOVE, ACTION_CANCEL) { touch(ACTION_DOWN, ACTION_MOVE); cover(true); touch(ACTION_MOVE, ACTION_UP) }
            gets("$what: a new finger, on whatever takes it there", ACTION_DOWN, ACTION_UP) { touch(ACTION_DOWN, ACTION_UP) }
            gets("$what go: nothing of the old one comes back") { cover(false) }
        }
    }

    @Test fun oneThatLiftedBeforeIsNobodysToEnd() = gets("a whole tap", ACTION_DOWN, ACTION_UP) { touch(ACTION_DOWN, ACTION_UP); behind.covered = true }

    /** Lifted after the photos went again: still the touch that ended. */
    @Test fun itStaysEndedThoughThePhotosGoBeforeItLifts() =
        gets("ended", ACTION_DOWN, ACTION_CANCEL) { touch(ACTION_DOWN); behind.covered = true; behind.covered = false; touch(ACTION_MOVE, ACTION_UP) }

    /** A shard's gesture opens its full screen, and a button's click the black: from within the event. */
    @Test fun whatCoversThePageFromWithinATouchLetsThatEventFinish() {
        gets("the move first", ACTION_DOWN, ACTION_MOVE, ACTION_CANCEL) { touch(ACTION_DOWN); touch(ACTION_MOVE) { behind.covered = true }; touch(ACTION_UP) }
        behind.covered = false
        gets("the lift was the last of it", ACTION_DOWN, ACTION_UP) { touch(ACTION_DOWN); touch(ACTION_UP) { behind.dark = true } }
    }

    /** Somebody in a shard's full screen: hearing again that the page is covered isn't news. */
    @Test fun saidTwiceItEndsNothingMore() {
        for (cover in listOf<() -> Unit>({ behind.covered = true }, { behind.dark = true })) {
            cover()
            gets("the finger there goes on", ACTION_DOWN, ACTION_MOVE, ACTION_UP) { touch(ACTION_DOWN); cover(); touch(ACTION_MOVE, ACTION_UP) }
        }
    }

    /** An activity started over in the dark: the black is there before its page. */
    @Test fun aPageThatComesWhenItsCoveredIsHiddenToo() {
        val next = View(RuntimeEnvironment.getApplication()).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
        shown = null
        behind.dark = true
        shown = page
        behind.hide()
        assertEquals("the first", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.importantForAccessibility)
        shown = next
        behind.hide()
        assertEquals("another in its place", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, next.importantForAccessibility)
        assertEquals("the one that went, as it was", View.IMPORTANT_FOR_ACCESSIBILITY_YES, page.importantForAccessibility)
        behind.dark = false
        assertEquals("and in sight", View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, next.importantForAccessibility)
    }

    @Test fun talkBackHasThePageAgainOnceNothingCoversIt() {
        fun tree() = page.importantForAccessibility
        behind.covered = true
        behind.dark = true
        behind.covered = false
        assertEquals("still under the black", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, tree())
        behind.dark = false
        assertEquals("as it was", View.IMPORTANT_FOR_ACCESSIBILITY_YES, tree())
    }
}
