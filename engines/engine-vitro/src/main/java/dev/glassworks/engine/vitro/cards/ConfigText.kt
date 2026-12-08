/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject

/*
 * A config's strings as HA's code reads them. org.json's `optString` reads a JSON null as the text "null" on Android
 * (the panels'), where HA's `config.x` is null: each helper follows the check HA makes (#1659).
 */

/** `config.key ? … : …`: a missing key, a JSON null and "" are all none. */
internal fun JSONObject.truthyText(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }

/** `config.key ?? fallback`: only a missing key or a JSON null is none; "" stays "". */
internal fun JSONObject.nullishText(key: String): String? = if (isNull(key)) null else optString(key, "")
