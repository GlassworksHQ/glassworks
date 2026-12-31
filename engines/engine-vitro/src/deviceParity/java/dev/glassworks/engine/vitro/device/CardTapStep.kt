/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.MiniGraphChart
import dev.glassworks.engine.vitro.cards.plotted
import org.json.JSONObject

/**
 * A case's `card_tap`: where on its card a finger taps once it has drawn, before the picture is taken
 * (`tools/vitro-parity/lib/cardtap.mjs` has the same arithmetic and checks the case). [x] is a share of the card's width;
 * its height is [y], a share of the card's, or [up], how far over its bottom in widths of the card.
 */
class CardTapStep(private val x: Float, private val y: Float?, private val up: Float) {
    fun point(left: Float, top: Float, width: Float, height: Float): PointF =
        PointF(left + width * x, if (y != null) top + height * y else top + height - width * up)

    /** The point on the screen, px, for [slot] of a screen's [dump]: a page's are CSS px in its view, Vitro's px on the screen. */
    fun onScreen(dump: JSONObject, slot: JSONObject): PointF {
        val page = dump.has("viewX")
        val s = if (page) dump.getDouble("dpr").toFloat() else 1f
        fun of(key: String) = slot.getDouble(key).toFloat() * s
        return point(of("x") + dump.optInt("viewX"), of("y") + dump.optInt("viewY"), of("w"), of("h"))
    }

    /**
     * What came of tapping Home Assistant's page: how many taps it took, why it can't be compared, or null, and what a
     * timeline's box was for after each tap (`bars` of `cardTapState`).
     */
    class Outcome(val taps: Int, val problem: String?, val bars: List<JSONObject> = emptyList())

    companion object {
        /** How long a page may take until the bar or point is where the tap goes, and one tap may go without an answer. */
        const val TARGET_MS = 20_000L
        const val ANSWER_MS = 4_000L
        private const val POLL_MS = 100L

        /**
         * Taps Home Assistant's page once a bar or a point is under the finger, twice in a row at the same place, and waits
         * until the card shows it as touched (#3950). [state] is the page's own account, `cardTapState` of
         * `tools/vitro-parity/lib/devicepage.mjs`; [tap] taps at a point of the page, CSS px.
         *
         * A page that doesn't answer gets a second tap. That gives the same card: a bar or a point sets its value again
         * (`mouseover`, mini-graph-card 0.13.0 main.js:460, 538) and the graph keeps its clicks (`stopPropagation`, 550).
         * One that opened a dialog doesn't: the tap went elsewhere. Neither is compared. Vitro gets one tap and is compared
         * as it is, as a tap it misses has to show.
         */
        fun tapPage(
            state: () -> JSONObject?, tap: (PointF) -> Unit,
            now: () -> Long = SystemClock::elapsedRealtime, sleep: (Long) -> Unit = SystemClock::sleep,
        ): Outcome {
            /** The last account until [done] or [ms] later. */
            fun wait(ms: Long, done: (JSONObject) -> Boolean): Pair<JSONObject?, Boolean> {
                val until = now() + ms
                var last: JSONObject? = null
                do {
                    state()?.let { last = it; if (done(it)) return it to true }
                    sleep(POLL_MS)
                } while (now() < until)
                return last to false
            }
            fun at(s: JSONObject) = s.optJSONObject("at")?.let { PointF(it.getDouble("x").toFloat(), it.getDouble("y").toFloat()) }
            for (n in 1..2) {
                var before: PointF? = null
                val (seen, aimed) = wait(TARGET_MS) { s ->
                    val here = if (s.optBoolean("aimed") && !s.optBoolean("dialog")) at(s) else null
                    (here != null && here == before).also { before = here }
                }
                if (!aimed) return Outcome(n - 1, "web: no bar or point came under the tap, but ${seen?.optString("on")}")
                // A second tap on Home Assistant's own chart zooms it, so it never gets one, whatever the page says after, but for a box
                // that's for another bar: the page then sees to it that the next tap isn't a double one.
                val once = seen?.optBoolean("once") == true
                tap(before!!)
                val (after, answered) = wait(ANSWER_MS) { it.optBoolean("touched") || it.optBoolean("dialog") }
                if (after?.optBoolean("dialog") == true) return Outcome(n, "web: the tap opened a dialog")
                if (answered) {
                    // #5675: Home Assistant's page once showed the box of the bar next to the one under the finger. Such a page gets
                    // one more tap, and is never compared or stored while its box is for another bar.
                    sleep(SETTLE_MS)
                    val first = state()?.optJSONObject("bars") ?: return Outcome(n, null)
                    if (first.optBoolean("same")) return Outcome(n, null, listOf(first))
                    tap(before!!)
                    sleep(SETTLE_MS)
                    val (last, right) = wait(ANSWER_MS) { it.optBoolean("touched") && it.optJSONObject("bars")?.optBoolean("same") == true }
                    val second = last?.optJSONObject("bars")
                    val problem = "harness: after two taps Home Assistant's box is still for another bar than the one under the tap: first $first, then $second"
                    return Outcome(n + 1, problem.takeIf { !right }, listOfNotNull(first, second))
                }
                if (once) return Outcome(n, "web: the page didn't answer the tap")
            }
            return Outcome(2, "web: the page didn't answer the tap")
        }

        /**
         * Waits until Vitro's card has its graph, before its one tap: a graph without its history takes no tap. False when
         * none came: it's tapped and compared all the same, as a graph that never comes has to show.
         */
        fun awaitGraph(drawn: () -> Boolean, now: () -> Long = SystemClock::elapsedRealtime, sleep: (Long) -> Unit = SystemClock::sleep): Boolean {
            val until = now() + TARGET_MS
            while (!drawn()) {
                if (now() >= until) return false
                sleep(POLL_MS)
            }
            return true
        }

        /**
         * Where the tap goes once the graph is there, the same twice in a row: a history graph's card is shorter until then,
         * and a place worked out before is above its chart. Null without a card.
         */
        fun settledPlace(place: () -> PointF?, now: () -> Long = SystemClock::elapsedRealtime, sleep: (Long) -> Unit = SystemClock::sleep): PointF? {
            val until = now() + ANSWER_MS
            var before = place()
            while (now() < until) {
                sleep(POLL_MS)
                val here = place()
                if (here != null && here == before) break
                before = here
            }
            return before
        }

        /** Whether every graph under [root] that's on the screen is drawn, and there is one. */
        fun graphDrawn(root: View): Boolean =
            VitroDump.all(root).mapNotNull { v -> (v as? MiniGraphChart)?.takeIf { it.isShown }?.drawn ?: (v as? ChartView)?.takeIf { it.isShown }?.let { it.plotted } }
                .toList().let { all -> all.isNotEmpty() && all.all { it } }

        /** A page's answer to a tap: its hover, its script and what they draw. */
        const val SETTLE_MS = 700L

        fun of(tap: JSONObject): CardTapStep =
            CardTapStep(tap.getDouble("x").toFloat(), if (tap.has("y")) tap.getDouble("y").toFloat() else null, tap.optDouble("up", 0.0).toFloat())

        /** One finger down and up at [at], through [send]. */
        fun send(at: PointF, send: (MotionEvent) -> Unit) {
            val down = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    send(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }
}
