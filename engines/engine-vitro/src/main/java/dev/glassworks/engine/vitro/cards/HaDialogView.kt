/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssWrapText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import kotlin.math.min

/**
 * Home Assistant's plain `ha-dialog` (its standard type, 20261125.5 and the same in 2026.10 and 2026.11): at most [widest] CSS
 * px and 95 % of the window wide, centered and at most the window less 80 px tall, or the whole window where that's 450 px wide
 * or 500 px tall at most. A 68 px header (the close button, the title on one line), what's in it ([fill]), and its footer.
 * [onClose]: the close button, the scrim, Back and Escape. [action]: a button at the header's end, which then has a line under
 * it (`ha-dialog-header show-border`). Measured in Firefox on HA's own page.
 */
@SuppressLint("ViewConstructor")
internal open class HaDialogView(
    protected val ctx: VitroCardContext, title: String, private val widest: Float, private val onClose: () -> Unit, action: HaButton? = null,
) : FrameLayout(ctx.context) {
    protected val theme = ctx.theme
    private val whole = resources.let { it.displayWidthDp <= 450 || it.displayHeightDp <= 500 }
    private val radius = if (whole) 0f else DialogCorners.dialog(theme) * ctx.dp
    private val scrim = MoreInfoScrim(theme.vars, wide = true)
    private val shadow = DialogShadow(theme.dark, ctx.dp, radius, dialogSurface(theme))
    private var fade: android.animation.ValueAnimator? = null

    /** The header's close button. */
    lateinit var closeButton: View
        private set

    /** Its header, with the line under it, and its footer: what the device run compares of them. */
    internal val headerChromeView: View
    internal var footerChromeView: View? = null
        private set

    /** The dialog, without the scrim. */
    val panel: LinearLayout = object : LinearLayout(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val offered = MeasureSpec.getSize(heightMeasureSpec)
            super.onMeasure(widthMeasureSpec, if (whole) MeasureSpec.makeMeasureSpec(offered, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec((offered - ctx.px(80f)).coerceAtLeast(0), MeasureSpec.AT_MOST))
        }
    }

    init {
        background = scrim
        isClickable = true
        setOnClickListener { onClose() }
        VitroAccess.notAControl(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.isClickable = true
        VitroAccess.notAControl(panel)
        panel.background = GradientDrawable().apply {
            setColor(dialogSurface(theme))
            cornerRadius = radius
        }
        panel.clipToOutline = true
        panel.contentDescription = title
        headerChromeView = header(title, action).let { bar ->
            if (action == null) return@let bar
            val edge = theme.vars["mdc-dialog-scroll-divider-color"]?.let { ThemeResolver.parseColor(ThemeResolver.resolveValue(it, theme.vars, 0)) } ?: theme.dividerColor
            LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(View(ctx.context).apply { setBackgroundColor(edge) }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, CardSurface.borderPx(1f, ctx.dp)))
            }
        }
        panel.addView(headerChromeView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Puts [views] into its body, 24 px beside and under them, and [footer] under that: 28 px where it's empty. Once. */
    protected fun fill(footer: View?, views: LinearLayout.() -> Unit) {
        val body = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(24f), 0, ctx.px(24f), ctx.px(24f))
            views()
        }
        val scroll = ScrollView(ctx.context).apply {
            isVerticalScrollBarEnabled = false
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f).apply { if (footer == null) bottomMargin = ctx.px(28f) })
        footerChromeView = footer
        footer?.let { panel.addView(it, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        val width = resources.displayWidthPx
        addView(panel, LayoutParams(if (whole) LayoutParams.MATCH_PARENT else min(ctx.px(widest), (width * 0.95f).toInt()), LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    /** A row that runs from the page's inline start. */
    open inner class Row : LinearLayout(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }
    }

    /** `ha-dialog-footer`: `12px 16px 16px`, [first] and [second] at its end, 12 px apart. */
    protected fun footer(first: HaButton, second: HaButton): View = object : Row() {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            first.alignFooterLabel(second.alignFooterLabel(0f))
        }
    }.apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        setPadding(ctx.px(16f), ctx.px(12f), ctx.px(16f), ctx.px(16f))
        addView(first, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)))
        addView(second, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)).apply { leftMargin = ctx.px(12f) })
    }

    private fun header(title: String, action: HaButton?): View = Row().apply {
        gravity = Gravity.CENTER_VERTICAL
        val side = ctx.px(if (resources.let { it.displayWidthDp >= 450 && it.displayHeightDp >= 500 }) 8f else 4f)
        setPadding(side, ctx.px(10f), side, ctx.px(10f))
        minimumHeight = ctx.px(68f)
        closeButton = FrameLayout(ctx.context).apply {
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:close", theme.primaryTextColor) }, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f * ctx.dp, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.common.close"))
            setOnClickListener { onClose() }
        }
        addView(closeButton, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        addView(cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
            (this as? GeckoCutText)?.pageParagraph = true
            text = title
            maxLines = 1
            // `text-overflow` is on a box around it (`ha-dialog-header`), so it's cut with no "…".
            (this as? GeckoCutText)?.clip = true
            gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            lineBox(ctx, this, 20f, 1.2f, gecko = true)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            // The box that cuts it ends 8 px before the header's padding; the text's own ends 4 px sooner.
            leftMargin = ctx.px(4f)
            rightMargin = if (action == null) ctx.px(8f) else 0
        })
        action?.let { addView(it, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctx.px(40f)).apply { setMargins(ctx.px(6f), 0, ctx.px(6f), 0) }) }
    }

    /** 14 px on the font's own line height (`line-height: normal`). */
    protected fun line(s: String, color: Int = theme.primaryTextColor): TextView = CssWrapText(ctx.context).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f * theme.fontScale)
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 14f)
        includeFontPadding = false
        cssWrap()
        transformationMethod = PageParagraph
        gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
        words(s)
    }

    /** What a [line] says, from now on. */
    protected fun TextView.words(s: String) {
        if (text.toString() == s && s.isNotEmpty()) return
        text = s
        val fm = paint.fontMetrics
        lineBox(ctx, this, 14f, CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)[0] / textSize, gecko = true)
    }

    /**
     * Centered, the half of an odd px goes down and to the right, as GeckoView rounds it: Android's own center is up and to the
     * left. This frame never has padding, for insets or a keyboard either, so the middle is the whole view's.
     */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        panel.offsetTopAndBottom((height - panel.height) and 1)
        panel.offsetLeftAndRight((width - panel.width) and 1)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!whole) shadow.draw(canvas, panel)
        super.dispatchDraw(canvas)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) onClose()
        return true
    }

    fun playEnter() {
        panel.alpha = 0f
        panel.scaleX = ENTER_SCALE
        panel.scaleY = ENTER_SCALE
        scrim.progress = 0
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(MOVE_MS).setInterpolator(HaMotion.decelerate()).start()
        animateScrim(255)
    }

    fun playExit(end: () -> Unit) {
        panel.animate().cancel()
        panel.animate().alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE).setDuration(MOVE_MS).setInterpolator(HaMotion.accelerate()).withEndAction(end).start()
        animateScrim(0)
    }

    private fun animateScrim(to: Int) {
        fade?.cancel()
        fade = android.animation.ValueAnimator.ofInt(scrim.progress, to).apply {
            duration = MOVE_MS
            interpolator = if (to == 0) scrim.exit else scrim.enter
            addUpdateListener { scrim.progress = it.animatedValue as Int }
            start()
        }
    }

    private companion object {
        const val ENTER_SCALE = 0.94f

        /** `--ha-dialog-show-duration` and `--ha-dialog-hide-duration`. */
        const val MOVE_MS = 200L
    }
}
