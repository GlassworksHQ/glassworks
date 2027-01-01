/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.NoAgent
import dev.glassworks.manage.AppManage
import dev.glassworks.screen.PresenceSource
import java.io.File

/**
 * Google Play build stub: returns [NoAgent] and an empty [AppManage.Own] so zero root-agent,
 * Network ADB, `setprop`, or self-update bytecode is ever compiled into the Play AAB (`dev.glassworks.play`).
 */
internal object FrameAgentFactory {
    fun forFrame(frame: DeviceFrame?, filesDir: File? = null): FrameAgent = NoAgent
    fun presenceFor(frame: DeviceFrame?): PresenceSource? = null
    fun manageOwn(agent: FrameAgent): AppManage.Own = AppManage.Own()
}
