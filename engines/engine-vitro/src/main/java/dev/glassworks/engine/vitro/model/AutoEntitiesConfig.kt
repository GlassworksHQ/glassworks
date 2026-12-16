/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

internal object AutoEntitiesConfig {
    /** auto-entities main.ts writes its matches to card_param || "entities". */
    internal fun cardParam(raw: JSONObject): String = raw.truthyText("card_param") ?: "entities"
}
