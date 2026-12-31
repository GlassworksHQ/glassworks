/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Android's animator duration scale, which "Remove animations" sets to 0 (HA's `prefers-reduced-motion: reduce`).
 *
 * A read goes through the settings provider: a lock, a system property and a float parse when its cache holds the
 * value, a Binder call into system_server when it doesn't (any global setting written since clears it). A view that
 * animates in its onDraw reads it as its frame loop starts, never for each frame. Main thread.
 */
internal object AnimatorScale {
    /** The read itself; a test puts a counting one here. A failed read counts as animations on, as it always has. */
    internal var reader: (Context) -> Float = { context ->
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
    }

    /** Whether animations run now: any scale but 0. */
    fun animating(context: Context): Boolean = reader(context) != 0f

    /** Runs [changed] on the main thread each time the setting is written, until the handle this returns is called. */
    fun follow(context: Context, changed: () -> Unit): () -> Unit {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        val resolver = context.contentResolver
        runCatching { resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer) }
        return { runCatching { resolver.unregisterContentObserver(observer) } }
    }
}
