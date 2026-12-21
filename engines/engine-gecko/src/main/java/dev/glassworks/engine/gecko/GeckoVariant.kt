/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

/**
 * The engine has one variant: no [PageGuard], so pages load anything.
 */
internal object GeckoVariant {
    /** Shown after the engine's version on the Manage page. */
    const val LABEL = ""

    /** Engine.lockedDown: this engine is not frozen or held to Home Assistant (#29). */
    const val LOCKED_DOWN = false

    fun guard(logTag: String): PageGuard? = null

    /** The runtime is up. Nothing more here: GeckoView's own MemoryController is enough where RAM isn't this short (#684). */
    fun runtimeStarted(logTag: String) {}
}
