/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.onKeyboardCovers
import dev.glassworks.engine.showForPanel
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeBackground
import dev.glassworks.engine.vitro.theme.ThemeDefaults
import dev.glassworks.engine.vitro.ui.BackdropFilter
import dev.glassworks.engine.vitro.ui.BoxShadow
import dev.glassworks.engine.vitro.ui.BoxShadows
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A number's `state-card-*` row: `state-info` (the 40 px badge, 8 px, the name over the time), at least 120 px and as
 * wide as its text, then the control in the `.flex` that takes the rest ([flexWidthPx]), all centred on the row's
 * height (at least 40 px). As the browser lays out that flex row when the two don't fit: the `.flex` doesn't shrink
 * below its content (the slider's 100 px minimum and the state, or the input box), so `state-info` gives way, down to
 * its 120 px `min-width`, and its name ellipsizes. Narrower still, the control overflows the row's end.
 */
@SuppressLint("ViewConstructor")
internal class StateCardRow(context: Context, private val badge: View, private val labels: StateInfoLabels, private val dp: Float) : android.view.ViewGroup(context), ExactHeight {
    override var exactHeightPx = Float.NaN
        private set
    private var control: View? = null

    /** The row's width and the `.flex`'s, as last measured (px): what the slider shares. */
    var rowWidthPx = 0
        private set
    var flexWidthPx = 0
        private set

    /** `state-info`'s width, as last measured (px): the `.flex` starts after it. */
    private var infoPx = 0

    init {
        addView(badge)
        addView(labels)
    }

    fun setControl(v: View) {
        control?.let(::removeView)
        control = v
        addView(v)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val badgePx = Math.round(40f * dp)
        badge.measure(MeasureSpec.makeMeasureSpec(badgePx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(badgePx, MeasureSpec.EXACTLY))
        labels.measure(unspecified, unspecified)
        val minInfo = Math.round(120f * dp)
        val natural = maxOf(minInfo, span(dp, 0f, 48f) + labels.measuredWidth)
        rowWidthPx = w
        val c = control
        val lp = c?.layoutParams
        val hs = if (lp != null && lp.height > 0) MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY) else unspecified
        // The `.flex`'s min-content: the control measured with no room to grow (the slider row keeps its basis).
        flexWidthPx = 0
        val controlMin = c?.let { it.measure(unspecified, hs); it.measuredWidth } ?: 0
        val info = minOf(natural, maxOf(minInfo, w - controlMin)).coerceAtMost(w)
        infoPx = info
        flexWidthPx = maxOf(w - info, controlMin)
        // The labels get what state-info has after the badge (they ellipsize).
        labels.measure(MeasureSpec.makeMeasureSpec((info - span(dp, 0f, 48f)).coerceAtLeast(0), MeasureSpec.EXACTLY), unspecified)
        var h = badgePx
        c?.let {
            it.measure(MeasureSpec.makeMeasureSpec(flexWidthPx, MeasureSpec.AT_MOST), hs)
            h = maxOf(h, it.measuredHeight)
        }
        h = maxOf(h, labels.measuredHeight)
        exactHeightPx = if (h == badgePx) 40f * dp else h.toFloat()
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val h = b - t
        val w = r - l
        val rtl = pageRtl(this)
        fun center(v: View, start: Int) {
            val x = inlineLeft(rtl, w, start, v.measuredWidth)
            val top = (h - v.measuredHeight) / 2
            v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight)
        }
        center(badge, 0)
        center(labels, span(dp, 0f, 48f))
        labels.snap(h)
        // `.flex { justify-content: flex-end }`: the control at the `.flex`'s end, which is the row's unless it overflows.
        control?.let { c -> center(c, infoPx + flexWidthPx - c.measuredWidth) }
    }
}

/**
 * What every Vitro dialog needs: its input counted as the page's ([asksForInput]), tracked in [OpenDialogs],
 * and shown through [Dialog.showForPanel] so Android's bars follow the owning activity's policy without flashing
 * (#4800) and the window root is guarded against Android 11's missing-autofill crash (#4660).
 * True when the dialog draws behind the soft keyboard and must pad its content itself ([avoidKeyboard]).
 */
internal fun Dialog.showPanelDialog(context: Context): Boolean {
    window?.let { w ->
        w.asksForInput(context)
        dev.glassworks.engine.vitro.ui.OpenDialogs.add(w)
    }
    return showForPanel(context)
}

/**
 * Keeps a fullscreen dialog's content above the soft keyboard when [Dialog.showPanelDialog] or
 * [dev.glassworks.engine.drawsBehindKeyboard] is true (fullscreen windows ignore `adjustResize` and may pan the
 * focused field while leaving actions behind the keyboard).
 */
internal fun View.avoidKeyboard() = onKeyboardCovers { setPadding(0, 0, 0, it) }

/** Keep dashboard text from showing through a surface that HA would blur (#4648). */
internal fun dialogSurface(theme: ResolvedTheme, wide: Boolean, unfiltered: Int? = null): Int {
    val vars = theme.vars
    val dialog = ThemeResolver.parseColor(vars["ha-dialog-surface-background"])
        ?: ThemeResolver.parseColor(vars["card-background-color"])
        ?: theme.plainCardColor
    val sheetBlur = if (wide) null else BackdropFilter.hasBlur(vars["ha-bottom-sheet-surface-backdrop-filter"])
    if ((sheetBlur ?: BackdropFilter.hasBlur(vars["ha-dialog-surface-backdrop-filter"])) != true) return unfiltered ?: dialog
    val surface = if (wide) dialog else ThemeResolver.parseColor(vars["ha-bottom-sheet-surface-background"]) ?: dialog
    if (Color.alpha(surface) == 255) return surface

    // A picture or gradient has the theme's page color underneath. Even that color can be transparent.
    val base = ThemeDefaults.color("primary-background-color", theme.dark)!!
    val primary = ThemeResolver.over(theme.color("primary-background-color"), base)
    val page = (theme.background as? ThemeBackground.Solid)?.takeIf { theme.backgroundCss != null }
    return ThemeResolver.over(surface, if (page == null) primary else ThemeResolver.over(page.color, primary))!!
}

/**
 * HA's dialog surface: in dialog mode ([wide]) as tall as its content, at most the window's height less 48 px (its 40 px
 * top and 8 below: `haStyleDialogFixedTop`'s `--ha-dialog-max-height`, `100svh - --dialog-surface-margin-top -
 * --ha-space-2`, not ha-dialog's default 80 px); as a
 * bottom sheet as tall as the window less 48 px (`--ha-bottom-sheet-height`) unless [wrapSheet] fits it to
 * its content. [handle] is drawn over the header at the top centre.
 */
internal class DialogSurface(
    context: Context,
    private var wide: Boolean,
    private val dp: Float,
    private val wrapSheet: Boolean = false,
    private val hasChildFooter: () -> Boolean,
) : LinearLayout(context) {
    var handle: android.graphics.drawable.Drawable? = null
    var fullscreen = false
    var safeTop = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    fun style(theme: ResolvedTheme, dialog: Boolean, radius: Float) {
        wide = dialog
        background = GradientDrawable().apply {
            setColor(dialogSurface(theme, wide))
            // A single radius gives a round-rect outline that clips sticky footers even before Android 13.
            if (wide) cornerRadius = radius
            else cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        clipToOutline = !fullscreen
        handle = if (wide) null else GradientDrawable().apply {
            cornerRadius = 8f * dp
            setColor(theme.dividerColor)
        }
    }

    private val handleRect = android.graphics.Rect()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val offered = MeasureSpec.getSize(heightMeasureSpec)
        if (fullscreen || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED || offered <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // ha-dialog's small-window rule gives the standard dialog the entire window.
        if (wide && layoutParams?.height == LayoutParams.MATCH_PARENT) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Dialog: the window less 48 px; its 40 px top margin is already out of what the parent offers.
        val gap = if (wide) Math.round(8f * dp) else maxOf(safeTop, Math.round(48f * dp))
        val height = (offered - gap).coerceAtLeast(0)
        // HA sticks a child view's footer to that view. Let the column wrap a short list, still shrinking
        // its weighted scroller for a long one. A standard adaptive sheet wraps, More Info takes the full height.
        val mode = if (wide || wrapSheet || hasChildFooter()) MeasureSpec.AT_MOST else MeasureSpec.EXACTLY
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, mode))
        if (!wide && !wrapSheet && measuredHeight < height) setMeasuredDimension(measuredWidthAndState, height)
    }

    private fun computeHandleBounds(out: android.graphics.Rect): Boolean {
        if (fullscreen || handle == null || width <= 0) return false
        val w = Math.round(40f * dp)
        val left = (width - w) / 2
        val top = Math.round(6f * dp)
        out.set(left, top, left + w, top + Math.round(4f * dp))
        return true
    }

    /** Bounds of the bottom-sheet drag handle in this view's coordinates, or null in centered dialog mode (#2122). */
    internal fun handleBounds(): android.graphics.Rect? = android.graphics.Rect().takeIf(::computeHandleBounds)

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        handle?.let { h ->
            if (!computeHandleBounds(handleRect)) return@let
            h.setBounds(handleRect)
            h.draw(canvas)
        }
    }
}

/** A view that draws straight to its own surface or browser can go black or stop drawing on a transient hardware layer. */
internal fun hasLayerUnsafeChild(view: View): Boolean = when (view) {
    is android.view.SurfaceView, is android.view.TextureView, is android.webkit.WebView -> true
    is android.view.ViewGroup -> (0 until view.childCount).any { hasLayerUnsafeChild(view.getChildAt(it)) }
    else -> false
}

/**
 * HA's dialog shadow under a centred dialog's surface (`box-shadow: var(--wa-shadow-l)`, `--ha-box-shadow-l`): `0 6px
 * 12px -3px` and `0 16px 32px -6px`, black at 12 % and 20 % (40 % and 55 % in a dark theme), and `--ha-box-shadow-m`
 * when [medium] is true. As CSS draws an outer shadow, only outside the dialog's own rounded rect: nothing under the
 * dialog, so a fading dialog shows no card of its own color. Backed by [BoxShadows]' cached tile so every frame copies
 * the tile instead of clipping and blurring on the fly. It follows [panel] as it moves, scales and fades. Android 9 and
 * later on a hardware canvas ([Platform.hasHardwareShapeShadows]); a software canvas always.
 */
internal class DialogShadow(
    private val dark: Boolean,
    private val dp: Float,
    private val radiusPx: Float,
    private val medium: Boolean = false,
) {
    class Layer(val dy: Float, val blur: Float, val spread: Float, val alpha: Float)

    companion object {
        @Volatile private var warmed: DialogShadow? = null

        /** Both ha-dialog and ha-bottom-sheet use Web Awesome's --wa-shadow-l. */
        fun largeLayers(dark: Boolean) = if (dark) {
            listOf(Layer(6f, 12f, -3f, 0.4f), Layer(16f, 32f, -6f, 0.55f))
        } else {
            listOf(Layer(6f, 12f, -3f, 0.12f), Layer(16f, 32f, -6f, 0.2f))
        }

        private fun mediumLayers(dark: Boolean) = if (dark) {
            listOf(Layer(3f, 6f, -1f, 0.349f), Layer(8f, 16f, -2f, 0.451f))
        } else {
            listOf(Layer(3f, 6f, -1f, 0.102f), Layer(8f, 16f, -2f, 0.149f))
        }

        /** Pre-builds and retains one shared large-dialog shadow tile so opening a dialog never blurs on frame 1. */
        fun prewarm(dark: Boolean, dp: Float, radiusPx: Float) {
            if (!dev.glassworks.platform.Platform.hasHardwareShapeShadows) return
            val existing = warmed
            if (existing != null && existing.dark == dark && existing.dp == dp && existing.radiusPx == radiusPx && existing.shadows.hasTile(radiusPx)) return
            DialogShadow(dark, dp, radiusPx).also { it.warmUp(); warmed = it }
        }
    }

    private val rect = RectF()
    private val radii = FloatArray(8) { radiusPx }
    private val shadows = BoxShadows(
        (if (medium) mediumLayers(dark) else largeLayers(dark)).map { l ->
            BoxShadow(0f, l.dy, l.blur, l.spread, Color.argb((l.alpha * 255).roundToInt().coerceIn(0, 255), 0, 0, 0))
        },
        dp,
        radiusPx,
        keep = true,
    )

    /** Pre-builds the shared shadow tile for this dialog's corner radius before animation starts. */
    fun warmUp() = shadows.warmUp(radiusPx)

    fun draw(canvas: Canvas, panel: View) {
        if (panel.width <= 0 || panel.height <= 0 || panel.alpha <= 0f) return
        if (canvas.isHardwareAccelerated && !dev.glassworks.platform.Platform.hasHardwareShapeShadows) return
        val tx = panel.left + panel.translationX
        val ty = panel.top + panel.translationY
        val scaled = panel.scaleX != 1f || panel.scaleY != 1f
        val fractional = tx != floor(tx) || ty != floor(ty)
        canvas.save()
        canvas.translate(tx, ty)
        if (scaled) canvas.scale(panel.scaleX, panel.scaleY, panel.width / 2f, panel.height / 2f)
        rect.set(0f, 0f, panel.width.toFloat(), panel.height.toFloat())
        shadows.draw(canvas, rect, radii, alpha = panel.alpha, filter = scaled || fractional)
        canvas.restore()
    }
}

/**
 * The weight of More Info's breadcrumb (the area and device over the entity's name) for [user] (`auth/current_user`):
 * HA's dialog makes an admin's a `<button>` that opens the device, whose UA font resets the weight to 400, and anyone
 * else's a `<p>`, which inherits the header title's medium weight (`.header-title`, ha-dialog-header.ts; ha-more-info-dialog.ts).
 * Device parity run: the update cases' user isn't an admin, and HA's "Hallway Display" read 19.7 % heavier.
 */
internal fun moreInfoBreadcrumbWeight(user: JSONObject?, titleWeight: Int = Inter.MEDIUM): Int =
    if (user?.optBoolean("is_admin", false) == true) Inter.REGULAR else titleWeight

/**
 * HA's big vertical slider (light brightness, fan speed, cover position): a 36 dp rounded pill whose
 * bottom fills with [activeColor] up to the level, with a white handle 16 dp under the top of the fill.
 * Dragging reports the level live through [onChange] and once on release through [onRelease].
 */
internal class VerticalSliderPillView(context: Context, private var activeColor: Int) : View(context) {
    private val dp = resources.displayMetrics.density
    private val radius = 36f * dp
    private val rect = RectF()
    private val handleRect = RectF()
    private val clip = Path()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private var pct = 0f
    private var targetPct = 0f
    private var targetColor = activeColor
    private var pctAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null

    /** `ha-control-slider`'s `min` (a light's brightness: 1); its `max` is 100. */
    var min = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var dragging = false
        private set
    internal var onDragChanged: ((Boolean) -> Unit)? = null
    private fun setDragging(active: Boolean) {
        if (dragging == active) return
        dragging = active
        onDragChanged?.invoke(active)
    }

    /** A drag or a key edit is under way: what the slider and its caption show is the user's, not HA's. */
    val adjusting: Boolean get() = dragging || access.editing
    var onChange: ((Int) -> Unit)? = null
    var onRelease: ((Int) -> Unit)? = null

    /** The value at the last release, unrounded: `ha-control-slider`'s own (a fan sends it stepped, as it is). */
    var releasedValue = 0f
        private set

    /** A release at [value]: [releasedValue], then [onRelease] with it rounded. */
    internal fun release(value: Float) {
        releasedValue = value
        onRelease?.invoke(value.roundToInt())
    }

    /** TalkBack and keys: a [min]–100 % slider, as HA's `ha-control-slider` is (a light's never reaches 0 %). */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { Math.round(this@VerticalSliderPillView.min) }, max = { 100 }, step = { 1 },
        value = { Math.round(targetPct) },
        preview = { v ->
            pctAnimator?.cancel()
            pct = v.toFloat()
            targetPct = v.toFloat()
            invalidate()
            onChange?.invoke(v)
            showBubble()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v ->
            bubble?.hide(BUBBLE_AFTER_KEY_MS)
            release(v.toFloat())
        },
        // Back to HA's value, caption included (onChange), as a cancelled drag does: nothing is sent.
        restore = {
            bubble?.hide()
            bound?.let { targetPct = -1f; setPercent(it); onChange?.invoke(it) }
        },
    )

    /** The value beside it while it moves ([SliderBubble]), as [says] writes it. */
    var bubble: SliderBubble? = null
    private val defaultPctText = IntUnitText("%")
    var says: (Float) -> String = { defaultPctText.of(it.roundToInt()) }
    private val pan = PanStart(this)

    private fun showBubble() {
        bubble?.show(says(pct), ((pct - min) / (100f - min)).coerceIn(0f, 1f), if (showHandle) SliderBubble.Track.START_HANDLE else SliderBubble.Track.START)
    }

    /** The drag is dropped: the slider goes back to HA's value, and nothing is sent. */
    fun cancelDrag() {
        if (!dragging) return
        setDragging(false)
        bubble?.hide()
        parent?.requestDisallowInterceptTouchEvent(false)
        // The caption with it (onChange), without onRelease.
        bound?.let { targetPct = -1f; setPercent(it); onChange?.invoke(it) }
        invalidate()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) cancelDrag()
    }

    init {
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    // `ha-control-slider`'s `disabled` (an unavailable entity): no drag, key or TalkBack edit.
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        (if (isEnabled) access.perform(action, arguments) else null) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        isEnabled && access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    /** Re-tints the fill, e.g. when a light's RGB color or color temperature changes; cross-fades over 180 ms. */
    fun setActiveColor(color: Int) {
        if (color == targetColor) return
        targetColor = color
        colorAnimator?.cancel()
        val from = activeColor
        colorAnimator = HaMotion.run(this, MOTION_MS) { t ->
            activeColor = HaMotion.lerpColor(from, color, t)
            invalidate()
        }
    }

    /** Moves the fill to [value] %: animated over 180 ms on screen, snapped before attach. Ignored mid-drag. */
    /** The value bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    fun setPercent(value: Int) {
        bound = value
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        val p = value.coerceIn(0, 100).toFloat()
        if (p == targetPct) return
        targetPct = p
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        pctAnimator?.cancel()
        val from = pct
        pctAnimator = HaMotion.run(this, MOTION_MS) { t ->
            pct = HaMotion.lerp(from, p, t)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        bubble?.remove()
        pctAnimator?.cancel()
        pctAnimator = null
        colorAnimator?.cancel()
        colorAnimator = null
        pct = targetPct
        activeColor = targetColor
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
    }

    /**
     * `ha-control-slider`'s `showHandle` (a light's while it's on; a fan's never): its bar travels less, leaving room
     * for the handle.
     */
    var showHandle = false
        set(v) { if (field != v) { field = v; invalidate() } }

    var trackLeftRemainder = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    var trackTopRemainder = 0f
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * ha-control-slider (vertical): the track bar, as tall as the slider, moved down by (1 − value) of
     * `--slider-size`: the whole height, or with [showHandle] the height less two `--handle-margin`s (thickness / 8)
     * and the 4 px handle; its corners `--ha-border-radius-md`.
     */
    internal fun barTop(): Float {
        val v = ((pct - min) / (100f - min)).coerceIn(0f, 1f)
        val size = if (showHandle) height - 2f * (width / 8f) - 4f * dp else height.toFloat()
        return (1f - v) * size
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.save()
        canvas.clipPath(clip)
        // `--control-slider-background`, the state's color while it's off too, at `--control-slider-background-opacity`.
        trackPaint.color = CardSurface.withAlpha(activeColor, 0.20f)
        canvas.drawRect(rect, trackPaint)
        val margin = w / 8f
        val rawTop = if (showHandle) barTop() + trackTopRemainder else barTop()
        val top = if (showHandle) Math.round(rawTop).toFloat() else rawTop
        if (pct > 0f && top < h) {
            fillPaint.color = activeColor
            handleRect.set(0f, top, w, top + h)
            canvas.drawRoundRect(handleRect, 8f * dp, 8f * dp, fillPaint)
            // Gecko snaps the ::after box independently of the bar, after adding --handle-margin.
            val handleTop = if (showHandle) Math.round(rawTop + margin).toFloat() else rawTop + margin
            val handle = if (showHandle) Math.round(4f * dp).toFloat() else 4f * dp
            val left = if (showHandle) Math.round(trackLeftRemainder + w / 4f).toFloat() else w / 4f
            val right = if (showHandle) Math.round(trackLeftRemainder + w * 3f / 4f).toFloat() else w * 3f / 4f
            handleRect.set(left, handleTop, right, handleTop + handle)
            canvas.drawRoundRect(handleRect, handle, handle, handlePaint)
        }
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                setDragging(true)
                pan.begin(event.x, event.y)
                track(event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                track(event.y)
                if (pan.drags(event.x, event.y)) showBubble()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                track(event.y)
                setDragging(false)
                bubble?.hide()
                parent?.requestDisallowInterceptTouchEvent(false)
                release(pct)
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun track(y: Float) {
        val h = height.toFloat().coerceAtLeast(1f)
        pctAnimator?.cancel()
        pctAnimator = null
        pct = (min + (1f - y / h) * (100f - min)).coerceIn(min, 100f)
        targetPct = pct
        invalidate()
        onChange?.invoke(pct.roundToInt())
    }

    private companion object {
        const val MOTION_MS = 180L
    }
}

/**
 * HA's big vertical on/off switch: a 36 dp rounded track with a 28 dp rounded thumb that sits at the top in
 * [onColor] with a white `|` when on, and at the bottom in grey with a white `○` when off. A tap toggles; a
 * vertical drag or fling picks the side it moves towards.
 */
internal class VerticalTogglePillView(context: Context, private val onColor: Int, dark: Boolean) : View(context) {
    private val dp = resources.displayMetrics.density
    private val trackColor = if (dark) 0xFF2C2C2C.toInt() else 0xFFEEEEEE.toInt()
    private val rect = RectF()
    private val thumbRect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 2.2f * dp
    }
    private val evaluator = ArgbEvaluator()
    private var on = false
    private var frac = 0f
    private var animator: ValueAnimator? = null
    private val cancelSwitchGesture: () -> Unit

    var onToggle: ((Boolean) -> Unit)? = null

    init {
        // A switch for TalkBack and a keyboard: a click flips it, as a tap does.
        isClickable = true
        isFocusable = true
        if (contentDescription == null) contentDescription = HaText.ui("ui.card.common.toggle")
        cancelSwitchGesture = installControlSwitchGestures(this, dp, vertical = true, reversed = true, tapToken = { on }) { next ->
            setOn(next)
            onToggle?.invoke(next)
        }
        installControlSwitchKeys(this, vertical = true, reversed = true, arrows = false, isChecked = { on }) { next ->
            setOn(next)
            onToggle?.invoke(next)
        }
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled) cancelSwitchGesture()
        super.setEnabled(enabled)
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true
        info.isChecked = on
    }

    fun setOn(value: Boolean) {
        if (value == on && animator == null) {
            val target = if (value) 1f else 0f
            if (frac != target) { frac = target; invalidate() }
            return
        }
        on = value
        animateTo(if (value) 1f else 0f)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        if (!isAttachedToWindow) {
            frac = target
            animator = null
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(frac, target).apply {
            duration = TOGGLE_MS
            interpolator = HaMotion.standard()
            addUpdateListener {
                frac = it.animatedValue as Float
                invalidate()
            }
            start()
        }.also { a ->
            a.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animator === a) animator = null
                }
            })
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        frac = if (on) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        paint.color = trackColor
        canvas.drawRoundRect(rect, 36f * dp, 36f * dp, paint)

        val inset = 8f * dp
        val thumbH = minOf(132f * dp, h / 2f)
        val bottomTop = h - inset - thumbH
        val top = bottomTop + (inset - bottomTop) * frac
        thumbRect.set(inset, top, w - inset, top + thumbH)
        paint.color = evaluator.evaluate(frac, OFF_THUMB, onColor) as Int
        canvas.drawRoundRect(thumbRect, 28f * dp, 28f * dp, paint)

        val cx = thumbRect.centerX()
        val cy = thumbRect.centerY()
        if (frac >= 0.5f) {
            paint.color = Color.WHITE
            val bw = 1.5f * dp
            val bh = 10f * dp
            canvas.drawRoundRect(cx - bw, cy - bh, cx + bw, cy + bh, bw, bw, paint)
        } else {
            canvas.drawCircle(cx, cy, 8f * dp - glyphStroke.strokeWidth / 2f, glyphStroke)
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        val next = !on
        setOn(next)
        onToggle?.invoke(next)
        return true
    }

    private companion object {
        const val OFF_THUMB = 0xFF9E9E9E.toInt()
        const val DRAG_DP = 24f
        const val TOGGLE_MS = 200L
    }
}

/** What a light's More-Info can offer, from `supported_color_modes` and the attributes it reports. */
internal data class LightCaps(val brightness: Boolean, val color: Boolean, val colorTemp: Boolean) {
    companion object {
        private val COLOR_MODES = setOf("rgb", "hs", "xy", "rgbw", "rgbww")

        fun of(s: EntityState?): LightCaps {
            val modes = when (val v = s?.attributes?.get("supported_color_modes")) {
                is List<*> -> v.mapNotNull { it?.toString() }
                is JSONArray -> (0 until v.length()).map { v.optString(it) }
                else -> emptyList()
            }
            val attrs = s?.attributes.orEmpty()
            val color = modes.any { it in COLOR_MODES } || attrs.containsKey("rgb_color")
            val colorTemp = "color_temp" in modes || attrs.containsKey("color_temp_kelvin") || attrs.containsKey("color_temp")
            val brightness = color || colorTemp || "brightness" in modes || attrs.containsKey("brightness")
            return LightCaps(brightness, color, colorTemp)
        }
    }
}

/**
 * HA 2026.10 and 2026.11's vertical end slider. Dragging up opens the cover. The bar moves up between
 * the handle's endpoints while a touch maps to the full height of the slider.
 */
internal class VerticalCoverSliderView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val rect = RectF()
    private val handleRect = RectF()
    private val pill = Path()
    private val bar = Path()
    private val visibleBar = Path()

    /** What HA's slider starts past this view's whole-pixel top, in px. */
    var topRemainder = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CardSurface.withAlpha(PURPLE, 0.2f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PURPLE }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var pct = 0

    /** The position drawn, animated towards [pct]. */
    private var shown = 0f
    private var animator: ValueAnimator? = null

    var dragging = false
        private set

    /** A drag or a key edit is under way: what the slider and its caption show is the user's, not HA's. */
    val adjusting: Boolean get() = dragging || access.editing
    var onChange: ((Int) -> Unit)? = null
    var onRelease: ((Int) -> Unit)? = null

    /** TalkBack and keys: the cover's position, 0–100 % open. */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { 0 }, max = { 100 }, step = { 1 },
        value = { pct },
        preview = { v ->
            animator?.cancel()
            pct = v
            shown = v.toFloat()
            invalidate()
            onChange?.invoke(v)
            showBubble()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v ->
            bubble?.hide(BUBBLE_AFTER_KEY_MS)
            onRelease?.invoke(v)
        },
        // Back to HA's value, caption included (onChange), as a cancelled drag does: nothing is sent.
        restore = {
            bubble?.hide()
            bound?.let { pct = -1; setPercent(it); onChange?.invoke(it) }
        },
    )

    /** The value beside it while it moves ([SliderBubble]). */
    var bubble: SliderBubble? = null
    private val pan = PanStart(this)

    private fun showBubble() {
        bubble?.show(HaFormat.formatNumberWithUnit(pct, "%"), pct / 100f, SliderBubble.Track.END_HANDLE)
    }

    private fun cancelDrag() {
        if (!dragging) return
        dragging = false
        bubble?.hide()
        parent?.requestDisallowInterceptTouchEvent(false)
        bound?.let { pct = -1; setPercent(it); onChange?.invoke(it) }
    }

    /** `ha-control-slider`'s `disabled` (an unavailable cover): no drag, key or TalkBack edit. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) cancelDrag()
    }

    init {
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        (if (isEnabled) access.perform(action, arguments) else null) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        isEnabled && access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    fun setColor(color: Int) {
        if (fill.color == color) return
        fill.color = color
        track.color = CardSurface.withAlpha(color, 0.2f)
        invalidate()
    }

    /** The position bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    fun setPercent(value: Int) {
        bound = value
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        val p = value.coerceIn(0, 100)
        if (p == pct) return
        pct = p
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        animator?.cancel()
        val from = shown
        animator = HaMotion.run(this, MOTION_MS) { t ->
            shown = HaMotion.lerp(from, p.toFloat(), t)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        bubble?.remove()
        animator?.cancel()
        animator = null
        shown = pct.toFloat()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        pill.rewind()
        pill.addRoundRect(rect, 36f * dp, 36f * dp, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // The shapes themselves, not a clip: a clipped edge isn't antialiased on a hardware canvas.
        canvas.drawPath(pill, track)
        // ha-control-slider.end moves the whole bar, leaving both handle margins even at 100% open. Gecko snaps the
        // bar and its handle to whole pixels, each on its own.
        val raw = topRemainder + fillBottom(shown, h, dp)
        val bottom = Math.round(raw).toFloat()
        handleRect.set(0f, bottom - h, w, bottom)
        bar.rewind()
        bar.addRoundRect(handleRect, 8f * dp, 8f * dp, Path.Direction.CW)
        if (visibleBar.op(pill, bar, Path.Op.INTERSECT)) canvas.drawPath(visibleBar, fill)
        val size = Math.round(HANDLE_SIZE * dp).toFloat()
        val y = Math.round(raw - (HANDLE_MARGIN + HANDLE_SIZE) * dp).toFloat()
        handleRect.set(Math.round(w / 4f).toFloat(), y, Math.round(3f * w / 4f).toFloat(), y + size)
        canvas.drawRoundRect(handleRect, 2f * dp, 2f * dp, handle)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                pan.begin(event.x, event.y)
                trackTo(event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                trackTo(event.y)
                if (pan.drags(event.x, event.y)) showBubble()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                trackTo(event.y)
                dragging = false
                bubble?.hide()
                parent?.requestDisallowInterceptTouchEvent(false)
                onRelease?.invoke(pct)
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun trackTo(y: Float) {
        animator?.cancel()
        animator = null
        pct = positionAt(y, height.toFloat())
        shown = pct.toFloat()
        invalidate()
        onChange?.invoke(pct)
    }

    companion object {
        private const val MOTION_MS = 180L
        private const val PURPLE = 0xFF926BC7.toInt()
        const val THICKNESS = 130f
        private const val HANDLE_MARGIN = THICKNESS / 8f
        private const val HANDLE_SIZE = 4f

        /** The bottom edge of the purple fill for a cover [pct] open on a pill [height] tall. */
        fun fillBottom(pct: Float, height: Float, dp: Float): Float =
            height - pct.coerceIn(0f, 100f) / 100f * (height - (2 * HANDLE_MARGIN + HANDLE_SIZE) * dp)

        /** The position a finger at [y] asks for: the top is fully open, the bottom closed. */
        fun positionAt(y: Float, height: Float): Int =
            Math.round((1f - y / height.coerceAtLeast(1f)) * 100f).coerceIn(0, 100)
    }
}
