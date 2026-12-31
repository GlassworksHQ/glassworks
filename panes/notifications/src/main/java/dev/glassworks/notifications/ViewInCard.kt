/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.annotation.SuppressLint
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.ViewProblem

/** The page's way to draw a dashboard view beside itself ([dev.glassworks.engine.Page.openBlock]). Null: it draws none. */
typealias OpenBlock = (block: ViewBlock, done: (view: View?, problem: ViewProblem?) -> Unit) -> AutoCloseable?

/**
 * A dashboard view inside a notification's card ([ViewSize.CARD]): its cards, live, for people to use as on the
 * dashboard. It asks the page for them while it's [open], and shows what it last had until they come. When the page can't
 * draw this view (a card that needs a browser, an address that is no view, the browser engine), [onCannot] hears it and
 * the notification opens half the screen instead. While Home Assistant is away it says so and asks again. Main thread.
 */
@SuppressLint("ViewConstructor") // made in code only
internal class ViewInCard(
    private val o: NotificationOverlay,
    val url: String,
    private val onCannot: () -> Unit,
    /** More Info or a pop-up that one of its cards opened covers the page (true), or is gone again (false). */
    private val onSheet: (Boolean) -> Unit,
    /** One of its cards opened a dialog that nobody hears close ([ViewBlock.Use.onDialog]). */
    private val onDialog: () -> Unit,
) : FrameLayout(o.context) {
    /** Its own: a view's callbacks go nowhere while it's off the screen, as this is when a newer card takes its place. */
    private val later = Handler(Looper.getMainLooper())
    private val again = Runnable { ask() }
    private var block: AutoCloseable? = null
    private var isOpen = false

    /** The page said it can't draw the view. */
    private var failed = false

    /** What shows is that Home Assistant is away. */
    private var away = false

    /** The cards have no surface of their own: they are drawn straight on the notification's glass, for its colors. */
    private var ink = ink()

    private fun ink() = ViewBlock.Ink(dark = !o.look.light, text = o.look.colors.tx, quiet = o.look.colors.mu, ground = o.look.glass)

    /** [onSheet] said true last. It stays so while the view is asked for again: the new one hears when the sheet is gone. */
    private var aside = false

    /** It has something to show: the view, or why there is none. */
    var settled = false
        private set
    var onSettled: (() -> Unit)? = null

    /** Someone used it since it was made. */
    private var used = false
    var onUsed: (() -> Unit)? = null

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, o.px(RADIUS_DP).toFloat())
        }
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        ask()
    }

    /**
     * Lets the view go. It keeps its room, so that a card that comes back has its height at once, but isn't seen until
     * it's drawn again: a door may have been unlocked meanwhile.
     */
    fun close() {
        if (!isOpen) return
        isOpen = false
        later.removeCallbacks(again)
        block?.close()
        block = null
        getChildAt(0)?.visibility = INVISIBLE
    }

    private fun sheet(open: Boolean) {
        if (aside == open || open && !isOpen) return
        aside = open
        onSheet(open)
    }

    private fun ask() {
        if (!isOpen) return
        failed = false
        later.removeCallbacks(again)
        block?.close()
        block = null
        val at = HaUrls.view(url)
        val width = o.px(NotificationOverlay.VIEW_DP) - 2 * o.px(NotificationOverlay.CARD_SIDE_DP)
        val asked = at?.let {
            val use = ViewBlock.Use(::sheet, aside) { if (isOpen) onDialog() }
            o.openBlock?.invoke(ViewBlock(it.dashboard, it.view, width, clearCards = true, use = use, ink = ink), ::answered)
        }
        if (asked == null) later.post { if (isOpen) cannot() } else block = asked
    }

    private fun answered(view: View?, problem: ViewProblem?) {
        if (!isOpen) return
        when {
            view != null -> put(view)
            problem == ViewProblem.OFFLINE -> {
                put(offline(), away = true)
                later.postDelayed(again, RETRY_MS)
            }
            else -> cannot()
        }
    }

    private fun cannot() {
        failed = true
        onCannot()
    }

    /** The card holds an update of its notification now. One that came just before [onCannot] was told missed it. */
    fun updated() {
        if (failed) later.post { if (isOpen && failed) onCannot() }
    }

    private fun offline() = o.g.text(14f, o.g.colors.mu).apply {
        text = notificationText("notifications.viewOffline")
        gravity = Gravity.CENTER
        setPadding(o.px(16f), o.px(28f), o.px(16f), o.px(28f))
    }

    /** The overlay's look or language may have changed. The page draws the view again for another language by itself. */
    fun restyle() {
        val now = ink()
        if (now != ink) {
            ink = now
            ask()
        }
        if (!away || !isOpen) return
        removeAllViews()
        addView(offline(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun put(view: View, away: Boolean = false) {
        this.away = away
        later.removeCallbacks(again)
        removeAllViews()
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        settled = true
        onSettled?.invoke()
    }

    /** Closed, there is nothing to use. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return true
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) use()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        use()
        return super.dispatchKeyEvent(event)
    }

    /** TalkBack moves over the cards and presses them without a touch. */
    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED || event.eventType == AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) use()
        return super.onRequestSendAccessibilityEvent(child, event)
    }

    private fun use() {
        if (used || !isOpen) return
        used = true
        onUsed?.invoke()
    }

    companion object {
        const val RADIUS_DP = 14f
        const val RETRY_MS = 10_000L
    }
}
