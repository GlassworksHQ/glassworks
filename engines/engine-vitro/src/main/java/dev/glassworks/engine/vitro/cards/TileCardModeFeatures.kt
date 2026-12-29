/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.text.TextUtils
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject

// Mode-select and command tile features ported from HA frontend 20261125.1:
// `alarm-modes`, `lock-commands`, `select-options` (dropdown & buttons + options filter),
// and `climate-hvac-modes` (icons & dropdown + hvac_modes filter).

private val TileCardView.ctx: VitroCardContext get() = cardContext

private val ALARM_DISARM_ONLY_STATES = setOf("triggered", "arming", "pending")

/**
 * HA's `ha-control-select-menu` as `HuiModeSelectCardFeatureBase` renders it (`show-arrow`, `hide-label`):
 * with [hasLeadingIcon] false (`select-options`), `paddingStart = 20dp` and child 0 is [valueView];
 * with [hasLeadingIcon] true (`climate-hvac-modes`), `paddingStart = 10dp`, child 0 is [leadingIcon] (20×20dp,
 * `marginEnd = 10dp`), child 1 is [valueView], child 2 is [arrowIcon] (20×20dp, `marginStart = 10dp`).
 */
internal class SelectMenuControl(
    val box: HaSelectMenuBox,
    private val fill: GradientDrawable,
    val leadingIcon: MdiIconView?,
    val valueView: TextView,
    val arrowIcon: MdiIconView,
) {
    fun bind(ctx: VitroCardContext, text: String, unavailable: Boolean, iconName: String? = null) {
        fill.setColor(inkOpacity(ctx.featureDisabled, 0.2f))
        val fg = if (unavailable) ctx.featureDisabled else ctx.primaryInk
        // `ha-control-select-menu` only disables itself while unavailable: the value the caller passes stays, greyed.
        valueView.setTextIfChanged(text)
        valueView.setTextColor(fg)
        if (leadingIcon != null && iconName != null) leadingIcon.setIcon(iconName, fg)
        arrowIcon.setIcon("mdi:menu-down", fg)
        box.isEnabled = !unavailable
        box.isClickable = !unavailable
    }
}

internal fun buildSelectMenuControl(
    ctx: VitroCardContext,
    hasLeadingIcon: Boolean,
    label: String,
    onTap: (HaSelectMenuBox) -> Unit,
): SelectMenuControl {
    val valueView = cutTextView(ctx, 14f, ctx.primaryInk, Inter.REGULAR).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setCssLetterSpacing(HaSelectMenuBox.VALUE_LETTER_SPACING_EM)
        // `.select-anchor { text-align: left }` is physical: the value stays on the left of its box in a right-to-left page.
        if (rtlByHand(this)) gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
    }
    var leading: MdiIconView? = null
    lateinit var arrow: MdiIconView
    // `.select-anchor` is a flex row: the icon on the right in a right-to-left page and the arrow on the left (#3104).
    val fill = featureFill(ctx)
    val box = object : HaSelectMenuBox(ctx.context, fill), ReadsTileOriginY {
        private val insets = FeatureIconInsets(ctx)

        // `.icon` is a flex box, so its icon is in the row's middle whatever draws it.
        override fun readOriginY(card: View) {
            for (i in 0 until childCount) (getChildAt(i) as? MdiIconView)?.let { insets.place(it, card, this) }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            mirrorChildren(this)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(ctx.px(if (hasLeadingIcon) 10f else 20f), 0, ctx.px(10f), 0)
        featureRipple(ctx)
        isClickable = true
        contentDescription = label
        if (hasLeadingIcon) {
            leading = MdiIconView(ctx.context).also {
                addView(it, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginEnd = ctx.px(10f) })
            }
        }
        addView(valueView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        arrow = MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.primaryInk) }
        addView(arrow, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
        setGuardedClickListener { if (isEnabled) onTap(this) }
    }
    return SelectMenuControl(box, fill, leading, valueView, arrow)
}

/**
 * Checks whether HA's entity registry has a non-empty `options.<domainKey>.default_code` for [entityId], matching
 * HA's `setProtectedAlarmControlPanelMode` (`data/alarm_control_panel.ts`) and `callProtectedLockService`
 * (`data/lock.ts`). When true, HA skips `showEnterCodeDialog` and leaves `code` omitted from the service payload so
 * HA Core applies the stored `default_code` server-side (also matching `EntityRowControls.kt` and `MoreInfoSheet.kt`).
 */
private fun checkRegistryDefaultCode(
    ctx: VitroCardContext,
    entityId: String,
    domainKey: String,
    onResult: (hasDefaultCode: Boolean) -> Unit,
) {
    ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
        val hasDefault = ok && (result as? JSONObject)?.optJSONObject("options")?.optJSONObject(domainKey)
            ?.opt("default_code")?.let { it != JSONObject.NULL && it.toString().isNotEmpty() } == true
        ctx.main.post { onResult(hasDefault) }
    }
}

/**
 * Reads an optional string-list filter ([key]) from a feature config. Returns null only when absent or JSON null;
 * any non-array value returns an empty list so a malformed filter never exposes more buttons than listed.
 */
internal fun JSONObject?.configuredStringList(key: String): List<String>? {
    if (this == null || !has(key) || isNull(key)) return null
    val arr = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { arr.opt(it) as? String }
}

/**
 * `hui-alarm-modes-card-feature.ts`: for an `alarm_control_panel`, shows a single Disarm `ha-control-button` while
 * `triggered`, `arming` or `pending`, and an `ha-control-select` of the supported modes in HA's reversed order
 * (filtered by `modes` when configured) otherwise. Asks for a code via [HaCodeDialog] when `setProtectedAlarmControlPanelMode`
 * requires one and no `default_code` is stored in the entity registry.
 */
internal fun TileCardView.buildAlarmModesFeature(cfg: JSONObject?, entityId: String): View {
    val configured = cfg.configuredStringList("modes")
    val select = HaControlSelect(ctx)
    val disarmGroup = ButtonGroup(ctx)
    val holder = FrameLayout(ctx.context).apply {
        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(disarmGroup, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    var shownModes: List<String>? = null
    var detached = false
    var requestGen = 0
    var bind: (EntityState?) -> Unit = {}
    renewingSubscription {
        detached = false
        {
            detached = true
            requestGen++
            bind(ctx.store[entityId])
        }
    }

    fun setMode(mode: String, optimistic: Boolean) {
        val cur = ctx.store[entityId] ?: return
        val spec = ALARM_MODES_BY_NAME[mode] ?: return
        val gen = ++requestGen
        val disarm = mode == "disarmed"
        val codeFormat = cur.attributes["code_format"]?.toString()?.takeIf { it.isNotEmpty() }
        val needsCode = (disarm && codeFormat != null) ||
            (!disarm && cur.attributes["code_arm_required"] == true && codeFormat != null)

        fun send(code: String?) {
            val latest = ctx.store[entityId]
            if (detached || gen != requestGen || latest == null || latest.state == "unavailable") {
                if (gen == requestGen) bind(latest)
                return
            }
            val payload = JSONObject().put("entity_id", entityId)
            if (code != null) payload.put("code", code)
            if (optimistic) {
                ctx.callOptimistic(ctx.proposed(entityId, mode), "alarm_control_panel", spec.service, payload)
            } else {
                ctx.callService("alarm_control_panel", spec.service, payload, null)
            }
        }

        if (!needsCode) {
            send(null)
            return
        }
        val over = OpenWindows.spot(ctx.context)
        checkRegistryDefaultCode(ctx, entityId, "alarm_control_panel") { hasDefaultCode ->
            val latest = ctx.store[entityId]
            if (detached || gen != requestGen || latest == null || latest.state == "unavailable") {
                if (gen == requestGen) bind(latest)
                return@checkRegistryDefaultCode
            }
            if (hasDefaultCode) {
                // HA's setProtectedAlarmControlPanelMode leaves `code` undefined when default_code is configured;
                // HA Core applies the registry default_code server-side.
                send(null)
            } else {
                val title = HaText.ui(if (disarm) "ui.card.alarm_control_panel.disarm" else "ui.card.alarm_control_panel.arm")
                    .ifEmpty { if (disarm) "Disarm" else "Arm" }
                HaCodeDialog.ask(
                    ctx = ctx,
                    codeFormat = codeFormat,
                    title = title,
                    submitText = title,
                    onCancel = { if (gen == requestGen) bind(ctx.store[entityId]) },
                    over = over,
                    onCode = { code -> send(code) },
                )
            }
        }
    }

    bind = { s ->
        val supported = s != null && s.domain == "alarm_control_panel"
        holder.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val disarmOnly = s.state in ALARM_DISARM_ONLY_STATES
            disarmGroup.visibility = if (disarmOnly) VISIBLE else GONE
            select.visibility = if (disarmOnly) GONE else VISIBLE
            if (disarmOnly) {
                disarmGroup.bind(
                    listOf(
                        GroupButton(
                            key = "disarm",
                            icon = "mdi:shield-off",
                            label = HaText.ui("ui.card.alarm_control_panel.disarm").ifEmpty { "Disarm" },
                            disabled = false,
                        ) { setMode("disarmed", optimistic = false) },
                    ),
                )
            } else {
                val supportedModes = supportedAlarmModes(s).reversed()
                val modes = filterModes(supportedModes, configured)
                if (modes != shownModes) {
                    shownModes = modes
                    select.setOptions(
                        modes.map { mode ->
                            val spec = ALARM_MODES_BY_NAME.getValue(mode)
                            HaControlSelect.Option(
                                value = mode,
                                icon = spec.icon,
                                label = null,
                                ariaLabel = alarmModeLabel(mode).ifEmpty { mode },
                            ) { v ->
                                val cur = ctx.store[entityId] ?: return@Option
                                if (cur.state == "unavailable") return@Option
                                if (v == cur.state) {
                                    requestGen++
                                    return@Option
                                }
                                setMode(v, optimistic = true)
                            }
                        },
                    )
                }
                val current = supportedModes.firstOrNull { it == s.state }
                val color = HaStateColor.of(ctx, s) ?: featureColor(s)
                select.bind(current, color, s.state == "unavailable", background = ctx.featureDisabled)
            }
        }
    }
    featureBinders += PendingFeature { s, colorsOnly ->
        if (colorsOnly && s != null && select.visibility == VISIBLE) {
            select.repaint(HaStateColor.of(ctx, s) ?: featureColor(s), ctx.featureDisabled)
        } else {
            bind(s)
        }
    }
    return holder
}

/**
 * `callProtectedLockService` for the lock [entityId]: sends `lock`, `unlock` or `open`, with a code asked for in
 * [HaCodeDialog] when the lock has a `code_format` and its entity registry entry no `default_code`. A later request for the
 * lock, from here or anywhere else ([LockRequests]), or the card going away, takes back one that still asks. `sent` runs
 * once the call went out, and never for one that didn't: not without a connection either, where the call only says so.
 */
internal fun TileCardView.protectedLock(entityId: String): (service: String, sent: () -> Unit) -> Unit {
    var detached = false
    // A card that left and came back doesn't go on with what it asked before.
    var stay = 0
    renewingSubscription {
        detached = false
        {
            detached = true
            stay++
        }
    }
    return invoke@{ service, sent ->
        val cur = ctx.store[entityId] ?: return@invoke
        val asked = stay
        val request = LockRequests.next(ctx.store, entityId)
        fun goesOn() = !detached && asked == stay && request.last && ctx.store[entityId]?.let { it.state != "unavailable" } == true
        fun send(code: String?) {
            if (!goesOn()) return
            val payload = JSONObject().put("entity_id", entityId)
            if (code != null) payload.put("code", code)
            val connected = ctx.haConnected()
            ctx.callService("lock", service, payload, null)
            if (connected) sent()
        }
        val codeFormat = cur.attributes["code_format"]?.toString()?.takeIf { it.isNotEmpty() }
        if (codeFormat == null) {
            send(null)
            return@invoke
        }
        val over = OpenWindows.spot(ctx.context)
        checkRegistryDefaultCode(ctx, entityId, "lock") { hasDefaultCode ->
            if (!goesOn()) return@checkRegistryDefaultCode
            if (hasDefaultCode) {
                // HA's callProtectedLockService leaves `code` undefined when default_code is configured;
                // HA Core applies the registry default_code server-side.
                send(null)
            } else {
                val label = HaText.ui(when (service) {
                    "unlock" -> "ui.card.lock.unlock"
                    "open" -> "ui.card.lock.open"
                    else -> "ui.card.lock.lock"
                })
                HaCodeDialog.ask(ctx, codeFormat = "text", title = label, submitText = label, over = over) { code -> send(code) }
            }
        }
    }
}

/**
 * `hui-lock-commands-card-feature.ts`: for a `lock`, an `ha-control-button-group` of Lock (`mdi:lock`) and Unlock
 * (`mdi:lock-open-variant`), disabled per `canLock` / `canUnlock`. Both go through [protectedLock].
 */
internal fun TileCardView.buildLockCommandsFeature(entityId: String): View {
    val group = ButtonGroup(ctx, guardTap = true, absorbDisabled = true)
    val invokeLock = protectedLock(entityId)

    featureBinders += { s ->
        val supported = s != null && s.domain == "lock"
        group.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            group.bind(
                listOf(
                    GroupButton(
                        key = "lock",
                        icon = "mdi:lock",
                        label = HaText.ui("ui.card.lock.lock").ifEmpty { "Lock" },
                        disabled = !canLock(s),
                    ) { invokeLock("lock") {} },
                    GroupButton(
                        key = "unlock",
                        icon = "mdi:lock-open-variant",
                        label = HaText.ui("ui.card.lock.unlock").ifEmpty { "Unlock" },
                        disabled = !canUnlock(s),
                    ) { invokeLock("unlock") {} },
                ),
            )
        }
    }
    return group
}

/**
 * `hui-select-options-card-feature.ts` on `HuiModeSelectCardFeatureBase`: for `select` or `input_select`, filters
 * `attributes.options` by `options` when configured, and renders either `ha-control-select` (`style: buttons`) or
 * `ha-control-select-menu` (`style: dropdown`, default).
 */
internal fun TileCardView.buildSelectOptionsFeature(cfg: JSONObject?, entityId: String): View {
    val style = cfg?.optString("style", "").orEmpty().ifEmpty { "dropdown" }
    val configured = cfg.configuredStringList("options")

    fun supported(s: EntityState): List<String> =
        (s.attributes["options"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()

    fun filtered(s: EntityState): List<String> = filterModes(supported(s), configured)
    fun optionLabel(s: EntityState, opt: String): String = HaDisplay.stateLabel(s.copy(state = opt)) ?: opt

    fun pickOption(opt: String) {
        val cur = ctx.store[entityId] ?: return
        if (cur.state == "unavailable" || opt.isEmpty() || opt == cur.state || opt !in supported(cur)) return
        ctx.callOptimistic(
            cur.copy(state = opt),
            cur.domain,
            "select_option",
            JSONObject().put("entity_id", entityId).put("option", opt),
        )
    }

    if (style == "buttons") {
        val select = HaControlSelect(ctx)
        var shownOpts: List<Pair<String, String>>? = null
        featureBinders += { s ->
            val ok = s != null && (s.domain == "select" || s.domain == "input_select")
            select.visibility = if (ok) VISIBLE else GONE
            if (s != null && ok) {
                val opts = filtered(s).map { it to optionLabel(s, it) }
                if (opts != shownOpts) {
                    shownOpts = opts
                    select.setOptions(
                        opts.map { (value, label) ->
                            HaControlSelect.Option(value, icon = null, label = label, ariaLabel = label) { v -> pickOption(v) }
                        },
                    )
                }
                select.bind(s.state, featureColor(s), s.state == "unavailable", background = ctx.featureDisabled)
            }
        }
        return select
    }

    val menu = buildSelectMenuControl(
        ctx = ctx,
        hasLeadingIcon = false,
        label = HaText.ui("ui.card.select.option").ifEmpty { "Option" },
    ) { anchor ->
        val cur = ctx.store[entityId] ?: return@buildSelectMenuControl
        if (cur.state == "unavailable") return@buildSelectMenuControl
        val opts = filtered(cur)
        anchor.showOptions(ctx.theme, opts.map { it to optionLabel(cur, it) }, cur.state, ::pickOption)
    }
    featureBinders += { s ->
        val ok = s != null && (s.domain == "select" || s.domain == "input_select")
        menu.box.visibility = if (ok) VISIBLE else GONE
        if (s != null && ok) {
            val unavailable = s.state == "unavailable"
            val opts = filtered(s)
            val text = if (!unavailable && s.state in opts) optionLabel(s, s.state) else ""
            menu.bind(ctx, text, unavailable)
        }
    }
    return menu.box
}

/**
 * `hui-climate-hvac-modes-card-feature.ts` on `HuiModeSelectCardFeatureBase`: for `climate`, renders either
 * `ha-control-select` (`style: icons`, default) or `ha-control-select-menu` (`style: dropdown`) with the current
 * mode's icon (falling back to `mdi:thermostat` when no option matches).
 */
internal fun FeatureHost.buildClimateHvacModesFeature(cfg: JSONObject?, entityId: String): View {
    val style = cfg?.optString("style", "").orEmpty().ifEmpty { "icons" }
    val configured = cfg.configuredStringList("hvac_modes")

    fun pickMode(mode: String) {
        val cur = ctx.store[entityId] ?: return
        if (mode.isEmpty() || mode == cur.state || cur.state == "unavailable") return
        ctx.callOptimistic(
            cur.copy(state = mode),
            "climate",
            "set_hvac_mode",
            JSONObject().put("entity_id", entityId).put("hvac_mode", mode),
        )
    }

    if (style == "dropdown") {
        val menu = buildSelectMenuControl(
            ctx = ctx,
            hasLeadingIcon = true,
            label = HaText.ui("ui.card.climate.mode").ifEmpty { "Mode" },
        ) { anchor ->
            val cur = ctx.store[entityId] ?: return@buildSelectMenuControl
            if (cur.state == "unavailable") return@buildSelectMenuControl
            val modes = hvacModeOptions(cur, configured)
            val labels = modes.map { it to (HaDisplay.stateLabel(cur.copy(state = it)) ?: it) }
            anchor.showOptions(ctx.theme, labels, cur.state, ::hvacModeIcon, ::pickMode)
        }
        featureBinders += { s ->
            val supported = s != null && s.domain == "climate"
            menu.box.visibility = if (supported) VISIBLE else GONE
            if (s != null && supported) {
                val unavailable = s.state == "unavailable"
                val modes = hvacModeOptions(s, configured)
                val matched = !unavailable && s.state in modes
                val text = if (matched) HaDisplay.stateLabel(s.copy(state = s.state)) ?: s.state else ""
                val icon = if (matched) hvacModeIcon(s.state) else "mdi:thermostat"
                menu.bind(ctx, text, unavailable, iconName = icon)
            }
        }
        return menu.box
    }

    val select = HaControlSelect(ctx)
    var shownModes: List<String>? = null
    featureBinders += { s ->
        val supported = s != null && s.domain == "climate"
        select.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val modes = hvacModeOptions(s, configured)
            if (modes != shownModes) {
                shownModes = modes
                select.setOptions(
                    modes.map { mode ->
                        HaControlSelect.Option(mode, hvacModeIcon(mode), null, HaDisplay.stateLabel(s.copy(state = mode)) ?: mode) { v ->
                            pickMode(v)
                        }
                    },
                )
            }
            select.bind(s.state, HaStateColor.of(ctx, s) ?: featureColor(s), s.state == "unavailable", background = ctx.featureDisabled)
        }
    }
    return select
}
