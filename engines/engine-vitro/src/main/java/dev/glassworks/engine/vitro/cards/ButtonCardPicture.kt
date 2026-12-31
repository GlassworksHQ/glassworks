/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Length
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Size
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardPictureDrawable
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.borderSurface
import dev.glassworks.engine.vitro.ui.buildCardModSurface
import dev.glassworks.engine.vitro.ui.displayLongerPx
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

    /** button-card's img#icon. Its own aspect sets the height, even if the bitmap was sampled. */
    class Entity(ctx: VitroCardContext) : PhotoView(ctx.context) {
        var aspect = 1f
            private set
        /** Intrinsic width in CSS px (0 until a bitmap is set), for CSS Flexbox §4.5 `min-width: auto`. */
        var naturalWidthCss = 0f
            private set
        private var url: String? = null
        private val load by lazy(LazyThreadSafetyMode.NONE) {
            SizedPicture(ctx, this) {
                box(width - paddingLeft - paddingRight, 0, false, resources.displayLongerPx)
            }
        }

        override fun setImageDrawable(drawable: Drawable?) {
            super.setImageDrawable(drawable)
            val bmp = (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (bmp != null && !bmp.isRecycled) {
                val (w, h) = VitroImageCache.naturalSize(bmp) ?: (bmp.width to bmp.height)
                naturalWidthCss = w.toFloat()
                aspect = h.toFloat() / w.coerceAtLeast(1)
            } else {
                naturalWidthCss = 0f
                aspect = 1f
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            // Padding can change in a state style without changing the bounds.
            if (!changed && url != null) load.resizedBox()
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
