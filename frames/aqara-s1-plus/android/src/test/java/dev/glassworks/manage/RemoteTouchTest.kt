/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A browser's gesture on the panel ([RemoteTouch]): as a finger would make it, and never against one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RemoteTouchTest {
    private val seen = ArrayList<String>()
    private val target = object : View(Robolectric.buildActivity(Activity::class.java).setup().get()) {
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            seen += "${MotionEvent.actionToString(e.actionMasked).removePrefix("ACTION_")} ${e.x.toInt()},${e.y.toInt()} ${e.eventTime - e.downTime}"
            return true
        }
    }.apply { layout(0, 0, 1001, 501) }
    private var refused: String? = null
    private val touch = RemoteTouch(target, { refused })
    private val answers = ArrayList<String?>()

    private fun play(g: String) = touch.play(ManageRemote.Gesture.read(g)!!) { answers += it }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun aTapIsDownAndUpAMomentLater() {
        play("0.5,0.5,0")
        assertTrue("not over yet", answers.isEmpty())
        pass(100)
        assertEquals(listOf("DOWN 500,250 0", "UP 500,250 60"), seen)
        assertEquals(listOf<String?>(null), answers)
    }

    /** An entity's details are on the page, opened from afar perhaps: Back leaves them, and nothing else gets through. */
    @Test fun somethingPrivateOnThePageTakesOnlyBack() {
        fun on(own: Boolean = false, page: Boolean = false, lit: Boolean = true) = RemoteView(inControl = true, ownPrivate = own, pagePrivate = page, lit = lit, front = true)
        val private = on(page = true).refuses()!!
        assertTrue(private, "Back closes an entity's details" in private)
        val keys = PanelScreen.Key.entries
        assertTrue("the dashboard takes them all", (keys + null).all { on().refuses(it) == null })
        assertEquals(mapOf(PanelScreen.Key.BACK to null) + (keys - PanelScreen.Key.BACK).associateWith { private }, keys.associateWith { on(page = true).refuses(it) })
        assertTrue("the panel's own menu takes none, Back neither", (keys + null).all { on(own = true).refuses(it) == private && on(own = true, page = true).refuses(it) == private })
        assertTrue("nor does a dark screen", on(page = true, lit = false).refuses(PanelScreen.Key.BACK).let { it != null && it != private })
    }

    @Test fun aSwipeKeepsItsPace() {
        play("0,1,0;0.5,0.5,100;1,0,250")
        pass(120)
        assertEquals(listOf("DOWN 0,500 0", "MOVE 500,250 100"), seen)
        pass(200)
        assertEquals("UP 1000,0 250", seen.last())
    }

    @Test fun aFingerOnTheScreenEndsItAndHoldsTheNextOff() {
        play("0.5,0.5,0;0.5,0.5,2000")
        pass(500)
        touch.finger(down = true)
        assertEquals("CANCEL 500,250 500", seen.last())
        assertEquals(1, answers.size)
        assertTrue(answers.single()!!.contains("Someone is using the panel"))
        pass(3_000)
        assertEquals("nothing of it is left", 2, seen.size)
        play("0.1,0.1,0")
        assertEquals("not while it's still down, however long", 2, seen.size)
        touch.finger(down = false)
        pass(2_000)
        play("0.1,0.1,0")
        assertEquals("nor right after it lifts", 2, seen.size)
        pass(1_100)
        play("0.1,0.1,0")
        pass(100)
        assertNull(answers.last())
    }

    /** A swipe that opens the panel's settings menu stops there: the menu gets no touch. */
    @Test fun whatThePanelKeepsForItselfGetsNoneOfIt() {
        refused = "It shows its settings."
        play("0.5,0.5,0")
        assertTrue(seen.isEmpty())
        assertEquals(listOf<String?>("It shows its settings."), answers)
        refused = null
        play("0.5,0.5,0;0.6,0.5,100;0.7,0.5,200")
        pass(110)
        refused = "It shows its settings."
        pass(500)
        assertEquals(listOf("DOWN 500,250 0", "MOVE 600,250 100", "CANCEL 600,250 200"), seen)
        assertEquals("It shows its settings.", answers.last())
        assertEquals(2, answers.size)
    }

    /** Stop at the panel, or the browser's session over: a finger held down lets go without pressing what's under it. */
    @Test fun controlThatEndsLetsGoOfTheGesture() {
        play("0.5,0.5,0;0.5,0.5,9000")
        pass(500)
        touch.release()
        assertEquals("CANCEL 500,250 500", seen.last())
        pass(10_000)
        assertEquals(2, seen.size)
        assertTrue(answers.single()!!.contains("has ended"))
    }

    @Test fun theLiftIsHeldBackToo() {
        play("0.5,0.5,0")
        refused = "It shows its settings."
        pass(100)
        assertEquals(listOf("DOWN 500,250 0", "CANCEL 500,250 60"), seen)
    }

    @Test fun oneGestureAtATime() {
        play("0.5,0.5,0;0.5,0.5,1000")
        play("0.1,0.1,0")
        assertEquals(1, answers.size)
        pass(1_100)
        assertEquals(listOf("DOWN 500,250 0", "MOVE 500,250 1000", "UP 500,250 1000"), seen)
    }
}
