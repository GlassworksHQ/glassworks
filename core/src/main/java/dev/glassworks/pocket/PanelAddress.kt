/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.AuthRead

/** Whether the open home's sign-in may go to the wall panel's mode from the network the device is on ([PocketMode.choose]). */
internal object PanelAddress {
    /** A panel uses the original address even while Pocket is using a verified alternative. */
    fun mayUse(context: Context, homes: Homes): Boolean {
        val home = homes.current ?: return true
        val base = homes.reach(home)
        if (base?.startsWith("https://") == true || homes.signInState(home, base) == AuthRead.Absent) return true
        val net = HomeNetwork.now(context)
        // As in HomeTokens, a signed link alone can't authorize an HTTP refresh.
        return base != null && !(home.byLink && home.sure == net.which) &&
            HomeReach.mayCarry(home, base, HomeReach.seen(home, net), base)
    }

    /** It may not, and only for the network: at home it may. */
    fun needsHome(context: Context): Boolean {
        val homes = KioskPrefs(context).homes ?: return false
        return synchronized(Homes.lock) {
            val home = homes.current
            // A link signed in on this very network: being at home is what nobody has said yet.
            val byLinkHere = home?.byLink == true && home.sure == HomeNetwork.now(context).which
            !byLinkHere && !mayUse(context, homes)
        }
    }
}
