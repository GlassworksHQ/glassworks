/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.admin.DeviceAdminReceiver

/**
 * Device admin with only the "force-lock" policy, used to switch the screen off immediately
 * (DevicePolicyManager.lockNow()). Optional; activate with
 *   adb shell dpm set-active-admin sh.edm.s1kiosk/.AdminReceiver
 * and deactivate with the `--ez remove_admin true` intent extra (required before uninstalling).
 */
open class AdminReceiver : DeviceAdminReceiver()
