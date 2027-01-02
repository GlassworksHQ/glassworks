/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.TypingField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.roundToInt

/** The field somebody types in shows above the keyboard, and the page is where it was once that's gone. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp")
class FieldAboveKeyboardTest(private val density: Float) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}x")
        fun densities() = listOf(1f, 1.33f, 1.5f, 2f, 2.625f)
    }

    private val activity: Activity by lazy {
        RuntimeEnvironment.setQualifiers("+${(density * 160).roundToInt()}dpi")
        Robolectric.buildActivity(Activity::class.java).setup().visible().windowFocusChanged(true).get()
    }
    private val dp get() = activity.resources.displayMetrics.density
    private fun px(css: Int) = (css * dp).roundToInt()
    private val height get() = px(480)
    private val keyboard get() = px(300)
    private lateinit var frame: TouchedFrame
    private lateinit var scroll: ScrollView
    private val rows = ArrayList<TypingField>()
    private var layouts = 0

    /** A header over a list of [count] fields, 60 px each, in a page 480 px high. */
    private fun page(count: Int) {
        rows.clear()
        frame = TouchedFrame(activity)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        repeat(count) { rows += TypingField(activity).also { f -> list.addView(f, LinearLayout.LayoutParams(px(300), px(60))) } }
        scroll = ScrollView(activity).apply { addView(list, FrameLayout.LayoutParams(px(300), FrameLayout.LayoutParams.WRAP_CONTENT)) }
        val column = object : LinearLayout(activity) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { layouts++; super.onLayout(changed, l, t, r, b) }
        }.apply { orientation = LinearLayout.VERTICAL }
        column.addView(View(activity), LinearLayout.LayoutParams(px(300), px(56)))
        column.addView(scroll, LinearLayout.LayoutParams(px(300), 0, 1f))
        frame.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        activity.setContentView(frame, android.view.ViewGroup.LayoutParams(px(300), height))
        ShadowLooper.idleMainLooper()
        // All of the window, as a wall panel's page is.
        frame.measure(View.MeasureSpec.makeMeasureSpec(px(300), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, px(300), height)
        layouts = 0
    }

    /** The keyboard covers [px] of the page, whatever lies under the page in the test's window. */
    private fun keyboard(px: Int) {
        val at = IntArray(2).also(frame::getLocationInWindow)
        val under = frame.rootView.height - at[1] - frame.height
        frame.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (px > 0) px + under else 0)).build())
        ShadowLooper.idleMainLooper()
    }

    private fun top(v: View): Int {
        val a = IntArray(2).also(v::getLocationInWindow)
        val b = IntArray(2).also(frame::getLocationInWindow)
        return a[1] - b[1]
    }

    private fun assertShows(field: View) {
        assertTrue("its top, ${top(field)}", top(field) >= 0)
        assertTrue("its bottom, ${top(field) + field.height} of ${height - keyboard}", top(field) + field.height <= height - keyboard)
    }

    @Test
    fun theListScrollsAndGoesBack() {
        page(30)
        scroll.scrollTo(0, px(100))
        val field = rows[7]
        field.requestFocus()
        ShadowLooper.idleMainLooper()
        val before = scroll.scrollY
        keyboard(keyboard)
        assertShows(field)
        assertEquals("the header stays", 0, frame.scrollY)
        assertEquals("nothing is laid out for it", 0, layouts)
        keyboard(0)
        assertEquals(before, scroll.scrollY)
    }

    @Test
    fun aPageThatCannotScrollMovesUpAndGoesBack() {
        page(7)
        val field = rows.last()
        field.requestFocus()
        ShadowLooper.idleMainLooper()
        keyboard(keyboard)
        assertShows(field)
        assertTrue(frame.scrollY > 0)
        assertEquals(0, layouts)
        keyboard(0)
        assertEquals(0 to 0, frame.scrollY to scroll.scrollY)
    }

    @Test
    fun theNextFieldAndAHigherKeyboardAreFollowed() {
        page(7)
        rows[6].requestFocus()
        ShadowLooper.idleMainLooper()
        keyboard(px(200))
        keyboard(keyboard)
        assertShows(rows[6])
        rows[0].requestFocus()
        ShadowLooper.idleMainLooper()
        assertShows(rows[0])
        keyboard(0)
        assertEquals(0 to 0, frame.scrollY to scroll.scrollY)
    }

    @Test
    fun aListScrolledByHandMeanwhileStaysThere() {
        page(30)
        rows[7].requestFocus()
        ShadowLooper.idleMainLooper()
        keyboard(keyboard)
        scroll.scrollTo(0, px(700))
        keyboard(0)
        assertEquals(px(700), scroll.scrollY)
    }

    @Test
    fun aFieldThatShowsAnywayMovesNothing() {
        page(30)
        rows[0].requestFocus()
        ShadowLooper.idleMainLooper()
        keyboard(keyboard)
        assertEquals(0 to 0, frame.scrollY to scroll.scrollY)
    }

    @Test
    fun aKeyboardWithNoFieldOfThePagesMovesNothing() {
        page(7)
        keyboard(keyboard)
        assertEquals(0 to 0, frame.scrollY to scroll.scrollY)
    }

    private fun soft() = activity.getSystemService(InputMethodManager::class.java)

    /**
     * The page is [high] CSS px high after a turn. The test's window keeps its size, so the page's bottom stays where it is: the keyboard
     * covers as much of it as before, as one of the same height does in a window that turned.
     */
    private fun turn(high: Int) {
        val down = height - px(high)
        frame.layoutParams = FrameLayout.LayoutParams(px(300), px(high)).apply { topMargin = down }
        ShadowLooper.idleMainLooper()
        assertEquals(down to px(high), frame.top to frame.height)
    }

    private fun assertShowsIn(field: View, high: Int) {
        assertTrue("its top, ${top(field)}", top(field) >= 0)
        assertTrue("its bottom, ${top(field) + field.height} of ${px(high) - keyboard}", top(field) + field.height <= px(high) - keyboard)
    }

    /** The keyboard covers as many px of the page as before, so its height alone says nothing. */
    @Test
    fun aTurnWithTheKeyboardOpenKeepsTheFieldInSight() {
        for ((count, at) in listOf(7 to 6, 30 to 7)) {
            page(count)
            rows[at].requestFocus()
            ShadowLooper.idleMainLooper()
            keyboard(keyboard)
            turn(400)
            assertShowsIn(rows[at], 400)
            turn(700)
            assertShowsIn(rows[at], 700)
            keyboard(0)
            assertEquals("and it goes back", 0, frame.scrollY)
        }
    }

    @Test
    fun aFieldThatGoesTakesTheKeyboardAndThePageAlong() {
        page(7)
        // Or Android hands the focus on to the next one.
        rows.dropLast(1).forEach { it.isFocusable = false }
        rows.last().requestFocus()
        soft().showSoftInput(rows.last(), 0)
        keyboard(keyboard)
        assertTrue(frame.scrollY > 0)
        (rows.last().parent as ViewGroup).removeView(rows.last())
        ShadowLooper.idleMainLooper()
        assertEquals(0 to 0, frame.scrollY to scroll.scrollY)
        assertFalse(shadowOf(soft()).isSoftInputVisible)
    }

    /** What holds the keyboard for a card that's made again after a turn gives up, as the card doesn't come back (TypedFields). */
    @Test
    fun aHoldThatGivesUpAfterATurnClosesTheKeyboard() {
        page(7)
        rows.last().requestFocus()
        soft().showSoftInput(rows.last(), 0)
        keyboard(keyboard)
        val hold = object : View(activity) {
            init { isFocusable = true; isFocusableInTouchMode = true }
            override fun onCheckIsTextEditor() = true
        }
        frame.addView(hold, 10, 10)
        ShadowLooper.idleMainLooper()
        assertTrue(hold.requestFocus())
        rows.forEach { it.isFocusable = false }
        turn(400)
        assertTrue("held", shadowOf(soft()).isSoftInputVisible)
        frame.removeView(hold)
        ShadowLooper.idleMainLooper()
        assertFalse(shadowOf(soft()).isSoftInputVisible)
        assertEquals(0, frame.scrollY)
    }

    /** A web page's field, or one of a screen over the dashboard. */
    @Test
    fun aKeyboardSomebodyElseOpenedStaysOpen() {
        page(7)
        val other = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        val second = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        frame.addView(other, 10, 10)
        frame.addView(second, 10, 10)
        ShadowLooper.idleMainLooper()
        other.requestFocus()
        soft().showSoftInput(other, 0)
        keyboard(keyboard)
        second.requestFocus()
        ShadowLooper.idleMainLooper()
        turn(400)
        assertTrue(shadowOf(soft()).isSoftInputVisible)
    }
}
