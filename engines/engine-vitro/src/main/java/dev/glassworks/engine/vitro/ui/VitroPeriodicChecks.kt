/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.ui.VitroView.Companion.PERIODIC_CHECK_MS

/**
 * A `time` or `user` visibility re-check ([VitroView.periodicChecks]): true for a catch-up as the dashboard shows again
 * (or a capture with the screen off), which applies the answer at once, with no fade.
 */
internal typealias PeriodicCheck = (catchUp: Boolean) -> Unit

internal fun VitroView.addPeriodicCheck(check: PeriodicCheck, boundaries: List<Int> = emptyList()) {
    periodicChecks += check
    if (boundaries.isNotEmpty()) checkBoundaries[check] = boundaries
    if (isAttachedToWindow) scheduleTick()
}

internal fun VitroView.removePeriodicCheck(check: PeriodicCheck) {
    periodicChecks -= check
    checkBoundaries -= check
    if (periodicChecks.isEmpty()) cancelPeriodicTick()
}

internal fun VitroView.cancelPeriodicTick() {
    removeCallbacks(periodicTick)
    nextTickUptime = Long.MAX_VALUE
}

/**
 * The dashboard showed or stopped showing ([VitroView.nativeShown]): the `time` and
 * `user` checks stop while it's out of sight, and as it shows they run at once, before it draws (a card shown only
 * until 07:00 is gone on a wake at 07:30), then on the minute again.
 */
internal fun VitroView.followPeriodicChecks() {
    if (!nativeShown) {
        cancelPeriodicTick()
        return
    }
    if (periodicChecks.isEmpty() || !isAttachedToWindow) return
    runPeriodicChecks(catchUp = true)
    scheduleTick()
}

/** Every [VitroView.periodicChecks] alone: one that throws is logged, and the others and the next tick run. */
internal fun VitroView.runPeriodicChecks(catchUp: Boolean) {
    for (check in periodicChecks.toList()) runCatching { check(catchUp) }.onFailure { e ->
        // An Error is the app's and goes on, a stack overflow too: VitroFailures.containOrThrow would keep that one.
        if (e !is Exception) throw e
        VitroFailures.report("tick", null, e)
    }
}

/** The `time` bounds in [conds] (nested ones too) that don't fall on a minute: the minute tick would miss them. */
internal fun VitroView.secondBoundaries(conds: List<VisibilityCondition>): List<Int> {
    val out = ArrayList<Int>()
    fun walk(c: VisibilityCondition) {
        when (c) {
            is VisibilityCondition.Time -> listOfNotNull(c.after, c.before).filterTo(out) { it % 60 != 0 }
            is VisibilityCondition.And -> c.conditions.forEach(::walk)
            is VisibilityCondition.Or -> c.conditions.forEach(::walk)
            is VisibilityCondition.Not -> c.conditions.forEach(::walk)
            else -> Unit
        }
    }
    conds.forEach(::walk)
    return out
}

/**
 * Next tick just after the coming minute boundary, so `after: "07:00"` flips at 07:00, not up to 60 s late; or
 * sooner, just after a bound with seconds (`08:00:30`) when one comes first.
 */
internal fun VitroView.scheduleTick() {
    // Nobody sees the dashboard (HA's frontend in front, the activity behind, the screen off): no checks until it
    // shows again, when [followPeriodicChecks] runs them at once.
    if (periodicChecks.isEmpty() || !nativeShown) return
    val now = VitroClock.now()
    val grace = 250L
    var delay = PERIODIC_CHECK_MS - now % PERIODIC_CHECK_MS + grace
    if (checkBoundaries.isNotEmpty()) {
        // In the zone the conditions are read in: the profile's, which can be another one than the panel's.
        val cal = java.util.Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = now }
        // All from one clock sample: a second read could cross the boundary and push it to tomorrow.
        val nowSec = cal.get(java.util.Calendar.HOUR_OF_DAY) * 3_600 + cal.get(java.util.Calendar.MINUTE) * 60 +
            cal.get(java.util.Calendar.SECOND)
        val msInSecond = cal.get(java.util.Calendar.MILLISECOND)
        for (b in checkBoundaries.values.flatten()) {
            val ahead = (b - nowSec).mod(86_400)
            if (ahead > 0) delay = minOf(delay, ahead * 1_000L - msInSecond + grace)
        }
    }
    // A card being built can run past the deadline of a tick still waiting on the main thread.
    val due = android.os.SystemClock.uptimeMillis() + delay
    if (due >= nextTickUptime) return
    cancelPeriodicTick()
    if (postDelayed(periodicTick, delay)) nextTickUptime = due
}

internal fun VitroView.followConditionTime(
    gate: CardGate?,
    check: PeriodicCheck,
    conditions: List<VisibilityCondition>,
): () -> Unit {
    val cancel = gate?.whenPreparedViewOpens {
        check(true)
        addPeriodicCheck(check, secondBoundaries(conditions))
    }
    if (cancel == null) addPeriodicCheck(check, secondBoundaries(conditions))
    return {
        cancel?.invoke()
        removePeriodicCheck(check)
    }
}
