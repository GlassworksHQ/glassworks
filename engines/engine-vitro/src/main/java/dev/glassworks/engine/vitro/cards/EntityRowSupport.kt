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
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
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
    enum class RowMode {
        STATIC_TOGGLE,
        DYNAMIC_TOGGLE,
        GROUP,
        PLAIN_STATE,
        SIMPLE_ENTITY,
        TIMER,
        UPDATE,
        EVENT,
        ATTRIBUTE,
    }

    private val STATIC_TOGGLE_DOMAINS = setOf(
        "light", "switch", "input_boolean", "fan", "automation", "humidifier", "siren",
    )
    private val DYNAMIC_TOGGLE_DOMAINS = setOf("remote", "vacuum", "alert")
    private val STATES_OFF = setOf("closed", "locked", "off")
    private val TOGGLE_SHOWN_STATES = setOf("on", "off", "unavailable", "unknown")
    /** Matches U+202F before AM/PM (non-digit) so numeric thousands separators ("1\u202F249 W") stay non-breaking. */
    val AMPM_NNBSP = Regex("\u202F(?!\\d)")

    private val SECONDARY_SUBSTITUTIONS = mapOf(
        "last-changed" to "last_changed",
        "last-updated" to "last_updated",
        "last-triggered" to "last_triggered",
        "position" to "current_position",
        "tilt-position" to "current_tilt_position",
        "area" to "area_name",
    )

    fun rowMode(rowCfg: EntityRowConfig): RowMode = when (rowCfg.rowType) {
        "attribute" -> RowMode.ATTRIBUTE
        "simple-entity" -> RowMode.SIMPLE_ENTITY
        "toggle-entity" -> RowMode.DYNAMIC_TOGGLE
        else -> when (rowCfg.entity.substringBefore('.')) {
            in STATIC_TOGGLE_DOMAINS -> RowMode.STATIC_TOGGLE
            in DYNAMIC_TOGGLE_DOMAINS -> RowMode.DYNAMIC_TOGGLE
            "group" -> RowMode.GROUP
            "timer" -> RowMode.TIMER
            "update" -> RowMode.UPDATE
            "event" -> RowMode.EVENT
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
     * `ha-entity-toggle.ts:111-125`: calls `homeassistant.turn_on`/`turn_off` for `group`,
     * `<domain>.turn_on`/`turn_off` for `alert`/`remote`/`vacuum` and non-TOGGLE_DOMAINS, and preserves
     * `ActionConfig("toggle")` for existing `TOGGLE_DOMAINS` (`light`, `switch`, etc.).
     */
    fun toggleRowEntity(ctx: VitroCardContext, entityId: String, current: EntityState?) {
        val domain = entityId.substringBefore('.')
        if (domain in VitroCardContext.TOGGLE_DOMAINS) {
            ctx.performAction(ActionConfig("toggle"), entityId)
            return
        }
        val turnOn = !isToggleChecked(current)
        val serviceDomain = if (domain == "group") "homeassistant" else domain
        val service = when (domain) {
            "button", "input_button" -> "press"
            "scene" -> "turn_on"
            else -> if (turnOn) "turn_on" else "turn_off"
        }
        val flipped = if (current != null && current.state in setOf("on", "off")) {
            current.copy(state = if (turnOn) "on" else "off")
        } else {
            null
        }
        ctx.callOptimistic(flipped, serviceDomain, service, JSONObject().put("entity_id", entityId))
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
        if (s == null) return HaStateDisplay.Display("…", null)
        var tick: Long? = null
        val onTick: (Long) -> Unit = { ms -> tick = tick?.let { minOf(it, ms) } ?: ms }
        return when (mode) {
            RowMode.TIMER -> HaStateDisplay.Display(HaStateDisplay.timerDisplay(s, nowMs, onTick), tick)
            RowMode.UPDATE -> HaStateDisplay.Display(HaStateDisplay.updateDisplay(s), null)
            RowMode.SIMPLE_ENTITY -> {
                if (s.domain in HaStateActive.TIMESTAMP_STATE_DOMAINS && !s.isUnavailable) {
                    HaStateDisplay.Display(HaStateDisplay.formatTimestamp(HaStateDisplay.jsDate(s.state), rowCfg.timeFormat, nowMs, onTick), tick)
                } else {
                    HaStateDisplay.Display(s.plainState(), null)
                }
            }
            RowMode.DYNAMIC_TOGGLE, RowMode.GROUP -> HaStateDisplay.Display(s.plainState(), null)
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

    /**
     * Unconstrained width and widest unbreakable word width of [tv]: words break at whitespace and after a slash, as
     * CSS breaks them. A no-break space (HaFormat.blankBeforeUnit, before a state's unit) isn't whitespace here, so a
     * number and its unit stay one word.
     */
    private fun textWrapWidths(tv: TextView): Pair<Int, Int> {
        val t = tv.text ?: ""
        val p = tv.paint
        val full = ceil(Layout.getDesiredWidth(t, p).toDouble()).toInt()
        var widest = 0f
        var start = 0
        for (i in 0..t.length) {
            if (i == t.length || Character.isWhitespace(t[i])) {
                if (i > start) widest = max(widest, Layout.getDesiredWidth(t, start, i, p))
                start = i + 1
            } else if (EntityRowView.breaksAfterSlash(t, i)) {
                widest = max(widest, Layout.getDesiredWidth(t, start, i + 1, p))
                start = i + 1
            }
        }
        return full to ceil(widest.toDouble()).toInt()
    }

    /** Applies CSS flex-shrink wrapping bounds to a multi-view row's end view (`valueView` or `EventEndBox`). */
    fun applyEndWrap(endView: View, content: Int, dp: Float, fontScale: Float = 1f) {
        if (endView.visibility == View.GONE || content <= 0) return
        when (endView) {
            is TextView -> {
                val (full, widest) = textWrapWidths(endView)
                val target = shrinkEndWidth(content, dp, full, widest)
                val wraps = widest < full && target < full
                endView.maxLines = if (wraps) Int.MAX_VALUE else 1
                endView.maxWidth = if (wraps) target else Int.MAX_VALUE
                val add = if (wraps) (22.4f * dp * fontScale - endView.paint.getFontMetricsInt(null)).coerceAtLeast(0f) else 0f
                endView.setLineSpacing(add, 1f)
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

    fun buildRowValueView(ctx: VitroCardContext, alignStart: Boolean = false): TextView {
        val tv = if (alignStart) {
            textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR)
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
                setTextColor(ctx.theme.primaryTextColor)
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
        val valView = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply { maxLines = 1 }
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

    private class AttributeAffixBox(
        ctx: VitroCardContext,
        prefixText: String?,
        valView: TextView,
        suffixText: String?,
        inputRow: Boolean,
        spacePx: Int,
    ) : LinearLayout(ctx.context) {
        val views = ArrayList<TextView>(3)
        private val mirrors = inputRow

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // hui-generic-entity-row.ts:121-125, 221-223: non-input domains sit inside `.value { direction: ltr }`.
            if (!inputRow) layoutDirection = LAYOUT_DIRECTION_LTR
            prefixText?.let { p ->
                val pv = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply { maxLines = 1; text = p }
                views += pv
                addView(pv, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (!inputRow && !p.last().isWhitespace()) marginEnd = spacePx
                })
            }
            views += valView
            addView(valView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            suffixText?.let { sf ->
                val sv = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply { maxLines = 1; text = sf }
                views += sv
                addView(sv, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (!inputRow && !sf.first().isWhitespace()) marginStart = spacePx
                })
            }
        }

        // An input domain's prefix, value and suffix are flex items of the row's own direction: from the right in a
        // right-to-left page ([mirrorChildren], #3104). The others sit in `.value { direction: ltr }`.
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (mirrors) mirrorChildren(this)
        }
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
        return (s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture
    }

    /** `state-badge.ts:210`: `update` badges have `has-no-radius` (square); others are circular (`border-radius: 50%`). */
    fun isSquareBadge(entityId: String): Boolean = entityId.substringBefore('.') == "update"

    /** Draws a 40×40 cover-scaled `state-badge` image (circular or square) directly on a row's Canvas. */
    class RowBadgePicture(private val owner: View, private val onChanged: () -> Unit = {}) {
        /** Whether the row's icon gives way to the picture: only once one has come ([onChanged] says when it changes). */
        val hidesIcon: Boolean get() = bitmap != null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var url: String? = null
            private set
        private var square = false
        private var bitmap: Bitmap? = null
        /** The picture being fetched, if one is, and the card it's for (to ask again once the row is back on screen). */
        private var loading: String? = null
        private var lastCtx: VitroCardContext? = null
        private var shaderSize = -1

        init {
            // A load waiting for a hidden row to show never reports back once the row goes off screen: asked again on its return.
            owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(v: View) { loading = null }
                override fun onViewAttachedToWindow(v: View) { val c = lastCtx; val u = url; if (c != null && u != null) bind(c, u, square) }
            })
        }

        /** [newUrl] as the row's picture; its icon, never a blank badge, until one comes ([PictureFallback]: none for a minute after a failure). */
        fun bind(ctx: VitroCardContext, newUrl: String?, isSquare: Boolean) {
            square = isSquare
            lastCtx = ctx
            if (newUrl != url) {
                url = newUrl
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
            ctx.loadImage(u, owner = owner) { bmp ->
                if (loading == u) loading = null
                PictureFallback.ended(u, gen, bmp)
                if (url != u || bmp == null) return@loadImage
                bitmap = bmp
                paint.shader = null
                shaderSize = -1
                owner.invalidate()
                onChanged()
            }
        }

        /** Draws the picture at ([left], [top]) of side [size]. True when it did (hiding the icon). */
        fun draw(canvas: Canvas, left: Int, top: Int, size: Int): Boolean {
            if (url == null) return false
            val b = bitmap ?: return false
            if (b.width <= 0 || b.height <= 0 || size <= 0) return false
            if (paint.shader == null || shaderSize != size) {
                val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val scale = maxOf(size / b.width.toFloat(), size / b.height.toFloat())
                shader.setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate((size - b.width * scale) / 2f, (size - b.height * scale) / 2f)
                })
                paint.shader = shader
                shaderSize = size
            }
            canvas.save()
            canvas.translate(left.toFloat(), top.toFloat())
            if (square) {
                canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
            } else {
                // `state-badge.ts` `.has-image`: `--ha-picture-border-radius` (`--ha-border-radius-lg`, 12 px).
                val r = 12f * owner.resources.displayMetrics.density
                canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), r, r, paint)
            }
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
        val labelColor = ThemeResolver.parseColor(
            ctx.theme.vars["section-header-text-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) },
        ) ?: ctx.theme.primaryTextColor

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
            textView(ctx, 14f, labelColor, Inter.MEDIUM).apply {
                this.text = text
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
        val whenView = eventText(ctx.theme.primaryTextColor)
        val whatView = eventText(ctx.theme.secondaryTextColor)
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

    private class EventEndBox(
        private val ctx: VitroCardContext,
        private val whenView: TextView,
        private val whatView: TextView,
    ) : LinearLayout(ctx.context) {
        init {
            orientation = VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(whenView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
            addView(whatView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { gravity = Gravity.END })
        }

        fun applyWrap(content: Int, dp: Float) {
            val (wFull, wWidest) = textWrapWidths(whenView)
            val (tFull, tWidest) = if (whatView.visibility != GONE) textWrapWidths(whatView) else 0 to 0
            val full = max(wFull, tFull)
            val widest = max(wWidest, tWidest)
            val target = shrinkEndWidth(content, dp, full, widest)
            val cap = if (target < full) target else Int.MAX_VALUE
            whenView.maxWidth = cap
            whatView.maxWidth = cap
        }

        fun exactHeight(): Float {
            val linePx = 22.4f * ctx.dp * ctx.theme.fontScale
            var lines = whenView.lineCount.coerceAtLeast(1)
            if (whatView.visibility != GONE) lines += whatView.lineCount.coerceAtLeast(1)
            return lines * linePx
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val linePx = 22.4f * ctx.dp * ctx.theme.fontScale
            var totalH = 0
            for (tv in listOf(whenView, whatView)) {
                if (tv.visibility == GONE) continue
                val cssH = (tv.lineCount.coerceAtLeast(1) * linePx).roundToInt()
                if (tv.measuredHeight != cssH) {
                    tv.measure(
                        MeasureSpec.makeMeasureSpec(tv.measuredWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(cssH, MeasureSpec.EXACTLY),
                    )
                }
                totalH += cssH
            }
            setMeasuredDimension(measuredWidth, resolveSize(totalH, heightMeasureSpec))
        }
    }
}
