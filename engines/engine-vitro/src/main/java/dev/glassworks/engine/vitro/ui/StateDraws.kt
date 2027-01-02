/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Handler
import android.os.SystemClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig

/**
 * When the cards of a page draw the states that come in. A frame costs a panel about the same whatever changed in it, so
 * sensors that report ten times a second kept it drawing ten frames a second, all day. Their numbers wait for each other
 * here, at most [WINDOW_MS], and one frame shows them all: 36 to 39% less CPU for the app at that rate on the S1 and the
 * Shelly XL (docs/research/vitro-numbers-together.md).
 *
 * **What may wait** is a new number of a sensor ([isNumber]) on a card that only shows it ([mayWait], which a card asks for
 * with `observe`'s `numbersWait`): a tile, an entities row, a glance cell, an entity or sensor card.
 *
 * **What never waits**
 * - Any other state: what switches, opens, locks, arms or warns, a text, and a number that comes from or goes to
 *   `unavailable`, `unknown` or nothing. It draws at once and takes what waits along.
 * - A duration or a point in time ([AT_ONCE_CLASSES], [TIME_UNITS]): someone may be waiting for a countdown to end. A
 *   battery's number, whose icon and color say when it runs low. A number without a unit, which may count something down
 *   (attempts left). And a card with `card_mod`, whose style may turn on it.
 *   On the other cards a number and the icon and color it decides are one render, so neither is ever ahead of the other.
 * - Cards this isn't sure about: every one that doesn't ask. What isn't a card's drawing doesn't come through here at all:
 *   the store holds each state as it arrives, and conditions, `visibility`, templates, history and More Info hear every one.
 * - Anything while a finger is down or [ANSWER_MS] after it lifts, after a key or a service call: it may be the answer.
 * - Anything while More Info or another sheet is open ([sheetOpen]), and a card's first draw, which reads the store itself.
 *   But numbers wait while More Info comes in ([hold]), at most [HOLD_MAX_MS]: what switches doesn't, then either.
 * - The first number after a quiet [WINDOW_MS], and those within [TOGETHER_MS] of it: one report of many shows as it did.
 *
 * **The wait ends** [WINDOW_MS] after the first number that waits, however many follow, or with a frame that comes anyway
 * ([frame]). A card reads the store when it draws, so it shows the newest number. A hidden card draws nothing: it catches up
 * as it shows ([CardSurface]).
 *
 * One per page ([VitroSession]). [draw] is called on any thread; everything runs on [main].
 */
internal class StateDraws(private val main: Handler, private val clock: () -> Long = SystemClock::uptimeMillis) {
    private val lock = Any()

    // Guarded by [lock].
    private val waiting = LinkedHashSet<Runnable>()
    private val afterwards = ArrayList<Runnable>()
    private var posted = false
    private var lastDraw = NEVER
    private var togetherUntil = NEVER

    @Volatile private var fingerDown = false

    /** Whether a finger is on the page now. */
    val fingerOn: Boolean get() = fingerDown
    @Volatile private var answersUntil = NEVER

    /** Whether More Info or another sheet covers the page. Asked on any thread. */
    @Volatile var sheetOpen: () -> Boolean = { false }

    /** Whether numbers wait for now, as More Info comes in over the page's layer: each draw would paint all of it again. Asked on any thread. */
    @Volatile var hold: () -> Boolean = { false }

    /** The last frame of a [hold] isn't drawn yet ([releaseHoldBehind]). */
    @Volatile private var lastFrame = false

    private fun held() = lastFrame || hold()

    private val flush = Runnable { drawWaiting() }

    /** The end of a [WINDOW_MS] wait. One that began before a [hold] goes on with it, to [HOLD_MAX_MS] in all. */
    private val windowEnds = Runnable { if (held()) main.postDelayed(flush, HOLD_MAX_MS - WINDOW_MS) else drawWaiting() }

    /** Runs [render] on the main thread: with the next ones when it [mayWait], else now, with all that waits. */
    fun draw(render: Runnable, mayWait: Boolean) {
        val now = clock()
        synchronized(lock) {
            if (mayWait && held()) {
                waiting += render
                if (!posted) {
                    posted = true
                    main.postDelayed(flush, HOLD_MAX_MS)
                }
                return
            }
            val quiet = now - lastDraw >= WINDOW_MS
            if (mayWait && !quiet && now >= togetherUntil && !answering(now) && !sheetOpen()) {
                waiting += render
                if (!posted) {
                    posted = true
                    main.postDelayed(windowEnds, WINDOW_MS - (now - lastDraw))
                }
                return
            }
            if (quiet) togetherUntil = now + TOGETHER_MS
            lastDraw = now
            waiting -= render
            if (waiting.isNotEmpty()) main.post(flush)
        }
        main.post(render)
    }

    private fun answering(now: Long) = fingerDown || now < answersUntil

    /** Only the most recent Home layout is needed. Dispatch UP or CANCEL to the old card before replacing it. */
    private var afterTouch: Runnable? = null

    fun replaceAfterTouch(replace: Runnable) {
        afterTouch = replace
    }

    /** A finger is on the page ([down]), or left it. */
    fun touched(down: Boolean) {
        fingerDown = down
        acted()
        if (!down) afterTouch?.let {
            afterTouch = null
            main.post(it)
        }
    }

    /** Whether nobody did anything here for [ms], nor does now. Any thread. */
    fun leftAloneFor(ms: Long): Boolean = !fingerDown && (answersUntil == NEVER || clock() - answersUntil >= ms - ANSWER_MS)

    /** Someone did something here: its answer, and all else for a while, draws at once. */
    fun acted() {
        answersUntil = clock() + ANSWER_MS
        if (!held() && synchronized(lock) { waiting.isNotEmpty() }) main.post(flush)
    }

    /** Main thread: releases a [hold] (e.g. when a modal's enter animation ends) and flushes any held renders. */
    fun releaseHold() {
        if (!held() && synchronized(lock) { waiting.isNotEmpty() }) drawWaiting()
    }

    /** Main thread: [releaseHold] once [post] runs it, behind the frame that ends the [hold]. Until then numbers still wait. */
    fun releaseHoldBehind(post: (Runnable) -> Unit) {
        lastFrame = true
        post(Runnable {
            lastFrame = false
            releaseHold()
        })
    }

    /** Main thread, before a frame is drawn: what waits goes with it. True when something did. */
    fun frame(): Boolean {
        if (held()) return false
        return synchronized(lock) { waiting.isNotEmpty() }.also { if (it) drawWaiting() }
    }

    /** Runs [then] on the main thread once every state that came before it is drawn (Clarity's clock). */
    fun afterDraw(then: Runnable) {
        synchronized(lock) {
            if (waiting.isNotEmpty()) {
                afterwards += then
                return
            }
        }
        main.post(then)
    }

    private fun drawWaiting() {
        main.removeCallbacks(flush)
        main.removeCallbacks(windowEnds)
        val (due, then) = synchronized(lock) {
            posted = false
            if (waiting.isEmpty()) return
            lastDraw = clock()
            (waiting.toList() to afterwards.toList()).also {
                waiting.clear()
                afterwards.clear()
            }
        }
        for (r in due) r.run()
        for (r in then) r.run()
    }

    companion object {
        /**
         * The longest a number waits. Stays under 5 Hz (200 ms) so a 5 Hz sensor stream never phase-beats into
         * waiting a full window on top of transport and frame latency, while 10 Hz streams still coalesce 2:1.
         */
        const val WINDOW_MS = 200L

        /** Numbers this close together are one report: they draw as they come, in the frame or two that takes. */
        const val TOGETHER_MS = 50L

        /** How long after a touch, a key or a service call everything draws at once. */
        const val ANSWER_MS = 5_000L

        /** The longest a number waits for a [hold], should [releaseHold] never come. */
        const val HOLD_MAX_MS = 500L

        private const val NEVER = Long.MIN_VALUE / 2

        /** Whether [now], after [before], is a new number that nothing turns on ([isNumber]), or the same one with new attributes. */
        fun mayWait(before: EntityState?, now: EntityState?): Boolean = isNumber(before) && isNumber(now)

        /** Whether [card] only shows numbers: no `card_mod`, whose style may change with one. */
        fun mayWait(card: CardConfig): Boolean = !card.raw.has("card_mod")

        /** Device classes whose number someone may act on as it changes: a countdown, a battery running low. */
        private val AT_ONCE_CLASSES = setOf("duration", "timestamp", "date", "battery")

        /**
         * The units Home Assistant takes for a duration (`UnitOfTime`), whatever the device class: a template's or ESPHome's
         * countdown often has none. But for its "m", months, which is a meter on every other sensor.
         */
        private val TIME_UNITS = setOf("\u03BCs", "\u00B5s", "ms", "s", "min", "h", "d", "w", "y", "sec", "seconds", "minutes", "hours", "days")

        /** A sensor's number with a unit, but for the classes and units above. Strict: anything else is a text, and doesn't wait. */
        private fun isNumber(s: EntityState?): Boolean =
            s != null && s.domain == "sensor" && s.unit.let { !it.isNullOrBlank() && it !in TIME_UNITS } && s.deviceClass !in AT_ONCE_CLASSES && plainNumber(s.state)

        private fun plainNumber(s: String): Boolean {
            var digits = 0
            var dots = 0
            for (i in s.indices) when (val c = s[i]) {
                in '0'..'9' -> digits++
                '.' -> dots++
                else -> if (c != '-' || i != 0) return false
            }
            return digits > 0 && dots <= 1
        }
    }
}
