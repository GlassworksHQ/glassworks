/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.app.Application
import android.view.MotionEvent
import dev.glassworks.testing.Fingers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which touches are three fingers going somewhere together, and which stay the page's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThreeFingersTest {
    private val said = ArrayList<String>()
    private var speed = 0f
    private val three = ThreeFingers(slop = 48f, object : ThreeFingers.Said {
        override fun sideways(by: Float) { said += "by ${by.toInt()}" }
        override fun released(by: Float, speed: Float) { said += "released at ${by.toInt()}"; this@ThreeFingersTest.speed = speed }
        override fun lost() { said += "lost" }
        override fun up() { said += "up" }
    })
    private val own = ArrayList<Boolean>()
    private val fingers = Fingers { own += three.onTouch(it) }

    @Test fun togetherToTheRightTheyAreItsOwnFromWhereItsSure() {
        fingers.down(3).move(30f, 0f)
        assertFalse("not sure yet", true in own)
        fingers.move(30f, 0f)
        assertEquals("from here on, and nothing jumps", listOf("by 0"), said)
        assertTrue(own.last())
        fingers.move(100f, 4f)
        assertEquals("by 100", said.last())
        fingers.lift()
        assertEquals("released at 100", said.last())
        assertTrue("to the right: $speed", speed > 0)
        assertTrue("to the last finger", own.last())
        said.clear(); own.clear()
        fingers.down(1).move(200f, 0f).lift()
        assertFalse("the next touch is the page's", true in own)
        assertEquals(emptyList<String>(), said)
    }

    @Test fun toTheLeftToo() {
        fingers.down(3).move(-60f, 0f).move(-200f, 0f).lift()
        assertEquals(listOf("by 0", "by -200", "released at -200"), said)
        assertTrue("$speed", speed < 0)
    }

    @Test fun upIsForAllOfThemAndDownIsThePhones() {
        fingers.down(3).move(3f, -60f)
        assertEquals("at once", listOf("up"), said)
        fingers.move(0f, -100f).lift()
        assertEquals("once", listOf("up"), said)
        assertTrue(own.last())
        said.clear(); own.clear()
        fingers.down(3).move(0f, 60f).move(300f, 0f).lift()
        assertEquals("three down take a screenshot on many phones", emptyList<String>(), said)
        assertFalse(true in own)
    }

    @Test fun oneAndTwoFingersAreThePages() {
        fingers.down(1).move(300f, 0f).lift()
        fingers.down(2).move(300f, 0f).move(0f, -300f).lift()
        fingers.down(4).move(300f, 0f).lift()
        assertEquals(emptyList<String>(), said)
        assertFalse(true in own)
    }

    /** Zooming and turning a map, with a third finger that rests on it or goes another way. */
    @Test fun threeThatDontGoTogetherAreThePages() {
        fingers.down(3).each(floatArrayOf(-150f, 0f, 150f), FloatArray(3))
        fingers.each(floatArrayOf(200f, 0f, 200f), FloatArray(3))
        assertEquals("one rests", emptyList<String>(), said)
        fingers.lift()
        fingers.down(3).each(floatArrayOf(-120f, 260f, 260f), FloatArray(3)).lift()
        assertEquals("one goes back", emptyList<String>(), said)
        assertFalse(true in own)
    }

    /** Three fingers zoom a map, and then push it without lifting: the map's to the end. */
    @Test fun aPinchStaysOneWhereverItGoesNext() {
        fingers.down(3).each(floatArrayOf(-40f, 0f, 40f), FloatArray(3)).move(40f, 0f).move(300f, 0f, steps = 5)
        assertEquals(emptyList<String>(), said)
        assertFalse(true in own)
    }

    @Test fun aFingerAndroidTakesBackIsNobodyLettingGo() {
        fingers.down(3).move(60f, 0f).move(400f, 0f).takeBack()
        assertEquals("lost", said.last())
        fingers.lift()
        assertEquals("lost", said.last())
    }

    @Test fun droppedTheRestOfTheTouchIsForNothing() {
        fingers.down(3).move(60f, 0f)
        three.drop()
        fingers.move(400f, 0f).lift()
        assertEquals(listOf("by 0"), said)
        assertTrue("and not the page's", own.last())
        own.clear()
        fingers.down(3)
        three.drop()
        fingers.move(400f, 0f).lift()
        assertEquals(listOf("by 0"), said)
        assertFalse("before it was sure it's the page's", true in own)
    }

    @Test fun aFourthFingerOrAnotherAppTakesItBack() {
        fingers.down(3).move(60f, 0f).move(50f, 0f).add()
        assertEquals(listOf("by 0", "by 50", "lost"), said)
        fingers.move(100f, 0f).lift()
        assertEquals("lost", said.last())
        assertTrue("still not the page's", own.last())
        said.clear()
        fingers.down(3).move(60f, 0f).cancel()
        assertEquals(listOf("by 0", "lost"), said)
    }

    /** The fingers never land in the same moment: the page may have scrolled a little with the first two. */
    @Test fun theThirdMayComeLate() {
        fingers.down(2).move(20f, 0f).add().move(60f, 0f)
        assertEquals(listOf("by 0"), said)
        assertEquals("the last event alone", 1, own.count { it })
    }
}
