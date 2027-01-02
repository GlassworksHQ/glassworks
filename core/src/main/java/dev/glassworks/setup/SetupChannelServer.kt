/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.content.Intent
import android.util.Log
import dev.glassworks.i18n.Catalog
import dev.glassworks.improv.AdbSocketServer
import dev.glassworks.Glassworks
import dev.glassworks.InstallerGlue
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.settings.S1Settings
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.provisioning.ImprovDone
import dev.glassworks.improv.ScannedNetwork
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private val T = Catalog("onboarding")

/**
 * The setup channel on `@s1kiosk_setup` (adb `localabstract:`), started by KioskService. Thin glue:
 * the protocol is [SetupChannel]; this reads the app's state and applies changes the same way the
 * panel itself does. The panes' setup steps (Glassworks.paneDefinitions) bring their own state
 * and requests; the Panes step is the panel screen's own (Glassworks.panesStep).
 */
object SetupChannelServer {
    private const val TAG = "Glassworks.SetupChannel"

    /** Improv's scan waits up to 15 s (it may turn Wi-Fi on first); a second more for the answer. */
    private const val SCAN_WAIT_MS = 16_000L

    // Leave ten seconds for Kiln to get a reply before its 180-second timeout.
    private const val INSTALL_WAIT_SECONDS = 170L

    private var server: AdbSocketServer? = null

    private val connections = AtomicInteger()

    /** Somebody sets the panel up from a computer or a phone right now: Kiln over USB, or the setup page. Any thread. */
    val inUse: Boolean get() = connections.get() > 0

    private inline fun used(serve: () -> Unit) {
        connections.incrementAndGet()
        try { serve() } finally { connections.decrementAndGet() }
    }

    fun start(context: Context, runtime: Glassworks) {
        if (server != null) return
        val app = context.applicationContext
        server = AdbSocketServer(SetupChannel.SOCKET, TAG) { input, output -> used { usb(app, runtime).serve(input, output) } }.also { it.start() }
    }

    /** A connection over USB: Kiln's. Public for tests. */
    fun usb(app: Context, runtime: Glassworks): SetupChannel =
        channels(app, runtime, AndroidBackend(app, runtime, ImprovDone.Via.COMPUTER) { true })({ true })

    /**
     * Makes a channel per connection, over the panes' steps as setup takes them (Glassworks.setupSteps). [mayChange]
     * is the LAN's pairing gate, [wifiOnly] its limit while a PIN is set; over USB every request may run. Public for tests.
     */
    fun channels(
        context: Context, runtime: Glassworks, backend: SetupChannel.Backend, wifiOnly: () -> Boolean = { false },
    ): (mayChange: () -> Boolean) -> SetupChannel {
        val steps = runtime.setupSteps(context)
        val panes = runtime.panesStep(context)
        return { mayChange -> SetupChannel(backend, steps, { Log.i(TAG, it) }, mayChange, wifiOnly, panes) }
    }

    /**
     * The setup channel's loop for the LAN's WebSocket (dev.glassworks.setup.LanSetup): the same channel as USB's,
     * gated by the browser's pairing, and by the settings PIN (KioskPrefs.lanSetupLimited).
     */
    fun lan(context: Context, runtime: Glassworks): (InputStream, OutputStream, () -> Boolean) -> Unit {
        // Wi-Fi on this page is the hotspot's case: a panel on a network skips the step.
        val app = context.applicationContext
        val prefs = KioskPrefs(app)
        return { input, output, mayChange ->
            val backend = AndroidBackend(app, runtime, ImprovDone.Via.SETUP_PAGE, mayChange)
            used { channels(app, runtime, backend, prefs::lanSetupLimited)(mayChange).serve(input, output) }
        }
    }

    fun stop() {
        server?.stop()
        server = null
    }

    /** [via]: where this channel's Wi-Fi comes from, for the panel's done card. */
    private class AndroidBackend(
        private val ctx: Context,
        private val runtime: Glassworks,
        private val via: ImprovDone.Via,
        private val paired: () -> Boolean,
    ) : SetupChannel.Backend {
        private val dashboard = SetupDashboard(ctx)
        private val extensions = runtime.extensions.takeIf { via == ImprovDone.Via.COMPUTER }
        private val restart = SetupRestart { S1Settings.restartLater(runtime, ctx, soon = true) }
        private val prefs = KioskPrefs(ctx)

        init { HaAuth.init(ctx) }

        override fun state() = snapshot(null)
        override fun state(firstDashboard: Int) = snapshot(firstDashboard)

        private fun snapshot(firstDashboard: Int?): ChannelState {
            val ip = dev.glassworks.platform.PanelAddress.now(ctx)
            val haUrl = prefs.haBase.orEmpty()
            val choices = dashboard.choices(check = paired(), firstDashboard = firstDashboard)
            return ChannelState(
                ip = ip,
                online = dev.glassworks.platform.NetworkUp.now(ctx),
                touch = runtime.frame.input != dev.glassworks.frame.Input.NONE,
                ha = ChannelState.Ha(
                    discovered = ChannelState.discovered(prefs.haUrl, prefs.haUrlSource),
                    url = haUrl,
                    signedIn = HaAuth.signedIn,
                    added = prefs.haSeen || SetupSignals.haSubscribed,
                    signinUrl = ChannelState.signinUrl(ip, haUrl),
                    dashboards = choices?.dashboards,
                    dashboard = choices?.dashboard,
                    engine = choices?.engine,
                    compatibility = choices?.compatibility.orEmpty(),
                    previews = choices?.takeIf { it.outlines.isNotEmpty() }?.let { DashboardPreviews(it.outlines, it.home?.look, HomeScreen.of(ctx, prefs.zoom), it.sidebar) },
                ),
                shards = extensions?.offers(ctx).orEmpty(),
            )
        }

        override fun hotspotNetworks(): List<WifiNetwork>? = runtime.hotspotScan.takeIf { runtime.setupHotspot?.isOn == true }

        override fun wifiRadioLocked(): Boolean = dev.glassworks.platform.WifiRadio.lockedOff(ctx)

        /** A fresh scan through Improv's provisioner, as Kiln's USB scan (ImprovSerialServer). */
        override fun scanWifi(): List<WifiNetwork> {
            val got = AtomicReference<List<ScannedNetwork>>(emptyList())
            val done = CountDownLatch(1)
            val started = InstallerGlue.onMain { ImprovController.scanFromInstaller { got.set(it); done.countDown() } } == true
            if (!started) return emptyList()
            done.await(SCAN_WAIT_MS, TimeUnit.MILLISECONDS)
            return got.get().map(WifiNetwork::of)
        }

        /** Joins as an installer's join, so the panel's Wi-Fi step shows the progress and the outcome. */
        override fun joinWifi(ssid: String, password: String): SetupChannel.Change {
            Log.i(TAG, "Wi-Fi details from the setup page: joining")
            return SetupChannel.Change(afterReply = {
                InstallerGlue.post {
                    if (!ImprovController.connectFromInstaller(ssid, password, via)) Log.w(TAG, "Wi-Fi: the panel's Wi-Fi isn't ready yet")
                }
            })
        }

        override fun armPairing(): String? {
            prefs.armLanSetup()
            Log.i(TAG, "Pairing over the network re-armed over the setup channel")
            return null
        }

        /**
         * As the `url` intent extra (MainActivity.applyIntent): saves the dashboard URL setting, then
         * loads it, which restarts the app where its engine takes an address only at its start (#198). The setting is saved
         * first so the reply already has it; the rest runs after the reply.
         *
         * With a settings PIN, the setup page gets this far only once someone past it allowed it ([KioskPrefs.lanSetupLimited]),
         * so the PIN goes with the new address as from the settings, under the same conditions. Over USB nobody was asked for it:
         * there the PIN stays with the old one.
         */
        override fun setHa(url: String): SetupChannel.Change {
            val pin = runtime.pinLock(ctx).takeIf { via == ImprovDone.Via.SETUP_PAGE && it.isSet }
            val base = prefs.baseOf(url)
            if (pin != null) dev.glassworks.settings.PinLock.homeProblem(base)?.let { return SetupChannel.Change(error = it) }
            val moved = InstallerGlue.onMain {
                val before = prefs.engineStart()
                prefs.setUrlSetting(url, (runtime.discovery?.moves ?: dev.glassworks.discovery.HomeMoves(prefs)).changed(base))
                pin?.trustHome(base)
                prefs.engineStart() != before
            } ?: return SetupChannel.Change(error = T("onboarding.ha.save_failed"))
            Log.i(TAG, "Home Assistant address set from the installer: $url")
            return SetupChannel.Change(afterReply = {
                InstallerGlue.post(if (moved) 300L else 0L) {
                    val sink = runtime.commandSink
                    if (sink == null) Log.i(TAG, "dashboard not running; it loads the new address when it starts")
                    else sink(Intent().putExtra("url", prefs.urlSetting)) // as it is by now: another may have come since
                }
            })
        }

        override fun setDashboard(dashboard: String, engine: DisplayEngine?): SetupChannel.Change {
            val result = InstallerGlue.onMain { this.dashboard.save(dashboard, engine) }
                ?: return SetupChannel.Change(error = T("onboarding.dashboard.save_failed"))
            if (result.restart) restart.request()
            return SetupChannel.Change(result.error) { if (!restart.requested) result.reload(runtime) }
        }

        override fun installShards(ids: List<String>): String? {
            val host = extensions ?: return super.installShards(ids)
            if (!host.offers(ctx).map { it.id }.containsAll(ids)) return T("onboarding.shards.choose")
            val done = CountDownLatch(1)
            val result = AtomicReference<String?>()
            restart.installing()
            host.installAndEnable(ctx, ids) { error ->
                result.set(error)
                if (error == null) SetupPrefs(ctx).extrasAnswered = true
                val changed = error == null || !host.offers(ctx).map { it.id }.containsAll(ids)
                restart.installed(changed)
                done.countDown()
            }
            if (!done.await(INSTALL_WAIT_SECONDS, TimeUnit.SECONDS)) return T("onboarding.shards.pending")
            return result.get()
        }

        override fun panesAnswered() {
            // Kiln offers the shards just before the panes. The setup page over the network doesn't.
            if (extensions != null) SetupPrefs(ctx).extrasAnswered = true
        }

        override fun disconnected() = restart.close()
    }
}

/** A download can finish after its USB client times out. Never restart halfway through the install. */
internal class SetupRestart(private val restart: () -> Unit) {
    private var pending = 0
    private var closed = false
    var requested = false
        private set

    @Synchronized fun request() { requested = true }
    @Synchronized fun installing() { pending++ }
    @Synchronized fun installed(changed: Boolean) {
        pending--
        requested = requested || changed
        if (closed && pending == 0 && requested) restart()
    }

    @Synchronized fun close() {
        closed = true
        if (pending == 0 && requested) restart()
    }
}
