/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

internal class CameraTalk(
    private val muted: () -> Boolean,
    private val pause: ((Boolean) -> Unit) -> Unit,
    private val resume: () -> Unit,
) {
    val held: Boolean get() = false
    fun acquire(ready: (Boolean) -> Unit): () -> Unit {
        ready(true)
        return {}
    }
}
