/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.KeyEvent
import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.ACTION_UP
import android.view.KeyEvent.KEYCODE_ENTER
import android.view.KeyEvent.KEYCODE_ESCAPE
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What takes every touch is also all that can be read, have the focus or hear a key, until it's gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class TopLayerTest {
    private class Cover(context: Context, height: Float) : FrameLayout(context), CoversScreen {
        override var coversScreen = false
        override var hidesBehind = false
        val heard = ArrayList<Int>()
        override fun takesKey(event: KeyEvent) = true.also { heard += event.action }
        init { elevation = height }
        val pane = object : PaneOverlay {
            override val view: View get() = this@Cover
            override val layoutParams = LayoutParams(-1, -1)
        }
    }

    private class Extensions : PanelExtensions.Layer {
        override var hidesBelow: Float? = null
        override fun bindIdle(prefs: KioskPrefs) = Unit
        override fun pause() = Unit
        override fun dismiss() = Unit
        override fun consume(action: Int) = false
        override fun back() = false
        override fun languageChanged() = Unit
        override fun detach() = Unit
    }

    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private fun button() = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
    private val page = button()
    private val answer = button()
    private val call = FrameLayout(activity).apply { elevation = 8f; addView(answer, 10, 10) }
    private val notes = Cover(activity, 14f)
    private val assist = Cover(activity, 16f)
    private val first = button()
    private val settings = FrameLayout(activity).apply { elevation = 24f; visibility = View.GONE; addView(first, 10, 10) }
    private val dot = View(activity).apply { elevation = 30f } // the camera's
    private val extensions = Extensions()
    private val root = FrameLayout(activity).apply { for (v in listOf(page, call, notes, assist, settings, dot)) addView(v, FrameLayout.LayoutParams(-1, -1)) }
    private val top = TopLayer(root, { listOf(notes.pane, assist.pane) }, { extensions }, { settings.takeIf { it.visibility == View.VISIBLE } })

    init {
        activity.setContentView(root)
        root.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 480, 480)
        page.requestFocus()
    }

    private fun key(action: Int, code: Int = KEYCODE_ENTER, repeat: Int = 0) = top.takesKey(KeyEvent(0, 0, action, code, repeat))

    @Test fun aLayerOnItsWayOutStillTakesTheKeysAndTheirReleases() {
        assertFalse("nothing over the page", key(ACTION_DOWN) || key(ACTION_UP))
        assist.coversScreen = true
        assist.hidesBehind = true
        assertTrue(key(ACTION_DOWN, KEYCODE_ESCAPE))
        assist.coversScreen = false // it closes
        assertTrue(key(ACTION_UP, KEYCODE_ESCAPE))
        assertTrue("another key while it can still be seen", key(ACTION_DOWN))
        assertEquals(listOf(ACTION_DOWN, ACTION_UP, ACTION_DOWN), assist.heard)
        assist.hidesBehind = false
        assertTrue("gone: the release is for nobody", key(ACTION_UP))
        assertEquals(3, assist.heard.size)
        assertFalse("and the next key is the page's", key(ACTION_DOWN) || key(ACTION_UP))
    }

    @Test fun aKeyIsLetGoWhereItWasPressed() {
        assertFalse(key(ACTION_DOWN))
        assist.hidesBehind = true
        assertTrue("it presses nothing again under it", key(ACTION_DOWN, repeat = 1))
        assertFalse(key(ACTION_UP))
        assertEquals(emptyList<Int>(), assist.heard)
    }

    @Test fun theTopmostOneHearsItAndNoneUnderAMenu() {
        notes.coversScreen = true
        assist.hidesBehind = true
        key(ACTION_DOWN)
        assertEquals(0 to 1, notes.heard.size to assist.heard.size)
        settings.visibility = View.VISIBLE
        key(ACTION_DOWN)
        assertEquals(0 to 1, notes.heard.size to assist.heard.size)
    }

    /** What a menu lies over is covered by it: the focus goes to the menu, and nothing under it is read. */
    @Test fun aMenuOverALayerIsWhatTheFocusGoesTo() {
        for (under in listOf({ extensions.hidesBelow = call.z }, { notes.hidesBehind = true })) {
            extensions.hidesBelow = null
            under()
            settings.visibility = View.GONE
            assertEquals(settings in arrayListOf(settings as View, page).also(top::keepReachable), true)
            settings.visibility = View.VISIBLE
            for (from in listOf(page, answer)) {
                from.requestFocus()
                assertTrue(key(ACTION_DOWN) && key(ACTION_UP))
                assertTrue("from $from to ${root.findFocus()}", first.isFocused)
                assertFalse("now it's the button's", key(ACTION_DOWN) || key(ACTION_UP))
            }
            assertEquals(listOf(settings, dot), arrayListOf(page, call, notes, assist, settings, dot).also(top::keepReachable))
        }
        settings.visibility = View.GONE
        notes.hidesBehind = false
        answer.requestFocus()
        assertFalse("closed: the call's own again", key(ACTION_DOWN) || key(ACTION_UP))
    }

    @Test fun underACallNothingIsReachedAndTheFirstKeyOnlyMovesTheFocusToIt() {
        fun reachable() = arrayListOf(page, answer, notes as View).also(top::keepReachable)
        assertEquals(listOf(page, answer, notes), reachable())
        extensions.hidesBelow = call.z
        assertEquals(listOf(answer, notes), reachable())
        assertTrue(key(ACTION_DOWN))
        assertTrue("and not its release on the button", key(ACTION_UP))
        assertTrue(answer.isFocused && !page.isFocused)
        assertFalse("now it's the button's", key(ACTION_DOWN) || key(ACTION_UP))
        page.requestFocus()
        assertFalse("Esc is Back", key(ACTION_DOWN, KEYCODE_ESCAPE))
        assertTrue(answer.isFocused)
        page.requestFocus()
        assertFalse("the volume", key(ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(page.isFocused)
    }
}
