/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MdiIcons
import org.json.JSONObject
import java.util.Locale

/** A config list of strings (`commands: [start_pause, stop]`), or [default] when the key is absent. */
internal fun stringList(raw: JSONObject, key: String, default: List<String> = emptyList()): List<String> {
    val arr = raw.optJSONArray(key) ?: return default
    return (0 until arr.length()).mapNotNull { i ->
        when (val v = arr.opt(i)) {
            is String -> v.ifBlank { null }
            is JSONObject -> v.text("type")?.ifBlank { null } // mushroom-chips style `{type: …}`
            else -> null
        }
    }
}

internal fun titleCase(s: String): String =
    s.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

/** [name] when the icon set knows it, else [fallback]: keeps a newer icon name from drawing nothing. */
internal fun iconOr(name: String, fallback: String): String = if (MdiIcons.has(name) || ':' in MdiIcons.keyOf(name)) name else fallback

// ---------------------------------------------------------------------------------------------------------------
// Mushroom: shared card shell
// ---------------------------------------------------------------------------------------------------------------
