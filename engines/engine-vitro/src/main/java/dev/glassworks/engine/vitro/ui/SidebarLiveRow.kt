/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import kotlin.math.roundToInt

// The app's own rows (glassworks.dev/brand: sky #38bdf8, violet #a78bfa), over whatever the theme's sidebar is.
private const val APP_SKY = 0x1f38bdf8
private const val APP_VIOLET = 0x24a78bfa
private const val APP_EDGE = 0x33a78bfa
private const val APP_INK_DARK = 0xffc4b5fd.toInt()
private const val APP_INK_LIGHT = 0xff6d28d9.toInt()
private const val TRACK = 0x33a78bfa

internal fun appInk(theme: ResolvedTheme) = if (theme.dark) APP_INK_DARK else APP_INK_LIGHT

/** The ground of the app's own rows: a tint of the brand's two lights. */
internal fun appTint(dp: Float) = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(APP_SKY, APP_VIOLET)).apply {
    cornerRadius = 12 * dp
    setStroke(dp.roundToInt().coerceAtLeast(1), APP_EDGE)
}

/**
 * A row of the app's that tells how something goes on ([SidebarRow.live]), on a tint of its own. Its words and its progress
 * change in place, so nothing around it is built again or moves.
 */
@SuppressLint("ViewConstructor")
internal class SidebarLiveRow(owner: VitroView, private val theme: ResolvedTheme, val row: SidebarRow, private val ink: Int, expanded: Boolean) : MirrorFrameLayout(owner.context) {
    private val dp = owner.dp
    private val live = requireNotNull(row.live)
    private val rtl = pageRtl(owner)
    private val title = text(theme.headerSize(false), 500, lines = 2)
    private val under = text(theme.headerSize(false) * 6f / 7f, 400, lines = 1).apply { alpha = 0.8f }

    /** What fades as the dock widens ([SidebarMotion]). */
    val words: View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(under, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(2) })
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val changed: () -> Unit = ::show

    init {
        tag = "app:${row.key}"
        isFocusable = true
        minimumHeight = px(HEIGHT)
        background = appTint(dp)
        applyHaRipple(this, 12 * dp, theme.dark)
        val glyph = "glassworks:${row.key}"
        if (MdiIcons.pathDataOrNull(glyph) != row.icon) MdiIcons.register(glyph, row.icon)
        addView(MdiIconView(context).apply { setIcon(glyph, appInk(theme)) }, LayoutParams(px(24), px(24), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = px(12) })
        addView(words, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = px(52)
            marginEnd = px(12)
            topMargin = px(8)
            bottomMargin = px(8)
        })
        setGuardedClickListener { owner.sidebar.openAppRow(row) }
        setExpanded(expanded)
        show()
    }

    fun setExpanded(on: Boolean) {
        words.alpha = 1f
        words.visibility = if (on) VISIBLE else GONE
    }

    private fun px(n: Int) = (dp * n).roundToInt()

    private fun show() {
        title.say(live.label)
        under.say(live.under)
        under.visibility = if (live.under.isEmpty()) GONE else VISIBLE
        contentDescription = listOf(live.label, live.under).filter { it.isNotEmpty() }.joinToString(", ")
        invalidate()
    }

    /** Only what's new: each text set has the sidebar laid out again. */
    private fun TextView.say(words: String) { if (text.toString() != words) text = words }

    private fun text(size: Float, weight: Int, lines: Int) = TextView(context).apply {
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        gravity = if (rtl) Gravity.RIGHT else Gravity.LEFT
        transformationMethod = PageParagraph
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        cssTypeface = VitroFonts.typeface(context, weight, size, fontFamily = VitroFonts.familyFor(theme))
        setTextColor(ink)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        live.listen(changed)
        show() // it may have gone on since this was made
    }

    override fun onDetachedFromWindow() {
        live.unlisten(changed)
        super.onDetachedFromWindow()
    }

    /** How far it is, along the bottom edge: filled from the page's start. */
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val percent = live.percent?.coerceIn(0, 100) ?: return
        val side = 12 * dp
        val thick = 3 * dp
        val bottom = height - 3 * dp
        val length = (width - 2 * side) * percent / 100f
        bar.color = TRACK
        canvas.drawRoundRect(side, bottom - thick, width - side, bottom, thick / 2, thick / 2, bar)
        bar.color = appInk(theme)
        val from = if (rtl) width - side - length else side
        canvas.drawRoundRect(from, bottom - thick, from + length, bottom, thick / 2, thick / 2, bar)
    }

    private companion object {
        const val HEIGHT = 56
    }
}
