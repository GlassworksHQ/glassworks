/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.GeckoTextCentre
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.SlowTicker
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** The numerals' text: the dashboard's font [scale], `--ha-font-weight-medium` and `--ha-font-size-l`. */
internal data class AnalogNumerals(val scale: Float, val weight: Int, val largeCss: Float)

internal data class AnalogDialSpec(
    val dp: Float,
    val numerals: AnalogNumerals,
    val clockSizePx: Float,
    val padPx: Float,
    val borderPx: Int,
    val sizeKey: String,
    val ticksMode: String,
    val faceStyle: String,
    val primaryTextColor: Int,
    val dividerColor: Int,
    val faceBackground: CssBackground?,
    val faceRadiusPx: Float,
) {
    val border: Boolean get() = borderPx > 0
    val isNumbers: Boolean get() = faceStyle != "markers" && "numbers" in faceStyle.split('_')
    val isRoman: Boolean get() = faceStyle != "markers" && "roman" in faceStyle.split('_')
    val isUpright: Boolean get() = "upright" in faceStyle.split('_')
}

internal data class AnalogDateSpec(
    val dp: Float,
    val fontScale: Float,
    /** `--ha-font-weight-medium`. */
    val weight: Int,
    val lineCount: Int,
    val fontSizeCss: Float,
    val lineHeightFactor: Float,
    val widthFraction: Float,
    val topFraction: Float,
    val padPx: Float,
    val borderPx: Int,
    val clockSizePx: Float,
    val textColor: Int,
)

internal data class AnalogHandSpec(
    val handWidthPx: Float,
    val handHeightPx: Float,
    val cornerRadiusPx: Float,
    val handColor: Int,
    val handOpacity: Float,
    val shadowBlurPx: Float,
    val centerDotPx: Float = 0f,
    val centerDotColor: Int = 0,
)

internal fun analogWithAlpha(color: Int, factor: Float): Int {
    val a = (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255)
    return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
}

/**
 * Static dial layer: optional face background, optional 2 px circle `.dial-border`, tick marks, and real
 * [TextView] children for `.tick .number` (`numbers`, `numbers_upright`, `roman`, `roman_upright`).
 */
internal class AnalogDialView(context: Context, private val spec: AnalogDialSpec) : ViewGroup(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val numeralViews = ArrayList<Pair<Float, TextView>>()
    private val numLinePx: Float
    private val gradientBg: CssBackgroundDrawable? =
        spec.faceBackground?.takeIf { it.layers.isNotEmpty() }?.let { CssBackgroundDrawable(it, spec.dp, spec.faceRadiusPx) }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val numFontCss = when (spec.sizeKey) {
            "small" -> 12f
            "large" -> spec.numerals.largeCss
            else -> 14f
        }
        numLinePx = numFontCss * spec.numerals.scale * 1.2f * spec.dp

        if ((spec.isNumbers || spec.isRoman) && spec.ticksMode != "none") {
            val entries: List<Pair<Float, Int>> = when (spec.ticksMode) {
                "quarter" -> listOf(0f to 12, 90f to 3, 180f to 6, 270f to 9)
                else -> List(12) { i -> (i * 30f) to ((i + 11) % 12 + 1) }
            }
            for ((deg, n) in entries) {
                val label = if (spec.isRoman) ROMAN[n] else n.toString()
                val tv = TextView(context).apply {
                    text = label
                    setTextColor(spec.primaryTextColor)
                    alpha = 0.8f
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, numFontCss * spec.numerals.scale * spec.dp)
                    cssTypeface = VitroFonts.typeface(context, spec.numerals.weight, numFontCss)
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    maxLines = 1
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                    val fm = paint.fontMetrics
                    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, paint.textSize, numLinePx)
                    text = android.text.SpannableString(label).apply {
                        setSpan(DateCardView.FlowLineSpan(numLinePx, above, 0f), 0, label.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
                    }
                }
                numeralViews += deg to tv
                addView(tv)
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for ((_, tv) in numeralViews) tv.measure(unspec, unspec)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cx = width / 2f
        val cy = height / 2f
        val inset = spec.padPx + spec.borderPx
        for ((deg, tv) in numeralViews) {
            val tw = tv.measuredWidth
            val th = tv.measuredHeight
            // `.tick .number { top: 0%; left: 50%; transform: translate(-50%, 35%) }` inside `.line`:
            // center sits at inset + 0.85 * lineHeight from the top of the dial's padding box; keep fractional
            // placement via translationX/Y to match GeckoView's rotated-transform sub-pixel positioning.
            val rad = deg * PI / 180.0
            val radius = (cy - inset) - 0.85f * numLinePx
            val nx = cx + (radius * sin(rad)).toFloat()
            val ny = cy - (radius * cos(rad)).toFloat()
            val exactLeft = nx - tw / 2f
            val exactTop = ny - th / 2f
            val left = exactLeft.roundToInt()
            val top = exactTop.roundToInt()
            tv.layout(left, top, left + tw, top + th)
            // Along its own line, which a tilted number's view is turned to.
            val turn = if (spec.isUpright) 0.0 else rad
            val off = tv.layout?.let { GeckoTextCentre.geckoCentreOffset(it, tv.text, tw, tv.paint, spec.dp) } ?: 0f
            tv.translationX = exactLeft - left + (off * cos(turn)).toFloat()
            tv.translationY = exactTop - top + (off * sin(turn)).toFloat()
            tv.pivotX = tw / 2f
            tv.pivotY = th / 2f
            tv.rotation = if (spec.isUpright) 0f else deg
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val grad = gradientBg
        if (grad != null) {
            grad.setBounds(0, 0, width, height)
            grad.draw(canvas)
        } else {
            spec.faceBackground?.color?.let { bg ->
                paint.style = Paint.Style.FILL
                paint.color = bg
                rect.set(0f, 0f, width.toFloat(), height.toFloat())
                canvas.drawRoundRect(rect, spec.faceRadiusPx, spec.faceRadiusPx, paint)
            }
        }
        if (spec.border) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = spec.borderPx.toFloat()
            paint.color = spec.dividerColor
            canvas.drawCircle(cx, cy, spec.clockSizePx / 2f - spec.borderPx / 2f, paint)
        }
        if (spec.ticksMode != "none") drawTicks(canvas, cx, cy)
    }

    private fun drawTicks(canvas: Canvas, cx: Float, cy: Float) {
        val topY = spec.padPx + spec.borderPx
        val hasNum = spec.isNumbers || spec.isRoman
        val hourH = spec.clockSizePx * (if (hasNum) 0.03f else 0.07f)
        val minH = spec.clockSizePx * (if (hasNum) 0.015f else 0.04f)
        val hourW = 2f * spec.dp
        val minW = 1f * spec.dp
        val tickRad = 1f * spec.dp
        val hourColor = analogWithAlpha(spec.primaryTextColor, 0.8f)
        val minColor = analogWithAlpha(spec.primaryTextColor, 0.5f)
        paint.style = Paint.Style.FILL

        fun drawTick(deg: Float, isHour: Boolean) {
            val tw = if (isHour) hourW else minW
            val th = if (isHour) hourH else minH
            paint.color = if (isHour) hourColor else minColor
            // Axis-aligned cardinal ticks snap their 4 edges to integer device px in dial space, matching GeckoView.
            when (deg) {
                0f -> {
                    rect.set((cx - tw / 2f).roundToInt().toFloat(), topY.roundToInt().toFloat(), (cx + tw / 2f).roundToInt().toFloat(), (topY + th).roundToInt().toFloat())
                    canvas.drawRoundRect(rect, tickRad, tickRad, paint)
                }
                90f -> {
                    val right = width - topY
                    rect.set((right - th).roundToInt().toFloat(), (cy - tw / 2f).roundToInt().toFloat(), right.roundToInt().toFloat(), (cy + tw / 2f).roundToInt().toFloat())
                    canvas.drawRoundRect(rect, tickRad, tickRad, paint)
                }
                180f -> {
                    val bottom = height - topY
                    rect.set((cx - tw / 2f).roundToInt().toFloat(), (bottom - th).roundToInt().toFloat(), (cx + tw / 2f).roundToInt().toFloat(), bottom.roundToInt().toFloat())
                    canvas.drawRoundRect(rect, tickRad, tickRad, paint)
                }
                270f -> {
                    rect.set(topY.roundToInt().toFloat(), (cy - tw / 2f).roundToInt().toFloat(), (topY + th).roundToInt().toFloat(), (cy + tw / 2f).roundToInt().toFloat())
                    canvas.drawRoundRect(rect, tickRad, tickRad, paint)
                }
                else -> {
                    canvas.save()
                    canvas.rotate(deg, cx, cy)
                    rect.set(cx - tw / 2f, topY, cx + tw / 2f, topY + th)
                    canvas.drawRoundRect(rect, tickRad, tickRad, paint)
                    canvas.restore()
                }
            }
        }

        when (spec.ticksMode) {
            "quarter" -> for (i in 0 until 4) drawTick(i * 90f, isHour = true)
            "minute" -> for (i in 0 until 60) drawTick(i * 6f, isHour = i % 5 == 0)
            else -> for (i in 0 until 12) drawTick(i * 30f, isHour = true)
        }
    }

    private companion object {
        val ROMAN = arrayOf("", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII")
    }
}

/** `.date` container inside the dial, holding one [AnalogDateLine] marquee per line. */
internal class AnalogDateBox(context: Context, private val spec: AnalogDateSpec) : ViewGroup(context), HoldsStill {
    private val lines = ArrayList<AnalogDateLine>(spec.lineCount)

    /** Notified when any line starts or stops overflowing (so the dial can toggle its hardware layer). */
    var onScrollingChanged: (() -> Unit)? = null

    /** True while at least one date line is wider than its box and actively scrolling. */
    val isScrolling: Boolean get() = lines.any { it.isScrolling }

    init {
        clipChildren = false
        clipToPadding = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val lineHeightPx = spec.fontSizeCss * spec.fontScale * spec.lineHeightFactor * spec.dp
        for (i in 0 until spec.lineCount) {
            val tv = TextView(context).apply {
                setTextColor(spec.textColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, spec.fontSizeCss * spec.fontScale * spec.dp)
                cssTypeface = VitroFonts.typeface(context, spec.weight, spec.fontSizeCss)
                includeFontPadding = false
                maxLines = 1
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val line = AnalogDateLine(context, tv, lineHeightPx, spec.dp) { onScrollingChanged?.invoke() }
            lines += line
            addView(line)
        }
    }

    fun setLines(values: List<String>) {
        for (i in 0 until lines.size) lines[i].setText(values.getOrElse(i) { "" })
    }

    fun setWaiting(waiting: Boolean) {
        for (line in lines) line.setWaiting(waiting)
    }

    override fun holdStill() {
        for (line in lines) line.holdStill()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val innerSize = (spec.clockSizePx - 2f * spec.borderPx).coerceAtLeast(0f)
        val boxW = (innerSize * spec.widthFraction).roundToInt()
        val wSpec = MeasureSpec.makeMeasureSpec(boxW, MeasureSpec.EXACTLY)
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (line in lines) line.measure(wSpec, unspec)
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val innerSize = (spec.clockSizePx - 2f * spec.borderPx).coerceAtLeast(0f)
        val cx = width / 2f
        val centerY = spec.padPx + spec.borderPx + innerSize * spec.topFraction
        var totalH = 0
        for (line in lines) totalH += line.measuredHeight
        var y = (centerY - totalH / 2f).roundToInt()
        for (line in lines) {
            val left = (cx - line.measuredWidth / 2f).roundToInt()
            line.layout(left, y, left + line.measuredWidth, y + line.measuredHeight)
            y += line.measuredHeight
        }
    }
}

/**
 * Shared marquee driver for HA's `<ha-marquee-text>` on both analog (`speed="5"`) and digital (`speed="10"`) clock
 * dates: runs on [SlowTicker] (~15 fps), sleeps with a single delayed callback for the 1.5 s end pauses, stops when
 * [Attention.away], system animations are off, off-screen ([OnScreenWatch]), paused, hidden, detached, or [holdStill].
 */
internal class ClockMarquee(
    private val host: View,
    private val speedDp: Float,
    private val pauseMs: Long,
    private val onOffset: (Float) -> Unit,
    private val onOverflowChanged: (() -> Unit)? = null,
) {
    private val onScreen = OnScreenWatch(host) { follow() }
    var offset = 0f
        private set
    private var maxOffset = 0
    private var leftward = true
    private var lastTick = 0L
    private var waiting = false
    private var held = false
    private var attached = false

    /** True when the text overflows and animations allow scrolling. */
    val isScrolling: Boolean
        get() = maxOffset > 0 && !held && !waiting && AnimatorScale.animating(host.context)

    private val resumePause = host.guardedRunnable("clock-marquee-pause") {
        lastTick = 0L
        follow()
    }
    private val stepRun = host.guardedRunnable("clock-marquee") { step() }

    private fun stopTimers() {
        SlowTicker.drop(this)
        host.removeCallbacks(resumePause)
        Attention.forget(this)
        lastTick = 0L
    }

    fun setWaiting(w: Boolean) {
        if (waiting == w) return
        waiting = w
        follow()
        onOverflowChanged?.invoke()
    }

    fun holdStill() {
        held = true
        restart()
        onOverflowChanged?.invoke()
    }

    fun onAttached() {
        attached = true
        onScreen.attach()
        restart()
        onOverflowChanged?.invoke()
    }

    fun onDetached() {
        attached = false
        onScreen.detach()
        stopTimers()
        onOverflowChanged?.invoke()
    }

    fun onVisibilityChanged() {
        if (attached) onScreen.follow()
        follow()
    }

    fun configure(nextMax: Int, forceRestart: Boolean) {
        val hadOverflow = maxOffset > 0
        if (nextMax != maxOffset || forceRestart) {
            maxOffset = nextMax
            restart()
            if (hadOverflow != (maxOffset > 0)) onOverflowChanged?.invoke()
        }
    }

    fun follow() {
        stopTimers()
        if (held || waiting || !host.isAttachedToWindow || !host.isShown || maxOffset <= 0 || !onScreen.onScreen) return
        if (!AnimatorScale.animating(host.context)) {
            if (offset != 0f) {
                offset = 0f
                leftward = true
                onOffset(0f)
            }
            return
        }
        if (Attention.away()) {
            Attention.onBack(this) { follow() }
            return
        }
        SlowTicker.next(this, stepRun::run)
    }

    fun restart() {
        stopTimers()
        offset = 0f
        leftward = true
        onOffset(0f)
        follow()
    }

    private fun step() {
        if (held || waiting || !host.isAttachedToWindow || !host.isShown || maxOffset <= 0 || !onScreen.onScreen) {
            stopTimers()
            return
        }
        if (!AnimatorScale.animating(host.context)) {
            stopTimers()
            if (offset != 0f) {
                offset = 0f
                leftward = true
                onOffset(0f)
            }
            return
        }
        if (Attention.away()) {
            stopTimers()
            Attention.onBack(this) { follow() }
            return
        }
        val now = SystemClock.uptimeMillis()
        val dt = if (lastTick == 0L) SlowTicker.FRAME_MS / 1000f else ((now - lastTick) / 1000f).coerceAtMost(0.2f)
        lastTick = now
        val dp = host.resources.displayMetrics.density
        var hitEnd = false
        if (leftward) {
            offset += speedDp * dp * dt
            if (offset >= maxOffset) {
                offset = maxOffset.toFloat()
                leftward = false
                hitEnd = true
            }
        } else {
            offset -= speedDp * dp * dt
            if (offset <= 0f) {
                offset = 0f
                leftward = true
                hitEnd = true
            }
        }
        onOffset(offset)
        if (hitEnd) {
            lastTick = 0L
            host.postDelayed(resumePause, pauseMs)
        } else {
            SlowTicker.next(this, stepRun::run)
        }
    }
}

/** HA's `<ha-marquee-text class="date-line" speed="5" pause-duration="1500">` inside the analog dial. */
internal class AnalogDateLine(
    context: Context,
    private val tv: TextView,
    private val lineHeightPx: Float,
    private val dp: Float,
    onScrollingChanged: () -> Unit,
) : ViewGroup(context), HoldsStill {
    private var current = ""
    private var rtl = false
    private val marquee = ClockMarquee(
        host = this,
        speedDp = MARQUEE_SPEED_DP,
        pauseMs = MARQUEE_PAUSE_MS,
        onOffset = { off -> tv.translationX = if (rtl) off else -off },
        onOverflowChanged = onScrollingChanged,
    )

    val isScrolling: Boolean get() = marquee.isScrolling

    init {
        clipChildren = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(tv)
    }

    fun setText(value: String) {
        if (value == current) return
        current = value
        val fm = tv.paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.paint.textSize, lineHeightPx)
        tv.text = if (value.isEmpty()) "" else android.text.SpannableString(value).apply {
            setSpan(DateCardView.FlowLineSpan(lineHeightPx, above, 0f), 0, value.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        requestLayout()
    }

    fun setWaiting(w: Boolean) = marquee.setWaiting(w)

    override fun holdStill() = marquee.holdStill()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        marquee.onAttached()
    }

    override fun onDetachedFromWindow() {
        marquee.onDetached()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        marquee.onVisibilityChanged()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        tv.measure(unspec, unspec)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), max(lineHeightPx.roundToInt(), tv.measuredHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        clipBounds = Rect(0, 0, w, h)
        val tw = tv.measuredWidth
        val fits = tw <= w
        rtl = pageRtl(this)
        val x = when {
            fits -> (w - tw) / 2
            rtl -> w - tw
            else -> 0
        }
        val y = (h - tv.measuredHeight) / 2
        tv.layout(x, y, x + tw, y + tv.measuredHeight)
        marquee.configure((tw - w).coerceAtLeast(0), changed)
    }

    private companion object {
        const val MARQUEE_SPEED_DP = 5f
        const val MARQUEE_PAUSE_MS = 1_500L
    }
}

/**
 * One hand overlay view: pre-renders the hand rounded rect + its symmetric blurred shadow ONCE into a tiny cached
 * software [Bitmap] (cleared on detach), so every draw only calls `canvas.rotate` + `canvas.drawBitmap` with zero
 * per-frame blur cost and zero allocations. Optional [AnalogHandSpec.centerDotPx] draws `.center-dot` underneath the
 * minute hand (exact HA DOM order: `.center-dot` before `.hand.minute`, both at `z-index: 3`).
 */
internal open class HandView(context: Context, private val spec: AnalogHandSpec) : View(context) {
    var angleDeg: Float = 0f
        protected set

    private var cached: Bitmap? = null
    private var cachedCx = Float.NaN
    private var cachedCy = Float.NaN
    private var pivotXInBmp = 0f
    private var pivotYInBmp = 0f
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = spec.centerDotColor
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setAngle(deg: Float) {
        if (deg == angleDeg) return
        angleDeg = deg
        invalidate()
    }

    private fun ensureBitmap(cx: Float, cy: Float): Bitmap? {
        cached?.let { if (!it.isRecycled && cachedCx == cx && cachedCy == cy) return it }
        val blurR = if (spec.shadowBlurPx > 0f) MeteoconView.blurRadius(spec.shadowBlurPx) else 0f
        val pad = ceil(max(spec.shadowBlurPx * 3f, blurR * 1.5f)).coerceAtLeast(1f)
        // Snap the upright hand rect to integer device px at (cx, cy), matching GeckoView's axis-aligned snapping
        // without fractional FILTER_BITMAP_FLAG blur when the hand is upright (0 deg).
        val leftPx = (cx - spec.handWidthPx / 2f).roundToInt()
        val rightPx = (cx + spec.handWidthPx / 2f).roundToInt()
        val topPx = (cy - spec.handHeightPx).roundToInt()
        val bottomPx = cy.roundToInt()
        val snappedW = (rightPx - leftPx).coerceAtLeast(1).toFloat()
        val snappedH = (bottomPx - topPx).coerceAtLeast(1).toFloat()
        val bw = ceil(snappedW + 2f * pad).toInt().coerceAtLeast(1)
        val bh = ceil(snappedH + 2f * pad).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rect = RectF(pad, pad, pad + snappedW, pad + snappedH)
        if (blurR > 0f) {
            val shadowAlpha = (0x33 * spec.handOpacity).roundToInt().coerceIn(0, 255)
            val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(shadowAlpha, 0, 0, 0)
                maskFilter = BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL)
            }
            c.drawRoundRect(rect, spec.cornerRadiusPx, spec.cornerRadiusPx, sp)
        }
        val fp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = analogWithAlpha(spec.handColor, spec.handOpacity)
        }
        c.drawRoundRect(rect, spec.cornerRadiusPx, spec.cornerRadiusPx, fp)
        pivotXInBmp = pad + (cx - leftPx)
        pivotYInBmp = pad + (cy - topPx)
        cachedCx = cx
        cachedCy = cy
        cached = bmp
        return bmp
    }

    override fun onDetachedFromWindow() {
        cached = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        if (spec.centerDotPx > 0f) canvas.drawCircle(cx, cy, spec.centerDotPx / 2f, dotPaint)
        val bmp = ensureBitmap(cx, cy) ?: return
        canvas.save()
        canvas.rotate(angleDeg, cx, cy)
        canvas.drawBitmap(bmp, cx - pivotXInBmp, cy - pivotYInBmp, bmpPaint)
        canvas.restore()
    }
}

/**
 * Second-hand overlay view: runs on [SlowTicker] (~15 fps) when `seconds_motion: continuous`, animations are on,
 * and someone is looking (`!Attention.away()`); falls back to 1 step/second when `seconds_motion: tick`,
 * [Attention.away], or animations are off, and resumes smooth motion on [Attention.onBack]. Stops only when
 * paused, hidden, off-screen ([OnScreenWatch]), detached, or [holdStill].
 */
internal class SecondHandView(
    context: Context,
    spec: AnalogHandSpec,
    private val isSmooth: Boolean,
    private val isActive: () -> Boolean,
    private val scheduleStep: (Long) -> Unit,
    private val cancelStep: () -> Unit,
    private val computeSecondDeg: (Boolean) -> Float,
    private val nowMs: () -> Long,
) : HandView(context, spec), HoldsStill {
    private val onScreen = OnScreenWatch(this) { startMotion() }
    private var animating = false
    private var held = false
    var runningSmooth = false
        private set
    var runningStepped = false
        private set

    fun startMotion() {
        if (held) return
        animating = AnimatorScale.animating(context)
        invalidate()
    }

    fun stopMotion() {
        runningSmooth = false
        runningStepped = false
        SlowTicker.drop(this)
        cancelStep()
        Attention.forget(this)
    }

    fun stepNow() {
        if (held || !isActive()) {
            stopMotion()
            return
        }
        invalidate()
    }

    override fun holdStill() {
        held = true
        stopMotion()
        setAngle(0f)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        onScreen.attach()
        if (!held && isActive()) startMotion()
    }

    override fun onDetachedFromWindow() {
        onScreen.detach()
        stopMotion()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) onScreen.follow()
    }

    override fun onDraw(canvas: Canvas) {
        if (held) {
            super.onDraw(canvas)
            return
        }
        val active = isAttachedToWindow && isActive() && onScreen.showsAtDraw()
        val away = Attention.away()
        val smoothNow = active && isSmooth && animating && !away
        if (active) angleDeg = computeSecondDeg(!smoothNow)
        super.onDraw(canvas)
        if (!active) {
            stopMotion()
            return
        }
        if (smoothNow) {
            cancelStep()
            Attention.forget(this)
            runningStepped = false
            runningSmooth = true
            SlowTicker.next(this)
        } else {
            SlowTicker.drop(this)
            runningSmooth = false
            runningStepped = true
            if (isSmooth && animating && away) Attention.onBack(this) { startMotion() }
            val delay = (1_000L - (nowMs() % 1_000L)).coerceIn(16L, 1_000L)
            scheduleStep(delay)
        }
    }
}
