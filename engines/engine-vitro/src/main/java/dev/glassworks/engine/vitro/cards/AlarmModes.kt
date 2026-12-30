/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

/** HA's `ALARM_MODES` (data/alarm_control_panel.ts, frontend 20261125.1): the alarm's modes, as its More Info offers them. */
internal object AlarmModes {
    private class Mode(val feature: Int?, val service: String, val icon: String, val label: () -> String)

    /** In HA's order, with their `AlarmControlPanelEntityFeature` bit (Disarmed has none: always offered). */
    private val MODES = linkedMapOf(
        "armed_home" to Mode(1, "alarm_arm_home", "mdi:home") { HaText.ui("ui.card.alarm_control_panel.modes.armed_home") },
        "armed_away" to Mode(2, "alarm_arm_away", "mdi:lock") { HaText.ui("ui.card.alarm_control_panel.modes.armed_away") },
        "armed_night" to Mode(4, "alarm_arm_night", "mdi:moon-waning-crescent") { HaText.ui("ui.card.alarm_control_panel.modes.armed_night") },
        "armed_vacation" to Mode(32, "alarm_arm_vacation", "mdi:airplane") { HaText.ui("ui.card.alarm_control_panel.modes.armed_vacation") },
        "armed_custom_bypass" to Mode(16, "alarm_arm_custom_bypass", "mdi:shield") { HaText.ui("ui.card.alarm_control_panel.modes.armed_custom_bypass") },
        "disarmed" to Mode(null, "alarm_disarm", "mdi:shield-off") { HaText.ui("ui.card.alarm_control_panel.modes.disarmed") },
    )

    /** The states in which HA's More Info shows the pulsing status and Disarm instead of the modes. */
    val CHANGING = setOf("triggered", "arming", "pending")

    /**
     * `supportedAlarmModes`: the modes whose feature bit [s]'s `supported_features` has, and Disarmed. An alarm
     * without the attribute supports no arming mode (HA's `supportsFeature`).
     */
    fun supported(s: EntityState?): List<String> {
        val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        return MODES.filter { (_, m) -> m.feature == null || features and m.feature != 0 }.keys.toList()
    }

    // A connected panel can have no known mode and still take commands. Core skips unavailable targets.
    fun available(s: EntityState?) = s != null && s.state != "unavailable"

    fun interrupted(ctx: VitroCardContext, service: String?, offline: Boolean = false) {
        val message = if (offline && service != null) ServiceCallFailure.message("alarm_control_panel", service, null, null)
            else HaText.ui("ui.notification_toast.action_failed", "service" to (service?.let { "alarm_control_panel/$it" } ?: "alarm_control_panel"))
        ctx.showToast(HaToast(message, durationMs = ServiceCallFailure.TOAST_MS))
    }

    /** The store may be ahead of the view. Check the live choice just before pinning the call to its socket. */
    fun send(
        ctx: VitroCardContext, id: String, mode: String, data: JSONObject, connection: Any?,
        offered: (EntityState) -> Boolean, done: (ServiceCallOutcome) -> Unit = {},
    ): Boolean {
        val service = service(mode) ?: return false
        val state = ctx.store[id]
        if (state?.state == mode) return false
        val offline = !ctx.haConnected() || ctx.connection() != connection
        if (offline || state == null || !available(state) || !offered(state)) {
            interrupted(ctx, service, offline)
            return false
        }
        ctx.callServiceWithOutcome("alarm_control_panel", service, data, null, connection, done)
        return true
    }

    fun service(mode: String): String? = MODES[mode]?.service
    fun icon(mode: String): String = MODES[mode]?.icon ?: "mdi:shield"

    /** `ui.card.alarm_control_panel.modes.<mode>`. */
    fun label(mode: String): String = MODES[mode]?.label?.invoke().orEmpty().ifEmpty { mode }

    /**
     * Whether [mode] needs a code: arming with `code_arm_required` and a `code_format`, disarming with a `code_format`
     * (HA's `setProtectedAlarmControlPanelMode`).
     */
    fun needsCode(s: EntityState, mode: String): Boolean {
        val format = s.attributes["code_format"]
        if (format == null || format == JSONObject.NULL || format == "") return false
        return mode == "disarmed" || s.attributes["code_arm_required"] == true
    }
}

/** One surface owns at most one choice. More Info keeps its prompt across reconnects (#5095). */
internal class AlarmModeRequests(
    private val ctx: VitroCardContext, private val id: String,
    private val card: Boolean = false,
    private val needsCode: (EntityState, String) -> Boolean = AlarmModes::needsCode,
    private val offered: (EntityState, String) -> Boolean = { s, mode ->
        if (s.state in AlarmModes.CHANGING) mode == "disarmed" else mode in AlarmModes.supported(s)
    },
) {
    private var choice: Choice? = null

    fun cancel() {
        val old = choice
        choice = null
        old?.closePrompt?.invoke()
    }

    fun onState(state: EntityState?) {
        val request = choice ?: return
        if (!request.valid(state)) request.interrupt(state)
    }

    /** A card can leave the dashboard before its registry answer or dialog comes back. */
    fun followCard(): () -> Unit {
        val stop = ctx.watchConnection { up ->
            if (!up) ctx.main.post {
                val pending = choice ?: return@post
                if (!pending.sameConnection()) pending.interrupt(offline = true)
            }
        }
        return { stop(); cancel() }
    }

    fun reconnected() {
        choice?.resumeLookup()
    }

    fun pick(mode: String) {
        if (mode != "disarmed" && choice?.mode == mode && choice?.sent == true) return
        cancel()
        val state = ctx.store[id] ?: return
        val next = Choice(mode, AlarmModes.service(mode) ?: return)
        if (mode == state.state || !next.valid(state)) return
        choice = next
        if (needsCode(state, mode)) next.lookup() else next.send(null)
    }

    private inner class Choice(val mode: String, val service: String) {
        private val over = OpenWindows.spot(ctx.context)
        private val home = HaConfirmDialog.home
        private val connection = ctx.connection()
        private val epochAtPick = ctx.haConnectionEpoch()
        private var lookupEpoch: Long? = null
        private var lookedUpAgain = false
        var closePrompt: (() -> Unit)? = null
        var sent = false

        fun sameConnection() = ctx.haConnected() && epochAtPick == ctx.haConnectionEpoch() && connection == ctx.connection()

        fun valid(state: EntityState?): Boolean =
            state != null && AlarmModes.available(state) && state.state != mode && offered(state, mode)

        // A registry reply and a state or connection change can arrive together. Retire the choice
        // before dismissing its prompt. Once sent, the service result owns any failure message.
        fun interrupt(state: EntityState? = ctx.store[id], offline: Boolean = false) {
            if (choice !== this) return
            val report = !sent && home == HaConfirmDialog.home && state?.state != mode
            cancel()
            if (report) AlarmModes.interrupted(ctx, service, offline)
        }

        fun send(code: String?) {
            closePrompt = null
            if (choice !== this || sent) return
            if (home != HaConfirmDialog.home) return cancel()
            if (card && !sameConnection()) return interrupt(offline = true)
            val socket = if (card) connection else ctx.connection()
            val data = JSONObject().put("entity_id", id)
            if (code != null) data.put("code", code)
            sent = true
            val queued = AlarmModes.send(ctx, id, mode, data, socket, { offered(it, mode) }) {
                if (choice === this) choice = null
            }
            if (!queued) cancel()
        }

        /** Only an unanswered registry read can start again. A prompt or a service call has no lookup epoch. */
        fun resumeLookup() {
            val epoch = lookupEpoch ?: return
            if (!ctx.haConnected() || epoch == ctx.haConnectionEpoch()) return
            if (lookedUpAgain) return interrupt(offline = true)
            lookedUpAgain = true
            lookup()
        }

        fun lookup() {
            val epoch = ctx.haConnectionEpoch()
            lookupEpoch = epoch
            ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, result, _ ->
                val hasDefault = ok && (result as? JSONObject)?.optJSONObject("options")?.optJSONObject("alarm_control_panel")
                    ?.opt("default_code")?.let { it != JSONObject.NULL && it.toString().isNotEmpty() } == true
                ctx.main.post {
                    if (choice !== this || lookupEpoch != epoch) return@post
                    val live = ctx.store[id]
                    if (home != HaConfirmDialog.home) return@post cancel()
                    if (card && !sameConnection()) return@post interrupt(live, offline = true)
                    if (live == null || !valid(live)) return@post interrupt(live)
                    if (!ctx.haConnected() || epoch != ctx.haConnectionEpoch()) return@post resumeLookup()
                    lookupEpoch = null
                    if (hasDefault || !needsCode(live, mode)) return@post send(null)
                    val title = if (mode == "disarmed") HaText.ui("ui.card.alarm_control_panel.disarm") else HaText.ui("ui.card.alarm_control_panel.arm")
                    HaCodeDialog.ask(ctx, live.attributes["code_format"]?.toString(), title, over = over,
                        onCancel = { if (choice === this) choice = null },
                        manageDismissal = { closePrompt = it }, onCode = ::send)
                }
            }
        }
    }
}

/**
 * `ha-state-control-alarm_control_panel-modes`: a vertical `ha-control-select` (`role="radiogroup"`) on
 * `--disabled-color` at 20 % with `--ha-border-radius-6xl` corners and 4 px padding, one option per supported mode
 * ([AlarmModes.supported]) 4 px apart, each a 20 px icon over its label (14 px / 500); the current mode is filled in
 * the state's color, its content white. A tap requests a change. Only [bind] selects a mode.
 */
@SuppressLint("ViewConstructor")
internal class AlarmModesSelect(
    private val ctx: VitroCardContext,
    private val onPick: (mode: String) -> Unit,
) : LinearLayout(ctx.context) {
    private var modes: List<String> = emptyList()
    private var selected: String? = null
    private val fill = GradientDrawable().apply { cornerRadius = 36f * ctx.dp }

    /** The options by mode, for tests. */
    val options = LinkedHashMap<String, FrameLayout>()

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        background = fill
        val pad = ctx.px(4f)
        setPadding(pad, pad, pad, pad)
        contentDescription = HaText.ui("ui.card.alarm_control_panel.modes_label")
    }

    /** Shows [s]'s modes with its current one selected in [stateColor]; unavailable, it's disabled. */
    fun bind(s: EntityState?, stateColor: Int, disabledColor: Int) {
        val list = AlarmModes.supported(s)
        if (list != modes) build(list)
        selected = s?.state?.takeIf { it in list }
        fill.setColor(CardSurface.withAlpha(disabledColor, 0.2f))
        paint(stateColor, disabledColor, s == null || s.state == "unavailable")
    }

    private fun build(list: List<String>) {
        modes = list
        removeAllViews()
        options.clear()
        list.forEachIndexed { i, mode ->
            val icon = MdiIconView(ctx.context)
            val label = AlarmModeLabel(ctx, AlarmModes.label(mode))
            val content = LinearLayout(ctx.context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                // An unbreakable line can run past both this padding and the select's.
                clipChildren = false
                clipToPadding = false
                setPadding(ctx.px(2f), ctx.px(2f), ctx.px(2f), ctx.px(2f))
                // `.content > *:not(:last-child) { margin-bottom: 4px }`: 4 px between the icon and its label.
                addView(icon, LayoutParams(ctx.px(20f), ctx.px(20f)).apply { bottomMargin = ctx.px(4f) })
                addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            // `.option` centers `.content` (flex), and GeckoView draws it on the nearest device px, a half going down;
            // FrameLayout's CENTER drops the half (the label and icon a px high in a 113 px option, #3098).
            val option = object : FrameLayout(ctx.context) {
                override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                    super.onLayout(changed, left, top, right, bottom)
                    val y = (height - content.measuredHeight + 1) / 2
                    content.offsetTopAndBottom(y - content.top)
                }
            }.apply {
                clipChildren = false
                addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                tag = icon to label
                applyHaRipple(this, 32f * ctx.dp, ctx.theme.dark)
                dev.glassworks.engine.vitro.ui.VitroAccess.role(this, dev.glassworks.engine.vitro.ui.A11yRole.RADIO, AlarmModes.label(mode)) { selected == mode }
                setOnGuardedClick { if (isEnabled) onPick(mode) }
            }
            addView(option, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { if (i < list.size - 1) bottomMargin = ctx.px(4f) })
            options[mode] = option
        }
    }

    private fun paint(selectColor: Int, disabledColor: Int, disabled: Boolean) {
        val text = if (disabled) disabledColor else ctx.theme.primaryTextColor
        for ((mode, option) in options) {
            @Suppress("UNCHECKED_CAST")
            val (icon, label) = option.tag as Pair<MdiIconView, AlarmModeLabel>
            val on = mode == selected
            option.background = if (on) GradientDrawable().apply {
                cornerRadius = 32f * ctx.dp
                setColor(if (disabled) disabledColor else selectColor)
            } else null
            val fg = if (on) Color.WHITE else text
            icon.setIcon(AlarmModes.icon(mode), fg)
            label.setTextColor(fg)
            option.isEnabled = !disabled
        }
    }
}

/**
 * The label keeps the option's content width. A line too wide for that box starts at its inline start,
 * while shorter lines center in the original box (ha-control-select, #3134).
 */
private class AlarmModeLabel(private val ctx: VitroCardContext, private val value: String) : LinearLayout(ctx.context) {
    private val locale = Locale.forLanguageTag(HaLocale.current.language)
    private var color = ctx.theme.primaryTextColor
    private var fittedWidth = -1
    private val first = line()

    init {
        orientation = VERTICAL
        clipChildren = false
        addView(first)
    }

    fun setTextColor(fg: Int) {
        color = fg
        for (i in 0 until childCount) (getChildAt(i) as TextView).setTextColor(fg)
    }

    private fun line() = TextView(context).apply {
        textLocale = locale
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(ctx.pageSize(PageSize.M)))
        cssTypeface = VitroFonts.typeface(context, ctx.pageWeight(PageWeight.MEDIUM), ctx.scaledSp(ctx.pageSize(PageSize.M)))
        includeFontPadding = false
        gravity = Gravity.CENTER
        setTextColor(color)
        cssWrap()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (width != fittedWidth) {
            fittedWidth = width
            fit(width)
        }
        // The options share a fixed track. Its height must not truncate the last line.
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    private fun fit(width: Int) {
        if (childCount > 1) removeViews(1, childCount - 1)
        val paint = first.paint
        val fm = paint.fontMetrics
        // The vertical select inherits normal line height (#3098).
        val (height, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, first.textSize)
        fun putLine(start: Int, end: Int) {
            val label = if (start == 0) first else line().also { addView(it) }
            val part = value.substring(start, end).trimEnd()
            label.text = android.text.SpannableString(part).apply {
                setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, height - above)), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
            label.layoutParams = LayoutParams(maxOf(width, ceil(paint.measureText(part)).toInt()), LayoutParams.WRAP_CONTENT)
        }
        val breaks = BreakIterator.getLineInstance(locale).apply { setText(value) }
        var start = breaks.first()
        var last = start
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            var trimmed = end
            while (trimmed > start && value[trimmed - 1].isWhitespace()) trimmed--
            if (last > start && paint.measureText(value, start, trimmed) > width) {
                putLine(start, last)
                start = last
            }
            last = end
            end = breaks.next()
        }
        putLine(start, value.length)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val rtl = pageRtl(this)
        for (i in 0 until childCount) {
            val label = getChildAt(i)
            val x = if (rtl) width - label.width else 0
            label.offsetLeftAndRight(x - label.left)
        }
    }
}
