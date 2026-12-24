/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.android.EspHomeMdns

/**
 * What [PanelDevice] asks of mDNS: advertise the API server, and stop. [EspHomeMdns] on the panel;
 * a test passes one that records the calls, so it can see when the panel would be advertised.
 */
interface MdnsAdvertiser {
    fun start(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean)
    fun stop()
}

class EspHomeMdnsAdvertiser(private val mdns: EspHomeMdns) : MdnsAdvertiser {
    override fun start(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) =
        mdns.start(identity, port, encrypted, provisionable)

    override fun stop() = mdns.stop()
}
