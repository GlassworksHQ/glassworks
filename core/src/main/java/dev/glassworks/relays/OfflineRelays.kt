/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Watches whether Home Assistant answers, on a panel with relays of its own ([LocalRelays]), and shows [OfflineRelayScreen]
 * while it doesn't (#3524). A panel without relays checks nothing and adds no view. Main thread.
 */
class OfflineRelays(
    private val root: FrameLayout,
    /** The relay panes that run ([dev.glassworks.pane.runningRelayPanes]). */
    private val panes: () -> List<LocalRelays>,
    /** The Home Assistant to ask, or null while there is none to miss (the panel is being set up, a test's dashboard). */
    private val homeAssistant: () -> String?,
    /** What the screen says about Home Assistant, and its one button. */
    private val status: () -> OfflineStatus,
    /** Setup's Wi-Fi step covers the screen, on a panel that lost its network: the relays go over it. */
    private val overSetup: () -> Boolean = { false },
    private val answers: (String) -> Boolean = { HomeAssistantReach.answers(it) },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    checks: Executor? = null,
    switching: Executor? = null,
) {
    private val owned = ArrayList<ExecutorService>(2)
    private val checks: Executor by lazy { checks ?: thread("glassworks-ha-reach") }
    private val switching: Executor by lazy { switching ?: thread("glassworks-relays") }
    private val main = Handler(Looper.getMainLooper())
    private val reach = HomeAssistantReach(clock)
    private var asked: String? = null
    /** The dashboard failed to load while there was no Home Assistant to ask: setup still covers the screen. */
    private var failedEarly = false
    private var checking = false
    /** The dashboard failed to load while a check ran: that one may have been answered before. */
    private var failedMeanwhile = false
    private var shown = false
    private var destroyed = false

    /** The relay panes that know whether Home Assistant is [away]. While it is, they hear it on every tick: one may have restarted. */
    private var told: List<LocalRelays> = emptyList()
    private var away = false

    private val screen by lazy {
        OfflineRelayScreen(root.context, clock, status) { relay, on, done ->
            Log.i(TAG, "Relay ${relay.number} -> ${if (on) "on" else "off"} on the panel")
            this.switching.execute {
                val took = runCatching { relay.set(on) }.onFailure { Log.w(TAG, "relay ${relay.number} failed", it) }.isSuccess
                main.post { if (!destroyed) done(took) }
            }
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    }
    private var added = false

    /** The relays cover the screen. */
    val showing: Boolean get() = added && screen.covers

    private fun thread(name: String) =
        Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }.also { owned += it }

    /** Every couple of seconds. */
    fun tick(hasNetwork: Boolean, screenOn: Boolean) {
        val switchers = panes()
        val relays = switchers.flatMap { it.localRelays }
        val base = if (relays.isEmpty()) null else homeAssistant()
        if (base != asked) { asked = base; reach.reset() }
        if (base != null && failedEarly) { failedEarly = false; reach.pageFailed() }
        if (base != null && reach.due(screenOn)) {
            // A lost network counts at once: a check still waiting on it (a name lookup has no timeout) can't hold that up.
            if (!hasNetwork) reach.checked(false) else if (!checking) check(base)
        }
        if (!screenOn && added) screen.front()
        sync(switchers, relays)
    }

    private fun sync(switchers: List<LocalRelays> = panes(), relays: List<LocalRelay> = switchers.flatMap { it.localRelays }) {
        tell(switchers, asked != null && reach.gone) // later than the screen: a button that switches a relay has another job
        render(relays)
    }

    /** The dashboard didn't load, on a panel with a network: asks Home Assistant now rather than at the next check. */
    fun pageFailed() {
        val base = asked ?: run { failedEarly = true; return }
        reach.pageFailed()
        if (checking) failedMeanwhile = true else check(base)
    }

    /** The dashboard loaded: an earlier failure says nothing any more. */
    fun pageLoaded() {
        failedEarly = false
        failedMeanwhile = false
        reach.pageLoaded()
    }

    private fun tell(switchers: List<LocalRelays>, away: Boolean) {
        if (!away && !this.away && switchers == told) return
        told = switchers
        this.away = away
        for (p in switchers) switching.execute { runCatching { p.homeAssistantAway(away) }.onFailure { Log.w(TAG, "a relay pane failed", it) } }
    }

    private fun check(base: String) {
        checking = true
        checks.execute {
            val ok = runCatching { answers(base) }.getOrDefault(false)
            main.post {
                checking = false
                val old = failedMeanwhile
                failedMeanwhile = false
                if (destroyed || base != asked) return@post
                if (ok && old) { check(base); return@post }
                val was = reach.unreachable
                reach.checked(ok)
                if (reach.unreachable != was) sync() // now, not at the next tick
            }
        }
    }

    private fun render(relays: List<LocalRelay>) {
        val due = asked != null && reach.unreachable
        if (due != shown) { shown = due; Log.i(TAG, "Home Assistant ${if (due) "is unreachable: the panel's relays are on screen" else "answers again"}") }
        if (!due && !added) return
        added = true
        screen.show(due, relays, overSetup())
    }

    /** Back was pressed: true while the relays cover the screen ([OfflineRelayScreen.back]). */
    fun back(): Boolean = added && screen.back()

    /** Uncovers what is under the relays (Wi-Fi setup opened from Settings) while keeping the relays in reach. */
    fun stepAside() {
        if (added && screen.covers) screen.stepAside()
    }

    fun destroy() {
        destroyed = true
        if (away) tell(told, false) // nothing watches from here on
        owned.forEach { it.shutdown() }
    }

    private companion object {
        const val TAG = "Glassworks.OfflineRelays"
    }
}
