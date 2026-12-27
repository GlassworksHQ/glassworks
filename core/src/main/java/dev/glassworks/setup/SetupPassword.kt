/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.TypingField
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon

private val T = Catalog("onboarding")

/**
 * The field a Wi-Fi password is typed in: hidden until its eye is tapped, never kept by Android (no saved state, no
 * autofill, no keyboard that learns from it), and empty again after [forget]. Main thread.
 */
internal class SetupPassword(context: Context, private val onGo: () -> Unit) : LinearLayout(context) {
    private val pieces = SetupPieces(context)

    private val letters = TypingField(context).apply {
        textSize = 17f
        typeface = Inter.typeface(context, Inter.REGULAR, 17f)
        setTextColor(Glass.TX)
        setHintTextColor(Glass.FA)
        background = null
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        typeface = Inter.typeface(context, Inter.REGULAR, 17f) // a password's own letters are a typewriter's
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN or IME_FLAG_NO_PERSONALIZED_LEARNING
        isSaveEnabled = false
        Platform.noAutofill(this)
        setPadding(pieces.px(18f), pieces.px(14f), pieces.px(4f), pieces.px(14f))
        setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_GO || (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) { onGo(); true } else false
        }
    }

    private val eye = ImageView(context).apply {
        val p = pieces.px(13f)
        setPadding(p, p, p, p)
        isFocusable = true
        setOnClickListener { hide(!hidden) }
    }

    /** The letters are dots. */
    var hidden = true
        private set

    val typed: String get() = letters.text.toString()

    /** What was typed before Android made the screen anew. */
    fun again(typed: String) { letters.setText(typed); letters.setSelection(letters.length()) }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pieces.g.surface(18f, 0x0EFFFFFF, 0x26FFFFFF)
        minimumHeight = pieces.px(56f)
        addView(letters, LayoutParams(0, -2, 1f))
        addView(eye, LayoutParams(pieces.px(52f), pieces.px(52f)).apply { marginEnd = pieces.px(2f) })
        hide(true)
    }

    private fun hide(yes: Boolean) {
        hidden = yes
        val at = letters.selectionEnd
        letters.transformationMethod = if (yes) PasswordTransformationMethod.getInstance() else null
        if (at >= 0) letters.setSelection(at)
        eye.setImageDrawable((if (yes) LineIcon.EYE else LineIcon.EYE_OFF).drawable(Glass.MU))
        bindWords()
    }

    /** The line where the next letter goes blinks: not while the panel's screen is off. */
    fun blinks(yes: Boolean) { letters.isCursorVisible = yes }

    fun bindWords() {
        val hint = T("onboarding.wifi.password.hint")
        if (letters.hint?.toString() != hint) letters.hint = hint
        val says = if (hidden) T("onboarding.wifi.password.show") else T("onboarding.wifi.password.hide")
        if (eye.contentDescription?.toString() != says) eye.contentDescription = says
    }

    /** The keyboard comes up for it, once it's on the screen. */
    fun ask() {
        letters.post {
            if (!letters.isAttachedToWindow || !letters.isShown) return@post
            // A failed join may bring this field back behind an editor in Settings.
            val focused = rootView.findFocus()
            if (focused !== letters && focused?.onCheckIsTextEditor() == true) return@post
            if (!letters.requestFocus()) return@post
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(letters, 0)
        }
    }

    /** What was typed is gone, and the next one starts as dots. */
    fun forget() {
        if (letters.length() > 0) letters.text.clear()
        if (!hidden) hide(true)
    }

    private companion object {
        /** EditorInfo's own, from Android 8. Older keyboards don't know it, and nothing breaks. */
        const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x1000000
    }
}
