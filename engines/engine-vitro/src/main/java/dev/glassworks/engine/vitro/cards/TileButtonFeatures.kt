/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Rect
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What `hui-button-card-feature` presses. */
private val PRESSABLE = setOf("button", "input_button", "scene", "script")

/**
 * HA's `hui-button-card-feature`: one button, "Press" or its `action_name`, that presses the button, or turns the scene or the
 * script on, with `data` as its variables, and shows how that went ([FeatureTextButton.working]). A script that needs a field
 * `data` doesn't fill opens its More Info instead, where Home Assistant asks for it.
 */
internal fun TileCardView.buildButtonFeature(cfg: JSONObject, entityId: String): View {
    val ctx = cardContext
    val group = TextButtonGroup(ctx)
    val domain = entityId.substringBefore('.')
    // `data ? { variables: data } : {}`.
    val data = cfg.opt("data")?.takeUnless { it == JSONObject.NULL || it == "" || it == false || (it as? Number)?.toDouble() == 0.0 }
    var asking = false

    fun ready() = ctx.store[entityId]?.let { it.state != "unavailable" } == true
    fun run() = group.at(0).working { answered ->
        val call = JSONObject().put("entity_id", entityId)
        if (data != null) call.put("variables", if (data is JSONObject) JSONObject(data.toString()) else data)
        ctx.callServiceThen(domain, if (domain == "button" || domain == "input_button") "press" else "turn_on", call, null, answered)
    }

    fun press() {
        if (asking || group.at(0).busy || !ready()) return
        if (domain != "script") return run()
        asking = true
        ctx.scope.taps?.waits()
        val home = HaConfirmDialog.home
        val forms = ctx.session.scriptForms
        val request = forms.begin(entityId, data, OpenWindows.beside(ctx.context))
        // By its registry name, which a renamed script keeps, and as Home Assistant has it now: a script reloaded since the
        // last press may need a field more. One that HA doesn't list runs, as there; without an answer it doesn't.
        ScriptServices.service(ctx, entityId, fresh = true) { _, service, read ->
            asking = false
            ctx.scope.taps?.ended()
            val fields = service?.optJSONObject("fields")
            fun missing(field: String) = fields?.optJSONObject(field)?.opt("required") == true && (data as? JSONObject)?.has(field) != true
            val needsForm = !read || fields?.keys()?.asSequence()?.any(::missing) == true
            val active = home == HaConfirmDialog.home && isAttachedToWindow && ready()
            if (!active || !needsForm) {
                forms.discard(request)
                if (active) run()
                return@service
            }
            forms.finish(request, fields.takeIf { read }) { values ->
                val open = forms.open
                if (values == null || open == null || ctx.scope.lookOnly) {
                    values?.clear()
                    ctx.openMoreInfo(entityId)
                } else {
                    ctx.scope.telling(CardScope.Opens.MORE_INFO) { id: String -> open(id, values) }(entityId)
                }
            }
        }
    }
    val name = cfg.opt("action_name")?.takeUnless { it == JSONObject.NULL }?.let(::jsString) ?: HaText.ui("ui.card.button.press")
    featureBinders += { s ->
        val shown = s != null && s.domain in PRESSABLE
        group.visibility = if (shown) VISIBLE else GONE
        if (s != null && shown) group.bind(listOf(TextButton(name, name, s.state == "unavailable", onTap = ::press)))
    }
    return group
}

/**
 * HA's `hui-timer-presets-card-feature`: the presets saved with the timer (its registry entry's), each a button that starts the
 * timer with that duration, or with `style: dropdown` a menu of them. A timer without any shows nothing.
 */
internal fun TileCardView.buildTimerPresetsFeature(cfg: JSONObject, entityId: String): View {
    val ctx = cardContext
    var waiting = HaRelease.hasReported(HaChange.REGISTRY_STREAMS, ctx.haConfig())
    var presets: List<Int> = emptyList()
    fun start(seconds: Int) {
        val now = ctx.store[entityId]
        if (now != null && now.state != "unavailable" && seconds in presets) {
            ctx.callService("timer", "start", JSONObject().put("entity_id", entityId).put("duration", seconds), null)
        }
    }

    val show: (EntityState?) -> Unit
    val view: View
    if (cfg.opt("style") == "dropdown") {
        view = buildMediaPlayerDropdownFeature(
            entityId = entityId, bit = 0, requireNonEmptyModes = true, attribute = "", modesAttribute = "", configured = null, service = "start",
            labelKey = "ui.card.timer.presets", domain = "timer", slotIcon = "mdi:timer-outline",
            own = DropdownOptions({ presets.map { "$it" to MoreInfoTimerView.presetLabel(it) } }) { start(it.toInt()) },
        )
        show = featureBinders.removeAt(featureBinders.lastIndex)
    } else {
        val group = TextButtonGroup(ctx)
        view = group
        show = { s ->
            val shown = s != null && s.domain == "timer" && presets.isNotEmpty()
            group.visibility = if (shown) VISIBLE else GONE
            if (s != null && shown) group.bind(presets.map { p ->
                val label = MoreInfoTimerView.presetLabel(p)
                TextButton(label, HaText.ui("ui.dialogs.more_info_control.timer.preset.set", "value" to label), s.state == "unavailable") { start(p) }
            })
        }
    }
    featureBinders += { state ->
        if (waiting && state?.domain == "timer") view.visibility = View.INVISIBLE else show(state)
    }
    renewingSubscription {
        ctx.whileShown.hold {
            ctx.session.entityRegistryEntries.watch(entityId) { entry ->
                waiting = false
                presets = MoreInfoTimerView.presetsOf(entry?.optJSONObject("options")?.optJSONObject("timer")?.optJSONArray("presets"))
                show(ctx.store[entityId])
                refreshFeatureLayout?.invoke()
            }
        }
    }
    return view
}

/** Whether [s] has a date for `hui-date-set-card-feature` to set. */
private fun hasDate(s: EntityState): Boolean =
    s.domain == "date" || s.domain == "datetime" || s.domain == "input_datetime" && s.attributes["has_date"] == true

/** HA's `hui-date-set-card-feature`: "Set date", which opens the date picker at the entity's date and sets the one picked. */
internal fun TileCardView.buildDateSetFeature(entityId: String): View {
    val ctx = cardContext
    val group = TextButtonGroup(ctx)
    var dialog: DatePickerDialog? = null
    fun usable(s: EntityState?) = s != null && hasDate(s) && s.state != "unavailable" && s.state != "unknown"

    fun set(day: LocalDate) {
        val now = ctx.store[entityId]?.takeIf(::hasDate) ?: return
        val call = JSONObject().put("entity_id", entityId)
        when (now.domain) {
            "datetime" -> ctx.callService("datetime", "set_value", call.put("datetime", atDay(now.state, day) ?: return), null)
            "date" -> ctx.callService("date", "set_value", call.put("date", day.toString()), null)
            else -> ctx.callService("input_datetime", "set_datetime", call.put("date", day.toString()), null)
        }
    }

    fun open() {
        val now = ctx.store[entityId]
        if (dialog != null || !usable(now)) return
        val day = Regex("""^\d{4}-\d{2}-\d{2}""").find(now?.state.orEmpty())?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        // On the screen: the dialog's window needn't start where this one does.
        val at = IntArray(2).also(group::getLocationOnScreen)
        val box = Rect(at[0], at[1], at[0] + group.width, at[1] + group.height)
        dialog = DatePickerDialog(ctx, day, ::set, anchor = box) { dialog = null }.takeIf { it.show() }
    }
    renewingSubscription { { dialog?.close() } }
    featureBinders += { s ->
        val shown = s != null && hasDate(s)
        group.visibility = if (shown) VISIBLE else GONE
        if (shown) HaText.ui("ui.card.date.set_date").let { group.bind(listOf(TextButton(it, it, !usable(s), onTap = ::open))) }
    }
    return group
}

/** [state]'s time of day on this panel, on [day], as JavaScript's `toISOString` writes it; null for a state that's no time. */
internal fun atDay(state: String, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String? {
    val at: Instant = runCatching { OffsetDateTime.parse(state).toInstant() }.getOrNull() ?: return null
    return ISO.format(day.atTime(at.atZone(zone).toLocalTime()).atZone(zone).withZoneSameInstant(ZoneOffset.UTC))
}

private val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
