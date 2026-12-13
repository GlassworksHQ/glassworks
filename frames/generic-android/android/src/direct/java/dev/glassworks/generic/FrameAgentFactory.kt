/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import dev.glassworks.frame.DeviceFrame
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.NoAgent

/**
 * Direct (GitHub / Kiln) build factory: wires [DeviceFrameAgent] on rooted `device` frames whose
 * Kiln boot patch ships the shared `frame-agent/` root helper (e.g. Mirror 1.1), and keeps [NoAgent]
 * on normal tablets, phones, and unrooted frames.
 */
internal object FrameAgentFactory {
    fun forFrame(frame: DeviceFrame?): FrameAgent =
        if (frame != null && frame.hasAgent) DeviceFrameAgent(frame.id) else NoAgent
}
