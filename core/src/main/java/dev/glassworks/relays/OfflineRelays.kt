package dev.glassworks.relays

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeLights
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Watches whether Home Assistant answers, on a panel with relays of its own ([LocalRelays]), and shows [RelaysOverlay]
 * while it doesn't (#3524). A panel without relays checks nothing and adds no view. Main thread.
 */
class OfflineRelays(
    private val root: FrameLayout,
    /** The relay panes that run ([dev.glassworks.pane.runningRelayPanes]). */
    private val panes: () -> List<LocalRelays>,
    /** The Home Assistant to ask, or null while there is none to miss (the panel is being set up, a test's dashboard). */
    private val homeAssistant: () -> String?,
    /** Setup's Wi-Fi step covers the screen, on a panel that lost its network: the tab comes without its name. */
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
    private var checking = false
    private var shown = false
    private var destroyed = false

    /** The relay panes that know whether Home Assistant is [away]. While it is, they hear it on every tick: one may have restarted. */
    private var told: List<LocalRelays> = emptyList()
    private var away = false

    private val overlay by lazy {
        RelaysOverlay(root.context, clock) { relay, on ->
            Log.i(TAG, "Relay ${relay.number} -> ${if (on) "on" else "off"} on the panel")
            this.switching.execute { runCatching { relay.set(on) }.onFailure { Log.w(TAG, "relay ${relay.number} failed", it) } }
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    }
    private var added = false

    private fun thread(name: String) =
        Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }.also { owned += it }

    /** Every couple of seconds. */
    fun tick(hasNetwork: Boolean, screenOn: Boolean) {
        val switchers = panes()
        val relays = switchers.flatMap { it.localRelays }
        val base = if (relays.isEmpty()) null else homeAssistant()
        if (base != asked) { asked = base; reach.reset() }
        if (base != null && reach.due(screenOn)) {
            // A lost network counts at once: a check still waiting on it (a name lookup has no timeout) can't hold that up.
            if (!hasNetwork) reach.checked(false) else if (!checking) check(base)
        }
        tell(switchers, asked != null && reach.unreachable)
        render(relays, screenOn)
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
                if (!destroyed && base == asked) reach.checked(ok)
            }
        }
    }

    private fun render(relays: List<LocalRelay>, screenOn: Boolean) {
        val due = asked != null && reach.unreachable
        if (due != shown) { shown = due; Log.i(TAG, "Home Assistant ${if (due) "is unreachable: the panel's relays are on screen" else "answers again"}") }
        if (!due && !added) return
        added = true
        if (!screenOn) overlay.close(animate = false)
        overlay.show(due, relays, dock(), quiet = overSetup())
    }

    /** Where the timers sit, which the pane's layer in [root] knows. */
    private fun dock() = (0 until root.childCount).firstNotNullOfOrNull { root.getChildAt(it) as? EdgeLights }?.dockBounds

    /** Back was pressed: closes the panel, or false when it isn't open. */
    fun back(): Boolean = added && overlay.close()

    fun destroy() {
        destroyed = true
        if (away) tell(told, false) // nothing watches from here on
        owned.forEach { it.shutdown() }
    }

    private companion object {
        const val TAG = "Glassworks.OfflineRelays"
    }
}
