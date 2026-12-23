/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * What a More Info dialog follows while it's open, beside the dashboard's entities: HA's frontend holds every state and
 * every domain's state words, Vitro the dashboard's. Its own entity (a markdown's tap, a logbook entry), which also loads
 * its domain's words and icons: an update's "Update available", not "On"; a group's members (#3701); and a vacuum's
 * battery (#3702). Main thread.
 */
internal class MoreInfoFollows(private val ctx: VitroCardContext) {
    private var own: (() -> Unit)? = null
    private var ofMembers: (() -> Unit)? = null
    private var asked: Set<String> = emptySet()
    private var battery: Pair<String, VacuumBattery>? = null

    /** [entityId]'s dialog opens. The dialogs it goes back to ([parents]) keep their states, and their members'. */
    fun open(entityId: String, parents: List<String>) {
        val ids = linkedSetOf(entityId)
        for (p in parents) {
            ids += p
            ids += MoreInfoMembers.memberIds(p, ctx.store[p]).orEmpty()
        }
        val before = own
        own = ctx.session.followWhile(ids)
        before?.invoke()
    }

    /** The members to follow, in place of the last ones: kept while the dialog shows its History, too. */
    fun members(ids: Set<String>) {
        if (ids == asked) return
        // The new ones first, so that a member in both lists stays.
        val before = ofMembers
        asked = ids
        ofMembers = if (ids.isEmpty()) null else ctx.session.followWhile(ids)
        before?.invoke()
    }

    /** The battery of the vacuum [entityId], looked for once while its dialog is open. */
    fun battery(entityId: String): VacuumBattery {
        battery?.let { (id, b) -> if (id == entityId) return b else b.release() }
        return VacuumBattery(ctx, entityId).also { battery = entityId to it }
    }

    fun close() {
        members(emptySet())
        battery?.second?.release()
        battery = null
        own?.invoke()
        own = null
    }
}
