/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import android.net.Network
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetwork

/** Only DNS and binding are simulated. Connections go to this test's loopback server. */
@Implements(Network::class)
class LoopbackNetwork : ShadowNetwork() {
    val names = CopyOnWriteArrayList<String>()
    var lookup: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getLoopbackAddress()) }
    var lost = false

    @Implementation
    protected fun getAllByName(name: String): Array<InetAddress> {
        names += name
        return lookup(name)
    }

    @Implementation
    @Synchronized
    override fun bindSocket(socket: Socket) {
        if (lost) throw SocketException("network lost")
        super.bindSocket(socket)
    }
}
