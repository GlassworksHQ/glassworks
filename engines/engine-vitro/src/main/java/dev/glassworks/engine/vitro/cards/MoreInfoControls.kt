/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A number's `state-card-*` row: `state-info` (the 40 px badge, 8 px, the name over the time), at least 120 px and as
 * wide as its text, then the control in the `.flex` that takes the rest ([flexWidthPx]), all centred on the row's
 * height (at least 40 px). As the browser lays out that flex row when the two don't fit: the `.flex` doesn't shrink
 * below its content (the slider's 100 px minimum and the state, or the input box), so `state-info` gives way, down to
 * its 120 px `min-width`, and its name ellipsizes. Narrower still, the control overflows the row's end.
 */
@SuppressLint("ViewConstructor")
internal class StateCardRow(context: Context, private val badge: View, private val labels: NumberStateLabels, private val dp: Float) : android.view.ViewGroup(context) {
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
        val natural = maxOf(minInfo, badgePx + Math.round(8f * dp) + labels.measuredWidth)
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
        labels.measure(MeasureSpec.makeMeasureSpec((info - badgePx - Math.round(8f * dp)).coerceAtLeast(0), MeasureSpec.EXACTLY), unspecified)
        var h = badgePx
        c?.let {
            it.measure(MeasureSpec.makeMeasureSpec(flexWidthPx, MeasureSpec.AT_MOST), hs)
            h = maxOf(h, it.measuredHeight)
        }
        h = maxOf(h, labels.measuredHeight)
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
        center(labels, badge.measuredWidth + Math.round(8f * dp))
        labels.snap(h)
        // `.flex { justify-content: flex-end }`: the control at the `.flex`'s end, which is the row's unless it overflows.
        control?.let { c -> center(c, infoPx + flexWidthPx - c.measuredWidth) }
    }
}

/** Copy the panel's immersive mode. True when the dialog must account for the keyboard itself. */
@Suppress("DEPRECATION")
internal fun Window.keepPanelFullscreen(context: Context): Boolean {
    var host = context
    while (host is android.content.ContextWrapper && host !is android.app.Activity) host = host.baseContext
    val owner = (host as? android.app.Activity)?.window ?: return false
    if (dev.glassworks.platform.Platform.hasWindowInsetsController) {
        return dev.glassworks.platform.Platform.matchSystemBarsWithInsets(this, owner)
    }
    setFlags(owner.attributes.flags, WindowManager.LayoutParams.FLAG_FULLSCREEN)
    decorView.systemUiVisibility = owner.decorView.systemUiVisibility
    return attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0
}

/**
 * Keeps a fullscreen dialog's content above the soft keyboard when [Window.keepPanelFullscreen] returned true
 * (fullscreen windows ignore `adjustResize` and may pan the focused field while leaving actions behind the keyboard).
 */
internal fun View.avoidKeyboard() {
    if (dev.glassworks.platform.Platform.hasWindowInsetsController) {
        setOnApplyWindowInsetsListener { _, insets ->
            setPadding(0, 0, 0, dev.glassworks.platform.Platform.imeBottom(insets))
            insets
        }
    } else {
        val visible = android.graphics.Rect()
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            getWindowVisibleDisplayFrame(visible)
            if (!visible.isEmpty) {
                val overlap = (height - visible.height()).coerceAtLeast(0)
                if (paddingBottom != overlap) setPadding(0, 0, 0, overlap)
            }
        }
        if (isAttachedToWindow) viewTreeObserver.addOnGlobalLayoutListener(listener)
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = viewTreeObserver.addOnGlobalLayoutListener(listener)
            override fun onViewDetachedFromWindow(v: View) = viewTreeObserver.removeOnGlobalLayoutListener(listener)
        })
    }
}

/**
 * HA's dialog surface: `--ha-dialog-surface-background`, else `--card-background-color` (never `--ha-card-background`).
 */
internal fun dialogSurface(theme: ResolvedTheme): Int =
    ThemeResolver.parseColor(theme.vars["ha-dialog-surface-background"])
        ?: ThemeResolver.parseColor(theme.vars["card-background-color"])
        ?: theme.cardBackgroundColor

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

    fun style(theme: ResolvedTheme, dialog: Boolean, radius: Float) {
        wide = dialog
        background = GradientDrawable().apply {
            setColor(dialogSurface(theme))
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
        val height = (offered - Math.round((if (wide) 8f else 48f) * dp)).coerceAtLeast(0)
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

/**
 * HA's dialog shadow under a centred dialog's surface (`box-shadow: var(--wa-shadow-l)`, `--ha-box-shadow-l`): `0 6px
 * 12px -3px` and `0 16px 32px -6px`, black at 12 % and 20 % (40 % and 55 % in a dark theme), each a shadow layer on
 * the surface inset by its spread. As CSS draws an outer shadow, only outside the dialog's own rounded rect: nothing
 * under the dialog, so a fading dialog shows no card of its own color. It follows [panel] as it moves, scales and
 * fades. Android 9 and later on a hardware canvas ([Platform.hasHardwareShapeShadows]); a software canvas always.
 */
internal class DialogShadow(
    private val dark: Boolean,
    private val dp: Float,
    private val radiusPx: Float,
    private val surface: Int,
    private val medium: Boolean = false,
) {
    class Layer(val dy: Float, val blur: Float, val spread: Float, val alpha: Float)

    companion object {
        /** Both ha-dialog and ha-bottom-sheet use Web Awesome's --wa-shadow-l. */
        fun largeLayers(dark: Boolean) = if (dark) {
            listOf(Layer(6f, 12f, -3f, 0.4f), Layer(16f, 32f, -6f, 0.55f))
        } else {
            listOf(Layer(6f, 12f, -3f, 0.12f), Layer(16f, 32f, -6f, 0.2f))
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val outside = Path()
    private val layers = when {
        medium && dark -> listOf(Layer(3f, 6f, -1f, 0.349f), Layer(8f, 16f, -2f, 0.451f))
        medium -> listOf(Layer(3f, 6f, -1f, 0.102f), Layer(8f, 16f, -2f, 0.149f))
        else -> largeLayers(dark)
    }

    fun draw(canvas: Canvas, panel: View) {
        if (panel.width <= 0 || panel.alpha <= 0f) return
        if (canvas.isHardwareAccelerated && !dev.glassworks.platform.Platform.hasHardwareShapeShadows) return
        canvas.save()
        canvas.translate(panel.left + panel.translationX, panel.top + panel.translationY)
        canvas.scale(panel.scaleX, panel.scaleY, panel.width / 2f, panel.height / 2f)
        // Everything but the dialog's own rounded rect: the shadow shows around it, never under it.
        outside.reset()
        rect.set(0f, 0f, panel.width.toFloat(), panel.height.toFloat())
        outside.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
        outside.fillType = Path.FillType.INVERSE_WINDING
        canvas.clipPath(outside)
        for (l in layers) {
            // A CSS blur radius is twice the deviation; Android's shadow radius r is a deviation of 0.57735 r + 0.5.
            val sigma = l.blur / 2f * dp
            val r = ((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f)
            val a = (l.alpha * panel.alpha * 255).roundToInt().coerceIn(0, 255)
            paint.color = surface
            paint.setShadowLayer(r, 0f, l.dy * dp, Color.argb(a, 0, 0, 0))
            val inset = -l.spread * dp
            rect.set(inset, inset, panel.width - inset, panel.height - inset)
            val corner = (radiusPx - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
        paint.clearShadowLayer()
        canvas.restore()
    }
}

/**
 * The weight of More Info's breadcrumb (the area and device over the entity's name) for [user] (`auth/current_user`):
 * HA's dialog makes an admin's a `<button>` that opens the device, whose UA font resets the weight to 400, and anyone
 * else's a `<p>`, which inherits the header title's 500 (`.header-title`, ha-dialog-header.ts; ha-more-info-dialog.ts).
 * Device parity run: the update cases' user isn't an admin, and HA's "Hallway Display" read 19.7 % heavier.
 */
internal fun moreInfoBreadcrumbWeight(user: JSONObject?): Int =
    if (user?.optBoolean("is_admin", false) == true) Inter.REGULAR else Inter.MEDIUM

/** `_hideTooltip(500)`: how long a More Info slider's value stays after a key comes up. */
private const val BUBBLE_AFTER_KEY_MS = 500L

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

    var active = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** `ha-control-slider`'s `min` (a light's brightness: 1); its `max` is 100. */
    var min = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var dragging = false
        private set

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
    var says: (Float) -> String = { HaFormat.formatNumberWithUnit(it.roundToInt(), "%") }
    private val pan = PanStart(this)

    private fun showBubble() {
        bubble?.show(says(pct), ((pct - min) / (100f - min)).coerceIn(0f, 1f), if (showHandle) SliderBubble.Track.START_HANDLE else SliderBubble.Track.START)
    }

    /** The drag is dropped: the slider goes back to HA's value, and nothing is sent. */
    fun cancelDrag() {
        if (!dragging) return
        dragging = false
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
        trackPaint.color = if (active || dragging) CardSurface.withAlpha(activeColor, 0.20f) else CardSurface.withAlpha(NEUTRAL, 0.10f)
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
                dragging = true
                pan.begin(event.x, event.y)
                track(event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                track(event.y)
                if (pan.drags(event.x, event.y)) showBubble()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                track(event.y)
                dragging = false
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
        const val NEUTRAL = 0xFF888888.toInt()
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
    private var downY = 0f

    var onToggle: ((Boolean) -> Unit)? = null

    init {
        // A switch for TalkBack and a keyboard: a click flips it, as a tap does.
        isClickable = true
        isFocusable = true
        if (contentDescription == null) contentDescription = HaText.ui("ui.card.common.toggle")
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

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downY = event.y
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val dy = event.y - downY
                if (abs(dy) > DRAG_DP * dp) {
                    // A drag sets the direction it went: up on, down off (no second flip through performClick).
                    val next = dy < 0f
                    if (next != on) {
                        setOn(next)
                        onToggle?.invoke(next)
                    }
                    super.performClick()
                } else {
                    performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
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
 * HA's color temperature slider: a 36 dp rounded pill running from warm amber at the top (the light's minimum
 * Kelvin) to cool sky blue at the bottom (its maximum), with a white 44×5 dp bar at the current temperature. Without
 * one ([setKelvin] with null: the light is off, or shows a color) there's no bar, as `ha-control-slider` draws no cursor.
 */
internal class ColorTempSliderView(context: Context, private val minK: Int, private val maxK: Int) : View(context) {
    private val dp = resources.displayMetrics.density
    private val rect = RectF()
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val barOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = 0x33000000
    }
    private val barRect = RectF()
    private var kelvin: Int? = null
    private val lowest = minOf(minK, maxK)
    private val highest = maxOf(minK, maxK)

    /** Where the bar is drawn (0 = top), animated towards [kelvin]'s place. */
    private var shown = 0f
    private var animator: ValueAnimator? = null

    var dragging = false
        private set

    /** A drag or a key edit is under way: what the slider and its caption show is the user's, not HA's. */
    val adjusting: Boolean get() = dragging || access.editing
    var onChange: ((Int) -> Unit)? = null
    var onRelease: ((Int) -> Unit)? = null

    /**
     * `_ctColorCursorMoved`: the temperature under a moving finger, at most every half second ([LivePick]). A key held
     * down sends on release alone, unlike HA's: focus leaving drops the edit here, and a value sent can't be taken back.
     */
    var onPreview: ((Int) -> Unit)? = null
    private var previewed: Int? = null
    private val live = LivePick(this) { if (dragging && isEnabled) kelvin?.let { onPreview?.invoke(it) } }

    /** TalkBack and keys: a Kelvin slider; an arrow moves it 1 K, `ha-control-slider`'s step here. */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { lowest }, max = { highest }, step = { 1 },
        value = { kelvin ?: lowest },
        preview = { k ->
            animator?.cancel()
            kelvin = k
            shown = fractionOf(k, minK, maxK)
            invalidate()
            onChange?.invoke(k)
            showBubble()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { k ->
            bubble?.hide(BUBBLE_AFTER_KEY_MS)
            onRelease?.invoke(k)
        },
        // Back to HA's value, caption included (onChange), as a cancelled drag does: nothing is sent.
        restore = ::restore,
        // In kelvin, as the caption reads it, not as a percentage of the range.
        valueText = { k -> if (kelvin == null) HaText.ui("state.default.unknown") else says(k) },
    )

    /** The value beside it while it moves ([SliderBubble]). */
    var bubble: SliderBubble? = null
    private val pan = PanStart(this)

    private fun says(k: Int) = HaFormat.formatNumberWithUnit(k, "K")

    private fun showBubble() {
        // `inverted`: the warm end, at the top, is the lowest.
        kelvin?.let { bubble?.show(says(it), 1f - fractionOf(it, minK, maxK), SliderBubble.Track.CURSOR) }
    }

    init {
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
        // `ha-control-slider`: an unknown value isn't announced as the lowest one.
        if (kelvin == null) {
            info.rangeInfo = null
            if (!dev.glassworks.platform.Platform.hasStateDescription) info.text = HaText.ui("state.default.unknown")
        }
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

    /** The temperature bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    /**
     * Moves the bar to [k]: animated over 180 ms on screen, snapped before attach and where there was none. Null takes
     * it away. Ignored mid-drag.
     */
    fun setKelvin(k: Int?) {
        bound = k
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        show(k)
    }

    /** Back to HA's value after a dropped edit, caption included (onChange): nothing is sent. */
    private fun restore() {
        bubble?.hide()
        show(bound)
        bound?.let { onChange?.invoke(it) }
    }

    private fun show(k: Int?) {
        val c = k?.coerceIn(lowest, highest)
        val was = kelvin
        if (c == was) return
        kelvin = c
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        animator?.cancel()
        animator = null
        if (c == null || was == null) {
            if (c != null) shown = fractionOf(c, minK, maxK)
            invalidate()
            return
        }
        val from = shown
        val to = fractionOf(c, minK, maxK)
        animator = HaMotion.run(this, MOTION_MS) { t ->
            shown = HaMotion.lerp(from, to, t)
            invalidate()
        }
    }

    /** The drag is dropped, and nothing more is sent: the slider goes back to HA's value. */
    fun cancelDrag() {
        if (!dragging) return
        live.end()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        restore()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) cancelDrag()
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        bubble?.remove()
        animator?.cancel()
        animator = null
        kelvin?.let { shown = fractionOf(it, minK, maxK) }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(rect, 36f * dp, 36f * dp, Path.Direction.CW)
        fill.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), GRADIENT, null, android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Nothing to draw at no size; one shorter than the bar's 14 dp insets (a squeezed layout) keeps the bar inside.
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(rect, fill)
        canvas.restore()
        if (kelvin == null) return
        val y = (shown * h).coerceIn(minOf(14f * dp, h / 2f), h - minOf(14f * dp, h / 2f))
        val hw = 22f * dp
        val hh = 2.5f * dp
        barRect.set(w / 2f - hw, y - hh, w / 2f + hw, y + hh)
        canvas.drawRoundRect(barRect, hh, hh, bar)
        canvas.drawRoundRect(barRect, hh, hh, barOutline)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                previewed = bound
                live.end()
                pan.begin(event.x, event.y)
                track(event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                track(event.y)
                // `_ctPickerValue === ct`: nothing new to send.
                if (pan.drags(event.x, event.y)) {
                    showBubble()
                    if (kelvin != previewed) {
                        previewed = kelvin
                        live.changed()
                    }
                }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                track(event.y)
                live.end()
                dragging = false
                bubble?.hide()
                parent?.requestDisallowInterceptTouchEvent(false)
                kelvin?.let { onRelease?.invoke(it) }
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
        animator?.cancel()
        animator = null
        val k = kelvinAt(y / height.toFloat().coerceAtLeast(1f), minK, maxK)
        kelvin = k
        shown = fractionOf(k, minK, maxK)
        invalidate()
        onChange?.invoke(k)
    }

    companion object {
        private const val MOTION_MS = 180L
        const val DEFAULT_MIN_K = 2000
        const val DEFAULT_MAX_K = 6500

        /** Warm amber → warm white → neutral white → cool sky blue, top to bottom. */
        val GRADIENT = intArrayOf(0xFFFF9329.toInt(), 0xFFFFD6AA.toInt(), 0xFFFFFDF7.toInt(), 0xFFA6C8FF.toInt())

        /** Kelvin at [fraction] (0 = top, warm) of the pill, to the kelvin (`steppedValue`); the ends are the light's own limits. */
        fun kelvinAt(fraction: Float, minK: Int, maxK: Int): Int {
            val f = fraction.coerceIn(0f, 1f)
            if (f <= 0f) return minK
            if (f >= 1f) return maxK
            return Math.round(minK + (maxK - minK) * f).coerceIn(minOf(minK, maxK), maxOf(minK, maxK))
        }

        /** Where [kelvin] sits on the pill, 0 (top) to 1 (bottom). */
        fun fractionOf(kelvin: Int, minK: Int, maxK: Int): Float =
            if (maxK == minK) 0.5f else ((kelvin - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
    }
}

/**
 * HA 2026's cover position slider: a purple 36 dp pill that fills from the top down as the cover closes (70 %
 * open fills the top 30 %), with a white 44×4 dp handle 14 dp above the bottom of the fill. Dragging up opens.
 */
internal class VerticalCoverSliderView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val rect = RectF()
    private val clip = Path()
    private val handleRect = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CardSurface.withAlpha(PURPLE, 0.18f) }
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

    /** Moves the fill to [value] % open: animated over 180 ms on screen, snapped before attach. Ignored mid-drag. */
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
        clip.reset()
        clip.addRoundRect(rect, 36f * dp, 36f * dp, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(rect, track)
        val bottom = (1f - shown.coerceIn(0f, 100f) / 100f) * h
        if (bottom > 0f) {
            canvas.drawRect(0f, 0f, w, bottom, fill)
            val y = (bottom - 14f * dp).coerceAtLeast(10f * dp)
            val hw = 22f * dp
            handleRect.set(w / 2f - hw, y - 2f * dp, w / 2f + hw, y + 2f * dp)
            canvas.drawRoundRect(handleRect, 2f * dp, 2f * dp, handle)
        }
        canvas.restore()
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
        const val PURPLE = 0xFF8E63C9.toInt()

        /** The cover header for a position: "Closed", "Open · 70%", "Open". */
        fun stateText(value: Number): String {
            // computeCoverPositionStateDisplay checks the raw endpoints before rounding the percentage.
            val pct = value.toDouble()
            fun word(state: String) = HaDisplay.domainStateLabel("cover", state) ?: state.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
            return when {
                pct <= 0.0 -> word("closed")
                pct >= 100.0 -> word("open")
                else -> "${word("open")} · ${HaFormat.formatNumber(CoverLogic.jsRound(pct))}${HaFormat.blankBeforePercent(HaLocale.current)}%"
            }
        }

        /** The bottom edge of the purple fill for a cover [pct] open on a pill [height] tall. */
        fun fillBottom(pct: Int, height: Float): Float = (1f - pct.coerceIn(0, 100) / 100f) * height

        /** The position a finger at [y] asks for: the top is fully open, the bottom closed. */
        fun positionAt(y: Float, height: Float): Int =
            Math.round((1f - y / height.coerceAtLeast(1f)) * 100f).coerceIn(0, 100)
    }
}
