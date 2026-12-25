/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup.MarginLayoutParams

/** The color over an alert card and an `alerts` summary, HA's `ha-card::before { inset: 0 }`: what's inside the card's border. */
@SuppressLint("ViewConstructor")
internal class AlertWash(context: Context) : View(context) {
    private val shape = GradientDrawable()

    init {
        background = shape
        isClickable = false
        isFocusable = false
    }

    var color: Int = Color.TRANSPARENT
        set(value) {
            field = value
            shape.setColor(value)
        }

    /** Fits it inside [border] (px, left, top, right, bottom) of a card whose corners have [radius] px. */
    fun fitInside(border: IntArray, radius: Float) {
        shape.cornerRadius = (radius - border.min()).coerceAtLeast(0f)
        val lp = layoutParams as MarginLayoutParams
        if (lp.leftMargin == border[0] && lp.topMargin == border[1] && lp.rightMargin == border[2] && lp.bottomMargin == border[3]) return
        lp.setMargins(border[0], border[1], border[2], border[3])
        requestLayout()
    }
}
