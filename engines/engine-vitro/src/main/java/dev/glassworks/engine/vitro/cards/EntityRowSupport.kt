/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoUnderlineText
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.rtlByHand
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Slice 3a row semantics ported from HA frontend 20261125.1:
 * - 2026.12 `secondary_info` (`migrateSecondaryInfoConfig` + `<state-display>`),
 * - `hui-section-row`, `hui-attribute-row`, `hui-simple-entity-row`, `hui-toggle-entity-row`,
 * - `hui-group-entity-row`, `hui-timer-entity-row`, `hui-update-entity-row`, `hui-event-entity-row`,
 * - `state-badge` entity picture drawing for rows (circular, or square for `update`).
 */
internal object EntityRowSupport {
    /** How an entity row's right-hand end is drawn. */
    enum class RowMode(
        /** A toggle at its end; with [comesAndGoes], only in some states, and the state's text in the others. */
        val switches: Boolean = false, val comesAndGoes: Boolean = false,
        /** Two lines of text at its end ([EventEndBox]). */
        val twoLines: Boolean = false,
    ) {
        STATIC_TOGGLE(switches = true),
        DYNAMIC_TOGGLE(switches = true, comesAndGoes = true),
        GROUP(switches = true, comesAndGoes = true),
        FAN(switches = true, comesAndGoes = true),
        VALVE(switches = true, comesAndGoes = true),
        PLAIN_STATE,
        SIMPLE_ENTITY,
        TIMER,
        UPDATE,
        EVENT(twoLines = true),
        CLIMATE(twoLines = true),
        HUMIDIFIER(twoLines = true),
        ATTRIBUTE,
        /** card-mod hides the state box ([EntityRowConfig.hidesEnd]): nothing at its end. */
        EMPTY,
    }

    private val STATIC_TOGGLE_DOMAINS = setOf(
        "light", "switch", "input_boolean", "automation", "siren",
    )
    private val DYNAMIC_TOGGLE_DOMAINS = setOf("remote", "vacuum", "alert")
    private val STATES_OFF = setOf("closed", "locked", "off")
    private val TOGGLE_SHOWN_STATES = setOf("on", "off", "unavailable", "unknown")

    private val SECONDARY_SUBSTITUTIONS = mapOf(
        "last-changed" to "last_changed",
        "last-updated" to "last_updated",
        "last-triggered" to "last_triggered",
        "position" to "current_position",
        "tilt-position" to "current_tilt_position",
        "area" to "area_name",
    )

    fun rowMode(rowCfg: EntityRowConfig): RowMode = ownMode(rowCfg).let { mode ->
        // hui-generic-entity-row's `catchInteraction ?? !DOMAINS_INPUT_ROW.includes(domain)`: an event's two lines and an input
        // row's control are never in that box, and a toggle or valve row's end only as text, not as a toggle ([rowStateDisplay]).
        if (rowCfg.hidesEnd && mode != RowMode.EVENT && mode !in TEXT_IN_BOX && !isInputRowDomain(rowCfg.entity)) RowMode.EMPTY else mode
    }

    /** `hui-toggle-entity-row` and `hui-valve-entity-row`: `catchInteraction=${!showToggle}`. */
    private val TEXT_IN_BOX = setOf(RowMode.STATIC_TOGGLE, RowMode.DYNAMIC_TOGGLE, RowMode.VALVE)

    private fun ownMode(rowCfg: EntityRowConfig): RowMode = when (rowCfg.rowType) {
        "attribute" -> RowMode.ATTRIBUTE
        "simple-entity" -> RowMode.SIMPLE_ENTITY
        "toggle-entity" -> RowMode.DYNAMIC_TOGGLE
        EntityRowConfig.SLIDER_ROW, EntityRowConfig.MULTI_ROW -> RowMode.PLAIN_STATE
        else -> when (rowCfg.entity.substringBefore('.')) {
            in STATIC_TOGGLE_DOMAINS -> RowMode.STATIC_TOGGLE
            in DYNAMIC_TOGGLE_DOMAINS -> RowMode.DYNAMIC_TOGGLE
            "group" -> RowMode.GROUP
            "timer" -> RowMode.TIMER
            "update" -> RowMode.UPDATE
            "event" -> RowMode.EVENT
            "valve" -> RowMode.VALVE
            "fan" -> RowMode.FAN
            // "Temporary. Once climate is rewritten, water heater should get its own row." (create-row-element.ts)
            "climate", "water_heater" -> RowMode.CLIMATE
            "humidifier" -> RowMode.HUMIDIFIER
            else -> RowMode.PLAIN_STATE
        }
    }

    /** Whether [rowCfg] shows a secondary line (`hui-generic-entity-row.ts:75`: truthy after `migrateSecondaryInfoConfig`). */
    fun hasSecondaryLine(rowCfg: EntityRowConfig): Boolean = hasSecondaryLine(rowCfg.secondaryInfoSpec ?: rowCfg.secondaryInfo)

    fun hasSecondaryLine(spec: Any?): Boolean = when (spec) {
        null -> false
        is String -> spec.isNotEmpty() && spec != "none"
        // In JavaScript `Boolean([])` is true: an empty list still renders `<state-display>`, which falls back to state.
        is List<*> -> true
        else -> false
    }

    /**
     * HA's `migrateSecondaryInfoConfig` (`entity-secondary-info-config.ts`) followed by `<state-display>` normalization.
     * Null when there is no secondary line (`null`, `""`, `"none"`).
     */
    fun migrateSecondaryInfo(spec: Any?): List<String>? = when (spec) {
        null -> null
        is String -> when {
            spec.isEmpty() || spec == "none" -> null
            spec in SECONDARY_SUBSTITUTIONS -> listOf(SECONDARY_SUBSTITUTIONS.getValue(spec))
            else -> listOf(spec)
        }
        // `entity-secondary-info-config.ts:26-32` skips non-strings; `<state-display>` normalizes only last-changed/last-updated.
        is List<*> -> spec.mapNotNull { it?.toString() }.map { s ->
            when (s) {
                "last-changed" -> "last_changed"
                "last-updated" -> "last_updated"
                else -> s
            }
        }
        else -> null
    }

    /**
     * What `<state-display .content=${config.secondary_info} .timeFormat=${config.time_format} .name=${name}>` shows
     * under a row's name, or null when no secondary line is shown.
     */
    fun secondaryDisplay(
        s: EntityState?,
        spec: Any?,
        nowMs: Long,
        haConfig: JSONObject = JSONObject(),
        rowName: String? = null,
        timeFormat: String? = null,
    ): HaStateDisplay.Display? {
        val contents = migrateSecondaryInfo(spec) ?: return null
        if (s == null) return HaStateDisplay.Display("", null)
        return HaStateDisplay.of(s, contents, nowMs, haConfig, name = rowName, timeFormat = timeFormat)
    }

    /** `hui-toggle-entity-row.ts:40`: toggle shown only for `on`, `off`, `unavailable`, `unknown`; state text otherwise. */
    fun isToggleStateShown(s: EntityState?): Boolean = s == null || s.state in TOGGLE_SHOWN_STATES

    /** Whether [mode]'s row shows its toggle while the entity is [s]: a valve's while it's open or closed, not on its way (`hui-valve-entity-row.ts`). */
    fun showsSwitch(store: EntityStore, mode: RowMode, s: EntityState?): Boolean = when (mode) {
        RowMode.STATIC_TOGGLE -> true
        RowMode.DYNAMIC_TOGGLE -> isToggleStateShown(s)
        RowMode.GROUP -> groupCanToggle(store, s)
        RowMode.FAN -> s == null || FanRow.turnsOnOrOff(s) && isToggleStateShown(s)
        RowMode.VALVE -> s == null || s.state == "open" || s.state == "closed" || s.isUnavailable
        else -> false
    }

    /** What `ha-entity-toggle` calls its switch. */
    fun toggleLabel(name: CharSequence?): String = haUi("ui.components.entity.entity-toggle.toggle", "Toggle {name}", "name" to name)

    /** What HA calls a button that turns [name] on or off. */
    fun turnLabel(name: CharSequence?, on: Boolean): String =
        if (on) haUi("ui.components.entity.entity-toggle.turn_on", "Turn {name} on", "name" to name)
        else haUi("ui.components.entity.entity-toggle.turn_off", "Turn {name} off", "name" to name)

    /** `ha-entity-toggle.ts:18`: checked when defined and not in `STATES_OFF`, `unavailable`, or `unknown`. */
    fun isToggleChecked(s: EntityState?): Boolean =
        s != null && s.state !in STATES_OFF && s.state != "unavailable" && s.state != "unknown"

    /** `hui-group-entity-row.ts:19-32`: true if any member (recursing into nested groups) is in `DOMAINS_TOGGLE`. */
    fun groupCanToggle(store: EntityStore, s: EntityState?): Boolean {
        if (s == null) return false
        val visited = HashSet<String>()
        visited += s.entityId
        fun walk(entityIds: List<*>?): Boolean {
            if (entityIds == null) return false
            for (item in entityIds) {
                val id = item as? String ?: continue
                val domain = id.substringBefore('.')
                if (domain == "group") {
                    if (visited.add(id) && walk(store[id]?.attributes?.get("entity_id") as? List<*>)) return true
                } else if (domain in ActionConfig.DOMAINS_TOGGLE) {
                    return true
                }
            }
            return false
        }
        return walk(s.attributes["entity_id"] as? List<*>)
    }

    /** Every nested group id reachable from [s], so a group row re-evaluates toggleability when deep membership changes. */
    fun nestedGroupIds(store: EntityStore, s: EntityState?): Set<String> {
        if (s == null) return emptySet()
        val found = LinkedHashSet<String>()
        val seen = HashSet<String>().apply { add(s.entityId) }
        fun walk(entityIds: List<*>?) {
            if (entityIds == null) return
            for (item in entityIds) {
                val id = item as? String ?: continue
                if (id.startsWith("group.") && seen.add(id)) {
                    found += id
                    walk(store[id]?.attributes?.get("entity_id") as? List<*>)
                }
            }
        }
        walk(s.attributes["entity_id"] as? List<*>)
        return found
    }

    /**
     * `ha-entity-toggle`'s `_callService` for its switch: `getToggleAction`'s service for the domain, `homeassistant`'s for a
     * group. Not `valve.toggle` or `light.toggle`: a valve that only opens or only closes has none, and a light HA has lost
     * track of could go the other way.
     */
    fun toggleRowEntity(ctx: VitroCardContext, entityId: String, current: EntityState?) = turnRowEntity(ctx, entityId, on = !isToggleChecked(current))

    /** Turns [entityId] on or off with the command itself, never a `toggle`: HA would take that from a state we may not have. */
    fun turnRowEntity(ctx: VitroCardContext, entityId: String, on: Boolean, answered: (Boolean) -> Unit = {}) {
        val domain = entityId.substringBefore('.')
        val current = ctx.store[entityId]
        val flipped = current?.takeIf { it.state == "on" || it.state == "off" }?.copy(state = if (on) "on" else "off")
        ctx.callOptimistic(
            flipped, if (domain == "group") "homeassistant" else domain, ToggleCommands.toggleAction(domain, on),
            JSONObject().put("entity_id", entityId), answered = answered,
        )
    }

    /**
     * Right-hand state text for [mode] on [rowCfg] at [nowMs], with `tickMs` set whenever the text updates on a 1 s
     * ticker (active `timer`, timestamp sensor / domain, or `attribute` row with relative/total `time_format`).
     */
    fun rowStateDisplay(
        mode: RowMode,
        rowCfg: EntityRowConfig,
        s: EntityState?,
        nowMs: Long,
        haConfig: JSONObject,
    ): HaStateDisplay.Display {
        if (rowCfg.hidesEnd && mode in TEXT_IN_BOX) return HaStateDisplay.Display("", null)
        if (s == null) return HaStateDisplay.Display(if (mode == RowMode.EMPTY) "" else "…", null)
        var tick: Long? = null
        val onTick: (Long) -> Unit = { ms -> tick = tick?.let { minOf(it, ms) } ?: ms }
        return when (mode) {
            RowMode.EMPTY -> HaStateDisplay.Display("", null)
            RowMode.TIMER -> HaStateDisplay.Display(HaStateDisplay.timerDisplay(s, nowMs, onTick), tick)
            RowMode.UPDATE -> HaStateDisplay.Display(HaStateDisplay.updateDisplay(s), null)
            RowMode.SIMPLE_ENTITY -> {
                if (s.domain in HaStateActive.TIMESTAMP_STATE_DOMAINS && !s.isUnavailable) {
                    HaStateDisplay.Display(HaStateDisplay.formatTimestamp(HaStateDisplay.jsDate(s.state), rowCfg.timeFormat, nowMs, onTick), tick)
                } else {
                    HaStateDisplay.Display(s.plainState(), null)
                }
            }
            RowMode.DYNAMIC_TOGGLE, RowMode.GROUP, RowMode.FAN, RowMode.VALVE, RowMode.CLIMATE, RowMode.HUMIDIFIER -> HaStateDisplay.Display(s.plainState(), null)
            RowMode.ATTRIBUTE -> attributeRowDisplay(rowCfg, s, nowMs, haConfig)
            RowMode.PLAIN_STATE, RowMode.STATIC_TOGGLE, RowMode.EVENT -> {
                val isSensorTs = s.domain == "sensor" && s.deviceClass in setOf("timestamp", "uptime")
                val isDomainTs = s.domain in HaStateActive.TIMESTAMP_STATE_DOMAINS
                if ((isSensorTs || isDomainTs) && !s.isUnavailable) {
                    val fmt = rowCfg.timeFormat ?: if (s.deviceClass == "uptime") "total" else "relative"
                    HaStateDisplay.Display(HaStateDisplay.formatTimestamp(HaStateDisplay.jsDate(s.state), fmt, nowMs, onTick), tick)
                } else {
                    HaStateDisplay.Display(s.plainState(), null)
                }
            }
        }
    }

    fun isInputRowDomain(entityId: String): Boolean = entityId.substringBefore('.') in DOMAINS_INPUT_ROW

    /** `hui-generic-entity-row.ts:121-127`: input domains skip `.state { text-align: end }`, so wrapped values align start. */
    fun alignsStateStart(mode: RowMode, entityId: String): Boolean =
        (mode == RowMode.ATTRIBUTE || mode == RowMode.SIMPLE_ENTITY) && isInputRowDomain(entityId)

    fun hasAttributeAffix(rowCfg: EntityRowConfig): Boolean {
        if (rowCfg.rowType != "attribute") return false
        val raw = rowCfg.raw ?: return false
        val p = raw.takeIf { it.has("prefix") && !it.isNull("prefix") }?.optString("prefix", "")?.takeIf { it.isNotEmpty() }
        val s = raw.takeIf { it.has("suffix") && !it.isNull("suffix") }?.optString("suffix", "")?.takeIf { it.isNotEmpty() }
        return p != null || s != null
    }

    /**
     * `hui-generic-entity-row`'s CSS flex-shrink width for a wrapping end box: 40 px badge + 24 px `.info` padding +
     * `30%` flex-basis + [full] end width; shrinks proportionally down to [widest] even when [full] > [content].
     */
    fun shrinkEndWidth(content: Int, dp: Float, full: Int, widest: Int): Int {
        var width = minOf(full, content)
        if (widest < full) {
            val basis = 0.3f * content
            val over = 40f * dp + 24f * dp + basis + full - content
            if (over > 0f) {
                val shrunk = full - over * full / (basis + full)
                width = ceil(max(shrunk, widest.toFloat()).toDouble()).toInt().coerceIn(0, minOf(full, content))
            }
        }
        return width
    }

    /** Whether an end [full] px wide has to shrink in a row of [content] px, or would but for the px it's rounded up ([shrinkEndWidth]). */
    fun tight(content: Int, dp: Float, full: Int): Boolean = 0.3f * content + 64f * dp + full > content - 1

    /**
     * Unconstrained width and widest unbreakable word width of [tv]: words break at whitespace, after a slash and
     * where Thai or Chinese does, as CSS breaks them ([RowTextWidth.widestRun]). A no-break space (HaFormat.blankBeforeUnit, before a state's unit) isn't whitespace here, so a
     * number and its unit stay one word.
     */
    fun textWrapWidths(tv: TextView): Pair<Int, Int> {
        val t = tv.text ?: ""
        val p = tv.paint
        val full = ceil(Layout.getDesiredWidth(t, p).toDouble()).toInt()
        val widest = RowTextWidth.widestRun(t) { from, to -> Layout.getDesiredWidth(t, from, to, p) }
        return full to ceil(widest.toDouble()).toInt()
    }

    /** At most [width] px and [lines] lines. Set only when they differ: a row does this in every measure, and each setter asks for a layout. */
    fun TextView.capTo(width: Int, lines: Int = maxLines) {
        if (maxLines != lines) maxLines = lines
        if (maxWidth != width) maxWidth = width
    }

    /** Lines of this text's own font's height, and one may end after a hyphen ([RowTextWidth.Breakable]). */
    fun TextView.wrapsAsCss() {
        ownFontLineHeight()
        if (transformationMethod == null && RowTextWidth.breakable(text) !== text) transformationMethod = RowTextWidth.Breakable
    }

    /** Applies CSS flex-shrink wrapping bounds to a multi-view row's end view (`valueView` or `EventEndBox`). */
    fun applyEndWrap(endView: View, content: Int, dp: Float, fontScale: Float = 1f) {
        if (endView.visibility == View.GONE || content <= 0) return
        when (endView) {
            is TextView -> {
                val (full, widest) = textWrapWidths(endView)
                val shrunk = shrinkEndWidth(content, dp, full, widest)
                val target = if (tight(content, dp, full) && !pageRtl(endView)) RowTextWidth.wrapWidth(shrunk, widest, content, dp, listOf(endView)) else shrunk
                val wraps = widest < full && target < full
                endView.capTo(if (wraps) target else Int.MAX_VALUE, lines = if (wraps) Int.MAX_VALUE else 1)
                // Lines of 22.4 px whatever font draws them: a Chinese one would grow its own (#4086).
                if (wraps) endView.wrapsAsCss()
                val add = if (wraps) (22.4f * dp * fontScale - endView.paint.getFontMetricsInt(null)).coerceAtLeast(0f) else 0f
                if (endView.lineSpacingExtra != add) endView.setLineSpacing(add, 1f)
                (endView as? GeckoUnderlineText)?.let { AttributeLink.wrap(it, if (wraps) target else 0) }
            }
            is EventEndBox -> endView.applyWrap(content, dp)
        }
    }

    /** Whether Android's own "…" would kern against the last kept character ([GeckoCutText.ellipsisKerns]). */
    fun ellipsisKerns(shown: CharSequence, keep: Int, paint: android.graphics.Paint): Boolean {
        if (keep <= 0 || keep >= shown.length) return false
        val from = if (keep >= 2 && Character.isLowSurrogate(shown[keep - 1]) && Character.isHighSurrogate(shown[keep - 2])) keep - 2 else keep - 1
        val last = shown.subSequence(from, keep).toString()
        val ellipsis = dev.glassworks.engine.vitro.ui.GeckoTextCut.ELLIPSIS
        return kotlin.math.abs(paint.measureText(last + ellipsis) - paint.measureText(last) - paint.measureText(ellipsis)) > 0.05f
    }

    /** Exact CSS line-box height for a wrapping end view (`EventEndBox` or wrapped `TextView`), or 0f if single-line. */
    fun endExactHeight(endView: View?, dp: Float, fontScale: Float): Float {
        if (endView == null || endView.visibility == View.GONE) return 0f
        return when (endView) {
            is EventEndBox -> endView.exactHeight()
            is TextView -> {
                val lines = if (endView.maxLines == 1) 1 else (endView.layout?.lineCount ?: 1)
                if (lines > 1) lines * 22.4f * dp * fontScale else 0f
            }
            else -> 0f
        }
    }

    fun buildRowValueView(ctx: VitroCardContext, alignStart: Boolean = false, link: Boolean = false): TextView {
        val tv = if (link) {
            GeckoUnderlineText(ctx.context).apply { cssStyle(ctx, 14f, ctx.primaryInk, Inter.REGULAR) }
        } else if (alignStart) {
            textView(ctx, 14f, ctx.primaryInk, Inter.REGULAR)
        } else {
            // hui-generic-entity-row.ts:221-223: `.value { direction: ltr }` + `.state { text-align: var(--float-end) }`.
            // Android maps Gravity.END directly to ALIGN_OPPOSITE (right for LTR text), so set physical LEFT in a
            // right-to-left page ([pageRtl], #3104).
            object : TextView(ctx.context) {
                override fun onRtlPropertiesChanged(layoutDirection: Int) {
                    super.onRtlPropertiesChanged(layoutDirection)
                    gravity = if (pageRtl(this)) Gravity.LEFT else Gravity.END
                }
            }.apply {
                val scaled = ctx.scaledSp(14f)
                textSize = scaled
                setTextColor(ctx.primaryInk)
                cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, scaled)
                includeFontPadding = false
            }
        }
        return tv.apply {
            maxLines = 1
            // The state's box runs from the page's start: the right in a right-to-left page, which Android's START doesn't know.
            gravity = when {
                alignStart -> if (rtlByHand(this)) Gravity.RIGHT else Gravity.START
                pageRtl(this) -> Gravity.LEFT
                else -> Gravity.END
            }
            if (!alignStart) textDirection = View.TEXT_DIRECTION_LTR
            // Greedy line breaking matches CSS/GeckoView and [EntityRowView] when a row value wraps.
            breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
        }
    }

    /** Returns the separate TextViews inside an `AttributeAffixBox` so `EntityRowLayout.snapTexts` aligns their baselines. */
    fun affixTextViews(v: View): List<TextView> = (v as? AttributeAffixBox)?.views.orEmpty()

    /**
     * `hui-attribute-row.ts:44-82` + `ha-attribute-value.ts` body alone (without prefix/suffix).
     */
    private fun attributeBodyDisplay(
        rowCfg: EntityRowConfig,
        s: EntityState,
        nowMs: Long,
        haConfig: JSONObject,
    ): HaStateDisplay.Display {
        val raw = rowCfg.raw
        val attrName = raw?.optString("attribute", "").orEmpty()
        // hui-attribute-row.ts:70-73: `suffix !== undefined && suffix !== ""` (JSON `null` also hides the unit).
        val hideUnit = raw != null && raw.has("suffix") && (raw.isNull("suffix") || raw.optString("suffix", "").isNotEmpty())
        val timeFormat = rowCfg.timeFormat
        val present = attrName in s.attributes
        val value = if (present) s.attributes[attrName] else null
        var tick: Long? = null
        val onTick: (Long) -> Unit = { ms -> tick = tick?.let { minOf(it, ms) } ?: ms }
        val dateMs: Long? = if (timeFormat != null && present) {
            when (value) {
                is String -> HaStateDisplay.jsDate(value)
                is Number -> value.toLong()
                else -> null
            }
        } else {
            null
        }
        val body = when {
            timeFormat != null && dateMs != null -> HaStateDisplay.formatTimestamp(dateMs, timeFormat, nowMs, onTick)
            !present -> "—"
            value == null -> HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
            else -> HaStateDisplay.attributeValue(
                s, attrName, value, haConfig,
                hideUnit = hideUnit,
                translateOptionsList = true,
            )
        }
        return HaStateDisplay.Display(body, tick)
    }

    /** `hui-attribute-row` formatted text for single-view rows (no prefix/suffix) or fallback text callers. */
    private fun attributeRowDisplay(
        rowCfg: EntityRowConfig,
        s: EntityState,
        nowMs: Long,
        haConfig: JSONObject,
    ): HaStateDisplay.Display {
        val raw = rowCfg.raw
        val prefix = raw?.takeIf { it.has("prefix") && !it.isNull("prefix") }?.optString("prefix", "")?.takeIf { it.isNotEmpty() }
        val suffix = raw?.takeIf { it.has("suffix") && !it.isNull("suffix") }?.optString("suffix", "")?.takeIf { it.isNotEmpty() }
        val bodyDisp = attributeBodyDisplay(rowCfg, s, nowMs, haConfig)
        if (prefix == null && suffix == null) return bodyDisp
        val body = bodyDisp.text
        val text = if (s.domain in DOMAINS_INPUT_ROW) {
            buildString {
                prefix?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it) }
                append(body)
                suffix?.trim()?.takeIf { it.isNotEmpty() }?.let { append(it) }
            }
        } else {
            buildString {
                if (prefix != null) {
                    append(prefix)
                    if (!prefix.last().isWhitespace() && body.isNotEmpty() && !body.first().isWhitespace()) append(' ')
                }
                append(body)
                if (suffix != null) {
                    if (isNotEmpty() && !last().isWhitespace() && !suffix.first().isWhitespace()) append(' ')
                    append(suffix)
                }
            }
        }
        return HaStateDisplay.Display(text, bodyDisp.tickMs)
    }

    /**
     * Separate TextViews for `${prefix}`, `<ha-attribute-value>` / `<hui-timestamp-display>`, and `${suffix}`,
     * matching HA's DOM nodes (`["Level", "65", "pct"]`, `["Lounge", "65%"]`, `["65", "Lounge"]`) on device parity.
     */
    fun buildAttributeControl(ctx: VitroCardContext, rowCfg: EntityRowConfig): EntityRowControls.Control {
        val raw = rowCfg.raw
        val prefixRaw = raw?.takeIf { it.has("prefix") && !it.isNull("prefix") }?.optString("prefix", "")?.takeIf { it.isNotEmpty() }
        val suffixRaw = raw?.takeIf { it.has("suffix") && !it.isNull("suffix") }?.optString("suffix", "")?.takeIf { it.isNotEmpty() }
        val inputRow = isInputRowDomain(rowCfg.entity)
        val prefixText = if (inputRow) prefixRaw?.trim()?.takeIf { it.isNotEmpty() } else prefixRaw
        val suffixText = if (inputRow) suffixRaw?.trim()?.takeIf { it.isNotEmpty() } else suffixRaw
        val valView = textView(ctx, 14f, ctx.primaryInk, Inter.REGULAR).apply { maxLines = 1 }
        ctx.onColors(valView) { valView.setTextColor(ctx.primaryInk) }
        val spacePx = valView.paint.measureText(" ").roundToInt()
        val box = AttributeAffixBox(ctx, prefixText, valView, suffixText, inputRow, spacePx)
        val ticker: (EntityState, Long) -> String? = { st, nowMs ->
            attributeBodyDisplay(rowCfg, st, nowMs, ctx.haConfig()).takeIf { it.tickMs != null }?.text
        }
        return EntityRowControls.Control(box, update = { s ->
            if (s == null) {
                ctx.showRelativeOr(valView, null, "…", ticker)
            } else {
                val disp = attributeBodyDisplay(rowCfg, s, ctx.now(), ctx.haConfig())
                ctx.showRelativeOr(valView, s, disp.text, ticker)
            }
        })
    }

    /** HA's `DOMAINS_INPUT_ROW` (`common/const.ts:58`): domains whose `hui-generic-entity-row` slots directly in flex `.row`. */
    private val DOMAINS_INPUT_ROW = setOf(
        "automation", "button", "cover", "date", "datetime", "fan", "group", "humidifier", "input_boolean",
        "input_button", "input_datetime", "input_number", "input_select", "input_text", "light", "lock",
        "media_player", "number", "scene", "script", "select", "switch", "text", "time", "vacuum", "valve",
    )

    // ---- state-badge entity_picture ----

    /** `state-badge.ts:141-155`: entity picture when set and no `icon` override is configured on the row. */
    fun rowPictureUrl(rowCfg: EntityRowConfig, s: EntityState?): String? {
        if (rowCfg.icon != null || s == null) return null
        val url = (s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture ?: return null
        // `cameraUrlWithWidthHeight(imageUrl, 80, 80)`.
        return if (s.domain == "camera") "$url&width=80&height=80" else url
    }

    private val BRAND_URL = Regex("(https?://[^/]+)?/api/brands/.*|https://brands\\.home-assistant\\.io/.*")
    private val BRAND_IMAGE = Regex("/(?=(icon|logo)(@2x)?\\.png($|[?#]))")

    /** HA's `darkBrandUrl`: a brand's image (an `update`'s picture) in the variant for a dark theme; any other URL as it is. */
    fun darkBrandUrl(url: String): String = if (BRAND_URL.matches(url)) BRAND_IMAGE.replaceFirst(url, "/dark_") else url

    /** state-badge.ts getClass: cameras moved from media to ordinary pictures when those stopped being circles. */
    fun badgeCorners(ctx: VitroCardContext, entityId: String): Float {
        fun radius(name: String) = CssLength.parse(ctx.cssVar(name))?.toDp(40f)?.coerceIn(0f, 20f)
        val domain = entityId.substringBefore('.')
        val modern = HaRelease.has(HaChange.STATE_BADGE_PICTURE_CORNERS, ctx.haConfig())
        return when {
            domain == "update" -> radius("ha-border-radius-square") ?: 0f
            domain == "media_player" || domain == "camera" && !modern -> radius("state-badge-with-media-image-border-radius") ?: 3.2f
            else -> radius("state-badge-with-image-border-radius") ?: if (modern) radius("ha-picture-border-radius") ?: 12f else 20f
        }
    }

    /** Draws a 40×40 cover-scaled `state-badge` image, its corners rounded ([badgeCorners]), on its owner's Canvas. */
    class RowBadgePicture(private val owner: View, private val onChanged: () -> Unit = {}) {
        /** Whether the row's icon gives way to the picture: only once one has come ([onChanged] says when it changes). */
        val hidesIcon: Boolean get() = bitmap != null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var url: String? = null
            private set
        private var corners = 0f
        private var bitmap: Bitmap? = null
        /** The picture being fetched, if one is, and the card it's for (to ask again once the row is back on screen). */
        private var loading: String? = null
        private var lastCtx: VitroCardContext? = null
        private var small: SmallPicture? = null

        /** The side it was last drawn at, px. */
        private var side = 0
        private var shaderSize = -1

        init {
            // A load waiting for a hidden row to show never reports back once the row goes off screen: asked again on its return.
            owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(v: View) { loading = null }
                override fun onViewAttachedToWindow(v: View) { val c = lastCtx; val u = url; if (c != null && u != null) bind(c, u, corners) }
            })
        }

        /** [picture] as the row's picture; its icon, never a blank badge, until one comes ([PictureFallback]: none for a minute after a failure). */
        fun bind(ctx: VitroCardContext, picture: String?, corners: Float) {
            val newUrl = if (ctx.theme.dark) picture?.let(::darkBrandUrl) else picture
            this.corners = corners
            lastCtx = ctx
            if (newUrl != url) {
                url = newUrl
                small?.clear()
                loading = null
                bitmap = null
                paint.shader = null
                shaderSize = -1
                owner.invalidate()
                onChanged()
            }
            val u = url ?: return
            if (bitmap != null || loading == u || PictureFallback.skip(u)) return
            loading = u
            val gen = PictureFallback.started()
            small?.clear()
            small = SmallPicture(ctx, owner, usual = 40f) { side to side }.also { it.load(u) { bmp ->
                if (loading == u) loading = null
                PictureFallback.ended(u, gen, bmp)
                if (url != u || bmp == null) return@load
                bitmap = bmp
                paint.shader = null
                shaderSize = -1
                owner.invalidate()
                onChanged()
            } }
        }

        /** Draws the picture at ([left], [top]) of side [size]. True when it did (hiding the icon). */
        fun draw(canvas: Canvas, left: Int, top: Int, size: Int): Boolean {
            if (url == null) return false
            val b = bitmap ?: return false
            if (b.width <= 0 || b.height <= 0 || size <= 0) return false
            if (side != size) { side = size; small?.look() }
            if (paint.shader == null || shaderSize != size) {
                val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = maxOf(size / b.width.toFloat(), size / b.height.toFloat())
                // From its top left: state-badge's `background-size: cover` names no position.
                shader.setLocalMatrix(Matrix().apply { setScale(scale, scale) })
                paint.shader = shader
                shaderSize = size
            }
            canvas.save()
            canvas.translate(left.toFloat(), top.toFloat())
            val r = corners * owner.resources.displayMetrics.density
            canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, paint)
            canvas.restore()
            return true
        }
    }

    // ---- hui-section-row ----

    /**
     * `hui-section-row.ts` + `hui-entities-card.ts`:
     * - `.divider`: 1 px full-width bar (`margin-inline: -16px` cancels `#states`'s 16 px padding), `margin-top: 8px`,
     *   color `--entities-divider-color` else `--divider-color`. Hidden when `#states:first-child > div:first-child`.
     * - `.label`: 14 px medium text (`--section-header-text-color` else `--primary-text-color`), wraps naturally,
     *   `margin-inline-start: 8px` inside `#states`'s 16 px (= 24 px from column start), `margin-top: 16px` (0 when
     *   first without header), `margin-bottom: 8px`.
     */
    fun buildSectionRow(ctx: VitroCardContext, label: String?, isFirstWithoutHeader: Boolean): View {
        val dividerColor = ThemeResolver.parseColor(
            ctx.theme.vars["entities-divider-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) },
        ) ?: ctx.theme.dividerColor
        val labelColor = ctx.componentInk("section-header-text-color") ?: ctx.primaryInk

        return SectionRowView(ctx, label, isFirstWithoutHeader, dividerColor, labelColor)
    }

    private class SectionRowView(
        private val ctx: VitroCardContext,
        label: String?,
        private val firstWithoutHeader: Boolean,
        dividerColor: Int,
        labelColor: Int,
    ) : LinearLayout(ctx.context), FractionalHeight {
        private val divider = View(ctx.context).apply {
            setBackgroundColor(dividerColor)
            visibility = if (firstWithoutHeader) GONE else VISIBLE
        }
        private val labelView: TextView? = label?.takeIf { it.isNotEmpty() }?.let { text ->
            textView(ctx, 14f, labelColor, ctx.pageWeight(PageWeight.MEDIUM)).apply {
                this.text = text
                ctx.onColors(this) { setTextColor(ctx.componentInk("section-header-text-color") ?: ctx.primaryInk) }
                // HA's .label inherits ha-card's 1.6 line-height (22.4 px) and does NOT nowrap/ellipsize.
                val linePx = 22.4f * ctx.dp * ctx.theme.fontScale
                val natural = paint.getFontMetricsInt(null)
                if (linePx > natural) setLineSpacing(linePx - natural, 1f)
            }
        }

        init {
            orientation = VERTICAL
            addView(divider, LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                topMargin = ctx.px(8f)
            })
            labelView?.let { tv ->
                addView(tv, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    // hui-section-row.ts:43: margin-inline-start: 8px inside #states's 16px (= 24dp start, 16dp end).
                    marginStart = ctx.px(24f)
                    marginEnd = ctx.px(16f)
                    topMargin = if (firstWithoutHeader) 0 else ctx.px(16f)
                    bottomMargin = ctx.px(8f)
                })
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val tv = labelView ?: return
            // Android's setLineSpacing omits trailing leading on the last line; size the label box to exact CSS lines * 22.4 px.
            val cssH = (tv.lineCount.coerceAtLeast(1) * 22.4f * ctx.dp * ctx.theme.fontScale).roundToInt()
            if (tv.measuredHeight != cssH) {
                tv.measure(
                    MeasureSpec.makeMeasureSpec(tv.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(cssH, MeasureSpec.EXACTLY),
                )
            }
            val totalH = fractionalHeight().roundToInt()
            setMeasuredDimension(measuredWidth, resolveSize(totalH, heightMeasureSpec))
        }

        override fun fractionalHeight(): Float {
            var h = 0f
            if (divider.visibility != GONE) h += 8f * ctx.dp + ctx.dp
            labelView?.let { tv ->
                val top = if (firstWithoutHeader) 0f else 16f * ctx.dp
                val lines = tv.lineCount.coerceAtLeast(1)
                h += top + lines * 22.4f * ctx.dp * ctx.theme.fontScale + 8f * ctx.dp
            }
            return h
        }

        override fun placeAt(exactTop: Float, top: Int) {
            val tv = labelView ?: return
            if (tv.layout == null) return
            val dp = ctx.dp
            val rowAu = GeckoSnap.au(exactTop, dp)
            val before = (if (divider.visibility != GONE) 9f else 0f) + (if (firstWithoutHeader) 0f else 16f)
            val lineAu = GeckoSnap.lineAu(tv.paint, dp)
            val baseline = GeckoSnap.snap(rowAu + GeckoSnap.au(before * dp, dp) + GeckoSnap.baselineInLine(tv.paint, lineAu, dp), dp) - top
            tv.baselineAt(baseline)
        }
    }

    // ---- hui-event-entity-row ----

    /**
     * `hui-event-entity-row.ts`: right-aligned `.when` (relative timestamp or Unavailable/Unknown in primary color)
     * over `.what` (formatted `event_type` attribute in secondary color, omitted when unavailable/unknown).
     */
    fun buildEventControl(ctx: VitroCardContext, rowCfg: EntityRowConfig): EntityRowControls.Control {
        val linePx = 22.4f * ctx.dp * ctx.theme.fontScale
        fun eventText(color: Int) = textView(ctx, 14f, color, Inter.REGULAR).apply {
            gravity = Gravity.END
            val natural = paint.getFontMetricsInt(null)
            if (linePx > natural) setLineSpacing(linePx - natural, 1f)
        }
        val whenView = eventText(ctx.primaryInk)
        val whatView = eventText(ctx.secondaryInk)
        ctx.onColors(whenView) { whenView.setTextColor(ctx.primaryInk) }
        ctx.onColors(whatView) { whatView.setTextColor(ctx.secondaryInk) }
        val box = EventEndBox(ctx, whenView, whatView)
        val relativeWhen: (EntityState, Long) -> String? = { st, nowMs ->
            if (st.isUnavailable) null
            else HaStateDisplay.jsDate(st.state)?.let { ms ->
                var ticks = false
                val text = HaStateDisplay.formatTimestamp(ms, rowCfg.timeFormat, nowMs) { ticks = true }
                if (ticks) text else null
            }
        }
        return EntityRowControls.Control(box, update = { s ->
            if (s == null) {
                ctx.showRelativeOr(whenView, null, "…", relativeWhen)
                whatView.visibility = View.GONE
                return@Control
            }
            val noValue = s.isUnavailable
            val otherwise = if (noValue) s.plainState()
            else HaStateDisplay.formatTimestamp(HaStateDisplay.jsDate(s.state), rowCfg.timeFormat, ctx.now()) {}
            ctx.showRelativeOr(whenView, s, otherwise, relativeWhen)
            val eventType = if (noValue) null else s.attributes["event_type"]
            if (eventType != null) {
                whatView.visibility = View.VISIBLE
                whatView.setTextIfChanged(HaStateDisplay.attributeValue(s, "event_type", eventType, ctx.haConfig()))
            } else {
                whatView.visibility = View.GONE
            }
        })
    }
}
