/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.HaText

private val COVER_POSITION_FAVORITE_SPEC = NumericFavoriteSpec(
    domain = "cover",
    supportsPosition = { it.supports(CoverFeatures.SET_POSITION) },
    registryDomainKey = "cover",
    registryOptionKey = "favorite_positions",
    stateAttribute = "current_position",
    defaultPositions = listOf(0.0, 25.0, 75.0, 100.0),
    service = "set_cover_position",
    serviceDataKey = "position",
    setPositionLabel = { HaText.ui("ui.dialogs.more_info_control.cover.favorite_position.set", "value" to it) },
    featureLabel = { HaText.ui("ui.panel.lovelace.editor.features.types.cover-position-favorite.label") },
)

/** HA's `hui-cover-position-favorite-card-feature` (identical across HA 2026.10, 2026.11, and 2026.12). */
internal fun TileCardView.buildCoverPositionFavoriteFeature(entityId: String): View =
    buildNumericFavoriteFeature(entityId, COVER_POSITION_FAVORITE_SPEC)
