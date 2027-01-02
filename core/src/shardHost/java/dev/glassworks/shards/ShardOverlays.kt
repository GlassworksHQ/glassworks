/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.OpenDecoders
import dev.glassworks.frame.Input
import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.OverlayStage
import dev.glassworks.ui.QuietMotion

private val panelText = Catalog("panel")

/**
 * Main thread. One layer in the activity, below all the pane layers, setup and the settings menu. An urgent card (a
 * call) can't wait under the menu: when one first shows, [attach]'s `urgentShown` runs, and the activity closes the
 * menu, as a notification does when it reveals itself. Ordinary cards stay under it until it closes.
 */
class ShardOverlays(private val callVisible: (Boolean) -> Unit = {}) {
    private var layer: FrameLayout? = null
    internal var input = Input.TOUCH
    private lateinit var motion: QuietMotion
    private var column: RectF? = null
    private var dock: RectF? = null
    private var live: RectF? = null

    fun keepClear(column: RectF?, dock: RectF?, live: RectF?) {
        if (this.column == column && this.dock == dock && this.live == live) return
        this.column = column
        this.dock = dock
        this.live = live
        active.values.forEach { it.reposition() }
    }

    /** The room a small card on the screen needs, for the notifications over it ([dev.glassworks.PanelExtensions.onRoom]); null for none. */
    var onRoom: ((Size?) -> Unit)? = null
    private var toldRoom: Size? = null
    private val tellRoom = Runnable {
        val now = active.values.mapNotNull { it.needs }.maxByOrNull { it.height }
        if (now != toldRoom) { toldRoom = now; onRoom?.invoke(now) }
    }

    /** The notifications lay themselves out for it, which they can't from inside a layout. */
    private fun roomChanged() {
        main.removeCallbacks(tellRoom)
        main.post(tellRoom)
    }

    private var menuOpen = false
    private val asked = HashSet<String>()

    /** What a shard shows now is about what somebody just tapped or typed on its page in the settings menu: they're there to see it. */
    val overMenu: Boolean get() = active.values.any { it.isShowing && it.onMenu }

    /** Lies over the settings menu, for the cards that answer a tap in it and no others. Made with the first. */
    private var menuLayer: FrameLayout? = null
    private lateinit var menuMotion: QuietMotion

    private fun menuLayer(parent: FrameLayout): FrameLayout {
        menuLayer?.let { return it }
        val root = parent.parent as? ViewGroup ?: return parent
        val made = object : FrameLayout(parent.context) {
            private var guarded = false

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) guarded = menuMotion.catches(event.x, event.y)
                return guarded || super.dispatchTouchEvent(event)
            }
        }
        made.elevation = OVER_MENU_DP * parent.resources.displayMetrics.density
        root.addView(made, FrameLayout.LayoutParams(-1, -1))
        menuMotion = motionOn(made, parent)
        menuLayer = made
        return made
    }

    private fun motionOn(host: FrameLayout, parent: FrameLayout) =
        QuietMotion(host, { parent.isAttachedToWindow && parent.windowVisibility == View.VISIBLE }, { input == Input.TOUCH })

    fun menuShowing(showing: Boolean) {
        menuOpen = showing
        asked.clear()
        active.values.toList().forEach { it.menuChanged() }
    }

    /** Somebody pressed a button of shard [id]'s settings, or changed one, here or in Manage. Any thread. */
    fun asked(id: String) {
        if (Looper.myLooper() == main.looper) { if (menuOpen) asked += id } else main.post { if (menuOpen) asked += id }
    }

    internal fun guards(x: Float, y: Float) = layer != null && !urgentShowing() && motion.catches(x, y)

    private var quiet = { false }
    private var wake: () -> Unit = {}
    private var urgentShown: () -> Unit = {}
    private var urgentNow = false

    /** An urgent card shows (true), or the last one is gone, its way out included. */
    var onUrgent: (Boolean) -> Unit = {}

    private fun tellUrgent() {
        val now = closing != null || urgentShowing()
        if (now == urgentNow) return
        urgentNow = now
        onUrgent(now)
    }

    private var kiosk: KioskPrefs? = null
    /** The overlays' theme now: reads [KioskPrefs.overlayPick] by default; a test can supply its own. */
    var theme: (() -> Themes.Pick)? = null
    private val active = mutableMapOf<String, Entry>()
    private var closing: Entry? = null
    private val admissions = mutableMapOf<String, ArrayDeque<Long>>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) main.post { applyTheme() }
    }

    private fun currentPick(context: Context): Themes.Pick =
        runCatching { theme?.invoke() ?: KioskPrefs(context).overlayPick }.getOrDefault(Themes.DEFAULT)

    fun attach(parent: FrameLayout, doNotDisturb: () -> Boolean, wakeScreen: () -> Unit, urgentShown: () -> Unit = {}) {
        layer?.let(::detach)
        layer = parent
        motion = motionOn(parent, parent)
        quiet = doNotDisturb
        wake = wakeScreen
        this.urgentShown = urgentShown
        kiosk = runCatching { KioskPrefs(parent.context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    /**
     * The overlays' theme changed: the cards whose words are the panel's take it now. A card with a shard's own view
     * keeps its colors until the shard hands it a new one, as that view's ink was made for the ground it's on.
     */
    fun applyTheme() {
        val parent = layer ?: return
        val look = OverlayLook(currentPick(parent.context).palette)
        active.values.filter { it.textOnly }.forEach { it.applyLook(look) }
    }

    /** Back follows drawing order, including cards that appeared late after Do not disturb. */
    fun back(): Boolean {
        for (child in listOfNotNull(menuLayer, layer).flatMap { l -> (l.childCount - 1 downTo 0).map(l::getChildAt) }) {
            if (child === closing?.frame) return true
            val entry = active.values.firstOrNull { it.frame === child && it.isShowing } ?: continue
            entry.dismiss()
            return true
        }
        return false
    }

    /** Whether a shard other than [id] shows an urgent card now (a call): a shard's controls wait for it (#2489). */
    fun urgentShowing(id: String): Boolean = active.values.any { it.host.id != id && it.isShowing && it.urgent }

    /** Whether any shard shows an urgent card now: touches are for it (#3919). */
    fun urgentShowing(): Boolean = active.values.any { it.isShowing && it.urgent }

    /** A call has the whole screen, or is just leaving it. */
    val stageShowing: Boolean get() = closing != null || active.values.any { it.isShowing && it.fullScreen }

    /** Whether a shard's card shows at ([x], [y]) in the window: a touch there is the card's, not the dashboard's (#3919). */
    fun cardAt(x: Float, y: Float): Boolean = closing != null || active.values.any { it.isShowing && it.covers(x, y) }

    fun languageChanged() {
        active.values.forEach { it.languageChanged() }
    }

    fun detach(parent: FrameLayout) {
        if (layer !== parent) return
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        closing?.finishClose()
        motion.clear()
        layer = null
        keepClear(null, null, null)
        quiet = { false }
        wake = {}
        urgentShown = {}
        active.values.toList().forEach { it.dismiss() }
        menuLayer?.let { menuMotion.clear(); (it.parent as? ViewGroup)?.removeView(it) }
        menuLayer = null
        roomChanged()
        onUrgent = {}
    }

    /** A host belongs to exactly one start. A late stop cannot close a newer instance's overlay. */
    internal inner class Host(
        val id: String, val name: String, private val callMic: Claim? = null,
        val dismissed: (() -> Unit) -> Unit,
    ) : OverlayHost {
        @Volatile private var stopped = false

        /** The claim belongs to this exact start. Recheck on main after a call-thread change, even if delivery raced. */
        fun microphoneChanged() {
            if (callMic != null) main.post { if (active[id]?.host === this) followCall() }
        }

        fun followCall() {
            val mic = callMic ?: return
            val card = active[id]
            callVisible(card != null && card.host === this && card.urgent && !card.textOnly && card.isShowing && mic.isHeld)
        }

        fun stop() {
            stopped = true
            val close = Runnable { active[id]?.takeIf { it.host === this }?.dismiss() }
            if (Looper.myLooper() == main.looper) close.run() else main.post(close)
        }

        override fun show(view: View, options: OverlayOptions): Overlay = present(options) { _, _ -> view }

        override fun showText(title: String, message: String, options: OverlayOptions): Overlay = present(options, textOnly = true) { g, entry ->
            val shardTheme = PanelShardTheme(g.context) { currentPick(g.context) }
            val heading = shardTheme.title(g.context, title)
            val body = shardTheme.body(g.context, message).apply { setPadding(0, g.px(4f), 0, 0) }
            entry.textTitle = heading
            entry.textBody = body
            LinearLayout(g.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(heading)
                addView(body)
            }
        }

        private fun present(options: OverlayOptions, textOnly: Boolean = false, view: (Glass, Entry) -> View): Overlay {
            check(Looper.myLooper() == main.looper)
            val parent = layer
            if (stopped || parent == null || OpenDecoders.leaving || !admit(id)) {
                main.post { dismissed(options.onDismissed) }
                return Refused
            }
            val look = OverlayLook(currentPick(parent.context).palette)
            val g = Glass(parent.context, look.colors)
            active[id]?.dismiss()
            val entry = Entry(this, parent, g)
            val content = view(g, entry)
            if (content.parent != null) throw IllegalArgumentException("Overlay view already attached")
            active[id] = entry
            entry.bind(content, options, textOnly)
            return entry
        }
    }

    private fun admit(id: String): Boolean {
        val times = admissions.getOrPut(id) { ArrayDeque() }
        val now = SystemClock.elapsedRealtime()
        while (times.isNotEmpty() && now - times.first() >= MINUTE) times.removeFirst()
        if (times.size >= MAX_SHOWS) return false
        times.addLast(now)
        return true
    }

    private inner class Entry(val host: Host, val parent: FrameLayout, private val g: Glass) : Overlay {
        private val corner = ShardCard(g, host.name, motion, input == Input.TOUCH) { dismiss() }
        private val close = g.ghost(panelText("panel.close")).apply { setOnClickListener { dismiss() } }
        fun languageChanged() {
            close.text = panelText("panel.close")
            corner.cross.contentDescription = close.text
        }

        private val headerLabel = g.label(host.name).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        var textOnly = false
            private set
        var textTitle: TextView? = null
        var textBody: TextView? = null
        private val content = object : FrameLayout(parent.context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                val handled = super.dispatchTouchEvent(event)
                // A custom slider or scroller can take DOWN without advertising a scroll range.
                if (stage == null && handled && event.actionMasked == MotionEvent.ACTION_DOWN) corner.childClaimedTouch()
                return handled
            }

            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                // A shard built for the old card gets its usual column on the stage. A MATCH_PARENT view can
                // use the whole stage, e.g. for video alongside the controls.
                if (stage == null || getChildAt(0)?.layoutParams?.height == -1) return super.onMeasure(widthSpec, heightSpec)
                super.onMeasure(MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthSpec), g.px(520f)), MeasureSpec.EXACTLY), heightSpec)
            }
        }
        private val stageCard = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(g.px(16f), g.px(12f), g.px(16f), g.px(44f))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, g.px(12f))
                addView(headerLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = g.px(8f) })
                addView(close)
            }, -1, -2)
        }

        fun applyLook(look: OverlayLook) {
            corner.applyLook(look)
            textTitle?.setTextColor(look.glassInk)
            textBody?.setTextColor(look.glassMu)
        }
        private var stage: OverlayStage? = null
        private var lastUp = -1L
        private var pressed = false
        private var interrupted = false
        private var fade: ValueAnimator? = null
        private val endClose = Runnable { finishClose() }
        val frame = object : FrameLayout(parent.context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressed = true
                        interrupted = false
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> pressed = false
                }
                if (interrupted) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    interrupted = false
                    return true
                }
                if (stage != null && event.actionMasked == MotionEvent.ACTION_UP) lastUp = event.eventTime
                return super.dispatchTouchEvent(event)
            }

            override fun onTouchEvent(event: MotionEvent) = stage != null || super.onTouchEvent(event)

            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                if (stage != null) {
                    super.onMeasure(
                        MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthSpec), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightSpec), MeasureSpec.EXACTLY),
                    )
                    return
                }
                val w = MeasureSpec.getSize(widthSpec)
                val h = MeasureSpec.getSize(heightSpec)
                place(w, h)
                setMeasuredDimension(w, h)
            }
        }.apply {
            languageChanged()
            corner.across.addView(content, -1, -2)
            addView(corner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
        }
        // The upper pane can report its bounds during layout, after this layer was laid out.
        // Lay out at the destination once and glide there by translation.
        fun reposition() {
            if (stage != null || !attached) return
            if (!frame.isLaidOut) { if (parent.isLaidOut) place(parent.width, parent.height); return }
            // Over the menu there's nothing to keep clear of.
            if (answersMenu) corner.reposition(frame.width, frame.height, null, null, null)
            else corner.reposition(frame.width, frame.height, column, dock, live)
        }

        private fun place(w: Int, h: Int) {
            if (answersMenu) corner.place(w, h, null, null, null) else corner.place(w, h, column, dock, live)
            roomChanged()
        }

        /** It's about a tap in the settings menu, which is still open. */
        val answersMenu: Boolean get() = menuOpen && stage == null && !urgent && host.id in asked

        /** What it asks the notifications for, as a small card. */
        val needs: Size? get() = if (attached && stage == null && !answersMenu) corner.natural else null

        /** The menu closed: a card about it goes back to its place among the others, or waits for Do not disturb's end. */
        fun menuChanged() {
            if (!::options.isInitialized) return
            refresh()
            reposition()
        }

        private lateinit var options: OverlayOptions
        private var deadline = Long.MAX_VALUE
        private var woke = false
        /** Whether this card, once urgent and showing, has had the menu closed for it: once, so a call's updates don't close the menu the person opened again. */
        private var announced = false
        private val tick = Runnable { refresh() }
        /**
         * Open while this card fills the screen. A call's picture is decoded inside the shard, which the panel can't see
         * or ask, but a picture taken off the screen ends its decoder. So before the process ends, this card goes.
         */
        private var picture: AutoCloseable? = null

        private val attached get() = frame.parent != null
        val onMenu get() = attached && frame.parent === menuLayer

        private fun takeOff() { (frame.parent as? ViewGroup)?.removeView(frame) }
        override val isShowing: Boolean get() = active[host.id] === this && attached && (stage != null || corner.visibility == View.VISIBLE)
        val urgent: Boolean get() = ::options.isInitialized && options.urgent
        val fullScreen: Boolean get() = stage != null

        fun covers(x: Float, y: Float): Boolean {
            val surface = if (stage != null) frame else corner
            if (surface.visibility != View.VISIBLE) return false
            val at = IntArray(2).also(surface::getLocationInWindow)
            return x >= at[0] && x < at[0] + surface.width && y >= at[1] && y < at[1] + surface.height
        }

        override fun update(view: View, options: OverlayOptions) = bind(view, options, textOnly = false)

        fun bind(view: View, options: OverlayOptions, textOnly: Boolean) {
            check(Looper.myLooper() == main.looper)
            if (active[host.id] !== this) return
            if (view.parent != null && view.parent !== content) throw IllegalArgumentException("Overlay view already attached")
            val full = options.urgent && !textOnly
            // As in present(): no picture starts while the app ends. A small card stays as it is.
            if (full && stage == null && OpenDecoders.leaving) return
            if (!full) pictureGone()
            else if (picture == null) picture = OpenDecoders.opened("shard_card", OpenDecoders.Holder { dismiss() })
            if (view.parent !== content || full != (stage != null)) {
                // An UP from the old presentation must not run a newly bound control.
                if (pressed) interrupted = true
                frame.cancelPendingInputEvents()
                val palette = currentPick(parent.context).palette
                if (view.parent !== content) {
                    removeContent()
                    corner.contentChanged(if (textOnly) textBody else null)
                    // Only an explicit MATCH_PARENT height opts into the wide stage, even after a card update.
                    if (view.layoutParams == null) content.addView(view, -1, -2) else content.addView(view)
                }
                if (full) {
                    val screen = stage ?: openStage()
                    val look = screen.applyTheme(palette)
                    // At the very top FULL still admits 10% of the dashboard. Close that gap on marginal
                    // custom grounds where even that much black or white could wash out small type.
                    val behind = if (Themes.luminance(look.ink) > 0.5) Color.WHITE else Color.BLACK
                    val worst = Themes.mix(look.ground, behind, 0.1f)
                    screen.background = if (Themes.contrast(look.hint, worst) < 4.5) {
                        ColorDrawable(look.ground).apply { alpha = (255f * screen.content.alpha).toInt() }
                    } else null
                    PanelShardTheme.onStage(view, look)
                    PanelShardTheme.stageButton(close, ButtonKind.QUIET, look)
                    headerLabel.setTextColor(look.hint)
                    if (screen.parent == null) {
                        frame.addView(screen, -1, -1)
                        if (parent.isAttachedToWindow && Motion.animatorsOn(parent.context)) fade(screen, 0f, 1f, 260L)
                    }
                } else {
                    if (stage != null) {
                        PanelShardTheme.onStage(view, null)
                        closeStage()
                        corner.across.addView(content, -1, -2)
                        frame.addView(corner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
                    }
                    PanelShardTheme.onCard(view)
                    applyLook(OverlayLook(palette))
                }
            }
            if (full) headerLabel.gravity = if (options.ownDismiss) Gravity.CENTER else Gravity.START
            this.textOnly = textOnly
            this.options = options
            close.visibility = if (options.ownDismiss) View.GONE else View.VISIBLE
            corner.cross.visibility = if (input == Input.TOUCH && (textOnly || !options.ownDismiss)) View.VISIBLE else View.GONE
            options.timeoutMs?.let {
                deadline = minOf(deadline, SystemClock.elapsedRealtime() + minOf(it, MAX_TIMEOUT))
            }
            refresh()
        }

        /** The shard can't say when its decoder is free, so it gets [PICTURE_ENDS_MS] for it. */
        private fun pictureGone() {
            val gone = picture ?: return
            picture = null
            main.postDelayed({ gone.close() }, PICTURE_ENDS_MS)
        }

        private fun removeContent() {
            content.getChildAt(0)?.let {
                it.cancelPendingInputEvents()
                PanelShardTheme.onStage(it, null)
            }
            content.removeAllViews()
        }

        private fun openStage(): OverlayStage {
            closing?.finishClose()
            motion.clear()
            corner.animate().cancel()
            corner.alpha = 1f
            corner.translationX = 0f
            corner.translationY = 0f
            frame.removeView(corner)
            corner.across.removeView(content)
            stageCard.addView(content, -1, -2)
            val screen = OverlayStage(parent.context, OverlayStage.Veil.FULL)
            stage = screen
            screen.content.addView(stageCard, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            screen.content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (stageCard.parent !== screen.content) return@addOnLayoutChangeListener
                val bottom = textBottom(stageCard, stageCard.top)
                screen.setTextOver(0f, screen.width.toFloat(), bottom.toFloat())
                // Follow the overlay's determinate progress, if it has one (the call's volume).
                val progress = stageCard.findViewById<View>(android.R.id.progress) as? ProgressBar
                if (progress != null && !progress.isIndeterminate && progress.max > 0) {
                    val level = progress.progress.toFloat() / progress.max
                    screen.setLamp(0.34f + 0.36f * level, 0.5f + 0.36f * level, slitFrac = if (screen.look.isLight) maxOf(0.15f, level) else 1f)
                } else screen.setLamp(0.88f, 1f)
            }
            return screen
        }

        /** Only the unbacked words need protection from the lamp. The buttons have opaque fills. */
        private fun textBottom(v: View, y: Int): Int {
            if (v.visibility != View.VISIBLE) return 0
            if (v is TextView && v.background == null) return y + v.height
            var bottom = 0
            if (v is ViewGroup) for (i in 0 until v.childCount) {
                val child = v.getChildAt(i)
                bottom = maxOf(bottom, textBottom(child, y + child.top))
            }
            return bottom
        }

        private fun cancelFade() {
            val running = fade
            fade = null
            running?.cancel()
        }

        private fun fade(screen: OverlayStage, from: Float, to: Float, ms: Long, done: () -> Unit = {}) {
            cancelFade()
            fun show(fraction: Float) {
                val presence = from + (to - from) * fraction
                screen.setPresence(presence)
                screen.background?.alpha = (255f * presence).toInt()
            }
            show(0f)
            val animator = ValueAnimator.ofFloat(0f, 1f)
            fade = animator
            animator.duration = ms
            animator.addUpdateListener { show(it.animatedFraction) }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (fade !== animation) return
                    fade = null
                    done()
                }
            })
            animator.start()
        }

        private fun closeStage() {
            val screen = stage ?: return
            cancelFade()
            screen.releaseLamp()
            screen.content.removeView(stageCard)
            stageCard.removeView(content)
            frame.removeView(screen)
            stage = null
        }

        // Waiting spends the original timeout too. Never wake for an expired or suppressed overlay.
        private fun refresh() {
            main.removeCallbacks(tick)
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return dismiss()
            if (!options.urgent && quiet() && !answersMenu) { // whoever tapped is there
                takeOff()
            } else {
                val on = if (answersMenu) menuLayer(parent) else parent
                if (frame.parent !== on) {
                    takeOff()
                    // Scanner checks isShowing before opening the camera, before the first layout.
                    if (stage == null && parent.isLaidOut) place(parent.width, parent.height)
                    on.addView(frame, FrameLayout.LayoutParams(-1, -1))
                    if (stage == null) motion.enter(corner)
                }
                if (options.wakeScreen && !woke) {
                    woke = true
                    wake()
                }
                if (options.urgent && !announced) {
                    announced = true
                    urgentShown()
                }
            }
            host.followCall()
            tellUrgent()
            roomChanged()
            if (deadline != Long.MAX_VALUE) main.postDelayed(tick, if (options.urgent) left else minOf(left, 1_000L))
        }

        override fun dismiss() {
            check(Looper.myLooper() == main.looper)
            if (active[host.id] !== this) return
            active.remove(host.id)
            host.followCall()
            main.removeCallbacks(tick)
            if (stage == null && layer === parent && attached) {
                val on = frame.parent as ViewGroup
                (if (onMenu) menuMotion else motion).leave(corner, animate = on.getChildAt(on.childCount - 1) === frame, snapshot = true)
            }
            removeContent()
            pictureGone()
            val screen = stage
            if (screen != null && layer === parent && frame.isAttachedToWindow) leave(screen)
            else finishClose()
            tellUrgent()
            roomChanged()
            main.post { host.dismissed(options.onDismissed) }
        }

        /** Disconnect the shard immediately. Only the empty stage stays in the window on the way out. */
        private fun leave(screen: OverlayStage) {
            closing?.finishClose()
            closing = this
            screen.content.removeView(stageCard)
            // The call thread can take a while to confirm Decline. Count the guard from dismissal, not the tap.
            val now = SystemClock.uptimeMillis()
            val guardUntil = if (lastUp >= 0 && now - lastUp in 0..1_000L) now + 300L else now
            if (Motion.animatorsOn(parent.context) && screen.content.alpha > 0f) {
                // If frames stop arriving, don't trap touches forever. Even a 10x exit takes only 1.8 s.
                main.postDelayed(endClose, 3_000L)
                fade(screen, screen.content.alpha, 0f, 180L) { finishFade(screen, guardUntil) }
            } else {
                cancelFade()
                finishFade(screen, guardUntil)
            }
        }

        private fun finishFade(screen: OverlayStage, guardUntil: Long) {
            if (SystemClock.uptimeMillis() < guardUntil) {
                screen.visibility = View.GONE
                screen.releaseLamp()
                main.removeCallbacks(endClose)
                main.postAtTime(endClose, guardUntil)
            } else finishClose()
        }

        fun finishClose() {
            main.removeCallbacks(endClose)
            if (closing === this) closing = null
            takeOff()
            closeStage()
            tellUrgent()
        }
    }

    private object Refused : Overlay {
        override val isShowing = false
        override fun update(view: View, options: OverlayOptions) {}
        override fun dismiss() {}
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val MAX_TIMEOUT = 5 * MINUTE
        private const val MAX_SHOWS = 6

        /** Over the settings menu (24 dp), under a critical alert (28 dp) and the camera's dot (30 dp). */
        private const val OVER_MENU_DP = 25f

        /** How long a shard gets to free its decoder once its card is gone. Below [OpenDecoders.LIMIT_MS], or it's no use. */
        internal const val PICTURE_ENDS_MS = 400L

        fun androidQuiet(context: Context): Boolean {
            val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            return filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                filter == NotificationManager.INTERRUPTION_FILTER_ALARMS || filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
    }
}
