/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.MoreInfoKind
import dev.glassworks.engine.vitro.cards.MediaControlCardView as Player
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.inlineLeft
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/** HA's more-info-media_player (frontend 20261125.1). Browse opens HA's own dialog, Join [GroupSpeakersDialog]. */
internal object MoreInfoMediaPresenter : MoreInfoPresenter {
    override val domains = setOf("media_player")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding =
        MediaDialog(host, entityId).also { dialog ->
            // A full transport row or a narrow volume slider can reach into the sheet padding. Android only dispatches
            // taps inside every ancestor, so let the dialog and its controls span the sheet.
            host.body.addView(dialog, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                leftMargin = -host.body.paddingLeft
                rightMargin = -host.body.paddingRight
            })
        }
}

private class MediaDialog(private val host: MoreInfoHost, private val id: String) :
    LinearLayout(host.ctx.context), LateStateBinding {
    private val ctx = host.ctx
    private val theme = ctx.theme
    private val gap = ctx.px(24f)
    private val cover = MediaCover(ctx)
    private val title = marquee(ctx.pageSize(PageSize.XL), theme.primaryTextColor, 700)
    private val artist = marquee(ctx.pageSize(PageSize.L), theme.secondaryTextColor, Inter.REGULAR)
    private val info = object : LinearLayout(ctx.context) {
        init {
            orientation = VERTICAL
            setPadding(ctx.px(8f), ctx.px(8f), 0, ctx.px(8f))
            addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(4f) })
            addView(artist, MATCH_PARENT, WRAP_CONTENT)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // A theme font can replace the fallback after the sheet opens.
            title.layoutParams.height = marqueeLine(title).first.roundToInt()
            artist.layoutParams.height = marqueeLine(artist).first.roundToInt()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            // Each baseline snapped once, from the lines' exact heights one under the other (#4006).
            var y = 8f * ctx.dp
            for (text in listOf(title, artist)) {
                if (text.visibility != VISIBLE) continue
                val (height, baseline) = marqueeLine(text)
                text.baselineAt((y + baseline).roundToInt())
                y += height + 4f * ctx.dp
            }
        }
    }
    private val position = MediaPosition(ctx) { call("media_seek", "seek_position", it) }
    private val controlsWidth = ctx.px(320f)
    private val wrap = HaRelease.has(HaChange.MEDIA_WRAP_CONTROLS, ctx.haConfig())
    private val main = row(Group.TRANSPORT)
    private val bottom = object : LinearLayout(ctx.context) {
        init {
            orientation = VERTICAL
            if (wrap) clipChildren = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!wrap) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val sheet = MeasureSpec.getSize(widthMeasureSpec)
            val width = (sheet - host.body.paddingLeft - host.body.paddingRight).coerceIn(0, controlsWidth)
            main.layoutParams.width = width
            secondary.layoutParams.width = width
            // Keep both ends of a wrapped track inside the touch bounds, even in the sheet padding.
            val span = if (volume.visibility == VISIBLE && level.visibility == VISIBLE) max(width, ctx.px(100f)) else width
            super.onMeasure(MeasureSpec.makeMeasureSpec(span, MeasureSpec.EXACTLY), heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            // Align the widened row to the original 320 px span. Centering it first and
            // adding half the overflow separately loses a pixel at some densities.
            if (main.width > controlsWidth) main.offsetLeftAndRight((width - controlsWidth) / 2 - main.left)
        }
    }
    private val volume = object : LinearLayout(ctx.context) {
        private var stacked = false

        init {
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
            clipChildren = false
            clipToPadding = false
            setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val icon = if (volumeButtons.getChildAt(0) is MdiIconView) 24f else 32f
            stacked = wrap && level.visibility == VISIBLE && width < ctx.px(16f + icon + 12f + 100f)
            if (!stacked) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            measureChildWithMargins(volumeButtons, widthMeasureSpec, 0, heightMeasureSpec, 0)
            val track = max(ctx.px(100f), width - paddingLeft - paddingRight)
            // A 12 px row gap and a 4 px track. Center the larger touch target on the track.
            level.measure(MeasureSpec.makeMeasureSpec(track + level.paddingLeft + level.paddingRight, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ctx.px(28f), MeasureSpec.EXACTLY))
            setMeasuredDimension(width, volumeButtons.measuredHeight + ctx.px(16f))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            if (!stacked) return super.onLayout(changed, l, t, r, b)
            var y = 0
            for (child in listOf(volumeButtons, level)) {
                val x = (width - child.measuredWidth) / 2
                child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
                y += child.measuredHeight
            }
        }
    }
    private val volumeButtons = row(Group.VOLUME)
    private val secondary = row(Group.SECONDARY).apply { layoutDirection = LAYOUT_DIRECTION_INHERIT }
    private val level = MediaSlider(ctx, volume = true) { call("volume_set", "volume_level", it / 100.0) }
    private val choices = MediaChoices(host, id)
    private var released = false
    private val clipBodyChildren = host.body.clipChildren
    private val clipBodyPadding = host.body.clipToPadding

    init {
        orientation = VERTICAL
        // The endpoint thumb extends 8 CSS px into the sheet's 24 px padding. Let the scroll
        // viewport clip the dialog, and restore the body's clipping when another tab takes it.
        clipChildren = false
        host.body.clipChildren = false
        host.body.clipToPadding = false
        addView(cover, inset(cover.boxHeight))
        addView(info, inset().apply { topMargin = gap })
        addView(bottom, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap; gravity = Gravity.CENTER_HORIZONTAL })
        bottom.addView(main, controlsRow())
        bottom.addView(volume, controlsRow())
        // Keep the slider attached through playback and mute changes, even in the middle of a drag.
        volume.addView(volumeButtons, WRAP_CONTENT, WRAP_CONTENT)
        volume.addView(level, LayoutParams(0, ctx.px(32f), 1f).apply {
            marginStart = ctx.px(12f) - level.paddingLeft
            marginEnd = -level.paddingRight
            topMargin = -ctx.px(4f)
            bottomMargin = -ctx.px(4f)
        })
        bottom.addView(secondary, controlsRow())
    }

    private fun controlsRow() = LayoutParams(if (wrap) MATCH_PARENT else controlsWidth, WRAP_CONTENT).apply {
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun inset(height: Int = WRAP_CONTENT) = LayoutParams(MATCH_PARENT, height).apply {
        leftMargin = host.body.paddingLeft
        rightMargin = host.body.paddingRight
    }

    private fun row(group: Group): LinearLayout =
        (if (wrap) ControlRow(group) else LinearLayout(context)).apply {
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
        }

    private enum class Group { TRANSPORT, VOLUME, SECONDARY }

    /** more-info-media_player, 20261230.1. Each flex line distributes its own remaining space. */
    private inner class ControlRow(private val group: Group) : LinearLayout(ctx.context) {
        private val gapCss = if (group == Group.VOLUME) 12f else 0f
        private val gap = ctx.px(gapCss)
        private val rowGap = if (group == Group.SECONDARY) ctx.px(8f) else gap
        private var compact = false
        private val lines = ArrayList<List<View>>()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            compact = group == Group.TRANSPORT && width <= ctx.px(250f)
            lines.clear()
            var line = ArrayList<View>()
            var usedCss = 0f
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val lp = child.layoutParams
                // Empty transport slots have width but no height.
                if (compact && lp.height == 0) continue
                measureChildWithMargins(child, widthMeasureSpec, 0, heightMeasureSpec, 0)
                // Compare the whole CSS line once. Truncating each slot lets 250 px fit in 249 at 213 dpi.
                val slot = when (group) {
                    Group.TRANSPORT -> if (lp.width == ctx.px(58f)) 58f else 48f
                    Group.SECONDARY -> 48f
                    Group.VOLUME -> if (child is MdiIconView) 24f else 32f
                }
                if (line.isNotEmpty() && ctx.px(usedCss + gapCss + slot) > width) {
                    lines.add(line)
                    line = ArrayList()
                    usedCss = 0f
                }
                usedCss += (if (line.isEmpty()) 0f else gapCss) + slot
                line.add(child)
            }
            if (line.isNotEmpty()) lines.add(line)
            val height = lines.sumOf { heightOf(it) } + rowGap * (lines.size - 1).coerceAtLeast(0)
            val natural = if (group == Group.VOLUME && lines.size == 1) line.sumOf { outer(it) } + gap * (line.size - 1) else width
            setMeasuredDimension(natural, height)
        }

        private fun outer(v: View) = v.measuredWidth + (v.layoutParams as LayoutParams).let { it.leftMargin + it.rightMargin }
        private fun heightOf(line: List<View>) = line.maxOf { v ->
            v.measuredHeight + (v.layoutParams as LayoutParams).let { it.topMargin + it.bottomMargin }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val rtl = group == Group.SECONDARY && pageRtl(this)
            var y = 0
            for (line in lines) {
                val h = heightOf(line)
                val free = width - line.sumOf { outer(it) } - gap * (line.size - 1)
                var x = 0
                for ((index, child) in line.withIndex()) {
                    val offset = when {
                        compact || group == Group.VOLUME -> free / 2
                        group == Group.SECONDARY -> free * (2 * index + 1) / (2 * line.size)
                        else -> free * index / (line.size - 1).coerceAtLeast(1)
                    }
                    val start = x + offset + (child.layoutParams as LayoutParams).leftMargin
                    val left = inlineLeft(rtl, width, start, child.measuredWidth)
                    val top = y + (h - child.measuredHeight) / 2
                    child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
                    x += outer(child) + gap
                }
                y += h + rowGap
            }
        }
    }

    // ha-marquee-text puts a normal-height inline block at vertical-align: middle. Its center
    // is half an x-height above the parent's baseline. The line must contain both boxes.
    private fun marqueeLine(text: android.widget.TextView): Pair<Float, Float> {
        val fm = text.paint.fontMetrics
        val (line, above) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, text.textSize)
        val xHeight = GeckoMiddleIcon.xHeight(text.paint)
        val shift = above - (line + xHeight) / 2f
        return line + kotlin.math.abs(shift) to above + shift.coerceAtLeast(0f)
    }

    private fun marquee(size: Float, color: Int, weight: Int) = cssText(ctx, size, color, weight).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1
        isSelected = true
        gravity = Gravity.CENTER_VERTICAL
        (this as? GeckoCutText)?.pageParagraph = true
    }

    // Keep focus and any active slider gesture through position, volume and metadata updates.
    private data class Controls(
        val actions: List<Player.Control>, val primary: List<Player.Control>, val features: Int,
        val active: Boolean, val muted: Boolean,
        val members: Int, val modes: Boolean, val since202612: Boolean,
    )
    private var drawn: Controls? = null

    override fun bind(state: EntityState?) {
        visibility = if (state == null) GONE else VISIBLE
        if (state == null) {
            clear()
            return
        }
        cover.bind(state)
        val available = state.state != "unavailable"
        val name = Player.cleanupMediaTitle(state.attributes["media_title"] as? String)
        val description = Player.mediaDescription(state)
        title.text = name
        artist.text = description
        title.visibility = if (name.isNullOrEmpty()) GONE else VISIBLE
        artist.visibility = if (description.isEmpty()) GONE else VISIBLE
        info.visibility = if (available && (title.visibility == VISIBLE || artist.visibility == VISIBLE)) VISIBLE else GONE
        val duration = state.mediaNumber("media_duration") ?: 0.0
        if (available && duration > 0) {
            if (position.parent == null) addView(position, 2, inset().apply {
                // The top half of ha-slider's expanded touch area uses part of the gap above it.
                topMargin = gap - ctx.px(MediaPosition.EXTRA_TOUCH_DP)
            })
            position.bind(state, duration)
        } else {
            position.stop()
            removeView(position)
        }
        bottom.visibility = if (available) VISIBLE else GONE
        if (!available) {
            choices.dismiss()
            level.cancelEdit()
            return
        }
        val attrs = state.attributes
        val volumeActive = Player.isActive(state) || attrs["assumed_state"] == true
        // HA reads Number(volume_level). Keep Vitro’s guard for non-finite numeric attributes.
        val raw = attrs["volume_level"]
        val value = when (raw) {
            is Number -> raw.toDouble().takeIf { it.isFinite() }
            is String -> HaFormat.jsNumber(raw)
            true -> 1.0
            else -> 0.0
        }
        val missing = "volume_level" !in attrs || (raw is String && value == null)
        val since202612 = HaRelease.has(HaChange.MEDIA_MORE_INFO_STOP, ctx.haConfig())
        val actions = Player.mediaControls(state, extended = true, since202612 = since202612).orEmpty()
        val controls = Controls(
            actions, Player.removeSecondaryStop(state, actions).orEmpty(), Player.featuresOf(state),
            volumeActive && (!state.supports(VOLUME_SET) || value != null || missing),
            attrs["is_volume_muted"] == true, (attrs["group_members"] as? List<*>)?.size ?: 0,
            !(attrs["sound_mode_list"] as? List<*>).isNullOrEmpty(), since202612,
        )
        if (drawn != controls) {
            drawControls(state, controls)
            drawn = controls
        }
        level.bind(100, ((value ?: 0.0).coerceIn(0.0, 1.0) * 100).roundToInt(), missing = missing)
    }

    private fun drawControls(s: EntityState, controls: Controls) {
        drawTransport(controls.actions, controls.primary)
        if (drawn?.active != controls.active || drawn?.muted != controls.muted || drawn?.features != controls.features) {
            drawVolume(s, controls)
        }
        drawSecondary(s, controls, controls.primary)
        // The empty controls-row still takes its gap in HA's flex column.
        val hasMain = main.visibility == VISIBLE
        (volume.layoutParams as LayoutParams).topMargin = if (hasMain) gap else 0
        (secondary.layoutParams as LayoutParams).topMargin = if (hasMain || volume.visibility == VISIBLE) gap else 0
        bottom.requestLayout()
    }

    private fun drawTransport(actions: List<Player.Control>, primary: List<Player.Control>) {
        main.removeAllViews()
        main.visibility = if (actions.isEmpty()) GONE else VISIBLE
        if (actions.isEmpty()) return
        val centers = CENTER.mapNotNull { action -> primary.find { it.action == action } }
        // Through December only empty slots shrink. In January the full slots wrap instead.
        val iconWidth = ctx.px(48f)
        val centerWidth = ctx.px(58f)
        val filled = actions.count { it.action in ICON_SLOTS }
        var empty = ICON_SLOTS.size - filled
        var remaining = controlsWidth - filled * iconWidth - centers.size * centerWidth
        val overflow = (-remaining).coerceAtLeast(0)
        // Extend the touch bounds through the last button.
        if (!wrap) main.layoutParams.width = controlsWidth + overflow
        fun slot(action: String) {
            val item = actions.find { it.action == action }
            if (item != null) {
                main.addView(button(item.icon, action), iconWidth, iconWidth)
            } else {
                val width = if (wrap) iconWidth else (remaining / empty).coerceIn(0, iconWidth)
                main.addView(View(context), width, 0)
                remaining -= width
                empty--
            }
        }
        slot("repeat_set")
        main.space()
        slot("media_previous_track")
        main.space()
        // space-between has one gap per adjacent pair. Without a center action there is just
        // one gap between Previous and Next. Each actual center action contributes one more.
        for (item in centers) {
            main.addView(button(item.icon, item.action, center = true), centerWidth, ctx.px(56f))
            main.space()
        }
        slot("media_next_track")
        main.space()
        slot("shuffle_set")
    }

    private fun drawSecondary(s: EntityState, controls: Controls, primary: List<Player.Control>) {
        val actions = controls.actions
        secondary.removeAllViews()
        fun add(icon: String, label: String, tint: Int? = null, click: ((View) -> Unit)? = null): FrameLayout {
            secondary.space(if (secondary.childCount == 0) 1f else 2f)
            return button(icon, label, quiet = true, tint = tint, click = click).also {
                secondary.addView(it, ctx.px(48f), ctx.px(48f))
            }
        }
        if (controls.since202612 && actions.any { it.action == "media_stop" } && primary.none { it.action == "media_stop" }) {
            add("mdi:stop", "media_stop")
        }
        if (s.supports(Player.BROWSE_MEDIA)) add("mdi:play-box-multiple", "browse_media") {
            host.inFrontend(id, MoreInfoKind.BROWSE_MEDIA.key, "More Info: browse media in Home Assistant's media browser")
        }
        if (s.supports(Player.GROUPING)) {
            // The grouping button slots its own ha-svg-icon, which `.controls-row ha-svg-icon` colors
            // `--ha-color-on-neutral-quiet`; the others' icons sit in ha-icon-button's shadow root, in its color.
            val join = add("mdi:speaker-multiple", "join", theme.color("ha-color-on-neutral-quiet")) {
                GroupSpeakersDialog.show(ctx, id)
            }
            if (controls.members > 1) join.addView(badge(controls.members), FrameLayout.LayoutParams(WRAP_CONTENT, ctx.px(16f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = ctx.px(2f)
                leftMargin = ctx.px(12f)
            })
        }
        if (s.supports(SELECT_SOURCE)) add("mdi:login-variant", "source") { choices.open(it, "source", SELECT_SOURCE) }
        if (s.supports(SELECT_SOUND_MODE) && controls.modes) add("mdi:music-note-eighth", "sound_mode") {
            choices.open(it, "sound_mode", SELECT_SOUND_MODE)
        }
        for (item in actions) if (item.action == "turn_on" || item.action == "turn_off") add(item.icon, item.action)
        if (secondary.childCount > 0) secondary.space()
    }

    private fun drawVolume(s: EntityState, controls: Controls) {
        val sliding = s.supports(VOLUME_SET)
        val show = controls.active && (sliding || s.supports(VOLUME_STEP))
        volume.visibility = if (show) VISIBLE else GONE
        if (!show || !sliding) level.cancelEdit()
        level.visibility = if (sliding) VISIBLE else GONE
        volumeButtons.removeAllViews()
        fun small(icon: String, label: String, action: String) {
            volumeButtons.addView(button(icon, label, small = true) { act(action) }, LayoutParams(ctx.px(32f), ctx.px(32f)).apply {
                if (!wrap && volumeButtons.childCount > 0) marginStart = ctx.px(12f)
            })
        }
        if (s.supports(VOLUME_MUTE)) {
            if (controls.muted) small("mdi:volume-off", "media_volume_unmute", "volume_mute")
            else small("mdi:volume-high", "media_volume_mute", "volume_mute")
        } else if (sliding) {
            // The 16px icon and 100% slider share 304px inside the row padding. CSS shrinks their
            // content widths proportionally after reserving the 12px gap and the icon's 8px padding.
            val iconWidth = if (wrap) 16f else 16f * (304 - 12 - 8) / (304 + 16)
            volumeButtons.addView(MdiIconView(context).apply { setIcon("mdi:volume-high", theme.primaryTextColor) },
                LayoutParams(ctx.px(iconWidth), ctx.px(16f)).apply { setMargins(ctx.px(4f), ctx.px(4f), ctx.px(4f), ctx.px(4f)) })
        }
        if (!sliding && s.supports(VOLUME_STEP)) {
            small("mdi:volume-minus", "media_volume_down", "volume_down")
            small("mdi:volume-plus", "media_volume_up", "volume_up")
        }
    }

    private fun LinearLayout.space(weight: Float = 1f) {
        if (!wrap) addView(View(context), LayoutParams(0, 0, weight))
    }

    private fun badge(count: Int) = cssLine(ctx, ctx.pageSize(PageSize.XS), Color.WHITE).apply {
        text = count.toString()
        setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
        background = pill(theme.primaryColor)
    }

    private fun pill(fill: Int) = GradientDrawable().apply { cornerRadius = 999f * ctx.dp; setColor(fill) }

    private fun button(
        icon: String, label: String, center: Boolean = false, quiet: Boolean = false, small: Boolean = false, tint: Int? = null,
        click: ((View) -> Unit)? = null,
    ) = FrameLayout(context).apply {
        contentDescription = HaText.ui("ui.card.media_player.$label")
        // `.controls-row ha-icon-button { color: var(--secondary-text-color) }`.
        val ink = tint ?: when {
            center -> onPrimaryNormal(ctx)
            quiet -> theme.secondaryTextColor
            else -> theme.primaryTextColor
        }
        if (center) background = pill(filledFill(ctx))
        if (quiet) background = pill(theme.color("ha-color-fill-neutral-quiet-resting"))
        val size = ctx.px(if (small) 16f else 24f)
        addView(MdiIconView(context).apply { setIcon(icon, ink) }, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        isFocusable = true
        applyHaRipple(this, 999f, theme.dark)
        setOnGuardedClick {
            if (released || !isShown) return@setOnGuardedClick
            if (click != null) click(it) else act(label)
        }
    }

    private fun act(action: String) {
        val attrs = ctx.store[id]?.attributes ?: return
        when (action) {
            "shuffle_set" -> call(action, "shuffle", attrs["shuffle"] != true)
            "repeat_set" -> call(action, "repeat", when (attrs["repeat"]) {
                "all" -> "one"
                "off" -> "all"
                else -> "off"
            })
            "volume_mute" -> call(action, "is_volume_muted", attrs["is_volume_muted"] != true)
            else -> call(action)
        }
    }

    private fun call(action: String, key: String? = null, value: Any? = null) {
        if (released || host.isDismissed || ctx.store[id]?.state == "unavailable") return
        val data = JSONObject().put("entity_id", id)
        if (key != null) data.put(key, value)
        ctx.callService("media_player", action, data, null)
    }

    override fun release() {
        released = true
        host.body.clipChildren = clipBodyChildren
        host.body.clipToPadding = clipBodyPadding
        clear()
    }

    private fun clear() {
        choices.dismiss()
        position.stop()
        level.cancelEdit()
        cover.clear()
    }

    private companion object {
        const val VOLUME_SET = 4
        const val VOLUME_MUTE = 8
        const val VOLUME_STEP = 1024
        const val SELECT_SOURCE = 2048
        const val SELECT_SOUND_MODE = 65536
        val ICON_SLOTS = setOf("repeat_set", "media_previous_track", "media_next_track", "shuffle_set")
        val CENTER = listOf("media_pause", "media_play", "media_stop")
    }
}

/** The cover's box stays the same height when the art grows on play. A missing picture always uses the smaller size. */
internal class MediaCover(
    private val ctx: VitroCardContext,
    private val load: ((String, ImageView, (Bitmap?) -> Unit) -> Unit)? = null,
) : FrameLayout(ctx.context) {
    private val small = resources.displayHeightPx / ctx.dp <= 750f
    val boxHeight = ctx.px(if (small) 120f else 320f)
    private val resting = ctx.px(if (small) 100f else 240f)
    private val radius = ctx.px(4f).toFloat()
    private val corners = CssCorners.of(radius / ctx.dp)
    private val shadow = MediaCoverShadow(ctx.dp, radius)
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
    private val note = MdiIconView(context).apply { setIcon("mdi:music-note", ctx.theme.secondaryTextColor) }
    private val label = cssLine(ctx, 21f * (ctx.pageSize(PageSize.M) / 14f), ctx.theme.secondaryTextColor)
    private val tile = FrameLayout(context).apply {
        clipToOutline = true
        addView(image, MATCH_PARENT, MATCH_PARENT)
        addView(note, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
    }
    private val sized = SizedPicture(ctx, tile) {
        val side = max(tile.width, tile.height).takeIf { it > 0 } ?: return@SizedPicture null
        PictureBox(side, side, fills = true, most = max(resources.displayWidthPx, resources.displayHeightPx), maxPixels = BigPictures.MAX_CARD_PIXELS)
    }
    private var url: String? = null
    private var generation = 0L

    /** Currently shown cover bitmap (tests). */
    internal var shownBitmapForTests: Bitmap? = null
        private set

    init {
        addView(tile, LayoutParams(resting, resting, Gravity.CENTER))
        // HA centers the empty-cover text even when it extends past the 100 px artwork.
        // Keep it above the clipped tile, which already announces the state.
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(label, LayoutParams(MATCH_PARENT, resting, Gravity.CENTER))
    }

    override fun dispatchDraw(canvas: Canvas) {
        shadow.draw(canvas, tile)
        super.dispatchDraw(canvas)
    }

    fun bind(s: EntityState) {
        val unavailable = s.state == "unavailable"
        val next = if (unavailable) null else Player.imageOf(s)?.takeIf { it.isNotEmpty() }
        val size = if (next != null && s.state == "playing") boxHeight else resting
        if (tile.layoutParams.height != size) tile.layoutParams = LayoutParams(size, size, Gravity.CENTER)
        val state = s.formattedState()
        tile.contentDescription = if (next == null) state else Player.cleanupMediaTitle(s.attributes["media_title"] as? String)
        note.visibility = if (next == null && !unavailable) VISIBLE else GONE
        label.visibility = if (unavailable) VISIBLE else GONE
        label.text = if (unavailable) state else ""
        tile.background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(if (next == null) ctx.theme.secondaryBackgroundColor else Color.TRANSPARENT)
        }
        if (url == next) return
        clear()
        url = next
        val request = generation
        val onBitmap: (Bitmap?) -> Unit = { bitmap ->
            // Like an unchanged img src, a failed URL stays bound until the picture changes.
            if (generation == request && bitmap != null && !bitmap.isRecycled) {
                shownBitmapForTests = bitmap
                image.setImageDrawable(RoundedCoverDrawable(bitmap, ctx.dp) { corners })
            }
        }
        if (next != null) {
            val custom = load
            if (custom != null) custom(next, image, onBitmap) else sized.load(next, done = onBitmap)
        }
    }

    fun clear() {
        generation++
        url = null
        shownBitmapForTests = null
        sized.clear()
        image.setImageDrawable(null)
    }
}
