/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Tells a card that "today" is another day on the panel's clock: at midnight, and when the clock or the panel's zone is set. It
 * waits while its card does, and looks again as the card goes on or comes back. Main thread.
 */
internal class DayTurn(private val ctx: VitroCardContext, private val turned: () -> Unit) {
    private val midnight = PausableTimer(ctx.main) { look() }
    private var end: (() -> Unit)? = null
    private var day = today()

    private fun today() = HaLocale.deviceTimeZone().let { WeatherForecastHelpers.dayKey(ctx.now(), it) to it.id }

    fun start(paused: Boolean) {
        stop()
        midnight.setPaused(paused)
        end = HaLocale.watchClock { ctx.main.post(::look) }
        look()
    }

    fun setPaused(paused: Boolean) {
        midnight.setPaused(paused)
        look()
    }

    fun stop() {
        midnight.cancel()
        end?.invoke()
        end = null
    }

    private fun look() {
        if (end == null || midnight.paused) return
        val now = ctx.now()
        midnight.schedule((addDays(now, 1, HaLocale.deviceTimeZone()) - now).coerceAtLeast(1_000L))
        val today = today()
        if (today == day) return
        day = today
        turned()
    }
}
