/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.page

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The return when idle doesn't load one page over and over ([IdleReturn]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class IdleReturnTest {
    private val base = "http://192.0.2.10:8123"
    private val root = "$base/"
    private val idle = IdleReturn()

    @Test fun `a return that ends on another page than its aim isn't tried again from there`() {
        assertTrue(idle.opens("$base/history", root, "$base/map"))
        idle.landed("$base/calendar?external_auth=1")
        assertFalse(idle.opens("$base/calendar", root, "$base/map"))
        // Somebody went on from there: that's another page to come back from.
        assertTrue(idle.opens("$base/calendar/week", root, "$base/map"))
        idle.landed("$base/calendar")
        assertFalse(idle.opens("$base/calendar", root, "$base/map"))
    }

    @Test fun `another aim is worth another return from the same page`() {
        assertTrue(idle.opens("$base/history", root, "$base/map"))
        idle.landed("$base/calendar")
        assertTrue("the default changed", idle.opens("$base/calendar", root, "$base/dashboard-wall"))
        idle.landed("$base/calendar")
        assertTrue("the panel's dashboard did", idle.opens("$base/calendar", "$base/dashboard-hall", "$base/dashboard-wall"))
    }

    @Test fun `a return that never got anywhere is tried again`() {
        assertTrue(idle.opens("$base/history", root, "$base/map"))
        assertTrue(idle.opens("$base/history", root, "$base/map"))
    }

    @Test fun `on the starting view there is nothing to return to`() {
        assertFalse(idle.opens("$base/dashboard-wall/living", root, "$base/dashboard-wall/living"))
    }
}
