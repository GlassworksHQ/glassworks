/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.glassworks.engine.vitro.data.HaLocale

/**
 * Registers the application-level callbacks owned by a `VitroPage` (activity foreground/destroy lifecycle, locale/zone
 * notifications, and the memory-trim callbacks of [VitroImageCache] and [KeptViews]) and returns a single
 * unregistration handle for `dispose()`.
 */
internal object VitroPageCallbacks {
    fun register(
        activity: Activity,
        onShown: (Boolean) -> Unit,
        onResumed: (Boolean) -> Unit,
        onDestroyed: () -> Unit,
        kept: KeptViews,
        onLocaleChanged: () -> Unit = {},
    ): () -> Unit {
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(a: Activity) { if (a === activity) onDestroyed() }
            override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(a: Activity) { if (a === activity) onShown(true) }
            override fun onActivityResumed(a: Activity) { if (a === activity) onResumed(true) }
            override fun onActivityPaused(a: Activity) { if (a === activity) onResumed(false) }
            override fun onActivityStopped(a: Activity) { if (a === activity) onShown(false) }
            override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) {}
        }
        val app = activity.application
        app.registerActivityLifecycleCallbacks(lifecycle)
        val stopTrim = VitroImageCache.registerTrim(app, kept::lowMemory)
        HaLocale.addListener(onLocaleChanged)
        return {
            HaLocale.removeListener(onLocaleChanged)
            app.unregisterActivityLifecycleCallbacks(lifecycle)
            stopTrim()
            kept.stop()
        }
    }
}
