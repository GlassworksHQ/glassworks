/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Rect
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup

/**
 * Taps on [group]'s children where they run past it ([CardSpill] draws them there). A browser hits what it draws, but
 * Android only offers a view the touches inside each of its parents' bounds. So while the group spills, every box from
 * its parent up to the [VitroView] hands on a touch none of its own children took, if one of the group's children is
 * there and nothing drawn later covers it. A scroll that takes the gesture over cancels it as usual.
 */
internal class SpillTouch(private val group: ViewGroup) {
    private val hosts = ArrayList<ViewGroup>(0)

    fun start() {
        if (hosts.isNotEmpty()) return
        var p = group.parent
        while (p is ViewGroup && p !is VitroView) {
            val delegate = p.touchDelegate as? Delegate ?: if (p.touchDelegate == null) Delegate(p) else null
            if (delegate != null) {
                delegate.groups += group
                p.touchDelegate = delegate
                hosts += p
            }
            p = p.parent
        }
    }

    fun stop() {
        for (host in hosts) {
            val delegate = host.touchDelegate as? Delegate ?: continue
            delegate.groups -= group
            if (delegate.groups.isEmpty()) host.touchDelegate = null
        }
        hosts.clear()
    }

    /** One [host]'s: two cards in a row can both spill. Its own bounds are empty, for TalkBack finds each button itself. */
    private class Delegate(private val host: ViewGroup) : TouchDelegate(Rect(), host) {
        val groups = ArrayList<ViewGroup>(1)
        private val box = Rect()
        private var target: View? = null

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                target = groups.firstNotNullOfOrNull { childAt(it, event.x.toInt() + host.scrollX, event.y.toInt() + host.scrollY) }
            }
            val to = target ?: return false
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) target = null
            if (!to.isAttachedToWindow) return false
            boxOf(to)
            val copy = MotionEvent.obtain(event)
            copy.offsetLocation((host.scrollX - box.left).toFloat(), (host.scrollY - box.top).toFloat())
            return try {
                to.dispatchTouchEvent(copy)
            } finally {
                copy.recycle()
            }
        }

        private fun boxOf(v: View) {
            box.set(0, 0, v.width, v.height)
            host.offsetDescendantRectToMyCoords(v, box)
        }

        private fun childAt(group: ViewGroup, x: Int, y: Int): View? {
            if (!group.isShown) return null
            for (i in group.childCount - 1 downTo 0) {
                val child = group.getChildAt(i)
                boxOf(child)
                if (box.contains(x, y)) return child.takeUnless { covered(it, x, y) }
            }
            return null
        }

        /** Whether a view drawn after [v], at any level up to [host], is at ([x], [y]) too. */
        private fun covered(v: View, x: Int, y: Int): Boolean {
            var below = v
            while (below !== host) {
                val parent = below.parent as? ViewGroup ?: return true
                for (i in parent.indexOfChild(below) + 1 until parent.childCount) {
                    val later = parent.getChildAt(i)
                    if (later.visibility != View.VISIBLE) continue
                    boxOf(later)
                    if (box.contains(x, y)) return true
                }
                below = parent
            }
            return false
        }
    }
}
