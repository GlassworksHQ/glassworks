/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

internal const val BUTTON_CARD = "custom:button-card"

/** `ha-card.button-card-main { font-size: 1.2rem }` (`styles.ts:116`). */
internal const val BUTTON_CARD_SIZE = 1.2f * CssLength.HA_ROOT_FONT_PX

/**
 * Custom cards that give their texts sizes in `px` or `rem`, which no text size of Home Assistant's changes: Bubble Card
 * 3.4.3 (`base-card/styles.css`), clock-weather-card (`styles.ts`), mini-graph-card (`buildConfig.js`) and Mushroom 5.3.0
 * (`utils/theme.ts`), and [BUTTON_CARD]. Not Mushroom's template card: its texts are an `ha-tile-info`, its features Home Assistant's
 * (`template-card.ts`).
 */
internal val OWN_SIZES = setOf("custom:bubble-card", "custom:clock-weather-card", "custom:mini-graph-card") + listOf(
    "alarm-control-panel", "chips", "climate", "cover", "entity", "fan", "humidifier", "light", "lock", "media-player",
    "number", "person", "select", "title", "update", "vacuum",
).map { "custom:mushroom-" + it + "-card" }
