/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.provisioning

import dev.glassworks.frame.Frame
import dev.glassworks.frame.friendlyName
import dev.glassworks.platform.AppBuild
import dev.glassworks.platform.Platform

/**
 * What the device says about itself over Improv (`RPC_REQUEST_INFO`): firmware (the app's name), version, chip and name.
 * The name is its friendly name, as Home Assistant shows it.
 */
object ImprovIdentity {
    /** Over BLE. The chip field is the maker, the model and `Build.HARDWARE`: "Aqara Panel Hub S1 Plus/sun50iw10p1". */
    fun ble(frame: Frame, build: AppBuild): List<String> =
        listOf(build.product, build.versionName, "${frame.hardware.manufacturer} ${frame.hardware.model}/${Platform.hardware}", frame.friendlyName())

    /** Over the adb socket (Improv serial). The chip field is the frame's chip: "Allwinner A133". */
    fun serial(frame: Frame, build: AppBuild): List<String> = listOf(build.product, build.versionName, frame.hardware.chip, frame.friendlyName())
}
