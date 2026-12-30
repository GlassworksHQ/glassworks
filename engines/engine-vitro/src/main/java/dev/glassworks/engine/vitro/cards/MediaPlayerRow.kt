/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

/** One button of a media player's row: its [icon], HA's [label] key for it, and the `media_player` service it calls. */
internal data class MediaRowButton(val icon: String, val label: String, val service: String)

/**
 * `hui-media-player-entity-row` (frontend 20261125.5): what's playing under the name and the power button at the row's
 * end; an active player with a volume has it on a line of its own under the row, with the playback buttons, which are
 * at the row's end otherwise. A row under 300 px has no Previous button, one under 225 px no slider or volume steps.
 */
internal object MediaPlayerRow {
    private const val PAUSE = 1
    private const val VOLUME_SET = 4
    private const val VOLUME_MUTE = 8
    private const val PREVIOUS = 16
    private const val NEXT = 32
    private const val TURN_ON = 128
    private const val TURN_OFF = 256
    private const val VOLUME_STEP = 1024
    private const val STOP = 4096
    private const val PLAY = 16384
    private const val NARROW = 300f
    private const val VERY_NARROW = 225f

    private fun guesses(s: EntityState) = s.attributes["assumed_state"] == true
    private fun button(icon: String, action: String) = MediaRowButton("mdi:$icon", action, action)

    /** The playback buttons (`buttons`). [narrow]: the row is under 300 px. */
    fun playback(s: EntityState, narrow: Boolean): List<MediaRowButton> = buildList {
        val guess = guesses(s)
        val playing = s.state == "playing"
        if (!narrow && (playing || guess) && supports(s, PREVIOUS)) add(button("skip-previous", "media_previous_track"))
        val shows = when (s.state) {
            "playing" -> supports(s, PAUSE) || supports(s, STOP)
            "paused", "idle" -> supports(s, PLAY)
            "on" -> supports(s, PLAY) || supports(s, PAUSE)
            else -> false
        }
        if (!guess && shows) {
            // `_computeControlButton`'s look and `_playPauseStop`'s service: a player that's just on offers both, and plays.
            val look = when {
                s.state == "on" -> "play-pause" to "media_play_pause"
                !playing -> "play" to "media_play"
                supports(s, PAUSE) -> "pause" to "media_pause"
                else -> "stop" to "media_stop"
            }
            add(MediaRowButton("mdi:${look.first}", look.second, if (s.state == "on") "media_play" else look.second))
        }
        if (guess && supports(s, PLAY)) add(button("play", "media_play"))
        if (guess && supports(s, PAUSE)) add(button("pause", "media_pause"))
        if (guess && supports(s, STOP) && !supports(s, VOLUME_SET)) add(button("stop", "media_stop"))
        if ((playing || (guess && !supports(s, VOLUME_SET))) && supports(s, NEXT)) add(button("skip-next", "media_next_track"))
    }

    /** The buttons at the row's end: turning it on, the playback ones when there's no volume line for them, and off. */
    fun atEnd(s: EntityState, narrow: Boolean): List<MediaRowButton> = buildList {
        val guess = guesses(s)
        if (supports(s, TURN_ON) && (!s.isActive || guess) && s.state != "unavailable") add(MediaRowButton(if (guess) "mdi:power-on" else "mdi:power-standby", "turn_on", "turn_on"))
        val volume = supports(s, VOLUME_SET) || supports(s, VOLUME_STEP)
        if (!volume && (s.isActive || guess || !supports(s, TURN_ON) || s.state == "unavailable")) addAll(playback(s, narrow))
        if (supports(s, TURN_OFF) && (s.isActive || guess)) add(MediaRowButton(if (guess) "mdi:power-off" else "mdi:power-standby", "turn_off", "turn_off"))
    }

    fun hasVolumeLine(s: EntityState): Boolean = (supports(s, VOLUME_STEP) || supports(s, VOLUME_SET)) && s.isActive

    fun build(ctx: VitroCardContext, row: EntityRowConfig, name: () -> String, rowContentWidth: () -> Int): EntityRowControls.Control {
        fun call(service: String, more: JSONObject.() -> Unit = {}) =
            ctx.callService("media_player", service, JSONObject().put("entity_id", row.entity).apply(more), null)
        fun narrow(width: Int) = width < NARROW * ctx.dp
        var state: EntityState? = null
        val end = ButtonRun(ctx, { state?.let { atEnd(it, narrow(rowContentWidth())) }.orEmpty() }) { call(it) }
        val line = VolumeLine(ctx, { w -> state?.let { playback(it, narrow(w)) }.orEmpty() }, ::call)
        return EntityRowControls.Control(
            end, clipsRowEnd = true, below = line, rowHeightDp = { end.heightDp },
            secondary = { s -> s?.let { MediaControlCardView.mediaDescription(it).ifEmpty { it.formattedState() } }.orEmpty() },
            update = { s ->
                state = s
                end.refresh()
                line.bind(s, name())
            },
        )
    }

    /** An `ha-icon-button`: a 24 px icon in the middle of a round 48 px one. */
    class RoundButton(private val ctx: VitroCardContext) : FrameLayout(ctx.context) {
        private val glyph = MdiIconView(ctx.context)

        init {
            ctx.onColors(glyph) { glyph.tintColor = ctx.cardInk }
            addView(glyph, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 24f * ctx.dp, ctx.theme.dark)
        }

        fun show(icon: String, label: String, onClick: () -> Unit) {
            glyph.setIcon(icon, ctx.cardInk)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.card.media_player.$label"))
            setGuardedClickListener { onClick() }
        }
    }

    /**
     * `.controls`: [buttons] side by side, a space of the row's text between two, left to right on every page and never on
     * a second line. Which ones depends on the row's width, so they're read as it's measured.
     */
    @SuppressLint("ViewConstructor")
    class ButtonRun(private val ctx: VitroCardContext, private val buttons: () -> List<MediaRowButton>, private val call: (String) -> Unit) : ViewGroup(ctx.context) {
        // Not `measureText`, which rounds it up to a whole px.
        private val space = Layout.getDesiredWidth(" ", cssText(ctx, ctx.pageSize(PageSize.M), 0).paint)
        internal var shown: List<MediaRowButton> = emptyList()
            private set

        init { isClickable = true; VitroAccess.notAControl(this) }

        /** Shows what [buttons] says now; another number of them asks for a layout. */
        fun refresh() {
            val next = buttons()
            if (next == shown) return
            val resized = next.size != shown.size
            shown = next
            while (childCount < next.size) addView(RoundButton(ctx))
            for (i in 0 until childCount) {
                val b = getChildAt(i) as RoundButton
                val button = next.getOrNull(i)
                b.visibility = if (button == null) GONE else VISIBLE
                if (button != null) b.show(button.icon, button.label) { call(button.service) }
            }
            if (resized) requestLayout()
        }

        val heightDp: Float get() = if (shown.isEmpty()) 0f else 48f

        // Flex line breaking counts the spaces between the buttons before any edges snap to device pixels.
        val exactWidth: Float get() = shown.size * 48f * ctx.dp + (shown.size - 1).coerceAtLeast(0) * space

        private fun left(i: Int): Int = (i * (48f * ctx.dp + space)).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            refresh()
            val size = MeasureSpec.makeMeasureSpec(ctx.px(48f), MeasureSpec.EXACTLY)
            for (i in shown.indices) getChildAt(i).measure(size, size)
            if (shown.isEmpty()) setMeasuredDimension(0, 0) else setMeasuredDimension(left(shown.size - 1) + ctx.px(48f), ctx.px(48f))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in shown.indices) getChildAt(i).let { it.layout(left(i), 0, left(i) + it.measuredWidth, it.measuredHeight) }
        }
    }

    /**
     * `.flex` under the row: `.volume` (mute, and the slider or the two steps), which takes the width the playback buttons
     * leave, and those at its end; on a line of their own when they don't fit beside what of the volume can't shrink.
     */
    @SuppressLint("ViewConstructor")
    class VolumeLine(
        private val ctx: VitroCardContext, playback: (Int) -> List<MediaRowButton>, private val call: (String, JSONObject.() -> Unit) -> Unit,
    ) : ViewGroup(ctx.context) {
        private var volumeDp = 0f
        private var content = 0
        private var state: EntityState? = null
        internal val mute = RoundButton(ctx)
        internal val slider = HaRowSlider(ctx) { v -> call("volume_set") { put("volume_level", v / 100.0) } }
        internal val down = RoundButton(ctx)
        internal val up = RoundButton(ctx)
        internal val controls = ButtonRun(ctx, { playback(content) }) { call(it) {} }
        private var wraps = false

        init {
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            down.show("mdi:volume-minus", "media_volume_down") { call("volume_down") {} }
            up.show("mdi:volume-plus", "media_volume_up") { call("volume_up") {} }
            for (v in listOf(mute, slider, down, up, controls)) addView(v)
        }

        fun bind(s: EntityState?, name: String) {
            state = s
            visibility = if (s != null && hasVolumeLine(s)) VISIBLE else GONE
            if (s == null || visibility == GONE) return
            val muted = s.attributes["is_volume_muted"] == true
            mute.show(if (muted) "mdi:volume-off" else "mdi:volume-high", if (muted) "media_volume_mute" else "media_volume_unmute") {
                call("volume_mute") { put("is_volume_muted", !muted) }
            }
            val level = (s.attributes["volume_level"] as? Number)?.toDouble() ?: 0.0
            slider.bind(s.copy(state = "${level * 100}", attributes = emptyMap()), name)
            controls.refresh()
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            content = max(0, width - paddingLeft - paddingRight)
            val s = state
            val wide = content >= VERY_NARROW * ctx.dp
            val slides = s != null && wide && supports(s, VOLUME_SET)
            val steps = s != null && wide && !slides && supports(s, VOLUME_STEP)
            mute.visibility = if (s != null && supports(s, VOLUME_MUTE)) VISIBLE else GONE
            slider.visibility = if (slides) VISIBLE else GONE
            down.visibility = if (steps) VISIBLE else GONE
            up.visibility = down.visibility
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            controls.measure(free, free)
            val button = ctx.px(48f)
            val size = MeasureSpec.makeMeasureSpec(button, MeasureSpec.EXACTLY)
            for (v in listOf(mute, down, up)) if (v.visibility == VISIBLE) v.measure(size, size)
            // Until 2026.12, playback stays on the same line and the slider keeps its default 100 px minimum.
            val canWrap = HaRelease.has(HaChange.MEDIA_ROW_WRAP, ctx.haConfig())
            val sliderMin = if (canWrap) 96f else 116f
            val buttons = (if (mute.visibility == VISIBLE) 1 else 0) + (if (steps) 2 else 0)
            val least = (buttons * 48f + if (slides) sliderMin else 0f) * ctx.dp
            wraps = canWrap && controls.shown.isNotEmpty() && least + controls.exactWidth > content
            if (slides) {
                val track = max(ctx.px(sliderMin), (if (wraps) content else content - controls.measuredWidth) - buttons * button)
                slider.measure(MeasureSpec.makeMeasureSpec(track, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ctx.px(32f), MeasureSpec.EXACTLY))
            }
            // With no buttons, only the 4 px track and its two 1 px margins hold the volume line open.
            volumeDp = if (buttons > 0) 48f else if (slides) 6f else 0f
            setMeasuredDimension(width, exactHeight.roundToInt())
        }

        val exactHeight: Float get() = ctx.dp * (if (wraps) volumeDp + controls.heightDp else max(volumeDp, controls.heightDp))

        fun placeAt(top: Float) {
            if (wraps) controls.offsetTopAndBottom(Math.round(top + volumeDp * ctx.dp) - Math.round(top) - controls.top)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val shown = listOf(mute, slider, down, up).filter { it.visibility == VISIBLE }
            val end = width - paddingRight
            val height = if (wraps) measuredHeight - controls.measuredHeight else measuredHeight
            // `.volume` is as wide as what's left, its own at the start; `justify-content: flex-end` runs it out of the start.
            val room = if (wraps) content else content - controls.measuredWidth
            var x = end - (content - room) - max(room, shown.sumOf { it.measuredWidth })
            for (v in shown) {
                val top = (height - v.measuredHeight) / 2
                v.layout(x, top, x + v.measuredWidth, top + v.measuredHeight)
                x += v.measuredWidth
            }
            val top = if (wraps) height else (height - controls.measuredHeight) / 2
            controls.layout(end - controls.measuredWidth, top, end, top + controls.measuredHeight)
            mirrorChildren(this)
        }

        /** The card's `#states > div > * { overflow: clip visible }`: what runs out of the row's sides doesn't show. */
        override fun dispatchDraw(canvas: Canvas) {
            canvas.save()
            canvas.clipRect(paddingLeft.toFloat(), -1e5f, (width - paddingRight).toFloat(), 1e5f)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }
}

/** An entity row over a line of its own ([MediaPlayerRow.VolumeLine]), as one row of the card's column. */
@SuppressLint("ViewConstructor")
internal class RowWithLine(private val row: EntityRowLayout, private val line: MediaPlayerRow.VolumeLine) : LinearLayout(row.context), FractionalHeight {
    init {
        orientation = VERTICAL
        clipChildren = false
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(line, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun fractionalHeight(): Float = row.fractionalHeight() + if (line.visibility == GONE) 0f else line.exactHeight

    override fun placeAt(exactTop: Float, top: Int) {
        row.placeAt(exactTop, top)
        if (line.visibility == GONE) return
        val start = exactTop + row.fractionalHeight()
        line.offsetTopAndBottom(Math.round(start) - top - line.top)
        line.placeAt(start)
    }
}
