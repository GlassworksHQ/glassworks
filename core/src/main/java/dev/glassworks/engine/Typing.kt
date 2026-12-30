/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute
import android.widget.EditText
import dev.glassworks.platform.Platform

/**
 * Typing counts as using the panel (#4190). The on-screen keyboard is another app's window: its touches never reach ours. What it
 * types reaches every field, a web page's too, through the field's [InputConnection], and only the keyboard calls that. Text the app
 * or a page's script puts in a field goes another way and isn't typing. [typed] hears that a call came, never what's in it: it may be
 * a password. On the thread the connection is called on.
 */
fun InputConnection.countTyping(typed: () -> Unit): InputConnection =
    if (Platform.hasTextAttributes) Newer.counting(this, typed) else TypingConnection(this, typed)

/**
 * Calls somebody causes count. Those a keyboard makes by itself while it's merely open don't (what's around the cursor, a selection,
 * the end of a composed word), or an open keyboard would keep a panel awake all night.
 */
private open class TypingConnection(field: InputConnection, private val typed: () -> Unit) : InputConnectionWrapper(field, false) {
    protected inline fun counted(call: () -> Boolean): Boolean {
        heard()
        return call()
    }

    protected fun heard() = typed()

    override fun commitText(text: CharSequence?, newCursorPosition: Int) = counted { super.commitText(text, newCursorPosition) }
    override fun setComposingText(text: CharSequence?, newCursorPosition: Int) = counted { super.setComposingText(text, newCursorPosition) }
    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = counted { super.deleteSurroundingText(beforeLength, afterLength) }
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int) = counted { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
    override fun sendKeyEvent(event: KeyEvent?) = counted { super.sendKeyEvent(event) }
    override fun performEditorAction(editorAction: Int) = counted { super.performEditorAction(editorAction) }
    override fun commitCompletion(text: CompletionInfo?) = counted { super.commitCompletion(text) }
    override fun commitCorrection(correctionInfo: CorrectionInfo?) = counted { super.commitCorrection(correctionInfo) }
    override fun performContextMenuAction(id: Int) = counted { super.performContextMenuAction(id) }
}

/**
 * Later keyboards may say more of a text, by calls of their own, which the wrapper hands on past the ones above. Each Android's are in
 * a holder of its own: Android 10 can't verify a class that has them (docs/research/art-start-path.md).
 */
private object Newer {
    private object Api33 {
        fun counting(field: InputConnection, typed: () -> Unit): InputConnection = Connection(field, typed)

        @TargetApi(33)
        private class Connection(field: InputConnection, typed: () -> Unit) : TypingConnection(field, typed) {
            override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
                counted { super.commitText(text, newCursorPosition, textAttribute) }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
                counted { super.setComposingText(text, newCursorPosition, textAttribute) }
        }
    }

    private object Api34 {
        fun counting(field: InputConnection, typed: () -> Unit): InputConnection = Connection(field, typed)

        @TargetApi(34)
        private class Connection(field: InputConnection, private val typed: () -> Unit) : InputConnectionWrapper(field, false) {
            override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
                typed()
                return super.replaceText(start, end, text, newCursorPosition, textAttribute)
            }
        }
    }

    fun counting(field: InputConnection, typed: () -> Unit): InputConnection =
        Api33.counting(if (Platform.hasTextReplacement) Api34.counting(field, typed) else field, typed)
}

/** Every field of ours somebody types in: the panel hears of it ([DialogInput.typed]), whatever window it's in. Main thread. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
open class TypingField(context: Context) : EditText(context) {
    /** When somebody last typed in it, or in the field it took over from: [SystemClock.uptimeMillis], 0 if never. */
    var typedAt = 0L

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = super.onCreateInputConnection(outAttrs)?.countTyping {
        typedAt = SystemClock.uptimeMillis()
        context.dialogInput()?.typed()
    }

    /** A real keyboard's keys: the activity counted them on their way here. One that's held down was typed once. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
        super.onKeyDown(keyCode, event).also { if (it && event?.repeatCount == 0) typedAt = SystemClock.uptimeMillis() }
}

/**
 * A press on somebody's keyboard, one with letters. A panel's own parts can send keys too: the Shelly XL's side buttons, wall switch
 * and radar are F1 to F12, and "nobody here" from a radar is no reason to stay awake. Those, a remote's arrows ([isPressOrMove]) and
 * the system's keys (volume, Back) go on as if this weren't here, and so does a key without a device, or one that's injected.
 */
fun KeyEvent.isTyped(): Boolean =
    action == KeyEvent.ACTION_DOWN && repeatCount == 0 && !isSystem &&
        device?.let { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } == true

/** A key that moves about a page or presses what it's on, from any device: a remote has no letters. No panel's own button is known to send one. */
fun KeyEvent.isPressOrMove(): Boolean = action == KeyEvent.ACTION_DOWN && repeatCount == 0 && when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_SPACE -> true
    else -> false
}

/** The page's activity under this context, a card's own wrapped one too, when it asks for its dialogs' input. */
fun Context.dialogInput(): DialogInput? = generateSequence(this) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? DialogInput }

/**
 * Closes the on-screen keyboard, if a field in this view's window has it. It lies over everything of the panel's, and nothing tells it
 * to go when its field is only hidden, or under the photos or the black of a sleeping panel.
 */
fun View.hideKeyboard() {
    context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
}
