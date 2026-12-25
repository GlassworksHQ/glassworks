/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.lang.ref.WeakReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Two things over one page, that close in either order: the finder and the loading screen under it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HushTest {
    private val page = FrameLayout(RuntimeEnvironment.getApplication()).apply { descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS }
    private fun state() = page.importantForAccessibility to page.descendantFocusability
    private val loud = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO to ViewGroup.FOCUS_AFTER_DESCENDANTS
    private val quiet = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS to ViewGroup.FOCUS_BLOCK_DESCENDANTS

    @Test fun itSpeaksAgainOnlyOnceBothAreGoneInEitherOrder() {
        for (loadingFirst in listOf(true, false)) {
            val loading = Hush(listOf(page), focus = false)
            assertEquals("the loading screen leaves the focus alone", quiet.first to loud.second, state())
            val finder = Hush(listOf(page))
            assertEquals(quiet, state())
            (if (loadingFirst) loading else finder).end()
            assertEquals(if (loadingFirst) quiet else quiet.first to loud.second, state())
            (if (loadingFirst) finder else loading).end()
            assertEquals("loading first: $loadingFirst", loud, state())
        }
    }

    /** Android destroys a screen with something open over it, and nobody ends that. */
    @Test fun oneThatNobodyEndsKeepsNothing() {
        fun forgotten() = WeakReference(FrameLayout(RuntimeEnvironment.getApplication()).also { Hush(listOf(it)) })
        val view = forgotten()
        repeat(50) { if (view.get() != null) { System.gc(); Thread.sleep(20) } }
        assertNull("the view, and its whole screen with it", view.get())
    }

    @Test fun endingTwiceChangesNothing() {
        val a = Hush(listOf(page)); val b = Hush(listOf(page))
        a.end(); a.end()
        assertEquals(quiet, state())
        b.end()
        assertEquals(loud, state())
    }
}
