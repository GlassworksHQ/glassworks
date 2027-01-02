/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import dev.glassworks.i18n.Language
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.TextUtils
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.PageCapture
import dev.glassworks.frame.Input
import dev.glassworks.notifications.NotificationStore.Entry
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.QuietMotion
import dev.glassworks.ui.TightRow
import dev.glassworks.ui.Wrap
import dev.glassworks.ui.dismissAction
import dev.glassworks.ui.focusRing
import dev.glassworks.KioskPrefs
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.ceil

/** A [LinearLayout] child's place, [top] px below the one before it. */
internal fun below(w: Int, h: Int, weight: Float, top: Int) = LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top }

/** The same, [end] px before the next one. */
internal fun before(w: Int, h: Int, weight: Float, end: Int) = LinearLayout.LayoutParams(w, h, weight).apply { marginEnd = end }

/**
 * The notifications over the dashboard (#118, the approved design): one card at top right and
 * its Show all pill, Do not disturb's pill, the list as a sheet from the right, the
 * critical alert on the shared full-screen stage, and a notification's view: full screen with its bar, or half
 * screen as a dialog over a still picture of the dashboard (#230). A small one sits in its card ([ViewInCard]).
 *
 * It draws what [NotificationsHub] holds ([update]) and sends taps back to it. Which cards are in view
 * is [Folds]'. Pictures come from [images] on a worker thread. Normally above the timers (12 dp) and under
 * the voice overlay (16 dp). Live activities (#3551) are badges at the top centre, drawn by [LiveActivities]; they are
 * over the screensaver (6 dp) without interrupting it. Its views are made with the first thing to draw ([build]).
 * Main thread only.
 */
class NotificationOverlay(
    context: Context,
    internal val hub: NotificationsHub,
    private val images: NotificationImages?,
    internal val now: () -> Long = SystemClock::elapsedRealtime,
) : FrameLayout(context), dev.glassworks.IdleInterruption, dev.glassworks.CoversScreen {
    // Folded cards stay in the store. Only the front card (including its preview) interrupts idle.
    override val interruptsIdle: Boolean get() = listOpen || state.page != null || built && stage.visibility != GONE || front != null

    override val coversScreen: Boolean get() = covered() || state.page != null && !underCall

    /** The list, a picture or a critical alert is over everything else here. */
    private fun covered() = listOpen || previewId != null || built && stage.visibility != GONE

    override val hidesBehind: Boolean get() = covered()

    /**
     * A shard's urgent card, a call, has the whole screen under this layer. A half view's picture of the dashboard would lie over
     * it and take its touches, and so would a view's bar: they're out of sight until it's over. The list and a picture close.
     */
    var underCall = false
        set(v) {
            if (v == field) return
            field = v
            if (!built) return
            if (v) { closePreview(); if (listOpen) closeList() }
            render()
        }

    override fun takesTouchOverIdle(x: Float, y: Float) = built && live.hits(x, y)

    /** Whether the screen is on: a card's fold time counts only then. */
    var screenOn: () -> Boolean = { true }

    /** A view opened ([url]) or closed (null). The activity moves the dashboard. */
    var onPage: ((url: String?) -> Unit)? = null

    /** Where the page goes: into a half view's dialog ([Rect], px), or back to full screen (null). */
    var onPageArea: ((area: Rect?) -> Unit)? = null

    /**
     * What a half view leaves of the screen (px), or null while there is none. [alone]: only the view and its cards are up, no
     * list, picture or critical alert over them.
     */
    var onHalf: ((free: Rect?, alone: Boolean) -> Unit)? = null
    private var toldFree: Rect? = null
    private var toldAlone = true

    private var layingOut = false

    private fun tellHalf() {
        // The timers may take another shape for it, and a layout asked for in the middle of one gets lost.
        if (layingOut) { post { if (!detached) tellHalf() }; return }
        val w = screenW()
        val h = screenH()
        val free = if (built && shownHalf && !underCall) besideDialog(dialogRect(w, h), w, h) else null
        val alone = !covered()
        if (free == toldFree && alone == toldAlone) return
        toldFree = free
        toldAlone = alone
        onHalf?.invoke(free, alone)
    }

    /** Takes the dashboard's picture before a half view covers it; null, or a null picture: the scrim alone. */
    var capturePage: ((done: (Bitmap?) -> Unit) -> Unit)? = null

    /** The page draws a dashboard view for a card to hold ([ViewSize.CARD]). None: such a view opens as half the screen. */
    var openBlock: OpenBlock? = null

    /**
     * Whether the screen takes a tap ([dev.glassworks.frame.Frame.input]). Without ([Input.NONE]) nothing drawn
     * asks for one: a view has no button and nothing outside a half view takes a tap; a card and the critical stage
     * have no buttons, no Dismiss and no close; and there is no Show all pill, because nobody
     * can open the list. A card folds away on its own and nothing is left of it on screen; what stays until Home
     * Assistant clears it is decided by [NotificationCenter] (its `noTouchTimeout`).
     */
    var input: Input = Input.TOUCH

    /** More Info of an entity opens: a live activity's hold, or a tap on its card. */
    var onMoreInfo: ((entityId: String) -> Unit)? = null

    /** A tap opened a page. Over the screensaver a touch on a badge isn't activity ([takesTouchOverIdle]); this is. */
    var onActivity: (() -> Unit)? = null

    /**
     * The timers’ dock in window coordinates. Keep the corner card and live activities clear of it.
     */
    var keepClear: RectF? = null
        set(v) {
            if (v == field) return
            field = v
            if (built) {
                positionColumn()
                live.place()
            }
            reportBounds()
        }

    /**
     * The least room a finished timer on the screen under this layer needs (px), or null. Where that much isn't free beside the
     * card, the card ends above it, and its text scrolls.
     */
    var timerNeeds: Size? = null
        set(v) {
            if (v == field) return
            field = v
            if (built) positionColumn()
        }

    private var cardNeeds: Size? = null
    private var cornerRoom = 0

    /**
     * What the shards' layer under this one needs of the column: the same as [timerNeeds] for a small [card], such as a pairing code, which
     * without room would wait out of sight, and the top [corner] for the close button of a shard's own screen.
     */
    fun room(card: Size?, corner: Boolean) {
        cardNeeds = card
        cornerRoom = if (corner) px(CORNER_DP) else 0
        if (built) { positionColumn(); live.place() }
    }

    /** The column, timer dock and live row (including its open card), for lower layers in the same window. */
    var onOccupied: ((RectF?, RectF?, RectF?) -> Unit)? = null

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        layingOut = true
        reportBounds()
        layingOut = false
    }

    private fun reportBounds() {
        tellHalf()
        val report = onOccupied ?: return
        fun occupied(group: ViewGroup): RectF? {
            if (visibility != VISIBLE || group.visibility != VISIBLE) return null
            val bounds = RectF()
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.visibility == VISIBLE) bounds.union(child.left.toFloat(), child.top.toFloat(), child.right.toFloat(), child.bottom.toFloat())
            }
            bounds.offset(group.x, group.y)
            return bounds.takeUnless { it.isEmpty }
        }
        if (built) report(occupied(column), keepClear, occupied(live)) else report(null, keepClear, null)
    }

    internal val touch: Boolean get() = input == Input.TOUCH

    /** The overlays' theme now: the app's setting by default; a test gives its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    /** What everything here is drawn in: the theme's glass, as the timers'. */
    internal var look = OverlayLook(Themes.DEFAULT.palette)
        private set
    internal var g = Glass(context, look.colors)
        private set

    private val dp = g.dp
    internal fun px(v: Float) = g.px(v)
    private val main = Handler(Looper.getMainLooper())
    private val folds = Folds()
    private var state = NotificationsHub.State()
    /** What [render] last drew it with: [update] draws only the live activities while nothing else changed. */
    private var drawnScreenOn = false
    private var front: Entry? = null
    private var selected: Long? = null
    internal val motion = QuietMotion(this, ::canTick, { touch }) { syncVisibility() }
    private var guarded = false
    private var previewId: Long? = null
    private val preview by lazy(LazyThreadSafetyMode.NONE) { FrameLayout(context) }
    /** A finger is down on something here. The list waits for it to lift ([listStale]), so a change can't cancel a tap. */
    private var touching = false
    private var listStale = false
    private var shownPage: Long? = null
    /** The open view is drawn as a half dialog, and the page sits in it. */
    private var shownHalf = false
    /** A half view waiting for the dashboard's picture before it opens. */
    private var capturing: Long? = null
    /** The dashboard's still picture behind a half view. */
    private var behind: Bitmap? = null
    /** Where the page was last put for a half view. */
    private var placed: Rect? = null
    /** By [Entry.activity], so a live activity keeps its picture through its updates. */
    private val pictures = HashMap<Long, Picture>()
    private val loading = HashSet<Long>()
    private val worker: ExecutorService by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "s1-notify-img").apply { isDaemon = true } } }
    private var detached = false
    /** The window is on screen: false while the activity is stopped, as it is with the screen off. */
    internal var windowShown = false
        private set
    private val refold = Runnable { render() }
    private val pageTick = Runnable { tickPage() }
    /** The open view's bar, for the tick: its line of text and its time left. */
    private var pageLine: TextView? = null
    private var pageTime: TimeLeft? = null

    private val column by lazy(LazyThreadSafetyMode.NONE) { LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END; clipChildren = false } }
    private val stack by lazy(LazyThreadSafetyMode.NONE) { FrameLayout(context).apply { clipChildren = false; clipToPadding = false } }
    private lateinit var pill: LinearLayout
    /** The view in the front card ([ViewSize.CARD]), that card, and whose it is. */
    private var inCard: ViewInCard? = null
    private var viewCard: NotificationCard? = null
    private var viewCardOf: Entry? = null
    private val pageBar by lazy(LazyThreadSafetyMode.NONE) { FrameLayout(context) }
    private val dialog by lazy(LazyThreadSafetyMode.NONE) { HalfDialog(context) }
    private val footer by lazy(LazyThreadSafetyMode.NONE) { FrameLayout(context) }
    private val stage by lazy(LazyThreadSafetyMode.NONE) { CriticalAlert(this) { syncVisibility() } }
    val criticalLampBytes: Int get() = if (built) stage.lampBytes else 0
    private val sheetLayer by lazy(LazyThreadSafetyMode.NONE) { FrameLayout(context) }
    private val live by lazy(LazyThreadSafetyMode.NONE) { LiveActivities(this) }

    /** The picture at [url], or why not, as loaded for the entry [id]. */
    private class Picture(val id: Long, val url: String, val bitmap: Bitmap?, val failed: ImageFetch.Failed? = null)

    init {
        clipChildren = false
        elevation = 14 * dp
        visibility = View.GONE
    }

    private var built = false

    /** Makes the views, all in one go so that they lie in this order, and draws them with nothing in them yet. */
    private fun build() {
        if (built) return
        built = true
        pill = pill()
        // Under the cards: a card that arrives over a half view sits on top of it, as over the dashboard.
        addView(dialog, LayoutParams(-1, -1))
        addView(footer, LayoutParams(0, 0))
        addView(column, LayoutParams(px(CARD_DP), -2, Gravity.TOP or Gravity.END).apply { topMargin = px(MARGIN_DP); bottomMargin = px(MARGIN_DP); marginEnd = px(MARGIN_DP) })
        // Reserve the list pill's height before limiting the front card.
        column.addView(stack, LinearLayout.LayoutParams(-1, -2, 1f))
        column.addView(pill, LinearLayout.LayoutParams(-2, -2))
        addView(live, LayoutParams(-1, -1))
        addView(pageBar, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(MARGIN_DP) })
        addView(preview, LayoutParams(-1, -1))
        addView(stage, LayoutParams(-1, -1))
        addView(sheetLayer, LayoutParams(-1, -1))
        render()
    }

    /**
     * What to draw changed. A live activity can change every few seconds: when only those did, the cards, the critical
     * alert and the view's bar stay as they are, so a finger on one of their buttons still presses it.
     */
    fun update(s: NotificationsHub.State) {
        if (!built) {
            if (s.cards.isEmpty() && s.page == null && s.list.isEmpty() && !s.doNotDisturb) {
                state = s
                reportBounds()
                return
            }
            build()
        }
        val before = state
        if (before.cards.firstOrNull()?.id != s.cards.firstOrNull()?.id && s.cards.firstOrNull()?.id != selected) selected = null
        state = s
        pictures.keys.retainAll(s.list.map { it.activity }.toSet())
        // The sheet sits above the stage. Detach it before showing and announcing the alert.
        if (listOpen && s.critical != null) return closeList()
        val onlyLive = before != s && drawnScreenOn == screenOn() && before.page == s.page && before.cards == s.cards &&
            before.doNotDisturb == s.doNotDisturb && before.nonLive == s.nonLive
        if (onlyLive) renderLive() else render()
    }

    /** Under a critical alert the cards are out of a keyboard's reach too. */
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) =
        if (built && stage.active) stage.addFocusables(views, direction, focusableMode) else super.addFocusables(views, direction, focusableMode)

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?) =
        if (built && stage.active) stage.requestFocus(direction, previouslyFocusedRect) else super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) guarded = built && !stage.active && motion.catches(ev.x, ev.y)
        if (guarded) return true
        val ends = ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
        if (ends) touching = false
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) touching = handled
        if (ends && listStale) post { if (listStale) renderList() }
        return handled
    }

    val listOpen: Boolean get() = built && sheetLayer.childCount > 0

    fun openList() {
        if (!touch) return
        build()
        if (stage.active || listOpen) return
        closePreview()
        sheetLayer.addView(View(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { closeList() }
        }, LayoutParams(-1, -1))
        val drawer = sheet()
        val margin = px(MARGIN_DP)
        sheetLayer.addView(drawer, LayoutParams(minOf(px(SHEET_DP), screenW() - margin * 2), -1, Gravity.END).apply {
            setMargins(margin, margin, margin, margin)
        })
        render()
        motion.enter(drawer)
    }

    fun closeList() {
        if (!built) return
        if (state.critical == null) sheetLayer.getChildAt(1)?.let { motion.leave(it) }
        sheetLayer.removeAllViews()
        render()
    }

    /**
     * Back: closes the list, then a full-screen page, unless a call is over that. False when there was nothing to close. A critical alert stays, as only
     * its own buttons answer it, and nothing behind it hears of Back.
     */
    fun back(): Boolean {
        if (built && stage.visibility != GONE) return true
        if (listOpen) { closeList(); return true }
        if (previewId != null) { closePreview(); return true }
        state.page?.takeIf { !underCall }?.let { hub.dismiss(it.id); return true }
        return built && live.closeExpanded()
    }

    private val languageChanged: () -> Unit = {
        post { if (isAttachedToWindow && built) render() }
    }

    /** The settings the theme listener is on, held while attached: the file keeps its listeners only weakly. */
    private var kiosk: KioskPrefs? = null

    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }

    /** Takes the theme as it is now, and draws everything again in it when it is another one. */
    fun applyTheme() {
        val palette = runCatching { theme() }.getOrDefault(Themes.DEFAULT).palette
        if (palette == look.palette) return
        look = OverlayLook(palette)
        g = Glass(context, look.colors)
        if (!built) return // they're made in it
        renewPill()
        sheetLayer.getChildAt(1)?.background = sheetGlass() // its rows follow in render, where the person had scrolled to
        dialog.invalidate()
        render()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Language.addListener(languageChanged)
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
        detached = false
        windowShown = windowVisibility == VISIBLE
        if (!built) reportBounds() // who keeps clear of the cards may still know the last activity's
        // A new activity's overlay has heard nothing yet of what the pane already shows.
        post { if (!detached && hub.running && hub.state != state) update(hub.state) }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowShown = visibility == VISIBLE
        if (windowShown) armDeadline() else main.removeCallbacks(captureDeadline)
        followView()
        if (!built) return
        live.scheduleTick()
        age() // older than it says, after a night with the screen off
    }

    /** Whether the live clocks tick: the screen is on and the window is shown. */
    internal fun canTick() = !detached && windowShown && screenOn()

    override fun onDetachedFromWindow() {
        Language.removeListener(languageChanged)
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        // A picture that arrives later, or a tick, must not keep this (and its activity) alive.
        detached = true
        windowShown = false
        motion.clear()
        pictures.clear()
        closePreview()
        main.removeCallbacks(refold)
        main.removeCallbacks(pageTick)
        main.removeCallbacks(ageTick)
        main.removeCallbacks(captureDeadline)
        capturing = null
        dropView()
        // Nothing draws it any more.
        behind?.recycle()
        behind = null
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ drawing

    private fun render() {
        main.removeCallbacks(refold)
        drawnScreenOn = screenOn()
        // The critical alert is never folded, and covers the cards while it is up.
        val critical = state.critical
        val view = folds.update(state.cards.filter { it.notification.priority != Priority.CRITICAL }, drawnScreenOn, now(), covered = critical != null)
        view.nextFoldAt?.takeIf { !detached }?.let { main.postDelayed(refold, (it - now()).coerceAtLeast(0) + 50) }
        if (state.page?.id != shownPage) switchPage(state.page)

        val first = view.cards.firstOrNull { it.id == selected } ?: view.cards.firstOrNull()
        if (critical != null) motion.clear()
        if (previewId != null && (critical != null || first?.id != previewId || state.page != null)) closePreview()
        renderStack(first)
        if (critical != null) visibility = VISIBLE // Even a motion-free alert must be visible before TalkBack hears it.
        if (stage.active != (critical != null)) {
            // TalkBack should reach the alert's actions without passing through the cards hidden behind it.
            val mode = if (critical != null) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            for (i in 0 until indexOfChild(stage)) getChildAt(i).importantForAccessibility = mode
        }
        stage.show(critical)
        if (critical != null && hasFocus() && !stage.hasFocus()) stage.requestFocus()
        renderPage(state.page)
        renderLive()
    }

    /** The live activities, and what counts or lists them. */
    private fun renderLive() {
        renderPill()
        positionColumn()
        live.update(state.live)
        renderList()
        syncVisibility()
    }

    private fun syncVisibility() {
        // Keep Dismiss above setup, relays and menus until the stage stops taking taps.
        // The camera dot (30 dp) stays above it. A display without touch still needs setup.
        elevation = (if (touch && stage.visibility != GONE) 28 else 14) * dp
        visibility = if (stage.visibility == GONE && state.list.isEmpty() && state.page == null && !state.doNotDisturb && !listOpen && !motion.active) View.GONE else View.VISIBLE
        reportBounds()
    }

    private fun renderList() {
        listStale = listOpen && touching
        if (!listStale) (sheetLayer.getChildAt(1) as? LinearLayout)?.let { fillSheet(it) }
    }

    /** A tap outside a live card may belong to another overlay in the same window. */
    internal fun hitsOtherSurface(x: Float, y: Float): Boolean {
        if (keepClear?.contains(x, y) == true) return true
        if (!column.isShown) return false
        val bounds = Rect()
        fun hit(v: View): Boolean {
            if (!v.isShown) return false
            v.getDrawingRect(bounds)
            offsetDescendantRectToMyCoords(v, bounds)
            return bounds.contains(x.toInt(), y.toInt())
        }
        return hit(stack) || hit(pill)
    }

    internal fun compactPills() = GlassPill.compact(screenW(), screenH(), dp)

    private fun square() = screenW() <= px(520f) && screenH() <= px(520f)
    private fun cardMargin() = px(if (square() && inCard == null) 12f else MARGIN_DP)

    /** The timer dock reports actual window bounds, including the expanded board and its controls. */
    private fun positionColumn() {
        val m = cardMargin()
        val w = screenW()
        val h = screenH()
        val width = minOf(w - 2 * m, when {
            inCard != null -> px(VIEW_DP)
            square() -> w
            else -> px(CARD_DP)
        }).coerceAtLeast(1)
        val lp = column.layoutParams as LayoutParams
        val first = m + cornerRoom
        var top = first
        var bottom = m
        var end = m
        val gap = px(8f)
        val dock = keepClear
        fun fit(neededWidth: Int, neededHeight: Int): Boolean {
            if (dock == null || dock.right + gap <= w - m - neededWidth || dock.left >= w - m) return true
            val above = dock.top.toInt() - gap
            val below = ceil(dock.bottom).toInt() + gap
            when {
                above - first >= neededHeight -> bottom = maxOf(m, h - above)
                h - m - below >= neededHeight -> top = maxOf(first, below)
                dock.left >= m + neededWidth + gap -> end = w - dock.left.toInt() + gap
                else -> return false
            }
            return true
        }

        // A short card only needs its actual height. Tall cards can scroll in the capped space.
        val hasCard = front != null
        var fitsCard = hasCard
        val maxWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST)
        if (hasCard && dock != null && dock.right + gap > w - m - width) {
            stack.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(px(240f), MeasureSpec.AT_MOST))
            // When only this card was hidden, its count pill will disappear as soon as it fits.
            val withPill = pill.visibility == VISIBLE &&
                (stack.visibility == VISIBLE || state.doNotDisturb || waitingCount(front?.id) > 0)
            val extra = if (withPill) {
                pill.measure(maxWidth, MeasureSpec.UNSPECIFIED)
                gap + pill.measuredHeight
            } else 0
            fitsCard = fit(width, stack.measuredHeight + extra)
        }
        if (fitsCard != (stack.visibility == VISIBLE)) {
            stack.visibility = if (fitsCard) VISIBLE else GONE
            renderPill() // Count the front card only while it doesn't fit.
        }
        blocked = false
        if (stack.visibility != VISIBLE && pill.visibility == VISIBLE) {
            pill.measure(maxWidth, MeasureSpec.UNSPECIFIED)
            blocked = !fit(pill.measuredWidth, pill.measuredHeight)
        }
        // Never more than half the screen: the card's own buttons come first.
        for (need in listOfNotNull(timerNeeds, cardNeeds)) {
            if (fitsCard && w - end - width - gap < need.width) bottom = maxOf(bottom, minOf(need.height + gap, h / 2))
        }
        showColumn()
        if (lp.width == width && lp.marginEnd == end && lp.topMargin == top && lp.bottomMargin == bottom) return
        lp.width = width
        lp.marginEnd = end
        lp.topMargin = top
        lp.bottomMargin = bottom
        column.layoutParams = lp // asking for a layout alone would keep the old end margin
    }

    private var blocked = false

    private fun showColumn() {
        column.visibility = if (blocked || aside || listOpen || previewId != null) INVISIBLE else VISIBLE
        age()
    }

    /** Insets available to the live badges. Reserve the notification column before fitting the timer dock. */
    internal fun liveSpace(expanded: Boolean): Rect? {
        val margin = px(MARGIN_DP)
        val top = px(if (compactPills()) GlassPill.COMPACT_TOP_DP else GlassPill.TOP_DP)
        if (state.page != null || stage.active || listOpen || previewId != null) return null
        val lp = column.layoutParams as LayoutParams
        if (stack.visibility == VISIBLE) {
            val right = lp.width + lp.marginEnd
            return Rect(0, top, right, 0).takeIf { screenW() - right - margin * 2 >= px(LIVE_MIN_DP) }
        }
        if (blocked || pill.visibility != VISIBLE) return Rect(0, top, 0, 0)
        pill.measure(MeasureSpec.makeMeasureSpec(lp.width, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        val side = pill.measuredWidth + lp.marginEnd
        val need = if (expanded) px(CARD_DP) + 2 * margin else px(LIVE_MIN_DP)
        return if (screenW() - 2 * side >= need) Rect(side, top, side, 0)
        else Rect(0, lp.topMargin + pill.measuredHeight + px(8f), 0, 0)
    }

    /** The view in the front card goes on only while someone can see it. */
    private fun followView() {
        val v = inCard ?: return
        if (windowShown && screenOn() && !detached) v.open() else v.close()
    }

    private fun dropView() {
        inCard?.close()
        inCard = null
        viewCard = null
        viewCardOf = null
        aside = false
    }

    private var aside = false

    /**
     * The card that holds [e]'s view already: [e]'s own, or the one of the notification it updates. It's drawn again round
     * the view, which stays where it is: taken out and put back, it would lose the finger that is on it, and the place the
     * person had scrolled to.
     */
    private fun holds(e: Entry?): NotificationCard? {
        val before = viewCardOf ?: return null
        val same = e != null && (before.id == e.id || (before.notification.tag != null && before.notification.tag == e.notification.tag))
        return viewCard?.takeIf { same && e.notification.size == ViewSize.CARD && inCard?.url == e.notification.url }
    }

    /**
     * A view for the new [card]. The card waits for it a moment, so that it doesn't grow on the screen, and never shows at
     * all when the view opens as half the screen instead.
     */
    private fun viewFor(url: String, card: NotificationCard): ViewInCard {
        dropView()
        fun currentId() = if (viewCard === card) viewCardOf?.id else null
        val v = ViewInCard(
            this, url, onCannot = { currentId()?.let(hub::openLarger) },
            onSheet = { open ->
                aside = open
                showColumn()
                reportBounds()
            },
            // Nobody says when that closes: the card goes to the list, where the person finds it again.
            onDialog = { currentId()?.let { folds.fold(it); render() } },
        )
        // Someone is using it: it stays until they close it, or its timeout does.
        v.onUsed = { currentId()?.let { folds.pin(it); post { if (!detached) render() } } }
        card.alpha = 0f
        val show = Runnable { card.alpha = 1f }
        v.onSettled = { show.run() }
        main.postDelayed(show, VIEW_WAIT_MS)
        inCard = v
        viewCard = card
        return v
    }

    private fun renderStack(first: Entry?) {
        val changed = first?.id != front?.id
        val kept = holds(first)
        if (changed && front != null && kept == null && !listOpen && state.critical == null) {
            stack.getChildAt(0)?.let { motion.leave(it, first == null && inCard == null) }
        }
        front = first
        prunePictures()
        if (kept == null) {
            stack.removeAllViews()
            ageLine = null
            dropView()
        }
        if (first == null) { stack.visibility = GONE; return }
        stack.visibility = VISIBLE
        val card = card(first, kept)
        if (inCard != null) {
            viewCardOf = first
            if (kept != null) inCard?.updated()
        }
        if (kept == null) stack.addView(card, LayoutParams(-1, -2))
        if (changed && !listOpen && state.critical == null) {
            if (inCard == null) motion.enter(card)
            card.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        followView()
    }

    // The open view and those waiting behind it have their own bar.
    private fun waitingCount(visibleId: Long?) =
        state.list.count { it.id != visibleId && it.id != state.page?.id && !it.queued && !it.isLive }

    private fun renewPill() {
        column.removeView(pill)
        pill = pill()
        column.addView(pill, LinearLayout.LayoutParams(-2, -2))
    }

    private fun renderPill() {
        val held = state.list.count { it.held }
        val visibleId = front?.id?.takeIf { stack.visibility == VISIBLE }
        val count = waitingCount(visibleId)
        val text = when {
            // Held ones wait in a list a screen without touch can't open: Do not disturb's pill says only that it is on.
            state.doNotDisturb && !touch -> notificationText("notifications.dnd") to ""
            state.doNotDisturb -> notificationText("notifications.dnd") to if (held > 0) notificationText("notifications.pillHeld", "held" to held) else ""
            // Show all opens the list. Without touch nobody can, and the folded cards it counts never leave: no pill.
            !touch -> null
            count > 0 && visibleId != null -> notificationText("notifications.more", "count" to count) to notificationText("notifications.showAll")
            count > 0 -> notificationText("notifications.count", "count" to count) to notificationText("notifications.showAll")
            else -> null
        }
        if (text == null || listOpen) {
            if (!listOpen && pill.visibility == VISIBLE && pill.isLaidOut && state.critical == null) {
                motion.leave(pill)
                renewPill()
            }
            pill.visibility = GONE
            return
        }
        val entering = pill.visibility != VISIBLE
        pill.visibility = VISIBLE
        if (entering) motion.enter(pill)
        // It opens the list: without touch it's a status alone, and takes no tap.
        pill.setOnClickListener(if (touch) View.OnClickListener { openList() } else null)
        pill.isClickable = touch
        pill.isFocusable = touch
        (pill.getChildAt(0)).visibility = if (state.doNotDisturb) View.VISIBLE else View.GONE
        (pill.getChildAt(1) as TextView).text = text.first
        (pill.getChildAt(2) as TextView).text = text.second
        // Below the cards when there are some, at the top when there are none.
        (pill.layoutParams as LinearLayout.LayoutParams).topMargin = if (visibleId != null) px(8f) else 0
    }

    /** Keep the body reachable even with three long translations in a short window. */
    internal fun actions(fill: Wrap.() -> Unit): ScrollView = object : ScrollView(context) {
        init { addView(Wrap(context, px(8f), px(8f), free = 1f).apply(fill), LayoutParams(-1, -2)) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = MeasureSpec.getSize(heightMeasureSpec)
            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST)
                MeasureSpec.makeMeasureSpec(maxOf(px(44f), height * 2 / 3), MeasureSpec.AT_MOST)
            else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, limit)
        }
    }

    /**
     * The open view changed. A full one: the page goes to it. A half one opening over the dashboard: the
     * dashboard's picture first, while the page still shows it, then the page moves into the dialog and goes
     * to the view. From a full view to a half one there is no dashboard to take: the scrim alone.
     */
    private fun switchPage(p: Entry?) {
        val was = shownPage
        shownPage = p?.id
        capturing = null
        main.removeCallbacks(captureDeadline)
        val half = p?.notification?.size == ViewSize.HALF
        val capture = capturePage
        when {
            p == null || !half -> {
                if (shownHalf) closeHalf()
                onPage?.invoke(p?.notification?.url)
            }
            shownHalf -> onPage?.invoke(p.notification.url)
            was == null && capture != null -> {
                capturing = p.id
                armDeadline()
                capture { b ->
                    if (!detached && capturing == p.id) {
                        capturing = null
                        main.removeCallbacks(captureDeadline)
                        openHalf(p, b)
                        render()
                    } else {
                        b?.recycle()
                    }
                }
            }
            else -> openHalf(p, null)
        }
    }

    /**
     * A picture that is late isn't worth the wait: past the deadline the view opens over the dark backdrop. It counts
     * only while the window is shown. With the screen off GeckoView holds the capture until the screen is back on
     * (S1, 2026-11-16: 5.8 s, of which 0.45 s from the activity's resume to the picture; 58-86 ms with the screen on).
     */
    private fun armDeadline() {
        main.removeCallbacks(captureDeadline)
        if (capturing != null && windowShown) main.postDelayed(captureDeadline, CAPTURE_DEADLINE_MS)
    }

    private val captureDeadline = Runnable {
        val p = state.page?.takeIf { it.id == capturing } ?: return@Runnable
        capturing = null
        if (Log.isLoggable(PageCapture.TAG, Log.DEBUG)) Log.d(PageCapture.TAG, "capture: past $CAPTURE_DEADLINE_MS ms, the view opens without the picture")
        openHalf(p, null)
        render()
    }

    private fun openHalf(p: Entry, picture: Bitmap?) {
        fitFooter(bar(p, half = true))
        dropPicture()
        behind = picture
        shownHalf = true
        placePage()
        onPage?.invoke(p.notification.url)
    }

    private fun closeHalf() {
        shownHalf = false
        dropPicture()
        placed = null
        onPageArea?.invoke(null)
    }

    /**
     * Lets the dashboard's picture go (4 MB on the S1). It is recycled after the next frame, which no longer draws it:
     * a frame already recorded with it must not meet a recycled bitmap.
     */
    private fun dropPicture() {
        val old = behind ?: return
        behind = null
        dialog.invalidate()
        if (isAttachedToWindow) postOnAnimation { main.post { old.recycle() } } else old.recycle()
    }

    /** The half view's bar: as tall as its words and its button need, [FOOTER_DP] at least and never more than half the dialog. */
    private var footerHeight = px(FOOTER_DP)

    private fun footerWidth() = if (side(screenW(), screenH())) screenW() / 2 else screenW()

    private fun fitFooter(bar: View) {
        bar.measure(MeasureSpec.makeMeasureSpec(footerWidth(), MeasureSpec.EXACTLY), 0)
        val under = (bar as LinearLayout).orientation == LinearLayout.VERTICAL // the button, and then the words need some air
        footerHeight = (bar.measuredHeight + if (under) px(24f) else 0).coerceIn(px(FOOTER_DP), maxOf(px(FOOTER_DP), dialogRect(screenW(), screenH()).height() / 2))
    }

    /** Puts the page in the dialog, above its bar, when that moved (the first time, or the screen's size changed). */
    private fun placePage() {
        val area = dialogRect(screenW(), screenH()).apply { bottom -= footerHeight }
        if (area == placed) return
        placed = area
        onPageArea?.invoke(area)
    }

    /** The overlay's size, or the screen's before its first layout. */
    private var panelWidth = 0
    private var panelHeight = 0
    internal fun screenW() = panelWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    internal fun screenH() = panelHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        layingOut = true
        followSize(widthMeasureSpec, heightMeasureSpec)
        layingOut = false
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun followSize(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0 && (w != panelWidth || h != panelHeight)) {
            val restyle = square() != (w <= px(520f) && h <= px(520f)) || w != screenW() && front?.notification?.image != null
            panelWidth = w
            panelHeight = h
            if (!built) return
            sheetLayer.getChildAt(1)?.layoutParams?.width = minOf(px(SHEET_DP), w - 2 * px(MARGIN_DP))
            preview.getChildAt(1)?.layoutParams?.width = previewWidth()
            // Measuring a corner card must never reset a page's countdown or ask the engine to move it.
            if (restyle && front != null) renderStack(front)
            positionColumn()
            if (state.live.isNotEmpty()) live.update(state.live)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (shownHalf) post { if (shownHalf) renderPage(state.page) }
    }

    private fun renderPage(e: Entry?) {
        main.removeCallbacks(pageTick)
        pageLine = null
        pageTime = null
        pageBar.removeAllViews()
        footer.removeAllViews()
        val half = e != null && shownHalf
        pageBar.visibility = if (e != null && !half && capturing == null && !underCall) View.VISIBLE else View.GONE
        dialog.visibility = if (half && !underCall) View.VISIBLE else View.GONE
        footer.visibility = dialog.visibility
        if (e == null || capturing != null) return
        if (!half) {
            pageBar.addView(bar(e, half = false))
            return
        }
        val bar = bar(e, half = true)
        fitFooter(bar)
        placePage()
        val side = side(screenW(), screenH())
        dialog.isClickable = input == Input.TOUCH
        footer.layoutParams = LayoutParams(footerWidth(), footerHeight, Gravity.BOTTOM or Gravity.END)
        footer.background = GradientDrawable().apply {
            // The dialog's outer corner, at the foot of a side panel.
            val r = SHEET_RADIUS_DP * dp
            cornerRadii = if (side) floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, r, r) else FloatArray(8)
            setColor(look.glass)
        }
        footer.addView(View(context).apply { setBackgroundColor(look.edge) }, LayoutParams(-1, px(1f).coerceAtLeast(1)))
        footer.addView(bar, LayoutParams(-1, -1))
    }

    /**
     * The open view's bar: its title, what comes next and when, the time left, and the one button
     * ([ViewButton]), which closes the view so the next one opens. A pill at the foot of a full view; the
     * dialog's own foot in a half one. That can be as narrow as 240 dp: the bar of its time left goes first there, and then the
     * button goes under the words.
     */
    private fun bar(e: Entry, half: Boolean): View {
        val n = e.notification
        val press = ViewButton.of(state.waiting, if (half) ViewSize.HALF else ViewSize.FULL, input)
            ?.let { b -> smallPill(b.label, white = true).apply { setOnClickListener { hub.dismiss(e.id) } } }
        press?.measure(0, 0)
        val title = g.text(15f, g.colors.tx, Inter.MEDIUM).apply { text = n.title.ifEmpty { n.message }; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        val line = g.text(13f, g.colors.mu).apply { text = barLine(e, half) }.also { pageLine = it }
        val words = vertical().apply { addView(title); addView(line) }
        words.measure(0, 0)
        /** With [beside] px more taken there's room for the whole line, and for the title or two fifths of the bar. */
        fun fits(room: Int, beside: Int) = !half || room - (press?.measuredWidth ?: 0) - px(18f) - beside >=
            minOf(words.measuredWidth, maxOf(line.measuredWidth, room * 2 / 5))
        return TightRow(context, px(10f), tight = { room -> press != null && !fits(room, 0) }).apply {
            gravity = Gravity.CENTER_VERTICAL
            val side = px(if (half) 24f else 20f)
            val last = if (press == null) side else px(if (half) 16f else 8f)
            if (!half) background = glassBg(999f)
            setPadding(side, px(if (half) 0f else 8f), last, px(if (half) 0f else 8f))
            // A full view's pill hugs short titles. A long title yields to the countdown and Back now.
            addView(words, before(if (half) 0 else -2, -2, 1f, px(18f)))
            val ends = e.expiresAt
            if (ends != null && n.timeoutS != null) {
                if (fits(footerWidth() - side - last, px(98f))) addView(TimeLeft(context, ends, n.timeoutS * 1000L).also { pageTime = it },
                    before(px(80f), px(3f), 0f, if (press != null) px(18f) else 0))
                if (!detached) main.postDelayed(pageTick, 1_000)
            }
            press?.let(::addView)
        }
    }

    /** The bar's line: what comes next and when. */
    private fun barLine(e: Entry, half: Boolean): String {
        val left = e.expiresAt?.let { (it - now()).coerceAtLeast(0) }
        val waiting = state.waiting
        return when {
            waiting > 0 -> listOfNotNull(left?.let { notificationText("notifications.nextIn", "time" to clock(it)) }, notificationText("notifications.waiting", "waiting" to waiting)).joinToString("  ·  ")
            left != null -> if (half) notificationText("notifications.closes", "time" to clock(left)) else notificationText("notifications.backIn", "time" to clock(left))
            half -> notificationText("notifications.keepOpen")
            else -> notificationText("notifications.oneTap")
        }
    }

    /** Once a second: the bar's text, and its time left when it steps rather than slides. Nothing is rebuilt. */
    private fun tickPage() {
        val e = state.page ?: return
        pageLine?.text = barLine(e, shownHalf)
        pageTime?.step()
        if (!detached && e.expiresAt != null) main.postDelayed(pageTick, 1_000)
    }

    /**
     * A half view leaves the dashboard capture at its original brightness. Its exposed half
     * closes the view on a tap, while a touch inside the dialog goes through to the page.
     */
    private inner class HalfDialog(context: Context) : View(context) {
        private var pressedPage: Long? = null
        private val path = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val scale = Matrix()

        override fun onDraw(c: Canvas) {
            val r = SHEET_RADIUS_DP * dp
            val radii = if (side(width, height)) floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            path.addRoundRect(RectF(dialogRect(width, height)), radii, Path.Direction.CW)
            val b = behind
            if (b != null) {
                paint.color = Color.WHITE
                paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    scale.setScale(width / b.width.toFloat(), height / b.height.toFloat())
                    setLocalMatrix(scale)
                }
            } else {
                paint.shader = null
                paint.color = look.palette.ground
            }
            c.drawPath(path, paint)
            paint.shader = null
            if (b == null) {
                paint.color = SCRIM
                c.drawPath(path, paint)
            }
            // Straddle the seam on the dashboard side so the footer can't paint over it.
            val edge = RectF(dialogRect(width, height))
            if (side(width, height)) edge.left -= 0.5f else edge.top -= 0.5f
            edge.right += 1f
            edge.bottom += 1f
            path.reset()
            path.addRoundRect(edge, radii, Path.Direction.CW)
            paint.color = OverlayLook.withAlpha(look.glassInk, 0.22f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f
            c.drawPath(path, paint)
            paint.style = Paint.Style.FILL
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (input != Input.TOUCH || dialogRect(width, height).contains(e.x.toInt(), e.y.toInt())) return false
            if (e.actionMasked == MotionEvent.ACTION_DOWN) pressedPage = state.page?.id
            if (e.actionMasked == MotionEvent.ACTION_UP) state.page?.takeIf { it.id == pressedPage }?.let { hub.dismiss(it.id) }
            return true
        }
    }

    // ------------------------------------------------------------------ the card

    /** Rebuild the words around a retained dashboard block without detaching it. */
    private fun card(e: Entry, kept: NotificationCard?): NotificationCard = (kept ?: NotificationCard(this)).apply card@{
        val n = e.notification
        val view = n.url?.takeIf { n.size == ViewSize.CARD }
        val flat = square() && view == null
        val held = inCard?.takeIf { kept != null }
        val scroll = held?.parent?.parent as? ScrollView
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !== scroll) removeViewAt(i)
        orientation = LinearLayout.VERTICAL
        background = glassBg(if (flat) 18f else 22f)
        isClickable = touch
        val close = { if (front?.id == e.id) hub.dismiss(e.id) }
        if (touch) {
            dismiss = close
            dismissAction(close)
        }
        val side = px(if (view != null) CARD_SIDE_DP else if (flat) 14f else 18f)
        val cross = touch && n.actions.size != 1
        setPadding(side, px(if (cross) 3f else if (flat) 12f else 15f), side, px(if (flat) 11f else 14f))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(House(context, look.glassMu), before(px(16f), px(16f), 0f, px(7f)))
            addView(g.text(14f, look.glassMu, Inter.MEDIUM).apply { text = source(e) }.also { ageLine = it to e }, LinearLayout.LayoutParams(0, -2, 1f))
            if (n.priority == Priority.LOW) addView(g.text(14f, look.glassMu).apply { text = notificationText("notifications.silent") })
            if (cross) addView(closeButton(notificationText("notifications.close"), close))
        }, 0)
        val thumbnail = flat && n.image != null && screenW() >= px(400f) && !pictureFailed(e)
        val content = if (!thumbnail) this else {
            val row = LinearLayout(context).apply {
                addView(picture(e), before(px(132f), px(102f), 0f, px(12f)))
            }
            addView(row, below(-1, -2, 1f, px(if (cross) 4f else 12f)))
            LinearLayout(context).also {
                it.orientation = LinearLayout.VERTICAL
                row.addView(it, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
        val body = held?.parent as? LinearLayout ?: vertical()
        if (held != null) {
            held.restyle()
            for (i in body.childCount - 1 downTo 0) if (body.getChildAt(i) !== held) body.removeViewAt(i)
        }
        fun part(v: View, top: Float, height: Int = -2) =
            body.addView(v, held?.let(body::indexOfChild) ?: -1, below(-1, height, 0f, px(top)))
        val gap = if (thumbnail || cross) 0f else 6f
        if (n.image != null && !thumbnail) {
            val width = minOf(screenW() - 2 * cardMargin(), px(if (view != null) VIEW_DP else CARD_DP)) - side * 2
            part(picture(e), gap, if (pictureFailed(e)) -2 else width * 9 / 16)
        }
        val titleGap = if (n.image != null && !thumbnail) 10f else gap
        if (n.title.isNotEmpty()) part(g.text(if (thumbnail) 17f else 18f, g.colors.tx, 600).apply {
            text = n.title
            letterSpacing = -0.016f
            if (!touch) { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        }, titleGap)
        if (n.message.isNotEmpty()) part(g.text(14f, look.glassMu).apply {
            text = n.message
            setLineSpacing(0f, 1.12f)
            if (!touch) { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        }, if (n.title.isEmpty()) titleGap else 4f)
        if (view != null && held == null) part(viewFor(view, this), 12f)
        block = inCard
        if (held == null) {
            content.addView(ScrollView(context).apply {
                isVerticalFadingEdgeEnabled = view != null
                setFadingEdgeLength(px(24f))
                addView(body, FrameLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, -2, 1f))
        }
        if (touch && n.actions.isNotEmpty()) {
            content.addView(actions {
                if (n.actions.size == 1) addView(smallPill(notificationText("notifications.dismiss")).apply { onClose(close) })
                n.actions.forEachIndexed { index, a ->
                    addView(smallPill(a.title, white = index == 0).apply {
                        setOnClickListener { if (front?.id == e.id) tap(e, a.id, a.uri) }
                    })
                }
            }, below(-1, -2, 0f, px(if (flat) 8f else 12f)))
        }
        val ends = e.expiresAt
        if (ends != null && n.timeoutS != null) {
            addView(TimeLeft(context, ends, n.timeoutS * 1000L), below(-1, px(3f), 0f, px(10f)))
        }
    }

    /** Whose it is and how old: "Home Assistant · 2 min ago". */
    private fun source(e: Entry): String {
        val age = NotificationsDefinition.ago(now() - e.postedAt)
        return if (e.notification.priority == Priority.HIGH) notificationText("notifications.important") + age else notificationText("notifications.source", "age" to age)
    }

    /** The card's own line of [source]. */
    private var ageLine: Pair<TextView, Entry>? = null
    private val ageTick = Runnable { age() }

    /** What [ageLine] says now, and again when it's another minute or hour old, while there's a card somebody can see. */
    private fun age() {
        main.removeCallbacks(ageTick)
        val (view, e) = ageLine ?: return
        if (!canTick() || stack.visibility != VISIBLE || column.visibility != VISIBLE) return
        val text = source(e)
        if (view.text.toString() != text) {
            // The card said its words as it came. A screen reader doesn't hear each minute go by.
            stack.getChildAt(0)?.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_NONE
            view.text = text
        }
        val old = (now() - e.postedAt).coerceAtLeast(0)
        val step = if (old < 3_600_000) 60_000 else 3_600_000
        main.postDelayed(ageTick, step - old % step)
    }

    private fun View.onClose(close: () -> Unit) = setOnClickListener { close() }

    internal fun closeButton(label: String, close: () -> Unit) = g.cross(look.glassMu, label, close)

    private fun previewWidth() = (screenW() - 2 * px(MARGIN_DP)).coerceIn(1, px(720f))

    private fun showPreview(e: Entry, bitmap: Bitmap) {
        if (front?.id != e.id || previewId != null) return
        if (e.notification.url != null) {
            hub.openLarger(e.id)
            return
        }
        previewId = e.id
        onActivity?.invoke()
        val close = { closePreview() }
        val label = notificationText("notifications.close")
        val outside = View(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            onClose(close)
        }
        preview.addView(outside, LayoutParams(-1, -1))
        val frame = vertical().apply {
            background = glassBg(22f)
            setPadding(px(12f), 0, px(12f), px(12f))
            addView(closeButton(label, close), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
            addView(ImageView(context).apply {
                setImageBitmap(bitmap)
                adjustViewBounds = true
                contentDescription = e.notification.title.ifEmpty { e.notification.message }
                onClose(close)
            }, LinearLayout.LayoutParams(-1, -2, 1f))
        }
        preview.addView(frame, LayoutParams(previewWidth(), -2, Gravity.CENTER).apply {
            topMargin = px(MARGIN_DP)
            bottomMargin = topMargin
        })
        renderLive()
        motion.enter(frame)
    }

    private fun closePreview() {
        if (previewId == null) return
        previewId = null
        preview.removeAllViews()
        if (!detached) renderLive()
    }

    internal fun tap(e: Entry, actionId: String, uri: String?) {
        hub.tapAction(e.id, actionId)
        uri?.let { openPage(e, it) }
    }

    internal fun openPage(e: Entry, url: String) {
        onActivity?.invoke()
        hub.openPage(e.notification.title.ifEmpty { "Home Assistant" }, url, e.notification.size)
    }

    internal fun picture(e: Entry): View {
        val p = loaded(e)
        // An update may bring a new picture at the same address: the last one stays until that is here.
        if (p?.id != e.id) load(e)
        if (p?.bitmap != null) return Rounded(context, p.bitmap).apply {
            if (touch && !e.isLive) {
                contentDescription = if (e.notification.url == null) notificationText("notifications.openPicture") else OPEN_THE_VIEW
                setOnClickListener { showPreview(e, p.bitmap) }
            }
        }
        return g.text(14f, g.colors.mu).apply {
            text = p?.failed?.let { notificationText("notifications.noPicture", "it" to it.reason) } ?: ""
            gravity = Gravity.CENTER
            // Without a picture it's a line or two of words, and as tall as they are.
            val air = px(if (p?.failed != null) 12f else 0f)
            setPadding(px(16f), air, px(16f), air)
            background = glassBg(14f)
            // Most are here before anybody could read it.
            if (p == null && images != null) postDelayed({ text = notificationText("notifications.loading") }, LOADING_AFTER_MS)
        }
    }

    internal fun pictureFailed(e: Entry) = loaded(e)?.failed != null

    /** A folded card or a collapsed activity can be opened again. Don't keep its decoded camera frame in memory. */
    internal fun prunePictures() {
        if (listOpen || pictures.isEmpty()) return
        val previewActivity = previewId?.let { id -> state.list.firstOrNull { it.id == id }?.activity }
        pictures.keys.removeAll { it != front?.activity && it != live.pictureActivity && it != previewActivity }
    }

    /** The last picture loaded from the address [e] names now, null for none yet. */
    private fun loaded(e: Entry) = pictures[e.activity]?.takeIf { it.url == e.notification.image }

    /** One at a time for an activity: updates that come faster than pictures load don't pile up, and the last is loaded. */
    private fun load(e: Entry) {
        val url = e.notification.image ?: return
        val src = images ?: return
        if (!loading.add(e.activity)) return
        val width = px(CARD_DP - 40f)
        worker.execute {
            val p = when (val r = src.fetch(url)) {
                is ImageFetch.Ok -> decode(r.bytes, width).let { Picture(e.id, url, it, if (it == null) ImageFetch.Failed(HaImages.UNREADABLE) else null) }
                is ImageFetch.Failed -> Picture(e.id, url, null, r)
            }
            main.post {
                loading.remove(e.activity)
                if (!detached && (front?.activity == e.activity || live.pictureActivity == e.activity)) {
                    pictures[e.activity] = p
                    if (e.isLive) renderLive() else render()
                }
            }
        }
    }

    // ------------------------------------------------------------------ the list

    private val dismissSheet = { closeList() }

    private fun sheetGlass() = glassBg(24f)

    private fun sheet() = vertical().apply {
        isClickable = true
        background = sheetGlass()
        setPadding(px(22f), px(16f), px(18f), px(16f))
        if (touch) dismissAction(dismissSheet)
    }

    private fun fillSheet(s: LinearLayout) {
        // The list is rebuilt on every change: keep where the person had scrolled to.
        val scrolled = s.getChildAt(s.childCount - 1)?.scrollY ?: 0
        s.removeAllViews()
        s.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val title = g.name(23f, g.colors.tx, Inter.LIGHT).apply { text = notificationText("notifications.title"); letterSpacing = -0.02f }
            // A live activity stays through Clear all: only Home Assistant ends it.
            val clear = if (state.list.none { !it.isLive }) null else g.text(14f, look.glassMu, Inter.MEDIUM).apply {
                text = notificationText("notifications.clear")
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minimumHeight = px(44f)
                focusRing(10f)
                setOnClickListener { hub.clearAll() }
            }
            // Large text, or a long word: Clear all goes under the heading.
            addView(TightRow(context, 0, tight = { room ->
                clear?.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                clear != null && Layout.getDesiredWidth(title.text, title.paint) > room - clear.measuredWidth
            }).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                clear?.let(::addView)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(closeButton(notificationText("notifications.close"), dismissSheet))
        })
        val rows = vertical()
        // On a low screen with large text, Do not disturb scrolls away with the list: the notifications get the room.
        val head = if (screenH() < px(300f * resources.configuration.fontScale)) rows else s
        head.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10f), 0, px(12f))
            addView(vertical().apply {
                addView(g.text(16.5f, g.colors.tx).apply { text = notificationText("notifications.dnd") })
                addView(g.text(14f, g.colors.mu).apply { text = if (state.doNotDisturb) notificationText("notifications.criticalSound") else notificationText("notifications.off") },
                    below(-1, -2, 0f, px(4f)))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(g.toggle(state.doNotDisturb, notificationText("notifications.dnd")) { on -> onDoNotDisturb?.invoke(on) })
        })
        head.addView(View(context).apply { setBackgroundColor(g.colors.bd) }, LinearLayout.LayoutParams(-1, px(1f).coerceAtLeast(1)).apply { bottomMargin = px(12f) })
        if (state.list.isEmpty()) rows.addView(g.text(15f, g.colors.mu).apply { text = NotificationsDefinition.NOTHING })
        state.list.forEachIndexed { i, e ->
            if (i > 0) rows.addView(View(context).apply { setBackgroundColor(look.edge) }, LinearLayout.LayoutParams(-1, 1))
            rows.addView(row(e), LinearLayout.LayoutParams(-1, -2))
        }
        rows.addView(g.text(14f, look.glassMu).apply { text = NotificationsDefinition.KEPT },
            below(-1, -2, 0f, px(10f)))
        s.addView(ScrollView(context).apply {
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(px(24f))
            // Its bar runs beside the switch and the close buttons, in the sheet's margin.
            scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
            setPadding(0, 0, px(BAR_DP), 0)
            addView(rows, LayoutParams(-1, -2))
            if (scrolled > 0) post { scrollTo(0, scrolled) }
        }, before(-1, 0, 1f, -px(BAR_DP)))
    }

    /** Do not disturb changed in the list. The activity saves it (the pane's setting). */
    var onDoNotDisturb: ((Boolean) -> Unit)? = null

    private fun row(e: Entry) = LinearLayout(context).apply {
        val n = e.notification
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(14f), 0, px(14f))
        minimumHeight = px(48f)
        focusRing(look.glassInk, 12f)
        setOnClickListener {
            // An update of a live activity that came while the finger was down has another id.
            val id = hub.state.list.firstOrNull { it.activity == e.activity }?.id ?: e.id
            // Another activity's card would stay in front of the badge this brings back.
            if (e.isLive) live.collapse()
            if (!e.isLive) selected = id
            folds.pin(id)
            hub.show(id)
            closeList()
        }
        addView(vertical().apply {
            addView(LinearLayout(context).apply {
                addView(g.text(15f, g.colors.tx, 600).apply { text = n.title.ifEmpty { n.message } },
                    before(0, -2, 1f, px(8f)))
                addView(g.text(14f, look.glassMu).apply { text = NotificationsDefinition.ago(now() - e.postedAt) })
            })
            if (n.title.isNotEmpty() && n.message.isNotEmpty()) addView(g.text(14f, look.glassMu).apply { text = n.message; maxLines = 3; ellipsize = TextUtils.TruncateAt.END },
                below(-1, -2, 0f, px(4f)))
            val critical = n.priority == Priority.CRITICAL
            if (e.held || n.url != null || critical || e.isLive) addView(LinearLayout(context).apply {
                fun tag(text: String, color: Int) = addView(g.label(text).apply { setTextColor(color) }, before(-2, -2, 0f, px(12f)))
                if (e.isLive) tag(notificationText("notifications.live"), look.glassLabel)
                if (critical) tag(notificationText("notifications.critical"), look.glassRose)
                if (e.held && (n.url == null || e.isLive)) tag(if (state.doNotDisturb) notificationText("notifications.heldDnd") else notificationText("notifications.held"), g.colors.fa)
                if (n.url != null && !e.isLive) addView(g.text(13.5f, g.colors.tx, Inter.MEDIUM).apply { text = notificationText("notifications.openPage") })
            }, below(-1, -2, 0f, px(8f)))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        loaded(e)?.bitmap?.let { addView(Rounded(context, it), LinearLayout.LayoutParams(px(60f), px(44f)).apply { marginStart = px(8f) }) }
        if (!e.isLive) addView(closeButton(notificationText("notifications.dismiss")) { hub.dismiss(e.id) })
    }

    // ------------------------------------------------------------------ pieces

    internal fun vertical() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    internal fun glassBg(r: Float) = GradientDrawable().apply {
        cornerRadius = r * dp
        // Opaque: it reads the same on a light dashboard and a dark one.
        setColor(look.glass)
        setStroke(1, OverlayLook.withAlpha(look.glassInk, 0.22f))
    }

    private fun pill() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = glassBg(999f)
        minimumHeight = px(44f)
        focusRing(look.glassInk)
        setPadding(px(14f), px(9f), px(16f), px(9f))
        addView(Moon(context, g.colors), before(px(16f), px(16f), 0f, px(9f)))
        addView(g.text(14f, g.colors.tx, Inter.MEDIUM))
        addView(g.text(14f, look.glassMu))
    }

    internal fun smallPill(label: String, white: Boolean = false) = g.text(14f, if (white) g.colors.bg else g.colors.tx, Inter.MEDIUM).apply {
        text = label
        gravity = Gravity.CENTER
        minimumHeight = px(44f)
        val side = px(18f)
        // TextView clips at the padding. Leave two physical pixels for glyphs that extend
        // beyond the rounded advance, without changing the button's width or text center.
        minWidth = maxOf(px(78f), ceil(Layout.getDesiredWidth(label, paint)).toInt() + 2 * side)
        isClickable = true
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(if (white) g.colors.primary else g.colors.s2)
            if (!white) setStroke(1, look.edge)
        }
        setPadding(side - 2, px(8f), side - 2, px(8f))
        focusRing()
    }

    /**
     * The time left until [endsAt], of [totalMs], as a bar that empties. It slides: one linear animation over the
     * time left, which sets the fill's scaleX in whole pixels of its width. A scaleX that doesn't change doesn't
     * invalidate, so the window redraws only when the bar moves a pixel (the S1's 120 px pill over 90 s: about one
     * frame in 0.75 s), never a draw on every vsync; no onDraw or layout either way. Android has no public way to run
     * it on the RenderThread (API 34's ViewPropertyAnimator has no RenderThread backend; RenderNodeAnimator is hidden).
     * It runs only while the window is shown (not on a sleeping panel) and stops when the bar goes; a new bar
     * starts from where the time really is. With the system's animations off (duration scale 0, which is also what
     * Remove animations sets) there is no animation: the fill steps once a second with the text ([step]).
     */
    private inner class TimeLeft(context: Context, private val endsAt: Long, private val totalMs: Long) : FrameLayout(context) {
        private val fill = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(g.colors.a, g.colors.b)).apply { cornerRadius = 999f }
            pivotX = 0f
        }
        private var animator: ValueAnimator? = null

        init {
            background = GradientDrawable().apply { setColor(look.track); cornerRadius = 999f }
            addView(fill, LayoutParams(-1, -1))
            step()
        }

        private fun leftMs() = (endsAt - now()).coerceAtLeast(0)

        /**
         * The system's animator duration scale: Developer options, and 0 with Remove animations. From the setting
         * the system copies into ValueAnimator, because ValueAnimator.getDurationScale is API 33 and
         * areAnimatorsEnabled API 26 (the S1 is API 29; the legacy build API 23).
         */
        private fun animatorScale(): Float =
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

        /** [f] of the fill, rounded up to its next whole pixel: it reaches 0 only when the time does. */
        private fun wholePixels(f: Float): Float {
            val w = fill.width
            return if (w > 0) ceil(f * w) / w else f
        }

        /** The fill where the time is, unless the animation is moving it. */
        fun step() {
            if (animator == null) fill.scaleX = (leftMs() / totalMs.toFloat()).coerceIn(0f, 1f)
        }

        private fun slide() {
            stop()
            step()
            val left = leftMs()
            val scale = animatorScale()
            if (!windowShown || !isAttachedToWindow || left == 0L || scale <= 0f) return
            animator = ValueAnimator.ofFloat(fill.scaleX, 0f).apply {
                // The system scales every animator's duration; a countdown keeps real time.
                duration = (left / scale).toLong()
                interpolator = LinearInterpolator()
                addUpdateListener { a -> fill.scaleX = wholePixels(a.animatedValue as Float) }
                // Ended by itself: at the end of the time, or at once where the system turned animations off past
                // the setting (Battery Saver on Android 10 keeps the setting at 1). The bar steps from where it is.
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        if (a !== animator) return
                        animator = null
                        step()
                    }
                })
                start()
            }
        }

        private fun stop() {
            val a = animator
            animator = null
            a?.cancel()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            slide()
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == VISIBLE) slide() else stop()
        }
    }

    /** A picture with the card's rounded corners, cropped to fill. */
    private class Rounded(context: Context, private val bmp: Bitmap) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        private val radius = 14 * resources.displayMetrics.density
        private val dst = RectF()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            p.shader.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate((w - bmp.width * scale) / 2, (h - bmp.height * scale) / 2)
            })
            dst.set(0f, 0f, w.toFloat(), h.toFloat())
        }

        override fun onDraw(c: Canvas) = c.drawRoundRect(dst, radius, radius, p)
    }

    /** Do not disturb's moon, in the theme's two lights. */
    private class Moon(context: Context, private val colors: Glass.Colors) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = width / 2f
            p.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), colors.a, colors.b, Shader.TileMode.CLAMP)
            val moon = Path().apply { addCircle(r, r, r, Path.Direction.CW) }
            moon.op(Path().apply { addCircle(r * 1.55f, r * 0.6f, r * 0.85f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
            c.drawPath(moon, p)
        }
    }

    companion object {
        const val CARD_DP = 360f
        const val VIEW_DP = 400f
        const val CARD_SIDE_DP = 20f
        /** How long a card waits for the view in it before it shows without. */
        const val VIEW_WAIT_MS = 600L
        const val SHEET_DP = 396f
        const val MARGIN_DP = 16f
        /** What the cards leave free above them for the close button of a shard's own screen. */
        const val CORNER_DP = 56f
        const val BAR_DP = 10f
        /** A picture that takes longer than this says that it's loading. */
        const val LOADING_AFTER_MS = 400L
        /** Less than this free beside the cards, and the live badges wait until they go. */
        const val LIVE_MIN_DP = 240f
        /** Fallback shade when there is no dashboard capture. */
        val SCRIM = Color.argb(110, 10, 11, 15)
        /** The half view's bar, at the dialog's foot. */
        const val FOOTER_DP = 72f
        const val SHEET_RADIUS_DP = 28f
        val OPEN_THE_VIEW: String get() = notificationText("notifications.openView")
        /** How long a half view waits for the dashboard's picture, with the screen on, before it opens without it. */
        const val CAPTURE_DEADLINE_MS = 750L

        /** The half view's dialog on a [w] x [h] screen: the long side's half, on the right of a landscape one, at the bottom of a portrait one. */
        fun dialogRect(w: Int, h: Int): Rect = if (side(w, h)) Rect(w / 2, 0, w, h) else Rect(0, h / 2, w, h)

        /** The part of a [w] x [h] screen that a dialog at [d] leaves, on whichever side of it: [d] takes one side from end to end. */
        fun besideDialog(d: Rect, w: Int, h: Int): Rect = when {
            d.left > 0 -> Rect(0, 0, d.left, h)
            d.top > 0 -> Rect(0, 0, w, d.top)
            d.right < w -> Rect(d.right, 0, w, h)
            else -> Rect(0, d.bottom, w, h)
        }

        private fun side(w: Int, h: Int) = w >= h

        fun clock(ms: Long): String {
            val s = (ms + 999) / 1000
            val locale = dev.glassworks.i18n.Language.locale
            return if (s >= 3600) String.format(locale, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
            else String.format(locale, "%d:%02d", s / 60, s % 60)
        }

        /** Decodes [bytes] at no more than about [width] px wide, so a camera's full frame doesn't cost the S1's RAM. */
        fun decode(bytes: ByteArray, width: Int): Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= width) sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
