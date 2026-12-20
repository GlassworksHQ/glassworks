/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.primaryMetrics
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.StrikethroughSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoUnderline
import dev.glassworks.engine.vitro.ui.GeckoUnderlineSpan
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform
import dev.glassworks.engine.vitro.ui.VitroFonts
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl

/** CSS color and opacity helpers shared by the Markdown engine and other cards. */
object MarkdownInline {
    /** `0.6` or `60%` → 0.6, clamped to 0..1. */
    fun parseOpacity(value: String): Float? {
        val v = value.trim()
        val n = if (v.endsWith("%")) v.dropLast(1).trim().toFloatOrNull()?.div(100f) else v.toFloatOrNull()
        // `NaN` and `Infinity` parse as floats but aren't CSS numbers: the caller's default applies.
        return n?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    }

    fun scaleAlpha(color: Int, mul: Float): Int {
        if (mul >= 1f) return color
        val a = ((color ushr 24) * mul.coerceIn(0f, 1f)).roundToInt()
        return (a shl 24) or (color and 0x00FFFFFF)
    }

    fun parseCssColor(raw: String): Int? = CssColors.parse(raw.trim().removeSuffix("!important"))
}

/** CSS `letter-spacing` as a span: [em] of the text size, or [px] absolute (converted against the text size). */
class LetterSpacingSpan(val em: Float?, val px: Float?) : MetricAffectingSpan() {
    private fun applyTo(p: TextPaint) {
        val size = p.textSize
        if (em != null) p.setCssLetterSpacing(em) else if (px != null && size > 0f) p.setCssLetterSpacing(px / size)
    }

    override fun updateDrawState(tp: TextPaint) = applyTo(tp)
    override fun updateMeasureState(textPaint: TextPaint) = applyTo(textPaint)
}

/**
 * A run's size to the fraction of a device px, as GeckoView lays out `font-size: 15px` at 1.5x (22.5 px): [AbsoluteSizeSpan]
 * takes whole px only, and rounding 22.5 up to 23 drew the run 2.2% big ("Humidity 47%" 154 device px wide against
 * GeckoView's 149.85, ink +2.8%). It stays an [AbsoluteSizeSpan] (the rounded size) for what reads it as one.
 */
class MdSizeSpan(val px: Float) : AbsoluteSizeSpan(px.roundToInt().coerceAtLeast(1), false) {
    override fun updateDrawState(ds: TextPaint) { ds.textSize = px }
    override fun updateMeasureState(ds: TextPaint) { ds.textSize = px }
}

/** A typeface for a run of text (weight, italic, monospace) where a StyleSpan could only fake bold. */
class MdTypefaceSpan(val face: Typeface) : MetricAffectingSpan() {
    override fun updateDrawState(tp: TextPaint) { tp.typeface = face }
    override fun updateMeasureState(textPaint: TextPaint) { textPaint.typeface = face }
}

/** A tiny [Drawable] that draws one 24x24 [MdiIcons] path scaled to its bounds. */
class MdiIconDrawable(name: String, color: Int, sizePx: Int) : Drawable() {
    private val source: Path = MdiIcons.pathFor(name)
    private val path = Path()
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    init {
        setBounds(0, 0, sizePx, sizePx)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val scale = minOf(b.width(), b.height()) / 24f
        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(b.left.toFloat(), b.top.toFloat())
        path.set(source)
        path.transform(matrix)
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * An inline `<ha-icon>`: an MDI path [sizePx] square in [color]. HA's `ha-icon` is `vertical-align: middle`,
 * so its center sits half an x-height above the baseline.
 */
class MdIconSpan(
    val iconName: String,
    val color: Int,
    val sizePx: Int,
    private val xHeightPx: Float,
    /** `position: relative` nudge, in px: drawn there without moving the line (as the browser does). */
    private val shiftPx: Float = 0f,
) : ReplacementSpan() {
    private val drawable = MdiIconDrawable(iconName, color, sizePx)

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) {
            val top = -(xHeightPx / 2f + sizePx / 2f).roundToInt()
            fm.ascent = minOf(fm.ascent, top)
            fm.top = minOf(fm.top, top)
            fm.descent = maxOf(fm.descent, (sizePx / 2f - xHeightPx / 2f).roundToInt())
            fm.bottom = maxOf(fm.bottom, fm.descent)
        }
        return sizePx
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        canvas.save()
        canvas.translate(x, y - xHeightPx / 2f - sizePx / 2f + shiftPx)
        drawable.draw(canvas)
        canvas.restore()
    }
}

/** The picture of one Markdown `<img>`: a vector [svg] (data URI) or a loaded [bitmap], drawn stretched to its box. */
class MdPicture(val svg: MdSvg?) {
    var bitmap: Bitmap? = null

    /** The image's own size in pixels when [bitmap] was decoded smaller (an embedded picture past the budget). */
    var intrinsicWidth = 0
    var intrinsicHeight = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val matrix = Matrix()
    private var bitmapShader: BitmapShader? = null
    private var shaderBitmap: Bitmap? = null

    val ready: Boolean get() = svg != null || bitmap != null

    /** Draws into ([x], [y], [w], [h]) with corner [radius], like CSS `object-fit: fill`. */
    fun draw(canvas: Canvas, context: Context, x: Float, y: Float, w: Float, h: Float, radius: Float) {
        if (svg != null) {
            canvas.save()
            canvas.translate(x, y)
            svg.draw(canvas, w, h, context)
            canvas.restore()
            return
        }
        val bmp = bitmap ?: return
        rect.set(x, y, x + w, y + h)
        // One shader per bitmap; each draw only moves it.
        val shader = bitmapShader?.takeIf { shaderBitmap === bmp }
            ?: BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also { bitmapShader = it; shaderBitmap = bmp }
        matrix.reset()
        matrix.setScale(w / bmp.width, h / bmp.height)
        matrix.postTranslate(x, y)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        if (radius > 0f) canvas.drawRoundRect(rect, radius, radius, paint) else canvas.drawRect(rect, paint)
    }
}

/**
 * An inline `<img>` [w]x[h] px, drawn once loaded (rounded by [radiusPx]). Baseline-aligned like the browser,
 * or at the line top for `vertical-align: top`.
 */
class MdImageSpan(
    val src: String,
    var w: Int,
    var h: Int,
    private val radiusPx: Float,
    val alignTop: Boolean,
    val picture: MdPicture,
    private val context: Context,
) : ReplacementSpan() {
    /**
     * An `<img>` with no width or height: 0 x 0 until its picture loads, then its natural size (one CSS px per image
     * pixel), at most [maxWidthPx] wide (`max-width: 100%`) with the height kept in proportion, as the browser lays
     * it out. [run] is its line box, which grows with it.
     */
    var natural: Boolean = false
    var run: CssLineBoxSpan.Run? = null

    /** `visibility: hidden`: its room, nothing drawn. */
    var hidden: Boolean = false

    /** The combined `opacity` of the image and the inline elements around it: its picture drawn at that alpha. */
    var opacity: Float = 1f

    /** A natural image with one CSS dimension set (`<img width="100">`): the other follows the picture's shape. */
    var fixedWidthCss: Float? = null
    var fixedHeightCss: Float? = null

    /** Takes the loaded picture's natural size; true when it changed (the text needs laying out again). */
    fun applyNaturalSize(dp: Float, maxWidthPx: Int): Boolean {
        val bmp = picture.bitmap ?: return false
        val iw = picture.intrinsicWidth.takeIf { it > 0 } ?: bmp.width
        val ih = picture.intrinsicHeight.takeIf { it > 0 } ?: bmp.height
        val fw = fixedWidthCss
        val fh = fixedHeightCss
        var nw: Int
        var nh: Int
        when {
            fw != null -> {
                nw = (fw * dp).roundToInt().coerceAtLeast(1)
                nh = (nw.toLong() * ih / iw.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            }
            fh != null -> {
                nh = (fh * dp).roundToInt().coerceAtLeast(1)
                nw = (nh.toLong() * iw / ih.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            }
            else -> {
                nw = (iw * dp).roundToInt().coerceAtLeast(1)
                nh = (ih * dp).roundToInt().coerceAtLeast(1)
            }
        }
        if (maxWidthPx in 1 until nw) {
            nh = (nh.toLong() * maxWidthPx / nw).toInt().coerceAtLeast(1)
            nw = maxWidthPx
        }
        if (nw == w && nh == h) return false
        w = nw
        h = nh
        run?.let { r -> if (alignTop) r.topAligned = nh.toFloat() else r.above = nh.toFloat() }
        return true
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null && !alignTop) {
            fm.ascent = minOf(fm.ascent, -h)
            fm.top = minOf(fm.top, -h)
        }
        return w
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        if (hidden) return
        val t = if (alignTop) top.toFloat() else (y - h).toFloat()
        if (opacity < 1f) {
            val saved = canvas.saveLayerAlpha(x, t, x + w, t + h, (opacity.coerceIn(0f, 1f) * 255f).roundToInt())
            picture.draw(canvas, context, x, t, w.toFloat(), h.toFloat(), radiusPx)
            canvas.restoreToCount(saved)
        } else {
            picture.draw(canvas, context, x, t, w.toFloat(), h.toFloat(), radiusPx)
        }
    }
}

/** A block-level `<img>` (`display: block`): CSS width (px or %) and height, aspect from the picture otherwise. */
class MdImageView(
    context: Context,
    private val picture: MdPicture,
    private val cssWidth: CssLen?,
    private val cssHeight: Float?,
    private val radiusPx: Float,
    private val dp: Float,
) : View(context) {
    init { tag = MarkdownRenderer.IMAGE_TAG }

    private fun ratio(): Float? = picture.svg?.let { s ->
        if (s.intrinsicWidth != null && s.intrinsicHeight != null && s.intrinsicHeight > 0f) s.intrinsicWidth / s.intrinsicHeight else s.ratio
    } ?: picture.bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val r = ratio()
        val hPx = cssHeight?.let { (it * dp).roundToInt() }
        var w = cssWidth?.let { l -> if (l.relative && mode == MeasureSpec.UNSPECIFIED) null else (l.resolve(avail / dp) * dp).roundToInt() }
            ?: if (hPx != null && r != null) (hPx * r).roundToInt() else null
            ?: picture.svg?.intrinsicWidth?.let { (it * dp).roundToInt() }
            // The image's own width (an embedded picture past the budget is drawn from a smaller bitmap).
            ?: picture.bitmap?.let { ((picture.intrinsicWidth.takeIf { w -> w > 0 } ?: it.width) * dp).roundToInt() }
            ?: (300 * dp).roundToInt()
        if (mode != MeasureSpec.UNSPECIFIED) w = minOf(w, avail)
        val h = hPx ?: if (r != null && r > 0f) (w / r).roundToInt() else (150 * dp).roundToInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        picture.draw(canvas, context, 0f, 0f, width.toFloat(), height.toFloat(), radiusPx)
    }
}

/** A blank [widthPx] wide (an inline element's margin). */
class MdSpacerSpan(private val widthPx: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = widthPx
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) = Unit
}

/**
 * CSS line boxes for a TextView: each line is as tall as the tallest inline box on it, every text run
 * contributing its own `line-height` split evenly above and below its glyphs (half-leading), plus the block's
 * strut. Android's own line spacing can't express that, so this span sets each line's ascent and descent.
 */
class CssLineBoxSpan(
    private val runs: List<Run>,
    private val strut: Run,
    private val cumulative: Boolean = false,
    /**
     * With [cumulative]: how far each line's baseline sits under its exact top ([geckoAbove]), so the baseline lands on
     * the device px nearest that exact place, as GeckoView snaps it, and not the rounded top plus the rounded split. NaN
     * keeps the rounded split.
     */
    private val baselineAbove: Float = Float.NaN,
) : LineHeightSpan {
    /** One inline box: chars [start, end), extending [above] px over the baseline and [below] px under it. */
    /** One inline box on a line. [above] and [topAligned] change once for an image that learns its natural size. */
    class Run(var start: Int, var end: Int, var above: Float, val below: Float, var topAligned: Float = 0f)

    // With [cumulative]: the lines laid out so far in this pass, and where they end, in whole px and unrounded (a layout
    // pass is the lines in order from the first, whose start is never past the last pass's last line's).
    private var lastStart = -1
    private var laidOut = 0f
    private var laidOutPx = 0

    /**
     * With [cumulative]: the unrounded height of the lines the last layout pass made, in px (three 22.4 CSS px lines at
     * 1.5x are 100.8, which the view rounds to 101); null without [cumulative], whose lines are whole px each.
     */
    val exactHeight: Float? get() = if (cumulative) laidOut else null

    /**
     * An inline box on the first line only, beside the text's: a list item's outside marker, which GeckoView lays out
     * on its item's first line (`nsLineLayout::AddMarkerFrame`), in its own font ([MdListSymbol.markerRun]).
     */
    var firstLine: Run? = null

    /**
     * This span for a copy of the text whose [removed] characters from [from] gave way to one (an ellipsis,
     * [MdLineText]): the runs after them move back, the runs before keep their place (and stay the same runs).
     */
    fun cut(from: Int, removed: Int): CssLineBoxSpan {
        // A box in the cut part still makes its line as tall as it does in Gecko, which only hides it: it sits on the
        // ellipsis.
        fun start(i: Int) = if (i <= from) i else if (i < from + removed) from else i - removed + 1
        fun end(i: Int) = if (i <= from) i else if (i <= from + removed) from + 1 else i - removed + 1
        val moved = runs.map { r -> if (r.end <= from) r else Run(start(r.start), end(r.end), r.above, r.below, r.topAligned) }
        return CssLineBoxSpan(moved, strut, cumulative, baselineAbove).also { it.firstLine = firstLine }
    }

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        var above = strut.above
        var below = strut.below
        firstLine?.takeIf { start == 0 }?.let {
            above = max(above, it.above)
            below = max(below, it.below)
        }
        var topAligned = 0f
        for (r in runs) {
            if (r.end <= start || r.start >= end) continue
            if (r.topAligned > 0f) { topAligned = max(topAligned, r.topAligned); continue }
            above = max(above, r.above)
            below = max(below, r.below)
        }
        if (topAligned > above + below) below = topAligned - above
        // Round the line's total once, so lines don't each gain a pixel.
        val top = above.roundToInt()
        fm.ascent = -top
        if (cumulative) {
            // Gecko stacks line boxes unrounded (22.4 CSS px is 33.6 device px at 1.5x) and snaps each line to a device px
            // where it falls, so a block of three lines is 101 px and not 3 x 34: each line takes what rounding the
            // running total to a px adds.
            if (start <= lastStart) { laidOut = 0f; laidOutPx = 0 }
            lastStart = start
            // A second 22.4 px line's top is 33.6 device px down: its baseline at 33.6 + 23.8 = 57.4 is 57, one px over
            // the rounded top (34) plus the rounded split (24).
            val ascent = if (baselineAbove.isNaN()) top else (laidOut + baselineAbove).roundToInt() - laidOutPx
            laidOut += above + below
            val end2 = laidOut.roundToInt()
            val height = (end2 - laidOutPx).coerceAtLeast(1)
            laidOutPx = end2
            fm.ascent = -ascent
            fm.descent = height - ascent
            fm.top = fm.ascent
            fm.bottom = fm.descent
            return
        }
        fm.descent = (above + below).roundToInt() - top
        fm.top = fm.ascent
        fm.bottom = fm.descent
    }

    companion object {
        /**
         * How far a line box of [lineHeight] device px reaches above its baseline, as Blink lays text out: the font's
         * [ascent] and [descent] (device px) rounded to whole CSS px, and the half-leading (the line height less both)
         * floored to one. HA's clock (`line-height: 0.8` on 64 px Roboto) puts its baseline 12 px under the line's
         * top less the rounded 59 px ascent, not the 11.9 an exact split gives.
         */
        fun above(ascent: Float, descent: Float, lineHeight: Float, dp: Float): Float {
            val a = (ascent / dp).roundToInt()
            val d = (descent / dp).roundToInt()
            return (kotlin.math.floor((lineHeight / dp - a - d) / 2f) + a) * dp
        }

        /**
         * `line-height: normal` as GeckoView, the panels' web engine, lays it out (gfxFT2FontBase::InitMetrics and
         * nsLayoutUtils' normal line height): the font's ascent and descent as FreeType gives them, rounded out to whole
         * device px (or its OS/2 typo ones, rounded, when the font sets USE_TYPO_METRICS), and a line as tall as the
         * OS/2 typo ascent + descent + gap, or those two when they're taller, rounded to a device px. The leading is
         * split evenly around them. HA's headings (`h1`…`h6 { line-height: initial }`) are the case that shows it.
         *
         * Android's Roboto (2.138) has a 1.32 em typo line (2146 + 555 units of 2048), well over its 1.17 em hhea
         * ascent + descent, which is what Blink takes: a 28 px h1 is 37 CSS px in GeckoView, not Blink's 33. Inter,
         * which Vitro bundles, has typo = hhea and USE_TYPO_METRICS. A web font is taken at its own tables
         * ([registerWebFace]), any other face at its own hhea, as typo.
         * [ascent] and [descent] are the face's (Android's are its hhea), [sizePx] its size, all in device px.
         * Returns the line's height and how far it reaches above the baseline, in device px.
         */
        fun normalLine(ascent: Float, descent: Float, sizePx: Float, typeface: Typeface? = null): FloatArray {
            val face = typeface?.let { byTypeface[it] } ?: geckoFace(ascent, descent, sizePx)
            // FreeType's size metrics: the ascender rounded up, the descender down (26.6 fixed point, so a value a
            // 64th of a pixel over a whole one is that whole one).
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f).toInt()
            val a: Int
            val d: Int
            val typo: Float
            if (face == null) {
                a = out(ascent)
                d = out(descent)
                typo = ascent + descent
            } else {
                a = if (face.useTypo) (face.typoAscent * sizePx).roundToInt() else out(ascent)
                d = if (face.useTypo) (face.typoDescent * sizePx).roundToInt() else out(descent)
                typo = face.typoLine * sizePx
            }
            val line = kotlin.math.floor(max(typo, (a + d).toFloat()) + 0.5f)
            return floatArrayOf(line, a + (line - a - d) / 2f)
        }

        /**
         * How far a line box of [lineHeight] device px reaches above its baseline in GeckoView: the face's ascent and
         * descent as FreeType rounds them out (see [normalLine]), the leading split evenly around them, unrounded. The
         * baseline lands on the device px nearest the line's top plus this. For HA's 16 px title on its 25.6 px line at
         * 1.5x: 23 + (38.4 - 29) / 2 = 27.7, so 28 px down, where Blink's whole-CSS-px split ([above]) gives 27.
         */
        fun geckoAbove(ascent: Float, descent: Float, sizePx: Float, lineHeight: Float): Float {
            val (a, d) = geckoAscentDescent(ascent, descent, sizePx)
            return a + (lineHeight - a - d) / 2f
        }

        /**
         * The font's ascent and descent as GeckoView lays a line out with them, whole device px: FreeType's, rounded
         * out, or the OS/2 typo ones rounded, for a face that sets USE_TYPO_METRICS ([geckoAbove], [normalLine]).
         */
        fun geckoAscentDescent(ascent: Float, descent: Float, sizePx: Float): IntArray {
            val face = geckoFace(ascent, descent, sizePx)
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f).toInt()
            val a = if (face?.useTypo == true) (face.typoAscent * sizePx).roundToInt() else out(ascent)
            val d = if (face?.useTypo == true) (face.typoDescent * sizePx).roundToInt() else out(descent)
            return intArrayOf(a, d)
        }

        /**
         * A face's metrics in em (units over unitsPerEm), as GeckoView reads them from its tables. [hheaDescent] NaN: a
         * built-in face, told apart by its ascent alone.
         */
        private class GeckoFace(
            val hheaAscent: Float, val typoAscent: Float, val typoDescent: Float, val typoLine: Float, val useTypo: Boolean,
            val hheaDescent: Float = Float.NaN,
        )

        /**
         * The face drawing text whose ascent and descent (device px, as Android's paint reads them) are [ascent] and
         * [descent] at [sizePx]: a built-in one, else a web font [WebFonts][dev.glassworks.engine.vitro.fonts.WebFonts]
         * loaded ([registerWebFace]); null for any other, which is taken at its hhea, rounded out.
         */
        private fun geckoFace(ascent: Float, descent: Float, sizePx: Float): GeckoFace? {
            if (sizePx <= 0f) return null
            val up = ascent / sizePx
            val down = descent / sizePx
            GECKO_FACES.firstOrNull { kotlin.math.abs(up - it.hheaAscent) < 0.003f }?.let { return it }
            // Android may read a USE_TYPO_METRICS face's typo ascent where GeckoView does: either one is the face.
            return webFaces.firstOrNull {
                (kotlin.math.abs(up - it.hheaAscent) < 0.003f && kotlin.math.abs(down - it.hheaDescent) < 0.003f) ||
                    (kotlin.math.abs(up - it.typoAscent) < 0.003f && kotlin.math.abs(down - it.typoDescent) < 0.003f)
            }
        }

        /** The web fonts' faces, as [registerWebFace] got them; a face is listed once. */
        private val webFaces = java.util.concurrent.CopyOnWriteArrayList<GeckoFace>()

        // Two versions can have identical ascenders and descenders but different line gaps.
        // Weak keys also release discarded candidates and styles after a dashboard reset.
        private val byTypeface = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Typeface, GeckoFace>())

        // Retire only this version and its derived styles. Another file can have equal metrics.
        internal fun forgetWebFace(typeface: Typeface) = synchronized(byTypeface) {
            val old = byTypeface.remove(typeface) ?: return@synchronized
            byTypeface.entries.removeAll { it.value === old }
        }

        internal fun hasWebFace(typeface: Typeface) = byTypeface.containsKey(typeface)

        internal fun inheritWebFace(base: Typeface, variant: Typeface) {
            byTypeface[base]?.let { byTypeface[variant] = it }
        }

        /**
         * A web font's metrics, in its font units over [unitsPerEm] ([dev.glassworks.engine.vitro.fonts.Sfnt.metrics]):
         * from now on its text is laid out with them as GeckoView lays it out. A USE_TYPO_METRICS face's ascent and
         * descent are its OS/2 typo ones, rounded to a device px, where another face's are FreeType's hhea ones rounded
         * out: Comic Neue's 14 px at 1.5x is 19 + 5 px in GeckoView, not 19 + 6 (device parity run `font-markdown`,
         * whose heading then stood 2 px taller in Vitro).
         */
        fun registerWebFace(unitsPerEm: Int, hheaAscent: Int, hheaDescent: Int, typoAscent: Int, typoDescent: Int, typoLineGap: Int, useTypo: Boolean, typeface: Typeface? = null) {
            if (unitsPerEm <= 0) return
            val em = unitsPerEm.toFloat()
            val face = GeckoFace(
                hheaAscent / em, typoAscent / em, -typoDescent / em, (typoAscent - typoDescent + typoLineGap) / em, useTypo,
                hheaDescent = -hheaDescent / em,
            )
            if (typeface != null) byTypeface[typeface] = face
            synchronized(webFaces) {
                if (webFaces.none { it.hheaAscent == face.hheaAscent && it.hheaDescent == face.hheaDescent && it.typoAscent == face.typoAscent &&
                        it.typoDescent == face.typoDescent && it.typoLine == face.typoLine && it.useTypo == face.useTypo }) webFaces += face
            }
        }

        private val GECKO_FACES = listOf(
            // Android 10's /system/fonts/Roboto-*.ttf (2.138): hhea 1900/-500/0, typo 2146/-555/0, no USE_TYPO_METRICS.
            GeckoFace(1900f / 2048f, 2146f / 2048f, 555f / 2048f, 2701f / 2048f, useTypo = false),
            // core's inter.ttf: hhea and typo 1984/-494/0, USE_TYPO_METRICS.
            GeckoFace(1984f / 2048f, 1984f / 2048f, 494f / 2048f, 2478f / 2048f, useTypo = true),
        )

        /**
         * (#1300's narrower cousin of the four-argument [geckoAbove] above: FreeType's rounding without the face's typo
         * metrics, which the button cards were measured with. TODO: fold the two into one.)
         *
         * [above] as GeckoView lays text out: `nsFontMetrics::MaxAscent` and `MaxDescent` round the font's [ascent] and
         * [descent] up to whole device px, and `nsLineLayout` splits the rest of the [lineHeight] evenly, unrounded (a
         * half px is kept). GeckoView then draws the text with its baseline snapped to the nearest device px, which
         * [chooseHeight]'s rounding of the line's top gives. 13 px Roboto on an 18 px line at density 1.5 (19.5 px):
         * 19 up, 5 down, 1.5 px over each, its baseline 20.5 px under the line's top, where Blink's split puts it at 19.5.
         */
        fun geckoAbove(ascent: Float, descent: Float, lineHeight: Float): Float {
            val a = kotlin.math.ceil(ascent)
            val d = kotlin.math.ceil(descent)
            return (lineHeight - a - d) / 2f + a
        }
    }
}

/**
 * A CSS block box: a vertical [LinearLayout] that honors `width` / `height` / `max-width` (content-box, so
 * padding adds to them) and draws its background, radius and borders.
 */
class MdBox(context: Context, private val dp: Float) : LinearLayout(context) {
    /** A single paragraph's vertical padding, borders and collapsed margins before pixel rounding. */
    internal var verticalInsetsPx = 0f
    var cssWidth: CssLen? = null
    var cssHeight: CssLen? = null
    var cssMaxWidth: CssLen? = null

    /**
     * `overflow` other than `visible` (`hidden`, `clip`, `auto`, `scroll`): what overflows the box is cut at its edges.
     * HA's Markdown wraps each table in a `div` that does this (`div:has(>table) { overflow: auto }`), so a table wider
     * than the card is cut at the card's content edge. The cut is the view's clip bounds, which the dump's walk reads.
     */
    var clipsOverflow = false
        set(v) {
            if (field == v) return
            field = v
            if (!v) clipBounds = null else requestLayout()
        }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (clipsOverflow) {
            val want = android.graphics.Rect(0, 0, r - l, b - t)
            if (clipBounds != want) clipBounds = want
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var ws = widthMeasureSpec
        var hs = heightMeasureSpec
        val mode = MeasureSpec.getMode(ws)
        val avail = MeasureSpec.getSize(ws)
        val hPad = paddingLeft + paddingRight
        fun widthPx(length: CssLen) = length.blockWidthPx(avail, dp).roundToInt() + hPad
        var w: Int? = cssWidth?.let { l ->
            if (l.relative && mode == MeasureSpec.UNSPECIFIED) null else widthPx(l)
        }
        cssMaxWidth?.let { l ->
            if (!(l.relative && mode == MeasureSpec.UNSPECIFIED)) {
                val mx = widthPx(l)
                w = minOf(w ?: if (mode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else avail, mx)
            }
        }
        w?.let { ws = MeasureSpec.makeMeasureSpec(if (mode == MeasureSpec.UNSPECIFIED) it else minOf(it, avail), MeasureSpec.EXACTLY) }
        cssHeight?.takeIf { !it.relative }?.let { hs = MeasureSpec.makeMeasureSpec((it.value * dp).roundToInt() + paddingTop + paddingBottom, MeasureSpec.EXACTLY) }
        super.onMeasure(ws, hs)
    }
}

/** Background, border-radius and per-side borders of a CSS box. */
class MdBoxDrawable(
    private val fill: Int?,
    private val radiusPx: Float,
    private val borders: FloatArray,
    private val colors: IntArray,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (fill != null) {
            paint.color = fill
            rect.set(b)
            if (radiusPx > 0f) canvas.drawRoundRect(rect, radiusPx, radiusPx, paint) else canvas.drawRect(rect, paint)
        }
        fun side(i: Int, l: Float, t: Float, r: Float, bt: Float) {
            if (borders[i] <= 0f) return
            paint.color = colors[i]
            canvas.drawRect(l, t, r, bt, paint)
        }
        side(0, b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + borders[0])
        side(2, b.left.toFloat(), b.bottom - borders[2], b.right.toFloat(), b.bottom.toFloat())
        side(3, b.left.toFloat(), b.top.toFloat(), b.left + borders[3], b.bottom.toFloat())
        side(1, b.right - borders[1], b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * An HTML table laid out the way GeckoView does it for the tables HA dashboards write: `border-spacing`,
 * `table-layout: fixed` (widths from the first row, percentages of the table's inner width) and auto layout (every
 * column its min-content, then sized columns, then the rest up to and past max-content: [autoWidthsFromMins]), rows as
 * tall as their tallest cell, `height` spread over the rows, `vertical-align` per cell, collapsed borders, and the
 * table's own background, radius and `overflow: hidden`.
 *
 * Columns and rows are placed unrounded, as GeckoView places its boxes, and each cell box snaps to the device px
 * nearest its exact edges: a cell's 0.5 em padding at 1.5x is 10.5 px, and a row of one 22.4 px line is 45.1 px with its
 * collapsed border, not 46. A collapsed border is GeckoView's whole device px ([CardSurface.borderPx]: 1 CSS px is 1 px
 * at 1.5x).
 */
class MdTableView(
    context: Context,
    private val style: MdStyle,
    private val rows: List<List<Cell>>,
    private val dp: Float,
) : ViewGroup(context) {
    /** One cell: its block box, its style and how many columns it spans. */
    class Cell(val view: MdBox, val style: MdStyle, val colspan: Int)

    private val ncol = rows.maxOfOrNull { r -> r.sumOf { it.colspan } } ?: 0
    private var colX = IntArray(0)
    private var rightEdge = 0
    private var rowY = IntArray(0)
    private var rowH = IntArray(0)
    private val borderPaint = Paint().apply {
        color = rows.flatten().firstOrNull { c -> c.style.borderWidth.any { it > 0f } }?.style?.borderColor?.get(0) ?: 0
    }
    private val collapseWidth: Int

    /**
     * Where each cell box goes, as [onMeasure] placed it, in px: left, top, width, height, and the padding left and right
     * its snapped edges leave.
     */
    private val cellBoxes = HashMap<MdBox, IntArray>()

    init {
        clipChildren = style.overflowHidden
        rows.forEach { r -> r.forEach { addView(it.view) } }
        collapseWidth = if (style.borderCollapse) {
            CardSurface.borderPx(rows.flatten().maxOfOrNull { c -> c.style.borderWidth.maxOrNull() ?: 0f } ?: 0f, dp)
        } else 0
        if (style.background != null || style.borderRadius > 0f) {
            background = MdBoxDrawable(style.background, style.borderRadius * dp, FloatArray(4), IntArray(4))
        }
        if (style.overflowHidden && style.borderRadius > 0f) {
            val r = style.borderRadius * dp
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, r)
            }
            clipToOutline = true
        }
        setWillNotDraw(collapseWidth == 0)
    }

    private val spacingH: Int get() = if (style.borderCollapse) collapseWidth else (style.borderSpacingH * dp).roundToInt()
    private val spacingV: Int get() = if (style.borderCollapse) collapseWidth else (style.borderSpacingV * dp).roundToInt()

    /** A cell's padding in exact px (left, top, right, bottom), with its own borders when the table doesn't collapse them. */
    private fun padding(cell: Cell): FloatArray {
        val s = cell.style
        val own = !style.borderCollapse
        return FloatArray(4) { i -> (s.padding[(i + 3) % 4] + if (own) s.borderWidth[(i + 3) % 4] else 0f) * dp }
    }

    /**
     * A cell's min-content and max-content widths in exact px, its padding included. Its text is measured unrounded,
     * and broken only where a line may break (a word stays whole), so a column is never narrower than its longest word,
     * as CSS's auto table layout keeps it; a `white-space: nowrap` cell can't break at all. A cell that holds more than
     * text (an icon, a block with its own box) takes its measured width for max-content.
     */
    private fun intrinsic(cell: Cell): FloatArray {
        val v = cell.view
        val pad = padding(cell)
        val padH = pad[0] + pad[2]
        val texts = ArrayList<TextView>()
        collectTexts(v, texts)
        val onlyText = v.childCount > 0 && (0 until v.childCount).all { v.getChildAt(it) is TextView }
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(unspecified, unspecified)
        val max = if (onlyText) {
            texts.maxOfOrNull { tv -> android.text.Layout.getDesiredWidth(tv.text, tv.paint) + tv.compoundPaddingLeft + tv.compoundPaddingRight } ?: 0f
        } else {
            (v.measuredWidth - v.paddingLeft - v.paddingRight).toFloat()
        }
        val min = if (cell.style.noWrap) max else minOf(max, texts.maxOfOrNull { widestWord(it) } ?: 0f)
        return floatArrayOf(padH + min, padH + max)
    }

    private fun collectTexts(v: View, out: MutableList<TextView>) {
        if (v is TextView) {
            if (v.text.isNotEmpty()) out += v
            return
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) collectTexts(v.getChildAt(i), out)
    }

    /** [tv]'s widest run between two line-break opportunities, unrounded, with its spans (a bold `th`), trailing spaces out. */
    private fun widestWord(tv: TextView): Float {
        val text = tv.text
        if (text.isEmpty()) return 0f
        var widest = 0f
        var start = 0
        for (end in lineBreaks(text.toString())) {
            var e = end
            while (e > start && text[e - 1] in " \t\n") e--
            if (e > start) widest = max(widest, android.text.Layout.getDesiredWidth(text, start, e, tv.paint))
            start = end
        }
        return widest + tv.compoundPaddingLeft + tv.compoundPaddingRight
    }

    /** The ends of [text]'s runs between line-break opportunities: ICU's line breaker where there is one, as Android breaks. */
    private fun lineBreaks(text: String): List<Int> {
        val out = ArrayList<Int>()
        if (Platform.hasIcuBreakIterator) {
            val it = android.icu.text.BreakIterator.getLineInstance()
            it.setText(text)
            it.first()
            var end = it.next()
            while (end != android.icu.text.BreakIterator.DONE) {
                out += end
                end = it.next()
            }
        } else {
            val it = java.text.BreakIterator.getLineInstance()
            it.setText(text)
            it.first()
            var end = it.next()
            while (end != java.text.BreakIterator.DONE) {
                out += end
                end = it.next()
            }
        }
        return out
    }

    /**
     * The height of [cell]'s content as GeckoView stacks it, unrounded: a text's lines at their exact line boxes
     * ([CssLineBoxSpan.exactHeight]); anything else at its measured height.
     */
    private fun contentHeight(cell: Cell): Float {
        val v = cell.view
        if (v.childCount == 0) return (v.measuredHeight - v.paddingTop - v.paddingBottom).toFloat()
        var h = 0f
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams
            h += (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            val exact = (c as? TextView)?.let { tv ->
                (tv.text as? Spanned)?.getSpans(0, tv.text.length, CssLineBoxSpan::class.java)?.singleOrNull()?.exactHeight
                    ?.takeIf { it > 0f }?.let { it + tv.compoundPaddingTop + tv.compoundPaddingBottom }
            }
            h += exact ?: c.measuredHeight.toFloat()
        }
        return h
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = if (mode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE / 4 else MeasureSpec.getSize(widthMeasureSpec)
        val sH = spacingH.toFloat()
        val sV = spacingV.toFloat()
        val spacing = sH * (ncol + 1)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        // Each column's max-content and min-content width (exact px, the cells' padding in), and any width its cells
        // ask for.
        val maxC = FloatArray(ncol)
        val minC = FloatArray(ncol)
        val px = arrayOfNulls<Float>(ncol)
        val pct = arrayOfNulls<Float>(ncol)
        val firstRowOnly = style.tableLayoutFixed && style.width != null
        rows.forEachIndexed { ri, r ->
            var c = 0
            for (cell in r) {
                if (cell.colspan == 1 && c < ncol) {
                    if (!firstRowOnly) {
                        val sizes = intrinsic(cell)
                        minC[c] = max(minC[c], sizes[0])
                        maxC[c] = max(maxC[c], sizes[1])
                    }
                    if (!firstRowOnly || ri == 0) {
                        cell.style.width?.let { w ->
                            val pad = padding(cell)
                            // A mixed length-percentage on a cell gives no column hint in Gecko or Chromium.
                            if (w.percentage == null) px[c] = max(px[c] ?: 0f, w.value * dp + pad[0] + pad[2])
                            else if (w.value == 0f) pct[c] = max(pct[c] ?: 0f, w.percentage)
                        }
                    }
                }
                c += cell.colspan
            }
        }
        for (c in 0 until ncol) px[c]?.let { maxC[c] = max(maxC[c], it) }
        // A cell spanning columns needs its content's width across them (less the spacing between): what the columns
        // lack goes to them evenly, as the browser's auto layout spreads a spanning cell's minimum.
        if (!firstRowOnly) rows.forEach { r ->
            var c = 0
            for (cell in r) {
                if (cell.colspan > 1 && c < ncol) {
                    val last = minOf(ncol, c + cell.colspan)
                    val sizes = intrinsic(cell)
                    val between = sH * (last - c - 1)
                    for ((into, need) in listOf(minC to sizes[0] - between, maxC to sizes[1] - between)) {
                        var have = 0f
                        for (k in c until last) have += into[k]
                        if (need > have) for (k in c until last) into[k] += (need - have) / (last - c)
                    }
                }
                c += cell.colspan
            }
        }

        var tableW: Float = style.width?.let { w ->
            if (w.relative && mode == MeasureSpec.UNSPECIFIED) null else w.resolve(avail / dp) * dp
        }?.coerceAtMost(avail.toFloat()) ?: minOf(avail.toFloat(), maxC.sum() + spacing)
        val inner = (tableW - spacing).coerceAtLeast(0f)
        val fromMins = !firstRowOnly && minC.any { it > 0f }
        val widths = if (fromMins) autoWidthsFromMins(inner, maxC, minC, px, pct) else sharedWidths(inner, maxC, px, pct, firstRowOnly)
        // A table is as wide as its columns' min-content at least (CSS auto table layout), wider than its container
        // when they don't fit: HA wraps a Markdown table in a `div` that clips it (`div:has(>table) { overflow: auto }`).
        if (fromMins) tableW = max(tableW, widths.sum() + spacing)
        val xs = FloatArray(ncol)
        colX = IntArray(ncol)
        val rtl = pageRtl(this)
        val rightColumn = if (rtl) 0 else ncol - 1
        var x = sH
        for (c in 0 until ncol) {
            xs[c] = if (rtl) tableW - x - widths[c] else x
            colX[c] = xs[c].roundToInt()
            if (c == rightColumn) rightEdge = (xs[c] + widths[c]).roundToInt()
            x += widths[c] + sH
        }

        // Each cell's box across: its exact edges snapped to px, its padding what lies between the snapped box and
        // content edges, and its content never narrower than its text needs on a line (Android wraps a text a hair
        // wider than its box, where GeckoView keeps it on the line).
        cellBoxes.clear()
        rows.forEach { r ->
            var c = 0
            for (cell in r) {
                if (c < ncol) {
                    val last = (c + cell.colspan - 1).coerceAtMost(ncol - 1)
                    val left = xs[if (rtl) last else c]
                    val end = if (rtl) c else last
                    val right = xs[end] + widths[end]
                    val pad = padding(cell)
                    val boxLeft = left.roundToInt()
                    val contentLeft = (left + pad[0]).roundToInt()
                    val contentRight = max((right - pad[2]).roundToInt(), contentLeft + kotlin.math.ceil(right - pad[2] - left - pad[0] - 0.01f).toInt())
                    val padRight = right.roundToInt() - (right - pad[2]).roundToInt()
                    cellBoxes[cell.view] = intArrayOf(boxLeft, 0, contentRight + padRight - boxLeft, 0, contentLeft - boxLeft, padRight)
                }
                c += cell.colspan
            }
        }

        // Row heights: the tallest cell, unrounded; a table `height` spreads what's left over the rows.
        val rowExact = FloatArray(rows.size)
        rows.forEachIndexed { ri, r ->
            var h = 0f
            for (cell in r) {
                val box = cellBoxes[cell.view] ?: continue
                val pad = padding(cell)
                setCellPadding(cell.view, box[4], pad[1].roundToInt(), box[5], pad[3].roundToInt())
                cell.view.measure(MeasureSpec.makeMeasureSpec(box[2], MeasureSpec.EXACTLY), unspecified)
                h = max(h, pad[1] + contentHeight(cell) + pad[3])
                cell.style.height?.takeIf { !it.relative }?.let { h = max(h, it.value * dp + pad[1] + pad[3]) }
            }
            rowExact[ri] = h
        }
        var totalExact = if (rows.isEmpty()) 0f else rowExact.sum() + sV * (rows.size + 1)
        style.height?.takeIf { !it.relative }?.let { hh ->
            val want = hh.value * dp
            if (rows.isEmpty()) totalExact = max(totalExact, want)
            if (want > totalExact && rows.isNotEmpty()) {
                val extra = want - totalExact
                for (ri in rowExact.indices) rowExact[ri] += extra / rows.size
                totalExact = want
            }
        }
        rowY = IntArray(rows.size)
        rowH = IntArray(rows.size)
        var y = sV
        rows.forEachIndexed { ri, r ->
            rowY[ri] = y.roundToInt()
            val bottom = y + rowExact[ri]
            rowH[ri] = bottom.roundToInt() - rowY[ri]
            for (cell in r) {
                val box = cellBoxes[cell.view] ?: continue
                val pad = padding(cell)
                // The padding above and below as the content's exact edges snap; `vertical-align` places it between.
                setCellPadding(cell.view, box[4], (y + pad[1]).roundToInt() - rowY[ri], box[5], bottom.roundToInt() - (bottom - pad[3]).roundToInt())
                box[1] = rowY[ri]
                box[3] = rowH[ri]
                cell.view.measure(MeasureSpec.makeMeasureSpec(box[2], MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rowH[ri], MeasureSpec.EXACTLY))
            }
            y = bottom + sV
        }
        setMeasuredDimension(kotlin.math.ceil(tableW - 0.01f).toInt(), max(y, totalExact).roundToInt())
    }

    private fun setCellPadding(v: View, l: Int, t: Int, r: Int, b: Int) {
        if (v.paddingLeft != l || v.paddingTop != t || v.paddingRight != r || v.paddingBottom != b) v.setPadding(l, t, r, b)
    }

    /**
     * The column widths for `table-layout: fixed` and for a table whose columns' min-content is unknown: sized columns
     * (`width` in px or %) take their width, the auto columns share the rest in proportion to their max-content.
     */
    private fun sharedWidths(inner: Float, maxC: FloatArray, px: Array<Float?>, pct: Array<Float?>, firstRowOnly: Boolean): FloatArray {
        val widths = FloatArray(ncol)
        var fixedSum = 0f
        val autos = ArrayList<Int>()
        for (c in 0 until ncol) {
            val w = pct[c]?.let { it * inner / 100f } ?: px[c]
            if (w != null) {
                widths[c] = w
                fixedSum += w
            } else {
                autos += c
            }
        }
        val rest = inner - fixedSum
        if (autos.isNotEmpty()) {
            if (firstRowOnly) {
                autos.forEach { widths[it] = (rest / autos.size).coerceAtLeast(0f) }
            } else {
                var sumMax = 0f
                autos.forEach { sumMax += maxC[it] }
                autos.forEach { c -> widths[c] = (if (sumMax > 0f) rest * maxC[c] / sumMax else rest / autos.size).coerceAtLeast(0f) }
            }
        } else if (rest > 0.5f && fixedSum > 0f) {
            // Every column is sized but they don't fill the table: share the rest in proportion.
            for (c in 0 until ncol) widths[c] += rest * widths[c] / fixedSum
        }
        return widths
    }

    /**
     * Auto table layout, in the order Gecko's `BasicTableLayoutStrategy::DistributeISizeToColumns` hands out the table's
     * width: every column its min-content first; then the sized columns (`width` in px or %) up to that width; then the
     * auto columns up to their max-content; what's left to the auto columns in proportion to their max-content (to the
     * sized ones when there are none). A `width` in px raises a column's preferred width, never its minimum (standards
     * mode), so when the mins don't fit, a 32 px column whose icon is 20 px gets 20, and the table is the sum of its mins.
     */
    private fun autoWidthsFromMins(inner: Float, maxC: FloatArray, minC: FloatArray, px: Array<Float?>, pct: Array<Float?>): FloatArray {
        val widths = minC.copyOf()
        var room = inner - widths.sum()
        if (room <= 0f) return widths

        fun grow(cols: List<Int>, target: (Int) -> Float) {
            if (room <= 0f) return
            val need = cols.associateWith { (target(it) - widths[it]).coerceAtLeast(0f) }
            val total = need.values.sum()
            if (total <= 0f) return
            val share = minOf(1f, room / total)
            need.forEach { (c, n) -> widths[c] += n * share }
            room -= total * share
        }

        val sized = (0 until ncol).filter { pct[it] != null || px[it] != null }
        val autos = (0 until ncol).filter { pct[it] == null && px[it] == null }
        grow(sized) { c -> pct[c]?.let { it * inner / 100f } ?: px[c]!! }
        grow(autos) { c -> maxC[c] }
        if (room > 1e-3f) {
            val takers = autos.ifEmpty { sized }
            var sum = 0f
            takers.forEach { sum += if (autos.isEmpty()) widths[it] else maxC[it] }
            takers.forEach { c ->
                val weight = if (autos.isEmpty()) widths[c] else maxC[c]
                widths[c] += if (sum > 0f) room * weight / sum else room / takers.size
            }
        }
        return widths
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (row in rows) for (cell in row) {
            val box = cellBoxes[cell.view] ?: continue
            cell.view.layout(box[0], box[1], box[0] + cell.view.measuredWidth, box[1] + cell.view.measuredHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (collapseWidth <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val bw = collapseWidth.toFloat()
        for (c in 0 until ncol) canvas.drawRect(colX[c] - bw, 0f, colX[c].toFloat(), h, borderPaint)
        if (ncol > 0) canvas.drawRect(rightEdge.toFloat(), 0f, w, h, borderPaint)
        for (ri in rowY.indices) canvas.drawRect(0f, rowY[ri] - bw, w, rowY[ri].toFloat(), borderPaint)
        if (rowY.isNotEmpty()) canvas.drawRect(0f, (rowY.last() + rowH.last()).toFloat(), w, h, borderPaint)
    }
}

/**
 * Renders HA Markdown as native views, the way `ha-markdown` shows it: the content goes through `marked`
 * and HA's sanitizer ([MdHtml]), every element gets its style from the browser defaults, HA's markdown styles
 * and the card's `ha-markdown$` card-mod sheet ([MdCascade]), and blocks, inline text, tables, lists, rules,
 * icons and images are laid out from those styles in CSS px (1 CSS px = 1 dp).
 */
class MarkdownRenderer(private val ctx: VitroCardContext) {
    private val dp = ctx.dp
    private val metricsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val metricsCache = HashMap<Long, FloatArray>()

    /** The style `ha-markdown` hands down when no card styles it: the theme's body text. */
    fun defaultRootStyle(): MdStyle = MdStyle().apply {
        val vars = ctx.theme.vars
        display = "block"
        fontSize = MdCascade.length(MdCascade.resolveVars(vars["ha-font-size-m"] ?: "14px", emptyMap(), vars) ?: "14px", 16f, 0f) ?: 14f
        lineHeightFactor = (vars["ha-line-height-normal"] ?: "1.6").trim().toFloatOrNull() ?: 1.6f
        lineHeight = lineHeightFactor * fontSize
        color = ctx.theme.primaryTextColor
        custom = emptyMap()
    }

    /**
     * Fills [into] (the `ha-markdown-element` box) with [markdown]. When only text changed since the last render into
     * the same box (the same elements, attributes, computed styles and sheet: a clock's minute, a sensor's value), the
     * text views of the changed runs get their new text in place ([updateInPlace]); anything else is built again.
     */
    fun render(markdown: String, into: LinearLayout, parentStyle: MdStyle = defaultRootStyle(), sheet: MdSheet = MdSheet.EMPTY, breaks: Boolean = true) {
        val root = MdHtml.fromMarkdown(markdown, breaks)
        val rtl = pageRtl(into)
        MdCascade.apply(root, parentStyle, sheet, ctx.theme.vars, rtl)
        val prev = last
        if (prev != null && prev.into === into && prev.rtl == rtl && prev.sheet === sheet && into.childCount > 0 &&
            MdTreeCompare.sameStyle(prev.parentStyle, parentStyle) && updateInPlace(prev, root)
        ) {
            prev.root = root
            prev.parentStyle = parentStyle
            return
        }
        into.removeAllViews()
        into.orientation = LinearLayout.VERTICAL
        into.clipChildren = false
        into.clipToPadding = false
        val rs = root.style!!
        into.alpha = rs.opacity
        val runs = ArrayList<RunRecord>()
        recording = runs
        try {
            fill(into, root)
        } finally {
            recording = null
        }
        last = Rendered(into, sheet, parentStyle, root, runs, rtl)
    }

    /** One inline run as built: its nodes and block (as child-index paths from the root) and the view it made. */
    private class RunRecord(val paths: List<IntArray>, val blockPath: IntArray, val view: View?)

    /** The last full render: what [updateInPlace] compares the next one with. */
    private class Rendered(val into: LinearLayout, val sheet: MdSheet, var parentStyle: MdStyle, var root: MdNode, val runs: List<RunRecord>, val rtl: Boolean)

    private var last: Rendered? = null
    private var recording: MutableList<RunRecord>? = null

    /**
     * Puts the new text of [root] into the views of [prev] when [root] differs from the last render only in the
     * content of text nodes. Each changed run is built as a full render would build it, and its text moved into the
     * existing view (its other settings come from the block's style, which is equal). False, with nothing changed, when
     * the structure or any style differs, or a changed run has no view or shows an image: then the caller rebuilds.
     */
    private fun updateInPlace(prev: Rendered, root: MdNode): Boolean {
        if (!MdTreeCompare.sameExceptText(prev.root, root)) return false
        val updates = ArrayList<Pair<TextView, TextView>>()
        for (rec in prev.runs) {
            val oldNodes = rec.paths.map { MdTreeCompare.nodeAt(prev.root, it) ?: return false }
            val newNodes = rec.paths.map { MdTreeCompare.nodeAt(root, it) ?: return false }
            if (oldNodes.indices.all { MdTreeCompare.sameText(oldNodes[it], newNodes[it]) }) continue
            val old = rec.view as? TextView ?: return false
            if (old.tag == IMAGE_TAG) return false
            val block = MdTreeCompare.nodeAt(root, rec.blockPath)?.style ?: return false
            val fresh = inlineView(newNodes, block, owner = old) as? TextView ?: return false
            if (fresh.tag == IMAGE_TAG) return false
            // A list item's marker box ([listItem]) stays on the new text's first line.
            fun span(t: CharSequence) = (t as? Spanned)?.getSpans(0, t.length, CssLineBoxSpan::class.java)?.firstOrNull()
            span(old.text)?.firstLine?.let { marker -> span(fresh.text)?.firstLine = marker }
            updates += old to fresh
        }
        for ((view, fresh) in updates) {
            view.contentDescription = fresh.contentDescription
            view.text = fresh.text
        }
        return true
    }

    /** Lays [node]'s children into [box]: block children as views, runs of inline content as text lines. */
    private fun fill(box: LinearLayout, node: MdNode) {
        val built = ArrayList<Built>()
        val run = ArrayList<MdNode>()
        fun flushRun() {
            if (run.isEmpty()) return
            // A block's own box (MdBox) clips what overflows it at its edge; the root's text clips itself.
            val view = inlineView(run.toList(), node.style!!, selfClips = box !is MdBox)
            recording?.add(RunRecord(run.map { MdTreeCompare.pathOf(it) }, MdTreeCompare.pathOf(node), view))
            view?.let { built += Built(it, 0f, 0f, 0f, 0f) }
            run.clear()
        }
        for (child in node.children) {
            val s = child.style ?: continue
            if (!child.isText && s.display == "none") continue
            if (!child.isText && isBlock(child)) {
                flushRun()
                block(child)?.let { built += it }
            } else {
                run += child
            }
        }
        flushRun()
        // Adjacent vertical margins collapse into the larger one.
        for (k in 1 until built.size) {
            val prev = built[k - 1]
            val cur = built[k]
            val merged = collapse(prev.bottom, cur.top)
            prev.bottom = 0f
            cur.top = merged
        }
        val parentAlign = node.style!!.textAlign
        for (b in built) {
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (b.top * dp).roundToInt()
            lp.bottomMargin = (b.bottom * dp).roundToInt()
            if (b.view is MdBox) b.view.verticalInsetsPx += (b.top + b.bottom) * dp
            lp.leftMargin = (b.left.takeIf { !it.isNaN() } ?: 0f).let { (it * dp).roundToInt() }
            lp.rightMargin = (b.right.takeIf { !it.isNaN() } ?: 0f).let { (it * dp).roundToInt() }
            if (b.shrinks) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.gravity = when {
                    b.left.isNaN() && b.right.isNaN() -> Gravity.CENTER_HORIZONTAL
                    b.left.isNaN() -> Gravity.RIGHT
                    b.right.isNaN() -> Gravity.LEFT
                    parentAlign == "center" -> Gravity.CENTER_HORIZONTAL
                    parentAlign == "left" -> Gravity.LEFT
                    parentAlign == "right" -> Gravity.RIGHT
                    else -> if (pageRtl(box) != (parentAlign == "end")) Gravity.RIGHT else Gravity.LEFT
                }
            }
            box.addView(b.view, lp)
        }
    }

    private class Built(val view: View, var top: Float, var bottom: Float, val left: Float, val right: Float, val shrinks: Boolean = false)

    private fun collapse(a: Float, b: Float): Float {
        val x = if (a.isNaN()) 0f else a
        val y = if (b.isNaN()) 0f else b
        // The larger positive margin plus the most negative one, as CSS collapses them.
        return max(max(x, 0f), max(y, 0f)) + minOf(minOf(x, 0f), minOf(y, 0f))
    }

    private fun isBlock(n: MdNode): Boolean {
        val s = n.style ?: return false
        if (n.tag == "img") return s.display == "block"
        if (n.tag == "ha-icon" || n.tag == "br") return false
        if (s.isBlockLevel) return true
        // An inline element holding blocks becomes a block, as the browser splits it around them.
        return n.children.any { !it.isText && isBlock(it) }
    }

    /** One block-level element as a view with its (collapsed) margins. */
    private fun block(node: MdNode): Built? {
        val s = node.style!!
        val m = s.margin
        return when {
            s.display == "table" -> table(node)?.let { Built(it, m[0], m[2], m[3], m[1], shrinks = s.width == null) }
            node.tag == "img" -> blockImage(node)?.let {
                val full = s.width?.let { w -> w.percentage != null && w.percentage >= 100f && w.value >= 0f } ?: false
                Built(it, m[0], m[2], m[3], m[1], shrinks = !full)
            }
            node.tag == "hr" -> {
                val h = (s.borderWidth[0] + s.borderWidth[2] + (s.height?.value ?: 0f))
                val px = (h * dp).roundToInt().coerceAtLeast(if (h > 0f) 1 else 0)
                // A plain View would take all the height an AT_MOST spec offers; a rule is exactly its borders.
                val v = object : View(ctx.context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), px)
                }.apply {
                    setBackgroundColor(s.borderColor[0])
                    tag = RULE_TAG
                    alpha = s.opacity
                }
                Built(v, m[0], m[2], m[3], m[1])
            }
            else -> {
                val box = MdBox(ctx.context, dp)
                styleBox(box, s)
                if (s.display == "list-item") listItem(box, node) else fill(box, node)
                // position: relative moves the box where it's painted, not where it's laid out.
                s.relativeShiftY().takeIf { it != 0f }?.let { box.translationY = it * dp }
                var top = m[0]
                var bottom = m[2]
                // A first child's top margin escapes a box with no padding or border above it (and the same below).
                if (s.padding[0] == 0f && s.borderWidth[0] == 0f && box.childCount > 0) {
                    val lp = box.getChildAt(0).layoutParams as LinearLayout.LayoutParams
                    top = collapse(top, lp.topMargin / dp)
                    lp.topMargin = 0
                }
                if (s.padding[2] == 0f && s.borderWidth[2] == 0f && s.height == null && box.childCount > 0) {
                    val lp = box.getChildAt(box.childCount - 1).layoutParams as LinearLayout.LayoutParams
                    bottom = collapse(bottom, lp.bottomMargin / dp)
                    lp.bottomMargin = 0
                }
                val shrink = s.width != null && !s.width!!.relative && (m[3].isNaN() || m[1].isNaN())
                Built(box, top, bottom, m[3], m[1], shrinks = shrink)
            }
        }
    }

    /**
     * [box]'s padding, size, background and borders from [s]. A cell of a `border-collapse: collapse` table takes no
     * borders of its own ([ownBorders] false): the table draws each shared border once, between the cells
     * ([MdTableView]), as the browser's collapsed model gives every cell half of each border it shares.
     */
    private fun styleBox(box: MdBox, s: MdStyle, ownBorders: Boolean = true) {
        val border = if (ownBorders) s.borderWidth else FloatArray(4)
        box.setPadding(
            ((s.padding[3] + border[3]) * dp).roundToInt(),
            ((s.padding[0] + border[0]) * dp).roundToInt(),
            ((s.padding[1] + border[1]) * dp).roundToInt(),
            ((s.padding[2] + border[2]) * dp).roundToInt(),
        )
        box.verticalInsetsPx = (s.padding[0] + border[0] + s.padding[2] + border[2]) * dp
        box.cssWidth = s.width
        box.cssHeight = s.height
        box.cssMaxWidth = s.maxWidth
        box.clipsOverflow = s.overflowHidden
        if (!s.hidden && (s.background != null || border.any { it > 0f })) {
            box.background = MdBoxDrawable(s.background, s.borderRadius * dp, FloatArray(4) { border[it] * dp }, s.borderColor)
        }
        if (s.overflowHidden && s.borderRadius > 0f) {
            val r = s.borderRadius * dp
            box.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, r)
            }
            box.clipToOutline = true
        }
        if (s.opacity < 1f) box.alpha = s.opacity
    }

    /** A list item: its content, with the marker hanging in the list's start padding. */
    private fun listItem(box: MdBox, node: MdNode) {
        val s = node.style!!
        val content = MdBox(ctx.context, dp)
        fill(content, node)
        val parent = node.parent
        val ordered = parent?.tag == "ol"
        val marker = if (s.listStyleNone || !ordered) null else "${parent!!.children.filter { it.tag == "li" }.indexOf(node) + 1}."
        val frame = FrameLayout(ctx.context).apply { clipChildren = false; clipToPadding = false }
        frame.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        if (!s.listStyleNone && !ordered) {
            // Disc, circle, square: GeckoView sets them in its own bullet font, not the item's ([MdListSymbol]).
            val depth = generateSequence(parent) { it.parent }.count { it.tag == "ul" || it.tag == "ol" }
            val symbol = MdListSymbol(ctx.context, content, depth.coerceIn(1, 3) - 1, s.color, s.fontSize * dp)
            frame.addMarkdownMarker(symbol, symbol.boxWidth, FrameLayout.LayoutParams.MATCH_PARENT)
            // The marker's inline box sits on the item's first line, which it can make taller.
            firstLineSpan(content)?.firstLine = MdListSymbol.markerRun(s.fontSize * dp, if (s.lineHeight >= 0f) s.lineHeight * dp else null)
        }
        if (marker != null) {
            val tv = textView(s, selfClips = false, cuts = false)
            val text = SpannableStringBuilder(marker)
            tv.markdownParagraphs(text, emptyList(), "end")
            text.setSpan(CssLineBoxSpan(emptyList(), lineBox(s, 0, 0), cumulative = true), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            tv.text = text
            val w = (s.fontSize * 2.5f * dp).roundToInt()
            frame.addMarkdownMarker(tv, w, FrameLayout.LayoutParams.WRAP_CONTENT, (s.fontSize * 0.4f * dp).roundToInt())
        }
        box.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    /**
     * The line boxes of the first line in [box], where a list item's marker goes: its first text, or the first text of
     * the block boxes it starts with (a loose item's `<p>`). Null when it starts with anything else (a table, an image).
     */
    private fun firstLineSpan(box: View): CssLineBoxSpan? = when (box) {
        is TextView -> (box.text as? Spanned)?.getSpans(0, box.text.length, CssLineBoxSpan::class.java)?.firstOrNull()
        is MdBox -> (0 until box.childCount).map { box.getChildAt(it) }.firstOrNull { it.visibility != View.GONE }?.let { firstLineSpan(it) }
        else -> null
    }

    /** A `<table>`: rows from its sections (or itself), each cell a block box. */
    private fun table(node: MdNode): View {
        val s = node.style!!
        val trs = ArrayList<MdNode>()
        for (c in node.children) {
            // A row or row group with `display: none` takes no space, as in the browser.
            if (c.style?.display == "none") continue
            if (c.tag == "tr") trs += c
            else if (c.tag == "thead" || c.tag == "tbody" || c.tag == "tfoot") c.children.filterTo(trs) { it.tag == "tr" && it.style?.display != "none" }
        }
        val rows = trs.map { tr ->
            tr.children.filter { (it.tag == "td" || it.tag == "th") && it.style?.display != "none" }.map { td ->
                val cs = td.style!!
                val box = MdBox(ctx.context, dp)
                // Collapsed: the table's lines are the cells' borders (HA's pipe tables, `border-collapse: collapse`).
                styleBox(box, cs, ownBorders = !s.borderCollapse)
                box.cssWidth = null
                box.cssHeight = null
                box.gravity = when (cs.verticalAlign) {
                    "top", "text-top", "baseline" -> Gravity.TOP
                    "bottom", "text-bottom" -> Gravity.BOTTOM
                    else -> Gravity.CENTER_VERTICAL
                }
                fill(box, td)
                // Inside a cell, the first and last margins stay inside (a cell is its own formatting context).
                MdTableView.Cell(box, cs, td.attrs["colspan"]?.toIntOrNull()?.coerceIn(1, 64) ?: 1)
            }
        }.filter { it.isNotEmpty() }
        // A table whose cells are all hidden still has its own height, margins and background.
        return MdTableView(ctx.context, s, rows, dp).apply { if (s.opacity < 1f) alpha = s.opacity }
    }

    /**
     * The picture for [src]: data-URI SVGs are parsed here; an embedded raster (`data:image/…;base64`) and anything
     * else is loaded by [load], off the main thread.
     */
    private fun picture(src: String): MdPicture? {
        if (src.startsWith("data:", ignoreCase = true)) {
            MdSvg.fromDataUri(src)?.let { return MdPicture(it) }
            return if (isEmbeddedRaster(src)) MdPicture(null) else null
        }
        return MdPicture(null)
    }

    /**
     * Fetches [picture] once [owner] is on screen (a hidden card loads none, as on HA's page). An embedded raster
     * fetches nothing: it is decoded off the main thread at once.
     */
    private fun load(src: String, picture: MdPicture, owner: View, done: () -> Unit) {
        if (isEmbeddedRaster(src)) {
            ctx.decodeEmbedded(src) { decoded ->
                if (decoded != null) {
                    picture.intrinsicWidth = decoded.width
                    picture.intrinsicHeight = decoded.height
                    picture.bitmap = decoded.bitmap
                    done()
                }
            }
            return
        }
        ctx.loadImage(src, owner) { bmp -> if (bmp != null) { picture.bitmap = bmp; done() } }
    }

    private fun isEmbeddedRaster(src: String): Boolean =
        src.startsWith("data:image/", ignoreCase = true) && src.substringBefore(',').endsWith(";base64", ignoreCase = true)

    /** An `<img>` made a block by its sheet (`display: block`). */
    private fun blockImage(node: MdNode): View? {
        val s = node.style!!
        val src = node.attrs["src"]?.takeIf { it.isNotBlank() } ?: return null
        val picture = picture(src) ?: return null
        val view = MdImageView(ctx.context, picture, s.width, s.height?.takeIf { !it.relative }?.value, s.borderRadius * dp, dp)
        if (!picture.ready) load(src, picture, view) { view.requestLayout(); view.invalidate() }
        if (s.opacity < 1f) view.alpha = s.opacity
        // Its room, nothing drawn; still shown as far as loading goes, so the picture (and its size) arrives.
        if (s.hidden) view.alpha = 0f
        return view
    }

    /**
     * The TextView for a block's inline content: [MdLineText] for a block that doesn't wrap (`white-space: nowrap`,
     * `pre`) or clamps its lines, the plain one for everything else (and for a list item's marker, [cuts] false).
     */
    private fun textView(s: MdStyle, selfClips: Boolean, cuts: Boolean = true): TextView = when {
        cuts && (s.noWrap || s.clampLines > 0) -> MdLineText(ctx.context, s.noWrap, s.ellipsizesLines, s.clampLines, selfClips && s.overflowHidden)
        else -> GeckoUnderlineText(ctx.context)
    }.apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, s.fontSize * dp)
        cssTypeface = typefaceFor(s)
        setTextColor(s.color)
        includeFontPadding = false
        setLineSpacing(0f, 1f)
        setPadding(0, 0, 0, 0)
        if (Platform.hasFallbackLineSpacing) Api28.noFallbackSpacing(this)
        if (s.letterSpacing != 0f && s.fontSize > 0f) setCssLetterSpacing(s.letterSpacing / s.fontSize)
        // `ha-markdown { word-wrap: break-word }` (hui-markdown-card.ts, frontend 20261125.1), inherited by every block:
        // greedy lines, and a word wider than the line broken where it must, a letter a line when nothing more fits
        // ("Humidity" in a card_mod header 71 px wide: "H", "u", "m", …).
        cssWrap()
    }

    /**
     * A run of inline content (text, inline elements, icons, images, line breaks) as one TextView. [selfClips]: the
     * view cuts a line past its box itself, where no [MdBox] around it does.
     */
    private fun inlineView(nodes: List<MdNode>, block: MdStyle, selfClips: Boolean = false, owner: TextView? = null): View? {
        val sb = SpannableStringBuilder()
        val runs = ArrayList<CssLineBoxSpan.Run>()
        val images = ArrayList<MdImageSpan>()
        val tv = textView(block, selfClips)
        // An in-place update moves the spans into the existing view. Its layout positions the code background.
        val state = InlineState(owner ?: tv)
        for (n in nodes) inline(n, sb, runs, images, state, 1f)
        // A `<br>` at the very end doesn't open another line; spaces at the end of the block are dropped.
        while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.delete(sb.length - 1, sb.length)
        if (sb.isNotEmpty() && sb[sb.length - 1] == '\n') sb.delete(sb.length - 1, sb.length)
        if (sb.isEmpty() || (sb.isBlank() && runs.isEmpty() && images.isEmpty() && sb.none { it == ' ' })) return null
        tv.markdownParagraphs(sb, runs, block.textAlign)
        val strut = lineBox(block, 0, 0)
        // GeckoView stacks a block's line boxes unrounded (HA's 22.4 CSS px line is 33.6 device px at 1.5x) and snaps
        // each to the device px it falls on, so nine lines are 302 px and not 9 x 34 (x-census-markdown-sections-full-width
        // at 150 px was 2.4 CSS px taller than HA's card).
        sb.setSpan(CssLineBoxSpan(runs, strut, cumulative = true), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        state.backgrounds.attach(sb)
        tv.text = sb
        images.forEach { span ->
            if (!span.picture.ready) load(span.src, span.picture, tv) {
                if (span.natural && span.applyNaturalSize(dp, tv.width - tv.paddingLeft - tv.paddingRight)) {
                    // The line grows to the picture: lay the text out again with the same spans.
                    tv.text = tv.text
                } else {
                    tv.invalidate()
                }
            }
        }
        if (images.isNotEmpty()) tv.tag = IMAGE_TAG
        if (images.any { it.natural }) {
            // A natural-size picture follows the text's width: capped when the text gets narrower (or first gets a
            // width after the picture decoded), and back to its own size when there's room again.
            tv.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
                if (r - l == or - ol) return@addOnLayoutChangeListener
                val w = (r - l) - tv.paddingLeft - tv.paddingRight
                var changed = false
                for (span in images) if (span.natural && span.picture.ready && span.applyNaturalSize(dp, w)) changed = true
                if (changed) tv.post(tv.guardedRunnable("update") { tv.text = tv.text })
            }
        }
        // On every inline text view: an in-place update can give one its first link later (it only swaps the text).
        tv.setOnTouchListener(MdLinkSpan.Touch())
        return tv
    }

    private class InlineState(view: TextView) {
        val backgrounds = MdInlineBackgrounds(view)
        var lastSpace = true

        /** Text ranges of `visibility: hidden` content: painted invisible, so a link there takes no taps either. */
        val hidden = ArrayList<IntRange>()
    }

    private fun inline(
        n: MdNode,
        sb: SpannableStringBuilder,
        runs: MutableList<CssLineBoxSpan.Run>,
        images: MutableList<MdImageSpan>,
        st: InlineState,
        alphaMul: Float,
    ) {
        val s = n.style ?: return
        if (n.isText) {
            val start = sb.length
            appendText(sb, n.text, s, st)
            if (sb.length > start) {
                styleRun(sb, start, s, alphaMul)
                runs += lineBox(s, start, sb.length)
                if (s.hidden) st.hidden += start until sb.length
            }
            return
        }
        if (s.display == "none") return
        when (n.tag) {
            "br" -> {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.delete(sb.length - 1, sb.length)
                sb.append('\n')
                st.lastSpace = true
            }
            "ha-icon" -> {
                val icon = n.attrs["icon"]
                if (!icon.isNullOrBlank()) {
                    val size = (s.width?.takeIf { !it.relative }?.value ?: 24f)
                    val px = (size * dp).roundToInt().coerceAtLeast(1)
                    val parentStyle = n.parent?.style ?: s
                    val xh = parentStyle.fontSize * X_HEIGHT * dp
                    val start = sb.length
                    sb.append('￼')
                    val color = MarkdownInline.scaleAlpha(s.color, if (s.hidden) 0f else alphaMul * s.opacity)
                    sb.setSpan(MdIconSpan(icon, color, px, xh, s.relativeShiftY() * dp), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (s.hidden) st.hidden += start until sb.length
                    runs += CssLineBoxSpan.Run(start, sb.length, xh / 2f + px / 2f, px / 2f - xh / 2f)
                    st.lastSpace = false
                }
            }
            "img" -> {
                val src = n.attrs["src"]?.takeIf { it.isNotBlank() }
                val picture = src?.let { picture(it) }
                val svg = picture?.svg
                var w = s.width?.takeIf { !it.relative }?.value
                var h = s.height?.takeIf { !it.relative }?.value
                if (svg != null) {
                    val ratio = if (svg.intrinsicWidth != null && svg.intrinsicHeight != null && svg.intrinsicHeight > 0f) svg.intrinsicWidth / svg.intrinsicHeight else svg.ratio
                    if (w == null && h == null) { w = svg.intrinsicWidth ?: 300f; h = svg.intrinsicHeight ?: (w / ratio) }
                    else if (w == null) w = h!! * ratio
                    else if (h == null) h = w / ratio
                }
                // A bitmap missing a CSS size takes its natural size once loaded (MdImageSpan.natural): both from the
                // picture, or the one not given from the picture's shape.
                val natural = src != null && picture != null && svg == null && (w == null || h == null)
                if (src != null && picture != null && ((w != null && h != null) || natural)) {
                    val wpx = if (natural) 0 else (w!! * dp).roundToInt().coerceAtLeast(1)
                    val hpx = if (natural) 0 else (h!! * dp).roundToInt().coerceAtLeast(1)
                    val top = s.verticalAlign == "top"
                    val span = MdImageSpan(src, wpx, hpx, s.borderRadius * dp, top, picture, ctx.context)
                    span.hidden = s.hidden
                    // The inline ancestors' opacity reaches the picture, as it reaches the text around it.
                    span.opacity = alphaMul * s.opacity
                    val start = sb.length
                    sb.append('\uFFFC')
                    sb.setSpan(span, start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val run = if (top) CssLineBoxSpan.Run(start, sb.length, 0f, 0f, hpx.toFloat())
                    else CssLineBoxSpan.Run(start, sb.length, hpx.toFloat(), 0f)
                    runs += run
                    if (s.hidden) st.hidden += start until sb.length
                    if (natural) {
                        span.natural = true
                        span.run = run
                        span.fixedWidthCss = w
                        span.fixedHeightCss = h
                    }
                    images += span
                    st.lastSpace = false
                } else {
                    n.attrs["alt"]?.let { alt ->
                        val start = sb.length
                        appendText(sb, alt, s, st)
                        if (sb.length > start) { styleRun(sb, start, s, alphaMul); runs += lineBox(s, start, sb.length) }
                    }
                }
            }
            else -> {
                inlineMargin(sb, s.margin[3])
                val start = sb.length
                val mul = alphaMul * s.opacity
                val code = n.tag == "code"
                if (code) sb.codePadding(s.padding[3] * dp)
                for (c in n.children) inline(c, sb, runs, images, st, mul)
                if (code) sb.codePadding(s.padding[1] * dp)
                // A link to a dashboard path navigates there in place, as HA's markdown does. Other schemes (http,
                // https, …) stay text: the panel has no browser to send them to.
                val href = if (n.tag == "a") n.attrs["href"]?.trim() else null
                if (href != null && href.startsWith("/") && !href.startsWith("//") && sb.length > start) {
                    // Only the visible parts: hidden text keeps its room but takes no tap (a descendant that is
                    // visible again does).
                    var from = start
                    for (h in st.hidden.filter { it.first >= start }.sortedBy { it.first }) {
                        if (h.first > from) sb.setSpan(MdLinkSpan(href, ctx.navigate), from, h.first, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        from = maxOf(from, h.last + 1)
                    }
                    if (sb.length > from) sb.setSpan(MdLinkSpan(href, ctx.navigate), from, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (s.background != null && !s.hidden && sb.length > start) {
                    val metrics = if (code) fontMetrics(s, typefaceFor(s)) else null
                    st.backgrounds.add(sb, start, s, mul, dp, metrics)
                }
                inlineMargin(sb, s.margin[1])
            }
        }
    }

    /** An inline element's horizontal margin, as a blank of that width. */
    private fun inlineMargin(sb: SpannableStringBuilder, cssPx: Float) {
        if (cssPx.isNaN() || cssPx <= 0f) return
        val start = sb.length
        sb.append('\u200B')
        sb.setSpan(MdSpacerSpan((cssPx * dp).roundToInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Appends [text] with CSS white-space collapsing (or verbatim for `pre`) and `text-transform`. */
    private fun appendText(sb: SpannableStringBuilder, text: String, s: MdStyle, st: InlineState) {
        if (s.whiteSpacePre) {
            sb.append(transform(text, s.textTransform))
            st.lastSpace = text.endsWith("\n")
            return
        }
        val out = StringBuilder(text.length)
        for (c in text) {
            if (c == ' ' || c == '\n' || c == '\t' || c == '\r' || c == '\u000C') {
                if (!st.lastSpace) { out.append(' '); st.lastSpace = true }
            } else {
                out.append(c)
                st.lastSpace = false
            }
        }
        sb.append(transform(out.toString(), s.textTransform))
    }

    private fun transform(text: String, t: String?): String = when (t) {
        // CSS case rules follow the page's language (`<html lang>`, HA's `hass.language`), not the panel's.
        "uppercase" -> text.uppercase(pageLocale())
        "lowercase" -> text.lowercase(pageLocale())
        "capitalize" -> text.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(pageLocale()) } }
        else -> text
    }

    private fun styleRun(sb: SpannableStringBuilder, start: Int, s: MdStyle, alphaMul: Float) {
        val end = sb.length
        fun span(what: Any) = sb.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span(MdSizeSpan((s.fontSize * dp).coerceAtLeast(1f)))
        span(MdTypefaceSpan(typefaceFor(s)))
        // `visibility: hidden` paints nothing and keeps its room (a descendant may be visible again).
        span(ForegroundColorSpan(MarkdownInline.scaleAlpha(s.color, if (s.hidden) 0f else alphaMul)))
        if (s.letterSpacing != 0f && s.fontSize > 0f) span(LetterSpacingSpan(s.letterSpacing / s.fontSize, null))
        // Drawn as GeckoView draws it (skip ink, a whole-pixel line), not by Android: [GeckoUnderline].
        if (s.underline && !s.hidden) span(GeckoUnderlineSpan(MarkdownInline.scaleAlpha(s.color, alphaMul)))
        if (s.strike && !s.hidden) span(StrikethroughSpan())
    }

    /** The CSS inline box of text in style [s]: its line height split evenly around the glyphs. */
    private fun lineBox(s: MdStyle, start: Int, end: Int): CssLineBoxSpan.Run {
        val tf = typefaceFor(s)
        val (ascent, descent, _) = fontMetrics(s, tf)
        val normal = if (s.lineHeight < 0f) CssLineBoxSpan.normalLine(ascent, descent, s.fontSize * dp, tf) else null
        val lh = normal?.get(0) ?: s.lineHeightPx(dp, 0f)
        val above = normal?.get(1) ?: CssLineBoxSpan.above(ascent, descent, lh, dp)
        return CssLineBoxSpan.Run(start, end, above, lh - above)
    }

    private fun fontMetrics(s: MdStyle, tf: Typeface): FloatArray {
        val px = s.fontSize * dp
        val key = (System.identityHashCode(tf).toLong() shl 32) or java.lang.Float.floatToIntBits(px).toLong().and(0xFFFFFFFFL)
        return metricsCache.getOrPut(key) {
            metricsPaint.cssTypeface = tf
            metricsPaint.textSize = px
            val fm = metricsPaint.primaryMetrics()
            floatArrayOf(-fm.ascent, fm.descent, fm.leading)
        }
    }

    private fun typefaceFor(s: MdStyle): Typeface = MdFonts.typeface(ctx.context, s.fontWeight, s.italic, s.fontFamily, s.fontSize)

    companion object {
        /**
         * One line of [text] in style [s] as a TextView exactly as tall as its CSS line box (`line-height`, with
         * the half-leading above and below the glyphs), for cards that lay out HA's DOM by hand.
         */
        fun cssLine(context: Context, dp: Float, text: CharSequence, s: MdStyle): TextView = CssLineText(context).apply {
            val tf = MdFonts.typeface(context, s.fontWeight, s.italic, s.fontFamily, s.fontSize)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, s.fontSize * dp)
            cssTypeface = tf
            setTextColor(s.color)
            includeFontPadding = false
            setLineSpacing(0f, 1f)
            setPadding(0, 0, 0, 0)
            maxLines = 1
            if (Platform.hasFallbackLineSpacing) Api28.noFallbackSpacing(this)
            if (s.letterSpacing != 0f && s.fontSize > 0f) setCssLetterSpacing(s.letterSpacing / s.fontSize)
            val p = TextPaint().apply { cssTypeface = tf; textSize = s.fontSize * dp }
            val fm = p.primaryMetrics()
            val normal = if (s.lineHeight < 0f) CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, p.textSize, tf) else null
            val lh = normal?.get(0) ?: s.lineHeightPx(dp, 0f)
            val above = normal?.get(1) ?: CssLineBoxSpan.above(-fm.ascent, fm.descent, lh, dp)
            val strut = CssLineBoxSpan.Run(0, 0, above, lh - above)
            val sb = SpannableStringBuilder(text)
            sb.setSpan(CssLineBoxSpan(emptyList(), strut), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            this.text = sb
            if (s.opacity < 1f) alpha = s.opacity
        }

        /** Roboto's x-height over its em: where `vertical-align: middle` centers an icon. */
        const val X_HEIGHT = 0.528f
        const val RULE_TAG = "md-rule"
        const val IMAGE_TAG = "md-image"
    }

    /**
     * Android 9's fallback line spacing call, in a class of its own: Android 8's verifier can't find it, and one
     * inline would leave the method that makes it uncompiled there, so every markdown text view would be made in the
     * interpreter (#3059).
     */
    private object Api28 {
        fun noFallbackSpacing(view: TextView) {
            view.isFallbackLineSpacing = false
        }
    }
}

/**
 * A one-line CSS text whose glyphs may paint outside its line box, as in the browser. A `line-height` below the
 * font's own height (HA's clock uses 0.8) makes the box shorter than the glyphs; a plain [TextView] clips them
 * to its bounds and slices the tops off the digits. Horizontal clipping stays, and a cut line ends where GeckoView
 * cuts it ([GeckoCutText]).
 */
class CssLineText(context: Context) : GeckoCutText(context) {
    /**
     * Whether the text is cut at its own content box across, as a box with `overflow: hidden` cuts it. False where the
     * cut is a parent's (the clock's date line, `ha-marquee-text`'s container), so a glyph that reaches past the text's
     * own advances (French "jeudi"'s "j", its hook left of the text's start) draws as GeckoView draws it, up to that cut.
     */
    var clipsInline = true

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (l == null || l.lineCount != 1 || compoundDrawables.any { it != null }) {
            super.onDraw(canvas)
            // GeckoCutText draws no underline of its own: a link's line, as GeckoUnderlineText would draw it.
            GeckoUnderline.draw(this, canvas)
            return
        }
        paint.color = currentTextColor
        paint.drawableState = drawableState
        canvas.save()
        val big = height.toFloat() + 10_000f
        if (clipsInline) canvas.clipRect((compoundPaddingLeft + scrollX).toFloat(), -big, (width - compoundPaddingRight + scrollX).toFloat(), big)
        canvas.translate(compoundPaddingLeft.toFloat(), extendedPaddingTop.toFloat())
        l.draw(canvas)
        canvas.restore()
        GeckoUnderline.draw(this, canvas)
    }
}

/**
 * Typefaces for Markdown's styles: [fontFamily] (a CSS list, null for the card's own font) at a CSS weight, through
 * [VitroFonts], so a web font a stylesheet declares draws here too. [sizePx] picks Inter's optical size.
 */
object MdFonts {
    fun typeface(context: Context, weight: Int, italic: Boolean, fontFamily: String?, sizePx: Float): Typeface =
        VitroFonts.typeface(context, weight.coerceIn(100, 900), sizePx, italic, fontFamily)
}

/**
 * A `disc` / `circle` / `square` list marker as GeckoView, the panels' web engine, paints it. Gecko's `::marker` for
 * these styles is the text "• " (U+2022, U+25E6 or U+25AA, then a space; CounterStyleManager.cpp), set in
 * `-moz-bullet-font`, a font of its own html.css declares (layout/style/res/html.css, the `@font-face` at its top):
 * 1024 units an em, whose disc is a circle 343 units across over x 115–458 and y 133–476 above the baseline, the ring
 * two contours (105–473 × 134–502 outside, 128–449 × 158–479 inside), the square 123–450 × 142–469, each glyph 574
 * units wide and the space 410. The outside marker ends where the item's content starts, on its first line's
 * baseline, at the item's font size. Measured on the device run (API 29, 14 px Roboto at 1.5x): a disc 7.1 px
 * across, its center 6.24 px over the baseline and 14.3 px before the text (Roboto's "•" is far smaller).
 */
class MdListSymbol(
    context: Context,
    private val content: View,
    /** 0 disc, 1 circle, 2 square. */
    private val kind: Int,
    private val color: Int,
    /** The item's font size in device px: the marker's, as `::marker` inherits it. */
    private val textSizePx: Float,
) : View(context) {
    /** The marker's advance, "• " in `-moz-bullet-font`, in device px. */
    private val advance = (GLYPH_ADVANCE + SPACE_ADVANCE) * textSizePx / UNITS_PER_EM

    /** The marker box's width in device px: it hangs this far before the content. */
    val boxWidth: Int = kotlin.math.ceil(advance).toInt()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val oval = RectF()

    init {
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        // The content and this view share the list item's frame; the marker's glyph starts `advance` before it.
        val baseline = (baselineIn(content) ?: return) + content.top - top
        val unit = textSizePx / UNITS_PER_EM
        val origin = if (pageRtl(this)) SPACE_ADVANCE * unit else width - advance
        fun box(l: Float, b: Float, r: Float, t: Float) = oval.set(origin + l * unit, baseline - t * unit, origin + r * unit, baseline - b * unit)
        paint.color = color
        paint.style = Paint.Style.FILL
        when (kind) {
            0 -> { box(115f, 133f, 458f, 476f); canvas.drawOval(oval, paint) }
            1 -> {
                path.rewind()
                box(105f, 134f, 473f, 502f); path.addOval(oval, Path.Direction.CW)
                box(128f, 158f, 449f, 479f); path.addOval(oval, Path.Direction.CW)
                canvas.drawPath(path, paint)
            }
            else -> { box(123f, 142f, 450f, 469f); canvas.drawRect(oval, paint) }
        }
    }

    /** The first text line's baseline in [v]'s own coordinates. */
    private fun baselineIn(v: View): Float? {
        if (v.visibility == GONE) return null
        if (v is TextView) return if (v.text.isNotEmpty() && v.layout != null) v.baseline.toFloat() else null
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                baselineIn(c)?.let { return it + c.top + c.translationY }
            }
        }
        return null
    }

    companion object {
        /** `-moz-bullet-font`'s units per em, its marker glyphs' advance and its space's. */
        private const val UNITS_PER_EM = 1024f
        private const val GLYPH_ADVANCE = 574f
        private const val SPACE_ADVANCE = 410f

        /**
         * `-moz-bullet-font`'s vertical metrics (GeckoView 159's html.css, read 2026-12-03): hhea ascent 819 and descent
         * 41, OS/2 typo 819 / 41 with a 100 line gap, no USE_TYPO_METRICS. Roboto reaches far lower (500 of 2048) and a
         * little higher, so on a 22.4 px line the marker's box rises over the text's.
         */
        private const val ASCENT = 819f
        private const val DESCENT = 41f
        private const val TYPO_LINE = 960f

        /**
         * The marker's inline box on its item's first line, in device px. GeckoView lays an outside marker out on that
         * line (`nsLineLayout::AddMarkerFrame`) as an inline box of `-moz-bullet-font` at the item's font size
         * ([textSizePx]) and line height ([lineHeightPx], or `normal` when null: the font's own typo line): its
         * ascent and descent rounded out to whole device px as FreeType gives them, the leading split evenly around
         * them. For HA's 14 px text on its 22.4 px line at 1.5x that's 17 + 1 px of glyph in 33.6, reaching 24.8 px
         * over the baseline where Roboto's 20 + 6 reach 23.8: every item's first line is 34.6 px, not 33.6, and its
         * text a px lower (x-census-markdown-titled-sections-full-width on the device, #1437).
         */
        fun markerRun(textSizePx: Float, lineHeightPx: Float?): CssLineBoxSpan.Run {
            fun out(v: Float) = kotlin.math.ceil(v - 1f / 64f)
            val a = out(ASCENT * textSizePx / UNITS_PER_EM)
            val d = out(DESCENT * textSizePx / UNITS_PER_EM)
            val line = lineHeightPx ?: kotlin.math.floor(max(TYPO_LINE * textSizePx / UNITS_PER_EM, a + d) + 0.5f)
            val above = a + (line - a - d) / 2f
            return CssLineBoxSpan.Run(0, 0, above, line - above)
        }
    }
}

/**
 * Compares two cascaded Markdown trees for [MarkdownRenderer]'s in-place text updates: the same elements, attributes
 * and computed styles everywhere, text content aside. Styles are compared field by field (every [MdStyle] field,
 * found by reflection so a new one is never missed); a field it can't compare makes them different.
 */
internal object MdTreeCompare {
    private val styleFields: List<java.lang.reflect.Field> by lazy {
        MdStyle::class.java.declaredFields
            .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .onEach { it.isAccessible = true }
    }

    fun sameStyle(a: MdStyle?, b: MdStyle?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        for (f in styleFields) {
            val x = f.get(a)
            val y = f.get(b)
            val same = when (x) {
                is FloatArray -> y is FloatArray && x.contentEquals(y)
                is IntArray -> y is IntArray && x.contentEquals(y)
                null -> y == null
                is String, is Number, is Boolean, is Map<*, *>, is CssLen -> x == y
                else -> false
            }
            if (!same) return false
        }
        return true
    }

    /** Same tags, attributes, children and computed styles all the way down; text nodes' content may differ. */
    fun sameExceptText(a: MdNode, b: MdNode): Boolean {
        if (a.tag != b.tag || a.attrs != b.attrs || a.children.size != b.children.size) return false
        if (!a.isText && !sameStyle(a.style, b.style)) return false
        for (i in a.children.indices) if (!sameExceptText(a.children[i], b.children[i])) return false
        return true
    }

    /** Whether two nodes in the same place carry the same text, all the way down. */
    fun sameText(a: MdNode, b: MdNode): Boolean {
        if (a.text != b.text || a.children.size != b.children.size) return false
        for (i in a.children.indices) if (!sameText(a.children[i], b.children[i])) return false
        return true
    }

    /** [n]'s place from its root, as child indices. */
    fun pathOf(n: MdNode): IntArray {
        val out = ArrayList<Int>()
        var cur = n
        while (true) {
            val parent = cur.parent ?: break
            out += parent.children.indexOfFirst { it === cur }
            cur = parent
        }
        return out.asReversed().toIntArray()
    }

    fun nodeAt(root: MdNode, path: IntArray): MdNode? {
        var cur = root
        for (i in path) cur = cur.children.getOrNull(i) ?: return null
        return cur
    }
}

/**
 * A Markdown link to a dashboard path: a tap navigates there. Drawn as the cascade styled it (no link color or
 * underline of Android's own). Taps elsewhere in the text are left to the card ([Touch] only takes those on a link).
 */
internal class MdLinkSpan(val href: String, private val navigate: (String) -> Unit) : android.text.style.ClickableSpan() {
    override fun onClick(widget: View) = navigate(href)

    override fun updateDrawState(ds: android.text.TextPaint) {}

    /** Takes a gesture only when it starts on a link, and follows the link if it also ends there. One per view. */
    class Touch : View.OnTouchListener {
        private var down: MdLinkSpan? = null

        override fun onTouch(v: View, ev: android.view.MotionEvent): Boolean {
            val tv = v as? TextView ?: return false
            val layout = tv.layout ?: return false
            // The text as laid out, whose offsets the layout's are: a cut line ([MdLineText]) shows fewer characters.
            val text = layout.text as? Spanned ?: tv.text as? Spanned ?: return false
            fun spanAt(x: Float, y: Float): MdLinkSpan? {
                val lx = x - tv.totalPaddingLeft + tv.scrollX
                val ly = y - tv.totalPaddingTop + tv.scrollY
                // Off the text (above, below, or beside a line's glyphs): no link, whatever offset is nearest.
                if (ly < 0f || ly > layout.height) return null
                val line = layout.getLineForVertical(ly.toInt())
                if (lx < layout.getLineLeft(line) || lx > layout.getLineRight(line)) return null
                val off = layout.getOffsetForHorizontal(line, lx)
                val lineStart = layout.getLineStart(line)
                val lineEnd = layout.getLineEnd(line)
                // The nearest caret can sit at a link's end while the finger is on the next (plain) glyph: a link
                // counts only where it is drawn on this line.
                return text.getSpans((off - 1).coerceAtLeast(lineStart), (off + 1).coerceAtMost(lineEnd), MdLinkSpan::class.java)
                    .firstOrNull { span ->
                        val s = maxOf(text.getSpanStart(span), lineStart)
                        val e = minOf(text.getSpanEnd(span), lineEnd)
                        if (s >= e) return@firstOrNull false
                        // Its drawn extent as the selection would highlight it: right for either direction (an RTL
                        // link's logical end is its left edge).
                        val outline = android.graphics.Path()
                        layout.getSelectionPath(s, e, outline)
                        val box = android.graphics.RectF().also { outline.computeBounds(it, true) }
                        lx >= box.left && lx <= box.right
                    }
            }
            return when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    down = spanAt(ev.x, ev.y)
                    down != null
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val d = down
                    down = null
                    if (d != null && spanAt(ev.x, ev.y) === d) d.onClick(tv)
                    d != null
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    down = null
                    false
                }
                else -> down != null
            }
        }
    }
}

/** The language HA's page is in (`<html lang>`), for CSS case rules. */
private fun pageLocale(): Locale = Locale.forLanguageTag(dev.glassworks.engine.vitro.data.HaLocale.current.language)
