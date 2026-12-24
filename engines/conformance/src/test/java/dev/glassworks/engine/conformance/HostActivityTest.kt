/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.app.Application
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #3030: Android may relaunch the host activity in the middle of a test. On the API 34 emulator it did so a second
 * into `aDashboardLoadStartsPaintsStopsAndIsReady`, while the image's own apps updated (the test package's info
 * changed). The page's view stayed in the destroyed activity, so GeckoView had no window to draw in: no first paint,
 * and the test timed out. The page must move to the new activity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HostActivityTest {
    @Test
    fun aRelaunchKeepsThePageInTheNewActivity() {
        val controller = Robolectric.buildActivity(HostActivity::class.java).setup()
        val first = controller.get()
        val page = View(first)
        first.show(page)
        assertSame(first.root, page.parent)
        controller.recreate()
        val second = controller.get()
        assertTrue("a new activity", second !== first)
        assertSame("the page is in the new activity", second.root, page.parent)
        assertEquals("once", 1, second.root.childCount)
        assertTrue("in its window", page.isAttachedToWindow)
    }

    /** A host that's closed for good forgets its page: the next activity, as in the next test, starts empty. */
    @Test
    fun aFinishedActivityForgetsItsPage() {
        val controller = Robolectric.buildActivity(HostActivity::class.java).setup()
        controller.get().show(View(controller.get()))
        controller.get().finish()
        controller.pause().stop().destroy()
        val next = Robolectric.buildActivity(HostActivity::class.java).setup().get()
        assertEquals(0, next.root.childCount)
    }
}
