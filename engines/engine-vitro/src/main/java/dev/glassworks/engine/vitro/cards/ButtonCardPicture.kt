/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Length
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Size
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardPictureDrawable
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.borderSurface
import dev.glassworks.engine.vitro.ui.buildCardModSurface
import dev.glassworks.engine.vitro.ui.displayLongerPx
import dev.glassworks.engine.vitro.ui.uniformRadius
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/**
 * The picture behind a button-card (#4014): one `url()` in `styles.card`'s `background` or `background-image`, with a
 * `background-size` and a `background-repeat`. The site's checker (vitroButtonCard.ts) and audit_vitro_dashboard.py take
 * the same values.
 */
internal object ButtonCardPicture {
    private val URL = Regex("""url\(\s*(?:\x22([^\x22\\]+)\x22|'([^'\\]+)'|([^\s\x22'()\\]+))\s*\)""", RegexOption.IGNORE_CASE)
    private val SIDE = Regex("""(?:\d+(?:\.\d+)?|\.\d+)(?:px|%)|0""")
    private val SPACES = Regex("""\s+""")
    private val REPEATS = mapOf("repeat" to (true to true), "no-repeat" to (false to false), "repeat-x" to (true to false), "repeat-y" to (false to true))

    /** What the card's own fill and gradient are under a picture, by the property that sets it: `background` resets the fill. */
    val UNDER = mapOf("background" to "background:transparent;", "background-image" to "background-image:none;")

    /** The address in a value that is one `url()` and nothing else, or null. The browser has no `media-source:`. */
    fun url(raw: String): String? =
        URL.matchEntire(raw.trim())?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.takeUnless { it.trim().startsWith("media-source:", ignoreCase = true) }

    fun size(raw: String): Size? {
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s == "cover") return Size.Cover
        if (s == "contain") return Size.Contain
        val sides = s.split(SPACES)
        if (sides.size > 2 || sides.any { it != "auto" && !SIDE.matches(it) }) return null
        val (w, h) = listOf(sides[0], sides.getOrElse(1) { "auto" }).map(::side)
        return if (w == null && h == null) Size.Auto else Size.Explicit(w, h)
    }

    private fun side(s: String): Length? = when {
        s == "auto" -> null
        s.endsWith("%") -> Length.Percent(s.dropLast(1).toFloat() / 100f)
        else -> Length.Px(s.removeSuffix("px").toFloat())
    }

    fun repeat(raw: String): Pair<Boolean, Boolean>? = REPEATS[raw.trim().lowercase(Locale.ROOT)]

    /** Resolves `vw`/`vh` tokens in a `border-radius` value to CSS `px` so [CssCorners.parse] handles the whole value. */
    fun resolveViewportRadii(raw: String, parseLength: (String) -> ButtonCardCss.Length?, emPx: Float): String? {
        if (!raw.contains("vw", ignoreCase = true) && !raw.contains("vh", ignoreCase = true)) return null
        var changed = false
        val out = raw.split('/').joinToString(" / ") { axis ->
            axis.trim().split(SPACES).filter { it.isNotEmpty() }.joinToString(" ") { tok ->
                val l = parseLength(tok)
                if (l != null && (l.unit == "vw" || l.unit == "vh")) {
                    changed = true
                    "${"%.4f".format(Locale.ROOT, l.px(0f, emPx))}px"
                } else tok
            }
        }
        return if (changed) out else null
    }

    /**
     * The picture [decls] put behind the card, in the order the browser sets them; [value] fills in a declaration's
     * variables. `background` resets the size and the repeat before it. Null for none.
     */
    fun of(decls: Collection<ButtonCardCss.Decl>, value: (ButtonCardCss.Decl) -> String): ViewImageBackground? {
        var image: String? = null
        var size: Size = Size.Auto
        var repeat = true to true
        // What's `!important` stays when a declaration that isn't comes after it.
        val held = HashSet<String>()
        fun set(name: String, important: Boolean, apply: () -> Unit) {
            if (important) held += name else if (name in held) return
            apply()
        }
        for (d in decls) {
            when (d.name.lowercase(Locale.ROOT)) {
                "background" -> {
                    set("background-image", d.important) { image = url(value(d)) }
                    set("background-size", d.important) { size = Size.Auto }
                    set("background-repeat", d.important) { repeat = true to true }
                }
                "background-image" -> set("background-image", d.important) { image = url(value(d)) }
                "background-size" -> set("background-size", d.important) { size = size(value(d)) ?: Size.Auto }
                "background-repeat" -> set("background-repeat", d.important) { repeat = repeat(value(d)) ?: (true to true) }
            }
        }
        val at = ViewImageBackground.Align.Fraction(0f)
        return image?.let { ViewImageBackground(it, fallbackColor = 0, size = size, alignX = at, alignY = at, repeatX = repeat.first, repeatY = repeat.second) }
    }

    /** Small tiles use the shared sampled copy. Larger pictures share the page's sharp picture limit. */
    fun box(w: Int, h: Int, fills: Boolean, most: Int): PictureBox? {
        if (w <= 0 || h < 0) return null
        return PictureBox(w, h, fills, most, small = max(w, h) <= VitroCardContext.MAX_IMAGE_DIM / 2, maxPixels = BigPictures.MAX_CARD_PIXELS)
    }

    /** The same padding box as CardPictureDrawable. Either explicit axis can set the scale. */
    fun backgroundBox(size: Size, w: Int, h: Int, dp: Float, most: Int): PictureBox? {
        if (w <= 0 || h <= 0) return null
        fun Length.pixels(side: Int) = ceil(when (this) {
            is Length.Px -> cssPx * dp
            is Length.Percent -> fraction * side
        }).toInt()
        val at = when (size) {
            Size.Cover, Size.Contain -> box(w, h, size == Size.Cover, most)
            // Start with the full-color sample. SizedPicture promotes it only if the
            // intrinsic size needs more pixels than the ordinary copy can provide.
            Size.Auto -> PictureBox(most, most, true, most, small = true, maxPixels = BigPictures.MAX_CARD_PIXELS)
            is Size.Explicit -> {
                val x = size.width?.pixels(w)
                val y = size.height?.pixels(h)
                if (x == 0 || y == 0) null else box(x ?: 1, y ?: 0, true, most)
            }
        }
        return if (at?.small == true) at.copy(oversample = true) else at
    }

    /**
     * button-card's img#icon. Its own aspect sets the height, even if the bitmap was sampled.
     *
     * Corner radii ([setCorners], and optionally its `#img-cell`'s [setCellClip]) are drawn with a cached
     * [BitmapShader] and [Canvas.drawPath] — no `clipPath`, so multi-corner and `%` radii work on every Android
     * version without hurting scroll speed. [SizedPicture] delivers decoded [Bitmap]s for all pictures Vitro draws
     * natively (rasterizing supported SVGs to a bitmap and decoding GIFs' first frame; unsupported/animated SVGs fall
     * back to the frontend in `SvgPicture`). Recycled or null bitmaps draw nothing; a non-bitmap [Drawable] set
     * directly falls back to [PhotoView.onDraw].
     */
    class Entity(ctx: VitroCardContext) : PhotoView(ctx.context) {
        var aspect = 1f
            private set
        /** Intrinsic width in CSS px (0 until a bitmap is set), for CSS Flexbox §4.5 `min-width: auto`. */
        var naturalWidthCss = 0f
            private set
        private val dp = ctx.dp

        /** It has a height of its own. Without one its height comes from the picture itself, and says nothing about how sharp that has to be. */
        var stretched = false

        init {
            // `object-fit: fill`, as an `<img>` without one: a height or a `max-height` of its own stretches it.
            scaleType = ScaleType.FIT_XY
        }

        private var url: String? = null
        private var ownCorners: CssCorners? = null
        private var cellCorners: CssCorners? = null
        private var cellLeft = 0f
        private var cellTop = 0f
        private var cellRight = 0f
        private var cellBottom = 0f
        private var cornerDraw: CornerDraw? = null

        /** Whether the last [onDraw] ran [Path.op] (tests: skipped when no corner cutout meets the content box). */
        internal val lastDrawIntersected: Boolean get() = cornerDraw?.lastDrawIntersected == true

        /** How many times [CornerDraw] rebuilt its draw path (tests: unchanged across identical renders). */
        internal val cornerRebuildCount: Int get() = cornerDraw?.rebuildCount ?: 0

        private val load by lazy(LazyThreadSafetyMode.NONE) {
            SizedPicture(ctx, this) {
                // Stretched to a height of its own it needs the pixels of both sides.
                box(width - paddingLeft - paddingRight, if (stretched) height - paddingTop - paddingBottom else 0, stretched, resources.displayLongerPx)
            }
        }

        fun setCorners(corners: CssCorners?) {
            val next = corners?.takeUnless { it.even == 0f }
            if (ownCorners == next) return
            ownCorners = next
            if (ownCorners == null && cellCorners == null) cornerDraw = null else cornerDraw?.invalidate()
            invalidate()
        }

        fun setCellClip(corners: CssCorners?, left: Float, top: Float, right: Float, bottom: Float) {
            val next = corners?.takeUnless { it.even == 0f }
            if (next == null) {
                if (cellCorners != null) {
                    cellCorners = null
                    if (ownCorners == null) cornerDraw = null else cornerDraw?.invalidate()
                    invalidate()
                }
                return
            }
            if (cellCorners == next && cellLeft == left && cellTop == top && cellRight == right && cellBottom == bottom) return
            cellCorners = next
            cellLeft = left
            cellTop = top
            cellRight = right
            cellBottom = bottom
            cornerDraw?.invalidate()
            invalidate()
        }

        override fun setImageDrawable(drawable: Drawable?) {
            super.setImageDrawable(drawable)
            val bmp = (drawable as? BitmapDrawable)?.bitmap
            if (bmp != null && !bmp.isRecycled) {
                val (w, h) = VitroImageCache.naturalSize(bmp) ?: (bmp.width to bmp.height)
                naturalWidthCss = w.toFloat()
                aspect = h.toFloat() / w.coerceAtLeast(1)
            } else {
                naturalWidthCss = 0f
                aspect = 1f
            }
            cornerDraw?.onDrawableChanged(bmp)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            // Padding can change in a state style without changing the bounds.
            if (!changed && url != null) load.resizedBox()
        }

        override fun onDraw(canvas: Canvas) {
            val d = drawable ?: return
            val bmp = (d as? BitmapDrawable)?.bitmap
            if (bmp != null && bmp.isRecycled) {
                cornerDraw?.clearShader()
                return
            }
            val own = ownCorners
            val cell = cellCorners
            if (bmp == null || (own == null && cell == null)) {
                cornerDraw?.clearIntersected()
                super.onDraw(canvas)
                return
            }
            val holder = cornerDraw ?: CornerDraw().also { cornerDraw = it }
            if (!holder.draw(canvas, bmp, d.alpha, width, height, paddingLeft, paddingTop, paddingRight, paddingBottom, dp, own, cell, cellLeft, cellTop, cellRight, cellBottom)) {
                super.onDraw(canvas)
            }
        }

        fun want(next: String?) {
            if (url == next) return
            url = next
            if (next == null) {
                load.clear()
                setImageDrawable(null)
                return
            }
            load.load(next, keepCover = drawable != null) { bmp ->
                if (bmp == null) setImageDrawable(null) else setImageBitmap(bmp)
                requestLayout()
            }
        }

        /** Holds native shader/path state only while this picture has rounded corners or a rounded cell clip. */
        private class CornerDraw {
            private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            private val drawPath = Path()
            private val clipScratch = Path()
            private val shaderMatrix = Matrix()
            private val paddingBox = RectF()
            private val contentBox = RectF()
            private val cellBox = RectF()
            private val innerRadii = FloatArray(8)
            private var shader: BitmapShader? = null
            private var shaderBitmap: Bitmap? = null
            private var builtBitmap: Bitmap? = null
            private var builtW = -1
            private var builtH = -1
            private var builtPL = -1
            private var builtPT = -1
            private var builtPR = -1
            private var builtPB = -1
            private var builtOwn: CssCorners? = null
            private var builtCell: CssCorners? = null
            private val builtCellBox = RectF()
            private var builtUsesShader = false
            private var builtEmpty = false
            var lastDrawIntersected = false
                private set
            var rebuildCount = 0
                private set

            fun invalidate() { builtW = -1 }
            fun clearIntersected() { lastDrawIntersected = false }

            fun clearShader() {
                shader = null
                shaderBitmap = null
                shaderPaint.shader = null
                builtBitmap = null
            }

            fun onDrawableChanged(next: Bitmap?) {
                if (next !== shaderBitmap) clearShader() else builtBitmap = null
            }

            /** Returns true when drawn (or empty); false when the caller should fall back to [PhotoView.onDraw]. */
            fun draw(
                canvas: Canvas,
                bmp: Bitmap,
                alpha: Int,
                w: Int,
                h: Int,
                pl: Int,
                pt: Int,
                pr: Int,
                pb: Int,
                dp: Float,
                own: CssCorners?,
                cell: CssCorners?,
                cLeft: Float,
                cTop: Float,
                cRight: Float,
                cBottom: Float,
            ): Boolean {
                cellBox.set(cLeft, cTop, cRight, cBottom)
                if (bmp !== builtBitmap || w != builtW || h != builtH ||
                    pl != builtPL || pt != builtPT || pr != builtPR || pb != builtPB ||
                    own != builtOwn || cell != builtCell || (cell != null && cellBox != builtCellBox)
                ) {
                    rebuild(bmp, w, h, pl, pt, pr, pb, dp, own, cell)
                }
                if (builtEmpty) return true
                if (!builtUsesShader) return false
                shaderPaint.alpha = alpha
                canvas.drawPath(drawPath, shaderPaint)
                return true
            }

            private fun rebuild(
                bmp: Bitmap,
                w: Int,
                h: Int,
                pl: Int,
                pt: Int,
                pr: Int,
                pb: Int,
                dp: Float,
                own: CssCorners?,
                cell: CssCorners?,
            ) {
                rebuildCount++
                builtBitmap = bmp
                builtW = w; builtH = h
                builtPL = pl; builtPT = pt; builtPR = pr; builtPB = pb
                builtOwn = own; builtCell = cell
                if (cell != null) builtCellBox.set(cellBox)

                val contentW = (w - pl - pr).toFloat()
                val contentH = (h - pt - pb).toFloat()
                if (contentW <= 0f || contentH <= 0f || bmp.width <= 0 || bmp.height <= 0) {
                    builtEmpty = true
                    builtUsesShader = false
                    lastDrawIntersected = false
                    return
                }
                // The picture fills its content box, as the view's FIT_XY does.
                contentBox.set(pl.toFloat(), pt.toFloat(), (w - pr).toFloat(), (h - pb).toFloat())
                paddingBox.set(pl.toFloat(), pt.toFloat(), (w - pr).toFloat(), (h - pb).toFloat())

                // CSS Backgrounds & Borders §5.3: a replaced element's content clips at the content-edge curve
                // (outer border-box radius minus adjacent padding on each side, square if either axis shrinks to 0).
                val hasOwnCurve = own != null && own.insetRadii(w.toFloat(), h.toFloat(), dp, pl.toFloat(), pt.toFloat(), pr.toFloat(), pb.toFloat(), innerRadii)
                val ownClips = hasOwnCurve && !CssCorners.contains(contentBox, paddingBox, innerRadii)
                val cellClips = cell != null && !cell.contains(contentBox, cellBox, dp)
                if (!ownClips && !cellClips) {
                    builtEmpty = false
                    builtUsesShader = false
                    lastDrawIntersected = false
                    return
                }
                if (cellClips && !RectF.intersects(contentBox, cellBox)) {
                    builtEmpty = true
                    builtUsesShader = false
                    lastDrawIntersected = false
                    return
                }

                drawPath.rewind()
                var intersected = false
                val fillsPaddingBox = contentBox == paddingBox
                if (ownClips) {
                    if (fillsPaddingBox) {
                        drawPath.addRoundRect(paddingBox, innerRadii, Path.Direction.CW)
                    } else {
                        drawPath.addRect(contentBox, Path.Direction.CW)
                        clipScratch.rewind()
                        clipScratch.addRoundRect(paddingBox, innerRadii, Path.Direction.CW)
                        drawPath.op(clipScratch, Path.Op.INTERSECT)
                        intersected = true
                    }
                    if (cellClips) {
                        cell!!.path(cellBox, dp, clipScratch)
                        drawPath.op(clipScratch, Path.Op.INTERSECT)
                        intersected = true
                    }
                } else if (contentBox.contains(cellBox)) {
                    cell!!.add(drawPath, cellBox, dp)
                } else {
                    drawPath.addRect(contentBox, Path.Direction.CW)
                    cell!!.path(cellBox, dp, clipScratch)
                    drawPath.op(clipScratch, Path.Op.INTERSECT)
                    intersected = true
                }

                if (bmp !== shaderBitmap) {
                    shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    shaderBitmap = bmp
                    shaderPaint.shader = shader
                }
                shaderMatrix.setScale(contentW / bmp.width, contentH / bmp.height)
                shaderMatrix.postTranslate(pl.toFloat(), pt.toFloat())
                shader?.setLocalMatrix(shaderMatrix)
                builtEmpty = drawPath.isEmpty
                builtUsesShader = !builtEmpty
                lastDrawIntersected = intersected
            }
        }
    }

    /**
     * Keeps button-card's `#img-cell` children inside the cell's rounded corners without `clipPath`:
     * a rotating child inside uniform corners uses the cell's stationary outline; any non-rotating child passes the
     * cell's corners into [MdiIconView] / [Entity] so multi-corner and `%` radii clip on every Android version.
     */
    class CellClip(private val dp: Float) {
        private var radius = 0f
        private val outline = object : ViewOutlineProvider() {
            override fun getOutline(view: View, out: Outline) {
                out.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }

        fun sync(
            cell: ViewGroup,
            icon: MdiIconView,
            picture: Entity,
            corners: CssCorners?,
            overflowVisible: Boolean,
            childRotates: Boolean,
            w: Int,
            h: Int,
        ) {
            if (overflowVisible || corners == null || w <= 0 || h <= 0) {
                cell.clipChildren = !overflowVisible
                cell.clipToOutline = false
                icon.setCellClip(null, 0f, 0f, 0f, 0f, dp)
                picture.setCellClip(null, 0f, 0f, 0f, 0f)
                return
            }
            cell.clipChildren = true
            val uniform = if (childRotates) corners.radii(w.toFloat(), h.toFloat(), dp).uniformRadius() else null
            if (uniform != null) {
                radius = uniform
                cell.outlineProvider = outline
                cell.clipToOutline = true
                cell.invalidateOutline()
                icon.setCellClip(null, 0f, 0f, 0f, 0f, dp)
                picture.setCellClip(null, 0f, 0f, 0f, 0f)
            } else {
                cell.clipToOutline = false
                icon.setCellClip(corners, -icon.left.toFloat(), -icon.top.toFloat(), (w - icon.left).toFloat(), (h - icon.top).toFloat(), dp)
                picture.setCellClip(corners, -picture.left.toFloat(), -picture.top.toFloat(), (w - picture.left).toFloat(), (h - picture.top).toFloat())
            }
        }
    }

    /** Put the picture between the surface fill and border. Keep the old picture until a changed URL answers. */
    class Behind(private val card: CardSurface, private val ctx: VitroCardContext, private val restyle: () -> Unit) {
        var wanted: ViewImageBackground? = null
        private var style: ViewImageBackground? = null
        private var borders: IntArray? = null
        private var bitmap: Bitmap? = null
        private var plain: Drawable? = null
        private var isOn = false
        private var shown: ViewImageBackground? = null
        private val load by lazy(LazyThreadSafetyMode.NONE) {
            SizedPicture(ctx, card) {
                val sides = card.drawnBorderSides
                style?.let { backgroundBox(it.size, card.width - sides[0] - sides[2], card.height - sides[1] - sides[3], ctx.dp, card.resources.displayLongerPx) }
            }
        }

        private fun update(next: ViewImageBackground?, sides: IntArray) {
            val borderChanged = !sides.contentEquals(borders)
            borders = sides
            val old = style
            style = next
            if (next?.image == old?.image) {
                if (shown?.image == next?.image) shown = next
                if (borderChanged || next?.size != old?.size) load.resizedBox()
            } else if (next == null) {
                load.clear()
                shown = null
                bitmap = null
            } else {
                load.load(next.image, keepCover = bitmap != null) { got ->
                    shown = style
                    bitmap = got
                    restyle()
                }
            }
        }

        fun takeOff() {
            if (isOn) card.background = plain
            isOn = false
            plain = null
        }

        fun putOn() {
            if (wanted == null && style == null) return
            // The style can change the border without changing the card's outer bounds.
            // Read it here, after applyStyleCss, even if the URL stayed the same.
            val sides = card.drawnBorderSides
            update(wanted, sides)
            val style = shown ?: return
            val bitmap = bitmap ?: return
            if (card.seamless) return
            plain = card.background
            isOn = true
            val mod = card.activeCardMod
            val theme = card.cardTheme
            val clear = mod.copy(backgroundColor = Color.TRANSPARENT, backgroundGradient = null, backgroundLayers = null)
            val insets = card.borderSurface?.insetShadows
            val bordered = if (sides.none { it > 0 }) null
                else buildCardModSurface(clear, theme, ctx.dp, cardModSurfaceOnly = false, stripRadius = card.stripRadius).background
            val radius = if (card.stripRadius) 0f else (mod.borderRadiusDp ?: theme.cardBorderRadiusDp) * ctx.dp
            // Only the color of `--ha-card-background`: the picture takes the place of a gradient in it.
            val under = CardPictureDrawable(bitmap, style, ctx.dp, mod.backgroundColor ?: theme.cardBackgroundColor, sides, radius, card.surfaceCorners)
            // An `inset` shadow is over the picture, with or without a border.
            val border = bordered ?: insets?.let { HaCardDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = radius } }
            (border as? HaCardDrawable)?.let { it.surfaceCorners = card.surfaceCorners; it.insetShadows = insets }
            card.background = if (border == null) under else LayerDrawable(arrayOf(under, border))
        }

        /** The card's border went ([CardSurface.makeBorderless]): the picture takes its place. */
        fun borderless() {
            if (isOn) restyle()
        }
    }
}
