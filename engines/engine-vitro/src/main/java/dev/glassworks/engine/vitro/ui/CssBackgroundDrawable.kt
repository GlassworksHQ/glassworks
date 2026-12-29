/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Paints a [CssBackground]: optional [fallbackColor], CSS color, then each gradient or image layer from the last
 * to the first, as the browser stacks them. Shaders and image matrices are built once per size, so [draw] allocates
 * nothing. [scale] turns CSS px into pixels; [cornerRadiusPx] clips to a rounded card.
 */
class CssBackgroundDrawable(
    private val bg: CssBackground,
    private val scale: Float,
    private var cornerRadiusPx: Float = 0f,
) : Drawable() {
    private var images: Map<String, MediaSourceResolver.DecodedBitmap> = emptyMap()
    private var fallbackColor: Int = 0

    internal constructor(
        bg: CssBackground,
        scale: Float,
        images: Map<String, MediaSourceResolver.DecodedBitmap>,
        fallbackColor: Int = 0,
        ditherPage: Boolean = false,
    ) : this(bg, scale, 0f) {
        this.images = images
        this.fallbackColor = fallbackColor
        if (ditherPage && PageDither.accepts(bg)) pageGradient = true
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var shaders: List<Fill> = emptyList()
    private val rect = RectF()
    private var pageGradient = false
    private var smooth = false
    private var dithered: Paint? = null
    internal var surfaceCorners: SurfaceCorners? = null

    /** [setAlpha]'s value, applied over each fill's own alpha when drawing (the fills set the paint's color). */
    private var drawableAlpha = 255

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        rect.set(bounds)
        dithered = null
        smooth = pageGradient
        if (w <= 0f || h <= 0f) { shaders = emptyList(); return }
        shaders = bg.layers.asReversed().mapNotNull { layer ->
            when (layer) {
                is CssBackground.Image -> imageFill(layer, w, h)
                else -> layer.tile?.let { tiled(layer, it, w, h) } ?: if (layer.tile == null) shader(layer, w, h)?.let { Fill(shader = it) } else null
            }
        }
        if (bounds.left != 0 || bounds.top != 0) for (f in shaders) {
            f.shader?.let { s ->
                val m = Matrix()
                s.getLocalMatrix(m)
                m.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
                s.setLocalMatrix(m)
            }
            f.matrix?.postTranslate(bounds.left.toFloat(), bounds.top.toFloat())
            f.only?.offset(bounds.left.toFloat(), bounds.top.toFloat())
        }
        if (smooth && shaders.size == bg.layers.size) {
            dithered = PageDither.paint(bg, bounds, shaders.mapNotNull { it.shader })
        }
    }

    /** One layer as it's painted: either a [shader] or a non-repeating [bitmap] with [matrix]; [only] clips non-repeating bounds. */
    private class Fill(
        val shader: Shader? = null,
        val only: RectF? = null,
        val bitmap: Bitmap? = null,
        val matrix: Matrix? = null,
        val layerAlpha: Int = 255,
    )

    /** Builds a shader (repeating) or transform matrix (non-repeating) for a `url(...)` image layer (#4424). */
    private fun imageFill(layer: CssBackground.Image, w: Float, h: Float): Fill? {
        val decoded = images[layer.style.image] ?: return null
        val bmp = decoded.bitmap
        if (bmp.isRecycled) return null
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return null
        val natW = (if (decoded.naturalWidth > 0) decoded.naturalWidth.toFloat() else bw) * scale
        val natH = (if (decoded.naturalHeight > 0) decoded.naturalHeight.toFloat() else bh) * scale
        val box = layer.style.place(w, h, natW, natH, scale) ?: return null
        val (ox, oy, drawW, drawH) = box
        val clipL = if (layer.style.repeatX) 0f else max(0f, ox)
        val clipT = if (layer.style.repeatY) 0f else max(0f, oy)
        val clipR = if (layer.style.repeatX) w else min(w, ox + drawW)
        val clipB = if (layer.style.repeatY) h else min(h, oy + drawH)
        if (clipR <= clipL || clipB <= clipT) return null
        val only = RectF(clipL, clipT, clipR, clipB)
        val m = Matrix().apply {
            setScale(drawW / bw, drawH / bh)
            postTranslate(ox, oy)
        }
        val layerAlpha = (layer.style.opacity * 255f).roundToInt().coerceIn(0, 255)
        return if (layer.style.repeatX || layer.style.repeatY) {
            val s = BitmapShader(
                bmp,
                if (layer.style.repeatX) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
                if (layer.style.repeatY) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP,
            ).apply { setLocalMatrix(m) }
            Fill(shader = s, only = only, bitmap = bmp, layerAlpha = layerAlpha)
        } else {
            Fill(only = only, bitmap = bmp, matrix = m, layerAlpha = layerAlpha)
        }
    }

    /** [layer] over a box of [w] by [h] px. */
    private fun shader(layer: CssBackground.Layer, w: Float, h: Float): Shader? {
        val g = bg.geometry(layer, w, h, scale) ?: return null
        // CSS can collapse decreasing or mixed px/% stops into a hard edge at this size.
        if (smooth && (1 until g.positions.size).any { g.positions[it] <= g.positions[it - 1] }) smooth = false
        if (layer is CssBackground.Linear) return LinearGradient(g.x0, g.y0, g.x1, g.y1, g.colors, g.positions, Shader.TileMode.CLAMP)
        // An ellipse is a circle of radius rx squeezed to ry.
        return RadialGradient(0f, 0f, g.rx, g.colors, g.positions, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(1f, g.ry / g.rx); postTranslate(g.x0, g.y0) })
        }
    }

    /** How many cells of [size] px end nearest to a whole px, at most [MOST_CELLS] and [MOST_PX] long. */
    private fun cells(size: Float): Int {
        val most = (MOST_PX / size).toInt().coerceIn(1, MOST_CELLS)
        return (1..most).minByOrNull { n -> abs(n * size - (n * size).roundToInt()) / n + n * 1e-6f } ?: 1
    }

    /**
     * [nx] by [ny] times [cell] in a picture of [bw] by [bh], as GeckoView does: a pixel is the cell's its middle is in, and shows what's at
     * that very spot, between the cell's own pixels too. So a line thinner than a pixel is fainter in some cells and gone in none.
     */
    private fun cells(cell: Bitmap, nx: Int, ny: Int, bw: Int, bh: Int): Bitmap {
        val one = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(one)
        val from = BitmapShader(cell, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).also { it.shader = from }
        val cw = bw / nx.toFloat()
        val ch = bh / ny.toFloat()
        fun first(at: Float) = ceil(at - 0.5f - NUDGE)
        for (row in 0 until ny) for (col in 0 until nx) {
            from.setLocalMatrix(Matrix().apply { setTranslate(col * cw, row * ch) })
            canvas.drawRect(first(col * cw), first(row * ch), first((col + 1) * cw), first((row + 1) * ch), paint)
        }
        cell.recycle()
        return one
    }

    /** [layer] in its own size: once where it stands, or drawn once into a small picture that repeats. */
    private fun tiled(layer: CssBackground.Layer, tile: CssBackground.Tile, w: Float, h: Float): Fill? {
        val place = ViewImageBackground("", 0, size = tile.size, alignX = tile.alignX, alignY = tile.alignY)
        // A gradient has no size of its own: a missing height is the box's, not the width's share.
        val size = tile.size.copy(height = tile.size.height ?: ViewImageBackground.Length.Percent(1f), width = tile.size.width ?: ViewImageBackground.Length.Percent(1f))
        val (x, y, tw, th) = place.copy(size = size).place(w, h, 1f, 1f, scale) ?: return null
        val only = RectF(if (tile.repeatX) 0f else x, if (tile.repeatY) 0f else y, if (tile.repeatX) w else x + tw, if (tile.repeatY) h else y + th)
        if (!only.intersect(0f, 0f, w, h)) return null
        val shader = shader(layer, tw, th) ?: return null
        fun once(only: RectF): Fill {
            val m = Matrix()
            shader.getLocalMatrix(m)
            m.postTranslate(x, y)
            shader.setLocalMatrix(m)
            return Fill(shader, only)
        }
        if (!tile.repeatX && !tile.repeatY || x <= 0f && y <= 0f && x + tw >= w && y + th >= h) return once(only)
        // GeckoView keeps a cell's exact size (`mRepeatSize`): 12 CSS px are 31.5 px at 2.625. So many cells make the picture that
        // they end at a whole px, and a grid doesn't drift.
        val nx = if (tile.repeatX) cells(tw) else 1
        val ny = if (tile.repeatY) cells(th) else 1
        val bw = (tw * nx).roundToInt().coerceAtLeast(1)
        val bh = (th * ny).roundToInt().coerceAtLeast(1)
        // As large as a page: the first one alone is nearly all there is to see.
        if (bw.toLong() * bh > MAX_TILE_PX) return RectF(x, y, x + tw, y + th).takeIf { it.intersect(only) }?.let(::once)
        // A 1 px line is 1.5 px on an S1: it ends right in a pixel's middle, which GeckoView leaves out and rounding here may not.
        val own = Matrix().also(shader::getLocalMatrix)
        shader.setLocalMatrix(own.apply { postTranslate(-NUDGE, -NUDGE) })
        val cell = Bitmap.createBitmap(if (nx == 1) bw else ceil(tw).toInt(), if (ny == 1) bh else ceil(th).toInt(), Bitmap.Config.ARGB_8888)
        Canvas(cell).drawPaint(Paint(Paint.DITHER_FLAG).also { it.shader = shader })
        val one = if (nx == 1 && ny == 1) cell else cells(cell, nx, ny, bw, bh)
        fun mode(repeat: Boolean) = if (repeat) Shader.TileMode.REPEAT else Shader.TileMode.CLAMP
        return Fill(BitmapShader(one, mode(tile.repeatX), mode(tile.repeatY)).apply { setLocalMatrix(Matrix().apply { setTranslate(x.roundToInt().toFloat(), y.roundToInt().toFloat()) }) }, only)
    }

    override fun draw(canvas: Canvas) {
        val page = dithered
        if (page != null && canvas.isHardwareAccelerated && drawableAlpha == 255 && paint.colorFilter == null) {
            canvas.drawRect(rect, page)
            return
        }
        if (fallbackColor ushr 24 != 0) {
            paint.shader = null
            paint.color = fallbackColor
            paint.alpha = (fallbackColor ushr 24) * drawableAlpha / 255
            fill(canvas)
        }
        // A color nobody sees still costs its paint over the whole card.
        bg.color?.takeIf { it ushr 24 != 0 }?.let { c ->
            paint.shader = null
            paint.color = c
            paint.alpha = (c ushr 24) * drawableAlpha / 255
            fill(canvas)
        }
        paint.color = 0xFF000000.toInt()
        for (f in shaders) {
            if (f.bitmap?.isRecycled == true) continue
            val alpha = f.layerAlpha * drawableAlpha / 255
            if (f.shader != null) {
                paint.alpha = alpha
                paint.shader = f.shader
                if (f.only == null) { fill(canvas); continue }
                canvas.save()
                canvas.clipRect(f.only)
                fill(canvas)
                canvas.restore()
            } else if (f.bitmap != null && f.matrix != null) {
                imagePaint.alpha = alpha
                canvas.save()
                if (f.only != null) canvas.clipRect(f.only) else canvas.clipRect(rect)
                canvas.drawBitmap(f.bitmap, f.matrix, imagePaint)
                canvas.restore()
            }
        }
        paint.shader = null
    }

    /** Round by itself, not by a clip path, which costs a slow panel its frames where every card has a gradient (#4097). */
    private fun fill(canvas: Canvas) {
        surfaceCorners?.let { return it.css.draw(canvas, rect, scale, paint) }
        if (cornerRadiusPx > 0f) canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint) else canvas.drawRect(rect, paint)
    }

    /** Zeroes corner rounding when a seamless container (`stack-in-card`) strips border-radius. */
    internal fun clearCornerRadius() {
        if (cornerRadiusPx == 0f && surfaceCorners == null) return
        surfaceCorners = null
        cornerRadiusPx = 0f
        invalidateSelf()
    }

    internal val cornerRadiusForTests: Float get() = cornerRadiusPx
    internal val fallbackColorForTests: Int get() = fallbackColor

    /** A rounded outline, so a card clipping to it keeps its corners. */
    override fun getOutline(outline: android.graphics.Outline) {
        val shape = surfaceCorners ?: return outline.setRoundRect(bounds, cornerRadiusPx)
        val radius = shape.evenAt(bounds.width(), bounds.height())
        if (radius != null) outline.setRoundRect(bounds, radius)
        else if (rect.isEmpty) outline.setEmpty()
        else outline.setConvexPath(shape.css.path(rect, scale))
    }

    override fun setAlpha(alpha: Int) {
        val a = alpha.coerceIn(0, 255)
        if (a == drawableAlpha) return
        drawableAlpha = a
        invalidateSelf()
    }

    override fun getAlpha(): Int = drawableAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        imagePaint.colorFilter = colorFilter
        invalidateSelf()
    }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        /** A tile larger than this isn't a pattern: 4 MB. */
        const val MAX_TILE_PX = 1024L * 1024
        const val NUDGE = 0.01f
        const val MOST_CELLS = 32
        const val MOST_PX = 640f
    }
}
