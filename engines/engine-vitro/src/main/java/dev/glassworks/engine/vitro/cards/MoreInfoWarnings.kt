/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/**
 * [mounted] with `ha-more-info-info`'s warnings over it in [body] (frontend 20261125.5, #3698):
 *
 * - Home Assistant has no such entity: "This entity is unavailable.", or "disabled" when its registry entry says so. The
 *   dialog keeps History while Activity leaves with the state. An entity the user may not see looks the same, there as
 *   here. Until Home Assistant has answered for the entity there's no warning.
 * - Its state is only restored, and it's registered: its integration no longer provides it. The dialog stays under that.
 */
internal fun withWarnings(ctx: VitroCardContext, body: MoreInfoBody, entityId: String, mounted: MoreInfoBinding): MoreInfoBinding {
    if (HaRelease.hasReported(HaChange.MORE_INFO_UNAVAILABLE, ctx.haConfig())) return mounted
    val warnings = MoreInfoWarnings(ctx, body, entityId)
    return object : MoreInfoBinding {
        override fun bind(state: EntityState?) {
            // What the warning took the place of is back before its own bind says which of it shows.
            if (state != null) warnings.uncover()
            mounted.bind(state)
            warnings.bind(state)
        }

        override fun onReconnected() = mounted.onReconnected()

        override fun onSuperseded(state: EntityState?, seenVersion: Long, liveVersion: Long) =
            mounted.onSuperseded(state, seenVersion, liveVersion)

        override fun release() {
            warnings.release()
            mounted.release()
        }
    }
}

private class MoreInfoWarnings(private val ctx: VitroCardContext, private val body: MoreInfoBody, private val entityId: String) {
    private val alert = HaAlert(ctx, "warning")

    /** What the missing entity's warning took the place of. */
    private val hidden = ArrayList<View>()
    private var shown: String? = null
    private var asked = false
    private var disabled = false
    private var released = false

    /** Whether [body] clipped to its padding before the alert went over that (a media player's dialog already doesn't). */
    private var clipped = body.clipToPadding
    private val answers = ctx.store.subscribeSnapshot { ctx.main.post { if (!released) bind(ctx.store[entityId]) } }

    fun bind(s: EntityState?) {
        val missing = s == null && ctx.store.isMissing(entityId)
        if (missing) askEntry()
        cover(missing)
        show(when {
            missing -> HaText.ui(if (disabled) "ui.dialogs.entity_registry.editor.entity_disabled" else "ui.dialogs.entity_registry.editor.unavailable")
            s?.attributes?.get("restored") == true -> HaDisplay.registry[entityId]?.let {
                HaText.ui("ui.dialogs.more_info_control.restored.no_longer_provided", "integration" to it.platform.orEmpty())
            }
            else -> null
        })
    }

    private fun show(text: String?) {
        if (text == shown) return
        shown = text
        // In the body only while there's one: a camera's dialog sizes itself by its first child.
        if (text == null) return remove()
        alert.bind(text)
        if (alert.parent != null) return
        clipped = body.clipToPadding
        body.clipToPadding = false
        body.addView(alert, 0, body.warningParams())
    }

    private fun remove() {
        if (alert.parent == null) return
        body.removeView(alert)
        body.clipToPadding = clipped
    }

    fun uncover() {
        hidden.forEach { it.visibility = View.VISIBLE }
        hidden.clear()
    }

    private fun cover(missing: Boolean) {
        if (!missing) return uncover()
        for (i in 0 until body.childCount) {
            val v = body.getChildAt(i)
            if (v === alert || v is MoreInfoHistoryView || v is MoreInfoLogbookView || v.visibility != View.VISIBLE) continue
            v.visibility = View.GONE
            hidden += v
        }
    }

    /** `entry.disabled_by`: a disabled entity has no state, and isn't in the registry the dashboard reads. */
    private fun askEntry() {
        if (asked) return
        asked = true
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", entityId)) { ok, result, _ ->
            ctx.main.post {
                val by = (result as? JSONObject)?.takeIf { ok }?.opt("disabled_by")
                if (released || by == null || by == JSONObject.NULL) return@post
                disabled = true
                bind(ctx.store[entityId])
            }
        }
    }

    fun release() {
        released = true
        remove()
        answers()
    }
}
