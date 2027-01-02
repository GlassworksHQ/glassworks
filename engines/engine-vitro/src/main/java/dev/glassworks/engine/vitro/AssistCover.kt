/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.CANCEL_AFTER_MS
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.CAP_MS
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.FADE_MS
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.NATIVE_Z
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.SLOW_AFTER_MS
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.VEIL_DELAY_MS
import dev.glassworks.engine.vitro.HandoffCurtain.Companion.VEIL_FADE_IN_MS
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.setGuardedClickListener

/**
 * Keeps [AssistDialog]'s page out of sight until its dialog is there. The page starts empty and then draws a whole dashboard
 * of its own: on top at once, that was a black screen and a dashboard without icons before the dialog came.
 *
 * It loads under the native view, which stays on screen, and after [VEIL_DELAY_MS] under the veil other pages of Home
 * Assistant open behind ([HandoffVeil]), with its Cancel. [reveal] puts it on top: once the dialog shows, or after
 * [CAP_MS] whatever it has. Then a button to close it stays over it until the dialog does come: a kiosk may have no Back.
 *
 * Keys and TalkBack reach neither the page nor the dashboard meanwhile, and the dashboard not before Assist is closed ([HandoffFocus]).
 * Main thread.
 */
internal class AssistCover(
    private val container: FrameLayout,
    private val page: View,
    private val main: Handler,
    private val look: () -> HandoffLook,
    private val title: () -> String?,
    /** The dashboard can't be seen any more: it stops its work. */
    private val covering: () -> Unit,
    private val cancel: () -> Unit,
) {
    internal var veil: HandoffVeil? = null
        private set
    internal var wayBack: View? = null
        private set
    private var onTop = false
    private val focus = HandoffFocus(container)

    private val showVeil = Runnable {
        veil = HandoffVeil(container.context, look(), cancel).also { v ->
            v.say(title())
            v.translationZ = NATIVE_Z * 2
            container.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (!AnimatorScale.animating(container.context)) return@also covering()
            v.alpha = 0f
            v.animate().alpha(1f).setDuration(VEIL_FADE_IN_MS).withEndAction(covering).start()
        }
    }
    private val offerCancel = Runnable { veil?.offerCancel() }
    private val saySlow = Runnable { veil?.saySlow() }
    private val cap = Runnable { reveal(answered = false) }

    fun start() {
        // Under the native view by its z, as HandoffCurtain's page is: Vitro's own stays the container's first child.
        container.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        focus.block()
        main.postDelayed(showVeil, VEIL_DELAY_MS)
        main.postDelayed(offerCancel, CANCEL_AFTER_MS)
        main.postDelayed(saySlow, SLOW_AFTER_MS)
        main.postDelayed(cap, CAP_MS)
    }

    private fun stopWait() = listOf(showVeil, offerCancel, saySlow, cap).forEach(main::removeCallbacks)

    /** The page goes on top: its dialog shows ([answered]), or it's had its time. */
    fun reveal(answered: Boolean = true) {
        if (answered) {
            wayBack?.let(container::removeView)
            wayBack = null
        }
        if (onTop) return
        onTop = true
        stopWait()
        val top = (0 until container.childCount).map(container::getChildAt).filter { it !== veil }.maxOfOrNull { it.z } ?: 0f
        page.z = top + 1f
        focus.open(page)
        veil?.let { v ->
            v.animate().cancel()
            if (!AnimatorScale.animating(container.context)) return@let drop(v)
            v.z = page.z + 1f
            v.animate().alpha(0f).setDuration(FADE_MS).withEndAction { drop(v) }.start()
        }
        covering()
        if (!answered) addWayBack()
    }

    private fun drop(v: HandoffVeil) {
        container.removeView(v)
        if (veil === v) veil = null
    }

    private fun addWayBack() {
        val colors = look()
        val dp = container.resources.displayMetrics.density
        wayBack = TextView(container.context).apply {
            text = HaText.ui("ui.common.close")
            setTextColor(colors.ink)
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            setPadding((24 * dp).toInt(), 0, (24 * dp).toInt(), 0)
            background = GradientDrawable().apply { cornerRadius = 24 * dp; setColor(colors.ground or 0xFF000000.toInt()); setStroke(dp.toInt().coerceAtLeast(1), colors.muted) }
            isFocusable = true
            VitroAccess.role(this, A11yRole.BUTTON)
            setGuardedClickListener { cancel() }
            z = page.z + 1f
            container.addView(this, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (24 * dp).toInt() })
        }
    }

    /** The dialog was closed, or called off: everything goes. */
    fun end() {
        stopWait()
        veil?.let { it.animate().cancel(); container.removeView(it) }
        veil = null
        wayBack?.let(container::removeView)
        wayBack = null
        container.removeView(page)
        focus.open()
        focus.giveBack()
    }
}
