/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.NoAgent
import dev.glassworks.manage.AppManage
import java.io.File

/** No root frame agent: GlassHouse runs as an ordinary app, so there is nothing to talk to. */
internal object FrameAgentFactory {
    @Suppress("UNUSED_PARAMETER")
    fun forFrame(frame: DeviceFrame?, filesDir: File? = null): FrameAgent = NoAgent
    @Suppress("UNUSED_PARAMETER")
    fun manageOwn(agent: FrameAgent): AppManage.Own = AppManage.Own()
}