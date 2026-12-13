/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.data.SidebarPreferences
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.web.HaPageStorage
import org.json.JSONObject

/** home-assistant-main.ts and ha-drawer.ts (20261125.1). Narrow is the viewport, before reserving the dock. */
internal class DashboardSidebar(private val owner: VitroView) : FrameLayout(owner.context) {
    var notifications: () -> Unit = {}
    var onEntitiesChanged: () -> Unit = {}
    var entityIds: Set<String> = emptySet()
        private set

    fun follow(ids: Set<String>) {
        if (ids == entityIds) return
        entityIds = ids
        onEntitiesChanged()
    }

    var panels: () -> List<SidebarPanel> = { emptyList() }
    private var storage: JSONObject? = null
    private var pending: String? = null
    private var feed: SidebarData? = null
    private var panelList: ScrollView? = null
    private var controls = emptyList<View>()
    private var restoreFocus: View? = null
    private var identity: Pair<VitroSession, String>? = null
    private var expanded = false
    private var dirty = true
    var open = false
        private set
    var inset = 0
        private set
    val docked get() = inset > 0 && expanded
    internal val panelView: View? get() = if (childCount > 0) getChildAt(0) else null
    internal val isReady: Boolean get() = feed?.waitingForSettings != true
    private val dock get() = pending ?: (storage?.opt("dockedSidebar") as? String)?.trim('"') ?: "docked"

    init {
        visibility = GONE
        setOnClickListener { close() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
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

    fun toggle() {
        if (inset > 0) {
            pending = if (expanded) "auto" else "docked"
            val base = owner.session?.haBase
            if (!base.isNullOrBlank()) {
                val items = owner.session?.pageStorage?.invoke() ?: JSONObject()
                items.put("dockedSidebar", JSONObject.quote(pending))
                HaPageStorage.putLater(context, base, items.toString())
            }
        } else {
            open = !open
            owner.blockDashboardFocus(open)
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
        if (open && childCount > 0) when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                across = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                lastMove = event.eventTime
                vertical = kotlin.math.abs(event.y - startY)
                across = if (layoutDirection == LAYOUT_DIRECTION_RTL) event.x - startX else startX - event.x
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

    fun close(): Boolean {
        if (!open) return false
        open = false
        owner.blockDashboardFocus(false)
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
        val drawer = width / owner.dp <= 870f || owner.header.hideSidebar || dock == "always_hidden"
        val next = !drawer && dock != "auto"
        if (!drawer || (owner.hideHeader && owner.header.hideSidebar)) close()
        val size = if (drawer) 0 else owner.px(if (next) 256f else 56f)
        if (inset != size) {
            inset = size
            owner.header.dockedSidebarRendered = size > 0
            dirty = true
        }
        val visible = open || size > 0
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
        expanded = drawer || next
        (layoutParams as LayoutParams).width = if (drawer) LayoutParams.MATCH_PARENT else size
        if (!dirty && (!drawer || width == measuredWidth)) return
        dirty = false
        val prefs = feed?.preferences(storage) ?: SidebarPreferences.read(null, null, null, storage)
        val items = if (feed?.waitingForSettings == true) emptyList() else SidebarPanel.visible(panels(), admin, prefs)
        val selected = panel?.sidebarPath ?: owner.drawnDashboard().orEmpty().ifEmpty { "lovelace" }
        val style = owner.headerTheme()
        val rows = SidebarRows(owner, style, drawer, expanded, selected)
        val child = rows.build(items, user, feed?.notifications ?: 0, if (admin) feed?.problems ?: 0 else null)
        // Badge and avatar updates replace the rows. Keep the same position for
        // this user, clamped to the updated list once its children have a height.
        val offset = panelList?.scrollY ?: 0
        panelList = rows.scroll
        if (offset > 0) owner.scrollOnLayout(rows.scroll, offset)
        setBackgroundColor(if (drawer) 0x52000000 else style.dividerColor)
        val previous = findFocus()?.tag
        controls = rows.controls
        // A live update keeps focus on its row. Only the modal drawer takes focus from elsewhere.
        restoreFocus = if (isInTouchMode) null else {
            controls.firstOrNull { it.tag == previous } ?: controls.firstOrNull()?.takeIf { open }
        }
        removeAllViews()
        val w = if (drawer) owner.px(256f).coerceAtMost(width) else size - owner.px(1f).coerceAtLeast(1)
        addView(child, LayoutParams(w, LayoutParams.MATCH_PARENT, Gravity.START))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        restoreFocus?.requestFocus()
        restoreFocus = null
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
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
