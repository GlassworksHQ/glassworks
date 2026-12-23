/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import dev.glassworks.engine.vitro.data.HaIntl
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.TimeZone

/**
 * What mini-graph-card shows in place of its state while a bar, a point or a legend's name is touched (`this.tooltip`,
 * `src/main.js:565-600`): the [value] of [entity]'s interval, or a legend's whole [state], and the [under] line below it.
 */
internal class MiniGraphTip(
    val entity: Int,
    /** The bar or point drawn as touched, by its place in the series' own list; -1 for a legend's name. */
    val point: Int,
    val value: Double,
    val state: String?,
    val under: String,
) {
    companion object {
        /** The first and last moment of interval [index], epoch ms, as `setTooltip` works them out. */
        fun interval(mg: MiniGraphConfig, index: Int, nowMs: Long, zone: ZoneId): LongRange {
            val interval = 3_600_000.0 / mg.pointsPerHour
            val count = Math.ceil(mg.hours * mg.pointsPerHour) - 1 - index
            val grouped = mg.groupBy.isNotEmpty() && mg.groupBy != "interval"
            val minute = if (grouped) 60_000.0 else 0.0
            // `Date.setMilliseconds` works on the clock's own time, not on the instant, so a day's bar runs from midnight
            // over a change to summer time too; its argument loses its fraction. A group's end keeps now's milliseconds.
            var at = LocalDateTime.ofInstant(Instant.ofEpochMilli(MiniGraphData.windowEnd(mg.groupBy, nowMs, zone)), zone)
            if (grouped) at = at.plus(nowMs.mod(1000L), ChronoUnit.MILLIS)
            fun shift(byMs: Double): Long {
                val ms = at.nano / 1_000_000
                at = at.minusNanos(at.nano.toLong()).plus((ms + byMs).toLong(), ChronoUnit.MILLIS)
                return at.atZone(zone).toInstant().toEpochMilli().also { at = LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
            }
            val end = shift(-minute - interval * count)
            return shift(minute - interval)..end
        }

        /** `getTime` (`utils.js:13`) with `conf.format` (`buildConfig.js:158-160`): the time, with its day over more than 24 hours. */
        fun time(mg: MiniGraphConfig, ms: Long, language: String, zone: TimeZone): String {
            val name = (if (mg.hours > 24) "miniGraphDayTime" else "miniGraphTime") + if (mg.hour24) ".h23" else ".h12"
            return (HaIntl.of(language).dateFormat(name) ?: HaIntl.of("en").dateFormat(name))?.format(ms, zone).orEmpty()
        }
    }
}

/**
 * The one mini-graph-card that shows what a touch on it brought ([MiniGraphCardView.clearTouch]). A browser drops that with
 * the next touch elsewhere, so [onTouch] hears every touch on the page. Main thread.
 */
internal object MiniGraphTouch {
    private val main = Handler(Looper.getMainLooper())
    private var shown = WeakReference<MiniGraphCardView>(null)
    private var kept = false

    /** Every touch on the page, before it goes to a card. */
    fun onTouch(ev: MotionEvent) {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN || shown.get() == null) return
        kept = false
        // Once the touch has gone to its card, which says so ([on]): what lies over a card counts as elsewhere.
        main.post { if (!kept) shown.get()?.clearTouch() }
    }

    /** A finger went down on [card]. */
    fun on(card: MiniGraphCardView) { if (shown.get() === card) kept = true }

    fun show(card: MiniGraphCardView) {
        shown.get()?.takeIf { it !== card }?.clearTouch()
        shown = WeakReference(card)
        kept = true
    }

    fun gone(card: MiniGraphCardView) { if (shown.get() === card) shown.clear() }
}
