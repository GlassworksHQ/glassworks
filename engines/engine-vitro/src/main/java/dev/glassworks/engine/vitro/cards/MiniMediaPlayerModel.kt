/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaFormat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * mini-media-player 1.16.12's config as its `generateConfig` (src/config/config.ts:20-59) makes it: the defaults, the
 * `hide` flags over DEFAULT_HIDE (src/const.ts:1-24), and the derived `collapse`, `info` and `flow`. Values are read the
 * way the card's JavaScript reads them (a flag is on when it's truthy).
 */
internal class MmpConfig(private val raw: JSONObject) {
    val entity: String? = text(raw.opt("entity"))
    /** `this.config.name || this.player.name` (main.ts:107-109): an empty name falls through. */
    /** `this.config.name || this.player.name` (main.ts:107-109): any truthy value, as the template writes it (`2`). */
    val name: String? = raw.opt("name").takeIf { truthy(it) }?.let { MmpPlayer.jsString(it) }
    val icon: String? = (raw.opt("icon") as? String)?.ifEmpty { null }
    // config.ts:35 spreads a present null over "default". Lit sets the artwork attribute to "" (main.ts:168).
    val artwork: String = if (raw.has("artwork")) (raw.opt("artwork") as? String).orEmpty() else "default"
    val group: Boolean = truthy(raw.opt("group"))
    val volumeStateless: Boolean = truthy(raw.opt("volume_stateless"))
    /** `volume_step`: the slider's step (`step=${volume_step || 1}`) and, stateless, the step volumeUp/Down set. */
    val volumeStep: Double? = number(raw.opt("volume_step"))
    /** mediaControls.js:25-31: `max_volume || 100` and `min_volume || 0` of config.ts's `Number(...)`. */
    val maxVolume: Double = number(raw.opt("max_volume"))?.takeIf { it != 0.0 && !it.isNaN() } ?: 100.0
    val minVolume: Double = number(raw.opt("min_volume"))?.takeIf { !it.isNaN() } ?: 0.0
    val replaceMute: String? = raw.opt("replace_mute") as? String
    /** `source`: `icon` draws the source menu as its chevron alone (powerstrip.js:37-39). */
    val sourceMode: String = (raw.opt("source") as? String) ?: "default"
    /** mediaControls.js:36-38: `jump_amount || 10`. */
    val jumpAmount: Double = number(raw.opt("jump_amount"))?.takeIf { it != 0.0 && !it.isNaN() } ?: 10.0
    /** config.ts:33: `toggle_power: true` unless the config says otherwise. */
    val togglePower: Boolean = if (raw.has("toggle_power")) truthy(raw.opt("toggle_power")) else true
    /** The card's own scale: `--mmp-unit` is `40 * scale` px (main.ts:349-352); null without one: the theme's ([MmpTheme.scale]). */
    val scale: Double? = number(raw.opt("scale"))?.takeIf { it > 0.0 }
    /** The picture behind the card (main.ts:271-277 renderBackground). */
    val background: String? = text(raw.opt("background"))
    val tapAction: JSONObject = raw.optJSONObject("tap_action") ?: JSONObject().put("action", "more-info")
    private val hideRaw: JSONObject = raw.optJSONObject("hide") ?: JSONObject()
    private val idleView: JSONObject? = raw.optJSONObject("idle_view")
    val idleWhenIdle: Boolean = truthy(idleView?.opt("when_idle"))
    val idleWhenPaused: Boolean = truthy(idleView?.opt("when_paused"))
    val idleWhenStandby: Boolean = truthy(idleView?.opt("when_standby"))
    /** `speaker_group`, over the deprecated `sonos` (config.ts:38-45). */
    private val speakerGroup: JSONObject = JSONObject().also { g ->
        for (src in listOf(raw.optJSONObject("sonos"), raw.optJSONObject("speaker_group"))) {
            src?.keys()?.forEach { k -> g.put(k, src.get(k)) }
        }
    }
    val groupPlatform: String = text(speakerGroup.opt("platform")) ?: "sonos"
    val showGroupCount: Boolean = if (speakerGroup.has("show_group_count")) truthy(speakerGroup.opt("show_group_count")) else true
    val syncVolume: Boolean = truthy(speakerGroup.opt("sync_volume"))
    val groupEntities: List<Pair<String, Double?>> = (speakerGroup.optJSONArray("entities") ?: JSONArray()).let { a ->
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = text(o.opt("entity_id")) ?: return@mapNotNull null
            id to number(o.opt("volume_offset"))
        }
    }

    /** The speakers to list, by id, each with the name the config gives it. */
    val speakers: List<Pair<String, String>> = objects(speakerGroup.optJSONArray("entities")).mapNotNull { o ->
        text(o.opt("entity_id"))?.let { it to MmpPlayer.jsString(o.opt("name")).orEmpty() }
    }
    /** `group_mgmt_entity`: the player whose group is listed, counted and changed instead of the card's. */
    val groupManager: String? = text(speakerGroup.opt("group_mgmt_entity"))
    val groupExpanded: Boolean = truthy(speakerGroup.opt("expanded"))
    /** Whether the list can show: its button needs a speaker, but opened from the start it shows without one too. */
    val hasGroupList: Boolean = speakers.isNotEmpty() || groupExpanded
    val groupIcon: String = text(speakerGroup.opt("icon")) ?: "mdi:speaker-multiple"
    private val supportsMaster: Boolean = groupPlatform != "squeezebox" && (!speakerGroup.has("supports_master") || truthy(speakerGroup.opt("supports_master")))

    /** The group [player] reports ([MmpPlayer.group]), as the speaker list changes it. */
    fun groupOf(player: MmpPlayer): MmpGroup = MmpGroup(player.id, player.group, groupPlatform, supportsMaster)

    val shortcuts: MmpShortcuts? = raw.optJSONObject("shortcuts")?.let(::MmpShortcuts)
    val tts: MmpTts? = raw.optJSONObject("tts")?.let(::MmpTts)

    /**
     * The tap as an HA action (src/utils/handleClick.js): `more-info`, `navigate`, `call-service` (`service` +
     * `service_data`), and `url` (`url`, plus `new_tab` which maps to the panel's navigation). Any other or missing
     * action does nothing (`none`).
     */
    fun tapActionJson(): JSONObject {
        val t = tapAction
        val none = JSONObject().put("action", "none")
        // config.ts:31-35 puts a supplied `tap_action` in place of its `{action: 'more-info'}` default, and
        // handleClick.js:10 switches on `action`: an object without one (missing, null or empty) does nothing. Every
        // read is null-aware: Android's optString writes JSON null as "null" (#1659).
        val action = text(t.opt("action")) ?: return none
        return when (action) {
            // handleClick.js:20, 27 and 35: missing path, service or url does nothing.
            "navigate" -> text(t.opt("navigation_path"))?.let { JSONObject().put("action", "navigate").put("navigation_path", it) } ?: none
            "call-service" -> {
                val rawSvc = text(t.opt("service")) ?: return none
                val parts = rawSvc.split('.', limit = 3)
                if (parts.size < 2 || parts[0].isEmpty() || parts[1].isEmpty()) return none
                // handleClick.js:28-30: `const [domain, service] = actionConfig.service.split('.', 2);`
                // `const serviceData = { ...actionConfig.service_data };`
                val out = JSONObject().put("action", "call-service").put("service", "${parts[0]}.${parts[1]}")
                val data = t.optJSONObject("service_data")
                out.put("service_data", if (data != null) JSONObject(data.toString()) else JSONObject())
            }
            "url" -> text(t.opt("url"))?.let { JSONObject().put("action", "url").put("url_path", it) } ?: none
            "more-info" -> JSONObject().put("action", "more-info").also { o -> text(t.opt("entity"))?.let { o.put("entity", it) } }
            // handleClick.js has no default branch: unknown actions (e.g. "none", "toggle") are no-ops.
            else -> none
        }
    }

    fun hide(key: String): Boolean = if (hideRaw.has(key)) truthy(hideRaw.opt(key)) else DEFAULT_HIDE[key] ?: false

    /** config.ts:54: `conf.hide.controls || conf.hide.volume`. */
    val collapse: Boolean = hide("controls") || hide("volume")
    /** config.ts:55: collapsed, `info` is `short` unless it's `scroll`. */
    val info: String = ((raw.opt("info") as? String) ?: "default").let { if (collapse && it != "scroll") "short" else it }
    /** config.ts:56: the icon, the name and the info all hidden. */
    val flow: Boolean = hide("icon") && hide("name") && hide("info")

    companion object {
        /** src/const.ts:1-24. */
        val DEFAULT_HIDE: Map<String, Boolean> = mapOf(
            "repeat" to true, "shuffle" to true, "power_state" to true, "artwork_border" to true, "icon_state" to true,
            "sound_mode" to true, "group_button" to false, "runtime" to true, "runtime_remaining" to true, "volume" to false,
            "volume_level" to true, "controls" to false, "play_pause" to false, "play_stop" to true, "prev" to false,
            "next" to false, "jump" to true, "state_label" to false, "progress" to false, "icon" to false, "name" to false,
            "info" to false,
        )

        fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

        /**
         * A string value, null for anything else, an empty string and JSON null. Android's `optString` writes JSON null
         * as "null" (#1659), which the card would take as a value.
         */
        fun text(v: Any?): String? = (v as? String)?.ifEmpty { null }

        /** JavaScript's truthiness, for the values a JSON config holds. */
        fun truthy(v: Any?): Boolean = when (v) {
            null, JSONObject.NULL -> false
            is Boolean -> v
            is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
            is String -> v.isNotEmpty()
            else -> true
        }

        /** JavaScript's `Number(v)`, null where it isn't a number at all (undefined). */
        fun number(v: Any?): Double? = when (v) {
            null, JSONObject.NULL -> null
            is Number -> v.toDouble()
            is Boolean -> if (v) 1.0 else 0.0
            is String -> HaFormat.jsNumber(v) ?: Double.NaN
            else -> null
        }
    }
}

/**
 * mini-media-player 1.16.12's MediaPlayerObject (src/model.ts): what the card reads off the entity, and the service each
 * control calls. [nowMs] is the card's clock (the progress moves on while playing).
 */
internal class MmpPlayer(val s: EntityState, private val c: MmpConfig) {
    private val a: Map<String, Any?> = s.attributes
    val id: String = s.entityId
    val state: String = s.state
    val isPaused: Boolean get() = state == "paused"
    val isPlaying: Boolean get() = state == "playing"
    val isIdle: Boolean get() = state == "idle"
    val isStandby: Boolean get() = state == "standby"
    val isUnavailable: Boolean get() = state == "unavailable"
    val isOff: Boolean get() = state == "off"

    /** model.ts:177-191 `idleView`, without `after` (Vitro doesn't take that option). */
    val idle: Boolean = (c.idleWhenIdle && isIdle) || (c.idleWhenStandby && isStandby) || (c.idleWhenPaused && isPaused)

    /** model.ts:63-65. */
    val isActive: Boolean get() = !isOff && !isUnavailable && !idle
    val assumedState: Boolean get() = MmpConfig.truthy(a["assumed_state"])
    val shuffle: Boolean get() = MmpConfig.truthy(a["shuffle"])
    val repeat: String get() = (a["repeat"] as? String)?.ifEmpty { null } ?: "off"
    val content: String get() = (a["media_content_type"] as? String)?.ifEmpty { null } ?: "none"
    val mediaDuration: Double get() = (a["media_duration"] as? Number)?.toDouble()?.takeIf { it != 0.0 } ?: 0.0
    val position: Double get() = (a["media_position"] as? Number)?.toDouble()?.takeIf { it != 0.0 } ?: 0.0
    val name: String get() = (a["friendly_name"] as? String) ?: ""
    val muted: Boolean get() = MmpConfig.truthy(a["is_volume_muted"])
    val vol: Double get() = (a["volume_level"] as? Number)?.toDouble()?.takeIf { !it.isNaN() } ?: 0.0
    /** `source_list`, a null entry kept null: dropdown.js draws it with no label, and picking it sends null. */
    val sources: List<String?> get() = (a["source_list"] as? List<*>)?.map { if (it == null || it == org.json.JSONObject.NULL) null else it.toString() } ?: emptyList()
    val source: String get() = (a["source"] as? String) ?: ""
    /** model.ts:150 `getAttribute`. */
    fun attribute(name: String): Any? = a[name]
    val picture: String? get() = (a["entity_picture_local"] as? String)?.ifEmpty { null } ?: (a["entity_picture"] as? String)?.ifEmpty { null }

    /** model.ts:157-159: the art shows while the player is active, and not with `artwork: none`. */
    val hasArtwork: Boolean get() = picture != null && c.artwork != "none" && isActive && !idle

    /**
     * model.ts:161-171 `mediaInfo` with the card's stylesheet (style.ts:266-381): each attribute of MEDIA_INFO it has,
     * joined by " - ". `app_name` shows only as the first, and a movie hides its season and episode.
     */
    val mediaInfo: String get() = mediaParts.joinToString(" - ")

    /** [mediaInfo]'s parts, each its own `span` (the " - " between them is the stylesheet's `::before`). */
    val mediaParts: List<String>
        get() {
            val parts = ArrayList<String>()
            for ((attr, prefix) in MEDIA_INFO) {
                val v = a[attr] ?: continue
                val text = jsString(v) ?: continue
                if (text.isEmpty() || (v is Number && v.toDouble() == 0.0) || v == false) continue
                if (attr == "app_name" && parts.isNotEmpty()) continue
                if (content == "movie" && (attr == "media_season" || attr == "media_episode")) continue
                parts += prefix + text
            }
            return parts
        }

    /** model.ts:173-175. */
    val hasProgress: Boolean
        get() = !c.hide("progress") && !idle && PROGRESS_PROPS.all { it in a } &&
            ((a["media_duration"] as? Number)?.toDouble() ?: -1.0) > -1.0

    private fun featureBit(bit: Int): Boolean {
        val f = (a["supported_features"] as? Number)?.toLong() ?: return false
        return f != 0L && (f or bit.toLong()) == f
    }
    val supportsPrev: Boolean get() = featureBit(16)
    val supportsNext: Boolean get() = featureBit(32)
    val supportsShuffle: Boolean get() = "shuffle" in a && a["shuffle"] != null
    val supportsRepeat: Boolean get() = "repeat" in a && a["repeat"] != null
    val supportsMute: Boolean get() = "is_volume_muted" in a && a["is_volume_muted"] != null
    val supportsVolumeSet: Boolean get() = "volume_level" in a && a["volume_level"] != null

    /** model.ts:83-89 and 141-149: the group's members, for `speaker_group` (its count and `sync_volume`). */
    val group: List<String>
        get() {
            val key = when (c.groupPlatform) {
                "squeezebox" -> "sync_group"
                "media_player", "heos", "sonos" -> "group_members"
                else -> "${c.groupPlatform}_group"
            }
            return (a[key] as? List<*>)?.map { it.toString() } ?: emptyList()
        }

    /** model.ts:179-185 `progress`: the position, moved on by the time since its update while playing. */
    fun progress(nowMs: Long): Double {
        if (!isPlaying) return position
        val at = updatedAtMs() ?: return Double.NaN
        return position + (nowMs - at) / 1000.0
    }

    private fun updatedAtMs(): Long? = when (val v = a["media_position_updated_at"]) {
        is Number -> v.toLong()
        is String -> EntityStore.parseIsoEpochSeconds(v)?.let { (it * 1000).toLong() }
        else -> null
    }

    // ---- services (model.ts:245-366): each control's call, as (service, data); `entity_id` is the player's unless given.

    /** A call the card makes: `media_player.<service>` with [data] (the entity's id first, as callService puts it). */
    data class Call(val service: String, val data: JSONObject)

    private fun call(service: String, vararg extra: Pair<String, Any?>): Call =
        Call(service, JSONObject().put("entity_id", id).also { o -> extra.forEach { (k, v) -> o.put(k, v) } })

    /** model.ts:245-249: `toggle` with `toggle_power` (its default), else on or off. */
    fun toggle(): Call = if (c.togglePower) call("toggle") else if (isOff) call("turn_on") else call("turn_off")

    /** model.ts:251-262: every member muted alike with `sync_volume`. */
    fun toggleMute(): List<Call> = if (c.syncVolume) {
        group.map { Call("volume_mute", JSONObject().put("entity_id", it).put("is_volume_muted", !muted)) }
    } else listOf(call("volume_mute", "is_volume_muted" to !muted))

    fun toggleShuffle(): Call = call("shuffle_set", "shuffle" to !shuffle)

    /** model.ts:268-274: off, all, one, and round again. */
    fun toggleRepeat(): Call {
        val states = listOf("off", "all", "one")
        val i = states.indexOf(repeat) - 1
        val n = states.size
        return call("repeat_set", "repeat" to states[((i - 1 % n) + n) % n])
    }

    // A null source goes as JSON null, as HA's callService sends sourceMenu.ts's null id (put(key, null) would drop it).
    fun setSource(source: String?): Call = call("select_source", "source" to (source ?: org.json.JSONObject.NULL))
    fun play(): Call = call("media_play")
    fun pause(): Call = call("media_pause")
    fun playPause(): Call = call("media_play_pause")
    fun playStop(): Call = if (!isPlaying) call("media_play") else call("media_stop")
    fun next(): Call = call("media_next_track")
    fun prev(): Call = call("media_previous_track")
    fun stop(): Call = call("media_stop")

    /** model.ts:317-324: `volume_step` past 0 sets the volume a step up (at most 1); else `volume_up`. */
    fun volumeUp(): Call {
        val step = c.volumeStep
        return if (supportsVolumeSet && step != null && step > 0) call("volume_set", "volume_level" to min(vol + step / 100.0, 1.0))
        else call("volume_up")
    }

    fun volumeDown(): Call {
        val step = c.volumeStep
        return if (supportsVolumeSet && step != null && step > 0) call("volume_set", "volume_level" to max(vol - step / 100.0, 0.0))
        else call("volume_down")
    }

    /** model.ts:339-344: from the current position by [amount] seconds, kept within the track. */
    fun jump(amount: Double, nowMs: Long): Call? {
        val p = progress(nowMs) + amount
        // An unreadable `media_position_updated_at` makes model.ts:189-195's progress NaN, which the card would send as
        // `seek_position` (null in JSON, an error from HA): nothing is sent.
        if (p.isNaN()) return null
        val d = mediaDuration.takeIf { it != 0.0 } ?: p
        return call("media_seek", "seek_position" to min(max(p, 0.0), d))
    }

    fun seek(position: Double): Call = call("media_seek", "seek_position" to position)

    /** model.ts:346-367: with `sync_volume` each configured member at the volume plus its offset, else this player. */
    fun setVolume(volume: Double): List<Call> = if (c.syncVolume) {
        group.mapNotNull { member ->
            val conf = c.groupEntities.firstOrNull { it.first == member } ?: return@mapNotNull null
            var v = volume
            conf.second?.takeIf { it != 0.0 }?.let { v = (v + it / 100.0).coerceIn(0.0, 1.0) }
            Call("volume_set", JSONObject().put("entity_id", member).put("volume_level", v))
        }
    } else listOf(call("volume_set", "volume_level" to volume))

    /** mediaControls.js:33-35: the volume in percent, as the slider and the level show it. */
    val volPercent: Int get() = (vol * 100).roundToInt()

    companion object {
        /** src/const.ts:101-109. */
        val MEDIA_INFO: List<Pair<String, String>> = listOf(
            "media_title" to "", "media_artist" to "", "media_series_title" to "", "media_season" to "S",
            "media_episode" to "E", "media_channel" to "", "app_name" to "",
        )
        val PROGRESS_PROPS = listOf("media_duration", "media_position", "media_position_updated_at")

        /** How JavaScript writes [v] in a template: a whole number without ".0". */
        fun jsString(v: Any?): String? = when (v) {
            null -> null
            is String -> v
            is Boolean -> v.toString()
            is Number -> v.toDouble().let { d -> if (d == Math.floor(d) && !d.isInfinite() && abs(d) < 1e15) d.toLong().toString() else d.toString() }
            else -> null
        }

        /** src/utils/getProgress.ts: `[hh:]mm:ss` of [seconds], each part `parseInt`'s whole part. */
        fun time(seconds: Double): String {
            // getProgress.ts with NaN: every part "NaN", the hours shown since they aren't "00".
            if (seconds.isNaN()) return "NaN:NaN:NaN"
            val s = abs((seconds % 60).toLong())
            val m = abs(((seconds / 60) % 60).toLong())
            val h = abs(((seconds / 3600) % 24).toLong())
            fun pad(n: Long) = if (n < 10) "0$n" else n.toString()
            return (if (h != 0L) "${pad(h)}:" else "") + "${pad(m)}:${pad(s)}"
        }
    }
}
