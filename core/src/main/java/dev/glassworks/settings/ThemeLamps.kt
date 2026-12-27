/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.RadioButton
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import kotlin.math.ceil

/**
 * The themes on the Appearance page (Uplight, #4449): a lamp each, its slit in the theme's two colors over its name. A tap picks
 * one. Side by side where there's room, on the page's hairline, where the picked one's place is left to the page's own lamp
 * ([LitPage]), the one that's lit. As a [grid] every slit is drawn here, the picked one brighter. Nothing in here moves.
 */
internal class ThemeLamps(context: Context, private val g: Glass, private val onPick: (LampThemes.Theme) -> Unit) : ViewGroup(context) {
    var grid = false
        set(v) { if (field != v) { field = v; requestLayout() } }

    private var themes: List<LampThemes.Theme> = emptyList()
    private var at = -1
    val count: Int get() = themes.size

    private val lamps: List<Lamp> get() = List(childCount) { getChildAt(it) as Lamp }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun show(s: LampThemes.Shown) {
        if (themes != s.themes) {
            // The same names in other colors (a color of Custom's changed): the one with the focus keeps it.
            val same = themes.map { it.name } == s.themes.map { it.name }
            themes = s.themes
            if (!same) { removeAllViews(); s.themes.forEach { _ -> addView(Lamp()) } }
            lamps.zip(s.themes).forEach { (lamp, t) -> lamp.theme = t }
            requestLayout()
        }
        at = s.at
        lamps.forEachIndexed { i, lamp -> lamp.picked = i == at }
    }

    /** From this view's top to its first slits, in px. */
    val slitY: Int get() = g.px(if (grid) UP_GRID else UP_ROW)
    /** A slit's length, in dp, and the picked one's middle as a share of the width from the left, side by side. */
    var slit = 0f
        private set
    val centre: Float get() {
        val x = (at.coerceAtLeast(0) + 0.5f) / count.coerceAtLeast(1)
        return if (layoutDirection == LAYOUT_DIRECTION_RTL) 1f - x else x
    }

    private fun columns(w: Int): Int {
        if (!grid) return count.coerceAtLeast(1)
        // A word never breaks: with longer names there are fewer beside each other.
        return (4 downTo 3).firstOrNull { w / it >= g.px(LEAST_GRID) && fits(w / it, GRID_SP) } ?: 2
    }

    /** Whether all themes go side by side in [w] px, their names whole. */
    fun fitsRow(w: Int): Boolean = count == 0 || w / count >= g.px(LEAST_ROW) && fits(w / count, LEAST_SP)

    /** Whether every word of the names is whole in a place [cell] px wide, at [sp]. */
    private fun fits(cell: Int, sp: Float): Boolean {
        measure.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        // A pixel over: a line is as wide as its text, rounded.
        return themes.all { t -> t.name.split(' ').all { measure.measureText(it) <= cell - 2 * g.px(SIDE) - 1 } }
    }

    private val measure = TextPaint(g.text(NAME_SP).paint)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val cols = columns(w)
        val cell = w / cols
        slit = (cell / g.dp * SLIT).coerceAtMost(if (grid) SLIT_GRID else SLIT_ROW)
        // As large as the longest word fits, all the same.
        var sp = NAME_SP
        while (sp > LEAST_SP && !fits(cell, sp)) sp -= 0.5f
        val wide = MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)
        var high = 0
        for (row in lamps.chunked(cols)) {
            row.forEach { it.size(sp); it.measure(wide, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
            val tall = row.maxOf { it.measuredHeight }
            row.forEach { it.measure(wide, MeasureSpec.makeMeasureSpec(tall, MeasureSpec.EXACTLY)) }
            high += tall
        }
        setMeasuredDimension(w, high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val cols = columns(w)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = 0
        for (row in lamps.chunked(cols)) {
            row.forEachIndexed { i, lamp ->
                val x = w * (if (rtl) cols - 1 - i else i) / cols
                lamp.layout(x, y, x + lamp.measuredWidth, y + lamp.measuredHeight)
            }
            y += row[0].measuredHeight
        }
    }

    private inner class Lamp : FrameLayout(context) {
        private val name = g.text(NAME_SP, Glass.MU).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 2
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * g.dp; color = Glass.TX }

        var theme: LampThemes.Theme? = null
            set(v) {
                if (field == v || v == null) return
                field = v
                name.text = v.name
                contentDescription = v.said
                shade()
            }

        var picked = false
            set(v) {
                if (field == v) return
                field = v
                name.setTextColor(if (v) Glass.TX else Glass.MU)
                shade()
            }

        init {
            setWillNotDraw(false)
            addView(name, LayoutParams(-1, -2))
            isClickable = true
            isFocusable = true
            setOnClickListener { if (!picked) theme?.let(onPick) }
        }

        fun size(sp: Float) {
            if (name.textSize != TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)) name.textSize = sp
            setPadding(g.px(SIDE), slitY + g.px(NAME_UNDER), g.px(SIDE), g.px(6f))
        }

        private fun shade() {
            val light = theme?.light ?: return
            val half = slit * g.dp / 2
            val from = width / 2f - half
            line.shader = if (picked) LinearGradient(from, 0f, from + 2 * half, 0f, intArrayOf(light.paleA(0.65f), Color.WHITE, light.paleB(0.6f)), null, Shader.TileMode.CLAMP)
                else LinearGradient(from, 0f, from + 2 * half, 0f, light.a, light.b, Shader.TileMode.CLAMP)
            line.alpha = if (picked) 255 else 217
            val c = Themes.mix(light.a, light.b, 0.4f)
            fun at(alpha: Int) = c and 0xffffff or (alpha shl 24)
            glow.shader = RadialGradient(0f, 0f, 1f, intArrayOf(at(if (picked) 150 else 84), at(if (picked) 52 else 26), at(0)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            invalidate()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            if (changed) shade()
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            invalidate()
        }

        override fun getAccessibilityClassName(): CharSequence = RadioButton::class.java.name

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            @Suppress("DEPRECATION") info.isChecked = picked
        }

        override fun onDraw(c: Canvas) {
            val half = slit * g.dp / 2
            val y = slitY.toFloat()
            // Side by side the page's own lamp stands in the picked one's place.
            if (grid || !picked) {
                val save = c.save()
                c.clipRect(0f, 0f, width.toFloat(), y)
                c.translate(width / 2f, y)
                c.scale(half * 1.25f, (if (picked) UP_GRID else GLOW) * g.dp)
                c.drawCircle(0f, 0f, 1f, glow)
                c.restoreToCount(save)
                val thick = ceil(3 * g.dp)
                c.drawRoundRect(width / 2f - half, y - thick / 2, width / 2f + half, y + thick / 2, thick / 2, thick / 2, line)
            }
            if (isFocused && !isInTouchMode) c.drawRoundRect(g.dp, g.dp, width - g.dp, height - g.dp, 16 * g.dp, 16 * g.dp, ring)
        }
    }

    private companion object {
        /** The least room for a theme beside the others; with less they stand in a [grid]. */
        const val LEAST_ROW = 72f
        const val LEAST_GRID = 80f
        /** A finger's room over a slit, and the name under it, clear of the light. */
        const val UP_ROW = 60f
        const val UP_GRID = 26f
        const val NAME_UNDER = 14f
        const val GLOW = 14f
        /** A slit's share of its place, and its longest, in dp. */
        const val SLIT = 0.66f
        const val SLIT_ROW = 84f
        const val SLIT_GRID = 50f
        const val SIDE = 3f
        const val NAME_SP = 14f
        const val LEAST_SP = 10.5f
        const val GRID_SP = 12f
    }
}
