/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject

/**
 * One overlay of a `picture-elements` card, centred on its `style.left` / `style.top`: a fraction of the card
 * ([xFrac], [yFrac]), or CSS px from its left and top edges ([xPx], [yPx], NaN when the position is a percentage).
 */
data class PictureElement(
    val type: String,
    val entity: String?,
    val icon: String?,
    val title: String?,
    val prefix: String,
    val suffix: String,
    val xFrac: Float,
    val yFrac: Float,
    val raw: JSONObject,
    val xPx: Float = Float.NaN,
    val yPx: Float = Float.NaN,
)
