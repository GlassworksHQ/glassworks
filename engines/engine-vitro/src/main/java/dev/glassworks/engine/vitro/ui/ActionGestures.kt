/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.glassworks.engine.vitro.GuardedHandler
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.actionOf
import kotlin.math.hypot

/**
 * HA's action handler, for every view Vitro binds a card's `hold_action` or `double_tap_action` to: the frontend's
 * `action-handler-directive.ts` (frontend 20261125.1, the harness's pin), which every HA card, row, badge and chip
 * binds its tap, hold and double tap to. One handler for all of them, so the timing is HA's everywhere:
 *
 * - **Tap.** The view's own click ([View.setOnClickListener]) stays the tap, so TalkBack and a keyboard still reach
 *   it. Without a double tap, a touch's tap runs on release, at once, as before.
 * - **Double tap.** With one, a tap waits [DOUBLE_TAP_MS] (HA's `DOUBLE_CLICK_TIME`) for a second tap on the same
 *   view. A second tap in the window runs the double tap and no tap; otherwise the tap runs when the window ends.
 *   The window is shared by every view, as HA's one `<action-handler>` element is: a tap on another view opens its
 *   own window, and the first view's tap still runs when its window ends.
 * - **Hold.** With one, a press that stays down [HOLD_MS] (HA's `holdTime`) is held: it runs the hold on release,
 *   never a tap or a double tap. Vitro's long-press haptic marks the moment it's held, where HA draws its hold
 *   circle. A double-tap window already open goes on by itself: its tap runs when it ends.
 * - **Cancel.** A finger that moves past HA's touch slop ([TOUCH_SLOP_PX] CSS px), a second finger, or a touch the
 *   view loses (a scroll takes it: `ACTION_CANCEL`) runs nothing, held or not.
 *
 * The press itself is the view's: its pressed state and ripple, and any [observe]r (a press animation) see every
 * event. A release the handler takes over (a hold, a cancelled touch, a tap that waits for a double tap) is ended
 * as a cancel for the view, so its click doesn't also run, and a quick tap still flashes the ripple as a click does.
 *
 * A view with a tap alone gets one where HA's card can take a hold and has none ([bindHoldAction] with `none`): a long
 * press runs its tap on release, and one that moved runs nothing. Any other view keeps Android's click.
 */
internal class ActionGestures private constructor(private val view: View) : View.OnTouchListener {
    /**
     * Whose action handler this one follows: HA's (every HA card, and the custom cards that bind HA's, Mushroom
     * among them), or Bubble Card's own ([Style.BUBBLE]).
     */
    enum class Style(val doubleTapMs: Long, val tapSlopPx: Float, val holdSlopPx: Float) {
        /** HA's `action-handler`: [DOUBLE_TAP_MS], and one touch slop that cancels a tap and a hold alike. */
        HA(DOUBLE_TAP_MS, TOUCH_SLOP_PX, TOUCH_SLOP_PX),

        /**
         * Bubble Card 3.4.3's `tap-actions.js`: a 200 ms double tap (`doubleTapTimeout`) timed from the view's last
         * release, a tap cancelled past 5 px (`movementThreshold`) and a hold past 15 px (`holdReleaseDeadZone`).
         */
        BUBBLE(200L, 5f, 15f),

        /**
         * One of its buttons that opens a menu: the same for a hold and a double tap. The menu itself opens from the browser's
         * click (components/dropdown/create.js), so from a tap within Android's own touch slop too.
         */
        BUBBLE_MENU(200L, 5f, 15f),
    }

    /** The hold, or null without one; [ActionGestures.bindHold] sets it. */
    private var hold: (() -> Unit)? = null

    /** The double tap, or null without one; [ActionGestures.bindDoubleTap] sets it. */
    private var doubleTap: (() -> Unit)? = null

    private var style = Style.HA

    /** Other touch listeners of the view (a press animation), by name, told about each event first. Their result is ignored. */
    private val observers = LinkedHashMap<String, View.OnTouchListener>()

    /** What the last completed touch release on this view did, for pop-up `close_on_click` coordination. */
    enum class Outcome { NONE, HOLD, DOUBLE_TAP, WAITING_DOUBLE_TAP }

    internal var lastOutcome: Outcome = Outcome.NONE
        private set
    internal var lastOutcomeTime: Long = -1L
        private set
    internal val doubleTapDelayMs: Long get() = style.doubleTapMs

    /** A touch is down on the view: the view's own long click ([View.performLongClick]) isn't the hold then. */
    var touching = false
        private set

    /** True while a single finger tap's delayed click is firing (so double-tap-only views can distinguish TalkBack/D-pad activate). */
    var fromTouch = false
        private set
    private var tapCancelled = false
    /** How far the finger got from where it came down, dp; past any slop once it's no tap at all. */
    private var farthest = 0f
    private var holdCancelled = false
    private var held = false
    private var downX = 0f
    private var downY = 0f
    private val density = view.resources.displayMetrics.density

    /** [Style.BUBBLE]: when the view's last release was (its `lastTap`), and the tap waiting for a second one. */
    private var lastReleaseAt = 0L
    private var bubbleTap: Runnable? = null

    private val holdTimer = Runnable {
        if (touching && !holdCancelled && hold != null) {
            held = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    /** The view's tap is HA's, with no hold and no double tap: it still doesn't run once the finger has moved ([guardTap]). */
    private var guardsTap = false
    /** Optional state snapshot read at `ACTION_DOWN`: if it changed by `ACTION_UP`, the tap is dropped (#3913). */
    private var tapToken: (() -> Any?)? = null
    private var downTapToken: Any? = null

    private val active: Boolean get() = hold != null || doubleTap != null || guardsTap

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, ev: MotionEvent): Boolean {
        for (o in observers.values) o.onTouch(v, ev)
        if (!active || !v.isEnabled) {
            if (!v.isEnabled) cancel()
            touching = false
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A view that takes no touch (its actions are off) gets no more of this one: nothing to time.
                if (!v.isClickable && !v.isLongClickable) return false
                touching = true
                lastOutcome = Outcome.NONE
                lastOutcomeTime = -1L
                tapCancelled = false
                holdCancelled = false
                held = false
                farthest = 0f
                downX = ev.rawX
                downY = ev.rawY
                downTapToken = tapToken?.invoke()
                main.removeCallbacks(holdTimer)
                if (hold != null) main.postDelayed(holdTimer, HOLD_MS)
            }
            // More than one finger is a pinch or a scroll, not a gesture.
            MotionEvent.ACTION_POINTER_DOWN -> cancel()
            // A finger always moves a little while it's down: only past the slop does a tap or a hold become a drag.
            MotionEvent.ACTION_MOVE -> if (touching) {
                val moved = hypot(ev.rawX - downX, ev.rawY - downY) / density
                farthest = maxOf(farthest, moved)
                if (moved > style.tapSlopPx) tapCancelled = true
                if (moved > style.holdSlopPx) {
                    holdCancelled = true
                    main.removeCallbacks(holdTimer)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancel()
                touching = false
            }
            MotionEvent.ACTION_UP -> if (touching) {
                touching = false
                return release(v, ev)
            }
        }
        return false
    }

    /** HA's `end`: what the release runs. True when the handler took it over from the view's own click. */
    private fun release(v: View, ev: MotionEvent): Boolean {
        main.removeCallbacks(holdTimer)
        val wasHeld = held && !holdCancelled
        held = false
        val now = android.os.SystemClock.uptimeMillis()
        val hold = hold
        if (hold != null && wasHeld) {
            lastOutcome = Outcome.HOLD
            lastOutcomeTime = ev.eventTime
            endAsCancel(v, ev, flash = false)
            lastReleaseAt = now
            fire(hold)
            return true
        }
        // Moved, scrolled, or underlying state changed while down: nothing runs (and, in Bubble's, it starts no double tap).
        val token = tapToken
        val changed = token != null && token.invoke() != downTapToken
        if (tapCancelled || changed) {
            val clicks = !changed && style == Style.BUBBLE_MENU && farthest * density <= ViewConfiguration.get(v.context).scaledTouchSlop
            if (clicks && doubleTap == null) return false
            endAsCancel(v, ev, flash = clicks)
            if (clicks) clickLater(v)
            return true
        }
        // No double tap: the view's own click is the tap, at once.
        val double = doubleTap
        if (double == null) {
            lastReleaseAt = now
            return false
        }
        endAsCancel(v, ev, flash = true)
        if (style != Style.HA) {
            // handleEnd: a release within 200 ms of the view's last one is the double tap; else the tap waits that long.
            val last = lastReleaseAt
            lastReleaseAt = now
            bubbleTap?.let(main::removeCallbacks)
            bubbleTap = null
            if (last != 0L && now - last < style.doubleTapMs) {
                lastOutcome = Outcome.DOUBLE_TAP
                lastOutcomeTime = ev.eventTime
                fire(double)
            } else {
                lastOutcome = Outcome.WAITING_DOUBLE_TAP
                lastOutcomeTime = ev.eventTime
                clickLater(v)
            }
            return true
        }
        lastOutcome = if (pendingTap != null && pendingView === v) Outcome.DOUBLE_TAP else Outcome.WAITING_DOUBLE_TAP
        lastOutcomeTime = ev.eventTime
        tapped(v, { fire(double) }) { performTouchClick(v) }
        return true
    }

    /** Bubble's tap, once no second one came. */
    private fun clickLater(v: View) {
        bubbleTap?.let(main::removeCallbacks)
        val tap = Runnable {
            bubbleTap = null
            performTouchClick(v)
        }
        bubbleTap = tap
        main.postDelayed(tap, style.doubleTapMs)
    }

    private fun performTouchClick(v: View) {
        fromTouch = true
        try {
            v.performClick()
        } finally {
            fromTouch = false
        }
    }

    private fun cancel() {
        tapCancelled = true
        farthest = Float.POSITIVE_INFINITY
        holdCancelled = true
        main.removeCallbacks(holdTimer)
    }

    /** Nothing this handler timed runs any more: the press in progress ends, and Bubble's tap waiting for a second one goes. */
    private fun stop() {
        cancel()
        touching = false
        held = false
        bubbleTap?.let(main::removeCallbacks)
        bubbleTap = null
    }

    /** A hold or double tap runs unless the card has put its actions away (HA's warning in its place, a lock). */
    private fun fire(action: () -> Unit) {
        if ((view as? CardSurface)?.actionsBlocked == true) return
        action()
    }

    /**
     * Ends the press as a cancel for the view, so its own click doesn't run. With [flash], a press the view hadn't
     * shown yet (a quick tap inside a scrolling view, still "prepressed") shows as a click shows it.
     */
    private fun endAsCancel(v: View, ev: MotionEvent, flash: Boolean) {
        val wasPressed = v.isPressed
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        v.onTouchEvent(cancel)
        cancel.recycle()
        if (flash && !wasPressed) {
            v.drawableHotspotChanged(ev.x, ev.y)
            v.isPressed = true
            main.postDelayed({ v.isPressed = false }, ViewConfiguration.getPressedStateDuration().toLong())
        }
    }

    companion object {
        /** HA's `DOUBLE_CLICK_TIME`: how long a tap waits for a second one when the view has a double tap. */
        const val DOUBLE_TAP_MS = 250L

        /** HA's `holdTime`: how long a press stays down before it's a hold. */
        const val HOLD_MS = 500L

        /** HA's `TOUCH_SLOP`, in CSS px (dp here): how far a finger may move before a press is a drag ([Style.HA]). */
        const val TOUCH_SLOP_PX = 10f

        private val main: Handler = GuardedHandler()

        // HA's dblClickTimeout and dblClickTarget: one double-tap window for every view. Main thread only.
        private var pendingTap: Runnable? = null
        private var pendingView: View? = null

        private fun of(view: View): ActionGestures = find(view)
            ?: ActionGestures(view).also {
                view.setTag(R.id.vitro_action_gestures, it)
                view.setOnTouchListener(it)
            }

        /**
         * HA's `end` for a tap on [view] that has [doubleTap]: the second tap on the same view inside the shared window
         * runs it, else [tap] runs when the window ends. Without a double tap, [tap] runs at once. For a view that
         * times its own touch (the light card's button), [ActionGestures] itself for the rest.
         */
        fun tapped(view: View, doubleTap: (() -> Unit)?, tap: () -> Unit) {
            if (doubleTap == null) {
                tap()
                return
            }
            val pending = pendingTap
            if (pending != null && pendingView === view) {
                main.removeCallbacks(pending)
                pendingTap = null
                pendingView = null
                doubleTap()
                return
            }
            val run = object : Runnable {
                override fun run() {
                    // Only clear the shared window if a later tap hasn't opened it again for another view.
                    if (pendingTap === this) {
                        pendingTap = null
                        pendingView = null
                    }
                    tap()
                }
            }
            pendingTap = run
            pendingView = view
            main.postDelayed(run, DOUBLE_TAP_MS)
        }

        /** [view]'s handler, or null when nothing bound one. */
        fun find(view: View): ActionGestures? = view.getTag(R.id.vitro_action_gestures) as? ActionGestures

        /** Sets [view]'s hold ([run]), or takes it away (null). */
        fun bindHold(view: View, run: (() -> Unit)?) {
            if (run == null && find(view) == null) return
            of(view).hold = run
        }

        /** Drops [view]'s tap when the finger moves past the slop or (when given) [tapToken] changes mid-press. */
        fun guardTap(view: View, tapToken: (() -> Any?)? = null) {
            of(view).apply {
                guardsTap = true
                if (tapToken != null) this.tapToken = tapToken
            }
        }

        /** Sets [view]'s double tap ([run]), or takes it away (null), and whose handler [style] times it. */
        fun bindDoubleTap(view: View, run: (() -> Unit)?, style: Style = Style.HA) {
            if (run == null && find(view) == null) return
            of(view).apply {
                doubleTap = run
                this.style = style
            }
        }

        /** Whose handler times [view]'s gestures, when it has a hold or a double tap (Bubble Card's targets). */
        fun style(view: View, style: Style) {
            find(view)?.style = style
        }

        /**
         * Tells [listener] about every touch on [view], beside the handler (one touch listener per view). A second
         * listener under the same [name] (a card that binds its actions again) replaces the first.
         */
        fun observe(view: View, name: String, listener: View.OnTouchListener) {
            of(view).observers[name] = listener
        }

        /**
         * Takes [view]'s handler away, its touch listener with it (a card that turned into HA's error card). Nothing
         * [view] or a view inside it was timing runs after: a press held down (its long-press haptic), a Bubble tap
         * or a tap in the shared window waiting for a second one (a row's, whose click would still run its action).
         */
        fun clear(view: View) {
            stopWithin(view)
            if (find(view) != null) {
                view.setTag(R.id.vitro_action_gestures, null)
                view.setOnTouchListener(null)
            }
        }

        private fun stopWithin(view: View) {
            find(view)?.stop()
            if (pendingView === view) {
                pendingTap?.let(main::removeCallbacks)
                pendingTap = null
                pendingView = null
            }
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) stopWithin(view.getChildAt(i))
        }
    }
}

/** HA's `hasAction(config[key])`: true when the action object is present and its `action` is not `"none"`. */
internal fun hasConfiguredAction(raw: org.json.JSONObject, key: String): Boolean {
    val obj = raw.actionOf(key) ?: return false
    return (obj.opt("action") as? String)?.trim() != "none"
}

/**
 * HA's `actionHandler` and `handleAction` for [raw]'s `tap_action`, `hold_action` and `double_tap_action` on [this],
 * with [entityId] as the config's entity: an absent tap or hold is [defaultTap] or [defaultHold]. An action config
 * with no `action` (`tap_action: {}`, or one written as text) runs nothing, as no case of handleAction matches it; and `hasAction({})` arms a
 * hold, so an empty `hold_action` holds a long press (it doesn't tap on release) and runs nothing either.
 * [moreInfoId] is what handleAction opens More Info for when the config has no entity (its camera or image entity): no
 * other action acts on it, so a toggle then says there is no entity (#3639).
 */
internal fun View.bindHaActions(
    ctx: VitroCardContext,
    raw: org.json.JSONObject,
    entityId: String?,
    defaultTap: String,
    defaultHold: String,
    moreInfoId: String? = entityId,
) {
    fun target(action: ActionConfig?) = if (action?.action == "more-info") moreInfoId else entityId
    val tap = ActionConfig.parse(raw.actionOf("tap_action"), defaultTap)
    val hold = ActionConfig.parse(raw.actionOf("hold_action"), defaultHold)
    val doubleTap = ActionConfig.doubleTap(raw)
    setGuardedClickListener { ctx.performAction(tap, target(tap)) }
    bindHoldAction(ctx, hold, target(hold))
    bindDoubleTapAction(ctx, doubleTap, target(doubleTap))
}

/**
 * Wires HA's `hold_action` on any view: a press held [ActionGestures.HOLD_MS] runs [action] on release
 * ([ActionGestures]), and an accessibility long press runs it at once. `none` leaves it off: a long press is then a
 * tap, as HA's handler has no timer without a hold. Nothing runs while [enabled] says no (a picture element that shows
 * HA's warning).
 */
fun View.bindHoldAction(ctx: VitroCardContext, action: ActionConfig, entityId: String?, enabled: () -> Boolean = { true }) {
    if (action.action == "none") {
        bindHoldGesture(null)
        ActionGestures.guardTap(this)
        return
    }
    bindHoldGesture { if (enabled()) ctx.performAction(action, entityId) }
}

/**
 * [run] as the view's hold ([ActionGestures]), or no hold (null). The view's long click runs it too, for TalkBack's
 * long press, which comes with no touch down; a touch's own long press is the handler's to time.
 */
internal fun View.bindHoldGesture(run: (() -> Unit)?) {
    if (run == null) {
        setOnLongClickListener(null)
        isLongClickable = false
        ActionGestures.bindHold(this, null)
        return
    }
    setOnLongClickListener { v ->
        if (ActionGestures.find(v)?.touching == true) {
            false
        } else {
            run()
            true
        }
    }
    ActionGestures.bindHold(this, run)
}

/**
 * Wires HA's `double_tap_action` on any view ([ActionConfig.doubleTap] reads it): with one, a tap waits for a second
 * ([ActionGestures]); null takes it away. The view takes taps, as HA's card is interactive with a double tap alone.
 * [style] is whose handler times it (Bubble Card has its own). Nothing runs while [enabled] says no.
 */
internal fun View.bindDoubleTapAction(
    ctx: VitroCardContext,
    action: ActionConfig?,
    entityId: String?,
    style: ActionGestures.Style = ActionGestures.Style.HA,
    enabled: () -> Boolean = { true },
) {
    if (action == null) {
        ActionGestures.bindDoubleTap(this, null)
        return
    }
    isClickable = true
    ActionGestures.bindDoubleTap(this, { if (enabled()) ctx.performAction(action, entityId) }, style)
}
