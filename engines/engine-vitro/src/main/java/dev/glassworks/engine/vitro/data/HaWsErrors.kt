/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/** Whether a call failed with [this] because there was no connection to Home Assistant, not by its answer. */
internal fun JSONObject?.isOffline(): Boolean = this?.opt("code") == HaDashboardClient.DISCONNECTED

/**
 * Whether Home Assistant never got to answer a call that failed with [this]: there was no client (null) or connection, or
 * the message couldn't be sent. The next connection is the time to ask again.
 */
internal fun JSONObject?.isUnanswered(): Boolean = this == null || isOffline() || opt("code") == HaDashboardClient.SEND_FAILED
