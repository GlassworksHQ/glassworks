/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.ui.ExactTextClip
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.HoldsStill
import dev.glassworks.engine.vitro.ui.LetterSpacing
import dev.glassworks.engine.vitro.ui.OnScreenWatch
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cardMoves
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One of Bubble's text lines (`.bubble-name`, `.bubble-state`) on its 18 px line. A text wider than its box scrolls as
 * Bubble's marquee (`text-scrolling.js`): the text, a 30% "|" (8 px before, 6 px after), the text again and another
 * separator, moving left by half its width in the time [settle] gives it, faded over 8 px at both edges. With
 * `scrolling_effect: false` it wraps onto two lines and ends with an ellipsis instead (`text-scrolling.js`'s
 * `applyNonScrollingLayout`: `white-space: normal; display: -webkit-box; -webkit-line-clamp: 2; text-overflow:
 * ellipsis`), laid out as GeckoView does ([GeckoWrapText]): the lines break at spaces, and the "…" goes after the second
 * line's own words ("Upstairs / Guest…" in a 150 px card), not after as many characters as fill it ("Guest Bed…",
 * which Android's END ellipsis gave: parity case m-bubble-state-wrap-sensor-long-name, #1311).
 */
internal class BubbleTextLine(
    private val ctx: VitroCardContext,
    private val look: BubbleLook.TextLook,
    private val scrolling: Boolean,
    /** Its line's height, CSS px. */
    private val lineHeight: Float = 18f,
    /** A text larger than its line shows past it ([spill]): a card's name and state, whose size its `styles` set. */
    spills: Boolean = true,
) : GeckoWrapText(ctx.context), HoldsStill, ExactTextClip {
    /** A line a card's `styles` don't reach. */
    constructor(ctx: VitroCardContext, size: Float, weight: Int, scrolling: Boolean, lineHeight: Float = 18f) :
        this(ctx, BubbleLook.TextLook(size, weight, 1f, ctx.theme.primaryTextColor, 0f, null), scrolling, lineHeight, spills = false)

    private val cssSize = look.size

    /** What the line says, before its `text-transform`. */
    var line: String = ""
        private set

    /**
     * A text larger than its line is drawn past it, up to the edge of the name's column: this many px of room over and
     * under the line, which its margins in the column take back.
     */
    val spill: Int = if (!spills) 0 else ceil(max(0f, cssSize * TALLEST - lineHeight) / 2f * ctx.dp * ctx.theme.fontScale).toInt()
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var startedAt = -1L

    // The marquee as Bubble keeps it (`scrollState`), brought up to date by [settle].
    private var animated = false
    private var durationMs = 0L
    private var boxCss = Float.NaN
    private var dirty = true

    /** The marquee held at [heldMs] into its scroll loop ([holdStill] / [holdStillAt]): no frame moves it. */
    private var held = false
    private var heldMs = 0L

    /** Keep following "Remove animations" while the line overflows, even when its frame loop is stopped. */
    private var animating = true
    private var stopWatchingScale: (() -> Unit)? = null

    /** Whether the hosting card explicitly paused this line (also covers media and sub-button lines). */
    private var hostPaused = false

    /** Whether this line is currently animating and keeping its card off a hardware layer. */
    internal var running = false
        private set
    private var cardMoving = false
    private val isolate = Runnable {
        if (running && isAttachedToWindow && !cardMoving) {
            cardMoving = true
            cardMoves(this, true)
        }
    }

    init {
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
        val scaled = ctx.scaledSp(cssSize)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaled)
        cssTypeface = VitroFonts.typeface(ctx.context, look.weight, scaled)
        if (look.spacingEm != 0f) setCssLetterSpacing(look.spacingEm)
        // Its `opacity` is in the color, not on the view: a view's also goes over the marquee's mask, which draws the
        // text at 0.7 of 0.7 (#4408).
        setTextColor(withAlpha(look.color, look.opacity))
        if (spill > 0) setPadding(0, spill, 0, spill)
        visibility = GONE // until it says something
        if (scrolling) {
            maxLines = 1
            setHorizontallyScrolling(true)
            gecko = false
            transformationMethod = PageParagraph
        } else {
            maxLines = 2
            clampLines = 2
            pageParagraph = true
        }
    }

    /** False hides the line whatever it says (`show_name: false`, a state line with no content). */
    var shown: Boolean = true
        set(v) { field = v; updateVisibility() }

    fun setLine(text: String) {
        line = text
        val value = look.show(text, ::pageLocale)
        if (wholeText.toString() == value) return
        val lines = lineCount
        // Each line of text on a line box of its own, and set with it at once: without, it's another height for a moment,
        // and every second of a timer lays the page out. An empty line has no box at all (a flex item with no content).
        if (value.isEmpty()) this.text = value else geckoLineBox(ctx, this, cssSize, lineHeight / cssSize, value)
        updateVisibility()
        // Its lines are broken as it's measured: one that stays on a single line has none to break.
        if (!scrolling && (lines > 1 || breaks())) requestLayout()
        invalidate()
    }

    /**
     * Bubble's `flush` (`text-scrolling.js`, v3.4.3), which runs before a frame when the text or the box's width (by 0.01
     * CSS px) changed. A line that stands still is measured by its text; one that scrolls by half its span, the text and
     * a separator, so it goes on scrolling in a box its text alone would fit. The loop takes that width at 16 CSS px a
     * second, at least 1 s, to 2 decimals. The first loop is timed by the text alone but also moves the separator, so a
     * name scrolls 8 to 18% faster until its text or width changes. Bubble then only writes `animation-duration`: the
     * animation's clock runs on, and the text jumps to where the new loop has it by then. A box that changes its width as
     * the line starts to scroll ([refits]) has it timed again a frame later, so its first loop is the second's already.
     */
    private fun settle() {
        measureTexts()
        if (width <= 0) return
        val box = availableCss ?: ((width - paddingLeft - paddingRight) / ctx.dp)
        // A template can widen a label between layout and draw. Bubble measures the two together in
        // requestAnimationFrame. Don't start scrolling against a box sized to the previous text:
        // the extra separator would keep it scrolling after layout. A running timer still settles.
        if (!animated && availableCss != null && measuredTextCss <= box + 0.5f && contentPx / ctx.dp > measuredTextCss) return
        if (!dirty && abs(box - boxCss) < 0.01f) return
        dirty = false
        boxCss = box
        val half = (contentPx + sepWidth) / ctx.dp
        val content = if (animated) half else contentPx / ctx.dp
        if (content <= box + 0.5f) { stop(); return }
        if (!animated) startedAt = -1L
        animated = true
        durationMs = (max(1f, (if (refits) half else content) / 16f) * 100f).roundToInt() * 10L
        syncOnScreen()
    }

    /** A sub-button measures its flex item before snapping the two edges, like getBoundingClientRect(). */
    private var availableCss: Float? = null
    private var measuredTextCss = 0f

    fun subButtonBox(available: Float, natural: Float) {
        if (availableCss != available || measuredTextCss != natural) dirty = true
        availableCss = available
        measuredTextCss = natural
    }

    /** Whether its box gets another width once it scrolls: a sub-button's, which shares the room with an arrow. */
    var refits = false
        set(v) { if (field != v) { field = v; dirty = true } }

    /** Back to a plain line: one that overflows again starts over. */
    private fun stop() {
        animated = false
        startedAt = -1L
        stand()
        syncOnScreen()
    }

    private fun syncOnScreen() {
        if (!scrolling || !animated || held || hostPaused || !isAttachedToWindow || windowVisibility != VISIBLE || !isShown) {
            stopWatching()
            return
        }
        if (stopWatchingScale == null) {
            stopWatchingScale = AnimatorScale.follow(context, ::resume)
            animating = AnimatorScale.animating(context)
        }
        if (animating) {
            val wasAttached = onScreen.isAttached
            onScreen.attach()
            if (!wasAttached) onScreen.follow()
        } else {
            stand()
            onScreen.detach()
        }
    }

    private fun stopWatching() {
        stopWatchingScale?.invoke()
        stopWatchingScale = null
        onScreen.detach()
    }

    /** Pauses or resumes ticking and scroll watching when the hosting card's pause state changes. */
    internal fun setHostPaused(paused: Boolean) {
        if (!scrolling) return
        hostPaused = paused
        if (paused) {
            stand()
            syncOnScreen()
        } else {
            resume()
        }
    }

    private fun startMoving() {
        if (running) return
        running = true
        if (!cardMoving) post(isolate)
    }

    private fun stand() {
        if (!running) return
        running = false
        removeCallbacks(isolate)
        if (cardMoving) {
            cardMoving = false
            cardMoves(this, false)
        }
    }

    /** Refreshes animation state and invalidates so an overflowing marquee can resume ticking. */
    internal fun resume() {
        if (!scrolling) return
        if (stopWatchingScale != null) animating = AnimatorScale.animating(context)
        syncOnScreen()
        if (!hostPaused) invalidate()
    }

    /** The separator with its margins, px: 8 CSS px before it, 6 after. */
    private val sepWidth: Float get() = sepPx + 14f * ctx.dp

    private fun breaks(): Boolean { measureTexts(); return max(widthPx, contentPx) > width - paddingLeft - paddingRight }

    private fun updateVisibility() {
        val shows = shown && wholeText.isNotEmpty()
        visibility = if (shows) VISIBLE else GONE
        if (!shows) { stop(); dirty = true }
    }

    /** Its text's width on one line as GeckoView measures it, px (its `max-content` width). */
    fun naturalWidth(): Float = geckoWidth(wholeText.toString())

    private fun geckoWidth(text: String): Float {
        val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
        return GeckoTextCut.cachedAdvances(text, paint, au).sum() / au.toFloat()
    }

    /** The same of what it holds where it doesn't fit: twice the text and its separator as it scrolls, in the scroll port's frame ([portShift]). */
    fun overflowWidth(): Float {
        measureTexts()
        return if (scrolling) 2 * (contentPx + sepWidth - portShift) else contentPx
    }

    /** How far down its line box the baseline is, px, before GeckoView snaps it to the screen. */
    fun exactBaseline(): Float = paint.fontMetrics.let { CssLineBoxSpan.geckoAbove(-it.ascent, it.descent, lineHeight * ctx.dp * ctx.theme.fontScale) }

    /** Keeps a time that ages, or a running timer, current each second while shown. [relative] is null for a line that stands still. */
    fun tickWith(ctx: VitroCardContext, s: EntityState?, relative: (EntityState, Long) -> String?) = dev.glassworks.engine.vitro.ui.TimestampText.show(
        this, { line }, { setLine(it.toString()) }, s, line, ctx.now, { ctx.store[it] }, ctx.main, relative,
    )

    /** The text's width (and [SEP]'s, in [sepPx]), measured again only as the text, size or face change, not each frame. */
    private fun measureTexts() {
        val t = text
        val p = paint
        if (t !== widthOf || p.textSize != widthSize || p.typeface !== widthFace || p.letterSpacing != widthSpacing) {
            val s = t?.toString().orEmpty()
            cachedText = s
            contentPx = naturalWidth()
            widthPx = if (p.letterSpacing == 0f) p.measureText(s) else contentPx
            sepPx = geckoWidth(SEP)
            textOffset = LetterSpacing.leftOffset(p, s)
            sepOffset = LetterSpacing.leftOffset(p, SEP)
            hasColorGlyph = s.any(::isColorGlyph)
            widthOf = t; widthSize = p.textSize; widthFace = p.typeface
            widthSpacing = p.letterSpacing
            dirty = true
        }
    }

    private var widthOf: CharSequence? = null
    private var cachedText: String = ""
    private var widthSize = 0f
    private var widthSpacing = 0f
    private var widthFace: android.graphics.Typeface? = null
    private var textOffset = 0f
    private var sepOffset = 0f
    private var widthPx = 0f
    private var sepPx = 0f
    private var contentPx = 0f
    private var hasColorGlyph = false

    private fun isColorGlyph(c: Char): Boolean {
        if (Character.isSurrogate(c)) return true
        val code = c.code
        return code in 0x2600..0x27BF ||
            code in 0xFE00..0xFE0F ||
            code in 0x231A..0x231B ||
            code in 0x23E9..0x23F3 ||
            code in 0x25FD..0x25FE ||
            code in 0x2B1B..0x2B1C ||
            code == 0x2B50 ||
            code == 0x2B55
    }

    /** Whether it scrolls: wider than its box ([settle]) by GeckoView's own width of it (Android's can be a px more). */
    private fun overflows(): Boolean {
        if (!scrolling) return false
        settle()
        return animated
    }

    /**
     * The marquee's scroll port in GeckoView: Bubble's `.scrolling-container` is `width: 100%` with `border-inline: 1px
     * solid transparent` and `margin-inline: -1px`, and Gecko draws that border at whole device px
     * ([ExactTextClip.hairlineShift]). At density 1.5 its content box, which clips the text and where the text starts,
     * sits half a device px left of the name's box: a 150 px card's name shows from 59.67 to 133.67 CSS px of the card,
     * where its box is 60 to 134 (device parity run, m-bubble-state-light-off at w150, 2026-12-02). The "d" of "Kitchen
     * Pendant", its middle at 133.68, is then out on HA's page, and Vitro drew it in.
     */
    private val portShift: Float get() = ExactTextClip.hairlineShift(ctx.dp)

    override val textShiftPx: Float get() = if (overflows()) -portShift else 0f

    override val clipRightPx: Float? get() = if (overflows()) width - paddingRight - portShift else null

    /** Where the marquee draws the char at [offset] ([drawnSpan]'s start edge), or where the line ends. */
    override fun drawnX(offset: Int): Float? {
        if (!overflows()) return null
        return charEdges(text?.toString().orEmpty(), offset)?.first
    }

    /** The char at [offset]'s left and right edges where the marquee draws it, from the port (device dump). */
    override fun drawnSpan(offset: Int): Pair<Float, Float>? {
        if (!overflows()) return null
        val t = text?.toString().orEmpty()
        if (offset !in t.indices) return null
        val (start, end) = charEdges(t, offset) ?: return null
        return min(start, end) to max(start, end)
    }

    /**
     * The char at [offset]'s start and end edges, as `drawText` orders the line: its bidi runs in visual order, the
     * first strong char setting the direction, each run measured on the whole text. A right-to-left char starts at its
     * right edge; the text's length, where the line ends. Only the device dump asks, never a draw.
     */
    private fun charEdges(t: String, offset: Int): Pair<Float, Float>? {
        if (offset !in 0..t.length) return null
        val bidi = java.text.Bidi(t, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        val count = bidi.runCount
        val levels = ByteArray(count) { bidi.getRunLevel(it).toByte() }
        val order = Array<Any>(count) { it }
        java.text.Bidi.reorderVisually(levels, 0, order, 0, count)
        val p = paint
        var x = drawnShift - portShift
        for (o in order) {
            val r = o as Int
            val s = bidi.getRunStart(r)
            val e = bidi.getRunLimit(r)
            val rtl = bidi.getRunLevel(r) % 2 == 1
            val w = p.getRunAdvance(t, s, e, 0, t.length, rtl, e)
            if (offset in s until e) {
                val a = p.getRunAdvance(t, s, e, 0, t.length, rtl, offset)
                val b = p.getRunAdvance(t, s, e, 0, t.length, rtl, offset + 1)
                return if (rtl) (x + w - a) to (x + w - b) else (x + a) to (x + b)
            }
            x += w
        }
        // The line's end: its right in a left-to-right line, its left in a right-to-left one.
        val end = if (bidi.baseIsLeftToRight()) x else drawnShift - portShift
        return end to end
    }

    /** The marquee's offset at its last draw, device px (0 while held). */
    private var drawnShift = 0f

    override fun onDraw(canvas: Canvas) {
        // A new text in a line that scrolls scrolls on (`writeText`); one that fits ends it.
        if (!overflows()) {
            stand()
            super.onDraw(canvas)
            return
        }
        val t = cachedText
        val p = paint
        p.color = currentTextColor
        sepPaint.set(p)
        sepPaint.alpha = (0.3f * p.alpha).roundToInt()
        val textWidth = widthPx // measured when overflows() just read it
        val sepAdvance = sepPx
        val half = textWidth + sepWidth
        val now = android.os.SystemClock.uptimeMillis()
        if (startedAt < 0) startedAt = now
        val shift = shiftAt(if (held) heldMs else if (!animating) 0L else now - startedAt, half)
        drawnShift = shift
        val w = width.toFloat()
        val h = height.toFloat()
        // The scroll port ([portShift]): the text from its left edge, clipped at its right one; the name column's own
        // `overflow: hidden` clips its left at the view's.
        val port = portShift
        val clipped = canvas.save()
        canvas.clipRect(0f, spill.toFloat(), w - port, h - spill)
        // The line's own, where it stands when it doesn't scroll.
        val baseline = getBaseline().toFloat()
        // `mask-image: linear-gradient(to right, transparent 1px, black 9px, black calc(100% - 9px), transparent calc(100% - 1px))`,
        // over the scroll container's border box: from 1 CSS px left of the view (its -1px margin) to its port's right
        // edge plus its whole-device-px border.
        val one = ctx.dp
        val nine = 9f * ctx.dp
        val left = -ctx.dp
        val right = w - port + (ctx.dp - port)
        val span = right - left
        // A slider can leave the name less than 18 px. CSS moves a stop that would go backwards
        // up to the previous stop, even when that stop is beyond the box.
        val end = max(nine, span)
        if (!hasColorGlyph) {
            // Monochrome text: fade directly via a horizontal Paint.shader instead of allocating a GPU saveLayer + DST_IN
            // pass every tick. The shader carries opaque RGB so p.alpha / sepPaint.alpha apply opacity exactly once.
            val shader = fadeShaderFor(left, right, end, one, nine, span, currentTextColor and 0x00FFFFFF)
            p.shader = shader
            sepPaint.shader = shader
            drawCopies(canvas, t, shift - port, baseline, textWidth, sepAdvance, p)
            p.shader = null
            sepPaint.shader = null
        } else {
            val save = canvas.saveLayer(0f, 0f, w, h, null)
            drawCopies(canvas, t, shift - port, baseline, textWidth, sepAdvance, p)
            fadePaint.shader = fadeShaderFor(left, right, end, one, nine, span, MASK_FADE_KEY)
            canvas.drawRect(0f, 0f, w, h, fadePaint)
            canvas.restoreToCount(save)
        }
        canvas.restoreToCount(clipped)
        // Out of sight, paused, held, or animations off: ask for no next frame.
        if (!onScreen.isAttached || !onScreen.showsAtDraw()) {
            stand()
            return
        }
        startMoving()
        postInvalidateOnAnimation()
    }

    private fun drawCopies(
        canvas: Canvas,
        t: String,
        startX: Float,
        baseline: Float,
        textWidth: Float,
        sepAdvance: Float,
        p: android.text.TextPaint,
    ) {
        var x = startX
        repeat(2) {
            canvas.drawText(t, x + textOffset, baseline, p)
            x += textWidth + 8f * ctx.dp
            canvas.drawText(SEP, x + sepOffset, baseline, sepPaint)
            x += sepAdvance + 6f * ctx.dp
        }
    }

    private fun fadeShaderFor(left: Float, right: Float, end: Float, one: Float, nine: Float, span: Float, key: Int): LinearGradient {
        val existing = fadeShader
        if (existing != null && left == fadeLeft && right == fadeRight && key == fadeKey) return existing
        val colors = if (key == MASK_FADE_KEY) {
            intArrayOf(0, -0x1000000, -0x1000000, 0)
        } else {
            val opaque = 0xFF000000.toInt() or key
            intArrayOf(key, opaque, opaque, key)
        }
        return LinearGradient(
            left, 0f, left + end, 0f,
            colors,
            floatArrayOf(one / end, nine / end, max(nine, span - nine) / end, max(nine, span - one) / end),
            Shader.TileMode.CLAMP,
        ).also {
            fadeLeft = left
            fadeRight = right
            fadeKey = key
            fadeShader = it
        }
    }

    private var fadeLeft = Float.NaN
    private var fadeRight = Float.NaN
    private var fadeKey = Int.MIN_VALUE
    private var fadeShader: LinearGradient? = null

    /** Whether any of the line is in its window: back in view, the marquee runs on from its clock. */
    private val onScreen = OnScreenWatch(this) { resume() }

    /** Whether scroll/layout listeners are active on the window ViewTreeObserver (tests). */
    internal val watchingScroll: Boolean get() = onScreen.isAttached

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (scrolling) syncOnScreen()
    }

    override fun onDetachedFromWindow() {
        if (scrolling) {
            stopWatching()
            stand()
        }
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!scrolling || !isAttachedToWindow) return
        if (!isShown) {
            stand()
            onScreen.follow()
            syncOnScreen()
        } else {
            syncOnScreen()
            if (onScreen.isAttached) onScreen.follow()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (!scrolling) return
        if (visibility == VISIBLE) resume() else {
            stand()
            stopWatching()
        }
    }

    /** How far left the marquee is [ms] after its start, px, with [half] of its span a loop. */
    private fun shiftAt(ms: Long, half: Float): Float = -((ms % durationMs).toDouble() / durationMs * half).toFloat()

    /** One text segment drawn by a mid-scroll marquee, for the device parity dump (#4025). */
    internal class MidScrollPiece(val text: String, val originX: Float, val baseline: Float, val paint: android.text.TextPaint)

    /** The copies and separators as drawn when held mid-scroll (`heldMs > 0`), or null at offset 0 / non-overflowing. */
    internal fun midScrollPieces(): List<MidScrollPiece>? {
        if (!held || heldMs <= 0L || !overflows()) return null
        val t = text?.toString().orEmpty()
        if (t.isEmpty()) return null
        val textPaint = android.text.TextPaint(paint).apply { color = currentTextColor }
        val sep = android.text.TextPaint(textPaint).apply { alpha = (0.3f * alpha).roundToInt() }
        val base = getBaseline().toFloat()
        var x = shiftAt(heldMs, widthPx + sepWidth) - portShift
        val out = ArrayList<MidScrollPiece>(4)
        repeat(2) {
            out += MidScrollPiece(t, x, base, textPaint)
            x += widthPx + 8f * ctx.dp
            out += MidScrollPiece(SEP, x, base, sep)
            x += sepPx + 6f * ctx.dp
        }
        return out
    }

    /**
     * Bubble's marquee is an endless CSS animation (`bubble-scroll`) on the line's span: cancelled, as the device
     * parity run's web probe cancels it, the span stands at its start, the text from the box's left edge. With
     * [holdStillAt] (`ms > 0`, #4025), both sides hold the animation at the same offset into its loop.
     */
    override fun holdStill() = holdStillAt(0L)

    override fun holdStillAt(ms: Long) {
        if (held && heldMs == ms) return
        held = true
        heldMs = ms
        stand()
        syncOnScreen()
        invalidate()
    }
}

/** Pauses or resumes all [BubbleTextLine] marquees in [v] when their hosting card's pause state changes. */
internal fun syncBubbleMarquees(v: View, paused: Boolean) {
    if (v is BubbleTextLine) {
        v.setHostPaused(paused)
    } else if (v is android.view.ViewGroup) {
        for (i in 0 until v.childCount) syncBubbleMarquees(v.getChildAt(i), paused)
    }
}

/** The most of its font size a letter takes from top to bottom, Roboto's ascent and descent. */
private const val TALLEST = 1.18f

/** The marquee's separator between the text and its copy: `" | "` in an inline block (`.scrolling-container span`), whose spaces take no room. */
private const val SEP = "|"
private const val MASK_FADE_KEY = -1

/**
 * [lineBox] with GeckoView's split of the line ([CssLineBoxSpan.geckoAbove]): Bubble's 13 px name on its 18 px line
 * sits where the device draws it, a px lower than Blink's split put it (device parity run: m-bubble-state-sensor-power,
 * m-bubble-switch-switch-off). The 12 px state line lands where it did.
 */
internal fun geckoLineBox(ctx: VitroCardContext, tv: TextView, sizeCss: Float, lineHeight: Float, value: CharSequence = (tv as? GeckoWrapText)?.wholeText ?: tv.text) {
    val fm = tv.paint.fontMetrics
    val total = lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale
    val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, total)
    val text = android.text.SpannableString(value)
    text.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above)), 0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    tv.text = text
}

/**
 * Bubble's button row (`.bubble-content-container`, `align-items: center`), with its icon circle ([iconBox]) and glyph
 * ([glyph]) placed as GeckoView places them: at their exact CSS offsets, each edge snapped to the nearest device px, half
 * up. Android's gravity floors each centred offset instead, so in the 84 px row at density 1.5 the 63 px circle sat at
 * 10 (GeckoView: 10.5, drawn from 11) and its 36 px glyph a px up and left (13 into the circle, where GeckoView's
 * 10.5 + 13.5 is 24, and 12 + 13.5 is 25.5, drawn at 26).
 */
/** The lines beside the icon, in the middle: as tall as they are on a lower card too, which then cuts them at both ends. */
internal class BubbleLines(context: android.content.Context) : LinearLayout(context) {
    init { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
}

internal class BubbleRow(context: android.content.Context) : LinearLayout(context) {
    var iconBox: View? = null
    var glyph: View? = null

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        placeIcon()
        mirrorChildren(this)
    }

    private fun placeIcon() {
        val box = iconBox?.takeIf { it.parent === this && it.visibility != GONE } ?: return
        val lp = box.layoutParams as LayoutParams
        val inner = height - paddingTop - paddingBottom
        val top = paddingTop + lp.topMargin + (inner - lp.topMargin - lp.bottomMargin - box.measuredHeight) / 2f
        val boxTop = snap(top)
        box.offsetTopAndBottom(boxTop - box.top)
        val g = glyph?.takeIf { it.parent === box && it.visibility != GONE } ?: return
        val x = snap(box.left + (box.width - g.measuredWidth) / 2f) - box.left
        val y = snap(top + (box.height - g.measuredHeight) / 2f) - boxTop
        g.layout(x, y, x + g.measuredWidth, y + g.measuredHeight)
    }

    private fun snap(v: Float): Int = floor(v + 0.5f).toInt()
}
