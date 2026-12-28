/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * A view that runs an endless animation of its own, such as a marquee. [holdStill] puts it back where the animation
 * starts and keeps it there from then on.
 *
 * Only the device parity run calls it (engine-vitro's androidTest, `DeviceParityRun`), right before each capture. Its
 * web probe cancels the endless CSS animations on HA's page at the same point (`freeze` in
 * `tools/vitro-parity/lib/devicepage.mjs`), which leaves each element where it stands without its animation, and stops
 * HA's own `ha-marquee-text` at its start (Bubble Card's name line and the clock's date line are the views here). A
 * capture of a moment in a loop is never the same twice, so without this the run could never judge such a card.
 */
internal interface HoldsStill {
    fun holdStill()

    /** Holds an endless marquee at [ms] into its scroll loop when supported (0 = start, #4025). */
    fun holdStillAt(ms: Long) = holdStill()
}
