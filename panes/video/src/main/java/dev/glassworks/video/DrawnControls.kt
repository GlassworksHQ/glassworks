/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.platform.Platform

/**
 * The full-screen player's controls for a screen reader: [host] draws them itself, so each one is a virtual view with a
 * name, as on the audio card ([dev.glassworks.ui.halo.AudioHalo]). Main thread.
 */
internal class DrawnControls(private val host: View, private val player: Player) : AccessibilityNodeProvider() {

    /** One control: a button, a slider when it has a [range], or only [words] to read. [id] stays the same from draw to draw. */
    class Control(
        val id: Int, val label: String, val bounds: RectF, val range: Range? = null, val picked: Boolean = false, val words: Boolean = false,
    )

    /** A slider from 0 to [max], at [at] now. */
    class Range(val max: Float, val at: Float, val percent: Boolean)

    interface Player {
        /** What's on the screen now, in reading order. One lying over another comes before it. */
        fun controls(): List<Control>
        fun press(id: Int)
        /** One step of a slider, forward or back. */
        fun step(id: Int, forward: Boolean)
        fun slideTo(id: Int, value: Float)
        /** A screen reader is at work here: the controls stay up, as after a touch. */
        fun used()
    }

    private var focus = NONE
    private var hovered = NONE
    private var seen = ""
    private val loc = IntArray(2)

    /** The control a screen reader rests on, or null. */
    val restsOn: Int? get() = focus.takeIf { it != NONE }

    /** What was here is gone, and nothing is drawn any more that could say so: no control has the reader's place now. */
    fun forget() {
        focus = NONE
        hovered = NONE
        seen = ""
    }

    private val manager get() = host.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

    /** After a draw: forgets a control that went, and says when one came, went or changed its name. */
    fun drawn() {
        if (focus == NONE && manager?.isEnabled != true) return
        val controls = player.controls()
        if (focus != NONE && controls.none { it.id == focus }) focus = NONE
        // The time passing on the timeline is no news.
        val now = controls.joinToString("|") { if (it.range == null) "${it.id} ${it.label} ${it.picked}" else "${it.id}" }
        if (now == seen) return
        seen = now
        if (manager?.isEnabled == true) host.post { host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) }
    }

    /** Explore by touch: a finger over a control says its name. True when there's one under it. */
    fun hover(e: MotionEvent): Boolean {
        if (manager?.let { it.isEnabled && it.isTouchExplorationEnabled } != true) return false
        val over = if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else player.controls().firstOrNull { it.bounds.contains(e.x, e.y) }
        val id = over?.id ?: NONE
        if (id != hovered) {
            val before = hovered
            hovered = id
            if (over != null) player.used()
            say(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            say(before, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        return over != null
    }

    private fun say(id: Int, type: Int) {
        if (id == NONE || manager?.isEnabled != true) return
        val control = player.controls().firstOrNull { it.id == id }
        val parent = host.parent ?: return
        @Suppress("DEPRECATION")
        val e = AccessibilityEvent.obtain(type)
        e.packageName = host.context.packageName
        e.className = className(control)
        e.contentDescription = control?.label
        e.setSource(host, id)
        parent.requestSendAccessibilityEvent(host, e)
    }

    private fun className(c: Control?): String = when {
        c?.range != null -> SeekBar::class.java.name
        c?.words == true -> TextView::class.java.name
        else -> Button::class.java.name
    }

    override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
        val controls = player.controls()
        if (id == HOST_VIEW_ID) {
            @Suppress("DEPRECATION")
            val info = AccessibilityNodeInfo.obtain(host)
            host.onInitializeAccessibilityNodeInfo(info)
            for (c in controls) info.addChild(host, c.id)
            return info
        }
        val c = controls.firstOrNull { it.id == id } ?: return null
        @Suppress("DEPRECATION")
        val info = AccessibilityNodeInfo.obtain(host, id)
        info.packageName = host.context.packageName
        info.className = className(c)
        info.setParent(host)
        info.contentDescription = c.label
        info.isEnabled = true
        info.isVisibleToUser = true
        info.isSelected = c.picked
        val bounds = Rect().also(c.bounds::roundOut)
        @Suppress("DEPRECATION")
        info.setBoundsInParent(bounds)
        host.getLocationOnScreen(loc)
        bounds.offset(loc[0], loc[1])
        info.setBoundsInScreen(bounds)
        info.isAccessibilityFocused = focus == id
        info.addAction(if (focus == id) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
            else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        val range = c.range
        if (c.words) return info
        if (range == null) {
            info.isClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            return info
        }
        val type = if (range.percent) AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT else AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(type, 0f, range.max, range.at)
        info.isScrollable = true
        if (range.at > 0f) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (range.at < range.max) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (Platform.hasSetProgressAction) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        return info
    }

    override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
        if (id == HOST_VIEW_ID) return host.performAccessibilityAction(action, arguments)
        if (action == AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) { // also of a control that has gone since
            if (focus != id) return false
            player.used()
            focus = NONE
            say(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            return true
        }
        val c = player.controls().firstOrNull { it.id == id } ?: return false
        player.used()
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focus == id) return false
                val before = focus
                focus = id
                say(before, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                say(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
            }
            AccessibilityNodeInfo.ACTION_CLICK -> {
                if (c.range != null || c.words) return false
                say(id, AccessibilityEvent.TYPE_VIEW_CLICKED) // first: pressing it can take it off the screen
                player.press(id)
            }
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                if (c.range == null) return false
                player.step(id, action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                say(id, AccessibilityEvent.TYPE_VIEW_SCROLLED)
            }
            android.R.id.accessibilityActionSetProgress -> {
                val range = c.range ?: return false
                if (arguments?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) != true) return false
                player.slideTo(id, arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE).coerceIn(0f, range.max))
                say(id, AccessibilityEvent.TYPE_VIEW_SCROLLED)
            }
            else -> return false
        }
        return true
    }

    private companion object { const val NONE = Int.MIN_VALUE }
}
