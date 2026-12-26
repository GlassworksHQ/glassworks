/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the panel does for a browser ([AppScreen]) holds only while the panel says that a browser controls it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppScreenTest {
    private val did = ArrayList<String>()
    private val screen = AppScreen().apply {
        hands = object : AppScreen.Hands {
            override fun release() { did += "release" }
            override fun touch(gesture: ManageRemote.Gesture, done: (String?) -> Unit) { did += "touch"; done(null) }
            override fun press(key: PanelScreen.Key, done: (String?) -> Unit) { did += key.name; done(null) }
        }
        show = { did += "name $it"; null }
        banner = { who, watches, _ -> did += (if (watches) "watched by " else "banner ") + who; null }
    }
    private val tap = ManageRemote.Gesture.read("0.5,0.5,0")!!
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun withoutTheBannerNoTouchLands() {
        var why: String? = null
        screen.touch(tap) { why = it }
        idle()
        assertTrue(did.isEmpty())
        assertTrue(why!!.contains("has ended"))
        screen.banner = { _, _, _ -> "It can't draw." }
        assertEquals("It can't draw.", screen.controlled("Alex") {})
        assertFalse(screen.inControl)
    }

    /** Stop at the panel while a touch waits for its turn on the main thread: the touch is dropped. */
    @Test fun aTouchAlreadyOnItsWayDoesNothingAfterStop() {
        screen.controlled("Alex") {}
        screen.touch(tap) {}
        screen.controlled(null) {}
        idle()
        assertFalse(did.toString(), "touch" in did)
        assertTrue("and the gesture under way ends", "release" in did)
    }

    /** The name fills the screen, so it would hide who is in control, and Stop. */
    @Test fun theNameNeverCoversWhoIsInControl() {
        assertNull(screen.identify("Kitchen panel"))
        screen.controlled("Alex") {}
        did.clear()
        assertTrue(screen.identify("Kitchen panel")!!.contains("controlling this panel"))
        assertTrue(did.isEmpty())
        screen.controlled(null) {}
        assertNull(screen.identify("Kitchen panel"))
    }

    /** Someone who only watches is announced the same way, and nothing they send lands. */
    @Test fun watchingIsSaidAndTouchesNothing() {
        assertNull(screen.watched("Alex") {})
        assertEquals(listOf("watched by Alex"), did)
        assertTrue(screen.saysWho && !screen.inControl)
        screen.touch(tap) {}
        screen.press(PanelScreen.Key.BACK) {}
        idle()
        assertEquals(listOf("watched by Alex"), did)
        assertTrue(screen.identify("Kitchen panel")!!.contains("watching this panel"))
        // From control to watching: a touch still on its way is dropped.
        screen.controlled("Alex") {}
        screen.touch(tap) {}
        screen.watched("Alex") {}
        idle()
        assertFalse(did.toString(), "touch" in did)
        screen.controlled(null) {}
        assertFalse(screen.saysWho)
    }
}
