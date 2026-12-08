/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * JavaScript's truthiness of a config or state value, as HA's frontend tests one (`if (config.x)`, `x || y`): null and
 * JSON null, false, an empty string, 0 and NaN are falsy; anything else (an object, a list, even an empty one) is truthy.
 */
internal fun jsTruthy(v: Any?): Boolean = when (v) {
    null, JSONObject.NULL -> false
    is Boolean -> v
    is String -> v.isNotEmpty()
    is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
    else -> true
}
