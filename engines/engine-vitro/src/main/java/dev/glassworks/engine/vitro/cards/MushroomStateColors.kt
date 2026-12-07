/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color

// Mushroom 5.3.0's `--default-<name>` channels (`src/utils/colors.ts`), what its `--rgb-<name>` falls back to when no
// theme sets `--mush-rgb-<name>`. The person, lock and humidifier cards read their state colors through these
// (`src/utils/theme.ts`), with [mushroomRgb] taking any `--mush-rgb-*` a theme or card_mod sets first.

/** `--default-green`: 76, 175, 80. */
internal val MUSH_GREEN = Color.rgb(76, 175, 80)

/** `--default-red`: 244, 67, 54. */
internal val MUSH_RED = Color.rgb(244, 67, 54)

/** `--default-blue`: 33, 150, 243. */
internal val MUSH_BLUE = Color.rgb(33, 150, 243)

/** `--default-orange`: 255, 152, 0. */
internal val MUSH_ORANGE = Color.rgb(255, 152, 0)

/** `--default-grey`: 158, 158, 158. */
internal val MUSH_GREY = Color.rgb(158, 158, 158)

/** `--default-purple`: 146, 107, 199. */
internal val MUSH_PURPLE = Color.rgb(146, 107, 199)

/** `--default-indigo`: 63, 81, 181 (`--rgb-state-media-player`). */
internal val MUSH_INDIGO = Color.rgb(63, 81, 181)
