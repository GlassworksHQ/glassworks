/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.icons

import dev.glassworks.web.HaPageData
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The icons read out of a Home Assistant's icon sets (#3350), one file each in [dir] (`HaPageData.ICONS_CACHE`), so a panel
 * reads a set once. The factory reset and a sign-out remove the folder. Off the main thread.
 */
internal class IconSetStore(private val dir: File) {
    /** The [icons] by their full name (`phu:ard`), the last used first, and the script each set came from ([scripts], by prefix). */
    class Kept(val icons: Map<String, SetIcon> = emptyMap(), val scripts: Map<String, String> = emptyMap())

    private val epoch = HaPageData.warmStartEpoch

    /** What is kept for the Home Assistant at [base]; nothing for a file that isn't whole. */
    fun load(base: String): Kept = runCatching {
        val o = JSONObject(file(base).readText())
        val icons = o.getJSONObject("icons")
        val scripts = o.getJSONObject("scripts")
        Kept(
            icons.keys().asSequence().associateWith { name ->
                icons.getJSONArray(name).let { SetIcon(it.getString(0), number(it, 1), number(it, 2), number(it, 3), number(it, 4)) }
            },
            scripts.keys().asSequence().associateWith { scripts.getString(it) },
        )
    }.getOrDefault(Kept())

    /** Keeps the first [MAX_ICONS] of [kept], as many as [MAX_CHARS] hold. Nothing after a sign-out since this was made. */
    fun save(base: String, kept: Kept) {
        val icons = JSONObject()
        var room = MAX_CHARS
        for ((name, icon) in kept.icons.entries.take(MAX_ICONS)) {
            room -= icon.path.length + name.length
            if (room < 0) break
            icons.put(name, JSONArray().put(icon.path).put(icon.x.toDouble()).put(icon.y.toDouble()).put(icon.width.toDouble()).put(icon.height.toDouble()))
        }
        val text = JSONObject().put("icons", icons).put("scripts", JSONObject(kept.scripts)).toString()
        synchronized(HaPageData.warmStartLock) {
            if (epoch != HaPageData.warmStartEpoch) return
            runCatching {
                dir.mkdirs()
                val temporary = File(dir, "${file(base).name}.tmp")
                temporary.writeText(text)
                if (!temporary.renameTo(file(base))) temporary.delete()
            }
        }
    }

    private fun number(a: JSONArray, at: Int) = a.getDouble(at).toFloat()

    private fun file(base: String) =
        File(dir, MessageDigest.getInstance("SHA-256").digest(base.toByteArray()).take(16).joinToString("") { "%02x".format(it) } + ".json")

    companion object {
        const val MAX_ICONS = 500
        const val MAX_CHARS = 2 shl 20
    }
}
