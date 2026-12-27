/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.annotation.TargetApi
import android.net.RouteInfo
import android.os.Build

/** What a VPN says of where it leads. */
internal object VpnRoutes {
    /** Whether what [route] is for goes through the VPN. From Android 13 one may also be for addresses it leaves out. */
    fun leadsThrough(route: RouteInfo): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || Api33.leadsThrough(route)

    /** In a class of its own: Android 10 can't verify one that calls this. */
    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun leadsThrough(route: RouteInfo): Boolean = route.type == RouteInfo.RTN_UNICAST
    }
}
