/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.primaryMetrics
import android.graphics.Paint
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.GeckoCutText

/**
 * Where GeckoView draws a line of text, worked out in its own units. Gecko lays a page out in app units, 60 to a CSS px
 * (40 to a device px at 1.5). It centers a box by halving what's left with integer division, and it draws a text's
 * baseline on the device px nearest its app-unit position, a half going down the page. Vitro's float layout of the
 * same boxes lands a hair off Gecko's, which decides a position at a half: in the device run's
 * `entities-special-rows-theme-primary` a chip's baseline lies at 503.5 device px, drawn at 504, and an Inter icon row
 * is 2423 app units, so its line is 539 of them down and not 539.5.
 *
 * The rows a [FractionalColumn] places from their unrounded tops put their texts here: the icon rows
 * ([SpecialRows.IconRowLayout]), the plain entity row in both its forms ([EntityRowView], `EntityRowLayout`), its two
 * lines with a secondary one (`TwoLineLabels`) and the buttons row's chips.
 */
internal object GeckoSnap {
    /** App units per device px at density [dp]: 40 at 1.5, 30 at 2. */
    fun perPx(dp: Float): Int = Math.round(60f / dp)

    /** A position or length of [px] device px, a whole number of app units give or take a float's error, in app units. */
    fun au(px: Float, dp: Float): Int = Math.round(px * perPx(dp))

    /** The device px an app-unit position [au] is drawn at: the nearest, a half down the page. */
    fun snap(au: Int, dp: Float): Int {
        val per = perPx(dp)
        return (au + per / 2).floorDiv(per)
    }

    /**
     * How far under the top of a line box [lineAu] tall GeckoView puts [paint]'s baseline, app units: the font's ascent
     * and descent in whole device px ([CssLineBoxSpan.geckoAscentDescent]), the leading split evenly with integer
     * division (`nsLineLayout`).
     */
    fun baselineInLine(paint: Paint, lineAu: Int, dp: Float, typeface: Typeface? = null, scale: Float = 1f): Int {
        val fm = paint.primaryMetrics()
        val (a, d) = CssLineBoxSpan.geckoAscentDescent(-fm.ascent * scale, fm.descent * scale, paint.textSize * scale, typeface)
        val per = perPx(dp)
        return (lineAu - (a + d) * per) / 2 + a * per
    }

    /** [paint]'s line on HA's 1.6 line height, app units: 22.4 CSS px for 14 px text. */
    fun lineAu(paint: Paint, dp: Float): Int = Math.round(1.6f * paint.textSize * perPx(dp))

    /**
     * The device px the baseline of a line [lineAu] tall is drawn at, when the line is centered in a box [boxAu] tall
     * whose top is at [topAu] (flex's `align-items: center`, halved as Gecko halves it).
     */
    fun centeredBaseline(topAu: Int, boxAu: Int, lineAu: Int, paint: Paint, dp: Float): Int =
        snap(topAu + (boxAu - lineAu) / 2 + baselineInLine(paint, lineAu, dp), dp)

    /**
     * The device px the top of a box [heightPx] tall is drawn at, when it's centered in a box [boxAu] tall whose top is
     * at [topAu]: a row's state badge icon and its toggle, whose positions GeckoView rounds to the nearest px.
     */
    fun centeredTop(topAu: Int, boxAu: Int, heightPx: Int, dp: Float): Int = snap(topAu + (boxAu - au(heightPx.toFloat(), dp)) / 2, dp)

    /** How far [v]'s top lies under [ancestor]'s, px, as laid out. */
    fun topIn(v: View, ancestor: View): Int {
        var y = 0
        var at: View = v
        while (at !== ancestor) {
            y += at.top
            at = at.parent as? View ?: return y
        }
        return y
    }
}

/**
 * Where this one-line text draws its baseline, px under its own top: where Android has it, but for a text that draws its
 * line on its CSS line box itself ([GeckoCutText.lineBoxShiftPx]), a Hebrew one in Roboto. Placed by Android's, that one
 * was put right twice: the weather card's Hebrew state was 4 to 6 px too high (#4102).
 */
internal val TextView.drawnBaseline: Int
    get() {
        val shift = (this as? GeckoCutText)?.lineBoxShiftPx ?: 0
        return if (shift == 0) baseline else extendedPaddingTop + layout.getLineBaseline(0) + shift
    }

/**
 * Moves this one-line text so its baseline is [baseline] px under its parent's top (a text of more lines stays as it
 * is). A text with a box of its own drawn
 * under it (a pill's fill) stays where it is, its text moved inside it: on its top padding, from its top
 * ([Gravity.TOP]). The pill is then where Gecko snaps its box, and its label where Gecko snaps the label's baseline.
 */
internal fun TextView.baselineAt(baseline: Int) {
    // A label that wraps (a tight row's "Cancel 2") isn't one centered line.
    if (layout?.lineCount != 1) return
    if (background == null) {
        val by = baseline - (top + drawnBaseline)
        if (by != 0) offsetTopAndBottom(by)
        return
    }
    val l = layout ?: return
    val pad = baseline - top - l.getLineBaseline(0)
    if (pad < 0) return
    val g = (gravity and Gravity.VERTICAL_GRAVITY_MASK.inv()) or Gravity.TOP
    if (gravity == g && paddingTop == pad && paddingBottom == 0) return
    gravity = g
    setPadding(paddingLeft, pad, paddingRight, 0)
    // A new padding drops the text's layout until the next measure: measured again in its box now, so the text (and its
    // baseline) are there whether or not another layout pass follows.
    measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    layout(left, top, right, bottom)
}
