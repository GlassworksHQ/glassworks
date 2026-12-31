/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter
import org.json.JSONObject

/** The current readings, centered dials, optional toggle and wrapping menus of HA's More Info controls. */
internal abstract class MoreInfoDialColumn(protected val ctx: VitroCardContext, protected val entityId: String) : LinearLayout(ctx.context), LateStateBinding {
    protected var unit = ThermostatCardView.temperatureUnit(ctx)
        private set
    // The first reading is on the right in a right-to-left page.
    protected val current = MirrorLinearLayout(ctx.context).apply { orientation = HORIZONTAL }
    private val controls = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        // Let the dial's radial glow (120% of its box, matching HA's ::after) extend past the dial view.
        clipChildren = false
        clipToPadding = false
    }
    private val selects = SelectFlow(ctx)
    private val frames = mutableListOf<Triple<FrameLayout, ThermostatDialView, LinearLayout>>()
    private var toggle: View? = null
    private val gapAbove: View
    private val gapBelow: View
    private val stepsMargin = ctx.px(10f)
    // The single-target dialogs wait for a service answer outside the optimistic entity store.
    private var pendingTarget: DialTarget? = null
    private val pending = HashMap<HaControlSelectMenu, Pick>()
    private var released = false
    private var pickedVersion = -1L
    private var unsubEqual: (() -> Unit)? = null
    private var clipBody: Triple<android.view.ViewGroup, Boolean, Boolean>? = null

    /** Lets the dial's radial glow extend across the sheet body's 24 dp inset, restoring clipping on [release]. */
    internal fun unclipBody(body: android.view.ViewGroup) {
        clipBody = Triple(body, body.clipChildren, body.clipToPadding)
        body.clipChildren = false
        body.clipToPadding = false
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        addView(current, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(40f) })
        gapAbove = MoreInfoFlex.addGap(this)
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        gapBelow = MoreInfoFlex.addGap(this)
        addView(View(ctx.context), LayoutParams(MATCH_PARENT, ctx.px(24f)))
        addView(selectContainer(ctx, selects))
    }

    protected fun addDial(dial: ThermostatDialView, steps: LinearLayout): FrameLayout {
        val frame = object : FrameLayout(ctx.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val size = resolveSize(ctx.px(320f), widthMeasureSpec)
                val side = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
                super.onMeasure(side, side)
            }
        }.apply {
            clipChildren = false
            clipToPadding = false
        }
        frame.addView(dial, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        frame.addView(steps, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = stepsMargin
        })
        dial.refresh = {
            live(dial)?.let(::bind)
            dial.discardOutOfRangeSteps()
        }
        dial.currentVersion = { ctx.store.deliveredVersion(entityId) }
        frames += Triple(frame, dial, steps)
        val at = toggle?.let(controls::indexOfChild)?.takeIf { it >= 0 } ?: controls.childCount
        controls.addView(frame, at, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return frame
    }

    protected fun addToggle(view: View) {
        toggle = view
        controls.addView(view, LayoutParams(WRAP_CONTENT, ctx.px(48f)).apply { topMargin = ctx.px(24f) })
    }

    protected fun addMenus(vararg menus: HaControlSelectMenu) {
        for (menu in menus) {
            menu.minimumHeight = ctx.px(48f)
            selects.addView(menu, android.view.ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    protected fun addMenuAt(index: Int, menu: HaControlSelectMenu) {
        menu.minimumHeight = ctx.px(48f)
        selects.addView(menu, index.coerceIn(0, selects.childCount), android.view.ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }

    /** Clears pending menu picks once Home Assistant has delivered a newer state than when they were made. */
    private fun syncPicks(version: Long = ctx.store.deliveredVersion(entityId)): Boolean {
        if (pending.isEmpty() || version == pickedVersion) return false
        clearPicks()
        return true
    }

    override fun bind(state: EntityState?) {
        if (released) return
        if (state == null) clearPicks() else syncPicks()
        val nextUnit = ThermostatCardView.temperatureUnit(ctx)
        if (unit != nextUnit) {
            unit = nextUnit
            pendingTarget?.unitChanged()
            frames.forEach { (_, dial) -> if (!dial.humidifier) dial.changeUnit(unit) }
        }
        visibility = if (state == null) GONE else VISIBLE
        if (state == null) {
            HaSelectMenuBox.closeOptionsUnder(this)
            frames.forEach { (_, dial) -> dial.clearControl() }
            pendingTarget?.reset()
        } else {
            show(state)
            frames.forEach { (_, dial) -> dial.discardOutOfRangeSteps() }
        }
    }

    override fun onSuperseded(state: EntityState?, seenVersion: Long, liveVersion: Long) {
        if (released) return
        if (state == null || state.state == "off" || state.state == "unavailable") {
            val endGesture = state == null || state.state == "unavailable"
            frames.forEach { (_, dial) -> dial.cancelEditsBefore(seenVersion, liveVersion, removed = state == null, endGesture = endGesture) }
            if (endGesture) pendingTarget?.onSuperseded(state, seenVersion, liveVersion)
        }
    }

    /** Check the live store even when its posted bind has not arrived yet. */
    protected fun live(dial: ThermostatDialView): EntityState? = liveWithVersion(dial)?.first

    private fun liveWithVersion(dial: ThermostatDialView): Pair<EntityState, Long>? {
        if (released) return null
        val (raw, version) = ctx.store.stateWithVersion(entityId)
        val state = raw?.takeUnless { pendingTarget?.handsOff(it) == true }
        if (state == null || !dial.humidifier && unit != ThermostatCardView.temperatureUnit(ctx)) {
            bind(state)
            return null
        }
        return state to version
    }

    private fun updateEqualWatch() {
        val need = !released && (pending.isNotEmpty() || pendingTarget?.hasPending == true)
        if (need && unsubEqual == null) {
            unsubEqual = ctx.store.subscribeEqualSnapshot(entityId) {
                ctx.main.post { if (!released) bind(ctx.store[entityId]) }
            }
        } else if (!need) {
            unsubEqual?.invoke()
            unsubEqual = null
        }
    }

    private fun clearPicks() {
        pending.values.forEach { ctx.main.removeCallbacks(it) }
        pending.clear()
        pickedVersion = -1L
        updateEqualWatch()
    }

    override fun release() {
        if (released) return
        frames.forEach { (_, dial) -> dial.finishEdits() }
        released = true
        clipBody?.let { (body, children, padding) ->
            body.clipChildren = children
            body.clipToPadding = padding
            clipBody = null
        }
        pendingTarget?.reset()
        clearPicks()
    }

    override fun onDetachedFromWindow() {
        pendingTarget?.reset()
        clearPicks()
        super.onDetachedFromWindow()
    }

    protected fun picked(menu: HaControlSelectMenu) = pending[menu]?.value

    /** The request itself identifies its reply, even when the same choice is made twice. */
    private inner class Pick(val menu: HaControlSelectMenu, val value: String) : Runnable {
        fun answered(ok: Boolean) {
            if (pending[menu] === this) ctx.main.postDelayed(this, if (ok) 2000L else 0L)
        }

        override fun run() {
            if (pending[menu] !== this) return
            pending.remove(menu)
            if (pending.isEmpty()) clearPicks()
            bind(ctx.store[entityId])
        }
    }

    protected abstract fun show(s: EntityState)

    /**
     * HA's _callServiceHelper keeps the selection until a fresh state or two seconds after success.
     * A pick that turns the device off drops waiting +/- steps; any other pick sends waiting steps first so Home
     * Assistant receives both commands in the order the user made them. An active drag or held key ends without sending.
     */
    protected fun pick(
        menu: HaControlSelectMenu,
        current: (EntityState) -> Any?,
        offered: (EntityState, String) -> Boolean,
        turnsOff: (String) -> Boolean = { false },
        command: (String, JSONObject) -> String,
    ) {
        menu.onPick = choose@{ value ->
            if (released) return@choose
            val (s, version) = ctx.store.stateWithVersion(entityId)
            if (s == null || pendingTarget?.handsOff(s) == true) return@choose
            val fresh = syncPicks(version)
            if (s.state == "unavailable" || (picked(menu) ?: current(s)) == value || !offered(s, value)) {
                if (fresh) bind(s)
                return@choose
            }
            if (turnsOff(value)) {
                frames.forEach { (_, dial) -> dial.cancelEdits() }
            } else {
                frames.forEach { (_, dial) -> dial.finishEdits() }
            }
            val (after, afterVersion) = ctx.store.stateWithVersion(entityId)
            if (released || after == null || pendingTarget?.handsOff(after) == true ||
                after.state == "unavailable" || !offered(after, value)) {
                if (after != null) bind(after)
                return@choose
            }
            val data = JSONObject().put("entity_id", entityId)
            val service = command(value, data)
            val request = Pick(menu, value)
            pickedVersion = afterVersion
            pending.put(menu, request)?.let { ctx.main.removeCallbacks(it) }
            updateEqualWatch()
            bind(after)
            ctx.callServiceThen(after.domain, service, data, null, request::answered)
        }
    }

    /**
     * ha-state-control-humidifier-humidity.ts:54–104 (October), 62–130 (November and December).
     * ha-state-control-water_heater-temperature.ts:64–116 (October), 65–136 (November and December).
     * DialSteps owns the one-second debounce. From November, keep the sent value as well, until the
     * latest call fails or HA reports a state after it succeeds. A missing target is never writable.
     */
    protected inner class DialTarget(
        private val dial: ThermostatDialView,
        private val presenter: MoreInfoPresenter,
        private val limits: (EntityState) -> ClosedFloatingPointRange<Double>?,
        private val attribute: String,
        service: String,
        private val sliderLabel: String? = null,
        private val read: (EntityState) -> Number?,
    ) {
        private val guarded = HaRelease.has(HaChange.MORE_INFO_DIAL_SYNC, ctx.haConfig())
        private val sync = PendingValueSync()
        private var latest: Double? = null
        private var reportedVersion = -1L

        val hasPending get() = latest != null

        fun reset() {
            sync.reset()
            latest = null
            reportedVersion = -1L
            updateEqualWatch()
        }

        fun onSuperseded(state: EntityState?, seenVersion: Long, liveVersion: Long) {
            if (latest == null) return
            val stale = if (state == null) reportedVersion != liveVersion else seenVersion == 0L || reportedVersion < seenVersion
            if (stale) reset()
        }

        fun handsOff(s: EntityState) = presenter.handOff(entityId, s) != null

        fun unitChanged() {
            if (!dial.humidifier) reset()
        }

        init {
            pendingTarget = this
            dial.onCommit = commit@{ next ->
                val (s, version) = liveWithVersion(dial) ?: return@commit
                val bounds = limits(s)
                if (s.state == "unavailable" || read(s) == null || bounds == null || next !in bounds) {
                    bind(s)
                    return@commit
                }
                val value: Number = if (next % 1.0 == 0.0) next.toInt() else next
                val data = JSONObject().put("entity_id", entityId).put(attribute, value)
                reportedVersion = version
                latest = next
                updateEqualWatch()
                sync.run({ answer ->
                    // A canceled drag restores the bound target. A key release compares against it.
                    bind(s)
                    ctx.callServiceThen(s.domain, service, data, null, answer)
                }) {
                    latest = null
                    updateEqualWatch()
                    bind(ctx.store[entityId])
                }
            }
        }

        fun value(s: EntityState): Double? {
            val target = read(s)?.toDouble()?.takeUnless { s.state == "unavailable" }
            val version = ctx.store.deliveredVersion(entityId)
            val fresh = reportedVersion >= 0L && version != reportedVersion
            if (target == null) sync.reset()
            // Only a state delivered by Home Assistant clears a settled target. Queued +/- steps stay what the user pressed.
            if (target == null || fresh && (!guarded || sync.synced)) {
                latest = null
                updateEqualWatch()
            }
            reportedVersion = version
            dial.sliderDescription = if (guarded && target != null) { number ->
                (sliderLabel ?: HaDisplay.attributeName(s, attribute)) + ", " + HaStateDisplay.attributeValue(s, attribute, number, config())
            } else null
            return latest ?: target
        }
    }

    private val dialHeight: Float
        get() = frames.firstOrNull { it.first.visibility == VISIBLE }?.first?.measuredHeight
            ?.takeIf { it < ctx.px(320f) }?.toFloat() ?: 320f * ctx.dp

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        placeDialContent()
    }

    /**
     * HA shares the unused height equally above and below the dial. Android rounds the current readings
     * (67.2 device px at 1.5x) and truncates the first gap. The temperature needs the fractional top until
     * each baseline snaps, since even 0.2 px changes the unit's row (#2235). The buttons sit 10 CSS px
     * above the dial's bottom and snap as one box. Remeasure the frame if their margin changes.
     */
    private fun placeDialContent() {
        val dp = ctx.dp
        val (above, content) = exactContent()
        // No leftover while the column wraps its content (its gaps took none), as HA's flex has none to share.
        val leftover = if (gapAbove.measuredHeight + gapBelow.measuredHeight == 0) 0f else (measuredHeight - content).coerceAtLeast(0f)
        // `.buttons`: 10 px over the bottom of the 320 px dial, 48 px tall.
        val exactDialTop = above + leftover / 2f
        val exactTop = exactDialTop + dialHeight - (10f + 48f) * dp
        val dialTop = current.measuredHeight + (current.layoutParams as LayoutParams).bottomMargin + gapAbove.measuredHeight
        for ((frame, dial, steps) in frames) {
            dial.numberTopOffset = exactDialTop - dialTop
            val lp = steps.layoutParams as FrameLayout.LayoutParams
            // Gecko snaps the border box's top to the nearest device px; the margin puts Vitro's top there.
            val margin = if (frame.measuredHeight > 0 && steps.measuredHeight > 0) {
                dialTop + frame.measuredHeight - steps.measuredHeight - kotlin.math.floor(exactTop + 0.5f).toInt()
            } else stepsMargin
            if (lp.bottomMargin == margin) continue
            lp.bottomMargin = margin
            frame.forceLayout()
            frame.measure(MeasureSpec.makeMeasureSpec(frame.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(frame.measuredHeight, MeasureSpec.EXACTLY))
        }
    }

    /**
     * HA's column in device px at this density, from its CSS: how far the dial's top is under the column's top with no
     * leftover (`.current`'s lines, 4 px between them, its 40 px margin), and the whole content's height (that, the
     * 320 px dial, the toggle's 24 + 48 when shown, the 24 px over the menus, and the menus' rows: 48 px each, 12
     * apart).
     */
    private fun exactContent(): Pair<Float, Float> {
        val dp = ctx.dp
        val row = if (current.measuredHeight > 0) ((ctx.pageSize(PageSize.M) + ctx.pageSize(PageSize.XL)) * 1.2f * ctx.theme.fontScale + 4f) * dp else 0f
        val above = row + 40f * dp
        val toggleShown = toggle?.visibility == VISIBLE
        val rows = if (selects.measuredHeight > 0) (selects.measuredHeight + ctx.px(12f)) / (ctx.px(48f) + ctx.px(12f)) else 0
        val menus = if (rows > 0 && selects.measuredHeight == rows * ctx.px(48f) + (rows - 1) * ctx.px(12f)) {
            (rows * 48f + (rows - 1) * 12f) * dp
        } else selects.measuredHeight.toFloat()
        return above to above + dialHeight + (if (toggleShown) (24f + 48f) * dp else 0f) + 24f * dp + menus
    }

    /**
     * `.current div`: the label (14 px at 80 %, 0.4 px tracking, 4 px under it) over the value (20 px / 500). The label
     * sits where GeckoView draws it (#2235): its baseline on Gecko's line box ([lineBox] `gecko`), and its line from
     * where Gecko's centred advance starts ([GeckoCutText.centreExactly]), as the value's does.
     */
    protected inner class CurrentValue {
        val label = (cssLine(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor) as GeckoCutText).apply {
            alpha = 0.8f
            setCssLetterSpacing(ctx.spacingEm(0.4f, ctx.pageSize(PageSize.M)))
            gravity = Gravity.CENTER
            centreExactly = true
        }
        private var labelText: String? = null
        val value: TextView = (cssLine(ctx, ctx.pageSize(PageSize.XL), ctx.theme.primaryTextColor, Inter.MEDIUM) as GeckoCutText).apply {
            gravity = Gravity.CENTER
            centreExactly = true
        }
        val root = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, ctx.pageSize(PageSize.M), 1.2f)).apply { bottomMargin = ctx.px(4f) })
            addView(value, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, ctx.pageSize(PageSize.XL), 1.2f)))
        }

        fun bind(s: EntityState, attribute: String): Boolean {
            val v = s.attributes[attribute]
            root.visibility = if (v == null) GONE else VISIBLE
            if (v == null) return false
            val name = HaDisplay.attributeName(s, attribute)
            if (name != labelText) {
                labelText = name
                label.text = name
                lineBox(ctx, label, ctx.pageSize(PageSize.M), 1.2f, gecko = true)
                // A fixed-size TextView takes a new text without a layout: one, so the line is placed again.
                label.requestLayout()
            }
            value.text = HaStateDisplay.attributeValue(s, attribute, v, config())
            return true
        }
    }

    /**
     * HA's config for `formatEntityAttributeValue`, with the temperature unit the dial uses ([ThermostatCardView.temperatureUnit],
     * °C) while HA's unit system hasn't arrived: the current temperature never shows without its unit.
     */
    private fun config(): JSONObject {
        val config = ctx.haConfig()
        if (config.optJSONObject("unit_system")?.has("temperature") == true) return config
        return JSONObject(config.toString()).put("unit_system", (config.optJSONObject("unit_system")?.let { JSONObject(it.toString()) } ?: JSONObject())
            .put("temperature", unit))
    }

    /** `ha-outlined-icon-button`s: 48 px, a 1 px outline and a 24 px icon in the secondary text color, 24 px apart. */
    protected fun steppers(dial: ThermostatDialView, humidityKeys: Boolean): LinearLayout {
        val row = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
        }
        val signs = if (pageRtl(row)) listOf(1, -1) else listOf(-1, 1)
        signs.forEachIndexed { i, sign ->
            val button = FrameLayout(ctx.context).apply {
                tag = sign
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.secondaryTextColor)
                }
                addView(MdiIconView(ctx.context).apply { setIcon(if (sign > 0) "mdi:plus" else "mdi:minus", ctx.theme.secondaryTextColor) },
                    FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                isClickable = true
                applyHaRipple(this, 999f, ctx.theme.dark)
                if (!humidityKeys) {
                    contentDescription = HaText.ui(if (sign > 0) "ui.components.climate-control.temperature_up" else "ui.components.climate-control.temperature_down")
                } else {
                    contentDescription = if (HaRelease.has(HaChange.MORE_INFO_DIAL_SYNC, ctx.haConfig())) {
                        HaText.ui(if (sign > 0) "ui.components.climate-control.humidity_up" else "ui.components.climate-control.humidity_down")
                    } else {
                        // October has no dedicated humidity labels. Keep both buttons named for TalkBack.
                        HaText.ui(if (sign > 0) "ui.components.number-buttons.increment" else "ui.components.number-buttons.decrement")
                    }
                }
                setOnGuardedClick { dial.nudge(sign) }
            }
            row.addView(button, LayoutParams(ctx.px(48f), ctx.px(48f)).apply { if (i > 0) leftMargin = ctx.px(24f) })
        }
        return row
    }
}
