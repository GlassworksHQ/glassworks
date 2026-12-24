/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import dev.glassworks.engine.DialogInput
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.asksForInput
import dev.glassworks.engine.vitro.data.HaText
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
@Config(sdk = [23, 34], application = Application::class)
class DialogInputTest {
    class Panel : Activity(), DialogInput {
        val touches = ArrayList<Int>()
        val keys = ArrayList<Int>()

        /** The panel is dark: the activity keeps what comes. */
        var dark = false
        override fun takesDialogTouch(ev: MotionEvent): Boolean { touches += ev.actionMasked; return dark }
        override fun takesDialogKey(event: KeyEvent): Boolean { keys += event.keyCode; return dark }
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

    @Test
    fun aTouchThatWakesThePanelConfirmsNothing() {
        val panel = panel()
        var ran = 0
        HaConfirmDialog.ask(testContext(panel), ActionConfig(action = "toggle"), ActionConfirmation(text = "Unlock the door?")) { ran++ }
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        val dialog = HaConfirmDialog.lastShown!!
        val root = dialog.window!!.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 480)
        val ok = all(root).filterIsInstance<TextView>().single { it.text.toString() == HaText.ui("ui.common.ok") }
        val at = IntArray(2).also(ok::getLocationInWindow)
        fun tap() = listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEach {
            touch({ e -> dialog.window!!.callback.dispatchTouchEvent(e) }, it, at[0] + ok.width / 2f, at[1] + ok.height / 2f)
            ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        }
        panel.dark = true
        tap()
        assertEquals(0, ran)
        assertTrue(dialog.isShowing)
        panel.dark = false
        tap()
        assertEquals("the next one does", 1, ran)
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

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
}
