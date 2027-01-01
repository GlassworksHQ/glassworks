/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.SeekBar
import dev.glassworks.edge.EdgeLights
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.halo.AudioPanel.Kind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

private val T = Catalog("ui")

/** Shared dashboard controls for music and audio-only links. Only an open card takes outside taps. */
@SuppressLint("ViewConstructor")
class AudioHalo(context: Context, private val owner: String) : FrameLayout(context) {
    enum class Control { PLAY_PAUSE, SKIP, SEEK, PREVIOUS_NEXT, CLOSE }

    data class Content(
        val key: String,
        val title: String,
        val subtitle: String = "",
        val artist: String = subtitle,
        val artworkKey: String? = null,
        val source: String,
        val playing: Boolean = true,
        val loading: Boolean = false,
        val error: Boolean = false,
        val live: Boolean = false,
        val durationMs: Long = 0,
        val controls: Set<Control> = emptySet(),
        val controlledFrom: String = source,
        /** Audio links need a way back to Stop, even on a stream that never ends. */
        val keepHandle: Boolean = false,
    )

    /** What the card's buttons do. Main thread. */
    interface Controls {
        fun playPause() {}
        /** Plays a failed item again (the Play button while [Content.error]). */
        fun retry() {}
        fun seekBy(deltaMs: Long) {}
        fun seekTo(ms: Long) {}
        fun previous() {}
        fun next() {}
        fun close() {}
        fun hide() {}
        /** Where playback is now, ms, or -1 when unknown. */
        fun positionMs(): Long = -1
    }

    /** The volume the card's slider shows and moves: the panel's, or the source's own (Music Assistant's). */
    interface Volume {
        val level: Float
        val muted: Boolean
        fun set(level: Float)
        fun mute(on: Boolean)
    }

    var input: Input = Input.TOUCH
        set(v) { field = v; sync() }
    var theme: () -> Themes.Pick = { Themes.DEFAULT }
    var controls: Controls? = null
    var volume: Volume? = null
    var now: () -> Long = SystemClock::uptimeMillis
    var motion: () -> Boolean = { Motion.animatorsOn(context) }
    var onRaised: (Boolean) -> Unit = {}
    var onShown: (Boolean) -> Unit = {}
    var onArtwork: (Boolean) -> Unit = {}
    var cover: Bitmap? = null
        set(value) { if (field !== value) { field = value; panel.artworkChanged() } }

    var lights: EdgeLights? = null
        set(value) {
            if (field === value) return
            field?.removeListener(lightsChanged)
            field?.audioPanels?.remove(panel)
            field?.cover(owner, null)
            field = value
            value?.audioPanels?.add(panel)
            value?.addListener(lightsChanged)
            sync()
        }

    private val lightsChanged: () -> Unit = { if (content != null || exiting) sync() }
    private val suppressed get() = lights?.timerDone == true || lights?.sparkShowing == true
    private val touch get() = input == Input.TOUCH
    private val d = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var content: Content? = null
    private var palette: Themes.Palette? = null
    internal var look = OverlayLook(Themes.DEFAULT.palette)
        private set
    private val panel = AudioPanel(context, this)
    private var lastTouch = 0L
    private var peekAt = -1L
    private var hidden = false
    private var released = false
    private var exiting = false
    private var showing: Kind? = null
    private val ticker = Runnable { tick() }
    private val finishExit = Runnable { exiting = false; sync() }
    private val finishGuard = Runnable { guard.setEmpty(); if (!exiting && parts.isEmpty()) show(false) }
    private val guard = RectF()
    private val ease = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)

    enum class Part { SHEET, OPEN, GRAB, PLAY, BACK, FORWARD, PREVIOUS, NEXT, CLOSE, RAIL, MUTE, VOLUME }
    internal val parts = java.util.EnumMap<Part, RectF>(Part::class.java)

    /** The panel draws locally. Touch, TalkBack and the dashboard use the same bounds in the host. */
    fun rect(part: Part): RectF? = if (exiting) null else parts[part]?.let { RectF(it).apply { offset(panel.left.toFloat(), panel.top.toFloat()) } }
    fun tabCenterX() = width / 2f

    var isOpen = false
        private set(value) {
            if (field == value) return
            field = value
            onRaised(value)
        }

    private val peekMs get() = if (touch) PEEK_MS else PEEK_MIRROR_MS
    private fun held(n: Content) = !touch && (!n.playing || n.error)
    val peeking: Boolean get() = content?.let {
        !isOpen && !hidden && !suppressed && (held(it) ||
            peekAt >= 0 && (now() - peekAt < peekMs || pressing || a11yFocus != NO_NODE))
    } == true

    init {
        addView(panel)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun update(c: Content?) {
        val before = content
        val p = theme().palette
        val restyled = p != palette
        if (restyled) { palette = p; look = OverlayLook(p) }
        content = c
        val changed = before?.key != c?.key
        val started = c?.playing == true && before?.playing != true
        if (changed || started) {
            nodesSeen = ""
            contentDescription = null
            hidden = false
            peekAt = if (c != null && !isOpen) now() else -1L
            if (changed) cancelPress()
        }
        if (before != null && c != null && before.artworkKey != c.artworkKey) {
            onArtwork(false)
            cover = null
        }
        if (before?.playing != c?.playing || before?.controls != c?.controls) {
            cancelPress()
            lastTouch = now()
        }
        if (c == before && !restyled) { tick(); return }
        sync()
    }

    fun refresh() {
        update(content)
        if (showing != null && !exiting) sync()
    }

    private fun show(visible: Boolean) {
        val target = if (visible) VISIBLE else GONE
        if (visibility == target) return
        visibility = target
        onShown(visible)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (changed || showing == null || panel.isLayoutRequested) sync()
    }

    private fun sync() {
        removeCallbacks(ticker)
        val n = content
        if (released || n == null || suppressed || hidden || !touch) isOpen = false
        val state = when {
            released || n == null || suppressed || hidden -> null
            isOpen -> Kind.CARD
            peeking -> if (touch) Kind.PILL else Kind.MIRROR
            touch -> Kind.HANDLE
            else -> null
        }
        // A visible parent is needed for the first layout, even before the panel knows its size.
        if (state != null) show(true)
        if (state != null && (width == 0 || height == 0)) return
        val old = showing
        if (exiting && !suppressed && !released && (state == null || state == Kind.HANDLE)) return
        if (exiting) { removeCallbacks(finishExit); exiting = false }
        if (old != state) {
            a11yFocus = NO_NODE
            hovered = NO_NODE
            nodesSeen = ""
            cancelPress()
            panel.animate().cancel()
            if (panel.visibility == VISIBLE && old != null && state != Kind.CARD && state != Kind.PILL && motion() && !released && !suppressed) {
                exit()
                return
            }
        }
        showing = state
        parts.clear()
        if (state == null || n == null) {
            panel.animate().cancel()
            panel.clear()
            onArtwork(false)
            cover = null
            lights?.cover(owner, null)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            contentDescription = null
            if (guard.isEmpty) show(false)
            return
        }
        val wasVisible = panel.visibility == VISIBLE
        panel.place(n, state)
        if (panel.visibility != VISIBLE) {
            cancelPress()
            if (isOpen) {
                // An expanded notification took the space. Return to the handle if there's room.
                showing = null
                close()
                return
            }
        }
        // The handle can reopen the same card without another fetch or decode.
        onArtwork(panel.visibility == VISIBLE)
        if (panel.visibility != VISIBLE) cover = null
        if (a11yFocus != NO_NODE && Part.entries[a11yFocus] !in parts) a11yFocus = NO_NODE
        if (panel.visibility == VISIBLE && (old != state || !wasVisible)) {
            val animate = motion()
            panel.alpha = if (animate) 0f else 1f
            panel.translationY = if (animate) 8 * d else 0f
            panel.scaleX = if (animate && isOpen) 0.9f else 1f
            panel.scaleY = if (animate && isOpen) 0.82f else 1f
            if (animate) panel.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setInterpolator(ease).setDuration(OPEN_MS).start()
        }
        lights?.cover(owner, if (touch && panel.visibility == VISIBLE)
            RectF(panel.left.toFloat(), panel.top.toFloat(), panel.right.toFloat(), panel.bottom.toFloat()) else null)
        importantForAccessibility = if (touch) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        accessibilityLiveRegion = if (state == Kind.PILL || isOpen) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        val description = when {
            panel.visibility != VISIBLE || state == Kind.HANDLE -> null
            isOpen -> listOf(T("ui.halo.controls_for", "title" to n.title), n.subtitle, panel.guidance)
                .filter { it.isNotBlank() }.joinToString(". ")
            else -> listOf(n.title, n.artist).filter { it.isNotBlank() }.joinToString(". ")
        }
        // Android announces a changed live-region description itself. Send a separate event
        // only when controls change without changing the description, such as Pause becoming Play.
        val descriptionChanged = contentDescription != description
        contentDescription = description
        nodesChanged(n, descriptionChanged)
        tick()
    }

    /** Finish a pending fade synchronously when another layer needs the space this frame. */
    fun finishExitNow() {
        if (!exiting) return
        removeCallbacks(finishExit)
        finishExit.run()
    }

    private fun exit() {
        // Retain the drawing geometry until the fade finishes, but retire all hit targets now.
        exiting = true
        showing = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        panel.animate().alpha(0f).translationY(8 * d).setDuration(CLOSE_MS).start()
        postDelayed(finishExit, CLOSE_MS)
    }

    /** Only an open card monitors volume. A moving timeline invalidates its own small view. */
    private fun tick() {
        removeCallbacks(ticker)
        val n = content ?: return
        if (released || suppressed || hidden || exiting || panel.visibility != VISIBLE) return
        val t = now()
        val busy = pressing || a11yFocus != NO_NODE
        var delay = when {
            isOpen && !busy -> lastTouch + (if (n.playing) IDLE_MS else IDLE_PAUSED_MS) - t
            !isOpen && panel.kind != Kind.HANDLE && !held(n) && !busy ->
                peekAt + peekMs - (if (motion()) CLOSE_MS else 0L) - t
            else -> Long.MAX_VALUE
        }
        if (delay <= 0) {
            if (isOpen) close() else { peekAt = -1; sync() }
            return
        }
        if (panel.kind == Kind.HANDLE) return
        if (n.playing && n.durationMs > 0 && !n.live && !scrubbing) {
            panel.updateTime()
            delay = minOf(delay, TICK_MS)
        }
        if (isOpen && volume != null) {
            if (panel.updateVolume()) nodesChanged(n)
            delay = minOf(delay, TICK_MS)
        }
        if (delay != Long.MAX_VALUE) postDelayed(ticker, delay)
    }

    fun back(): Boolean {
        if (!isOpen) return false
        close()
        return true
    }

    private fun open() {
        peekAt = -1
        lastTouch = now()
        isOpen = true
        sync()
    }

    private fun close() {
        isOpen = false
        peekAt = -1
        sync()
    }

    private fun canDismissPreview(c: Content) = !c.keepHandle || showing == Kind.PILL

    private fun dismissPreview(c: Content): Boolean {
        if (!canDismissPreview(c)) return false
        if (c.keepHandle) close() else dismiss(false)
        return true
    }

    /** A second tap where × was must not land on a dashboard switch or the next track. */
    private fun dismiss(stop: Boolean) {
        rect(Part.CLOSE)?.let {
            guard.set(it)
            removeCallbacks(finishGuard)
            postDelayed(finishGuard, ViewConfiguration.getDoubleTapTimeout().toLong())
        }
        hidden = true
        close()
        if (stop) controls?.close() else controls?.hide()
    }

    fun release() {
        released = true
        removeCallbacks(finishGuard)
        guard.setEmpty()
        content = null
        lights = null
        sync()
    }

    private var pressing = false
    private var voided = false
    private var downPart: Part? = null
    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false
    private var scrubFrac = 0f
    private var velocity: VelocityTracker? = null

    private fun cancelPress() {
        if (pressing) voided = true
        if (scrubbing) {
            scrubbing = false
            if (voided) panel.updateTime()
        }
        velocity?.recycle()
        velocity = null
    }

    internal fun position(n: Content) = if (scrubbing) (scrubFrac * n.durationMs).toLong() else controls?.positionMs() ?: -1L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!touch) return false
        val x = e.x - panel.left
        val y = e.y - panel.top
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelPress()
            pressing = false
            if (guard.contains(e.x, e.y) || exiting && x in 0f..panel.width.toFloat() && y in 0f..panel.height.toFloat()) return true
            if (exiting || parts.isEmpty() || !isOpen && (x !in 0f..panel.width.toFloat() || y !in 0f..panel.height.toFloat())) return false
            downX = x
            downY = y
            downPart = nodeAt(x, y) ?: if (isOpen) null else Part.OPEN
            pressing = true
            voided = false
            velocity = VelocityTracker.obtain()
        }
        if (!pressing) return true
        velocity?.addMovement(e)
        lastTouch = now()
        val n = content
        val part = downPart
        if (e.actionMasked == MotionEvent.ACTION_CANCEL || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) cancelPress()
        if (!voided && n != null) {
            if (part == Part.RAIL) {
                scrubbing = true
                scrubFrac = panel.fraction(x)
                panel.updateTime()
            }
            if (part == Part.VOLUME) parts[part]?.let { setVolume(x, it) }
        }
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            val up = downY - y
            val speed = velocity?.let { it.computeCurrentVelocity(1000); -it.yVelocity / d } ?: 0f
            val tap = abs(up) <= slop && abs(downX - x) <= slop
            val swipe = abs(up) > slop && abs(up) > abs(downX - x)
            val outside = parts[Part.SHEET]?.contains(downX, downY) != true
            pressing = false
            cancelPress()
            if (!voided && n != null) when {
                part == Part.RAIL -> seekTo((scrubFrac * n.durationMs).toLong())
                part == Part.VOLUME -> Unit
                isOpen && outside -> close()
                swipe && up < 0 && (up < -16 * d || speed < -500) -> if (isOpen) close() else dismissPreview(n)
                swipe && !isOpen && (up > 94 * d || speed > 500) -> open()
                tap && part != null && (nodeAt(x, y) == part || part == Part.OPEN && nodeAt(x, y) == null) -> press(part, n)
            }
        }
        tick()
        return true
    }

    private fun press(p: Part, c: Content) {
        when (p) {
            Part.OPEN -> open()
            Part.PLAY -> if (c.error) controls?.retry() else controls?.playPause()
            Part.BACK -> seekBy(-SKIP_MS)
            Part.FORWARD -> seekBy(SKIP_MS)
            Part.PREVIOUS -> controls?.previous()
            Part.NEXT -> controls?.next()
            Part.CLOSE -> dismiss(true)
            Part.MUTE -> volume?.let { it.mute(!it.muted); panel.updateVolume(); panel.invalidate() }
            Part.GRAB -> close()
            else -> Unit
        }
    }

    private fun seekBy(deltaMs: Long) {
        controls?.seekBy(deltaMs)
        panel.updateTime()
    }

    private fun seekTo(ms: Long) {
        controls?.seekTo(ms)
        panel.updateTime()
    }

    private fun setVolume(x: Float, rail: RectF) {
        val inset = 8 * d
        setLevel(((x - rail.left - inset) / (rail.width() - inset * 2).coerceAtLeast(1f)).coerceIn(0f, 1f))
    }

    private fun setLevel(level: Float) {
        val v = volume ?: return
        if (v.muted && level > 0f) v.mute(false)
        v.set(level.coerceIn(0f, 1f))
        panel.updateVolume()
    }

    private var kiosk: dev.glassworks.KioskPrefs? = null
    private val themeChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in dev.glassworks.KioskPrefs.THEME_KEYS) post { if (isAttachedToWindow && content != null) refresh() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        kiosk = runCatching { dev.glassworks.KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
        released = false
        sync()
    }

    override fun onDetachedFromWindow() {
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        released = true
        cancelPress()
        sync()
        super.onDetachedFromWindow()
    }

    // --- TalkBack: the open card's controls as virtual views

    private var a11yFocus = NO_NODE
    private var hovered = NO_NODE
    private var nodesSeen = ""
    private val nodes = SheetNodes()
    private val a11yManager get() = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? =
        if (!exiting && touch && parts.isNotEmpty() && content != null) nodes else null

    /** The parts TalkBack reaches, in reading order: only the controls this source offers. */
    private fun nodeParts(): List<Part> = if (exiting) emptyList() else NODE_ORDER.filter { it in parts }

    private fun label(p: Part, c: Content): String = when (p) {
        Part.OPEN -> T("ui.halo.tab", "title" to c.title)
        Part.GRAB -> T("ui.halo.close_controls")
        Part.CLOSE -> T("ui.halo.close")
        Part.PLAY -> when {
            c.error -> T("ui.halo.try_again")
            c.playing || c.loading -> T("ui.halo.pause")
            else -> T("ui.halo.play")
        }
        Part.BACK -> T("ui.halo.back", "seconds" to SKIP_MS / 1000)
        Part.FORWARD -> T("ui.halo.forward", "seconds" to SKIP_MS / 1000)
        Part.PREVIOUS -> T("ui.halo.previous")
        Part.NEXT -> T("ui.halo.next")
        Part.RAIL -> controls?.positionMs()?.takeIf { it >= 0 }?.let { T("ui.halo.position.at", "at" to time(it), "length" to time(c.durationMs)) }
            ?: T("ui.halo.position")
        Part.MUTE -> if (volume?.muted == true) T("ui.halo.unmute") else T("ui.halo.mute")
        Part.VOLUME -> T("ui.halo.volume")
        Part.SHEET -> ""
    }

    /** Tells TalkBack when the card's controls changed (a button came or went, Play became Pause). */
    private fun nodesChanged(c: Content, descriptionChanged: Boolean = false) {
        if (getAccessibilityNodeProvider() == null || a11yManager?.isEnabled != true) return
        val seen = c.key + nodeParts().joinToString(",") { if (it == Part.RAIL) it.name else label(it, c) }
        if (seen == nodesSeen) return
        nodesSeen = seen
        if (!descriptionChanged) post { sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) }
    }

    private fun sendNodeEvent(id: Int, type: Int) {
        if (a11yManager?.isEnabled != true) return
        val p = Part.entries.getOrNull(id) ?: return
        val c = content ?: return
        val host = parent ?: return
        @Suppress("DEPRECATION")
        val e = AccessibilityEvent.obtain(type)
        e.packageName = context.packageName
        e.className = nodeClass(p)
        e.contentDescription = label(p, c)
        e.setSource(this, id)
        host.requestSendAccessibilityEvent(this, e)
    }

    private fun nodeClass(p: Part): String = if (p == Part.RAIL || p == Part.VOLUME) SeekBar::class.java.name else Button::class.java.name

    private fun nodeAt(x: Float, y: Float): Part? = NODE_ORDER.firstOrNull { parts[it]?.contains(x, y) == true }

    /** Explore by touch: a finger over a control speaks it. */
    override fun dispatchHoverEvent(e: MotionEvent): Boolean {
        val am = a11yManager
        if (getAccessibilityNodeProvider() != null && am != null && am.isEnabled && am.isTouchExplorationEnabled) {
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                    val p = nodeAt(e.x - panel.left, e.y - panel.top)
                    hover(p?.ordinal ?: NO_NODE)
                    if (p != null) return true
                }
                MotionEvent.ACTION_HOVER_EXIT -> hover(NO_NODE)
            }
        }
        return super.dispatchHoverEvent(e)
    }

    private fun hover(id: Int) {
        if (id == hovered) return
        val before = hovered
        hovered = id
        if (id != NO_NODE) sendNodeEvent(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        if (before != NO_NODE) sendNodeEvent(before, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
    }

    private inner class SheetNodes : AccessibilityNodeProvider() {
        private val host = this@AudioHalo
        private val bounds = Rect()
        private val loc = IntArray(2)

        override fun createAccessibilityNodeInfo(id: Int): AccessibilityNodeInfo? {
            if (id == HOST_VIEW_ID) {
                @Suppress("DEPRECATION")
                val info = AccessibilityNodeInfo.obtain(host)
                host.onInitializeAccessibilityNodeInfo(info)
                for (p in nodeParts()) info.addChild(host, p.ordinal)
                return info
            }
            val p = Part.entries.getOrNull(id)?.takeIf { it in nodeParts() } ?: return null
            val c = content ?: return null
            val rc = rect(p) ?: return null
            @Suppress("DEPRECATION")
            val info = AccessibilityNodeInfo.obtain(host, id)
            info.packageName = context.packageName
            info.className = nodeClass(p)
            info.setParent(host)
            info.contentDescription = label(p, c)
            info.isEnabled = true
            info.isVisibleToUser = true
            rc.roundOut(bounds)
            @Suppress("DEPRECATION")
            info.setBoundsInParent(bounds)
            host.getLocationOnScreen(loc)
            bounds.offset(loc[0], loc[1])
            info.setBoundsInScreen(bounds)
            if (a11yFocus == id) {
                info.isAccessibilityFocused = true
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
            } else {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
            }
            if (p == Part.OPEN && canDismissPreview(c)) {
                info.isDismissable = true
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, T("ui.halo.hide")))
            }
            when (p) {
                Part.RAIL -> {
                    val pos = (controls?.positionMs() ?: 0L).coerceAtLeast(0L)
                    val max = c.durationMs / 1000f
                    val now = (pos / 1000f).coerceIn(0f, max)
                    info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, max, now)
                    slider(info, now > 0f, now < max)
                }
                Part.VOLUME -> {
                    val v = volume
                    val lvl = if (v == null || v.muted) 0f else v.level.coerceIn(0f, 1f) * 100f
                    info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, lvl)
                    slider(info, lvl > 0f, lvl < 100f)
                }
                else -> {
                    info.isClickable = true
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                }
            }
            return info
        }

        private fun slider(info: AccessibilityNodeInfo, back: Boolean, forward: Boolean) {
            info.isScrollable = true
            if (back) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (forward) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (Platform.hasSetProgressAction) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        }

        override fun performAction(id: Int, action: Int, arguments: Bundle?): Boolean {
            if (id == HOST_VIEW_ID) return host.performAccessibilityAction(action, arguments)
            val p = Part.entries.getOrNull(id)?.takeIf { it in nodeParts() } ?: return false
            val c = content ?: return false
            lastTouch = now() // TalkBack at work keeps the card up, as a touch does
            val ok = when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocus == id) return false
                    val before = a11yFocus
                    a11yFocus = id
                    if (before != NO_NODE) sendNodeEvent(before, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    sendNodeEvent(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocus != id) return false
                    a11yFocus = NO_NODE
                    sendNodeEvent(id, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    tick() // the idle wait starts again
                    return true
                }
                AccessibilityNodeInfo.ACTION_DISMISS -> p == Part.OPEN && dismissPreview(c)
                AccessibilityNodeInfo.ACTION_CLICK -> p != Part.RAIL && p != Part.VOLUME && run { press(p, c); true }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    val sign = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
                    when (p) {
                        Part.RAIL -> { seekBy(sign * SKIP_MS); true }
                        Part.VOLUME -> volume?.let { setLevel((if (it.muted) 0f else it.level) + sign * VOLUME_STEP); true } ?: false
                        else -> false
                    }
                }
                android.R.id.accessibilityActionSetProgress -> {
                    val v = arguments?.takeIf { it.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) }
                        ?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)
                    when {
                        v == null -> false
                        p == Part.RAIL -> { seekTo((v * 1000f).toLong().coerceIn(0L, c.durationMs)); true }
                        p == Part.VOLUME -> { setLevel(v / 100f); true }
                        else -> false
                    }
                }
                else -> false
            }
            if (ok) {
                sendNodeEvent(id, if (action == AccessibilityNodeInfo.ACTION_CLICK) AccessibilityEvent.TYPE_VIEW_CLICKED else AccessibilityEvent.TYPE_VIEW_SCROLLED)
                panel.invalidate()
            }
            return ok
        }
    }

    companion object {
        const val PEEK_MS = 4_400L
        const val PEEK_MIRROR_MS = 6_400L
        const val OPEN_MS = 260L
        const val CLOSE_MS = 180L
        const val IDLE_MS = 8_000L
        const val IDLE_PAUSED_MS = 20_000L
        const val SKIP_MS = 10_000L
        const val VOLUME_STEP = 0.1f
        const val TICK_MS = 500L
        private const val NO_NODE = Int.MIN_VALUE
        private val NODE_ORDER = listOf(Part.OPEN, Part.GRAB, Part.CLOSE, Part.RAIL, Part.PREVIOUS, Part.BACK,
            Part.PLAY, Part.FORWARD, Part.NEXT, Part.MUTE, Part.VOLUME)

        /** "0:42", "12:05", "1:02:09". */
        fun time(ms: Long): String {
            val total = max(0, ms / 1000)
            val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
        }
    }
}
