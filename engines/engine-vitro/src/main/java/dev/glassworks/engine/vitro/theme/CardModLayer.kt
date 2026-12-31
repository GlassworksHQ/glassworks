/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/**
 * The layer a theme's `card-mod-card` lays over a card's own background and under its content: `ha-card::before` with a `content`, a
 * `background`, `position: absolute` and `z-index: -1`, as large as the card. Cyberpunk 2077 colors `ha-card` red for the edge that
 * shows round such a layer, in dark red, and writes its texts in the same red: with one rule and not the other nothing can be read.
 * Hardly any theme has one, so anything out of the ordinary about it is no such layer, and not worked out.
 */
internal object CardModLayer {
    /** How much of the card may show at each edge, px: the edge itself isn't drawn. */
    private const val EDGE = 4f

    /** Its `background` as written, or null when [sheet] has no such layer. [vars]: the theme's, for what `ha-card` has of its own. */
    fun background(sheet: String, vars: Map<String, String>): String? {
        if ("before" !in sheet || "z-index" !in sheet) return null
        val card = HashMap<String, String>()
        val layer = HashMap<String, String>()
        var odd = false
        val by = HashSet<String>()
        fun read(css: String) {
            ThemeResolver.forEachRule(css) { selector, all, start, end ->
                val head = selector.trim()
                val body = all.substring(start, end)
                if (head.startsWith("@supports", ignoreCase = true)) return@forEachRule if (CardModClasses.supported(head)) read(body) else Unit
                if (head.startsWith("@")) { if (LAYER_IN.containsMatchIn(body)) odd = true; return@forEachRule }
                for (one in ThemeResolver.selectorList(head).map { it.trim() }) {
                    val before = BEFORE.find(one)
                    if (before == null) { if (CardModClasses.everyCard(one)) cascade(body, card) } else {
                        val of = one.substring(0, before.range.first)
                        // With a space before it, it's the one of something in the card.
                        if (of.trimEnd() == of && CardModClasses.everyCard(of)) { cascade(body, layer); by += one.lowercase(Locale.ROOT).replace("::", ":"); if ('{' in body) odd = true }
                    }
                }
            }
        }
        read(ThemeResolver.stripCssComments(sheet))
        // Which of two rules with different selectors holds isn't worked out.
        if (odd || by.size > 1 || ODD in layer || layer.keys.any { it in UNUSUAL || it.startsWith("margin") }) return null
        if (layer["background-image"].let { it != null && it != "none" }) return null
        // A color after a gradient lies under it.
        val background = (layer["background"]?.takeIf { IMAGE.containsMatchIn(it) } ?: layer["background-color"] ?: layer["background"])?.takeUnless { it in GLOBAL } ?: return null
        val content = layer["content"] ?: return null
        if (content == "none" || content == "normal" || content in GLOBAL || layer["position"] != "absolute" || (layer["z-index"]?.toIntOrNull() ?: 0) >= 0) return null
        return background.takeIf { plain(layer) && covers(layer) && stacks(card, vars) }
    }

    /** Adds [body]'s declarations: the last one wins, or the last `!important` one. */
    private fun cascade(body: String, into: MutableMap<String, String>) {
        for (d in ThemeResolver.splitDeclarations(body)) {
            val name = d.substringBefore(':', "").trim().lowercase(Locale.ROOT)
            val raw = d.substringAfter(':').trim().lowercase(Locale.ROOT)
            val value = raw.replace(IMPORTANT, "").trim()
            if (name.isEmpty() || value.isEmpty()) continue
            val important = IMPORTANT.containsMatchIn(raw)
            if (!important && "!$name" in into) continue
            // `inset: 0 !important` and then `left: 9px`: which of the two holds isn't worked out.
            if (!important && FAMILIES.any { f -> name in f && f.any { "!$it" in into } }) into[ODD] = ""
            if (important) into["!$name"] = ""
            into[name] = value
            // The shorthand sets the color and the image too.
            if (name == "background") { into.remove("background-color"); into.remove("background-image") }
            if (name == "inset") {
                val v = value.split(' ').filter { it.isNotEmpty() }
                for ((i, side) in SIDES.withIndex()) into[side] = v.getOrNull(i) ?: v.getOrNull(i - 2) ?: v[0]
            }
        }
    }

    /** Whether its color shows as written: nothing hides, fades, moves or blends the layer. */
    private fun plain(layer: Map<String, String>): Boolean =
        PLAIN.all { (name, none) -> layer[name].let { it == null || it == none } } && layer["display"] != "none" &&
            // Of the shapes only a polygon, whose notches are small in the one theme that has any.
            layer["clip-path"].let { it == null || it == "none" || it.startsWith("polygon(") } && layer["opacity"].let { it == null || it == "100%" || (it.toFloatOrNull() ?: 0f) >= 1f }

    private fun covers(layer: Map<String, String>): Boolean {
        fun near(side: String) = layer[side]?.let { if (it == "0") 0f else PX.matchEntire(it)?.groupValues?.get(1)?.toFloatOrNull() }?.takeIf { it in 0f..EDGE }
        /** What [size] leaves of the card, px, or null for one that isn't the card's. */
        fun less(size: String) = layer[size]?.let { if (it == "100%") 0f else LESS.matchEntire(it)?.groupValues?.get(1)?.toFloatOrNull() }
        fun along(from: String, to: String, size: String): Boolean {
            val at = near(from)
            val end = near(to)
            // Between two sides a size of its own still counts: `inset: 0; width: 3px` is a strip.
            if (at != null && end != null && layer[size].let { it == null || it == "auto" }) return true
            // The other edge: `left: 0; width: calc(100% - 8px)` leaves 8 px there.
            return less(size)?.let { it - (at ?: end ?: return false) in -EDGE..EDGE } == true
        }
        return along("left", "right", "width") && along("top", "bottom", "height")
    }

    /**
     * Whether `ha-card` is a stacking context, so that `z-index: -1` stays over its background. Of its own it isn't one:
     * `position: relative` without a `z-index` (frontend 20261125.5's ha-card.ts). Without one the layer goes behind the card.
     */
    private fun stacks(card: Map<String, String>, vars: Map<String, String>): Boolean {
        fun set(name: String, none: String = "none") = card[name].let { it != null && it != none && it !in GLOBAL }
        val filter = card["backdrop-filter"] ?: vars["ha-card-backdrop-filter"]?.trim() ?: "none"
        return filter != "none" && filter !in GLOBAL || card["isolation"] == "isolate" || set("clip-path") || set("transform") || set("filter") || set("perspective") ||
            set("mix-blend-mode", "normal") || card["z-index"]?.toIntOrNull() != null || card["opacity"]?.toFloatOrNull()?.let { it < 1f } == true
    }

    private val BEFORE = Regex("""::?before$""", RegexOption.IGNORE_CASE)
    private val IMPORTANT = Regex("""\s*!\s*important\s*$""")
    private val PX = Regex("""([\d.]+)px""")
    private val LESS = Regex("""calc\(\s*100%\s*-\s*([\d.]+)px\s*\)""")
    /** What each of these leaves on a card is what it has of its own: none. */
    private val GLOBAL = setOf("unset", "initial", "revert", "revert-layer", "inherit")

    /** What makes the layer another size, moves it or hides some of it, as any margin does. */
    private val UNUSUAL = setOf(
        "max-width", "max-height", "inline-size", "block-size", "scale", "rotate", "translate", "clip", "mask", "mask-image", "-webkit-mask", "-webkit-mask-image",
    )
    private val FAMILIES = listOf(setOf("background", "background-color", "background-image"), setOf("inset", "top", "right", "bottom", "left"))
    private const val ODD = "!"
    private val IMAGE = Regex("""gradient\(|url\(|image""")
    private val LAYER_IN = Regex(""":before\b""", RegexOption.IGNORE_CASE)
    private val PLAIN = mapOf("visibility" to "visible", "transform" to "none", "filter" to "none", "mix-blend-mode" to "normal")
    private val SIDES = listOf("top", "right", "bottom", "left")
}
