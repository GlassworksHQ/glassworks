/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.PopupWindow
import dev.glassworks.engine.DialogInput
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoItemEditDialog
import dev.glassworks.engine.vitro.cards.asksForInput
import dev.glassworks.engine.vitro.cards.keepPanelFullscreen
import dev.glassworks.engine.vitro.cards.showLightColorInput
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A dialog's touches and keys go by the activity first: they keep the screen on, or wake it and do no more (#4119). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w960dp-h480dp")
class DialogInputTest {
    class Panel : Activity(), DialogInput {
        val touches = ArrayList<Int>()
        val keys = ArrayList<Int>()

        /** The panel is dark: the activity keeps what comes. */
        var dark = false
        override fun takesDialogTouch(ev: MotionEvent): Boolean { touches += ev.actionMasked; return dark }
        override fun takesDialogKey(event: KeyEvent): Boolean { keys += event.keyCode; return dark }
        var typed = 0
        override fun typed() { typed++ }
    }

    @After fun tearDown() = HaConfirmDialog.forget()

    private fun touch(at: (MotionEvent) -> Unit, action: Int, x: Float = 5f, y: Float = 5f) =
        MotionEvent.obtain(0, 0, action, x, y, 0).let { at(it); it.recycle() }

    private fun panel() = Robolectric.buildActivity(Panel::class.java).setup().get()

    @Test
    fun aFingerAndAKeyInADialogGoByTheActivity() {
        val panel = panel()
        // As a card's own context: the activity's, wrapped.
        HaConfirmDialog.ask(testContext(ContextThemeWrapper(panel, 0)), ActionConfig(action = "toggle"), ActionConfirmation(text = "Sure?")) {}
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        val window = HaConfirmDialog.lastShown!!.window!!.callback
        val all = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)
        all.forEach { touch({ e -> window.dispatchTouchEvent(e) }, it) }
        assertEquals(all, panel.touches)
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
        assertEquals(listOf(KeyEvent.KEYCODE_TAB), panel.keys)
    }

    /** A code's field in a dialog, its context a card's own (#4190). */
    @Test
    fun whatSomebodyTypesInADialogGoesToTheActivityToo() {
        val panel = panel()
        HaCodeDialog.ask(testContext(ContextThemeWrapper(panel, 0)), "text", "Disarm") {}
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        val field = HaCodeDialog.lastView!!.codeInput
        field.setText("12")
        assertEquals("the app's own text", 0, panel.typed)
        field.setSelection(2)
        field.onCreateInputConnection(EditorInfo())!!.commitText("3", 1)
        assertEquals("123", field.text.toString())
        assertEquals(1, panel.typed)
        HaCodeDialog.lastShown!!.dismiss()
    }

    @Test
    fun aTouchThatWakesThePanelReachesNothingInTheDialog() {
        val panel = panel()
        val got = ArrayList<Int>()
        val content = object : FrameLayout(panel) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean { got += ev.actionMasked; return true }
        }
        val dialog = Dialog(panel, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(content)
        dialog.window!!.keepPanelFullscreen(panel)
        dialog.window!!.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        fun tap() = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach {
            touch({ e -> dialog.window!!.callback.dispatchTouchEvent(e) }, it, 200f, 200f)
        }
        panel.dark = true
        tap()
        assertEquals("it can't unlock a door", emptyList<Int>(), got)
        panel.dark = false
        tap()
        assertEquals("the next one gets there", listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), got)
        dialog.dismiss()
    }

    /** Where people type longest: the panel hears of a finger in both, or it would sleep or go back to its start page under them. */
    @Test
    fun aFingerInACodeOrAToDoGoesByTheActivity() {
        val panel = panel()
        HaCodeDialog.ask(testContext(panel), "text", "Unlock") {}
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        val code = HaCodeDialog.lastShown!!
        assertTrue(TodoItemEditDialog(testContext(panel), "todo.home", TodoItem("a", "Milk", false), 127, {}, {}).show())
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        val toDo = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        for (dialog in listOf(code, toDo)) {
            panel.touches.clear()
            touch({ e -> dialog.window!!.callback.dispatchTouchEvent(e) }, MotionEvent.ACTION_DOWN)
            assertEquals(listOf(MotionEvent.ACTION_DOWN), panel.touches)
            dialog.dismiss()
        }
    }

    /** The color input is Android's own dialog, and has no part in the panel's fullscreen ([keepPanelFullscreen]). */
    @Test
    fun theColorInputsTouchesGoByItToo() {
        val panel = panel()
        val dialog = showLightColorInput(testContext(panel), 0xFF0000) {}
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        touch({ e -> dialog.window!!.callback.dispatchTouchEvent(e) }, MotionEvent.ACTION_DOWN)
        assertEquals(listOf(MotionEvent.ACTION_DOWN), panel.touches)
        dialog.dismiss()
    }

    @Test
    fun aWindowAskedTwiceCountsATouchOnce() {
        val panel = panel()
        val dialog = Dialog(panel)
        dialog.setContentView(View(panel))
        dialog.show()
        repeat(2) { dialog.window!!.asksForInput(panel) }
        touch({ e -> dialog.window!!.callback.dispatchTouchEvent(e) }, MotionEvent.ACTION_DOWN)
        dialog.window!!.callback.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
        assertEquals(1, panel.touches.size)
        assertEquals(1, panel.keys.size)
        dialog.dismiss()
    }

    @Test
    fun aMenusTouchesGoByItToo() {
        val panel = panel()
        val popup = PopupWindow(View(panel), 100, 100, true)
        popup.asksForInput(ContextThemeWrapper(panel, 0))
        panel.setContentView(View(panel))
        ShadowLooper.idleMainLooper()
        popup.showAtLocation(panel.window.decorView, 0, 0, 0)
        val root = popup.contentView.rootView
        touch({ e -> root.dispatchTouchEvent(e) }, MotionEvent.ACTION_DOWN)
        touch({ e -> root.dispatchTouchEvent(e) }, MotionEvent.ACTION_OUTSIDE)
        assertEquals("one beside it isn't on it", listOf(MotionEvent.ACTION_DOWN), panel.touches)
        popup.dismiss()
    }
}
