/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.text.method.DigitsKeyListener
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.brand.Tokens
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.onKeyboardCovers
import dev.glassworks.pane.BlueprintAction
import dev.glassworks.pane.BlueprintSurface
import dev.glassworks.manage.LOG_PAGE
import dev.glassworks.manage.ManageLog
import dev.glassworks.manage.OnlyOnManage
import dev.glassworks.manage.PanelActions
import dev.glassworks.manage.PanelHealth
import dev.glassworks.manage.PanelStatus
import dev.glassworks.manage.SettingsNav
import dev.glassworks.manage.paneRow
import dev.glassworks.manage.settingsNav
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsChange.couldNot
import dev.glassworks.pane.SettingsChange.hhmm
import dev.glassworks.pane.SettingsChange.parseRange
import dev.glassworks.pane.copyKey
import dev.glassworks.pane.shown
import dev.glassworks.platform.Platform
import dev.glassworks.ui.DetailRow
import dev.glassworks.ui.NameValueRow
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Glass.Companion.AMBER
import dev.glassworks.ui.Glass.Companion.BD
import dev.glassworks.ui.Glass.Companion.FA
import dev.glassworks.ui.Glass.Companion.MU
import dev.glassworks.ui.Glass.Companion.ROSE
import dev.glassworks.ui.Glass.Companion.TX
import dev.glassworks.ui.GlassSlider
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.PaneIcon
import dev.glassworks.ui.QrCode
import dev.glassworks.ui.StackView
import dev.glassworks.ui.TileGrid
import dev.glassworks.ui.TileView
import dev.glassworks.ui.UplightStore
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Wrap
import kotlin.math.roundToInt

/**
 * The kiosk settings menu, in the Manage page's layout (approved 2026-11-15). Left: the sidebar
 * ([SettingsSidebar], from the same [settingsNav] as the Manage page's): Overview, Panel, Panes and System,
 * and Done at the foot. Right: the page picked. The Overview ([OverviewPage]) is the Manage page's, from its
 * [PanelStatus] and [PanelActions]; it is where the menu opens. A section's page has its title with the
 * pane's on/off at top right ([SettingsSection.master]), then its rows. A switch applies when tapped, a
 * slider when let go, a duration or a time window when picked, a typed value on Save. A change that only
 * takes effect at start shows #33's banner with Restart now.
 *
 * A screen under [NARROW_DP] wide has no room for both: it opens on a list of the pages ([SettingsListPage]),
 * a name opens its page across the whole width under a bar with "‹ Settings" and Done, and Back goes from the page to
 * the list. Which one it is follows the screen as it turns (a phone turns without a new activity).
 *
 * While a PIN is set ([lock]), every opening starts at its keypad ([PinPad]) and the menu is drawn only after it.
 * Closing the menu locks it again, and so do leaving it alone ([IDLE_MS]) and the screen going off ([screenOff]).
 *
 * A full-screen overlay in MainActivity's window, above the setup screen. Main thread only.
 */
class KioskSettingsOverlay(context: Context) : FrameLayout(context) {

    data class Model(
        val sections: List<SettingsSection>,
        val version: String,
        /** The ids of the panes' sections: the sidebar's Panes. */
        val panes: Set<String> = emptySet(),
        /** The frame's name in words ("S1 Plus"), under "Settings". */
        val frame: String = "",
        /** By section, what only the Manage API, a backup and a copy to another panel see ([CoreSettings.apiRows]). */
        val apiRows: Map<String, List<SettingsItem>> = emptyMap(),
    )

    /**
     * What the Overview shows and does: the Manage page's own ([dev.glassworks.manage.ManageHost]). With it, the page's
     * [log] for the Log page, and what only that page can do ([only]), at its [address] (`192.0.2.10:8099`).
     */
    class Overview(
        val status: () -> PanelStatus, val actions: PanelActions, val log: ManageLog? = null,
        val only: () -> List<OnlyOnManage> = { emptyList() },
        val address: () -> String? = { null },
        /** Builds [PanelStatus] from an already-resolved [Model], avoiding a duplicate [S1Settings.model] call. */
        val statusFor: ((Model) -> PanelStatus)? = null,
    )

    /** Where the Log page reads the log; tests read it at once. */
    var logReader: (() -> Unit) -> Unit = { Thread(it, "glassworks-log-page").start() }

    /** The picked theme as it is now: every page's lamp, switches and sliders are lit in its colors. Null: the Overview's last. */
    var theme: (() -> Themes.Theme)? = null

    /** The Overview's source; without one the menu has no Overview and opens on its first section. */
    var overview: Overview? = null

    /** "Restart now": a change waits for the app to start again. */
    var onRestart: (() -> Unit)? = null

    /** How to add the panel to Home Assistant: setup's own step, once the menu has closed. */
    var onAdd: (() -> Unit)? = null
        set(v) { field = v; overviewPage.onAdd = v?.let { how -> { hide(); how() } } }

    /**
     * Whether what the app reads only as it starts is something else by now ([AtStart]), whoever changed it. Null where nothing was
     * kept: then only this menu's own changes count.
     */
    var changedSinceStart: (() -> Boolean)? = null

    /**
     * The model as it is now. After a pane is turned on or off its page changes (#212: an off pane's page
     * says what that means), so the menu asks again.
     */
    var reload: (() -> Model)? = null

    var isShowing = false
        private set

    /** Told when the menu opens (true) and starts closing (false), before the close fade exposes the page underneath. */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    /** The PIN asked before the menu opens, while one is set. */
    var lock: PinLock? = null
    /** Open at the keypad: nothing of the menu is drawn yet. */
    private var locked = false
    /** When someone last touched it, on the clock that runs while the panel sleeps too: a menu left open is locked by the time it wakes. */
    private var touchedAt = 0L

    private val g = Glass(context, SETTINGS_COLORS)
    private fun px(v: Float) = g.px(v)

    private var model: Model? = null
    private var current: String? = null
    /** What each other setting that waits for a restart was when this menu first changed it, and is now: put back, it waits for nothing. */
    private val waiting = HashMap<String, Pair<String, String>>()
    private var previewsRestart = false
    /** A change that needs a restart was made since the app started. */
    private val restartPending get() = previewsRestart || changedSinceStart?.invoke() == true || waiting.values.any { (first, now) -> first != now }

    /** The setting [key] went from [was] to [now], and the app reads it only as it starts. */
    private fun waits(key: String, was: String, now: String) {
        if (changedSinceStart != null && AtStart.knows(key.substringAfter('/'))) return
        waiting[key] = (waiting[key]?.first ?: was) to now
    }

    private fun keyOf(i: SettingsItem) = "$current/${i.copyKey ?: titleOf(i)}"

    private val listDone = g.primary("").apply {
        setPadding(0, px(12f), 0, px(12f))
        setOnClickListener { hide() }
    }
    private val sidebar = SettingsSidebar(context).apply {
        onTap = { id -> select(id) }
        foot.addView(listDone, FrameLayout.LayoutParams(-1, -2))
    }

    /** What only the Manage page can do, at the Overview's end. */
    private val overviewOnly = onlyCard()

    /** The pages' lights, while the menu is open: back on a page, its light is there at once. */
    private val lights = UplightStore(context)

    private val overviewPage = OverviewPage(context, lights).apply { onPane = { id -> select(id) }; onSwitch = ::switchPane; foot = overviewOnly }

    /** A narrow screen's first page, in the sidebar's place. */
    private val listPage = SettingsListPage(context, lights).apply { onTap = { id -> select(id) } }
    /** What the Overview last read, for the list's headline. */
    private var lastStatus: PanelStatus? = null

    private val title = g.heading(35f).apply { ellipsize = TextUtils.TruncateAt.END }
    /** The pane's on/off, at top right ([SettingsSection.master]). */
    private val masterSlot = FrameLayout(context)
    private val unavailable = g.text(15f, MU).apply { setLineSpacing(0f, 1.2f) }
    private val problem = g.text(15f, ROSE).apply { setLineSpacing(0f, 1.2f); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val banner = Banner()
    /** The section's items: cards of rows ([card]), and what sits between them (a status line, tiles, a pane's own view). */
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private val appContext = context.applicationContext
    private var memoryRegistered = false
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clearScrollPageLayer()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {}

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = clearScrollPageLayer()
    }

    private fun setMemoryRegistered(active: Boolean) {
        if (memoryRegistered == active) return
        memoryRegistered = active
        if (active) {
            appContext.registerComponentCallbacks(memoryCallbacks)
        } else {
            appContext.unregisterComponentCallbacks(memoryCallbacks)
        }
    }

    /** The widest a row's value gets on the right, so its name keeps room. */
    private val valueMax get() = px(resources.configuration.screenWidthDp * 0.3f)
    /** The page's name and the pane's switch, over its lamp when it has one. */
    private val stage = PageStage(context, g, title, masterSlot).apply {
        onMove = { v -> level(v).let { high -> sectionLit.atOnce { level = high } } }
        onSet = ::setDial
        onTheme = ::setTheme
    }
    /** A section's page: its stage, what stands in its way, then its rows. */
    private val sectionPage = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(stage, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(6f) })
        addView(unavailable, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        addView(problem, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
        addView(banner.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        addView(rows, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
    }
    private val sectionLit: LitPage by lazy(LazyThreadSafetyMode.NONE) { LitPage(context, sectionPage, lights) }
    private val page = FrameLayout(context)
    private var layeredPage: View? = null

    /**
     * Lazily caches a settled, scrollable page within [MAX_SCROLL_LAYER_PX] in a hardware layer on first scroll touch
     * so scroll frames composite one texture instead of replaying every card/toggle/text draw op, without paying FBO
     * allocation on open or tab switches. Released on tab switch, PIN lock, open sheet, or after the close fade ends.
     */
    private fun syncSettledPageLayer() {
        val active = showingPage
        if (!isShowing || visibility != View.VISIBLE || alpha < 1f || locked || sheet.isOpen || active == null || !active.isLaidOut ||
            active.width !in 1..MAX_SCROLL_LAYER_PX || active.height !in 1..MAX_SCROLL_LAYER_PX ||
            active.height <= scroll.height
        ) {
            clearScrollPageLayer()
            return
        }
        if (layeredPage !== active) clearScrollPageLayer()
        if (active.layerType != View.LAYER_TYPE_HARDWARE) active.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        layeredPage = active
    }

    private fun clearScrollPageLayer() {
        layeredPage?.let { p -> if (p.layerType != View.LAYER_TYPE_NONE) p.setLayerType(View.LAYER_TYPE_NONE, null) }
        layeredPage = null
    }

    /** A page taller than the card fades at the edge it continues past, and shows its scroll bar (#63 D5). */
    private val scroll = FadeScrollView(context).apply {
        isVerticalScrollBarEnabled = true
        onTouchStart = ::syncSettledPageLayer
        onScrollIdle = ::clearScrollPageLayer
        isScrollbarFadingEnabled = false
        setFadingEdgeLength(px(36f))
        addView(page, LayoutParams(-1, -2))
    }
    private val sheet = Sheet()
    /** The sidebar and the page: all but the sheet and the keypad. */
    private val menu = LinearLayout(context)
    private val pad = PinPad(context)

    private fun pageButton(label: String) = g.plain(label).apply {
        minimumHeight = px(NAV_TARGET_DP)
        minimumWidth = px(NAV_TARGET_DP)
        setPadding(px(16f), px(14f), px(16f), px(14f))
    }
    private val backButton = pageButton("").apply {
        g.quiet(this, true, BAR_INSET_DP)
        setOnClickListener { toList() }
    }
    private val pageDone = pageButton("").apply { g.quiet(this, false, BAR_INSET_DP); setPadding(px(22f), px(14f), px(22f), px(14f)); setOnClickListener { hide() } }

    /** On a narrow screen, over a page: back to the list, and Done. */
    private val pageBar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12f), 0, px(12f), 0)
        addView(backButton)
        addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
        addView(pageDone)
        visibility = View.GONE
    }
    private val divider = View(context).apply { setBackgroundColor(BD) }
    /** The page side: [pageBar] over the page's scroll. */
    private val pageSide = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(pageBar, LinearLayout.LayoutParams(-1, -2))
        addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    /** The layout was last set for a narrow screen. */
    private var narrow: Boolean? = null
    /** On a narrow screen, the list is up rather than a page. */
    private var listUp = true
    /** The sidebar's width and the page's padding were last set for this screen size (w x h dp). */
    private var laidOutFor = -1 to -1

    /** Native items' views ([SettingsItem.Native], e.g. the radio's): made once, kept across show()s. */
    private val natives = LinkedHashMap<String, SettingsItem.NativeView>()
    private val nativeHost = object : SettingsItem.NativeHost {
        override val context: Context get() = this@KioskSettingsOverlay.context
        override fun addLayer(layer: View) { addView(layer, LayoutParams(-1, -1)) }
        override fun reveal(field: View) = this@KioskSettingsOverlay.reveal(field)
        override fun hideKeyboard() = this@KioskSettingsOverlay.hideKeyboard()
    }

    init {
        setBackgroundColor(Glass.BG)
        isClickable = true // nothing reaches the page underneath
        isFocusable = true
        isFocusableInTouchMode = true // takes focus from the page, so its keyboard closes
        // It holds the focus itself, and after a key press Android would lay its light focus color over all of it, and leave it there.
        Platform.noFocusHighlight(this)
        elevation = 24 * g.dp // above the setup screen (20 dp) and the voice overlay (16 dp)
        outlineProvider = null // full-screen opaque overlay needs Z-ordering without casting an off-screen 24 dp shadow
        addView(menu.apply {
            orientation = LinearLayout.HORIZONTAL
            addView(sidebar.apply { setPadding(px(12f), px(18f), px(12f), px(14f)) }, LinearLayout.LayoutParams(px(200f), -1))
            addView(listPage.apply { visibility = View.GONE }, LinearLayout.LayoutParams(0, -1, 1f))
            addView(divider, LinearLayout.LayoutParams(px(1f).coerceAtLeast(1), -1))
            addView(pageSide, LinearLayout.LayoutParams(0, -1, 1f))
        }, LayoutParams(-1, -1))
        addView(sheet.view, LayoutParams(-1, -1))
        addView(pad, LayoutParams(-1, -1))
        visibility = View.GONE
    }

    /**
     * Shows the menu for [m], after the PIN when one is set. Opened, it starts on the Overview (the first section
     * without one); shown again while open, it stays on its page, or at the keypad. Values are read again.
     */
    fun show(m: Model) {
        val opens = !isShowing
        unlocks = null
        if (opens) {
            running.clear()
            locked = lock?.isSet == true
            touchedAt = SystemClock.elapsedRealtime()
            lights.open = true
            setMemoryRegistered(true)
        }
        if (locked) askPin { closePad(); draw(reload?.invoke() ?: m, opens = true) } else draw(m, opens)
        appear()
    }

    /** True once the opaque menu has finished fading in and fully occludes everything stacked below it. */
    val isOpaqueCover: Boolean
        get() = isShowing && visibility == View.VISIBLE && alpha >= 1f

    private var showingPage: View? = null

    private fun appear() {
        if (!isShowing) {
            isShowing = true
            onShowingChanged?.invoke(true)
            animate().cancel()
            if (layerType != View.LAYER_TYPE_NONE) setLayerType(View.LAYER_TYPE_NONE, null)
            if (visibility != View.VISIBLE) alpha = 0f
            visibility = View.VISIBLE
            bringToFront()
            animate().alpha(1f).setDuration(220).withEndAction {
                if (isShowing) {
                    (parent as? View)?.invalidate()
                }
            }.start()
        }
        requestFocus()
    }

    /**
     * Asks for the PIN for something other than the menu ("Use another account", #4789): [then] runs once it's entered.
     * Closed as the menu's keypad is: Back, Cancel, the screen off, or left alone.
     */
    fun unlock(then: () -> Unit) {
        if (lock?.isSet != true) return then()
        unlocks = then
        locked = true
        touchedAt = SystemClock.elapsedRealtime()
        askPin { hide(); then() }
        appear()
    }

    /** What the keypad is up for, when that isn't the menu ([unlock]). */
    private var unlocks: (() -> Unit)? = null

    private fun askPin(then: () -> Unit) {
        val l = lock ?: return
        clearScrollPageLayer()
        menu.visibility = View.GONE
        pad.colors = themeLight()
        pad.ask(l, overview?.address?.invoke(), l.trustsHome(), opened = {
            locked = false
            then()
        }, canceled = ::hide)
    }

    private fun closePad() {
        pad.close()
        menu.visibility = View.VISIBLE
        requestFocus()
    }

    /** The keypad for a new PIN, over the page, which is drawn again after. */
    private fun choosePin(i: SettingsItem.SignIn) {
        menu.visibility = View.GONE
        pad.colors = themeLight()
        pad.choose(i) { closePad(); build() }
        requestFocus()
    }

    private fun draw(m: Model, opens: Boolean) {
        val done = settingsText("settings.nav.done")
        if (listDone.text != done) listDone.text = done
        if (pageDone.text != done) pageDone.text = done
        val back = settingsText("settings.nav.back")
        if (backButton.text != back) backButton.text = back
        backButton.contentDescription = settingsText("settings.nav.backLabel")
        model = m
        if (opens) {
            menu.visibility = View.VISIBLE
            overviewPage.reset()
            listUp = true
            if (overview != null) current = SettingsNav.OVERVIEW
        }
        // The Manage page stopped since the last opening: no Overview to draw.
        if (current == SettingsNav.OVERVIEW && overview == null) current = firstPage(m)
        if (current != SettingsNav.OVERVIEW && section(m, current) == null) current = firstPage(m)
        syncScreenShape(bindRail = false, forcePlace = opens)
        sheet.close()
        if (opens) built = null
        if (opens) opened()
        build()
    }

    private fun opened() { model?.let { section(it, current) }?.let { s -> runCatching { s.opened() } } }

    /**
     * The panel's language changed (dev.glassworks.i18n.Language): while open, the menu is made again from a new model
     * and drawn in it, on the page it was on. An open sheet (a picker, a question) closes, as on [show].
     */
    fun languageChanged() {
        if (!isShowing) return
        unlocks?.let { return unlock(it) }
        overviewPage.reset()
        reload?.invoke()?.let(::show)
    }

    /**
     * Back: closes the topmost layer only, an open sheet (a picker, an editor, a question), then a pane's
     * own dialog, then the menu (#63 round 2: Back on a picker closed the whole menu).
     */
    fun back() {
        when {
            locked -> hide()
            pad.isOpen -> if (!pad.busy) closePad()
            sheet.isOpen -> sheet.close()
            natives.values.any { it.back() } -> {}
            narrow == true && !listUp -> toList()
            else -> hide()
        }
    }

    /** The sidebar's list fits without scrolling (tests). */
    val railFits: Boolean get() = sidebar.fits

    private fun firstPage(m: Model): String? = if (overview != null) SettingsNav.OVERVIEW else m.sections.firstOrNull()?.id

    fun hide() {
        if (!isShowing) return
        isShowing = false
        scroll.resetScrollState()
        clearScrollPageLayer()
        onShowingChanged?.invoke(false)
        (parent as? View)?.invalidate()
        unlocks = null
        natives.values.forEach { it.reset() }
        sheet.close()
        pad.close()
        hideKeyboard()
        findFocus()?.clearFocus()
        if (isLaidOut && width > 0 && height > 0 && layerType != View.LAYER_TYPE_HARDWARE) {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        animate().alpha(0f).setDuration(200).withEndAction {
            if (!isShowing) {
                visibility = View.GONE
                darken()
            }
        }.start()
    }

    /** The screen went off: with a PIN the menu closes at once, without a fade that would show it as the panel wakes. */
    fun screenOff() {
        if (!isShowing || lock?.isSet != true) return
        hide()
        animate().cancel()
        alpha = 0f
        visibility = View.GONE
        darken()
    }

    /** The lamps' pictures go with the menu: a closed one takes no memory for them. */
    private fun darken() {
        clearScrollPageLayer()
        rows.removeAllViews()
        live.clear()
        if (layerType != View.LAYER_TYPE_NONE) setLayerType(View.LAYER_TYPE_NONE, null)
        setMemoryRegistered(false)
        overviewPage.release()
        listPage.release()
        sectionLit.release()
        lights.open = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lights.open = isShowing
        setMemoryRegistered(isShowing)
    }

    override fun onDetachedFromWindow() {
        clearScrollPageLayer()
        setMemoryRegistered(false)
        super.onDetachedFromWindow()
        lights.open = false
    }

    /** While the menu is open (MainActivity, every couple of seconds): native views, live rows and the rail read their state again. */
    fun refresh() {
        if (!isShowing) return
        if (lock?.isSet == true && SystemClock.elapsedRealtime() - touchedAt >= (if (locked) LOCKED_IDLE_MS else IDLE_MS)) return hide()
        if (locked) return
        // Avoid mid-fling rebuilds or relayouts while the user is scrolling Settings; the next tick catches up.
        if (scroll.isScrolling || sidebar.isScrolling || listPage.isScrolling) return
        if (!sheet.isOpen && !masterBusy) reload?.invoke()?.let { next ->
            model = next
            val s = section(next, current)
            // The page changed under the person (a base mounted, the pane turned off from Home Assistant,
            // the device started): draw it again from the new model. Otherwise only its values move.
            if (current != SettingsNav.OVERVIEW && (s == null || shape(s) != builtShape)) {
                if (s == null) current = firstPage(next)
                // With the same rows (a theme picked: they're drawn in its colors), the one with the keyboard's focus keeps it.
                val focus = if (s != null && shape(s).drop(LOOKS) == builtShape.drop(LOOKS)) focusables().indexOf(rows.findFocus()) else -1
                build()
                if (focus >= 0) focusables().getOrNull(focus)?.requestFocus()
                return
            }
        }
        // Only the page on screen: the others' views wait until they are shown again.
        natives.values.forEach { if (it.view.parent != null) it.refresh() }
        // A row can draw the page again (the theme picker, when its colors changed): the rest of the old page's rows stop.
        val page = pages
        for (l in live.toList()) { l(); if (pages != page) break }
        if (current == SettingsNav.OVERVIEW || narrow == true && listUp) bindOverview()
        bindRail()
        if (current != SettingsNav.OVERVIEW) { bindLamp(); banner.bind(here = false) }
        bindMaster()
    }

    private fun focusables(): List<View> = rows.getFocusables(View.FOCUS_FORWARD)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touchedAt = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        touchedAt = SystemClock.elapsedRealtime()
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        (pad.isOpen && pad.key(keyCode, held = event.repeatCount > 0)) || super.onKeyDown(keyCode, event)

    /** The shape the open page was drawn from ([shape]). */
    private var builtShape: List<Any?> = emptyList()

    /** What a page is made of: what it reads ([SettingsSection.source]), its master's value, whether it can run, and its items' kinds and names. */
    private fun shape(s: SettingsSection): List<Any?> {
        fun of(items: List<SettingsItem>): List<Any?> = items.flatMap { i ->
            when (i) {
                is SettingsItem.Group -> listOf("group ${i.title}") + of(i.items)
                is SettingsItem.Native -> listOf("native ${i.key}")
                // A switch's line can say why it is refused (the camera's stream): a new line draws the page again.
                is SettingsItem.Switch -> listOf("Switch ${i.title} ${i.detail}")
                // The wake word threshold's says which word it is for.
                is SettingsItem.Slider -> listOf("slider ${i.title} ${i.detail}")
                else -> listOf("${i::class.simpleName} ${titleOf(i).orEmpty()}")
            }
        }
        // Switches and sliders are drawn in the theme's colors. The items come after [LOOKS] others.
        return listOf(s.source, s.master?.value(), s.unavailable() != null, themeLight()) + of(s.items)
    }

    /** The page's read-only rows ([SettingsItem.States]) that read their values again on [refresh]. */
    private val live = ArrayList<() -> Unit>()

    /** How many times a page was drawn: [refresh] stops reading the old page's rows once one draws it again. */
    private var pages = 0

    /** Previews (the mock-ups): a section's page, an open editor or picker, a native view, the restart banner. */
    fun previewSection(id: String) { current = id; listUp = false; place(); build() }
    fun previewEdit(title: String, typed: String? = null) {
        when (val i = model?.sections?.flatMap { flat(it.items) }?.firstOrNull { titleOf(it) == title } ?: return) {
            is SettingsItem.Text -> { sheet.text(i) {}; typed?.let { sheet.field.setText(it) } }
            is SettingsItem.Duration -> sheet.duration(i) {}
            is SettingsItem.TimeRange -> sheet.range(i) {}
            is SettingsItem.Choice -> sheet.choice(i) {}
            is SettingsItem.SignIn -> if (i.digits != null) choosePin(i) else sheet.signIn(i) {}
            is SettingsItem.Wifi -> { sheet.wifi(i) {}; typed?.let { sheet.field.setText(it) } }
            else -> {}
        }
    }
    fun previewConfirm(id: String) {
        val s = model?.sections?.firstOrNull { it.id == id } ?: return
        val m = s.master ?: return
        m.confirm(!m.value())?.let { sheet.confirm(it) {} }
    }
    fun previewRestart() { previewsRestart = true; banner.bind() }
    /** The PIN's keypad while it's up, or null. */
    fun previewPad(): View? = pad.takeIf { it.isOpen }
    /** The open sheet's card, or null: where it sits on the screen (#2825). */
    fun previewSheet(): View? = sheet.openCard

    /** Tests: the keyboard covers [px] of the screen. */
    fun previewKeyboard(px: Int) = sheet.keyboard(px)
    /** The QR sheet of the open page's first blueprint that leads to a phone. */
    fun previewBlueprintQr() {
        val s = model?.let { section(it, current) } ?: return
        val card = flat(s.items).filterIsInstance<SettingsItem.Blueprints>().firstOrNull()?.card(BlueprintSurface.PANEL) ?: return
        card.rows.firstNotNullOfOrNull { (bp, a) -> (a as? BlueprintAction.Phone)?.let { bp to it } }?.let { (bp, a) -> sheet.qr(bp.name, a.url) }
    }
    fun previewNative(key: String): SettingsItem.NativeView? = natives[key]

    /** The native views kept now, by key (tests). */
    val keptNatives: Set<String> get() = natives.keys.toSet()
    fun previewScrollTo(v: View, alignBottom: Boolean = false) {
        val r = Rect()
        v.getDrawingRect(r)
        scroll.offsetDescendantRectToMyCoords(v, r)
        val y = if (alignBottom) r.bottom + px(16f) - scroll.height else r.top - px(16f)
        scroll.scrollTo(0, y.coerceAtLeast(0))
    }

    // ------------------------------------------------------------------ building

    private fun select(id: String) {
        val opens = narrow == true && listUp
        listUp = false
        if (opens) place()
        if (current == id) { if (opens) scroll.scrollTo(0, 0); return }
        scroll.resetScrollState()
        clearScrollPageLayer()
        sheet.close(); hideKeyboard(); current = id
        // What the page before changed can show on this one (a screensaver's page says whether it's in use).
        if (!masterBusy) reload?.invoke()?.let { if (id == SettingsNav.OVERVIEW || section(it, id) != null) model = it }
        opened()
        build()
    }

    /** A narrow screen's page goes back to the list. */
    private fun toList() {
        sheet.close(); hideKeyboard()
        listUp = true
        place()
    }

    /** The page is on screen: always beside the sidebar, and on a narrow screen while the list isn't up. */
    val pageShown: Boolean get() = narrow != true || !listUp

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        syncScreenShape(bindRail = true, forcePlace = false)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Resolves wide/narrow chrome and page geometry before [build] (and again if configuration changes in [onMeasure]). */
    private fun syncScreenShape(bindRail: Boolean, forcePlace: Boolean) {
        // The screen's own size, not the room left beside the keyboard: typing a value doesn't change the layout.
        val c = resources.configuration
        val n = c.screenWidthDp < NARROW_DP
        if (n != narrow) {
            narrow = n
            listDone.minimumHeight = if (n) px(NAV_TARGET_DP) else 0
            listDone.minimumWidth = if (n) px(NAV_TARGET_DP) else 0
            listDone.setPadding(px(if (n) 22f else 0f), px(12f), px(if (n) 22f else 0f), px(12f))
            (listDone.parent as? ViewGroup)?.removeView(listDone)
            (if (n) listPage.done else sidebar.foot).addView(listDone, FrameLayout.LayoutParams(if (n) -2 else -1, -2))
            quietDone()
            place(bindRail)
        } else if (forcePlace) {
            place(bindRail)
        }
        val size = c.screenWidthDp to c.screenHeightDp
        if (size != laidOutFor) {
            laidOutFor = size
            banner.stackButton(c.screenWidthDp < 420)
            // Wide screens get a wider sidebar: about a fifth of the width.
            val side = (c.screenWidthDp * 0.22f).coerceIn(200f, 300f)
            if (!n) (sidebar.layoutParams as LinearLayout.LayoutParams).width = px(side)
            val tall = c.screenHeightDp >= 600
            val (h, top) = when { n -> NARROW_PADDING_DP to 8f; tall -> 36f to 28f; else -> 28f to 20f }
            sectionPage.setPadding(px(h), px(top), px(h), px(20f))
            stage.side = h
            stage.shape = PageStage.Shape.of(c.screenHeightDp.toFloat(), top, narrow = n)
            sectionLit.size = lampLight()
            overviewPage.shape = OverviewPage.Shape.of(if (n) c.screenWidthDp.toFloat() else c.screenWidthDp - side - 1, c.screenHeightDp.toFloat(), narrow = n)
        }
    }

    /** Sidebar and page side by side, or on a narrow screen the list or the page across the whole width. */
    private fun place(bind: Boolean = true) {
        val n = narrow ?: return
        var changed = false
        fun vis(v: View, show: Boolean) {
            val want = if (show) View.VISIBLE else View.GONE
            if (v.visibility != want) {
                v.visibility = want
                changed = true
            }
        }
        vis(sidebar, !n)
        vis(listPage, n && listUp)
        vis(divider, !n)
        vis(pageSide, !n || !listUp)
        vis(pageBar, n)
        if (!n && changed) laidOutFor = -1 to -1
        // The one that isn't shown keeps no names.
        if (n) sidebar.clear() else if (changed) listPage.clear()
        if (bind) bindRail()
        if (changed) requestLayout()
    }

    /** The page [build] drew last. */
    private var built: String? = null

    /** Another page starts at its top; the same one drawn again stays where the person had scrolled it. */
    private fun toTop() { if (built != current) scroll.scrollTo(0, 0); built = current }

    private fun build() {
        val m = model ?: return
        if (current == SettingsNav.OVERVIEW) {
            showPage(overviewPage)
            builtShape = emptyList()
            masterSlot.removeAllViews(); masterToggle = null
            rows.removeAllViews()
            live.clear()
            natives.values.forEach { n -> (n.view.parent as? ViewGroup)?.removeView(n.view); n.reset() }
            bindOverview()
            bindRail()
            toTop()
            return
        }
        bindRail()
        val s = section(m, current) ?: return
        showPage(sectionLit)
        builtShape = shape(s)
        title.text = s.heading
        val why = s.unavailable()
        unavailable.text = why?.let { settingsText("settings.menu.unavailable", "it" to it) }
        unavailable.visibility = if (why != null) View.VISIBLE else View.GONE
        problem.visibility = View.GONE
        bindMaster()
        // Another page's lamp doesn't fade over from the last one's.
        if (lampIs != s.id) sectionLit.atOnce { bindLamp() } else bindLamp()
        lampIs = s.id
        banner.bind()
        natives.values.forEach { n -> (n.view.parent as? android.view.ViewGroup)?.removeView(n.view); n.reset() }
        // A key no section has now (a pane from before a device restart, another base) is let go of.
        val keys = m.sections.flatMap { nativeKeys(it.items) }.toSet()
        natives.keys.retainAll(keys)
        rows.removeAllViews()
        live.clear()
        pages++
        layOut(s.items)
        fromManage(s.id)
        toTop()
    }

    /** The page [id] of [m]: a section, or the Log, which has the Manage page's lines and no settings. */
    private fun section(m: Model, id: String?): SettingsSection? = m.sections.firstOrNull { it.id == id } ?: logPage()?.takeIf { it.id == id }

    private fun logPage(): SettingsSection? =
        if (overview?.log == null) null else SettingsSection(LOG_PAGE, settingsText("settings.log.title"), emptyList())

    /** What the Manage page brings to the section [id]: its log, then what only it can do, grayed out. */
    private fun fromManage(id: String) {
        val o = overview ?: return
        val log = o.log
        if (id == LOG_PAGE && log != null) {
            val card = LogCard(context, log, logReader, { scroll.scrollY == 0 }, o.only().filter { it.section == id }) { row ->
                o.address()?.let { sheet.manage(row, it) } ?: showProblem(settingsText("settings.manage.offline"))
            }
            addBlock(card)
            live += { card.refresh() }
            return
        }
        if (o.only().none { it.section == id }) return
        val card = onlyCard()
        fun bind() = bindOnly(card, id)
        bind()
        addBlock(card)
        live += ::bind
    }

    private fun onlyCard() = ManageOnlyCard(context) { row, address -> sheet.manage(row, address) }

    private fun bindOnly(card: ManageOnlyCard, id: String) {
        val o = overview ?: return
        card.bind(o.only().filter { it.section == id }, o.address())
    }

    private fun showPage(v: View) {
        if (showingPage === v && v.parent === page && v.visibility == View.VISIBLE) return
        clearScrollPageLayer()
        if (v.parent !== page) page.addView(v, LayoutParams(-1, -2))
        for (i in 0 until page.childCount) {
            val child = page.getChildAt(i)
            val want = if (child === v) View.VISIBLE else View.GONE
            if (child.visibility != want) child.visibility = want
        }
        showingPage = v
        quietDone()
    }

    // ------------------------------------------------------------------ the page's lamp

    /** The page the lamp was last set for. */
    private var lampIs: String? = null

    /** The picked theme's lights. */
    private fun themeLight(): LampLight = (theme?.let { runCatching(it).getOrNull() } ?: lastStatus?.theme)?.let(LampLight::of) ?: LampLight.GLASSWORKS

    private var litCache: Pair<LampLight, Glass>? = null

    /** What a switch or a slider is drawn with: lit in the theme's colors. */
    private fun lit(): Glass {
        val light = themeLight()
        return litCache?.takeIf { it.first == light }?.second ?: Glass(context, SETTINGS_COLORS.lit(light)).also { litCache = light to it }
    }

    /** The lamp's light in proportion to the stage; under a number it keeps low, so what's written stays clear. */
    private fun lampLight(): LitPage.Light {
        val s = stage.shape
        val more = s.height - 246f
        // Something to read stands over it: a number, a word, a narrow page's theme.
        val dial = model?.let { section(it, current) }?.items is LampRows
        return when {
            s.narrow -> if (dial) LitPage.Light(170f, 500f, 128f, 30f) else LitPage.Light(170f, 640f, 205f, 30f)
            dial -> LitPage.Light(210f, 900f, 218f + more * 0.8f, 42f)
            else -> LitPage.Light(210f, 1080f, 330f + more * 0.5f, 42f + more.coerceAtLeast(0f) * 0.09f)
        }
    }

    /**
     * The open page's lamp (#4449): high while its pane runs, low while something is wrong with it, out while it's off or can't run;
     * under a number, as high as that. A page about neither has none.
     */
    private fun bindLamp() {
        val m = model ?: return
        val s = section(m, current) ?: return
        sectionLit.colors = themeLight()
        val over = (s.items as? LampRows)?.over
        if (over is LampDial) {
            stage.dial(over)
            sectionLit.lit = over.lit()
            sectionLit.level = stage.level(stage.value)
        } else if (over is LampSays) {
            val said = over.now()
            stage.say(said)
            sectionLit.lit = said.lit
            sectionLit.level = said.level
        } else if (over is LampThemes) {
            val shown = over.now()
            stage.themes(shown)
            // Its lamp stands somewhere else now, without crossing the page to get there.
            sectionLit.atOnce { colors = shown.picked?.light ?: themeLight(); lit = true; level = 1f }
        } else if (s.id in m.panes) {
            val kind = paneRow(s.id, s).state.kind
            // On, but stopped by something that can be put right ([PanelHealth.stopped]).
            val stopped = kind == PaneState.Kind.CANT_RUN && s.master?.value() == true && s.unavailable() == null
            val on = stopped || kind != PaneState.Kind.OFF && kind != PaneState.Kind.CANT_RUN
            stage.icon(PaneIcon.of(s.id), on)
            sectionLit.lit = on
            sectionLit.level = if (stopped || kind == PaneState.Kind.PROBLEM) PanelHealth.SUNK else 1f
        } else stage.clear()
        sectionLit.stage = stage.takeIf { it.lit }
        sectionLit.size = lampLight()
    }

    /** The number over the lamp, set to [v]: refused, it goes back and says why. */
    private fun setDial(v: Float) {
        val i = (over() as? LampDial)?.slider ?: return
        // Also when the room has just made it the same: setting it takes it over.
        save({ done -> i.save(v, done) }) { why ->
            if (why != null) showProblem(why) else problem.visibility = View.GONE
            refresh()
        }
    }

    /** What stands over the open page's lamp, other than a pane's icon. */
    private fun over(): OverLamp? = (model?.let { section(it, current) }?.items as? LampRows)?.over

    /** The theme [id] picked, over the lamps or between light and dark. What's drawn in its colors is drawn again. */
    private fun setTheme(id: String) {
        val i = (over() as? LampThemes)?.choice ?: return
        save({ done -> i.save(id, done) }) { why ->
            if (why != null) showProblem(why) else problem.visibility = View.GONE
            refresh()
        }
    }

    /** One white button a page (#4449): Done, unless a sheet is open or something needs a look and the page has the way to it. */
    private fun quietDone() {
        val onOverview = showingPage === overviewPage
        val quiet = sheet.isOpen || onOverview && overviewPage.hasPrimary
        g.quiet(pageDone, quiet, BAR_INSET_DP)
        // The sidebar stands beside the page, the narrow list by itself.
        g.quiet(listDone, if (narrow == true) sheet.isOpen || listPage.hasPrimary else quiet, if (narrow == true) BAR_INSET_DP else 0f)
        // The Overview's first cards stay readable to the screen's edge.
        scroll.setFadingEdgeLength(px(if (onOverview) 14f else 36f))
    }

    /** The sidebar, from the same [settingsNav] as the Manage page's: each pane's state from its section ([paneRow]). */
    private fun bindRail() {
        val m = model ?: return
        val panes = m.sections.filter { it.id in m.panes }.map { paneRow(it.id, it) }
        val nav = settingsNav(m.sections, panes, listOfNotNull(logPage()).associate { it.id to it.title })
        if (narrow == true) { listPage.bind(nav, lastStatus.takeIf { overview != null }); quietDone() } else sidebar.bind(nav, current, overview != null, m.frame)
    }

    private fun bindOverview() {
        val o = overview ?: return
        bindOnly(overviewOnly, SettingsNav.OVERVIEW)
        val result = model?.let { m -> o.statusFor?.let { f -> runCatching { f(m) } } } ?: runCatching { o.status() }
        result.onSuccess {
            lastStatus = it
            overviewPage.bind(it, o.actions)
            quietDone()
        }
    }

    /** A pane's switch on the Overview: asks first when the pane says so, as its own page does. */
    private fun switchPane(id: String, on: Boolean, t: Glass.Toggle) {
        val m = model?.let { section(it, id) }?.master
        if (m == null || masterBusy) { t.checked = !on; return }
        fun apply() {
            masterBusy = true
            save({ done -> m.save(on, done) }) { why ->
                masterBusy = false
                if (why != null) { t.checked = !on; overviewPage.say(why); return@save }
                // Its page has the banner that offers the restart.
                if (m.restartsApp) waits("$id/on", "${!on}", "$on")
                reload?.invoke()?.let { model = it }
                // It leaves something to choose on its page (the radio's role): there, as on Manage.
                val next = m.restartsApp || model?.let { now -> section(now, id) }?.master?.see != null
                // Not once the person has closed the menu or gone to another page meanwhile.
                if (next && isShowing && !locked && current == SettingsNav.OVERVIEW) return@save select(id)
                bindOverview()
                bindRail()
            }
        }
        val ask = m.confirm(on)
        if (ask == null) return apply()
        t.checked = !on // not until it's answered
        sheet.confirm(ask) { t.checked = on; apply() }
    }

    private var masterToggle: Glass.Toggle? = null
    private var masterLight: LampLight? = null
    private var masterBusy = false

    /** The pane's on/off at top right. Asks first when the pane says so; locked while it applies. */
    private fun bindMaster() {
        val s = model?.let { section(it, current) }
        val m = s?.master
        if (m == null || s.unavailable() != null) { masterSlot.removeAllViews(); masterToggle = null; return }
        val light = themeLight()
        val t = masterToggle?.takeIf { it.tag === m && masterLight == light } ?: lit().toggle(m.value(), s.title) { on -> masterChanged(m, on) }.also {
            it.tag = m
            it.reach(stage)
            masterSlot.removeAllViews()
            masterSlot.addView(it)
            masterToggle = it
            masterLight = light
        }
        t.contentDescription = s.title // a kept switch follows the language
        if (!masterBusy) t.checked = m.value()
    }

    private fun masterChanged(m: SettingsItem.Switch, on: Boolean) {
        val t = masterToggle ?: return
        if (masterBusy) { t.checked = !on; return }
        val ask = m.confirm(on)
        if (ask == null) { applyMaster(m, on); return }
        t.checked = !on // not until it's answered
        sheet.confirm(ask) { t.checked = on; applyMaster(m, on) }
    }

    private fun applyMaster(m: SettingsItem.Switch, on: Boolean) {
        masterBusy = true
        save({ done -> m.save(on, done) }) { why ->
            masterBusy = false
            if (why != null) { masterToggle?.checked = !on; showProblem(why) }
            else {
                problem.visibility = View.GONE
                if (m.restartsApp) waits("$current/on", "${!on}", "$on")
                reload?.invoke()?.let { model = it }
                build()
            }
        }
    }

    private fun nativeKeys(items: List<SettingsItem>): List<String> = items.flatMap { i ->
        when (i) {
            is SettingsItem.Native -> listOf(i.key)
            is SettingsItem.Group -> nativeKeys(i.items)
            else -> emptyList()
        }
    }

    /** The open page's item called [title] in the model as it is now. */
    private fun now(key: String): SettingsItem? {
        fun find(items: List<SettingsItem>, prefix: String): SettingsItem? = items.firstNotNullOfOrNull { i ->
            if (i is SettingsItem.Group) find(i.items, prefix + i.title + "/") else i.takeIf { prefix + SettingsChange.titleOf(it) == key }
        }
        return model?.let { section(it, current) }?.let { find(it.items, "") }
    }

    private fun flat(items: List<SettingsItem>): List<SettingsItem> =
        items.flatMap { if (it is SettingsItem.Group) flat(it.items) else listOf(it) }

    private fun titleOf(i: SettingsItem): String? = when (i) {
        is SettingsItem.Text -> i.title
        is SettingsItem.Switch -> i.title
        is SettingsItem.Slider -> i.title
        is SettingsItem.Duration -> i.title
        is SettingsItem.TimeRange -> i.title
        is SettingsItem.Link -> i.title
        is SettingsItem.Choice -> i.title
        is SettingsItem.SignIn -> i.title
        is SettingsItem.Wifi -> i.title
        // A changed action (Connect for Disconnect) draws the page again, with its own run (CodeRabbit on #331).
        is SettingsItem.Action -> i.title
        else -> null
    }

    /**
     * [items] under the page's lamp (#4449): its rows two by two where there's room ([Columns]), then its groups, two by two as well,
     * each under its name, "In Home Assistant" as one of them. A status line, tiles and a pane's own view take the whole width.
     */
    private fun layOut(items: List<SettingsItem>) {
        if (items is ShardCatalogRows) {
            items.urgent?.let { addBlock(between(it)) }
            addBlock(g.text(15f, MU).apply { text = items.intro.text() })
            addBlock(shardGrid(g, items.cards, live) { action, prefix ->
                actionButton(action, prefix + action.title) { now(prefix + action.title) as? SettingsItem.Action ?: action }
            })
            layOut(items.remaining)
            return
        }
        // The number over the lamp isn't a row under it too.
        val over = (items as? LampRows)?.over
        val dial = (over as? LampDial)?.slider
        var loose: Columns? = null
        var groups: Columns? = null
        for (i in items) if (i !== dial) when (i) {
            is SettingsItem.Status, is SettingsItem.Tiles, is SettingsItem.Native -> { addBlock(between(i)); loose = null; groups = null }
            is SettingsItem.States, is SettingsItem.Blueprints, is SettingsItem.Group -> if (over is LampThemes && i is SettingsItem.Group && over.choice in i.items) {
                // The themes' lamps are this group's name: what's left of it leads the page's rows.
                groups = null
                val c = Columns(context, lines = true).also { loose = it }
                rows.addView(c, LinearLayout.LayoutParams(-1, -2)) // close under the themes' names
                i.items.forEach { addRow(c, it, i.title + "/") }
            } else {
                loose = null
                (groups ?: Columns(context, lines = false).also { addBlock(it); groups = it }).add(group(i), wide = wide(i))
            }
            else -> {
                groups = null
                addRow(loose ?: Columns(context, lines = true).also { addBlock(it); loose = it }, i, "")
            }
        }
    }

    private fun group(i: SettingsItem): View = when (i) {
        is SettingsItem.States -> states(i)
        is SettingsItem.Blueprints -> blueprints(i)
        is SettingsItem.Group -> titled(i.title).apply {
            addView(Columns(context, lines = true).also { c -> i.items.forEach { addRow(c, it, i.title + "/") } }, LinearLayout.LayoutParams(-1, -2))
        }
        else -> error("not a group")
    }

    /** What half a page is too narrow for. */
    private fun wide(i: SettingsItem): Boolean = when (i) {
        is SettingsItem.Status, is SettingsItem.Tiles, is SettingsItem.Native, is SettingsItem.Blueprints -> true
        is SettingsItem.Choice -> isSegment(i)
        is SettingsItem.Group -> i.items.any(::wide)
        else -> false
    }

    private fun addBlock(v: View) = rows.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(OverviewPage.GAP) })

    private fun between(i: SettingsItem): View = when (i) {
        is SettingsItem.Status -> status(i)
        is SettingsItem.Tiles -> tiles(i)
        else -> item(i)
    }

    /** A group under its name; what's in it is added after. */
    private fun titled(title: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(groupName(title), LinearLayout.LayoutParams(-1, -2))
    }

    private fun groupName(name: String) = g.label(name).apply { textSize = 12f; letterSpacing = 0.14f; setPadding(0, px(18f), 0, px(6f)) }

    /**
     * [i] at the end of [c]. [prefix]: the groups it sits in, `/`-joined, so a row finds itself again by the pane API's key
     * ([SettingsChange.changeable]).
     */
    private fun addRow(c: Columns, i: SettingsItem, prefix: String) {
        if (i is SettingsItem.Group) {
            c.add(groupName(i.title), wide = true, plain = true)
            i.items.forEach { addRow(c, it, prefix + i.title + "/") }
            return
        }
        // An address has no spaces to break at.
        val address = i is SettingsItem.Text && i.kind == SettingsItem.TextKind.ADDRESS
        c.add(when (i) {
            // In a group as at the top: each to its own builder.
            is SettingsItem.States, is SettingsItem.Blueprints -> group(i)
            is SettingsItem.Status, is SettingsItem.Tiles -> between(i)
            else -> item(i, prefix)
        }, wide = address || i is SettingsItem.Note || i is SettingsItem.States || wide(i), plain = i is SettingsItem.Note || i is SettingsItem.States || i is SettingsItem.Blueprints)
    }

    private fun item(i: SettingsItem, prefix: String = ""): View = when (i) {
        is SettingsItem.Text -> {
            val edit: () -> Unit = { if (i.enabled()) sheet.text(i) { build() } }
            val r = row(i.title, shownOf(i), chevron = i.enabled(), dim = !i.enabled(), onClick = edit)
            if (i.kind == SettingsItem.TextKind.COLOR) colourDot(r) { shownOf(i) }
            follow(r) { shownOf(i) }
        }
        is SettingsItem.Switch -> toggleRow(i)
        is SettingsItem.Slider -> if (i.typed) item(SettingsChange.typed(i), prefix) else sliderRow(i)
        is SettingsItem.Duration -> follow(row(i.title, i.shown(i.value()), chevron = true, dim = false) { sheet.duration(i) { build() } }) { i.shown(i.value()) }
        is SettingsItem.TimeRange -> follow(row(i.title, i.shown(i.value()), chevron = true, dim = false) { sheet.range(i) { build() } }) { i.shown(i.value()) }
        // A link's line comes with the model, made again on each refresh: follow it (the Device page's radio mode).
        is SettingsItem.Link -> follow(row(i.title, i.detail, chevron = true, dim = i.detail.isEmpty() && i.section == null) { i.section?.let(::select) ?: i.open(context) }) {
            (now(prefix + i.title) as? SettingsItem.Link)?.detail ?: i.detail
        }
        is SettingsItem.Note -> g.text(14.5f, MU).apply { text = i.text(); setLineSpacing(0f, 1.25f); setPadding(0, px(14f), 0, px(14f)) }
            .also { v -> live += { val n = i.text(); if (v.text.toString() != n) v.text = n } }
        is SettingsItem.Info -> infoRow(i)
        is SettingsItem.Choice -> if (i === (over() as? LampThemes)?.choice) variants() else if (isSegment(i)) segment(i) else follow(row(i.title, choiceName(i), chevron = true, dim = false) { sheet.choice(i) { build() } }) { choiceName(i) }
        is SettingsItem.SignIn -> follow(row(i.title, i.shown(i.isSet()), chevron = true, dim = false) { if (i.digits != null) choosePin(i) else sheet.signIn(i) { build() } }) { i.shown(i.isSet()) }
        is SettingsItem.Action -> actionRow(i, prefix)
        is SettingsItem.Wifi -> wifiRow(i)
        is SettingsItem.Group, is SettingsItem.States, is SettingsItem.Status, is SettingsItem.Tiles, is SettingsItem.Blueprints -> error("laid out by layOut")
        is SettingsItem.Native -> natives.getOrPut(i.key) { i.create(nativeHost) }.also { it.refresh() }.view
    }

    /** The row's value follows a change made elsewhere: Home Assistant (the wake word select) or the Manage page (#242). */
    /** A color row's value with the color itself before it, following it as [follow] follows the text. */
    private fun colourDot(r: LinearLayout, now: () -> String) {
        val value = r.findViewWithTag<TextView>(VALUE) ?: return
        var shown: Int? = null
        fun bind() {
            val c = Themes.colour(now())
            if (c == shown && value.compoundDrawablesRelative[0] != null) return
            shown = c
            val dot = c?.let { GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(it); setStroke(px(1f), BD); setBounds(0, 0, px(14f), px(14f)) } }
            value.setCompoundDrawablesRelative(dot, null, null, null)
            value.compoundDrawablePadding = px(8f)
        }
        bind()
        live += { bind() }
    }

    private fun follow(r: LinearLayout, now: () -> String): LinearLayout = r.also {
        (r.findViewWithTag<TextView>(VALUE))?.let { value ->
            live += { val n = now(); if (value.text != n) { value.text = n; value.visibility = if (n.isEmpty()) View.GONE else View.VISIBLE } }
        }
    }

    /** A name and a status line under it, read again on [refresh] (#212: what plays now). */
    private fun infoRow(i: SettingsItem.Info): View {
        val name = g.text(16.5f, TX)
        val value = g.text(15f, MU).apply { setLineSpacing(0f, 1.15f) }
        fun bind() {
            name.text = i.title()
            val v = i.detail()
            if (value.text != v) value.text = v
            value.setTextColor(if (i.fixable()) AMBER else MU)
            value.visibility = if (v.isEmpty()) View.GONE else View.VISIBLE
        }
        bind()
        live += ::bind
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            minimumHeight = px(ROW_DP)
            setPadding(0, px(10f), 0, px(10f))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(name)
                addView(value, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
        }
    }

    private fun choiceName(i: SettingsItem.Choice): String = SettingsChange.shown(i)

    /** The picked theme's light or dark variant; its themes are the lamps over the page. Hidden while Home Assistant is picked. */
    private fun variants(): View {
        fun shown() = (over() as? LampThemes)?.now()
        val pill = Segment(context, g, listOf(LIGHT to settingsText("settings.appearance.variantLight"), DARK to settingsText("settings.appearance.variantDark"))) { v ->
            shown()?.let { s -> s.picked?.let { t -> setTheme(if (v == DARK) t.darkId else t.lightId) } }
        }
        val row = WordsBeside(context, texts(settingsText("settings.appearance.variant"), "", TX), pill, px(16f), px(ROW_DP))
        fun bind() {
            shown()?.let {
                val v = if (it.auto) View.GONE else View.VISIBLE
                if (row.visibility != v) row.visibility = v
                pill.picked = if (it.dark) DARK else LIGHT
                pill.fixed = it.fixed
            }
        }
        bind()
        live += { bind() }
        return row
    }

    /** Two or three options with a line about each: all on the row, or under its words where they're long ([WordsBeside]). */
    private fun isSegment(i: SettingsItem.Choice) = i.cards != null && i.swatch == null && runCatching { i.options() }.getOrNull()?.size in 2..3

    /** Such a choice, with the picked one's line under its name. */
    private fun segment(i: SettingsItem.Choice): View {
        fun line() = i.cards?.invoke(i.value()).orEmpty()
        val words = texts(i.title, line(), TX)
        lateinit var pill: Segment
        fun bind() {
            pill.picked = i.value()
            words.findViewWithTag<TextView>(VALUE).let { v -> line().let { if (v.text.toString() != it) v.text = it } }
        }
        fun apply(id: String) = save({ done -> i.save(id, done) }) { why ->
            if (why != null) showProblem(why) else problem.visibility = View.GONE
            bind()
            // A pick can bring rows with it, or take some away.
            refresh()
        }
        pill = Segment(context, g, i.options()) { id ->
            val ask = i.confirm(id)
            if (ask == null) apply(id) else { bind(); sheet.confirm(ask) { apply(id) } }
        }
        bind()
        live += { if (!sheet.isOpen) bind() }
        return WordsBeside(context, words, pill, px(16f), px(ROW_DP))
    }

    /**
     * "In Home Assistant" (#212): its label, then a name on the left and its value on the right.
     * On narrow panels both may wrap instead of truncating a connected client or an error.
     * Rows off by default in Home Assistant are dimmed, with a line that says why. Without Home
     * Assistant, a line says so instead (#261). Read again on [refresh].
     */
    private fun states(i: SettingsItem.States): View {
        val box = titled(i.title)
        var drawn: List<Any?>? = null
        val values = ArrayList<TextView>()
        fun bind() {
            val now = i.shown()
            val list = now.rows
            val shape = listOf(now.note, now.dimmed) + list.map { Triple(it.name, it.badges, it.offByDefault) }
            if (shape == drawn) {
                list.forEachIndexed { n, r -> if (values[n].text != r.value) values[n].text = r.value }
                return
            }
            drawn = shape
            values.clear()
            while (box.childCount > 1) box.removeViewAt(1)
            now.note?.let { box.addView(g.text(14.5f, MU).apply { text = it; setLineSpacing(0f, 1.25f); setPadding(0, 0, 0, if (list.isEmpty()) 0 else px(10f)) }, LinearLayout.LayoutParams(-1, -2)) }
            list.forEach { r ->
                val dim = r.offByDefault || now.dimmed
                if (box.childCount > 1) box.addView(View(context).apply { setBackgroundColor(BD) }, LinearLayout.LayoutParams(-1, px(1f).coerceAtLeast(1)))
                val name = g.text(16f, if (dim) MU else TX).apply { text = r.name }
                val left: View = if (r.badges.isEmpty()) name else Wrap(context, px(8f), px(4f)).apply {
                    addView(name)
                    for (label in r.badges) {
                        addView(g.text(Tokens.Chip.TEXT.toFloat(), MU).apply {
                            text = label
                            setSingleLine()
                            gravity = Gravity.CENTER
                            background = g.surface(999f, g.colors.s1, g.colors.bd)
                            setPadding(
                                px(Tokens.Chip.PAD_END.toFloat()),
                                px(Tokens.Chip.PAD_V.toFloat()),
                                px(Tokens.Chip.PAD_END.toFloat()),
                                px(Tokens.Chip.PAD_V.toFloat()),
                            )
                        })
                    }
                }
                val value = g.text(15f, if (dim) g.colors.fa else MU).apply { text = r.value; gravity = Gravity.END }
                values += value
                box.addView(object : LinearLayout(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val width = MeasureSpec.getSize(widthMeasureSpec)
                        val lines = if (width < px(ROW_WRAP_DP)) Int.MAX_VALUE else 1
                        if (name.maxLines != lines) for (label in listOf(name, value)) {
                            label.maxLines = lines
                            label.ellipsize = if (lines == 1) TextUtils.TruncateAt.END else null
                        }
                        val limit = minOf(valueMax, (width - px(16f)).coerceAtLeast(0) / 2)
                        if (value.maxWidth != limit) value.maxWidth = limit
                        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                    }
                }.apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = px(ROW_DP)
                    setPadding(0, px(8f), 0, px(8f))
                    addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
                    addView(value)
                }, LinearLayout.LayoutParams(-1, -2))
            }
            // Every row dimmed for the link: the off-by-default line would explain the wrong thing.
            if (!now.dimmed && list.any { it.offByDefault }) box.addView(g.text(13.5f, g.colors.fa).apply { text = OFF_BY_DEFAULT; setLineSpacing(0f, 1.2f) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
        }
        bind()
        live += ::bind
        return box
    }

    /**
     * A pane's blueprints for Home Assistant, as a card of its own: its title, a line that says why the buttons are off or lead to
     * a phone, then each blueprint's name and summary with its button ([dev.glassworks.pane.blueprintCard]).
     * Add and Create automation open Home Assistant's own pages in the dashboard; Add from your phone shows
     * a QR code. Read again on [refresh]: the panel's sign-in check answers after the page opens.
     */
    private fun blueprints(i: SettingsItem.Blueprints): View {
        val box = titled(settingsText("settings.blueprints.title")).apply { visibility = View.GONE }
        var drawn: List<Any?>? = null
        fun pill(label: String, on: Boolean, tap: () -> Unit) = g.ghost(label).apply {
            textSize = 15f
            setPadding(px(18f), px(10f), px(18f), px(10f))
            setSingleLine()
            isEnabled = on
            alpha = if (on) 1f else 0.4f
            if (on) setOnClickListener { tap() }
        }
        fun bind() {
            val card = runCatching { i.card(BlueprintSurface.PANEL) }.getOrNull() ?: return
            val now = listOf(card.note) + card.rows.map { it.second }
            if (now == drawn) return
            drawn = now
            box.visibility = View.VISIBLE
            while (box.childCount > 1) box.removeViewAt(1) // the card's title stays
            card.note?.let { note ->
                box.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, px(4f), 0, px(10f))
                    addView(g.dot(FA), LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(10f) })
                    addView(g.text(14.5f, MU).apply { text = note; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(0, -2, 1f))
                }, LinearLayout.LayoutParams(-1, -2))
            }
            for ((bp, action) in card.rows) {
                if (box.childCount > 1) box.addView(View(context).apply { setBackgroundColor(BD) }, LinearLayout.LayoutParams(-1, px(1f).coerceAtLeast(1)))
                val right = Wrap(context, px(14f), px(8f))
                when (action) {
                    is BlueprintAction.Add -> right.addView(pill(settingsText("settings.blueprints.add"), true) { hide(); i.open(action.url) })
                    is BlueprintAction.CreateAutomation -> {
                        right.addView(LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            addView(g.dot(Glass.GREEN), LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(8f) })
                            addView(g.text(14.5f, MU).apply { text = settingsText("settings.blueprints.installed"); setSingleLine() })
                        })
                        right.addView(pill(settingsText("settings.blueprints.create"), true) { hide(); i.open(action.url) })
                    }
                    is BlueprintAction.Phone -> right.addView(pill(settingsText("settings.blueprints.phone"), true) { sheet.qr(bp.name, action.url) })
                    BlueprintAction.Off -> right.addView(pill(settingsText("settings.blueprints.add"), false) {})
                }
                // The installed badge and Create automation together take most of a portrait row.
                box.addView(DetailRow(texts(bp.name, bp.summary, TX), right, px(16f), stackBelow = px(520f)).apply {
                    minimumHeight = px(64f)
                    setPadding(0, px(12f), 0, px(12f))
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        bind()
        live += ::bind
        return box
    }

    /** The line under the heading: a green dot while the pane works, a grey one otherwise, and its words. */
    private fun status(i: SettingsItem.Status): View {
        val dot = View(context)
        val words = g.text(15f, MU)
        fun bind() {
            dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i.problem()) ROSE else if (i.ok()) Glass.GREEN else FA) }
            words.text = i.text()
        }
        bind()
        live += ::bind
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(2f), 0, px(6f))
            addView(dot, LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(10f) })
            addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    /** Readings as tiles, [SettingsItem.Tiles.columns] to a row or as many as fit ([TileGrid]); values read again on [refresh]. */
    private fun tiles(i: SettingsItem.Tiles): View {
        val grid = TileGrid(context, i.columns, gap = px(if (i.columns >= 4) 10f else 12f), minWidth = px(TileGrid.TILE_MIN_DP)) { width ->
            // Keep portrait readings full width on the Mirror. Recheck the measured page as it turns.
            narrow == true && width < px(NARROW_DP - 2 * NARROW_PADDING_DP)
        }
        val views = ArrayList<TileView>()
        fun bind() {
            val list = i.tiles()
            if (list.size != views.size) {
                views.clear()
                grid.removeAllViews()
                val graph = list.any { it.history != null || it.meter != null }
                repeat(list.size) { grid.addView(TileView(context, if (i.columns >= 4) 22f else 27f, graph).also { views += it }) }
            }
            list.forEachIndexed { n, t -> views[n].bind(t) }
        }
        bind()
        live += ::bind
        return grid
    }

    private fun shownOf(i: SettingsItem.Text): String = SettingsChange.shown(i)

    /** A name, a line under it and, when it opens something, a chevron. [dim]: a quieter row (Aqara's own settings). */
    private fun row(name: String, value: String, chevron: Boolean, dim: Boolean, onClick: (() -> Unit)?) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        minimumHeight = px(ROW_DP)
        setPadding(0, px(10f), 0, px(10f))
        addView(texts(name, value, if (dim) MU else TX), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
        if (chevron) addView(chevron())
        if (onClick != null) { isClickable = true; setOnClickListener { onClick() } }
    }

    private fun chevron() = g.text(24f, g.colors.fa, Inter.LIGHT).apply { text = "›"; setPadding(px(12f), 0, 0, 0) }

    private fun toggleRow(i: SettingsItem.Switch): View {
        lateinit var t: Glass.Toggle
        var saving = false
        fun apply(on: Boolean) {
            saving = true
            save({ done -> i.save(on, done) }) { why ->
                saving = false
                if (why != null) { t.checked = !on; showProblem(why) }
                else {
                    problem.visibility = View.GONE // what went wrong before is over
                    if (i.restartsApp) { waits(keyOf(i), "${!on}", "$on"); banner.bind() }
                    refresh()
                }
            }
        }
        t = lit().toggle(i.value(), i.title) { on ->
            val ask = i.confirm(on)
            if (ask == null) apply(on)
            else { t.checked = !on; sheet.confirm(ask) { t.checked = on; apply(on) } }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            minimumHeight = px(ROW_DP)
            setPadding(0, px(10f), 0, px(10f))
            addView(texts(i.title, i.detail, TX), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
            addView(t)
            isClickable = true
            setOnClickListener { t.performClick() }
        }
        fun bindShown() {
            val v = if (i.shown()) View.VISIBLE else View.GONE
            if (row.visibility != v) row.visibility = v
        }
        bindShown()
        // Changed elsewhere while the page is open (Home Assistant, the Manage page, a card above it): follow, unless a change is on its way.
        live += {
            bindShown()
            if (!saving && !sheet.isOpen) i.value().let { v -> if (t.checked != v) t.checked = v }
        }
        return row
    }

    /**
     * A name, its line, and a button at the end (#269); one that asks first asks in the sheet. Its line, its
     * button's word and its run are the model's action as it is now: a reload can bring the same title with another detail and
     * run (Home Assistant's zone changed; CodeRabbit on #331). Done, the page is drawn again from the model:
     * what the action changed shows at once.
     */
    private fun actionButton(i: SettingsItem.Action, key: String, current: () -> SettingsItem.Action): TextView {
        val button = g.ghost(i.label).apply { setPadding(px(18f), px(8f), px(18f), px(8f)) }
        val at = "${this.current}:$key"
        fun bind() { button.isEnabled = at !in running }
        bind()
        live += ::bind
        fun run(a: SettingsItem.Action) {
            val mine = Any()
            running[at] = mine
            bind()
            save({ done -> a.run(done) }) { why ->
                if (running[at] === mine) running -= at
                bind()
                if (!isShowing || locked) return@save
                if (why != null) { showProblem(why); refresh() }
                else {
                    problem.visibility = View.GONE
                    reload?.invoke()?.let { model = it }
                    build()
                }
            }
        }
        button.setOnClickListener { val a = current(); a.confirm?.let { sheet.confirm(it) { run(a) } } ?: run(a) }
        return button
    }

    /**
     * The actions whose answer is still to come, by page and row: their buttons are off, also on a page that's drawn again
     * meanwhile. Until the menu opens anew, as an answer can get lost: the radio's, or one whose worker has stopped.
     */
    private val running = HashMap<String, Any>()

    private fun actionRow(i: SettingsItem.Action, prefix: String): View {
        fun current() = now(prefix + i.title) as? SettingsItem.Action ?: i
        val button = actionButton(i, prefix + i.title, ::current)
        return follow(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            minimumHeight = px(ROW_DP)
            setPadding(0, px(10f), 0, px(10f))
            addView(texts(i.title, i.detail(), TX), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
            addView(button)
        }) { val a = current(); if (button.text != a.label) button.text = a.label; a.detail() }
    }

    /**
     * The Wi-Fi row (#660): the network, or the change under way and how it ended (amber when it didn't work), and
     * Change at the end, gone while a change is under way. Followed on [refresh], so the person at the panel sees
     * a change sent from the Manage page as it goes.
     */
    private fun wifiRow(i: SettingsItem.Wifi): View {
        val button = g.ghost(i.label).apply { setPadding(px(18f), px(8f), px(18f), px(8f)); setOnClickListener { if (i.open()) sheet.wifi(i) { build() } } }
        val texts = texts(i.title, i.detail(), TX)
        val line = texts.findViewWithTag<TextView>(VALUE)
        fun bind() {
            val d = i.detail()
            if (line.text != d) line.text = d
            line.visibility = if (d.isEmpty()) View.GONE else View.VISIBLE
            line.setTextColor(if (i.problem()) AMBER else MU)
            button.visibility = if (i.open()) View.VISIBLE else View.GONE
        }
        bind()
        live += { bind() }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            minimumHeight = px(ROW_DP)
            setPadding(0, px(10f), 0, px(10f))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(16f) })
            addView(button)
        }
    }

    /** The name with the value on its right (or under it, on a narrow row: #2144), the slider under them; saved when let go. */
    private fun sliderRow(i: SettingsItem.Slider): View {
        val shown = g.text(15f, MU).apply { text = i.shown(i.value()) }
        val slider = GlassSlider(context, i.min, i.max, i.step).apply {
            light = themeLight()
            value = i.value()
            contentDescription = i.title
            onMove = { v -> shown.text = i.shown(v) }
            onSet = { v ->
                if (v != i.value()) save({ done -> i.save(v, done) }) { why ->
                    if (why != null) { showProblem(why); value = i.value(); shown.text = i.shown(value) }
                    else problem.visibility = View.GONE
                }
            }
        }
        val row = LinearLayout(context)
        fun bindVisible() {
            val v = if (i.visible()) View.VISIBLE else View.GONE
            if (row.visibility != v) row.visibility = v
        }
        bindVisible()
        // A value changed elsewhere (Home Assistant set the volume) moves the slider too, unless it is held.
        live += {
            bindVisible()
            val v = i.value()
            if (!slider.dragging && v != slider.value) { slider.value = v; shown.text = i.shown(v) }
        }
        return row.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(14f), 0, px(8f))
            val steps = if (i.step > 0f) ((i.max - i.min) / i.step).roundToInt().coerceIn(1, 100) else 1
            val samples = (0..steps).map { k -> i.shown(i.min + (i.max - i.min) * k / steps) }
            addView(NameValueRow(context, g.text(16.5f, TX).apply { text = i.title }, shown, px(16f), px(2f)).apply {
                // Every value the slider can take (a middle one, "2,5 m", can be wider than either end), at most ~100 of them.
                widest = { samples }
            }, LinearLayout.LayoutParams(-1, -2))
            if (i.detail.isNotEmpty()) addView(g.text(15f, MU).apply { text = i.detail; setLineSpacing(0f, 1.15f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
            addView(slider, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
        }
    }

    private fun texts(name: String, value: String, color: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(g.name(16.5f, color).apply { text = name }, LinearLayout.LayoutParams(-1, -2))
        // Always there, gone while empty: a row that follows a change ([follow]) can fill it later.
        addView(g.text(15f, MU).apply { text = value; tag = VALUE; setLineSpacing(0f, 1.15f); visibility = if (value.isEmpty()) View.GONE else View.VISIBLE },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4f) })
    }

    /**
     * Runs a save and hands its answer to [after] on the main thread. A save that throws is an answer
     * too (#63 F8): the menu says what went wrong instead of closing the app.
     */
    private fun save(run: ((String?) -> Unit) -> Unit, after: (String?) -> Unit) {
        val answer: (String?) -> Unit = { why -> post { after(why) } }
        runCatching { run(answer) }.onFailure { answer(couldNot(it)) }
    }

    private fun showProblem(why: String) {
        // Up first, and emptied: a screen reader reads a change of what shows, also when it's refused for the same reason again.
        problem.visibility = View.VISIBLE
        problem.text = ""
        problem.text = why
        bringUp(problem)
    }

    /** Scrolls up to [v], which has just come up over the rows, when the person is further down and wouldn't see it. */
    private fun bringUp(v: View) = scroll.post {
        val r = Rect()
        if (!isShowing || !v.isShown) return@post
        v.getDrawingRect(r)
        runCatching { scroll.offsetDescendantRectToMyCoords(v, r) }.onFailure { return@post }
        if (r.top < scroll.scrollY) scroll.smoothScrollTo(0, (r.top - px(16f)).coerceAtLeast(0))
    }

    /** Scrolls [v] (a native view's field) near the top of the page, above where the keyboard comes up. */
    internal fun reveal(v: View) {
        if (!isShowing) return
        val r = Rect()
        v.getDrawingRect(r)
        runCatching { scroll.offsetDescendantRectToMyCoords(v, r) }.onFailure { return }
        scroll.smoothScrollTo(0, (r.top - px(60f)).coerceAtLeast(0))
    }

    private fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(windowToken, 0)
    }

    // ------------------------------------------------------------------ pieces

    /** #33's "restart needed": an amber line with the one white button, while a change waits for it. */
    private inner class Banner {
        private val hint = g.text(15.5f, TX).apply { setLineSpacing(0f, 1.2f); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        private val restart = g.primary("").apply {
            setPadding(px(22f), px(11f), px(22f), px(11f))
            setOnClickListener { onRestart?.invoke() }
        }
        private val message = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(g.dot(AMBER), LinearLayout.LayoutParams(px(9f), px(9f)).apply { marginEnd = px(13f) })
            addView(hint, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 20 * g.dp
                setColor(Color.argb(20, 251, 191, 36))
                setStroke(px(1f).coerceAtLeast(1), Color.argb(90, 251, 191, 36))
            }
            setPadding(px(18f), px(10f), px(10f), px(10f))
            addView(message, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) })
            addView(restart)
        }

        // On a small phone the button would leave less than 200 dp for the message.
        fun stackButton(stack: Boolean) {
            if (stack == (view.orientation == LinearLayout.VERTICAL)) return
            view.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            view.gravity = if (stack) Gravity.END else Gravity.CENTER_VERTICAL
            message.layoutParams = if (stack) LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10f) }
                else LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(12f) }
        }

        /** [here]: the change was made in this menu, so the page scrolls to it; not for one made elsewhere while someone reads. */
        fun bind(here: Boolean = true) {
            val pending = restartPending
            val comes = pending && view.visibility != View.VISIBLE
            view.visibility = if (pending) View.VISIBLE else View.GONE
            if (comes && here) bringUp(view)
            if (pending) {
                if (comes) hint.text = "" // a change of what shows is what a screen reader reads
                if (hint.text.toString() != RESTART_TEXT) hint.text = RESTART_TEXT
                restart.text = settingsText("settings.menu.restart")
            }
        }
    }

    /**
     * The sheet a row opens (not in the design: the rows' chevrons open it): a typed value, a duration's
     * choices, a time window, or a question before a change. A sheet with a text field sits near the top, and makes do
     * with less while the keyboard is up ([arrange]), so its fields and its button stay in view; one without (a question,
     * choices) sits in the middle of the screen (#2825). Its button is the white one while it's open ([quietDone]).
     */
    private inner class Sheet {
        private val name = g.heading(27f)
        private val hint = g.text(15f, MU).apply { setLineSpacing(0f, 1.2f) }
        private val fieldSp = if (resources.configuration.screenWidthDp < NARROW_DP) 16f else 18f
        private fun edit() = TypingField(context).apply {
            textSize = fieldSp
            typeface = Inter.typeface(context, Inter.REGULAR, fieldSp)
            setTextColor(TX)
            setHintTextColor(g.colors.fa)
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine()
            background = g.surface(16f, Glass.S2)
            setPadding(px(18f), px(14f), px(18f), px(14f))
            setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { onSave?.invoke(); true } else false }
        }
        val field = edit()
        /** A sign-in's new password ([signIn]): always empty when the sheet opens, emptied when it closes. */
        val password = edit()
        private fun clearPassword() {
            password.setText("")
            password.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            password.typeface = Inter.typeface(context, Inter.REGULAR, fieldSp) // the password type sets monospace
        }
        private val passwordRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        /** What the sheet shows under its name: the field, the choices or the window. */
        private val body = FrameLayout(context)
        private val why = g.text(15f, TX).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        /** Why a change didn't apply, after a red dot. */
        private val whyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(g.dot(ROSE), LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(11f) })
            addView(why, LinearLayout.LayoutParams(0, -2, 1f))
        }
        /** Narrower than a page's buttons: three of them share a line. */
        private fun small(b: TextView) = b.apply { setPadding(px(20f), px(14f), px(20f), px(14f)) }
        private val cancel = small(g.ghost("")).apply { setOnClickListener { close() } }
        private val saveButton = small(g.primary("")).apply { setOnClickListener { onSave?.invoke() } }
        private var onSave: (() -> Unit)? = null
        /** A sign-in's Clear, while one is set. */
        private val clearButton = small(g.ghost("")).apply { setOnClickListener { onClear?.invoke() } }
        private var onClear: (() -> Unit)? = null
        private val buttons = Wrap(context, px(10f), px(10f)).apply {
            addView(cancel)
            addView(clearButton)
            addView(saveButton)
        }
        private val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = g.surface(28f, SHEET)
            setPadding(px(SIDE_DP), px(24f), px(SIDE_DP), px(20f))
            isClickable = true
            addView(name)
            addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            // Of a sheet taller than the screen, only this gives way: a list scrolls, the buttons stay.
            addView(body, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = px(18f) })
            addView(whyRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
            addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(16f); gravity = Gravity.END })
        }
        val view = object : FrameLayout(context) {
            // [widest], or the room less a margin on a narrow screen: from the width it has now, so a phone turned upright
            // while a sheet is open keeps the card inside it.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val lp = card.layoutParams as LayoutParams
                val w = minOf(px(widest), MeasureSpec.getSize(widthMeasureSpec) - px(32f))
                if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && lp.width != w) lp.width = w
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            setBackgroundColor(DIM)
            isClickable = true
            setOnClickListener { close() }
            addView(card, LayoutParams(minOf(px(560f), context.resources.displayMetrics.widthPixels - px(32f)), -2, Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = px(TOP_DP) })
            visibility = View.GONE
        }

        /** A list of options reads better narrower than fields or a picture beside its words. */
        private var widest = WIDE_DP

        /** How much of the screen's height the keyboard takes, and whether the open sheet has a text field. */
        private var covered = 0
        private var typing = false

        /** Its text field looks through a long list ([OptionSearch]), which takes all the room there is. */
        private var searching = false

        /** Two fields filled in together (a name and its password): [field] or what holds it, then [passwordRow]. */
        private var pair: LinearLayout? = null

        init { view.onKeyboardCovers(::keyboard) }

        /** The keyboard covers [px] of the screen now, from its bottom up. */
        fun keyboard(px: Int) { covered = px; arrange() }

        /**
         * Above the keyboard a wide, short screen (the S1 Plus: 480 dp, 213 of them left) has no room for the title and the
         * words too: they step aside, the card goes to the top, and two fields share a line. All of it is back with the
         * keyboard gone. Nothing leaves the window meanwhile, so the field being typed in keeps its focus.
         */
        private fun arrange() {
            val up = typing && covered > 0
            val short = up && view.height - covered < px(TIGHT_DP)
            name.visibility = if (short) View.GONE else View.VISIBLE
            hint.visibility = if (short || hint.text.isEmpty()) View.GONE else View.VISIBLE
            card.setPadding(px(SIDE_DP), px(if (short) 14f else 24f), px(SIDE_DP), px(if (short) 12f else 20f))
            (body.layoutParams as LinearLayout.LayoutParams).topMargin = if (short) 0 else px(18f)
            (card.layoutParams as LayoutParams).topMargin = px(if (!typing || searching && !short) EDGE_DP else if (short) 8f else TOP_DP)
            if (searching) {
                (card.layoutParams as LayoutParams).bottomMargin = if (up) covered + px(8f) else px(EDGE_DP)
                buttons.visibility = if (short) View.GONE else View.VISIBLE // they're back with the keyboard gone, as it is once one is picked
            } else buttons.visibility = View.VISIBLE
            pair?.let { p ->
                val beside = short && card.width >= px(BESIDE_DP)
                p.orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                for (i in 0 until p.childCount) p.getChildAt(i).layoutParams =
                    if (beside) LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = if (i > 0) px(12f) else 0 }
                    else LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (i > 0) px(12f) else 0 }
            }
            card.requestLayout()
        }

        /** The open sheet's card, or null when none is open ([previewSheet]). */
        val openCard: View? get() = if (isOpen) card else null

        /** [typing]: the sheet has a text field, so it sits near the top, clear of the keyboard; else in the middle. */
        private fun open(title: String, hintText: String, content: View?, action: String?, typing: Boolean = false) {
            this.typing = typing
            pair = null
            searching = content is OptionSearch
            widest = if (content is OptionList || searching) LIST_DP else WIDE_DP
            cancel.text = settingsText("settings.edit.cancel")
            clearButton.text = settingsText("settings.edit.clear")
            val lp = card.layoutParams as LayoutParams
            lp.gravity = Gravity.CENTER_HORIZONTAL or (if (typing) Gravity.TOP else Gravity.CENTER_VERTICAL)
            // In the middle, a margin all round, so a tall sheet on a short screen still clears the edges.
            lp.topMargin = px(if (typing) TOP_DP else EDGE_DP)
            lp.bottomMargin = if (typing) 0 else px(EDGE_DP)
            card.layoutParams = lp
            name.text = title
            hint.text = hintText
            hint.visibility = if (hintText.isEmpty()) View.GONE else View.VISIBLE
            (field.parent as? android.view.ViewGroup)?.removeView(field)
            passwordRow.removeAllViews()
            (passwordRow.parent as? android.view.ViewGroup)?.removeView(passwordRow)
            clearPassword()
            clearButton.visibility = View.GONE
            onClear = null
            body.removeAllViews()
            content?.let { body.addView(it, LayoutParams(-1, -2)) }
            body.visibility = if (content != null) View.VISIBLE else View.GONE
            whyRow.visibility = View.GONE
            cancel.visibility = View.VISIBLE
            saveButton.visibility = if (action != null) View.VISIBLE else View.GONE
            saveButton.text = action.orEmpty()
            busy(false)
            arrange()
            view.visibility = View.VISIBLE
            view.bringToFront()
            clearScrollPageLayer()
            quietDone()
        }

        /** The color sheet's content while it is open ([text] for a [SettingsItem.TextKind.COLOR]). */
        private var colour: ColourField? = null

        private fun busy(on: Boolean) { saveButton.isEnabled = !on; saveButton.alpha = if (on) 0.5f else 1f }

        /** Runs [run]; closes the sheet and calls [after] once it applied, or says why not. */
        private fun commit(restarts: SettingsItem.Text?, after: () -> Unit, run: ((String?) -> Unit) -> Unit) {
            busy(true)
            val was = restarts?.value?.invoke()
            val key = restarts?.let(::keyOf)
            val open = onSave
            save(run) { problem ->
                // A change that saved needs its restart, also when the sheet was closed meanwhile.
                if (problem == null && was != null && key != null) { waits(key, was, restarts.value()); banner.bind() }
                if (onSave !== open || view.visibility != View.VISIBLE) return@save
                if (problem != null) { why.text = problem; whyRow.visibility = View.VISIBLE; busy(false) }
                else {
                    this@KioskSettingsOverlay.problem.visibility = View.GONE
                    close()
                    after()
                }
            }
        }

        fun text(i: SettingsItem.Text, after: () -> Unit) {
            field.inputType = when (i.kind) {
                SettingsItem.TextKind.PLAIN -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                SettingsItem.TextKind.ADDRESS -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                SettingsItem.TextKind.NUMBER -> InputType.TYPE_CLASS_NUMBER
                SettingsItem.TextKind.DECIMAL -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                SettingsItem.TextKind.COLOR -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            // Checked as the Manage page checks it (#242): one path for a typed value.
            onSave = {
                val typed = field.text?.toString().orEmpty()
                val change = { done: (String?) -> Unit -> SettingsChange.change(i, typed, done) }
                val ask = runCatching { i.confirm(typed) }.getOrNull()
                if (ask == null) commit(i.takeIf { it.restartsApp }, after, change)
                // The question takes the sheet's place, and an answer that couldn't be saved is said on the page.
                else confirm(ask) {
                    val was = i.value()
                    save(change) { why ->
                        if (why == null && i.restartsApp) { waits(keyOf(i), was, i.value()); banner.bind() }
                        after()
                        if (why != null) showProblem(why)
                    }
                }
            }
            colour?.release(); colour = null
            // The decimal keyboard, and both signs for the point: Android's own would drop a comma without a word, and 1,25 was 125.
            if (i.kind == SettingsItem.TextKind.DECIMAL) { field.keyListener = DigitsKeyListener.getInstance("0123456789.,"); field.setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL) }
            field.setText(i.value())
            if (i.kind == SettingsItem.TextKind.COLOR) {
                // Swatches to tap, and the field for an exact color; no keyboard until the field is tapped.
                open(i.title, "", null, settingsText("settings.edit.save"), typing = true) // the field for an exact color takes the keyboard
                val c = ColourField(context, runCatching { i.suggestions() }.getOrDefault(emptyList()), field).also { colour = it }
                body.addView(c, LayoutParams(-1, -2)); body.visibility = View.VISIBLE
                field.hint = i.hint
                field.setSelection(field.text.length)
                return
            }
            open(i.title, i.hint, field, settingsText("settings.edit.save"), typing = true)
            field.hint = null // said above the field, where it isn't cut off
            field.setSelection(field.text.length)
            // The keyboard once the field has focus and is laid out: asked at once, it didn't come up on
            // the panel (#63 round 2).
            field.requestFocus()
            field.post {
                field.requestFocus()
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }

        /**
         * A user name and a password, saved together after [SettingsChange.signIn]'s checks. The stored password
         * never comes back: while one is set, the field takes a new one, an empty field keeps it, and Clear removes it.
         */
        fun signIn(i: SettingsItem.SignIn, after: () -> Unit) {
            val fields = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val set = i.isSet()
            // open() takes the fields out of the last sheet: add them to this one after it.
            open(i.title, "", fields, settingsText("settings.edit.save"), typing = true)
            // A secret alone (an API key): no user name field.
            if (i.askUser) fields.addView(field, LinearLayout.LayoutParams(-1, -2))
            passwordRow.addView(password, LinearLayout.LayoutParams(0, -2, 1f))
            password.hint = if (set) settingsText("settings.edit.newPassword") else settingsText("settings.edit.password")
            fields.addView(passwordRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (i.askUser) px(12f) else 0 })
            pair = fields
            field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            field.hint = settingsText("settings.edit.user")
            field.setText(i.user().orEmpty())
            onSave = { commit(null, after) { done -> SettingsChange.signIn(i, field.text?.toString().orEmpty(), password.text?.toString().orEmpty(), done) } }
            if (set) {
                clearButton.visibility = View.VISIBLE
                onClear = { commit(null, after) { done -> SettingsChange.clear(i, done) } }
            }
            if (i.askUser) field.requestFocus() else password.requestFocus()
        }

        /**
         * Another Wi-Fi network (#660): the ones nearby as chips (a tap fills the name), the name, and its password,
         * always empty when the sheet opens. Join starts the change after [SettingsChange.wifi]'s checks; the row then
         * says how it goes. No code here: the person is at the panel.
         */
        fun wifi(i: SettingsItem.Wifi, after: () -> Unit) {
            val fields = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            open(i.title, i.hint, fields, SettingsChange.WIFI_JOIN, typing = true)
            val near = runCatching { i.nearby() }.getOrDefault(emptyList())
            if (near.isNotEmpty()) {
                // One row that scrolls sideways: however many networks are near, the fields and Join stay in view.
                val chips = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                near.forEach { n ->
                    chips.addView(g.chip(n).apply { setOnClickListener { field.setText(n); field.setSelection(n.length); password.requestFocus() } },
                        LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(10f) })
                }
                val row = android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) }
                fields.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
            }
            field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            field.hint = SettingsChange.WIFI_NAME
            field.setText("")
            passwordRow.addView(password, LinearLayout.LayoutParams(0, -2, 1f))
            password.hint = SettingsChange.WIFI_PASSWORD
            val both = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(field, LinearLayout.LayoutParams(-1, -2))
                addView(passwordRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
            }
            fields.addView(both, LinearLayout.LayoutParams(-1, -2))
            pair = both
            arrange()
            onSave = { commit(null, after) { done -> SettingsChange.wifi(i, field.text?.toString().orEmpty(), password.text?.toString().orEmpty(), done) } }
            if (near.isEmpty()) field.requestFocus()
        }

        /** [options] in a list with [now] marked; Save hands over another one, and closes the sheet when it's still the same. */
        private fun list(title: String, options: List<Pair<String, String>>, now: String, ids: Boolean = false, pick: (String) -> Unit) {
            val list = OptionList(context, g, options, now, ids)
            val search = list.long
            open(title, "", if (search) OptionSearch(context, g, edit(), list) else list, settingsText("settings.edit.save"), typing = search)
            onSave = { list.picked.let { if (it == now) close() else pick(it) } }
        }

        /** The choices as a list. */
        fun duration(i: SettingsItem.Duration, after: () -> Unit) {
            val now = i.value()
            val choices = (i.choices + now).distinct().sortedWith(compareBy<Int> { it == 0 }.thenBy { it })
            list(i.title, choices.map { "$it" to i.shown(it) }, "$now") { sec -> commit(null, after) { done -> i.save(sec.toInt(), done) } }
        }

        /** On or off, then From and To, each a step back or forward; Save applies both. */
        fun range(i: SettingsItem.TimeRange, after: () -> Unit) {
            val (from0, to0) = parseRange(i.value()) ?: (22 * 60 to 7 * 60)
            var from = from0; var to = to0
            var on = i.value().isNotBlank()
            val fromText = g.text(22f, TX).apply { gravity = Gravity.CENTER }
            val toText = g.text(22f, TX).apply { gravity = Gravity.CENTER }
            val times = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            fun bind() { fromText.text = hhmm(from); toText.text = hhmm(to); times.alpha = if (on) 1f else 0.4f }
            fun stepper(label: String, shown: TextView, change: (Int) -> Unit) = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(g.text(16.5f, MU).apply { text = label }, LinearLayout.LayoutParams(0, -2, 1f))
                fun step(glyph: String, desc: String, d: Int) = g.ghost(glyph).apply {
                    setPadding(0, 0, 0, 0); gravity = Gravity.CENTER; textSize = 22f
                    contentDescription = desc
                    setOnClickListener { if (on) { change(d); bind() } }
                }
                addView(step("−", settingsText("settings.edit.earlier", "label" to label), -i.stepMin), LinearLayout.LayoutParams(px(56f), px(44f)))
                addView(shown, LinearLayout.LayoutParams(px(100f), -2))
                addView(step("+", settingsText("settings.edit.later", "label" to label), i.stepMin), LinearLayout.LayoutParams(px(56f), px(44f)))
            }
            times.addView(stepper(settingsText("settings.edit.from"), fromText) { d -> from = Math.floorMod(from + d, 24 * 60) }, LinearLayout.LayoutParams(-1, -2))
            times.addView(stepper(settingsText("settings.edit.to"), toText) { d -> to = Math.floorMod(to + d, 24 * 60) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10f) })
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(g.text(16.5f, TX).apply { text = settingsText("settings.edit.on") }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(lit().toggle(on, i.title) { v -> on = v; bind() })
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
                addView(times, LinearLayout.LayoutParams(-1, -2))
            }
            bind()
            onSave = { commit(null, after) { done -> i.save(if (on) "${hhmm(from)}-${hhmm(to)}" else "", done) } }
            open(i.title, "", content, settingsText("settings.edit.save"))
        }

        /** The options as a list. */
        fun choice(i: SettingsItem.Choice, after: () -> Unit) = list(i.title, i.options(), i.value(), ids = i.group != null) { id ->
            // One that asks first (the radio's role, #269): the question replaces the list, then it applies.
            val ask = i.confirm(id)
            if (ask == null) commit(null, after) { done -> i.save(id, done) }
            else confirm(ask) { save({ done -> i.save(id, done) }) { why -> after(); if (why != null) showProblem(why) } } // rebuild first: it hides the problem line
        }

        /**
         * A blueprint's import as a QR code, for a phone signed in to Home Assistant as an administrator: the
         * panel's own sign-in isn't one. [url] is My Home Assistant's link, which the phone app opens signed in.
         */
        fun qr(blueprint: String, url: String) = qr(
            settingsText("settings.blueprints.addPhone"), settingsText("settings.blueprints.instructions", "blueprint" to blueprint),
            settingsText("settings.blueprints.qr", "blueprint" to blueprint), url,
        )

        /** Where [row] is on the Manage page at [address], as a QR code. */
        fun manage(row: OnlyOnManage, address: String) = qr(
            row.title, settingsText("settings.manage.scan", "address" to address), settingsText("settings.manage.qr"), "http://$address${row.path}",
        )

        private fun qr(title: String, say: String, label: String, url: String) {
            val words = g.text(15f, MU).apply {
                text = say
                setLineSpacing(0f, 1.25f)
            }
            val code = FrameLayout(context).apply {
                background = g.surface(14f, Color.WHITE, Color.TRANSPARENT)
                setPadding(px(12f), px(12f), px(12f), px(12f))
                addView(ImageView(context).apply { setImageBitmap(QrCode.bitmap(url, px(176f))); contentDescription = label }, LayoutParams(px(176f), px(176f)))
            }
            val content = DetailRow(words, code, px(24f), stackBelow = px(460f))
            onSave = { close() }
            open(title, "", content, settingsText("settings.nav.done"))
            cancel.visibility = View.GONE
        }

        /** A question before a change: its words, Cancel and the action. */
        fun confirm(c: SettingsItem.Confirm, yes: () -> Unit) {
            onSave = { close(); yes() }
            open(c.title, c.detail, null, c.action)
        }

        val isOpen: Boolean get() = view.visibility == View.VISIBLE

        fun close() {
            if (view.visibility != View.VISIBLE) return
            onSave = null
            clearPassword()
            colour?.release(); colour = null
            hideKeyboard()
            view.visibility = View.GONE
            quietDone()
        }
    }

    companion object {
        /** An open sheet, how far its words are from its sides, and what it dims the page behind it to. */
        private val SHEET = Color.rgb(17, 19, 25)
        private val DIM = Color.argb(148, 0, 0, 0)
        private const val SIDE_DP = 26f
        private const val WIDE_DP = 560f
        private const val LIST_DP = 500f
        /** A sheet with a text field: this far from the top, above where the keyboard comes up (#2825). */
        private const val TOP_DP = 40f
        /** Less than this above the keyboard, and a sheet with a text field makes do without its title and words. */
        private const val TIGHT_DP = 340f
        /** A card at least this wide has room for two fields on a line. */
        private const val BESIDE_DP = 440f
        /** A sheet in the middle: at least this far from the top and bottom. */
        private const val EDGE_DP = 24f
        /** Below 600 dp the sidebar leaves too little room for a page, so the list and page take turns. */
        const val NARROW_DP = 600

        /** With a PIN set, the menu left alone this long closes, which locks it; the keypad goes sooner. */
        const val IDLE_MS = 5 * 60_000L
        const val LOCKED_IDLE_MS = 30_000L
        /** Room for a label and a long value, after the sidebar and card padding. */
        private const val ROW_WRAP_DP = 520f
        private const val NARROW_PADDING_DP = 16f
        /** About 7.5 mm on a 4.7-inch panel reporting 500 dp across. */
        private const val NAV_TARGET_DP = 64f
        val RESTART_TEXT: String get() = settingsText("settings.menu.restartHint")
        val OFF_BY_DEFAULT: String get() = settingsText("settings.menu.dimmed")
        /** A row's least height. */
        private const val ROW_DP = 60f
        /** What a page's [shape] says before its items: how it looks, not what's on it. */
        private const val LOOKS = 4
        /** The tag of a row's value (what [follow] updates). */
        private const val VALUE = "value"
        /** Max page dimension (px) eligible for a temporary scroll hardware layer. */
        private const val MAX_SCROLL_LAYER_PX = 2048
        /** The two variants of a theme, for the pill that picks one. */
        private const val LIGHT = "light"
        private const val DARK = "dark"
    }
}
