/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.util.Log

/**
 * Tells [onAvailable] (on Android's connectivity thread) each time a network comes up, from [start] until [stop]: the
 * dashboard's connection then tries Home Assistant again at once ([HaDashboardClient.networkAvailable]) instead of
 * waiting out its backoff. Android calls it once at [start] for each network already up, which a reconnect that isn't
 * waiting ignores.
 *
 * Any network the panel could reach Home Assistant on: the default request (Wi-Fi or Ethernet, validated or not, as a
 * local-only network never is). Without `ACCESS_NETWORK_STATE` (every app Vitro ships in holds it) nothing is
 * registered and the backoff alone times the reconnects.
 */
class NetworkWake(context: Context, private val onAvailable: () -> Unit) {
    private val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Registers the callback, once; a second start while registered does nothing. Main thread. */
    fun start() {
        if (callback != null) return
        val cm = connectivity ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching(onAvailable).onFailure { Log.w(TAG, "Network wake failed", it) }
            }
        }
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb) }
            .onSuccess { callback = cb }
            .onFailure { Log.w(TAG, "No network callback; reconnects wait out their backoff", it) }
    }

    /** Unregisters the callback, if [start] registered one. Main thread. */
    fun stop() {
        val cb = callback ?: return
        callback = null
        runCatching { connectivity?.unregisterNetworkCallback(cb) }
    }

    private companion object {
        const val TAG = "VitroNetworkWake"
    }
}
