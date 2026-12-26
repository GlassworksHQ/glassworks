/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What counts as typing (#4190): what the keyboard does because of somebody, and nothing else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34], application = Application::class)
class TypingTest {
    class Panel : Activity(), DialogInput {
        var typed = 0
        override fun takesDialogTouch(ev: MotionEvent) = false
        override fun takesDialogKey(event: KeyEvent) = false
        override fun typed() { typed++ }
    }

    private val panel = Robolectric.buildActivity(Panel::class.java).setup().get()

    /** Its context is a card's own, wrapped. */
    private val field = TypingField(ContextThemeWrapper(panel, 0)).also { panel.addContentView(it, ViewGroup.LayoutParams(300, 60)); it.requestFocus() }
    private fun keyboard(on: TypingField = field): InputConnection = on.onCreateInputConnection(EditorInfo())!!
    private fun counts(what: String, n: Int, act: () -> Unit) {
        val before = panel.typed
        act()
        assertEquals(what, n, panel.typed - before)
    }

    @Test fun whatSomebodyDoesCountsOnce() {
        val k = keyboard()
        counts("a word", 1) { k.commitText("Milk", 1) }
        counts("one still being composed", 1) { k.setComposingText("Bre", 1) }
        counts("a letter taken back", 1) { k.deleteSurroundingText(1, 0) }
        counts("an emoji taken back", 1) { k.deleteSurroundingTextInCodePoints(1, 0) }
        counts("a key of the keyboard's", 1) { k.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)) }
        counts("Done", 1) { k.performEditorAction(EditorInfo.IME_ACTION_DONE) }
        counts("a suggestion", 1) { k.commitCompletion(CompletionInfo(1, 0, "Milk")) }
        counts("a correction", 1) { k.commitCorrection(CorrectionInfo(0, "Mlik", "Milk")) }
        counts("Paste", 1) { k.performContextMenuAction(android.R.id.paste) }
    }

    /** They have calls of their own from Android 13 on. */
    @Test @Config(sdk = [34])
    fun aTextThatSaysMoreCountsToo() {
        val k = keyboard()
        val more = TextAttribute.Builder().build()
        counts("a word", 1) { k.commitText("Milk", 1, more) }
        counts("one still being composed", 1) { k.setComposingText("Bre", 1, more) }
        counts("a replaced one", 1) { k.replaceText(0, 4, "Bread", 1, more) }
        assertTrue(field.text.toString(), field.text.startsWith("Bread"))
    }

    /** Or an open keyboard would keep a panel awake all night. */
    @Test fun aKeyboardThatsMerelyOpenDoesnt() {
        field.setText("Milk")
        val k = keyboard()
        counts("what it asks and tidies", 0) {
            k.beginBatchEdit()
            k.getTextBeforeCursor(10, 0); k.getTextAfterCursor(10, 0); k.getSelectedText(0)
            k.getExtractedText(ExtractedTextRequest(), 0); k.getCursorCapsMode(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            k.setSelection(2, 2); k.setComposingRegion(0, 4); k.finishComposingText()
            k.requestCursorUpdates(InputConnection.CURSOR_UPDATE_IMMEDIATE)
            k.endBatchEdit()
        }
        assertEquals(0L, field.typedAt)
    }

    @Test fun whatTheAppWritesDoesnt() = counts("by code, a password's too", 0) {
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        field.setText("1234"); field.append("5"); field.text.clear()
    }

    /** A keyboard can go on with the connection it has as another field, or the same one, makes a new one. */
    @Test fun itGoesOnCountingAsTheInputStartsOver() {
        val first = keyboard()
        field.inputType = InputType.TYPE_CLASS_NUMBER
        val again = keyboard()
        val other = TypingField(panel).also { panel.addContentView(it, ViewGroup.LayoutParams(300, 60)); it.requestFocus() }
        counts("the old one, the new one and the next field's", 3) { first.commitText("1", 1); again.commitText("2", 1); keyboard(other).commitText("3", 1) }
        assertEquals("12", field.text.toString())
        assertEquals("3", other.text.toString())
    }

    @Test fun theFieldKnowsWhen() {
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        keyboard().commitText("M", 1)
        val typed = SystemClock.uptimeMillis()
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        field.setText("Milk")
        assertEquals(typed, field.typedAt)
        field.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        assertEquals("a real keyboard's key", SystemClock.uptimeMillis(), field.typedAt)
        val pressed = field.typedAt
        SystemClock.sleep(500)
        field.onKeyDown(KeyEvent.KEYCODE_A, KeyEvent(0, 500, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 5))
        assertEquals("held down, it's still that one press", pressed, field.typedAt)
    }

    /** It's told that a call came, before the call goes on: it can't have seen what's in it. */
    @Test fun nothingOfTheTextIsRead() {
        val order = ArrayList<String>()
        val end = object : InputConnectionWrapper(null, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean { order += "field"; return true }
        }
        val secret = object : CharSequence {
            override val length: Int get() = throw AssertionError("read")
            override fun get(index: Int): Char = throw AssertionError("read")
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = throw AssertionError("read")
            override fun toString(): String = throw AssertionError("read")
        }
        end.countTyping { order += "typed" }.commitText(secret, 1)
        assertEquals(listOf("typed", "field"), order)
    }
}
