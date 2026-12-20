/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.CardInBrowser

/** Snapshot of Vitro's rendering telemetry for the currently active view. */
data class VitroMetrics(
    val viewTitle: String = "",
    val viewType: String = "",
    val buildTimeMs: Long = 0L,
    val nativeCoreCards: Int = 0,
    val nativeHacsCards: Int = 0,
    val webIslandCards: Int = 0,
    val subscribedEntities: Int = 0,
    val cacheHit: Boolean = false,
    /** Every card in the view that falls back to an island, with why (`CompatChecker`). */
    val islands: List<String> = emptyList(),
    /** The view's place in its dashboard; -1 before a view is built. */
    val viewIndex: Int = -1,
    /** Every card in the view that runs in an island page, `iframe` cards too, with where and why (Settings → Labs). */
    val islandCards: List<CardInBrowser> = emptyList(),
)
