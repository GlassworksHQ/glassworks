/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.i18n.Catalog
import java.util.concurrent.Executors

private val T = Catalog("pane")

/**
 * A [Pane] that switches mains relays wired to the panel. The core shows a card for each while Home Assistant is
 * unreachable (#3524), so a light on the panel's own relay still has a switch. Home Assistant stays the way to switch
 * them the rest of the time: these are the pane's relay entities, not extra ones.
 */
interface LocalRelays {
    /** The relays the panel has now, in order; empty while none is known (no wall base). Any thread. */
    val localRelays: List<LocalRelay>

    /**
     * Home Assistant went out of reach ([away]) or is back, for a pane whose own buttons can stand in meanwhile. Called
     * with false first, then on each change, and again every couple of seconds while [away], so a pane that restarted
     * hears it too. On one background thread; the on-screen toggles come and go with it.
     */
    fun homeAssistantAway(away: Boolean) {}
}

/** One relay of a [LocalRelays] pane. */
class LocalRelay(
    /** Its number, from 1, as in its entity's name. */
    val number: Int,
    /** On, off, or null when it can't be read. Never blocks: the pane's last reading. Any thread. */
    val on: () -> Boolean?,
    /** Switches it, exactly as Home Assistant's switch does. May block on the hardware, so never on the main thread. */
    val set: (Boolean) -> Unit,
    /** What the person calls it ("Kitchen"), kept on the panel so it's there without Home Assistant; null for "Relay 1" ([RelayNames]). Any thread. */
    val name: () -> String? = { null },
) {
    /**
     * The relay's toggle on its pane's settings page. Never copied from another panel, which would switch what is wired
     * to this one. It switches on a thread of its own, one tap after another, and says so when the relay didn't follow:
     * for a pane whose [set] has read the relay back when it returns. Without a [detail] it shows the relay's [name].
     */
    fun setting(title: String, detail: String) = SettingsItem.Switch(title, detail.ifEmpty { name().orEmpty() }, value = { on() == true }, perPanel = true) { to, done ->
        saving.execute { done(if (runCatching { set(to) }.isSuccess && on() == to) null else T("pane.switch.failed")) }
    }

    private companion object {
        val saving by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "gw-relay-setting").apply { isDaemon = true } } }
    }
}

/**
 * The relay panes that run, in order. The shell builds a pane that is turned off in [definitions] too, but its
 * relays were never read, or no longer are.
 */
fun List<Pane>.runningRelayPanes(definitions: List<PaneDefinition>): List<LocalRelays> {
    val off = definitions.filter { it.switch?.on == false }.map { it.id }.toSet()
    return filter { it.id !in off }.filterIsInstance<LocalRelays>()
}
