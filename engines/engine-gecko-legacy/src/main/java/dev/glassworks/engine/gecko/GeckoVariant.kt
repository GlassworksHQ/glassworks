/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.content.Context
import dev.glassworks.engine.gecko.legacy.GpuPrefs
import dev.glassworks.engine.gecko.legacy.Lockdown
import dev.glassworks.engine.gecko.legacy.MemoryPressure

/**
 * The legacy engine (#198): engine-gecko's GeckoEngine.kt, compiled against the frozen GeckoView 144, takes this
 * file in place of engine-gecko's GeckoVariant.kt. Pages load only the panel's Home Assistant ([Lockdown]).
 */
internal object GeckoVariant {
    const val LABEL = " (legacy, Home Assistant only)"

    /** Engine.lockedDown (#29), declared here rather than read from [guard]: a guard alone doesn't mean frozen. */
    const val LOCKED_DOWN = true

    fun guard(logTag: String): PageGuard? = Lockdown(logTag)

    /** Prefs for this panel's own graphics chip ([GpuPrefs], #3963): none on nearly every one. */
    fun devicePrefs(context: Context, logTag: String): Map<String, Any> = GpuPrefs(logTag).forThisDevice(context)

    /** Pages are held to the origin the engine started with ([Lockdown]), so a new address needs a restart anyway. */
    fun secureHosts(logTag: String): SecureHosts? = null

    /** The runtime is up, on the main thread: Gecko hears of low memory for as long as it lasts ([MemoryPressure], #684). */
    fun runtimeStarted(logTag: String) = MemoryPressure.forThisProcess(logTag).start()
}
