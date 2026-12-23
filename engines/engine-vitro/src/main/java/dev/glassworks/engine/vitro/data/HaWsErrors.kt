/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/** Whether a call failed with [this] because there was no connection to Home Assistant, not by its answer. */
internal fun JSONObject?.isOffline(): Boolean = this?.opt("code") == HaDashboardClient.DISCONNECTED
