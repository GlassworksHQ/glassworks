/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.i18n.Catalog
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.OverlayLook

private val panelText = Catalog("panel")

/**
 * Main thread. One layer in the activity, below all the pane layers, setup and the settings menu. An urgent card (a
 * call) can't wait under the menu: when one first shows, [attach]'s `urgentShown` runs, and the activity closes the
 * menu, as a notification does when it reveals itself. Ordinary cards stay under it until it closes.
 */
class ShardOverlays {
    private var layer: FrameLayout? = null
    private var quiet = { false }
    private var wake: () -> Unit = {}
    private var urgentShown: () -> Unit = {}
    private var kiosk: KioskPrefs? = null
    /** The overlays' theme now: reads [KioskPrefs.overlayPick] by default; a test can supply its own. */
    var theme: (() -> Themes.Pick)? = null
    private val active = mutableMapOf<String, Entry>()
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
        val parent = layer ?: return false
        if (parent.childCount == 0) return false
        val top = parent.getChildAt(parent.childCount - 1)
        val entry = active.values.firstOrNull { it.frame === top } ?: return false
        entry.dismiss()
        return true
    }

    /** Whether a shard other than [id] shows an urgent card now (a call): a shard's controls wait for it (#2489). */
    fun urgentShowing(id: String): Boolean = active.values.any { it.host.id != id && it.isShowing && it.urgent }

    /** Whether any shard shows an urgent card now: touches are for it (#3919). */
    fun urgentShowing(): Boolean = active.values.any { it.isShowing && it.urgent }

    /** Whether a shard's card shows at ([x], [y]) in the window: a touch there is the card's, not the dashboard's (#3919). */
    fun cardAt(x: Float, y: Float): Boolean = active.values.any { it.isShowing && it.covers(x, y) }

    fun languageChanged() {
        active.values.forEach { it.close.text = panelText("panel.close") }
    }

    fun detach(parent: FrameLayout) {
        if (layer !== parent) return
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        layer = null
        quiet = { false }
        wake = {}
        urgentShown = {}
        active.values.toList().forEach { it.dismiss() }
    }

    /** A host belongs to exactly one start. A late stop cannot close a newer instance's overlay. */
    internal inner class Host(
        val id: String, val name: String, val dismissed: (() -> Unit) -> Unit,
    ) : OverlayHost {
        @Volatile private var stopped = false

        fun stop() {
            stopped = true
            val close = Runnable { active[id]?.takeIf { it.host === this }?.dismiss() }
            if (Looper.myLooper() == main.looper) close.run() else main.post(close)
        }

        override fun show(view: View, options: OverlayOptions): Overlay = present(options) { _, _ -> view }

        override fun showText(title: String, message: String, options: OverlayOptions): Overlay = present(options, textOnly = true) { g, entry ->
            val shardTheme = PanelShardTheme(g.context) { currentPick(g.context) }
            val heading = shardTheme.title(g.context, title)
            val body = shardTheme.body(g.context, message).apply { setPadding(0, g.px(8f), 0, 0) }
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
            if (stopped || parent == null || !admit(id)) {
                main.post { dismissed(options.onDismissed) }
                return Refused
            }
            val look = OverlayLook(currentPick(parent.context).palette)
            val g = Glass(parent.context, look.colors)
            active[id]?.dismiss()
            val entry = Entry(this, parent, g, look)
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

    private inner class Entry(val host: Host, val parent: FrameLayout, private val g: Glass, initial: OverlayLook) : Overlay {
        val close = g.ghost(panelText("panel.close")).apply { setOnClickListener { dismiss() } }
        private val headerLabel = g.label(host.name).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        var textOnly = false
            private set
        var textTitle: TextView? = null
        var textBody: TextView? = null
        private val content = FrameLayout(parent.context)
        private val card = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            background = g.surface(PanelShardTheme.CARD_RADIUS_DP, initial.glass, initial.edge)
            isClickable = true
            val inset = g.px(20f)
            setPadding(inset, g.px(12f), inset, inset)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, g.px(12f))
                addView(headerLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = g.px(8f) })
                addView(close)
            }, -1, -2)
            addView(content, -1, -2)
        }

        fun applyLook(look: OverlayLook) {
            card.background = g.surface(PanelShardTheme.CARD_RADIUS_DP, look.glass, look.edge)
            headerLabel.setTextColor(look.colors.fa)
            close.setTextColor(look.colors.tx)
            close.background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(look.colors.s2)
                setStroke(g.px(1f).coerceAtLeast(1), look.colors.bd)
            }
            textTitle?.setTextColor(look.glassInk)
            textBody?.setTextColor(look.colors.mu)
        }
        val frame = object : FrameLayout(parent.context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val w = (MeasureSpec.getSize(widthSpec) - g.px(32f)).coerceIn(1, g.px(560f))
                val h = (MeasureSpec.getSize(heightSpec) - g.px(32f)).coerceAtLeast(1)
                super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
            }
        }.apply { addView(card, -1, -2) }
        private lateinit var options: OverlayOptions
        private var deadline = Long.MAX_VALUE
        private var woke = false
        /** Whether this card, once urgent and showing, has had the menu closed for it: once, so a call's updates don't close the menu the person opened again. */
        private var announced = false
        private val tick = Runnable { refresh() }

        override val isShowing: Boolean get() = frame.parent != null
        val urgent: Boolean get() = ::options.isInitialized && options.urgent

        fun covers(x: Float, y: Float): Boolean {
            val at = IntArray(2).also(frame::getLocationInWindow)
            return x >= at[0] && x < at[0] + frame.width && y >= at[1] && y < at[1] + frame.height
        }

        override fun update(view: View, options: OverlayOptions) = bind(view, options, textOnly = false)

        fun bind(view: View, options: OverlayOptions, textOnly: Boolean) {
            check(Looper.myLooper() == main.looper)
            if (active[host.id] !== this) return
            if (view.parent != null && view.parent !== content) throw IllegalArgumentException("Overlay view already attached")
            if (view.parent !== content) {
                content.removeAllViews()
                content.addView(view)
                applyLook(OverlayLook(currentPick(parent.context).palette))
            }
            this.textOnly = textOnly
            this.options = options
            close.visibility = if (!textOnly && options.ownDismiss) View.GONE else View.VISIBLE
            options.timeoutMs?.let {
                deadline = minOf(deadline, SystemClock.elapsedRealtime() + minOf(it, MAX_TIMEOUT))
            }
            refresh()
        }

        // Waiting spends the original timeout too. Never wake for an expired or suppressed overlay.
        private fun refresh() {
            main.removeCallbacks(tick)
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return dismiss()
            if (!options.urgent && quiet()) {
                parent.removeView(frame)
            } else {
                if (!isShowing) parent.addView(frame, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                if (options.wakeScreen && !woke) {
                    woke = true
                    wake()
                }
                if (options.urgent && !announced) {
                    announced = true
                    urgentShown()
                }
            }
            if (deadline != Long.MAX_VALUE) main.postDelayed(tick, if (options.urgent) left else minOf(left, 1_000L))
        }

        override fun dismiss() {
            check(Looper.myLooper() == main.looper)
            if (active[host.id] !== this) return
            active.remove(host.id)
            main.removeCallbacks(tick)
            parent.removeView(frame)
            content.removeAllViews()
            main.post { host.dismissed(options.onDismissed) }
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

        fun androidQuiet(context: Context): Boolean {
            val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            return filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                filter == NotificationManager.INTERRUPTION_FILTER_ALARMS || filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
    }
}
