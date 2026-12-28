/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONObject

/** ha-menu-button.ts and data/persistent_notification.ts (frontend 20261125.1). */
internal class SidebarToggle(
    private val owner: VitroView,
    theme: ResolvedTheme,
    panel: Boolean = false,
) : MirrorFrameLayout(owner.context) {
    private val dot = View(context).apply {
        visibility = GONE
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.accentColor)
            setStroke(owner.px(2f), owner.headerBackground(theme))
        }
    }
    private var subscribed: VitroSession? = null
    private var stop: (() -> Unit)? = null
    private var generation = 0

    init {
        addView(owner.headerButton(HeaderAction.SIDEBAR, theme, panel) { owner.header.invokeAction(HeaderAction.SIDEBAR) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(dot, LayoutParams(owner.px(16f), owner.px(16f), Gravity.TOP or Gravity.END).apply {
            topMargin = owner.px(9f)
            marginEnd = owner.px(7f)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        follow()
    }

    override fun onDetachedFromWindow() {
        unsubscribe()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) follow()
    }

    private fun unsubscribe() {
        generation++
        subscribed = null
        stop?.invoke()
        stop = null
        dot.visibility = GONE
    }

    fun follow() {
        val session = if (isAttachedToWindow && isShown) owner.session else null
        if (session === subscribed) return
        unsubscribe()
        if (session == null) return
        subscribed = session
        val current = generation
        val ids = mutableSetOf<String>()
        stop = session.subscribeWsFresh({ JSONObject().put("type", "persistent_notification/subscribe") }, { event, first ->
            post {
                if (current != generation) return@post
                if (first) ids.clear()
                val changes = event.optJSONObject("notifications") ?: return@post
                val remove = event.opt("type") == "removed"
                for (id in changes.keys()) if (remove) ids.remove(id) else ids.add(id)
                dot.visibility = if (ids.isEmpty()) GONE else VISIBLE
            }
        }, { post { if (current == generation) dot.visibility = GONE } })
    }
}
