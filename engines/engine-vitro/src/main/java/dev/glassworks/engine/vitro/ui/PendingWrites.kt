/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore

/**
 * The optimistic writes to one entity still waiting for HA, per store ([VitroCardContext.callOptimistic]); main thread only.
 * Going back takes [EntityStore.delivered], what HA last delivered. [confirmed] is only the fallback for an entity
 * HA never delivered (one only ever put locally): the state seen before the writes, or one seen since that
 * wasn't ours. Never one of our proposals.
 */
internal class PendingWrites(var confirmed: EntityState) {
    /** The newest proposal shown. */
    var latest: EntityState? = null
    var outstanding = 0

    /** The newest write's settle check, while it waits ([VitroCardContext.OPTIMISTIC_SETTLE_MS]). */
    var settle: Runnable? = null

    /** [now] is what the store holds: anything but our newest proposal came from HA. */
    fun noteDelivered(now: EntityState?) {
        if (now != null && latest != null && now !== latest) confirmed = now
    }
}
