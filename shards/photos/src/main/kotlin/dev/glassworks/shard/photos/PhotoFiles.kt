/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.shard.HomeAssistantMedia
import java.io.File

internal object PhotoFiles {
    /**
     * Re-list so additions and removals take effect on the next slide. Never decode a partial file. [missing] hears why
     * there's nothing, and [count] how many photos there are to choose from.
     */
    fun <T> remote(
        media: HomeAssistantMedia, cache: File, folder: String, index: Int, missing: (Missing) -> Unit = {}, count: (Int) -> Unit = {}, decode: (File) -> T?,
    ): T? {
        val items = media.list(folder).sortedBy { it.title }
        count(items.size)
        if (items.isEmpty()) {
            missing(Missing.NoneInFolder)
            return null
        }
        val photo = items[index % items.size]
        val file = File.createTempFile("photo", ".tmp", cache)
        try {
            val ok = file.outputStream().use { media.copy(photo.id, it) }
            if (!ok) missing(Missing.NotFetched)
            return if (ok) decode(file).also { if (it == null) missing(Missing.Broken) } else null
        } finally {
            file.delete()
        }
    }

    /** Powers of two for BitmapFactory. Bound area even for panoramas and small panels. */
    fun sample(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Int {
        val budget = (screenWidth.toLong() * screenHeight).coerceIn(1L, 2_000_000L)
        var sample = 1
        fun side(n: Int) = (n.toLong() + sample - 1) / sample
        while (sample < (1 shl 29) && side(width) * side(height) > budget) sample *= 2
        return sample
    }
}
