/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Canvas
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.SidebarPlace
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.addressPath
import dev.glassworks.engine.vitro.dashboardViewPath
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.data.SidebarPreferences
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.web.HaPageStorage
import org.json.JSONObject

/** home-assistant-main.ts and ha-drawer.ts (20261125.1). Narrow is the viewport, before reserving the dock. */
internal class DashboardSidebar(private val owner: VitroView) : FrameLayout(owner.context) {
    /** What only HA's frontend draws, on the current page: its notification drawer, or its sidebar editor. */
    var frontendAction: (HeaderAction) -> Unit = {}
    var onEntitiesChanged: () -> Unit = {}
    /** The address Home Assistant's root leads to, or null for another address or when it isn't known ([dev.glassworks.engine.vitro.RootPanel.at]). */
    var rootLeadsTo: (String) -> String? = { null }
    @Volatile var entityIds: Set<String> = emptySet()
        private set

    fun follow(ids: Set<String>) {
        if (ids == entityIds) return
        entityIds = ids
        onEntitiesChanged()
    }

    var panels: () -> List<SidebarPanel> = { emptyList() }
    /** The app's own rows ([dev.glassworks.engine.PageHost.sidebarRows]). */
    var appRows: () -> List<SidebarRow> = { emptyList() }
    private var storage: JSONObject? = null
    private var pending: String? = null
    private var feed: SidebarData? = null
    private var panelList: ScrollView? = null
    private var controls = emptyList<View>()
    private var restoreFocus: View? = null
    private var identity: Pair<VitroSession, String>? = null
    internal val motion = SidebarMotion(owner, this)
    /** A [SidebarRow.live] one counts as the same whatever it says: it changes in place. */
    private data class AppRowSig(val key: String, val label: String, val icon: String, val leaves: Boolean, val live: Any?)

    private data class ContentState(
        val panels: List<SidebarPanel>,
        val nested: Boolean,
        val waiting: Boolean,
        val prefs: SidebarPreferences,
        val userId: String?,
        val userName: String,
        val avatarPic: String?,
        val admin: Boolean,
        val notices: Int,
        val problems: Int?,
        val appRows: List<AppRowSig>,
    )

    private data class StyleState(
        val theme: ResolvedTheme,
        val compactAvatar: Boolean,
        val words: Long,
        val locale: String,
        val fontScale: Float,
        val density: Float,
        val lowScreen: Boolean,
        val layoutDirection: Int,
        val rtl: Boolean,
        val drawer: Boolean,
        val safe: SafeArea,
    )

    private data class Snapshot(val content: ContentState, val style: StyleState)

    private var builtRows: SidebarRows? = null
    private var nestedPaths: List<String>? = null
    private var builtSnapshot: Snapshot? = null
    private var builtFull = false
    private var builtPanelWidth = 0
    private var selectionDirty = false
    private var dirty = true
    var open = false
        private set
    var inset = 0
        private set
    /** The window's safe area this sidebar was last given (#2208): HA's `--safe-area-inset-*`. */
    var safe = SafeArea.NONE
        private set
    /** Whether HA's sidebar sits on the right (RTL page language or RTL Android layout). */
    internal val isRtl: Boolean get() = pageRtl(owner)

    /** Safe-area inset on the edge the sidebar sits against (right in RTL, left in LTR). */
    internal val edgeSafe: Int get() = if (isRtl) safe.right else safe.left

    /** The dock expanded, not the rail: wider than the rail and the edge inset it reserves too (#2208, #5560). */
    val docked get() = inset > owner.px(56f) + edgeSafe
    // A view may open after toggle() and before prepare(). Collapse reserves the rail immediately,
    // whereas expansion keeps that rail until the animation ends.
    internal val sectionsInset get() = if (docked && dock == "auto") owner.px(56f) + edgeSafe else inset

    private var appliedInset = -1
    private var appliedRtl = false

    /** Prepares the sidebar for [mw] and updates the page's docked-sidebar margins when inset or side changes. */
    internal fun syncInsets(mw: Int, measuredWidth: Int) {
        val previous = inset
        val rtl = isRtl
        prepare(mw)
        // A keyboard changes the height alone. The width can change without moving the dock.
        if (inset != previous || measuredWidth > 0 && mw > 0 && measuredWidth != mw) {
            owner.idlePreparer.invalidatePrepared()
        }
        if (inset != appliedInset || rtl != appliedRtl) {
            appliedInset = inset
            appliedRtl = rtl
            for (child in owner.insetViews + listOfNotNull(owner.popUps.sheet)) {
                if (child.applySidebarInset(owner)) child.forceLayout()
            }
        }
    }

    internal val panelView: View? get() = if (childCount > 0) getChildAt(0) else null
    internal val isReady: Boolean get() = feed?.waitingForSettings != true
    internal val avatarScanCount: Int get() = feed?.avatarScans ?: 0
    internal val dock get() = pending ?: storedDock()

    /**
     * HA's dock from its page storage. The kiosk's own `always_hidden` (the helper keeps what it hid in
     * `glassworksDockedSidebar`, "none" for no key) reads as what it hid, as the helper puts it back on HA's page once
     * Hide sidebar is off.
     * A user's own "Always hide the sidebar" has no such key and stays a drawer (#2890).
     */
    private fun storedDock(): String {
        val stored = (storage?.opt("dockedSidebar") as? String)?.trim('"') ?: "docked"
        // With Hide sidebar on, [prepare] draws the drawer whatever this says.
        if (stored != "always_hidden") return stored
        return when (storage?.opt("glassworksDockedSidebar") as? String ?: return stored) {
            "\"auto\"" -> "auto"
            else -> "docked"
        }
    }

    init {
        visibility = GONE
        setOnClickListener { close() }
        VitroAccess.notAControl(this)
    }

    fun connectionRestored() = feed?.connectionRestored()

    fun reset() {
        stop()
        close()
        storage = null
        pending = null
        refresh()
    }

    fun refresh() {
        dirty = true
        requestLayout()
    }

    /** Test hook: clears [dirty] so unit tests can prove [Snapshot] inequality alone forces a rebuild. */
    internal fun clearDirtyForTest() {
        dirty = false
    }

    /** Called by [SidebarMotion] when a slide finishes: updates dock/rail width in place without rebuilding rows. */
    internal fun motionSettled() {
        requestLayout()
    }

    /**
     * Moves only the active-row highlight on dashboard/view/panel switches when every other sidebar input is unchanged
     * (#4868). Any change in rows, badges, user/avatar, theme, language, density, text size, RTL, or layout forces a
     * full rebuild.
     */
    fun selectionChanged() {
        val rows = builtRows
        val prev = builtSnapshot
        if (rows == null || prev == null || dirty) {
            refresh()
            return
        }
        val mounted = if (isAttachedToWindow && (!owner.header.hideSidebar || open)) owner.session else null
        val user = mounted?.haUser?.invoke()
        val admin = user?.optBoolean("is_admin") == true
        val who = (user?.opt("id") as? String).orEmpty()
        val key = if (mounted != null && who.isNotEmpty()) mounted to "$who/$admin" else null
        if (identity != key) {
            refresh()
            return
        }
        val current = snapshot(prev.style.drawer, user, admin, owner.headerTheme())
        if (current != prev) {
            refresh()
            return
        }
        builtSnapshot = current
        val selected = currentSelected()
        if (visibility == VISIBLE) {
            selectionDirty = false
            rows.select(selected)
        } else {
            selectionDirty = true
            requestLayout()
        }
    }

    private fun currentSelected(): String {
        owner.nativePanel?.let { return it.sidebarPath }
        val dashboard = owner.drawnDashboard().orEmpty().ifEmpty { "lovelace" }
        val paths = nestedPaths ?: return dashboard
        if (paths.isEmpty()) return dashboard.substringBefore('/')
        // renderView has picked the tab, but onViewSelected hasn't put it in the page URL yet.
        val view = owner.dashboard?.views?.getOrNull(owner.currentViewIndex)
        val path = if (view == null) dashboard else dashboardViewPath(dashboard, view.path ?: view.index.toString())
        // The address can go on below the view's own path, to a row of its own.
        val address = owner.session?.pageUrl?.invoke()?.let(::addressPath)?.takeIf { it.startsWith("$path/") }
        return SidebarPanel.selected(address ?: path, paths)
    }

    private fun snapshot(drawer: Boolean, user: JSONObject?, admin: Boolean, style: ResolvedTheme): Snapshot {
        val prefs = feed?.preferences(storage) ?: SidebarPreferences.read(null, null, null, storage)
        val userId = user?.opt("id") as? String
        val avatarPic = feed?.avatarPicture(userId)
        val rows = appRows()
        val appSig = if (rows.isEmpty()) emptyList() else rows.map { AppRowSig(it.key, it.label, it.icon, it.leaves, it.live) }
        return Snapshot(
            content = ContentState(
                panels = panels(),
                nested = HaRelease.has(HaChange.SIDEBAR_NESTED_PATHS, owner.session?.haConfig?.invoke()),
                waiting = feed?.waitingForSettings == true,
                prefs = prefs,
                userId = userId,
                userName = (user?.opt("name") as? String).orEmpty(),
                avatarPic = avatarPic,
                admin = admin,
                notices = feed?.notifications ?: 0,
                problems = if (admin) feed?.problems ?: 0 else null,
                appRows = appSig,
            ),
            style = StyleState(
                theme = style,
                compactAvatar = owner.themeCatalog.has(HaChange.SIDEBAR_COMPACT_AVATAR),
                words = HaText.version,
                locale = HaLocale.current.language,
                fontScale = context.resources.configuration.fontScale,
                density = owner.dp,
                lowScreen = context.resources.displayHeightDp < SIDEBAR_LOW_SCREEN_DP,
                layoutDirection = owner.layoutDirection,
                rtl = isRtl,
                drawer = drawer,
                safe = safe,
            ),
        )
    }

    /** Opened by a card's own menu button, in a kiosk without header or sidebar too, until it's closed. */
    private var openedByCard = false

    /** [byCard]: Mushroom's menu chip, which someone put on the dashboard to open it, whatever the kiosk hides. */
    fun toggle(byCard: Boolean = false) {
        // A kiosk without header or sidebar has none to open ([prepare] would close it at the next layout).
        if (!byCard && owner.hideHeader && owner.header.hideSidebar) return
        if (inset > 0) {
            // While widening, inset still describes the rail. Reverse the requested state.
            pending = if (dock == "auto") "docked" else "auto"
            val base = owner.session?.haBase
            if (!base.isNullOrBlank()) HaPageStorage.changeLater(context, base, "dockedSidebar", JSONObject.quote(pending), owner.session?.pageContext)
            requestLayout()
            return
        } else if (open) {
            close()
            return
        } else {
            open = true
            openedByCard = byCard
            owner.blockDashboardFocus(true)
        }
        refresh()
    }

    private var startX = 0f
    private var startY = 0f
    private var lastMove = 0L
    private var across = 0f
    private var vertical = 0f

    /** ha-drawer.ts and SwipeGestureRecognizer. Let vertical scrolling and ordinary taps go to the rows. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && motion.outsideDock(event.x)) return false
        // Like wa-drawer, keep the modal scrim intercepting taps until layout hides it.
        // Back clears open before the animator starts. Never dispatch to the exiting rows.
        if (!open && inset == 0) return visibility == VISIBLE
        if (open && childCount > 0) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                across = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                lastMove = event.eventTime
                vertical = kotlin.math.abs(event.y - startY)
                across = if (isRtl) event.x - startX else startX - event.x
            }
            MotionEvent.ACTION_UP -> {
                // The pin's slow-drag check reverses the delta twice. Both gestures
                // here close towards the leading edge, as its fast swipe does.
                val duration = lastMove - event.downTime
                val quick = duration > 0 && event.eventTime - lastMove < 100 && across / duration > 0.35f * owner.dp
                if (across > vertical + 32f * owner.dp && (quick || across > getChildAt(0).width * 0.5f)) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    return close()
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * ha-sidebar.ts `_handleAction`: a hold on the menu opens HA's sidebar editor, for every user (HA has no admin
     * check). Its order and hidden panels come back through the sidebar user data this sidebar subscribes to.
     */
    fun editSidebar() {
        close()
        frontendAction(HeaderAction.EDIT_SIDEBAR)
    }

    /** A tap on one of the app's rows. The drawer stays behind what the app draws over it, unless the row leaves the app. */
    fun openAppRow(row: SidebarRow) {
        val view = panelView ?: return
        if (row.leaves) close()
        row.open(SidebarPlace(view, ::close))
    }

    fun close(): Boolean {
        if (!open) return false
        open = false
        owner.blockDashboardFocus(false)
        // The exiting rows remain on screen for 250 ms. Return keyboard and TalkBack to the page now.
        (panelView as? ViewGroup)?.apply {
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            findFocus()?.clearFocus()
        }
        refresh()
        return true
    }

    /** A native dock tap follows the user into HA. Never post to a frame or another origin. */
    fun connect(port: PagePort) {
        val base = owner.session?.haBase ?: return
        // A snapshot (or its default) describes what to draw, never a request to write.
        val choice = pending ?: return
        if (!owner.header.hideSidebar && port.topLevel && OAuth.origin(port.url.orEmpty()) == base) {
            port.post(JSONObject().put("type", "sidebarDock").put("dock", choice))
        }
    }

    fun reported(port: PagePort, message: JSONObject): Boolean {
        val base = owner.session?.haBase ?: return false
        if (!port.topLevel || OAuth.origin(port.url.orEmpty()) != base) return false
        val items = runCatching { JSONObject(message.getString("json")) }.getOrNull() ?: return false
        if (pending != null && items.opt("dockedSidebar") != JSONObject.quote(pending)) return false
        pending = null
        storage = items
        refresh()
        return true
    }

    fun prepare(width: Int) {
        val session = owner.session
        if (!owner.header.hideSidebar && storage == null && session != null) storage = session.pageStorage() ?: JSONObject()
        val rtl = isRtl
        val edge = edgeSafe
        val drawer = width / owner.dp <= 870f || owner.header.hideSidebar || dock == "always_hidden"
        val next = !drawer && dock != "auto"
        val hidden = owner.hideHeader && owner.header.hideSidebar && !openedByCard
        if (!drawer || hidden) close()
        motion.target(drawer, if (drawer) open else next, hidden)
        // home-assistant-main.ts: `--ha-sidebar-width: calc(56px | 256px + var(--safe-area-inset-*))` (#2208, #5560).
        val size = if (drawer) 0 else owner.px(if (next && !motion.running) 256f else 56f) + edge
        if (inset != size) {
            inset = size
            owner.header.dockedSidebarRendered = size > 0
            // The page is measured right after this: with its new column count already, not again for it a frame later.
            owner.reflowShownSections()
        }
        val visible = open || size > 0 || motion.running
        visibility = if (visible) VISIBLE else GONE
        val panel = owner.nativePanel
        panel?.sidebar(owner, size > 0)
        // HA keeps ha-sidebar mounted even when the drawer is closed. Keep the
        // signed-in user's order and badges live, except in a sidebar-free kiosk.
        // A card update can request layout even when the kiosk has no sidebar.
        // Check that the sidebar needs a profile before calling the user provider.
        val mounted = if (isAttachedToWindow && (!owner.header.hideSidebar || open)) session else null
        val user = mounted?.haUser?.invoke()
        val admin = user?.optBoolean("is_admin") == true
        val who = (user?.opt("id") as? String).orEmpty()
        val key = if (mounted != null && who.isNotEmpty()) mounted to "$who/$admin" else null
        if (identity != key) {
            stop()
            identity = key
            if (key != null) feed = SidebarData(owner, key.first, admin, ::refresh).also { it.start() }
            dirty = true
        }
        if (!visible) return
        val full = drawer || next || motion.running
        // The modal drawer is wa-drawer's 256 px, the edge inset not added (`--ha-sidebar-width: unset`).
        val shellWidth = owner.px(if (full) 256f else 56f) + if (drawer) 0 else edge
        val edgeGravity = if (rtl) Gravity.RIGHT else Gravity.LEFT
        (layoutParams as LayoutParams).apply {
            this.width = if (drawer) LayoutParams.MATCH_PARENT else shellWidth
            gravity = edgeGravity
        }
        if (drawer && !open) return // Slide the existing rows out.
        val style = owner.headerTheme()
        val targetPanelWidth = if (drawer) shellWidth.coerceAtMost(width) else shellWidth - owner.px(1f).coerceAtLeast(1)
        val existingRows = builtRows
        if (!dirty && existingRows != null) {
            val snap = snapshot(drawer, user, admin, style)
            if (snap == builtSnapshot) {
                builtSnapshot = snap
                if (builtFull != full) {
                    existingRows.setExpanded(full)
                    builtFull = full
                    motion.bind(existingRows.labels, style.dark)
                }
                if (selectionDirty) {
                    selectionDirty = false
                    existingRows.select(currentSelected())
                }
                if (builtPanelWidth != targetPanelWidth) {
                    builtPanelWidth = targetPanelWidth
                    panelView?.let { child ->
                        val lp = child.layoutParams
                        if (lp != null && lp.width != targetPanelWidth) {
                            lp.width = targetPanelWidth
                            child.layoutParams = lp
                        }
                    }
                }
                return
            }
        }
        dirty = false
        selectionDirty = false
        val snap = snapshot(drawer, user, admin, style)
        val nested = snap.content.nested
        val items = if (snap.content.waiting) emptyList() else SidebarPanel.visible(snap.content.panels, admin, snap.content.prefs)
        nestedPaths = if (nested) items.mapNotNull { it.path.takeIf { path -> '/' in path } } else null
        val rows = SidebarRows(owner, style, drawer, full, currentSelected(), safe, avatarPicture = snap.content.avatarPic, alignedProfile = nested)
        val child = rows.build(items, user, snap.content.notices, snap.content.problems, appRows())
        // Badge and avatar updates replace the rows. Keep the same position for
        // this user, clamped to the updated list once its children have a height.
        val offset = panelList?.scrollY ?: 0
        panelList = rows.scroll
        if (offset > 0) owner.scrollOnLayout(rows.scroll, offset)
        // wa-drawer uses its own ::backdrop, without ha-bottom-sheet's brightness filter.
        val scrim = ThemeResolver.parseColor(style.vars["wa-color-overlay-modal"]) ?: 0x40000000
        setBackgroundColor(if (drawer) scrim else style.dividerColor)
        motion.bind(rows.labels, style.dark)
        val previous = findFocus()?.tag
        controls = rows.controls
        // A live update keeps focus on its row. Only the modal drawer takes focus from elsewhere.
        restoreFocus = if (isInTouchMode) null else {
            controls.firstOrNull { it.tag == previous } ?: controls.firstOrNull()?.takeIf { open }
        }
        builtRows = rows
        builtSnapshot = snap
        builtFull = full
        builtPanelWidth = targetPanelWidth
        removeAllViews()
        addView(child, LayoutParams(targetPanelWidth, LayoutParams.MATCH_PARENT, edgeGravity))
    }

    /** The insets [owner] passes on, after what the frame took: HA's safe area (#2208). */
    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        val area = SafeArea.of(insets, this)
        if (area != safe) {
            safe = area
            refresh()
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        motion.applyFrame()
        restoreFocus?.requestFocus()
        restoreFocus = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        motion.drawShadow(canvas)
        super.dispatchDraw(canvas)
    }

    // Keep Tab and the D-pad in the modal drawer. The dock participates in normal page traversal.
    override fun focusSearch(focused: View, direction: Int): View? {
        if (!open || controls.isEmpty()) return super.focusSearch(focused, direction)
        val step = when (direction) {
            FOCUS_FORWARD, FOCUS_DOWN -> 1
            FOCUS_BACKWARD, FOCUS_UP -> -1
            else -> return focused
        }
        return controls[(controls.indexOf(focused) + step + controls.size) % controls.size]
    }

    private fun stop() {
        feed?.stop()
        feed = null
        follow(emptySet())
        panelList = null
        identity = null
        builtRows = null
        nestedPaths = null
        builtSnapshot = null
        builtFull = false
        builtPanelWidth = 0
        selectionDirty = false
    }

    override fun onDetachedFromWindow() {
        motion.reset()
        dirty = true
        stop()
        super.onDetachedFromWindow()
    }
}
