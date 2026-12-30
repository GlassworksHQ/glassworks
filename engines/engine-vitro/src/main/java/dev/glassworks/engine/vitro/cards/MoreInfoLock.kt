/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import org.json.JSONObject

/** A lock's dialog ([MoreInfoLockView]), inside HA's 24 px `.content`, filling the sheet's height. */
internal object MoreInfoLockPresenter : MoreInfoPresenter {
    override val domains = setOf("lock")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoLockView(host, entityId)
        MoreInfoFlex.mount(host, view)
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) = view.bind(state)
            override fun release() = view.release()
        }
    }
}

/**
 * `more-info-lock` (frontend 20261125.1, #1908): the state header, then `.controls` in the state color:
 * `ha-state-control-lock-toggle` (a vertical switch with the locked and unlocked state icons; two buttons while the
 * state is unknown), or for a jammed lock its state icon in a 144 px circle; a lock that opens gets the Open button
 * under it (tap once to arm it, "Really open?" for 5 s, then "Done" for 2 s). A jammed lock also gets Unlock and Lock
 * under the controls. Every action goes through `callProtectedLockService`: a lock with a `code_format` and no
 * registry `default_code` asks for its code first.
 */
internal class MoreInfoLockView(private val host: MoreInfoHost, private val entityId: String) : LinearLayout(host.ctx.context) {
    private val ctx: VitroCardContext = host.ctx
    // Each run centred where GeckoView centres it (#2201: the state sat up to 0.68 px right at 1.5×), as the script's.
    private val header = MoreInfoStateHeader(ctx, centerRuns = true)
    private val controls = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    // Only HA can confirm locked. A pending Lock leaves the next tap and the spoken action at Lock.
    private val toggle = HaControlSwitchView(ctx, "mdi:lock", "mdi:lock-open-variant")
    private var isOn = false
    private var waitingForLock = false
    private val waitExpired = Runnable {
        waitingForLock = false
        bindToggle()
    }

    private fun stopWaiting() {
        removeCallbacks(waitExpired)
        waitingForLock = false
    }

    // Its two buttons while the state is `unknown`.
    private val unknownButtons = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        val pad = ctx.px(6f)
        setPadding(pad, pad, pad, pad)
    }
    private val lockButton = HaControlButton(ctx, "mdi:lock", HaText.ui("ui.card.lock.lock"), 36f, iconDp = 24f)
    private val unlockButton = HaControlButton(ctx, "mdi:lock-open-variant", HaText.ui("ui.card.lock.unlock"), 36f, iconDp = 24f)

    // A jammed lock's `.status`: its state icon in a 144 px circle of the state color at 20 %.
    private val statusFill = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val statusIcon = MdiIconView(ctx.context)
    private val circle = FrameLayout(ctx.context).apply {
        background = statusFill
        addView(statusIcon, FrameLayout.LayoutParams(ctx.px(80f), ctx.px(80f), Gravity.CENTER))
    }
    private val status = FrameLayout(ctx.context).apply {
        addView(circle, FrameLayout.LayoutParams(ctx.px(144f), ctx.px(144f), Gravity.CENTER))
    }

    // `.buttons` with the Open button, or "Done" once it's sent.
    private val openRow = FrameLayout(ctx.context)
    private val openButton = TextControlButton(ctx, 24f)
    private val openDone = LinearLayout(ctx.context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val openDoneIcon = MdiIconView(ctx.context)
    private val openDoneText = cssText(ctx, ctx.pageSize(PageSize.M), successColor(), Inter.MEDIUM)
    private var buttonState = ButtonState.NORMAL
    private var askedAt = 0L
    private val buttonReset = Runnable { setButtonState(ButtonState.NORMAL) }

    // A jammed lock's `ha-control-button-group`: Unlock and Lock, 60 px tall, at most 400 px wide.
    private val jammedGroup = object : LinearLayout(ctx.context) {
        // `width: 100%; max-width: 400px; margin: 0 auto`.
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = minOf(MeasureSpec.getSize(widthMeasureSpec), ctx.px(400f))
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }.apply { orientation = HORIZONTAL }
    private val jammedUnlock = TextControlButton(ctx, 24f).apply { setText(HaText.ui("ui.card.lock.unlock")) }
    private val jammedLock = TextControlButton(ctx, 24f).apply { setText(HaText.ui("ui.card.lock.lock")) }
    private val jammedBox = LinearLayout(ctx.context).apply { gravity = Gravity.CENTER_HORIZONTAL }

    private var built: String? = null
    private var boundState: EntityState? = null
    private var released = false
    private var pulse: ObjectAnimator? = null
    private var cancelSwitchGesture: () -> Unit = {}

    init {
        orientation = VERTICAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.controls` (flex: 1): centred between the header and the div under it ([MoreInfoFlex]).
        MoreInfoFlex.addGap(this)
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        host.onResize {
            controls.getChildAt(0)?.let { it.layoutParams = it.layoutParams.apply { height = host.controlHeightPx } }
        }
        MoreInfoFlex.addGap(this)
        // `.controls:not(:last-child)`: the div after it is always there, so 24 px under the controls.
        addView(View(ctx.context), LayoutParams(MATCH_PARENT, ctx.px(24f)))
        jammedGroup.addView(jammedUnlock, LayoutParams(0, MATCH_PARENT, 1f).apply { marginEnd = ctx.px(12f) })
        jammedGroup.addView(jammedLock, LayoutParams(0, MATCH_PARENT, 1f))
        jammedBox.addView(jammedGroup, LayoutParams(WRAP_CONTENT, ctx.px(60f)))
        addView(jammedBox, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        unknownButtons.addView(lockButton, LayoutParams(MATCH_PARENT, 0, 1f).apply { bottomMargin = ctx.px(6f) })
        unknownButtons.addView(unlockButton, LayoutParams(MATCH_PARENT, 0, 1f))
        openDone.addView(openDoneIcon, LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = ctx.px(8f) })
        openDone.addView(openDoneText, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        openDoneText.text = HaText.ui("ui.card.lock.open_door_done")
        openDoneIcon.setIcon("mdi:check", successColor())
        openRow.addView(openButton, FrameLayout.LayoutParams(ctx.px(130f), ctx.px(60f), Gravity.CENTER))
        openRow.addView(openDone, FrameLayout.LayoutParams(WRAP_CONTENT, ctx.px(60f), Gravity.CENTER))
        wire()
    }

    // An unchanged snapshot replaces the store object without firing an entity change. It still confirms
    // the actual lock position after a lost service reply, even when the local switch was moved.
    private val stopSnapshots = ctx.store.subscribeSnapshot {
        ctx.main.post {
            val state = ctx.store[entityId]
            if (!released && state !== boundState) bind(state)
        }
    }

    private fun wire() {
        fun requestToggle(on: Boolean) {
            val state = boundState ?: return
            if (released || state.state == "unavailable") return
            stopWaiting()
            // Unlock can be followed immediately by Lock, including during the code lookup.
            isOn = on && state.isLockedOrLocking()
            bindToggle()
            call(if (on) "lock" else "unlock", onSent = {
                if (on && !isOn && state === boundState) {
                    waitingForLock = true
                    bindToggle()
                    postDelayed(waitExpired, LOCK_WAIT_MS)
                }
            }, onCancel = {
                if (state === boundState) {
                    stopWaiting()
                    isOn = state.isLockedOrLocking()
                    bindToggle()
                }
            })
            // `lock-service-called`: the Open button back to normal.
            setButtonState(ButtonState.NORMAL)
        }
        toggle.isFocusable = true
        // HA puts the pulsing clock at the top while locking. Only a closed lock is checked for accessibility.
        VitroAccess.role(toggle, A11yRole.SWITCH) { isOn && boundState?.state == "locked" }
        toggle.onToggle = ::requestToggle
        // A new state can interrupt a tap even when the thumb stays in place.
        cancelSwitchGesture = installControlSwitchGestures(toggle, ctx.dp, vertical = true, reversed = true,
            tapToken = { boundState?.state to isOn }, onSwipe = ::requestToggle)
        installControlSwitchKeys(toggle, vertical = true, reversed = true, arrows = false, isChecked = { isOn }, onDirectional = ::requestToggle)
        ActionGestures.guardTap(lockButton)
        ActionGestures.guardTap(unlockButton)
        ActionGestures.guardTap(jammedLock)
        ActionGestures.guardTap(jammedUnlock)
        ActionGestures.guardTap(openButton)
        lockButton.setOnGuardedClick { if (it.isEnabled) requestToggle(true) }
        unlockButton.setOnGuardedClick { if (it.isEnabled) requestToggle(false) }
        jammedUnlock.setOnGuardedClick { if (it.isEnabled) call("unlock") }
        jammedLock.setOnGuardedClick { if (it.isEnabled) call("lock") }
        // `_open`: the first tap arms it for 5 s ("Really open?"); a second sends `open` and shows "Done" for 2 s. Not as HA's:
        // the second counts once the question could be read ([READ_MS]), and "Done" waits for the call to go out.
        openButton.setOnGuardedClick {
            if (!openButton.isEnabled) return@setOnGuardedClick
            if (buttonState != ButtonState.CONFIRM) {
                askedAt = SystemClock.uptimeMillis()
                setButtonState(ButtonState.CONFIRM, CONFIRM_MS)
                return@setOnGuardedClick
            }
            if (SystemClock.uptimeMillis() - askedAt < READ_MS) return@setOnGuardedClick
            setButtonState(ButtonState.NORMAL)
            call("open", onSent = { setButtonState(ButtonState.DONE, DONE_MS) })
        }
    }

    /** `_setButtonState`: [state] now, back to normal after [timeoutMs] when given. */
    private fun setButtonState(state: ButtonState, timeoutMs: Long = 0L) {
        removeCallbacks(buttonReset)
        buttonState = state
        if (timeoutMs > 0 && !released) postDelayed(buttonReset, timeoutMs)
        ctx.store[entityId]?.let { bindOpen(it) }
    }

    /**
     * `callProtectedLockService`: the registry entry's `options.lock.default_code` first; a lock with a `code_format`
     * and no default code asks for its code (`showEnterCodeDialog`, titled and submitted with the service's name), then
     * `lock.<service>` with it. [onSent] runs once that went out, [onCancel] on prompt cancellation or an explicit refusal. A lost
     * response cannot confirm a lock. Only the pending icon expires.
     */
    private fun call(service: String, onSent: () -> Unit = {}, onCancel: () -> Unit = {}) {
        val s = ctx.store[entityId] ?: return
        if (released || s.state == "unavailable") return
        // Already sent services can overlap as in HA. A delayed lookup or prompt must never send an older
        // action after a later tap, here or on a card ([LockRequests]), or after this sheet has been replaced.
        val request = LockRequests.next(ctx.store, entityId)
        fun current() = !released && request.last && ctx.store[entityId]?.let { it.state != "unavailable" } == true
        fun cancel() { if (current()) onCancel() }
        fun send(code: String?) {
            if (!current()) return
            val data = JSONObject().put("entity_id", entityId)
            if (code != null) data.put("code", code)
            val connected = ctx.haConnected()
            ctx.callServiceWithOutcome("lock", service, data, null) { outcome ->
                if (outcome == ServiceCallOutcome.REFUSED) cancel()
            }
            if (connected) onSent()
        }
        if ((s.attributes["code_format"] as? String).isNullOrEmpty()) {
            send(null)
            return
        }
        val over = OpenWindows.spot(ctx.context)
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                if (!current()) return@post
                val defaultCode = (result as? JSONObject)?.takeIf { ok }?.optJSONObject("options")?.optJSONObject("lock")
                    ?.takeIf { it.has("default_code") && !it.isNull("default_code") }?.optString("default_code")?.takeIf { it.isNotEmpty() }
                if (defaultCode != null) {
                    // HA sends no code with a default one: the integration uses its own.
                    send(null)
                } else {
                    val title = HaText.ui("ui.card.lock.$service")
                    HaCodeDialog.ask(ctx, "text", title, title, onCancel = ::cancel, over = over, onCode = ::send)
                }
            }
        }
    }

    fun release() {
        released = true
        stopWaiting()
        stopSnapshots()
        enableActions(null)
        setPulse(null)
        removeCallbacks(buttonReset)
    }

    private fun build(s: EntityState) {
        val jammed = s.state == "jammed"
        val unknown = s.state == "unknown"
        val open = s.supports(OPEN)
        val key = "$jammed $unknown $open"
        if (key == built) return
        built = key
        controls.removeAllViews()
        val h = host.controlHeightPx
        // `.controls > *:not(:last-child)`: 24 px between its children.
        fun add(v: View, lp: LayoutParams) {
            if (controls.childCount > 0) lp.topMargin = ctx.px(24f)
            controls.addView(v, lp)
        }
        when {
            jammed -> add(status, LayoutParams(MATCH_PARENT, h))
            unknown -> add(unknownButtons, LayoutParams(ctx.px(130f), h))
            else -> add(toggle, LayoutParams(ctx.px(130f), h))
        }
        // `.buttons`: 8 px around the button, 12 px under the row.
        if (open) add(openRow, LayoutParams(WRAP_CONTENT, ctx.px(60f) + ctx.px(16f)).apply { bottomMargin = ctx.px(12f) })
        openRow.setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
    }

    private fun EntityState.isLockedOrLocking() = state == "locked" || state == "locking"

    private fun enableActions(state: String?) {
        lockButton.isEnabled = state == "unknown"
        unlockButton.isEnabled = state == "unknown"
        jammedLock.isEnabled = state == "jammed"
        jammedUnlock.isEnabled = state == "jammed"
    }

    fun bind(s: EntityState?) {
        enableActions(s?.state)
        if (s !== boundState) {
            stopWaiting()
            isOn = s?.isLockedOrLocking() == true
            boundState = s
        }
        s ?: return
        build(s)
        header.bind(s, MoreInfoStateHeader.stateOf(s, ctx.now()))
        val color = stateColor(s)
        bindToggle()
        statusFill.setColor(CardSurface.withAlpha(color, 0.2f))
        statusIcon.setIcon(stateIcon(s, s.state), color)
        lockButton.setIcon(stateIcon(s, "locked"))
        unlockButton.setIcon(stateIcon(s, "unlocked"))
        jammedBox.visibility = if (s.state == "jammed") VISIBLE else GONE
        bindOpen(s)
    }

    private fun bindToggle() {
        val s = ctx.store[entityId] ?: return
        val color = stateColor(s)
        val offIcon = when {
            waitingForLock -> "mdi:progress-clock"
            s.state == "unlocking" -> stateIcon(s, "unlocking")
            else -> stateIcon(s, "unlocked")
        }
        toggle.setIcons(stateIcon(s, if (s.state == "locking") "locking" else "locked"), offIcon)
        val enabled = s.state != "unavailable"
        if (!enabled) cancelSwitchGesture()
        toggle.bind(isOn, color, color, enabled)
        setPulse(when {
            s.state == "jammed" -> circle
            isOn && s.state == "locking" || !isOn && s.state == "unlocking" -> toggle.icon
            else -> null
        })
        toggle.contentDescription = HaText.ui(if (isOn) "ui.card.lock.unlock" else "ui.card.lock.lock")
    }

    /** HA's one-second pulse affects only the active icon, or the entire jammed circle. */
    private fun setPulse(target: View?) {
        if (pulse?.target === target) return
        pulse?.let {
            it.cancel()
            (it.target as? View)?.alpha = 1f
        }
        pulse = null
        if (target == null || !AnimatorScale.animating(context)) return
        pulse = ObjectAnimator.ofFloat(target, View.ALPHA, 1f, 0f, 1f).apply {
            duration = 1_000L
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    private fun bindOpen(s: EntityState) {
        val done = buttonState == ButtonState.DONE
        openDone.visibility = if (done) VISIBLE else GONE
        openButton.visibility = if (done) GONE else VISIBLE
        val enabled = canOpen(s)
        openButton.isEnabled = enabled
        openButton.setText(HaText.ui(if (buttonState == ButtonState.CONFIRM) "ui.card.lock.open_door_confirm" else "ui.card.lock.open_door"))
        // `.open-button`: the state color behind it, the warning color while it asks to confirm.
        openButton.setFill(if (buttonState == ButtonState.CONFIRM) warningColor() else stateColor(s))
    }

    /** `stateColorCss(stateObj)`, the `--state-color` of `.controls`. */
    private fun stateColor(s: EntityState): Int = HaStateColor.of(ctx, s) ?: ctx.theme.activeColor("lock")

    /** `ha-state-icon` with a `stateValue`: the icon the lock would have in [state]. */
    private fun stateIcon(s: EntityState, state: String): String = MdiIcons.resolveIconName(null, s.copy(state = state))

    private fun warningColor(): Int = ctx.theme.color("warning-color")
    private fun successColor(): Int = ctx.theme.color("success-color")

    private enum class ButtonState { NORMAL, CONFIRM, DONE }

    internal companion object {
        /** HA's `LockEntityFeature.OPEN`. */
        const val OPEN = 1
        const val CONFIRM_MS = 5_000L
        const val DONE_MS = 2_000L
        private const val LOCK_WAIT_MS = 10_000L

        /** How long "Really open?" has to be there before a tap answers it: a fast double tap on "Open door" doesn't open it. */
        const val READ_MS = 500L

        /** `canOpen`: not unavailable, and (assumed state, or neither open nor opening, unlocking or locking). */
        fun canOpen(s: EntityState): Boolean {
            if (s.state == "unavailable") return false
            return s.attributes["assumed_state"] == true || (s.state != "open" && s.state !in WAITING)
        }

        private val WAITING = setOf("opening", "unlocking", "locking")
    }
}

/**
 * An `ha-control-button` with a text label (`more-info-lock`'s: 14 px / 500, 60 px tall, `--ha-border-radius-3xl`
 * corners): its fill (`--control-button-background-color`, the disabled color by default) at 20 %, its text in the
 * primary text color; disabled, the disabled color and the disabled text color. The fill is a positioned `::before`,
 * which paints over the text too; the 95 % of `::slotted(*)` is for elements, not for a bare text (#4408).
 */
@SuppressLint("ViewConstructor")
internal class TextControlButton(private val ctx: VitroCardContext, radiusDp: Float) : FrameLayout(ctx.context) {
    private val label = cssText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor, Inter.MEDIUM).apply { gravity = Gravity.CENTER }
    private val fill = GradientDrawable().apply { cornerRadius = radiusDp * ctx.dp }
    private var color = disabledColor(ctx)

    init {
        background = fill
        val pad = ctx.px(8f)
        setPadding(pad, pad, pad, pad)
        addView(label, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        isClickable = true
        isFocusable = true
        applyHaRipple(this, radiusDp * ctx.dp, ctx.theme.dark)
        paint()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val y = geckoCenter(paddingTop, height - paddingBottom, label.height)
        if (y != label.top) label.offsetTopAndBottom(y - label.top)
    }

    fun setText(text: String) {
        label.text = text
        contentDescription = text
    }

    fun setFill(color: Int) {
        this.color = color
        paint()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        paint()
    }

    private fun paint() {
        val tint = if (isEnabled) color else disabledColor(ctx)
        fill.setColor(CardSurface.withAlpha(tint, 0.2f))
        val text = if (isEnabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor
        label.setTextColor(ButtonCardColors.mixColors(text, tint, 20f))
    }
}
