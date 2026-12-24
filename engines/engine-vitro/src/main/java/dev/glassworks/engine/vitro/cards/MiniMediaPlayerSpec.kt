/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject

/** mini-media-player's getCardSize (main.ts:432-434): 1 collapsed, else 2. */
internal object MiniMediaPlayerCardSpec : CardSpec(
    type = "custom:mini-media-player",
    build = { MiniMediaPlayerCardView(ctx, card) },
    masonry = MasonrySize.Static { if (MmpConfig(raw).collapse) 1 else 2 },
    // config.ts:4-16 validate: the entity, from the media_player domain.
    configError = {
        when {
            raw.opt("entity") == null || raw.opt("entity") == JSONObject.NULL -> "You need to specify the required entity option."
            (raw.opt("entity") as? String)?.substringBefore('.') != "media_player" -> "Specify an entity from within the media_player domain."
            else -> null
        }
    },
    // A slider whose range runs backwards (`min_volume` above `max_volume`) isn't one Vitro draws.
    optionCheck = {
        MmpConfig(raw).let { c -> if (c.minVolume > c.maxVolume) reasons += "mini-media-player `min_volume` above `max_volume`" }
        // mediaControls.js:36-38 and model.ts:357-361: a quoted `jump_amount` is added to the position as text ("30" +
        // "5" seeks to 305), which Vitro doesn't do.
        if (raw.opt("jump_amount") is String) reasons += "mini-media-player `jump_amount` given as text"
    },
)
