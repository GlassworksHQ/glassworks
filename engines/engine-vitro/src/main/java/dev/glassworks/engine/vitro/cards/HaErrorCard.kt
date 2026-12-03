/* SPDX-License-Identifier: MIT
 *
 * Home Assistant's error card for Vitro's native views. This is Glassworks' own code, not a port: it was split out of
 * the MIT-licensed file that ports weather-card and swipe-card (now LegacyWeatherCard.kt and SwipeCard.kt) and keeps
 * that licence. The licence text is in LICENSES/MIT.txt. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * HA's `hui-error-card` for a card config HA's own card rejects in `setConfig`: [ErrorCardView], keeping the message
 * HA logs (it shows it only in the editor's preview). An administrator sees "Configuration error", anyone else the icon.
 */
class HaErrorCardView(ctx: VitroCardContext, message: String) : ErrorCardView(ctx, null, message)

internal object ErrorCardSpec : CardSpec(
    type = "error",
    // Vitro never builds it: an island or HA's frontend draws it, and Vitro sizes it.
    build = null,
    masonry = MasonrySize.Static { 1 },
    // hui-error-card: `min_columns: 6, min_rows: 1`.
    gridMinimums = { HaGridSize(6, 1) },
    // hui-error-card's getGridOptions: 6 columns, 1 row.
    gridDefaults = { HaGridSize(6, 1) },
)

internal object SectionCardSpec : CardSpec(
    type = "section",
    build = { HaErrorCardView(ctx, SmallCardConfigs.SECTION_CARD_ERROR) },
    masonry = MasonrySize.Static { 1 },
    // hui-error-card (a `section` card, a config HA rejects): 6 columns, 1 row.
    gridDefaults = { HaGridSize(6, 1) },
)
