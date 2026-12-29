/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.guardedRunnable

private enum class OpenDoor { NORMAL, CONFIRM, DONE }

/**
 * HA's `hui-lock-open-door-card-feature`, for a lock that can open its door: "Open door", which asks "Really open?" for 5 s, and
 * only a second tap then opens it ([protectedLock]: a lock with a code asks for it), and "Done" for 2 s. Not as HA's: a second
 * tap counts once the question could be read ([MoreInfoLockView.READ_MS]), "Done" waits for the call to go out, and a card
 * that goes off screen in between asks again.
 */
internal fun TileCardView.buildLockOpenDoorFeature(entityId: String): View {
    val ctx = cardContext
    val group = TextButtonGroup(ctx)
    val open = protectedLock(entityId)
    fun color(key: String) = ctx.colorOverride(key) ?: ctx.theme.color(key)
    val green = color("success-color")
    val check = MdiIconView(ctx.context).apply { setIcon("mdi:check", green) }
    val label = cssLine(ctx, 14f, green, ctx.pageWeight(PageWeight.MEDIUM)).apply { text = HaText.ui("ui.card.lock.open_door_done") }
    val done = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = INVISIBLE
        addView(check, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply { marginEnd = ctx.px(8f) })
        addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    ctx.onColors(done) {
        val ink = color("success-color")
        check.tintColor = ink
        label.setTextColor(ink)
    }
    val holder = FrameLayout(ctx.context).apply {
        addView(group, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(done, FrameLayout.LayoutParams(MATCH_PARENT, ctx.px(40f)))
    }
    var at = OpenDoor.NORMAL
    var askedAt = 0L
    var show: (EntityState?) -> Unit = {}
    val back = holder.guardedRunnable("open door") {
        at = OpenDoor.NORMAL
        show(ctx.store[entityId])
    }
    fun go(to: OpenDoor, ms: Long = 0L) {
        holder.removeCallbacks(back)
        at = to
        if (ms > 0) holder.postDelayed(back, ms)
        show(ctx.store[entityId])
    }

    fun press() {
        val now = ctx.store[entityId]
        if (now == null || !canOpenDoor(now) || !MoreInfoLockView.canOpen(now)) return
        if (at != OpenDoor.CONFIRM) {
            askedAt = SystemClock.uptimeMillis()
            return go(OpenDoor.CONFIRM, MoreInfoLockView.CONFIRM_MS)
        }
        if (SystemClock.uptimeMillis() - askedAt < MoreInfoLockView.READ_MS) return
        go(OpenDoor.NORMAL)
        open("open") { go(OpenDoor.DONE, MoreInfoLockView.DONE_MS) }
    }
    show = { s ->
        val shown = s != null && canOpenDoor(s)
        holder.visibility = if (shown) VISIBLE else GONE
        group.visibility = if (at == OpenDoor.DONE) INVISIBLE else VISIBLE
        done.visibility = if (at == OpenDoor.DONE) VISIBLE else INVISIBLE
        if (s != null && shown) {
            val confirm = at == OpenDoor.CONFIRM
            val text = HaText.ui(if (confirm) "ui.card.lock.open_door_confirm" else "ui.card.lock.open_door")
            group.bind(listOf(TextButton(text, text, !MoreInfoLockView.canOpen(s), fill = if (confirm) color("warning-color") else null, onTap = ::press)))
        }
    }
    renewingSubscription {
        {
            holder.removeCallbacks(back)
            at = OpenDoor.NORMAL
        }
    }
    // Another view, the screen off, the screensaver, or scrolled away: the tile stays where it is, and asks again.
    featurePausers += { paused -> if (paused && at != OpenDoor.NORMAL) go(OpenDoor.NORMAL) }
    featureBinders += show
    return holder
}

private fun canOpenDoor(s: EntityState) = s.domain == "lock" && supports(s, MoreInfoLockView.OPEN)
