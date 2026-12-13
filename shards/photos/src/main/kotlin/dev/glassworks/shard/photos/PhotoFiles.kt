/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.shard.MediaPhotos
import java.io.File

internal object PhotoFiles {
    /** Only this app's Pictures folder. Never follow a link outside it or into another shard. */
    fun local(pictures: File, folder: String, index: Int): File? {
        val root = pictures.canonicalFile
        val dir = File(root, folder).canonicalFile
        if (dir != root && !dir.startsWith(root)) return null
        val files = dir.listFiles()?.filter {
            it.extension.lowercase() in extensions && it.isFile && it.canonicalFile.parentFile == dir
        }?.sortedBy { it.name }.orEmpty()
        return if (files.isEmpty()) null else files[index % files.size]
    }

    private val extensions = setOf("jpg", "jpeg", "png", "webp")

    /** Re-list so additions and removals take effect on the next slide. Never decode a partial file. */
    fun <T> remote(media: MediaPhotos, cache: File, folder: String, index: Int, decode: (File) -> T?): T? {
        val items = media.list(folder).sortedBy { it.title }
        if (items.isEmpty()) return null
        val photo = items[index % items.size]
        val file = File.createTempFile("photo", ".tmp", cache)
        try {
            val ok = file.outputStream().use { media.copy(photo.id, it) }
            return if (ok) decode(file) else null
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
