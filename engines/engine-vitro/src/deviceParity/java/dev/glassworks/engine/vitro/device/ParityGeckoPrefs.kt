/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * The Gecko prefs DeviceParityRun's engine adds over the app's: one engine draws both sides, HA's page and Vitro's
 * hand-off, so each pref is the same on both.
 */
object ParityGeckoPrefs {
    val PREFS: Map<String, Any> = mapOf(
        // HA's page on GeckoView's software 2D canvas (DeviceParityRun says why, where it makes the engine).
        "gfx.canvas.accelerated" to false,
    )
}
