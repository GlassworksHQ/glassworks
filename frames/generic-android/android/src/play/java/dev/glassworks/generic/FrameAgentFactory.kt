/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.NoAgent
import java.io.File

/**
 * Google Play build stub: returns [NoAgent] so zero root-agent, `setprop`, or self-update bytecode
 * is ever compiled into the Play AAB (`dev.glassworks.play`).
 */
internal object FrameAgentFactory {
    fun forFrame(frame: DeviceFrame?, filesDir: File? = null): FrameAgent = NoAgent
}
