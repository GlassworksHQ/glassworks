/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

internal object AutoEntitiesConfig {
    /** auto-entities main.ts writes its matches to card_param || "entities". */
    private fun cardParam(raw: JSONObject): String = raw.truthyText("card_param") ?: "entities"

    // v1.16.1 (360722dc5), main.ts:167–171 spreads card last. Even an empty list overrides the matches.
    internal fun generatedParam(raw: JSONObject): String? =
        cardParam(raw).takeUnless { raw.optJSONObject("card")?.has(it) == true }
}
