/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.content.Context
import android.util.AtomicFile
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.pane.PanelTimer
import dev.glassworks.platform.Platform
import dev.glassworks.settings.ResetFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Until a rebooted panel gets the time, keep both the provisional countdown and the original deadline. */
internal data class WallDeadline(val savedAt: Long, val end: Long)

internal class Countdown(
    var timer: PanelTimer,
    var pending: Boolean = false,
    var silenced: Boolean = false,
    var awaitingClock: WallDeadline? = null,
    /** Wall clock of a paused timer's last change, or null when that isn't known ([restsSince]). */
    var pausedAt: Long? = null,
) {
    val paused get() = timer.endsAt == null

    /**
     * Since when this paused timer rests, or null while the clock isn't set. A time that isn't known (an older app's file)
     * or can't be right (from before the clock was set, or from a clock that ran ahead) becomes [wall]: it starts over.
     */
    fun restsSince(wall: Long): Long? {
        if (wall < CLOCK_SET) return null
        return pausedAt?.takeIf { it in CLOCK_SET..wall } ?: wall
    }

    /** Only a deadline restored with an unset clock can move, and then only once. */
    fun adjustClock(now: Long, wall: Long): Boolean {
        val deadline = awaitingClock ?: return false
        if (wall < deadline.savedAt) return false
        timer = timer.copy(endsAt = minOf(checkNotNull(timer.endsAt), now + deadline.end - wall))
        awaitingClock = null
        return true
    }

    fun snapshot(now: Long): PanelTimer {
        val end = timer.endsAt ?: return timer
        return timer.copy(secondsLeft = ((end - now + 999) / 1000).coerceAtLeast(0).toInt())
    }
}

/** 2020. A panel without a battery for its clock starts years before. */
private const val CLOCK_SET = 1_577_836_800_000L

/** A panel's own countdowns, outside settings and backups. Names leave the file after delivery. */
internal class TimerStore(file: File, private val boot: () -> String?, private val wall: () -> Long) {
    constructor(context: Context) : this(
        ResetFiles.timers(context),
        {
            Platform.bootCount(context)?.toString()
                ?: runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()
        },
        System::currentTimeMillis,
    )

    private val record = AtomicFile(file)
    private val thisBoot by lazy { boot().orEmpty() }

    data class Saved(val timers: List<Countdown>, val ended: List<String>)

    fun wallTime() = wall()

    fun read(now: Long): Saved? = try {
        val data = JSONObject(String(record.readFully(), Charsets.UTF_8))
        // Within a boot, even across an app restart, setting the clock must not move a deadline.
        val sameBoot = thisBoot.isNotEmpty() && thisBoot == data.getString("boot")
        val time = wall()
        val offset = data.getLong("offset")
        val shift = if (sameBoot) 0L else now - time + offset
        val savedAt = data.optLong("savedAt", 0)
        val timers = data.getJSONArray("timers")
        val ended = data.getJSONArray("ended")
        Saved(
            List(timers.length()) { i ->
                val item = timers.getJSONObject(i)
                val left = item.getInt("left")
                // A panel can start with an unset clock. Never add time beyond the last known remainder.
                val oldEnd = if (item.has("end")) item.getLong("end") else null
                val awaiting = when {
                    item.has("wallEnd") -> WallDeadline(item.getLong("savedAt"), item.getLong("wallEnd"))
                    !sameBoot && time < savedAt && oldEnd != null -> WallDeadline(savedAt, oldEnd + offset)
                    else -> null
                }
                val end = when {
                    oldEnd == null -> null
                    !sameBoot && awaiting != null -> now + left * 1000L
                    else -> minOf(oldEnd + shift, now + left * 1000L)
                }
                Countdown(
                    PanelTimer(item.getString("id"), item.getString("name"), item.getInt("total"), left, end != null, end),
                    item.optBoolean("pending"), item.optBoolean("silenced"), awaiting,
                    if (item.has("pausedAt")) item.getLong("pausedAt") else null,
                )
            },
            List(ended.length()) { ended.getString(it) },
        )
    } catch (_: FileNotFoundException) {
        null
    } catch (_: Exception) {
        EspHomeLog.w("Could not read saved timers")
        null
    }

    fun save(now: Long, timers: Collection<Countdown>, ended: Collection<String>) {
        runCatching {
            val items = JSONArray()
            for (entry in timers) {
                val t = entry.snapshot(now)
                items.put(JSONObject().put("id", t.id).put("name", t.name).put("total", t.totalSeconds)
                    .put("left", t.secondsLeft).put("end", t.endsAt)
                    .put("pending", entry.pending).put("silenced", entry.silenced)
                    .put("savedAt", entry.awaitingClock?.savedAt).put("wallEnd", entry.awaitingClock?.end)
                    .put("pausedAt", entry.pausedAt))
            }
            val time = wall()
            val data = JSONObject().put("boot", thisBoot).put("savedAt", time).put("offset", time - now)
                .put("timers", items).put("ended", JSONArray(ended))
            ResetFiles.write {
                val output = record.startWrite()
                var written = false
                try {
                    output.write(data.toString().toByteArray(Charsets.UTF_8))
                    record.finishWrite(output)
                    written = true
                } finally {
                    // The file from before stays.
                    if (!written) record.failWrite(output)
                }
            }
        }.onFailure { EspHomeLog.w("Could not save timers") }
    }
}
