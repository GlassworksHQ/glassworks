/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.NumberEntity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import org.json.JSONArray
import org.json.JSONObject

/** The shard's entities and settings as the page draws them, and what the page sends back as the panel would hear it. */
internal object StateJson {
    fun entity(e: ApiEntity): JSONObject {
        val o = JSONObject().put("id", e.objectId).put("name", e.name).put("icon", e.icon).put("category", e.category.name.lowercase())
            .put("off", e.disabledByDefault).put("state", e.shownState() ?: JSONObject.NULL)
        // The entity's own words for Home Assistant (ListEntities…Response) carry its options and bounds.
        val info by lazy { ProtoMessage(e.info().toByteArray()) }
        when (e) {
            is ApiAction -> o.put("kind", "action").put("about", e.description.orEmpty()).put("args", JSONArray(e.args.map { a ->
                JSONObject().put("name", a.name).put("type", a.type.name.lowercase()).put("about", a.description.orEmpty()).put("example", a.example.orEmpty())
            }))
            is ButtonEntity -> o.put("kind", "button")
            is SwitchEntity -> o.put("kind", "switch")
            is NumberEntity -> o.put("kind", "number").put("min", info.float(6)).put("max", info.float(7)).put("step", info.float(8))
            is SelectEntity -> o.put("kind", "select").put("options", JSONArray(info.strings(6)))
            is TextEntity -> o.put("kind", "text")
            is EventEntity -> o.put("kind", "event").put("options", JSONArray(e.eventTypes))
            else -> o.put("kind", "sensor")
        }
        return o
    }

    /** What Home Assistant sends when someone sets [e] to [value]. */
    fun command(e: ApiEntity, value: String): ProtoMessage {
        val w = ProtoWriter()
        when (e) {
            is SwitchEntity -> w.bool(2, value.toBooleanStrict())
            is NumberEntity -> w.float(2, requireNotNull(value.toFloatOrNull()) { "$value isn't a number" })
            is SelectEntity, is TextEntity -> w.string(2, value)
        }
        return ProtoMessage(w.toByteArray())
    }

    fun setting(s: Setting, session: Session): JSONObject? {
        val prefs = session.fake.prefs
        fun row(kind: String, key: String, title: String, detail: String, value: Any?, entity: SettingEntity = SettingEntity.NONE) =
            JSONObject().put("kind", kind).put("key", key).put("title", title).put("detail", detail).put("value", value ?: JSONObject.NULL)
                .put("entity", entity != SettingEntity.NONE)
        return when (s) {
            is Setting.Switch -> row("switch", s.key, s.title, s.detail, prefs.getBoolean(s.key, s.default), s.entity)
            is Setting.Text -> row("text", s.key, s.title, s.detail, prefs.getString(s.key, s.default), s.entity)
            is Setting.Choice -> row("choice", s.key, s.title, s.detail, prefs.getString(s.key, s.default), s.entity)
                .put("options", JSONArray(s.options.map { JSONObject().put("value", it.value).put("label", it.label) }))
            is Setting.Number -> row("number", s.key, s.title, s.detail, prefs.getFloat(s.key, s.default), s.entity)
                .put("min", s.min).put("max", s.max).put("step", s.step).put("unit", s.unit)
            is Setting.Password -> row("password", s.key, s.title, "", session.fake.secrets.get(s.key) != null)
            is Setting.SignIn -> row("signin", s.key, s.title, "", prefs.getString(s.key, "")).put("set", session.fake.secrets.get(s.key) != null)
            is Setting.EntityPicker -> row("list", s.key, s.title, s.detail, if (s.multiple) JSONArray(Setting.list(prefs, s.key)) else JSONArray(listOfNotNull(prefs.getString(s.key, null))))
                .put("single", !s.multiple).put("hint", s.domains.joinToString { "$it.…" })
            is Setting.TextList -> row("list", s.key, s.title, s.detail, JSONArray(if (prefs.contains(s.key)) Setting.list(prefs, s.key) else s.default))
            is Setting.Color -> row("color", s.key, s.title, s.detail, String.format(java.util.Locale.ROOT, "#%06x", prefs.getInt(s.key, s.default) and 0xFFFFFF))
            is Setting.TimeOfDay -> row("time", s.key, s.title, s.detail, prefs.getInt(s.key, s.default).let { String.format(java.util.Locale.ROOT, "%02d:%02d", it / 60, it % 60) })
            is Setting.Button -> row("button", s.key, s.title, s.detail, s.label).also { o ->
                session.fake.settings.lines[s.key]?.let { o.put("line", it.result ?: it.fraction?.let { f -> "${(f * 100).toInt()}%" } ?: "Working…").put("ok", it.ok) }
            }
            is Setting.Note -> row("note", "", s.text, "", null)
            else -> null
        }
    }

    /** [value] from the page as the panel saves it for [s]: a [Boolean], [Float], [Int], [String] or a list of them. */
    fun saved(s: Setting, value: Any): Any = when (s) {
        is Setting.Switch -> value.toString().toBooleanStrict()
        is Setting.Number -> requireNotNull(value.toString().toFloatOrNull()) { "$value isn't a number" }.coerceIn(s.min, s.max)
        is Setting.Color -> requireNotNull(value.toString().removePrefix("#").toIntOrNull(16)) { "$value isn't a color" }
        is Setting.TimeOfDay -> value.toString().split(':').map { requireNotNull(it.toIntOrNull()) { "$value isn't a time" } }.let { it[0] * 60 + it.getOrElse(1) { 0 } }
        is Setting.EntityPicker -> strings(value).let { if (s.multiple) it else it.firstOrNull().orEmpty() }
        is Setting.TextList -> strings(value).take(s.maxItems)
        is Setting.Choice -> value.toString().also { v -> require(s.options.any { it.value == v }) { "$v isn't one of the options" } }
        else -> value.toString()
    }

    private fun strings(value: Any) = (value as? JSONArray)?.let { a -> List(a.length()) { a.getString(it) } } ?: listOf(value.toString())

    fun key(s: Setting): String? = when (s) {
        is Setting.Switch -> s.key
        is Setting.Text -> s.key
        is Setting.Choice -> s.key
        is Setting.Number -> s.key
        is Setting.Password -> s.key
        is Setting.SignIn -> s.key
        is Setting.EntityPicker -> s.key
        is Setting.TextList -> s.key
        is Setting.Color -> s.key
        is Setting.TimeOfDay -> s.key
        is Setting.Button -> s.key
        else -> null
    }
}
