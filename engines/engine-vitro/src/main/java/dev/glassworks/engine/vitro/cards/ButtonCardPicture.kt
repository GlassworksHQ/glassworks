/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import dev.glassworks.engine.vitro.panels.AskWhenBack
import dev.glassworks.engine.vitro.theme.ViewImageBackground
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Length
import dev.glassworks.engine.vitro.theme.ViewImageBackground.Size
import dev.glassworks.engine.vitro.ui.CardPictureDrawable
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ImageBody
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.buildCardModSurface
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

    /**
     * The picture behind [card], put between the surface's fill and its border. It's loaded at the size it's drawn at, up to
     * twice that ([VitroCardContext.loadImage] decodes a half, a quarter, …), again when the card's size asks for another
     * part (#4081), and a few times when it failed. The card's own styling never sees it: [takeOff] before, [putOn] after,
     * which [restyle] does when the picture comes.
     */
    class Behind(private val card: CardSurface, private val ctx: VitroCardContext, private val restyle: () -> Unit) {
        private var style: ViewImageBackground? = null
        private var bitmap: Bitmap? = null

        /** The long edge [bitmap] was asked for at, or the one on its way is; 0 for none. */
        private var asked = 0
        private var loading = false
        private var failures = 0

        /** Asks again once Home Assistant is back: a picture that failed may only have lacked the connection. */
        private val whenBack = AskWhenBack(ctx)

        /** The card's background without the picture, while [isOn]. */
        private var plain: Drawable? = null
        private var isOn = false

        fun want(next: ViewImageBackground?) {
            if (next?.image != style?.image) {
                bitmap = null
                asked = 0
                loading = false
                failures = 0
                whenBack.cancel()
            }
            style = next
            load()
        }

        /** Asks for the picture where the card has none at the size it draws. Called at each layout too. */
        fun load() {
            val url = style?.image ?: return
            if (card.width <= 0 || card.height <= 0 || failures > RETRIES) return
            val natural = bitmap?.let(VitroImageCache::naturalSize)
            val wanted = longEdge(natural)
            val same = if (natural == null) wanted == asked || bitmap != null
                else max(natural.first, natural.second).let { ImageBody.sampleOf(it, wanted) == ImageBody.sampleOf(it, asked.coerceAtLeast(1)) }
            if (asked != 0 && same) return
            asked = wanted
            loading = true
            val epoch = ctx.haConnectionEpoch()
            // Full color: 5 or 6 bits a channel put bands in a sky drawn this large.
            ctx.loadImage(url, card, fullColor = true, dropped = { if (loading) asked = 0 }, maxDim = wanted) { got ->
                if (style?.image != url || asked != wanted) return@loadImage
                loading = false
                if (got == null) {
                    failures++
                    asked = 0
                    if (card.isAttachedToWindow) whenBack.begin(epoch, ::again)
                    return@loadImage
                }
                whenBack.cancel()
                bitmap = got
                restyle()
                load() // Its own size is known now, and says more than the card's.
            }
        }

        /** Asks anew: the card is back on the page, or the connection is. */
        fun again() {
            failures = 0
            load()
        }

        /** The card left the page: it asks again when it's back ([again]). */
        fun away() = whenBack.cancel()

        /** Twice the long edge the picture is drawn at, px: of its own [natural] size, or as a square before that's known. */
        private fun longEdge(natural: Pair<Int, Int>?): Int {
            val most = VitroCardContext.MAX_IMAGE_DIM
            val style = style ?: return most
            if (natural == null && style.size == Size.Auto) return most
            val (w, h) = natural ?: (1 to 1)
            val box = style.place(card.width.toFloat(), card.height.toFloat(), w * ctx.dp, h * ctx.dp, ctx.dp) ?: return most
            return ceil(2 * max(w, h) * max(box[2] / w, box[3] / h)).toInt().coerceIn(1, most)
        }

        fun takeOff() {
            if (isOn) card.background = plain
            isOn = false
            plain = null
        }

        fun putOn() {
            val style = style ?: return
            val bitmap = bitmap ?: return
            if (card.seamless) return
            plain = card.background
            isOn = true
            val mod = card.activeCardMod
            val theme = card.cardTheme
            val sides = card.drawnBorderSides
            val clear = mod.copy(backgroundColor = Color.TRANSPARENT, backgroundGradient = null, backgroundLayers = null)
            val border = if (sides.none { it > 0 }) null
                else buildCardModSurface(clear, theme, ctx.dp, cardModSurfaceOnly = false, stripRadius = card.stripRadius).background
            val radius = if (card.stripRadius) 0f else (mod.borderRadiusDp ?: theme.cardBorderRadiusDp) * ctx.dp
            // Only the color of `--ha-card-background`: the picture takes the place of a gradient in it.
            val under = CardPictureDrawable(bitmap, style, ctx.dp, mod.backgroundColor ?: theme.cardBackgroundColor, sides, radius)
            card.background = if (border == null) under else LayerDrawable(arrayOf(under, border))
        }

        /** The card's border went ([CardSurface.makeBorderless]): the picture takes its place. */
        fun borderless() {
            if (isOn) restyle()
        }
    }

    private const val RETRIES = 3
}
