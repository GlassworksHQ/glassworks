/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject

/** January's ha-more-info-info. The dashboard can still be waiting for an off-page entity. */
internal fun unavailableInfo(ctx: VitroCardContext, id: String, state: EntityState?): Boolean =
    (if (state == null) ctx.store.isMissing(id) else state.attributes["restored"] == true) &&
        HaRelease.hasReported(HaChange.MORE_INFO_UNAVAILABLE, ctx.haConfig())

/** Keep just what this view shows. A registry response can also contain private settings. */
internal class UnavailableEntry(val platform: String, val disabledBy: String?) {
    companion object {
        fun read(id: String, result: Any?): UnavailableEntry? {
            val obj = result as? JSONObject ?: return null
            if (obj.opt("entity_id") != id || !obj.has("disabled_by")) return null
            val by = if (obj.isNull("disabled_by")) null else obj.opt("disabled_by") as? String ?: return null
            val platform = obj.opt("platform") as? String ?: return null
            return UnavailableEntry(platform, by)
        }
    }
}

/** The History tab and font relayout replace the body, but keep its reads and any pending action. */
internal class UnavailableDialog {
    private var open: MoreInfoUnavailable? = null

    fun clear() {
        open?.close()
        open = null
    }

    fun discardIfChanged() {
        if (open?.current() == false) clear()
    }

    fun mount(host: MoreInfoHost, id: String, state: EntityState?): MoreInfoUnavailable {
        discardIfChanged()
        open?.let { it.remount(); return it }
        return MoreInfoUnavailable(host, id, state).also { open = it }
    }
}

/** One restoration has one history end time. */
internal class MoreInfoUnavailable(
    private val host: MoreInfoHost, private val id: String, private val initial: EntityState?,
) : MoreInfoBinding {
    private val ctx = host.ctx
    private var view = UnavailableView(host)
    private var closed = false
    private var generation = 0
    private var pending = false
    private var unknown = false
    private var entry: UnavailableEntry? = null
    private var platform: String? = null
    private var title: String? = null
    private var previous: EntityState? = null

    init {
        readEntry()
        val end = initial?.lastChanged
        if (end != null && end.isFinite() && end > 0) history(end, 1)
    }

    fun matches(state: EntityState?) = state?.lastChanged == initial?.lastChanged
    fun remount() {
        view = UnavailableView(host)
    }

    fun current(): Boolean {
        val live = ctx.store[id]
        return !closed && !host.isDismissed && matches(live) && unavailableInfo(ctx, id, live)
    }

    private fun readEntry() {
        val request = ++generation
        pending = true
        entry = null
        unknown = false
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, response, error ->
            val answer = if (ok) UnavailableEntry.read(id, response) else null
            val notFound = !ok && error?.opt("code") == "not_found"
            ctx.main.post {
                if (request != generation || !current()) return@post
                pending = false
                entry = answer
                unknown = notFound
                if (answer != null && answer.platform != platform) loadTitle(answer.platform)
                render()
            }
        }
    }

    // An unloaded integration's title may not be in the dashboard's dictionary.
    private fun loadTitle(domain: String) {
        platform = domain
        val key = "component.$domain.title"
        title = HaText.ui(key).ifEmpty { null }
        if (title != null) return
        val request = JSONObject().put("type", "frontend/get_translations").put("category", "title")
            .put("language", HaLocale.current.language.ifEmpty { "en" }).put("integration", JSONArray().put(domain))
        ctx.callWs(request) { ok, response, _ ->
            val name = (response as? JSONObject)?.optJSONObject("resources")?.opt(key) as? String
            if (ok && !name.isNullOrBlank()) ctx.main.post {
                if (current() && platform == domain) {
                    title = name
                    render()
                }
            }
        }
    }

    // ha-more-info-unavailable._fetchLastKnown. Search backwards off the UI thread when HA replies.
    private fun history(end: Double, days: Int) {
        val endMs = (end * 1000).toLong()
        val message = JSONObject().put("type", "history/history_during_period")
            .put("start_time", HaGraph.isoString(endMs - days * 86400000L)).put("end_time", HaGraph.isoString(endMs))
            .put("entity_ids", JSONArray().put(id)).put("minimal_response", true).put("no_attributes", true)
        ctx.callWs(message) { ok, response, _ ->
            if (!ok || response !is JSONObject) return@callWs
            val states = response.optJSONArray(id)
            var last: String? = null
            var time = end
            if (states != null) for (i in states.length() - 1 downTo 0) {
                val value = states.optJSONObject(i)?.opt("s") as? String ?: continue
                if (value == "unavailable" || value == "unknown") continue
                last = value
                val next = states.optJSONObject(i + 1)
                val change = (next?.opt("lc") as? Number ?: next?.opt("lu") as? Number)?.toDouble()
                if (change != null && change > 0 && change <= end) time = change
                break
            }
            ctx.main.post {
                if (!current()) return@post
                if (last != null) {
                    previous = initial?.copy(state = last, lastChanged = time)
                    render()
                } else if (days < 30) history(end, if (days == 1) 7 else 30)
            }
        }
    }

    override fun bind(state: EntityState?) = render()

    override fun onReconnected() {
        if (current()) {
            readEntry()
            render()
        }
    }

    fun close() { closed = true }

    private fun render() {
        val reason = entry
        view.clear()
        if (word("not_found_title").isEmpty()) return view.line(HaText.ui("ui.dialogs.entity_registry.editor.unavailable"))
        if (unknown) return view.message("help-circle-outline", word("not_found_title"), word("not_found"))
        if (reason == null) {
            val key = if (pending) "state.default.unavailable" else "ui.dialogs.entity_registry.editor.unavailable"
            return view.line(HaText.ui(key))
        }
        val integration = title?.takeIf { reason.platform == platform } ?: reason.platform
        if (reason.disabledBy != null) {
            val description = word("disabled_by.${reason.disabledBy}", integration)
            view.message("cancel", word("disabled_title"), description.ifEmpty { HaText.ui("ui.dialogs.entity_registry.editor.entity_disabled") })
        } else {
            val description = if (initial == null) "not_provided" else "integration_state.no_longer_provided"
            view.message("power-plug-off-outline", word("not_provided_title"), word(description, integration))
            val last = previous
            if (last != null) {
                val since = last.relativeLastChanged(ctx.now() / 1000.0)
                view.details(word("details.unavailable_since"), since.orEmpty(), word("details.last_known_state"), last.formattedState())
            }
        }
    }

    private fun word(key: String, integration: String = "") =
        HaText.ui("ui.dialogs.more_info_control.unavailable.$key", "integration" to integration)
}
