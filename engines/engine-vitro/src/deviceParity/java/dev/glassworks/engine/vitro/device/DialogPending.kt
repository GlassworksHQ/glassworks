/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View
import dev.glassworks.engine.vitro.cards.CameraTalkRow
import dev.glassworks.engine.vitro.cards.MoreInfoSheet

/**
 * How much a Vitro More Info sheet is still loading (VitroDump's `dialogPending`, which DeviceParityRun waits on, as the
 * web probe counts HA's dialog's): its [spinners] showing (an update's release notes, #1691), and its entity's state
 * words still on their way ([MoreInfoSheet.wordsPending], #1723: an update outside the screen's dashboard read "On" until
 * they came, where HA's dialog reads "Update available"). Apart so a unit test on the computer checks it too.
 */
object DialogPending {
    /**
     * Whether [spinner] says the sheet is loading. The one in a camera's Talk button doesn't: it is what connecting looks
     * like, and stays for as long as that lasts (#3967; lib/devicepage.mjs leaves HA's out the same way).
     */
    fun loading(spinner: View): Boolean = generateSequence(spinner.parent) { it.parent }.none { it is CameraTalkRow }

    fun count(spinners: Int, sheet: MoreInfoSheet?): Int = spinners + if (sheet?.wordsPending == true) 1 else 0
}
