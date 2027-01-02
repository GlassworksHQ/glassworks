/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A window too low for four rows of keys (a split screen on a phone on its side): the PIN pad scrolls, by finger, remote and TalkBack. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w640dp-h170dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PinScrollTest {
    @Before fun inter() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
    }

    private val app = RuntimeEnvironment.getApplication()

    private fun pad(w: Int = 640, h: Int = 170): PinPad {
        val lock = PinLock(app.getSharedPreferences("pin-scroll", 0)).apply { set("2580") }
        val pad = Robolectric.buildActivity(Activity::class.java).setup().get().let { a -> PinPad(a).also(a::setContentView) }
        pad.ask(lock, null, home = true, opened = {}, canceled = {})
        ShadowLooper.idleMainLooper()
        pad.lay(w, h)
        return pad
    }

    private fun PinPad.lay(w: Int, h: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun PinPad.key(name: String) = List(childCount) { getChildAt(it) }.first { (it as? TextView)?.text?.toString() == name || it.contentDescription == name }
    private fun PinPad.shows(v: View) = v.top >= scrollY && v.bottom <= scrollY + height

    @Test fun theLastRowIsReachedByScrolling() {
        for (scale in listOf(1f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val pad = pad()
            val zero = pad.key("0")
            assertTrue("$scale: a key a finger finds", zero.width >= 40 && zero.height >= 40)
            assertFalse("$scale: below the window at first", pad.shows(zero))
            assertTrue("$scale: it scrolls", pad.canScrollVertically(1))
            drag(pad, 150f, 20f)
            drag(pad, 150f, 20f)
            assertTrue("$scale: reached with a finger", pad.shows(zero))
            assertFalse(pad.canScrollVertically(1))
        }
    }

    private fun drag(pad: PinPad, from: Float, to: Float) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 320f, y, 0).let { pad.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, from)
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, from + (to - from) * i / 6)
        send(MotionEvent.ACTION_UP, to)
    }

    /** A remote goes from key to key: each comes onto the glass, from the other end of the pad. */
    @Test fun aRemoteBringsTheKeyItIsOnIntoView() {
        val pad = pad()
        val ends = listOf(0, pad.scrollRange)
        for (name in (1..9).map { "$it" } + "0") {
            val key = pad.key(name).apply { isFocusableInTouchMode = true }
            val from = ends.filter { pad.scrollTo(0, it); !pad.shows(key) }
            assertEquals("$name: off the glass from one end, if it's in the first row or the last", name in listOf("1", "2", "3", "0"), from.isNotEmpty())
            for (y in from.ifEmpty { ends }) {
                pad.clearFocus()
                key.clearFocus()
                pad.scrollTo(0, y)
                assertTrue(key.requestFocus())
                assertTrue("$name is on it", pad.shows(key))
            }
        }
    }

    /** With a layout due the key isn't where it will be: it comes into view after that. */
    @Test fun aKeyFocusedBeforeTheLayoutComesIntoViewWithIt() {
        val pad = pad()
        val zero = pad.key("0").apply { isFocusableInTouchMode = true }
        pad.requestLayout()
        assertTrue(zero.requestFocus())
        pad.lay(640, 170)
        assertTrue(pad.shows(zero))
        pad.scrollTo(0, 0)
        pad.requestLayout()
        pad.lay(640, 170)
        assertEquals("only once: then a finger may scroll away from it", 0, pad.scrollY)
    }

    @Test fun talkBackScrolls() {
        val pad = pad()
        fun actions() = AccessibilityNodeInfo.obtain().also(pad::onInitializeAccessibilityNodeInfo).let { i -> i.isScrollable to i.actionList.map { it.id } }
        val (forward, backward) = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD to AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        actions().let { (scrolls, can) -> assertTrue(scrolls && forward in can && backward !in can) }
        while (forward in actions().second) assertTrue(pad.performAccessibilityAction(forward, null))
        assertTrue(pad.shows(pad.key("0")))
        assertFalse("there's no more", pad.performAccessibilityAction(forward, null))
        assertTrue(pad.performAccessibilityAction(backward, null))
        while (backward in actions().second) pad.performAccessibilityAction(backward, null)
        assertEquals(0, pad.scrollY)
    }

    /** 240 dp take the four rows: a little smaller at normal text size, where nothing scrolls, and a finger's 48 dp with large text. */
    @Test @Config(qualifiers = "w640dp-h240dp-land-mdpi") fun aLittleHigherAllKeysStandOnTheGlass() {
        for (scale in listOf(1f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val pad = pad(640, 240)
            for (d in 0..9) assertTrue("$scale: $d", pad.key("$d").let { it.width >= (if (scale > 1f) 48 else 43) && it.height == it.width && pad.shows(it) })
            assertEquals("$scale: it scrolls", scale > 1f, pad.canScrollVertically(1))
        }
    }

    /** Where everything fits, nothing scrolls. */
    @Test @Config(qualifiers = "w640dp-h480dp-land-mdpi") fun aScreenWithRoomDoesNotScroll() {
        val pad = pad(640, 480)
        drag(pad, 400f, 20f)
        assertEquals(0, pad.scrollY)
        val info = AccessibilityNodeInfo.obtain().also(pad::onInitializeAccessibilityNodeInfo)
        assertFalse(info.isScrollable)
    }
}
