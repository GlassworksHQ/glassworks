/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.cards.CssSelector

/** Where a `position: fixed` or `absolute` card sits: which of its placements the overlay draws ([CardCompat]). */
internal object PinnedPlacement {
    private val TRANSLATE = Regex("""^(translate[xy]?)\((.*)\)$""")

    private val CENTER_OR_ZERO = setOf("-50%", "0", "0px", "0%")

    /**
     * Which axes a pinned card's transform centers (`x` to `y`), or null for a transform the overlay can't apply:
     * every function is a translate whose arguments are `-50%` or `0`, with at most one `-50%` shift per axis
     * (`translate(-50%, 12px)` would drop the 12px, `translateX(-50%) translateX(-50%)` is a whole width).
     */
    fun centeredAxes(value: String): Pair<Boolean, Boolean>? {
        if (value == "none") return false to false
        var x = 0
        var y = 0
        for (fn in CssSelector.splitTopLevel(value, ' ').filter { it.isNotBlank() }) {
            val m = TRANSLATE.matchEntire(fn) ?: return null
            val args = CssSelector.splitTopLevel(m.groupValues[2], ',').map { it.trim() }
            val maxArgs = if (m.groupValues[1] == "translate") 2 else 1
            if (args.size !in 1..maxArgs || args.any { it !in CENTER_OR_ZERO }) return null
            when (m.groupValues[1]) {
                "translate" -> { if (args[0] == "-50%") x++; if (args.getOrNull(1) == "-50%") y++ }
                "translatex" -> if (args[0] == "-50%") x++
                "translatey" -> if (args[0] == "-50%") y++
            }
        }
        return if (x > 1 || y > 1) null else (x == 1) to (y == 1)
    }

    /**
     * Why the overlay can't place a pinned card the way HA does, or null when it can. The overlay draws exactly:
     * at most one horizontal inset (two only with a `width`, where `left` wins as in CSS) and one vertical inset,
     * and the centering idiom, `left: 50%` / `top: 50%` with a `-50%` translate on that axis and no opposite inset.
     * `auto`, `unset` and `initial` count as no inset. Each value's form is checked on its own declaration.
     */
    fun problem(placement: Map<String, String>): String? {
        fun inset(name: String) = placement[name]?.takeUnless { it in UNSET }
        val left = inset("left")
        val right = inset("right")
        val top = inset("top")
        val bottom = inset("bottom")
        val width = placement["width"]?.takeUnless { it in UNSET }
        val (cx, cy) = placement["transform"]?.let(::centeredAxes) ?: (false to false)
        return when {
            cx && (left != "50%" || right != null) || cy && (top != "50%" || bottom != null) ->
                "isn't drawn natively (only centering a pinned card at `left: 50%` / `top: 50%`)"
            left != null && right != null && width == null ->
                "`left` and `right` without a `width` stretch it between them, which the overlay doesn't draw"
            top != null && bottom != null -> "`top` and `bottom` stretch it between them, which the overlay doesn't draw"
            else -> null
        }
    }

    val UNSET = setOf("auto", "unset", "initial")
}
