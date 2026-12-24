/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.device.RunTrust.trusts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages the device parity run's host trusts (DeviceParityRun's Host), on made-up origins. */
class RunTrustTest {
    private val ha = "http://127.0.0.1:54473"

    @Test
    fun homeAssistantsPagesAreTrusted() {
        // The screen's dashboard, with the query the run adds, and the page's own origin as Gecko reports it.
        assertTrue(trusts("$ha/vitro-harness/b000?gw_dark=1&gw_control=http%3A%2F%2F127.0.0.1%3A54481", ha))
        assertTrue(trusts(ha, ha))
        assertTrue(trusts("$ha/", ha))
    }

    @Test
    fun nothingElseIs() {
        // Vitro's island pages and the control server: loopback, but another port.
        assertFalse(trusts("http://127.0.0.1:54481/plan", ha))
        assertFalse(trusts("http://127.0.0.1:8123/", ha))
        // Another host, another scheme, nothing at all.
        assertFalse(trusts("http://192.0.2.10:54473/", ha))
        assertFalse(trusts("https://127.0.0.1:54473/", ha))
        assertFalse(trusts("about:blank", ha))
        assertFalse(trusts(null, ha))
        assertFalse(trusts("", ha))
    }
}
