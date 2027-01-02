/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaText

/** HA's string for [key] in the user's language, with [english] (same `{arg}` syntax) until HA's strings are in. */
internal fun haUi(key: String, english: String, vararg args: Pair<String, Any?>): String =
    dev.glassworks.engine.vitro.data.HaText.ui(key, *args).ifEmpty {
        if (args.isEmpty()) english else dev.glassworks.engine.vitro.data.HaText.format(english, args.toMap())
    }

/** `ui.card.media_player.volume` (2026.12+), falling back to HA's localized `ui.components.siren.volume` on 2026.11. */
internal fun mediaVolumeLabel(): String =
    HaText.ui("ui.card.media_player.volume").ifEmpty { HaText.ui("ui.components.siren.volume") }

/** `ui.components.todo.item.completed` (2026.12+), falling back to HA's localized `todo-list.checked_items` on 2026.11. */
internal fun todoCompletedLabel(): String =
    HaText.ui("ui.components.todo.item.completed").ifEmpty { HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items") }
