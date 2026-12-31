/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import dev.glassworks.KioskPrefs
import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.dashboard.OutlineArt
import kotlin.math.min

/**
 * A dashboard in small, for the stack to hold up (#1878): its opening view as Home Assistant lays it out on this screen
 * ([OutlineArt]), without anything it shows. The real one is only there once it opens. Main thread.
 */
class DashboardSketch(private val context: Context) {
    private data class Key(val name: String, val outline: DashboardOutline, val look: HomeLook?, val sidebar: Boolean, val screen: Triple<Int, Int, Float>)

    // Only the current and previous pictures, even after visiting every dashboard in a long list.
    private val made = android.util.LruCache<Key, Bitmap>(2)
    private val zoom by lazy { KioskPrefs(context).zoom }

    /** They're drawn anew when somebody comes back. */
    fun letGo() = made.evictAll()

    /**
     * The one called [name], in the screen's proportions, at most half its size and 720 px on the long edge. Without an
     * [outline], one that says nothing of what's on it; without a [look], in Home Assistant's own colors.
     */
    fun of(name: String, outline: DashboardOutline? = null, look: HomeLook? = null, sidebar: Boolean = false): Bitmap {
        // Asked for each time: the panel may have turned since.
        val m = context.resources.displayMetrics
        val key = Key(name, outline ?: DashboardOutline.STAND_IN, look, sidebar, Triple(m.widthPixels, m.heightPixels, m.density))
        return made.get(key) ?: run {
            val screen = HomeScreen.of(context, zoom)
            val scale = min(0.5f, 720f / maxOf(m.widthPixels, m.heightPixels))
            val w = (m.widthPixels * scale).toInt().coerceAtLeast(1)
            val h = (m.heightPixels * scale).toInt().coerceAtLeast(1)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                val wide = screen.width.coerceAtLeast(1).toFloat()
                val c = Canvas(it)
                c.scale(w / wide, w / wide)
                OutlineArt(context, name, key.outline, look ?: HomeLook.of(null, null, screen.night), sidebar).draw(c, wide, h * wide / w)
                made.put(key, it)
            }
        }
    }
}
