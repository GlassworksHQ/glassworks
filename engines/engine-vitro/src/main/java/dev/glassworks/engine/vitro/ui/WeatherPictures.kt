/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache

/** Only the cache owns bitmaps. A view can keep its key across frames, eviction and memory pressure. */
internal object WeatherPictures {
    const val MAX_SIDE = 256
    data class Key(val picture: String, val side: Int, val density: Int)

    private val images = object : LruCache<Key, Bitmap>(512 * 1024) {
        // Charge tiny pictures at least 1 KiB to bound the number of keys too.
        override fun sizeOf(key: Key, value: Bitmap) = maxOf(1024, value.allocationByteCount)
    }

    fun evictAll() = images.evictAll()

    fun get(key: Key, picture: HaWeatherSvg.Picture, context: Context): Bitmap {
        images.get(key)?.let { return it }
        val side = key.side
        val image = picture.svg.renderBitmap(context, side, side)
        // Exact pixels even when a preview canvas has a different density from the view.
        image.density = Bitmap.DENSITY_NONE
        images.put(key, image)
        return image
    }
}
