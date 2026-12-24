/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

// How many entities VitroEngine follows for a dashboard, and how often it asks for more.

/** Entities islands may add to the entity subscription at runtime, and how long their lookups are batched. */
internal const val MAX_RUNTIME_ENTITIES = 256

/**
 * Above this many entities, a dashboard's views each follow their own ([dashboardEntities]). Measured on the
 * JVM (DashboardStoreMeasure): 0.8 to 1 KB of heap per entity in the store, and 0.15 to 0.45 KB per entity in
 * HA's snapshot, so 2,000 entities hold about 2 MB and parse a snapshot of up to about 0.9 MB, once per
 * connection. Clarity's heavy dashboard references 363 (all seven views), its heavy view alone 359. Past a
 * few thousand, a dashboard lists a whole house (an auto-generated Overview, entity lists), and one view's own
 * snapshot at each switch costs a panel with little RAM less than holding every state.
 */
internal const val MAX_DASHBOARD_ENTITIES = 2_000
internal const val RUNTIME_RESUBSCRIBE_MS = 150L
