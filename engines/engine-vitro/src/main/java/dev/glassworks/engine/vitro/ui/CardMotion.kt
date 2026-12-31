/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.ClockWeatherCardModel
import dev.glassworks.engine.vitro.cards.EnergyFlowView
import dev.glassworks.engine.vitro.cards.MeteoconView
import dev.glassworks.engine.vitro.cards.analogClockMoves
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text

/** [card] or a card inside it (a stack, a grid) plays a camera live (`camera_view: live`). */
internal fun playsLiveVideo(card: CardConfig): Boolean =
    card.raw.text("camera_view") == "live" || card.childCards.any(::playsLiveVideo)

/**
 * A card something moves in for as long as it shows (the energy distribution's dots, clock-weather-card's icons),
 * unless Android's animations are off. On a layer of its own the whole card would be drawn into it again for each frame: such a card keeps
 * what stands still in it on a layer instead ([EnergyFlowView]).
 */
internal fun keepsMoving(card: CardConfig, context: Context): Boolean = movesInside(card, context) && AnimatorScale.animating(context)

private fun movesInside(card: CardConfig, context: Context): Boolean = card.type == "energy-distribution" ||
    (card.type == "clock" && analogClockMoves(card.raw)) ||
    (card.type == "custom:clock-weather-card" && ClockWeatherCardModel.moves(card.raw, MeteoconView.allMove(context))) ||
    card.childCards.any { movesInside(it, context) }
