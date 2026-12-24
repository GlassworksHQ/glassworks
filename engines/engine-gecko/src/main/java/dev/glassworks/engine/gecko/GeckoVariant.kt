/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.content.Context

/**
 * The current engine: no [PageGuard], so pages load anything, as before #198. The legacy engine
 * (engines/engine-gecko-legacy) compiles this module's GeckoEngine.kt with its own GeckoVariant.kt instead.
 */
internal object GeckoVariant {
    /** Shown after the engine's version on the Manage page. */
    const val LABEL = ""

    /** Engine.lockedDown: only the legacy engine says it is frozen and held to Home Assistant (#29). */
    const val LOCKED_DOWN = false

    fun guard(logTag: String): PageGuard? = null

    /** Prefs for this panel's own hardware: none here. */
    fun devicePrefs(context: Context, logTag: String): Map<String, Any> = emptyMap()

    /** The runtime is up. Nothing more here: GeckoView's own MemoryController is enough where RAM isn't this short (#684). */
    fun runtimeStarted(logTag: String) {}
}
