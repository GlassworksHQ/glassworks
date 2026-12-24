/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import dev.glassworks.engine.DialogInput
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A dialog's window tells the activity that somebody uses it, so the screen stays on (#4119). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class DialogInputTest {
    class Panel : Activity(), DialogInput {
        var told = 0
        override fun onDialogInput() { told++ }
    }

    @After fun tearDown() = HaConfirmDialog.forget()

    @Test
    fun aFingerOrAKeyInADialogIsTold() {
        val panel = Robolectric.buildActivity(Panel::class.java).setup().get()
        // As a card's own context: the activity's, wrapped.
        HaConfirmDialog.ask(testContext(ContextThemeWrapper(panel, 0)), ActionConfig(action = "toggle"), ActionConfirmation(text = "Sure?")) {}
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        val dialog = HaConfirmDialog.lastShown!!
        assertTrue(dialog.isShowing)
        val window = dialog.window!!.callback
        fun touch(action: Int) = MotionEvent.obtain(0, 0, action, 5f, 5f, 0).let { window.dispatchTouchEvent(it); it.recycle() }
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_MOVE)
        touch(MotionEvent.ACTION_UP)
        assertEquals("once a touch", 1, panel.told)
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB))
        assertEquals("once a key", 2, panel.told)
    }
}
