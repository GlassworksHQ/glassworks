/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.AreaCardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** hui-area-card normalizes vertical before passing the features to ha-tile-container. */
internal fun areaFeatureLayout(raw: JSONObject): Pair<Boolean, Int> =
    HaGridSize.tileFeatureLayout(raw, AreaCardConfig.displayType(raw) == "compact" && raw.optBoolean("vertical"))

internal fun areaGridSize(raw: JSONObject, minimum: Boolean): HaGridSize {
    val (inline, below) = areaFeatureLayout(raw)
    val compact = AreaCardConfig.displayType(raw) == "compact"
    val vertical = compact && raw.optBoolean("vertical")
    val columns = if (inline) 12 else if (minimum && vertical) 3 else 6
    val header = if (compact) 0 else if (inline) 3 else 2
    return HaGridSize(columns, 1 + header + below + if (vertical) 1 else 0)
}

/** hui-area-controls-card-feature in frontend 20261125.5. Each feature has its own ordered list. */
internal class AreaControls(
    private val ctx: VitroCardContext,
    raw: JSONObject,
    row: LinearLayout,
) {
    private val inline = areaFeatureLayout(raw).first
    private val features = raw.optJSONArray("features")
    private val groups = List(features?.length() ?: 0) { i ->
        val controls = features?.optJSONObject(i)?.optJSONArray("controls")
        val keys = controls?.let { list ->
            (0 until list.length()).mapNotNull { index ->
                when (val item = list.opt(index)) {
                    is JSONObject -> item.text("entity_id")
                    is String -> item
                    else -> null
                }
            }
        }
        Group(keys, ButtonGroup(ctx, noStretch = inline && i == 0, lineIcons = true))
    }
    private data class Group(val keys: List<String>?, val view: ButtonGroup)

    val hasFeatures get() = groups.isNotEmpty()
    val explicit = groups.flatMap { it.keys.orEmpty() }.filter { it !in DOMAINS }.toSet()
    private var slot: View? = null
    val container = if (groups.isEmpty()) row else LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        val fixed = AreaCardConfig.displayType(raw) == "compact" && ctx.cardLayout == "grid" && raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        addFeatureRows(ctx, this, row, groups.map { it.view }, inline, fixed) {
            slot = it
            row.setPaddingRelative(ctx.px(10f), 0, 0, 0)
            (row.getChildAt(1).layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.px(10f)
        }
    }

    fun measure(containerWidth: Int) {
        val slot = slot ?: return
        val halfGap = ctx.featureColumnGapCss / 2f
        val start = (containerWidth / 2f + (12f + halfGap) * ctx.dp).roundToInt()
        // ha-tile-container gives the feature a fixed track. The negative border margin
        // extends the far edge without taking width away from the weighted info column.
        val end = (container.layoutParams as LinearLayout.LayoutParams).rightMargin
        val row = slot.parent as LinearLayout
        val icon = row.getChildAt(0).layoutParams as LinearLayout.LayoutParams
        val info = row.getChildAt(1).layoutParams as LinearLayout.LayoutParams
        val minimum = row.paddingStart + icon.width + icon.marginEnd + info.marginEnd
        (slot.layoutParams as LinearLayout.LayoutParams).apply {
            width = (containerWidth - end - start).coerceAtLeast(0)
            // Once the name reaches zero, the icon and its gaps can overflow .content.
            // MirrorLinearLayout mirrors the resolved physical bounds after measurement.
            leftMargin = (start - minimum).coerceAtMost(0)
            rightMargin = end
        }
    }

    fun bind(members: List<String>, excluded: Set<String>, areaKnown: Boolean) {
        if (groups.isEmpty()) return
        val states = members.mapNotNull { ctx.store[it] }
        for ((keys, view) in groups) {
            val buttons = (keys ?: DOMAINS).mapNotNull { key ->
                when {
                    !areaKnown -> null
                    key in DOMAINS -> domainButton(key, members, states)
                    key in excluded -> null
                    else -> ctx.store[key]?.let { button(key, it, explicit = true) { listOf(key) } }
                }
            }
            view.bind(if (keys == null) buttons.take(4) else buttons)
        }
        // An empty feature still owns a grid cell and its gap, but has no button height.
        val first = if (inline) 1 else 0
        val columns = if (inline) 2 else 1
        for (i in 1 until container.childCount) {
            val start = first + (i - 1) * columns
            val visible = (start until minOf(start + columns, groups.size)).any { groups[it].view.childCount > 0 }
            val line = container.getChildAt(i)
            val height = if (visible) ctx.px(FEATURE_HEIGHT_CSS) else 0
            if (line.layoutParams.height != height) {
                line.layoutParams.height = height
                line.requestLayout()
            }
        }
    }

    private fun domainButton(key: String, members: List<String>, states: List<EntityState>): GroupButton? {
        val domain = key.substringBefore('-')
        val deviceClass = key.substringAfter('-', "").ifEmpty { null }
        fun inGroup(s: EntityState) = s.domain == domain && (deviceClass == null || s.deviceClass == deviceClass)
        val entities = states.filter(::inGroup)
        if (entities.isEmpty()) return null
        // ha-domain-icon follows the group, never an individual entity's icon override.
        val group = EntityState("$domain.", groupState(entities), deviceClass?.let { mapOf("device_class" to it) }.orEmpty())
        return button(key, group, explicit = false) {
            // Until HA has answered for every entity (a new view, a reconnect), the store may hold only some of the
            // area's: a tap sends nothing then, rather than a command to part of the group. A member HA has no state
            // for (a disabled one) is left out, as in HA. Read at the tap, for the answer can come before its render.
            // Nor when the group's state isn't the drawn one any more: the command is the drawn one's (#3488).
            val now = if (ctx.store.answeredAll) members.mapNotNull { ctx.store[it] }.filter(::inGroup) else emptyList()
            if (now.isNotEmpty() && groupState(now) == group.state) now.map { it.entityId } else emptyList()
        }
    }

    private fun button(key: String, state: EntityState, explicit: Boolean, targets: () -> List<String>): GroupButton {
        val active = HaStateActive.of(state)
        val action = if (active) "off" else "on"
        val labelKey = if (explicit) {
            if (active) "ui.card.common.turn_off" else "ui.card.common.turn_on"
        } else "ui.card_features.area_controls." + "$key.$action"
        val label = HaText.ui(labelKey).ifBlank {
            // Keep icon buttons named for TalkBack before HA's first translation download.
            if (!explicit && state.domain == "cover") {
                HaText.ui(if (active) "ui.card.cover.close_cover" else "ui.card.cover.open_cover")
            } else {
                val toggle = HaText.ui("ui.panel.lovelace.editor.action-editor.actions.toggle")
                val target = if (explicit) state.friendlyName else key
                "$toggle $target"
            }
        }
        val color = if (active) HaStateColor.of(ctx, state) ?: ctx.theme.activeColor(state.domain) else null
        return GroupButton(key, MdiIcons.resolveIconName(null, state), label, disabled = false, activeColor = color) {
            val ids = targets().ifEmpty { return@GroupButton }
            // HA 20261125.5 tests literal "on" even for a single player or thermostat. Use
            // the label's active state for explicit entities. Domain states are already grouped.
            val service = if (state.domain == "cover" && (state.state == "opening" || state.state == "closing")) "stop_cover"
                else ToggleGroupCardView.toggleAction(state.domain, !active)
            ctx.callService(state.domain, service, JSONObject().put("entity_id", JSONArray(ids)), null)
        }
    }

    /** common/entity/group_entities.ts checks for motion before deciding whether a cover is open. */
    private fun groupState(entities: List<EntityState>): String {
        if (entities.all { it.state == "unavailable" }) return "unavailable"
        if (entities.all { it.state == "unavailable" || it.state == "unknown" }) return "unknown"
        if (entities.first().domain == "cover") {
            return listOf("opening", "closing", "open").firstOrNull { value -> entities.any { it.state == value } } ?: "closed"
        }
        return if (entities.any { it.state == "on" }) "on" else "off"
    }

    private companion object {
        val DOMAINS = listOf("light", "fan", "cover-shutter", "cover-blind", "cover-curtain", "cover-shade",
            "cover-awning", "cover-garage", "cover-gate", "cover-door", "cover-window", "cover-damper", "switch")
    }
}
