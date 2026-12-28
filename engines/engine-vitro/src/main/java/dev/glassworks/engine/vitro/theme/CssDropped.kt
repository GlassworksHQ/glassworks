/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

import java.util.Locale

/** A browser drops a declaration it can't read before the cascade: what came before it stays. */
internal object CssDropped {
    private val COLOR_KEYWORDS = setOf("inherit", "unset", "initial", "revert", "revert-layer", "currentcolor")

    /** Whether [name]'s [value], without its `!important`, takes part in the cascade. */
    fun keeps(name: String, value: String): Boolean = when (name) {
        "border-radius" -> CssRadiusReader.validDeclaration(value.trim())
        "box-shadow" -> CssShadow.kind(value) != CssShadow.Kind.INVALID
        "color" -> value.trim().let { v ->
            v.isNotEmpty() && ("(" in v || "{{" in v || "{%" in v || v.lowercase(Locale.ROOT) in COLOR_KEYWORDS || CssColors.parse(v) != null)
        }
        else -> true
    }

    /** True when a winning `color` declaration that parsed to no color inherits from the parent (`inherit`/`unset`/`currentcolor` or invalid `var()`). */
    fun textColorInherits(raw: String, css: String): Boolean =
        raw.equals("inherit", true) || raw.equals("unset", true) || raw.equals("currentcolor", true) ||
            (CssVarCalls.contains(raw) && "{{" !in css && "{%" !in css)
}
