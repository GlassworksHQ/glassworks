/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.showInkPast
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.platform.Platform

/**
 * `ha-button` (webawesome's, 40 px): a pill with 16 px inside a 1 px border, a 14 px medium label. Supports all four
 * appearances (`accent`, webawesome's default: loud fill + white text; `filled`: tinted normal fill + normal text;
 * `outlined`: 1 px loud border + quiet text on transparent; `plain`: normal text on transparent) across all five
 * variants ([Variant]: `brand` → primary, `neutral`, `success`, `warning`, `danger`). [small] is `size="s"` (32 px,
 * 12 px inside the border), as a timer's actions are. Disabled, each takes HA's disabled colors; loading, the label
 * hides behind a spinner. With [wraps] the label wraps (ha-button's `.button { text-wrap: wrap; line-height: 1 }`) and
 * the pill stays `--wa-form-control-height` (40 px, 32 for a [small] one) tall: a button its row narrows below its text keeps its height,
 * and its lines spill out of it above and below, as HA's do (GeckoView, device parity).
 */
internal class HaButton(
    private val ctx: VitroCardContext,
    private val accent: Boolean,
    private val small: Boolean = false,
    private val filled: Boolean = false,
    wraps: Boolean = false,
    private val outlined: Boolean = false,
    private val variant: Variant = Variant.BRAND,
    private val labelSize: Float = ctx.pageSize(PageSize.M),
) : MirrorFrameLayout(ctx.context), dev.glassworks.engine.vitro.ui.FlexMinWidth {
    internal enum class Variant { BRAND, NEUTRAL, SUCCESS, WARNING, DANGER }

    /** The button's current border color (0 when unstroked), for tests. */
    internal var borderColor: Int = Color.TRANSPARENT
        private set
    // One line cut as HA's `white-space: nowrap` text is (GeckoCutText), or lines broken between words as CSS breaks
    // them (CssBlockText) for a button whose text wraps.
    private val label: android.widget.TextView = (if (wraps) {
        cssBlockText(ctx, labelSize, Color.WHITE, ctx.pageWeight(PageWeight.MEDIUM))
    } else {
        cssText(ctx, labelSize, Color.WHITE, ctx.pageWeight(PageWeight.MEDIUM))
    }).apply {
        maxLines = if (wraps) Int.MAX_VALUE else 1
        gravity = Gravity.CENTER
    }
    private val wraps = wraps

    /** The label: its lines, which a wrapping button spills past its pill ([PictureServiceButton]'s hit area). */
    internal val labelView: android.view.View get() = label

    override fun minContentWidth(): Int {
        if (!wraps) return 0
        val t = label.text.toString()
        val bi = java.text.BreakIterator.getLineInstance(java.util.Locale.ROOT)
        bi.setText(t)
        var widest = 0f
        var start = bi.first()
        var end = bi.next()
        while (end != java.text.BreakIterator.DONE) {
            var trimEnd = end
            while (trimEnd > start && Character.isWhitespace(t[trimEnd - 1])) trimEnd--
            if (trimEnd > start) widest = maxOf(widest, label.paint.measureText(t, start, trimEnd))
            start = end
            end = bi.next()
        }
        val lp = label.layoutParams as LayoutParams
        return kotlin.math.ceil(widest.toDouble()).toInt() + paddingLeft + paddingRight + lp.marginStart + lp.marginEnd
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!wraps) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return roundStartSlotPill(widthMeasureSpec)
        }
        // The label as tall as its lines; the pill as tall as always, the label centered on it (overflowing it, unclipped).
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        setMeasuredDimension(measuredWidth, ctx.px(if (small) 32f else 40f))
    }
    /**
     * A content-sized pill with a start icon or spinner, as GeckoView sizes it (#2267): its borders, paddings, icon and
     * gap in whole device pixels (each 1 px border snapped to one), plus its label's exact advance, the sum rounded.
     * Android's wrap-content label rounds that advance up on its own, so "Stop talking" (112.01 px at 1.5x) made a
     * 193 px pill where HA's is 192. The label keeps its rounded-up width and runs into the end padding by the fraction.
     */
    private fun roundStartSlotPill(widthMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY || label.visibility != VISIBLE) return
        if (startIcon?.visibility != VISIBLE && startSpinner?.visibility != VISIBLE) return
        val lp = label.layoutParams as LayoutParams
        // Only when the label sets the pill's width, whole and on one line.
        if (paddingLeft + lp.leftMargin + label.measuredWidth + lp.rightMargin + paddingRight != measuredWidth) return
        val line = label.layout ?: return
        if (line.lineCount != 1 || line.getEllipsisCount(0) != 0) return
        val spare = label.measuredWidth - exactAdvance()
        if (spare > .5f && spare < 1f) setMeasuredDimension(measuredWidth - 1, measuredHeight)
    }

    // The label's exact advance, shaped once per text, typeface and size. The laid-out line can't stand in for it: it
    // reports the rounded-up width (113 for "Stop talking", whose advance is 112.01 at 1.5x).
    private var advanceText: String? = null
    private var advanceFace: android.graphics.Typeface? = null
    private var advanceSize = 0f
    private var advance = 0f

    private fun exactAdvance(): Float {
        val text = label.text
        if (!android.text.TextUtils.equals(text, advanceText) || label.typeface !== advanceFace || label.textSize != advanceSize) {
            advance = android.text.Layout.getDesiredWidth(text, label.paint)
            advanceText = text.toString()
            advanceFace = label.typeface
            advanceSize = label.textSize
        }
        return advance
    }

    private enum class QuietFill { REST, HOVER, ACTIVE }

    private val spinner = HaSpinner(ctx, 14f, small = true)
    private val fill = GradientDrawable().apply { cornerRadius = 999f * ctx.dp }
    private var restingBg: Int = Color.TRANSPARENT
    private var quietState = QuietFill.REST
    private var fillStartColor: Int = Color.TRANSPARENT
    private var fillShownColor: Int = Color.TRANSPARENT
    private var fillProgress = 1f
    private var pressAnimator: android.animation.ValueAnimator? = null
    private var loading = false
    /** [setProgressLook]'s variant while `ha-progress-button` makes the button an accent one, else null. */
    private var progressVariant: String? = null
    /** [setProgressLook]'s result: the label and the spinner hidden under the result icon. */
    private var resultShown = false
    /** True when the enclosing container (such as [ConfirmView]) draws the focus outline itself. */
    internal var externalFocusRing: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            updateFocusRing()
        }
    private var focusRing: HaFocusRing.OverlayDrawable? = null
    private var focusRingHost: android.view.ViewGroup? = null
    private var focusRingHostWasWillNotDraw: Boolean = false
    private var touchModeListener: android.view.ViewTreeObserver.OnTouchModeChangeListener? = null
    private var touchModeObserver: android.view.ViewTreeObserver? = null
    /**
     * Plain brand `<ha-button>` uses `--ha-color-fill-primary-quiet-hover` on `:hover` (Web Awesome
     * `--wa-color-brand-fill-quiet`) and `--ha-color-fill-primary-quiet-active` on `:active` (ha-button.ts:128,249).
     */
    private val usesQuietActiveFill: Boolean
        get() = !accent && !filled && !outlined && variant == Variant.BRAND && progressVariant == null

    private val wantsFocusRing: Boolean
        get() = usesQuietActiveFill && !externalFocusRing && isFocused && !isInTouchMode && isShown

    init {
        val side = ctx.px(if (small) 13f else 17f)
        setPadding(side, 0, side, 0)
        background = fill
        addView(label, LayoutParams(WRAP_CONTENT, if (wraps) WRAP_CONTENT else MATCH_PARENT, Gravity.CENTER))
        if (wraps) { clipChildren = false; clipToPadding = false }
        addView(spinner, LayoutParams(ctx.px(14f), ctx.px(14f), Gravity.CENTER))
        isClickable = true
        // A dialog has its own window outside VitroView's accessibility pass.
        VitroAccess.role(this, A11yRole.BUTTON)
        if (usesQuietActiveFill) {
            Platform.noFocusHighlight(this)
        } else {
            applyHaRipple(this, 999f * ctx.dp, ctx.theme.dark)
        }
        ctx.onColors(this) {
            if (usesQuietActiveFill && quietState != QuietFill.REST) paintQuietFill()
            if (focusRingHost != null) {
                focusRing?.let {
                    it.paint.color = ctx.livePaint("ha-color-focus")
                    it.invalidateSelf()
                }
            }
        }
        setState(enabled = true, loading = false)
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (usesQuietActiveFill) updateQuietFill()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        updateFocusRing()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateFocusRing()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        centerContent()
        if (focusRingHost != null || wantsFocusRing) updateFocusRing()
    }

    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (focusRingHost != null || wantsFocusRing) updateFocusRing()
    }

    override fun onDetachedFromWindow() {
        cancelPressFade()
        if (usesQuietActiveFill) fill.setColor(restingBg)
        clearFocusRing()
        unregisterTouchModeListener()
        super.onDetachedFromWindow()
    }

    private fun syncTouchModeListener() {
        val want = usesQuietActiveFill && !externalFocusRing && isFocused && isAttachedToWindow
        if (want && touchModeListener == null) {
            val l = android.view.ViewTreeObserver.OnTouchModeChangeListener { updateFocusRing() }
            val vto = viewTreeObserver
            touchModeListener = l
            touchModeObserver = vto
            vto.addOnTouchModeChangeListener(l)
        } else if (!want && touchModeListener != null) {
            unregisterTouchModeListener()
        }
    }

    private fun unregisterTouchModeListener() {
        val l = touchModeListener ?: return
        touchModeObserver?.takeIf { it.isAlive }?.removeOnTouchModeChangeListener(l)
        viewTreeObserver.takeIf { it.isAlive }?.removeOnTouchModeChangeListener(l)
        touchModeListener = null
        touchModeObserver = null
    }

    private fun updateFocusRing() {
        syncTouchModeListener()
        if (!wantsFocusRing || width <= 0 || height <= 0) {
            clearFocusRing()
            return
        }
        val host = HaFocusRing.overlayHost(this, ctx.dp) ?: return clearFocusRing()
        val color = ctx.livePaint("ha-color-focus")
        val ring = focusRing ?: HaFocusRing.OverlayDrawable(this, host, ctx.dp, color).also { focusRing = it }
        ring.paint.color = color
        if (focusRingHost !== host) {
            clearFocusRing()
            ring.host = host
            focusRingHost = host
            // View.draw(Canvas, ViewGroup, long) skips overlay drawing on a ViewGroup with WILL_NOT_DRAW.
            focusRingHostWasWillNotDraw = host.willNotDraw()
            if (focusRingHostWasWillNotDraw) host.setWillNotDraw(false)
            host.overlay.add(ring)
        }
        ring.updateBounds()
        ring.invalidateSelf()
        host.invalidate()
    }

    private fun clearFocusRing() {
        val host = focusRingHost ?: return
        focusRing?.let { host.overlay.remove(it) }
        if (focusRingHostWasWillNotDraw) host.setWillNotDraw(true)
        focusRingHost = null
        focusRingHostWasWillNotDraw = false
        host.invalidate()
    }

    private fun cancelPressFade() {
        pressAnimator?.cancel()
        pressAnimator = null
        quietState = QuietFill.REST
        fillStartColor = restingBg
        fillShownColor = restingBg
        fillProgress = 1f
    }

    private fun quietTargetColor(state: QuietFill): Int = when (state) {
        QuietFill.REST -> restingBg
        QuietFill.HOVER -> ctx.livePaint("ha-color-fill-primary-quiet-hover")
        QuietFill.ACTIVE -> ctx.livePaint("ha-color-fill-primary-quiet-active")
    }

    private fun updateQuietFill() {
        val want = when {
            !isEnabled || loading -> QuietFill.REST
            isPressed -> QuietFill.ACTIVE
            isHovered -> QuietFill.HOVER
            else -> QuietFill.REST
        }
        if (want == quietState) return
        quietState = want
        pressAnimator?.cancel()
        pressAnimator = null
        if (!AnimatorScale.animating(ctx.context) || !isAttachedToWindow) {
            fillProgress = 1f
            paintQuietFill()
            return
        }
        fillStartColor = fillShownColor
        fillProgress = 0f
        pressAnimator = HaMotion.run(this, PRESS_FADE_MS, HaMotion.easeOut()) { t ->
            fillProgress = t
            paintQuietFill()
        }
    }

    private fun paintQuietFill() {
        if (!usesQuietActiveFill) return
        val target = quietTargetColor(quietState)
        val color = when {
            fillProgress >= 1f -> target
            fillProgress <= 0f -> fillStartColor
            Color.alpha(fillStartColor) == 0 -> inkOpacity(target, fillProgress)
            Color.alpha(target) == 0 -> inkOpacity(fillStartColor, 1f - fillProgress)
            else -> HaMotion.lerpColor(fillStartColor, target, fillProgress)
        }
        fillShownColor = color
        fill.setColor(color)
        invalidate()
    }

    /**
     * Align a confirmation footer's inline labels from the end. Android rounds each wrap-content
     * width up and can inset a centered run by another pixel. Carry the spare fraction into the
     * preceding button, keeping the pill, touch target and Android's text layout intact.
     */
    fun alignFooterLabel(endRemainder: Float): Float {
        val line = label.layout
        if (line == null || line.lineCount != 1 || line.getEllipsisCount(0) != 0) {
            label.translationX = 0f
            return endRemainder
        }
        val first = line.getPrimaryHorizontal(0)
        val last = line.getPrimaryHorizontal(line.getLineEnd(0))
        val spare = label.width - kotlin.math.abs(last - first)
        if (spare < 0f || spare >= 1f) {
            label.translationX = 0f
            return endRemainder
        }
        val target = if (pageRtl(this)) -endRemainder else endRemainder + spare
        label.translationX = target - minOf(first, last)
        return endRemainder + spare
    }

    // A centered run can start a pixel inside its wrap-content TextView, clipping the last
    // column of "OK". Align the whole TextView in the footer instead.
    fun setFooterLabel(text: String) {
        label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setLabel(text)
    }

    fun setLabel(text: String) {
        label.text = text
        // Wrapped lines use `line-height: 1` at the label’s own size.
        if (wraps) {
            lineBox(ctx, label, labelSize, 1f, cumulative = true)
            // ha-button's `.label { overflow: hidden; padding: 4px 0 }`: the letters show that far past the lines.
            label.showInkPast(ctx.px(4f))
        }
        contentDescription = text
    }

    /**
     * An icon in the `start` slot (`<ha-icon slot="start">`): ha-icon's 24 px, or the [sizeCss] a `--mdc-icon-size` on
     * the button sets (#2908), in the label's color, 4 px before the
     * label (`slot[name="start"]::slotted(*) { margin-inline-end: var(--ha-space-1) }`), the pill 8 px inside its
     * border on that side (`.button.has-start { padding-inline-start: var(--ha-space-2) }`), the icon centered on the
     * pill's height as its `inline-flex` centers its parts.
     */
    fun setStartIcon(icon: String, sizeCss: Float = ICON) {
        startSpinner?.visibility = GONE
        val glyph = startIcon ?: MdiIconView(ctx.context).also {
            startIcon = it
            addView(it, LayoutParams(ctx.px(sizeCss), ctx.px(sizeCss), Gravity.START or Gravity.CENTER_VERTICAL))
        }
        (glyph.layoutParams as LayoutParams).apply { width = ctx.px(sizeCss); height = ctx.px(sizeCss) }
        glyph.setIcon(icon, label.currentTextColor)
        // After the icon and its gap: FrameLayout would center the label first and shift it by its margin after.
        // Content-sized pills start the label at the slot gap. A constrained button
        // centers its wrapped lines as Web Awesome does.
        if (!wraps) label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        labelAfterSlot(sizeCss)
        setPaddingRelative(ctx.px(START_INSET), paddingTop, paddingEnd, paddingBottom)
        // webawesome's `.loading wa-spinner { position: absolute; left: calc(50% - 0.5em) }`: the spinner on the whole
        // pill's middle, not inside its now uneven padding (FrameLayout centers a child, then shifts it by its margin).
        spinner.layoutParams = (spinner.layoutParams as LayoutParams).apply { marginStart = (paddingEnd - paddingStart) / 2 }
        startIcon?.visibility = label.visibility
    }
    private var startIcon: MdiIconView? = null
    private var startSpinner: HaSpinner? = null

    /** For a button wider than what's in it (`width: 100%`): its icon and its label stand in the middle together. */
    internal var centersContent = false

    private fun centerContent() {
        val icon = startIcon?.takeIf { centersContent && it.visibility == VISIBLE } ?: return
        val spare = width - paddingLeft - paddingRight - icon.width - ctx.px(START_GAP) - label.width
        if (spare <= 1) return
        val by = if (pageRtl(this)) -spare / 2 else spare / 2
        icon.offsetLeftAndRight(by)
        label.offsetLeftAndRight(by)
    }

    /**
     * The label [slotCss] and the slot's gap from the start. Set back as the label's params, not changed in place: a
     * margin start only becomes the left (or right) margin FrameLayout lays out by when the params are resolved, which
     * a laid-out view does again only on setLayoutParams. Changed in place, the Talk pill kept the icon's 28 px after
     * turning to the 16 px spinner (#2880).
     */
    private fun labelAfterSlot(slotCss: Float) {
        label.layoutParams = (label.layoutParams as LayoutParams).apply {
            marginStart = ctx.px(slotCss + START_GAP)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
    }

    /** A tiny spinner in the start slot. The camera's connecting button must still accept Stop. */
    fun setStartSpinner() {
        startIcon?.visibility = GONE
        labelAfterSlot(16f)
        setPaddingRelative(ctx.px(START_INSET), paddingTop, paddingEnd, paddingBottom)
        // HA's standalone ha-spinner keeps its 4 px stroke even at size=tiny. The button's own
        // loading indicator is thinner and hides the label, so leave it alone.
        val tiny = startSpinner ?: HaSpinner(ctx, 16f).also {
            startSpinner = it
            addView(it, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.START or Gravity.CENTER_VERTICAL))
        }
        tiny.color = label.currentTextColor
        tiny.visibility = VISIBLE
    }

    private fun v(name: String) = ctx.theme.color(name)

    private fun fillLoud(target: Variant = variant) = when (target) {
        Variant.BRAND -> v("ha-color-fill-primary-loud-resting")
        Variant.NEUTRAL -> v("ha-color-fill-neutral-loud-resting")
        Variant.SUCCESS -> v("ha-color-fill-success-loud-resting")
        Variant.WARNING -> v("ha-color-fill-warning-loud-resting")
        Variant.DANGER -> v("ha-color-fill-danger-loud-resting")
    }

    private fun fillNormal() = when (variant) {
        Variant.BRAND -> v("ha-color-fill-primary-normal-resting")
        Variant.NEUTRAL -> v("ha-color-fill-neutral-normal-resting")
        Variant.SUCCESS -> v("ha-color-fill-success-normal-resting")
        Variant.WARNING -> v("ha-color-fill-warning-normal-resting")
        Variant.DANGER -> v("ha-color-fill-danger-normal-resting")
    }

    private fun onLoud(target: Variant = variant) = when (target) {
        Variant.BRAND -> v("ha-color-on-primary-loud")
        Variant.NEUTRAL -> v("ha-color-on-neutral-loud")
        Variant.SUCCESS -> v("ha-color-on-success-loud")
        Variant.WARNING -> v("ha-color-on-warning-loud")
        Variant.DANGER -> v("ha-color-on-danger-loud")
    }

    private fun onNormal() = when (variant) {
        Variant.BRAND -> v("ha-color-on-primary-normal")
        Variant.NEUTRAL -> v("ha-color-on-neutral-normal")
        Variant.SUCCESS -> v("ha-color-on-success-normal")
        Variant.WARNING -> v("ha-color-on-warning-normal")
        Variant.DANGER -> v("ha-color-on-danger-normal")
    }

    private fun onQuiet() = when (variant) {
        Variant.BRAND -> v("ha-color-on-primary-quiet")
        Variant.NEUTRAL -> v("ha-color-on-neutral-quiet")
        Variant.SUCCESS -> v("ha-color-on-success-quiet")
        Variant.WARNING -> v("ha-color-on-warning-quiet")
        Variant.DANGER -> v("ha-color-on-danger-quiet")
    }

    private fun borderLoud() = when (variant) {
        Variant.BRAND -> v("ha-color-border-primary-loud")
        Variant.NEUTRAL -> v("ha-color-border-neutral-loud")
        Variant.SUCCESS -> v("ha-color-border-success-loud")
        Variant.WARNING -> v("ha-color-border-warning-loud")
        Variant.DANGER -> v("ha-color-border-danger-loud")
    }

    fun setState(enabled: Boolean, loading: Boolean) = applyLook(enabled, loading, disableWhileLoading = true)

    private fun applyLook(enabled: Boolean, loading: Boolean, disableWhileLoading: Boolean) {
        isEnabled = enabled && (!disableWhileLoading || !loading)
        this.loading = loading
        val progressTarget = when (progressVariant) {
            null -> null
            "success" -> Variant.SUCCESS
            "danger" -> Variant.DANGER
            else -> Variant.BRAND
        }
        val (bg, fg, border) = when {
            !enabled && accent -> Triple(v("ha-color-fill-disabled-loud-resting"), v("ha-color-on-disabled-loud"), Color.TRANSPARENT)
            // `:host([appearance~="filled"]) .button.disabled` (ha-button.ts): neutral-20 / -50 dark, -95 / -70 light.
            !enabled && filled -> Triple(v("ha-color-fill-disabled-normal-resting"), v("ha-color-on-disabled-normal"), Color.TRANSPARENT)
            !enabled && outlined -> v("ha-color-on-disabled-quiet").let { c -> Triple(Color.TRANSPARENT, c, c) }
            !enabled -> Triple(Color.TRANSPARENT, v("ha-color-on-disabled-quiet"), Color.TRANSPARENT)
            // ha-progress-button's accent look: webawesome's `--wa-color-fill-loud` / `--wa-color-on-loud` of the variant.
            progressTarget != null -> Triple(fillLoud(progressTarget), onLoud(progressTarget), Color.TRANSPARENT)
            accent -> Triple(fillLoud(), onLoud(), Color.TRANSPARENT)
            filled -> Triple(fillNormal(), onNormal(), Color.TRANSPARENT)
            // WebAwesome `:host([appearance=outlined]) .button`: on-quiet text, border-loud 1 px border, transparent fill.
            outlined -> Triple(Color.TRANSPARENT, onQuiet(), borderLoud())
            else -> Triple(Color.TRANSPARENT, onNormal(), Color.TRANSPARENT)
        }
        restingBg = bg
        if (usesQuietActiveFill && enabled && !loading) {
            updateQuietFill()
            paintQuietFill()
        } else {
            cancelPressFade()
            fill.setColor(bg)
        }
        updateFocusRing()
        borderColor = border
        fill.setStroke(if (border != Color.TRANSPARENT) CardSurface.borderPx(1f, ctx.dp) else 0, border)
        label.setTextColor(fg)
        spinner.color = fg
        // webawesome's button, which ha-button extends: `:host([disabled]) { opacity: .5 }` over the disabled colors
        // (ha-button resets only `.button.disabled`'s own opacity). Device parity run: the installing update's Skip
        // read 94 in Vitro where HA's page drew 61 on its 28 background.
        alpha = if (enabled) 1f else DISABLED_OPACITY
        // `:host([loading])`: the label keeps its room, hidden; the spinner turns in its place.
        label.visibility = if (loading || resultShown) INVISIBLE else VISIBLE
        // `ha-button.result::part(spinner) { visibility: hidden }`: a result hides the spinner too.
        spinner.visibility = if (loading && !resultShown) VISIBLE else GONE
        startIcon?.let { it.tintColor = fg; it.visibility = label.visibility }
    }

    /**
     * `ha-progress-button` (frontend 20261125.5) over this button: while it works or shows a result, the button is an
     * accent one (`appearance = progress || _result ? "accent"`) in [variant] (`primary`, or `success` / `danger` for the
     * result). The button stays enabled while [loading] so keyboard/D-pad focus stays on it (as HA's `pointer-events:
     * none` keeps focus); the caller ignores repeat presses. With [resultShown] the label and the spinner fade out
     * (`ha-button.result::part(label) { opacity: 0 }`) under the result icon the caller draws. A null [variant] gives
     * the button its own look back.
     */
    fun setProgressLook(variant: String?, resultShown: Boolean, loading: Boolean) {
        progressVariant = variant
        this.resultShown = resultShown
        applyLook(enabled = true, loading = loading, disableWhileLoading = false)
    }

    internal companion object {
        /** ha-icon's `--mdc-icon-size`, 24 px. */
        private const val ICON = 24f
        /** `--ha-space-1` after the start slot. */
        private const val START_GAP = 4f
        /** `.button.has-start`'s `--ha-space-2`, inside the 1 px border. */
        private const val START_INSET = 9f

        /** A disabled button's opacity: webawesome's `:host([disabled])`. */
        const val DISABLED_OPACITY = 0.5f

        /** `--ha-animation-duration-fast` (`ha-button.ts` `transition: background-color 150ms ease-out`). */
        private const val PRESS_FADE_MS = 150L
    }
}

/** HA's `--ha-color-fill-primary-normal-resting`: a filled button's fill (the alarm panel's tinted buttons'). */
internal fun filledFill(ctx: VitroCardContext): Int =
    ctx.theme.color("ha-color-fill-primary-normal-resting")

/** HA's `--ha-color-on-primary-normal`: a plain button's label and the progress bar's indicator. */
internal fun onPrimaryNormal(ctx: VitroCardContext): Int =
    ctx.theme.color("ha-color-on-primary-normal")
