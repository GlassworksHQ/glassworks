/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import org.json.JSONObject

private const val FAN_PRESET_MODE_BIT = 8

private val FAN_PRESET_MODES_FEATURE = ModeSelectFeature(
    domain = "fan",
    attribute = "preset_mode",
    modes = "preset_modes",
    bit = FAN_PRESET_MODE_BIT,
    slotIcon = "mdi:tune-variant",
)

/**
 * HA's `hui-fan-preset-modes-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12):
 * `HuiModeSelectCardFeatureBase` with `style: "dropdown"` (default) or `"icons"` and optional
 * `preset_modes` filter, calling `fan.set_preset_mode`.
 */
internal fun TileCardView.buildFanPresetModesFeature(cfg: JSONObject?, entityId: String): View =
    featureHost.buildModeSelectFeature(FAN_PRESET_MODES_FEATURE, cfg, entityId)
