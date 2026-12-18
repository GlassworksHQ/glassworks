/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import dev.glassworks.engine.vitro.ui.guardedRunnable

/**
 * A cover's More Info: HA 2026.12's dialog ([MoreInfoCoverView]) on that release and later, in HA's `.content`, and
 * the older lift controls before it ([MoreInfoSheet.Presenters.COVER]). On older versions [MoreInfoRoute] leaves
 * covers with tilt to HA so both sets of controls and favorites are available.
 */
internal object MoreInfoCoverPresenter : MoreInfoPresenter {
    override val domains = setOf("cover")
    override val padding = MoreInfoPadding.CONTENT

    override fun handOff(entityId: String, state: EntityState?): String? =
        MoreInfoRoute.entityGap(state)

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val ctx = host.ctx
        if (!MoreInfoCoverView.redesigned(ctx)) {
            // The sheet set HA's `.content` (this presenter's padding); the older dialog keeps its control layout's.
            host.pad(MoreInfoPadding.CONTROL)
            return MoreInfoSheet.Presenters.COVER.mount(host, entityId, initial)
        }
        val view = MoreInfoCoverView(ctx, entityId) { host.inFrontend(entityId, "info", "a cover's favorite positions (edit mode)") }
        MoreInfoFlex.mount(host, view)
        host.onResize { view.resize(host.contentWidthPx, host.controlHeightPx) }
        return MoreInfoBinding(view::update)
    }
}

/**
 * `more-info-cover` from HA 2026.12 (frontend 20261125.1): the state header (the state and the position or tilt, what
 * a drag will set, what was asked for), `ha-state-control-cover`'s drawing of the cover ([CoverControlView]), the
 * position/tilt toggle for a cover that has both, `ha-more-info-cover-buttons` (Open, Stop and Close as the cover
 * supports them) and, for an entity with a registry entry that can be set to a value, its favorite positions.
 *
 * Editing the favorites (HA's edit mode: a hold for an admin, or the dialog's menu) is HA's own: a hold opens HA's
 * dialog, where the same hold starts it. Before HA 2026.12 the sheet draws the older cover dialog ([redesigned]).
 */
internal class MoreInfoCoverView(
    private val ctx: VitroCardContext,
    private val entityId: String,
    /** Opens HA's own dialog for this entity (its favorites' edit mode). */
    private val openInFrontend: () -> Unit = {},
) : LinearLayout(ctx.context) {
    private val header = MoreInfoStateHeader(ctx)
    private val control = CoverControlView(ctx)
    private val modes = CoverModeGroup(ctx)
    private val mainControl = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val buttonRow = LinearLayout(ctx.context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }
    private val openButton = CoverActionButton(ctx)
    private val stopButton = CoverActionButton(ctx)
    private val closeButton = CoverActionButton(ctx)
    private val favorites = CoverFavoritesView(ctx)

    private var state: EntityState? = null
    private var mode: CoverMode? = null
    private var drag: CoverDrag? = null
    private var commandSequence = 0L
    private val requests = CoverRequests { if (mode != null) refresh() }

    /** The registry entry (`config/entity_registry/get`): unknown until it answers, then the entry or none. */
    private var entryLoaded = false
    private var entry: JSONObject? = null
    private var buttonsShown: List<String>? = null

    init {
        orientation = VERTICAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // .controls: a centred column, in the middle of what the header leaves ([MoreInfoFlex]).
        val controls = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // HA's drawing is `svg { overflow: visible }`: a closed curtain's or gate's knob reaches past the control's
            // edge (its centre on the frame's, 190 of 200), and nothing clips it there.
            clipChildren = false
        }
        MoreInfoFlex.addGap(this)
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        MoreInfoFlex.addGap(this)
        val size = controlSizePx()
        mainControl.clipChildren = false
        mainControl.addView(control, controlParams(size))
        // .main-control's 16 px gap.
        mainControl.addView(modes, LayoutParams(WRAP_CONTENT, ctx.px(48f)).apply { topMargin = ctx.px(16f) })
        controls.addView(mainControl, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(24f) })
        // ha-more-info-cover-buttons: at most 360 px wide, its buttons 12 px apart.
        controls.addView(buttonRow, LayoutParams(min(ctx.px(360f), maxWidth()), WRAP_CONTENT))
        // ha-more-info-cover-favorite-positions: at most 384 px wide.
        controls.addView(favorites, LayoutParams(min(ctx.px(384f), maxWidth()), WRAP_CONTENT))

        control.onCommand = ::send
        control.onDragChanged = { d ->
            drag = d
            refresh()
        }
        modes.onPick = { m ->
            if (m != mode) {
                mode = m
                refresh()
            }
        }
        openButton.setOnGuardedClick { send(CoverCommand(mode ?: CoverMode.POSITION, "open")) }
        stopButton.setOnGuardedClick { send(CoverCommand(mode ?: CoverMode.POSITION, "stop")) }
        closeButton.setOnGuardedClick { send(CoverCommand(mode ?: CoverMode.POSITION, "close")) }
        favorites.onApply = { v -> send(CoverCommand(mode ?: CoverMode.POSITION, "set", v)) }
        favorites.onHold = {
            // Editing the favorites is HA's: an admin's hold opens HA's dialog, where it's a hold away.
            if (ctx.haUser().optBoolean("is_admin", false)) openInFrontend() else null
        }

        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                entryLoaded = true
                entry = (result as? JSONObject)?.takeIf { ok }
                if (mode != null) refresh()
            }
        }
    }

    /** The content's width: the sheet's less its 24 px sides. */
    private fun maxWidth(): Int {
        val cfg = ctx.context.resources.configuration
        val window = ctx.px(cfg.screenWidthDp.toFloat())
        val wide = cfg.screenWidthDp > 870 && cfg.screenHeightDp > 500
        val sheet = if (wide) min(ctx.px(580f), (window * 0.95f).toInt()) else window
        return (sheet - ctx.px(48f)).coerceAtLeast(0)
    }

    /** [size] for the drawing, with the room [CoverControlView.inset] keeps around it taken back by negative margins. */
    private fun controlParams(size: Int): LayoutParams {
        val inset = kotlin.math.ceil(size * COVER_OVERFLOW / CoverShapes.VIEWBOX).toInt()
        control.inset = inset
        return LayoutParams(size + 2 * inset, size + 2 * inset).apply { setMargins(-inset, -inset, -inset, -inset) }
    }

    /** `.control`'s `width: clamp(200px, 45vh, 300px)`, at most the content's width. */
    private fun controlSizePx(): Int {
        val vh = ctx.context.resources.displayMetrics.heightPixels / ctx.dp
        val css = (vh * 0.45f).coerceIn(200f, 300f)
        return min(ctx.px(css), maxWidth())
    }

    /** Resize in place so the selected mode, favorites and pending commands survive a rotation. */
    fun resize(available: Int, height: Int) {
        val size = minOf(height, ctx.px(300f), available)
        control.layoutParams = controlParams(size)
        buttonRow.layoutParams = buttonRow.layoutParams.apply { width = min(ctx.px(360f), available) }
        favorites.layoutParams = favorites.layoutParams.apply { width = min(ctx.px(384f), available) }
    }

    private fun send(command: CoverCommand) {
        val s = ctx.store[entityId] ?: return
        val data = JSONObject().put("entity_id", entityId)
        command.value?.let { data.put(if (command.mode == CoverMode.TILT) "tilt_position" else "position", jsNumber(it)) }
        val sequence = ++commandSequence
        ctx.callServiceThen("cover", CoverLogic.service(command), data, null) { ok ->
            // A newer command can arrive before the failure or while it waits on the main thread.
            if (!ok) ctx.main.post { if (sequence == commandSequence) requests.clear() }
        }
        requests.commandSent(command, s)
    }

    fun update(s: EntityState?) {
        if (s != null && mode == null) {
            // A new entity: its default mode, no request, no drag (`willUpdate`).
            mode = CoverLogic.defaultMode(s)
            state = s
            requests.clear()
        } else {
            state = s
            requests.stateChanged(s)
        }
        refresh()
    }

    private fun formatValue(v: Double): String =
        "${HaFormat.formatNumber(CoverLogic.jsRound(v))}${HaFormat.blankBeforePercent(HaLocale.current)}%"

    private fun refresh() {
        val s = state
        val m = mode ?: CoverMode.POSITION
        control.bind(s, m, requests.request)
        // The header: what a drag sets, else the state with the value (`_stateText`).
        val dragText = drag?.let { d ->
            val swipe = d.swipe
            when {
                swipe == null -> formatValue(d.value)
                !swipe.passedHalfway -> null
                swipe.action == "close" -> HaText.ui("ui.dialogs.more_info_control.cover.closes_on_release")
                else -> HaText.ui("ui.dialogs.more_info_control.cover.opens_on_release")
            }
        }
        val stateText = dragText ?: run {
            val display = stateWord(s)
            val value = CoverLogic.jsRound(CoverLogic.number(s, m.attribute) ?: 0.0)
            if (value == 0) display else "$display · ${formatValue(value.toDouble())}"
        }
        header.bind(s, stateText, changedText = dragHint(s, m) ?: requestHint(s), accent = dragText != null)

        // The position/tilt toggle, for a cover with both.
        val both = CoverLogic.hasPositionControls(s) && CoverLogic.hasTiltControls(s)
        modes.visibility = if (both) VISIBLE else GONE
        if (both) modes.bind(m)

        bindButtons(s, m)
        // The favorites: with a registry entry, for a mode that sets a value.
        val showFavorites = entryLoaded && entry != null && CoverLogic.supportsSetValue(s, m)
        favorites.visibility = if (showFavorites) VISIBLE else GONE
        (buttonRow.layoutParams as LayoutParams).let { lp ->
            // `.controls > *:not(:last-child)`: 24 px under the buttons when the favorites follow.
            val bottom = if (showFavorites) ctx.px(24f) else 0
            if (lp.bottomMargin != bottom) {
                lp.bottomMargin = bottom
                buttonRow.layoutParams = lp
            }
        }
        if (showFavorites) favorites.bind(favoritesOf(entry, m), CoverLogic.currentValue(s, m), s?.state == "unavailable", m)
    }

    /**
     * HA's `formatEntityState` of a cover: its state's word alone ("Open"), never the position the tile's state display
     * adds ([EntityState.formattedState]).
     */
    private fun stateWord(s: EntityState?): String = when {
        s == null -> HaText.ui("state.default.unknown")
        s.isUnavailable -> s.formattedState()
        else -> dev.glassworks.engine.vitro.data.HaDisplay.stateLabel(s) ?: s.state.replace('_', ' ').replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
    }

    /** `_dragHint`: while dragging a value, where the cover is now. */
    private fun dragHint(s: EntityState?, m: CoverMode): String? {
        val d = drag ?: return null
        if (d.swipe != null) return null
        val current = CoverLogic.currentValue(s, m)
        return if (current == null) HaText.ui("ui.dialogs.more_info_control.cover.currently_unknown")
        else HaText.ui("ui.dialogs.more_info_control.cover.currently", "value" to formatValue(current))
    }

    /** `_requestHint`: what was asked for, until the cover gets there. */
    private fun requestHint(s: EntityState?): String? {
        val r = requests.request ?: return null
        if (drag != null) return null
        if (!CoverLogic.supportsSetValue(s, r.mode)) {
            return HaText.ui(if (r.value != 0.0) "ui.dialogs.more_info_control.cover.requested_open" else "ui.dialogs.more_info_control.cover.requested_closed")
        }
        return HaText.ui("ui.dialogs.more_info_control.cover.requested", "value" to formatValue(r.value))
    }

    /** `ha-more-info-cover-buttons`: the mode's Open, Stop and Close the cover supports, each enabled as HA's are. */
    private fun bindButtons(s: EntityState?, m: CoverMode) {
        val tilt = m == CoverMode.TILT
        val shown = listOfNotNull(
            "open".takeIf { s.supports(if (tilt) CoverFeatures.OPEN_TILT else CoverFeatures.OPEN) },
            "stop".takeIf { s.supports(if (tilt) CoverFeatures.STOP_TILT else CoverFeatures.STOP) },
            "close".takeIf { s.supports(if (tilt) CoverFeatures.CLOSE_TILT else CoverFeatures.CLOSE) },
        )
        if (shown != buttonsShown) {
            buttonsShown = shown
            buttonRow.removeAllViews()
            shown.forEachIndexed { i, action ->
                val b = when (action) { "open" -> openButton; "stop" -> stopButton; else -> closeButton }
                buttonRow.addView(b, LayoutParams(0, ctx.px(64f), 1f).apply { if (i > 0) marginStart = ctx.px(12f) })
            }
        }
        openButton.bind(
            if (tilt) "mdi:arrow-top-right" else CoverLogic.openIcon(s),
            HaText.ui("ui.dialogs.more_info_control.cover.open"),
            HaText.ui(if (tilt) "ui.card.cover.open_tilt_cover" else "ui.card.cover.open_cover"),
            if (tilt) CoverLogic.canOpenTilt(s) else CoverLogic.canOpen(s),
        )
        stopButton.bind(
            "mdi:stop",
            HaText.ui("ui.dialogs.more_info_control.cover.stop"),
            HaText.ui("ui.card.cover.stop_cover"),
            CoverLogic.canStop(s),
        )
        closeButton.bind(
            if (tilt) "mdi:arrow-bottom-left" else CoverLogic.closeIcon(s),
            HaText.ui("ui.dialogs.more_info_control.cover.close"),
            HaText.ui(if (tilt) "ui.card.cover.close_tilt_cover" else "ui.card.cover.close_cover"),
            if (tilt) CoverLogic.canCloseTilt(s) else CoverLogic.canClose(s),
        )
    }

    /** The view's buttons and favorites, for tests: (label, enabled). */
    internal fun buttons(): List<Pair<String, Boolean>> =
        (0 until buttonRow.childCount).map { (buttonRow.getChildAt(it) as CoverActionButton).let { b -> b.label to b.isEnabled } }

    internal val favoriteValues: List<Double>? get() = if (favorites.visibility == VISIBLE) favorites.values else null
    internal val controlView: CoverControlView get() = control
    internal val modeGroup: CoverModeGroup get() = modes

    companion object {
        private val DEFAULT_FAVORITES = listOf(0.0, 25.0, 75.0, 100.0)

        /** HA 2026.12 redrew the cover dialog: the sheet draws this view for it, and the older one before. */
        fun redesigned(ctx: VitroCardContext): Boolean = HaRelease.has(HaChange.COVER_MORE_INFO, ctx.haConfig())

        /**
         * The entry's favorites for [mode] (`favorite_positions`, `favorite_tilt_positions` in its cover options), else
         * HA's defaults, `normalizeFavoritePositions`d: each as JavaScript's `Number` reads it (fractions kept), within
         * 0–100, each once, in order.
         */
        fun favoritesOf(entry: JSONObject?, mode: CoverMode): List<Double> {
            val key = if (mode == CoverMode.TILT) "favorite_tilt_positions" else "favorite_positions"
            val raw = entry?.optJSONObject("options")?.optJSONObject("cover")?.opt(key) as? JSONArray
            val values: List<Any?> = raw?.let { a -> (0 until a.length()).map { a.opt(it) } } ?: DEFAULT_FAVORITES
            val out = ArrayList<Double>()
            for (v in values) {
                val n = when (v) {
                    is Number -> v.toDouble()
                    is Boolean -> if (v) 1.0 else 0.0
                    is String -> v.trim().let { t -> if (t.isEmpty()) 0.0 else t.toDoubleOrNull() }
                    null, JSONObject.NULL -> 0.0
                    else -> null
                } ?: continue
                if (n.isNaN()) continue
                val c = n.coerceIn(0.0, 100.0)
                if (c !in out) out += c
            }
            return out
        }

        /** A number as JavaScript writes it: "25", "33.5". */
        fun jsNumber(v: Double): Any = if (v == kotlin.math.floor(v) && !v.isInfinite()) v.toLong() else v
    }
}

/**
 * `ha-state-control-cover`: the cover drawn as its device class looks ([CoverShapes]), at its position (and its
 * slats' tilt), with the knob the user drags, a line at a value asked for, and chevrons while it moves. A drag or
 * tap sets the value; a cover that can only open and close is swiped instead (it acts past halfway). Keys move the
 * value as HA's do and send it after half a second; TalkBack reads it as a slider. With animations off (HA's reduced
 * motion), the drawing jumps where HA's springs would ease.
 */
/**
 * [CoverControlView.inset] in drawing units: the knob's 12 past its centre on the frame's edge (190 of 200), less the 10
 * to the drawing's edge, and its shadow.
 */
private const val COVER_OVERFLOW = 8.0

internal class CoverControlView(private val ctx: VitroCardContext) : View(ctx.context) {
    var onCommand: ((CoverCommand) -> Unit)? = null
    var onDragChanged: ((CoverDrag?) -> Unit)? = null

    private var s: EntityState? = null
    private var mode = CoverMode.POSITION
    private var request: CoverRequest? = null
    private var bound = false

    private val coverSprings = arrayOf(PercentSpring(), PercentSpring())
    private val handleSprings = arrayOf(PercentSpring(), PercentSpring())
    private val handleMotions = arrayOf("follow", "follow")
    /** `_drawnPosition`: where the cover is drawn, the drag's value while one moves it (HA #56433). */
    private val drawnPosition = PercentSpring()
    private var drawnMotion = "follow"
    private val wave = CoverWave()
    var drag: CoverDrag? = null
        private set
    private var pointerFocus = false
    private var lastAnnounced: Int? = null
    private var looping = false
    private var lastFrameMs = 0L
    private var hintStartMs = SystemClock.uptimeMillis()

    private val palette = CoverPalette(ctx.theme.dark, frameColor())
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ctx.theme.primaryColor
    }

    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { 0 }, max = { 100 }, step = { 1 },
        value = { CoverLogic.jsRound(drag?.value ?: handleGoal(mode)) },
        preview = { v ->
            setDrag(CoverDrag(v.toDouble()))
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v ->
            setDrag(null)
            send(v)
        },
        restore = { setDrag(null) },
        valueText = { v -> valueText(v) },
    )

    init {
        // The drop shadows are blurred masks, which only a software canvas draws.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    /**
     * Room kept on every side of the drawing, px. HA's drawing is `svg { overflow: visible }`: a closed curtain's or
     * gate's knob (its centre on the frame's edge, 190 of 200, radius 12) and its shadow reach past the 200 units. The
     * software layer holds only the view's own bounds, so the view is this much larger than the drawing on each side
     * and its layout margins take it back ([MoreInfoCoverView]).
     */
    internal var inset = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The drawing's side, px: the view less [inset] on both sides. */
    internal val drawingSize: Int get() = width - 2 * inset

    /** `--cover-drawing-frame`: the disabled color mixed 20 % into the dialog's surface. */
    private fun frameColor(): Int {
        val a = disabledColor(ctx)
        val b = dialogSurface(ctx.theme)
        fun mix(sa: Int, sb: Int) = Math.round(sa * 0.2f + sb * 0.8f)
        return Color.argb(mix(Color.alpha(a), Color.alpha(b)), mix(Color.red(a), Color.red(b)), mix(Color.green(a), Color.green(b)), mix(Color.blue(a), Color.blue(b)))
    }

    fun bind(state: EntityState?, mode: CoverMode, request: CoverRequest?) {
        val first = !bound && state != null
        this.s = state
        this.mode = mode
        this.request = request
        if (state == null) return
        bound = true
        if (first) resetMotion()
        // TalkBack hears a value HA moved, as the slider before 2026.12 announced it.
        val announced = CoverLogic.jsRound(drag?.value ?: handleGoal(mode))
        if (!first && announced != lastAnnounced && slider()) dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        lastAnnounced = announced
        alpha = if (state.state == "unavailable") 0.4f else 1f
        isFocusable = slider()
        importantForAccessibility = if (slider()) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        contentDescription = HaText.ui(if (mode == CoverMode.TILT) "ui.card.cover.tilt_position" else "ui.card.cover.position")
        startLoop()
        invalidate()
    }

    private val shape: CoverShape get() = CoverShapes.of(s?.deviceClass, mode)
    private val rtl: Boolean get() = layoutDirection == LAYOUT_DIRECTION_RTL
    private fun canSetValue() = CoverLogic.supportsSetValue(s, mode)

    private fun openCloseOnly(): Boolean {
        val tilt = mode == CoverMode.TILT
        return !canSetValue() && (s.supports(if (tilt) CoverFeatures.OPEN_TILT else CoverFeatures.OPEN) ||
            s.supports(if (tilt) CoverFeatures.CLOSE_TILT else CoverFeatures.CLOSE))
    }

    private fun valueUnknown(): Boolean {
        if (mode == CoverMode.TILT && !canSetValue()) return false
        return CoverLogic.currentValue(s, mode) == null
    }

    private fun interactive(): Boolean = s?.state != "unavailable" &&
        (canSetValue() || (openCloseOnly() && CoverLogic.currentValue(s, mode) != null))

    private fun slider() = interactive() && canSetValue()
    private fun valueChanging() = drag != null || request?.mode == mode

    private fun drawingGoal(m: CoverMode): Double {
        CoverLogic.currentValue(s, m)?.let { return CoverShapes.clampPercent(it) }
        if (m == CoverMode.TILT && !s.supports(CoverFeatures.SET_TILT_POSITION)) return 50.0
        return coverSprings[m.ordinal].value
    }

    private fun handleGoal(m: CoverMode): Double {
        request?.takeIf { it.mode == m }?.let { return it.value }
        return CoverLogic.jsRound(drawingGoal(m)).toDouble()
    }

    private fun resetMotion() {
        for (m in CoverMode.values()) {
            val v = drawingGoal(m)
            coverSprings[m.ordinal].jumpTo(v)
            handleSprings[m.ordinal].jumpTo(v)
            handleMotions[m.ordinal] = "follow"
        }
        drawnPosition.jumpTo(coverSprings[CoverMode.POSITION.ordinal].value)
        drawnMotion = "follow"
        wave.reset(coverSprings[CoverMode.POSITION.ordinal].value)
    }

    /** Android's "Remove animations", as `prefers-reduced-motion: reduce` is HA's: everything jumps. */
    private fun reducedMotion(): Boolean = !AnimatorScale.animating(context)

    /** [reducedMotion] as the springs' loop last started: its frames don't read the setting again ([AnimatorScale]). */
    private var reducedLoop = false

    /** True while the moving hint asks for its own next frame, the setting read as it started. */
    private var hintLooping = false

    private val tick = guardedRunnable("frame") { step(SystemClock.uptimeMillis()) }

    private fun startLoop() {
        if (looping) return
        reducedLoop = reducedMotion()
        if (reducedLoop) {
            // Every spring jumps: the drawing is final at once.
            step(lastFrameMs)
            return
        }
        looping = true
        lastFrameMs = SystemClock.uptimeMillis()
        postOnAnimation(tick)
    }

    private fun step(now: Long) {
        looping = false
        val dt = min(100L, (now - lastFrameMs).coerceAtLeast(0L)) / 1000.0
        lastFrameMs = now
        val reduced = reducedLoop
        var changed = false
        for (m in CoverMode.values()) {
            val goal = drawingGoal(m)
            changed = moveSpring(coverSprings[m.ordinal], goal, dt, reduced) || changed
            changed = moveHandle(m, dt, reduced) || changed
        }
        changed = moveDrawnPosition(dt, reduced) || changed
        if (shape.usesWave) {
            val position = coverSprings[CoverMode.POSITION.ordinal].value
            if (reduced) wave.jumpTo(position) else changed = wave.moveTo(position, dt) || changed
        }
        if (changed) {
            invalidate()
            if (!reduced && isAttachedToWindow) {
                looping = true
                postOnAnimation(tick)
            }
        }
    }

    private fun moveSpring(spring: PercentSpring, goal: Double, dt: Double, reduced: Boolean, stiffness: Double = 7.0, damping: Double = 1.0) =
        if (reduced) spring.jumpTo(goal) else spring.moveTo(goal, dt, stiffness, damping)

    private fun handleMotion(m: CoverMode): String {
        drag?.takeIf { mode == m }?.let { return if (it.swipe != null) "swipe" else "drag" }
        if (request?.mode == m) return "request"
        val previous = handleMotions[m.ordinal]
        val afterRequest = previous == "request" || previous == "return"
        val distance = abs(handleSprings[m.ordinal].value - coverSprings[m.ordinal].value)
        return if (afterRequest && distance > 0.5) "return" else "follow"
    }

    /** `_nextDrawnMotion`: a position drag holds the drawing; after one, it springs back to the cover. */
    private fun nextDrawnMotion(): String {
        if (drag != null && mode == CoverMode.POSITION) return "drag"
        val afterDrag = drawnMotion != "follow"
        val distance = abs(drawnPosition.value - coverSprings[CoverMode.POSITION.ordinal].value)
        return if (afterDrag && distance > 0.5) "return" else "follow"
    }

    private fun moveDrawnPosition(dt: Double, reduced: Boolean): Boolean {
        val cover = coverSprings[CoverMode.POSITION.ordinal].value
        drawnMotion = nextDrawnMotion()
        return when (drawnMotion) {
            "drag" -> drawnPosition.jumpTo(handleSprings[CoverMode.POSITION.ordinal].value)
            "return" -> moveSpring(drawnPosition, cover, dt, reduced, RETURN_STIFFNESS)
            else -> drawnPosition.jumpTo(cover)
        }
    }

    private fun moveHandle(m: CoverMode, dt: Double, reduced: Boolean): Boolean {
        val handle = handleSprings[m.ordinal]
        val motion = handleMotion(m)
        handleMotions[m.ordinal] = motion
        return when (motion) {
            "drag" -> handle.jumpTo(drag!!.value)
            // SWIPE_SPRING.
            "swipe" -> moveSpring(handle, drag!!.value, dt, reduced, 22.0, 0.8)
            "request" -> moveSpring(handle, request!!.value, dt, reduced)
            "return" -> moveSpring(handle, coverSprings[m.ordinal].value, dt, reduced, RETURN_STIFFNESS)
            else -> handle.jumpTo(coverSprings[m.ordinal].value)
        }
    }

    private fun setDrag(d: CoverDrag?) {
        val previous = drag
        drag = d
        startLoop()
        if (d == null && previous == null) return
        val changed = d == null || previous == null ||
            (if (d.swipe != null) d.swipe.passedHalfway != previous.swipe?.passedHalfway else d.value != previous.value)
        if (changed) onDragChanged?.invoke(d)
        invalidate()
    }

    private fun send(value: Int) = onCommand?.invoke(CoverCommand(mode, "set", value.toDouble()))

    // ---- touch

    private class Gesture(val downX: Float, val downY: Float, val move: (MotionEvent) -> Unit, val drop: () -> Unit, val tap: (MotionEvent) -> Unit) {
        var dragging = false
    }

    private var gesture: Gesture? = null

    private fun pointerValue(ev: MotionEvent, shape: CoverShape): Double? {
        val box = drawingSize
        if (box <= 0 || height - 2 * inset <= 0) return null
        var x = (ev.x - inset) / box * CoverShapes.VIEWBOX
        val y = (ev.y - inset) / (height - 2 * inset) * CoverShapes.VIEWBOX
        if (shape.horizontal && rtl) x = CoverShapes.VIEWBOX - x
        return shape.valueAt(x, y)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!interactive()) return false
                commitKeyValue()
                pointerFocus = true
                if (isFocusable) requestFocus()
                // `touch-action: none`: the sheet doesn't scroll under a drag.
                parent?.requestDisallowInterceptTouchEvent(true)
                val shape = shape
                val start = pointerValue(ev, shape) ?: return true
                gesture = if (openCloseOnly()) swipe(ev, shape, start) else dragOf(ev, shape, start)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val g = gesture ?: return true
                if (!g.dragging && hypot(ev.x - g.downX, ev.y - g.downY) < DRAG_THRESHOLD_CSS * ctx.dp) return true
                g.dragging = true
                g.move(ev)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val g = gesture ?: return true
                gesture = null
                if (g.dragging) g.drop() else g.tap(ev)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (gesture != null) {
                    gesture = null
                    setDrag(null)
                }
                return true
            }
        }
        return true
    }

    /** `_startDrag`: the value follows the pointer from where it was; a tap sets the value under it. */
    private fun dragOf(ev: MotionEvent, shape: CoverShape, startPointer: Double): Gesture {
        val startValue = if (valueUnknown() && request?.mode != mode) startPointer else handleGoal(mode)
        return Gesture(ev.x, ev.y,
            move = { e ->
                pointerValue(e, shape)?.let { p -> setDrag(CoverDrag(CoverLogic.jsRound(CoverShapes.clampPercent(startValue + p - startPointer)).toDouble())) }
            },
            drop = {
                val v = drag?.value
                setDrag(null)
                if (v != null) send(CoverLogic.jsRound(v))
            },
            tap = { e -> pointerValue(e, shape)?.let { p -> send(CoverLogic.jsRound(CoverShapes.clampPercent(p))) } },
        )
    }

    /** `_startSwipe`: an open/close-only cover follows a swipe with resistance, and acts once it passes halfway. */
    private fun swipe(ev: MotionEvent, shape: CoverShape, startPointer: Double): Gesture? {
        val m = mode
        val closing = handleGoal(m) >= 50
        val action = if (closing) "close" else "open"
        val tilt = m == CoverMode.TILT
        val feature = when {
            closing && tilt -> CoverFeatures.CLOSE_TILT
            closing -> CoverFeatures.CLOSE
            tilt -> CoverFeatures.OPEN_TILT
            else -> CoverFeatures.OPEN
        }
        if (!s.supports(feature)) return null
        val direction = if (closing) -1 else 1
        return Gesture(ev.x, ev.y,
            move = { e ->
                pointerValue(e, shape)?.let { p ->
                    val progress = (p - startPointer) * direction
                    val passed = progress > 50
                    if (drag?.swipe?.let { it.passedHalfway != passed } == true) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    val travel = if (passed) 100 - CoverShapes.swipeResistance(100 - progress) else CoverShapes.swipeResistance(progress)
                    setDrag(CoverDrag(if (closing) 100 - travel else travel, CoverSwipe(action, passed)))
                }
            },
            drop = {
                val passed = drag?.swipe?.passedHalfway == true
                setDrag(null)
                if (passed) onCommand?.invoke(CoverCommand(m, action))
            },
            tap = { e ->
                val p = pointerValue(e, shape)
                if (p != null && (p >= 50) != closing) onCommand?.invoke(CoverCommand(m, action))
            },
        )
    }

    // ---- keys

    private var keyCommitPending = false
    private val keyCommit = guardedRunnable("action") { commitKeyValue() }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        pointerFocus = false
        if (!interactive() || !canSetValue()) return super.onKeyDown(keyCode, event)
        val step = if (event.isShiftPressed) 10 else 1
        val horizontal = if (rtl) -1 else 1
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> step
            KeyEvent.KEYCODE_DPAD_DOWN -> -step
            KeyEvent.KEYCODE_DPAD_RIGHT -> step * horizontal
            KeyEvent.KEYCODE_DPAD_LEFT -> -step * horizontal
            KeyEvent.KEYCODE_PAGE_UP -> 10
            KeyEvent.KEYCODE_PAGE_DOWN -> -10
            KeyEvent.KEYCODE_MOVE_HOME -> -100
            KeyEvent.KEYCODE_MOVE_END -> 100
            else -> return super.onKeyDown(keyCode, event)
        }
        val current = drag?.value ?: handleGoal(mode)
        setDrag(CoverDrag(CoverShapes.clampPercent(current + delta)))
        removeCallbacks(keyCommit)
        keyCommitPending = true
        postDelayed(keyCommit, KEY_COMMIT_DELAY_MS)
        return true
    }

    private fun commitKeyValue() {
        if (!keyCommitPending) return
        keyCommitPending = false
        removeCallbacks(keyCommit)
        val v = drag?.value
        setDrag(null)
        if (v != null) send(CoverLogic.jsRound(v))
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) {
            pointerFocus = false
            commitKeyValue()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        removeCallbacks(keyCommit)
        looping = false
        hintLooping = false
        super.onDetachedFromWindow()
    }

    // ---- accessibility

    /** `_valueText`: the value, "Unknown", or the value asked for with where it is now. */
    private fun valueText(v: Int): String {
        val current = CoverLogic.jsRound(drawingGoal(mode))
        fun fmt(x: Int) = "${HaFormat.formatNumber(x)}${HaFormat.blankBeforePercent(HaLocale.current)}%"
        if (valueUnknown() && !valueChanging()) return HaText.ui("state.default.unknown")
        if (drag == null && request?.mode == mode && v != current) {
            return HaText.ui("ui.dialogs.more_info_control.cover.requested_value_text", "value" to fmt(v), "current" to fmt(current))
        }
        return fmt(v)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (slider()) access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (slider()) access.perform(action, arguments)?.let { return it }
        return super.performAccessibilityAction(action, arguments)
    }

    // ---- drawing

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w)
    }

    /** The opening, and its edge a half unit out: fixed in the drawing's 200-unit space, so made once. */
    private val frameRect = RectF(CoverShapes.LEFT.toFloat(), CoverShapes.TOP.toFloat(), CoverShapes.RIGHT.toFloat(), CoverShapes.BOTTOM.toFloat())
    private val openingClip = Path().apply { addRoundRect(frameRect, 12f, 12f, Path.Direction.CW) }
    private val edgePath = Path().apply {
        addRoundRect(RectF(frameRect.left - 0.5f, frameRect.top - 0.5f, frameRect.right + 0.5f, frameRect.bottom + 0.5f), 12.5f, 12.5f, Path.Direction.CW)
    }
    private var painter: CoverPainter? = null
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val st = s ?: return
        val k = drawingSize / CoverShapes.VIEWBOX.toFloat()
        val shape = shape
        val unknown = valueUnknown()
        val changing = valueChanging()
        val cover = coverSprings[mode.ordinal].value
        val handle = handleSprings[mode.ordinal].value
        val withHandle = interactive() && (!unknown || changing)
        val withTarget = changing && (unknown || abs(handle - cover) > 1)
        val input = CoverShapeInput(drawnPosition.value, drawnTiltOpenness(st), wave)
        val p = painter?.also { it.canvas = canvas } ?: CoverPainter(canvas, palette).also { painter = it }

        canvas.save()
        canvas.translate(inset.toFloat(), inset.toFloat())
        canvas.scale(k, k)
        p.rect(0.0, 0.0, CoverShapes.VIEWBOX, CoverShapes.VIEWBOX, palette.frame, rx = 22.0)
        val flip = shape.horizontal && rtl
        if (flip) {
            canvas.save()
            canvas.translate(CoverShapes.VIEWBOX.toFloat(), 0f)
            canvas.scale(-1f, 1f)
        }
        canvas.save()
        canvas.clipPath(openingClip)
        CoverShapes.sky(p)
        // An unknown position is drawn only while a drag previews one, or springs back from it.
        if (!unknown || drawnMotion != "follow") shape.drawCover(p, input)
        shape.drawFront(p, input)
        if (withTarget) {
            shape.targetLine(handle)?.let { line ->
                p.withShadow(1.0, 1.5, palette.handleShadow, { paint -> canvas.drawPath(line, paint) }) {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    strokeCap = Paint.Cap.ROUND
                    color = palette.handle
                }
            }
        }
        canvas.restore()
        // .opening-edge: the frame's color over the opening's edge.
        p.stroke(edgePath, palette.frame, 3.0)
        val hint = movingHintAngle(shape, unknown)
        if (hint != null) drawMovingHint(canvas, p, shape, hint) else hintLooping = false
        if (withHandle) drawHandle(canvas, p, shape, handle)
        if (flip) canvas.restore()
        canvas.restore()

        // `.control:focus-visible:not(.pointer-focus)`: a 3 px ring in the primary color.
        if (isFocused && !pointerFocus) {
            val w = 3f * ctx.dp
            ring.strokeWidth = w
            val r = 28f * ctx.dp
            canvas.drawRoundRect(inset + w / 2, inset + w / 2, width - inset - w / 2, height - inset - w / 2, r, r, ring)
        }
    }

    private fun drawnTiltOpenness(st: EntityState): Double {
        val d = drag
        if (mode == CoverMode.TILT && d != null) return CoverLogic.tiltOpenness(st, d.value)
        return if (CoverLogic.hasTiltControls(st)) CoverLogic.tiltOpenness(st, coverSprings[CoverMode.TILT.ordinal].value) else 0.0
    }

    private fun movingHintAngle(shape: CoverShape, unknown: Boolean): Float? {
        if (mode != CoverMode.POSITION || unknown || !CoverLogic.isMoving(s)) return null
        val opening = when (shape.opens) { CoverOpens.UP -> 0f; CoverOpens.DOWN -> 180f; CoverOpens.LEFT -> -90f }
        return if (CoverLogic.isOpening(s)) opening else opening + 180f
    }

    /**
     * The two chevrons halfway across the open part ([CoverShapes.movingHintValue], from the value asked for, else the
     * cover's), pointing where the cover goes; drifting and fading as HA's `drift` does.
     */
    private fun drawMovingHint(canvas: Canvas, p: CoverPainter, shape: CoverShape, angle: Float) {
        val reduced = !hintLooping && reducedMotion()
        var dy = 0f
        var groupOpacity = 1.0
        if (!reduced) {
            val t = ((SystemClock.uptimeMillis() - hintStartMs) % 1400L) / 1400f
            dy = 4f - 8f * t
            groupOpacity = if (t < 0.5f) t / 0.5 else (1 - t) / 0.5
        }
        val anchor = request?.takeIf { it.mode == mode }?.value ?: coverSprings[mode.ordinal].value
        val (x, y) = shape.handleAt(CoverShapes.movingHintValue(anchor))
        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        canvas.rotate(angle)
        canvas.translate(0f, dy)
        fun chevron(path: Path, opacity: Double) {
            p.withShadow(1.0, 1.5, palette.handleShadow, { paint -> canvas.drawPath(path, paint) }) {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = CoverPainter.withOpacity(palette.handle, opacity * groupOpacity)
            }
        }
        chevron(CHEVRON_BACK, 0.45)
        chevron(CHEVRON_FRONT, 0.8)
        canvas.restore()
        hintLooping = !reduced && isAttachedToWindow
        if (hintLooping) postInvalidateOnAnimation()
    }

    /** The knob on the cover's edge with its two chevrons (`knobHandle`), or for the slats the gauge: a rail and its ball. */
    private fun drawHandle(canvas: Canvas, p: CoverPainter, shape: CoverShape, value: Double) {
        val (cx, cy) = shape.handleAt(value)
        if (!shape.gauge) {
            canvas.save()
            canvas.translate(cx.toFloat(), cy.toFloat())
            canvas.rotate(CoverShapes.knobRotation(shape))
            val r = CoverShapes.KNOB_RADIUS.toFloat()
            p.withShadow(1.0, 2.0, palette.handleShadow, { paint -> canvas.drawCircle(0f, 0f, r, paint) }) {
                style = Paint.Style.FILL
                color = palette.handle
            }
            knobPaint.color = palette.handleIcon
            canvas.drawPath(KNOB_CHEVRON_PATH, knobPaint)
            canvas.restore()
            return
        }
        val railTop = shape.handleAt(100.0)[1]
        val railBottom = shape.handleAt(0.0)[1]
        val x = if (rtl) CoverShapes.VIEWBOX - cx else cx
        p.rect(x - 8, railTop - 8, 16.0, railBottom - railTop + 16, palette.gauge, rx = 8.0)
        p.withShadow(0.5, 1.5, palette.handleShadow, { paint -> canvas.drawCircle(x.toFloat(), cy.toFloat(), 6f, paint) }) {
            style = Paint.Style.FILL
            color = palette.handle
        }
    }

    internal fun valueTextFor(v: Int) = valueText(v)

    private companion object {
        const val DRAG_THRESHOLD_CSS = 6f

        /** `RETURN_SPRING`: a handle or a drawing going back to the cover after a request or a drag. */
        const val RETURN_STIFFNESS = 30.0

        val KNOB_CHEVRON_PATH = Path().apply {
            for (a in CoverShapes.KNOB_CHEVRONS) {
                moveTo(a[0].toFloat(), a[1].toFloat())
                lineTo(a[2].toFloat(), a[3].toFloat())
                lineTo(a[4].toFloat(), a[5].toFloat())
            }
        }
        const val KEY_COMMIT_DELAY_MS = 500L

        /** A chevron of the moving hint, its arms' ends at [y0] and its point 6 units over them. */
        fun chevronAt(y0: Float) = Path().apply {
            moveTo(-6f, y0)
            lineTo(0f, y0 - 6f)
            lineTo(6f, y0)
        }

        val CHEVRON_BACK = chevronAt(6.5f)
        val CHEVRON_FRONT = chevronAt(-0.5f)
    }
}

/**
 * `ha-control-button` as `ha-more-info-cover-buttons` styles it: up to 104 × 64 px, `--ha-border-radius-xl` corners on
 * `--disabled-color` at 20 %, a 22 px icon over its 12 px / 500 label, 4 px apart (`.content`, at 95 %), the label on
 * GeckoView's `normal` line. Disabled, the icon and label take `--disabled-text-color`.
 */
internal class CoverActionButton(private val ctx: VitroCardContext) : FrameLayout(ctx.context) {
    private val icon = MdiIconView(ctx.context)
    private val text = cssText(ctx, 12f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        maxLines = 1
        gravity = Gravity.CENTER
        val fm = paint.fontMetrics
        minHeight = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)[0].toInt()
    }
    private var iconName = ""
    var label: String = ""
        private set

    init {
        background = GradientDrawable().apply {
            cornerRadius = 16f * ctx.dp
            setColor(CardSurface.withAlpha(disabledColor(ctx), 0.2f))
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            alpha = 0.95f
            addView(icon, LinearLayout.LayoutParams(ctx.px(22f), ctx.px(22f)).apply { bottomMargin = ctx.px(4f) })
            addView(text, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        addView(content, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 16f * ctx.dp, ctx.theme.dark)
    }

    /** `flex: 1; max-width: 104px`. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = min(MeasureSpec.getSize(widthMeasureSpec), ctx.px(104f))
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    fun bind(iconName: String, caption: String, label: String, enabled: Boolean) {
        this.label = label
        contentDescription = label
        isEnabled = enabled
        val color = if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
        if (this.iconName != iconName || icon.tintColor != color) {
            this.iconName = iconName
            icon.setIcon(iconName, color)
        }
        if (text.text?.toString() != caption) text.text = caption
        text.setTextColor(color)
    }
}

/** The cover dialog's `ha-icon-button-group` ([HaIconToggleGroup]): position, then tilt. */
internal class CoverModeGroup(ctx: VitroCardContext) : HaIconToggleGroup<CoverMode>(ctx, listOf(
    Triple("mdi:arrow-up-down", HaText.ui("ui.card.cover.position"), CoverMode.POSITION),
    Triple("mdi:angle-acute", HaText.ui("ui.card.cover.tilt_position"), CoverMode.TILT),
))

/**
 * `ha-more-info-favorites` of `ha-more-info-cover-favorite-positions`: 72 × 36 px pill buttons ("25%", 14 px / 500),
 * 16 px apart, wrapped and centred; the one the cover is at in `--state-cover-active-color` (at 20 %). A tap sets the
 * value; a hold is [onHold]'s (HA's edit mode, for an admin).
 */
internal class CoverFavoritesView(private val ctx: VitroCardContext) : ViewGroup(ctx.context) {
    var onApply: ((Double) -> Unit)? = null
    var onHold: (() -> Unit?)? = null
    var values: List<Double> = emptyList()
        private set
    private var mode = CoverMode.POSITION

    fun bind(favorites: List<Double>, current: Double?, disabled: Boolean, mode: CoverMode) {
        this.mode = mode
        if (favorites != values) {
            values = favorites
            removeAllViews()
            favorites.forEach { addView(pill(it)) }
        }
        val active = ctx.theme.activeColor("cover")
        for (i in 0 until childCount) {
            val v = values[i]
            val pill = getChildAt(i) as TextView
            val on = current != null && current == v
            (pill.background as GradientDrawable).setColor(CardSurface.withAlpha(if (on) active else disabledColor(ctx), 0.2f))
            pill.isEnabled = !disabled
            pill.setTextColor(if (disabled) ctx.theme.disabledTextColor else ctx.theme.primaryTextColor)
            pill.contentDescription = HaText.ui(
                if (mode == CoverMode.TILT) "ui.dialogs.more_info_control.cover.favorite_tilt_position.set"
                else "ui.dialogs.more_info_control.cover.favorite_position.set",
                "value" to "${MoreInfoCoverView.jsNumber(v)}%",
            )
        }
    }

    private fun pill(v: Double): TextView = cssText(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        // `${favorite}%`: JavaScript's number, a fraction kept ("33.5%").
        text = "${MoreInfoCoverView.jsNumber(v)}%"
        maxLines = 1
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = 18f * ctx.dp }
        isClickable = true
        isFocusable = true
        applyHaRipple(this, 18f * ctx.dp, ctx.theme.dark)
        setOnGuardedClick { onApply?.invoke(v) }
        setOnGuardedLongClick {
            // No hold for anyone else: a long press is a tap, as HA's action handler without a hold.
            if (onHold?.invoke() == null) onApply?.invoke(v)
            true
        }
    }

    private val itemW get() = ctx.px(72f)
    private val itemH get() = ctx.px(36f)
    private val gap get() = ctx.px(16f)

    /** The rows: as many 72 px items as fit with 16 px gaps. */
    private fun perRow(width: Int): Int = maxOf(1, (min(width, ctx.px(384f)) + gap) / (itemW + gap))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(itemW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(itemH, MeasureSpec.EXACTLY))
        }
        val rows = if (childCount == 0) 0 else (childCount + perRow(width) - 1) / perRow(width)
        setMeasuredDimension(width, if (rows == 0) 0 else rows * itemH + (rows - 1) * gap)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val n = perRow(width)
        var i = 0
        var y = 0
        while (i < childCount) {
            val count = min(n, childCount - i)
            val rowW = count * itemW + (count - 1) * gap
            var x = (width - rowW) / 2
            for (k in 0 until count) {
                getChildAt(i + k).layout(x, y, x + itemW, y + itemH)
                x += itemW + gap
            }
            i += count
            y += itemH + gap
        }
    }
}
