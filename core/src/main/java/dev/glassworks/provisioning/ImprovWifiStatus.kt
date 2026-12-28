/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.improv.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.setup.ConnectivityWifiStatus
import dev.glassworks.setup.InstallerWifi
import dev.glassworks.setup.WifiSetupStatus

/**
 * Setup-screen Wi-Fi status on top of plain connectivity: CONNECTING with the SSID while Improv is
 * provisioning or a join sent from the computer (web installer) is running. Improv's own status
 * (Allow, waiting, errors) is shown by the Wi-Fi step from [ImprovController.setupFacts].
 */
class ImprovWifiStatus(
    context: Context,
    /** Settings opened Wi-Fi setup. The activity clears this when Wi-Fi or Ethernet comes up. */
    private val waitingForLocalNetwork: () -> Boolean = { false },
) : WifiSetupStatus {
    private val base = ConnectivityWifiStatus(context.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private var onChange: (() -> Unit)? = null
    private val poll = object : Runnable {
        override fun run() { onChange?.invoke(); main.postDelayed(this, 1000) }
    }

    /** The dashboard can still use mobile data while setup waits for a local network. */
    val dashboardOnline: Boolean get() = base.snapshot().online

    override fun snapshot(): WifiSetupStatus.Snapshot {
        // Mobile data can carry a dashboard, but cannot finish a Wi-Fi join.
        val s = if (waitingForLocalNetwork()) WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED) else base.snapshot()
        if (s.online) return s
        val inst = ImprovController.installerWifi
        return when {
            inst?.phase == InstallerWifi.Phase.CONNECTING -> s.copy(state = WifiSetupStatus.State.CONNECTING, ssid = inst.ssid)
            ImprovController.activeState == ImprovState.PROVISIONING -> s.copy(
                state = WifiSetupStatus.State.CONNECTING,
                ssid = ImprovController.joiningSsid.ifBlank { null },
            )
            else -> s
        }
    }

    override fun observe(onChange: ((() -> Unit))?) {
        this.onChange = onChange
        base.observe(onChange)
        main.removeCallbacks(poll)
        if (onChange != null) main.postDelayed(poll, 1000) // the countdown; changes also arrive via InlineHost
    }
}
