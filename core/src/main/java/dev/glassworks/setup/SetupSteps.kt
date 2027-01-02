/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter

/** Numbered lines, one of them lit: the one the drawn phone shows just now ([PhonePicture.onStep]). Main thread. */
internal class SetupSteps(context: Context) : LinearLayout(context) {
    private val pieces = SetupPieces(context)

    private inner class Line(context: Context, val n: Int) : LinearLayout(context) {
        val number = pieces.g.text(13f, Glass.TX, 600).apply { text = "$n"; gravity = Gravity.CENTER; includeFontPadding = false }
        val words: TextView = pieces.g.text(SetupPieces.BODY, Glass.TX, Inter.MEDIUM)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // A number grows with the letters, and so does its circle.
            val s = (pieces.px(26f) * minOf(1.4f, resources.configuration.fontScale.coerceAtLeast(1f))).toInt()
            addView(number, LayoutParams(s, s).apply { marginEnd = pieces.px(14f) })
            addView(words, LayoutParams(0, -2, 1f))
        }

        fun state(on: Boolean, was: Boolean) {
            words.setTextColor(if (on) Glass.TX else if (was) WAS else NEXT)
            number.setTextColor(if (on) INK else words.currentTextColor)
            number.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (on) setColor(WHITE) else setStroke(pieces.px(1.5f).coerceAtLeast(1), if (was) 0x8CFFFFFF.toInt() else 0x2EFFFFFF)
            }
        }
    }

    /** A low screen: the lines stand closer, so that what waits under them is in sight. */
    var close = false
        set(v) { if (field != v) { field = v; lines.forEach(::space) } }

    private fun space(l: Line) {
        l.minimumHeight = if (close) l.number.layoutParams.height + pieces.px(4f) else pieces.px(42f)
        (l.layoutParams as LayoutParams).topMargin = if (l.n > 1 && !close) pieces.px(4f) else 0
        l.requestLayout()
    }

    private val lines = ArrayList<Line>()
    private var at: Int? = -1

    init { orientation = VERTICAL }

    fun rows(words: List<String>) {
        while (lines.size < words.size) Line(context, lines.size + 1).let { lines += it; addView(it, LayoutParams(-1, -2)); space(it) }
        lines.forEachIndexed { i, l -> if (l.words.text.toString() != words[i]) l.words.text = words[i] }
    }

    /** The [step]th is being shown, from 0; null: all of them count the same. */
    fun mark(step: Int?) {
        if (at == step) return
        at = step
        lines.forEachIndexed { i, l -> l.state(on = step == null || i == step, was = step != null && i < step) }
    }

    private companion object {
        val WHITE = 0xFFF1F3F7.toInt()
        val INK = 0xFF0D0F15.toInt()
        val WAS = 0xFFB4B4BD.toInt()
        val NEXT = 0xFFA9AAB6.toInt()
    }
}
