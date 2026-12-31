/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.RegistryConnection
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.panels.AskWhenBack
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject

/** January's ha-more-info-info. The dashboard can still be waiting for an off-page entity. */
internal fun unavailableInfo(ctx: VitroCardContext, id: String, state: EntityState?): Boolean =
    (if (state == null) ctx.store.isMissing(id) else state.attributes["restored"] == true) &&
        HaRelease.hasReported(HaChange.MORE_INFO_UNAVAILABLE, ctx.haConfig())

/** Keep just what this view shows. A registry response can also contain private settings. */
internal class UnavailableEntry(
    val platform: String, val disabledBy: String?, val display: HaDisplay.Entry,
    val configId: String?, val scriptId: String?,
) {
    val device get() = display.deviceId
    val canEnable get() = disabledBy == "user" || disabledBy == "integration"

    companion object {
        fun read(id: String, result: Any?): UnavailableEntry? {
            val obj = result as? JSONObject ?: return null
            if (obj.opt("entity_id") != id || !obj.has("disabled_by")) return null
            val by = if (obj.isNull("disabled_by")) null else obj.opt("disabled_by") as? String ?: return null
            val platform = obj.opt("platform") as? String ?: return null
            fun field(key: String) = (obj.opt(key) as? String)?.takeIf { it.isNotBlank() }
            val display = HaDisplay.Entry(platform, null, null, null, deviceId = field("device_id"),
                name = field("name") ?: field("original_name"), areaId = field("area_id"), nextNamePart = field("next_name_part"))
            return UnavailableEntry(platform, by, display, field("config_entry_id"),
                if (id.startsWith("script.")) field("unique_id") else null)
        }
    }
}

/** Only a confirmed loaded integration can have stopped providing a restored entity. */
private class IntegrationStatus(val state: String, val reason: String?) {
    fun description(restored: Boolean): String = when (state) {
        "setup_retry" -> "integration_state.setup_retry"
        "setup_error", "migration_error" -> "integration_state.setup_error"
        "setup_in_progress" -> "integration_state.setup_in_progress"
        "not_loaded", "failed_unload", "unload_in_progress" -> "integration_state.not_loaded"
        "loaded" -> if (restored) "integration_state.no_longer_provided" else "not_provided"
        else -> "not_provided"
    }

    companion object {
        fun read(id: String, response: Any?): IntegrationStatus? {
            val obj = (response as? JSONObject)?.optJSONObject("config_entry") ?: return null
            if (obj.opt("entry_id") != id) return null
            val state = obj.opt("state") as? String ?: return null
            val reason = when (state) {
                "setup_retry", "setup_error", "migration_error" -> obj.opt("reason") as? String
                else -> null
            }
            return IntegrationStatus(state, reason?.takeIf { it.isNotBlank() })
        }
    }
}

/** The History tab and font relayout replace the body, but keep its reads and any pending action. */
internal class UnavailableDialog {
    private var open: MoreInfoUnavailable? = null
    val entry get() = open?.entry

    fun clear() {
        open?.close()
        open = null
    }

    fun discardIfChanged() {
        if (open?.current() == false) clear()
    }

    fun mount(host: MoreInfoHost, id: String, state: EntityState?, settingsAllowed: () -> Boolean): MoreInfoUnavailable {
        discardIfChanged()
        open?.let {
            it.remount()
            return it
        }
        return MoreInfoUnavailable(host, id, state, settingsAllowed).also { open = it }
    }
}

/** One restoration has one history end time. */
internal class MoreInfoUnavailable(
    private val host: MoreInfoHost, private val id: String, private val initial: EntityState?,
    private val settingsAllowed: () -> Boolean,
) : MoreInfoBinding {
    private val ctx = host.ctx
    private var view = UnavailableView(host)
    private var closed = false
    private var generation = 0
    private var pending = false
    private var unknown = false
    var entry: UnavailableEntry? = null
        private set
    private var status: IntegrationStatus? = null
    private var configRequest: Any? = null
    private var platform: String? = null
    private var title: String? = null
    private var previous: EntityState? = null
    private var historyGen = 0
    private var historyDaysInFlight: Int? = null
    private var interruptedHistoryDays: Int? = null
    private var source: RegistryConnection? = null
    private var busy = false
    private var error: String? = null
    private var uncertainEnable = false
    private var enableTimeout: Runnable? = null
    private var notice: String? = null
    private val T = Catalog("vitro")
    private val disconnect = ctx.watchConnection { connected ->
        if (!connected) ctx.main.post { refreshActions() }
    }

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
        source = ctx.connection() as? RegistryConnection
        pending = true
        // Keep the previous explanation while refreshing, but retire all its actions and requests.
        configRequest = null
        // A restart can turn a loaded integration into one that is retrying.
        if (status?.state == "loaded") status = null
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, response, error ->
            val answer = if (ok) UnavailableEntry.read(id, response) else null
            val notFound = !ok && error?.opt("code") == "not_found"
            ctx.main.post {
                if (request != generation || !current()) return@post
                pending = false
                if (entry?.configId != answer?.configId || answer?.disabledBy != null) status = null
                entry = answer
                unknown = notFound
                if (uncertainEnable && answer != null && answer.disabledBy == null) {
                    this.error = null
                    uncertainEnable = false
                }
                if (answer != null && answer.platform != platform) loadTitle(answer.platform)
                if (initial == null) host.rebind() else render()
            }
        }
    }

    private fun verified() = source?.takeIf { it == ctx.connection() && ctx.haConnected() && !ctx.scope.lookOnly && it.verifiedAdmin }

    // auth/current_user can arrive after the registry. Never retain a config entry or its options.
    private fun integrationStatus(): IntegrationStatus? {
        if (verified() == null) {
            configRequest = null
            status = null
            return null
        }
        val item = entry ?: return null
        val configId = item.configId ?: return null
        if (!pending && configRequest == null) {
            val request = Any()
            configRequest = request
            val message = JSONObject().put("type", "config_entries/get_single").put("entry_id", configId)
            ctx.callWs(message) { ok, response, _ ->
                val answer = if (ok) IntegrationStatus.read(configId, response) else null
                ctx.main.post {
                    if (request !== configRequest || !current() || item !== entry || verified() == null) return@post
                    status = answer
                    render()
                }
            }
        }
        return status
    }

    // An unloaded integration's title may not be in the dashboard's dictionary.
    private fun loadTitle(domain: String) {
        platform = domain
        val key = "component." + domain + ".title"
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
        val mine = ++historyGen
        historyDaysInFlight = days
        interruptedHistoryDays = null
        val endMs = (end * 1000).toLong()
        val message = JSONObject().put("type", "history/history_during_period")
            .put("start_time", HaGraph.isoString(endMs - days * 86400000L)).put("end_time", HaGraph.isoString(endMs))
            .put("entity_ids", JSONArray().put(id)).put("minimal_response", true).put("no_attributes", true)
        ctx.callWs(message) { ok, response, error ->
            if (!ok || response !is JSONObject) {
                val lost = !ok && AskWhenBack.isLost(error)
                ctx.main.post {
                    if (mine != historyGen || !current()) return@post
                    historyDaysInFlight = null
                    if (lost && previous == null) interruptedHistoryDays = days
                }
                return@callWs
            }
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
                if (mine != historyGen || !current()) return@post
                historyDaysInFlight = null
                if (last != null) {
                    previous = initial?.copy(state = last, lastChanged = time)
                    render()
                } else if (days < 30) history(end, if (days == 1) 7 else 30)
            }
        }
    }

    override fun bind(state: EntityState?) {
        if (source != ctx.connection() && ctx.haConnected()) onReconnected() else render()
    }

    fun refreshActions() {
        if (current()) render()
    }

    override fun onReconnected() {
        if (!current()) return
        cancelEnableTimeout()
        if (busy) {
            error = T("vitro.more_info.enable_unknown")
            uncertainEnable = true
        }
        busy = false
        readEntry()
        if (previous == null) {
            val resumeDays = interruptedHistoryDays ?: historyDaysInFlight
            val end = initial?.lastChanged
            if (resumeDays != null && end != null && end.isFinite() && end > 0) history(end, resumeDays)
        }
        render()
    }

    fun close() {
        closed = true
        historyGen++
        cancelEnableTimeout()
        disconnect()
    }

    private fun render() {
        content()
        error?.let(view::error)
        notice?.let(view::line)
        val item = entry ?: return
        val connection = admin(item) ?: return
        if (item.canEnable) {
            view.action(word("enable_entity"), accent = true, busy = busy) {
                if (!busy && admin(item) == connection) enable(connection)
            }
            return
        }
        val device = item.disabledBy == "device" && item.device != null
        val segment = if (device) item.device.orEmpty() else item.platform
        if (!segment.matches(Regex("[a-zA-Z0-9_-]+"))) return
        view.action(word(if (device) "open_device" else "open_integration"), accent = false) {
            if (admin(item) != connection) return@action
            host.dismiss()
            ctx.navigate(if (device) "/config/devices/device/$segment" else "/config/integrations/integration/$segment")
        }
    }

    private fun admin(item: UnavailableEntry): RegistryConnection? {
        if (pending || !current() || item !== entry || !settingsAllowed()) return null
        return verified()
    }

    private fun cancelEnableTimeout() {
        enableTimeout?.let(ctx.main::removeCallbacks)
        enableTimeout = null
    }

    // A lost answer permits a fresh read only. Even a successful request needs a matching entry.
    private fun enable(connection: RegistryConnection) {
        cancelEnableTimeout()
        val request = ++generation
        error = null
        uncertainEnable = false
        busy = true
        render()
        val timeout = Runnable {
            if (generation != request || !busy || !current()) return@Runnable
            enableTimeout = null
            busy = false
            error = T("vitro.more_info.enable_unknown")
            uncertainEnable = true
            readEntry()
            render()
        }
        enableTimeout = timeout
        ctx.main.postDelayed(timeout, ENABLE_WAIT_MS)
        val message = JSONObject().put("type", "config/entity_registry/update")
            .put("entity_id", id).put("disabled_by", JSONObject.NULL)
        connection.update(message) { outcome, reply ->
            val answer = UnavailableEntry.read(id, reply?.optJSONObject("entity_entry"))
            val lost = outcome == ServiceCallOutcome.UNKNOWN || (outcome == ServiceCallOutcome.ACCEPTED && answer == null)
            val restart = reply?.opt("require_restart") == true
            val delay = (reply?.opt("reload_delay") as? Number)?.toInt() ?: 0
            ctx.main.post {
                if (generation != request || !busy || !current()) return@post
                cancelEnableTimeout()
                busy = false
                if (lost || connection != ctx.connection()) {
                    error = T("vitro.more_info.enable_unknown")
                    uncertainEnable = true
                    readEntry()
                } else if (outcome == ServiceCallOutcome.REFUSED || answer == null || answer.disabledBy != null) {
                    error = T("vitro.more_info.enable_refused")
                } else {
                    entry = answer
                    notice = when {
                        restart -> HaText.ui("ui.dialogs.entity_registry.editor.enabled_restart_confirm")
                        delay > 0 -> HaText.ui("ui.dialogs.entity_registry.editor.enabled_delay_confirm", "delay" to delay)
                        else -> null
                    }
                }
                render()
            }
        }
    }

    private fun content() {
        val reason = entry
        view.clear()
        if (pending && reason == null && !unknown) return
        if (word("not_found_title").isEmpty()) return view.line(HaText.ui("ui.dialogs.entity_registry.editor.unavailable"))
        if (unknown) return view.message("help-circle-outline", word("not_found_title"), word("not_found"))
        if (reason == null) return view.line(HaText.ui("ui.dialogs.entity_registry.editor.unavailable"))
        val integration = title?.takeIf { reason.platform == platform } ?: reason.platform
        if (reason.disabledBy != null) {
            val description = word("disabled_by.${reason.disabledBy}", integration)
            view.message("cancel", word("disabled_title"), description.ifEmpty { HaText.ui("ui.dialogs.entity_registry.editor.entity_disabled") })
        } else {
            val config = integrationStatus()
            val description = config?.description(initial != null) ?: "not_provided"
            view.message("power-plug-off-outline", word("not_provided_title"), word(description, integration))
            val history = previous?.let { last ->
                val since = last.relativeLastChanged(ctx.now() / 1000.0)
                listOf(word("details.unavailable_since") to since.orEmpty(), word("details.last_known_state") to last.formattedState())
            }
            view.details(word("details.reason"), config?.reason, history.orEmpty())
        }
    }

    private fun word(key: String, integration: String = "") =
        HaText.ui("ui.dialogs.more_info_control.unavailable.$key", "integration" to integration)

    internal companion object {
        /**
         * How long Enable waits for Home Assistant's `config/entity_registry/update` reply before assuming the answer
         * was lost. Longer than a normal registry write or keepalive pong (10 s), while bounding the busy spinner if
         * the socket stays alive on other traffic and the reply never arrives.
         */
        const val ENABLE_WAIT_MS = 15_000L
    }
}
