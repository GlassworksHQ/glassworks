/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.fonts

import dev.glassworks.engine.vitro.fonts.WebFonts.MAX_DISK_BYTES
import java.io.File

/** The shared budget for sheets, fonts and validators. Called on the font loader only. */
internal object FontDiskBudget {
    /** Keeps the cache folder under [MAX_DISK_BYTES], dropping the files used longest ago. */
    fun trim(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > MAX_DISK_BYTES || f.name.endsWith(".part")) f.delete()
        }
    }

    /** Only a validated candidate may displace offline entries. The temporary file doesn't count twice. */
    fun makeRoom(dir: File, file: File, sizeBytes: Int, keep: Set<File>): Boolean {
        val others = dir.listFiles()?.filter { it.isFile && it != file && !it.name.endsWith(".part") }.orEmpty()
        var total = others.sumOf { it.length() } + sizeBytes
        if (others.sumOf { if (it in keep) it.length() else 0L } + sizeBytes > MAX_DISK_BYTES) return false
        for (f in others.filter { it !in keep }.sortedBy { it.lastModified() }) {
            if (total <= MAX_DISK_BYTES) break
            val size = f.length()
            // Only a file that's really gone makes room.
            if (f.delete()) total -= size
        }
        return total <= MAX_DISK_BYTES
    }
}
