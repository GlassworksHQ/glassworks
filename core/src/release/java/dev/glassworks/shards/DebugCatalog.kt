/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context

/** A release build has no test catalog (#2483): the catalog it ships ([OfficialCatalog.shipped]) is the only one. */
internal fun debugCatalog(@Suppress("UNUSED_PARAMETER") context: Context): OfficialCatalog? = null
