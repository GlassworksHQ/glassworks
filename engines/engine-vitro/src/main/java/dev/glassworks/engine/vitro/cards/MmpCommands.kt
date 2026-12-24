/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONArray
import org.json.JSONObject

// What mini-media-player 1.16.12's shortcuts, speaker list and text field send (src/components/shortcuts.js,
// src/components/tts.js, src/model.ts). MmpCommandsOracleTest holds each call to the card's own code.

/** One `hass.callService(domain, service, data)`. Its [data] can hold what somebody typed: it's never logged. */
internal class MmpCall(val domain: String, val service: String, val data: JSONObject)

/** `{...a, ...b}` over what's there already: [from]'s keys, a null one too. */
private fun JSONObject.spread(from: JSONObject?): JSONObject = apply { from?.keys()?.forEach { put(it, from.get(it)) } }

private fun ids(entities: List<String>) = JSONArray().apply { entities.forEach { put(it) } }

/** One of `shortcuts.buttons` or `shortcuts.list`. */
internal class MmpShortcut(raw: JSONObject) {
    val type: String = MmpConfig.text(raw.opt("type")).orEmpty()
    /** As the config has it: a playlist's id can be a number. */
    val id: Any = raw.opt("id") ?: JSONObject.NULL
    val name: String? = raw.opt("name").takeIf { MmpConfig.truthy(it) }?.let { MmpPlayer.jsString(it) }
    val icon: String? = MmpConfig.text(raw.opt("icon"))
    val image: String? = MmpConfig.text(raw.opt("image"))
    val cover: String? = MmpConfig.text(raw.opt("cover"))
    private val data: JSONObject? = raw.optJSONObject("data")

    /** `item.id === active`: [current] is the player's attribute, and a number is never its text. */
    fun isAt(current: Any?): Boolean = if (current is Number && id is Number) current.toDouble() == id.toDouble() else current != null && current == id

    /** shortcuts.js `handleShortcut`, on [player] whatever its state is: a shortcut can turn a speaker on. */
    fun call(player: String): MmpCall {
        val own = JSONObject().put("entity_id", player)
        return when (type) {
            "source" -> MmpCall("media_player", "select_source", own.put("source", id))
            "sound_mode" -> MmpCall("media_player", "select_sound_mode", own.put("sound_mode", id))
            // model.ts `toggleScript` takes what follows the first dot; `toggleService` sends no entity of its own.
            "script" -> MmpCall("script", id.toString().split('.')[1], own.spread(data))
            "service" -> id.toString().split('.').let { MmpCall(it[0], it[1], JSONObject().spread(data)) }
            else -> MmpCall("media_player", "play_media", own.put("media_content_type", type).put("media_content_id", id))
        }
    }
}

/** `shortcuts`: its buttons over its list (shortcuts.js). */
internal class MmpShortcuts(raw: JSONObject) {
    /** Whether the config has a list of them: an empty one keeps its 8 px. */
    val hasButtons: Boolean = raw.optJSONArray("buttons") != null
    val buttons: List<MmpShortcut> = MmpConfig.objects(raw.optJSONArray("buttons")).map(::MmpShortcut)
    /** Null without a list: an empty one still has its button. */
    val list: List<MmpShortcut>? = raw.optJSONArray("list")?.let { a -> MmpConfig.objects(a).map(::MmpShortcut) }
    val hideWhenOff: Boolean = MmpConfig.truthy(raw.opt("hide_when_off"))
    val columns: Int = MmpConfig.number(raw.opt("columns"))?.takeIf { it in 1.0..6.0 }?.toInt() ?: 2
    /** The buttons' least height, CSS px. */
    val height: Float = MmpConfig.number(raw.opt("column_height"))?.takeIf { it > 0.0 }?.toFloat() ?: 36f
    val label: String = if (raw.has("label")) MmpPlayer.jsString(raw.opt("label")).orEmpty() else mmpLabel("shortcuts")
    /** The player's attribute that says which shortcut is the current one. */
    val attribute: String? = MmpConfig.text(raw.opt("attribute"))
    val align: String = MmpConfig.text(raw.opt("align_text")) ?: "center"
}

/**
 * The speaker list's group, as Home Assistant reports it ([members], its master first) for the player [id] that manages it
 * (`speaker_group.group_mgmt_entity`, else the card's own).
 */
internal class MmpGroup(val id: String, val members: List<String>, private val platform: String, supportsMaster: Boolean) {
    val isGrouped: Boolean = members.size > 1
    val master: String = if (supportsMaster) members.firstOrNull() ?: id else id
    /** Only the master changes the others: elsewhere every switch and "Group all" are off. */
    val isMaster: Boolean = master == id

    fun has(speaker: String): Boolean = speaker == id || speaker in members

    fun canToggle(speaker: String): Boolean = speaker != id && isMaster

    /** A tap on [speaker]'s switch: null where the switch is off. */
    fun toggle(speaker: String): MmpCall? = if (!canToggle(speaker)) null else if (has(speaker)) unjoin(speaker) else join(speaker, listOf(speaker))

    fun leave(): MmpCall? = if (isGrouped) unjoin(id) else null

    /** "Ungroup", on a real group's master alone. HEOS ends the group as its first member leaves. */
    fun ungroup(): MmpCall? = if (!isGrouped || !isMaster) null else if (platform == HEOS) unjoin(members.first()) else unjoin(ids(members))

    fun groupAll(listed: List<String>): MmpCall? = if (isMaster) join(ids(listed), listed) else null

    /** model.ts `handleGroupChange`, checked: HEOS wants the group's members with the new ones ([added]). */
    private fun join(entity: Any, added: List<String>) =
        MmpCall("media_player", "join", JSONObject().put("entity_id", id).put("group_members", if (platform == HEOS) ids(members + added) else entity))

    private fun unjoin(entity: Any) = MmpCall("media_player", "unjoin", JSONObject().put("entity_id", entity))

    private companion object { const val HEOS = "heos" }
}

/** `tts`: the text field's service (tts.js `handleTts`). */
internal class MmpTts(private val raw: JSONObject) {
    private val platform: String = MmpConfig.text(raw.opt("platform")).orEmpty()
    private val data: JSONObject? = raw.optJSONObject("data")
    private val language: Any? = raw.opt("language").takeIf { MmpConfig.truthy(it) }

    /** [message] for [player], or for every member of its [group] with `entity_id: group`. */
    fun call(message: String, player: String, group: List<String>): MmpCall {
        val target: Any = raw.opt("entity_id").let { if (it == "group") ids(group) else if (MmpConfig.truthy(it)) it!! else player }
        fun said() = JSONObject().put("message", message)
        return when (platform) {
            // The entity as `data` may have replaced it: `opts` takes `data` before the platform reads it.
            "alexa" -> MmpCall("notify", "alexa_media", said().put("target", replaced(target)).put("data", JSONObject().put("type", raw.opt("type").takeIf { MmpConfig.truthy(it) } ?: "tts").spread(data)))
            "sonos" -> MmpCall("script", "sonos_say", JSONObject().put("sonos_entity", replaced(target)).put("volume", raw.opt("volume").takeIf { MmpConfig.truthy(it) } ?: 0.5).put("message", message).spread(data))
            "webos" -> MmpCall("notify", replaced(target).toString().substringAfterLast('.'), said().spread(data))
            "ga" -> MmpCall("notify", "ga_broadcast", said().spread(data))
            "service" -> {
                val (domain, service) = data!!.getString("service").split('.')
                val body = JSONObject().put(MmpConfig.text(data.opt("message_field")) ?: "message", message).put("entity_id", replaced(target))
                if (language != null) body.put("language", language)
                MmpCall(domain, service, body.spread(data.optJSONObject("service_data")))
            }
            else -> MmpCall("tts", "${platform}_say", said().put("entity_id", target).spread(data).also { if (language != null) it.put("language", language) })
        }
    }

    private fun replaced(target: Any): Any = if (data?.has("entity_id") == true) data.get("entity_id") else target
}
