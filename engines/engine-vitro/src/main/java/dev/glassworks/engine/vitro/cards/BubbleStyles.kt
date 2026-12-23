/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.CssSheet
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale
import kotlin.math.floor

/**
 * A Bubble button's or separator's own CSS (`styles`, #3545), of the selectors, properties and values `bubbleStyles` in
 * native-options.json lists: one that says anything else goes to a web card before it gets here.
 *
 * Each selector on the list names one element, so a declaration competes only with the same property elsewhere in the
 * text: `!important` first, then the later one. `background` and `background-color` are both the color, the list taking
 * no pictures. What it has to beat of Bubble's own is the reader's to say ([BubbleLook]'s `inline`), from
 * docs/research/vitro-bubble-styles.md.
 */
internal class BubbleStyles private constructor(private val won: Map<String, Map<String, CssSheet.Declaration>>) {
    fun declaration(selector: String, property: String): CssSheet.Declaration? = won[selector]?.get(property)

    fun all(selector: String): Map<String, CssSheet.Declaration> = won[selector].orEmpty()

    /** Every declaration that counts, with its property. */
    val declarations: List<Pair<String, CssSheet.Declaration>> get() = won.values.flatMap { it.entries.map { e -> e.key to e.value } }

    /** Each color read once, however many cards and themes ask: null for one that isn't read. A border's is its color. */
    private val paints = java.util.concurrent.ConcurrentHashMap<CssSheet.Declaration, Paint>()

    class Paint(val none: Boolean, val paint: CssPaint?, val width: Float = 0f)

    fun paint(property: String, d: CssSheet.Declaration): Paint = paints.getOrPut(d) {
        if (property == "border") {
            CssPaint.border(d.value).let { Paint(it != null && it.paint == null, it?.paint, it?.width ?: 0f) }
        } else {
            Paint(d.value.trim().equals("none", ignoreCase = true), CssPaint.parse(d.value))
        }
    }

    companion object {
        const val ICON = ".bubble-icon"
        const val NAME = ".bubble-name"
        const val STATE = ".bubble-state"
        const val LINE = ".bubble-line"
        const val CONTAINER = ".bubble-button-card-container"
        const val CIRCLE = ".bubble-icon-container"
        const val BACKGROUND = ".bubble-button-background"
        const val CARD = "ha-card"
        const val HOST = ":host"

        /** The card's `styles`, or null without any. A pop-up's aren't drawn here. */
        fun of(card: CardConfig): BubbleStyles? {
            if (card.raw.opt("card_type") == "pop-up") return null
            val text = card.raw.text("styles") ?: return null
            synchronized(read) { read[text] }?.let { return it }
            return parse(text)?.also { synchronized(read) { read[text] = it } }
        }

        /** The last few texts read: a dashboard often gives all its cards the same one, and each is asked for again as the theme changes. */
        private val read = object : LinkedHashMap<String, BubbleStyles>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BubbleStyles>?): Boolean = size > KEPT
        }
        private const val KEPT = 32

        fun parse(text: String): BubbleStyles? {
            val sheet = CssSheet.parse(text).sheet ?: return null
            val won = HashMap<String, HashMap<String, CssSheet.Declaration>>()
            for (rule in sheet.rules) for (selector in rule.selectors) {
                val element = won.getOrPut(selector) { HashMap() }
                for (d in rule.declarations) {
                    val property = if (d.property == "background-color") "background" else d.property
                    val before = element[property]
                    if (before == null || d.important || !before.important) element[property] = d
                }
            }
            return if (won.isEmpty()) null else BubbleStyles(won)
        }
    }
}

/**
 * [BubbleStyles] in the theme there is now: what each `var()` is, and the `--bubble-*` a card sets for everything in it.
 * A theme change builds the view again, and this with it.
 */
internal class BubbleLook private constructor(private val styles: BubbleStyles?, page: (String) -> String?) {
    /**
     * Whether the theme gives a color something Vitro doesn't read as one (a gradient, `color-mix()`): the card is a web
     * card then, never half styled.
     */
    var unreadable = false
        private set

    /** The `--bubble-*` set on the card, by name without the `--`; "" for one whose own `var()` has nothing behind it. */
    val vars: Map<String, String>

    /** Each color as this theme has it, worked out as the card is built: a state change only looks it up. */
    private val outcomes = HashMap<CssSheet.Declaration, CssPaint.Outcome>()

    init {
        // Two elements: `:host` is around `ha-card`, which inherits from it and says its own over that, `!important` or not.
        val host = computed(BubbleStyles.HOST, page)
        val fromHost = { name: String -> host[name] ?: page(name) }
        vars = host + computed(BubbleStyles.CARD, fromHost)
        val lookup = { name: String -> vars[name] ?: page(name) }
        styles?.declarations?.forEach { (property, d) ->
            if (property in PAINTS) outcomes[d] = styles.paint(property, d).let { if (it.none) CssPaint.Outcome.Unset else outcome(it.paint, lookup) }
        }
        // Bubble's own colors come from the theme too, and a gradient there isn't one Vitro draws.
        for (name in THEME_COLORS) {
            val value = page(name)?.trim().orEmpty()
            if (name !in vars && value.isNotEmpty() && outcome(CssPaint.parse(value), page) === CssPaint.Outcome.Unreadable) unreadable = true
        }
    }

    /** The custom properties [selector] declares, as its children see them. */
    private fun computed(selector: String, outside: (String) -> String?): Map<String, String> {
        val own = styles?.all(selector).orEmpty().filterKeys { it.startsWith("--") }.mapKeys { it.key.removePrefix("--") }
        if (own.isEmpty()) return emptyMap()
        // One may name another of the same element's. Two that name each other end past CssPaint's depth: unreadable.
        val inside = { name: String -> own[name]?.value ?: outside(name) }
        return own.mapValues { (name, d) ->
            if (name.endsWith("radius")) d.value.trim() else when (val o = outcome(styles?.paint(name, d)?.paint, inside)) {
                is CssPaint.Outcome.Color -> hex(o.argb)
                else -> ""
            }
        }
    }

    private fun outcome(paint: CssPaint?, from: (String) -> String?): CssPaint.Outcome =
        (paint?.resolve(from) ?: CssPaint.Outcome.Unreadable).also { if (it === CssPaint.Outcome.Unreadable) unreadable = true }

    /**
     * The declaration of [property] that's in force, or null. [inline]: Bubble sets it on the element itself, or with a
     * longer selector, so only an `!important` one is.
     */
    private fun given(selector: String, property: String, inline: Boolean): CssSheet.Declaration? =
        styles?.declaration(selector, property)?.takeIf { it.important || !inline }

    /** A color, or null when the card gives none. [unset]: what it is when the `var()` it names has nothing behind it. */
    fun paint(selector: String, property: String, unset: Int, inline: Boolean = false): Int? {
        val d = given(selector, property, inline) ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.argb ?: unset
    }

    /** A background's color: none and an unset `var()` are transparent. */
    fun background(selector: String): Int? = paint(selector, "background", unset = 0)

    /** A number, or a length in CSS px. */
    fun number(selector: String, property: String, inline: Boolean = false): Float? =
        given(selector, property, inline)?.value?.trim()?.removeSuffix("px")?.toFloatOrNull()

    /** A radius in CSS px: 50% is [ROUND]. */
    fun radius(selector: String, inline: Boolean = false): Float? =
        if (given(selector, "border-radius", inline)?.value?.trim() == "50%") ROUND else number(selector, "border-radius", inline)

    /** The container's border, or null with none: one whose color is unset isn't there at all. */
    fun border(): Border? {
        val d = given(BubbleStyles.CONTAINER, "border", inline = false) ?: return null
        val width = styles?.paint("border", d)?.width?.takeIf { it > 0f } ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.let { Border(width, it.argb) }
    }

    class Border(val width: Float, val color: Int)

    /** How a line of text is set, over Bubble's own [size], [weight] and [opacity]. */
    fun text(selector: String, size: Float, weight: Int, opacity: Float, color: Int): TextLook {
        val px = (number(selector, "font-size") ?: size).coerceAtLeast(0.01f)
        val spacing = given(selector, "letter-spacing", false)?.value?.trim().orEmpty()
        return TextLook(
            size = px,
            weight = when (val w = given(selector, "font-weight", false)?.value?.trim()) {
                null -> weight
                "normal" -> 400
                "bold" -> 700
                else -> w.toIntOrNull() ?: weight
            },
            opacity = number(selector, "opacity") ?: opacity,
            color = paint(selector, "color", unset = color) ?: color,
            spacingEm = when {
                spacing.endsWith("em") -> spacing.removeSuffix("em").toFloatOrNull() ?: 0f
                spacing.endsWith("px") && px > 0f -> (spacing.removeSuffix("px").toFloatOrNull() ?: 0f) / px
                else -> 0f
            },
            transform = given(selector, "text-transform", false)?.value?.trim(),
        )
    }

    class TextLook(val size: Float, val weight: Int, val opacity: Float, val color: Int, val spacingEm: Float, private val transform: String?) {
        /** CSS's `text-transform`, by the page's language ([Locale]) as a browser's is. */
        fun show(text: String, language: Locale): String = when (transform) {
            "uppercase" -> text.uppercase(language)
            "lowercase" -> text.lowercase(language)
            "capitalize" -> capitalize(text, language)
            else -> text
        }

        /** The first letter after each space, past any punctuation, as GeckoView's line breaker marks them: "front-door" has one. */
        private fun capitalize(text: String, language: Locale): String {
            val out = StringBuilder(text.length)
            var next = true
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                val letter = String(Character.toChars(c))
                val space = Character.isWhitespace(c) || c == '\u00a0'.code
                val takes = next && (Character.isLetterOrDigit(c) || Character.getType(c).toByte() in SYMBOLS)
                out.append(if (takes) letter.replaceFirstChar { it.titlecase(language) } else letter)
                next = space || next && !takes
                i += letter.length
            }
            return out.toString()
        }
    }

    companion object {
        /** A corner of 50%. */
        const val ROUND = Float.POSITIVE_INFINITY

        private val SYMBOLS = setOf(Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL)

        private val PAINTS = setOf("color", "background", "border")

        /** The colors a Bubble button or separator takes from the theme by a name of Bubble's own. */
        private val THEME_COLORS = listOf(
            "bubble-main-background-color", "bubble-button-main-background-color", "bubble-secondary-background-color",
            "bubble-icon-background-color", "bubble-button-icon-background-color", "bubble-line-background-color",
            "bubble-accent-color", "bubble-button-accent-color", "bubble-icon-color", "bubble-light-color",
            "bubble-light-white-color", "bubble-sub-button-background-color",
        )

        fun of(ctx: VitroCardContext, card: CardConfig): BubbleLook = of(BubbleStyles.of(card), ctx.theme, ctx.cardVars)

        /** [outer]: what the cards around it set ([VitroCardContext.cardVars]). */
        fun of(styles: BubbleStyles?, theme: ResolvedTheme, outer: Map<String, String> = emptyMap()): BubbleLook {
            val root = HaRootVars.of(theme.dark)
            return BubbleLook(styles) { name ->
                when (name) {
                    // Bubble writes this one on the page (`createBubbleDefaultColor`).
                    "bubble-default-color" -> hex(BubbleColors.defaultColor(theme))
                    // And this one on the card, from the entity's state: not a color to know here.
                    "bubble-button-background-color" -> "?"
                    else -> outer[name] ?: theme.themeDeclared[name] ?: root[name]
                }
            }
        }

        private fun hex(argb: Int): String = String.format(Locale.ROOT, "#%08x", (argb shl 8) or (argb ushr 24))
    }
}

/**
 * Paints [content] as `.bubble-container` with these colors and [corner]s (px), and gives the view to show: itself, or a
 * box around it with the [border], which is over the background and leaves the content the room inside it.
 */
internal fun bubbleBox(content: FrameLayout, corner: Float, fill: Int, border: BubbleLook.Border?, dp: Float): FrameLayout {
    fun shape(radius: Float, color: Int) = GradientDrawable().apply { cornerRadius = radius; setColor(color) }
    if (border == null) {
        content.background = shape(corner, fill)
        content.clipToOutline = true
        return content
    }
    // As a browser rounds a border: down to whole device px, and never away.
    val width = floor(border.width * dp).toInt().coerceAtLeast(1)
    val line = shape(corner, 0).apply { setStroke(width, border.color) }
    content.background = shape((corner - width).coerceAtLeast(0f), 0)
    content.clipToOutline = true
    return FrameLayout(content.context).apply {
        background = LayerDrawable(arrayOf(shape(corner, fill), line))
        setPadding(width, width, width, width)
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
}
