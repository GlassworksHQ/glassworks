/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * Watches a root-agent [UsbComputers] on panels managed via Manage → Security: whenever a new computer asks to
 * connect over USB or Network ADB, invokes [onAsked] so the dashboard immediately moves back over Android's
 * "Allow USB debugging?" dialog without dismissing or denying the pending connection. Invokes [onCleared] once
 * the pending request disappears (approved or expired).
 */
internal class RootAdbCoverWatcher(
    private val askingToken: () -> String?,
    private val onAsked: () -> Unit,
    private val onCleared: () -> Unit = {},
    private val pollMs: Long = 300L,
) {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var lastSeen: String? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        thread = Thread({
            while (running) {
                val cur = runCatching { askingToken() }.getOrNull()
                if (cur != null && cur != lastSeen) {
                    lastSeen = cur
                    runCatching { onAsked() }
                } else if (cur == null && lastSeen != null) {
                    lastSeen = null
                    runCatching { onCleared() }
                }
                try {
                    Thread.sleep(pollMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "glassworks-root-adb-cover").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }
}
