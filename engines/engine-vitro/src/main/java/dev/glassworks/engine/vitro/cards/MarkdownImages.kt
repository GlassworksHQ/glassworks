/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.style.ReplacementSpan
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.TextCast
import kotlin.math.roundToInt

/** The picture of one Markdown `<img>`: a vector [svg] (data URI) or a loaded [bitmap], drawn stretched to its box. */
class MdPicture(val svg: MdSvg?) {
    var bitmap: Bitmap? = null
        set(v) {
            if (field !== v) {
                field = v
                bitmapShader = null
                shaderBitmap = null
                paint.shader = null
            }
        }

    /** The image's own size in pixels when [bitmap] was decoded smaller (an embedded or downsampled picture). */
    var intrinsicWidth = 0
    var intrinsicHeight = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val matrix = Matrix()
    private var bitmapShader: BitmapShader? = null
    private var shaderBitmap: Bitmap? = null

    val ready: Boolean get() = svg != null || bitmap?.isRecycled == false

    /** Records [bmp] and its natural pixel dimensions when known. */
    internal fun take(bmp: Bitmap) {
        if (bmp.isRecycled) return
        VitroImageCache.naturalSize(bmp)?.let { (w, h) ->
            intrinsicWidth = w
            intrinsicHeight = h
        }
        bitmap = bmp
    }

    /** Draws into ([x], [y], [w], [h]) with corner [radius], like CSS `object-fit: fill`. */
    fun draw(canvas: Canvas, context: Context, x: Float, y: Float, w: Float, h: Float, radius: Float) {
        if (svg != null) {
            canvas.save()
            canvas.translate(x, y)
            svg.draw(canvas, w, h, context)
            canvas.restore()
            return
        }
        val bmp = bitmap?.takeIf { !it.isRecycled } ?: return
        if (bmp.width <= 0 || bmp.height <= 0) return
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
    internal val alt: String = "",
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

    /** Decode box for [SizedPicture] at this inline image's drawn size (#4153). */
    internal fun pictureBox(tv: TextView, dp: Float, most: Int): PictureBox? {
        if (w > 0 && h > 0) {
            return PictureBox(w, h, fills = true, most = most, across = w.toFloat(), maxPixels = BigPictures.MAX_CARD_PIXELS)
        }
        val avail = tv.width - tv.paddingLeft - tv.paddingRight
        if (!natural || avail <= 0) return null
        val fw = fixedWidthCss
        val fh = fixedHeightCss
        return when {
            fw != null -> PictureBox(minOf((fw * dp).roundToInt().coerceAtLeast(1), avail), 0, fills = false, most = most, maxPixels = BigPictures.MAX_CARD_PIXELS)
            fh != null -> PictureBox(avail, (fh * dp).roundToInt().coerceAtLeast(1), fills = false, most = most, maxPixels = BigPictures.MAX_CARD_PIXELS)
            else -> PictureBox(avail, 0, fills = false, most = most, maxPixels = BigPictures.MAX_CARD_PIXELS)
        }
    }

    /** Takes the loaded picture's natural size; true when it changed (the text needs laying out again). */
    fun applyNaturalSize(dp: Float, maxWidthPx: Int): Boolean {
        val bmp = picture.bitmap?.takeIf { !it.isRecycled } ?: return false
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
        if (hidden || TextCast.shadowPass) return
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
) : View(context), MdExactHeight {
    init { tag = MarkdownRenderer.IMAGE_TAG }

    /** Currently shown bitmap (tests). */
    internal val shownBitmapForTests: Bitmap? get() = picture.bitmap

    /** Its height at the last measure, unrounded: the CSS height, or the width over the picture's ratio. */
    override var exactHeightPx = 0f
        private set

    /** Decode box for [SizedPicture] at this block image's drawn size (#4153). */
    internal fun pictureBox(most: Int): PictureBox? {
        if (width <= 0) return null
        return if (cssHeight != null && height > 0) {
            PictureBox(width, height, fills = true, most = most, across = width.toFloat(), maxPixels = BigPictures.MAX_CARD_PIXELS)
        } else {
            PictureBox(width, 0, fills = false, most = most, across = width.toFloat(), maxPixels = BigPictures.MAX_CARD_PIXELS)
        }
    }

    private fun ratio(): Float? = picture.svg?.let { s ->
        if (s.intrinsicWidth != null && s.intrinsicHeight != null && s.intrinsicHeight > 0f) s.intrinsicWidth / s.intrinsicHeight else s.ratio
    } ?: picture.bitmap?.takeIf { !it.isRecycled }?.let {
        val iw = picture.intrinsicWidth.takeIf { w -> w > 0 } ?: it.width
        val ih = picture.intrinsicHeight.takeIf { h -> h > 0 } ?: it.height
        iw.toFloat() / ih.coerceAtLeast(1)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val avail = MeasureSpec.getSize(widthMeasureSpec)
        val r = ratio()
        val hPx = cssHeight?.let { (it * dp).roundToInt() }
        var w = cssWidth?.let { l -> if (l.relative && mode == MeasureSpec.UNSPECIFIED) null else (l.resolve(avail / dp) * dp).roundToInt() }
            ?: if (hPx != null && r != null) (hPx * r).roundToInt() else null
            ?: picture.svg?.intrinsicWidth?.let { (it * dp).roundToInt() }
            // The image's own width (an embedded or downsampled picture keeps its intrinsic CSS width).
            ?: picture.bitmap?.takeIf { !it.isRecycled }?.let { ((picture.intrinsicWidth.takeIf { iw -> iw > 0 } ?: it.width) * dp).roundToInt() }
            ?: (300 * dp).roundToInt()
        if (mode != MeasureSpec.UNSPECIFIED) w = minOf(w, avail)
        val h = hPx ?: if (r != null && r > 0f) (w / r).roundToInt() else (150 * dp).roundToInt()
        exactHeightPx = cssHeight?.let { it * dp } ?: if (r != null && r > 0f) w / r else h.toFloat()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        picture.draw(canvas, context, 0f, 0f, width.toFloat(), height.toFloat(), radiusPx)
    }
}
