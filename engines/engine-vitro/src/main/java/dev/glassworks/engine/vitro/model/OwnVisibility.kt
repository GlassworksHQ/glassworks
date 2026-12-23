/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * The `visibility` of [raw], a card, a badge, a section or a sidebar, as HA's `conditional-listener-mixin.ts` reads it:
 * a `state` or `numeric_state` condition that names no entity, in a group too, reads the card's or badge's own (`addEntityToCondition`, the same since
 * HA 2026.10).
 */
internal fun visibilityOf(raw: JSONObject?): List<VisibilityCondition> {
    val own = (raw?.opt("entity") as? String)?.trim()?.ifEmpty { null }
    return VisibilityCondition.parseList(raw?.optJSONArray("visibility"), own)
}
