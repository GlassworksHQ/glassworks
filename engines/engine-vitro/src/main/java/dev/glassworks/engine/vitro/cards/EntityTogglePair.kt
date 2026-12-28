/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/** How long `ha-entity-toggle` holds an optimistic toggle before reverting when no new state arrives (`setTimeout(..., 2000)`). */
private const val UNANSWERED_MS = 2_000L

/**
 * `ha-entity-toggle` (frontend 20261125.5) while HA can't be sure of the state ([uncertain]): in place of the switch, a
 * crossed-out flash that turns the entity off and a flash that turns it on, two `ha-icon-button`s of 40 px. Each sends its
 * own command, whatever the last known state. The one that state matches takes the primary color; an unknown one matches
 * neither, except that pressing On lights the On button optimistically for [UNANSWERED_MS] (or until the next state arrives),
 * matching `ha-entity-toggle.ts`'s `_isOn = turnOn` and 2 s revert timer.
 */
internal class EntityTogglePair(private val ctx: VitroCardContext, private val entityId: String) : MirrorLinearLayout(ctx.context) {
    private val off = Half("mdi:flash-off") { press(on = false) }
    private val on = Half("mdi:flash") { press(on = true) }
    private var lastState: EntityState? = null
    private var lastName: CharSequence = ""
    private var tappedAt: EntityState? = null
    private var optimisticOn: Boolean? = null
    private var taps = 0
    private var pendingRevert: Runnable? = null

    init {
        orientation = HORIZONTAL
        ctx.onColors(this) { repaint() }
        for (half in listOf(off, on)) addView(half, LayoutParams(ctx.px(40f), ctx.px(40f)))
    }

    private fun press(on: Boolean) {
        val current = ctx.store[entityId] ?: lastState
        val tap = ++taps
        pendingRevert?.let(ctx.main::removeCallbacks)
        pendingRevert = null
        tappedAt = current
        optimisticOn = on
        repaint()
        EntityRowSupport.turnRowEntity(ctx, entityId, on) { ok ->
            if (tap != taps) return@turnRowEntity
            if (!ok) {
                tappedAt = null
                optimisticOn = null
                repaint()
                return@turnRowEntity
            }
            val revert = Runnable {
                pendingRevert = null
                if (tap == taps && tappedAt != null && ctx.store[entityId] === tappedAt) {
                    tappedAt = null
                    optimisticOn = null
                    repaint()
                }
            }
            pendingRevert = revert
            ctx.main.postDelayed(revert, UNANSWERED_MS)
        }
    }

    fun bind(s: EntityState, name: CharSequence) {
        lastState = s
        lastName = name
        if (s !== tappedAt) {
            pendingRevert?.let(ctx.main::removeCallbacks)
            pendingRevert = null
            tappedAt = null
            optimisticOn = null
        }
        repaint()
    }

    private fun repaint() {
        val s = lastState ?: return
        val isOn = optimisticOn ?: EntityRowSupport.isToggleChecked(s)
        off.bind(!isOn && s.state != "unknown", s, EntityRowSupport.turnLabel(lastName, on = false))
        on.bind(isOn, s, EntityRowSupport.turnLabel(lastName, on = true))
    }

    override fun onDetachedFromWindow() {
        pendingRevert?.let(ctx.main::removeCallbacks)
        pendingRevert = null
        tappedAt = null
        optimisticOn = null
        super.onDetachedFromWindow()
    }

    private inner class Half(private val image: String, press: () -> Unit) : FrameLayout(ctx.context) {
        private val icon = MdiIconView(ctx.context)

        init {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT) }
            applyHaRipple(this, 999f, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON)
            addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            setGuardedClickListener { if (isEnabled) press() }
        }

        fun bind(active: Boolean, s: EntityState, label: String) {
            isEnabled = s.state != "unavailable"
            contentDescription = label
            val color = when {
                !isEnabled -> ctx.disabledRowIcon()
                active -> ctx.componentInk("ha-icon-button-active-color") ?: ctx.colorOverride("primary-color") ?: ctx.theme.primaryColor
                else -> ctx.componentInk("ha-icon-button-inactive-color") ?: ctx.primaryInk
            }
            icon.setIcon(image, color)
        }
    }

    companion object {
        /** `stateObj.attributes.assumed_state || stateObj.state === UNKNOWN`. */
        fun uncertain(s: EntityState?): Boolean = s != null && (truthy(s.attributes["assumed_state"]) || s.state == "unknown")
    }
}

/** A row's `ha-entity-toggle` in [row]: [switch], or the two buttons after it, made the first time they're needed. */
internal class RowToggle(private val ctx: VitroCardContext, private val entityId: String, private val row: ViewGroup, val switch: HaSwitchView) {
    private var pair: EntityTogglePair? = null

    /** What stands there now. */
    val shown: View get() = pair?.takeIf { it.visibility == View.VISIBLE } ?: switch

    /** The state a tap was made at: until another comes, the switch stays where the tap put it (`_isOn = turnOn`). */
    private var tappedAt: EntityState? = null
    private var taps = 0

    init {
        switch.isClickable = true
        switch.setGuardedClickListener { if (switch.isEnabled) tap() }
    }

    /**
     * `_callService`: the switch flips at once, so a second tap sends the other command: a valve or a cover takes a while to
     * say it moves, and would have been opened twice. With no new state [UNANSWERED_MS] after the answer, it goes back.
     */
    private fun tap() {
        val turnOn = !switch.isOn
        val tap = ++taps
        EntityRowSupport.turnRowEntity(ctx, entityId, turnOn) {
            ctx.main.postDelayed({ if (tap == taps && tappedAt != null) { tappedAt = null; switch.setOn(EntityRowSupport.isToggleChecked(ctx.store[entityId])) } }, UNANSWERED_MS)
        }
        tappedAt = ctx.store[entityId]
        switch.setOn(turnOn)
    }

    /** Shows [s] ([name] in what TalkBack reads), or nothing unless [shown]. Whether another view shows now, or none. */
    fun bind(s: EntityState?, shown: Boolean, name: CharSequence): Boolean {
        val two = shown && EntityTogglePair.uncertain(s)
        val before = switch.visibility to pair?.visibility
        if (two && pair == null) {
            pair = EntityTogglePair(ctx, entityId).also {
                row.addView(it, row.indexOfChild(switch) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        switch.visibility = if (shown && !two) View.VISIBLE else View.GONE
        pair?.visibility = if (two) View.VISIBLE else View.GONE
        if (two) pair?.bind(s!!, name)
        else if (shown) {
            switch.contentDescription = EntityRowSupport.toggleLabel(name)
            if (s == null || s !== tappedAt) {
                tappedAt = null
                switch.setOn(EntityRowSupport.isToggleChecked(s))
            }
            switch.isEnabled = s?.state != "unavailable"
        }
        return before != switch.visibility to pair?.visibility
    }
}
