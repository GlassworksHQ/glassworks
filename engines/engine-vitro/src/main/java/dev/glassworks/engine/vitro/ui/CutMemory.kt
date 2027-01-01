/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Typeface
import android.text.Spanned
import android.text.TextUtils
import android.text.method.TransformationMethod
import android.text.style.MetricAffectingSpan
import android.text.style.ScaleXSpan
import android.view.Gravity
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.LetterSpacingSpan
import kotlin.math.max
import kotlin.math.min

/** A render can build the same spans anew. Keep their ranges and values, without retaining the TextView's own watchers. */
internal data class CutSpan(val start: Int, val end: Int, val flags: Int, val value: Any)

internal fun cutSpans(text: CharSequence?): List<CutSpan>? {
    if (text !is Spanned) return null
    val spans = text.getSpans(0, text.length, MetricAffectingSpan::class.java)
    if (spans.isEmpty()) return null
    return spans.map { span ->
        val value = when (span) {
            is ScaleXSpan -> span.scaleX
            is LetterSpacingSpan -> span.em to span.px
            is ElegantRun -> ElegantRun::class.java
            else -> span
        }
        CutSpan(text.getSpanStart(span), text.getSpanEnd(span), text.getSpanFlags(span), value)
    }
}

/** What the cut of a [GeckoCutText] depends on besides the width it's given, as it was at [take]. */
internal class CutLook {
    private var box: Float? = null
    private var text: String? = null
    private var size = 0f
    private var face: Typeface? = null
    private var spacing = 0f
    private var scaleX = 0f
    private var flags = 0
    private var features: String? = null
    private var maxLines = 0
    private var maxWidth = 0
    private var pads = 0

    fun take(v: GeckoCutText) {
        box = v.exactBox
        text = v.text?.toString()
        size = v.paint.textSize
        face = v.paint.typeface
        spacing = v.paint.letterSpacing
        scaleX = v.paint.textScaleX
        flags = v.paint.flags
        features = v.paint.fontFeatureSettings
        maxLines = v.maxLines
        maxWidth = v.maxWidth
        pads = v.compoundPaddingLeft + v.compoundPaddingRight
    }

    fun isOf(v: GeckoCutText): Boolean = box == v.exactBox && maxLines == v.maxLines && maxWidth == v.maxWidth &&
        pads == v.compoundPaddingLeft + v.compoundPaddingRight && scaleX == v.paint.textScaleX && flags == v.paint.flags && isFontOf(v) &&
        TextUtils.equals(text, v.text)

    fun isFontOf(v: GeckoCutText): Boolean = size == v.paint.textSize && face === v.paint.typeface && spacing == v.paint.letterSpacing &&
        features == v.paint.fontFeatureSettings
}

/**
 * What the measures of [v] led to, since anything about it changed. Its parents ask for the same ones every time they measure: how wide it
 * would be with no limit, then at the box it's cut in, and some ask for a narrower one in between. Each may take its cut back or make another,
 * and the last makes the one it had, but each change asked for a layout. Under a parent that measures as it's laid out
 * ([dev.glassworks.engine.vitro.cards.endAt]) the page never stopped laying out (#4784).
 *
 * So it says what those measures came to and keeps what it was laid out as, till it's asked for something else or laid out at one of them.
 * Once it has measured for real, it does till its next layout: a measure can be the last before it's drawn. What one leads to depends on
 * whether the one before left it cut, and on nothing older.
 */
internal class CutRounds(private val v: GeckoCutText) {
    private enum class As { SHOWN, WHOLE, CUT }

    private val look = CutLook()
    private val specs = IntArray(MOST)
    private val fromCut = BooleanArray(MOST)
    private val toCut = BooleanArray(MOST)
    private val widths = IntArray(MOST)

    /** As high as it wants to be; -1: it was only told how high. */
    private val heights = IntArray(MOST)

    /** A line that filled an AT_MOST box is at least that high. A smaller box will fill, too. */
    private val atLeast = IntArray(MOST)

    /** Where its line stands in its layout, and how high that is: a cut can lose the letters that made it higher. */
    private val lines = IntArray(MOST)
    private val layouts = IntArray(MOST)
    private var count = 0
    private var wasCut = false

    /** The measure that made what it shows, and whether that began with a cut. */
    private var shownSpec = 0
    private var shownFromCut = false
    private var method: TransformationMethod? = null
    private var ellipsize: TextUtils.TruncateAt? = null

    /** What it is after the last answer, which was [last]'s. */
    private var now = As.SHOWN
    private var last = 0
    private var lastHeightSpec = 0

    /** The last measure answered that would have left it cut. */
    private var cutSpec = 0

    /** The measure being made is the one that made what it shows. */
    private var again = false

    /** It was laid out as it shows now. */
    private var laidOut = false

    var width = 0
        private set
    var height = 0
        private set

    /** Something about the text changed. */
    fun clear() {
        count = 0
        wasCut = false
    }

    /** Whether [width] and [height] are what a measure would come to. */
    fun answers(widthSpec: Int, heightSpec: Int): Boolean {
        again = false
        if (count > 0 && (v.transformationMethod !== method || v.ellipsize != ellipsize)) clear()
        if (!wasCut || !laidOut || !look.isOf(v)) return false
        val cut = if (now == As.SHOWN) v.showsCut else now == As.CUT
        if (widthSpec == shownSpec && (now == As.SHOWN || cut == shownFromCut)) {
            now = As.SHOWN
            again = true
            return false
        }
        val i = find(widthSpec, cut)
        val high = if (i < 0) -1 else heightAt(i, heightSpec)
        if (high < 0) return false
        width = widths[i]
        height = high
        last = i
        lastHeightSpec = heightSpec
        now = if (toCut[i]) As.CUT else As.WHOLE
        if (toCut[i]) cutSpec = widthSpec
        return true
    }

    /** Has the text be as the measure it last answered would have left it. */
    fun comeBack() {
        val to = now
        now = As.SHOWN
        if (to == As.WHOLE && v.showsCut) v.showAs(null)
        if (to == As.CUT && (!v.showsCut || cutSpec != shownSpec)) v.showAs(cutSpec)
    }

    /** It's being laid out: at the measure it last answered, if that isn't the one it shows. */
    fun layOut() {
        if (now != As.SHOWN) {
            now = if (fromCut[last]) As.CUT else As.WHOLE
            comeBack()
            v.measureNow(specs[last], lastHeightSpec)
        }
        laidOut = true
    }

    /** The baseline of the measure it last answered, from [shown], the one of the layout it has. */
    fun baseline(shown: Int): Int {
        val has = v.layout ?: return shown
        if (now == As.SHOWN) return shown
        return shown - over(has.height) - has.getLineBaseline(0) + over(layouts[last]) + lines[last]
    }

    /** How far down TextView puts a layout [high] px high. */
    private fun over(high: Int): Int {
        val rest = v.measuredHeight - v.extendedPaddingTop - v.extendedPaddingBottom - high
        return if (rest <= 0) 0 else when (v.gravity and Gravity.VERTICAL_GRAVITY_MASK) {
            Gravity.TOP -> 0
            Gravity.BOTTOM -> rest
            else -> rest shr 1
        }
    }

    /** The text measured, from a cut or not. [sameAsked]: the box it asked for itself is the one from before, which any measure with a limit depends on. */
    fun ran(widthSpec: Int, heightSpec: Int, cutBefore: Boolean, sameAsked: Boolean) {
        val stays = again && cutBefore == v.showsCut
        again = false
        method = v.transformationMethod
        ellipsize = v.ellipsize
        if (!sameAsked || count > 0 && !look.isOf(v)) clear()
        if (stays) return
        laidOut = false
        shownSpec = widthSpec
        shownFromCut = cutBefore
        if (!sameAsked && limited(widthSpec)) return
        var i = find(widthSpec, cutBefore)
        if (i < 0) {
            // Full of the widths it had before: the ones it's asked for now are learned again.
            if (count == MOST) clear()
            i = count++
            heights[i] = -1
            atLeast[i] = 0
        }
        if (count == 1) look.take(v)
        if (v.showsCut) wasCut = true
        specs[i] = same(widthSpec)
        fromCut[i] = cutBefore && limited(widthSpec)
        toCut[i] = v.showsCut
        widths[i] = v.measuredWidth
        val mode = MeasureSpec.getMode(heightSpec)
        if (mode == MeasureSpec.AT_MOST && v.measuredHeight == MeasureSpec.getSize(heightSpec)) {
            atLeast[i] = max(atLeast[i], v.measuredHeight)
        } else if (mode != MeasureSpec.EXACTLY) heights[i] = v.measuredHeight
        v.layout?.let {
            lines[i] = it.getLineBaseline(0)
            layouts[i] = it.height
        }
    }

    private fun find(widthSpec: Int, cut: Boolean): Int {
        for (i in 0 until count) if (specs[i] == same(widthSpec) && fromCut[i] == (cut && limited(widthSpec))) return i
        return -1
    }

    /** With no limit it's whole, cut before or not. */
    private fun limited(widthSpec: Int) = v.limit(widthSpec) != null

    private fun heightAt(i: Int, heightSpec: Int): Int {
        val size = MeasureSpec.getSize(heightSpec)
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY) return size
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST && size <= atLeast[i]) return size
        // Whole, it's as high at any width.
        var high = heights[i]
        if (!toCut[i]) for (k in 0 until count) if (!toCut[k]) high = max(high, heights[k])
        return if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) min(high, size) else high
    }

    /** With no limit, the size beside it says nothing. */
    private fun same(spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) 0 else spec

    private companion object {
        const val MOST = 12
    }
}
