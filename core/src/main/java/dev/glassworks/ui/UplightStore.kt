/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration

/**
 * The last lights that some [Uplight]s baked, for as long as their screen is [open]: a page that was there a moment ago has its
 * light in its first frame. At most [MOST_BYTES], and nothing once it's closed or while memory is short. Main thread.
 */
class UplightStore(context: Context) {
    private val app = context.applicationContext
    private val lights = LinkedHashMap<Uplight.Key, Uplight.Baked>(8, 0.75f, true)
    private var generation = 0

    var open = false
        set(v) {
            if (field == v) return
            field = v
            if (v) app.registerComponentCallbacks(memory) else { app.unregisterComponentCallbacks(memory); clear() }
        }

    /** How many bytes of pictures it keeps (tests). */
    internal val keeps: Int get() = lights.values.sumOf { it.bytes }

    internal operator fun get(key: Uplight.Key): Uplight.Baked? = lights[key]

    /** Let a job finish after a page left, but never refill the store after closing settings or a memory warning. */
    internal fun writer(): ((Uplight.Baked) -> Boolean)? {
        if (!open) return null
        val started = generation
        return { light -> generation == started && put(light) }
    }

    private fun clear() {
        generation++
        lights.clear()
    }

    /** The light it has of the same kind stays: a lamp may be showing it. */
    private fun put(light: Uplight.Baked): Boolean {
        if (light.key in lights || light.bytes > MOST_BYTES) return false
        lights[light.key] = light
        val oldest = lights.values.iterator()
        var bytes = keeps
        // One that goes may still be on screen, so it isn't recycled here.
        while (bytes > MOST_BYTES) { bytes -= oldest.next().bytes; oldest.remove() }
        return true
    }

    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear() }
        override fun onConfigurationChanged(newConfig: Configuration) {}
        @Deprecated("Deprecated in Java") override fun onLowMemory() = clear()
    }

    companion object {
        /** Three of the largest lights. */
        internal const val MOST_BYTES = 3 * 4 * Uplight.MOST_PIXELS.toInt()
    }
}
