package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.SingleLineTransformationMethod
import android.text.method.TransformationMethod
import android.text.style.MetricAffectingSpan
import android.view.Gravity
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.isBidiControl
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A one-line TextView (`maxLines = 1`, `ellipsize = END`) for HA's `white-space: nowrap; overflow: hidden;
 * text-overflow: ellipsis`, cut by Android's own ellipsis ([NativeCut]) and shown as GeckoView shows a cut: where not
 * one character fits before the "…", the text cut at its box with no "…" (Gecko drops such a marker), and the "…"
 * shaped as a run of its own, not kerned against the last kept character. Android lays the text out first, as any
 * TextView does; where that is what Gecko would show, nothing changes. Where it isn't, the view shows its own cut on
 * one unbounded line, clipped at its content box. The glyphs stay where Android places them. [getText] keeps the whole
 * text, for TalkBack and for [setTextIfChanged].
 *
 * Which characters stay is Android's, not Gecko's (the two can keep a character or two apart: [NativeCut]). The box is
 * the width the parent offers (its measure spec), not the view's own width, so a wrap-content text that shrinks to its
 * cut doesn't cut itself again. [exactBox] gives the box to a fraction of a px where the layout knows it (a CSS width),
 * as Gecko's boxes often are; the text is cut at it.
 *
 * In a left-to-right page its paragraph is left to right, as HA's text is (the page's `direction`), never its first
 * strong letter's, Android's default: a Hebrew name in a box wider than it starts at the box's left edge and a cut one
 * ends in a "…" at the right, as GeckoView draws them (#2828). The text then shows behind a left-to-right mark
 * ([Directed]), which [getText] doesn't answer. On a right-to-left page, [pageParagraph] labels keep the clusters
 * at the right edge. HA gives some values their own direction, such as the left-to-right state in an entities row.
 */
open class GeckoCutText(context: Context) : TextView(context), PicksLigatures {
    /** Opt in at construction for short lists such as More Info menus. Only overflowing labels pay for app-unit advances. */
    internal var exactEllipsis = false
    /** HA's paragraph direction for an exact menu cut, independent of its first strong character. */
    internal var rtlEllipsis = false
        set(value) {
            if (field == value) return
            field = value
            direct()
        }

    /** Gecko's `line-height: normal` box and baseline for a menu line ([setNormalLineBox]); line 0 uses Android's. */
    private var normal = NormalLine.NONE

    /** Sets Gecko's `line-height: normal` box ([linePx] tall, baseline [abovePx] down) and fallback metrics for [Cut]. */
    internal fun setNormalLineBox(linePx: Int, abovePx: Int, ascentPx: Int = abovePx, descentPx: Int = linePx - abovePx) {
        val next = NormalLine(linePx, abovePx, ascentPx, descentPx)
        if (next == normal) return
        normal = next
        shiftLayout = null
        // A cut keeps the metrics it was made with ([KeepLineMetricsSpan]): the next measure makes it again.
        memoValid = false
        requestLayout()
        invalidate()
    }

    /** The content box's exact width in device px, when the layout knows it better than whole px; else null. */
    var exactBox: Float? = null
        set(v) {
            if (field == v) return
            field = v
            if (placing) recut() else requestLayout()
        }

    /** [placeExactBox] is setting [exactBox]: the line is cut again in place, no layout asked for. */
    private var placing = false

    /**
     * Sets [exactBox] from its parent's layout pass, when the box is known only once the card is laid out (#2933): the
     * line is cut again in place ([recut]), and its parents are asked for a pass only if its size changes, so placing
     * it costs its card no second measure (HeavyViewGuardrailsTest).
     */
    fun placeExactBox(box: Float) {
        placing = true
        try {
            exactBox = box
        } finally {
            placing = false
        }
    }

    /**
     * How far right of this view's laid-out content left the box's exact left is, in device px (-0.5 to 0.5, 0 for a
     * box at a whole px): GeckoView draws the line from the box's exact left, glyphs at fractional positions (#2933).
     * Set by the layout that knows the box ([dev.glassworks.engine.vitro.cards.GlanceGrid]); draw only.
     */
    var textOriginPx: Float = 0f
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /**
     * The line is clipped at the box's exact right ([textOriginPx] + [exactBox] past the content left), as GeckoView
     * clips an overflowing line at its box, not at this view's whole-px bounds (#2933). Set with [textOriginPx].
     */
    var clipAtExactBox: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    /** Where this view draws its line from, in its own px: its content left, moved by [textOriginPx] (#2933). */
    fun drawLeftPx(): Float = compoundPaddingLeft.toFloat()

    /**
     * Where this view's line is clipped on the left, in its own px: the box's exact left when [clipAtExactBox], as
     * GeckoView's overflow clip hides ink before a fractional box left (#2950 review); else the view's left edge.
     */
    fun drawClipLeftPx(): Float = if (clipAtExactBox && exactBox != null) compoundPaddingLeft + textOriginPx else 0f

    /** Where this view's line is clipped on the right, in its own px: the box's exact right, or the content box's (#2933). */
    fun drawClipRightPx(): Float {
        val box = exactBox
        return if (clipAtExactBox && box != null) compoundPaddingLeft + textOriginPx + box else (width - compoundPaddingRight).toFloat()
    }

    /**
     * The text follows inline content in the same ellipsis line box (an icon in the entities card's `.card-header
     * .name`): Gecko keeps that content, so where no character of the text fits before the "…" it still shows the
     * text's leading spaces that fit and the "…", not a bare clip. Set it when the view is built.
     */
    var afterInline: Boolean = false

    /**
     * HA's `white-space: nowrap; overflow: hidden` with no `text-overflow` (or with the ellipsis on a parent the text
     * isn't an inline of: a flex container, a block around the text's own block): Gecko lays the whole line out and
     * clips it at the box, with no marker, so the last glyph can be cut through ([GeckoTextCut.clipEdge]). The view
     * then lays its text out on one unbounded line, never ellipsized, and draws it clipped at its content box, or at
     * [exactBox] in app units when that's narrower. Its content box is the overflow element's padding box: Gecko
     * clips a scroll container at its scroll port, inside the border. Set it when the view is built.
     */
    var clip: Boolean = false
        set(v) {
            if (field == v) return
            field = v
            if (v) {
                (transformationMethod as? Cut)?.let { transformationMethod = it.inner }
                gecko = false
            } else if (clipScrolling) {
                setHorizontallyScrolling(false)
                clipScrolling = false
            }
            requestLayout()
            invalidate()
        }

    /** True once Android's own layout didn't show the cut as GeckoView would for this view: it then shows [Cut]. */
    private var gecko = false

    /** Whether [clip] has turned Android's horizontal scrolling on (TextView has no getter before API 29). */
    private var clipScrolling = false

    /** True while [onMeasure] runs: a text it sets itself (a new cut) mustn't ask for another layout pass. */
    private var measuring = false

    /**
     * A new text takes its own cut: Gecko's choice depends on the text, so it is made again at the next measure. TextView
     * skips that measure when the text's height doesn't change in a view whose width is fixed (`match_parent`, or an
     * exact spec), and the view would keep the old text's cut for the new one: a Mushroom card's name drew "Bedroom
     * Cei" and a cut "…" out of the box once its entity came back, where a card built with it draws "Bedroom C…"
     * (parity cases `t-mushroom-fan-removed-to-added`, `t-mushroom-vacuum-added-to-removed` at 150 px).
     */
    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // Its ligatures first: a change of features lays the text out again, and the cut below waits for that pass.
        // (TextView's constructor sets its text before [ligatureRule] exists.)
        ligatureRule?.pick(text)
        // The same text again (TextView says so for every setText) keeps its cut, and its layout pass. Many cards set
        // their text on every render, so the same text is told apart char by char, with no copy of it.
        if (TextUtils.equals(text, lastText)) return
        lastText = text?.toString()
        // A new text may need the mark the old one didn't, or none. Showing it sets the text again, which is the same.
        direct()
        if (!measuring && !clip && oneLine()) recut()
    }

    /** The view's direction changed: so may the page's ([pageRtl]). */
    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        direct()
    }

    // Native RTL alignment does not change Android's logical END ellipsis.
    private val cutFromRight: Boolean get() = rtlEllipsis || (pageParagraph && pageRtl(this))

    /** A dashboard card's line (a tile's name, a row's name, a header): it takes HA's `direction: rtl` too ([wantedMark], #3065). */
    internal var pageParagraph = false
        set(value) {
            if (field == value) return
            field = value
            direct()
        }

    /**
     * The mark the text shows behind: a left-to-right one for a text whose first strong letter is right to left, in a
     * left-to-right page. A menu that reads right to left ([rtlEllipsis]) takes HA's right-to-left paragraph, marked only
     * where Android's first strong letter would order it otherwise ([needsRtlMark], #2292). In a right-to-left page, a
     * [pageParagraph] text whose first strong letter isn't right to left gets a right-to-left mark ("21.5 °C" reads as
     * Gecko orders it, from the right); any other text there has none.
     */
    private fun wantedMark(): Char? {
        val t = text
        if (t.isNullOrEmpty()) return null
        if (rtlEllipsis) return if (needsRtlMark(t)) directionMark(this, rtl = true, text = t) else null
        // A view Android lays out right to left itself (a test that declares `supportsRtl`) keeps its own direction.
        if (pageRtl(this)) return if (pageParagraph && rtlByHand(this)) directionMark(this, rtl = true, text = t) else null
        return directionMark(this, rtl = false, text = t)
    }

    /**
     * Shows the text behind [wantedMark] ([Directed], under the view's own transformation and over [Cut]'s). A cut made
     * for the text without it, or with it, is let go: its kept chars count the mark. The next measure cuts it again.
     */
    private fun direct() {
        val mark = wantedMark()
        val current = transformationMethod
        val cut = current as? Cut
        val under = if (cut != null) cut.inner else current
        if ((under as? Directed)?.mark == mark) return
        val own = own(under)
        val next = if (mark == null) own else Directed(own, mark)
        if (cut != null) uncut(next) else transformationMethod = next
    }

    /** The specs of the last measure, laid out or not. */
    private var measuredWidthSpec = 0
    private var measuredHeightSpec = 0

    /**
     * The specs of the measure the last layout pass used, so [recut] can measure again where the parent last laid the
     * view out. A measure no layout follows (a grid asking a tile for its min-content at an unspecified width,
     * [dev.glassworks.engine.vitro.cards.TileCardView.minContentWidthPx]) doesn't change them: a new text would cut at
     * that width, find the size changed, and ask the whole tree for a pass.
     */
    private var lastWidthSpec = 0
    private var lastHeightSpec = 0

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // View.layout measures again, at the specs the parent last gave, before it lays out a view whose last measure
        // came from its cache: the last onMeasure is always the one this layout uses.
        lastWidthSpec = measuredWidthSpec
        lastHeightSpec = measuredHeightSpec
        super.onLayout(changed, left, top, right, bottom)
        updateRtlLeftOrigin()
    }

    /**
     * Cuts a new text again in place. When TextView has asked for a layout pass itself (the text's size may change),
     * that pass cuts it. Otherwise the view measures and lays itself out again at its last specs, and asks its parents
     * for a pass only when its size changes: a requestLayout() would walk up the tree, and every card and stack around
     * it would record its display list again for one changed state (HardwareRedrawTest).
     */
    private fun recut() {
        if (isLayoutRequested || !isLaidOut) return
        val w = width
        val h = height
        forceLayout()
        measure(lastWidthSpec, lastHeightSpec)
        if (measuredWidth != w || measuredHeight != h) {
            requestLayout()
            return
        }
        layout(left, top, right, bottom)
        invalidate()
    }

    /** Its optional ligatures, picked by its text ([cssLigatures]). */
    override var ligatureRule: CssLigatureRule? = null

    /** The text [onTextChanged] last saw, to tell a new one from the same again. */
    private var lastText: String? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measuredWidthSpec = widthMeasureSpec
        measuredHeightSpec = heightMeasureSpec
        measuring = true
        try {
            measureText(widthMeasureSpec, heightMeasureSpec)
        } finally {
            measuring = false
        }
    }

    /**
     * The last measure's decision, to skip making it again: a masonry column, a card and its stack measure a text
     * several times per pass at the same spec, and each decision measures the whole text two to four times (once per
     * glyph cluster near the box's edge). Valid while the spec, [exactBox], the text, the paint and the view's own
     * one-line state are what they were when it was made; [wants] is the whole text's width [measureCut] keeps.
     */
    private var memoSpec = 0
    private var memoBox: Float? = null
    private var memoText: String? = null
    private var memoSize = 0f
    private var memoFace: android.graphics.Typeface? = null
    private var memoSpacing = 0f
    private var memoScaleX = 0f
    private var memoFlags = 0
    private var memoFeatures: String? = null
    private var memoMethod: TransformationMethod? = null
    private var memoEllipsize: TextUtils.TruncateAt? = null
    private var memoMaxLines = 0
    private var memoMaxWidth = 0
    private var memoPads = 0
    private var memoGecko = false
    private var memoWants = -1
    private var memoValid = false

    private fun memoHit(widthMeasureSpec: Int): Boolean = memoValid && memoSpec == widthMeasureSpec && memoBox == exactBox &&
        memoGecko == gecko && memoMethod === transformationMethod && memoEllipsize == ellipsize && memoMaxLines == maxLines &&
        memoMaxWidth == maxWidth && memoPads == compoundPaddingLeft + compoundPaddingRight &&
        memoSize == paint.textSize && memoFace === paint.typeface && memoSpacing == paint.letterSpacing &&
        memoScaleX == paint.textScaleX && memoFlags == paint.flags && memoFeatures == paint.fontFeatureSettings &&
        TextUtils.equals(memoText, text)

    private fun remember(widthMeasureSpec: Int, wants: Int) {
        memoSpec = widthMeasureSpec
        memoBox = exactBox
        memoText = text?.toString()
        memoSize = paint.textSize
        memoFace = paint.typeface
        memoSpacing = paint.letterSpacing
        memoScaleX = paint.textScaleX
        memoFlags = paint.flags
        memoFeatures = paint.fontFeatureSettings
        memoMethod = transformationMethod
        memoEllipsize = ellipsize
        memoMaxLines = maxLines
        memoMaxWidth = maxWidth
        memoPads = compoundPaddingLeft + compoundPaddingRight
        memoGecko = gecko
        memoWants = wants
        memoValid = true
    }

    private fun measureText(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // HA's language may have changed since the text was set.
        direct()
        if (!clip && memoHit(widthMeasureSpec)) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (memoGecko) keepWholeWidth(memoWants, limit(widthMeasureSpec), widthMeasureSpec, heightMeasureSpec)
            return
        }
        memoValid = false
        if (clip) {
            // The whole line, never Android's "…": a view that sets `ellipsize = END` after [clip] loses it here.
            if (ellipsize != null) ellipsize = null
            if (!clipScrolling) {
                setHorizontallyScrolling(true)
                clipScrolling = true
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val limit = limit(widthMeasureSpec)
        val box = if (limit == null) null else exactBox ?: (limit - compoundPaddingLeft - compoundPaddingRight).toFloat()
        if (gecko && !fitsAgain(box)) {
            remember(widthMeasureSpec, measureCut(box, limit, widthMeasureSpec, heightMeasureSpec))
            return
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val l = layout
        if (box == null || !oneLine() || l == null || l.lineCount == 0 ||
            (!cutFromRight && l.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT)) {
            remember(widthMeasureSpec, -1)
            return
        }
        val android = androidKeep()
        val shown = transformationMethod?.getTransformation(text, this) ?: text
        // Android cuts in logical order. Gecko removes clusters at the paragraph's visual end (#3045, #3111).
        val visualCut = android != GeckoTextCut.WHOLE && (cutFromRight || (GeckoTextCut.hasRtl(shown) && !pageRtl(this)))
        if (!visualCut &&
            keepFor(shown, box, android, l.width, l.getLineWidth(0)) == android && !ellipsisKerns(shown, android)) {
            remember(widthMeasureSpec, -1)
            return
        }
        gecko = true
        remember(widthMeasureSpec, measureCut(box, limit, widthMeasureSpec, heightMeasureSpec))
    }

    private var fallbackPaint: TextPaint? = null

    /** The cut measures plain characters, outside Layout's span processing. Match the run it will draw. */
    private fun cutPaint(): TextPaint {
        val t = text
        if (t !is Spanned || t.getSpans(0, t.length, ElegantRun::class.java).isEmpty()) return paint
        return (fallbackPaint ?: TextPaint().also { fallbackPaint = it }).apply {
            set(this@GeckoCutText.paint)
            isElegantTextHeight = true
        }
    }

    /**
     * What the view shows of [shown] in [box]: what Android's own layout ([layoutWidth] px wide, its line [lineWidth])
     * kept ([android]), but cut at [exactBox] where that is narrower than the layout, and [NativeCut]'s answer at the
     * two edges it leaves to Gecko: a line within [NativeCut.FIT_EDGE_PX] of the box (cut or whole), and a cut that
     * keeps one visible character before the "…" or none (the "…" or a bare clip).
     */
    private fun keepFor(shown: CharSequence, box: Float, android: Int, layoutWidth: Int, lineWidth: Float): Int {
        if (exactEllipsis && android != GeckoTextCut.WHOLE) return GeckoTextCut.keep(shown, cutPaint(), box, resources.displayMetrics.density)
        val exact = exactBox
        if (exact != null && exact < layoutWidth) return NativeCut.keep(shown, cutPaint(), box)
        if (android == GeckoTextCut.WHOLE) {
            return if (abs(lineWidth - box) < NativeCut.FIT_EDGE_PX) NativeCut.keep(shown, cutPaint(), box) else android
        }
        if (android <= 0 || android > shown.length || visibleChars(shown, android) <= 1) return NativeCut.keep(shown, cutPaint(), box)
        return android
    }

    /** How many of [text]'s first [end] chars show ink (a surrogate pair is one). */
    private fun visibleChars(text: CharSequence, end: Int): Int {
        var n = 0
        for (i in 0 until end) if (!Character.isWhitespace(text[i]) && !Character.isLowSurrogate(text[i]) && TextUtils.isGraphic(text[i])) n++
        return n
    }

    /**
     * In [clip] mode with an [exactBox] narrower than the content box, the line is clipped at the exact box's edge:
     * TextView's own clip is its content box in whole px ([GeckoTextCut.clipEdge]).
     */
    override fun onDraw(canvas: Canvas) {
        if (clipAtExactBox || textOriginPx != 0f) {
            // The line from its box's exact left, clipped at its exact edges (#2933): GeckoView's box, to a fraction of a px.
            val save = canvas.save()
            canvas.clipRect(scrollX + drawClipLeftPx(), scrollY.toFloat(), scrollX + drawClipRightPx(), (scrollY + height).toFloat())
            canvas.translate(textOriginPx, 0f)
            val shift = lineBoxShiftPx
            if (shift != 0) drawOnLineBox(canvas, shift, null) else super.onDraw(canvas)
            canvas.restoreToCount(save)
            return
        }
        val box = exactBox
        val edge = if (clip && box != null) GeckoTextCut.clipEdge(box, resources.displayMetrics.density)
            .takeIf { it < width - compoundPaddingLeft - compoundPaddingRight } else null
        val shift = lineBoxShiftPx
        if (shift != 0) {
            drawOnLineBox(canvas, shift, edge?.let { scrollX + compoundPaddingLeft + it })
            return
        }
        if (edge == null) {
            super.onDraw(canvas)
            return
        }
        val save = canvas.save()
        canvas.clipRect(scrollX.toFloat(), scrollY.toFloat(), scrollX + compoundPaddingLeft + edge, (scrollY + height).toFloat())
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }

    /**
     * How far from where Android draws it this view draws its one line, in device px (0, or up when negative): on its
     * CSS line box, as GeckoView lays it out. A CSS line box centers the font's content area (its ascent and descent,
     * which GeckoView rounds to device px: [CssLineBoxSpan.geckoAscentDescent]) on the line, half the leading above and
     * half below, also when the leading is negative and the glyphs reach past the line on both sides; the baseline then
     * snaps to the nearest device px. Android's [Gravity.CENTER_VERTICAL] centers only a text shorter than its box: a
     * taller one starts at the box's top and overflows at the bottom, where the view clips it.
     *
     * Only for a one-line, vertically centered view whose font overflows its box by more than a px of rounding: a tall
     * web font in a line set for HA's own (Pacifico's 1.76 em content area on the tile's 12 px state, `line-height:
     * 1.2`: 31 px on a 22 px line at 1.5x, its baseline 5 px over where Android puts it, device parity run
     * `font-cardmod`). Inter's 1.21 em on a 1.2 line overflows by at most that px, where Android's place stands, as the
     * rest of the parity run measured it.
     * Also for a line a fallback face made taller than its box ([fallbackGrew]): GeckoView keeps the baseline on the
     * first font's metrics, More Info's Hebrew title 4 device px over where Android starts it (#3072).
     */
    val lineBoxShiftPx: Int
        get() {
            val l = layout ?: return 0
            if (l.lineCount != 1 || gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL) return 0
            val box = height - extendedPaddingTop - extendedPaddingBottom
            if (box <= 0) return 0
            val baseline = l.getLineBaseline(0)
            if (normal.line > 0) {
                if (shiftLayout === l && shiftBaseline == baseline && shiftHeight == l.height && shiftBox == box &&
                    shiftSize == paint.textSize && shiftFace === paint.typeface &&
                    shiftPadLeft == compoundPaddingLeft && shiftPadRight == compoundPaddingRight) return shift
                // Match Gecko's `line-height: normal` baseline inside the content box instead of TextView's int centering.
                shift = normal.above - baseline
                shiftLayout = l
                shiftBaseline = baseline
                shiftHeight = l.height
                shiftBox = box
                shiftSize = paint.textSize
                shiftFace = paint.typeface
                shiftPadLeft = compoundPaddingLeft
                shiftPadRight = compoundPaddingRight
                return shift
            }
            if (l.height <= box) return 0
            // Drawn every frame: the answer is kept for this layout, box and font.
            // TextView reuses one BoringLayout across texts, so the layout's own baseline and height are in the key:
            // includeFontPadding, or (Android 13 and later) a taller fallback glyph in the new text, moves them.
            if (shiftLayout === l && shiftBaseline == baseline && shiftHeight == l.height && shiftBox == box &&
                shiftSize == paint.textSize && shiftFace === paint.typeface &&
                shiftPadLeft == compoundPaddingLeft && shiftPadRight == compoundPaddingRight) return shift
            shift = 0
            if (compoundDrawables.none { it != null }) {
                paint.getFontMetrics(shiftMetrics)
                val (a, d) = CssLineBoxSpan.geckoAscentDescent(-shiftMetrics.ascent, shiftMetrics.descent, paint.textSize)
                if (a + d - box > 1 || fallbackGrew(l, this)) shift = kotlin.math.floor((box - a - d) / 2f + a + 0.5f).toInt() - baseline
            }
            shiftLayout = l
            shiftBaseline = baseline
            shiftHeight = l.height
            shiftBox = box
            shiftSize = paint.textSize
            shiftFace = paint.typeface
            shiftPadLeft = compoundPaddingLeft
            shiftPadRight = compoundPaddingRight
            return shift
        }

    /** [lineBoxShiftPx]'s last answer, and what it was for (a compound drawable changes the compound paddings). */
    private var shift = 0
    private var shiftLayout: Layout? = null
    private var shiftBaseline = 0
    private var shiftHeight = 0
    private var shiftBox = 0
    private var shiftSize = 0f
    private var shiftFace: android.graphics.Typeface? = null
    private var shiftPadLeft = 0
    private var shiftPadRight = 0
    private val shiftMetrics = android.graphics.Paint.FontMetrics()

    /**
     * Draws the one line [shift] px from where TextView would ([lineBoxShiftPx]), clipped where TextView clips it (the
     * view's box, its content box across, or [clipRight] when that's narrower).
     */
    private fun drawOnLineBox(canvas: Canvas, shift: Int, clipRight: Float?) {
        val l = layout ?: return
        paint.color = currentTextColor
        paint.drawableState = drawableState
        val save = canvas.save()
        canvas.clipRect(
            (compoundPaddingLeft + scrollX).toFloat(), scrollY.toFloat(),
            clipRight ?: (width - compoundPaddingRight + scrollX).toFloat(), (scrollY + height).toFloat(),
        )
        canvas.translate(compoundPaddingLeft.toFloat(), (extendedPaddingTop + shift).toFloat())
        l.draw(canvas)
        canvas.restoreToCount(save)
    }

    /**
     * Lays out Gecko's cut, and keeps the width Android gives the whole text (its width up to what the parent
     * offers): the cut is narrower, and a parent that measures again at the width its child took would otherwise
     * cut it again, a character at a time.
     */
    private fun measureCut(box: Float?, limit: Int?, widthMeasureSpec: Int, heightMeasureSpec: Int): Int {
        apply(box, limit)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) return -1
        val inner = (transformationMethod as? Cut)?.inner
        val whole = inner?.getTransformation(text, this) ?: text
        val wants = ceil(Layout.getDesiredWidth(whole, paint).toDouble()).toInt() + compoundPaddingLeft + compoundPaddingRight
        keepWholeWidth(wants, limit, widthMeasureSpec, heightMeasureSpec)
        return wants
    }

    /** [measureCut]'s width: the whole text's ([wants]) up to [limit], never under what TextView measured. */
    private fun keepWholeWidth(wants: Int, limit: Int?, widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (wants < 0 || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) return
        val w = max(measuredWidth, min(max(wants, suggestedMinimumWidth), limit ?: Int.MAX_VALUE))
        if (w == measuredWidth) return
        // Widening alone leaves the cut layout narrower than the view, so right-aligned RTL cuts sit left (#3112).
        if (!rtlEllipsis && cutFromRight && (transformationMethod as? Cut)?.rtl != null) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
        } else setMeasuredDimension(w, measuredHeight)
    }

    /**
     * The widest the view can be, as TextView.onMeasure resolves it: the parent's width when it's exact, else
     * [getMaxWidth] (a legend's name, `li { max-width }`) and, at most, the parent's; null when nothing bounds it.
     */
    private fun limit(widthMeasureSpec: Int): Int? {
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val most = maxWidth.takeIf { it in 0 until Int.MAX_VALUE }
        return when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> size
            MeasureSpec.AT_MOST -> if (most != null) min(size, most) else size
            else -> most
        }
    }

    /**
     * Whether a view showing [Cut] can go back to Android's own one-line layout: the whole text fits [box] (its width
     * rounded up, as BoringLayout rounds it). It then shows the whole text with its END ellipsis back, as it was set.
     */
    private fun fitsAgain(box: Float?): Boolean {
        val cut = transformationMethod as? Cut ?: return false
        // A right-to-left cut is measured without its mark ([needsRtlMark], #2292); any other text's counts it.
        val whole = (if (cutFromRight) own(cut.inner) else cut.inner)?.getTransformation(text, this) ?: text
        if (box != null) {
            val w = Layout.getDesiredWidth(whole, paint)
            // Within a px of the box, whether it fits is NativeCut's (Gecko's) call, as [keepFor] makes it.
            if (abs(w - box) < NativeCut.FIT_EDGE_PX) {
                if (NativeCut.keep(whole, cutPaint(), box, w) != GeckoTextCut.WHOLE) return false
            } else if (ceil(w.toDouble()) > box) return false
        }
        uncut(cut.inner)
        return true
    }

    /** Shows the whole text again through [inner], with its END ellipsis back, as it was set. */
    private fun uncut(inner: TransformationMethod?) {
        gecko = false
        if (rtlEllipsis) gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
        transformationMethod = inner
        ellipsize = TextUtils.TruncateAt.END
        // setSingleLine scrolls sideways; maxLines = 1 doesn't.
        setHorizontallyScrolling(own(inner) is SingleLineTransformationMethod)
    }

    /** The caller's transformation under [method]: [method] without the mark [Directed] put over it. */
    private fun own(method: TransformationMethod?): TransformationMethod? = if (method is Directed) method.inner else method

    /** A right-to-left menu's line drawn from where Gecko draws it ([rtlLeftOrigin], #2292). */
    private fun updateRtlLeftOrigin() {
        if (rtlEllipsis) layout?.let { textOriginPx = rtlLeftOrigin(it, gravity, paint.letterSpacing * textSize) }
    }

    private fun oneLine() = maxLines == 1 && (ellipsize == TextUtils.TruncateAt.END || transformationMethod is Cut)

    /** What Android's own layout kept: [GeckoTextCut.WHOLE] when it isn't ellipsized, else the chars before "…". */
    private fun androidKeep(): Int {
        val l = layout ?: return GeckoTextCut.WHOLE
        if (l.lineCount == 0 || l.getEllipsisCount(0) == 0) return GeckoTextCut.WHOLE
        return l.getEllipsisStart(0)
    }

    /**
     * Whether Android's own "…" would kern against the last of the [keep] chars it keeps ("P…": Roboto pulls the dots
     * under the P's arm). Android shapes the kept text and its ellipsis as one run, where Gecko lays the marker out as a
     * run of its own and sets it after the last kept glyph at its plain advance ([Cut] does the same).
     */
    private fun ellipsisKerns(shown: CharSequence, keep: Int): Boolean {
        if (keep <= 0 || keep >= shown.length) return false
        val from = if (keep >= 2 && Character.isLowSurrogate(shown[keep - 1]) && Character.isHighSurrogate(shown[keep - 2])) keep - 2 else keep - 1
        val last = shown.subSequence(from, keep).toString()
        val ellipsis = GeckoTextCut.ELLIPSIS
        return abs(paint.measureText(last + ellipsis) - paint.measureText(last) - paint.measureText(ellipsis)) > KERN_EPSILON
    }

    /** Shows the cut for a [box] px wide content box ([NativeCut]): [Cut] over the view's own transformation. */
    private fun apply(box: Float?, limit: Int?) {
        val current = transformationMethod
        val inner = if (current is Cut) current.inner else current
        val shown = (if (cutFromRight) own(inner) else inner)?.getTransformation(text, this) ?: text
        var keep = when {
            box == null -> GeckoTextCut.WHOLE
            exactEllipsis -> GeckoTextCut.keep(shown, cutPaint(), box, resources.displayMetrics.density)
            else -> NativeCut.keep(shown, cutPaint(), box)
        }
        if (!cutFromRight && afterInline && box != null && keep == GeckoTextCut.CLIP) keep = inlineKeep(shown, box)
        // In RTL the first logical letter can be wider or narrower than the
        // rightmost glyph. Only the full-line fit is independent of that order.
        val rtl = if (cutFromRight && box != null && keep != GeckoTextCut.WHOLE) {
            val prefix = GeckoTextCut.rtlPrefix(shown, cutPaint(), box, resources.displayMetrics.density)
            if (prefix.isEmpty() && afterInline) {
                // An icon already supplies visible content. Keep its following spaces and marker if they fit.
                keep = inlineKeep(shown, box)
                shown.take(keep.coerceAtLeast(0)).toString()
            } else {
                keep = if (prefix.isEmpty()) GeckoTextCut.CLIP else 0
                prefix
            }
        } else null
        if (rtlEllipsis) gravity = Gravity.CENTER_VERTICAL or (if (rtl == null) Gravity.LEFT else Gravity.RIGHT)
        // A left-to-right line with right-to-left text (#3045): Gecko's ellipsis hides what is at the line's right
        // edge, so it keeps the clusters that fit from the left, for a Hebrew name its last letters.
        val ltr = if (rtl == null && !rtlEllipsis && box != null && keep != GeckoTextCut.WHOLE && GeckoTextCut.hasRtl(shown) && !pageRtl(this)) {
            val bareKeep = if (afterInline) inlineKeep(shown, box) else GeckoTextCut.CLIP
            val cut = GeckoTextCut.ltrCut(own(inner)?.getTransformation(text, this) ?: text, cutPaint(), box, resources.displayMetrics.density, keep, bareKeep)
            keep = cut.first
            cut.second
        } else null
        val keepA = if (rtl != null) normal.ascent else 0
        val keepD = if (rtl != null) normal.descent else 0
        if (current !is Cut || current.keep != keep || current.inner !== inner || current.rtl != rtl || current.ltr != ltr ||
            current.keepAscent != keepA || current.keepDescent != keepD) {
            transformationMethod = Cut(inner, keep, rtl, ltr, keepA, keepD)
        }
        if (ellipsize != null) ellipsize = null
        // Keep a fitting RTL cut at its real right edge. Android otherwise lays it out at 2^20 px,
        // losing precision in the glyph positions. Android wraps at the view's integer width, even
        // when the marker fits the wider fractional CSS box. Keep such cuts on an unbounded line.
        val fits = !rtl.isNullOrEmpty() && !rtlEllipsis && limit != null &&
            Layout.getDesiredWidth(transformationMethod?.getTransformation(text, this) ?: text, paint) <=
                limit - compoundPaddingLeft - compoundPaddingRight
        setHorizontallyScrolling(!fits)
    }

    /**
     * After inline content, where no character of [shown] fits before the "…" in [box] px: Gecko keeps that content, so
     * the line shows its leading spaces that fit, then the "…"; [GeckoTextCut.CLIP] when not even the "…" fits. A
     * leading direction mark ([Directed]) stays, as the paragraph's direction.
     */
    private fun inlineKeep(shown: CharSequence, box: Float): Int {
        val ellipsis = paint.measureText(GeckoTextCut.ELLIPSIS)
        if (ellipsis > box + NativeCut.FIT_EDGE_PX) return GeckoTextCut.CLIP
        var keep = if (shown.isNotEmpty() && shown[0].isBidiControl()) 1 else 0
        while (keep < shown.length && Character.isWhitespace(shown[keep]) &&
            paint.measureText(shown, 0, keep + 1) + ellipsis <= box + NativeCut.FIT_EDGE_PX) keep++
        return keep
    }

    private companion object {
        /** Px a pair's kerning has to move the "…" to count (the paints are linear, so a pair without one measures to the float). */
        const val KERN_EPSILON = 0.05f
    }

    /**
     * The text cut after [keep] chars with "…" ([NativeCut.keep]'s answer), over [inner]'s transformation; or, in a menu
     * that reads right to left ([rtl]) or a left-to-right line with right-to-left text ([ltr]), the clusters Gecko keeps
     * from the visual start ([GeckoTextCut.rtlPrefix], [GeckoTextCut.ltrPrefix]). A right-to-left cut keeps the full text's
     * fallback ascent and descent ([keepAscent], [keepDescent]) when it leaves only Latin glyphs (#2292).
     */
    private class Cut(
        val inner: TransformationMethod?, val keep: Int, val rtl: String?, val ltr: String? = null,
        val keepAscent: Int = 0, val keepDescent: Int = 0,
    ) : TransformationMethod {
        override fun getTransformation(source: CharSequence?, view: View?): CharSequence? {
            val t = inner?.getTransformation(source, view) ?: source ?: return null
            // No visual cluster fits with a marker. Clip the original line on
            // the left; add RLM only when the text isn't already RTL (letterSpacing widens a redundant U+200F).
            if (keep == GeckoTextCut.CLIP && rtl != null && !t.startsWith('\u200f') &&
                (view == null || directionMark(view, rtl = true, text = t) != null)) {
                return SpannableStringBuilder("\u200f").append(t)
            }
            if (keep == GeckoTextCut.WHOLE || keep == GeckoTextCut.CLIP || keep >= t.length) return t
            // The "…" is a run of its own, as Gecko's marker is: an empty metric-affecting span makes Minikin shape it
            // apart, so it isn't kerned against the last kept char ("P…" drew its dots 2-3 px early, past the gate).
            val prefix = when {
                rtl != null -> SpannableStringBuilder("\u200f$rtl").also { wholeSpans(t, it) }
                ltr != null -> SpannableStringBuilder("\u200e$ltr").also { wholeSpans(t, it) }
                else -> SpannableStringBuilder(t, 0, keep)
            }
            if ((rtl != null || ltr != null) && t is Spanned && t.getSpans(0, t.length, ElegantRun::class.java).isNotEmpty()) {
                prefix.applyElegantRuns()
            }
            return prefix.append(GeckoTextCut.ELLIPSIS).apply {
                setSpan(GeckoMarkerRun(), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // Keep the hidden fallback font's ascent/descent when an RTL cut leaves only Latin glyphs (#2292).
                if (keepAscent > 0 || keepDescent > 0) {
                    setSpan(KeepLineMetricsSpan(keepAscent, keepDescent), 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
                }
            }
        }

        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            inner?.onFocusChanged(view, sourceText, focused, direction, previouslyFocusedRect)
        }

        /** [t]'s spans over all of it (a chart legend's line box), over all of [cut], which keeps letters from its runs. */
        private fun wholeSpans(t: CharSequence, cut: SpannableStringBuilder) {
            if (t !is Spanned) return
            for (s in t.getSpans(0, t.length, Any::class.java)) {
                if (t.getSpanStart(s) == 0 && t.getSpanEnd(s) == t.length) cut.setSpan(s, 0, cut.length, t.getSpanFlags(s))
            }
        }
    }

    /** The text behind [mark], a zero-width direction mark the paragraph takes, over [inner]'s transformation. */
    private class Directed(val inner: TransformationMethod?, val mark: Char) : TransformationMethod {
        override fun getTransformation(source: CharSequence?, view: View?): CharSequence? {
            val t = inner?.getTransformation(source, view) ?: source ?: return null
            // A text without spans stays a String: the cheaper layout, and the one a caller's own mark would get.
            return if (t is Spanned) SpannableStringBuilder(t).insert(0, mark.toString()) else mark + t.toString()
        }

        override fun onFocusChanged(view: View?, sourceText: CharSequence?, focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            inner?.onFocusChanged(view, sourceText, focused, direction, previouslyFocusedRect)
        }
    }
}

/**
 * Changes nothing about the text; its edges end a shaping run, which keeps the glyphs on either side from kerning. Put on
 * a cut text's "…", it's shaped as Gecko's marker is, a run of its own after the last kept glyph ([GeckoCutText],
 * [GeckoWrapText]).
 */
internal class GeckoMarkerRun : MetricAffectingSpan() {
    override fun updateMeasureState(textPaint: TextPaint) {}
    override fun updateDrawState(textPaint: TextPaint) {}
}
