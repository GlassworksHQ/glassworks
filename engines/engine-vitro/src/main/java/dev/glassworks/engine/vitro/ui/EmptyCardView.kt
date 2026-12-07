/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import dev.glassworks.engine.vitro.cards.CardSpec

/**
 * A card that draws nothing but holds its slot, as `custom:mushroom-empty-card` does outside the editor: its grid cell
 * (6 columns, 1 row) in a sections view, its place in a column. Its own class, so it isn't taken for the bare [View]
 * the view leaves where a pinned or deferred card goes; it runs no card code, so it needs no [ContainedCard].
 */
class EmptyCardView(context: Context) : View(context)

internal object MushroomEmptyCardSpec : CardSpec(
    type = "custom:mushroom-empty-card",
    // Mushroom's empty card draws nothing outside the editor; it only holds its grid slot.
    build = { EmptyCardView(context) },
    // Mushroom's empty card: 6 columns, 1 row.
    gridDefaults = { HaGridSize(6, 1) },
)
