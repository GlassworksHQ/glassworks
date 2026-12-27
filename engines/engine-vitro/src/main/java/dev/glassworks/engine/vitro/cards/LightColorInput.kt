/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.app.AlertDialog
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale

/** The Android chooser behind light-color-rgb-picker's input[type=color]. Keep edits local until OK. */
internal fun showLightColorInput(ctx: VitroCardContext, initial: Int, apply: (Int) -> Unit): AlertDialog {
    val title = HaText.ui("ui.dialogs.more_info_control.light.color")
    val field = TypingField(ctx.context).apply {
        setSingleLine()
        setSelectAllOnFocus(true)
        hint = "#RRGGBB"
        contentDescription = title
    }
    fun display(color: Int) {
        field.setText(String.format(Locale.ROOT, "#%06X", color and 0xffffff))
        field.setSelection(field.length())
    }
    val valid = Regex("#[0-9a-fA-F]{6}")
    fun selected(): Int? = field.text.toString().takeIf(valid::matches)?.let(Color::parseColor)
    val wheel = RgbColorWheelView(ctx.context).apply { onRelease = ::display }
    val body = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val pad = ctx.px(20f)
        // A dragged marker is over the finger, past the wheel's top: the scroller would cut it off there without room.
        clipChildren = false
        clipToPadding = false
        setPadding(pad, ctx.px(200f * RgbColorWheelView.MARKER_OVER), pad, 0)
        addView(wheel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.px(200f)))
        addView(field)
    }
    val dialog = AlertDialog.Builder(ctx.context)
        .setTitle(title)
        .setView(ScrollView(ctx.context).apply { addView(body) })
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { d, _ -> if ((d as AlertDialog).isShowing) selected()?.let(apply) }
        .showForPanel(ctx.context)
    dialog.window?.asksForInput(ctx.context)
    field.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val color = selected()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = color != null
            if (color != null) wheel.setColor(color)
        }
    })
    display(initial)
    OpenWindows.add(OpenWindows.Window(ctx.context, input = true, dialog = dialog, close = {}))
    return dialog
}
