/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Assist's page stays out of sight until its dialog shows: never a black screen, and never one nobody gets away from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class AssistCoverTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
    private val native = View(activity).apply { translationZ = HandoffCurtain.NATIVE_Z }
    private val container = FrameLayout(activity).apply { addView(native, FrameLayout.LayoutParams(600, 400)) }
    private val page = View(activity)
    private var covering = 0
    private var cancelled = 0
    private var cover = newCover()

    /** Each opening of Assist has its own. */
    private fun newCover() = AssistCover(container, page, Handler(Looper.getMainLooper()), { HandoffLook(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF444444.toInt()) },
        { "Assist" }, { covering++ }, { cancelled++ })

    init { activity.setContentView(container) }

    private fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private val onTop get() = (0 until container.childCount).map(container::getChildAt).filter { it !== cover.veil && it !== cover.wayBack }.maxByOrNull { it.z } === page

    @Test
    fun aQuickPageComesWithItsDialogAndNoVeil() {
        cover.start()
        assertTrue("it can load, under the dashboard", page.parent === container && !onTop)
        after(100)
        cover.reveal()
        assertTrue(onTop)
        assertNull(cover.veil)
        assertEquals("the dashboard rests", 1, covering)
    }

    @Test
    fun aSlowerOneSaysAssistIsOpeningWithACancel() {
        cover.start()
        after(600)
        val veil = cover.veil!!
        assertTrue("" + veil.label.text, "Assist" in veil.label.text)
        assertFalse(onTop)
        assertEquals(View.INVISIBLE, veil.cancel.visibility)
        after(HandoffCurtain.CANCEL_AFTER_MS)
        assertEquals(View.VISIBLE, veil.cancel.visibility)
        veil.cancel.performClick()
        assertEquals(1, cancelled)
        cover.reveal()
        after(600)
        assertTrue(onTop)
        assertNull("gone for good", cover.veil)
        assertNull("its dialog has its own", cover.wayBack)
    }

    @Test
    fun aPageThatNeverAnswersShowsWithAWayBack() {
        cover.start()
        after(HandoffCurtain.CAP_MS + 600)
        assertTrue(onTop)
        val close = cover.wayBack
        assertNotNull(close)
        assertTrue("over the page", close!!.z > page.z)
        close.performClick()
        assertEquals(1, cancelled)
        cover.reveal()
        assertNull("the dialog came after all", cover.wayBack)
    }

    /** Keys and TalkBack reach neither the dashboard nor the page under "Opening", and the dashboard not under Assist either. */
    @Test
    fun nothingUnderItTakesTheFocusOrIsReadOut() {
        fun hidden(v: View) = v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        for (v in listOf(native, page)) { v.isFocusable = true; v.isFocusableInTouchMode = true }
        for (wait in listOf(100L, 600L, HandoffCurtain.CAP_MS + 600)) {
            cover = newCover()
            assertTrue(native.requestFocus())
            cover.start()
            assertFalse("from the start", native.isFocused || native.requestFocus() || page.requestFocus())
            assertTrue(hidden(native) && hidden(page))
            after(wait)
            cover.reveal()
            after(600)
            assertTrue("$wait: Assist can be used", !hidden(page) && page.requestFocus())
            assertTrue("$wait: the dashboard under it can't", hidden(native) && !native.requestFocus())
            cover.end()
            assertFalse("$wait", hidden(native))
            assertTrue("$wait: the focus is back where it was", native.isFocused)
        }
        cover = newCover()
        cover.start()
        after(600)
        cover.end()
        assertTrue("called off", !hidden(native) && !hidden(page) && native.isFocusable && page.isFocusable)
    }

    @Test
    fun closingItLeavesNothingBehindAtAnyTime() {
        for (wait in listOf(0L, 300L, HandoffCurtain.CAP_MS + 600)) {
            cover.start()
            after(wait)
            cover.end()
            after(HandoffCurtain.CAP_MS * 2)
            assertEquals("after $wait ms", 1, container.childCount)
        }
    }
}
