/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ScrollView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.onKeyboardCovers
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Keeps the field somebody types in above the on-screen keyboard, wherever it is on [page]: on a card, in More Info or on a
 * panel. The window is full screen and stays as large as it is under the keyboard ([onKeyboardCovers]), and so does the page
 * ([HostViewport]): nothing is laid out again for it. What scrolls around the field scrolls, as far as it goes, and the rest
 * of the way the whole page moves up. Once the keyboard is gone both are where they were, but for what somebody has scrolled
 * on by hand meanwhile.
 *
 * A dialog has a window of its own and makes its own room. Main thread.
 */
internal class FieldAboveKeyboard(private val page: ViewGroup) {
    private class Scrolled(val view: ScrollView, var from: Int, var to: Int)

    private var covered = 0

    /** The keyboard was opened for a field of this page. A web page's and another screen's are their own to close. */
    private var ours = false
    private val scrolled = ArrayList<Scrolled>()

    /** The page has another size (a turn): everything is somewhere else, so the way up is worked out from the start. */
    private var turned = false
    private val look = Runnable {
        val ours = ours
        if (turned) back()
        turned = false
        this.ours = ours // the keyboard is still the one it was
        // A card made again holds the keyboard for its new field (TypedFields). In a dialog somebody types on.
        if (typing() != null) show() else if (ours && page.hasWindowFocus() && page.rootView.findFocus()?.onCheckIsTextEditor() != true) gone()
    }

    /** Looks again after the layout that may come with what happened now. */
    private fun lookAgain() {
        page.removeCallbacks(look)
        if (covered > 0) page.post(look)
    }

    /** Another field took the focus, or the field went with its view. */
    private val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> lookAgain() }

    init {
        page.onKeyboardCovers(watching = { typing() != null }) { px ->
            covered = px
            page.removeCallbacks(look)
            if (turned && px > 0) lookAgain() else if (px > 0) show() else back()
        }
        // The keyboard can cover as much of the page as before.
        page.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (covered <= 0 || right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            turned = true
            lookAgain()
        }
        page.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.removeOnGlobalFocusChangeListener(focus)
                v.removeCallbacks(look)
                covered = 0
                back()
            }
        })
    }

    private fun typing(): TypingField? = (page.findFocus() as? TypingField)?.takeIf { it.isShown }

    private fun show() {
        val field = typing() ?: return
        // A dialog over the page has the keyboard: the page's own field only kept its focus.
        if (covered <= 0 || !page.hasWindowFocus()) return
        ours = true
        val box = field.typingBox
        val gap = (GAP_CSS * page.resources.displayMetrics.density).roundToInt()
        val top = page.top(box)
        // One that went out at the top with the field before it.
        if (top < 0) page.scrollBy(0, max(top - gap, -page.scrollY))
        var over = page.top(box) + box.height + gap - (page.height - covered)
        var parent = box.parent
        while (over > 0 && parent is View && parent !== page) {
            val view = parent
            if (view is ScrollView) {
                val before = view.scrollY
                // Never past the field's own top.
                view.scrollTo(view.scrollX, before + min(over, max(0, page.top(box) - page.top(view))))
                over -= view.scrollY - before
                note(view, before)
            }
            parent = view.parent
        }
        if (over > 0) page.scrollBy(0, min(over, max(0, page.top(box))))
    }

    private fun note(view: ScrollView, before: Int) {
        if (view.scrollY == before) return
        val was = scrolled.firstOrNull { it.view === view } ?: Scrolled(view, before, before).also { scrolled += it }
        if (was.to != before) was.from = before // scrolled by hand since
        was.to = view.scrollY
    }

    /** Nobody types on the page any more, and the keyboard is still open: both go. */
    private fun gone() {
        back()
        page.hideKeyboard()
    }

    private fun back() {
        ours = false
        for (s in scrolled.asReversed()) if (s.view.scrollY == s.to) s.view.scrollTo(s.view.scrollX, s.from)
        scrolled.clear()
        page.scrollTo(0, 0)
    }

    /** Where [view] starts from this view's top, as it's drawn now. */
    private fun View.top(view: View): Int {
        val at = IntArray(2)
        getLocationInWindow(at)
        val own = at[1]
        view.getLocationInWindow(at)
        return at[1] - own
    }

    private companion object {
        /** What stays free between the field and the keyboard. */
        const val GAP_CSS = 8f
    }
}
