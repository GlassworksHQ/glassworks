/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a card_mod selector can find in a Mushroom 5 card (#4011). card-mod puts its sheet in the card's own shadow root,
 * so a selector that needs a tag or a class that isn't there ([VitroSupport.MUSHROOM_CARD_PARTS]) matches nothing in Home
 * Assistant either. Most of those were written for Mushroom 4, whose template card had `mushroom-shape-icon`.
 */
internal object MushroomParts {
    const val TITLE_CARD = "custom:mushroom-title-card"

    /** The tags and classes in the shadow root of a card of [type], or null for a card Vitro has no list of. */
    private fun of(type: String): Set<String>? = when {
        type == "custom:mushroom-template-card" -> VitroSupport.MUSHROOM_TEMPLATE_PARTS
        type == TITLE_CARD -> VitroSupport.MUSHROOM_TITLE_PARTS
        type == "custom:mushroom-chips-card" || type == "custom:mushroom-empty-card" || type !in VitroSupport.HACS_CARD_TYPES -> null
        type.startsWith("custom:mushroom-") -> VitroSupport.MUSHROOM_CARD_PARTS
        else -> null
    }

    /** Whether a card of [type] is Mushroom's own card with its content in it: not a title, chips or an empty space. */
    fun isCard(type: String): Boolean = type != TITLE_CARD && of(type) != null

    private val BRACKETS = Regex("""\[[^\]]*\]""")
    private val GROUP = Regex("""\([^()]*\)""")
    private val NAME = Regex("""(::?|[.#])?([a-zA-Z_][\w-]*)""")

    /** Whether no element of a card of [type] can match [selector]. [own] are classes the dashboard gives the card itself. */
    fun findsNothing(type: String, selector: String, own: Set<String>): Boolean {
        val parts = of(type) ?: return false
        if ('\\' in selector || "__vitro_tpl__" in selector) return false
        // What's in parentheses (`:not(.x)`, `:is(.x, .y)`) says nothing on its own.
        var s = selector.replace(BRACKETS, "")
        while (GROUP.containsMatchIn(s)) s = s.replace(GROUP, "")
        return NAME.findAll(s).any { m ->
            val name = m.groupValues[2]
            when (m.groupValues[1]) {
                "" -> name.lowercase(java.util.Locale.ROOT) !in parts
                "." -> ".$name" !in parts && name !in own && !name.startsWith("type-")
                "#" -> "#$name" !in parts
                else -> false
            }
        }
    }

    /** The same for the first step of a card_mod path (`mushroom-shape-icon$`), which decides whether the rest is reached. */
    fun pathFindsNothing(type: String, path: String): Boolean {
        val first = path.split('$', ' ').firstOrNull { it.isNotBlank() } ?: return false
        return first != "." && findsNothing(type, first, emptySet())
    }

    fun note(key: String, what: String): String = "card_mod `$key` $what has no effect in Mushroom 5"

    /** The classes of [cardMod]'s own `class:`. */
    fun ownClasses(cardMod: JSONObject?): Set<String> = when (val c = cardMod?.opt("class")) {
        is String -> c.split(' ').toSet()
        is JSONArray -> (0 until c.length()).mapNotNull { c.opt(it) as? String }.toSet()
        else -> emptySet()
    }
}
