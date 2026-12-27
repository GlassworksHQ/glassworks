/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.BubbleMenu
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.CssSheet
import dev.glassworks.engine.vitro.theme.CssSheet.Companion.cssTrim
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale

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

    /** Each color read once, however many cards and themes ask: null for one that isn't read. A border's is its color. */
    private val paints = java.util.concurrent.ConcurrentHashMap<CssSheet.Declaration, Paint>()

    class Paint(val none: Boolean, val paint: CssPaint?, val width: Float = 0f)

    fun paint(property: String, d: CssSheet.Declaration): Paint = paints.getOrPut(d) {
        if (property == "border") {
            CssPaint.border(d.value).let { Paint(it != null && it.paint == null, it?.paint, it?.width ?: 0f) }
        } else {
            Paint(d.value.lowercase(Locale.ROOT) == "none", CssPaint.parse(d.value))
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
internal class BubbleLook private constructor(private val styles: BubbleStyles?, uses: BubbleUses?, page: (String) -> String?) {
    /**
     * Whether a color in these styles, of a part the card has ([BubbleUses]), names a variable that holds something Vitro
     * doesn't read as one (a gradient, `oklch()`): the card is a web card then, never half styled. A card without
     * `styles` never is: it takes the theme's colors as [BubbleColors] always has.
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
        val fromHost = { name: String -> if (name in host) host[name]?.ifEmpty { null } else page(name) }
        vars = host + computed(BubbleStyles.CARD, fromHost)
        val lookup = { name: String -> if (name in vars) vars[name]?.ifEmpty { null } else page(name) }
        for ((selector, property) in BubbleUses.COLORS) {
            if (uses?.has(selector) == false) continue
            val d = given(selector, property, inline = uses?.inline(selector, property) == true) ?: continue
            val o = styles?.paint(property, d)?.let { if (it.none) CssPaint.Outcome.Unset else outcome(it.paint, lookup) } ?: continue
            outcomes[d] = o
            if (o === CssPaint.Outcome.Unreadable) unreadable = true
        }
        // One of Bubble's variables set to such a value, where the card draws with it: the first name given, as in
        // Bubble's `var(--a, var(--b, …))`.
        if (NO_COLOR in vars.values) {
            if (uses == null || uses.names { given(it, "background", inline = false) != null }.any { names -> vars[names.firstOrNull { lookup(it) != null }] == NO_COLOR }) unreadable = true
        }
    }

    /** The custom properties [selector] declares, as its children see them. */
    private fun computed(selector: String, outside: (String) -> String?): Map<String, String> {
        val own = styles?.all(selector).orEmpty().filterKeys { it.startsWith("--") }.mapKeys { it.key.removePrefix("--") }
        if (own.isEmpty()) return emptyMap()
        // One may name another of the same element's. Two that name each other end past CssPaint's depth: unreadable.
        val inside = { name: String -> own[name]?.value ?: outside(name) }
        return own.mapValues { (name, d) ->
            if (LENGTHS.any(name::endsWith)) d.value else when (val o = outcome(styles?.paint(name, d)?.paint, inside)) {
                is CssPaint.Outcome.Color -> hex(o.argb)
                CssPaint.Outcome.Unset -> ""
                CssPaint.Outcome.Unreadable -> NO_COLOR
            }
        }
    }

    private fun outcome(paint: CssPaint?, from: (String) -> String?): CssPaint.Outcome =
        paint?.resolve(from) ?: CssPaint.Outcome.Unreadable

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
        given(selector, property, inline)?.value?.removeSuffix("px")?.toFloatOrNull()

    /** A radius in CSS px: 50% is [ROUND]. */
    fun radius(selector: String, inline: Boolean = false): Float? =
        if (given(selector, "border-radius", inline)?.value == "50%") ROUND else number(selector, "border-radius", inline)

    /** The container's border, or null with none: one whose color is unset isn't there at all. [theme]: the theme's, where the card says nothing. */
    fun border(theme: Border? = null): Border? {
        val d = given(BubbleStyles.CONTAINER, "border", inline = false) ?: return theme
        val width = styles?.paint("border", d)?.width?.takeIf { it > 0f } ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.let { Border(width, it.argb) }
    }

    class Border(val width: Float, val color: Int)

    /** How a line of text is set, over Bubble's own [size], [weight] and [opacity]. */
    fun text(selector: String, size: Float, weight: Int, opacity: Float, color: Int): TextLook {
        val px = (number(selector, "font-size") ?: size).coerceAtLeast(0.01f)
        val spacing = given(selector, "letter-spacing", false)?.value.orEmpty()
        return TextLook(
            size = px,
            weight = when (val w = given(selector, "font-weight", false)?.value) {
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
            transform = given(selector, "text-transform", false)?.value,
        )
    }

    class TextLook(val size: Float, val weight: Int, val opacity: Float, val color: Int, val spacingEm: Float, private val transform: String?) {
        /** CSS's `text-transform`, by the page's [language] as a browser's is: asked for only by a line that has one. */
        fun show(text: String, language: () -> Locale): String = when (transform) {
            "uppercase" -> text.uppercase(language())
            "lowercase" -> text.lowercase(language())
            "capitalize" -> capitalize(text, language())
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

        /** How the names of the variables that hold a length end. */
        private val LENGTHS = listOf("radius", "width")

        /** A value no color is read from, for one that isn't known or isn't read. */
        private const val NO_COLOR = "?"

        fun of(ctx: VitroCardContext, card: CardConfig): BubbleLook = of(card, ctx.theme, ctx.cardVars)

        /** [outer]: what the cards around it, and its own card-mod, set ([VitroCardContext.cardVars]). */
        /** [entity]: the card's, or one that stands for what auto-entities will give it. */
        fun of(card: CardConfig, theme: ResolvedTheme, outer: Map<String, String> = emptyMap(), entity: String? = card.entity): BubbleLook =
            BubbleStyles.of(card)?.let { of(it, theme, outer, BubbleUses(card.raw, entity)) } ?: NONE

        /** [uses]: the parts of the card it's for, or null for all there are. */
        fun of(styles: BubbleStyles?, theme: ResolvedTheme, outer: Map<String, String> = emptyMap(), uses: BubbleUses? = null): BubbleLook {
            val vars = if (outer.isEmpty()) Page(theme) else CssVariables(Page(theme), outer)
            return BubbleLook(styles, uses, vars::get)
        }

        /** A card without `styles`. */
        private val NONE = BubbleLook(null, null) { null }

        /**
         * The variables of Home Assistant's page: the theme's and its own, which name the theme's. Each is worked out there,
         * so none sees what a card sets, on itself or for the ones in it.
         */
        private class Page(private val theme: ResolvedTheme) : AbstractMap<String, String>() {
            private val root = HaRootVars.of(theme.dark)
            override val entries: Set<Map.Entry<String, String>> get() = emptySet()
            override fun get(key: String): String? = when (key) {
                // Bubble writes this one on the page (`createBubbleDefaultColor`).
                "bubble-default-color" -> hex(BubbleColors.defaultColor(theme))
                // And this one on the card, from the entity's state: not a color to know here.
                "bubble-button-background-color" -> NO_COLOR
                // The theme's own are in `vars` worked out, and missing there when they're invalid: a `var()` then takes its fallback.
                else -> if (key in theme.themeDeclared) theme.vars[key] else root[key]?.let {
                    when {
                        !CssVarCalls.contains(it) -> it
                        ThemeResolver.needsMissing(it) { name -> this[name] != null } -> null
                        else -> ThemeResolver.resolveValue(it, this, 0)
                    }
                }
            }
        }

        private fun hex(argb: Int): String = String.format(Locale.ROOT, "#%08x", (argb shl 8) or (argb ushr 24))
    }
}

/**
 * Which parts a Bubble button or separator has, now or in another state of its entity: a color for another part, or for one
 * its options hide, says nothing about it.
 */
internal class BubbleUses(private val raw: org.json.JSONObject, private val entity: String?) {
    private val separator = raw.text("card_type") == "separator"
    private val media = raw.text("card_type") == "media-player"
    private val button = raw.text("button_type") ?: if (entity != null) "switch" else "name"

    private val icon = if (separator) raw.text("icon") != null else raw.optBoolean("show_icon", true)

    fun has(selector: String): Boolean = when (selector) {
        BubbleStyles.ICON -> icon
        BubbleStyles.NAME -> if (separator) raw.text("name") != null else raw.optBoolean("show_name", true)
        BubbleStyles.LINE -> separator
        BubbleStyles.CONTAINER, BubbleStyles.BACKGROUND -> !separator && !media
        BubbleStyles.CIRCLE -> !separator && icon
        BubbleStyles.STATE -> !separator && !BubbleStateLine.content(raw, button, entity).isNullOrEmpty()
        else -> !separator
    }

    /** Bubble sets this one on the element itself, so the card's counts only with `!important`. */
    fun inline(selector: String, property: String): Boolean = selector == BubbleStyles.ICON && property == "color" && !separator

    /** Bubble's names for each color it draws, first choice first. [given]: whether the `styles` give a part its own background. */
    fun names(given: (String) -> Boolean): List<List<String>> = buildList {
        if (separator) {
            if (!given(BubbleStyles.LINE)) add(listOf("bubble-line-background-color"))
        } else {
            val type = "bubble-" + if (media) "media-player" else "button"
            if (media || !given(BubbleStyles.CONTAINER)) add(listOf(type + "-main-background-color", "bubble-main-background-color"))
            if (icon && !given(BubbleStyles.CIRCLE)) add(listOf(type + "-icon-background-color") + CIRCLE)
            // Its volume slider lies on the same color.
            if (media) add(CIRCLE)
        }
        val subs = raw.opt("sub_button").let { it is org.json.JSONArray && it.length() > 0 || it is org.json.JSONObject }
        val menus = subs && BubbleSubButtons.of(raw)?.all.orEmpty().any { BubbleMenu.isMenu(it.raw, it.raw.text("entity") ?: entity) }
        val own = !separator && entity != null && (media || button != "name")
        if (subs) add(listOf("bubble-sub-button-background-color") + CIRCLE)
        if (menus) {
            add(listOf("bubble-select-arrow-background-color") + CIRCLE)
            add(listOf("bubble-select-list-background-color", "bubble-select-main-background-color", "bubble-main-background-color"))
            add(listOf("bubble-select-list-item-accent-color", "bubble-list-item-accent-color") + ACCENT)
        }
        if (own && button != "state" && !media) add(listOf("bubble-button-accent-color") + ACCENT)
        if (own && (icon || media || button != "state") || subs) { add(listOf("bubble-icon-color")); add(ACCENT); add(listOf("bubble-light-color", "bubble-light-white-color")) }
    }

    companion object {
        /** The declarations that hold a color. */
        val COLORS = listOf(BubbleStyles.ICON, BubbleStyles.NAME, BubbleStyles.STATE).map { it to "color" } +
            listOf(BubbleStyles.LINE, BubbleStyles.CONTAINER, BubbleStyles.CIRCLE, BubbleStyles.BACKGROUND).map { it to "background" } + (BubbleStyles.CONTAINER to "border")
        private val CIRCLE = listOf("bubble-icon-background-color", "bubble-secondary-background-color")
        private val ACCENT = listOf("bubble-accent-color")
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
    val width = border.widthPx(dp)
    content.background = shape((corner - width).coerceAtLeast(0f), 0)
    content.clipToOutline = true
    return FrameLayout(content.context).apply {
        background = border.over(shape(corner, fill), dp) { cornerRadius = corner }
        setPadding(width, width, width, width)
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
}
