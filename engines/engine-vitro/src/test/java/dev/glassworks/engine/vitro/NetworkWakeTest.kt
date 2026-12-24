/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import org.robolectric.RuntimeEnvironment
import dev.glassworks.engine.vitro.data.NetworkWake
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

/**
 * [NetworkWake]: a network that comes up tells the dashboard's connection at once (it then stops waiting out its
 * backoff, [HaDashboardClientTest]), from start to stop, and stop leaves no callback registered.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class NetworkWakeTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val connectivity = shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)

    @Test
    fun aNetworkThatComesUpWakesTheConnectionUntilStopped() {
        var woken = 0
        val wake = NetworkWake(context) { woken++ }
        wake.start()
        wake.start() // once
        assertEquals(1, connectivity.networkCallbacks.size)
        connectivity.networkCallbacks.single().onAvailable(ShadowNetwork.newInstance(7))
        assertEquals(1, woken)
        wake.stop()
        assertEquals("unregistered", 0, connectivity.networkCallbacks.size)
        wake.stop() // harmless
    }
}
