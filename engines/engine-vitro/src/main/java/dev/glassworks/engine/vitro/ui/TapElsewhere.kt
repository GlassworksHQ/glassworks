/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.vitro.R
import dev.glassworks.platform.focusesInPlace
import kotlin.math.hypot

/**
 * A tap next to the field somebody types in takes the focus off it, and the keyboard goes, as in a browser. Android leaves
 * both where they are: what was typed wasn't sent, and was gone with the view once the tap opened another one. A field
 * that sends as it's left ([FieldLeave]) does so here, before the tap does anything itself.
 *
 * - A tap in the field's own box ([typesIn]) is the field's, its label, unit and clear button too.
 * - A tap in another field is Android's: the focus goes there and the keyboard stays.
 * - A touch that moves, has a second finger or is taken away is no tap. The page scrolls under an open keyboard, wherever
 *   the finger starts.
 * - TalkBack and a keyboard click without a touch: [clickLeavesField].
 *
 * [before] sees every event of a window's touches before its views do. Coordinates are [root]'s. Main thread.
 */
internal class TapElsewhere(private val root: () -> View?) {
    private var field: TypingField? = null
    private var downX = 0f
    private var downY = 0f

    fun before(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                field = root()?.findFocus() as? TypingField
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> if (moved(ev)) field = null
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> field = null
            MotionEvent.ACTION_UP -> {
                val left = field?.takeIf { !moved(ev) }
                field = null
                if (left == null || !leaves(left)) return
                if (left.isFocused) HaFieldFocus.leave(left)
                // A web card took the focus as the finger came down. The text goes out by that, and the keyboard would stay.
                else if (root()?.findFocus() !is TypingField) left.hideKeyboard()
            }
        }
    }

    private fun moved(ev: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(field?.context ?: return true).scaledTouchSlop
        return hypot(ev.x - downX, ev.y - downY) > slop
    }

    /** Whether the finger came down neither in [field]'s box nor in another field. */
    private fun leaves(field: TypingField): Boolean {
        val box = field.typingBox
        val at = root()?.let { takes(it, downX, downY, box) }
        if (at is TypingField && at !== field && at.isEnabled && at.isFocusableInTouchMode) return false
        return generateSequence(at) { it.parent as? View }.none { it === box }
    }

    /**
     * The view in [view] that a touch at ([x], [y]), in its coordinates, is for: the highest, then the last drawn, past the
     * layers that let touches through (the toasts lie over the whole page). [box] counts all over, its unit and icon too.
     */
    private fun takes(view: View, x: Float, y: Float, box: View): View? {
        val group = view as? ViewGroup
        for (child in group?.let { g -> (0 until g.childCount).map(g::getChildAt).sortedBy { it.z }.asReversed() }.orEmpty()) {
            if (child.visibility != View.VISIBLE) continue
            val at = floatArrayOf(x + group!!.scrollX - child.left, y + group.scrollY - child.top)
            if (!child.matrix.isIdentity) {
                val back = android.graphics.Matrix()
                if (!child.matrix.invert(back)) continue
                back.mapPoints(at)
            }
            if (at[0] >= 0f && at[1] >= 0f && at[0] < child.width && at[1] < child.height) takes(child, at[0], at[1], box)?.let { return it }
        }
        return view.takeIf { it === box || it.isClickable || it.isLongClickable || it is TypingField }
    }
}

/** [input] is typed in in this view: what else it shows (a label, a unit, a clear or add button) belongs to the field. */
internal fun View.typesIn(input: EditText) = input.setTag(R.id.vitro_typing_box, this)

internal val EditText.typingBox: View get() = getTag(R.id.vitro_typing_box) as? View ?: this

/**
 * A click on this view leaves the field somebody types in, as a tap does ([TapElsewhere]), before it does anything itself: TalkBack's
 * double tap comes without a touch. After a tap nothing is left to do.
 */
internal fun View.clickLeavesField() {
    val field = rootView.findFocus() as? TypingField ?: return
    if (generateSequence(this) { it.parent as? View }.none { it === field.typingBox }) HaFieldFocus.leave(field)
}

/** Taking the focus off a field. */
internal object HaFieldFocus {
    /** Its user leaves [field]: what was typed goes out now, where leaving sends it ([FieldLeave]), and the keyboard closes. */
    fun leave(field: EditText) = FieldLeave.byTap { blur(field) }

    /** The same for the one in [root], if somebody types in one there: with Back, say. */
    fun leaveIn(root: View) { (root.findFocus() as? TypingField)?.let(::leave) }

    /**
     * Moves focus off [input] to [parking], so a tap back in is a new focus: a bare `clearFocus()` hands focus back
     * to the first focusable view in touch mode below Android 9. [parking] is focusable only while it holds it.
     *
     * The page stays where it is, though somebody may have scrolled the field away under the open keyboard: a scroller that jumped
     * back to it would move everything from under the finger that taps.
     */
    fun blur(input: EditText, parking: View? = input.parent as? View) {
        if (!input.isFocused) return
        val at = parking?.takeIf { it.focusesInPlace() } ?: outsideScrollers(input) ?: parking
        if (at != null) {
            if (at.onFocusChangeListener == null) parks(at)
            at.isFocusable = true
            at.isFocusableInTouchMode = true
        }
        if (at?.requestFocus() != true || input.isFocused) input.clearFocus()
        input.hideKeyboard()
    }

    /** Before Android 7.1: the nearest view around every scroller [input] is in that takes the focus itself. Null without a scroller. */
    private fun outsideScrollers(input: EditText): View? {
        val around = generateSequence(input.parent as? View) { it.parent as? View }.toList()
        val scroller = around.indexOfLast { it is ScrollView }
        return if (scroller < 0) null else around.drop(scroller + 1).firstOrNull { (it as? ViewGroup)?.descendantFocusability == ViewGroup.FOCUS_BEFORE_DESCENDANTS }
    }

    fun parks(view: View) = view.setOnFocusChangeListener { v, has ->
        if (!has) {
            v.isFocusableInTouchMode = false
            v.isFocusable = false
        }
    }
}

/**
 * Tells a field its user has left (another field took the focus, or a tap next to it: [TapElsewhere]) from a field that
 * lost its focus because it went: Android takes the focus off a view it removes, hides or turns off before the view hears
 * of it, and a browser fires no `change` for an input that leaves the page. So a lost focus waits for the event it came
 * with to end, and is the user's when [field] is still on screen and enabled then: [left]. Otherwise what was typed goes:
 * [dropped]. A tap next to it is the user's at once: what the tap opens may take the field off the screen.
 */
internal class FieldLeave(private val field: View, private val left: () -> Unit, private val dropped: () -> Unit) {
    private var pending = false
    private var handedOver = false

    /** The focus went and what was typed hasn't been sent or dropped yet: a row drawn again meanwhile leaves it as it is. */
    val waiting: Boolean get() = pending
    private val settle = field.guardedRunnable("change") {
        if (!pending) return@guardedRunnable
        pending = false
        if (field.isAttachedToWindow && field.isShown && field.isEnabled) left() else dropped()
    }

    /** The text goes to the field that takes this one's place: the focus it loses for that isn't its user leaving it. */
    fun handOver() { handedOver = true }

    fun lostFocus() {
        if (handedOver) {
            handedOver = false
            return
        }
        pending = true
        field.removeCallbacks(settle)
        tapped?.add(settle) ?: field.post(settle)
    }

    /** From the field's `onDetachedFromWindow`. */
    fun detached() {
        pending = false
        field.removeCallbacks(settle)
        field.runGuarded("change") { dropped() }
    }

    companion object {
        /** The fields a tap next to them has just left, while it does; null otherwise. */
        private var tapped: ArrayList<Runnable>? = null

        /** [blur] takes the focus off a field for a tap next to it: once it has, the field settles, before the tap goes on. */
        fun byTap(blur: () -> Unit) {
            val left = ArrayList<Runnable>()
            tapped = left
            try { blur() } finally { tapped = null }
            left.forEach(Runnable::run)
        }
    }
}
