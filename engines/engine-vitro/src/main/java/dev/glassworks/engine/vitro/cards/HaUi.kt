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
