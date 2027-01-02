/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.ui.Glass

/** A long [list] with a [field] over it: the list keeps what has its words. */
internal class OptionSearch(context: Context, g: Glass, private val field: TypingField, private val list: OptionList) : LinearLayout(context) {
    private val none = g.text(15f, g.colors.mu).apply {
        text = settingsText("settings.edit.noMatch")
        setPadding(0, g.px(14f), 0, g.px(14f))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }

    init {
        orientation = VERTICAL
        field.hint = settingsText("settings.edit.search")
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        field.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        field.setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { none.visibility = if (list.filter(s?.toString().orEmpty())) View.GONE else View.VISIBLE }
        })
        // The keyboard is in the way of Save then.
        list.onPick = { hideKeyboard() }
        addView(field, LayoutParams(-1, -2).apply { bottomMargin = g.px(8f) })
        addView(none)
        addView(list, LayoutParams(-1, -2, 1f))
    }
}
