/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.frame.Input

/**
 * When Bluetooth setup starts by itself while somebody sets the panel up: as soon as the panel is offline and setup asks for
 * Wi-Fi, and again whenever its time is over, so nobody has to know that it's there. The screen says nothing of it until a
 * phone wants to send something. Without touch [ImprovSelfAuth] has rules of its own, since there it lets a phone in without
 * asking. Pure, on a monotonic clock in ms.
 */
class ImprovListening {
    private var notBefore = 0L

    /** Whether to start now. [auto]: it may start by itself on this panel at all (`improv_auto`). */
    fun due(input: Input, auto: Boolean, online: Boolean, active: Boolean, now: Long): Boolean =
        input == Input.TOUCH && auto && !online && !active && now >= notBefore

    /** "Not now" or "Stop": whoever sent something isn't asked about again for a while. */
    fun refused(now: Long) { notBefore = now + REFUSED_MS }

    /** It didn't start (no Bluetooth, or it's off): not at every refresh of the screen. */
    fun failed(now: Long) { notBefore = now + RETRY_MS }

    companion object {
        const val REFUSED_MS = 2 * 60_000L
        const val RETRY_MS = 60_000L
    }
}
