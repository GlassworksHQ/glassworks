/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.BubbleMenu
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssPaint
import dev.glassworks.engine.vitro.theme.CssSheet
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Locale

/**
 * A Bubble card's own CSS (`styles`, #3545), of the selectors, properties and values `bubbleStyles` and
 * `bubblePopUpStyles` in native-options.json list: one that says anything else goes to a web card (or HA's frontend for
 * a pop-up) before it gets here.
 *
 * Each selector on the list has one class (all confined to two on a pop-up by Bubble's `confineCssToPopupChrome`), so
 * declarations that hit the same element (`.bubble-container` and `.bubble-button-card-container`, or `.bubble-sub-button`
 * and `.bubble-sub-button-N`) compete by `!important` first, then the later declaration's [Entry.order]. `background` and
 * `background-color` are both the color, the list taking no pictures. What it has to beat of Bubble's own is the reader's
 * to say ([BubbleLook]'s `inline`), from docs/research/vitro-bubble-styles.md.
 */
internal class BubbleStyles private constructor(private val won: Map<String, Map<String, Entry>>) {
    // A selector list shares declarations, but each selector has its own entry and resolves its own variables.
    class Entry(val declaration: CssSheet.Declaration, val order: Int) {
        val value get() = declaration.value
    }

    val selectors: Set<String> get() = won.keys

    fun entry(selector: String, property: String): Entry? = won[selector]?.get(property)

    /** The winning declaration of [property] across [selectors] on the same element: `!important` first, then later order. */
    fun entry(selectors: Array<out String>, property: String): Entry? {
        var best: Entry? = null
        for (selector in selectors) {
            val cur = won[selector]?.get(property) ?: continue
            if (best == null || (cur.declaration.important && !best.declaration.important) ||
                (cur.declaration.important == best.declaration.important && cur.order > best.order)
            ) {
                best = cur
            }
        }
        return best
    }

    fun all(selector: String): Map<String, CssSheet.Declaration> = won[selector]?.mapValues { it.value.declaration }.orEmpty()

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
        const val BUBBLE_CONTAINER = ".bubble-container"
        const val CIRCLE = ".bubble-icon-container"
        const val BACKGROUND = ".bubble-button-background"
        const val RANGE_FILL = ".bubble-range-fill"
        const val SUB_BUTTON = ".bubble-sub-button"
        const val SUB_ICON = ".bubble-sub-button-icon"
        const val POP_UP = ".bubble-pop-up"
        const val POP_UP_BACKGROUND = ".bubble-pop-up-background"
        const val POP_UP_CONTAINER = ".bubble-pop-up-container"
        const val CLOSE_BUTTON = ".bubble-close-button"
        const val CLOSE_ICON = ".bubble-close-icon"
        const val BACKDROP = ".bubble-backdrop"
        const val CARD = "ha-card"
        const val HOST = ":host"

        val BUTTON_CONTAINERS = arrayOf(CONTAINER, BUBBLE_CONTAINER)
        val PLAIN_CONTAINER = arrayOf(BUBBLE_CONTAINER)
        val POP_UP_SELECTORS = setOf(POP_UP, POP_UP_BACKGROUND, POP_UP_CONTAINER, CLOSE_BUTTON, CLOSE_ICON, BACKDROP)

        fun subButton(index: Int): String = "$SUB_BUTTON-$index"

        fun subButtonIndex(selector: String): Int? =
            if (SUB_BUTTON_INDEX.matches(selector)) selector.substring(SUB_BUTTON.length + 1).toIntOrNull() else null

        private val SUB_BUTTON_INDEX = Regex("""\.bubble-sub-button-[1-9][0-9]{0,3}""")

        /** The card's `styles`, or null without any. */
        fun of(card: CardConfig): BubbleStyles? {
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
            val won = HashMap<String, HashMap<String, Entry>>()
            var seq = 0
            for (rule in sheet.rules) for (selector in rule.selectors) {
                val element = won.getOrPut(selector) { HashMap() }
                for (d in rule.declarations) {
                    val order = seq++
                    val property = if (d.property == "background-color") "background" else d.property
                    val before = element[property]
                    if (before == null || d.important || !before.declaration.important) element[property] = Entry(d, order)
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
internal class BubbleLook private constructor(private val styles: BubbleStyles?, uses: BubbleUses?, pageMap: Map<String, String>) {
    private val page: (String) -> String? = pageMap::get
    /**
     * Whether a color in these styles, of a part the card has ([BubbleUses]), names a variable that holds something Vitro
     * doesn't read as one (a gradient, `oklch()`): the card is a web card (or pop-up opens in HA's frontend), never half
     * styled. A card without `styles` never is: it takes the theme's colors as [BubbleColors] always has.
     */
    var unreadable = false
        private set

    /** The `--bubble-*` set on the card (`:host` + `ha-card`, or `:host` + `.bubble-pop-up`), by name without the `--`; "" for unset. */
    val vars: Map<String, String>

    /** Pop-up only: `--bubble-*` in force on `.bubble-pop-up-background` (inherits from [vars], plus its own declarations). */
    val popUpBgVars: Map<String, String>

    /** A radius inherited from the shell can use its outline. One set on the background belongs to it alone. */
    val hasBackgroundRadius = styles?.entry(BubbleStyles.POP_UP_BACKGROUND, "--bubble-pop-up-border-radius") != null ||
        styles?.entry(BubbleStyles.POP_UP_BACKGROUND, "--bubble-border-radius") != null

    /** Pop-up only: `--bubble-*` in force on `.bubble-pop-up-container` (inherits from [vars], plus its own declarations). */
    val popUpContainerVars: Map<String, String>

    /** Pop-up only: `--bubble-*` in force on `.bubble-backdrop` (separate shadow root: inherits from `:host`, not `.bubble-pop-up`). */
    val backdropVars: Map<String, String>

    /** Each color as this theme has it, worked out as the card is built: a state change only looks it up. */
    private val outcomes = HashMap<BubbleStyles.Entry, CssPaint.Outcome>()

    private val isPopUp: Boolean = uses?.popUp ?: (
        styles?.selectors?.any { it in BubbleStyles.POP_UP_SELECTORS } == true ||
            styles?.all(BubbleStyles.HOST)?.keys?.any { it.startsWith("--bubble-pop-up-") || it == "--bubble-backdrop-background-color" } == true
        )

    init {
        val host = computed(BubbleStyles.HOST, page)
        val fromHost = { name: String -> if (name in host) host[name]?.ifEmpty { null } else page(name) }
        if (isPopUp) {
            // `create.js:356` sets `--bubble-pop-up-background-color` inline on `.bubble-pop-up`, so `:host` never
            // overrides it and `.bubble-pop-up` only beats it with `!important`.
            val shellVars = computed(BubbleStyles.POP_UP, fromHost, inline = POP_UP_INLINE_VARS)
            vars = (host - POP_UP_BG_VAR) + shellVars
            val fromPopUp = { name: String ->
                when {
                    name in vars -> vars[name]?.ifEmpty { null }
                    // Inline on `.bubble-pop-up` from `bg_color`/`bg_opacity` unless overridden above.
                    name == POP_UP_BG_VAR -> NO_COLOR
                    else -> page(name)
                }
            }
            popUpBgVars = vars + computed(BubbleStyles.POP_UP_BACKGROUND, fromPopUp)
            popUpContainerVars = vars + computed(BubbleStyles.POP_UP_CONTAINER, fromPopUp)
            backdropVars = host + computed(BubbleStyles.BACKDROP, fromHost)
        } else {
            // Two elements: `:host` is around `ha-card`, which inherits from it and says its own over that, `!important` or not.
            vars = host + computed(BubbleStyles.CARD, fromHost)
            popUpBgVars = emptyMap()
            popUpContainerVars = emptyMap()
            backdropVars = emptyMap()
        }

        val defaultLookup = lookupFor(vars, page, popUpDynamic = isPopUp)
        val bgLookup = if (isPopUp) lookupFor(popUpBgVars, page, popUpDynamic = true) else defaultLookup
        val containerLookup = if (isPopUp) lookupFor(popUpContainerVars, page, popUpDynamic = true) else defaultLookup
        val backdropLookup = if (isPopUp) lookupFor(backdropVars, page, popUpDynamic = false) else defaultLookup

        fun resolve(d: BubbleStyles.Entry?, property: String, lookup: (String) -> String?) {
            if (d == null) return
            val o = styles?.paint(property, d.declaration)?.let { if (it.none) CssPaint.Outcome.Unset else outcome(it.paint, lookup) } ?: return
            outcomes[d] = o
            if (o === CssPaint.Outcome.Unreadable) unreadable = true
        }

        if (styles != null) {
            if (uses == null) {
                for (selector in styles.selectors) {
                    if (selector == BubbleStyles.HOST || selector == BubbleStyles.CARD) continue
                    val lookup = when (selector) {
                        BubbleStyles.POP_UP_BACKGROUND -> bgLookup
                        BubbleStyles.POP_UP_CONTAINER -> containerLookup
                        BubbleStyles.BACKDROP -> backdropLookup
                        else -> defaultLookup
                    }
                    for (property in COLOR_PROPERTIES) resolve(given(selector, property, inline = false), property, lookup)
                }
            } else {
                // Container: button / pop-up header carries both `.bubble-button-card-container` and `.bubble-container`;
                // media-player and separator carry `.bubble-container` alone.
                if (uses.has(BubbleStyles.BUBBLE_CONTAINER)) {
                    val selectors = uses.containerSelectors
                    resolve(given(selectors, "color", inline = false), "color", defaultLookup)
                    resolve(given(selectors, "background", inline = false), "background", defaultLookup)
                    resolve(given(selectors, "border", inline = false), "border", defaultLookup)
                }
                // Sub-buttons: evaluate winning generic + indexed rule for each real sub-button on the card.
                if (uses.subIndices.isNotEmpty() && (!uses.popUp || uses.hasHeader)) {
                    for (idx in uses.subIndices) {
                        val sels = arrayOf(BubbleStyles.SUB_BUTTON, BubbleStyles.subButton(idx))
                        for (property in COLOR_PROPERTIES) resolve(given(sels, property, inline = false), property, defaultLookup)
                    }
                }
                // All other single-selector parts.
                for ((selector, property) in SINGLE_COLORS) {
                    if (!uses.has(selector)) continue
                    val lookup = when (selector) {
                        BubbleStyles.POP_UP_BACKGROUND -> bgLookup
                        BubbleStyles.POP_UP_CONTAINER -> containerLookup
                        BubbleStyles.BACKDROP -> backdropLookup
                        else -> defaultLookup
                    }
                    resolve(given(selector, property, inline = uses.inline(selector, property)), property, lookup)
                }
            }
        }

        // One of Bubble's variables set to an unreadable value, where the card draws with it: the first name given, as
        // in Bubble's `var(--a, var(--b, …))`.
        fun checkNames(map: Map<String, String>, lookup: (String) -> String?, chains: List<List<String>>) {
            if (NO_COLOR !in map.values) return
            if (chains.any { names -> map[names.firstOrNull { lookup(it) != null }] == NO_COLOR }) unreadable = true
        }
        if (uses == null) {
            checkNames(vars, defaultLookup, vars.keys.map(::listOf))
            checkNames(popUpBgVars, bgLookup, popUpBgVars.keys.map(::listOf))
            checkNames(backdropVars, backdropLookup, backdropVars.keys.map(::listOf))
        } else {
            val givenBg: (String) -> Boolean = { sel ->
                when (sel) {
                    BubbleStyles.CONTAINER -> given(uses.containerSelectors, "background", inline = false) != null
                    BubbleStyles.SUB_BUTTON -> given(BubbleStyles.SUB_BUTTON, "background", inline = false) != null ||
                        (uses.subIndices.isNotEmpty() && uses.subIndices.all { given(BubbleStyles.subButton(it), "background", inline = false) != null })
                    else -> given(sel, "background", inline = false) != null
                }
            }
            checkNames(vars, defaultLookup, uses.names(givenBg))
            if (isPopUp) {
                if (!givenBg(BubbleStyles.POP_UP_BACKGROUND)) {
                    checkNames(popUpBgVars, bgLookup, listOf(listOf("bubble-pop-up-main-background-color", POP_UP_BG_VAR)))
                }
                if (uses.has(BubbleStyles.BACKDROP) && !givenBg(BubbleStyles.BACKDROP)) {
                    checkNames(backdropVars, backdropLookup, listOf(listOf("bubble-backdrop-background-color")))
                }
            }
        }
    }

    private fun lookupFor(map: Map<String, String>, page: (String) -> String?, popUpDynamic: Boolean): (String) -> String? = { name ->
        when {
            name in map -> map[name]?.ifEmpty { null }
            popUpDynamic && name == POP_UP_BG_VAR -> NO_COLOR
            else -> page(name)
        }
    }

    /** The custom properties [selector] declares, as its children see them. [inline]: names set inline on [selector], which need `!important`. */
    private fun computed(selector: String, outside: (String) -> String?, inline: Set<String> = emptySet()): Map<String, String> {
        val own = styles?.all(selector).orEmpty()
            .filter { (k, d) -> k.startsWith("--") && (d.important || k.removePrefix("--") !in inline) }
            .mapKeys { it.key.removePrefix("--") }
        if (own.isEmpty()) return emptyMap()
        // One may name another of the same element's. Two that name each other end past CssPaint's depth: unreadable.
        // Inline values shadow inherited ones, including through an alias on this element. A local
        // !important declaration survives the filter above and wins before the dynamic value.
        val inside = { name: String -> own[name]?.value ?: if (name in inline) NO_COLOR else outside(name) }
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
    private fun given(selector: String, property: String, inline: Boolean): BubbleStyles.Entry? =
        styles?.entry(selector, property)?.takeIf { it.declaration.important || !inline }

    private fun given(selectors: Array<out String>, property: String, inline: Boolean): BubbleStyles.Entry? =
        styles?.entry(selectors, property)?.takeIf { it.declaration.important || !inline }

    /** A color, or null when the card gives none. [unset]: what it is when the `var()` it names has nothing behind it. */
    fun paint(selector: String, property: String, unset: Int, inline: Boolean = false): Int? {
        val d = given(selector, property, inline) ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.argb ?: unset
    }

    fun paint(selectors: Array<out String>, property: String, unset: Int, inline: Boolean = false): Int? {
        val d = given(selectors, property, inline) ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.argb ?: unset
    }

    /** A background's color: none and an unset `var()` are transparent. */
    fun background(selector: String, inline: Boolean = false): Int? = paint(selector, "background", unset = 0, inline = inline)

    fun background(selectors: Array<out String>, inline: Boolean = false): Int? = paint(selectors, "background", unset = 0, inline = inline)

    /** A number, or a length in CSS px. */
    fun number(selector: String, property: String, inline: Boolean = false): Float? =
        given(selector, property, inline)?.value?.removeSuffix("px")?.toFloatOrNull()

    fun number(selectors: Array<out String>, property: String, inline: Boolean = false): Float? =
        given(selectors, property, inline)?.value?.removeSuffix("px")?.toFloatOrNull()

    // Without a size from its ancestors, an explicit inherit resets both icon classes to ha-icon's default.
    fun subIconSize(): Float? {
        val size = given(BubbleStyles.SUB_ICON, "--mdc-icon-size", inline = false)?.value ?: return null
        return if (size == "inherit") 24f else size.removeSuffix("px").toFloatOrNull()
    }

    /** A radius in CSS px: 50% is [ROUND]. */
    fun radius(selector: String, inline: Boolean = false): Float? =
        if (given(selector, "border-radius", inline)?.value == "50%") ROUND else number(selector, "border-radius", inline)

    fun radius(selectors: Array<out String>, inline: Boolean = false): Float? =
        if (given(selectors, "border-radius", inline)?.value == "50%") ROUND else number(selectors, "border-radius", inline)

    /** Whether `box-shadow: none` is declared on any of [selectors]. */
    fun clearsShadow(selectors: Array<out String>): Boolean =
        given(selectors, "box-shadow", inline = false)?.value == "none"

    /** The container's border, or null with none: one whose color is unset isn't there at all. [theme]: the theme's, where the card says nothing. */
    fun border(theme: Border? = null): Border? = border(BubbleStyles.BUTTON_CONTAINERS, theme)

    fun border(selector: String, theme: Border? = null): Border? = border(arrayOf(selector), theme)

    fun border(selectors: Array<out String>, theme: Border? = null): Border? {
        val d = given(selectors, "border", inline = false) ?: return theme
        val width = styles?.paint("border", d.declaration)?.width?.takeIf { it > 0f } ?: return null
        return (outcomes[d] as? CssPaint.Outcome.Color)?.let { Border(width, it.argb) }
    }

    /** Raw `--*` custom properties declared on [selector], respecting [inline] `!important` requirements. */
    private fun rawVars(selector: String, inline: Set<String> = emptySet()): Map<String, String> {
        val all = styles?.all(selector) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, d) in all) {
            if (!k.startsWith("--")) continue
            val name = k.removePrefix("--")
            if (d.important || name !in inline) out[name] = d.value
        }
        return out
    }

    /** Computes the CSS custom properties inherited by descendants of `.bubble-pop-up-container`. */
    private fun computePopUpInherited(pageMap: Map<String, String>, surface: String): Map<String, String> {
        val hostRaw = rawVars(BubbleStyles.HOST)
        val shellRaw = mapOf(POP_UP_BG_VAR to surface) + rawVars(BubbleStyles.POP_UP, POP_UP_INLINE_VARS)
        val containerRaw = rawVars(BubbleStyles.POP_UP_CONTAINER)
        val h = CssVariables.cascade(pageMap, hostRaw)
        val afterHost = if (h.isEmpty()) pageMap else CssVariables(pageMap, h)
        val s = CssVariables.cascade(afterHost, shellRaw)
        val hShell = (h - POP_UP_BG_VAR) + s
        val afterShell = if (hShell.isEmpty()) pageMap else CssVariables(pageMap, hShell)
        val c = CssVariables.cascade(afterShell, containerRaw)
        return hShell + c
    }

    /**
     * Custom properties in force on `.bubble-pop-up-container` for cards inside a pop-up (both native cards and web
     * islands, and `ThemedBubbles`): the pop-up's own `--bubble-*` declarations plus the stack/grid gap variables Bubble
     * derives from `--bubble-pop-up-gap` (`cards/pop-up/styles.css:11-14`).
     */
    fun popUpContentVars(card: CardConfig, page: ResolvedTheme, theme: ResolvedTheme, outer: Map<String, String> = emptyMap()): Map<String, String> {
        val pageMap = if (outer.isEmpty()) Page(theme) else CssVariables(Page(theme), outer)
        val popUpInherited = computePopUpInherited(pageMap, BubblePopUpColors(page, card.raw).surfaceCss)
        val gap = popUpInherited["bubble-pop-up-gap"]?.takeUnless { it.equals("initial", true) }
            ?: outer["bubble-pop-up-gap"]?.takeUnless { it.equals("initial", true) }
            ?: theme.vars["bubble-pop-up-gap"]?.trim()?.ifEmpty { null }
            ?: "${BubblePopUpShape.CONTENT_GAP.toInt()}px"
        val derived = mapOf(
            "grid-gap" to gap,
            "vertical-stack-card-gap" to gap,
            "horizontal-stack-card-gap" to gap,
            "stack-card-gap" to gap,
        )
        return popUpInherited + derived
    }

    /** Pop-up content gap from `styles`, CSS px, or null when unset. [old]: legacy vertical-stack format also reads `.bubble-pop-up-container { gap }`. */
    fun popUpGap(old: Boolean): Float? {
        if (old) number(BubbleStyles.POP_UP_CONTAINER, "gap")?.let { return it }
        return popUpContainerVars["bubble-pop-up-gap"]?.removeSuffix("px")?.trim()?.toFloatOrNull()
    }

    class Border(val width: Float, val color: Int)

    /** How a line of text is set, over Bubble's own [size], [weight] and [opacity]. */
    fun text(selector: String, size: Float, weight: Int, opacity: Float, color: Int): TextLook =
        text(arrayOf(selector), size, weight, opacity, color)

    fun text(selectors: Array<out String>, size: Float, weight: Int, opacity: Float, color: Int, readOpacity: Boolean = true): TextLook {
        val px = (number(selectors, "font-size") ?: size).coerceAtLeast(0.01f)
        val spacing = given(selectors, "letter-spacing", false)?.value.orEmpty()
        return TextLook(
            size = px,
            weight = when (val w = given(selectors, "font-weight", false)?.value) {
                null -> weight
                "normal" -> 400
                "bold" -> 700
                else -> w.toIntOrNull() ?: weight
            },
            opacity = if (readOpacity) (number(selectors, "opacity") ?: opacity) else opacity,
            color = paint(selectors, "color", unset = color) ?: color,
            spacingEm = when {
                spacing.endsWith("em") -> spacing.removeSuffix("em").toFloatOrNull() ?: 0f
                spacing.endsWith("px") && px > 0f -> (spacing.removeSuffix("px").toFloatOrNull() ?: 0f) / px
                else -> 0f
            },
            transform = given(selectors, "text-transform", false)?.value,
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
        private val LENGTHS = listOf("radius", "width", "gap")

        /** A value no color is read from, for one that isn't known or isn't read. */
        private const val NO_COLOR = "?"
        private const val POP_UP_BG_VAR = "bubble-pop-up-background-color"
        private val POP_UP_INLINE_VARS = setOf(POP_UP_BG_VAR)

        private val COLOR_PROPERTIES = listOf("color", "background", "border")
        private val SINGLE_COLORS = listOf(
            BubbleStyles.CARD to "background",
            BubbleStyles.ICON to "color",
            BubbleStyles.SUB_ICON to "color",
            BubbleStyles.NAME to "color",
            BubbleStyles.STATE to "color",
            BubbleStyles.LINE to "background",
            BubbleStyles.CIRCLE to "background",
            BubbleStyles.BACKGROUND to "background",
            BubbleStyles.BACKGROUND to "border",
            BubbleStyles.RANGE_FILL to "background",
            BubbleStyles.POP_UP to "background",
            BubbleStyles.POP_UP to "border",
            BubbleStyles.POP_UP_BACKGROUND to "background",
            BubbleStyles.POP_UP_BACKGROUND to "border",
            BubbleStyles.POP_UP_CONTAINER to "background",
            BubbleStyles.CLOSE_BUTTON to "background",
            BubbleStyles.CLOSE_BUTTON to "border",
            BubbleStyles.CLOSE_ICON to "color",
            BubbleStyles.BACKDROP to "background",
        )

        fun of(ctx: VitroCardContext, card: CardConfig): BubbleLook = of(card, ctx.theme, ctx.cardVars)

        /** [outer]: what the cards around it, and its own card-mod, set ([VitroCardContext.cardVars]). */
        /** [entity]: the card's, or one that stands for what auto-entities will give it. */
        fun of(card: CardConfig, theme: ResolvedTheme, outer: Map<String, String> = emptyMap(), entity: String? = card.entity): BubbleLook =
            BubbleStyles.of(card)?.let { of(it, theme, outer, BubbleUses(card.raw, entity)) } ?: NONE

        /** [uses]: the parts of the card it's for, or null for all there are. */
        fun of(styles: BubbleStyles?, theme: ResolvedTheme, outer: Map<String, String> = emptyMap(), uses: BubbleUses? = null): BubbleLook {
            val vars = if (outer.isEmpty()) Page(theme) else CssVariables(Page(theme), outer)
            return BubbleLook(styles, uses, vars)
        }

        /** A card without `styles`. */
        internal val NONE = BubbleLook(null, null, emptyMap())

        /**
         * The variables of Home Assistant's page: the theme's and its own, which name the theme's. Each is worked out there,
         * so none sees what a card sets, on itself or for the ones in it.
         */
        private class Page(private val theme: ResolvedTheme) : AbstractMap<String, String>() {
            private val root = HaRootVars.of(theme.dark)
            override val entries: Set<Map.Entry<String, String>> get() = emptySet()
            override fun containsKey(key: String): Boolean = get(key) != null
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

/** A separator can acquire its icon and friendly name when the entity first reports a state. */
internal class BubbleSeparatorTitle(raw: org.json.JSONObject, entity: String?) {
    val name = raw.text("name").orEmpty()
    val useFriendlyName = name.isEmpty() && entity != null && raw.text("button_type") != "name"
    val hasName = name.isNotEmpty() || useFriendlyName
    val hasIcon = entity != null || raw.text("icon") != null
}

/**
 * Which parts a Bubble card has, now or in another state of its entity: a color for another part, or for one its options
 * hide, says nothing about it.
 */
internal class BubbleUses(private val raw: org.json.JSONObject, private val entity: String?) {
    private val standalone = raw.text("card_type") == "sub-buttons"
    private val separatorTitle = if (raw.text("card_type") == "separator") BubbleSeparatorTitle(raw, entity) else null
    private val separator = separatorTitle != null
    private val media = raw.text("card_type") == "media-player"
    val popUp = raw.text("card_type") == "pop-up"
    private val button = raw.text("button_type") ?: if (entity != null) "switch" else "name"
    private val subsObj = BubbleSubButtons.of(raw)
    // Inline sliders replace their host with .bubble-sub-button-slider-N, keeping its position in the count.
    private val hasSubSlider = subsObj?.all.orEmpty().any { it.slider }
    private val hasOpenSlider = subsObj?.all.orEmpty().any { it.slider && !it.inlineSlider }
    val subIndices: Set<Int> = subsObj?.all.orEmpty().filterNot { it.inlineSlider }.mapTo(LinkedHashSet()) { it.index }

    private val showsHeader = raw.optBoolean("show_header", true)
    /** `_hasHeaderContent` (cards/pop-up/create.js): a pop-up builds its header button only when something shows in it. */
    val hasHeader = !popUp || (showsHeader && (listOf("entity", "name", "icon").any { raw.text(it) != null } || subsObj != null))
    private val showsClose = popUp && showsHeader && raw.optBoolean("show_close_button", true)
    private val hasBackdrop = popUp && !raw.optBoolean("hide_backdrop", false)

    private val icon = separatorTitle?.hasIcon ?: (!standalone && hasHeader && raw.optBoolean("show_icon", true))
    private val isColorSlider = !separator && !media && !popUp && button == "slider" && entity?.startsWith("light.") == true &&
        raw.text("light_slider_type") in COLOR_SLIDERS

    /** Container selectors that hit this card's main block. */
    val containerSelectors: Array<String> = if (separator || media || standalone) BubbleStyles.PLAIN_CONTAINER else BubbleStyles.BUTTON_CONTAINERS

    fun has(selector: String): Boolean = when (selector) {
        BubbleStyles.ICON -> icon
        BubbleStyles.NAME -> separatorTitle?.hasName ?: (!standalone && hasHeader && raw.optBoolean("show_name", true))
        BubbleStyles.LINE -> separator
        BubbleStyles.CONTAINER -> !standalone && !separator && !media && hasHeader
        BubbleStyles.BUBBLE_CONTAINER -> hasHeader && !hidesBubbleFrame(raw)
        BubbleStyles.BACKGROUND -> !standalone && !separator && !media && hasHeader
        BubbleStyles.CIRCLE -> !separator && icon
        BubbleStyles.STATE -> !standalone && !separator && hasHeader && !BubbleStateLine.content(raw, button, entity).isNullOrEmpty()
        BubbleStyles.RANGE_FILL -> hasSubSlider && hasHeader || media || (!standalone && !separator && hasHeader && button == "slider" && entity != null && !isColorSlider)
        BubbleStyles.SUB_BUTTON -> hasHeader && subIndices.isNotEmpty()
        // types/slider/index.js moves the same icon into the inline slider's info wrapper.
        BubbleStyles.SUB_ICON -> hasHeader && (subIndices.isNotEmpty() || subsObj?.all.orEmpty().any {
            it.inlineSlider && it.raw.optBoolean("show_button_info") && it.raw.optBoolean("show_icon", true)
        })
        BubbleStyles.POP_UP, BubbleStyles.POP_UP_BACKGROUND, BubbleStyles.POP_UP_CONTAINER -> popUp
        BubbleStyles.CLOSE_BUTTON, BubbleStyles.CLOSE_ICON -> showsClose
        BubbleStyles.BACKDROP -> hasBackdrop
        else -> BubbleStyles.subButtonIndex(selector)?.let { hasHeader && it in subIndices } ?: (!separator && !popUp)
    }

    /** Bubble sets this one on the element itself, so the card's counts only with `!important`. */
    fun inline(selector: String, property: String): Boolean =
        (selector == BubbleStyles.ICON && property == "color" && !separator) ||
            (selector == BubbleStyles.CARD && property == "background")

    /** Bubble's names for each color it draws, first choice first. [given]: whether the `styles` give a part its own background. */
    fun names(given: (String) -> Boolean): List<List<String>> = buildList {
        if (separator) {
            if (!given(BubbleStyles.LINE)) add(listOf("bubble-line-background-color"))
        } else {
            if (showsClose && !given(BubbleStyles.CLOSE_BUTTON)) {
                add(listOf("bubble-pop-up-main-background-color", "bubble-secondary-background-color"))
            }
            if (hasHeader) {
                val type = when {
                    media -> "bubble-media-player"
                    standalone -> "bubble-sub-buttons"
                    else -> "bubble-button"
                }
                if (has(BubbleStyles.BUBBLE_CONTAINER) && !given(BubbleStyles.CONTAINER)) add(
                    if (popUp) listOf("bubble-pop-up-main-background-color", "bubble-secondary-background-color", "background-color")
                    else listOf(type + "-main-background-color", "bubble-main-background-color"),
                )
                if (icon && !given(BubbleStyles.CIRCLE)) add(listOf(type + "-icon-background-color") + CIRCLE)
                // Its volume slider lies on the same color.
                if (media) add(CIRCLE)
            }
        }
        if (hasHeader && hasSubSlider) add(listOf("bubble-sub-slider-background-color") + CIRCLE)
        if (hasHeader && hasOpenSlider) add(listOf("bubble-media-player-button-background-color"))
        val subs = hasHeader && subIndices.isNotEmpty()
        val menus = subs && subsObj?.all.orEmpty().any { BubbleMenu.isMenu(it.raw, it.raw.text("entity") ?: entity) }
        val own = !standalone && !separator && hasHeader && entity != null && (media || button != "name")
        if (subs && !given(BubbleStyles.SUB_BUTTON)) add(listOf("bubble-sub-button-background-color") + CIRCLE)
        if (subs) {
            add(listOf("bubble-sub-button-light-text-color"))
            add(listOf("bubble-sub-button-dark-text-color"))
        }
        if (menus) {
            add(listOf("bubble-select-arrow-background-color") + CIRCLE)
            add(listOf("bubble-select-list-background-color", "bubble-select-main-background-color", "bubble-main-background-color"))
            add(listOf("bubble-select-list-item-accent-color", "bubble-list-item-accent-color") + ACCENT)
        }
        if (own && button != "state" && !media) add(listOf("bubble-button-accent-color") + ACCENT)
        if (own && (icon || media || button != "state") || subs || hasHeader && hasSubSlider) {
            add(listOf("bubble-icon-color")); add(ACCENT); add(listOf("bubble-light-color", "bubble-light-white-color"))
        }
    }

    companion object {
        private val CIRCLE = listOf("bubble-icon-background-color", "bubble-secondary-background-color")
        private val ACCENT = listOf("bubble-accent-color")
        private val COLOR_SLIDERS = setOf("hue", "saturation", "white_temp")
    }
}

/**
 * Paints [content] as `.bubble-container` with these colors and [corner]s (px), and gives the view to show: itself, or a
 * box around it with the [border], which is over the background and leaves the content the room inside it.
 */
internal fun bubbleBox(content: FrameLayout, corner: Float, fill: Int, border: BubbleLook.Border?, dp: Float): FrameLayout {
    val corners = BubbleCorners(corner)
    if (border == null) {
        content.background = corners.fill(fill)
        content.clipToOutline = true
        return content
    }
    val width = border.widthPx(dp)
    content.background = BubbleCorners((corner - width).coerceAtLeast(0f)).fill(0)
    content.clipToOutline = true
    return FrameLayout(content.context).apply {
        background = corners.background(fill, border, dp)
        setPadding(width, width, width, width)
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
}
