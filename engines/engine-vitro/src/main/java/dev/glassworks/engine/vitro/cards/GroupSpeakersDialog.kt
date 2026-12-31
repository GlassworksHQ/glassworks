/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.ServiceCallOutcome
import dev.glassworks.engine.vitro.data.VacuumAreas
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.ui.Inter
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

/** "Media players": which speakers play along with one (`dialog-join-media-players`, the same in 2026.10, 2026.11 and 2026.12). */
internal object GroupSpeakersDialog {
    private var shown: WeakReference<Dialog>? = null
    private var shownView: WeakReference<Speakers>? = null

    /** The one on screen, or the last one while anything holds it (tests). */
    internal val lastShown: Dialog? get() = shown?.get()
    internal val lastView: Speakers? get() = shownView?.get()

    /** Opens it for [entityId], over everything. Main thread. */
    fun show(ctx: VitroCardContext, entityId: String) {
        val leaving = OpenWindows.activityOf(ctx.context)?.let { it.isFinishing || it.isDestroyed } == true
        if (leaving || lastShown?.isShowing == true || !OpenWindows.canOpen(ctx.context)) return
        var dialog: Dialog? = null
        var view: Speakers? = null
        var closed = false
        fun close(now: Boolean = false) {
            if (closed) return
            closed = true
            view?.release()
            val gone = { runCatching { dialog?.takeIf { it.isShowing }?.dismiss() }; Unit }
            if (now) gone() else view?.playExit(gone) ?: gone()
        }
        val opened = runCatching {
            val d = Dialog(ctx.context, android.R.style.Theme_Translucent_NoTitleBar).also { dialog = it }
            val v = Speakers(ctx.forDialog(), entityId, ::close).also { view = it }
            d.setContentView(v)
            d.setOnCancelListener { close(now = true) }
            d.setOnDismissListener { close(now = true) }
            d.window?.let { w ->
                w.setLayout(MATCH_PARENT, MATCH_PARENT)
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            d.showPanelDialog(ctx.context)
            v.playEnter()
            shown = WeakReference(d)
            shownView = WeakReference(v)
            OpenWindows.add(OpenWindows.Window(ctx.context, dialog = d) { close(now = true) })
        }
        if (opened.isFailure) close(now = true)
    }

    /**
     * [entityId] first, on and locked, then each speaker of its integration that can be grouped, in the registry's order. The
     * switches start as the group is when it opens and are nobody's but the person's from then on; names and icons follow the
     * states. Apply sends what's switched on, also a speaker whose row has gone since, or one that never had a row.
     */
    @SuppressLint("ViewConstructor")
    internal class Speakers(
        ctx: VitroCardContext, private val entityId: String, private val close: () -> Unit,
        val selectAll: HaButton = HaButton(ctx, accent = false).apply { setLabel(HaText.ui("ui.card.media_player.select_all")) },
    ) : HaDialogView(ctx, HaText.ui("ui.card.media_player.media_players"), 580f, close, selectAll) {
        val cancel = HaButton(ctx, accent = false).apply { setFooterLabel(HaText.ui("ui.common.cancel")) }
        val apply = HaButton(ctx, accent = true).apply { setFooterLabel(HaText.ui("ui.common.apply")) }
        val error = HaAlert(ctx).apply { visibility = GONE }

        /** Half of the 16 px between two rows, which is theirs: their switches' touch targets reach that far. */
        private val gap = ctx.span(0f, 8f)
        internal val list = DialogColumn(ctx.context)
        internal var forcedPanelRemeasures = 0
            private set

        private fun uncappedPanel(containerHeight: Int): Pair<Float, Float>? {
            if (whole) return null
            // The header and footer are 68 px each. The row owns 8 of the 24 px inside either end.
            val inset = 84f * ctx.dp
            val divider = CardSurface.borderPx(1f, ctx.dp)
            val warning = if (error.visibility == VISIBLE) error.measuredHeight else 0
            val exact = 2 * inset + divider + warning + list.exactHeight
            val free = containerHeight - exact
            return if (free >= 80f * ctx.dp) free / 2 to exact else null
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val expectedListWidth = (panel.measuredWidth - 2 * ctx.span(0f, 24f)).coerceAtLeast(0)
            if (list.childCount > 0 && list.exactWidth != expectedListWidth) {
                forcedPanelRemeasures++
                FractionalColumn.forceMeasure(panel)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
            val (start, exact) = uncappedPanel(measuredHeight) ?: return
            val snappedHeight = Math.round(start + exact) - Math.round(start)
            if (panel.measuredHeight != snappedHeight) {
                panel.measure(
                    MeasureSpec.makeMeasureSpec(panel.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(snappedHeight, MeasureSpec.EXACTLY),
                )
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val inset = 84f * ctx.dp
            val divider = CardSurface.borderPx(1f, ctx.dp)
            val warning = if (error.visibility == VISIBLE) error.height else 0
            val uncapped = uncappedPanel(height)
            val start = uncapped?.first ?: panel.top.toFloat()
            if (uncapped != null) {
                val snappedTop = Math.round(start)
                if (panel.top != snappedTop) panel.offsetTopAndBottom(snappedTop - panel.top)
            }
            list.placeFrom(start - panel.top + inset + divider + warning - GeckoSnap.topIn(list, panel))
        }

        val rows = LinkedHashMap<String, SpeakerRow>()

        private val members = ((ctx.store[entityId]?.attributes?.get("group_members") as? List<*>)?.filterIsInstance<String>() ?: emptyList()).filter { it != entityId }
        private var selected: List<String> = members
        private var submission = 0
        private var released = false
        private val ends = ArrayList<() -> Unit>()

        /** The speakers of its integration that Home Assistant's registry names now, [entityId] aside, and what's followed for them. */
        @Volatile private var mates: List<String> = emptyList()
        private var follow: (() -> Unit)? = null

        init {
            selectAll.setGuardedClickListener {
                if (released || !selectAll.isEnabled) return@setGuardedClickListener
                selected = others() + members.filter { it in selected && unknown(it) }
                bind()
            }
            cancel.setGuardedClickListener { close() }
            apply.setGuardedClickListener { submit() }
            apply.ignoresEarlyTouches()
            fill(footer(cancel, apply)) {
                addView(error, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                // 24 px under the header and over the body's end, less what's each row's own.
                addView(list, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.span(68f, 92f) - gap; bottomMargin = -gap })
            }
            ends += ctx.store.subscribeAny { changed -> if (entityId in changed || mates.any { it in changed }) ctx.main.post { if (!released) bind() } }
            // The registry and its names: they may come after the dialog, or change while it's open.
            ends += ctx.store.subscribe(EntityStore.DISPLAY_KEY) { ctx.main.post { if (!released) { know(); bind() } } }
            know()
            bind()
        }

        /** Who there is, and follows them: the new ones first, so that one in both stays. */
        private fun know() {
            val now = sameIntegration()
            if (follow != null && now == mates) return
            val before = follow
            mates = now
            follow = ctx.session.followWhile(now.toSet() + entityId)
            before?.invoke()
        }

        fun release() {
            released = true
            ends.forEach { it() }
            ends.clear()
            follow?.invoke()
        }

        private fun sameIntegration(): List<String> {
            val platform = HaDisplay.platform(entityId)?.ifEmpty { null } ?: return emptyList()
            return HaDisplay.registry.filter { (id, e) -> id != entityId && id.startsWith("media_player.") && e.platform == platform }.keys.toList()
        }

        /**
         * Vitro can't say yet whether [id] is one of [others]: the registry isn't in, or its state. Home Assistant has both before
         * it shows a page, so its "Select all" is all of its list and nobody else. Here it takes nobody out for being late.
         */
        private fun unknown(id: String) = HaDisplay.registry.isEmpty() || id in mates && !ctx.store.isSettled(id)

        /** The other speakers that can be grouped now. */
        private fun others(): List<String> = mates.filter { id -> ctx.store[id]?.let { MediaControlCardView.featuresOf(it) and MediaControlCardView.GROUPING != 0 } == true }

        private fun bind() {
            val ids = listOf(entityId) + others()
            if (rows.keys.toList() != ids) {
                val had = HashMap(rows)
                rows.clear()
                list.removeAllViews()
                for ((index, id) in ids.withIndex()) {
                    val row = had[id] ?: SpeakerRow(id)
                    // The two halves of each gap belong to the switches' touch targets.
                    val y = 92f + index * 16f
                    val above = if (index == 0) gap else ctx.span(y - 8f, y)
                    val below = if (index == ids.lastIndex) gap else ctx.span(y, y + 8f)
                    row.setPadding(0, above, 0, below)
                    rows[id] = row
                    list.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            for ((id, row) in rows) row.bind(ctx.store[id], id == entityId || id in selected)
        }

        private fun toggle(id: String) {
            if (released || !apply.isEnabled) return
            selected = if (id in selected) selected - id else selected + id
            bind()
        }

        private fun editing(enabled: Boolean) {
            apply.setState(enabled = enabled, loading = false)
            selectAll.setState(enabled = enabled, loading = false)
            bind()
        }

        private fun submit() {
            if (released || !apply.isEnabled) return
            // Both halves of Apply belong to this selection, even if the list changes before HA replies.
            val leaving = members.filter { it !in selected }
            val data = JSONObject().put("group_members", JSONArray(selected))
            submission++
            say(null)
            editing(false)
            call("join", entityId, data) {
                // One unjoin for each, all at once, and it closes when all of them are done.
                var left = leaving.size
                if (left == 0) close()
                for (id in leaving) call("unjoin", id, JSONObject()) { if (--left == 0) close() }
            }
        }

        /** [done] once Home Assistant has done it. What it refuses is in the dialog, which stays open; nothing more once it's closed. */
        private fun call(service: String, id: String, data: JSONObject, done: () -> Unit) {
            val attempt = submission
            ctx.session.callServiceWithError("media_player", service, data, JSONObject().put("entity_id", id)) { outcome, refused ->
                ctx.main.post {
                    // A late unjoin from a failed attempt cannot enable editing during a retry.
                    if (released || submission != attempt || apply.isEnabled) return@post
                    if (outcome == ServiceCallOutcome.ACCEPTED) return@post done()
                    val fallback = "Unknown error, see supervisor logs"
                    val message = when {
                        outcome == ServiceCallOutcome.UNKNOWN -> HaText.ui("ui.notification_toast.connection_lost")
                        HaRelease.has(HaChange.MEDIA_JOIN_ERROR, ctx.haConfig()) ->
                            apiMessage(refused)
                                ?: HaText.ui("ui.errors.supervisor.unknown_error").ifEmpty { fallback }
                        else -> VacuumAreas.errorMessage(refused) ?: fallback
                    }
                    say(message)
                    editing(true)
                }
            }
        }

        /** extractApiErrorMessage in data/hassio/common.ts. A response body takes precedence. */
        private fun apiMessage(error: JSONObject?): String? {
            val body = error?.opt("body")
            val message = when {
                body is JSONObject -> body.opt("message")
                jsTruthy(body) -> body
                else -> error?.opt("message")
            }
            return (message as? String)?.takeIf { it.isNotEmpty() }
        }

        private fun say(words: String?) {
            error.visibility = if (words == null) GONE else VISIBLE
            words?.let(error::bind)
        }

        /** `ha-media-player-toggle`: its icon, its name over where it is, and the switch, 16 px apart. Empty while it has no state. */
        inner class SpeakerRow(private val id: String) : Row(), FractionalHeight {
            private var nameLineHeight = 0f
            private var placeHeight = 0f
            val icon = MdiIconView(ctx.context)
            val name = line("")
            val place = cssText(ctx, ctx.pageSize(PageSize.M), theme.secondaryTextColor, Inter.REGULAR).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                (this as? GeckoCutText)?.pageParagraph = true
                gravity = if (pageRtl(this)) Gravity.RIGHT else Gravity.LEFT
            }
            val switch = HaSwitchView(ctx, full = true, snappedTrack = true)
            private val switchTarget = SwitchTouchTarget()
            private val parts = listOf<View>(icon, LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(place, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, switch)

            // The gap is part of the touch target. Its independently rounded halves must not
            // take height away from a label when the row is remeasured to its snapped height.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                setMeasuredDimension(measuredWidth, resolveSize(Math.round(fractionalHeight()), heightMeasureSpec))
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean = switchTarget.dispatch(this, ev) ?: super.dispatchTouchEvent(ev)

            init {
                gravity = Gravity.CENTER_VERTICAL
                addView(icon, LinearLayout.LayoutParams(ctx.span(24f, 48f), ctx.span(0f, 24f)))
                addView(parts[1], LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { setMargins(ctx.span(48f, 64f), 0, ctx.span(0f, 16f), 0) })
                addView(switch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                if (id != entityId) switch.setGuardedClickListener { toggle(id) }
            }

            // A fallback glyph such as ▸ can raise the ascent while the primary font retains
            // its half-pixel leading below the baseline. Keep that fraction for the next row.
            private fun labelHeight() = (if (name.lineCount > 0) nameLineHeight * name.lineCount else name.measuredHeight.toFloat()) +
                if (place.visibility == VISIBLE) placeHeight else 0f

            override fun fractionalHeight(): Float {
                val content = if (switch.visibility == GONE) 0f else maxOf(labelHeight(), 24f * ctx.dp)
                return content + 16f * ctx.dp
            }

            override fun placeAt(exactTop: Float, top: Int) {
                if (switch.visibility == GONE) return
                val center = exactTop - top + fractionalHeight() / 2
                val label = parts[1]
                label.offsetTopAndBottom(Math.round(center - labelHeight() / 2) - label.top)
                val half = 12f * ctx.dp
                val y = Math.round(center - half)
                icon.offsetTopAndBottom(y - icon.top)
                switch.layout(switch.left, y, switch.right, Math.round(center + half))
                switch.placedAt(0f, center - y - switch.height / 2f)
            }

            fun bind(state: EntityState?, on: Boolean) {
                parts.forEach { it.visibility = if (state == null) GONE else VISIBLE }
                switch.isEnabled = id != entityId && apply.isEnabled
                switch.setOn(on)
                if (state == null) return
                icon.setIcon(when (state.state) { "playing" -> "mdi:speaker-play"; "paused" -> "mdi:speaker-pause"; else -> "mdi:speaker" }, theme.primaryTextColor)
                val (primary, secondary) = pickerNames(id, state)
                nameLineHeight = name.words(primary)
                place.visibility = if (secondary.isEmpty()) GONE else VISIBLE
                if (place.text.toString() != secondary) {
                    place.text = secondary
                    placeHeight = normalLineBox(place, exact = true, keepInk = true)
                }
                switch.contentDescription = primary
            }
        }
    }
}

/** `computeEntityPickerDisplay`: the entity's own name, else its device's, over where it is. */
internal fun pickerNames(id: String, state: EntityState): Pair<String, String> {
    val names = HaDisplay.nameParts(id, state.friendlyName)
    val own = names.entity?.ifEmpty { null }
    val place = listOfNotNull(names.area, names.parentDevice, names.device.takeIf { own != null }).filter { it.isNotEmpty() }
    return (own ?: names.device?.ifEmpty { null } ?: id) to place.joinToString(HaDisplay.contextSeparator)
}
