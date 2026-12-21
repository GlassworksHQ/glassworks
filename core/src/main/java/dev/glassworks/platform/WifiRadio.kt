/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.app.admin.DevicePolicyManager
import android.content.Context

/** The Wi-Fi radio: the user's switch, and whether this app may turn it on. */
object WifiRadio {

    /** This app may switch Wi-Fi on: [PlatformApi.appCanEnableWifi] (Android 9 and older), or it is the device owner. */
    fun mayEnable(context: Context, platform: PlatformApi = Platform): Boolean {
        if (platform.appCanEnableWifi) return true
        val ctx = context.applicationContext
        return runCatching { ctx.getSystemService(DevicePolicyManager::class.java)?.isDeviceOwnerApp(ctx.packageName) }.getOrNull() == true
    }
}
