/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.BubbleSlider
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A Bubble slider button's block (3.4.3, components/slider): the card's own parts over a [Track] that fills with the
 * entity's value, and the finger that moves it.
 *
 * A press becomes a slide after 200 ms, or at once when it moves sideways (`detectImmediateDrag`); one that moves up or
 * down is the page's scroll, and a short one stays the card's tap. With `tap_to_slide` a press slides at once, and is let
 * go when it turns out to be a scroll (`detectScrollIntent`). The value is sent when the finger lifts, and every 200 ms on
 * the way with `slider_live_update`.
 */
@SuppressLint("ViewConstructor")
internal class BubbleSliderFrame(
    private val ctx: VitroCardContext, private val raw: JSONObject, private val slider: BubbleSlider, private val palette: BubbleColors,
    /** The card's corners, px, which the fill has too. */
    private val radius: Float, private val entity: String,
    /** What TalkBack calls it: the card's name. */
    private val label: () -> CharSequence?,
    role: Role = Role.CARD,
    private val look: BubbleLook = BubbleLook.NONE,
    private val host: String? = null,
    private val inPopUp: Boolean = false,
) : FrameLayout(ctx.context), DragControl {
    enum class Role { CARD, VOLUME, INLINE, OVERLAY }
    private val steady = role != Role.CARD
    private val overlay = role == Role.OVERLAY
    private val inlineSub = role == Role.INLINE || overlay
    val withInfo = role == Role.INLINE && slider.color == null && raw.optBoolean("show_button_info")
    /** Hide inline information during a hold-to-slide drag and refit it after any slide. */
    var onInfoFocus: ((Boolean) -> Unit)? = null
    internal val track = Track()
    /** The number a finger slides to, `.bubble-range-value`: over the card's end while it slides. */
    internal val number = BubbleSliderNumber(ctx, if (steady) 12f else 14f, if (role == Role.INLINE) 12f else 20f) {
        val rtl = pageRtl(this)
        when (if (withInfo) "inline-end" else raw.text("slider_value_position")) {
            "center" -> BubbleSliderNumber.Side.CENTER
            "left" -> BubbleSliderNumber.Side.LEFT
            "right" -> BubbleSliderNumber.Side.RIGHT
            "inline-start" -> if (rtl) BubbleSliderNumber.Side.RIGHT else BubbleSliderNumber.Side.LEFT
            else -> if (rtl) BubbleSliderNumber.Side.LEFT else BubbleSliderNumber.Side.RIGHT
        }
    }
    /** A color slider's cursor, over the card's own parts (`z-index: 1`). */
    private val cursor = object : View(ctx.context) {
        init { VitroAccess.notAControl(this) }
        override fun onDraw(canvas: Canvas) = track.drawCursor(canvas, width.toFloat(), height.toFloat())
    }
    /** The card's own parts, which make way for the number. */
    private var content: View? = null

    init {
        // The inline container stops touchstart before the pop-up can begin a slide-to-close.
        if (inlineSub) SliderAccess.lockSheet(this)
        addView(track, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (steady) {
            addView(number.apply { alpha = 0.8f }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            number.shown = slider.color == null && (withInfo || raw.text("slider_value_position") != "hidden")
            if (slider.color != null) addView(cursor, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /** The card's own parts, over the track. */
    fun setContent(view: View, params: LayoutParams) {
        content = view
        addView(view, params)
        if (slider.color != null) addView(cursor, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(number, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    // ---- the state

    private var state: EntityState? = null
    private var on = false
    private var shown = false
    private var dimmed = false
    private var applied: EntityState? = null
    private val reconcile = guardedRunnable("slide") {
        if (!dragging && !track.editing && state !== applied) sync()
    }

    private fun available(s: EntityState?) = available(ctx, s, host)

    private fun editable() = isEnabled && !slider.readOnly && !ctx.scope.lookOnly && available(ctx.store[entity])

    /** The percentage on screen or the one it's moving to, as the entity counts it. */
    internal var percentage = 0.0
        private set

    fun render(s: EntityState?, behind: Int? = null, lightHost: Boolean = false) {
        val wasOn = on
        state = s
        on = s != null && palette.isStateOn(s)
        val base = if (inlineSub) palette.subSliderFill(s, raw, behind, lightHost) else palette.sliderFill(s, raw)
        val fillLook = if (slider.color != null) base else {
            // `.slider-use-*-color` sets `background-color: ... !important` while on; `.is-light .bubble-range-fill` is
            // two classes (color and opacity), which a pop-up's confined `:not(...)` selector (tools/style-processor.js:174)
            // beats by order without `!important`. On a color slider `.is-color-slider .bubble-range-fill` beats any 1-class rule.
            val isLight = s?.domain == "light" && !raw.optBoolean("use_accent_color", false)
            val lightClass = if (inlineSub) lightHost else isLight
            val color = look.background(BubbleStyles.RANGE_FILL, inline = on || (lightClass && !inPopUp)) ?: base.first
            // `.bubble-sub-button-slider .bubble-range-fill.slider-use-light-color` has 3 classes (`sub-button/styles.css:550`),
            // beating a pop-up's 2-class confined `.bubble-range-fill:not(...)` rule for opacity while on.
            val opacity = look.number(BubbleStyles.RANGE_FILL, "opacity", inline = (inlineSub && on && isLight) || (!inPopUp && (lightClass || (on && isLight)))) ?: base.second
            color to opacity
        }
        track.tint(fillLook)
        val enabled = available(s)
        val unavailable = s?.state == "unavailable" || (host != null && ctx.store[host]?.state == "unavailable")
        if (overlay && unavailable != dimmed) {
            // A separate window doesn't inherit Bubble's .is-unavailable opacity.
            // Dim only when a state exists and is unavailable (or the host is); a missing/empty entity stays full opacity.
            dimmed = unavailable
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
            alpha = if (unavailable) .5f else 1f
        }
        isEnabled = enabled
        track.isEnabled = isEnabled
        if (!isEnabled) deactivate()
        // A key's edit goes on over a new value, but doesn't turn on what has just been turned off.
        if (track.editing) if (!isEnabled || wasOn && !on) track.stopEditing() else return
        // A slide leaves it where the finger did until Home Assistant answers (`_sliderSyncedState`).
        if (!dragging && (!shown || s !== applied || slider.temperatureUnit != appliedUnit)) sync()
    }

    private var appliedUnit: String? = null

    private fun sync() {
        applied = state
        appliedUnit = slider.temperatureUnit
        numberAtRest()
        moveTo(slider.percentage(state, on), animate = shown, roundFill = shown)
        shown = true
    }

    private var motion: ValueAnimator? = null
    private fun moveTo(to: Double, animate: Boolean, roundFill: Boolean = false) {
        motion?.cancel()
        percentage = to
        val from = track.at
        // updateSlider rounds only the paint. Keys and accessibility still count exact entity steps.
        val target = slider.visual(if (roundFill) to.roundToInt().toDouble() else to).toFloat()
        if (!animate || !isAttachedToWindow || HaMotion.settling || from == target) { track.at = target; return }
        // `.bubble-range-fill { transition: all .5s ease-in-out }`
        motion = ValueAnimator.ofFloat(from, target).apply {
            duration = 500
            interpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)
            addUpdateListener { track.at = it.animatedValue as Float }
            start()
        }
    }

    // ---- the finger

    private enum class Fill { LEFT, RIGHT, TOP, BOTTOM }
    /** `getFillOrientation`: from the start of the page unless the card says. */
    private val fill: Fill = when (raw.text("slider_fill_orientation")) {
        "left" -> Fill.LEFT
        "right" -> Fill.RIGHT
        "top" -> Fill.TOP
        "bottom" -> Fill.BOTTOM
        else -> if (pageRtl()) Fill.RIGHT else Fill.LEFT
    }
    private val vertical = fill == Fill.TOP || fill == Fill.BOTTOM
    private val taps = raw.optBoolean("tap_to_slide", false)
    private val relative = raw.optBoolean("relative_slide", false)
    private val live = raw.optBoolean("slider_live_update", false)

    internal var dragging = false
        private set
    private var pressed = false
    /** The finger whose touch it is, by its pointer id. */
    private var finger = 0
    /** A press with `tap_to_slide` moved far enough along the slider to be a slide, not the page's scroll (`hasPrimaryAxisIntent`). */
    private var meant = false
    /** The press moved too far for a tap (`movementThreshold`): what's under it lets go of it, slide or not. */
    private var moved = false
    private var lastSentStep = Double.NaN
    private var held = false
    private var downX = 0f
    private var downY = 0f
    private var startAt = 0f
    private val hold = guardedRunnable("slide") { if (pressed && !dragging) start(downX, downY) }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = inlineSub || follow(ev) || super.onInterceptTouchEvent(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = follow(event) || pressed || moved || inlineSub || super.onTouchEvent(event)

    override fun fingerAt(x: Float, y: Float) = DragControl.Finger.SLIDES.takeIf { taps && isEnabled && !slider.readOnly && !holdsAt(x, y) }

    /** Bubble sets `.is-dragging` on `pointerdown` with `tap_to_slide` (blocking `slide-to-close.js:229-233`), except on the icon or sub-buttons. */
    internal fun locksSheetAt(x: Float, y: Float): Boolean = taps && editable() && !holdsAt(x, y)

    // The parent inverse-transforms events while sliderAppear scales us. Bubble uses the original rectangle.
    private fun touchX(e: MotionEvent, i: Int) = pivotX + (e.getX(i) - pivotX) * scaleX
    private fun touchY(e: MotionEvent, i: Int) = pivotY + (e.getY(i) - pivotY) * scaleY

    /** True once the touch is the slider's. */
    private fun follow(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancel()
                finger = ev.getPointerId(0)
                held = holdsAt(ev.x, ev.y)
                moved = false
                // Over the screensaver nothing slides: a tap is the card's or its button's ([fingerAt]).
                pressed = editable() && !fromEdge(ev) && !held
                downX = touchX(ev, 0); downY = touchY(ev, 0)
                if (pressed) {
                    // Reserve the first MOVE too. Give it back on perpendicular intent.
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (taps) start(downX, downY) else postDelayed(hold, HOLD_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = ev.findPointerIndex(finger)
                if (i >= 0) move(touchX(ev, i), touchY(ev, i))
            }
            // Another finger stays: it's nobody's.
            MotionEvent.ACTION_POINTER_UP -> if (ev.getPointerId(ev.actionIndex) == finger && release(touchX(ev, ev.actionIndex), touchY(ev, ev.actionIndex))) moved = true
            MotionEvent.ACTION_UP -> return if (ev.getPointerId(0) == finger) release(touchX(ev, 0), touchY(ev, 0)) else moved
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return dragging || moved
    }

    private fun move(x: Float, y: Float) {
        val along = abs(if (vertical) y - downY else x - downX) / ctx.dp
        val across = abs(if (vertical) x - downX else y - downY) / ctx.dp
        if (dragging) {
            if (along >= INTENT) meant = true
            if (!meant && across > SCROLL) { moved = true; cancel() } else slideTo(x, y)
            return
        }
        if (!held && maxOf(along, across) > TAP) moved = true
        if (!pressed) return
        if (along >= 2 && across <= INTENT || along > IMMEDIATE && along >= across) start(x, y)
        else if (across > SCROLL && across > along + INTENT) cancel()
    }

    /** The finger lifts at ([x], [y]). True when it was sliding. */
    private fun release(x: Float, y: Float): Boolean {
        val was = dragging
        if (was) {
            slideTo(x, y, last = true)
            end()
            // A transient slider can disappear before the trailing throttle fires.
            // Commit its last step on release so closing the window never sends.
            deliver(percentage, immediate = overlay)
            lastSentStep = Double.NaN
            if (state !== applied) postDelayed(reconcile, 100)
        }
        cancel()
        return was
    }

    /** HA's sidebar opens from the first 30 px of the page's edge (`isSidebarSwipeStart`). */
    private fun fromEdge(ev: MotionEvent): Boolean {
        val w = rootView?.width ?: return false
        return if (pageRtl(this)) ev.rawX >= w - EDGE * ctx.dp else ev.rawX <= EDGE * ctx.dp
    }

    /** A part of the card with a hold of its own keeps its press; with `tap_to_slide`, the icon and the sub-buttons keep theirs. */
    internal var holdsAt: (Float, Float) -> Boolean = { _, _ -> false }

    /** `syncSliderValuePosition`: none on a color's gradient. */
    private val showsNumber = (steady || !taps) && slider.color == null && (withInfo || raw.text("slider_value_position") != "hidden")

    private fun start(x: Float, y: Float) {
        removeCallbacks(hold)
        motion?.cancel()
        dragging = true
        lastSentStep = Double.NaN
        // One that a hold or a move started is a slide whatever comes next.
        meant = !taps
        removeCallbacks(reconcile)
        downX = x; downY = y
        // calculateInitialPercentage reads HA even when the fill is still animating.
        if (relative) {
            val current = ctx.store[entity]
            val at = slider.visual(slider.percentage(current, current != null && palette.isStateOn(current)))
            startAt = (at / 100 * if (vertical) height else width).toFloat()
        }
        if (inlineSub) number.alpha = 1f
        if (taps) return
        onInfoFocus?.invoke(true)
        val s = state
        if (s != null && s.domain == "climate" && !on) show(0.0) else slideTo(x, y)
        number.shown = showsNumber
        content?.animate()?.alpha(0f)?.setDuration(FADE_MS)?.start()
        // `sliderAppear`
        scaleX = 0.96f; scaleY = 0.96f; alpha = 0.8f
        animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).start()
        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun slideTo(x: Float, y: Float, last: Boolean = false) {
        val size = (if (vertical) height else width).toFloat().coerceAtLeast(1f)
        val from = if (vertical) downY else downX
        val at = if (vertical) y else x
        val towardsStart = fill == Fill.RIGHT || fill == Fill.BOTTOM
        val along = when {
            relative -> startAt + if (towardsStart) from - at else at - from
            towardsStart -> size - at
            else -> at
        }
        show(slider.kept(slider.visual((along / size * 100).toDouble())))
        if (live && !last && meant) deliver(percentage)
    }

    private fun show(p: Double) {
        motion?.cancel()
        percentage = p
        track.at = slider.visual(p).toFloat()
        if ((dragging || steady) && showsNumber) number.text = state?.let { numberText(it, p) }.orEmpty()
    }

    private fun numberText(s: EntityState, p: Double): String {
        return numberText(slider.shown(s, p, on) ?: return "0%") // Bubble asks for a word HA doesn't have (`state.default.off`), and falls back to this
    }

    private var language = ""
    private lateinit var format: NumberFormat

    private fun numberText(shown: Pair<BigDecimal, String>): String {
        val (value, unit) = shown
        val locale = HaLocale.current.language
        if (language != locale || !::format.isInitialized) {
            language = locale
            format = NumberFormat.getNumberInstance(Locale.forLanguageTag(locale)).apply { isGroupingUsed = false }
        }
        val precision = value.scale().coerceAtLeast(0)
        format.minimumFractionDigits = precision
        format.maximumFractionDigits = precision
        val n = format.format(value)
        return if (unit.isEmpty()) n else "$n $unit"
    }

    /** A number that always shows says what the entity has (`formatDisplayValueFromEntity`), past the slider's ends too. */
    private fun numberAtRest() {
        if (!steady) return
        val s = state
        number.text = when {
            !inlineSub -> s?.let { numberText(slider.volume(it)) }.orEmpty()
            s == null -> dev.glassworks.engine.vitro.data.HaText.ui("state.default.unavailable")
            else -> slider.actual(s, on)?.let(::numberText) ?: "0%"
        }
    }

    /** What the last slide asked for isn't coming: back to what the entity has, unless a finger or a key is moving it on. */
    fun giveUp() {
        if (dragging || track.editing) return
        numberAtRest()
        moveTo(slider.percentage(state, on), animate = true)
    }

    private fun end() {
        dragging = false
        if (inlineSub) number.alpha = 0.8f
        onInfoFocus?.invoke(false)
        if (!steady) number.shown = false
        content?.animate()?.alpha(1f)?.setDuration(FADE_MS)?.start()
    }

    /** The press is over or someone else's: back to what the entity has, nothing sent. */
    fun cancel() {
        removeCallbacks(hold)
        if (pressed) parent?.requestDisallowInterceptTouchEvent(false)
        pressed = false
        if (!dragging) return
        end()
        lastSentStep = Double.NaN
        if (uncommitted) discard()
        applied = state
        numberAtRest()
        moveTo(slider.percentage(state, on), animate = true)
    }

    /** Gone or detached: cancel the gesture, but finish a release before the view loses its callbacks. */
    fun deactivate() {
        cancel()
        removeCallbacks(later)
        if (!editable()) discard() else waitingState?.let { sendNow(it, waiting) }
        track.stopEditing()
        removeCallbacks(reconcile)
        removeCallbacks(unanswered)
    }

    override fun onDetachedFromWindow() {
        deactivate()
        motion?.cancel()
        track.at = slider.visual(percentage).toFloat()
        content?.run { animate().cancel(); alpha = 1f }
        dimmed = false
        animate().cancel(); scaleX = 1f; scaleY = 1f; alpha = 1f
        super.onDetachedFromWindow()
    }

    // ---- sending: `throttle(updateEntity, 200)`, whose last value always goes out

    private val owner = Any()
    private val pending get() = ctx.session.pendingBubbleSliders
    private var sentAt = -THROTTLE_MS
    private var uncommitted = false
    private var waiting = 0.0
    private var waitingState: EntityState? = null
    private val later = guardedRunnable("slide") { waitingState?.let { sendNow(it, waiting) } }

    private fun discard() {
        val latest = pending[entity]
        if (latest === owner || latest === wake?.token) pending.remove(entity)
        removeCallbacks(later)
        waitingState = null
        wake = null
    }

    private fun deliver(p: Double, immediate: Boolean = false) {
        val s = ctx.store[entity]
        if (s == null || !editable()) {
            discard()
            return giveUp()
        }
        uncommitted = dragging
        removeCallbacks(later)
        val now = SystemClock.uptimeMillis()
        val since = now - sentAt
        val asked = wake
        if (asked != null && pending[entity] === asked.token && now - asked.at < WAKE_MS && !palette.isStateOn(s)) {
            // Changing the desired temperature while turning on doesn't need another service call.
            asked.target = slider.calls(s, p, on = true).last()
            asked.at = now
            return awaitNews()
        }
        // A newer edit supersedes both a trailing write and a deferred temperature on another control.
        pending[entity] = owner
        wake = null
        if (immediate || since >= THROTTLE_MS) sendNow(s, p)
        else {
            // An earlier refusal must not move the fill back while this release waits.
            revision++
            waitingState = s
            waiting = p
            postDelayed(later, THROTTLE_MS - since)
        }
    }

    private fun sendNow(chosen: EntityState, p: Double) {
        waitingState = null
        if (pending[entity] !== owner) return
        val s = ctx.store[entity]
        if (s == null || !editable()) {
            discard()
            return giveUp()
        }
        // A throttle delay or turn_on can span a mode change. Keep the range used for the gesture.
        val climate = s.domain == "climate"
        val numeric = s.domain == "number" || s.domain == "input_number"
        val source = if (climate || numeric) chosen else s
        if (overlay && live) {
            val step = slider.adjusted(source, p)
            if (lastSentStep == step) {
                pending.remove(entity)
                return
            }
            if (dragging) lastSentStep = step
        }
        val calls = slider.calls(source, p, palette.isStateOn(s))
        if ((climate && !slider.acceptsTemperature(s, calls.last())) ||
            (numeric && !slider.acceptsNumber(chosen, s, calls.last()))) {
            discard()
            return giveUp()
        }
        sentAt = SystemClock.uptimeMillis()
        if (calls.size < 2) {
            pending.remove(entity)
            return calls.forEach { send(it) }
        }
        val asked = Wake(calls.last(), sentAt)
        wake = asked
        pending[entity] = asked.token
        asked.turnOn(this, calls.first())
    }

    /** The power reply belongs to the session. Its originating view may already be gone. */
    private class Wake(var target: BubbleSlider.Call, var at: Long) {
        val token = Any()

        fun turnOn(frame: BubbleSliderFrame, power: BubbleSlider.Call) {
            val ctx = frame.ctx
            val entity = frame.entity
            val host = frame.host
            val slider = frame.slider
            val pending = frame.pending
            frame.send(power) { ok, view ->
                if (pending[entity] !== token) return@send
                pending.remove(entity)
                view?.wake = null
                val current = ctx.store[entity]
                if (!ok || current == null || !available(ctx, current, host) ||
                    SystemClock.uptimeMillis() - at >= WAKE_MS || !slider.acceptsTemperature(current, target)) {
                    view?.giveUp()
                } else if (view != null && view.isAttachedToWindow) {
                    view.send(target)
                } else {
                    ctx.callServiceThen(target.domain, target.service, target.data.put("entity_id", entity), null) {}
                }
            }
        }
    }

    private var wake: Wake? = null
    private var revision = 0
    private val unanswered = guardedRunnable("slide") { giveUp() }
    private fun awaitNews() {
        removeCallbacks(unanswered)
        postDelayed(unanswered, ANSWER_MS)
    }

    /** Only the latest edit can restore the entity reading on refusal or timeout. */
    private fun send(call: BubbleSlider.Call, then: ((Boolean, BubbleSliderFrame?) -> Unit)? = null) {
        val turn = ++revision
        val source = WeakReference(this)
        awaitNews()
        ctx.callServiceThen(call.domain, call.service, call.data.put("entity_id", entity), null) { ok ->
            val view = source.get()
            if (then != null) then(ok, view)
            else if (!ok && view != null && turn == view.revision) view.giveUp()
        }
    }

    // ---- drawing, and what TalkBack and keys reach

    internal inner class Track : View(ctx.context) {
        /** Where the fill ends or the cursor stands, percent along its direction. */
        var at = 0f
            set(v) { if (field != v) { field = v; invalidate(); cursor.invalidate() } }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fillRadius = look.number(BubbleStyles.RANGE_FILL, "border-radius")?.times(ctx.dp) ?: 0f
        private var shaderFor: String? = null
        private val fillPath = Path()
        private val cardPath = Path()
        private val shiftedPath = Path()
        private var fillPathW = -1f
        private var fillPathH = -1f
        private var fillPathV = -1f
        private var fillPathDir: Fill? = null

        internal val paintedColor: Int get() = paint.color

        fun tint(fill: Pair<Int, Float>) {
            val (color, opacity) = fill
            val c = Color.argb((opacity * Color.alpha(color)).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))
            if (slider.color == null && paint.color != c) { paint.color = c; invalidate() } else if (slider.color != null) { invalidate(); cursor.invalidate() }
        }

        override fun onDraw(canvas: Canvas) {
            if (slider.color != null) return drawColors(canvas, slider.color)
            val w = width.toFloat(); val h = height.toFloat(); val v = at / 100
            if (v <= 0f) return
            if (fillRadius > 0f) {
                val dir = fill
                if (w != fillPathW || h != fillPathH || v != fillPathV || dir != fillPathDir) {
                    fillPathW = w; fillPathH = h; fillPathV = v; fillPathDir = dir
                    cardPath.rewind()
                    cardPath.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)
                    shiftedPath.rewind()
                    when (dir) {
                        Fill.LEFT -> shiftedPath.addRoundRect(snap(w * v) - w, 0f, snap(w * v), h, fillRadius, fillRadius, Path.Direction.CW)
                        Fill.RIGHT -> shiftedPath.addRoundRect(snap(w - w * v), 0f, snap(w - w * v) + w, h, fillRadius, fillRadius, Path.Direction.CW)
                        Fill.TOP -> shiftedPath.addRoundRect(0f, snap(h * v) - h, w, snap(h * v), fillRadius, fillRadius, Path.Direction.CW)
                        Fill.BOTTOM -> shiftedPath.addRoundRect(0f, snap(h - h * v), w, snap(h - h * v) + h, fillRadius, fillRadius, Path.Direction.CW)
                    }
                    fillPath.rewind()
                    fillPath.op(cardPath, shiftedPath, Path.Op.INTERSECT)
                }
                canvas.drawPath(fillPath, paint)
                return
            }
            // Cut to the card's round ends itself: an outline clips it only on the screen's own surface.
            canvas.save()
            when (fill) {
                Fill.LEFT -> canvas.clipRect(0f, 0f, snap(w * v), h)
                Fill.RIGHT -> canvas.clipRect(snap(w - w * v), 0f, w, h)
                Fill.TOP -> canvas.clipRect(0f, 0f, w, snap(h * v))
                Fill.BOTTOM -> canvas.clipRect(0f, snap(h - h * v), w, h)
            }
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
            canvas.restore()
        }

        private fun hs(): Pair<Double, Double> = slider.hs(state)

        /** `updateColorTrackBackground`, and the cursor (`.bubble-color-cursor`) with the color under it. */
        private fun drawColors(canvas: Canvas, kind: String) {
            val (hue, sat) = hs()
            val strong = if (sat < 10) 100.0 else sat
            val stops = when (kind) {
                "hue" -> IntArray(7) { hsl(it * 60.0, strong) } to null
                "saturation" -> intArrayOf(hsl(hue, 0.0), hsl(hue, 100.0)) to null
                else -> WHITES to floatArrayOf(0f, 0.35f, 0.65f, 1f)
            }
            val w = width.toFloat(); val h = height.toFloat()
            val key = "$kind $hue $strong $w $h"
            if (shaderFor != key) {
                shaderFor = key
                val (x0, y0, x1, y1) = when (fill) {
                    Fill.LEFT -> listOf(0f, 0f, w, 0f)
                    Fill.RIGHT -> listOf(w, 0f, 0f, 0f)
                    Fill.TOP -> listOf(0f, 0f, 0f, h)
                    Fill.BOTTOM -> listOf(0f, h, 0f, 0f)
                }
                paint.color = -1
                paint.shader = LinearGradient(x0, y0, x1, y1, stops.first, stops.second, Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)
        }

        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)

        /** 8 px by 90% of the card, round, with a 2 px line of the color inside (4 px and longer while it slides). */
        fun drawCursor(canvas: Canvas, w: Float, h: Float) {
            val (hue, sat) = hs()
            val p = percentage / 100
            val under = when (slider.color) {
                "hue" -> hsl(p * 360, if (sat < 10) 100.0 else sat)
                "saturation" -> hsl(hue, p * 100)
                else -> WHITES[if (p < 0.35) 0 else if (p < 0.65) 2 else 3]
            }
            val v = at / 100
            val x = if (vertical) w / 2 else if (fill == Fill.RIGHT) w - w * v else w * v
            val y = if (!vertical) h / 2 else if (fill == Fill.BOTTOM) h - h * v else h * v
            val long = 0.9f * (if (vertical) w else h); val thick = 8f * ctx.dp
            val halfX = (if (vertical) long else thick) / 2; val halfY = (if (vertical) thick else long) / 2
            pen.color = -1
            // `0 2px 6px`: a CSS blur is twice the deviation. Android's radius r gives a deviation of 0.57735r + 0.5.
            pen.setShadowLayer(((3f * ctx.dp - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, 2f * ctx.dp, 0x59000000)
            canvas.drawRoundRect(snap(x - halfX), snap(y - halfY), snap(x + halfX), snap(y + halfY), thick / 2, thick / 2, pen)
            pen.clearShadowLayer()
            pen.color = Color.argb(((if (dragging) 0.9f else 0.7f) * 255).roundToInt(), Color.red(under), Color.green(under), Color.blue(under))
            val inset = long * (if (vertical) 0.05f else if (dragging) 0.12f else 0.18f)
            val line = (if (dragging && !vertical) 4f else 2f) * ctx.dp / 2
            if (vertical) canvas.drawRoundRect(snap(x - halfX + inset), snap(y - line), snap(x + halfX - inset), snap(y + line), 2f * ctx.dp, 2f * ctx.dp, pen)
            else canvas.drawRoundRect(snap(x - line), snap(y - halfY + inset), snap(x + line), snap(y + halfY - inset), 2f * ctx.dp, 2f * ctx.dp, pen)
        }

        /** GeckoView's edge: the nearest device px, half up. */
        private fun snap(px: Float): Float = floor(px + 0.5f)

        /** CSS `hsl(hue sat% 50%)`. */
        private fun hsl(hue: Double, sat: Double): Int {
            val s = (sat / 100).coerceIn(0.0, 1.0); val value = 0.5 + s * 0.5
            return Color.HSVToColor(floatArrayOf((((hue % 360) + 360) % 360).toFloat(), (2 * (1 - 0.5 / value)).toFloat(), value.toFloat()))
        }

        private val access = AdjustableAccess(
            // In steps of the entity, not percent: a key moves one, whatever part of a percent it is. A light's lowest is 1%, or less when it's off.
            min = { minOf(ceil(steps(slider.kept(0.0)) - 0.001).toInt(), now()) }, max = { slider.keySteps(state) }, step = { 1 },
            mirrored = { fill == Fill.RIGHT },
            value = ::now,
            preview = { v -> show(percent(v)); VitroAccess.valueChanged(this) },
            commit = { v -> deliver(percent(v), immediate = true) },
            restore = { numberAtRest(); moveTo(slider.percentage(state, on), animate = false) },
            valueText = { v -> state?.let { numberText(it, percent(v)) }.orEmpty() },
        )
        private fun steps(p: Double): Double = p / 100 * slider.keySteps(state)
        private fun now(): Int = steps(percentage).roundToInt()
        private fun percent(step: Int): Double = slider.kept(100.0 * step / slider.keySteps(state))

        /** A key that moved it is still down. */
        val editing: Boolean get() = access.editing
        fun stopEditing() = access.cancel()

        init { SliderAccess.install(this) }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (editable()) {
                info.contentDescription = label()
                access.onInitialize(info)
            } else {
                val reading = if (available(state)) state?.let { slider.actual(it, on)?.let(::numberText) }
                    else dev.glassworks.engine.vitro.data.HaText.ui("state.default.unavailable")
                info.contentDescription = listOfNotNull(label(), reading).joinToString(", ")
            }
        }
        override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
            (if (editable()) access.perform(action, arguments) else null) ?: super.performAccessibilityAction(action, arguments)
        override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = editable() && access.keyDown(keyCode) || super.onKeyDown(keyCode, event)
        override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = editable() && access.keyUp(event) || super.onKeyUp(keyCode, event)
        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            if (!gainFocus) access.cancel()
        }
    }

    internal companion object {
        /** How long the slider stays where the finger left it without a word from Home Assistant. */
        const val ANSWER_MS = 5_000L

        /** A slow thermostat may still be powering up after the display has reset. */
        private const val WAKE_MS = 30_000L

        private fun available(ctx: VitroCardContext, s: EntityState?, host: String?) =
            s != null && s.state != "unavailable" && (host == null || ctx.store[host]?.state != "unavailable")

        private const val HOLD_MS = 200L
        private const val THROTTLE_MS = 200L
        private const val FADE_MS = 300L
        private const val TAP = 5f
        private const val INTENT = 4f
        private const val IMMEDIATE = 6f
        private const val SCROLL = 10f
        private const val EDGE = 30f
        private val WHITES = intArrayOf(0xFFD2E7FF.toInt(), 0xFFF3F7FF.toInt(), 0xFFFFF1E0.toInt(), 0xFFFFB56B.toInt())
    }
}
