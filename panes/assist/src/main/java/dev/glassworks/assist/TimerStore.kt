/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.content.Context
import android.util.AtomicFile
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.pane.PanelTimer
import dev.glassworks.platform.Platform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** A panel's own countdowns, outside settings and backups. Names leave the file when the timer ends. */
internal class TimerStore(file: File, private val boot: () -> String?, private val wall: () -> Long) {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, "assist-timers"),
        {
            Platform.bootCount(context)?.toString()
                ?: runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()
        },
        System::currentTimeMillis,
    )

    private val record = AtomicFile(file)
    private val thisBoot by lazy { boot().orEmpty() }

    data class Saved(val timers: List<PanelTimer>, val ended: List<String>)

    fun read(now: Long): Saved? = try {
        val data = JSONObject(String(record.readFully(), Charsets.UTF_8))
        // Within a boot, even across an app restart, setting the clock must not move a deadline.
        val sameBoot = thisBoot.isNotEmpty() && thisBoot == data.getString("boot")
        val shift = if (sameBoot) 0L else now - wall() + data.getLong("offset")
        val timers = data.getJSONArray("timers")
        val ended = data.getJSONArray("ended")
        Saved(
            List(timers.length()) { i ->
                val item = timers.getJSONObject(i)
                val left = item.getInt("left")
                // A panel can start with an unset clock. Never add time beyond the last known remainder.
                val end = if (item.has("end")) minOf(item.getLong("end") + shift, now + left * 1000L) else null
                PanelTimer(item.getString("id"), item.getString("name"), item.getInt("total"), left, end != null, end)
            },
            List(ended.length()) { ended.getString(it) },
        )
    } catch (_: FileNotFoundException) {
        null
    } catch (_: Exception) {
        EspHomeLog.w("Could not read saved timers")
        null
    }

    fun save(now: Long, timers: Collection<PanelTimer>, ended: Collection<String>) {
        runCatching {
            val items = JSONArray()
            for (t in timers) {
                items.put(JSONObject().put("id", t.id).put("name", t.name).put("total", t.totalSeconds)
                    .put("left", t.secondsLeft).put("end", t.endsAt))
            }
            val data = JSONObject().put("boot", thisBoot).put("offset", wall() - now)
                .put("timers", items).put("ended", JSONArray(ended))
            val output = record.startWrite()
            try {
                output.write(data.toString().toByteArray(Charsets.UTF_8))
                record.finishWrite(output)
            } catch (e: Exception) {
                record.failWrite(output)
                throw e
            }
        }.onFailure { EspHomeLog.w("Could not save timers") }
    }
}
