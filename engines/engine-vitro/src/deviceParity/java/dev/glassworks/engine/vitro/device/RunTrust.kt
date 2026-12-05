/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.TrustedPages

/**
 * The pages DeviceParityRun's host trusts: the run's Home Assistant (the fake's exact origin), as a panel's host trusts
 * its signed-in Home Assistant ([TrustedPages], #847), and nothing else. Vitro's island pages, on another loopback port,
 * stay untrusted, as on a panel.
 *
 * GeckoView asks the host before HA's page may autoplay even a muted video (content permission
 * `PERMISSION_AUTOPLAY_INAUDIBLE`). A host that trusted nothing answered "prompt", Gecko kept the live camera's HLS
 * video paused and drew its click-to-play button over the card, which no panel shows: `picture-glance-camera-live`
 * failed every width once the device run judged live cameras (local run, 2026-12-02).
 */
object RunTrust {
    fun trusts(url: String?, haOrigin: String): Boolean = TrustedPages.trusts(url, signedInBase = haOrigin, secureHosts = emptyList())
}
