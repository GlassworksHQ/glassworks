/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * A config string: null when the key is missing, empty or JSON `null` (a YAML `key:` with nothing after it, which the
 * compat rule passes as absent). `optString` alone turns that `null` into the text "null".
 */
fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }
