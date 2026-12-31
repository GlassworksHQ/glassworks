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
import dev.glassworks.ui.LampLight
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Watches whether Home Assistant answers, and shows [OfflineRelayScreen] while it doesn't (#3524): soon on a panel with
 * relays of its own ([LocalRelays]), which work without it. On one without, the screen has only the time to show, so a
 * dashboard that lost its connection stays for [CLOCK_AFTER_MS] first. Main thread.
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
    /** Without relays, whether the time may cover what the panel shows now: never something a person has to act on. */
    private val clockMayShow: () -> Boolean = { false },
    private val trust: ClockTrust = ClockTrust({ 0L }, {}),
    private val lamps: () -> LampLight = { LampLight.GLASSWORKS },
    private val openSettings: () -> Unit = {},
    private val answers: (String, Boolean) -> HomeAssistantReach.Answer = HomeAssistantReach.Companion::check,
    /** Only read a manifest body when someone needs to distinguish it from a proxy or a login page. */
    private val observeManifest: (String) -> ((HomeAssistantReach.Answer) -> Unit)? = { null },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    checks: Executor? = null,
    switching: Executor? = null,
) {
    private val owned = ArrayList<ExecutorService>(2)
    /** A thread per check: one held up in a name lookup is left behind ([forget]), and the next doesn't wait for it. */
    private val checks: Executor by lazy { checks ?: Executors.newCachedThreadPool { r -> Thread(r, "glassworks-ha-reach").apply { isDaemon = true } }.also { owned += it } }
    private val switching: Executor by lazy { switching ?: thread("glassworks-relays") }
    private val main = Handler(Looper.getMainLooper())
    private val reach = HomeAssistantReach(clock)
    private var asked: String? = null
    /** The dashboard failed to load while there was no Home Assistant to ask: setup still covers the screen. */
    private var failedEarly = false
    private var hadNetwork = true
    private var checking = false
    /** The check whose answer counts. */
    private var round = 0
    /** The dashboard failed to load while a check ran: that one may have been answered before. */
    private var failedMeanwhile = false
    private var shown = false
    /** The panel's screen is on, as of the last [tick]. */
    private var lit = true
    private var destroyed = false

    /** The relay panes that know whether Home Assistant is [away]. While it is, they hear it on every tick: one may have restarted. */
    private var told: List<LocalRelays> = emptyList()
    private var away = false

    private val screen by lazy {
        OfflineRelayScreen(root.context, clock, status, OfflineClock(trust::now, ::since), lamps, openSettings) { relay, on, done ->
            Log.i(TAG, "Relay ${relay.number} -> ${if (on) "on" else "off"} on the panel")
            this.switching.execute {
                val took = runCatching { relay.set(on) }.onFailure { Log.w(TAG, "relay ${relay.number} failed", it) }.isSuccess
                main.post { if (!destroyed) done(took) }
            }
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    }
    private var added = false

    /** The relays, or the time, cover the screen. */
    val showing: Boolean get() = added && screen.covers

    /** The time alone does. It's nothing to keep a screensaver away for. */
    val clockShowing: Boolean get() = showing && !screen.hasRelays

    /** When Home Assistant stopped answering, by the panel's clock as it is now: one put right since says the right time. */
    private fun since(): Long? = reach.failingForMs?.let { ago -> trust.now()?.minus(ago) }

    private fun thread(name: String) =
        Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }.also { owned += it }

    /** Every couple of seconds. */
    fun tick(hasNetwork: Boolean, screenOn: Boolean) {
        val switchers = panes()
        val relays = switchers.flatMap { it.localRelays }
        val base = homeAssistant()
        lit = screenOn
        if (base != asked) { asked = base; reach.reset(); forget() }
        if (base != null && failedEarly) { failedEarly = false; reach.pageFailed() }
        if (hasNetwork && !hadNetwork) reach.recoverySignal()
        hadNetwork = hasNetwork
        if (base != null && reach.due(screenOn, patient = relays.isEmpty())) {
            // A lost network counts at once: a check still waiting on it (a name lookup has no timeout) can't hold that up,
            // nor the first one once the network is back.
            if (!hasNetwork) { forget(); reach.checked(false) } else if (!checking) check(base)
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

    /** Vitro can sign back in on the same page without a page load. */
    fun dashboardConnection(connected: Boolean) {
        if (connected) reach.recoverySignal()
    }

    private fun tell(switchers: List<LocalRelays>, away: Boolean) {
        if (!away && !this.away && switchers == told) return
        told = switchers
        this.away = away
        for (p in switchers) switching.execute { runCatching { p.homeAssistantAway(away) }.onFailure { Log.w(TAG, "a relay pane failed", it) } }
    }

    /** The check under way, if any, says nothing any more. */
    private fun forget() {
        if (!checking) return
        checking = false
        failedMeanwhile = false
        round++
    }

    private fun check(base: String) {
        checking = true
        val mine = ++round
        val observe = observeManifest(base)
        checks.execute {
            val answer = runCatching { answers(base, observe != null) }.getOrDefault(HomeAssistantReach.Answer.OFFLINE)
            val ok = answer.online
            main.post {
                if (mine != round) return@post
                checking = false
                val old = failedMeanwhile
                failedMeanwhile = false
                if (destroyed || base != asked) return@post
                if (ok && old) { check(base); return@post }
                // Someone may have left the denied screen while the GET was running.
                if (observe != null && observeManifest(base) != null) observe(answer)
                val was = reach.unreachable
                reach.checked(ok)
                if (ok) trust.seen()
                if (reach.unreachable != was) sync() // now, not at the next tick
            }
        }
    }

    private fun render(relays: List<LocalRelay>) {
        val due = asked != null && if (relays.isEmpty()) clockDue() else reach.unreachable
        if (due != shown) { shown = due; Log.i(TAG, "Home Assistant ${if (!due) "answers again" else if (relays.isEmpty()) "is unreachable: the time is on screen" else "is unreachable: the panel's relays are on screen"}") }
        if (!due && !added) return
        added = true
        screen.show(due, relays, overSetup())
        screen.awake(lit) // also where it's only just added, with the panel dark
    }

    private fun clockDue() = (reach.goneForMs ?: 0L) >= CLOCK_AFTER_MS && trust.now() != null && clockMayShow()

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

    companion object {
        /** How long Home Assistant is out of reach before the time replaces a dashboard. */
        const val CLOCK_AFTER_MS = 60_000L
        private const val TAG = "Glassworks.OfflineRelays"
    }
}
