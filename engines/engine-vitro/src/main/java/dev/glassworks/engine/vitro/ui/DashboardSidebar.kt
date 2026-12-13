/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Gravity
import android.view.MotionEvent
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
    var panels: () -> List<SidebarPanel> = { emptyList() }
    private var storage: JSONObject? = null
    private var pending: String? = null
    private var feed: SidebarData? = null
    private var panelList: ScrollView? = null
    private var identity: Pair<VitroSession, String>? = null
    private var expanded = false
    private var dirty = true
    var open = false
        private set
    var inset = 0
        private set
    val docked get() = inset > 0 && expanded
    private val dock get() = pending ?: (storage?.opt("dockedSidebar") as? String)?.trim('"') ?: "docked"

    init {
        visibility = GONE
        setOnClickListener { close() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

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

    fun reported(port: PagePort, message: JSONObject) {
        val base = owner.session?.haBase ?: return
        if (!port.topLevel || OAuth.origin(port.url.orEmpty()) != base) return
        val items = runCatching { JSONObject(message.getString("json")) }.getOrNull() ?: return
        if (pending != null && items.opt("dockedSidebar") != JSONObject.quote(pending)) return
        pending = null
        storage = items
        refresh()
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
        if (!visible) {
            stop()
            return
        }
        expanded = drawer || next
        (layoutParams as LayoutParams).width = if (drawer) LayoutParams.MATCH_PARENT else size
        val user = session?.haUser?.invoke()
        val admin = user?.optBoolean("is_admin") == true
        val who = (user?.opt("id") as? String).orEmpty()
        val key = if (session != null && isAttachedToWindow && who.isNotEmpty()) session to "$who/$admin" else null
        if (identity != key) {
            stop()
            identity = key
            if (key != null) feed = SidebarData(owner, key.first, admin, ::refresh).also { it.start() }
            dirty = true
        }
        if (!dirty && (!drawer || width == measuredWidth)) return
        dirty = false
        val prefs = feed?.preferences(storage) ?: SidebarPreferences.read(null, null, null, storage)
        val items = SidebarPanel.visible(panels(), admin, prefs)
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
        removeAllViews()
        val w = if (drawer) owner.px(256f).coerceAtMost(width) else size - owner.px(1f).coerceAtLeast(1)
        addView(child, LayoutParams(w, LayoutParams.MATCH_PARENT, Gravity.START))
    }

    private fun stop() {
        feed?.stop()
        feed = null
        panelList = null
        identity = null
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
