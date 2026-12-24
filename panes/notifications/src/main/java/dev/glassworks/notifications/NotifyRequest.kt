/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads one call of the `notify` action (#118): `message`, `title` and `data`, the shape of the HA
 * Companion app's `notify.mobile_app_*`.
 *
 * Home Assistant makes every ESPHome action argument required (2026.11, `esphome/manager.py`
 * `_async_register_service`), so the optional fields travel in one argument, `data`, as a JSON
 * object. Empty `data` and `{}` both mean none. The keys are Companion's:
 *
 * | Key | Meaning |
 * |---|---|
 * | `tag` | Replaces the notification with the same tag. With `message: clear_notification`, closes it |
 * | `priority` | `low`, `normal`, `high`, `critical` (also Android's `high`/`normal`). iOS's `push.interruption-level` when there is no `priority` |
 * | `image` | A path or URL on the panel's own Home Assistant (`/api/camera_proxy/camera.porch`) |
 * | `entity_id` | A camera (`camera.porch`), when there is no `image` (Companion's iOS camera key). On a live activity, any entity: More Info opens it, and a camera also gives the snapshot |
 * | `actions` | Up to 3 of `{"action": id, "title": words, "uri": path}` |
 * | `sound` | `chime`, `doorbell`, `alert` or `none`. Default: from the priority |
 * | `timeout` | Seconds until it closes by itself |
 * | `url` | A dashboard view on the panel's own Home Assistant, opened full screen |
 * | `sticky` | Tapping an action leaves it open |
 * | `size` | `full` (the default) or `half`: how much of the screen the views take (#230; half is drawn full for now) |
 * | `live_update` | `true` with a `tag`: a live activity, a badge that the same tag updates in place (the keys below are its own). Ignored on a `critical` one |
 * | `progress`, `progress_max` | Numbers (or numeric strings, from a template), both or neither: the badge's ring and the bar |
 * | `chronometer`, `when`, `when_relative` | A clock: `when` is Unix seconds, or seconds from now with `when_relative`. In the future it counts down and stops at 0:00, in the past it counts up |
 * | `critical_text` | A short chip (20 characters) shown when there is no clock |
 *
 * On a live activity `url` opens when its expanded card is tapped, not by itself, `sound` defaults to `none`, and
 * `timeout` counts from the last update; without one, a countdown ends 10 minutes after it ran out and any other
 * activity 8 hours after its last update.
 *
 * Other keys are ignored, so a script written for a phone (`channel`, `color`, `ttl`, …) still
 * works. A mistake throws [IllegalArgumentException] in plain words; the action's handler lets it
 * through, and Home Assistant shows it to whoever ran the script.
 */
object NotifyRequest {
    /** Companion's word for "close the notification with this tag". */
    const val CLEAR = "clear_notification"
    const val MAX_ACTIONS = 3
    const val MAX_TITLE = 200
    const val MAX_MESSAGE = 2000
    /** A day: longer than that is a mistake, not a timeout. */
    const val MAX_TIMEOUT_S = 86_400
    private val ENTITY_ID = Regex("[a-z0-9_]+\\.[a-z0-9_]+")

    /**
     * [haBase] is the panel's Home Assistant origin, which every link must be on. [wallMs] is the wall clock now, for a
     * live activity's `when`: the result holds only an offset from now, because the store counts on its own time.
     */
    fun parse(message: String, title: String, data: String, haBase: String?, wallMs: Long = System.currentTimeMillis()): NotifyCommand {
        val d = parseData(data)
        val tag = text(d, "tag")
        if (message.trim() == CLEAR) {
            requireNotNull(tag) { "clear_notification needs a tag in data" }
            return NotifyCommand.Clear(tag)
        }
        val t = title.trim()
        val m = message.trim()
        require(t.isNotEmpty() || m.isNotEmpty()) { "a notification needs a title or a message" }

        val priority = priority(d)
        // A critical alert is never reduced to a badge: live_update is ignored on it, a misspelled one too.
        val critical = priority == Priority.CRITICAL
        val liveUpdate = if (critical) d.has("live_update") else flag(d, "live_update")
        val live = if (liveUpdate && !critical) {
            if (tag == null) throw IllegalArgumentException("a live activity needs a tag in data, so the next update finds it")
            live(d, wallMs)
        } else {
            null
        }
        val sound = d.optString("sound", "").trim().takeIf { it.isNotEmpty() }?.let {
            Sound.parse(it) ?: throw IllegalArgumentException(
                "unknown sound '$it'; the panel has ${Sound.entries.joinToString { s -> s.id }}",
            )
        } ?: if (live != null) Sound.NONE else Sound.default(priority)

        return NotifyCommand.Post(
            Notification(
                title = clip(t, MAX_TITLE),
                message = clip(m, MAX_MESSAGE),
                tag = tag,
                priority = priority,
                image = image(d, haBase, anyEntity = liveUpdate),
                actions = actions(d, haBase),
                sound = sound,
                timeoutS = timeout(d),
                url = link(d, "url", haBase),
                sticky = d.optBoolean("sticky", false),
                size = size(d),
                live = live,
            ),
        )
    }

    private fun parseData(data: String): JSONObject {
        val s = data.trim()
        if (s.isEmpty()) return JSONObject()
        return try {
            JSONObject(s)
        } catch (e: JSONException) {
            throw IllegalArgumentException("data must be a JSON object, like {\"tag\": \"door\"}")
        }
    }

    private fun priority(d: JSONObject): Priority {
        val raw = d.optString("priority", "").trim().takeIf { it.isNotEmpty() }
            ?: d.optJSONObject("push")?.optString("interruption-level", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Priority.NORMAL
        return Priority.parse(raw) ?: throw IllegalArgumentException(
            "unknown priority '$raw'; use low, normal, high or critical",
        )
    }

    private fun image(d: JSONObject, haBase: String?, anyEntity: Boolean): String? {
        link(d, "image", haBase)?.let { return it }
        val entity = text(d, "entity_id") ?: return null
        // A live activity names any entity (for More Info); only a camera gives a picture.
        val path = HaUrls.cameraProxy(entity)
            ?: if (anyEntity) return null else throw IllegalArgumentException("entity_id must be a camera, like camera.porch")
        return HaUrls.resolve(haBase, path) ?: throw noHa()
    }

    /** [key] as trimmed text, null when absent, null or blank (Android's org.json reads a JSON null as "null"). */
    private fun text(d: JSONObject, key: String): String? =
        if (!d.has(key) || d.isNull(key)) null else d.optString(key, "").trim().takeIf { it.isNotEmpty() }

    private fun live(d: JSONObject, wallMs: Long): Live {
        for (key in listOf("tag", "critical_text")) {
            if (d.opt(key).let { it is JSONObject || it is JSONArray }) throw IllegalArgumentException("$key must be text, not a list or an object")
        }
        val progress = number(d, "progress")
        val max = number(d, "progress_max")
        if ((progress == null) != (max == null)) throw IllegalArgumentException("progress and progress_max go together: a bar needs both")
        if (max != null && max <= 0) throw IllegalArgumentException("progress_max must be more than 0")
        val entity = text(d, "entity_id")
        if (entity != null && !ENTITY_ID.matches(entity)) throw IllegalArgumentException("entity_id must look like light.kitchen")
        return Live(
            progress = if (progress != null && max != null) (progress / max).toFloat().coerceIn(0f, 1f) else null,
            clock = clock(d, wallMs),
            text = text(d, "critical_text")?.let { clip(it, Live.MAX_TEXT) },
            entityId = entity,
        )
    }

    private fun clock(d: JSONObject, wallMs: Long): LiveClock? {
        // Read first: a mistake in them is told even while there is no clock.
        val relative = flag(d, "when_relative")
        val time = number(d, "when")
        if (!flag(d, "chronometer")) return null
        val at = time ?: throw IllegalArgumentException("chronometer needs when: Unix seconds, or seconds from now with when_relative")
        val offset = at * 1000 - if (relative) 0L else wallMs
        if (Math.abs(offset) > LiveClock.MAX_OFFSET_MS) throw IllegalArgumentException("when is more than a year from now")
        return LiveClock(Math.round(offset))
    }

    /** Companion's booleans: `true`, or a template's `"True"`. Absent, null and blank (an empty template) are false. */
    private fun flag(d: JSONObject, key: String): Boolean = when (text(d, key)?.lowercase()) {
        null, "false" -> false
        "true" -> true
        else -> throw IllegalArgumentException("$key must be true or false")
    }

    /** [key] as a number, null when absent or blank (an empty template); numeric strings are numbers. */
    private fun number(d: JSONObject, key: String): Double? {
        if (!d.has(key) || d.isNull(key)) return null
        val v = d.opt(key)
        if (v is String && v.isBlank()) return null
        return v.toString().trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw IllegalArgumentException("$key must be a number")
    }

    private fun actions(d: JSONObject, haBase: String?): List<NotificationAction> {
        if (!d.has("actions")) return emptyList()
        val a = d.optJSONArray("actions") ?: throw IllegalArgumentException("actions must be a list")
        require(a.length() <= MAX_ACTIONS) { "at most $MAX_ACTIONS actions, got ${a.length()}" }
        val out = ArrayList<NotificationAction>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: throw IllegalArgumentException("each action needs an action and a title")
            val id = o.optString("action", "").trim()
            val words = o.optString("title", "").trim()
            require(id.isNotEmpty() && words.isNotEmpty()) { "each action needs an action and a title" }
            require(id != "REPLY") { "the panel has no keyboard for REPLY" }
            require(out.none { it.id == id }) { "two actions are both '$id'" }
            out += NotificationAction(id, clip(words, 40), link(o, "uri", haBase))
        }
        return out
    }

    private fun size(d: JSONObject): ViewSize {
        // Android's JSONObject reads a JSON null as "null" (the test classpath's org.json doesn't), so a null is absent
        if (!d.has("size") || d.isNull("size")) return ViewSize.FULL
        val raw = d.optString("size", "").trim().takeIf { it.isNotEmpty() } ?: return ViewSize.FULL
        return ViewSize.parse(raw) ?: throw IllegalArgumentException("unknown size '$raw'; use full or half")
    }

    private fun timeout(d: JSONObject): Int? {
        if (!d.has("timeout") || d.isNull("timeout")) return null
        val v = d.opt("timeout")
        val s = when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        } ?: throw IllegalArgumentException("timeout must be a number of seconds")
        require(s > 0 && s <= MAX_TIMEOUT_S) { "timeout must be between 1 and $MAX_TIMEOUT_S seconds" }
        return Math.ceil(s).toInt()
    }

    /** [key] of [o] as a URL on the panel's Home Assistant, null when absent; throws when it points elsewhere. */
    private fun link(o: JSONObject, key: String, haBase: String?): String? {
        val raw = text(o, key) ?: return null
        if (haBase == null) throw noHa()
        return HaUrls.resolve(haBase, raw) ?: throw IllegalArgumentException(
            "$key must be a path on this panel's Home Assistant, like /lovelace/0",
        )
    }

    private fun noHa() = IllegalArgumentException("the panel doesn't know its Home Assistant's address yet")

    private fun clip(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1) + "…"
}
