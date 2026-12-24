/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import org.json.JSONObject

/** `LightEntityFeature.EFFECT`. */
private const val LIGHT_EFFECT_BIT = 4

/**
 * HA's `hui-light-effect-card-feature`: a dropdown of the light's `effect_list`, or of the `effects` it's given, for a light
 * that has effects. A pick turns the light on with that effect.
 */
internal fun TileCardView.buildLightEffectFeature(cfg: JSONObject?, entityId: String): View =
    buildMediaPlayerDropdownFeature(
        entityId = entityId,
        bit = LIGHT_EFFECT_BIT,
        requireNonEmptyModes = true,
        attribute = "effect",
        modesAttribute = "effect_list",
        // An empty `effects` is none at all, so every effect shows.
        configured = cfg?.optJSONArray("effects")?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }?.takeIf { cfg.getJSONArray("effects").length() > 0 },
        service = "turn_on",
        labelKey = null,
        domain = "light",
        slotIcon = "mdi:creation",
    )
