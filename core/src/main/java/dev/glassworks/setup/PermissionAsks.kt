/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

/**
 * What somebody has answered to Android's permission questions, kept in setup's own file since setup restarts the app. A real
 * no lasts ([refuse]). Putting it off ([later]) brings the card back once, at a start a day later or more; putting that off
 * lasts as well. Turning a pane off or on forgets what was said about its permissions ([forget]).
 */
class PermissionAsks(private val saved: SetupPrefs, private val startedAt: Long) {
    /** The first setup isn't over, or its questions are still to come: they're explained first ([PermissionNote]). */
    var explains: Boolean
        get() = saved.explainsPermissions
        set(v) { if (saved.explainsPermissions != v) saved.explainsPermissions = v }

    /** What somebody said no to. */
    val refused: Set<String> get() = saved.refusedPermissions

    /** Where Android's question was closed once already. */
    val closedBefore: Set<String> get() = saved.closedPermissions

    /** What an earlier version wrote down about location has been looked at ([StartupPermissions]). */
    var locationLooked: Boolean
        get() = saved.locationLooked
        set(v) { saved.locationLooked = v }

    /** What was put off once, and when. */
    private val putOff: Map<String, Long> get() = saved.laterPermissions

    /** What was put off and may be asked about again, with the card: this start is at least a day after that. */
    val again: Set<String> get() = putOff.filterValues { startedAt - it >= DAY_MS }.keys

    /** What was put off, and isn't asked about for now. */
    val waiting: Set<String> get() = putOff.keys - again

    init {
        // Put off while the clock was ahead: it would wait for good.
        if (putOff.any { it.value > startedAt }) saved.laterPermissions = putOff.mapValues { minOf(it.value, startedAt) }
    }

    fun refuse(permissions: Collection<String>) {
        if (!refused.containsAll(permissions)) saved.refusedPermissions = refused + permissions
        if (putOff.keys.any(permissions::contains)) saved.laterPermissions = putOff - permissions.toSet()
    }

    /** "Not now", or Android's question was closed without an answer. The second time it's a no. */
    fun later(permissions: Collection<String>, now: Long) {
        val (twice, once) = permissions.partition(putOff::containsKey)
        refuse(twice)
        if (once.isNotEmpty()) saved.laterPermissions = putOff + once.associateWith { now }
    }

    /** Android's question was closed for these, for the first time. */
    fun closed(permissions: Collection<String>) {
        if (!closedBefore.containsAll(permissions)) saved.closedPermissions = closedBefore + permissions
    }

    /** They're allowed, or nobody needs them for now: what was said about them is over. */
    fun forget(permissions: Collection<String>) {
        if (refused.any(permissions::contains)) saved.refusedPermissions = refused - permissions.toSet()
        if (putOff.keys.any(permissions::contains)) saved.laterPermissions = putOff - permissions.toSet()
        if (closedBefore.any(permissions::contains)) saved.closedPermissions = closedBefore - permissions.toSet()
    }

    companion object { const val DAY_MS = 24 * 60 * 60 * 1000L }
}
