/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import dev.glassworks.engine.PageHost

internal class CameraTalkPage(private val host: PageHost) {
    fun setActive(active: Boolean) {}
    fun setResumed(resumed: Boolean) {}
}

/** Optional audio return on a More Info player. Main thread. Stop completes after recorder teardown. */
interface CameraMicrophone {
    enum class State { OFF, CONNECTING, ON, DENIED, FAILED }
    fun start(state: (State) -> Unit, level: (Float) -> Unit)
    fun stop(stopped: () -> Unit)
}

internal class CameraTalk(
    private val permission: ((Boolean) -> Unit) -> Unit,
    private val acquire: ((Boolean) -> Unit) -> () -> Unit,
    private val watchMute: (() -> Unit) -> () -> Unit,
    private val render: (CameraMicrophone.State, Float) -> Unit,
) {
    fun attach(microphone: CameraMicrophone?) {}
    fun toggle() {}
    fun stop() {}
    fun close() {}
}
