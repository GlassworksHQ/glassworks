/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/** A browser drops a declaration it can't read before the cascade: what came before it stays. Known for these two properties. */
internal object CssDropped {
    /** Whether [name]'s [value], without its `!important`, takes part in the cascade. */
    fun keeps(name: String, value: String): Boolean = when (name) {
        "border-radius" -> CssRadiusReader.validDeclaration(value.trim())
        "box-shadow" -> CssShadow.kind(value) != CssShadow.Kind.INVALID
        else -> true
    }
}
