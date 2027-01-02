/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.os.SystemClock
import android.text.Layout
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.i18n.Language
import dev.glassworks.notifications.NotificationStore.Entry
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayStage
import dev.glassworks.ui.Wrap
import dev.glassworks.ui.focusRing
import kotlin.math.cos

/** The alert takes every tap, but only its own buttons can answer it. */
internal class CriticalAlert(private val owner: NotificationOverlay, private val onHidden: () -> Unit) :
    FrameLayout(owner.context), Choreographer.FrameCallback {

    private val stage = OverlayStage(context, OverlayStage.Veil.FULL, opaqueFull = true)
    val lampBytes get() = stage.lampBytes
    private var alert: Entry? = null
    val active get() = alert != null
    private var panel: Panel? = null
    private var windowShown = owner.windowShown // made in a window that may be on screen already
    private var presence = 0f
    private var lastFrame = 0L
    private var scheduled = false

    init {
        visibility = GONE
        stage.setPresence(0f)
        addView(stage, LayoutParams(-1, -1))
    }

    fun show(entry: Entry?) {
        if (entry == null && visibility == GONE) return
        val changed = entry != alert
        if (changed) {
            alert = entry
            panel?.let {
                it.words.contentDescription = null
                it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
        if (entry != null) {
            val look = stage.applyTheme(owner.look.palette)
            val old = panel
            if (changed || old == null || old.look !== look || old.touch != owner.touch || old.language != Language.current) {
                // Removing the old subtree cancels any press already down, even on a button in the same position.
                stage.content.removeAllViews()
                panel = Panel(entry, look).also { stage.content.addView(it, LayoutParams(-1, -1)) }
            }
            visibility = VISIBLE
        }
        sync()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!owner.touch) return false
        if (active) super.dispatchTouchEvent(ev)
        return true // absorb a second tap while closing
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowShown = visibility == VISIBLE
        sync()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView !== this && panel != null) sync()
    }

    override fun onDetachedFromWindow() {
        windowShown = false
        sync()
        super.onDetachedFromWindow()
    }

    private fun sync() {
        if (visibility == GONE) return
        val awake = windowShown && isShown && owner.screenOn()
        val animate = awake && Motion.animatorsOn(context)
        if (!animate || (!active && presence == 1f)) {
            panel?.dot?.alpha = 1f
            cancelFrame()
        }
        if (!awake) stage.releaseLamp()
        if (!animate) {
            settle(if (active) 1f else 0f)
        } else if (!scheduled) {
            lastFrame = SystemClock.uptimeMillis()
            schedule()
        }
        panel?.pageIfNeeded()
        if (awake && active && presence == 1f) panel?.announce()
    }

    private fun schedule() {
        scheduled = true
        val frames = Choreographer.getInstance()
        if (active && presence == 1f) frames.postFrameCallbackDelayed(this, 32)
        else frames.postFrameCallback(this)
    }

    private fun cancelFrame() {
        if (scheduled) Choreographer.getInstance().removeFrameCallback(this)
        scheduled = false
    }

    override fun doFrame(frameTimeNanos: Long) {
        scheduled = false
        if (!Motion.animatorsOn(context)) return sync()
        val now = SystemClock.uptimeMillis()
        if (!active || presence < 1f) {
            val delta = (now - lastFrame).coerceAtLeast(0)
            lastFrame = now
            settle((presence + delta / (if (active) 260f else -180f)).coerceIn(0f, 1f))
            if (visibility == GONE) return
            if (presence == 1f) panel?.announce()
        } else {
            // At rest the only changing display list belongs to this tiny view.
            panel?.dot?.alpha = 0.7f + 0.3f * cos((now % 1600L) * (2.0 * Math.PI / 1600.0)).toFloat()
        }
        schedule()
    }

    private fun settle(value: Float) {
        presence = value
        val ease = value * value * (3f - 2f * value)
        stage.setPresence(ease)
        stage.content.translationY = (1f - ease) * owner.px(10f)
        if (!active && value == 0f) {
            visibility = GONE
            stage.content.removeAllViews()
            panel = null
            stage.releaseLamp()
            onHidden()
        }
    }

    /** One alert's words and actions. Keep both scroll positions across unrelated hub updates. */
    private inner class Panel(val entry: Entry, val look: OverlayStage.StageLook) : ViewGroup(owner.context) {
        val touch = owner.touch
        val language = Language.current
        private val n = entry.notification
        private val g = owner.g
        private val label = n.tag?.let { notificationText("notifications.criticalTag", "tag" to it.replace('_', ' ')) }
            ?: notificationText("notifications.critical")
        val dot = g.dot(look.rose)
        private val heading = g.text(64f, look.ink, 600).apply {
            text = n.title.ifEmpty { n.message }
            gravity = Gravity.CENTER
            letterSpacing = -0.032f
            breakStrategy = Layout.BREAK_STRATEGY_BALANCED
        }
        private val detail = g.text(18f, look.mu).apply {
            text = n.message
            gravity = Gravity.CENTER
            visibility = if (n.title.isEmpty() || n.message.isEmpty()) GONE else VISIBLE
        }
        val words = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                val size = owner.px(5.5f)
                addView(dot, before(size, size, 0f, owner.px(7f)))
                addView(g.label(label).apply { setTextColor(look.ink); gravity = Gravity.CENTER })
            }, LinearLayout.LayoutParams(-2, -2))
            addView(heading)
            addView(detail)
            heading.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            detail.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val buttons = Wrap(context, owner.px(10f), owner.px(10f), free = 0.5f)
        private val body = scroll(words)
        private val actions = scroll(buttons)

        init {
            if (touch) {
                // #230: a critical view is opened only by this explicit action.
                if (n.url != null) button(NotificationOverlay.OPEN_THE_VIEW) { owner.hub.openView(entry.id) }
                for (a in n.actions) button(a.title) { owner.tap(entry, a.id, a.uri) }
                button(notificationText("notifications.dismiss")) { owner.hub.dismiss(entry.id) }
            }
        }

        fun announce() {
            if (words.contentDescription == null) {
                words.contentDescription = listOf(label, n.title, n.message).filter { it.isNotEmpty() }.joinToString(". ")
            }
        }

        private fun scroll(child: View) = ScrollView(context).also {
            it.isFocusable = false // the buttons are a keyboard's stops, and the words once they're too long ([onLayout])
            it.addView(child, FrameLayout.LayoutParams(-1, -2))
            addView(it)
        }

        private fun button(caption: String, act: () -> Unit) {
            val first = buttons.childCount == 0
            buttons.addView(g.text(15f, if (first) look.primaryFg else look.ink, Inter.MEDIUM).apply {
                text = caption
                gravity = Gravity.CENTER
                minHeight = owner.px(48f)
                setPadding(owner.px(22f), owner.px(10f), owner.px(22f), owner.px(10f))
                background = if (first) g.surface(80f, look.primaryBg) else g.surface(80f, look.raised, look.edge)
                focusRing()
                setOnClickListener { if (active && panel === this@Panel && touch) act() }
            })
        }

        private var startY = 0
        private var gap = 0
        private fun exact(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        private fun atMost(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val small = w <= owner.px(350f) || maxOf(w, h) <= 520
            val upright = h > w
            val side = owner.px(if (small) 14f else if (upright) 32f else 48f)
            val width = (w - 2 * side).coerceAtLeast(1)
            val spacing = owner.px(if (small) 8f else 12f)
            gap = if (touch) spacing * 2 else 0
            val room = (h - owner.px(48f) - spacing - gap).coerceAtLeast(1)
            // Keep actions in reach. Even five multi-line buttons can't crowd the words off the panel.
            actions.measure(exact(width), atMost(if (touch) room * 2 / 3 else 0))
            val available = room - actions.measuredHeight
            val col = minOf(width, owner.px(788f))
            (heading.layoutParams as LinearLayout.LayoutParams).topMargin = spacing
            (detail.layoutParams as LinearLayout.LayoutParams).topMargin = spacing
            val maxSp = if (small) 34f else if (upright) 51f else 64f
            var sp = maxSp
            while (true) {
                heading.typeface = Inter.typeface(context, 600, sp)
                heading.textSize = sp
                val detailSp = when {
                    small || sp <= 34f -> 14f
                    sp < 48f -> 16f
                    else -> 18f
                }
                detail.typeface = Inter.typeface(context, Inter.REGULAR, detailSp)
                detail.textSize = detailSp
                body.measure(exact(col), atMost(available))
                if (sp <= 20f || (words.measuredHeight <= available && heading.lineCount <= 3)) break
                sp = maxOf(20f, sp - 5f)
            }
            val total = body.measuredHeight + gap + actions.measuredHeight
            startY = ((h - total) / 2 - h * 0.12f).toInt().coerceIn(spacing, spacing + available - body.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            fun center(view: View, y: Int) {
                val x = (width - view.measuredWidth) / 2
                view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
            }
            center(body, startY)
            body.isFocusable = words.height > body.height
            center(actions, body.bottom + gap)
            // Opaque buttons can sit in the glow. Keep even the last scrolled line on the checked ground.
            val reach = ((height - body.bottom).toFloat() / stage.lamp.measuredHeight.coerceAtLeast(1)).coerceIn(0f, 1f)
            stage.setLamp(0.94f * reach, 1f)
            pageIfNeeded()
        }

        // A Mirror has no way to swipe. Advance by a page with overlap, without animated scrolling.
        private var pagePending = false
        private val page = object : Runnable {
            override fun run() {
                pagePending = false
                val step = (body.height * 3 / 4).coerceAtLeast(1)
                body.scrollTo(0, if (body.canScrollVertically(1)) body.scrollY + step else 0)
                pageIfNeeded()
            }
        }

        fun pageIfNeeded() {
            val needed = !touch && active && windowShown && owner.screenOn() && isShown && words.height > body.height
            if (needed == pagePending) return
            pagePending = needed
            if (needed) postDelayed(page, 8000L) else removeCallbacks(page)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(page)
            pagePending = false
            super.onDetachedFromWindow()
        }
    }
}
