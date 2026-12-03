/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

// HA's map card: HA's frontend draws it, and Vitro sizes it in HA's layouts.

internal object MapCardSpec : CardSpec(
    type = "map",
    // Vitro never builds it: an island or HA's frontend draws it, and Vitro sizes it.
    build = null,
    fullHeight = true,
    heavy = { true },
)
