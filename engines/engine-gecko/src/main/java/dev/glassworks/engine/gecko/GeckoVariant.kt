/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.content.Context
import android.util.Log
import org.mozilla.geckoview.GeckoPreferenceController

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

    /**
     * Prefs for this panel's own hardware.
     *
     * Panels whose vendor ROM sets `debug.hwui.use_partial_updates=false` (e.g. Rockchip RK3326-S / Mali-G31 `g2p0`
     * on Shelly Wall Display X2i) turn HWUI partial redraws off because the EGL driver's `EGL_KHR_partial_update`
     * corrupts partial-updated tiles/frames (1024 px solid black strips on fast flings). GeckoView's WebRender ignores
     * that HWUI property and uses partial present anyway, so we turn WebRender partial present off to match.
     */
    fun devicePrefs(context: Context, logTag: String): Map<String, Any> {
        val raw = systemProperty(HWUI_PARTIAL_UPDATES)
        return partialUpdatePrefs(raw).also {
            if (it.isNotEmpty()) {
                Log.i(logTag, "HWUI partial updates are off ($HWUI_PARTIAL_UPDATES=${raw?.trim()}): disabling WebRender partial present")
            }
        }
    }

    internal const val HWUI_PARTIAL_UPDATES = "debug.hwui.use_partial_updates"

    internal fun partialUpdatePrefs(hwuiPartialUpdates: String?): Map<String, Any> {
        val v = hwuiPartialUpdates?.trim()?.lowercase(java.util.Locale.ROOT)
        return if (v == "false" || v == "0") {
            mapOf(
                "gfx.webrender.max-partial-present-rects" to 0,
                "gfx.webrender.allow-partial-present-buffer-age" to false,
            )
        } else {
            emptyMap()
        }
    }

    private fun systemProperty(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, name) as? String
    }.getOrNull()

    /** Which hosts Gecko treats as secure contexts, while it runs. Null in the legacy engine, which stays with the ones it started with. */
    fun secureHosts(logTag: String): SecureHosts? = LiveSecureHosts(logTag)

    /** The runtime is up. Nothing more here: GeckoView's own MemoryController is enough where RAM isn't this short (#684). */
    fun runtimeStarted(logTag: String) {}
}

/**
 * Only ever Gecko's default values, as the prefs file sets them. A user value goes into the profile, is there again at
 * every start, and counts for more than the file: hosts the app has long left would stay on the list.
 */
private class LiveSecureHosts(private val logTag: String) : SecureHosts {
    override fun allow(list: String, done: (problem: Throwable?) -> Unit) {
        GeckoPreferenceController.setGeckoPref(SecureHosts.PREF, list, GeckoPreferenceController.PREF_BRANCH_DEFAULT)
            .accept({ check(list, mayClear = true, done) }, { done(it ?: IllegalStateException("not set")) })
    }

    /** What Gecko goes by now is [list], and nothing is left that would count for more than the file. */
    private fun check(list: String, mayClear: Boolean, done: (Throwable?) -> Unit) {
        GeckoPreferenceController.getGeckoPref(SecureHosts.PREF).accept({ p ->
            when {
                p?.hasUserChangedValue == true -> if (mayClear) clear({ check(list, mayClear = false, done) }, done) else done(IllegalStateException("the profile's value stays"))
                (p?.value as? String).orEmpty() == list -> done(null)
                else -> done(IllegalStateException("Gecko has another list"))
            }
        }, { done(it ?: IllegalStateException("not read")) })
    }

    override fun clearSaved() {
        GeckoPreferenceController.getGeckoPref(SecureHosts.PREF).accept(
            { p -> if (p?.hasUserChangedValue == true) clear({}, { Log.w(logTag, "Secure hosts in Gecko's profile not cleared", it) }) },
            { Log.w(logTag, "Secure hosts in Gecko's profile not read", it) },
        )
    }

    private fun clear(then: () -> Unit, failed: (Throwable) -> Unit) {
        Log.w(logTag, "Gecko's profile has secure hosts of its own; clearing them, the app's settings decide")
        GeckoPreferenceController.clearGeckoUserPref(SecureHosts.PREF).accept({ then() }, { failed(it ?: IllegalStateException("not cleared")) })
    }
}
