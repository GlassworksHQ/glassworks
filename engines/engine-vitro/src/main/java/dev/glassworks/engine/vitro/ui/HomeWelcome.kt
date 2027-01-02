/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.normalLineBoxMetrics
import dev.glassworks.engine.vitro.cards.normalLines
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HomeWelcomeRead
import dev.glassworks.engine.vitro.data.HomeWelcomeRead.Answer
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.HomeDashboardStrategy
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.ui.Inter
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Home's one-time welcome (`ha-panel-home.ts`, `_showBanner`, the same from 2026.10 to 2027.1): shown until somebody
 * dismisses it, on a home that was set up before 2026.2 and has no old Overview left. Home Assistant reads `home`'s
 * settings as its page loads and doesn't follow them. Vitro has them, and the version the home was set up with, from
 * making Home ([homeSettings]) or from the last start ([kept]), and asks again only for a welcome that shows: when Home
 * opens again, and when Home Assistant's page gives the screen back. Its dialog is Home Assistant's own, on its page,
 * and so is what that saves.
 *
 * It's there with Home's first cards or not at all: an answer that comes later counts from the next time Home comes on
 * screen, so the cards don't move under a finger. Main thread, but for [versionWanted].
 */
internal class HomeWelcome(private val owner: VitroView) : ViewTreeObserver.OnPreDrawListener {
    /** Home Assistant's panels, null while it hasn't listed them. */
    var panels: () -> List<SidebarPanel>? = { null }

    private val banners = Collections.newSetFromMap(WeakHashMap<HomeWelcomeBanner, Boolean>())
    @Volatile private var session: VitroSession? = null
    @Volatile private var home: JSONObject? = null
    @Volatile private var core: JSONObject? = null
    /** Home Assistant doesn't say the version, now or at the last start. It goes on without it, as for a home that has none. */
    @Volatile private var refused = false
    /** [home] is from this connection. [fresh]: and Home hasn't opened since. */
    @Volatile private var live = false
    private var fresh = false
    private var open = false
    /** Home's cards have been on screen since it opened. */
    private var seen = false
    private var watching = false
    private var covered = false
    private var learning = false

    var showing = false
        private set

    private val dismissed get() = HomeWelcomeRead.dismissed(home)

    /** Whether a home whose welcome isn't dismissed is still to be asked for the version it was set up with. Any thread. */
    val versionWanted get() = (session !== owner.session || core == null && !(refused && live)) && !oldOverview

    private val oldOverview get() = panels()?.any { it.path == "lovelace" && it.configured } == true

    private val wanted get() = home != null && !dismissed && (refused || core?.let { HomeWelcomeRead.setUpBefore20262(it.opt(VERSION)) } == true) &&
        owner.session?.haConfig?.invoke()?.optString("state") == "RUNNING" &&
        panels() != null && !oldOverview && HomeWelcomeRead.hasWords()

    fun add(banner: HomeWelcomeBanner) { banners += banner }

    /** `home`'s settings, as this Home was made with them, and the version's answer if it was asked for. What to keep for the next start. */
    fun homeSettings(settings: JSONObject, version: Answer?): JSONObject {
        followSession()
        home = settings
        live = true
        fresh = true
        if (version is Answer.Settings) { core = version.value; refused = false } else if (version == Answer.Refused) refused = true
        sync()
        return JSONObject().put("home", JSONObject().put(HomeWelcomeRead.DISMISSED, dismissed))
            .putOpt("core", core?.let { JSONObject().putOpt(VERSION, it.opt(VERSION)) }).putOpt("refused", refused.takeIf { it })
    }

    /** What the last start kept ([homeSettings]), for what Home Assistant hasn't answered yet. */
    fun kept(saved: JSONObject) {
        followSession()
        if (!live) home = saved.optJSONObject("home")
        if (core == null && !refused) {
            core = saved.optJSONObject("core")
            refused = saved.optBoolean("refused")
        }
        sync()
    }

    fun refresh() {
        followSession()
        if (owner.dashboard == null || owner.drawnDashboard() != HomeDashboardStrategy.PANEL) return close()
        if (!open) {
            open = true
            unseen()
            if (live && !fresh && wanted) readHome()
            fresh = false
        }
        sync()
    }

    /** Home is gone from the page. */
    fun close() {
        open = false
        showing = false
        sync()
    }

    /** Nobody sees Home now: what's known by the time it's back is there with it. */
    fun unseen() {
        seen = false
        if (open && !watching) {
            watching = true
            owner.viewTreeObserver.addOnPreDrawListener(this)
        }
        sync()
    }

    override fun onPreDraw(): Boolean {
        // Android 9 calls this for a window that's hidden too, which [View.isShown] doesn't know.
        if (open && (!owner.isShown || owner.windowVisibility != View.VISIBLE || owner.viewCache[owner.currentViewIndex] == null)) return true
        owner.viewTreeObserver.removeOnPreDrawListener(this)
        watching = false
        seen = open
        return true
    }

    private fun sync() {
        if (showing) showing = open && !dismissed && HomeWelcomeRead.hasWords()
        else if (open && !seen) showing = wanted
        banners.toList().forEach { it.sync() }
    }

    private fun followSession() {
        if (session === owner.session) return
        home = null
        core = null
        refused = false
        live = false
        session = owner.session // last: until then [versionWanted] knows that the rest is another session's
        close()
    }

    private fun readHome() {
        val from = session ?: return
        HomeWelcomeRead.ask("home", from.callWs) { answer ->
            from.main.post {
                if (session !== from || answer !is Answer.Settings) return@post
                home = answer.value
                sync()
            }
        }
    }

    fun learnMore() {
        learning = true
        owner.header.invokeAction(HeaderAction.WELCOME)
    }

    /** Home Assistant's page covers this one, or gave it back: that's a page load for the welcome. */
    fun covered(now: Boolean) {
        if (covered == now) return
        covered = now
        if (now || !learning && !showing) return unseen()
        // Dismissed there, most likely. A member's "dismissed" is refused, so for them it's back the next time.
        if (learning) { showing = false; seen = true }
        learning = false
        readHome()
        sync()
    }

    private companion object {
        const val VERSION = "onboarded_version"
    }
}

/**
 * The welcome's bar (`.banner`): below the header, or in a room below its own toolbar ([inSubview]), where the page
 * starts below it. 8 and 16 px in, the text 200 px wide at least and the button at the end, on a second row when
 * they don't fit.
 */
internal class HomeWelcomeBanner(context: Context, private val owner: VitroView, private val inSubview: Boolean) : ViewGroup(context) {
    private val welcome get() = owner.header.welcome
    private var drawn: Pair<ResolvedTheme, Long>? = null
    private lateinit var icon: MdiIconView
    private lateinit var text: android.widget.TextView
    internal lateinit var button: HaButton
        private set
    private var wraps = false

    init {
        visibility = GONE
        owner.header.welcome.add(this)
        sync()
    }

    fun sync() {
        val here = inSubview || owner.dashboard?.views?.getOrNull(owner.currentViewIndex)?.subview != true
        val show = here && welcome.showing && build()
        val next = if (show) VISIBLE else GONE
        if (visibility != next) visibility = next
    }

    private fun build(): Boolean {
        val theme = owner.headerTheme()
        if (drawn == theme to HaText.version) return true
        val ctx = owner.cardContext(theme, -1) ?: return false
        drawn = theme to HaText.version
        removeAllViews()
        setBackgroundColor(theme.primaryColor)
        val ink = theme.color("text-primary-color")
        icon = MdiIconView(context).apply { setIcon("mdi:home-assistant", ink) }
        text = cssBlockText(ctx, 14f, ink, Inter.MEDIUM).apply {
            text = HaText.ui("ui.panel.home.banner.welcome_message")
            // The banner is a sibling of hui-root. Its text inherits normal, outside the dashboard's 1.6 line height.
            val (line, above) = normalLineBoxMetrics(this)
            normalLines(this, line, above)
        }
        button = HaButton(ctx, accent = false, small = true, filled = true).apply {
            setLabel(HaText.ui("ui.panel.home.banner.learn_more"))
            setGuardedClickListener { welcome.learnMore() }
        }
        listOf(icon, text, button).forEach(::addView)
        return true
    }

    /** Full screen hides the header: the bar is the first thing below the screen's top edge then. */
    private val insetTop get() = if (!inSubview && owner.header.visibility != VISIBLE) owner.contentHost.safe.top else 0

    /** The screen's edges at the sides, where the page's own content starts and ends too. A room's page has them around it. */
    private val insetLeft get() = if (!inSubview && owner.sidebar.inset == 0) owner.contentHost.safe.left else 0
    private val insetRight get() = if (inSubview) 0 else owner.contentHost.safe.right

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    /** A CSS length from the bar's edge, on the device pixel Gecko puts it on. */
    private fun at(css: Float) = (css * owner.dp).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (width - insetLeft - insetRight - 2 * at(16f)).coerceAtLeast(0)
        fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
        button.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST), exactly(at(32f)))
        wraps = at(208f) + button.measuredWidth > inner
        val content = if (wraps) inner else inner - at(8f) - button.measuredWidth
        icon.measure(exactly(at(24f)), exactly(at(24f)))
        text.measure(MeasureSpec.makeMeasureSpec((content - at(32f)).coerceAtLeast(0), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val line = maxOf(icon.measuredHeight, text.measuredHeight)
        val rows = if (wraps) line + at(8f) + button.measuredHeight else maxOf(line, button.measuredHeight)
        val height = at(16f) + rows
        // ha-panel-home gives hui-root offsetHeight in whole CSS pixels. Keep the painted bar intact and
        // start the page at the device pixel containing that edge (80 px at 1.5x becomes 53 CSS px, or 79.5 px).
        val pageOffset = ((height / owner.dp).roundToInt() * owner.dp).toInt()
        (layoutParams as? MarginLayoutParams)?.bottomMargin = pageOffset - height
        setMeasuredDimension(width, insetTop + height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (childCount == 0) return
        val rtl = pageRtl(this)
        val top = insetTop + at(8f)
        val room = width - insetLeft - insetRight
        fun place(v: View, start: Int, y: Int) {
            val x = insetLeft + if (rtl) room - start - v.measuredWidth else start
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        val line = maxOf(icon.measuredHeight, text.measuredHeight)
        val row = if (wraps) line else maxOf(line, button.measuredHeight)
        place(icon, at(16f), top + (row - icon.measuredHeight) / 2)
        place(text, at(48f), top + (row - text.measuredHeight) / 2)
        place(button, room - at(16f) - button.measuredWidth, if (wraps) top + line + at(8f) else top + (row - button.measuredHeight) / 2)
    }

    /** The engine hides the whole page while Home Assistant's own covers it. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!inSubview && changedView === owner) welcome.covered(visibility != VISIBLE)
    }

    /** The screen went off, or another app came: nobody sees the page. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (!inSubview && visibility != VISIBLE) welcome.unseen()
    }
}
